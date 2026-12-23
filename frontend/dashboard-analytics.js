/* ==========================================================================
   Kanishk Services HRM — Phase 2 Dashboard & Dynamic Employee Analytics
   Connects the Asymmetrical 12-Column Bento Dashboard, Interactive Analytics
   Explorer, Widget Customization Manager, and Employee-Specific Analytics
   Drawer directly to /api/analytics/** (Clerk JWT authenticated, Supabase DB).
   ========================================================================== */
(function () {
    'use strict';

    const LAYOUT_STORAGE_KEY = 'kanishk_hrm_dashboard_layout';
    const DEFAULT_WIDGETS = [
        { id: 'primary_workforce',     label: 'Primary Workforce Analytics & Explorer', required: true },
        { id: 'workforce_summary',     label: 'Workforce Summary (Headcount & Split)',  required: false },
        { id: 'retention_step',        label: 'Retention & Headcount Step Chart',       required: false },
        { id: 'dotmatrix_microcharts', label: 'Attendance & Onboarding Dot-Matrices',   required: false },
        { id: 'premium_insights',      label: 'Premium Workforce Insights',             required: false },
        { id: 'dept_distribution',     label: 'Department Distribution',                required: false },
        { id: 'leave_overview',        label: 'Leave & Approvals Queue',                required: false },
        { id: 'payroll_distribution',  label: 'Payroll Spend (INR)',                    required: false },
        { id: 'recent_activity',       label: 'Employee Pulse & Quick Analytics',       required: false }
    ];

    const state = {
        datePreset: '90d',
        startDate: '',
        endDate: '',
        compareMode: 'previous',
        interval: 'month',
        catalog: null,
        employees: [],
        departments: [],
        lastDashboardPayload: null,
        lastOrgOverview: null,
        lastPrevOverview: null,
        lastPrimaryChart: null,
        lastEmpOverview: null,
        activeExplorerMetric: 'department_attendance',
        primaryChartOverride: 'zentra_bar',
        activeInsightSlide: 0,
        insightSlides: [],
        analyticsApiAvailable: true,
        dashboardAbort: null,
        explorerAbort: null,
        empDrawerAbort: null,
        empDrawerEmployeeId: null,
        empDrawerOverview: null,
        empDrawerTab: 'profile',
        empDrawerReporting: null,
        layoutPrefs: null
    };

    function esc(v) {
        if (v == null) return '';
        return String(v)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    function isoDate(d) {
        return d.toISOString().slice(0, 10);
    }

    function computeDateWindow(preset, customStart, customEnd) {
        const end = customEnd ? new Date(customEnd + 'T00:00:00Z') : new Date();
        const safeEnd = Number.isNaN(end.getTime()) ? new Date() : end;
        const start = new Date(safeEnd.getTime());

        if (preset === 'custom' && customStart) {
            const cs = new Date(customStart + 'T00:00:00Z');
            if (!Number.isNaN(cs.getTime()) && cs <= safeEnd) {
                return buildWindowWithPrev(cs, safeEnd);
            }
        }
        if (preset === '30d') start.setUTCDate(start.getUTCDate() - 29);
        else if (preset === '90d') start.setUTCDate(start.getUTCDate() - 89);
        else if (preset === '6m') start.setUTCMonth(start.getUTCMonth() - 6);
        else if (preset === 'ytd') { start.setUTCMonth(0, 1); }
        else if (preset === '12m') start.setUTCFullYear(start.getUTCFullYear() - 1);
        else start.setUTCDate(start.getUTCDate() - 89);

        return buildWindowWithPrev(start, safeEnd);
    }

    function buildWindowWithPrev(start, end) {
        const spanMs = Math.max(86400000, end.getTime() - start.getTime());
        const prevEnd = new Date(start.getTime() - 86400000);
        const prevStart = new Date(prevEnd.getTime() - spanMs);
        return {
            startDate: isoDate(start),
            endDate: isoDate(end),
            prevStartDate: isoDate(prevStart),
            prevEndDate: isoDate(prevEnd)
        };
    }

    /* ----------------------------------------------------------------------
       1. Authenticated Analytics API Fetch (Clerk JWT + AbortController)
       ---------------------------------------------------------------------- */
    function resolveAnalyticsBase() {
        if (window.HRM_ANALYTICS_API_BASE) {
            return String(window.HRM_ANALYTICS_API_BASE).trim().replace(/\/+$/, '');
        }
        if (typeof API_BASE !== 'undefined' && API_BASE) {
            return String(API_BASE).trim().replace(/\/+$/, '');
        }
        return '/api';
    }

    async function analyticsFetch(path, { method = 'GET', body, signal } = {}) {
        const base = resolveAnalyticsBase();
        const headers = {};
        let token = null;
        if (typeof clerkInstance !== 'undefined' && clerkInstance?.session) {
            token = await clerkInstance.session.getToken();
            if (!token) token = await clerkInstance.session.getToken({ skipCache: true }).catch(() => null);
        }
        if (token) headers['Authorization'] = 'Bearer ' + token;
        if (body !== undefined) headers['Content-Type'] = 'application/json';

        const timeoutCtrl = new AbortController();
        const timeoutId = setTimeout(() => timeoutCtrl.abort(), 6000);
        const onAbort = () => timeoutCtrl.abort();
        if (signal) {
            if (signal.aborted) timeoutCtrl.abort();
            else signal.addEventListener('abort', onAbort, { once: true });
        }

        let response;
        try {
            response = await fetch(base + path, {
                method,
                headers,
                signal: timeoutCtrl.signal,
                body: body === undefined ? undefined : JSON.stringify(body)
            });
        } finally {
            clearTimeout(timeoutId);
            if (signal) signal.removeEventListener('abort', onAbort);
        }

        const contentType = response.headers.get('content-type') || '';
        const payload = contentType.includes('application/json')
            ? await response.json().catch(() => ({}))
            : await response.text().catch(() => '');

        if (!response.ok) {
            const err = new Error(payload?.message || payload?.error || response.statusText || 'Analytics request failed');
            err.status = response.status;
            err.errorCode = payload?.errorCode;
            throw err;
        }
        return payload;
    }

    function isHrRole() {
        return typeof isHRUser !== 'undefined' ? Boolean(isHRUser) : document.body.classList.contains('show-hr-only');
    }

    /* ----------------------------------------------------------------------
       2. Non-Sensitive Dashboard Layout Preferences (Show/Hide/Reorder)
       ---------------------------------------------------------------------- */
    function loadLayoutPrefs() {
        const defaultIds = DEFAULT_WIDGETS.map(w => w.id);
        try {
            const raw = localStorage.getItem(LAYOUT_STORAGE_KEY);
            if (!raw) return { order: defaultIds, hidden: [] };
            const parsed = JSON.parse(raw);
            const order = Array.isArray(parsed.order)
                ? parsed.order.filter(id => defaultIds.includes(id))
                : [];
            defaultIds.forEach(id => { if (!order.includes(id)) order.push(id); });
            const hidden = Array.isArray(parsed.hidden)
                ? parsed.hidden.filter(id => defaultIds.includes(id) && id !== 'primary_workforce')
                : [];
            return { order, hidden };
        } catch (_) {
            return { order: defaultIds, hidden: [] };
        }
    }

    function saveLayoutPrefs(prefs) {
        state.layoutPrefs = prefs;
        try {
            localStorage.setItem(LAYOUT_STORAGE_KEY, JSON.stringify({
                order: prefs.order,
                hidden: prefs.hidden
            }));
        } catch (_) {}
    }

    function applyWidgetLayout() {
        const container = document.getElementById('hrDashboard');
        if (!container) return;
        const prefs = state.layoutPrefs || loadLayoutPrefs();
        state.layoutPrefs = prefs;

        const map = new Map();
        container.querySelectorAll('.bento-widget[data-widget-id]').forEach(el => {
            map.set(el.getAttribute('data-widget-id'), el);
        });

        prefs.order.forEach(id => {
            const el = map.get(id);
            if (!el) return;
            const isHidden = prefs.hidden.includes(id) && id !== 'primary_workforce';
            el.classList.toggle('is-widget-hidden', isHidden);
            container.appendChild(el);
        });
    }

    function renderWidgetManagerModal() {
        const list = document.getElementById('widgetManagerList');
        if (!list) return;
        const prefs = state.layoutPrefs || loadLayoutPrefs();
        const defMap = Object.fromEntries(DEFAULT_WIDGETS.map(w => [w.id, w]));

        list.innerHTML = prefs.order.map((id, idx) => {
            const def = defMap[id];
            if (!def) return '';
            const visible = !prefs.hidden.includes(id);
            return `
                <div class="widget-pref-row" data-pref-id="${esc(id)}">
                    <label class="widget-pref-toggle">
                        <input type="checkbox" ${visible ? 'checked' : ''} ${def.required ? 'disabled' : ''} data-toggle-widget="${esc(id)}">
                        <span>${esc(def.label)}</span>
                        ${def.required ? '<span class="widget-pref-tag">Core</span>' : ''}
                    </label>
                    <div class="widget-pref-order">
                        <button type="button" class="icon-btn icon-btn--sm" data-move-widget="${esc(id)}" data-dir="-1" ${idx === 0 ? 'disabled' : ''} aria-label="Move ${esc(def.label)} up" title="Move up">
                            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="18 15 12 9 6 15"></polyline></svg>
                        </button>
                        <button type="button" class="icon-btn icon-btn--sm" data-move-widget="${esc(id)}" data-dir="1" ${idx === prefs.order.length - 1 ? 'disabled' : ''} aria-label="Move ${esc(def.label)} down" title="Move down">
                            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="6 9 12 15 18 9"></polyline></svg>
                        </button>
                    </div>
                </div>
            `;
        }).join('');

        list.querySelectorAll('[data-toggle-widget]').forEach(cb => {
            cb.addEventListener('change', () => {
                const id = cb.getAttribute('data-toggle-widget');
                const hidden = new Set(prefs.hidden);
                if (cb.checked) hidden.delete(id);
                else hidden.add(id);
                saveLayoutPrefs({ order: prefs.order, hidden: Array.from(hidden) });
                applyWidgetLayout();
            });
        });

        list.querySelectorAll('[data-move-widget]').forEach(btn => {
            btn.addEventListener('click', () => {
                const id = btn.getAttribute('data-move-widget');
                const dir = Number(btn.getAttribute('data-dir'));
                const nextOrder = [...prefs.order];
                const idx = nextOrder.indexOf(id);
                const target = idx + dir;
                if (idx < 0 || target < 0 || target >= nextOrder.length) return;
                [nextOrder[idx], nextOrder[target]] = [nextOrder[target], nextOrder[idx]];
                saveLayoutPrefs({ order: nextOrder, hidden: prefs.hidden });
                applyWidgetLayout();
                renderWidgetManagerModal();
            });
        });
    }

    /* ----------------------------------------------------------------------
       3. HR / Admin Executive Bento Dashboard Loader & Renderers
       ---------------------------------------------------------------------- */
    async function loadHrExecutiveDashboard(dashPayload) {
        if (dashPayload) state.lastDashboardPayload = dashPayload;
        const d = state.lastDashboardPayload || {};

        if (state.dashboardAbort) state.dashboardAbort.abort();
        const controller = new AbortController();
        state.dashboardAbort = controller;
        const { signal } = controller;

        applyWidgetLayout();
        const win = computeDateWindow(state.datePreset, state.startDate, state.endDate);

        // Mark loading skeletons cleanly on chart containers
        const primaryCanvas = document.getElementById('primaryAnalyticsCanvas');
        const retentionCanvas = document.getElementById('retentionStepCanvas');
        const deptCanvas = document.getElementById('deptDistributionCanvas');
        const payrollCanvas = document.getElementById('payrollDistributionCanvas');
        KanishkCharts.renderLoading(primaryCanvas, 260);
        KanishkCharts.renderLoading(retentionCanvas, 190);
        KanishkCharts.renderLoading(deptCanvas, 180);
        KanishkCharts.renderLoading(payrollCanvas, 180);

        // Keep approval queue immediately populated from /dashboard
        renderLeaveApprovalWidget(d);

        // Fetch catalog, employees, departments, org overview, and optional comparison period in parallel
        const qs = `startDate=${encodeURIComponent(win.startDate)}&endDate=${encodeURIComponent(win.endDate)}&interval=${encodeURIComponent(state.interval)}`;
        const prevQs = `startDate=${encodeURIComponent(win.prevStartDate)}&endDate=${encodeURIComponent(win.prevEndDate)}&interval=${encodeURIComponent(state.interval)}`;

        const [catalogRes, overviewRes, prevRes, empsRes, deptsRes] = await Promise.allSettled([
            state.catalog ? Promise.resolve(state.catalog) : analyticsFetch('/analytics/available-metrics', { signal }),
            analyticsFetch(`/analytics/organization/overview?${qs}`, { signal }),
            state.compareMode === 'previous'
                ? analyticsFetch(`/analytics/organization/overview?${prevQs}`, { signal })
                : Promise.resolve(null),
            apiRequest('/employees'),
            apiRequest('/departments')
        ]);

        if (signal.aborted) return;

        if (empsRes.status === 'fulfilled' && Array.isArray(empsRes.value)) {
            state.employees = empsRes.value;
        }
        if (deptsRes.status === 'fulfilled' && Array.isArray(deptsRes.value)) {
            state.departments = deptsRes.value;
        }

        if (catalogRes.status === 'fulfilled' && catalogRes.value) {
            state.catalog = catalogRes.value;
            populateExplorerCatalog();
        }

        if (overviewRes.status === 'fulfilled' && overviewRes.value?.charts) {
            state.analyticsApiAvailable = true;
            state.lastOrgOverview = overviewRes.value;
            state.lastPrevOverview = prevRes.status === 'fulfilled' ? prevRes.value : null;

            renderPrimaryFromOrgOverview(overviewRes.value);
            renderWorkforceSummaryCard(overviewRes.value, state.lastPrevOverview, d);
            renderRetentionStepCard(overviewRes.value);
            renderDotMatrixMicrocharts(overviewRes.value, state.lastPrevOverview, d);
            renderPremiumInsightsCard(overviewRes.value, state.lastPrevOverview, d);
            renderDepartmentDistributionWidget(overviewRes.value);
            renderPayrollDistributionWidget(overviewRes.value);
            renderRecentActivityWidget(state.employees, d);
        } else {
            // Graceful degradation when detailed reports are temporarily unavailable
            state.analyticsApiAvailable = false;
            if (overviewRes.status === 'rejected') {
                console.warn('[Kanishk HRM] Workforce reports unavailable:', overviewRes.reason?.message || overviewRes.reason);
            }
            populateExplorerCatalogFallback();
            renderFallbackFromCoreApi(d, state.employees);
        }
    }

    function renderPrimaryFromOrgOverview(overview) {
        const chartMap = {
            department_attendance: overview.charts?.departmentAttendance,
            department_payroll_expenditure: overview.charts?.departmentPayrollExpenditure,
            department_employee_distribution: overview.charts?.departmentDistribution,
            workforce_growth: overview.charts?.workforceGrowth,
            employee_joining_trends: overview.charts?.joiningTrends,
            employee_retention_attrition: overview.charts?.retentionAndAttrition,
            organization_hierarchy: overview.charts?.organizationHierarchy,
            employee_relationship_graph: overview.charts?.relationshipGraph,
            department_performance: overview.charts?.departmentPerformance
        };
        const selected = chartMap[state.activeExplorerMetric]
            || overview.charts?.departmentAttendance
            || overview.charts?.departmentDistribution;

        if (!selected) {
            KanishkCharts.renderEmpty(document.getElementById('primaryAnalyticsCanvas'), 'No chart returned', 'Select another metric in the explorer below.');
            return;
        }
        renderPrimaryChartResponse(selected);
    }

    function renderPrimaryChartResponse(chartRes, explicitType) {
        state.lastPrimaryChart = chartRes;
        const titleEl = document.getElementById('primaryChartTitle');
        const metaEl = document.getElementById('primaryChartMeta');
        const canvas = document.getElementById('primaryAnalyticsCanvas');
        const typeSelect = document.getElementById('primaryChartTypeOverride');

        if (titleEl) titleEl.textContent = chartRes.title || 'Workforce Analytics';
        if (metaEl) {
            const rangeText = chartRes.metadata?.startDate && chartRes.metadata?.endDate
                ? `${chartRes.metadata.startDate} to ${chartRes.metadata.endDate}`
                : 'Current period';
            const recText = chartRes.metadata?.recordCount != null ? ` · ${chartRes.metadata.recordCount} records` : '';
            metaEl.textContent = `${rangeText}${recText}`;
        }

        // Preserve graph/hierarchy types natively; use Zentra striped bar by default for categorical bars
        let resolvedType = explicitType || state.primaryChartOverride;
        if (chartRes.chartType === 'hierarchy_tree' || chartRes.chartType === 'node_edge_graph') {
            resolvedType = chartRes.chartType;
        } else if (!explicitType && state.primaryChartOverride === 'zentra_bar' && chartRes.chartType !== 'bar') {
            resolvedType = chartRes.chartType === 'line' ? 'zentra_bar' : chartRes.chartType;
        }

        if (typeSelect && Array.from(typeSelect.options).some(o => o.value === resolvedType)) {
            typeSelect.value = resolvedType;
        }

        KanishkCharts.render(canvas, chartRes, {
            chartType: resolvedType,
            height: 270,
            connectSequential: false
        });
    }

    function renderWorkforceSummaryCard(overview, prevOverview, dash) {
        const body = document.getElementById('workforceSummaryBody');
        if (!body) return;
        const s = overview.summary || {};
        const total = Number(s.totalEmployees) || Number(dash?.employees) || 0;
        const active = Number(s.activeEmployees) || 0;
        const onsite = Number(s.onsiteActive) || 0;
        const remote = Number(s.remoteActive) || 0;
        const inactive = Number(s.inactiveEmployees || 0) + Number(s.terminatedEmployees || 0);

        // Check real delta from workforceGrowth series if comparison period exists
        let deltaHtml = '';
        const growthData = overview.charts?.workforceGrowth?.datasets?.[0]?.data || [];
        const validGrowth = growthData.filter(v => v != null && !Number.isNaN(Number(v))).map(Number);
        if (validGrowth.length >= 2 && validGrowth[0] > 0) {
            const diff = validGrowth[validGrowth.length - 1] - validGrowth[0];
            const pct = Math.round((diff / validGrowth[0]) * 100);
            const cls = diff >= 0 ? 'bento-delta--up' : 'bento-delta--down';
            const arrow = diff >= 0 ? '&#9650;' : '&#9660;';
            deltaHtml = `<span class="bento-delta-pill ${cls}" title="Change across selected date window">${arrow} ${Math.abs(pct)}%</span>`;
        } else if (total > 0) {
            const activeShare = Math.round((active / total) * 100);
            deltaHtml = `<span class="bento-delta-pill bento-delta--neutral">${activeShare}% active</span>`;
        }

        body.innerHTML = `
            <div class="summary-hero-row">
                <span class="summary-hero-num">${total.toLocaleString('en-IN')}</span>
                ${deltaHtml}
            </div>
            <p class="summary-hero-caption">Total employees across ${Number(s.totalDepartments) || state.departments.length || 0} departments (${active} active)</p>
            <div id="workforceSummaryBars"></div>
        `;

        KanishkCharts.renderProgressDistribution(
            body.querySelector('#workforceSummaryBars'),
            [
                { label: 'On-site Active', value: onsite, tone: 'green', displayValue: String(onsite) },
                { label: 'Remote Active', value: remote, tone: 'blue', displayValue: String(remote) },
                { label: 'Inactive / Offboarded', value: inactive, tone: 'pink', displayValue: String(inactive) }
            ],
            Math.max(1, total)
        );
    }

    function renderRetentionStepCard(overview) {
        const canvas = document.getElementById('retentionStepCanvas');
        const sub = document.getElementById('retentionSubtitle');
        if (!canvas) return;

        const retChart = overview.charts?.retentionAndAttrition;
        if (retChart && retChart.metadata?.dataAvailability !== 'NO_DATA' && retChart.metadata?.dataAvailability !== 'UNAVAILABLE') {
            if (sub) sub.textContent = 'Recorded retention rate (%)';
            // Render first dataset (Retention Rate %) as crisp Zentra pink step chart
            const rateChart = {
                ...retChart,
                datasets: retChart.datasets?.length ? [retChart.datasets[0]] : []
            };
            KanishkCharts.renderLineOrStepChart(canvas, rateChart, {
                chartType: 'step',
                accentColor: '#EC4899',
                height: 215
            });
            return;
        }

        const growth = overview.charts?.workforceGrowth;
        if (growth && growth.metadata?.dataAvailability !== 'NO_DATA') {
            if (sub) sub.textContent = 'Periodic active headcount';
            KanishkCharts.renderLineOrStepChart(canvas, growth, {
                chartType: 'step',
                accentColor: '#EC4899',
                height: 215
            });
            return;
        }

        KanishkCharts.renderEmpty(canvas, 'No retention history available', 'No historical retention data is available for this period.');
    }

    function renderDotMatrixMicrocharts(overview, prevOverview, dash) {
        const grid = document.getElementById('hrKpiGrid');
        if (!grid) return;

        // Ensure card structure exists even if app.js ran skeleton loader first
        if (!document.getElementById('microAttendanceBody') || !document.getElementById('microGrowthBody')) {
            grid.innerHTML = `
                <div class="card bento-micro-card" id="microAttendanceCard">
                    <div class="card__body">
                        <div class="bento-card-head">
                            <h3>Attendance Activity</h3>
                            <button type="button" class="z-more-btn" aria-label="Explore attendance" data-explore-metric="department_attendance">&middot;&middot;&middot;</button>
                        </div>
                        <div id="microAttendanceBody" class="bento-micro-body"></div>
                    </div>
                </div>
                <div class="card bento-micro-card" id="microGrowthCard">
                    <div class="card__body">
                        <div class="bento-card-head">
                            <h3>Onboarding &amp; Headcount</h3>
                            <button type="button" class="z-more-btn" aria-label="Explore joining trends" data-explore-metric="employee_joining_trends">&middot;&middot;&middot;</button>
                        </div>
                        <div id="microGrowthBody" class="bento-micro-body"></div>
                    </div>
                </div>
            `;
        }
        grid.dataset.loaded = 'true';

        // 1. Attendance Activity Dot-Matrix (Emerald Green)
        const attBody = document.getElementById('microAttendanceBody');
        const deptAtt = overview.charts?.departmentAttendance;
        const attLabels = deptAtt?.labels || [];
        const attVals = (deptAtt?.datasets?.[0]?.data || []).map(v => Number(v) || 0);
        const attTotal = attVals.reduce((a, b) => a + b, 0);
        const prevAttVals = (prevOverview?.charts?.departmentAttendance?.datasets?.[0]?.data || []).map(v => Number(v) || 0);
        const prevAttTotal = prevAttVals.reduce((a, b) => a + b, 0);
        const attDelta = state.compareMode === 'previous' && prevOverview
            ? `${attTotal - prevAttTotal >= 0 ? '+' : ''}${Math.round(attTotal - prevAttTotal)}`
            : `${attLabels.length} depts`;
        const attPeakIdx = attVals.length ? attVals.indexOf(Math.max(...attVals)) : -1;
        const attPeakLabel = attPeakIdx >= 0 && attVals[attPeakIdx] > 0 ? `Peak: ${attLabels[attPeakIdx]}` : 'No sessions';

        attBody.innerHTML = `
            <div class="micro-metric-row">
                <div class="micro-num-col">
                    <span class="micro-big-num">${KanishkCharts.formatNumber(attTotal, deptAtt?.unit || '')}</span>
                    <span class="micro-unit">${esc(deptAtt?.datasets?.[0]?.label || deptAtt?.unit || 'logged')}</span>
                </div>
                <div class="micro-matrix-col">
                    <span class="micro-peak-pill">${esc(attPeakLabel)}</span>
                    <div id="dotMatrixAttendance"></div>
                </div>
                <div class="micro-delta-col">
                    <span class="micro-delta-label">${state.compareMode === 'previous' && prevOverview ? 'vs prior period' : 'scope'}</span>
                    <strong class="micro-delta-val">${esc(attDelta)}</strong>
                </div>
            </div>
        `;
        KanishkCharts.renderDotMatrix(attBody.querySelector('#dotMatrixAttendance'), {
            items: attLabels.map((l, i) => ({ label: l, value: attVals[i] })),
            scheme: 'green',
            unit: deptAtt?.unit || '',
            ariaLabel: 'Department attendance dot matrix'
        });

        // 2. Onboarding / Joining Trends Dot-Matrix (Electric Blue)
        const growthBody = document.getElementById('microGrowthBody');
        const joinChart = overview.charts?.joiningTrends;
        const joinLabels = joinChart?.labels || [];
        const joinVals = (joinChart?.datasets?.[0]?.data || []).map(v => Number(v) || 0);
        const joinTotal = joinVals.reduce((a, b) => a + b, 0);
        const prevJoinVals = (prevOverview?.charts?.joiningTrends?.datasets?.[0]?.data || []).map(v => Number(v) || 0);
        const prevJoinTotal = prevJoinVals.reduce((a, b) => a + b, 0);
        const joinDelta = state.compareMode === 'previous' && prevOverview
            ? `${joinTotal - prevJoinTotal >= 0 ? '+' : ''}${joinTotal - prevJoinTotal}`
            : `${Number(overview.summary?.activeEmployees || dash?.employees || 0)} active`;
        const joinPeakIdx = joinVals.length ? joinVals.indexOf(Math.max(...joinVals)) : -1;
        const joinPeakLabel = joinPeakIdx >= 0 && joinVals[joinPeakIdx] > 0 ? `Peak: ${joinLabels[joinPeakIdx]}` : 'Steady';

        growthBody.innerHTML = `
            <div class="micro-metric-row">
                <div class="micro-num-col">
                    <span class="micro-big-num">${joinTotal.toLocaleString('en-IN')}</span>
                    <span class="micro-unit">new hires</span>
                </div>
                <div class="micro-matrix-col">
                    <span class="micro-peak-pill">${esc(joinPeakLabel)}</span>
                    <div id="dotMatrixGrowth"></div>
                </div>
                <div class="micro-delta-col">
                    <span class="micro-delta-label">${state.compareMode === 'previous' && prevOverview ? 'vs prior period' : 'workforce'}</span>
                    <strong class="micro-delta-val">${esc(joinDelta)}</strong>
                </div>
            </div>
        `;
        KanishkCharts.renderDotMatrix(growthBody.querySelector('#dotMatrixGrowth'), {
            items: joinLabels.slice(-10).map((l, i) => ({ label: l, value: joinVals.slice(-10)[i] })),
            scheme: 'blue',
            unit: 'hires',
            ariaLabel: 'Employee onboarding dot matrix'
        });

        bindExploreButtons(grid);
    }

    function renderPremiumInsightsCard(overview, prevOverview, dash) {
        const body = document.getElementById('premiumInsightBody');
        if (!body) return;

        const s = overview.summary || {};
        const totalEmp = Number(s.totalEmployees) || 0;
        const activeEmp = Number(s.activeEmployees) || 0;
        const activeRate = totalEmp > 0 ? Math.round((activeEmp / totalEmp) * 100) : 0;

        const pending = dash?.pending || {};
        const pendingTotal = Number(pending.leave || 0) + Number(pending.timesheets || 0) + Number(pending.payroll || 0) + Number(pending.training || 0);

        const attVals = (overview.charts?.departmentAttendance?.datasets?.[0]?.data || []).map(v => Number(v) || 0);
        const attSum = attVals.reduce((a, b) => a + b, 0);
        const prevAttVals = (prevOverview?.charts?.departmentAttendance?.datasets?.[0]?.data || []).map(v => Number(v) || 0);
        const prevAttSum = prevAttVals.reduce((a, b) => a + b, 0);

        let attHeadline = `Total recorded attendance across ${overview.charts?.departmentAttendance?.labels?.length || 0} departments.`;
        let attDetail = `Verified live database records for ${overview.metadata?.startDate || ''} to ${overview.metadata?.endDate || ''}.`;
        let attHero = KanishkCharts.formatNumber(attSum, overview.charts?.departmentAttendance?.unit || '');
        if (state.compareMode === 'previous' && prevOverview && prevAttSum > 0) {
            const pctChange = Math.round(((attSum - prevAttSum) / prevAttSum) * 100);
            const verb = pctChange >= 0 ? 'increased' : 'decreased';
            attHero = `${pctChange >= 0 ? '+' : ''}${pctChange}%`;
            attHeadline = `Recorded attendance ${verb} by ${Math.abs(pctChange)}% compared with the previous period.`;
            attDetail = `Current window logged ${KanishkCharts.formatNumber(attSum, overview.charts?.departmentAttendance?.unit || '')} versus ${KanishkCharts.formatNumber(prevAttSum, overview.charts?.departmentAttendance?.unit || '')} in the preceding range.`;
        }

        const payVals = (overview.charts?.departmentPayrollExpenditure?.datasets?.[0]?.data || []).map(v => Number(v) || 0);
        const paySum = payVals.reduce((a, b) => a + b, 0);
        const payCurrency = overview.charts?.departmentPayrollExpenditure?.metadata?.currency || 'INR';

        state.insightSlides = [
            {
                stat: `${activeRate}%`,
                headline: `${activeEmp} of ${totalEmp} employees are currently active across ${Number(s.totalDepartments) || 0} departments.`,
                detail: pendingTotal > 0
                    ? `${pendingTotal} workflow approval item${pendingTotal === 1 ? '' : 's'} currently open (${Number(pending.leave || 0)} leave, ${Number(pending.timesheets || 0)} timesheets).`
                    : `All HR approval queues are clear across ${Number(s.onsiteActive || 0)} on-site and ${Number(s.remoteActive || 0)} remote staff.`,
                cta: pendingTotal > 0 ? 'Review Queue' : 'Open Directory',
                section: pendingTotal > 0 ? 'leave' : 'employees'
            },
            {
                stat: attHero,
                headline: attHeadline,
                detail: attDetail,
                cta: 'Open Timesheets',
                section: 'timesheet'
            },
            {
                stat: paySum > 0 ? KanishkCharts.formatNumber(paySum, 'currency', payCurrency) : 'No runs',
                headline: paySum > 0
                    ? 'Recorded departmental payroll expenditure for the selected window.'
                    : 'No finalized payroll records found in this date range.',
                detail: paySum > 0
                    ? 'Aggregated directly from hr_payroll records in Supabase without estimation.'
                    : 'Run or expand the period filter in Payroll Management to inspect historical runs.',
                cta: 'Open Payroll',
                section: 'payroll'
            }
        ];

        renderActiveInsightSlide();
    }

    function renderActiveInsightSlide() {
        const body = document.getElementById('premiumInsightBody');
        if (!body || !state.insightSlides.length) return;
        const slide = state.insightSlides[state.activeInsightSlide % state.insightSlides.length];

        body.innerHTML = `
            <svg class="insight-grain-svg" aria-hidden="true">
                <filter id="kanishkInsightNoise">
                    <feTurbulence type="fractalNoise" baseFrequency="0.82" numOctaves="3" stitchTiles="stitch" />
                </filter>
                <rect width="100%" height="100%" filter="url(#kanishkInsightNoise)" opacity="0.16" />
            </svg>
            <svg class="insight-contour-svg" viewBox="0 0 360 280" preserveAspectRatio="none" aria-hidden="true">
                <path d="M 190 -20 L 340 90 L 235 290" fill="none" stroke="rgba(255,255,255,0.28)" stroke-width="1.5" />
                <path d="M 225 -10 L 370 100 L 265 295" fill="none" stroke="rgba(254,243,199,0.22)" stroke-width="1" />
                <circle cx="305" cy="48" r="64" fill="none" stroke="rgba(255,255,255,0.14)" stroke-width="1" />
            </svg>
            <div class="premium-insight-inner">
                <div class="premium-insight-top">
                    <span class="premium-insight-pill">
                        <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9 18h6"></path><path d="M10 22h4"></path><path d="M12 2a7 7 0 0 0-4 12.7V17h8v-2.3A7 7 0 0 0 12 2z"></path></svg>
                        <span>Insights</span>
                    </span>
                    <span class="premium-insight-counter">${state.activeInsightSlide + 1} / ${state.insightSlides.length}</span>
                </div>
                <div class="premium-insight-copy">
                    <div class="premium-insight-stat">${esc(slide.stat)}</div>
                    <h3 class="premium-insight-headline">${esc(slide.headline)}</h3>
                    <p class="premium-insight-body">${esc(slide.detail)}</p>
                </div>
                <div class="premium-insight-footer">
                    <button type="button" class="btn btn--sm premium-insight-cta" onclick="showSection('${esc(slide.section)}')">${esc(slide.cta)} &rarr;</button>
                    <div class="premium-insight-segments" role="tablist" aria-label="Switch insight slide">
                        ${state.insightSlides.map((_, idx) => `
                            <button type="button" class="premium-seg-btn ${idx === state.activeInsightSlide ? 'is-active' : ''}"
                                    role="tab" aria-selected="${idx === state.activeInsightSlide ? 'true' : 'false'}"
                                    aria-label="Show insight ${idx + 1}" data-insight-idx="${idx}"></button>
                        `).join('')}
                    </div>
                </div>
            </div>
        `;

        body.querySelectorAll('[data-insight-idx]').forEach(btn => {
            btn.addEventListener('click', () => {
                state.activeInsightSlide = Number(btn.getAttribute('data-insight-idx')) || 0;
                renderActiveInsightSlide();
            });
        });
    }

    function renderDepartmentDistributionWidget(overview) {
        const canvas = document.getElementById('deptDistributionCanvas');
        if (!canvas) return;
        const chart = overview.charts?.departmentDistribution;
        if (!chart) {
            KanishkCharts.renderEmpty(canvas, 'No department data', 'Create departments to inspect headcount distribution.');
            return;
        }
        KanishkCharts.render(canvas, chart, { chartType: 'doughnut' });
    }

    function renderLeaveApprovalWidget(d) {
        const summaryEl = document.getElementById('hrEmployeeSummary');
        const listEl = document.getElementById('hrApprovalSummary');
        const pending = d?.pending || null;
        const leaveP = Number(pending?.leave || 0);
        const sheetP = Number(pending?.timesheets || 0);
        const payP = Number(pending?.payroll || 0);
        const trainP = Number(pending?.training || 0);
        const total = leaveP + sheetP + payP + trainP;

        if (summaryEl) {
            summaryEl.innerHTML = `
                <div class="leave-mini-kpi">
                    <span class="leave-mini-num">${total}</span>
                    <span class="leave-mini-lbl">${total === 0 ? 'All queues clear' : 'items pending review'}</span>
                </div>
            `;
        }
        if (listEl) {
            const rows = [
                { title: 'Leave Requests', count: leaveP, section: 'leave' },
                { title: 'Timesheets', count: sheetP, section: 'timesheet' },
                { title: 'Payroll Runs', count: payP, section: 'payroll' },
                { title: 'Training', count: trainP, section: 'training' }
            ];
            listEl.innerHTML = rows.map(r => `
                <div class="approval-hub-row approval-row">
                    <div class="approval-row-main">
                        <span class="status-dot status-dot--${r.count > 0 ? 'warning' : 'success'}" aria-hidden="true"></span>
                        <span class="approval-row-title">${esc(r.title)}</span>
                    </div>
                    <div class="approval-row-right">
                        <span class="badge approval-row-count">${r.count}</span>
                        <button type="button" class="btn btn--ghost btn--sm" onclick="showSection('${r.section}')">Open</button>
                    </div>
                </div>
            `).join('');
        }
    }

    function renderPayrollDistributionWidget(overview) {
        const canvas = document.getElementById('payrollDistributionCanvas');
        if (!canvas) return;
        const chart = overview.charts?.departmentPayrollExpenditure;
        if (!chart) {
            KanishkCharts.renderEmpty(canvas, 'No payroll data', 'No finalized payroll runs found for this period.');
            return;
        }
        KanishkCharts.render(canvas, chart, { chartType: 'bar', height: 190 });
    }

    function renderRecentActivityWidget(employees, dash) {
        const listEl = document.getElementById('recentActivityList');
        if (!listEl) return;
        const list = Array.isArray(employees) ? employees.slice(0, 6) : [];
        if (!list.length) {
            listEl.innerHTML = `<div class="popover-empty"><p class="popover-empty-title">No employee records</p><p class="popover-empty-desc">Add employees in the directory to launch individual analytics.</p></div>`;
            return;
        }
        listEl.innerHTML = list.map(emp => {
            const initials = (emp.fullName || '?').trim().split(/\s+/).map(p => p[0]).join('').slice(0, 2).toUpperCase();
            const isOnline = Boolean(emp.online) || emp.clockStatus === 'CLOCKED_IN';
            return `
                <div class="pulse-row">
                    <div class="pulse-emp">
                        <span class="pulse-avatar" aria-hidden="true">${esc(initials)}</span>
                        <div class="pulse-meta">
                            <span class="pulse-name">${esc(emp.fullName)}</span>
                            <span class="pulse-sub">${esc(emp.department || 'Unassigned')} &middot; ${emp.location === 'REMOTE' ? 'Remote' : 'On-site'}</span>
                        </div>
                    </div>
                    <div class="pulse-actions">
                        <span class="status-dot status-dot--${isOnline ? 'success' : 'neutral'}" title="${isOnline ? 'Active / Online' : 'Offline'}" aria-hidden="true"></span>
                        <button type="button" class="btn btn--outline btn--sm" data-open-emp-analytics="${esc(emp.id)}">Analytics</button>
                    </div>
                </div>
            `;
        }).join('');

        listEl.querySelectorAll('[data-open-emp-analytics]').forEach(btn => {
            btn.addEventListener('click', () => openEmployeeAnalyticsDrawer(btn.getAttribute('data-open-emp-analytics')));
        });
    }

    function renderFallbackFromCoreApi(d, employees, errMsg) {
        // Real data ONLY from /dashboard and /employees (never fabricated metrics)
        const total = Number(d?.employees || employees.length || 0);
        const online = Number(d?.online || 0);
        const byLoc = Object.fromEntries((d?.byLocation || []).map(r => [r.location, Number(r.total) || 0]));
        const onsite = byLoc.ONSITE || 0;
        const remote = byLoc.REMOTE || 0;
        const pending = d?.pending || {};
        const openQueue = Number(pending.leave || 0) + Number(pending.timesheets || 0) + Number(pending.payroll || 0) + Number(pending.training || 0);

        const primaryRes = {
            title: 'Workforce Overview',
            chartType: 'bar',
            unit: 'employees',
            labels: ['Total Employees', 'Active Employees', 'On-site', 'Remote', 'Pending Approvals'],
            datasets: [{ label: 'Employees', data: [total, online, onsite, remote, openQueue] }],
            metadata: { dataAvailability: 'AVAILABLE' }
        };
        renderPrimaryChartResponse(primaryRes, 'zentra_bar');

        renderWorkforceSummaryCard({
            summary: {
                totalEmployees: total,
                activeEmployees: online,
                onsiteActive: onsite,
                remoteActive: remote,
                inactiveEmployees: Math.max(0, total - onsite - remote),
                totalDepartments: new Set(employees.map(e => e.department).filter(Boolean)).size
            },
            charts: {}
        }, null, d);

        KanishkCharts.renderEmpty(
            document.getElementById('retentionStepCanvas'),
            'No retention history available',
            'No historical retention data is available for this period.'
        );

        // Department breakdown from live /employees records if available
        const deptCounts = {};
        employees.forEach(e => {
            const dept = e.department || 'Unassigned';
            deptCounts[dept] = (deptCounts[dept] || 0) + 1;
        });
        const deptLabels = Object.keys(deptCounts);
        if (deptLabels.length) {
            KanishkCharts.render(document.getElementById('deptDistributionCanvas'), {
                title: 'Departments',
                chartType: 'doughnut',
                unit: 'employees',
                labels: deptLabels,
                datasets: [{ label: 'Employees', data: deptLabels.map(k => deptCounts[k]) }],
                metadata: { dataAvailability: 'AVAILABLE' }
            }, { chartType: 'doughnut' });
        } else {
            KanishkCharts.renderEmpty(document.getElementById('deptDistributionCanvas'), 'No department records', '');
        }

        KanishkCharts.renderEmpty(
            document.getElementById('payrollDistributionCanvas'),
            'Data temporarily unavailable',
            'Payroll summary data is temporarily unavailable. Please try again.'
        );

        renderDotMatrixMicrocharts({
            summary: { activeEmployees: online },
            charts: {
                departmentAttendance: {
                    unit: 'items',
                    labels: ['Leave', 'Timesheets', 'Payroll', 'Training'],
                    datasets: [{ label: 'Pending items', data: [Number(pending.leave || 0), Number(pending.timesheets || 0), Number(pending.payroll || 0), Number(pending.training || 0)] }]
                },
                joiningTrends: {
                    unit: 'employees',
                    labels: deptLabels.length ? deptLabels : ['On-site', 'Remote'],
                    datasets: [{ label: 'Employees', data: deptLabels.length ? deptLabels.map(k => deptCounts[k]) : [onsite, remote] }]
                }
            }
        }, null, d);

        renderPremiumInsightsCard({
            summary: {
                totalEmployees: total,
                activeEmployees: online,
                onsiteActive: onsite,
                remoteActive: remote,
                totalDepartments: deptLabels.length
            },
            charts: {}
        }, null, d);

        renderRecentActivityWidget(employees, d);
    }

    /* ----------------------------------------------------------------------
       4. Interactive Analytics Explorer (Validated Structured Query Builder)
       ---------------------------------------------------------------------- */
    function populateExplorerCatalog() {
        const metricSel = document.getElementById('explorerMetricSelect');
        const deptSel = document.getElementById('explorerDeptSelect');
        const empSel = document.getElementById('explorerEmpSelect');
        const cmpSel = document.getElementById('explorerCompareSelect');
        if (!metricSel || !state.catalog) return;

        const metrics = (state.catalog.metrics || []).filter(m => m.schemaSupported !== false);
        metricSel.innerHTML = metrics.map(m =>
            `<option value="${esc(m.code)}" data-scope="${esc(m.scope)}" ${m.code === state.activeExplorerMetric ? 'selected' : ''}>${esc(m.displayName || m.code)} (${esc(m.scope)})</option>`
        ).join('');

        if (deptSel) {
            deptSel.innerHTML = `<option value="">All Departments</option>` +
                state.departments.map(dep => `<option value="${esc(dep.id)}">${esc(dep.name)}</option>`).join('');
        }
        const empOptions = state.employees.map(e => `<option value="${esc(e.id)}">${esc(e.fullName)} (${esc(e.department || 'Staff')})</option>`).join('');
        if (empSel) empSel.innerHTML = empOptions || '<option value="">No employees loaded</option>';
        if (cmpSel) cmpSel.innerHTML = empOptions;

        syncExplorerTargetControls();
    }

    function populateExplorerCatalogFallback() {
        const metricSel = document.getElementById('explorerMetricSelect');
        if (!metricSel) return;
        metricSel.innerHTML = `
            <option value="department_attendance">Department Attendance</option>
            <option value="department_payroll_expenditure">Payroll by Department</option>
            <option value="workforce_growth">Workforce Growth</option>
            <option value="employee_retention_attrition">Employee Retention</option>
            <option value="organization_hierarchy">Organization Chart</option>
            <option value="employee_relationship_graph">Team Connections</option>
        `;
    }

    function syncExplorerTargetControls() {
        const metricSel = document.getElementById('explorerMetricSelect');
        if (!metricSel) return;
        const opt = metricSel.options[metricSel.selectedIndex];
        const scope = opt?.getAttribute('data-scope') || 'organization';

        document.getElementById('explorerDeptWrap')?.classList.toggle('hidden', scope !== 'department' && scope !== 'organization');
        document.getElementById('explorerEmpWrap')?.classList.toggle('hidden', scope !== 'employee');
        document.getElementById('explorerCompareWrap')?.classList.toggle('hidden', scope !== 'comparison');
    }

    async function runExplorerQuery(presetMetric) {
        const metricSel = document.getElementById('explorerMetricSelect');
        const chartSel = document.getElementById('explorerChartSelect');
        const deptSel = document.getElementById('explorerDeptSelect');
        const empSel = document.getElementById('explorerEmpSelect');
        const cmpSel = document.getElementById('explorerCompareSelect');

        if (presetMetric && metricSel) {
            const match = Array.from(metricSel.options).find(o => o.value === presetMetric);
            if (match) metricSel.value = presetMetric;
            syncExplorerTargetControls();
        }

        const metric = presetMetric || metricSel?.value || 'department_attendance';
        state.activeExplorerMetric = metric;

        document.querySelectorAll('.explorer-chip').forEach(chip => {
            chip.classList.toggle('is-active', chip.getAttribute('data-preset') === metric);
        });

        const opt = metricSel?.options[metricSel.selectedIndex];
        const scope = opt?.getAttribute('data-scope') || 'organization';
        const win = computeDateWindow(state.datePreset, state.startDate, state.endDate);

        const body = {
            metric,
            startDate: win.startDate,
            endDate: win.endDate,
            interval: state.interval
        };

        const chosenChart = chartSel?.value || '';
        const backendChartTypes = ['bar', 'line', 'pie', 'doughnut', 'stacked_bar', 'scatter', 'hierarchy_tree', 'node_edge_graph'];
        if (backendChartTypes.includes(chosenChart)) {
            body.chartType = chosenChart;
        }

        if (scope === 'employee') {
            body.employeeId = empSel?.value || state.employees[0]?.id || (typeof currentUser !== 'undefined' ? currentUser?.id : undefined);
        } else if (scope === 'comparison') {
            let ids = cmpSel ? Array.from(cmpSel.selectedOptions).map(o => o.value).filter(Boolean) : [];
            if (!ids.length) ids = state.employees.slice(0, 4).map(e => e.id);
            body.employeeIds = ids;
        } else if (deptSel?.value) {
            body.departmentId = deptSel.value;
        }

        if (state.explorerAbort) state.explorerAbort.abort();
        const controller = new AbortController();
        state.explorerAbort = controller;

        const canvas = document.getElementById('primaryAnalyticsCanvas');
        KanishkCharts.renderLoading(canvas, 270);

        try {
            const res = await analyticsFetch('/analytics/generate', {
                method: 'POST',
                body,
                signal: controller.signal
            });
            if (controller.signal.aborted) return;
            const visualType = chosenChart || (res.chartType === 'bar' ? 'zentra_bar' : res.chartType);
            state.primaryChartOverride = visualType;
            renderPrimaryChartResponse(res, visualType);
        } catch (err) {
            if (err.name === 'AbortError') return;
            KanishkCharts.renderError(canvas, err.message, () => runExplorerQuery(metric));
        }
    }

    function bindExploreButtons(root) {
        (root || document).querySelectorAll('[data-explore-metric]').forEach(btn => {
            if (btn.dataset.exploreBound) return;
            btn.dataset.exploreBound = 'true';
            btn.addEventListener('click', () => {
                const metric = btn.getAttribute('data-explore-metric');
                runExplorerQuery(metric);
                document.getElementById('hrFunnelCard')?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
            });
        });
    }

    /* ----------------------------------------------------------------------
       5. Employee Self-Service Analytics Bento (for EMPLOYEE role)
       ---------------------------------------------------------------------- */
    async function loadEmployeePersonalBento() {
        if (typeof currentUser === 'undefined' || !currentUser?.id) return;
        const primaryCanvas = document.getElementById('empPrimaryChartCanvas');
        const summaryCanvas = document.getElementById('empSummaryCanvas');
        if (!primaryCanvas || !summaryCanvas) return;

        KanishkCharts.renderLoading(primaryCanvas, 230);
        KanishkCharts.renderLoading(summaryCanvas, 210);

        const win = computeDateWindow(state.datePreset, state.startDate, state.endDate);
        const qs = `startDate=${encodeURIComponent(win.startDate)}&endDate=${encodeURIComponent(win.endDate)}&interval=${encodeURIComponent(state.interval)}`;

        try {
            const ov = await analyticsFetch(`/analytics/employees/${encodeURIComponent(currentUser.id)}/overview?${qs}`);
            state.lastEmpOverview = ov;
            renderEmployeePersonalChart();

            const dist = ov.charts?.attendanceDistribution || ov.charts?.leaveUtilization;
            if (dist) KanishkCharts.render(summaryCanvas, dist, { chartType: 'doughnut' });
            else KanishkCharts.renderEmpty(summaryCanvas, 'No breakdown yet', 'Clock in or log leave to view personal breakdown.');
        } catch (err) {
            console.warn('[Kanishk HRM] Personal reports unavailable:', err?.message || err);
            KanishkCharts.renderEmpty(primaryCanvas, 'Data temporarily unavailable', 'Please try again shortly.');
            KanishkCharts.renderEmpty(summaryCanvas, 'No data available', '');
        }
    }

    function renderEmployeePersonalChart() {
        const ov = state.lastEmpOverview;
        const canvas = document.getElementById('empPrimaryChartCanvas');
        if (!ov || !canvas) return;
        const metricKey = document.getElementById('empPrimaryMetricSelect')?.value || 'monthly_attendance';
        const chartType = document.getElementById('empPrimaryChartType')?.value || 'zentra_bar';
        const map = {
            monthly_attendance: ov.charts?.monthlyAttendance,
            monthly_working_hours: ov.charts?.workingHours,
            overtime_history: ov.charts?.overtimeHistory,
            attendance_trends: ov.charts?.attendanceTrends,
            salary_progression: ov.charts?.salaryProgression,
            performance_history: ov.charts?.performanceHistory
        };
        const chart = map[metricKey] || ov.charts?.monthlyAttendance;
        const titleEl = document.getElementById('empPrimaryChartTitle');
        if (titleEl && chart?.title) titleEl.textContent = chart.title;
        KanishkCharts.render(canvas, chart, { chartType, height: 245 });
    }

    /* ----------------------------------------------------------------------
       6. Employee-Specific Dynamic Analytics Drawer (Section 10)
       Handles AbortController cancellation on rapid switching + logout purge.
       ---------------------------------------------------------------------- */
    window.openEmployeeAnalyticsDrawer = async function (employeeId) {
        if (!isHrRole()) return;
        const drawer = document.getElementById('empAnalyticsDrawer');
        const backdrop = document.getElementById('empAnalyticsBackdrop');
        if (!drawer || !backdrop) return;

        // Populate switcher if empty
        if (!state.employees.length) {
            try { state.employees = await apiRequest('/employees'); } catch (_) {}
        }
        const select = document.getElementById('empDrawerSelect');
        if (select) {
            select.innerHTML = state.employees.map(e =>
                `<option value="${esc(e.id)}" ${e.id === employeeId ? 'selected' : ''}>${esc(e.fullName)} — ${esc(e.department || 'Staff')}</option>`
            ).join('');
            if (employeeId) select.value = employeeId;
        }

        state.empDrawerEmployeeId = employeeId || select?.value;
        backdrop.classList.remove('hidden');
        drawer.classList.remove('hidden');
        requestAnimationFrame(() => drawer.classList.add('is-open'));
        await fetchAndRenderEmployeeDrawer();
    };

    function closeEmployeeAnalyticsDrawer() {
        const drawer = document.getElementById('empAnalyticsDrawer');
        const backdrop = document.getElementById('empAnalyticsBackdrop');
        if (state.empDrawerAbort) state.empDrawerAbort.abort();
        if (!drawer || !backdrop) return;
        drawer.classList.remove('is-open');
        setTimeout(() => {
            drawer.classList.add('hidden');
            backdrop.classList.add('hidden');
        }, 200);
    }

    function clearEmployeeAnalyticsState() {
        if (state.dashboardAbort) state.dashboardAbort.abort();
        if (state.explorerAbort) state.explorerAbort.abort();
        if (state.empDrawerAbort) state.empDrawerAbort.abort();
        state.employees = [];
        state.departments = [];
        state.catalog = null;
        state.lastOrgOverview = null;
        state.lastPrevOverview = null;
        state.lastEmpOverview = null;
        state.empDrawerEmployeeId = null;
        state.empDrawerOverview = null;
        state.empDrawerReporting = null;
        closeEmployeeAnalyticsDrawer();
        const kpis = document.getElementById('empDrawerKpis');
        const charts = document.getElementById('empDrawerCharts');
        if (kpis) kpis.innerHTML = '';
        if (charts) charts.innerHTML = '';
    }

    async function fetchAndRenderEmployeeDrawer() {
        const empId = state.empDrawerEmployeeId;
        if (!empId) return;

        // Immediately cancel any previous employee's in-flight request
        if (state.empDrawerAbort) state.empDrawerAbort.abort();
        const controller = new AbortController();
        state.empDrawerAbort = controller;
        const { signal } = controller;

        const rangeVal = document.getElementById('empDrawerRange')?.value || '90d';
        const intervalVal = document.getElementById('empDrawerInterval')?.value || 'month';
        const win = computeDateWindow(rangeVal);
        const qs = `startDate=${encodeURIComponent(win.startDate)}&endDate=${encodeURIComponent(win.endDate)}&interval=${encodeURIComponent(intervalVal)}`;

        const titleEl = document.getElementById('empAnalyticsDrawerTitle');
        const subEl = document.getElementById('empAnalyticsSubtitle');
        const kpisEl = document.getElementById('empDrawerKpis');
        const chartsEl = document.getElementById('empDrawerCharts');

        const empObj = state.employees.find(e => e.id === empId);
        if (titleEl) titleEl.textContent = empObj ? empObj.fullName : 'Employee Analytics';
        if (subEl) subEl.textContent = empObj ? `${empObj.position || 'Employee'} · ${empObj.department || 'Unassigned'} · ${empObj.employeeCode || ''}` : 'Loading...';
        renderEditorialProfileHeader(empObj);
        if (kpisEl) kpisEl.innerHTML = '<div class="skeleton-line skeleton-line--full"></div>';
        KanishkCharts.renderLoading(chartsEl, 260);

        try {
            const [ov, rep] = await Promise.allSettled([
                analyticsFetch(`/analytics/employees/${encodeURIComponent(empId)}/overview?${qs}`, { signal }),
                analyticsFetch(`/analytics/employees/${encodeURIComponent(empId)}/reporting-hierarchy?startDate=${win.startDate}&endDate=${win.endDate}`, { signal })
            ]);
            if (signal.aborted) return;

            if (ov.status !== 'fulfilled') {
                throw ov.reason || new Error('Unable to load employee analytics.');
            }

            state.empDrawerOverview = ov.value;
            state.empDrawerReporting = rep.status === 'fulfilled' ? rep.value : null;
            renderEmployeeDrawerSummary(ov.value);
            renderEmployeeDrawerTab();
        } catch (err) {
            if (err.name === 'AbortError') return;
            if (kpisEl) kpisEl.innerHTML = '';
            KanishkCharts.renderError(chartsEl, err.message, fetchAndRenderEmployeeDrawer);
        }
    }

    function renderEditorialProfileHeader(emp) {
        const avatarEl = document.getElementById('empProfileAvatar');
        const badgesEl = document.getElementById('empProfileBadges');
        const actionsEl = document.getElementById('empProfileQuickActions');
        if (!emp) return;
        const initials = (emp.fullName || 'KS').trim().split(/\s+/).map(p => p[0]).join('').slice(0, 2).toUpperCase();
        if (avatarEl) {
            avatarEl.innerHTML = emp.avatarUrl
                ? `<img src="${esc(emp.avatarUrl)}" alt="${esc(emp.fullName)}" class="emp-profile-avatar-img">`
                : esc(initials);
        }
        if (badgesEl) {
            const st = String(emp.employmentStatus || 'ACTIVE').toUpperCase();
            const stTone = st === 'ACTIVE' ? 'success' : (st === 'INACTIVE' ? 'warning' : 'error');
            badgesEl.innerHTML = `
                <span class="status status--${stTone}"><span class="status-dot status-dot--${stTone}"></span>${esc(st.toLowerCase())}</span>
                <span class="badge">${esc(emp.location === 'REMOTE' ? 'Remote' : 'On-site')}</span>
                ${emp.employeeCode ? `<span class="editorial-section-tag">${esc(emp.employeeCode)}</span>` : ''}
            `;
        }
        if (actionsEl) {
            const empRole = String(emp.role || 'EMPLOYEE').toUpperCase();
            const canManage = (typeof isAdminUser !== 'undefined' && isAdminUser) || empRole === 'EMPLOYEE';
            actionsEl.innerHTML = canManage ? `
                <button type="button" class="btn btn--outline btn--sm" onclick="openEditEmployeeModal('${esc(emp.id)}')">Edit Access</button>
            ` : '';
        }
    }

    function renderEditorialProfileOverviewTab(container, ov) {
        const emp = state.employees.find(e => e.id === state.empDrawerEmployeeId) || ov.employee || {};
        const c = ov.charts || {};
        const repNote = state.empDrawerReporting?.metadata?.schemaNote
            || 'Verified department membership from hr_department; direct manager_id reporting links are not present in the active schema.';
        container.innerHTML = `
            <div class="editorial-profile-grid">
                <div class="card editorial-info-card emp-prof-span-7">
                    <div class="card__body">
                        <span class="editorial-card-kicker">01 &middot; Employment &amp; Role</span>
                        <h4>Professional Information</h4>
                        <div class="settings-account-grid editorial-hairline-grid" style="margin-top:12px;">
                            <div class="settings-meta-tile"><span class="label">Employee Code</span><span class="value">${esc(emp.employeeCode || '—')}</span></div>
                            <div class="settings-meta-tile"><span class="label">Designation</span><span class="value">${esc(emp.position || 'Employee')}</span></div>
                            <div class="settings-meta-tile"><span class="label">Department</span><span class="value">${esc(emp.department || 'Unassigned')}</span></div>
                            <div class="settings-meta-tile"><span class="label">Access Role</span><span class="value">${esc(emp.role || 'EMPLOYEE')}</span></div>
                            <div class="settings-meta-tile"><span class="label">Employment Status</span><span class="value">${esc(emp.employmentStatus || 'ACTIVE')}</span></div>
                            <div class="settings-meta-tile"><span class="label">Work Location</span><span class="value">${esc(emp.location === 'REMOTE' ? 'Remote' : 'On-site')}</span></div>
                        </div>
                    </div>
                </div>
                <div class="card editorial-info-card emp-prof-span-5">
                    <div class="card__body">
                        <span class="editorial-card-kicker">02 &middot; Directory &amp; Presence</span>
                        <h4>Contact &amp; Live Status</h4>
                        <div class="settings-account-grid editorial-hairline-grid" style="margin-top:12px;grid-template-columns:1fr;">
                            <div class="settings-meta-tile"><span class="label">Company Email</span><span class="value">${esc(emp.email || '—')}</span></div>
                            <div class="settings-meta-tile"><span class="label">Clock Status</span><span class="value">${esc(emp.clockStatus === 'CLOCKED_IN' ? 'Clocked In' : 'Not Clocked In')}</span></div>
                            <div class="settings-meta-tile"><span class="label">Presence</span><span class="value">${emp.online ? 'Online' : 'Offline'}</span></div>
                        </div>
                    </div>
                </div>
                <div class="card emp-prof-span-12">
                    <div class="card__body">
                        <span class="editorial-card-kicker">03 &middot; Structure</span>
                        <h4>Department &amp; Reporting Relationships</h4>
                        <p class="card-subtitle" style="margin-top:6px;">Member of <strong>${esc(emp.department || 'Unassigned')}</strong> department.</p>
                        <p class="viz-schema-note">${esc(repNote)}</p>
                    </div>
                </div>
                <div class="card emp-prof-span-12">
                    <div class="card__body">
                        <div class="bento-card-head">
                            <div>
                                <span class="editorial-card-kicker">04 &middot; Attendance Snapshot</span>
                                <h4>Recent Attendance</h4>
                            </div>
                        </div>
                        <div id="empProfileMiniAttendance" class="bento-chart-canvas bento-chart-canvas--compact"></div>
                    </div>
                </div>
            </div>
        `;
        KanishkCharts.render(container.querySelector('#empProfileMiniAttendance'), c.monthlyAttendance, {
            chartType: 'zentra_bar',
            height: 205
        });
    }

    function renderEmployeeDrawerSummary(ov) {
        const kpisEl = document.getElementById('empDrawerKpis');
        if (!kpisEl) return;
        const c = ov.charts || {};
        const hoursSum = (c.workingHours?.datasets?.[0]?.data || []).reduce((a, b) => a + (Number(b) || 0), 0);
        const daysPresent = (c.monthlyAttendance?.datasets?.[0]?.data || []).reduce((a, b) => a + (Number(b) || 0), 0);
        const leaveDays = (c.leaveUtilization?.datasets?.[0]?.data || []).reduce((a, b) => a + (Number(b) || 0), 0);
        const paySum = (c.salaryProgression?.datasets?.[0]?.data || []).reduce((a, b) => a + (Number(b) || 0), 0);
        const payCurr = c.salaryProgression?.metadata?.currency || 'INR';

        kpisEl.innerHTML = `
            <div class="emp-kpi-chip"><span class="label">Days Present</span><strong>${Math.round(daysPresent)}d</strong></div>
            <div class="emp-kpi-chip"><span class="label">Working Hours</span><strong>${hoursSum.toFixed(1)}h</strong></div>
            <div class="emp-kpi-chip"><span class="label">Leave Utilized</span><strong>${leaveDays.toFixed(1)}d</strong></div>
            <div class="emp-kpi-chip"><span class="label">Recorded Payroll</span><strong>${paySum > 0 ? esc(KanishkCharts.formatNumber(paySum, 'currency', payCurr)) : '—'}</strong></div>
        `;
    }

    function renderEmployeeDrawerTab() {
        const chartsEl = document.getElementById('empDrawerCharts');
        const ov = state.empDrawerOverview;
        if (!chartsEl || !ov) return;
        const c = ov.charts || {};

        const tabSpecs = {
            profile: null,
            attendance: [
                { chart: c.monthlyAttendance, type: 'zentra_bar', title: 'Attendance History' },
                { chart: c.attendanceTrends, type: 'step', title: 'Attendance Rate Trend' },
                { chart: c.attendanceDistribution, type: 'doughnut', title: 'Present vs Absent Distribution' }
            ],
            hours: [
                { chart: c.workingHours, type: 'line', title: 'Working Hours Trend' },
                { chart: c.overtimeHistory, type: 'bar', title: 'Overtime History' }
            ],
            leave: [
                { chart: c.leaveUtilization, type: 'pie', title: 'Leave Utilization by Type' },
                { chart: c.leaveBalance, type: 'bar', title: 'Leave Balance' }
            ],
            payroll: [
                { chart: c.salaryProgression, type: 'line', title: 'Salary Progression (INR)' },
                { chart: c.salaryBreakdown, type: 'doughnut', title: 'Salary Component Breakdown' }
            ],
            performance: [
                { chart: c.performanceHistory, type: 'line', title: 'Goal & Training Progress History' },
                { chart: c.goalCompletion, type: 'bar', title: 'Task / Goal Completion' }
            ],
            relationships: [
                { chart: state.empDrawerReporting, type: 'node_edge_graph', title: 'Reporting Relationships' }
            ]
        };

        if (state.empDrawerTab === 'profile') {
            renderEditorialProfileOverviewTab(chartsEl, ov);
            return;
        }

        const cards = tabSpecs[state.empDrawerTab] || tabSpecs.attendance;
        chartsEl.innerHTML = cards.map((spec, idx) => `
            <div class="card emp-drawer-chart-card">
                <div class="card__body">
                    <div class="bento-card-head">
                        <h4>${esc(spec.chart?.title || spec.title)}</h4>
                        ${spec.chart?.metadata?.dataAvailability ? `<span class="badge">${esc(spec.chart.metadata.dataAvailability)}</span>` : ''}
                    </div>
                    <div id="empDrawerChartSlot_${idx}" class="bento-chart-canvas"></div>
                </div>
            </div>
        `).join('');

        cards.forEach((spec, idx) => {
            KanishkCharts.render(document.getElementById(`empDrawerChartSlot_${idx}`), spec.chart, {
                chartType: spec.type,
                height: 220
            });
        });
    }

    /* ----------------------------------------------------------------------
       7. Non-Invasive Hook into Employee Directory Table (Inject Analytics CTA)
       ---------------------------------------------------------------------- */
    function enhanceEmployeeDirectoryRows() {
        const listEl = document.getElementById('employeesList');
        if (!listEl) return;
        listEl.querySelectorAll('tbody tr').forEach(tr => {
            if (tr.dataset.analyticsEnhanced) return;
            const editBtn = tr.querySelector('button[onclick*="openEditEmployeeModal"]');
            let empId = null;
            if (editBtn) {
                const m = (editBtn.getAttribute('onclick') || '').match(/openEditEmployeeModal\('([^']+)'\)/);
                if (m) empId = m[1];
            } else {
                const emailText = tr.querySelector('td[data-label="Company Email"]')?.textContent?.trim();
                const found = state.employees.find(e => e.email === emailText);
                if (found) empId = found.id;
            }
            if (!empId) return;
            tr.dataset.analyticsEnhanced = 'true';
            const actionsCell = tr.querySelector('td[data-label="Actions"] .cell-actions') || tr.querySelector('td[data-label="Actions"]');
            if (actionsCell) {
                const btn = document.createElement('button');
                btn.type = 'button';
                btn.className = 'btn btn--primary btn--sm';
                btn.textContent = 'Analytics';
                btn.addEventListener('click', () => window.openEmployeeAnalyticsDrawer(empId));
                actionsCell.prepend(btn);
            }
        });
    }

    /* ----------------------------------------------------------------------
       8. Bootstrap & Event Wiring
       ---------------------------------------------------------------------- */
    document.addEventListener('DOMContentLoaded', () => {
        state.layoutPrefs = loadLayoutPrefs();
        applyWidgetLayout();

        // Take ownership of HR dashboard rendering & employee dashboard hydration cleanly
        if (typeof window.renderHrDashboard === 'function') {
            window.renderHrDashboard = function (d) {
                loadHrExecutiveDashboard(d);
            };
        }
        if (typeof window.renderEmployeeMetrics === 'function') {
            const origEmpMetrics = window.renderEmployeeMetrics;
            window.renderEmployeeMetrics = function () {
                origEmpMetrics.apply(this, arguments);
                loadEmployeePersonalBento();
            };
        }
        if (typeof window.signOutLocal === 'function') {
            const origSignOut = window.signOutLocal;
            window.signOutLocal = function () {
                clearEmployeeAnalyticsState();
                return origSignOut.apply(this, arguments);
            };
        }

        // Prevent app.js skeleton loader from wiping #hrKpiGrid structure on first load
        const hrKpiGrid = document.getElementById('hrKpiGrid');
        if (hrKpiGrid) hrKpiGrid.dataset.loaded = 'true';

        // Global Dashboard Controls (Date Range, Comparison, Interval, Refresh)
        const presetSel = document.getElementById('dashDatePreset');
        const customWrap = document.getElementById('dashCustomDates');
        const startInput = document.getElementById('dashStartDate');
        const endInput = document.getElementById('dashEndDate');
        const compareSel = document.getElementById('dashCompareMode');
        const intervalSel = document.getElementById('dashInterval');

        const reloadActiveDashboard = () => {
            if (isHrRole()) loadHrExecutiveDashboard();
            else loadEmployeePersonalBento();
        };

        presetSel?.addEventListener('change', () => {
            state.datePreset = presetSel.value;
            const isCustom = state.datePreset === 'custom';
            customWrap?.classList.toggle('hidden', !isCustom);
            if (!isCustom) reloadActiveDashboard();
        });
        [startInput, endInput].forEach(inp => {
            inp?.addEventListener('change', () => {
                state.startDate = startInput?.value || '';
                state.endDate = endInput?.value || '';
                if (state.startDate && state.endDate && state.startDate <= state.endDate) {
                    reloadActiveDashboard();
                }
            });
        });
        compareSel?.addEventListener('change', () => {
            state.compareMode = compareSel.value;
            reloadActiveDashboard();
        });
        intervalSel?.addEventListener('change', () => {
            state.interval = intervalSel.value;
            reloadActiveDashboard();
        });
        document.getElementById('refreshAnalyticsBtn')?.addEventListener('click', reloadActiveDashboard);

        // Primary Chart Type Switcher
        document.getElementById('primaryChartTypeOverride')?.addEventListener('change', (e) => {
            state.primaryChartOverride = e.target.value;
            if (state.lastPrimaryChart) {
                renderPrimaryChartResponse(state.lastPrimaryChart, state.primaryChartOverride);
            }
        });

        // Employee Self-Service Chart Switchers
        document.getElementById('empPrimaryMetricSelect')?.addEventListener('change', renderEmployeePersonalChart);
        document.getElementById('empPrimaryChartType')?.addEventListener('change', renderEmployeePersonalChart);

        // Collapsible Interactive Analytics Explorer
        const expToggle = document.getElementById('explorerToggleBtn');
        const expBody = document.getElementById('explorerBody');
        expToggle?.addEventListener('click', () => {
            const expanded = expToggle.getAttribute('aria-expanded') === 'true';
            expToggle.setAttribute('aria-expanded', String(!expanded));
            expBody?.classList.toggle('hidden', expanded);
        });
        document.getElementById('explorerMetricSelect')?.addEventListener('change', syncExplorerTargetControls);
        document.getElementById('explorerQueryForm')?.addEventListener('submit', (e) => {
            e.preventDefault();
            runExplorerQuery();
        });
        document.querySelectorAll('.explorer-chip').forEach(chip => {
            chip.addEventListener('click', () => runExplorerQuery(chip.getAttribute('data-preset')));
        });
        bindExploreButtons(document);

        // Functional Widget Customization Modal
        document.getElementById('customizeWidgetsBtn')?.addEventListener('click', () => {
            renderWidgetManagerModal();
            const modal = document.getElementById('widgetManagerModal');
            if (modal) modal.classList.remove('hidden');
        });
        document.getElementById('resetWidgetLayoutBtn')?.addEventListener('click', () => {
            saveLayoutPrefs({ order: DEFAULT_WIDGETS.map(w => w.id), hidden: [] });
            applyWidgetLayout();
            renderWidgetManagerModal();
        });

        // Employee-Specific Analytics Drawer Controls
        document.getElementById('empAnalyticsCloseBtn')?.addEventListener('click', closeEmployeeAnalyticsDrawer);
        document.getElementById('empAnalyticsBackdrop')?.addEventListener('click', closeEmployeeAnalyticsDrawer);
        document.getElementById('empDrawerSelect')?.addEventListener('change', (e) => {
            state.empDrawerEmployeeId = e.target.value;
            fetchAndRenderEmployeeDrawer();
        });
        document.getElementById('empDrawerRange')?.addEventListener('change', fetchAndRenderEmployeeDrawer);
        document.getElementById('empDrawerInterval')?.addEventListener('change', fetchAndRenderEmployeeDrawer);
        document.querySelectorAll('[data-emp-tab]').forEach(tab => {
            tab.addEventListener('click', () => {
                state.empDrawerTab = tab.getAttribute('data-emp-tab');
                document.querySelectorAll('[data-emp-tab]').forEach(t => {
                    const active = t === tab;
                    t.classList.toggle('is-active', active);
                    t.setAttribute('aria-selected', String(active));
                });
                renderEmployeeDrawerTab();
            });
        });

        document.addEventListener('keydown', (e) => {
            if (e.key === 'Escape') closeEmployeeAnalyticsDrawer();
        });

        // Observe Employee Directory table to inject 1-click "Analytics" buttons
        const employeesList = document.getElementById('employeesList');
        if (employeesList) {
            new MutationObserver(enhanceEmployeeDirectoryRows).observe(employeesList, { childList: true, subtree: true });
        }
    });
})();
