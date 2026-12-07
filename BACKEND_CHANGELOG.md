# Kanishk Services HRM — Backend Analytics Changelog

All phases implemented in `D:\kanuishk\Backend` without altering `frontend/`, `src/main/resources/schema.sql`, `pom.xml` dependencies, or unrelated core HRM modules (`Accounts`, `Attendance`, `Leave`, `Development`, `Office`, `Recruitment`, `Dashboard`, `Store`, `Fields`).

---

## Phase 1 — Backend Audit & Rollback Checkpoints
- Audited existing Spring Boot `2.7.18` controllers, services, JDBC `Store`, Clerk RS256 `Security.java`, and live Supabase PostgreSQL 17 (`sppmbetepxgtyzdisgcq`).
- Produced [BACKEND_ANALYTICS_AUDIT.md](BACKEND_ANALYTICS_AUDIT.md) capability matrix and created safe Git rollback tags (`checkpoint/head-2026-12-07`, `checkpoint/worktree-2026-12-07`).

## Phase 2 — Graphify Dev-Only Codebase Knowledge Graph
- Verified pre-installed `graphify` CLI and installed project-local Antigravity Windows integration under `.agents/`.
- Created hardened `.graphifyignore` excluding `.env*`, credentials, tokens, HR/payroll exports, build artifacts, `graphify-out/`, and `.agents/`.
- Added `graphify-out/` to `.gitignore` and produced [GRAPHIFY_SETUP.md](GRAPHIFY_SETUP.md).

## Phase 3 — Foundational Analytics Architecture
- Added enumerations & metadata models: `ChartType` (8 formats: `bar`, `line`, `pie`, `doughnut`, `stacked_bar`, `scatter`, `hierarchy_tree`, `node_edge_graph`), `AggregationInterval` (`day`, `week`, `month`, `quarter`, `year`), `AnalyticsScope`, `MetricDefinition`, and `MetricRegistry`.
- Added standardized DTOs (`ScatterPointDto`, `HierarchyNodeDto`, `GraphNodeDto`, `GraphEdgeDto`, `AnalyticsQueryRequestDto`, `AnalyticsCapabilitiesDto`, `AnalyticsErrorResponseDto`), backwards-compatible extensions to `ChartDatasetDto`/`ChartMetadataDto`/`ChartResponseDto`, and fluent `ChartResponseBuilder`.
- Added read-only `AnalyticsCatalogService`, typed `PeriodBucketingUtils` interval overloads, discovery endpoints (`/api/analytics/capabilities`, `/api/analytics/metrics`, `/api/analytics/metrics/{code}`), and `AnalyticsFoundationTest`.

## Phase 4 — Individual Employee Analytics (Live Supabase PostgreSQL)
- Added `DataAvailability` (`AVAILABLE`, `PARTIAL`, `NO_DATA`, `UNAVAILABLE`) distinguishing legitimate zero values from missing records and unsupported schema metrics.
- Added 8 parameterized PostgreSQL aggregation queries to `AnalyticsRepository` and implemented `IndividualEmployeeAnalyticsService` covering attendance history, attendance trends, present vs. absent distribution, leave utilization, schema-honest `UNAVAILABLE` leave balance, working hours, overtime history, salary progression, salary component breakdown, goal/training performance history (`PARTIAL`), and task/training completion statistics.
- Added consistent individual endpoints (`/attendance/trends`, `/attendance/distribution`, `/leave-balance`, `/overtime`, `/payroll/breakdown`, `/performance/history`, `/tasks`) and `IndividualEmployeeAnalyticsTest`.

## Phase 5 — Comparative, Departmental, Organizational & Structural Graph Analytics
- Added 13 database-level parameterized SQL aggregation & non-PII graph projection queries to `AnalyticsRepository` (using separate goal/enrollment `GROUP BY` queries to prevent Cartesian inflation).
- Implemented `OrganizationalAnalyticsService` for employee comparisons, department attendance/payroll/performance/distribution, joining trends, workforce growth, retention/attrition, organization overview, `hierarchy_tree` (`Organization -> Department -> Employee`), verified `node_edge_graph` (`MEMBER_OF`, `ATTENDS`, `ENROLLED_IN`), and schema-honest `UNAVAILABLE` manager-subordinate reporting responses.
- Exposed departmental, organizational, hierarchy, and graph endpoints on `EmployeeAnalyticsController` and added `OrganizationalAnalyticsTest` (including strict zero-PII assertions).

## Phase 6 — Centralized Dynamic Graph-Generation Engine
- Implemented `DynamicGraphGenerationEngine` executing the 9-step pipeline behind `POST /api/analytics/generate` with strict whitelist `MetricRegistry` lookup, whitelisted `filters` (`employmentStatus`, `location`, `leaveStatus`, `leaveType`, `priority`, `comparisonMetric`), automatic chart-type selection, explicit chart overrides, and zero LLM / zero Graphify runtime coupling.
- Implemented role-scoped `GET /api/analytics/available-metrics` returning `AvailableMetricsDto` strictly filtered to the authenticated Clerk user's role.
- Added `DynamicGraphGenerationEngineTest` verifying all 25 registered metrics, dynamically created employees, live DB mutations, and anti-SQL/code injection enforcement.

## Phase 7 — Security & Performance Hardening
- Hardened Clerk JWT validation in `Security.java` (8 KB token cap, strict 3-part split, blank `kid`/`sub` rejection, 60s JWKS refresh cooldown).
- Eliminated N+1 comparison authorization via batch `findExistingEmployeeIds`, scoped `/api/analytics/metrics` to caller role, and hardened `AnalyticsExceptionHandler` + `AnalyticsProtocolExceptionHandler` (`403`/`405`/`415`/`500`/`503`/`504` sanitized JSON).
- Added `AnalyticsRequestSizeFilter` (16 KB body limit -> `413`), `AnalyticsJdbcClient` (`queryTimeout=10s`, `fetchSize=500`, `maxRows=50000`), `AnalyticsQueryMonitor` (PII-free slow-query telemetry + Admin-only `/api/analytics/health/metrics`), bounded graph/hierarchy pagination (`page`, `size <= 500`), and permission-scoped LRU `AnalyticsResponseCache` (with Admin-only `/api/analytics/cache/invalidate`).
- Generated consolidated non-destructive review migration `supabase/migrations/20261207_phase7_security_performance_hardening.sql`, added `AnalyticsSecurityHardeningTest`, and produced `ANALYTICS_SECURITY_HARDENING_AUDIT.md`.

## Phase 8 — Final Integration, Production Verification & Complete Documentation
- Eliminated duplicate chart-building code by delegating `ChartResponseMapper.buildChart` to `ChartResponseBuilder` and consolidated draft index scripts to a single authoritative review migration.
- Verified clean executable JAR build (`mvnw clean package`, 26/26 tests passing) and live Spring Boot startup against Supabase PostgreSQL 17 + Clerk dev instance checks.
- Regenerated Graphify knowledge graph (`graph.json`, `graph.html`, `GRAPH_TREE.html`, `callflow.html`, `GRAPH_REPORT.md`) with 0 secret/PII matches and authored `ANALYTICS_API_DOCUMENTATION.md`, `ANALYTICS_ARCHITECTURE.md`, `ANALYTICS_TEST_REPORT.md`, `FRONTEND_INTEGRATION_GUIDE.md`, `BACKEND_CHANGELOG.md`, and updated `GRAPHIFY_SETUP.md`.
