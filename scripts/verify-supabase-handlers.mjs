// Portable unit/parity tests for Supabase Edge Function handlers using a mock SQL layer.
// NOTE: This verifies TypeScript handler logic and index.ts route wiring locally using
// Node's native TS execution and mock SQL. It is NOT a real Deno/Supabase Edge Runtime
// or real PostgreSQL end-to-end test.
// Run from repo root (Node 22.6+ / 24+): node scripts/verify-supabase-handlers.mjs
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const apiDir = path.join(repoRoot, "supabase", "functions", "api");

const { handleWeekOffExchange, startOfDayInZoneMs } = await import(
  pathToFileURL(path.join(apiDir, "week-off-exchange.ts")).href
);
const { handleWfhRequest, zonedDateTimeMs } = await import(
  pathToFileURL(path.join(apiDir, "wfh-requests.ts")).href
);

// Verify index.ts wires both handlers cleanly with zero hardcoded secrets
const indexSrc = fs.readFileSync(path.join(apiDir, "index.ts"), "utf8");
assert.ok(indexSrc.includes('import { handleWeekOffExchange } from "./week-off-exchange.ts";'));
assert.ok(indexSrc.includes('import { handleWfhRequest } from "./wfh-requests.ts";'));
assert.ok(indexSrc.includes('path.startsWith("/week-off-exchanges")'));
assert.ok(indexSrc.includes('path.startsWith("/wfh-requests")'));
assert.ok(!/sk_live|sk_test|postgres:\/\//i.test(indexSrc), "Unexpected secret pattern in index.ts");

function createMockDb() {
  const state = {
    exchanges: [],
    wfh: [],
    leaves: [],
    approvals: [],
    audits: [],
    users: {
      "11111111-1111-1111-1111-111111111111": { display_name: "HR Reviewer", email: "hr@test" },
      "22222222-2222-2222-2222-222222222222": { display_name: "Emp One", email: "e1@test" },
    },
    employees: {
      "aaaa1111-1111-1111-1111-111111111111": { full_name: "Emp One", employee_code: "EMP-1", department: "Engineering" },
      "bbbb2222-2222-2222-2222-222222222222": { full_name: "Emp Two", employee_code: "EMP-2", department: "Engineering" },
    },
  };

  async function exec(strings, ...vals) {
    const q = strings.join("?").replace(/\s+/g, " ").trim().toLowerCase();

    if (q.startsWith("select id from public.hr_employee")) return [{ id: vals[0] }];
    if (q.startsWith("insert into public.hr_audit")) {
      state.audits.push({ id: vals[0], actor_id: vals[1], entity_type: vals[2], entity_id: vals[3], action: vals[4] });
      return [];
    }
    if (q.startsWith("insert into public.hr_approval")) {
      state.approvals.push({ id: vals[0], entity_type: vals[1], entity_id: vals[2], status: vals[3], reviewer_id: vals[4], actioned_at: vals[5] });
      return [];
    }
    if (q.includes("from public.hr_leave")) {
      const empId = vals[0];
      const dates = vals.slice(1);
      return state.leaves.filter(
        (l) => l.employee_id === empId && ["PENDING", "APPROVED"].includes(l.status) && dates.some((d) => l.start_date <= d && l.end_date >= d),
      );
    }

    // hr_week_off_exchange
    if (q.startsWith("select id from public.hr_week_off_exchange where employee_id=")) {
      const [empId, d1, d2] = vals;
      return state.exchanges.filter(
        (r) =>
          r.employee_id === empId &&
          ["PENDING", "APPROVED"].includes(r.status) &&
          ([d1, d2].includes(r.proposed_work_date) || [d1, d2].includes(r.requested_leave_date)),
      );
    }
    if (q.startsWith("insert into public.hr_week_off_exchange")) {
      state.exchanges.push({
        id: vals[0], employee_id: vals[1], proposed_work_date: vals[2], requested_leave_date: vals[3],
        reason: vals[4], status: "PENDING", submitted_at: vals[5], reviewer_id: null, decision_note: null, decided_at: null, cancelled_at: null,
      });
      return [];
    }
    if (q.startsWith("select id, employee_id, status from public.hr_week_off_exchange") || q.startsWith("select id from public.hr_week_off_exchange where id")) {
      return state.exchanges.filter((r) => r.id === vals[0]);
    }
    if (q.startsWith("update public.hr_week_off_exchange set status = 'cancelled'")) {
      const row = state.exchanges.find((r) => r.id === vals[1] && r.status === "PENDING");
      if (!row) return [];
      row.status = "CANCELLED";
      row.cancelled_at = vals[0];
      return [{ id: row.id }];
    }
    if (q.startsWith("update public.hr_week_off_exchange set status =")) {
      const row = state.exchanges.find((r) => r.id === vals[4] && r.status === "PENDING");
      if (!row) return [];
      row.status = vals[0];
      row.reviewer_id = vals[1];
      row.decision_note = vals[2];
      row.decided_at = vals[3];
      return [{ id: row.id }];
    }
    if (q.includes("from public.hr_week_off_exchange w")) {
      let list = state.exchanges.map((r) => ({
        ...r,
        ...(state.employees[r.employee_id]
          ? { employee: state.employees[r.employee_id].full_name, employee_code: state.employees[r.employee_id].employee_code, department: state.employees[r.employee_id].department }
          : {}),
        reviewer_name: r.reviewer_id ? state.users[r.reviewer_id]?.display_name : null,
      }));
      if (q.includes("where w.employee_id =")) list = list.filter((r) => r.employee_id === vals[0]);
      if (q.includes("where w.id =")) list = list.filter((r) => r.id === vals[0]);
      return list;
    }

    // hr_wfh_request
    if (q.startsWith("select id, request_type, start_time, end_time from public.hr_wfh_request")) {
      return state.wfh.filter((r) => r.employee_id === vals[0] && r.work_date === vals[1] && ["PENDING", "APPROVED"].includes(r.status));
    }
    if (q.startsWith("insert into public.hr_wfh_request")) {
      state.wfh.push({
        id: vals[0], employee_id: vals[1], request_type: vals[2], work_date: vals[3],
        start_time: vals[4], end_time: vals[5], reason: vals[6], status: "PENDING", submitted_at: vals[7],
        reviewer_id: null, decision_note: null, decided_at: null, cancelled_at: null,
      });
      return [];
    }
    if (q.startsWith("select id, employee_id, status from public.hr_wfh_request") || q.startsWith("select id from public.hr_wfh_request where id")) {
      return state.wfh.filter((r) => r.id === vals[0]);
    }
    if (q.startsWith("update public.hr_wfh_request set status = 'cancelled'")) {
      const row = state.wfh.find((r) => r.id === vals[1] && r.status === "PENDING");
      if (!row) return [];
      row.status = "CANCELLED";
      row.cancelled_at = vals[0];
      return [{ id: row.id }];
    }
    if (q.startsWith("update public.hr_wfh_request set status =")) {
      const row = state.wfh.find((r) => r.id === vals[4] && r.status === "PENDING");
      if (!row) return [];
      row.status = vals[0];
      row.reviewer_id = vals[1];
      row.decision_note = vals[2];
      row.decided_at = vals[3];
      return [{ id: row.id }];
    }
    if (q.includes("from public.hr_wfh_request w")) {
      let list = state.wfh.map((r) => ({
        ...r,
        ...(state.employees[r.employee_id]
          ? { employee: state.employees[r.employee_id].full_name, employee_code: state.employees[r.employee_id].employee_code, department: state.employees[r.employee_id].department }
          : {}),
        reviewer_name: r.reviewer_id ? state.users[r.reviewer_id]?.display_name : null,
      }));
      if (q.includes("where w.employee_id =")) list = list.filter((r) => r.employee_id === vals[0]);
      if (q.includes("where w.id =")) list = list.filter((r) => r.id === vals[0]);
      return list;
    }

    throw new Error("Unhandled mock SQL: " + q);
  }

  exec.begin = async (fn) => fn(exec);
  return { sql: exec, state };
}

const { sql, state } = createMockDb();
const EMP1 = "aaaa1111-1111-1111-1111-111111111111";
const EMP2 = "bbbb2222-2222-2222-2222-222222222222";
const HR_USER = "11111111-1111-1111-1111-111111111111";
const EMP1_USER = "22222222-2222-2222-2222-222222222222";
let clockMs = Date.parse("2026-06-01T03:30:00Z");

const ctx = (empId, isHr = false) => ({
  sql, userId: isHr ? HR_USER : EMP1_USER, myEmpId: empId, isHrOrAdmin: isHr,
  corsHeaders: {}, businessZone: "Asia/Kolkata", now: () => new Date(clockMs),
});

// 1. Week-Off Exchange tests
const woBoundary = startOfDayInZoneMs("2026-06-13", "Asia/Kolkata") - 48 * 3600 * 1000;
clockMs = woBoundary + 1000;
assert.equal((await handleWeekOffExchange(ctx(EMP1), "POST", "/week-off-exchanges", { proposedWorkDate: "2026-06-13", requestedLeaveDate: "2026-06-19", reason: "Too late" })).status, 400);

clockMs = woBoundary;
const woRes = await handleWeekOffExchange(ctx(EMP1), "POST", "/week-off-exchanges", { proposedWorkDate: "2026-06-13", requestedLeaveDate: "2026-06-19", reason: "Exact 48h" });
assert.equal(woRes.status, 200);
const woBody = await woRes.json();
assert.equal(woBody.status, "PENDING");
assert.equal(woBody.datesEmployeeProposed, true);
assert.equal(woBody.workCompletionVerified, false);

assert.equal((await handleWeekOffExchange(ctx(EMP1, false), "GET", "/week-off-exchanges/all", {})).status, 403);
assert.equal((await handleWeekOffExchange(ctx(EMP2, false), "POST", `/week-off-exchanges/${woBody.id}/cancel`, {})).status, 403);
assert.equal((await handleWeekOffExchange(ctx(EMP2, true), "POST", `/week-off-exchanges/${woBody.id}/approve`, { decisionNote: "OK" })).status, 200);
assert.equal((await handleWeekOffExchange(ctx(EMP2, true), "POST", `/week-off-exchanges/${woBody.id}/reject`, {})).status, 409);

// 2. WFH Request tests
const wfhBoundary = zonedDateTimeMs("2026-06-10", "14:00:00", "Asia/Kolkata") - 48 * 3600 * 1000;
clockMs = wfhBoundary + 1000;
assert.equal((await handleWfhRequest(ctx(EMP1), "POST", "/wfh-requests", { requestType: "PARTIAL_DAY", workDate: "2026-06-10", startTime: "14:00", endTime: "18:00", reason: "Too late" })).status, 400);

clockMs = wfhBoundary;
const p1Res = await handleWfhRequest(ctx(EMP1), "POST", "/wfh-requests", { requestType: "PARTIAL_DAY", workDate: "2026-06-10", startTime: "14:00", endTime: "18:00", reason: "Exact 48h" });
assert.equal(p1Res.status, 200);
const p1 = await p1Res.json();
assert.equal(p1.advanceNoticePolicy, "PROVISIONAL_48H_PARTIAL_START");

clockMs = wfhBoundary - 5 * 3600 * 1000;
assert.equal((await handleWfhRequest(ctx(EMP1), "POST", "/wfh-requests", { requestType: "PARTIAL_DAY", workDate: "2026-06-10", startTime: "17:00", endTime: "19:00", reason: "Overlap" })).status, 409);
assert.equal((await handleWfhRequest(ctx(EMP1), "POST", "/wfh-requests", { requestType: "PARTIAL_DAY", workDate: "2026-06-10", startTime: "18:00", endTime: "20:00", reason: "Adjacent" })).status, 200);

clockMs = Date.parse("2026-06-12T03:00:00Z");
const fdRes = await handleWfhRequest(ctx(EMP1), "POST", "/wfh-requests", { requestType: "FULL_DAY", workDate: "2026-06-12", reason: "Full day" });
assert.equal(fdRes.status, 200);
const fd = await fdRes.json();
assert.equal(fd.advanceNoticePolicy, "UNCONFIRMED_FULL_DAY_DEADLINE");

assert.equal((await handleWfhRequest(ctx(EMP2), "POST", `/wfh-requests/${fd.id}/cancel`, {})).status, 403);
assert.equal((await handleWfhRequest(ctx(EMP1), "POST", `/wfh-requests/${fd.id}/cancel`, {})).status, 200);
assert.equal((await handleWfhRequest(ctx(EMP2, true), "POST", `/wfh-requests/${p1.id}/approve`, { decisionNote: "Approved" })).status, 200);
assert.equal((await handleWfhRequest(ctx(EMP2, true), "POST", `/wfh-requests/${p1.id}/reject`, {})).status, 409);

// 3. Input validation hardening (malformed UUID, null body, non-string note/time)
assert.equal((await handleWeekOffExchange(ctx(EMP1), "POST", "/week-off-exchanges/deadbeef-1234/cancel", {})).status, 400);
assert.equal((await handleWeekOffExchange(ctx(EMP2, true), "POST", `/week-off-exchanges/${woBody.id}/approve`, { decisionNote: 12345 })).status, 400);
assert.equal((await handleWeekOffExchange(ctx(EMP1), "POST", "/week-off-exchanges", null)).status, 400);
assert.equal((await handleWfhRequest(ctx(EMP1), "POST", "/wfh-requests/deadbeef-1234/cancel", {})).status, 400);
assert.equal((await handleWfhRequest(ctx(EMP2, true), "POST", `/wfh-requests/${p1.id}/approve`, { decisionNote: ["bad"] })).status, 400);
assert.equal((await handleWfhRequest(ctx(EMP1), "POST", "/wfh-requests", null)).status, 400);
assert.equal((await handleWfhRequest(ctx(EMP1), "POST", "/wfh-requests", { requestType: "FULL_DAY", workDate: "2026-06-29", startTime: 900, reason: "Bad time" })).status, 400);

assert.ok(state.approvals.some((a) => a.entity_type === "wfh_request" && a.entity_id === p1.id && a.status === "APPROVED"));
assert.ok(state.audits.some((a) => a.entity_type === "wfh_request" && a.entity_id === p1.id && a.action === "APPROVED"));

console.log("Supabase handler mock-SQL unit/parity tests passed (week-off-exchange.ts + wfh-requests.ts + index.ts).");
