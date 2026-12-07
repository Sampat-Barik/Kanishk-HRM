# Kanishk Services HRM — Employee Analytics API Documentation

**Base Path:** `/api/analytics`  
**Authentication:** Required on all endpoints (`Authorization: Bearer <Clerk RS256 JWT>`)  
**Content-Type:** `application/json` (max request body size: `16 KB`)  
**Data Source:** Live Supabase PostgreSQL (`hr_*` tables)

---

## 1. Authentication & Authorization Model

Every `/api/analytics/**` request is authenticated by `Security.java` (Clerk RS256 JWT verifier checking `alg=RS256`, `iss`, optional `aud`, `exp`, `nbf`, `kid`, RSA signature, and `ACTIVE` user status in `hr_user`), then authorized by `AnalyticsAccessGuard`:

| Role | Individual Employee Scope | Comparison Scope | Department Scope | Organization & Graph Scope | Admin Telemetry & Cache |
|---|---|---|---|---|---|
| `EMPLOYEE` | Own `employeeId` only (`403` for any other ID) | `403` | `403` | `403` | `403` |
| `HR` | Any valid employee (`404` if unknown) | Allowed (up to 10 IDs) | Allowed | Allowed | `403` |
| `ADMIN` | Any valid employee (`404` if unknown) | Allowed (up to 10 IDs) | Allowed | Allowed | Allowed |

---

## 2. Endpoint Catalog

### A. Discovery & Capabilities

| Method | Path | Roles | Description |
|---|---|---|---|
| `GET` | `/api/analytics/available-metrics` | `EMPLOYEE`, `HR`, `ADMIN` | Role-scoped discovery returning only metrics, scopes, intervals, filters, and chart types permitted for the authenticated user. Optional query params: `scope`, `chartType`. |
| `GET` | `/api/analytics/capabilities` | `EMPLOYEE`, `HR`, `ADMIN` | Supported chart types (8), intervals (5), scopes (4), total metric count (25), and data source (`Supabase`). |
| `GET` | `/api/analytics/metrics` | `EMPLOYEE`, `HR`, `ADMIN` | Role-filtered list of registered metric definitions (`EMPLOYEE` sees employee-scoped definitions only). Optional: `scope`, `chartType`. |
| `GET` | `/api/analytics/metrics/{metricCode}` | `EMPLOYEE`, `HR`, `ADMIN` | Detailed definition for a single whitelisted metric (`400 UNREGISTERED_METRIC` if unknown; `403` if outside caller role). |

### B. Centralized Dynamic Graph-Generation Engine

| Method | Path | Roles | Description |
|---|---|---|---|
| `POST` | `/api/analytics/generate` | `EMPLOYEE`, `HR`, `ADMIN` (metric-scoped) | Unified 9-step dynamic graph generator supporting all 25 registered metrics, auto chart-type selection, explicit chart overrides, intervals, date ranges, pagination, and whitelisted filters. |

### C. Individual Employee Analytics

| Method | Path | Query Params | Default Chart |
|---|---|---|---|
| `GET` | `/api/analytics/employees/{employeeId}/overview` | `startDate`, `endDate`, `interval`/`groupBy` | Composite bundle (11 charts) |
| `GET` | `/api/analytics/employees/{employeeId}/attendance` | `startDate`, `endDate`, `interval`/`groupBy`, `metric`, `chartType` | `bar` |
| `GET` | `/api/analytics/employees/{employeeId}/attendance/trends` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `line` |
| `GET` | `/api/analytics/employees/{employeeId}/attendance/distribution` | `startDate`, `endDate`, `chartType` | `doughnut` |
| `GET` | `/api/analytics/employees/{employeeId}/leaves` | `startDate`, `endDate`, `interval`/`groupBy`, `metric`, `chartType` | `pie` |
| `GET` | `/api/analytics/employees/{employeeId}/leave-balance` | `startDate`, `endDate` | `bar` (`UNAVAILABLE` — no quota table) |
| `GET` | `/api/analytics/employees/{employeeId}/working-hours` | `startDate`, `endDate`, `interval`/`groupBy`, `metric`, `chartType` | `line` |
| `GET` | `/api/analytics/employees/{employeeId}/overtime` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/employees/{employeeId}/payroll` | `startDate`, `endDate`, `interval`/`groupBy`, `metric`, `chartType` | `line` |
| `GET` | `/api/analytics/employees/{employeeId}/payroll/breakdown` | `startDate`, `endDate`, `chartType` | `doughnut` |
| `GET` | `/api/analytics/employees/{employeeId}/performance` | `startDate`, `endDate`, `interval`/`groupBy`, `metric`, `chartType` | `bar` |
| `GET` | `/api/analytics/employees/{employeeId}/performance/history` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `line` (`PARTIAL` — `hr_goal`/`hr_enrollment`) |
| `GET` | `/api/analytics/employees/{employeeId}/tasks` | `startDate`, `endDate`, `chartType` | `bar` |
| `GET` | `/api/analytics/employees/{employeeId}/reporting-hierarchy` | `startDate`, `endDate` | `node_edge_graph` (`UNAVAILABLE` — no `manager_id`) |

### D. Comparative, Departmental & Organizational Analytics (`ADMIN`, `HR`)

| Method | Path | Query Params | Default Chart |
|---|---|---|---|
| `GET` | `/api/analytics/employees/compare` | `employeeIds` (1–10 UUIDs), `metric`, `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/departments/distribution` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/departments/attendance` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/departments/payroll` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/departments/performance` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/departments/{departmentId}` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | Composite department bundle |
| `GET` | `/api/analytics/departments/{departmentId}/attendance` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/departments/{departmentId}/payroll` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `line` |
| `GET` | `/api/analytics/departments/{departmentId}/performance` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/departments/{departmentId}/hierarchy` | `startDate`, `endDate`, `page`, `size` (1–500) | `hierarchy_tree` |
| `GET` | `/api/analytics/departments/{departmentId}/relationship-graph` | `startDate`, `endDate`, `page`, `size` (1–500) | `node_edge_graph` |
| `GET` | `/api/analytics/organization/overview` | `startDate`, `endDate`, `interval`/`groupBy` | Composite org KPI + 10 charts |
| `GET` | `/api/analytics/organization/joining-trends` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `line` |
| `GET` | `/api/analytics/organization/workforce-growth` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `line` |
| `GET` | `/api/analytics/organization/retention-attrition` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `line` |
| `GET` | `/api/analytics/organization/payroll-expenditure` | `startDate`, `endDate`, `interval`/`groupBy`, `chartType` | `bar` |
| `GET` | `/api/analytics/organization/hierarchy` | `startDate`, `endDate`, `page`, `size` (1–500) | `hierarchy_tree` |
| `GET` | `/api/analytics/organization/relationship-graph` | `startDate`, `endDate`, `page`, `size` (1–500) | `node_edge_graph` |
| `GET` | `/api/analytics/organization/reporting-hierarchy` | `startDate`, `endDate` | `node_edge_graph` (`UNAVAILABLE`) |

### E. Operational Telemetry & Cache (`ADMIN` Only)

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/analytics/health/metrics` | PII-free query latency counters, slow-query count, timeout/row caps, and cache statistics. |
| `POST` | `/api/analytics/cache/invalidate` | Clears all cached analytics responses across all permission partitions. |

---

## 3. Whitelisted Metrics Registry (25 Metrics)

| Metric Code | Scope | Default Chart | Allowed Chart Types | Intervals | Schema Supported |
|---|---|---|---|---|---|
| `monthly_attendance` | `employee` | `bar` | `bar`, `stacked_bar`, `line` | `day`, `week`, `month`, `quarter`, `year` | Yes |
| `attendance_history` | `employee` | `bar` | `bar`, `stacked_bar`, `line` | `day`, `week`, `month`, `quarter`, `year` | Yes |
| `attendance_trends` | `employee` | `line` | `line`, `bar`, `scatter` | `day`, `week`, `month`, `quarter`, `year` | Yes |
| `present_vs_absent` | `employee` | `doughnut` | `doughnut`, `pie`, `bar` | `month`, `quarter`, `year` | Yes |
| `leave_utilization` | `employee` | `pie` | `pie`, `doughnut`, `bar`, `stacked_bar` | `day`, `week`, `month`, `quarter`, `year` | Yes |
| `leave_balance` | `employee` | `bar` | `bar`, `doughnut` | `month`, `quarter`, `year` | **No (`UNAVAILABLE`)** |
| `monthly_working_hours` | `employee` | `line` | `line`, `bar`, `scatter` | `day`, `week`, `month`, `quarter`, `year` | Yes |
| `overtime_history` | `employee` | `bar` | `bar`, `stacked_bar`, `line` | `day`, `week`, `month`, `quarter`, `year` | Yes |
| `salary_progression` | `employee` | `line` | `line`, `bar` | `month`, `quarter`, `year` | Yes |
| `salary_component_breakdown` | `employee` | `doughnut` | `doughnut`, `pie`, `stacked_bar`, `bar` | `month`, `quarter`, `year` | Yes |
| `performance_history` | `employee` | `line` | `line`, `bar`, `scatter` | `month`, `quarter`, `year` | Yes (`PARTIAL` proxy) |
| `task_completion` | `employee` | `bar` | `bar`, `stacked_bar`, `doughnut`, `pie` | `month`, `quarter`, `year` | Yes |
| `training_completion` | `employee` | `bar` | `bar`, `doughnut` | `month`, `quarter`, `year` | Yes |
| `employee_comparison` | `comparison` | `bar` | `bar`, `stacked_bar`, `line`, `scatter` | `month`, `quarter`, `year` | Yes |
| `department_attendance` | `department` | `bar` | `bar`, `stacked_bar`, `line` | `day`, `week`, `month`, `quarter`, `year` | Yes |
| `department_performance` | `department` | `bar` | `bar`, `stacked_bar`, `line` | `month`, `quarter`, `year` | Yes (`PARTIAL` proxy) |
| `department_payroll` | `department` | `line` | `line`, `bar`, `stacked_bar` | `month`, `quarter`, `year` | Yes |
| `department_employee_distribution` | `organization` | `bar` | `bar`, `stacked_bar`, `pie`, `doughnut` | `month`, `quarter`, `year` | Yes |
| `employee_joining_trends` | `organization` | `line` | `line`, `bar` | `month`, `quarter`, `year` | Yes |
| `workforce_growth` | `organization` | `line` | `line`, `bar`, `stacked_bar` | `month`, `quarter`, `year` | Yes |
| `employee_retention_attrition` | `organization` | `line` | `line`, `stacked_bar`, `bar` | `month`, `quarter`, `year` | Yes |
| `department_payroll_expenditure` | `organization` | `bar` | `bar`, `stacked_bar`, `doughnut`, `pie` | `month`, `quarter`, `year` | Yes |
| `organization_hierarchy` | `organization` | `hierarchy_tree` | `hierarchy_tree`, `node_edge_graph` | `month`, `quarter`, `year` | Yes (`PARTIAL` dept tree) |
| `employee_relationship_graph` | `organization` | `node_edge_graph` | `node_edge_graph`, `hierarchy_tree` | `month`, `quarter`, `year` | Yes |
| `manager_subordinate_relationships` | `organization` | `node_edge_graph` | `node_edge_graph`, `hierarchy_tree` | `month`, `quarter`, `year` | **No (`UNAVAILABLE`)** |

---

## 4. Parameter Limits & Whitelisted Filters

- **Date ranges:** ISO `YYYY-MM-DD`; `endDate >= startDate`; max window `1,826 days` (5 years); max `day` interval window `366 days`.
- **Comparison IDs:** 1–10 distinct UUIDs.
- **Pagination (`page`, `size`):** `page >= 0`, `1 <= size <= 500` (default `250` for graph/hierarchy endpoints).
- **Whitelisted `filters` keys (max 10 entries; any other key returns `400 UNSUPPORTED_FILTER`):**
  - `employmentStatus`: `ACTIVE` | `INACTIVE` | `TERMINATED`
  - `location`: `ONSITE` | `REMOTE`
  - `leaveStatus`: `APPROVED` | `PENDING` | `REJECTED` | `CANCELLED`
  - `leaveType`: `[A-Za-z0-9 _-]{1,80}`
  - `priority`: `LOW` | `MEDIUM` | `HIGH`
  - `comparisonMetric`: `working_hours` | `attendance` | `overtime` | `leaves` | `payroll` | `goals`

---

## 5. Sample Requests & Standardized Responses (Sanitized)

### Example 1 — `POST /api/analytics/generate` (Statistical Bar Chart, Auto-Selected)

**Request:**
```json
{
  "employeeId": "00000000-0000-0000-0000-000000000101",
  "metric": "monthly_attendance",
  "startDate": "2026-01-01",
  "endDate": "2026-03-31",
  "interval": "month"
}
```

**Response (`200 OK`):**
```json
{
  "success": true,
  "employeeId": "00000000-0000-0000-0000-000000000101",
  "departmentId": null,
  "scope": "employee",
  "metric": "attendance_history",
  "chartType": "bar",
  "title": "Monthly Attendance",
  "unit": "days",
  "labels": ["Jan 2026", "Feb 2026", "Mar 2026"],
  "datasets": [
    { "label": "Days Present", "data": [18, 19, 20], "unit": "days" },
    { "label": "Days Absent", "data": [1, 0, 1], "unit": "days" },
    { "label": "Approved Leave", "data": [2, 1, 1], "unit": "days" }
  ],
  "metadata": {
    "startDate": "2026-01-01",
    "endDate": "2026-03-31",
    "groupBy": "month",
    "interval": "month",
    "unit": "days",
    "generatedAt": "2026-12-07T09:45:00Z",
    "source": "Supabase",
    "executionTimeMs": 6,
    "recordCount": 61,
    "dataAvailability": "AVAILABLE",
    "schemaSupported": true,
    "hasRecords": true,
    "currency": null,
    "schemaNote": null,
    "extra": {
      "scheduledWorkingDays": 63,
      "engine": "DynamicGraphGenerationEngine",
      "autoSelectedChartType": true,
      "resolvedChartType": "bar"
    }
  }
}
```

### Example 2 — `POST /api/analytics/generate` (Verified Node-Edge Relationship Graph)

**Request:**
```json
{
  "metric": "employee_relationship_graph",
  "departmentId": "00000000-0000-0000-0000-000000000010",
  "filters": { "location": "REMOTE", "employmentStatus": "ACTIVE" },
  "page": 0,
  "size": 100
}
```

**Response (`200 OK`):**
```json
{
  "success": true,
  "employeeId": null,
  "departmentId": "00000000-0000-0000-0000-000000000010",
  "scope": "department",
  "metric": "employee_relationship_graph",
  "chartType": "node_edge_graph",
  "title": "Employee & Module Relationship Graph",
  "unit": "nodes",
  "labels": [],
  "datasets": [],
  "nodes": [
    { "id": "dept:00000000-0000-0000-0000-000000000010", "label": "Engineering", "type": "DEPARTMENT", "group": "Organization" },
    { "id": "emp:00000000-0000-0000-0000-000000000101", "label": "Sample Employee", "type": "EMPLOYEE", "group": "Engineering", "attributes": { "employeeCode": "EMP-101", "position": "Engineer", "location": "REMOTE", "employmentStatus": "ACTIVE" } },
    { "id": "mod:00000000-0000-0000-0000-000000000301", "label": "Security Fundamentals", "type": "TRAINING_MODULE", "group": "Development", "attributes": { "mandatory": true } }
  ],
  "edges": [
    { "source": "emp:00000000-0000-0000-0000-000000000101", "target": "dept:00000000-0000-0000-0000-000000000010", "relation": "MEMBER_OF", "weight": 1, "label": "Member of Engineering" },
    { "source": "emp:00000000-0000-0000-0000-000000000101", "target": "mod:00000000-0000-0000-0000-000000000301", "relation": "ENROLLED_IN", "weight": 100, "label": "COMPLETED" }
  ],
  "metadata": {
    "source": "Supabase",
    "dataAvailability": "AVAILABLE",
    "schemaSupported": true,
    "hasRecords": true,
    "extra": {
      "pagination": { "page": 0, "size": 100, "totalEmployees": 1, "returnedEmployees": 1, "totalPages": 1, "truncated": false },
      "appliedFilters": { "location": "REMOTE", "employmentStatus": "ACTIVE" },
      "engine": "DynamicGraphGenerationEngine",
      "autoSelectedChartType": true
    }
  }
}
```

### Example 3 — Standardized Error Response

```json
{
  "success": false,
  "status": 400,
  "errorCode": "UNREGISTERED_METRIC",
  "message": "Metric 'SELECT * FROM hr_payroll' is not in the validated analytics registry.",
  "timestamp": "2026-12-07T09:45:10Z"
}
```

| HTTP Status | Error Codes |
|---|---|
| `400` | `MISSING_REQUEST`, `MISSING_METRIC`, `UNREGISTERED_METRIC`, `INVALID_METRIC_LENGTH`, `INCOMPATIBLE_CHART_TYPE`, `INVALID_CHART_TYPE`, `INVALID_INTERVAL`, `UNSUPPORTED_INTERVAL`, `INVALID_DATE`, `INVALID_DATE_RANGE`, `DATE_RANGE_TOO_LARGE`, `DAILY_RANGE_TOO_LARGE`, `UNSUPPORTED_FILTER`, `INVALID_FILTER_VALUE`, `TOO_MANY_FILTERS`, `INVALID_PAGINATION`, `MISSING_EMPLOYEE_ID`, `MISSING_EMPLOYEE_IDS`, `TOO_MANY_EMPLOYEES`, `INVALID_PARAMETER`, `MISSING_PARAMETER`, `MALFORMED_REQUEST_BODY` |
| `401` | Unauthenticated / expired / invalid / tampered Clerk JWT or disabled user |
| `403` | `FORBIDDEN`, `FORBIDDEN_ANALYTICS_SCOPE`, `FORBIDDEN_EMPLOYEE_ANALYTICS`, `FORBIDDEN_COMPARISON`, `FORBIDDEN_DEPARTMENT_ANALYTICS`, `FORBIDDEN_ORGANIZATION_ANALYTICS`, `FORBIDDEN_PAYROLL_ANALYTICS`, `EMPLOYEE_PROFILE_MISSING` |
| `404` | `EMPLOYEE_NOT_FOUND`, `DEPARTMENT_NOT_FOUND` |
| `405` / `413` / `415` | `METHOD_NOT_ALLOWED`, `PAYLOAD_TOO_LARGE`, `UNSUPPORTED_MEDIA_TYPE` |
| `500` / `503` / `504` | `ANALYTICS_DATA_ERROR`, `INTERNAL_ANALYTICS_ERROR`, `DATABASE_UNAVAILABLE`, `QUERY_TIMEOUT` |
