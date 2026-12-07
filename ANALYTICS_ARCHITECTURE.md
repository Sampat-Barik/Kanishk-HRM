# Kanishk Services HRM — Employee Analytics Architecture

## 1. Architectural Separation of Concerns

The system strictly separates **development-time codebase intelligence** from **runtime employee data analytics**:

- **Graphify (Dev-Only):** Static AST & codebase graph stored in `graphify-out/` (`.gitignore`d, zero Maven/runtime dependency). Used strictly by developers/AI agents to inspect backend architecture, call flows, and module dependencies. Never computes employee metrics and excludes all secrets/production records via `.graphifyignore`.
- **Analytics Engine (`com.kanishk.hrm.analytics.*`):** Pure deterministic Spring Boot + JDBC + PostgreSQL module backed live by Supabase PostgreSQL and secured by Clerk RS256 JWT authentication. Zero LLM calls, zero hardcoded employee datasets.

---

## 2. Layered Package Structure

```text
src/main/java/com/kanishk/hrm/analytics/
├── cache/
│   └── AnalyticsResponseCache.java          # Permission-scoped, LRU-bounded, opt-in TTL cache
├── config/
│   └── AnalyticsJdbcClient.java             # Dedicated bounded JdbcTemplate (10s timeout, 50k maxRows)
├── controller/
│   └── EmployeeAnalyticsController.java     # REST endpoints under /api/analytics/**
├── dto/
│   ├── AnalyticsCapabilitiesDto.java
│   ├── AnalyticsErrorResponseDto.java
│   ├── AnalyticsQueryRequestDto.java
│   ├── AvailableMetricsDto.java
│   ├── ChartDatasetDto.java                 # Series, stacked bar (stack), scatter (points)
│   ├── ChartMetadataDto.java                # Date range, interval, DataAvailability, extra
│   ├── ChartResponseDto.java                # Statistical + hierarchy_tree + node_edge_graph envelope
│   ├── GenerateAnalyticsRequestDto.java
│   ├── GraphEdgeDto.java
│   ├── GraphNodeDto.java
│   ├── HierarchyNodeDto.java
│   └── ScatterPointDto.java
├── engine/
│   └── DynamicGraphGenerationEngine.java    # Centralized 9-step POST /api/analytics/generate pipeline
├── exception/
│   ├── AnalyticsException.java
│   ├── AnalyticsExceptionHandler.java       # Sanitized 4xx/5xx/503/504 handler
│   └── AnalyticsProtocolExceptionHandler.java # 405/415 handler scoped to /api/analytics/**
├── mapper/
│   ├── ChartResponseBuilder.java            # Fluent builder for all 8 ChartType formats
│   └── ChartResponseMapper.java             # Facade delegating to ChartResponseBuilder
├── model/
│   ├── AggregationInterval.java             # DAY, WEEK, MONTH, QUARTER, YEAR
│   ├── AnalyticsScope.java                  # EMPLOYEE, COMPARISON, DEPARTMENT, ORGANIZATION
│   ├── ChartType.java                       # BAR, LINE, PIE, DOUGHNUT, STACKED_BAR, SCATTER, HIERARCHY_TREE, NODE_EDGE_GRAPH
│   ├── DataAvailability.java                # AVAILABLE, PARTIAL, NO_DATA, UNAVAILABLE
│   └── MetricDefinition.java
├── monitoring/
│   └── AnalyticsQueryMonitor.java           # PII-free slow-query WARN logger & operational counters
├── registry/
│   └── MetricRegistry.java                  # Strict whitelist of 25 HRM metrics
├── repository/
│   └── AnalyticsRepository.java             # Parameterized PostgreSQL aggregation & non-PII graph SQL
├── security/
│   ├── AnalyticsAccessGuard.java            # Role + resource RBAC (batch ID checks, zero N+1)
│   └── AnalyticsRequestSizeFilter.java      # 16 KB body size cap (413 PAYLOAD_TOO_LARGE)
├── service/
│   ├── AnalyticsCatalogService.java         # Pure read-only role-aware discovery & validation
│   ├── EmployeeAnalyticsService.java        # Unified facade over individual/org/engine pipelines
│   ├── IndividualEmployeeAnalyticsService.java
│   └── OrganizationalAnalyticsService.java
└── utils/
    └── PeriodBucketingUtils.java            # Timezone-aware day/week/month/quarter/year bucketing
```

---

## 3. Centralized 9-Step Dynamic Graph-Generation Pipeline

```mermaid
flowchart TD
    A["Client Request (POST /api/analytics/generate)"] --> B["AnalyticsRequestSizeFilter (<= 16 KB)"]
    B --> C["Security.java — Clerk RS256 JWT Auth + ACTIVE User Lookup"]
    C --> D["DynamicGraphGenerationEngine"]
    D --> E["MetricRegistry Whitelist & Filter Validation"]
    E --> F["AnalyticsAccessGuard — Role & Resource RBAC"]
    F --> G["Date Range, Interval, Pagination & Auto ChartType Selection"]
    G --> H{"AnalyticsResponseCache (Permission-Scoped)"}
    H -- "Cache Hit" --> L["AnalyticsQueryMonitor + ChartResponseDto"]
    H -- "Cache Miss / Disabled" --> I["Service Dispatch: Individual vs Organizational"]
    I --> J["AnalyticsRepository via AnalyticsJdbcClient (10s timeout, parameterized SQL)"]
    J --> K["Supabase PostgreSQL 17 (hr_* tables, RLS enabled)"]
    K --> M["ChartResponseBuilder (8 Chart Types + DataAvailability)"]
    M --> L
```

---

## 4. Data Integrity & Schema-Honesty Model (`DataAvailability`)

Every analytics response explicitly distinguishes real zeros from missing data and unsupported schema metrics:

- **`AVAILABLE`:** Backing schema tables exist and matching records were found in the date range (`hasRecords: true`). A `0.0` overtime value on an existing `hr_sheet` is `AVAILABLE`.
- **`PARTIAL`:** Real records exist, but either rely on a schema proxy (e.g., `performance_history` backed by `hr_goal` + `hr_enrollment` because no `performance_review` table exists; `organization_hierarchy` backed by `hr_department` + `hr_employee` without `manager_id`) or contain open/unclosed sessions (`clock_out_at IS NULL`).
- **`NO_DATA`:** Schema supports the metric, but the employee/department has zero records in the requested range (`hasRecords: false`, `currency: null`, `null` for undefined ratios/averages).
- **`UNAVAILABLE`:** Metric cannot be computed from the current schema (`schemaSupported: false`, empty datasets/nodes, explicit `schemaNote`). Applies to `leave_balance` (no leave quota table) and `manager_subordinate_relationships` (no `manager_id` column).

---

## 5. Database & Security Boundaries

- **Core Module Isolation:** Existing HRM controllers (`Accounts`, `Attendance`, `Leave`, `Development`, `Office`, `Recruitment`, `Dashboard`, `Store`, `Fields`) remain completely unmodified. `AnalyticsJdbcClient` creates an isolated `JdbcTemplate` over the shared `DataSource` with `queryTimeout=10s`, `fetchSize=500`, and `maxRows=50000`.
- **Zero PII in Aggregates & Graphs:** `AnalyticsRepository.findHierarchyMembers`, `findVerifiedMeetingRelationships`, `findVerifiedEnrollmentRelationships`, and departmental performance/payroll queries strictly omit `email`, `phone`, `address`, `emergency_contact`, `avatar_url`, `password_hash`, and individual salary values.
- **Database-Level Aggregation:** Multi-employee comparisons, leave utilization, overtime, payroll progression/components, departmental performance (split into separate goal and enrollment `GROUP BY` queries to avoid Cartesian row inflation), and hiring/growth baselines are aggregated directly in PostgreSQL using parameterized queries.
