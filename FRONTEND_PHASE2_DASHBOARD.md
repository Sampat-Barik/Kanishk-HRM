# Kanishk Services HRM — Phase 2 Dashboard & Dynamic Analytics Implementation

## 1. Verified Backend Analytics Integration

All Phase 2 visualizations consume real, Clerk-authenticated REST endpoints from `EmployeeAnalyticsController` (`/api/analytics/**`) backed by live Supabase PostgreSQL records — zero hardcoded datasets, zero synthetic trends, and zero use of Graphify in the browser:

| Endpoint | Role Scope | Consumed By |
| :--- | :--- | :--- |
| `GET /api/analytics/available-metrics` | `EMPLOYEE`, `HR`, `ADMIN` | Interactive Analytics Explorer catalog picker (role-scoped whitelisted metrics & chart types) |
| `GET /api/analytics/organization/overview` | `HR`, `ADMIN` | Executive 12-column Bento dashboard (current window + optional preceding comparison window) |
| `POST /api/analytics/generate` | Role-scoped | Interactive Analytics Explorer structured query builder & chart type switcher |
| `GET /api/analytics/employees/{id}/overview` | Own ID (`EMPLOYEE`) / Any (`HR`, `ADMIN`) | Employee self-service Bento dashboard & Employee-Specific Dynamic Analytics Drawer |
| `GET /api/analytics/employees/{id}/reporting-hierarchy` | Role-scoped | Employee Drawer Relationships tab (authentic `UNAVAILABLE` schema note rendered cleanly) |
| Core HRM REST (`/api/dashboard`, `/api/employees`, `/api/departments`) | Authenticated | Live approval queues, directory pulse, and non-fictional fallback if `/api/analytics` is not mounted on the active preview host |

---

## 2. Asymmetrical 12-Column Bento Dashboard Architecture

### Top Analytics Control Bar
- **Overview Heading** with live date subtitle and one-click Refresh trigger (`#refreshAnalyticsBtn`).
- **Date Range Selector (`#dashDatePreset`):** Last 30 days, Last 90 days, Last 6 months, Year to date, Last 12 months, or Custom start/end dates (`#dashStartDate`, `#dashEndDate`).
- **Comparison Period Selector (`#dashCompareMode`):** `Previous period` (calculates exact preceding window for verified comparison deltas) or `No comparison`.
- **Aggregation Interval Selector (`#dashInterval`):** `day`, `week`, `month`, `quarter`, `year`.
- **Functional Customize Widgets Button (`#customizeWidgetsBtn`):** Opens `#widgetManagerModal` to show/hide optional panels, reorder widgets, or reset defaults — persisting **only** non-sensitive `{ order, hidden }` layout preferences in `localStorage['kanishk_hrm_dashboard_layout']`.

### Desktop 12-Column Composition (HR / Admin Executive View)
- **Row 1 (`8 + 4`):**
  - **Primary Workforce Analytics Panel (`#hrFunnelCard`, 8 cols):** Custom Zentra-inspired electric-blue striped SVG columns (`<pattern>` diagonal white stripes, vertical gradient fade, solid active column highlight, pill cap indicator, hover column de-emphasis, floating pill tooltip) + **Integrated Collapsible Analytics Explorer** (`#analyticsExplorer`) with structured metric/department/employee/multi-employee/chart-type controls and quick `/metric` chips.
  - **Workforce Summary Panel (`#hrVolumeCard`, 4 cols):** Oversized tabular active/total workforce metric, verified comparison badge, and diagonal-textured green/blue/pink horizontal progress bars over a consistent `totalEmployees` denominator.
- **Row 2 (`3 + 5 + 4`):**
  - **Retention & Headcount Step Chart (`#bentoRetentionCard`, 3 cols):** Zentra pink stepped SVG visualization (`#EC4899`) with thin vertically striped fading area fill, peak value pill, and documented backend retention formula note.
  - **Stacked Dot-Matrix Microcharts (`#hrKpiGrid`, 5 cols):** Two proportional `DotMatrixChart` cards (Emerald Green Attendance Activity & Electric Blue Onboarding/Headcount) with peak-bucket pills, documented dot scale in hover tooltips, and period comparison values.
  - **Single Distinctive Premium Insights Card (`#hrInsightCard`, 4 cols):** Layered deep navy, muted blue, warm cream, and soft orange gradient with lightweight inline SVG `feTurbulence` grain and geometric contours, cycling through 3 strictly factual, live-data insights with high-contrast white typography.
- **Row 3 (`3 + 3 + 3 + 3`):**
  - **Department Distribution (`#bentoDeptDistCard`):** Doughnut visualization with interactive legend.
  - **Leave & Approvals (`#bentoLeaveOverviewCard`):** Live pending workflow count + direct queue shortcuts.
  - **Payroll Spend (`#bentoPayrollDistCard`):** Departmental payroll bar chart formatted in Indian Rupees (`₹` lakh/crore grouping via `en-IN`).
  - **Employee Pulse (`#bentoRecentActivityCard`):** Active staff list with 1-click **Analytics** buttons launching the individual analytics drawer.

---

## 3. Generic SVG Chart Rendering Engine (`frontend/charts-engine.js`)

Zero-dependency reusable engine (`window.KanishkCharts`) supporting **12 chart types**:
`zentra_bar`, `bar`, `stacked_bar`, `line`, `area`, `step`, `pie`, `doughnut`, `scatter`, `dot_matrix`, `progress_distribution`, `hierarchy_tree`, and `node_edge_graph`.

- Honors `metadata.dataAvailability` (`AVAILABLE`, `PARTIAL` with subtle schema banner, `NO_DATA` empty state, `UNAVAILABLE` schema-note state).
- Preserves `null` data gaps on line/step charts without misleading drops to zero.
- Formats Indian currency (`INR`) using `Intl.NumberFormat('en-IN')`, plus percentages, hours, days, and compact axis ticks (`L` / `Cr` / `k`).
- Provides skeleton loading, retryable error states, accessible `role="img"` summaries, hover/keyboard focus tooltips, and `prefers-reduced-motion` support.

---

## 4. Employee-Specific Dynamic Analytics Drawer (`#empAnalyticsDrawer`)

- Accessible from every row in **Employee Directory** (`Analytics` button) and the dashboard **Employee Pulse** card.
- Includes live employee switcher (`#empDrawerSelect`), date range & interval selectors, KPI summary strip, and 6 analytical tabs (`Attendance`, `Hours & Overtime`, `Leave`, `Payroll`, `Performance`, `Relationships`).
- Uses `AbortController` to cancel stale in-flight requests immediately when switching employees rapidly.
- Automatically purges all cached employee analytics state on logout (`signOutLocal`).

---

## 5. Files Created & Modified in Phase 2

| File | Action | Purpose |
| :--- | :--- | :--- |
| `frontend/charts-engine.js` | **Created** | Generic zero-dependency SVG chart rendering engine (12 chart types, patterns, tooltips, INR formatting, states). |
| `frontend/dashboard-analytics.js` | **Created** | Live `/api/analytics/**` integration, Bento dashboard controller, Interactive Explorer, Widget Manager, and Employee Analytics Drawer. |
| `frontend/index.html` | **Modified** | Upgraded `#dashboardSection` to asymmetrical 12-column Bento grid with global timeframe controls, Explorer, `#widgetManagerModal`, and `#empAnalyticsDrawer`. |
| `frontend/style.css` | **Modified** | Added Zentra visualization styling, Explorer styling, single Premium Insights Card gradient/grain/contours, Dot-Matrix, Progress Distribution, Hierarchy/Graph, Drawer, and responsive breakpoints. |
| `FRONTEND_PHASE2_DASHBOARD.md` | **Created** | Phase 2 architecture and verification documentation. |

---

## 6. Verification Summary

- **JS Syntax (`node --check`):** `charts-engine.js` and `dashboard-analytics.js` passed with zero errors.
- **DOM & CSS Integrity:** `0` missing static IDs across `app.js`, `ui-shell.js`, and `dashboard-analytics.js`; balanced braces in `tokens.css` & `style.css`; `0` emojis across all 7 frontend files.
- **Chart Engine Functional Suite:** Verified all 12 chart types, `null` gap handling, `NO_DATA`, `UNAVAILABLE`, `PARTIAL`, and Indian INR formatting (`₹1,25,450`).
- **Maven Build & Backend Tests:** Verified via `.\mvnw.cmd clean package` (`BUILD SUCCESS`, all 26 JUnit analytics/security tests passing, all 9 frontend assets bundled into `target/classes/static/hrm`).
