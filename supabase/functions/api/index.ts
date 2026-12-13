import "jsr:@supabase/functions-js/edge-runtime.d.ts";
import postgres from "npm:postgres@3.4.5";
import { createRemoteJWKSet, jwtVerify } from "npm:jose@5.9.6";
import { handleWeekOffExchange } from "./week-off-exchange.ts";
import { handleWfhRequest } from "./wfh-requests.ts";

const sql = postgres(Deno.env.get("SUPABASE_DB_URL")!, { prepare: false, max: 3 });

const CLERK_ISSUER = (Deno.env.get("CLERK_ISSUER") || "https://positive-caiman-7190.clerk.accounts.dev").replace(/\/+$/, "");
const CLERK_AUDIENCE = (Deno.env.get("CLERK_AUDIENCE") || "").trim();
const CLERK_JWKS = createRemoteJWKSet(new URL(`${CLERK_ISSUER}/.well-known/jwks.json`));

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, HEAD, POST, PATCH, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type",
};

class HttpError extends Error {
  status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

async function clerkApi(endpoint: string, method = "GET", payload?: Record<string, unknown>) {
  const secret = Deno.env.get("CLERK_SECRET_KEY");
  if (!secret) {
    throw new HttpError(503, "CLERK_SECRET_KEY is not configured in Supabase Edge Function Secrets.");
  }
  const res = await fetch(`https://api.clerk.com/v1${endpoint}`, {
    method,
    headers: {
      "Authorization": `Bearer ${secret}`,
      "Content-Type": "application/json",
    },
    body: payload ? JSON.stringify(payload) : undefined,
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    const msg = data?.errors?.[0]?.long_message || data?.errors?.[0]?.message || `Clerk API error (${res.status})`;
    throw new HttpError(res.status === 422 ? 400 : res.status, msg);
  }
  return data;
}

async function revokeClerkSessions(clerkUserId: string) {
  const secret = Deno.env.get("CLERK_SECRET_KEY");
  if (!secret || !clerkUserId) return;
  const sessions = await clerkApi(`/sessions?user_id=${encodeURIComponent(clerkUserId)}&status=active`).catch(() => []);
  if (Array.isArray(sessions)) {
    for (const s of sessions) {
      if (s?.id) await clerkApi(`/sessions/${s.id}/revoke`, "POST").catch(() => {});
    }
  }
}

function toCamel(row: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(row)) {
    const camel = k.toLowerCase().replace(/_([a-z])/g, (_, c) => c.toUpperCase());
    if (v instanceof Date) {
      out[camel] = v.toISOString();
    } else if (typeof v === "string" && /^-?\d+(\.\d+)?$/.test(v) && (
      camel.endsWith("Hours") || camel.endsWith("Rate") || camel.endsWith("Pay") ||
      camel === "deductions" || camel === "clockIns" || camel === "clockOuts" ||
      camel === "applicationCount" || camel === "total" || camel === "users"
    )) {
      out[camel] = Number(v);
    } else {
      out[camel] = v;
    }
  }
  for (const dateField of ["hireDate", "startPeriod", "endPeriod", "startDate", "endDate", "dueDate"]) {
    if (typeof out[dateField] === "string" && (out[dateField] as string).includes("T")) {
      out[dateField] = (out[dateField] as string).slice(0, 10);
    }
  }
  return out;
}

function rows(list: Record<string, unknown>[]): Record<string, unknown>[] {
  return list.map(toCamel);
}

function one(list: Record<string, unknown>[]): Record<string, unknown> {
  if (!list.length) throw new HttpError(404, "Record not found");
  return toCamel(list[0]);
}

function reqText(body: Record<string, unknown>, key: string): string {
  const val = body?.[key];
  if (typeof val !== "string" || !val.trim()) throw new HttpError(400, `Invalid ${key}`);
  return val.trim();
}

function optText(body: Record<string, unknown>, key: string): string | null {
  const val = body?.[key];
  if (val == null) return null;
  if (typeof val !== "string") throw new HttpError(400, `Invalid ${key}`);
  const t = val.trim();
  return t ? t : null;
}

function reqChoice(body: Record<string, unknown>, key: string, allowed: string[]): string {
  const v = reqText(body, key).toUpperCase();
  if (!allowed.includes(v)) throw new HttpError(400, `Invalid ${key}`);
  return v;
}

function reqNumber(body: Record<string, unknown>, key: string, min: number, max: number): number {
  const raw = body?.[key];
  const n = Number(raw);
  if (raw === null || raw === "" || !Number.isFinite(n) || n < min || n > max) {
    throw new HttpError(400, `Invalid ${key}`);
  }
  return Math.trunc(n);
}

function normalizeRole(raw: string): "ADMIN" | "HR" | "EMPLOYEE" {
  const upper = raw.toUpperCase();
  if (upper === "ADMIN" || upper === "HR_ADMIN") return "ADMIN";
  if (upper === "HR") return "HR";
  return "EMPLOYEE";
}

function buildPermissions(role: "ADMIN" | "HR" | "EMPLOYEE") {
  const isAdmin = role === "ADMIN";
  const isHrOrAdmin = role === "ADMIN" || role === "HR";
  return {
    manageEmployees: isHrOrAdmin,
    manageHrAccounts: isAdmin,
    manageRoles: isAdmin,
    manageDepartments: isAdmin,
    manageAttendance: isHrOrAdmin,
    manageLeave: isHrOrAdmin,
    viewPayroll: isHrOrAdmin,
    managePayroll: isAdmin,
    manageSystemSettings: isAdmin,
    viewAuditLogs: isAdmin,
    manageTraining: isHrOrAdmin,
    manageMeetings: isHrOrAdmin,
    manageRecruitment: isHrOrAdmin,
  };
}

const ROLE_SUBQUERY = `
  (select case when r.name='HR_ADMIN' then 'ADMIN' else r.name end
   from public.hr_user_role ur join public.hr_role r on r.id=ur.role_id
   where ur.user_id=e.user_id
   order by case r.name when 'ADMIN' then 1 when 'HR_ADMIN' then 1 when 'HR' then 2 else 3 end
   limit 1)
`;

const PROFILE_SQL = `
  select e.*, u.email, u.status as user_status, u.clerk_user_id,
    coalesce(u.display_name, e.full_name) as display_name, u.created_at, u.updated_at, d.name as department,
    ${ROLE_SUBQUERY} as role,
    (u.status = 'ACTIVE' and u.clerk_user_id is not null) as online,
    case when w.id is null then 'CLOCKED_OUT' else 'CLOCKED_IN' end as clock_status,
    w.clock_in_at as current_clock_in_at
  from public.hr_employee e
  join public.hr_user u on u.id=e.user_id
  join public.hr_department d on d.id=e.department_id
  left join public.hr_session w on w.employee_id=e.id and w.clock_out_at is null
`;

async function getTargetRole(targetUserId: string): Promise<"ADMIN" | "HR" | "EMPLOYEE"> {
  const res = await sql`
    select case when r.name='HR_ADMIN' then 'ADMIN' else r.name end as role
    from public.hr_user_role ur join public.hr_role r on r.id=ur.role_id
    where ur.user_id=${targetUserId}
    order by case r.name when 'ADMIN' then 1 when 'HR_ADMIN' then 1 when 'HR' then 2 else 3 end
    limit 1
  `;
  return res.length ? normalizeRole(String(res[0].role)) : "EMPLOYEE";
}

async function activeAdminCount(): Promise<number> {
  const res = await sql`
    select count(distinct u.id)::int as cnt
    from public.hr_user u
    join public.hr_user_role ur on ur.user_id=u.id
    join public.hr_role r on r.id=ur.role_id
    where u.status='ACTIVE' and r.name in ('ADMIN','HR_ADMIN')
  `;
  return Number(res[0]?.cnt || 0);
}

async function audit(actorId: string, entityType: string, entityId: string, action: string) {
  await sql`
    insert into public.hr_audit (id, actor_id, entity_type, entity_id, action, created_at)
    values (${crypto.randomUUID()}, ${actorId}, ${entityType}, ${entityId}, ${action}, CURRENT_TIMESTAMP)
  `;
}

async function verifyClerkOnly(req: Request): Promise<{
  userId: string;
  myEmpId: string;
  role: "ADMIN" | "HR" | "EMPLOYEE";
  isAdmin: boolean;
  isHrOrAdmin: boolean;
}> {
  const authHeader = req.headers.get("Authorization") || "";
  if (!authHeader.startsWith("Bearer ")) throw new HttpError(401, "Clerk authentication required");
  const jwtToken = authHeader.slice(7);

  let payload: Record<string, unknown>;
  try {
    const verifyOpts: Record<string, unknown> = { issuer: CLERK_ISSUER };
    if (CLERK_AUDIENCE) verifyOpts.audience = CLERK_AUDIENCE;
    const verified = await jwtVerify(jwtToken, CLERK_JWKS, verifyOpts);
    payload = verified.payload as Record<string, unknown>;
  } catch {
    throw new HttpError(401, "Invalid or expired Clerk session");
  }

  const clerkSub = String(payload.sub || "");
  if (!clerkSub) throw new HttpError(401, "Invalid Clerk token subject");
  const emailClaim = typeof payload.email === "string" ? payload.email.trim().toLowerCase() : null;
  const extId = typeof payload.external_id === "string" ? payload.external_id.trim() : null;

  const authRows = await sql`
    select u.id as user_id, u.clerk_user_id, e.id as employee_id, r.name as role_name
    from public.hr_user u
    join public.hr_employee e on e.user_id = u.id
    join public.hr_user_role ur on ur.user_id = u.id
    join public.hr_role r on r.id = ur.role_id
    where u.status = 'ACTIVE'
      and (
        u.clerk_user_id = ${clerkSub}
        or (u.clerk_user_id is null and ${extId}::text is not null and u.id::text = ${extId})
        or (u.clerk_user_id is null and ${emailClaim}::text is not null and lower(u.email) = ${emailClaim})
      )
  `;

  if (!authRows.length) {
    throw new HttpError(403, "Access denied. Only active accounts provisioned in Supabase can access this system.");
  }

  const matchedUserId = authRows[0].user_id as string;
  if (!authRows[0].clerk_user_id) {
    await sql`update public.hr_user set clerk_user_id = ${clerkSub}, updated_at = CURRENT_TIMESTAMP where id = ${matchedUserId} and clerk_user_id is null`;
  }

  const roleNames = authRows.map((r) => String(r.role_name));
  const role: "ADMIN" | "HR" | "EMPLOYEE" =
    roleNames.some((n) => n === "ADMIN" || n === "HR_ADMIN")
      ? "ADMIN"
      : roleNames.includes("HR")
        ? "HR"
        : "EMPLOYEE";

  return {
    userId: matchedUserId,
    myEmpId: authRows[0].employee_id as string,
    role,
    isAdmin: role === "ADMIN",
    isHrOrAdmin: role === "ADMIN" || role === "HR",
  };
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: CORS_HEADERS });
  }

  try {
    const url = new URL(req.url);
    const path = url.pathname
      .replace(/^\/functions\/v1\/api/, "")
      .replace(/^\/api/, "") || "/";
    const method = req.method.toUpperCase();

    if ((method === "GET" || method === "HEAD") && (path === "/health" || path === "/")) {
      return Response.json({ status: "ok", auth: "clerk", clerkIssuer: CLERK_ISSUER }, { headers: CORS_HEADERS });
    }

    if (path === "/auth/login") {
      throw new HttpError(410, "Local authentication is disabled. Sign in through Clerk.");
    }
    if (method === "POST" && path === "/auth/logout") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const { userId, myEmpId, role, isAdmin, isHrOrAdmin } = await verifyClerkOnly(req);

    const body: Record<string, unknown> =
      (method === "POST" || method === "PATCH") && req.headers.get("content-type")?.includes("application/json")
        ? await req.json().catch(() => ({}))
        : {};

    const requireAdmin = () => {
      if (!isAdmin) throw new HttpError(403, "ADMIN access required");
    };
    const requireHrOrAdmin = () => {
      if (!isHrOrAdmin) throw new HttpError(403, "HR or ADMIN access required");
    };
    const requireOwnerOrHr = (empId: unknown) => {
      if (!isHrOrAdmin && String(empId) !== myEmpId) throw new HttpError(403, "Forbidden");
    };

    // GET /me
    if (method === "GET" && path === "/me") {
      const row = one(await sql.unsafe(`${PROFILE_SQL} where e.user_id = $1`, [userId]));
      row.employeeId = row.id;
      row.role = role;
      row.permissions = buildPermissions(role);
      row.online = true;
      return Response.json(row, { headers: CORS_HEADERS });
    }

    // PATCH /me/profile (rejects role or status escalation)
    if (method === "PATCH" && path === "/me/profile") {
      if ("role" in body || "employmentStatus" in body || "status" in body) {
        throw new HttpError(403, "Role and account status cannot be modified via self-profile");
      }
      if ("fullName" in body) {
        const fn = reqText(body, "fullName");
        await sql`update public.hr_employee set full_name=${fn} where id=${myEmpId}`;
        await sql`update public.hr_user set display_name=${fn}, updated_at=CURRENT_TIMESTAMP where id=${userId}`;
      }
      if ("phone" in body) await sql`update public.hr_employee set phone=${optText(body, "phone")} where id=${myEmpId}`;
      if ("address" in body) await sql`update public.hr_employee set address=${optText(body, "address")} where id=${myEmpId}`;
      if ("emergencyContact" in body) await sql`update public.hr_employee set emergency_contact=${optText(body, "emergencyContact")} where id=${myEmpId}`;
      if ("avatarUrl" in body) await sql`update public.hr_employee set avatar_url=${optText(body, "avatarUrl")} where id=${myEmpId}`;
      await audit(userId, "employee", myEmpId, "PROFILE_UPDATED");
      const row = one(await sql.unsafe(`${PROFILE_SQL} where e.user_id = $1`, [userId]));
      row.employeeId = row.id;
      row.role = role;
      row.permissions = buildPermissions(role);
      row.online = true;
      return Response.json(row, { headers: CORS_HEADERS });
    }

    // PATCH /me/location
    if (method === "PATCH" && path === "/me/location") {
      const location = reqChoice(body, "location", ["REMOTE", "ONSITE"]);
      await sql`update public.hr_employee set location=${location} where id=${myEmpId}`;
      await sql`update public.hr_session set location=${location} where employee_id=${myEmpId} and status='OPEN'`;
      return Response.json({ location }, { headers: CORS_HEADERS });
    }

    // GET /dashboard
    if (method === "GET" && path === "/dashboard") {
      const today = new Date().toISOString().slice(0, 10);
      const profile = one(await sql.unsafe(`${PROFILE_SQL} where e.id = $1`, [myEmpId]));
      const sessions = rows(await sql`
        select * from public.hr_session
        where employee_id = ${myEmpId}
          and clock_in_at < (${today}::date + interval '1 day')
          and (clock_out_at is null or clock_out_at >= ${today}::date)
        order by clock_in_at
      `);
      let todaySeconds = 0;
      const nowMs = Date.now();
      for (const s of sessions) {
        const startMs = new Date(s.clockInAt as string).getTime();
        const stopMs = s.clockOutAt ? new Date(s.clockOutAt as string).getTime() : nowMs;
        todaySeconds += Math.max(0, Math.floor((stopMs - startMs) / 1000));
      }
      const goals = rows(await sql`select * from public.hr_goal where employee_id=${myEmpId} order by due_date`);
      const upcomingMeetings = rows(await sql`
        select m.* from public.hr_meeting m
        join public.hr_attendee a on m.id = a.meeting_id
        where a.employee_id = ${myEmpId} and m.starts_at >= CURRENT_TIMESTAMP
        order by m.starts_at
      `);
      const result: Record<string, unknown> = {
        date: today,
        role,
        permissions: buildPermissions(role),
        myStatus: { online: true, location: profile.location, clockStatus: profile.clockStatus },
        todaySeconds,
        sessions,
        goals,
        upcomingMeetings,
      };
      if (isHrOrAdmin) {
        const counts = (await sql`
          select
            (select count(*)::int from public.hr_leave where status='PENDING') as leave,
            (select count(*)::int from public.hr_sheet where status='PENDING') as timesheets,
            (select count(*)::int from public.hr_payroll where status='PENDING') as payroll,
            (select count(*)::int from public.hr_enrollment where status='COMPLETED') as training,
            (select count(*)::int from public.hr_employee where employment_status='ACTIVE') as employees
        `)[0];
        result.pending = {
          leave: counts.leave,
          timesheets: counts.timesheets,
          payroll: counts.payroll,
          training: counts.training,
        };
        result.employees = counts.employees;
        result.online = counts.employees;
        result.byLocation = rows(await sql`
          select location, count(*)::int as total
          from public.hr_employee where employment_status='ACTIVE' group by location
        `);
      }
      if (isAdmin) {
        const auditRow = (await sql`select count(*)::int as total from public.hr_audit`)[0];
        result.auditEvents = auditRow.total;
      }
      return Response.json(result, { headers: CORS_HEADERS });
    }

    // ADMIN-only Role & Permission Management
    if (method === "GET" && path === "/admin/roles") {
      requireAdmin();
      const counts = rows(await sql`
        select r.name as role, count(distinct ur.user_id)::int as users
        from public.hr_role r left join public.hr_user_role ur on ur.role_id=r.id
        where r.name in ('ADMIN','HR','EMPLOYEE')
        group by r.name order by r.name
      `);
      return Response.json({ roles: ["ADMIN", "HR", "EMPLOYEE"], counts }, { headers: CORS_HEADERS });
    }

    const rolePatch = path.match(/^\/admin\/users\/([0-9a-fA-F-]+)\/role$/);
    if (method === "PATCH" && rolePatch) {
      requireAdmin();
      const targetUserId = rolePatch[1];
      const existing = one(await sql`select id, clerk_user_id from public.hr_user where id=${targetUserId}`);
      const newRole = normalizeRole(reqChoice(body, "role", ["ADMIN", "HR", "EMPLOYEE", "HR_ADMIN"]));
      const currentRole = await getTargetRole(targetUserId);
      if (currentRole === "ADMIN" && newRole !== "ADMIN" && (await activeAdminCount()) <= 1) {
        throw new HttpError(409, "Cannot demote the last active ADMIN account");
      }
      await sql`delete from public.hr_user_role where user_id=${targetUserId}`;
      await sql`insert into public.hr_user_role select ${targetUserId}, id from public.hr_role where name=${newRole}`;
      await sql`update public.hr_user set updated_at=CURRENT_TIMESTAMP where id=${targetUserId}`;
      if (existing.clerkUserId && Deno.env.get("CLERK_SECRET_KEY")) {
        await clerkApi(`/users/${existing.clerkUserId}`, "PATCH", { public_metadata: { role: newRole } }).catch(() => {});
        await revokeClerkSessions(existing.clerkUserId as string);
      }
      await audit(userId, "user", targetUserId, `ROLE_${newRole}`);
      return Response.json({ userId: targetUserId, role: newRole }, { headers: CORS_HEADERS });
    }

    // Departments (POST is ADMIN-only)
    if (path === "/departments") {
      if (method === "GET") {
        return Response.json(rows(await sql`select * from public.hr_department order by name`), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        requireAdmin();
        const id = crypto.randomUUID();
        const name = reqText(body, "name");
        await sql`insert into public.hr_department (id, name) values (${id}, ${name})`;
        return Response.json(one(await sql`select * from public.hr_department where id=${id}`), { headers: CORS_HEADERS });
      }
    }

    // Employees (RBAC: ADMIN manages all roles; HR manages EMPLOYEE accounts only)
    if (path === "/employees") {
      requireHrOrAdmin();
      if (method === "GET") {
        return Response.json(rows(await sql.unsafe(`${PROFILE_SQL} order by e.full_name`)), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        const email = reqText(body, "email").toLowerCase();
        const password = reqText(body, "password");
        if (password.length < 8) throw new HttpError(400, "Password must be at least 8 characters");
        const assignedRole = "role" in body
          ? normalizeRole(reqChoice(body, "role", ["EMPLOYEE", "HR", "ADMIN", "HR_ADMIN"]))
          : "EMPLOYEE";
        if (!isAdmin && assignedRole !== "EMPLOYEE") {
          throw new HttpError(403, "Only ADMIN can provision ADMIN or HR accounts");
        }
        const fullName = reqText(body, "fullName");
        const employeeCode = reqText(body, "employeeCode");
        const departmentId = reqText(body, "departmentId");
        const hireDate = reqText(body, "hireDate");
        const position = optText(body, "position");
        const newUserId = crypto.randomUUID();
        const newEmpId = crypto.randomUUID();

        const nameParts = fullName.split(/\s+/);
        const clerkUser = await clerkApi("/users", "POST", {
          external_id: newUserId,
          email_address: [email],
          first_name: nameParts[0] || fullName,
          last_name: nameParts.slice(1).join(" ") || undefined,
          password,
          skip_password_checks: true,
          delete_self_enabled: false,
          create_organization_enabled: false,
          public_metadata: { role: assignedRole, employeeCode },
        });

        await sql`
          insert into public.hr_user (id, email, password_hash, status, clerk_user_id, display_name, created_at, updated_at)
          values (${newUserId}, ${email}, 'CLERK_MANAGED', 'ACTIVE', ${clerkUser.id}, ${fullName}, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
        `;
        await sql`insert into public.hr_user_role select ${newUserId}, id from public.hr_role where name=${assignedRole}`;
        await sql`
          insert into public.hr_employee (id, user_id, employee_code, full_name, department_id, employment_status, hire_date, position)
          values (${newEmpId}, ${newUserId}, ${employeeCode}, ${fullName}, ${departmentId}, 'ACTIVE', ${hireDate}, ${position})
        `;
        await audit(userId, "employee", newEmpId, "CREATED");
        return Response.json(one(await sql.unsafe(`${PROFILE_SQL} where e.id = $1`, [newEmpId])), { headers: CORS_HEADERS });
      }
    }

    const resetPwMatch = path.match(/^\/employees\/([0-9a-fA-F-]+)\/reset-password$/);
    if (method === "POST" && resetPwMatch) {
      requireHrOrAdmin();
      const targetId = resetPwMatch[1];
      const password = reqText(body, "password");
      if (password.length < 8) throw new HttpError(400, "Password must be at least 8 characters");
      const existing = one(await sql`select u.id as user_id, u.clerk_user_id from public.hr_employee e join public.hr_user u on u.id=e.user_id where e.id=${targetId}`);
      const targetRole = await getTargetRole(existing.userId as string);
      if (!isAdmin && targetRole !== "EMPLOYEE") {
        throw new HttpError(403, "HR cannot reset credentials for ADMIN or HR accounts");
      }
      if (!existing.clerkUserId) throw new HttpError(409, "Employee is not linked to a Clerk account");
      await clerkApi(`/users/${existing.clerkUserId}`, "PATCH", { password, skip_password_checks: true });
      await revokeClerkSessions(existing.clerkUserId as string);
      await sql`update public.hr_user set updated_at=CURRENT_TIMESTAMP where id=${existing.userId as string}`;
      await audit(userId, "employee", targetId, "PASSWORD_RESET");
      return Response.json({ status: "ok", employeeId: targetId }, { headers: CORS_HEADERS });
    }

    const empMatch = path.match(/^\/employees\/([0-9a-fA-F-]+)$/);
    if (empMatch) {
      const targetId = empMatch[1];
      if (method === "GET") {
        requireOwnerOrHr(targetId);
        return Response.json(one(await sql.unsafe(`${PROFILE_SQL} where e.id = $1`, [targetId])), { headers: CORS_HEADERS });
      }
      if (method === "DELETE") {
        requireAdmin();
        const existing = one(await sql`select u.id as user_id, u.clerk_user_id from public.hr_employee e join public.hr_user u on u.id=e.user_id where e.id=${targetId}`);
        const targetRole = await getTargetRole(existing.userId as string);
        if (targetRole === "ADMIN" && (existing.userId === userId || (await activeAdminCount()) <= 1)) {
          throw new HttpError(403, "Cannot deactivate the initial or last active ADMIN account");
        }
        await sql`update public.hr_employee set employment_status='TERMINATED' where id=${targetId}`;
        await sql`update public.hr_user set status='DISABLED', updated_at=CURRENT_TIMESTAMP where id=${existing.userId as string}`;
        if (existing.clerkUserId && Deno.env.get("CLERK_SECRET_KEY")) {
          await clerkApi(`/users/${existing.clerkUserId}/ban`, "POST").catch(() => {});
          await revokeClerkSessions(existing.clerkUserId as string);
        }
        await audit(userId, "employee", targetId, "DEACTIVATED");
        return Response.json({ status: "deactivated", employeeId: targetId }, { headers: CORS_HEADERS });
      }
      if (method === "PATCH") {
        requireHrOrAdmin();
        const existing = one(await sql`select u.id as user_id, u.clerk_user_id from public.hr_employee e join public.hr_user u on u.id=e.user_id where e.id=${targetId}`);
        const targetUserId = existing.userId as string;
        const clerkUid = existing.clerkUserId as string | null;
        const currentRole = await getTargetRole(targetUserId);

        if (!isAdmin) {
          if (currentRole !== "EMPLOYEE") {
            throw new HttpError(403, "HR cannot modify ADMIN or HR accounts");
          }
          if ("role" in body) {
            throw new HttpError(403, "Only ADMIN can manage roles and permissions");
          }
        }

        if ("fullName" in body) {
          const fn = reqText(body, "fullName");
          await sql`update public.hr_employee set full_name=${fn} where id=${targetId}`;
          await sql`update public.hr_user set display_name=${fn}, updated_at=CURRENT_TIMESTAMP where id=${targetUserId}`;
        }
        if ("email" in body) {
          const newEmail = reqText(body, "email").toLowerCase();
          await sql`update public.hr_user set email=${newEmail}, updated_at=CURRENT_TIMESTAMP where id=${targetUserId}`;
          if (clerkUid && Deno.env.get("CLERK_SECRET_KEY")) {
            await clerkApi("/email_addresses", "POST", { user_id: clerkUid, email_address: newEmail, verified: true, primary: true }).catch(() => {});
          }
        }
        if ("position" in body) await sql`update public.hr_employee set position=${optText(body, "position")} where id=${targetId}`;
        if ("departmentId" in body) await sql`update public.hr_employee set department_id=${reqText(body, "departmentId")} where id=${targetId}`;
        if (isAdmin && "role" in body) {
          const newRole = normalizeRole(reqChoice(body, "role", ["EMPLOYEE", "HR", "ADMIN", "HR_ADMIN"]));
          if (currentRole === "ADMIN" && newRole !== "ADMIN" && (await activeAdminCount()) <= 1) {
            throw new HttpError(409, "Cannot demote the last active ADMIN account");
          }
          await sql`delete from public.hr_user_role where user_id=${targetUserId}`;
          await sql`insert into public.hr_user_role select ${targetUserId}, id from public.hr_role where name=${newRole}`;
          await sql`update public.hr_user set updated_at=CURRENT_TIMESTAMP where id=${targetUserId}`;
          if (clerkUid && Deno.env.get("CLERK_SECRET_KEY")) {
            await clerkApi(`/users/${clerkUid}`, "PATCH", { public_metadata: { role: newRole } }).catch(() => {});
            await revokeClerkSessions(clerkUid);
          }
        }
        if ("employmentStatus" in body) {
          const st = reqChoice(body, "employmentStatus", ["ACTIVE", "INACTIVE", "TERMINATED"]);
          if (currentRole === "ADMIN" && st !== "ACTIVE" && (await activeAdminCount()) <= 1) {
            throw new HttpError(409, "Cannot deactivate the last active ADMIN account");
          }
          await sql`update public.hr_employee set employment_status=${st} where id=${targetId}`;
          await sql`update public.hr_user set status=${st === "ACTIVE" ? "ACTIVE" : "DISABLED"}, updated_at=CURRENT_TIMESTAMP where id=${targetUserId}`;
          if (clerkUid && Deno.env.get("CLERK_SECRET_KEY")) {
            if (st !== "ACTIVE") {
              await clerkApi(`/users/${clerkUid}/ban`, "POST").catch(() => {});
              await revokeClerkSessions(clerkUid);
            } else {
              await clerkApi(`/users/${clerkUid}/unban`, "POST").catch(() => {});
            }
          }
        }
        await audit(userId, "employee", targetId, "PROFILE_UPDATED");
        return Response.json(one(await sql.unsafe(`${PROFILE_SQL} where e.id = $1`, [targetId])), { headers: CORS_HEADERS });
      }
    }

    // Time Sessions
    if (method === "GET" && path === "/time-sessions") {
      const targetEmp = isHrOrAdmin ? (url.searchParams.get("employeeId") || null) : myEmpId;
      const list = targetEmp
        ? await sql`select * from public.hr_session where employee_id=${targetEmp} order by clock_in_at desc`
        : await sql`select * from public.hr_session order by clock_in_at desc`;
      return Response.json(rows(list), { headers: CORS_HEADERS });
    }

    if (method === "POST" && path === "/time-sessions/clock-in") {
      const open = await sql`select id from public.hr_session where employee_id=${myEmpId} and clock_out_at is null`;
      if (open.length) throw new HttpError(409, "Already clocked in");
      const emp = one(await sql`select location from public.hr_employee where id=${myEmpId}`);
      let location = emp.location as string;
      if (body && "location" in body) {
        location = reqChoice(body, "location", ["REMOTE", "ONSITE"]);
        await sql`update public.hr_employee set location=${location} where id=${myEmpId}`;
      }
      const id = crypto.randomUUID();
      await sql`
        insert into public.hr_session (id, employee_id, clock_in_at, location, status)
        values (${id}, ${myEmpId}, CURRENT_TIMESTAMP, ${location}, 'OPEN')
      `;
      return Response.json(one(await sql`select * from public.hr_session where id=${id}`), { headers: CORS_HEADERS });
    }

    const clockOutMatch = path.match(/^\/time-sessions\/([0-9a-fA-F-]+)\/clock-out$/);
    if (method === "POST" && clockOutMatch) {
      const sid = clockOutMatch[1];
      const sess = one(await sql`select * from public.hr_session where id=${sid}`);
      requireOwnerOrHr(sess.employeeId);
      if (sess.status !== "OPEN") throw new HttpError(409, "Session already closed");
      await sql`update public.hr_session set status='CLOSED', clock_out_at=CURRENT_TIMESTAMP where id=${sid}`;
      return Response.json(one(await sql`select * from public.hr_session where id=${sid}`), { headers: CORS_HEADERS });
    }

    // Timesheets & Report
    if (method === "GET" && path === "/timesheets/report") {
      const from = url.searchParams.get("from") || new Date().toISOString().slice(0, 10);
      const to = url.searchParams.get("to") || from;
      const targetEmp = isHrOrAdmin ? (url.searchParams.get("employeeId") || null) : myEmpId;
      const raw = targetEmp
        ? await sql`
            select w.*, e.full_name, coalesce(t.status, 'UNSUBMITTED') as approval_status
            from public.hr_session w join public.hr_employee e on e.id=w.employee_id
            left join public.hr_sheet t on t.id=w.timesheet_id
            where w.clock_in_at >= ${from}::date and w.clock_in_at < (${to}::date + interval '1 day')
              and w.employee_id = ${targetEmp}
            order by w.clock_in_at
          `
        : await sql`
            select w.*, e.full_name, coalesce(t.status, 'UNSUBMITTED') as approval_status
            from public.hr_session w join public.hr_employee e on e.id=w.employee_id
            left join public.hr_sheet t on t.id=w.timesheet_id
            where w.clock_in_at >= ${from}::date and w.clock_in_at < (${to}::date + interval '1 day')
            order by w.clock_in_at
          `;
      const records = rows(raw);
      const days = new Set<string>();
      let closedSec = 0, approvedSec = 0, pendingSec = 0;
      for (const r of records) {
        if (!r.clockOutAt) {
          r.hours = null;
          continue;
        }
        const dur = Math.max(0, (new Date(r.clockOutAt as string).getTime() - new Date(r.clockInAt as string).getTime()) / 1000);
        r.hours = Number((dur / 3600).toFixed(4));
        days.add(String(r.clockInAt).slice(0, 10));
        closedSec += dur;
        if (r.approvalStatus === "APPROVED") approvedSec += dur;
        if (r.approvalStatus === "PENDING") pendingSec += dur;
      }
      return Response.json({
        records,
        totalHours: Number((closedSec / 3600).toFixed(4)),
        approvedHours: Number((approvedSec / 3600).toFixed(4)),
        pendingHours: Number((pendingSec / 3600).toFixed(4)),
        averageHoursPerDay: Number((closedSec / (3600 * Math.max(1, days.size))).toFixed(4)),
      }, { headers: CORS_HEADERS });
    }

    if (path === "/timesheets") {
      if (method === "GET") {
        const list = isHrOrAdmin
          ? await sql`select * from public.hr_sheet order by start_period desc`
          : await sql`select * from public.hr_sheet where employee_id=${myEmpId} order by start_period desc`;
        return Response.json(rows(list), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        const startPeriod = reqText(body, "startPeriod");
        const endPeriod = reqText(body, "endPeriod");
        if (endPeriod < startPeriod) throw new HttpError(400, "Invalid period");
        const sessions = rows(await sql`
          select * from public.hr_session
          where employee_id=${myEmpId} and timesheet_id is null
            and clock_in_at >= ${startPeriod}::date and clock_in_at < (${endPeriod}::date + interval '1 day')
        `);
        if (!sessions.length) throw new HttpError(409, "No unsubmitted sessions in this period");
        let totalHours = 0;
        for (const s of sessions) {
          if (!s.clockOutAt) throw new HttpError(409, "Clock out before submitting timesheet");
          totalHours += Math.max(0, (new Date(s.clockOutAt as string).getTime() - new Date(s.clockInAt as string).getTime()) / 3600000);
        }
        const reg = Number(Math.min(8 * sessions.length, totalHours).toFixed(4));
        const ot = Number(Math.max(0, totalHours - reg).toFixed(4));
        const sheetId = crypto.randomUUID();
        await sql`
          insert into public.hr_sheet (id, employee_id, start_period, end_period, total_regular_hours, overtime_hours, status)
          values (${sheetId}, ${myEmpId}, ${startPeriod}, ${endPeriod}, ${reg}, ${ot}, 'PENDING')
        `;
        for (const s of sessions) {
          await sql`update public.hr_session set timesheet_id=${sheetId} where id=${s.id as string}`;
        }
        return Response.json(one(await sql`select * from public.hr_sheet where id=${sheetId}`), { headers: CORS_HEADERS });
      }
    }

    const sheetDecision = path.match(/^\/timesheets\/([0-9a-fA-F-]+)\/(approve|reject)$/);
    if (method === "POST" && sheetDecision) {
      requireHrOrAdmin();
      const [_, id, decision] = sheetDecision;
      const sheet = one(await sql`select * from public.hr_sheet where id=${id}`);
      if (sheet.status !== "PENDING") throw new HttpError(409, "Timesheet already reviewed");
      const next = decision === "approve" ? "APPROVED" : "REJECTED";
      await sql`update public.hr_sheet set status=${next} where id=${id}`;
      if (decision === "reject") await sql`update public.hr_session set timesheet_id=null where timesheet_id=${id}`;
      await sql`insert into public.hr_approval values (${crypto.randomUUID()}, 'sheet', ${id}, ${next}, ${userId}, CURRENT_TIMESTAMP)`;
      await audit(userId, "sheet", id, next);
      return Response.json(one(await sql`select * from public.hr_sheet where id=${id}`), { headers: CORS_HEADERS });
    }

    const sheetExport = path.match(/^\/timesheets\/([0-9a-fA-F-]+)\/export$/);
    if (method === "GET" && sheetExport) {
      const id = sheetExport[1];
      const sheet = one(await sql`select * from public.hr_sheet where id=${id}`);
      requireOwnerOrHr(sheet.employeeId);
      const sess = rows(await sql`select * from public.hr_session where timesheet_id=${id} order by clock_in_at`);
      const csv = ["clockInAt,clockOutAt,location", ...sess.map((r) => `${r.clockInAt},${r.clockOutAt},${r.location}`)].join("\r\n");
      return new Response(csv, {
        headers: { ...CORS_HEADERS, "Content-Type": "text/csv", "Content-Disposition": `attachment; filename=timesheet-${id}.csv` },
      });
    }

    // Week-Off Exchange Requests (separate from ordinary leave)
    if (path.startsWith("/week-off-exchanges")) {
      const res = await handleWeekOffExchange(
        { sql, userId, myEmpId, isHrOrAdmin, corsHeaders: CORS_HEADERS },
        method,
        path,
        body,
      );
      if (res) return res;
    }

    // Work-From-Home (WFH) Requests (partial-day & full-day)
    if (path.startsWith("/wfh-requests")) {
      const res = await handleWfhRequest(
        { sql, userId, myEmpId, isHrOrAdmin, corsHeaders: CORS_HEADERS },
        method,
        path,
        body,
      );
      if (res) return res;
    }

    // Leave Requests
    if (path === "/leave-requests" || path === "/leave-requests/all") {
      if (method === "GET") {
        if (path.endsWith("/all")) {
          requireHrOrAdmin();
          return Response.json(rows(await sql`
            select l.*, e.full_name as employee from public.hr_leave l
            join public.hr_employee e on e.id=l.employee_id order by l.submitted_at desc
          `), { headers: CORS_HEADERS });
        }
        return Response.json(rows(await sql`select * from public.hr_leave where employee_id=${myEmpId} order by submitted_at desc`), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        const type = reqText(body, "type");
        const startDate = reqText(body, "startDate");
        const endDate = reqText(body, "endDate");
        if (endDate < startDate) throw new HttpError(400, "Invalid date range");
        const overlap = await sql`
          select id from public.hr_leave
          where employee_id=${myEmpId} and status in ('PENDING','APPROVED')
            and start_date <= ${endDate}::date and end_date >= ${startDate}::date
        `;
        if (overlap.length) throw new HttpError(409, "Leave dates overlap with an existing request");
        const id = crypto.randomUUID();
        await sql`
          insert into public.hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at)
          values (${id}, ${myEmpId}, ${type}, ${startDate}, ${endDate}, ${optText(body, "reason")}, 'PENDING', CURRENT_TIMESTAMP)
        `;
        await audit(userId, "leave", id, "SUBMITTED");
        return Response.json(one(await sql`select * from public.hr_leave where id=${id}`), { headers: CORS_HEADERS });
      }
    }

    const leaveAction = path.match(/^\/leave-requests\/([0-9a-fA-F-]+)\/(cancel|approve|reject)$/);
    if (method === "POST" && leaveAction) {
      const [_, id, action] = leaveAction;
      const lv = one(await sql`select * from public.hr_leave where id=${id}`);
      if (lv.status !== "PENDING") throw new HttpError(409, "Leave request already processed");
      if (action === "cancel") {
        requireOwnerOrHr(lv.employeeId);
        await sql`update public.hr_leave set status='CANCELLED' where id=${id}`;
        await audit(userId, "leave", id, "CANCELLED");
      } else {
        requireHrOrAdmin();
        const next = action === "approve" ? "APPROVED" : "REJECTED";
        await sql`update public.hr_leave set status=${next} where id=${id}`;
        await sql`insert into public.hr_approval values (${crypto.randomUUID()}, 'leave', ${id}, ${next}, ${userId}, CURRENT_TIMESTAMP)`;
        await audit(userId, "leave", id, next);
      }
      return Response.json(one(await sql`select * from public.hr_leave where id=${id}`), { headers: CORS_HEADERS });
    }

    // Payroll (View: HR/ADMIN; Calculate & Approve: ADMIN-only)
    if (path === "/payroll-records") {
      if (method === "GET") {
        const q = `
          select p.*, e.full_name as employee_name, s.start_period, s.end_period, s.status as timesheet_status,
            (select count(*)::int from public.hr_session w where w.timesheet_id=s.id) as clock_ins,
            (select count(w.clock_out_at)::int from public.hr_session w where w.timesheet_id=s.id) as clock_outs
          from public.hr_payroll p
          join public.hr_sheet s on s.id=p.timesheet_id
          join public.hr_employee e on e.id=p.employee_id
        `;
        const list = isHrOrAdmin
          ? await sql.unsafe(`${q} order by s.start_period desc`)
          : await sql.unsafe(`${q} where p.employee_id = $1 order by s.start_period desc`, [myEmpId]);
        return Response.json(rows(list), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        requireAdmin();
        const timesheetId = reqText(body, "timesheetId");
        const sheet = one(await sql`select * from public.hr_sheet where id=${timesheetId}`);
        if (sheet.status !== "APPROVED") throw new HttpError(409, "Approve the timesheet first");
        const regHours = Number(sheet.totalRegularHours);
        const otHours = Number(sheet.overtimeHours);
        const regRate = reqNumber(body, "regularRate", 0, 2147483647);
        const otRate = reqNumber(body, "overtimeRate", 0, 2147483647);
        const gross = Math.round(regHours * regRate + otHours * otRate);
        const deductions = reqNumber(body, "deductions", 0, gross);
        const currency = reqText(body, "currency").toUpperCase();
        const id = crypto.randomUUID();
        await sql`
          insert into public.hr_payroll (id, timesheet_id, employee_id, regular_hours, overtime_hours, regular_rate, overtime_rate, gross_pay, deductions, net_pay, currency, status)
          values (${id}, ${timesheetId}, ${sheet.employeeId as string}, ${regHours}, ${otHours}, ${regRate}, ${otRate}, ${gross}, ${deductions}, ${gross - deductions}, ${currency}, 'PENDING')
        `;
        await audit(userId, "payroll", id, "CALCULATED");
        return Response.json(one(await sql`select * from public.hr_payroll where id=${id}`), { headers: CORS_HEADERS });
      }
    }

    const payApprove = path.match(/^\/payroll-records\/([0-9a-fA-F-]+)\/approve$/);
    if (method === "POST" && payApprove) {
      requireAdmin();
      const id = payApprove[1];
      const p = one(await sql`select * from public.hr_payroll where id=${id}`);
      if (p.status !== "PENDING") throw new HttpError(409, "Payroll already approved");
      await sql`update public.hr_payroll set status='APPROVED' where id=${id}`;
      await sql`insert into public.hr_approval values (${crypto.randomUUID()}, 'payroll', ${id}, 'APPROVED', ${userId}, CURRENT_TIMESTAMP)`;
      await audit(userId, "payroll", id, "APPROVED");
      return Response.json(one(await sql`select * from public.hr_payroll where id=${id}`), { headers: CORS_HEADERS });
    }

    // Goals
    if (path === "/goals") {
      if (method === "GET") {
        const list = isHrOrAdmin
          ? await sql`select * from public.hr_goal order by due_date`
          : await sql`select * from public.hr_goal where employee_id=${myEmpId} order by due_date`;
        return Response.json(rows(list), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        const owner = body.employeeId ? reqText(body, "employeeId") : myEmpId;
        requireOwnerOrHr(owner);
        const id = crypto.randomUUID();
        await sql`
          insert into public.hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)
          values (${id}, ${owner}, ${reqText(body, "title")}, ${optText(body, "description")}, ${reqChoice(body, "priority", ["LOW", "MEDIUM", "HIGH"])}, 0, ${reqText(body, "dueDate")})
        `;
        return Response.json(one(await sql`select * from public.hr_goal where id=${id}`), { headers: CORS_HEADERS });
      }
    }

    const goalPatch = path.match(/^\/goals\/([0-9a-fA-F-]+)$/);
    if (method === "PATCH" && goalPatch) {
      const id = goalPatch[1];
      const goal = one(await sql`select * from public.hr_goal where id=${id}`);
      requireOwnerOrHr(goal.employeeId);
      const pct = reqNumber(body, "progressPercent", 0, 100);
      await sql`update public.hr_goal set progress_percent=${pct} where id=${id}`;
      return Response.json(one(await sql`select * from public.hr_goal where id=${id}`), { headers: CORS_HEADERS });
    }

    // Training
    if (path === "/training-modules") {
      if (method === "GET") {
        return Response.json(rows(await sql`
          select m.*, coalesce((
            select round(100.0 * sum(case when e.status in ('COMPLETED','APPROVED') then 1 else 0 end) / nullif(count(*),0), 1)
            from public.hr_enrollment e where e.module_id = m.id
          ), 0)::float as completion_rate
          from public.hr_module m order by m.title
        `), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        requireHrOrAdmin();
        const id = crypto.randomUUID();
        await sql`
          insert into public.hr_module (id, title, description, duration_minutes, mandatory)
          values (${id}, ${reqText(body, "title")}, ${optText(body, "description")}, ${reqNumber(body, "durationMinutes", 1, 100000)}, ${Boolean(body.mandatory)})
        `;
        return Response.json(one(await sql`select * from public.hr_module where id=${id}`), { headers: CORS_HEADERS });
      }
    }

    const enrollMatch = path.match(/^\/training-modules\/([0-9a-fA-F-]+)\/enroll$/);
    if (method === "POST" && enrollMatch) {
      const moduleId = enrollMatch[1];
      one(await sql`select id from public.hr_module where id=${moduleId}`);
      const owner = body?.employeeId ? reqText(body, "employeeId") : myEmpId;
      requireOwnerOrHr(owner);
      const id = crypto.randomUUID();
      await sql`
        insert into public.hr_enrollment (id, employee_id, module_id, status, completion_percent)
        values (${id}, ${owner}, ${moduleId}, 'ASSIGNED', 0)
      `;
      return Response.json(one(await sql`select * from public.hr_enrollment where id=${id}`), { headers: CORS_HEADERS });
    }

    if (method === "GET" && path === "/training-enrollments") {
      const list = isHrOrAdmin
        ? await sql`select * from public.hr_enrollment`
        : await sql`select * from public.hr_enrollment where employee_id=${myEmpId}`;
      return Response.json(rows(list), { headers: CORS_HEADERS });
    }

    const trainAction = path.match(/^\/training-enrollments\/([0-9a-fA-F-]+)\/(start|complete|approve)$/);
    if (method === "POST" && trainAction) {
      const [_, id, act] = trainAction;
      const enr = one(await sql`select * from public.hr_enrollment where id=${id}`);
      if (act === "start") {
        requireOwnerOrHr(enr.employeeId);
        await sql`update public.hr_enrollment set status='IN_PROGRESS' where id=${id}`;
      } else if (act === "complete") {
        requireOwnerOrHr(enr.employeeId);
        await sql`update public.hr_enrollment set status='COMPLETED', completion_percent=100, completed_at=CURRENT_TIMESTAMP where id=${id}`;
      } else {
        requireHrOrAdmin();
        await sql`update public.hr_enrollment set status='APPROVED' where id=${id}`;
        await sql`insert into public.hr_approval values (${crypto.randomUUID()}, 'enrollment', ${id}, 'APPROVED', ${userId}, CURRENT_TIMESTAMP)`;
        await audit(userId, "enrollment", id, "APPROVED");
      }
      return Response.json(one(await sql`select * from public.hr_enrollment where id=${id}`), { headers: CORS_HEADERS });
    }

    // Meetings & Calendar (Office hours = system settings = ADMIN-only)
    if (path === "/meetings") {
      if (method === "GET") {
        const list = rows(
          isHrOrAdmin
            ? await sql`select * from public.hr_meeting order by starts_at`
            : await sql`select m.* from public.hr_meeting m join public.hr_attendee a on m.id=a.meeting_id where a.employee_id=${myEmpId} order by m.starts_at`,
        );
        for (const m of list) {
          m.attendees = rows(await sql`
            select e.id, e.full_name from public.hr_employee e
            join public.hr_attendee a on e.id=a.employee_id where a.meeting_id=${m.id as string}
          `);
        }
        return Response.json(list, { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        requireHrOrAdmin();
        const id = crypto.randomUUID();
        const joinUrl = reqText(body, "joinUrl");
        if (!joinUrl.startsWith("https://")) throw new HttpError(400, "joinUrl must use https://");
        await sql`
          insert into public.hr_meeting (id, title, starts_at, duration_minutes, join_url)
          values (${id}, ${reqText(body, "title")}, ${reqText(body, "startsAt")}, ${reqNumber(body, "durationMinutes", 1, 1440)}, ${joinUrl})
        `;
        const attendees = new Set<string>([myEmpId, ...((Array.isArray(body.attendeeIds) ? body.attendeeIds : []).map(String))]);
        for (const aid of attendees) {
          await sql`insert into public.hr_attendee (meeting_id, employee_id) values (${id}, ${aid}) on conflict do nothing`;
        }
        return Response.json(one(await sql`select * from public.hr_meeting where id=${id}`), { headers: CORS_HEADERS });
      }
    }

    const joinMatch = path.match(/^\/meetings\/([0-9a-fA-F-]+)\/join$/);
    if (method === "GET" && joinMatch) {
      const id = joinMatch[1];
      const m = one(await sql`select join_url from public.hr_meeting where id=${id}`);
      if (!isHrOrAdmin) {
        const inv = await sql`select 1 from public.hr_attendee where meeting_id=${id} and employee_id=${myEmpId}`;
        if (!inv.length) throw new HttpError(403, "Not invited to this meeting");
      }
      return Response.json(m, { headers: CORS_HEADERS });
    }

    if (method === "GET" && path === "/calendar") {
      const officeHours = rows(await sql`select * from public.hr_office_hours order by weekday`);
      const events = rows(await sql`select * from public.hr_calendar order by starts_at`);
      const meetings = rows(
        isHrOrAdmin
          ? await sql`select * from public.hr_meeting order by starts_at`
          : await sql`select m.* from public.hr_meeting m join public.hr_attendee a on m.id=a.meeting_id where a.employee_id=${myEmpId} order by m.starts_at`,
      );
      return Response.json({ officeHours, events, meetings }, { headers: CORS_HEADERS });
    }

    if (method === "POST" && path === "/calendar/office-hours") {
      requireAdmin();
      const weekday = reqNumber(body, "weekday", 1, 7);
      const closed = Boolean(body.closed);
      const opensAt = closed ? null : reqText(body, "opensAt");
      const closesAt = closed ? null : reqText(body, "closesAt");
      await sql`delete from public.hr_office_hours where weekday=${weekday}`;
      await sql`insert into public.hr_office_hours (weekday, closed, opens_at, closes_at) values (${weekday}, ${closed}, ${opensAt}, ${closesAt})`;
      return Response.json(one(await sql`select * from public.hr_office_hours where weekday=${weekday}`), { headers: CORS_HEADERS });
    }

    if (method === "POST" && path === "/calendar/events") {
      requireHrOrAdmin();
      const id = crypto.randomUUID();
      await sql`
        insert into public.hr_calendar (id, title, kind, starts_at, ends_at, location)
        values (${id}, ${reqText(body, "title")}, ${reqChoice(body, "kind", ["HOLIDAY", "EVENT"])}, ${reqText(body, "startsAt")}, ${reqText(body, "endsAt")}, ${optText(body, "location")})
      `;
      return Response.json(one(await sql`select * from public.hr_calendar where id=${id}`), { headers: CORS_HEADERS });
    }

    // Recruitment
    if (path === "/job-postings") {
      requireHrOrAdmin();
      if (method === "GET") {
        return Response.json(rows(await sql`
          select j.*, (select count(*)::int from public.hr_application a where a.job_id=j.id) as application_count
          from public.hr_job j order by j.title
        `), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        const status = body.status ? reqChoice(body, "status", ["DRAFT", "PUBLISHED"]) : "PUBLISHED";
        const id = crypto.randomUUID();
        await sql`
          insert into public.hr_job (id, title, description, status, published_at)
          values (${id}, ${reqText(body, "title")}, ${optText(body, "description")}, ${status}, ${status === "PUBLISHED" ? new Date().toISOString() : null})
        `;
        return Response.json(one(await sql`select * from public.hr_job where id=${id}`), { headers: CORS_HEADERS });
      }
    }

    const jobAction = path.match(/^\/job-postings\/([0-9a-fA-F-]+)\/(publish|close)$/);
    if (method === "POST" && jobAction) {
      requireHrOrAdmin();
      const [_, id, act] = jobAction;
      const next = act === "publish" ? "PUBLISHED" : "CLOSED";
      await sql`update public.hr_job set status=${next}, published_at=coalesce(published_at, CURRENT_TIMESTAMP) where id=${id}`;
      return Response.json(one(await sql`select * from public.hr_job where id=${id}`), { headers: CORS_HEADERS });
    }

    if (path === "/applications") {
      requireHrOrAdmin();
      if (method === "GET") {
        return Response.json(rows(await sql`select * from public.hr_application order by candidate_name`), { headers: CORS_HEADERS });
      }
      if (method === "POST") {
        const jobId = reqText(body, "jobId");
        const job = one(await sql`select status from public.hr_job where id=${jobId}`);
        if (job.status !== "PUBLISHED") throw new HttpError(409, "Job is not open for applications");
        const id = crypto.randomUUID();
        await sql`
          insert into public.hr_application (id, job_id, candidate_name, email, stage)
          values (${id}, ${jobId}, ${reqText(body, "candidateName")}, ${reqText(body, "email").toLowerCase()}, 'APPLIED')
        `;
        return Response.json(one(await sql`select * from public.hr_application where id=${id}`), { headers: CORS_HEADERS });
      }
    }

    const appPatch = path.match(/^\/applications\/([0-9a-fA-F-]+)$/);
    if (method === "PATCH" && appPatch) {
      requireHrOrAdmin();
      const id = appPatch[1];
      one(await sql`select id from public.hr_application where id=${id}`);
      const stage = reqChoice(body, "stage", ["IN_REVIEW", "INTERVIEW", "OFFERED", "HIRED", "REJECTED"]);
      await sql`update public.hr_application set stage=${stage} where id=${id}`;
      await audit(userId, "application", id, stage);
      return Response.json(one(await sql`select * from public.hr_application where id=${id}`), { headers: CORS_HEADERS });
    }

    // Approvals (HR/ADMIN) & Audit Log (ADMIN-only)
    if (method === "GET" && path === "/approvals") {
      requireHrOrAdmin();
      return Response.json(rows(await sql`select * from public.hr_approval order by actioned_at desc`), { headers: CORS_HEADERS });
    }
    if (method === "GET" && path === "/audit-events") {
      requireAdmin();
      return Response.json(rows(await sql`select * from public.hr_audit order by created_at desc`), { headers: CORS_HEADERS });
    }

    throw new HttpError(404, `Route not found: ${method} ${path}`);
  } catch (err: unknown) {
    if (err instanceof HttpError) {
      return Response.json({ message: err.message }, { status: err.status, headers: CORS_HEADERS });
    }
    const msg = err instanceof Error ? err.message : "Internal server error";
    const isConflict = /unique|duplicate|foreign key|check constraint/i.test(msg);
    return Response.json({ message: msg }, { status: isConflict ? 409 : 500, headers: CORS_HEADERS });
  }
});
