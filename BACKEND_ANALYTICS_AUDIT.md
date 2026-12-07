# Kanishk Services HRM — Backend Architecture & Analytics Audit

**Audit Date:** 2026-12-07  
**Repository:** `D:\kanuishk\Backend` (`Sampat-Barik/Kanishk-HRM`, branch `main` @ `31bfdbe`)  
**Stack:** Spring Boot `2.7.18` (Java 11 target; compiled/verified on JDK `27.0.1.0.2`), Spring Security + Clerk RS256 JWTs, Spring JDBC (`JdbcTemplate` + HikariCP), Supabase PostgreSQL `17.12.0.000`, Mirrored Supabase Edge Function (`api`), Vanilla Static SPA (`frontend/`).  
**Phase Constraint:** Strictly read-only architectural audit (no application logic modified, no dependencies installed, no database migrations executed, no frontend modified).

---

## 1. Executive Summary & Readiness Verdict

| Audit Dimension | Status | Summary |
| --- | --- | --- |
| **Backend Compilation & Packaging** | **PASS** | `.\mvnw.cmd package` exits `0` and produces `target/hrm-backend-0.0.1-SNAPSHOT.jar` with `frontend/` packaged into `static/hrm/`. |
| **Automated Test Suite** | **PASS** | `6/6` JUnit 5 tests passing (`DatabaseSchemaMigrationTest`, `HrmWorkflowTest`, `EmployeeAnalyticsTest`). |
| **Runtime Boot & HTTP Routing** | **PASS** | Embedded Tomcat 9.0.83 boots in `1.83s`; `GET /api/health` → `200`, `GET /hrm/index.html` → `200`, unauthenticated `GET /api/analytics/organization/overview` → `401`. |
| **Supabase Connectivity & Schema** | **HEALTHY** | Project `sppmbetepxgtyzdisgcq` (`ap-northeast-1`) is `ACTIVE_HEALTHY`; all 21 `public.hr_*` tables exist with `rowsecurity = true` and 19 verified foreign-key constraints. |
| **Clerk Auth & RBAC** | **VERIFIED** | `app_3MT4tvi7JHpwFb0VMWhFpGgbhen` (`development`, `v1_62049c88`) issues RS256 JWTs with `email`, `external_id`, `role` claims; server-side `ADMIN`/`HR`/`EMPLOYEE` enforcement active. |
| **Rollback Safety** | **CHECKPOINTED** | Two local Git tags created (`checkpoint/head-2026-12-07` and `checkpoint/worktree-2026-12-07`) with **zero secrets exposed** and working tree preserved untouched. |
| **Analytics Engine Status** | **IN WORKING TREE (UNCOMMITTED)** | Modular `com.kanishk.hrm.analytics.*` package (13 classes + tests + index migration SQL) is implemented and passing locally, **not yet committed**, **not yet migrated in Supabase**, and **not yet mirrored in the Supabase Edge Function (`api`)**. |

---

## 2. Git Status & Safe Rollback Checkpoints

### Current Working Tree Inventory (Preserved Untouched)
- **Staged (`M `):** `supabase/schema.sql` (+1 line, operator's existing staged change — preserved intact).
- **Modified (` M`):** `.gitignore`, `README.md`, `integration/API.md`.
- **Untracked (`??`):**
  - `.graphifyignore`
  - `src/main/java/com/kanishk/hrm/analytics/**` (13 Java files across 9 subpackages)
  - `src/test/java/com/kanishk/hrm/EmployeeAnalyticsTest.java`
  - `supabase/migrations/20261207_analytics_indexes.sql`
  - `BACKEND_ANALYTICS_AUDIT.md` (this report)
- **Ignored (excluded from Git & checkpoints):** `.env`, `target/`, `graphify-out/`.

### Rollback Checkpoints Created
Created without altering `HEAD`, `main`, the Git index, or any working-tree file, using an isolated temporary `GIT_INDEX_FILE`:

| Checkpoint Tag | Commit SHA | Contents | Secret Verification |
| --- | --- | --- | --- |
| `checkpoint/head-2026-12-07` | `31bfdbe` | Clean `main` `HEAD` prior to uncommitted analytics/docs changes | Clean |
| `checkpoint/worktree-2026-12-07` | `aeefc39` | Full snapshot of all tracked + untracked non-ignored files at audit start (including `supabase/schema.sql`, `analytics/`, tests, migration SQL) | Verified: **0** `.env`, `.pem`, `.key`, `.p12`, `target/`, or `graphify-out/` files |

**Safe Recovery Commands (reference only):**
```powershell
# Inspect differences between HEAD and the full worktree checkpoint
git diff checkpoint/head-2026-12-07..checkpoint/worktree-2026-12-07 --stat

# Restore any single file from the worktree checkpoint without losing other edits
git checkout checkpoint/worktree-2026-12-07 -- <path/to/file>
```

---

## 3. Complete Backend Directory Structure & Component Inventory

```text
D:\kanuishk\Backend\
├── pom.xml                                   # Spring Boot 2.7.18, Java 11, JDBC/Security/Web, H2 + PostgreSQL, postgres-test profile
├── Dockerfile                                # Multi-stage Temurin 17 build/runtime container (GAP: missing COPY frontend)
├── render.yaml                               # Render web-service blueprint (prod profile, /api/health)
├── docker-entrypoint.sh                      # Container startup script
├── .env.example                              # Configuration template (secrets never committed)
├── .gitignore / .graphifyignore              # VCS and Graphify confidentiality exclusions
├── index.html                                # GitHub Pages root redirect -> ./frontend/index.html
├── .github/workflows/deploy-pages.yml        # Manual Pages deploy workflow (source: frontend/)
├── frontend/                                 # Static SPA (index.html, style.css, app.js, config.js)
├── integration/
│   ├── API.md                                # REST API contract
│   └── hrm-client.mjs                        # Fetch client (packaged by Maven into static/hrm/)
├── design/                                   # StarUML class & use-case diagrams
├── supabase/
│   ├── schema.sql                            # Full 21-table PostgreSQL DDL + RLS hardening
│   ├── migrate_existing.sql                  # Idempotent non-destructive upgrade SQL
│   └── migrations/
│       └── 20261207_analytics_indexes.sql    # [Uncommitted] 8 composite analytics indexes (not yet executed)
└── src/
    ├── main/resources/
    │   ├── application.yml                   # Loads optional .env, HikariCP (max 5), hrm.zone=Asia/Kolkata
    │   ├── application-prod.yml              # Prod profile: sql.init.mode=never, PostgreSQL driver
    │   └── schema.sql                        # 21-table canonical DDL + 15 base indexes
    ├── main/java/com/kanishk/hrm/
    │   ├── HrmApplication.java               # @SpringBootApplication entry point
    │   ├── WebHome.java                      # Static redirect (/, /hrm) + GET /api/health
    │   ├── Security.java                     # Stateless Clerk RS256 JWKS filter + CORS + RBAC authorities
    │   ├── Store.java                        # Package-private JDBC helper, RBAC checks, audit, @RestControllerAdvice Errors
    │   ├── Fields.java                       # Package-private request body Map validator
    │   ├── Accounts.java                     # /api/me, /employees, /departments, /admin/roles + HttpClerkDirectory
    │   ├── AccountProvisioner.java           # CLI-only idempotent ADMIN/HR provisioner (--hrm.provision=true)
    │   ├── Attendance.java                   # /time-sessions, /timesheets, /payroll-records, /approvals, /audit-events
    │   ├── Leave.java                        # /api/leave-requests lifecycle & overlap validation
    │   ├── Development.java                  # /goals, /training-modules, /training-enrollments
    │   ├── Office.java                       # /meetings, /calendar, /calendar/office-hours, /calendar/events
    │   ├── Recruitment.java                  # /job-postings, /applications (HR/Admin only)
    │   ├── Dashboard.java                    # GET /api/dashboard (employee + HR/Admin executive summary)
    │   └── analytics/                        # [Uncommitted modular analytics package]
    │       ├── controller/EmployeeAnalyticsController.java
    │       ├── service/EmployeeAnalyticsService.java
    │       ├── repository/AnalyticsRepository.java
    │       ├── dto/{ChartResponseDto,ChartDatasetDto,ChartMetadataDto,GenerateAnalyticsRequestDto}.java
    │       ├── mapper/ChartResponseMapper.java
    │       ├── validator/AnalyticsRequestValidator.java
    │       ├── security/AnalyticsAccessGuard.java
    │       ├── exception/{AnalyticsException,AnalyticsExceptionHandler}.java
    │       └── utils/PeriodBucketingUtils.java
    ├── test/java/com/kanishk/hrm/
    │   ├── DatabaseSchemaMigrationTest.java  # 21 tables, FKs, check constraints, legacy idempotency, Supabase SQL checks
    │   ├── HrmWorkflowTest.java              # Full end-to-end RBAC & module workflow tests with RS256 test JWTs
    │   └── EmployeeAnalyticsTest.java        # [Uncommitted] Analytics accuracy, dynamic mutation, RBAC & missing-data tests
    └── postgres-test/java/com/kanishk/hrm/
        └── PostgresWorkflowTest.java         # Embedded PostgreSQL subclass of HrmWorkflowTest (-Ppostgres-test)
```

### Architectural Pattern Observation
- **Core HRM Modules (`com.kanishk.hrm`)** use a compact **JDBC-direct Controller + shared `Store`** pattern (zero JPA/Hibernate entities; rows returned as camelCase `Map<String, Object>`, request payloads validated via `Fields`).
- **Analytics Module (`com.kanishk.hrm.analytics.*`)** uses a clean **layered architecture** (`Controller → Service → Repository` with dedicated `DTO`, `Mapper`, `Validator`, `AccessGuard`, `ExceptionHandler`, and `Utils`), injecting `JdbcTemplate` directly so it stays decoupled from package-private `Store` and existing controllers.

### Dependencies (`pom.xml`)
- **Runtime:** `spring-boot-starter-web`, `spring-boot-starter-jdbc`, `spring-boot-starter-validation`, `spring-boot-starter-security`, `org.postgresql:postgresql` (runtime), `com.h2database:h2` (runtime, used for in-memory tests).
- **Test:** `spring-boot-starter-test`, plus `io.zonky.test:embedded-postgres:2.2.2` under profile `postgres-test`.
- **Zero ORM / Graphify runtime bloat:** No Hibernate/JPA overhead, no charting or Graphify runtime dependency.

---

## 4. Existing API Endpoints Inventory

### Core HRM Endpoints (Spring Boot + Mirrored in Supabase Edge Function `api`)
- **Health & Home (`WebHome`):** `GET /`, `/hrm`, `/hrm/`, `/api/health` (public).
- **Identity, Employees & Departments (`Accounts`):** `GET /api/me`, `PATCH /api/me/profile`, `GET/POST /api/employees`, `GET/PATCH/DELETE /api/employees/{id}`, `POST /api/employees/{id}/reset-password`, `GET /api/admin/roles`, `PATCH /api/admin/users/{userId}/role`, `GET/POST /api/departments`.
- **Attendance, Timesheets & Payroll (`Attendance`):** `GET /api/time-sessions`, `POST /api/time-sessions/clock-in`, `POST /api/time-sessions/{id}/clock-out`, `PATCH /api/me/location`, `GET /api/timesheets/report`, `GET/POST /api/timesheets`, `POST /api/timesheets/{id}/{approve|reject}`, `GET /api/timesheets/{id}/export`, `GET/POST /api/payroll-records`, `POST /api/payroll-records/{id}/approve`, `GET /api/approvals`, `GET /api/audit-events`.
- **Leave (`Leave`):** `GET/POST /api/leave-requests`, `GET /api/leave-requests/all`, `POST /api/leave-requests/{id}/cancel`, `POST /api/leave-requests/{id}/{approve|reject}`.
- **Goals & Training (`Development`):** `GET/POST /api/goals`, `PATCH /api/goals/{id}`, `GET/POST /api/training-modules`, `PATCH /api/training-modules/{id}`, `GET /api/training-enrollments`, `POST /api/training-modules/{id}/enroll`, `POST /api/training-enrollments/{id}/{start|complete|approve}`, `PATCH /api/training-enrollments/{id}`.
- **Meetings & Calendar (`Office`):** `GET/POST /api/meetings`, `GET /api/meetings/{id}/join`, `GET /api/calendar`, `POST /api/calendar/office-hours`, `POST /api/calendar/events`.
- **Recruitment (`Recruitment`):** `GET/POST /api/job-postings`, `POST /api/job-postings/{id}/{publish|close}`, `GET/POST /api/applications`, `PATCH /api/applications/{id}`.
- **Dashboard (`Dashboard`):** `GET /api/dashboard`.

### Analytics Endpoints (Spring Boot `EmployeeAnalyticsController` — Uncommitted; **Not Yet in Supabase Edge Function**)
- `GET /api/analytics/employees/{employeeId}/overview`
- `GET /api/analytics/employees/{employeeId}/attendance`
- `GET /api/analytics/employees/{employeeId}/leaves`
- `GET /api/analytics/employees/{employeeId}/payroll`
- `GET /api/analytics/employees/{employeeId}/performance`
- `GET /api/analytics/employees/{employeeId}/working-hours`
- `GET /api/analytics/employees/compare`
- `GET /api/analytics/departments/{departmentId}`
- `GET /api/analytics/organization/overview`
- `POST /api/analytics/generate`

---

## 5. Clerk Authentication & Role-Based Authorization Audit

1. **JWT Verification (`Security.ClerkJwtVerifier`):**
   - Stateless `SessionCreationPolicy.STATELESS`, CSRF disabled (Bearer JWT API).
   - Verifies `alg=RS256`, `iss` against `hrm.clerk-issuer` (`https://positive-caiman-7190.clerk.accounts.dev`), optional `aud` (`hrm.clerk-audience`), `exp`, `nbf` (5s skew), and RSA-SHA256 signature via Clerk's `/.well-known/jwks.json` (cached in `ConcurrentHashMap`).
   - Clerk instance (`app_3MT4tvi7JHpwFb0VMWhFpGgbhen`, `development`, config `v1_62049c88`) confirmed emitting custom session claims: `email`, `external_id`, `role`, `lifetime: 60s`, `allowed_clock_skew: 5s`.
2. **Database Principal Resolution (`Security.chain`):**
   - Queries `hr_user JOIN hr_user_role JOIN hr_role` where `u.status = 'ACTIVE'` matching `clerk_user_id = sub` (with safe one-time linking by `external_id` or `email` when `clerk_user_id IS NULL`).
   - Normalizes legacy `HR_ADMIN` → `ROLE_ADMIN`, `HR` → `ROLE_HR`, `EMPLOYEE` → `ROLE_EMPLOYEE`.
   - Sets Spring Security principal name to the internal `hr_user.id` UUID.
3. **Authorization Enforcement (`Store` & `AnalyticsAccessGuard`):**
   - **ADMIN:** Full organization-wide access, role/department management, payroll calculation/approval, audit logs, all analytics.
   - **HR:** Employee management (non-ADMIN/HR targets), attendance/leave/training/recruitment/meetings, view payroll, employee/department/comparison/org analytics.
   - **EMPLOYEE:** Strictly self-scoped (`s.owner(id)` / `guard.authorizeEmployeeAccess(id)`); cross-employee ID tampering, comparisons, department, and org analytics return `403 Forbidden`.
4. **Clerk Outbound Sync (`HttpClerkDirectory` & `HttpClerkProvisioningClient`):**
   - Uses `CLERK_SECRET_KEY` exclusively server-side (`https://api.clerk.com/v1`) for user creation, password resets, email/role updates, ban/unban, and active session revocation.

---

## 6. Supabase PostgreSQL Connectivity, Schema & Foreign-Key Audit

### Live Supabase Instance (`sppmbetepxgtyzdisgcq`)
- **Status:** `ACTIVE_HEALTHY` (`ap-northeast-1`, PostgreSQL `17.12.0.000`).
- **RLS & Exposure:** All **21 `public.hr_*` tables** have `rowsecurity = true` and `anon`/`authenticated` privileges revoked (all access mediated server-side via Postgres service/pooler connection).
- **Live Data Snapshot:** `hr_employee`: 8, `hr_department`: 4, `hr_session`: 13, `hr_sheet`: 2, `hr_leave`: 4, `hr_payroll`: 1, `hr_goal`: 4, `hr_enrollment`: 3.
- **Connection Pooling (`application.yml`):** HikariCP (`maximum-pool-size: 5`, `minimum-idle: 1`, `connection-timeout: 30s`, `max-lifetime: 10m`) configured via `DB_URL`/`DB_USERNAME`/`DB_PASSWORD` from `.env` (git-ignored).

### Complete 21-Table Schema & 19 Foreign-Key Relationships (`src/main/resources/schema.sql`)

```mermaid
erDiagram
    hr_user ||--o{ hr_user_role : "user_id"
    hr_role ||--o{ hr_user_role : "role_id"
    hr_user ||--o| hr_employee : "user_id (UNIQUE)"
    hr_user ||--o{ hr_token : "user_id (legacy)"
    hr_user ||--o{ hr_approval : "reviewer_id"
    hr_user ||--o{ hr_audit : "actor_id"
    hr_department ||--o{ hr_employee : "department_id"
    hr_employee ||--o{ hr_session : "employee_id"
    hr_employee ||--o{ hr_sheet : "employee_id"
    hr_sheet ||--o{ hr_session : "timesheet_id"
    hr_sheet ||--o| hr_payroll : "timesheet_id (UNIQUE)"
    hr_employee ||--o{ hr_payroll : "employee_id"
    hr_employee ||--o{ hr_leave : "employee_id"
    hr_employee ||--o{ hr_goal : "employee_id"
    hr_employee ||--o{ hr_enrollment : "employee_id"
    hr_module ||--o{ hr_enrollment : "module_id"
    hr_employee ||--o{ hr_attendee : "employee_id"
    hr_meeting ||--o{ hr_attendee : "meeting_id"
    hr_job ||--o{ hr_application : "job_id"
```
*(Standalone calendar tables without FKs: `hr_calendar`, `hr_office_hours`.)*

### Analytics-Capable Database Tables
- **Primary Fact Tables:** `hr_session` (attendance & hours), `hr_sheet` (regular vs. overtime periods), `hr_leave` (leave types, date ranges, status), `hr_payroll` (regular/overtime rates, gross, deductions, net, currency), `hr_goal` (goal progress & due dates), `hr_enrollment` + `hr_module` (training completion).
- **Dimension & Calendar Tables:** `hr_employee` (headcount, `department_id`, `employment_status`, `hire_date`, `location`), `hr_department`, `hr_office_hours` (closed weekdays), `hr_calendar` (`HOLIDAY` dates).
- **Secondary / Operational Tables (optional future analytics):** `hr_job` + `hr_application` (recruitment funnel), `hr_approval` (approval turnaround), `hr_meeting` + `hr_attendee` (meeting load), `hr_audit` (admin activity).

### Index Coverage Audit
- **Existing Base Indexes (15 in `schema.sql`):** Single-column FK/status indexes (`employee_id`, `department_id`, `status`, `created_at`).
- **Missing in Live Supabase (Prepared in `supabase/migrations/20261207_analytics_indexes.sql`, NOT yet executed):** Composite `(employee_id, clock_in_at desc)`, `(employee_id, start_date, end_date, status)`, `(employee_id, start_period, end_period)`, `(employee_id, timesheet_id)`, `(employee_id, due_date)`, `(department_id, employment_status, location)`, `(hire_date, employment_status)`, `(kind, starts_at, ends_at)`.

---

## 7. Dynamic Employee Analytics Capability Matrix

| # | Analytics Metric | Preferred Chart | Required Tables & Columns | Existing Supporting Services | Missing Functionality / Schema Gaps | Potential Implementation Risks |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | **Monthly attendance** | `bar` | `hr_session` (`employee_id`, `clock_in_at`), `hr_leave` (`status`, `start_date`, `end_date`), `hr_office_hours` (`weekday`, `closed`), `hr_calendar` (`kind='HOLIDAY'`, `starts_at`, `ends_at`) | `Attendance` (raw session report), `EmployeeAnalyticsService.getEmployeeAttendance` *(uncommitted)* | Not yet mirrored in Supabase Edge Function (`api`); composite index `(employee_id, clock_in_at)` not yet applied in Supabase | Timezone boundary drift if `hrm.zone` differs from client locale; open sessions spanning midnight only count on `clock_in_at` date; absent count assumes employee was hired before `startDate` (pre-hire days should be clipped by `hr_employee.hire_date`) |
| 2 | **Attendance trends** | `line` | Same as #1 | `EmployeeAnalyticsService.getEmployeeAttendance(..., "line")` *(uncommitted)* | Same as #1 | Sparse early periods if `startDate` precedes employee's `hire_date` |
| 3 | **Present vs absent distribution** | `doughnut` | Same as #1 | `EmployeeAnalyticsService.getEmployeeAttendance(..., "doughnut")` *(uncommitted)* | Same as #1 | Pre-`hire_date` working days inflate "Days Absent" when querying a window older than `hr_employee.hire_date` |
| 4 | **Leave utilization** | `pie` | `hr_leave` (`employee_id`, `type`, `start_date`, `end_date`, `status`) | `Leave` (CRUD), `EmployeeAnalyticsService.getEmployeeLeaves` *(uncommitted)* | No leave-entitlement / quota table in `schema.sql` (cannot compute remaining balance % without new table); Edge Function parity missing | Multi-month leaves clipped to `[startDate, endDate]`; counts calendar days rather than excluding office-closed weekends unless intersected with `hr_office_hours` |
| 5 | **Monthly working hours** | `line` | `hr_session` (`employee_id`, `clock_in_at`, `clock_out_at`) | `Attendance.report`, `EmployeeAnalyticsService.getEmployeeWorkingHours` *(uncommitted)* | Edge Function parity missing; open (unclosed) sessions excluded | Very long unclosed/forgotten sessions skew totals if closed days later; SQL `EXTRACT(EPOCH ...)` vs Java aggregation differs on large datasets |
| 6 | **Overtime history** | `bar` | `hr_sheet` (`employee_id`, `start_period`, `end_period`, `total_regular_hours`, `overtime_hours`, `status`) | `Attendance.sheets`, `EmployeeAnalyticsService.getEmployeeWorkingHours(..., "overtime")` *(uncommitted)* | Edge Function parity missing; currently sums all timesheet statuses (including `REJECTED` unless filtered to `APPROVED`/`PENDING`) | **Risk:** `hr_sheet` includes `REJECTED` sheets — analytics query should filter `status <> 'REJECTED'` to avoid double-counting resubmitted overtime! |
| 7 | **Salary progression** | `line` | `hr_payroll` (`gross_pay`, `net_pay`, `currency`, `status`) + `hr_sheet` (`start_period`, `end_period`) | `Attendance.payroll`, `EmployeeAnalyticsService.getEmployeePayroll` *(uncommitted)* | Multi-currency aggregation if an employee ever changes currency across periods; Edge Function parity missing | `PeriodBucketingUtils.minorToMajor` assumes 2 decimal places (`/ 100`) — safe for INR/USD/EUR, inaccurate for 0-decimal currencies (JPY) |
| 8 | **Salary component breakdown** | `doughnut` | `hr_payroll` (`regular_hours`, `regular_rate`, `overtime_hours`, `overtime_rate`, `deductions`, `net_pay`, `currency`) | `EmployeeAnalyticsService.getEmployeePayroll(..., "breakdown")` *(uncommitted)* | No itemized allowances/bonus/tax breakdown columns in `hr_payroll` (only regular, overtime, deductions, net) | Rounding delta of ±0.01 possible between `regularPay + overtimePay` and `gross_pay` |
| 9 | **Performance review history** | `line` | **Gap:** No `hr_performance_review` table in `schema.sql`. Closest real data: `hr_goal` (`progress_percent`, `due_date`) + `hr_enrollment` (`completion_percent`, `completed_at`) | `Development` (goals/training), `EmployeeAnalyticsService.getEmployeePerformance` *(uncommitted)* | Dedicated `hr_performance_review` table (rating, cycle, reviewer, comments) does not exist in `schema.sql` | Must never fabricate review scores; currently transparently mapped to goal progress history with `metadata.schemaNote` |
| 10 | **Task / Goal completion** | `bar` | `hr_goal` (`employee_id`, `title`, `priority`, `progress_percent`, `due_date`) | `Development.goals`, `EmployeeAnalyticsService.getEmployeePerformance(..., "goals")` *(uncommitted)* | No standalone `hr_task` table; goals represent assigned objectives | Goals without `due_date` inside `[startDate, endDate]` are excluded; no `completed_at` column on `hr_goal` |
| 11 | **Department employee distribution** | `bar` | `hr_department` (`id`, `name`) + `hr_employee` (`department_id`, `employment_status`, `location`) | `Accounts`, `Dashboard`, `EmployeeAnalyticsService` *(uncommitted)* | Edge Function parity missing | None — fully supported by current schema with single SQL `GROUP BY` |
| 12 | **Employee joining trends** | `line` | `hr_employee` (`hire_date`, `department_id`, `employment_status`) | `EmployeeAnalyticsService` *(uncommitted)* | Edge Function parity missing | Safe; `hire_date` is `NOT NULL` on every employee row |
| 13 | **Employee retention & attrition** | `line` | `hr_employee` (`hire_date`, `employment_status` in `'ACTIVE','INACTIVE','TERMINATED'`) | `EmployeeAnalyticsService` *(uncommitted)* | **Schema gap:** `hr_employee` has no `terminated_at` / `deactivated_at` timestamp column; historical monthly attrition timing cannot be derived exactly | Currently computes cumulative active vs. inactive/terminated cohort headcount; true month-by-month attrition rate requires adding nullable `terminated_at` in a future migration |
| 14 | **Department-wise payroll expenditure** | `bar` | `hr_department` + `hr_employee` + `hr_payroll` + `hr_sheet` | `EmployeeAnalyticsService` *(uncommitted)* | Edge Function parity missing; single-currency assumption in label | Mixed currencies across departments would sum raw minor units without FX conversion |

---

## 8. Key Risks, Bugs & Architectural Gaps Found During Audit

1. **Dual-Backend Parity Gap (HIGH):** Production GitHub Pages (`frontend/config.js`) calls the **Supabase Edge Function (`api`)**, whereas the Spring Boot service mirrors the same API for Render/local Java hosting. `/api/analytics/**` currently exists only in uncommitted Spring Boot Java files—not in the Supabase Edge Function (`api`). Calling `/api/analytics/**` from GitHub Pages will return `404` until mirrored or routed to a hosted Spring Boot instance.
2. **`Dockerfile` Build Breakage Risk (HIGH):** After `frontend/` was moved from `src/main/resources/static/hrm/` to top-level `frontend/`, [Dockerfile](file:///D:/kanuishk/Backend/Dockerfile) still copies only `src` and `integration` (`COPY src src`, `COPY integration integration`). Building the Docker image for Render will miss `frontend/` unless `COPY frontend frontend` is added in a subsequent implementation step.
3. **Attendance Pre-Hire & Rejected-Timesheet Edge Cases (MEDIUM):**
   - In `EmployeeAnalyticsService.getEmployeeAttendance`, scheduled working days are counted across `[startDate, endDate]` without clamping `startDate` to `max(startDate, hr_employee.hire_date)`, which can overstate "Days Absent" for newly hired employees.
   - In `EmployeeAnalyticsService.getEmployeeWorkingHours(..., "overtime")`, `findTimesheetsForEmployee` does not exclude `status = 'REJECTED'` rows from `hr_sheet`, which can double-count overtime if a rejected timesheet was resubmitted.
4. **HR Scope & Payroll Granularity (MEDIUM):** `AnalyticsAccessGuard.authorizeOrganizationAccess()` and `authorizeOrganizationPayrollAccess()` currently allow both `ROLE_ADMIN` and `ROLE_HR`. If organization-wide payroll expenditure should be `ADMIN`-only (matching `managePayroll: fullAdmin` in `Store.permissions()`), restrict `department_payroll_expenditure` to `ADMIN` or add explicit department-assignment scoping for HR.
5. **Schema Gaps for Exact Retention & Performance Reviews (MEDIUM):**
   - `hr_employee` lacks `terminated_at` (needed for exact monthly attrition dates).
   - No `hr_performance_review` table exists (currently mapped honestly to `hr_goal` & `hr_enrollment`).
   - `hr_leave` lacks an entitlement/quota table (utilization shows actual leave days taken, not remaining balance).
   - Legacy `hr_token` table still exists in `schema.sql` (unused since migration to 100% Clerk JWTs).
6. **Live Supabase Indexes Pending (LOW-MEDIUM):** The 8 composite indexes in `supabase/migrations/20261207_analytics_indexes.sql` have not been executed on Supabase yet. Current row counts are small (`<= 13` rows/table), but applying them before production growth prevents sequential scans on `hr_session` and `hr_leave`.
7. **Java Toolchain Version Alignment (LOW):** `pom.xml` targets Java 11, `Dockerfile` uses Temurin 17, and the local workstation runs JDK `27.0.1.0.2` (which emits `sun.misc.Unsafe` / native-access warnings from Maven 3.9 / Tomcat 9). Everything compiles and passes, though pinning CI/Docker to JDK 17 LTS is recommended.
8. **Empty `CLERK_AUDIENCE` & Unbounded Connection Reuse (LOW):** `hrm.clerk-audience` defaults to blank (optional check); HikariCP max pool size is `5` (appropriate for Supabase session pooler free/starter tier, should use transaction pooler or size review under heavy concurrent analytics traffic).

---

## 9. Proposed Target Implementation Architecture

```mermaid
flowchart LR
    Client["Frontend / Charting Client\n(Chart.js / Recharts / ECharts)"] -->|Bearer Clerk RS256 JWT| Security["Security.java\nClerkJwtVerifier + Role Mapping"]
    Security --> Controller["EmployeeAnalyticsController\n/api/analytics/**"]
    Controller --> Guard["AnalyticsAccessGuard\nADMIN / HR / Self-Only RBAC"]
    Controller --> Validator["AnalyticsRequestValidator\nBounded Dates, Metric, GroupBy"]
    Controller --> Service["EmployeeAnalyticsService\nDynamic Aggregation Pipeline"]
    Service --> Repo["AnalyticsRepository\nParameterized SQL (Zero N+1)"]
    Repo --> DB[("Supabase PostgreSQL 17\npublic.hr_* + Composite Indexes")]
    Service --> Mapper["ChartResponseMapper\nStandard Chart JSON + Telemetry"]
    Mapper --> Client
```

### Recommended Next Implementation Steps (Post-Audit Approval)
1. **Harden existing `analytics/` edge cases:**
   - Clamp attendance working-day window to `max(startDate, employee.hire_date)`.
   - Exclude `status = 'REJECTED'` in `hr_sheet` overtime aggregation.
   - Confirm whether `department_payroll_expenditure` should be `ADMIN`-only or `ADMIN + HR`.
2. **Fix `Dockerfile`:** Add `COPY frontend frontend` before `./mvnw package`.
3. **Execute non-destructive index migration** (`supabase/migrations/20261207_analytics_indexes.sql`) in Supabase SQL Editor.
4. **Mirror `/api/analytics/**` in Supabase Edge Function (`api`)** (if GitHub Pages should consume dynamic employee analytics directly without hosting Spring Boot).
5. **Commit reviewed changes** cleanly to `main` (keeping `supabase/schema.sql` handled per operator intent) and regenerate Graphify (`graphify update .`).

---

## 10. Verification Evidence Collected During This Audit

| Check | Command / Tool | Observed Result |
| --- | --- | --- |
| **Maven Build & Tests** | `.\mvnw.cmd -q package` (JDK `27.0.1.0.2`) | Exit `0`; `Tests run: 6, Failures: 0, Errors: 0, Skipped: 0`; `target/hrm-backend-0.0.1-SNAPSHOT.jar` built |
| **Runtime Tomcat Startup** | `java -jar target\hrm-backend-0.0.1-SNAPSHOT.jar --server.port=18088 ...` (isolated in-memory H2) | Booted in `1.833s` on Tomcat `9.0.83`; `/api/health` → `200 {"status":"ok"}`; `/api/analytics/organization/overview` (unauth) → `401`; `/hrm/index.html` → `200` |
| **Supabase Project Health** | `supabase_mcp:get_project` (`sppmbetepxgtyzdisgcq`) | `ACTIVE_HEALTHY`, PostgreSQL `17.12.0.000`, `ap-northeast-1` |
| **Supabase Schema / FK / RLS** | `supabase_mcp:execute_sql` (`information_schema` & `pg_tables`) | 21 `hr_*` tables, all `rowsecurity = true`, 19 FKs verified |
| **Clerk Config Audit** | `clerk_clerk:get_instance_config` (`app_3MT4tvi7JHpwFb0VMWhFpGgbhen`) | `config_version: v1_62049c88`, custom JWT claims `email`, `external_id`, `role`, `lifetime: 60s` |
| **Rollback Checkpoint** | `git tag checkpoint/head-2026-12-07` + temp-index `checkpoint/worktree-2026-12-07` | Created cleanly (`31bfdbe`, `aeefc39`), `SECRETS_EXPOSED=NONE`, working tree untouched |
