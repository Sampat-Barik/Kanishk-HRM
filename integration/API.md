# HRM screen integration

All paths below follow `/api` (or the Supabase Edge Function base URL). IDs are UUID strings. Authentication is handled exclusively by Clerk: sign in via Clerk (`@clerk/clerk-js`) with HR-issued company email and password, then send the Clerk session JWT in `Authorization: Bearer <token>`. The backend verifies the RS256 JWT against Clerk's JWKS and matches the active HR-provisioned user in `hr_user`. Read the [schema](../src/main/resources/schema.sql) for every persisted field, reference and type. SQL column names become camelCase JSON fields, e.g. `completion_percent` becomes `completionPercent`.

| Screen or action | Requests and body fields |
| --- | --- |
| Session and dashboard | Clerk handles sign-in and sign-out (`POST /auth/login` is disabled). Call `GET /me` and `GET /dashboard` with a Clerk Bearer JWT. Dashboard includes today's seconds, sessions, goals, upcoming meetings and HR counts for admins. |
| Profile | PATCH /me/profile with fullName, phone, address, emergencyContact and/or avatarUrl. Company login emails are HR-managed. |
| Departments | GET /departments. HR can POST {name}. |
| Employees | HR GET or POST /employees. Create with email, password, fullName, employeeCode, departmentId, hireDate and optional role (EMPLOYEE or HR_ADMIN), position and contact fields. GET /employees/{id} for HR or self. HR PATCH /employees/{id} with profile fields, email, departmentId, position, role or employmentStatus (ACTIVE, INACTIVE, TERMINATED). HR POST /employees/{id}/reset-password {password} resets credentials and revokes active sessions. Disabling employment or changing roles revokes outstanding sessions. |
| Attendance | PATCH /me/location {location}, POST /time-sessions/clock-in with optional {location}, POST /time-sessions/{id}/clock-out. Values REMOTE or ONSITE. GET /time-sessions returns employee records or HR's full list. Filter by employeeId, date, or from/to for daily, weekly and monthly views. |
| Timesheets | POST /timesheets {startPeriod,endPeriod} submits closed, unsubmitted sessions. GET /timesheets. HR POST /timesheets/{id}/approve or /reject. GET /timesheets/{id}/export returns CSV. |
| Leave | POST /leave-requests {type,startDate,endDate,reason}. GET /leave-requests lists own requests. HR GET /leave-requests/all. Employee POST /leave-requests/{id}/cancel. HR POST /leave-requests/{id}/approve or /reject. Reviews and cancellation apply to PENDING requests. |
| Payroll | HR POST /payroll-records {timesheetId,regularRate,overtimeRate,deductions,currency}. HR POST /payroll-records/{id}/approve. GET /payroll-records for employee or HR (includes `employeeName`, `startPeriod`, `endPeriod`, `timesheetStatus`, `clockIns`, `clockOuts`). Filter by startPeriod, endPeriod and (for HR) employeeId. |
| Goals | POST /goals {title,priority,dueDate} and optional employeeId for HR. GET /goals. PATCH /goals/{id} {progressPercent}. Priorities LOW, MEDIUM, HIGH. |
| Training | GET /training-modules. HR POST /training-modules {title,description,durationMinutes,mandatory} or PATCH /training-modules/{id}. POST /training-modules/{id}/enroll for self, or HR with {employeeId}. GET /training-enrollments. POST /training-enrollments/{id}/start, PATCH /training-enrollments/{id} {completionPercent}, POST /training-enrollments/{id}/complete. HR POST /training-enrollments/{id}/approve. Calculate module completion rate from enrollments in COMPLETED or APPROVED status divided by total assigned. |
| Meetings | HR POST /meetings {title,startsAt,durationMinutes,joinUrl,attendeeIds}. GET /meetings lists attendee names and details for invited employees or all meetings for HR. GET /meetings/{id}/join returns {joinUrl}. |
| Office calendar | GET /calendar returns officeHours, events and meetings. HR POST /calendar/office-hours {weekday,closed,opensAt,closesAt}. Weekdays use Monday=1 to Sunday=7. Omit times when closed. HR POST /calendar/events {title,kind,startsAt,endsAt,location} with kind HOLIDAY or EVENT. |
| Recruitment | HR GET or POST /job-postings {title,description,status}. Status DRAFT or PUBLISHED. POST /job-postings/{id}/publish or /close. GET or POST /applications {jobId,candidateName,email}. PATCH /applications/{id} {stage}. Pipeline stages APPLIED, IN_REVIEW, INTERVIEW, OFFERED, HIRED, REJECTED. |
| Review history | HR GET /approvals returns entityType, entityId, status, reviewerId and actionedAt for reviewed leave, timesheets, payroll and training. |

## Time and pay conventions

### Screen fields and reports

- Employee profiles expose `online`, `location`, `clockStatus`, `currentClockInAt` and optional `avatarUrl`. Online means the account has an unexpired login session. Profile edits can set an HTTPS avatar URL or clear it with null. HR employee edits can also correct `employeeCode` and `hireDate`. The dashboard returns the signed-in employee's presence, location and clock state in `myStatus`.
- A goal accepts an optional `description` on creation and includes it in dashboard and goal responses. Training module responses include `completionRate` as a percentage of all assigned enrollments. A module with no enrollments returns zero.
- For weekly or monthly views, GET `/timesheets/report?from=2026-11-01&to=2026-11-30`. Dates are inclusive in the business timezone. The response includes sessions, per-session hours and approval state, total closed hours, approved hours, pending hours and the average closed hours per distinct worked date. Open sessions have null hours. HR can filter by `employeeId`. Employee requests are scoped to the caller.
- HR can GET `/audit-events` for a chronological history (newest first) of profile changes, leave submissions, review decisions, payroll calculations and recruitment decisions. The API appends the actor, action, target and timestamp in the same transaction as the change.

### Payroll calculation

Periods use inclusive ISO dates. An overnight session belongs to its clock-in business date for timesheet accounting. The dashboard counts only the elapsed portion of a session within today. A rejected timesheet releases its sessions for resubmission. Per-day regular and overtime totals are rounded to four decimal places. Inputs and outputs for money use integer minor units of the supplied currency (e.g. paise for INR). Gross pay equals regular hours × regular rate plus overtime hours × overtime rate, rounded once to the nearest minor unit. Net pay subtracts the supplied deductions. HR supplies the actual rates and deductions. A unique timesheet reference prevents duplicate payroll.

## UML conventions

The database maps User and Role through a many-to-many membership table. Each employee has a user and department. Work sessions, timesheets, leave, pay, goals and enrollments reference employees directly. Meeting attendees have a many-to-many join table. Applications reference their job posting. Each approval records one review target and the reviewer. Action timestamps use offsets. The model's duplicate empty PayrollRecord and unnamed editor placeholders (Port1, Attribute5, Operation3) have no specified business behavior. The implementation uses Meeting for Metting and Application for Applications.

HTTP 401 indicates a missing, expired or revoked session. HTTP 403 indicates a role or ownership restriction. HTTP 400 indicates invalid input. HTTP 404 indicates a missing record. HTTP 409 indicates a conflict such as overlapping leave, duplicate payroll or an already-reviewed request.


## Dynamic Employee Analytics API (`/api/analytics`)

All analytics endpoints require a valid Clerk RS256 Bearer JWT. Server-side RBAC is enforced by `AnalyticsAccessGuard`:
- **ADMIN:** Organization-wide, department-level, multi-employee comparison, and individual employee analytics.
- **HR:** Employee, department, multi-employee comparison, and organization overview analytics within HR permissions.
- **EMPLOYEE:** Strictly own `employeeId` only; cross-employee, comparison, department, and organization endpoints return `403 Forbidden`.

### Endpoints

| Method | Path | Access | Key Query / Body Parameters |
| --- | --- | --- | --- |
| `GET` | `/api/analytics/employees/{employeeId}/overview` | Self / HR / Admin | `startDate`, `endDate`, `groupBy` (`month`\|`quarter`\|`year`) |
| `GET` | `/api/analytics/employees/{employeeId}/attendance` | Self / HR / Admin | `startDate`, `endDate`, `groupBy`, `chartType` (`bar`\|`line`\|`doughnut`) |
| `GET` | `/api/analytics/employees/{employeeId}/leaves` | Self / HR / Admin | `startDate`, `endDate`, `chartType` (`pie`\|`doughnut`\|`bar`) |
| `GET` | `/api/analytics/employees/{employeeId}/payroll` | Self / HR / Admin | `startDate`, `endDate`, `groupBy`, `metric` (`progression`\|`breakdown`), `chartType` |
| `GET` | `/api/analytics/employees/{employeeId}/performance` | Self / HR / Admin | `startDate`, `endDate`, `groupBy`, `metric` (`goals`\|`training`\|`history`), `chartType` |
| `GET` | `/api/analytics/employees/{employeeId}/working-hours` | Self / HR / Admin | `startDate`, `endDate`, `groupBy`, `metric` (`hours`\|`overtime`), `chartType` |
| `GET` | `/api/analytics/employees/compare` | HR / Admin | `employeeIds` (max 10), `metric` (`working_hours`\|`attendance`\|`overtime`\|`leaves`\|`payroll`\|`goals`), `startDate`, `endDate`, `groupBy`, `chartType` |
| `GET` | `/api/analytics/departments/{departmentId}` | HR / Admin | `startDate`, `endDate`, `groupBy`, `chartType` |
| `GET` | `/api/analytics/organization/overview` | HR / Admin | `startDate`, `endDate`, `groupBy` |
| `POST` | `/api/analytics/generate` | Role-scoped | JSON body: `employeeId`, `employeeIds`, `departmentId`, `metric`, `chartType`, `groupBy`, `startDate`, `endDate` |

## Week-Off Exchange Workflow (`/api/week-off-exchanges`)

Separate from ordinary `/api/leave-requests`. Preserves ordinary leave and does **not** automatically alter attendance, leave balances, or payroll calculations.

| Method | Path | Roles | Request / Notes |
| --- | --- | --- | --- |
| `GET` | `/api/week-off-exchanges` | Authenticated employee | Lists the signed-in employee's own week-off exchange requests (`submittedAt desc`). |
| `GET` | `/api/week-off-exchanges/all` | `HR`, `ADMIN` | Lists all employees' week-off exchange requests with employee name, code, department, and reviewer. |
| `POST` | `/api/week-off-exchanges` | Authenticated employee | JSON body: `{ "proposedWorkDate": "YYYY-MM-DD", "requestedLeaveDate": "YYYY-MM-DD", "reason": "..." }`. |
| `POST` | `/api/week-off-exchanges/{id}/cancel` | Owner only | Cancels own `PENDING` request (`403` for non-owners, `409` if already decided/cancelled). |
| `POST` | `/api/week-off-exchanges/{id}/approve` | `HR`, `ADMIN` | Optional JSON body: `{ "decisionNote": "..." }`. Records `hr_approval` + `hr_audit` (`409` on repeat decision). |
| `POST` | `/api/week-off-exchanges/{id}/reject` | `HR`, `ADMIN` | Optional JSON body: `{ "decisionNote": "..." }`. Records `hr_approval` + `hr_audit` (`409` on repeat decision). |

### Provisional Policy & Validation Rules
- **48-Hour Advance Notice (Provisional — pending HR confirmation):** Server time must be at least 48 hours before `00:00` of the earlier of `proposedWorkDate` and `requestedLeaveDate` in the configured business timezone (`hrm.zone`, default `Asia/Kolkata`). Exactly 48 hours is permitted; less than 48 hours returns `400`.
- **Employee-Proposed Dates:** Because the current schema has no per-employee shift/week-off schedule table, responses include `datesEmployeeProposed: true` and `scheduleValidated: false` for HR verification.
- **Approval vs. Completion:** Responses include `workCompletionVerified: false` to keep approval distinct from verified completion of the week-off work.
- **Conflict Checks:** Rejects `proposedWorkDate == requestedLeaveDate` (`400`), overlapping active (`PENDING`/`APPROVED`) exchange requests (`409`), and overlapping active (`PENDING`/`APPROVED`) ordinary leave requests (`409`).

## Work-From-Home (WFH) Requests

Separate request and HR review workflow for **Partial-Day** and **Full-Day** WFH. Does **not** alter clock-in/out, attendance classification, leave balances, timesheets, or payroll calculations.

| Method | Path | Roles | Request / Notes |
| --- | --- | --- | --- |
| `GET` | `/api/wfh-requests` | Authenticated employee | Lists the signed-in employee's own WFH requests (`submittedAt desc`). |
| `GET` | `/api/wfh-requests/all` | `HR`, `ADMIN` | Lists all employees' WFH requests with employee name, code, department, and reviewer. |
| `POST` | `/api/wfh-requests` | Authenticated employee | JSON body: `{ "requestType": "PARTIAL_DAY" \| "FULL_DAY", "workDate": "YYYY-MM-DD", "startTime": "HH:mm" (partial only), "endTime": "HH:mm" (partial only), "reason": "..." }`. |
| `POST` | `/api/wfh-requests/{id}/cancel` | Owner only | Cancels own `PENDING` request (`403` for non-owners, `409` if already decided/cancelled). |
| `POST` | `/api/wfh-requests/{id}/approve` | `HR`, `ADMIN` | Optional JSON body: `{ "decisionNote": "..." }`. Records `hr_approval` + `hr_audit` (`409` on repeat decision). |
| `POST` | `/api/wfh-requests/{id}/reject` | `HR`, `ADMIN` | Optional JSON body: `{ "decisionNote": "..." }`. Records `hr_approval` + `hr_audit` (`409` on repeat decision). |

### WFH Policy & Validation Notes
- **Partial-Day Advance Notice (Provisional — pending HR confirmation):** Server time must be at least 48 hours before `workDate + startTime` in `hrm.zone` (default `Asia/Kolkata`). Exactly 48 hours is permitted; less than 48 hours returns `400`. Responses include `advanceNoticePolicy: "PROVISIONAL_48H_PARTIAL_START"`.
- **Full-Day Advance Notice (Unconfirmed):** No deadline is enforced yet because HR has not confirmed the full-day notice window or shift-start anchor. Responses include `advanceNoticePolicy: "UNCONFIRMED_FULL_DAY_DEADLINE"`.
- **Validation & Overlap Checks:** Rejects `endTime <= startTime` (`400`), missing `startTime`/`endTime` on `PARTIAL_DAY` (`400`), `startTime`/`endTime` supplied on `FULL_DAY` (`400`), overlapping active (`PENDING`/`APPROVED`) WFH requests on the same `workDate` (`409`; adjacent non-overlapping partial windows are permitted), and overlapping active ordinary leave (`409`).
- **Scope Flag:** Responses include `attendanceEnforcementActive: false` because attendance/payroll integration is pending HR policy confirmation.

### Supabase Edge Function Integration (Deployment Order)
- The authoritative Supabase `api` Edge Function router is tracked at `supabase/functions/api/index.ts` and delegates `/week-off-exchanges` to `supabase/functions/api/week-off-exchange.ts` and `/wfh-requests` to `supabase/functions/api/wfh-requests.ts` (preserving Clerk RS256 JWKS verification, RBAC, and existing routes).
- **Required deployment order:** (1) back up Supabase PostgreSQL, (2) apply `supabase/migrations/20261213_week_off_exchange.sql` and `supabase/migrations/20261213_wfh_requests.sql` in staging then production, (3) deploy the `api` Edge Function (`verify_jwt: false`, Clerk JWKS verified inside `index.ts`), and (4) publish `frontend/` to GitHub Pages.

### Standardized Chart Response Contract

```json
{
  "success": true,
  "employeeId": "<uuid-or-null>",
  "departmentId": "<uuid-or-null>",
  "scope": "employee | comparison | department | organization",
  "metric": "attendance",
  "chartType": "bar | line | doughnut | pie",
  "title": "Monthly Attendance",
  "labels": ["Jan 2026", "Feb 2026", "Mar 2026"],
  "datasets": [
    { "label": "Days Present", "data": [20, 18, 21] },
    { "label": "Days Absent", "data": [1, 0, 0] }
  ],
  "metadata": {
    "startDate": "2026-01-01",
    "endDate": "2026-03-31",
    "groupBy": "month",
    "generatedAt": "2026-12-07T08:00:00Z",
    "source": "Supabase",
    "executionTimeMs": 4,
    "recordCount": 59,
    "currency": null,
    "schemaNote": null,
    "extra": null
  }
}
```
