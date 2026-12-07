# Kanishk Services HRM — Analytics Security & Performance Hardening Audit

**Date:** 2026-12-07  
**Scope:** Employee Analytics Module (`com.kanishk.hrm.analytics.*`), Clerk JWT Verification (`Security.java`), Supabase PostgreSQL (`sppmbetepxgtyzdisgcq`), and Graphify Dev-Only Codebase Index (`graphify-out/`).

---

## 1. Discovered Findings & Applied Fixes

### Authentication (Clerk JWT)
| # | Severity | Finding | Fix Applied |
|---|---|---|---|
| A1 | **Medium** | `Security.ClerkJwtVerifier.verify()` triggered outbound `refreshJwks()` on every unknown or blank `kid` without a cooldown (JWKS refresh DoS vector), had no upper bound on incoming Bearer token size, and used `split("\\.")` instead of `split("\\.", -1)`. | Hardened [Security.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/Security.java): enforced 8 KB max JWT length, strict 3-segment split with non-blank segments, blank `kid` and blank `sub` rejection, and a 60-second JWKS refresh cooldown (`JWKS_REFRESH_COOLDOWN_SECONDS`). Verified `RS256`-only (`alg:none` blocked), `iss` check, `exp` expiration check, `nbf` check, and `ACTIVE` user enforcement (`DISABLED` users rejected with `401`). |

### Authorization (RBAC & Resource Isolation)
| # | Severity | Finding | Fix Applied |
|---|---|---|---|
| B1 | **Medium** | `GET /api/analytics/metrics` and `GET /api/analytics/metrics/{metricCode}` returned organization/department metric metadata (including `backingTables`) to `EMPLOYEE` users, unlike `GET /api/analytics/available-metrics`. | Hardened [AnalyticsCatalogService.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/service/AnalyticsCatalogService.java): `EMPLOYEE` callers now see strictly `EMPLOYEE`-scoped metrics on `/metrics` and receive `403 FORBIDDEN_ANALYTICS_SCOPE` if requesting non-employee metric definitions. |
| B2 | **Medium** | `AnalyticsAccessGuard.authorizeMultiEmployeeComparison()` queried `employeeExists(id)` inside a loop (up to 10 sequential DB round-trips — N+1 pattern). | Replaced loop with single parameterized batch query `AnalyticsRepository.findExistingEmployeeIds(List<UUID>)` in [AnalyticsRepository.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/repository/AnalyticsRepository.java) and [AnalyticsAccessGuard.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/security/AnalyticsAccessGuard.java). |
| B3 | **Verified** | Admin-only operational endpoints (`/api/analytics/health/metrics`, `/api/analytics/cache/invalidate`) must never be reachable by `HR` or `EMPLOYEE`. | Enforced `@PreAuthorize("hasRole('ADMIN')")` on both endpoints in [EmployeeAnalyticsController.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/controller/EmployeeAnalyticsController.java); verified `403 FORBIDDEN` for both `HR` and `EMPLOYEE`. |

### Database Security & Privacy
| # | Severity | Finding | Fix Applied |
|---|---|---|---|
| D1 | **High** | Unhandled `DataAccessResourceFailureException`, `QueryTimeoutException`, `DataAccessException`, and unexpected runtime exceptions fell through to Spring defaults, risking inconsistent status codes or raw JDBC/SQL detail leakage. | Hardened [AnalyticsExceptionHandler.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/exception/AnalyticsExceptionHandler.java) and created [AnalyticsProtocolExceptionHandler.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/exception/AnalyticsProtocolExceptionHandler.java): maps `AccessDeniedException` -> `403`, `QueryTimeoutException` -> `504`, `DataAccessResourceFailureException` -> `503`, `DataAccessException` -> `500`, `405`/`415`, and generic fallback -> `500` with opaque reference IDs and zero SQL/credential/host leakage. |
| D2 | **Verified** | All analytics SQL queries use parameterized `?` placeholders; `MetricRegistry` and `AnalyticsRequestValidator.validateFilters()` strictly whitelist metrics and filter keys/values, blocking arbitrary SQL, table names, and code expressions (`400`). | Verified in `DynamicGraphGenerationEngineTest` and `AnalyticsSecurityHardeningTest`. |
| D3 | **Verified** | Supabase Security Advisor confirmed all 21 `public.hr_*` tables have Row Level Security (RLS) enabled with zero permissive `anon`/`authenticated` policies (default-deny on PostgREST Data API). | Added optional commented least-privilege read-only role template (`hrm_analytics_reader`) in [20261207_phase7_security_performance_hardening.sql](file:///D:/kanuishk/Backend/supabase/migrations/20261207_phase7_security_performance_hardening.sql) for manual review. |
| D4 | **Verified** | Zero sensitive employee PII (`email`, `phone`, `address`, `emergency_contact`, `password_hash`, individual salaries) appears in aggregate, hierarchy-tree, or relationship-graph responses. | Enforced via minimal SQL projections and verified by automated zero-PII assertions in `OrganizationalAnalyticsTest`. |

### Performance, Memory, Caching & Reliability
| # | Severity | Finding | Fix Applied |
|---|---|---|---|
| P1 | **High** | Analytics queries shared the unbounded default `JdbcTemplate` without a query timeout, fetch-size limit, or row cap. | Created [AnalyticsJdbcClient.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/config/AnalyticsJdbcClient.java) (`queryTimeout=10s`, `fetchSize=500`, `maxRows=50000`) injected exclusively into `AnalyticsRepository`, leaving core `Store.java` untouched. |
| P2 | **Medium** | `POST /api/analytics/generate` lacked a request-body byte cap, metric length cap, and filter count limit. | Added [AnalyticsRequestSizeFilter.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/security/AnalyticsRequestSizeFilter.java) (`413 PAYLOAD_TOO_LARGE` above 16 KB) and added `MAX_METRIC_LENGTH=100` & `MAX_FILTER_COUNT=10` in [AnalyticsRequestValidator.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/validator/AnalyticsRequestValidator.java). |
| P3 | **Medium** | `organization_hierarchy` and `employee_relationship_graph` returned all employee nodes in a single response without pagination. | Added deterministic bounded pagination (`page >= 0`, `1 <= size <= 500`, default `250`, plus `metadata.extra.pagination`) to [OrganizationalAnalyticsService.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/service/OrganizationalAnalyticsService.java), `DynamicGraphGenerationEngine`, and `EmployeeAnalyticsController`. |
| P4 | **Medium** | No slow-query execution monitoring or permission-scoped caching existed for read-heavy deployments. | Created [AnalyticsQueryMonitor.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/monitoring/AnalyticsQueryMonitor.java) (PII-free slow-query WARN logging at `>= 500ms` + Admin-only `/api/analytics/health/metrics`) and [AnalyticsResponseCache.java](file:///D:/kanuishk/Backend/src/main/java/com/kanishk/hrm/analytics/cache/AnalyticsResponseCache.java) (role & principal-UUID-partitioned LRU cache, disabled by default at `ttl-seconds=0` for immediate real-time consistency, opt-in TTL with Admin invalidation). |
| P5 | **Low/Info** | Supabase Performance Advisor flagged an unindexed foreign key on `public.hr_user_role (role_id)` (`lint 0001_unindexed_foreign_keys`) plus pending covering indexes for analytics tables. | Generated consolidated, idempotent, non-destructive migration [20261207_phase7_security_performance_hardening.sql](file:///D:/kanuishk/Backend/supabase/migrations/20261207_phase7_security_performance_hardening.sql) for **manual review only** (not applied to production). |

---

## 2. Graphify Confidentiality Verification
- Audited [`.graphifyignore`](file:///D:/kanuishk/Backend/.graphifyignore) (excludes `.env*`, `*secret*`, `*credential*`, `*password*`, `*token*`, `*jwt*`, `exports/`, `dumps/`, `*.csv`, `target/`, `graphify-out/`, `.agents/`, `supabase/.temp/`).
- Programmatically scanned `graphify-out/graph.json` across all indexed nodes & edges:
  - Clerk secret keys (`sk_test_*`/`sk_live_*`): **0 matches**
  - Clerk publishable keys (`pk_test_*`/`pk_live_*`): **0 matches**
  - Raw JWTs (`eyJ...`): **0 matches**
  - PostgreSQL URIs / Supabase project URLs: **0 matches**
  - Phone numbers / production employee records: **0 matches**

---

## 3. Unresolved Limitations & Production Recommendations

1. **Single-Tenant Database Schema (Cross-Organization Boundary):** `schema.sql` models a single organization (`hr_department`, `hr_employee`) with no `organization_id` / `tenant_id` column. Cross-employee and cross-department isolation are enforced strictly within this organization, but multi-tenant SaaS deployment would require adding `organization_id` FKs and binding Clerk Organization (`org_id`) claims.
2. **Per-Department HR Scoping:** `hr_role` defines organization-wide `ADMIN`, `HR`, and `EMPLOYEE` roles with no `hr_department_assignment` ACL table. Consequently, `HR` can access analytics across all departments; per-department HR restrictions would require a schema addition.
3. **Clerk Audience Claim (`CLERK_AUDIENCE`):** `application.yml` defaults `hrm.clerk-audience` to empty for local dev convenience. Set `CLERK_AUDIENCE` explicitly in production environments to bind JWTs to the exact backend audience.
4. **Pending Manual Supabase Migration & Least-Privilege DB Role:** [20261207_phase7_security_performance_hardening.sql](file:///D:/kanuishk/Backend/supabase/migrations/20261207_phase7_security_performance_hardening.sql) has been generated for manual review and has **not** been executed on production Supabase. Reviewing and applying the covering indexes (and optionally configuring a dedicated read-only `hrm_analytics_reader` role) is recommended before high-volume production load.
5. **Rate Limiting at Edge/Gateway:** Application-level payload size (`16 KB`), date-range bounds, and pagination limits are enforced in Spring Boot; per-IP / per-user HTTP request rate limiting should also be enforced at the reverse proxy / API gateway (e.g., Render / Cloudflare) in production.
6. **Schema-Unavailable Analytics:** `leave_balance` (no leave quota table) and `manager_subordinate_relationships` (no `hr_employee.manager_id` column) remain honestly marked `dataAvailability: "UNAVAILABLE"` (`schemaSupported: false`), while `performance_history` uses `hr_goal` / `hr_enrollment` (`PARTIAL`) until dedicated tables are approved.

---

## 4. Verification Results
- **Clean Build & Full Test Suite (`.\mvnw.cmd clean test`):** `BUILD SUCCESS` — **50 main source files**, **8 test classes**, **26/26 tests passed** (`AnalyticsSecurityHardeningTest`, `DynamicGraphGenerationEngineTest`, `OrganizationalAnalyticsTest`, `IndividualEmployeeAnalyticsTest`, `EmployeeAnalyticsTest`, `AnalyticsFoundationTest`, `DatabaseSchemaMigrationTest`, `HrmWorkflowTest`), 0 failures, 0 errors.
- **Boundary Audit:** Verified zero modifications to `frontend/`, `src/main/resources/schema.sql`, `pom.xml`, or unrelated HRM modules (`Accounts`, `Attendance`, `Leave`, `Development`, `Office`, `Recruitment`, `Dashboard`, `Store`, `Fields`).
