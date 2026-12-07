# Kanishk Services HRM — Frontend Analytics Integration Guide

This guide explains how the existing frontend (`frontend/`) can consume the backend employee analytics and dynamic graph-generation APIs using **Chart.js**, **Recharts**, or **Apache ECharts** (plus tree/graph renderers for `hierarchy_tree` and `node_edge_graph`) without modifying backend code or hardcoding employee data.

---

## 1. Authenticated API Client Helper (Clerk JWT)

All `/api/analytics/**` endpoints require the active Clerk session token in the `Authorization` header:

```javascript
async function analyticsFetch(apiBase, getClerkToken, path, options = {}) {
  const token = await getClerkToken();
  const res = await fetch(`${apiBase}${path}`, {
    ...options,
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
      ...(options.headers || {}),
    },
  });
  const payload = await res.json();
  if (!res.ok) {
    // Standardized AnalyticsErrorResponseDto: { success: false, status, errorCode, message, timestamp }
    throw Object.assign(new Error(payload.message || 'Analytics request failed'), payload);
  }
  return payload;
}
```

---

## 2. Role-Aware Metric & Chart-Type Picker (`GET /api/analytics/available-metrics`)

Fetch available metrics on dashboard load so the UI automatically renders only metrics, scopes, intervals, filters, and chart types allowed for the signed-in user (`EMPLOYEE` vs `HR`/`ADMIN`):

```javascript
const catalog = await analyticsFetch(API_BASE, getToken, '/api/analytics/available-metrics');
// catalog.role                -> "EMPLOYEE" | "HR" | "ADMIN"
// catalog.allowedScopes       -> ["employee"] or ["employee", "comparison", "department", "organization"]
// catalog.metrics             -> schema-supported metrics permitted for this user
// catalog.unavailableMetrics  -> schema-unsupported metrics (display disabled/info badge with schemaNote)
// catalog.availableChartTypes -> permitted ChartType values
// catalog.supportedFilters    -> whitelisted filter keys for this user
```

---

## 3. Requesting Dynamic Charts (`POST /api/analytics/generate`)

Use a single endpoint for all 25 registered metrics. Omit `chartType` to let the engine auto-select the best default chart, or pass any allowed override (`bar`, `line`, `pie`, `doughnut`, `stacked_bar`, `scatter`, `hierarchy_tree`, `node_edge_graph`).

```javascript
const chart = await analyticsFetch(API_BASE, getToken, '/api/analytics/generate', {
  method: 'POST',
  body: JSON.stringify({
    employeeId: selectedEmployeeId, // optional for EMPLOYEE self-service; required for HR/ADMIN employee metrics
    metric: 'monthly_attendance',
    startDate: '2026-01-01',
    endDate: '2026-03-31',
    interval: 'month',
    // chartType: 'stacked_bar',    // optional override
    // filters: { priority: 'HIGH' } // optional whitelisted filters
  }),
});
```

---

## 4. Handling Data Availability & `null` Gaps

Always inspect `chart.metadata.dataAvailability` before rendering:

| `dataAvailability` | Meaning | Recommended UI Behavior |
|---|---|---|
| `AVAILABLE` | Real records found (including legitimate `0` values like `0.0` overtime on submitted timesheets) | Render chart normally |
| `PARTIAL` | Real records exist with open sessions or schema proxy (see `metadata.schemaNote`) | Render chart + show subtle info banner with `metadata.schemaNote` |
| `NO_DATA` | Schema supports metric, but employee/department has 0 records in date range | Render friendly empty state ("No records in selected period") |
| `UNAVAILABLE` | Current schema lacks required table/column (`leave_balance`, `manager_subordinate_relationships`) | Do not render fake `0` values; display `metadata.schemaNote` |

For `line` / `bar` charts (`attendance_trends`, `salary_progression`, `performance_history`, `department_performance`), `null` inside `dataset.data` means *"no scheduled working days / no payroll run / no goals due in that period"* — configure your charting library to leave gaps (`spanGaps: false` / `connectNulls={false}`) instead of drawing a misleading drop to zero.

---

## 5. Charting Library Adapters

### A. Chart.js (Zero-Dependency Drop-In for Vanilla JS `frontend/`)

The backend's `labels` + `datasets` format maps nearly 1:1 to Chart.js:

```javascript
function toChartJsConfig(res) {
  const isStacked = res.chartType === 'stacked_bar';
  const type = isStacked ? 'bar' : res.chartType; // bar | line | pie | doughnut | scatter

  const datasets = res.datasets.map((ds) => ({
    label: ds.label,
    data: res.chartType === 'scatter' ? ds.points : ds.data,
    stack: ds.stack || undefined,
    spanGaps: false,
  }));

  return {
    type,
    data: { labels: res.labels, datasets },
    options: {
      responsive: true,
      plugins: {
        title: { display: true, text: `${res.title}${res.unit ? ` (${res.unit})` : ''}` },
      },
      scales: ['bar', 'line', 'scatter'].includes(type)
        ? { x: { stacked: isStacked }, y: { stacked: isStacked, beginAtZero: true } }
        : undefined,
    },
  };
}
```

### B. Recharts (React)

Transform columnar `labels` + `datasets` into row objects for Recharts:

```javascript
function toRechartsRows(res) {
  return res.labels.map((label, idx) => {
    const row = { label };
    for (const ds of res.datasets) {
      row[ds.label] = ds.data[idx]; // preserves null for connectNulls={false}
    }
    return row;
  });
}

// Usage for bar / stacked_bar / line:
// <BarChart data={toRechartsRows(res)}>
//   <XAxis dataKey="label" />
//   <YAxis unit={res.unit} />
//   {res.datasets.map(ds => (
//     <Bar key={ds.label} dataKey={ds.label} stackId={ds.stack || undefined} />
//   ))}
// </BarChart>
```

For `pie` / `doughnut`:
```javascript
function toRechartsPie(res) {
  const values = res.datasets[0]?.data || [];
  return res.labels.map((name, i) => ({ name, value: values[i] ?? 0 }));
}
```

### C. Apache ECharts

```javascript
function toEChartsOption(res) {
  if (res.chartType === 'pie' || res.chartType === 'doughnut') {
    const values = res.datasets[0]?.data || [];
    return {
      title: { text: res.title },
      tooltip: { trigger: 'item' },
      series: [{
        name: res.datasets[0]?.label || res.title,
        type: 'pie',
        radius: res.chartType === 'doughnut' ? ['45%', '70%'] : '70%',
        data: res.labels.map((name, i) => ({ name, value: values[i] })),
      }],
    };
  }

  if (res.chartType === 'hierarchy_tree') {
    const mapNode = (n) => ({
      name: `${n.label} (${n.role})`,
      value: n.value,
      children: (n.children || []).map(mapNode),
    });
    return {
      title: { text: res.title },
      tooltip: { trigger: 'item' },
      series: [{ type: 'tree', data: [mapNode(res.hierarchy)], expandAndCollapse: true }],
    };
  }

  if (res.chartType === 'node_edge_graph') {
    return {
      title: { text: res.title },
      tooltip: {},
      series: [{
        type: 'graph',
        layout: 'force',
        roam: true,
        label: { show: true },
        data: (res.nodes || []).map((n) => ({ id: n.id, name: n.label, category: n.type })),
        links: (res.edges || []).map((e) => ({ source: e.source, target: e.target, value: e.relation })),
      }],
    };
  }

  const isStacked = res.chartType === 'stacked_bar';
  const seriesType = res.chartType === 'scatter' ? 'scatter' : (isStacked ? 'bar' : res.chartType);
  return {
    title: { text: res.title },
    tooltip: { trigger: 'axis' },
    legend: { data: res.datasets.map((d) => d.label) },
    xAxis: { type: res.chartType === 'scatter' ? 'value' : 'category', data: res.chartType === 'scatter' ? undefined : res.labels },
    yAxis: { type: 'value', name: res.unit || '' },
    series: res.datasets.map((ds) => ({
      name: ds.label,
      type: seriesType,
      stack: ds.stack || undefined,
      connectNulls: false,
      data: res.chartType === 'scatter' ? ds.points.map((p) => [p.x, p.y]) : ds.data,
    })),
  };
}
```

---

## 6. Pagination for Large Graphs & Hierarchies

For `organization_hierarchy` and `employee_relationship_graph`, check `res.metadata.extra.pagination` (`page`, `size`, `totalEmployees`, `returnedEmployees`, `totalPages`, `truncated`) and pass `page` and `size` (`<= 500`) to load additional slices without overloading browser rendering.
