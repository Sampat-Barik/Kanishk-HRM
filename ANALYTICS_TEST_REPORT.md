# Kanishk Services HRM — Analytics Verification & Test Report

**Date:** 2026-12-07  
**Build Tool:** Apache Maven Wrapper (`mvnw.cmd`, Spring Boot `2.7.18`, Java 27.0.1.0.2, target release 11)  
**Artifact Built:** `target/hrm-backend-0.0.1-SNAPSHOT.jar` (`BUILD SUCCESS`)

---

## 1. Automated Test Suite Summary (`mvnw clean package`)

**Total: 26 tests run, 0 failures, 0 errors, 0 skipped (8 test suites, 100% passing).**

| Test Suite | Tests | Status | Verified Coverage |
|---|---|---|---|
| `AnalyticsFoundationTest` | 5 | PASS | All 8 `ChartType` values, 5 `AggregationInterval` values, 25-metric `MetricRegistry` allow-list, `ChartResponseBuilder` contracts, date-range/pagination validation, Clerk auth on `/capabilities` and `/metrics` |
| `EmployeeAnalyticsTest` | 2 | PASS | End-to-end employee analytics endpoints, real-time DB mutation reflection, RBAC (`401`/`403`), missing-data handling, invalid date range (`400`) |
| `IndividualEmployeeAnalyticsTest` | 4 | PASS | All 11 individual employee analytics (attendance history/trends/distribution, leave utilization, schema-honest `UNAVAILABLE` leave balance, working hours with open sessions, overtime zero vs. missing distinction, salary progression/breakdown, performance proxy with `null` empty buckets, task completion/overdue/priority), `day`/`month`/`quarter`/`year` intervals, auth/RBAC/404/400 guardrails |
| `OrganizationalAnalyticsTest` | 3 | PASS | SQL-aggregated employee comparisons, department attendance/payroll/performance/distribution, joining trends, workforce growth, retention/attrition, `hierarchy_tree`, `node_edge_graph`, `UNAVAILABLE` reporting hierarchy, strict zero-PII assertions (`email`, `phone`, `address`, `emergency_contact`, `password_hash`), department/org RBAC |
| `DynamicGraphGenerationEngineTest` | 4 | PASS | Role-scoped `GET /api/analytics/available-metrics` (`EMPLOYEE` vs `HR`/`ADMIN`), all 25 registered metrics via `POST /api/analytics/generate` with auto chart-type selection, explicit overrides, whitelisted filters, dynamically created employee (`ENG-999`) + live DB mutation, SQL/table/code-expression/malicious-filter blocking |
| `AnalyticsSecurityHardeningTest` | 4 | PASS | Clerk JWT validation (expired `exp`, future `nbf`, wrong `iss`, `alg:none`, tampered signature, blank `kid`, >8 KB token, `DISABLED` user), role-scoped `/metrics`, Admin-only `/health/metrics` & `/cache/invalidate`, 16 KB body limit (`413`), `405` structured errors, graph pagination (`page`/`size`/`truncated`), sanitized DB outage (`503`)/timeout (`504`)/SQL error (`500`), permission-scoped cache isolation & invalidation, batched latency check |
| `DatabaseSchemaMigrationTest` | 3 | PASS | Existing non-destructive schema migration & column-upgrade checks remain intact |
| `HrmWorkflowTest` | 1 | PASS | Existing core employee management, attendance, timesheets, leave, payroll, goals, training, meetings, recruitment, and approvals workflows remain 100% functional |

---

## 2. Live Production-Stack Verification (Read-Only — Zero Real Records Modified)

1. **Packaged JAR Startup & Live Supabase PostgreSQL 17 Connectivity:**
   - Started `target/hrm-backend-0.0.1-SNAPSHOT.jar` against live Supabase project `sppmbetepxgtyzdisgcq` (`PostgreSQL 17.12.0.000`, `ap-northeast-1`, status `ACTIVE_HEALTHY`, HikariCP pool initialized cleanly via `.env`).
   - `GET http://127.0.0.1:18080/api/health` -> **`200 {"status":"ok"}`**
   - `GET http://127.0.0.1:18080/api/analytics/available-metrics` (unauthenticated) -> **`401`**
   - `POST http://127.0.0.1:18080/api/analytics/generate` (invalid Clerk JWT) -> **`401`**
   - `POST http://127.0.0.1:18080/api/analytics/generate` (>16 KB payload) -> **`413`**
   - Process stopped immediately after verification.
2. **Live Clerk Development Instance Verification:**
   - Verified Clerk application `Kanishk_HRM` (`app_3MT4tvi7JHpwFb0VMWhFpGgbhen`, issuer `https://positive-caiman-7190.clerk.accounts.dev`) has 7 active users with approved test accounts (`EMP-TEST-01`, `HR-TEST-01`) linked and `ACTIVE` in `hr_user`.
3. **Live Supabase PostgreSQL 17 SQL Aggregation Verification (Read-Only):**
   - Verified all Phase 4 & Phase 5 parameterized PostgreSQL aggregation queries verbatim on live `sppmbetepxgtyzdisgcq`:
     - Populated employee (`EMP-001`): 6 closed sessions, 1 pending 3-day vacation leave, 40h regular / 3.5h overtime timesheet, 22,625.00 gross / 20,625.00 net INR payroll, 2 goals averaging 62.5%, 1 enrollment at 50%.
     - Empty employee (`EMP-004`): `payroll_count: 0`, `currency: null`, `total_goals: 0`, `avg_progress: null`.
     - Organization & departments: 4 departments (`Engineering`, `Finance`, `Human Resources`, `Marketing`), 8 active employees (5 onsite, 3 remote), exact departmental goal/enrollment averages (`null` for Finance/Marketing goals), yearly hiring counts (2023–2026), and 19 verified relationship edges (`8 MEMBER_OF`, `8 ATTENDS`, `3 ENROLLED_IN`).
4. **Supabase Security & Performance Advisors:**
   - Security Advisor: RLS enabled on all 21 `public.hr_*` tables (`0 WARN`, `0 ERROR`).
   - Performance Advisor: Flagged unindexed FK `hr_user_role (role_id)` -> addressed in reviewable non-destructive migration [20261207_phase7_security_performance_hardening.sql](supabase/migrations/20261207_phase7_security_performance_hardening.sql).
5. **Graphify Confidentiality Scan:**
   - Verified **0 matches** for Clerk secret/publishable keys, JWTs, PostgreSQL URIs, Supabase URLs, or phone numbers across `graphify-out/graph.json`.
