// Kanishk HRM — Supabase Edge Function Parity Handler: Partial-Day & Full-Day WFH Requests
// Mirrors src/main/java/com/kanishk/hrm/WfhRequest.java.
// Requires supabase/migrations/20261213_wfh_requests.sql to be applied before deployment.

export interface WfhRequestCtx {
  // deno-lint-ignore no-explicit-any
  sql: any;
  userId: string;
  myEmpId: string;
  isHrOrAdmin: boolean;
  corsHeaders: Record<string, string>;
  businessZone?: string; // defaults to HRM_ZONE env or Asia/Kolkata
  now?: () => Date;      // optional server clock override for testing
}

const ENTITY_TYPE = "wfh_request";
const MIN_PARTIAL_ADVANCE_MS = 48 * 60 * 60 * 1000;
const MAX_TEXT_LENGTH = 2000;
const ISO_DATE_RE = /^\d{4}-\d{2}-\d{2}$/;
const ISO_TIME_RE = /^([01]\d|2[0-3]):([0-5]\d)(?::([0-5]\d))?$/;
const UUID_RE = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;

function assertUuid(id: string): string {
  if (!UUID_RE.test(id)) throw { status: 400, message: "Invalid request ID format." };
  return id;
}

function parseOptionalNote(body: Record<string, unknown>): string | null {
  const raw = body.decisionNote;
  if (raw == null) return null;
  if (typeof raw !== "string") throw { status: 400, message: "decisionNote must be a string." };
  const trimmed = raw.trim();
  if (trimmed.length > MAX_TEXT_LENGTH) throw { status: 400, message: "Decision note must be 2000 characters or fewer." };
  return trimmed || null;
}

/**
 * Computes the UTC epoch ms for `isoDate` + `isoTime` in an IANA timezone
 * without external dependencies (uses Intl.DateTimeFormat).
 */
export function zonedDateTimeMs(isoDate: string, isoTime: string, timeZone: string): number {
  const [y, m, d] = isoDate.split("-").map(Number);
  const [hh, mm, ss = 0] = isoTime.split(":").map(Number);
  const utcGuess = Date.UTC(y, m - 1, d, hh, mm, ss);
  const fmt = new Intl.DateTimeFormat("en-US", {
    timeZone,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
  });
  const parts = Object.fromEntries(fmt.formatToParts(new Date(utcGuess)).map((p) => [p.type, Number(p.value)]));
  const asUtc = Date.UTC(parts.year, parts.month - 1, parts.day, parts.hour, parts.minute, parts.second);
  const offsetMs = asUtc - utcGuess;
  return utcGuess - offsetMs;
}

function normalizeTimeHm(v: unknown): string | null {
  if (v == null) return null;
  const s = String(v).trim();
  const match = s.match(ISO_TIME_RE);
  if (!match) return s.slice(0, 5);
  return `${match[1]}:${match[2]}`;
}

function toCamelRow(row: Record<string, unknown>, businessZone: string): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(row)) {
    const camel = k.toLowerCase().replace(/_([a-z])/g, (_, c) => c.toUpperCase());
    if (v instanceof Date) {
      out[camel] = camel === "workDate" ? v.toISOString().slice(0, 10) : v.toISOString();
    } else if (typeof v === "string" && camel === "workDate" && v.includes("T")) {
      out[camel] = v.slice(0, 10);
    } else {
      out[camel] = v;
    }
  }
  out.startTime = normalizeTimeHm(out.startTime);
  out.endTime = normalizeTimeHm(out.endTime);
  const isPartial = out.requestType === "PARTIAL_DAY";
  out.advanceNoticePolicy = isPartial
    ? "PROVISIONAL_48H_PARTIAL_START"
    : "UNCONFIRMED_FULL_DAY_DEADLINE";
  out.attendanceEnforcementActive = false;
  out.businessZone = businessZone;
  return out;
}

function parseIsoDate(body: Record<string, unknown>, key: string): string {
  const raw = typeof body[key] === "string" ? (body[key] as string).trim() : "";
  if (!ISO_DATE_RE.test(raw)) throw { status: 400, message: `Invalid date field: ${key}` };
  const [y, m, d] = raw.split("-").map(Number);
  const check = new Date(Date.UTC(y, m - 1, d));
  if (check.getUTCFullYear() !== y || check.getUTCMonth() + 1 !== m || check.getUTCDate() !== d) {
    throw { status: 400, message: `Invalid calendar date: ${key}` };
  }
  return raw;
}

function parseIsoTime(body: Record<string, unknown>, key: string): string {
  const raw = typeof body[key] === "string" ? (body[key] as string).trim() : "";
  const match = raw.match(ISO_TIME_RE);
  if (!match) throw { status: 400, message: `Invalid time format for ${key} (expected HH:mm).` };
  return `${match[1]}:${match[2]}:${match[3] || "00"}`;
}

export async function handleWfhRequest(
  ctx: WfhRequestCtx,
  method: string,
  path: string,
  body: Record<string, unknown>,
): Promise<Response | null> {
  if (!path.startsWith("/wfh-requests")) return null;

  const zone = ctx.businessZone || (typeof Deno !== "undefined" ? Deno.env.get("HRM_ZONE") : undefined) || "Asia/Kolkata";
  const nowDate = () => (ctx.now ? ctx.now() : new Date());
  const json = (data: unknown, status = 200) => Response.json(data, { status, headers: ctx.corsHeaders });
  const safeBody: Record<string, unknown> = (body && typeof body === "object" && !Array.isArray(body)) ? body : {};

  try {
    // GET /wfh-requests (employee's own)
    if (method === "GET" && path === "/wfh-requests") {
      const list = await ctx.sql`
        select w.*, coalesce(u.display_name, u.email) as reviewer_name
        from public.hr_wfh_request w
        left join public.hr_user u on u.id = w.reviewer_id
        where w.employee_id = ${ctx.myEmpId}::uuid
        order by w.submitted_at desc
      `;
      return json(list.map((r: Record<string, unknown>) => toCamelRow(r, zone)));
    }

    // GET /wfh-requests/all (HR/ADMIN only)
    if (method === "GET" && path === "/wfh-requests/all") {
      if (!ctx.isHrOrAdmin) return json({ message: "HR or ADMIN access required" }, 403);
      const list = await ctx.sql`
        select w.*, e.full_name as employee, e.employee_code, d.name as department,
               coalesce(u.display_name, u.email) as reviewer_name
        from public.hr_wfh_request w
        join public.hr_employee e on e.id = w.employee_id
        join public.hr_department d on d.id = e.department_id
        left join public.hr_user u on u.id = w.reviewer_id
        order by w.submitted_at desc
      `;
      return json(list.map((r: Record<string, unknown>) => toCamelRow(r, zone)));
    }

    // POST /wfh-requests (employee submits own partial-day or full-day WFH request)
    if (method === "POST" && path === "/wfh-requests") {
      const rawType = typeof safeBody.requestType === "string" ? safeBody.requestType.trim().toUpperCase() : "";
      if (rawType !== "PARTIAL_DAY" && rawType !== "FULL_DAY") {
        return json({ message: "requestType must be PARTIAL_DAY or FULL_DAY." }, 400);
      }
      const workDate = parseIsoDate(safeBody, "workDate");
      const reason = typeof safeBody.reason === "string" ? safeBody.reason.trim() : "";
      if (!reason) return json({ message: "Reason is required." }, 400);
      if (reason.length > MAX_TEXT_LENGTH) return json({ message: "Reason must be 2000 characters or fewer." }, 400);

      let startTime: string | null = null;
      let endTime: string | null = null;
      const now = nowDate();

      if (rawType === "PARTIAL_DAY") {
        startTime = parseIsoTime(safeBody, "startTime");
        endTime = parseIsoTime(safeBody, "endTime");
        if (endTime <= startTime) {
          return json({ message: "Partial-day WFH end time must be after start time." }, 400);
        }
        const requestedStartMs = zonedDateTimeMs(workDate, startTime, zone);
        if (requestedStartMs - now.getTime() < MIN_PARTIAL_ADVANCE_MS) {
          return json({
            message: `Partial-day WFH requests require at least 48 hours' advance notice before the requested remote start (${workDate} ${startTime.slice(0, 5)} ${zone}).`,
          }, 400);
        }
      } else {
        const hasStart = safeBody.startTime != null && (typeof safeBody.startTime !== "string" || safeBody.startTime.trim().length > 0);
        const hasEnd = safeBody.endTime != null && (typeof safeBody.endTime !== "string" || safeBody.endTime.trim().length > 0);
        if (hasStart || hasEnd) {
          return json({ message: "Full-day WFH requests must not include startTime or endTime." }, 400);
        }
      }

      // deno-lint-ignore no-explicit-any
      const created = await ctx.sql.begin(async (tx: any) => {
        await tx`select id from public.hr_employee where id = ${ctx.myEmpId}::uuid for update`;

        const existingOnDate = await tx`
          select id, request_type, start_time, end_time
          from public.hr_wfh_request
          where employee_id = ${ctx.myEmpId}::uuid
            and work_date = ${workDate}::date
            and status in ('PENDING', 'APPROVED')
        `;
        for (const ex of existingOnDate) {
          const exType = String(ex.request_type);
          if (rawType === "FULL_DAY" || exType === "FULL_DAY") {
            throw { status: 409, message: `A pending or approved WFH request already exists for ${workDate}.` };
          }
          const exStart = ex.start_time ? String(ex.start_time).slice(0, 8) : null;
          const exEnd = ex.end_time ? String(ex.end_time).slice(0, 8) : null;
          if (exStart && exEnd && startTime && endTime && exStart < endTime && exEnd > startTime) {
            throw { status: 409, message: `Requested partial-day WFH window overlaps an existing pending or approved WFH request on ${workDate}.` };
          }
        }

        const leaveConflicts = await tx`
          select id from public.hr_leave
          where employee_id = ${ctx.myEmpId}::uuid
            and status in ('PENDING', 'APPROVED')
            and start_date <= ${workDate}::date and end_date >= ${workDate}::date
        `;
        if (leaveConflicts.length) {
          throw { status: 409, message: "Selected WFH date overlaps an existing pending or approved leave request." };
        }

        const id = crypto.randomUUID();
        const submittedAt = now.toISOString();
        await tx`
          insert into public.hr_wfh_request
            (id, employee_id, request_type, work_date, start_time, end_time, reason, status, submitted_at)
          values
            (${id}::uuid, ${ctx.myEmpId}::uuid, ${rawType}, ${workDate}::date, ${startTime}::time, ${endTime}::time, ${reason}, 'PENDING', ${submittedAt}::timestamptz)
        `;
        await tx`
          insert into public.hr_audit (id, actor_id, entity_type, entity_id, action, created_at)
          values (${crypto.randomUUID()}::uuid, ${ctx.userId}::uuid, ${ENTITY_TYPE}, ${id}::uuid, 'SUBMITTED', CURRENT_TIMESTAMP)
        `;
        const rows = await tx`
          select w.*, coalesce(u.display_name, u.email) as reviewer_name
          from public.hr_wfh_request w
          left join public.hr_user u on u.id = w.reviewer_id
          where w.id = ${id}::uuid
        `;
        return toCamelRow(rows[0], zone);
      });

      return json(created);
    }

    // POST /wfh-requests/:id/cancel
    const cancelMatch = path.match(/^\/wfh-requests\/([^/]+)\/cancel$/);
    if (method === "POST" && cancelMatch) {
      const id = assertUuid(cancelMatch[1]);
      // deno-lint-ignore no-explicit-any
      const updated = await ctx.sql.begin(async (tx: any) => {
        const rows = await tx`select id, employee_id, status from public.hr_wfh_request where id = ${id}::uuid for update`;
        if (!rows.length) throw { status: 404, message: "Record not found" };
        if (String(rows[0].employee_id) !== ctx.myEmpId) throw { status: 403, message: "Forbidden" };

        const cancelledAt = nowDate().toISOString();
        const res = await tx`
          update public.hr_wfh_request
          set status = 'CANCELLED', cancelled_at = ${cancelledAt}::timestamptz
          where id = ${id}::uuid and status = 'PENDING'
          returning id
        `;
        if (!res.length) throw { status: 409, message: "Only pending WFH requests can be cancelled." };

        await tx`
          insert into public.hr_audit (id, actor_id, entity_type, entity_id, action, created_at)
          values (${crypto.randomUUID()}::uuid, ${ctx.userId}::uuid, ${ENTITY_TYPE}, ${id}::uuid, 'CANCELLED', CURRENT_TIMESTAMP)
        `;
        const out = await tx`
          select w.*, coalesce(u.display_name, u.email) as reviewer_name
          from public.hr_wfh_request w
          left join public.hr_user u on u.id = w.reviewer_id
          where w.id = ${id}::uuid
        `;
        return toCamelRow(out[0], zone);
      });
      return json(updated);
    }

    // POST /wfh-requests/:id/approve|reject
    const reviewMatch = path.match(/^\/wfh-requests\/([^/]+)\/(approve|reject)$/);
    if (method === "POST" && reviewMatch) {
      if (!ctx.isHrOrAdmin) return json({ message: "HR or ADMIN access required" }, 403);
      const id = assertUuid(reviewMatch[1]);
      const decision = reviewMatch[2];
      const decisionNote = parseOptionalNote(safeBody);
      const nextStatus = decision === "approve" ? "APPROVED" : "REJECTED";

      // deno-lint-ignore no-explicit-any
      const updated = await ctx.sql.begin(async (tx: any) => {
        const rows = await tx`select id from public.hr_wfh_request where id = ${id}::uuid for update`;
        if (!rows.length) throw { status: 404, message: "Record not found" };

        const decidedAt = nowDate().toISOString();
        const res = await tx`
          update public.hr_wfh_request
          set status = ${nextStatus}, reviewer_id = ${ctx.userId}::uuid, decision_note = ${decisionNote}, decided_at = ${decidedAt}::timestamptz
          where id = ${id}::uuid and status = 'PENDING'
          returning id
        `;
        if (!res.length) throw { status: 409, message: "This WFH request has already been decided or cancelled." };

        await tx`
          insert into public.hr_approval (id, entity_type, entity_id, status, reviewer_id, actioned_at)
          values (${crypto.randomUUID()}::uuid, ${ENTITY_TYPE}, ${id}::uuid, ${nextStatus}, ${ctx.userId}::uuid, ${decidedAt}::timestamptz)
        `;
        await tx`
          insert into public.hr_audit (id, actor_id, entity_type, entity_id, action, created_at)
          values (${crypto.randomUUID()}::uuid, ${ctx.userId}::uuid, ${ENTITY_TYPE}, ${id}::uuid, ${nextStatus}, CURRENT_TIMESTAMP)
        `;
        const out = await tx`
          select w.*, e.full_name as employee, e.employee_code, d.name as department,
                 coalesce(u.display_name, u.email) as reviewer_name
          from public.hr_wfh_request w
          join public.hr_employee e on e.id = w.employee_id
          join public.hr_department d on d.id = e.department_id
          left join public.hr_user u on u.id = w.reviewer_id
          where w.id = ${id}::uuid
        `;
        return toCamelRow(out[0], zone);
      });
      return json(updated);
    }

    return json({ message: `Route not found: ${method} ${path}` }, 404);
  } catch (err: unknown) {
    const e = err as { status?: number; message?: string };
    if (e && typeof e.status === "number") return json({ message: e.message || "Request failed" }, e.status);
    return json({ message: err instanceof Error ? err.message : "Internal server error" }, 500);
  }
}
