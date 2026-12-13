// Kanishk HRM — Supabase Edge Function Parity Handler: Week-Off Exchange Workflow
// Mirrors src/main/java/com/kanishk/hrm/WeekOffExchange.java.
// Wire into the deployed `api` Edge Function after applying
// supabase/migrations/20261213_week_off_exchange.sql.

export interface WeekOffExchangeCtx {
  // deno-lint-ignore no-explicit-any
  sql: any;
  userId: string;
  myEmpId: string;
  isHrOrAdmin: boolean;
  corsHeaders: Record<string, string>;
  businessZone?: string; // defaults to HRM_ZONE env or Asia/Kolkata
  now?: () => Date;      // optional server clock override for testing
}

const ENTITY_TYPE = "week_off_exchange";
const MIN_ADVANCE_MS = 48 * 60 * 60 * 1000;
const MAX_TEXT_LENGTH = 2000;
const ISO_DATE_RE = /^\d{4}-\d{2}-\d{2}$/;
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
 * Computes the UTC epoch ms for 00:00:00 of `isoDate` (YYYY-MM-DD) in an IANA
 * timezone without external dependencies (uses Intl.DateTimeFormat).
 */
export function startOfDayInZoneMs(isoDate: string, timeZone: string): number {
  const [y, m, d] = isoDate.split("-").map(Number);
  const utcGuess = Date.UTC(y, m - 1, d, 0, 0, 0);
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

function toCamelRow(row: Record<string, unknown>, businessZone: string): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(row)) {
    const camel = k.toLowerCase().replace(/_([a-z])/g, (_, c) => c.toUpperCase());
    if (v instanceof Date) {
      out[camel] = camel === "proposedWorkDate" || camel === "requestedLeaveDate"
        ? v.toISOString().slice(0, 10)
        : v.toISOString();
    } else if (typeof v === "string" && (camel === "proposedWorkDate" || camel === "requestedLeaveDate") && v.includes("T")) {
      out[camel] = v.slice(0, 10);
    } else {
      out[camel] = v;
    }
  }
  out.datesEmployeeProposed = true;
  out.scheduleValidated = false;
  out.workCompletionVerified = false;
  out.advanceNoticePolicy = "PROVISIONAL_48H_EARLIER_DATE_START";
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

export async function handleWeekOffExchange(
  ctx: WeekOffExchangeCtx,
  method: string,
  path: string,
  body: Record<string, unknown>,
): Promise<Response | null> {
  if (!path.startsWith("/week-off-exchanges")) return null;

  const zone = ctx.businessZone || (typeof Deno !== "undefined" ? Deno.env.get("HRM_ZONE") : undefined) || "Asia/Kolkata";
  const nowDate = () => (ctx.now ? ctx.now() : new Date());
  const json = (data: unknown, status = 200) => Response.json(data, { status, headers: ctx.corsHeaders });
  const safeBody: Record<string, unknown> = (body && typeof body === "object" && !Array.isArray(body)) ? body : {};

  try {
    // GET /week-off-exchanges (employee's own)
    if (method === "GET" && path === "/week-off-exchanges") {
      const list = await ctx.sql`
        select w.*, coalesce(u.display_name, u.email) as reviewer_name
        from public.hr_week_off_exchange w
        left join public.hr_user u on u.id = w.reviewer_id
        where w.employee_id = ${ctx.myEmpId}::uuid
        order by w.submitted_at desc
      `;
      return json(list.map((r: Record<string, unknown>) => toCamelRow(r, zone)));
    }

    // GET /week-off-exchanges/all (HR/ADMIN only)
    if (method === "GET" && path === "/week-off-exchanges/all") {
      if (!ctx.isHrOrAdmin) return json({ message: "HR or ADMIN access required" }, 403);
      const list = await ctx.sql`
        select w.*, e.full_name as employee, e.employee_code, d.name as department,
               coalesce(u.display_name, u.email) as reviewer_name
        from public.hr_week_off_exchange w
        join public.hr_employee e on e.id = w.employee_id
        join public.hr_department d on d.id = e.department_id
        left join public.hr_user u on u.id = w.reviewer_id
        order by w.submitted_at desc
      `;
      return json(list.map((r: Record<string, unknown>) => toCamelRow(r, zone)));
    }

    // POST /week-off-exchanges (employee submits own request)
    if (method === "POST" && path === "/week-off-exchanges") {
      const proposedWorkDate = parseIsoDate(safeBody, "proposedWorkDate");
      const requestedLeaveDate = parseIsoDate(safeBody, "requestedLeaveDate");
      const reason = typeof safeBody.reason === "string" ? safeBody.reason.trim() : "";
      if (!reason) return json({ message: "Reason is required." }, 400);
      if (reason.length > MAX_TEXT_LENGTH) return json({ message: "Reason must be 2000 characters or fewer." }, 400);
      if (proposedWorkDate === requestedLeaveDate) {
        return json({ message: "Proposed week-off work date and requested leave date must be different dates." }, 400);
      }

      const earliestDate = proposedWorkDate < requestedLeaveDate ? proposedWorkDate : requestedLeaveDate;
      const earliestStartMs = startOfDayInZoneMs(earliestDate, zone);
      const now = nowDate();
      if (earliestStartMs - now.getTime() < MIN_ADVANCE_MS) {
        return json({
          message: `Week-off exchange requests require at least 48 hours' advance notice before the start of the earlier selected date (${earliestDate} 00:00 ${zone}).`,
        }, 400);
      }

      // deno-lint-ignore no-explicit-any
      const created = await ctx.sql.begin(async (tx: any) => {
        await tx`select id from public.hr_employee where id = ${ctx.myEmpId}::uuid for update`;

        const exConflicts = await tx`
          select id from public.hr_week_off_exchange
          where employee_id = ${ctx.myEmpId}::uuid
            and status in ('PENDING', 'APPROVED')
            and (proposed_work_date in (${proposedWorkDate}::date, ${requestedLeaveDate}::date)
              or requested_leave_date in (${proposedWorkDate}::date, ${requestedLeaveDate}::date))
        `;
        if (exConflicts.length) {
          throw { status: 409, message: "One or both selected dates conflict with an existing pending or approved week-off exchange request." };
        }

        const leaveConflicts = await tx`
          select id from public.hr_leave
          where employee_id = ${ctx.myEmpId}::uuid
            and status in ('PENDING', 'APPROVED')
            and ((start_date <= ${proposedWorkDate}::date and end_date >= ${proposedWorkDate}::date)
              or (start_date <= ${requestedLeaveDate}::date and end_date >= ${requestedLeaveDate}::date))
        `;
        if (leaveConflicts.length) {
          throw { status: 409, message: "One or both selected dates overlap an existing pending or approved leave request." };
        }

        const id = crypto.randomUUID();
        const submittedAt = now.toISOString();
        await tx`
          insert into public.hr_week_off_exchange
            (id, employee_id, proposed_work_date, requested_leave_date, reason, status, submitted_at)
          values
            (${id}::uuid, ${ctx.myEmpId}::uuid, ${proposedWorkDate}::date, ${requestedLeaveDate}::date, ${reason}, 'PENDING', ${submittedAt}::timestamptz)
        `;
        await tx`
          insert into public.hr_audit (id, actor_id, entity_type, entity_id, action, created_at)
          values (${crypto.randomUUID()}::uuid, ${ctx.userId}::uuid, ${ENTITY_TYPE}, ${id}::uuid, 'SUBMITTED', CURRENT_TIMESTAMP)
        `;
        const rows = await tx`
          select w.*, coalesce(u.display_name, u.email) as reviewer_name
          from public.hr_week_off_exchange w
          left join public.hr_user u on u.id = w.reviewer_id
          where w.id = ${id}::uuid
        `;
        return toCamelRow(rows[0], zone);
      });

      return json(created);
    }

    // POST /week-off-exchanges/:id/cancel
    const cancelMatch = path.match(/^\/week-off-exchanges\/([^/]+)\/cancel$/);
    if (method === "POST" && cancelMatch) {
      const id = assertUuid(cancelMatch[1]);
      // deno-lint-ignore no-explicit-any
      const updated = await ctx.sql.begin(async (tx: any) => {
        const rows = await tx`select id, employee_id, status from public.hr_week_off_exchange where id = ${id}::uuid for update`;
        if (!rows.length) throw { status: 404, message: "Record not found" };
        if (String(rows[0].employee_id) !== ctx.myEmpId) throw { status: 403, message: "Forbidden" };

        const cancelledAt = nowDate().toISOString();
        const res = await tx`
          update public.hr_week_off_exchange
          set status = 'CANCELLED', cancelled_at = ${cancelledAt}::timestamptz
          where id = ${id}::uuid and status = 'PENDING'
          returning id
        `;
        if (!res.length) throw { status: 409, message: "Only pending week-off exchange requests can be cancelled." };

        await tx`
          insert into public.hr_audit (id, actor_id, entity_type, entity_id, action, created_at)
          values (${crypto.randomUUID()}::uuid, ${ctx.userId}::uuid, ${ENTITY_TYPE}, ${id}::uuid, 'CANCELLED', CURRENT_TIMESTAMP)
        `;
        const out = await tx`
          select w.*, coalesce(u.display_name, u.email) as reviewer_name
          from public.hr_week_off_exchange w
          left join public.hr_user u on u.id = w.reviewer_id
          where w.id = ${id}::uuid
        `;
        return toCamelRow(out[0], zone);
      });
      return json(updated);
    }

    // POST /week-off-exchanges/:id/approve|reject
    const reviewMatch = path.match(/^\/week-off-exchanges\/([^/]+)\/(approve|reject)$/);
    if (method === "POST" && reviewMatch) {
      if (!ctx.isHrOrAdmin) return json({ message: "HR or ADMIN access required" }, 403);
      const id = assertUuid(reviewMatch[1]);
      const decision = reviewMatch[2];
      const decisionNote = parseOptionalNote(safeBody);
      const nextStatus = decision === "approve" ? "APPROVED" : "REJECTED";

      // deno-lint-ignore no-explicit-any
      const updated = await ctx.sql.begin(async (tx: any) => {
        const rows = await tx`select id from public.hr_week_off_exchange where id = ${id}::uuid for update`;
        if (!rows.length) throw { status: 404, message: "Record not found" };

        const decidedAt = nowDate().toISOString();
        const res = await tx`
          update public.hr_week_off_exchange
          set status = ${nextStatus}, reviewer_id = ${ctx.userId}::uuid, decision_note = ${decisionNote}, decided_at = ${decidedAt}::timestamptz
          where id = ${id}::uuid and status = 'PENDING'
          returning id
        `;
        if (!res.length) throw { status: 409, message: "This week-off exchange request has already been decided or cancelled." };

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
          from public.hr_week_off_exchange w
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
