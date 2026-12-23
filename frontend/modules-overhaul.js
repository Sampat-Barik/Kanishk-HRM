/* ==========================================================================
   Kanishk Services HRM — Phase 3 Full-Application Module Overhaul
   Extends the Phase 1/2 design system across Employee Directory, Attendance,
   Leave, Payroll, Performance, Organizational Hierarchy, Reports & Analytics
   Studio, and Accessible Confirmation Dialogs — preserving 100% of existing
   Clerk authentication, Supabase data flows, and RBAC permissions.
   ========================================================================== */
(function () {
    'use strict';

    const state = {
        dirEmployees: [],
        dirSearch: '',
        dirDept: '',
        dirStatus: '',
        dirView: 'table', // 'table' | 'cards'
        dirPage: 1,
        dirPageSize: 12,
        hierMode: 'tree', // 'tree' | 'graph'
        hierZoom: 1,
        hierPanX: 0,
        hierPanY: 0,
        hierExpanded: true,
        hierTreeData: null,
        hierGraphData: null,
        hierDeptFilter: '',
        hierSearch: '',
        reportCatalog: null,
        reportEmployees: [],
        reportDepartments: [],
        lastReportResponse: null,
        reportAbort: null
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

    function isHr() {
        return typeof isHRUser !== 'undefined' ? Boolean(isHRUser) : document.body.classList.contains('show-hr-only');
    }

    function isAdmin() {
        return typeof isAdminUser !== 'undefined' ? Boolean(isAdminUser) : document.body.classList.contains('show-admin-only');
    }

    function isoDate(d) {
        return d.toISOString().slice(0, 10);
    }

    async function authedFetch(path, { method = 'GET', body, signal } = {}) {
        const base = (window.HRM_ANALYTICS_API_BASE || (typeof API_BASE !== 'undefined' ? API_BASE : '/api')).trim().replace(/\/+$/, '');
        const headers = {};
        let token = null;
        if (typeof clerkInstance !== 'undefined' && clerkInstance?.session) {
            token = await clerkInstance.session.getToken();
            if (!token) token = await clerkInstance.session.getToken({ skipCache: true }).catch(() => null);
        }
        if (token) headers['Authorization'] = 'Bearer ' + token;
        if (body !== undefined) headers['Content-Type'] = 'application/json';
        const res = await fetch(base + path, {
            method,
            headers,
            signal,
            body: body === undefined ? undefined : JSON.stringify(body)
        });
        const ct = res.headers.get('content-type') || '';
        const data = ct.includes('application/json') ? await res.json().catch(() => ({})) : await res.text().catch(() => '');
        if (!res.ok) {
            const err = new Error(data?.message || data?.error || res.statusText || 'Request failed');
            err.status = res.status;
            throw err;
        }
        return data;
    }

    function statusPillHtml(status, labelOverride) {
        if (typeof renderStatusPill === 'function') return renderStatusPill(status, labelOverride);
        return `<span class="status">${esc(labelOverride || status)}</span>`;
    }

    /* ======================================================================
       SECTION 1 — EMPLOYEE DIRECTORY OVERHAUL (Search, Filters, Table/Cards, Pagination)
       ====================================================================== */
    async function loadDirectoryOverhaul() {
        if (!isHr()) return;
        const listEl = document.getElementById('employeesList');
        if (typeof renderSkeletonRows === 'function') renderSkeletonRows(listEl, 3, 'Loading employee directory');
        const employees = await apiRequest('/employees');
        state.dirEmployees = Array.isArray(employees) ? employees : [];
        if (typeof markContainerLoaded === 'function') markContainerLoaded(listEl);

        // Populate Department filter from real employee departments
        const deptSel = document.getElementById('dirDeptFilter');
        if (deptSel) {
            const prior = deptSel.value;
            const depts = [...new Set(state.dirEmployees.map(e => e.department).filter(Boolean))].sort();
            deptSel.innerHTML = `<option value="">All Departments</option>` +
                depts.map(d => `<option value="${esc(d)}">${esc(d)}</option>`).join('');
            if (depts.includes(prior)) deptSel.value = prior;
        }
        state.dirPage = 1;
        renderDirectoryView();
    }

    function renderDirectoryView() {
        const listEl = document.getElementById('employeesList');
        const pagEl = document.getElementById('dirPagination');
        if (!listEl) return;

        const all = state.dirEmployees;
        const q = state.dirSearch.trim().toLowerCase();
        const filtered = all.filter(emp => {
            if (state.dirDept && emp.department !== state.dirDept) return false;
            if (state.dirStatus && String(emp.employmentStatus || '').toUpperCase() !== state.dirStatus) return false;
            if (q) {
                const hay = `${emp.fullName || ''} ${emp.email || ''} ${emp.employeeCode || ''} ${emp.position || ''} ${emp.department || ''}`.toLowerCase();
                if (!hay.includes(q)) return false;
            }
            return true;
        });

        const activeCount = all.filter(e => e.employmentStatus === 'ACTIVE').length;
        const onsiteCount = all.filter(e => e.location !== 'REMOTE').length;
        const remoteCount = all.filter(e => e.location === 'REMOTE').length;

        const summaryStrip = `
            <div class="dir-summary-strip">
                <div class="dir-summary-stat"><span class="label">Total Directory</span><strong>${all.length}</strong></div>
                <div class="dir-summary-stat"><span class="label">Active Staff</span><strong>${activeCount}</strong></div>
                <div class="dir-summary-stat"><span class="label">On-site / Remote</span><strong>${onsiteCount} / ${remoteCount}</strong></div>
                <div class="dir-summary-stat"><span class="label">Matching Filters</span><strong>${filtered.length}</strong></div>
            </div>
        `;

        if (!filtered.length) {
            if (pagEl) pagEl.classList.add('hidden');
            listEl.innerHTML = summaryStrip + `
                <div class="card"><div class="card__body">
                    <div class="empty-state">
                        <p class="empty-state-title">${all.length ? 'No matching employees' : 'No employees in directory'}</p>
                        <p class="empty-state-desc">${all.length ? 'Try adjusting your search query or clearing department/status filters.' : 'Use "Add New Employee" above to issue a company account linked to Clerk.'}</p>
                    </div>
                </div></div>
            `;
            return;
        }

        const totalPages = Math.max(1, Math.ceil(filtered.length / state.dirPageSize));
        state.dirPage = Math.min(state.dirPage, totalPages);
        const startIdx = (state.dirPage - 1) * state.dirPageSize;
        const pageItems = filtered.slice(startIdx, startIdx + state.dirPageSize);

        if (state.dirView === 'cards') {
            listEl.innerHTML = summaryStrip + `
                <div class="dir-cards-grid">
                    ${pageItems.map(emp => {
                        const empRole = String(emp.role || 'EMPLOYEE').toUpperCase();
                        const canManage = isAdmin() || empRole === 'EMPLOYEE';
                        const initials = (emp.fullName || '?').split(/\s+/).map(p => p[0]).join('').slice(0, 2).toUpperCase();
                        const avatar = emp.avatarUrl
                            ? `<img src="${esc(emp.avatarUrl)}" alt="${esc(emp.fullName)}" class="employee-avatar">`
                            : `<div class="employee-avatar" aria-hidden="true">${esc(initials)}</div>`;
                        return `
                            <article class="card dir-employee-card">
                                <div class="card__body">
                                    <div class="dir-card-top">
                                        <div class="employee-cell">
                                            ${avatar}
                                            <div class="cell-stack">
                                                <button type="button" class="dir-name-link" data-open-profile="${esc(emp.id)}">${esc(emp.fullName)}</button>
                                                <span class="cell-secondary">${esc(emp.position || 'Employee')}</span>
                                            </div>
                                        </div>
                                        ${statusPillHtml(emp.employmentStatus)}
                                    </div>
                                    <div class="dir-card-meta">
                                        <div><span class="label">Department</span><span>${esc(emp.department || 'Unassigned')}</span></div>
                                        <div><span class="label">Code</span><span>${esc(emp.employeeCode || '—')}</span></div>
                                        <div><span class="label">Location</span><span>${emp.location === 'REMOTE' ? 'Remote' : 'On-site'}</span></div>
                                        <div><span class="label">Email</span><span class="dir-card-email">${esc(emp.email)}</span></div>
                                    </div>
                                    <div class="dir-card-actions">
                                        <button type="button" class="btn btn--primary btn--sm" data-open-profile="${esc(emp.id)}">Profile &amp; Analytics</button>
                                        ${canManage ? `<button type="button" class="btn btn--outline btn--sm" onclick="openEditEmployeeModal('${esc(emp.id)}')">Edit Access</button>` : ''}
                                    </div>
                                </div>
                            </article>
                        `;
                    }).join('')}
                </div>
            `;
        } else {
            const rowsHtml = pageItems.map(emp => {
                const empRole = String(emp.role || 'EMPLOYEE').toUpperCase();
                const roleLabel = empRole === 'ADMIN' || empRole === 'HR_ADMIN' ? 'Admin' : (empRole === 'HR' ? 'HR' : 'Employee');
                const roleStatus = empRole === 'ADMIN' || empRole === 'HR_ADMIN' ? 'TERMINATED' : (empRole === 'HR' ? 'PENDING' : 'ACTIVE');
                const canManageRow = isAdmin() || empRole === 'EMPLOYEE';
                const initials = (emp.fullName || '?').split(/\s+/).map(p => p[0]).join('').slice(0, 2).toUpperCase();
                const avatar = emp.avatarUrl
                    ? `<img src="${esc(emp.avatarUrl)}" alt="${esc(emp.fullName)}" class="employee-avatar">`
                    : `<div class="employee-avatar" aria-hidden="true">${esc(initials)}</div>`;
                const clockText = emp.clockStatus === 'CLOCKED_IN'
                    ? `Clocked In (${typeof formatTime === 'function' ? formatTime(emp.currentClockInAt) : ''})`
                    : 'Not Clocked In';
                return `
                    <tr>
                        <td data-label="Employee">
                            <div class="employee-cell">
                                ${avatar}
                                <div class="cell-stack">
                                    <button type="button" class="dir-name-link" data-open-profile="${esc(emp.id)}">${esc(emp.fullName)}</button>
                                    <span class="cell-secondary">${esc(emp.position || 'Employee')} &middot; ${esc(emp.employeeCode)}</span>
                                </div>
                            </div>
                        </td>
                        <td data-label="Role">${statusPillHtml(roleStatus, roleLabel)}</td>
                        <td data-label="Department"><span class="cell-primary">${esc(emp.department)}</span></td>
                        <td data-label="Company Email"><span class="cell-secondary">${esc(emp.email)}</span></td>
                        <td data-label="Status">
                            <div class="cell-pills">
                                ${statusPillHtml(emp.employmentStatus)}
                                ${statusPillHtml(emp.online ? 'ONLINE' : 'OFFLINE', emp.online ? 'Online' : 'Offline')}
                            </div>
                        </td>
                        <td data-label="Attendance">
                            <div class="cell-stack">
                                <span class="cell-primary">${emp.location === 'REMOTE' ? 'Remote' : 'On-site'}</span>
                                <span class="cell-secondary">${esc(clockText)}</span>
                            </div>
                        </td>
                        <td data-label="Actions">
                            <div class="cell-actions">
                                <button type="button" class="btn btn--primary btn--sm" data-open-profile="${esc(emp.id)}">Profile</button>
                                ${canManageRow ? `
                                    <button type="button" class="btn btn--outline btn--sm" onclick="openEditEmployeeModal('${esc(emp.id)}')">Edit</button>
                                    <button type="button" class="btn btn--ghost btn--sm" onclick="openResetPasswordModal('${esc(emp.id)}', '${esc(emp.fullName)}', '${esc(emp.email)}')">Reset</button>
                                ` : ''}
                            </div>
                        </td>
                    </tr>
                `;
            }).join('');

            listEl.innerHTML = summaryStrip + `
                <div class="card dir-table-card">
                    <div class="card__body" style="padding:0;">
                        <div class="table-wrap">
                            <table class="data-table">
                                <thead>
                                    <tr>
                                        <th>Employee</th>
                                        <th>Role</th>
                                        <th>Department</th>
                                        <th>Company Email</th>
                                        <th>Status</th>
                                        <th>Attendance</th>
                                        <th>Actions</th>
                                    </tr>
                                </thead>
                                <tbody>${rowsHtml}</tbody>
                            </table>
                        </div>
                    </div>
                </div>
            `;
        }

        listEl.querySelectorAll('[data-open-profile]').forEach(btn => {
            btn.addEventListener('click', () => {
                const id = btn.getAttribute('data-open-profile');
                if (typeof window.openEmployeeAnalyticsDrawer === 'function') {
                    window.openEmployeeAnalyticsDrawer(id);
                }
            });
        });

        // Pagination bar
        if (pagEl) {
            if (totalPages <= 1) {
                pagEl.classList.add('hidden');
            } else {
                pagEl.classList.remove('hidden');
                const endIdx = Math.min(filtered.length, startIdx + state.dirPageSize);
                pagEl.innerHTML = `
                    <span class="pagination__meta">Showing ${startIdx + 1}&ndash;${endIdx} of ${filtered.length} employees</span>
                    <div class="pagination__controls">
                        <button type="button" class="pagination__btn" id="dirPrevPage" ${state.dirPage <= 1 ? 'disabled' : ''}>Prev</button>
                        ${Array.from({ length: totalPages }, (_, i) => `
                            <button type="button" class="pagination__btn ${i + 1 === state.dirPage ? 'is-active' : ''}" data-dir-page="${i + 1}">${i + 1}</button>
                        `).join('')}
                        <button type="button" class="pagination__btn" id="dirNextPage" ${state.dirPage >= totalPages ? 'disabled' : ''}>Next</button>
                    </div>
                `;
                pagEl.querySelector('#dirPrevPage')?.addEventListener('click', () => { state.dirPage--; renderDirectoryView(); });
                pagEl.querySelector('#dirNextPage')?.addEventListener('click', () => { state.dirPage++; renderDirectoryView(); });
                pagEl.querySelectorAll('[data-dir-page]').forEach(b => {
                    b.addEventListener('click', () => { state.dirPage = Number(b.getAttribute('data-dir-page')); renderDirectoryView(); });
                });
            }
        }
    }

    /* ======================================================================
       SECTION 3 — ATTENDANCE & TIMESHEETS VISUAL ANALYTICS ENHANCEMENT
       ====================================================================== */
    function renderTimesheetVisuals() {
        if (typeof lastTimesheetReport === 'undefined' || !lastTimesheetReport?.report) return;
        const { range, report } = lastTimesheetReport;
        const records = Array.isArray(report.records) ? report.records : [];
        const badge = document.getElementById('timesheetChartBadge');
        if (badge && range) badge.textContent = `${range.from} → ${range.to}`;

        // Group real hours by date across the selected period (preserving missing days as null!)
        const byDay = {};
        records.forEach(r => {
            const day = String(r.clockInAt || '').slice(0, 10);
            if (!day) return;
            byDay[day] = (byDay[day] || 0) + (Number(r.hours) || 0);
        });

        const labels = [];
        const hoursData = [];
        const dotItems = [];
        if (range?.from && range?.to) {
            const cur = new Date(range.from + 'T00:00:00Z');
            const end = new Date(range.to + 'T00:00:00Z');
            let guard = 0;
            while (cur <= end && guard < 35) {
                const key = isoDate(cur);
                const shortLbl = key.slice(5);
                labels.push(shortLbl);
                const hasRec = Object.prototype.hasOwnProperty.call(byDay, key);
                hoursData.push(hasRec ? Number(byDay[key].toFixed(2)) : null);
                dotItems.push({ label: key, value: hasRec ? Number(byDay[key].toFixed(2)) : 0 });
                cur.setUTCDate(cur.getUTCDate() + 1);
                guard++;
            }
        }

        const chartEl = document.getElementById('timesheetHoursChart');
        if (chartEl) {
            if (!records.length) {
                KanishkCharts.renderEmpty(chartEl, 'No attendance sessions logged', 'Missing dates are distinct from confirmed absences; clock in to record sessions.');
            } else {
                KanishkCharts.render(chartEl, {
                    title: 'Logged Hours by Day',
                    chartType: 'bar',
                    unit: 'hours',
                    labels,
                    datasets: [{ label: 'Worked Hours', data: hoursData, unit: 'hours' }],
                    metadata: { dataAvailability: 'AVAILABLE' }
                }, { chartType: labels.length <= 10 ? 'zentra_bar' : 'bar', height: 195 });
            }
        }

        const dotEl = document.getElementById('timesheetDotMatrix');
        if (dotEl) {
            const totalLoggedDays = Object.keys(byDay).length;
            dotEl.innerHTML = `
                <div class="micro-metric-row" style="align-items:center;">
                    <div class="micro-num-col">
                        <span class="micro-big-num">${totalLoggedDays}</span>
                        <span class="micro-unit">days logged</span>
                    </div>
                    <div class="micro-matrix-col"><div id="tsDotSlot"></div></div>
                </div>
            `;
            KanishkCharts.renderDotMatrix(dotEl.querySelector('#tsDotSlot'), {
                items: dotItems.slice(-12),
                scheme: 'green',
                unit: 'hours',
                ariaLabel: 'Daily attendance activity matrix'
            });
        }
    }

    /* ======================================================================
       SECTION 4 — LEAVE MANAGEMENT ANALYTICS & DETAIL PANEL
       ====================================================================== */
    async function renderLeaveVisuals() {
        const barsEl = document.getElementById('leaveProgressBars');
        const chartEl = document.getElementById('leaveCategoryChart');
        const badgeEl = document.getElementById('leaveTotalBadge');
        if (!barsEl || !chartEl) return;

        try {
            const requests = await apiRequest(isHr() ? '/leave-requests/all' : '/leave-requests');
            const list = Array.isArray(requests) ? requests : [];
            if (badgeEl) badgeEl.textContent = `${list.length} total`;

            const approved = list.filter(r => r.status === 'APPROVED').length;
            const pending = list.filter(r => r.status === 'PENDING').length;
            const closed = list.filter(r => r.status === 'REJECTED' || r.status === 'CANCELLED').length;

            KanishkCharts.renderProgressDistribution(barsEl, [
                { label: 'Approved Requests', value: approved, tone: 'green', displayValue: String(approved) },
                { label: 'Pending Review', value: pending, tone: 'editorial', displayValue: String(pending) },
                { label: 'Rejected / Cancelled', value: closed, tone: 'pink', displayValue: String(closed) }
            ], Math.max(1, list.length));

            const byType = {};
            list.forEach(r => {
                const t = r.type || 'Other';
                byType[t] = (byType[t] || 0) + 1;
            });
            const typeLabels = Object.keys(byType);
            if (typeLabels.length) {
                KanishkCharts.render(chartEl, {
                    title: 'Requests by Type',
                    chartType: 'doughnut',
                    unit: 'requests',
                    labels: typeLabels,
                    datasets: [{ label: 'Requests', data: typeLabels.map(k => byType[k]) }],
                    metadata: {
                        dataAvailability: 'PARTIAL',
                        schemaNote: 'Leave entitlement/balance quota is not stored in schema.sql; breakdown reflects real submitted requests.'
                    }
                }, { chartType: 'doughnut' });
            } else {
                KanishkCharts.renderEmpty(chartEl, 'No leave requests yet', 'Submit a request above to view utilization by category.');
            }
        } catch (_) {}
    }

    /* ======================================================================
       SECTION 5 — PAYROLL FINANCIAL DASHBOARD (Tabular INR & Breakdowns)
       ====================================================================== */
    async function renderPayrollVisuals() {
        const sumEl = document.getElementById('payrollFinancialSummary');
        const primaryEl = document.getElementById('payrollPrimaryChart');
        const breakEl = document.getElementById('payrollBreakdownChart');
        if (!sumEl || !primaryEl || !breakEl) return;

        try {
            const records = await apiRequest('/payroll-records');
            const list = Array.isArray(records) ? records : [];
            const curr = list[0]?.currency || 'INR';
            const minorFactor = 100;
            const grossTotal = list.reduce((a, p) => a + (Number(p.grossPay) || 0), 0) / minorFactor;
            const netTotal = list.reduce((a, p) => a + (Number(p.netPay) || 0), 0) / minorFactor;
            const otHours = list.reduce((a, p) => a + (Number(p.overtimeHours) || 0), 0);
            const regHours = list.reduce((a, p) => a + (Number(p.regularHours) || 0), 0);
            const deductionsTotal = Math.max(0, grossTotal - netTotal);
            const approvedCount = list.filter(p => p.status === 'APPROVED').length;

            sumEl.innerHTML = `
                <div class="summary-hero-row">
                    <span class="summary-hero-num payroll-hero-num">${esc(KanishkCharts.formatNumber(netTotal, 'currency', curr))}</span>
                </div>
                <p class="summary-hero-caption">Verified Net Pay across ${list.length} payroll record${list.length === 1 ? '' : 's'} (${approvedCount} approved)</p>
                <div class="settings-account-grid editorial-hairline-grid" style="grid-template-columns:repeat(2,1fr);">
                    <div class="settings-meta-tile"><span class="label">Gross Total</span><span class="value">${esc(KanishkCharts.formatNumber(grossTotal, 'currency', curr))}</span></div>
                    <div class="settings-meta-tile"><span class="label">Deductions</span><span class="value">${esc(KanishkCharts.formatNumber(deductionsTotal, 'currency', curr))}</span></div>
                    <div class="settings-meta-tile"><span class="label">Regular Hours</span><span class="value">${regHours.toFixed(1)}h</span></div>
                    <div class="settings-meta-tile"><span class="label">Overtime Hours</span><span class="value">${otHours.toFixed(1)}h</span></div>
                </div>
            `;

            // Try analytics department/employee payroll endpoint first; fall back cleanly to live /payroll-records by period
            let renderedPrimary = false;
            try {
                const titleEl = document.getElementById('payrollPrimaryChartTitle');
                const path = isHr()
                    ? '/analytics/departments/payroll'
                    : (typeof currentUser !== 'undefined' && currentUser?.id ? `/analytics/employees/${currentUser.id}/payroll` : null);
                if (path) {
                    const res = await authedFetch(path);
                    if (res && res.metadata?.dataAvailability !== 'NO_DATA') {
                        if (titleEl) titleEl.textContent = res.title || 'Payroll Distribution';
                        KanishkCharts.render(primaryEl, res, { chartType: isHr() ? 'zentra_bar' : 'line', height: 210 });
                        renderedPrimary = true;
                    }
                }
            } catch (_) {}

            if (!renderedPrimary) {
                const byPeriod = {};
                list.forEach(p => {
                    const key = `${p.startPeriod}`;
                    byPeriod[key] = (byPeriod[key] || 0) + ((Number(p.netPay) || 0) / minorFactor);
                });
                const pLabels = Object.keys(byPeriod).sort();
                if (pLabels.length) {
                    KanishkCharts.render(primaryEl, {
                        title: 'Net Pay by Period',
                        chartType: 'bar',
                        unit: 'currency',
                        labels: pLabels,
                        datasets: [{ label: 'Net Pay', data: pLabels.map(k => byPeriod[k]) }],
                        metadata: { dataAvailability: 'AVAILABLE', currency: curr }
                    }, { chartType: 'zentra_bar', height: 210 });
                } else {
                    KanishkCharts.renderEmpty(primaryEl, 'No payroll runs recorded', 'Approved pay runs will visualize here automatically.');
                }
            }

            if (grossTotal > 0) {
                KanishkCharts.render(breakEl, {
                    title: 'Net vs Deductions',
                    chartType: 'doughnut',
                    unit: 'currency',
                    labels: ['Net Pay', 'Deductions'],
                    datasets: [{ label: 'Amount', data: [netTotal, deductionsTotal] }],
                    metadata: { dataAvailability: 'AVAILABLE', currency: curr }
                }, { chartType: 'doughnut' });
            } else {
                KanishkCharts.renderEmpty(breakEl, 'No salary components', 'No finalized payroll amounts available.');
            }
        } catch (_) {}
    }

    /* ======================================================================
       SECTION 6 — PERFORMANCE MANAGEMENT MODULE (#performanceSection)
       ====================================================================== */
    async function loadPerformanceSection() {
        const primaryEl = document.getElementById('perfPrimaryChart');
        const breakEl = document.getElementById('perfBreakdownChart');
        const goalsEl = document.getElementById('perfGoalsList');
        if (!primaryEl || !breakEl || !goalsEl) return;

        KanishkCharts.renderLoading(primaryEl, 220);
        KanishkCharts.renderLoading(breakEl, 190);

        const dash = (typeof currentDashboard !== 'undefined' && currentDashboard) ? currentDashboard : await apiRequest('/dashboard');
        const goals = Array.isArray(dash?.goals) ? dash.goals : [];

        // Render active goals list with real Update Progress controls
        if (!goals.length) {
            goalsEl.innerHTML = `
                <div class="empty-state">
                    <p class="empty-state-title">No goals recorded yet</p>
                    <p class="empty-state-desc">Add an objective above to track completion progress and review milestones.</p>
                </div>
            `;
        } else {
            goalsEl.innerHTML = goals.map(g => {
                const prio = String(g.priority || 'MEDIUM').toLowerCase();
                const pct = Math.min(100, Math.max(0, Number(g.progressPercent) || 0));
                return `
                    <div class="goal-item">
                        <div>
                            <div class="goal-header">
                                <h5 class="goal-title">${esc(g.title)}</h5>
                                <span class="goal-priority ${esc(prio)}">${esc(prio)}</span>
                            </div>
                            ${g.description ? `<p class="goal-description">${esc(g.description)}</p>` : ''}
                        </div>
                        <div>
                            <div class="goal-progress">
                                <div class="goal-progress-bar"><div class="goal-progress-fill" style="width:${pct}%"></div></div>
                                <div class="goal-meta">
                                    <span>${pct}% complete</span>
                                    <span>Due ${esc(typeof formatShortDate === 'function' ? formatShortDate(g.dueDate) : g.dueDate)}</span>
                                </div>
                            </div>
                            <div class="goal-actions">
                                <button type="button" class="btn btn--outline btn--sm" onclick="updateGoal('${esc(g.id)}')">Update Progress</button>
                            </div>
                        </div>
                    </div>
                `;
            }).join('');
        }

        // Fetch real performance analytics (department performance for HR, individual for Employee)
        let primaryRendered = false;
        try {
            const path = isHr()
                ? '/analytics/departments/performance'
                : (typeof currentUser !== 'undefined' && currentUser?.id ? `/analytics/employees/${currentUser.id}/performance/history` : null);
            if (path) {
                const res = await authedFetch(path);
                if (res && res.metadata?.dataAvailability !== 'NO_DATA') {
                    const titleEl = document.getElementById('perfPrimaryChartTitle');
                    if (titleEl) titleEl.textContent = res.title || 'Performance & Goal Progress';
                    KanishkCharts.render(primaryEl, res, { chartType: isHr() ? 'zentra_bar' : 'line', height: 235 });
                    primaryRendered = true;
                }
            }
        } catch (_) {}

        if (!primaryRendered) {
            if (goals.length) {
                KanishkCharts.render(primaryEl, {
                    title: 'Recorded Goal Progress (%)',
                    chartType: 'bar',
                    unit: '%',
                    labels: goals.map(g => g.title),
                    datasets: [{ label: 'Completion %', data: goals.map(g => Number(g.progressPercent) || 0), unit: '%' }],
                    metadata: {
                        dataAvailability: 'PARTIAL',
                        schemaNote: 'No standalone performance_review table exists in schema.sql; metrics reflect real recorded goals from hr_goal.'
                    }
                }, { chartType: 'zentra_bar', height: 235 });
            } else {
                KanishkCharts.renderEmpty(primaryEl, 'No performance records yet', 'Recorded goal and training milestones will display here without fabricating scores.');
            }
        }

        const done = goals.filter(g => (Number(g.progressPercent) || 0) >= 100).length;
        const inProg = goals.filter(g => (Number(g.progressPercent) || 0) > 0 && (Number(g.progressPercent) || 0) < 100).length;
        const pending = goals.length - done - inProg;
        if (goals.length) {
            KanishkCharts.render(breakEl, {
                title: 'Goal Status',
                chartType: 'doughnut',
                unit: 'goals',
                labels: ['Completed', 'In Progress', 'Not Started'],
                datasets: [{ label: 'Goals', data: [done, inProg, pending] }],
                metadata: { dataAvailability: 'AVAILABLE' }
            }, { chartType: 'doughnut' });
        } else {
            KanishkCharts.renderEmpty(breakEl, 'No goal breakdown', 'Create your first goal to track completion distribution.');
        }
    }

    /* ======================================================================
       SECTION 7 — ORGANIZATIONAL HIERARCHY ARCHITECTURAL CANVAS (#hierarchySection)
       Interactive Zoom, Pan, Expand/Collapse, Department Filter, Search, Cycle Guard
       ====================================================================== */
    async function loadHierarchySection() {
        if (!isHr()) return;
        const canvas = document.getElementById('hierCanvas');
        const banner = document.getElementById('hierSchemaBanner');
        if (!canvas) return;
        KanishkCharts.renderLoading(canvas, 280);

        const [hierRes, graphRes, empsRes, deptsRes] = await Promise.allSettled([
            authedFetch('/analytics/organization/hierarchy'),
            authedFetch('/analytics/organization/relationship-graph'),
            apiRequest('/employees'),
            apiRequest('/departments')
        ]);

        const emps = empsRes.status === 'fulfilled' && Array.isArray(empsRes.value) ? empsRes.value : [];
        const depts = deptsRes.status === 'fulfilled' && Array.isArray(deptsRes.value) ? deptsRes.value : [];

        const deptSel = document.getElementById('hierDeptFilter');
        if (deptSel) {
            const deptNames = [...new Set([...depts.map(d => d.name), ...emps.map(e => e.department)].filter(Boolean))].sort();
            deptSel.innerHTML = `<option value="">All Departments</option>` +
                deptNames.map(n => `<option value="${esc(n)}">${esc(n)}</option>`).join('');
        }

        if (hierRes.status === 'fulfilled' && hierRes.value?.hierarchy) {
            state.hierTreeData = hierRes.value;
        } else {
            // Verified fallback strictly from real /departments and /employees (zero fabricated manager links)
            const grouped = {};
            emps.forEach(e => {
                const dn = e.department || 'Unassigned Department';
                if (!grouped[dn]) grouped[dn] = [];
                grouped[dn].push(e);
            });
            state.hierTreeData = {
                title: 'Organization Structure',
                chartType: 'hierarchy_tree',
                hierarchy: {
                    id: 'org:kanishk',
                    label: 'Kanishk Services',
                    role: 'Organization',
                    value: emps.length,
                    children: Object.entries(grouped).map(([deptName, members]) => ({
                        id: 'dept:' + deptName,
                        label: deptName,
                        role: 'Department',
                        value: members.length,
                        children: members.map(m => ({
                            id: m.id,
                            label: m.fullName,
                            role: m.position || m.role || 'Employee',
                            attributes: {
                                employeeId: m.id,
                                department: deptName,
                                employmentStatus: m.employmentStatus,
                                location: m.location,
                                avatarUrl: m.avatarUrl
                            },
                            children: []
                        }))
                    }))
                },
                metadata: {
                    dataAvailability: 'PARTIAL',
                    schemaNote: 'Displays verified Organization → Department → Employee membership. schema.sql has no manager_id column, so direct reporting lines are never fabricated.'
                }
            };
        }

        state.hierGraphData = graphRes.status === 'fulfilled' ? graphRes.value : null;

        if (banner) {
            banner.textContent = state.hierTreeData?.metadata?.schemaNote
                || 'Displays verified Organization → Department → Employee membership from Supabase without fabricating manager links.';
        }

        renderHierarchyCanvas();
    }

    function renderHierarchyCanvas() {
        const canvas = document.getElementById('hierCanvas');
        if (!canvas) return;
        applyHierarchyTransform();

        if (state.hierMode === 'graph') {
            if (state.hierGraphData && state.hierGraphData.nodes?.length) {
                KanishkCharts.renderNodeEdgeGraph(canvas, state.hierGraphData);
            } else {
                KanishkCharts.renderEmpty(canvas, 'Data temporarily unavailable', 'Switch to Structure Tree or try again shortly.');
            }
            return;
        }

        const root = state.hierTreeData?.hierarchy;
        if (!root) {
            KanishkCharts.renderEmpty(canvas, 'No organization structure found', '');
            return;
        }

        const q = state.hierSearch.trim().toLowerCase();
        const deptFilter = state.hierDeptFilter;
        const visited = new Set(); // Cycle-safety guard

        function matchesSubtree(node) {
            if (!node || visited.has(node.id)) return false;
            const selfHit = !q || `${node.label || ''} ${node.role || ''}`.toLowerCase().includes(q);
            const children = Array.isArray(node.children) ? node.children : [];
            if (!q) return true;
            return selfHit || children.some(ch => matchesSubtree(ch));
        }

        function renderOrgNode(node, depth = 0, seen = new Set()) {
            if (!node || seen.has(node.id)) return '';
            const nextSeen = new Set(seen);
            nextSeen.add(node.id);

            let children = Array.isArray(node.children) ? node.children : [];
            if (depth === 0 && deptFilter) {
                children = children.filter(ch => ch.label === deptFilter);
            }
            if (q && depth > 0) {
                children = children.filter(ch => matchesSubtree(ch));
            }

            const isMatch = q && `${node.label || ''} ${node.role || ''}`.toLowerCase().includes(q);
            const empUuid = node.attributes?.employeeId || (String(node.id || '').startsWith('emp:') ? String(node.id).slice(4) : (depth >= 2 ? node.id : ''));
            const initials = (node.label || 'KS').trim().split(/\s+/).map(p => p[0]).join('').slice(0, 2).toUpperCase();
            const isLeaf = !children.length;
            const clickableAttr = empUuid && depth >= 2 ? `data-hier-emp="${esc(empUuid)}"` : '';

            const cardHtml = `
                <div class="arch-node arch-node--depth-${Math.min(2, depth)} ${isMatch ? 'is-highlighted' : ''} ${clickableAttr ? 'is-clickable' : ''}" ${clickableAttr} tabindex="0">
                    ${depth >= 2 ? `<span class="arch-node-avatar" aria-hidden="true">${esc(initials)}</span>` : ''}
                    <div class="arch-node-meta">
                        <span class="arch-node-name">${esc(node.label)}</span>
                        <span class="arch-node-role">${esc(node.role || (depth === 1 ? 'Department' : 'Member'))}</span>
                    </div>
                    ${node.value != null ? `<span class="arch-node-count">${esc(node.value)}</span>` : ''}
                </div>
            `;

            if (isLeaf) return `<li class="arch-tree-item">${cardHtml}</li>`;

            return `
                <li class="arch-tree-item">
                    <details class="arch-tree-details" ${state.hierExpanded || depth === 0 ? 'open' : ''}>
                        <summary class="arch-tree-summary">${cardHtml}</summary>
                        <ul class="arch-tree-children">
                            ${children.slice(0, 80).map(ch => renderOrgNode(ch, depth + 1, nextSeen)).join('')}
                        </ul>
                    </details>
                </li>
            `;
        }

        canvas.innerHTML = `<ul class="arch-tree-root">${renderOrgNode(root, 0)}</ul>`;
        canvas.querySelectorAll('[data-hier-emp]').forEach(el => {
            const open = () => {
                const id = el.getAttribute('data-hier-emp');
                if (id && typeof window.openEmployeeAnalyticsDrawer === 'function') {
                    window.openEmployeeAnalyticsDrawer(id);
                }
            };
            el.addEventListener('click', open);
            el.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); open(); } });
        });
    }

    function applyHierarchyTransform() {
        const canvas = document.getElementById('hierCanvas');
        const label = document.getElementById('hierZoomLabel');
        if (canvas) {
            canvas.style.transform = `translate(${state.hierPanX}px, ${state.hierPanY}px) scale(${state.hierZoom})`;
        }
        if (label) label.textContent = `${Math.round(state.hierZoom * 100)}%`;
    }

    /* ======================================================================
       SECTION 8 — DEDICATED REPORTS & ANALYTICS STUDIO (#reportsSection)
       ====================================================================== */
    async function loadReportsSection() {
        const startInp = document.getElementById('repStartDate');
        const endInp = document.getElementById('repEndDate');
        if (startInp && endInp && !startInp.value) {
            const end = new Date();
            const start = new Date(end.getTime());
            start.setUTCDate(start.getUTCDate() - 89);
            startInp.value = isoDate(start);
            endInp.value = isoDate(end);
        }

        const [catRes, empsRes, deptsRes] = await Promise.allSettled([
            state.reportCatalog ? Promise.resolve(state.reportCatalog) : authedFetch('/analytics/available-metrics'),
            isHr() ? apiRequest('/employees') : Promise.resolve([]),
            isHr() ? apiRequest('/departments') : Promise.resolve([])
        ]);

        if (empsRes.status === 'fulfilled' && Array.isArray(empsRes.value)) state.reportEmployees = empsRes.value;
        if (deptsRes.status === 'fulfilled' && Array.isArray(deptsRes.value)) state.reportDepartments = deptsRes.value;

        const metricSel = document.getElementById('repMetricSelect');
        const deptSel = document.getElementById('repDeptSelect');
        const empSel = document.getElementById('repEmpSelect');
        const cmpSel = document.getElementById('repCompareSelect');

        if (catRes.status === 'fulfilled' && catRes.value?.metrics) {
            state.reportCatalog = catRes.value;
            const metrics = [...(catRes.value.metrics || []), ...(catRes.value.unavailableMetrics || [])];
            const scopeLabel = s => s === 'organization' ? 'Organization' : (s === 'department' ? 'Department' : (s === 'comparison' ? 'Comparison' : 'Employee'));
            if (metricSel) {
                metricSel.innerHTML = metrics.map(m =>
                    `<option value="${esc(m.code)}" data-scope="${esc(m.scope)}">${esc(m.displayName || m.code)} (${scopeLabel(m.scope)})${m.schemaSupported === false ? ' - Unavailable' : ''}</option>`
                ).join('');
            }
        } else if (metricSel && !metricSel.options.length) {
            metricSel.innerHTML = isHr()
                ? `<option value="department_attendance" data-scope="organization">Department Attendance (Organization)</option>
                   <option value="department_payroll_expenditure" data-scope="organization">Payroll by Department (Organization)</option>
                   <option value="employee_retention_attrition" data-scope="organization">Employee Retention (Organization)</option>
                   <option value="workforce_growth" data-scope="organization">Workforce Growth (Organization)</option>`
                : `<option value="monthly_attendance" data-scope="employee">Monthly Attendance (Employee)</option>
                   <option value="monthly_working_hours" data-scope="employee">Monthly Working Hours (Employee)</option>
                   <option value="leave_utilization" data-scope="employee">Leave Utilization (Employee)</option>`;
        }

        if (deptSel) {
            deptSel.innerHTML = `<option value="">All Departments</option>` +
                state.reportDepartments.map(d => `<option value="${esc(d.id)}">${esc(d.name)}</option>`).join('');
        }
        const empOpts = state.reportEmployees.map(e => `<option value="${esc(e.id)}">${esc(e.fullName)} (${esc(e.department || 'Staff')})</option>`).join('');
        if (empSel) empSel.innerHTML = empOpts || (typeof currentUser !== 'undefined' && currentUser ? `<option value="${esc(currentUser.id)}">${esc(currentUser.fullName)}</option>` : '');
        if (cmpSel) cmpSel.innerHTML = empOpts;

        syncReportScopeFields();
    }

    function syncReportScopeFields() {
        const metricSel = document.getElementById('repMetricSelect');
        if (!metricSel) return;
        const opt = metricSel.options[metricSel.selectedIndex];
        const scope = opt?.getAttribute('data-scope') || 'organization';
        document.getElementById('repDeptGroup')?.classList.toggle('hidden', !isHr() || (scope !== 'department' && scope !== 'organization'));
        document.getElementById('repEmpGroup')?.classList.toggle('hidden', !isHr() || scope !== 'employee');
        document.getElementById('repCompareGroup')?.classList.toggle('hidden', !isHr() || scope !== 'comparison');
    }

    async function runReportStudioQuery(e) {
        if (e) e.preventDefault();
        const metricSel = document.getElementById('repMetricSelect');
        const metric = metricSel?.value;
        if (!metric) return;

        const scope = metricSel.options[metricSel.selectedIndex]?.getAttribute('data-scope') || 'organization';
        const body = {
            metric,
            startDate: document.getElementById('repStartDate')?.value || undefined,
            endDate: document.getElementById('repEndDate')?.value || undefined,
            interval: document.getElementById('repIntervalSelect')?.value || 'month'
        };
        const chosenChart = document.getElementById('repChartTypeSelect')?.value || '';
        const backendCharts = ['bar', 'line', 'pie', 'doughnut', 'stacked_bar', 'scatter', 'hierarchy_tree', 'node_edge_graph'];
        if (backendCharts.includes(chosenChart)) body.chartType = chosenChart;

        if (scope === 'employee') {
            body.employeeId = isHr()
                ? (document.getElementById('repEmpSelect')?.value || state.reportEmployees[0]?.id)
                : (typeof currentUser !== 'undefined' ? currentUser?.id : undefined);
        } else if (scope === 'comparison') {
            const cmpSel = document.getElementById('repCompareSelect');
            let ids = cmpSel ? Array.from(cmpSel.selectedOptions).map(o => o.value).filter(Boolean) : [];
            if (!ids.length) ids = state.reportEmployees.slice(0, 4).map(em => em.id);
            body.employeeIds = ids;
        } else if (isHr()) {
            const deptId = document.getElementById('repDeptSelect')?.value;
            if (deptId) body.departmentId = deptId;
        }

        if (state.reportAbort) state.reportAbort.abort();
        const controller = new AbortController();
        state.reportAbort = controller;

        const canvas = document.getElementById('reportChartCanvas');
        const statsEl = document.getElementById('reportStatsPanel');
        const exportBtn = document.getElementById('reportExportCsvBtn');
        KanishkCharts.renderLoading(canvas, 280);
        if (exportBtn) exportBtn.disabled = true;

        try {
            const res = await authedFetch('/analytics/generate', { method: 'POST', body, signal: controller.signal });
            if (controller.signal.aborted) return;
            state.lastReportResponse = res;

            document.getElementById('reportOutputTitle').textContent = res.title || metric;
            document.getElementById('reportOutputMeta').textContent =
                `${res.metadata?.startDate || ''} to ${res.metadata?.endDate || ''} · Interval: ${res.metadata?.interval || body.interval} · Source: ${res.metadata?.source || 'Supabase'} (${res.metadata?.executionTimeMs ?? 0}ms)`;
            const avBadge = document.getElementById('reportAvailabilityBadge');
            if (avBadge) avBadge.textContent = res.metadata?.dataAvailability || 'AVAILABLE';

            const visualType = chosenChart || (res.chartType === 'bar' ? 'zentra_bar' : res.chartType);
            KanishkCharts.render(canvas, res, { chartType: visualType, height: 280 });
            renderReportStatistics(statsEl, res);

            const hasExportableRows = Array.isArray(res.labels) && res.labels.length > 0 && Array.isArray(res.datasets) && res.datasets.length > 0;
            if (exportBtn) exportBtn.disabled = !hasExportableRows;
        } catch (err) {
            if (err.name === 'AbortError') return;
            state.lastReportResponse = null;
            KanishkCharts.renderError(canvas, err.message, () => runReportStudioQuery());
            if (statsEl) statsEl.innerHTML = `<p class="card-subtitle">${esc(err.message)}</p>`;
        }
    }

    function renderReportStatistics(el, res) {
        if (!el) return;
        const unit = res.unit || res.metadata?.unit || '';
        const curr = res.metadata?.currency || '';
        const nums = (res.datasets?.[0]?.data || []).filter(v => v != null && !Number.isNaN(Number(v))).map(Number);
        const total = nums.reduce((a, b) => a + b, 0);
        const avg = nums.length ? total / nums.length : 0;
        const max = nums.length ? Math.max(...nums) : null;
        const min = nums.length ? Math.min(...nums) : null;

        el.innerHTML = `
            <div class="settings-account-grid editorial-hairline-grid" style="grid-template-columns:1fr;">
                <div class="settings-meta-tile"><span class="label">Availability</span><span class="value">${esc(res.metadata?.dataAvailability || 'AVAILABLE')}</span></div>
                <div class="settings-meta-tile"><span class="label">Records Aggregated</span><span class="value">${res.metadata?.recordCount ?? nums.length}</span></div>
                <div class="settings-meta-tile"><span class="label">Primary Series Total</span><span class="value">${nums.length ? esc(KanishkCharts.formatNumber(total, unit, curr)) : '—'}</span></div>
                <div class="settings-meta-tile"><span class="label">Average / Bucket</span><span class="value">${nums.length ? esc(KanishkCharts.formatNumber(avg, unit, curr)) : '—'}</span></div>
                <div class="settings-meta-tile"><span class="label">Range (Min &ndash; Max)</span><span class="value">${nums.length ? `${esc(KanishkCharts.formatNumber(min, unit, curr))} – ${esc(KanishkCharts.formatNumber(max, unit, curr))}` : '—'}</span></div>
                <div class="settings-meta-tile"><span class="label">Chart Type</span><span class="value">${esc(res.chartType || 'auto')}</span></div>
            </div>
            ${res.metadata?.schemaNote ? `<p class="viz-schema-note">${esc(res.metadata.schemaNote)}</p>` : ''}
        `;
    }

    function exportReportCsv() {
        const res = state.lastReportResponse;
        if (!res || !Array.isArray(res.labels) || !res.labels.length || !Array.isArray(res.datasets)) return;
        const headers = ['Category', ...res.datasets.map(d => d.label || 'Value')];
        const rows = res.labels.map((lbl, idx) => [
            `"${String(lbl).replace(/"/g, '""')}"`,
            ...res.datasets.map(d => d.data?.[idx] == null ? '' : d.data[idx])
        ].join(','));
        const csv = [headers.join(','), ...rows].join('\r\n');
        const fname = `kanishk_report_${res.metric || 'analytics'}_${res.metadata?.startDate || 'export'}.csv`;
        if (typeof downloadCsv === 'function') downloadCsv(fname, csv);
    }

    /* ======================================================================
       SECTION 10 — ACCESSIBLE CONFIRMATION WRAPPERS FOR DESTRUCTIVE ACTIONS
       ====================================================================== */
    function wrapConfirmableActions() {
        if (typeof window.showConfirmDialog !== 'function') return;

        if (typeof window.reviewLeaveRequest === 'function') {
            const orig = window.reviewLeaveRequest;
            window.reviewLeaveRequest = async function (id, decision) {
                const isReject = decision === 'reject';
                const ok = await window.showConfirmDialog({
                    title: isReject ? 'Reject Leave Request' : 'Approve Leave Request',
                    message: isReject ? 'Reject this employee leave request? This decision will be recorded immediately.' : 'Approve this leave request?',
                    confirmLabel: isReject ? 'Reject Request' : 'Approve',
                    danger: isReject
                });
                if (!ok) return;
                await orig(id, decision);
                renderLeaveVisuals();
            };
        }

        if (typeof window.cancelLeaveRequest === 'function') {
            const orig = window.cancelLeaveRequest;
            window.cancelLeaveRequest = async function (id) {
                const ok = await window.showConfirmDialog({
                    title: 'Cancel Leave Request',
                    message: 'Withdraw this pending leave request?',
                    confirmLabel: 'Cancel Request',
                    danger: true
                });
                if (!ok) return;
                await orig(id);
                renderLeaveVisuals();
            };
        }

        if (typeof window.reviewTimesheet === 'function') {
            const orig = window.reviewTimesheet;
            window.reviewTimesheet = async function (id, decision) {
                const isReject = decision === 'reject';
                const ok = await window.showConfirmDialog({
                    title: isReject ? 'Reject Timesheet' : 'Approve Timesheet',
                    message: isReject ? 'Reject this submitted timesheet period?' : 'Approve this timesheet for payroll processing?',
                    confirmLabel: isReject ? 'Reject' : 'Approve',
                    danger: isReject
                });
                if (!ok) return;
                await orig(id, decision);
            };
        }

        if (typeof window.approvePayroll === 'function') {
            const orig = window.approvePayroll;
            window.approvePayroll = async function (id) {
                const ok = await window.showConfirmDialog({
                    title: 'Approve Payroll Record',
                    message: 'Finalize and approve this payroll calculation?',
                    confirmLabel: 'Approve Payroll',
                    danger: false
                });
                if (!ok) return;
                await orig(id);
                renderPayrollVisuals();
            };
        }
    }

    /* ======================================================================
       BOOTSTRAP & ROUTE DISPATCH HOOKS
       ====================================================================== */
    document.addEventListener('DOMContentLoaded', () => {
        // Override loadEmployees cleanly for upgraded Directory
        if (typeof window.loadEmployees === 'function') {
            window.loadEmployees = loadDirectoryOverhaul;
        }

        // Extend showSection for new routes & module visual hooks
        if (typeof window.showSection === 'function') {
            const prevShowSection = window.showSection;
            window.showSection = async function (sectionName) {
                if (!isHr() && sectionName === 'hierarchy') return;
                const res = await prevShowSection.apply(this, arguments);
                try {
                    if (sectionName === 'timesheet') renderTimesheetVisuals();
                    else if (sectionName === 'leave') await renderLeaveVisuals();
                    else if (sectionName === 'payroll') await renderPayrollVisuals();
                    else if (sectionName === 'performance') await loadPerformanceSection();
                    else if (sectionName === 'hierarchy') await loadHierarchySection();
                    else if (sectionName === 'reports') await loadReportsSection();
                } catch (_) {}
                return res;
            };
        }

        // Directory controls
        document.getElementById('dirSearchInput')?.addEventListener('input', (e) => {
            state.dirSearch = e.target.value;
            state.dirPage = 1;
            renderDirectoryView();
        });
        document.getElementById('dirDeptFilter')?.addEventListener('change', (e) => {
            state.dirDept = e.target.value;
            state.dirPage = 1;
            renderDirectoryView();
        });
        document.getElementById('dirStatusFilter')?.addEventListener('change', (e) => {
            state.dirStatus = e.target.value;
            state.dirPage = 1;
            renderDirectoryView();
        });
        const tblBtn = document.getElementById('dirViewTableBtn');
        const crdBtn = document.getElementById('dirViewCardsBtn');
        tblBtn?.addEventListener('click', () => {
            state.dirView = 'table';
            tblBtn.classList.add('active'); tblBtn.setAttribute('aria-pressed', 'true');
            crdBtn?.classList.remove('active'); crdBtn?.setAttribute('aria-pressed', 'false');
            renderDirectoryView();
        });
        crdBtn?.addEventListener('click', () => {
            state.dirView = 'cards';
            crdBtn.classList.add('active'); crdBtn.setAttribute('aria-pressed', 'true');
            tblBtn?.classList.remove('active'); tblBtn?.setAttribute('aria-pressed', 'false');
            renderDirectoryView();
        });

        // Timesheet filter changes also re-render attendance visuals
        ['timesheetView', 'timesheetPeriod'].forEach(id => {
            document.getElementById(id)?.addEventListener('change', () => setTimeout(renderTimesheetVisuals, 350));
        });
        document.getElementById('payPeriodSelect')?.addEventListener('change', () => setTimeout(renderPayrollVisuals, 250));
        document.getElementById('perfAddGoalBtn')?.addEventListener('click', () => {
            document.getElementById('addGoalBtn')?.click();
        });

        // Hierarchy controls (Zoom, Pan, Expand/Collapse, View Toggle, Filter, Search)
        const treeBtn = document.getElementById('hierViewTreeBtn');
        const graphBtn = document.getElementById('hierViewGraphBtn');
        treeBtn?.addEventListener('click', () => {
            state.hierMode = 'tree';
            treeBtn.classList.add('active'); treeBtn.setAttribute('aria-pressed', 'true');
            graphBtn?.classList.remove('active'); graphBtn?.setAttribute('aria-pressed', 'false');
            renderHierarchyCanvas();
        });
        graphBtn?.addEventListener('click', () => {
            state.hierMode = 'graph';
            graphBtn.classList.add('active'); graphBtn.setAttribute('aria-pressed', 'true');
            treeBtn?.classList.remove('active'); treeBtn?.setAttribute('aria-pressed', 'false');
            renderHierarchyCanvas();
        });
        document.getElementById('hierZoomInBtn')?.addEventListener('click', () => {
            state.hierZoom = Math.min(1.6, Number((state.hierZoom + 0.15).toFixed(2)));
            applyHierarchyTransform();
        });
        document.getElementById('hierZoomOutBtn')?.addEventListener('click', () => {
            state.hierZoom = Math.max(0.55, Number((state.hierZoom - 0.15).toFixed(2)));
            applyHierarchyTransform();
        });
        document.getElementById('hierResetViewBtn')?.addEventListener('click', () => {
            state.hierZoom = 1; state.hierPanX = 0; state.hierPanY = 0;
            applyHierarchyTransform();
        });
        document.getElementById('hierToggleExpandBtn')?.addEventListener('click', (e) => {
            state.hierExpanded = !state.hierExpanded;
            e.target.textContent = state.hierExpanded ? 'Collapse All' : 'Expand All';
            renderHierarchyCanvas();
        });
        document.getElementById('hierDeptFilter')?.addEventListener('change', (e) => {
            state.hierDeptFilter = e.target.value;
            renderHierarchyCanvas();
        });
        document.getElementById('hierSearchInput')?.addEventListener('input', (e) => {
            state.hierSearch = e.target.value;
            renderHierarchyCanvas();
        });

        // Click-drag Pan on Hierarchy Viewport
        const viewport = document.getElementById('hierViewport');
        if (viewport) {
            let dragging = false, startX = 0, startY = 0, baseX = 0, baseY = 0;
            viewport.addEventListener('pointerdown', (e) => {
                if (e.target.closest('button, summary, .arch-node, a, input, select')) return;
                dragging = true;
                startX = e.clientX; startY = e.clientY;
                baseX = state.hierPanX; baseY = state.hierPanY;
                viewport.classList.add('is-panning');
            });
            window.addEventListener('pointermove', (e) => {
                if (!dragging) return;
                state.hierPanX = baseX + (e.clientX - startX);
                state.hierPanY = baseY + (e.clientY - startY);
                applyHierarchyTransform();
            });
            window.addEventListener('pointerup', () => {
                if (!dragging) return;
                dragging = false;
                viewport.classList.remove('is-panning');
            });
        }

        // Reports & Analytics Studio bindings
        document.getElementById('repMetricSelect')?.addEventListener('change', syncReportScopeFields);
        document.getElementById('reportBuilderForm')?.addEventListener('submit', runReportStudioQuery);
        document.getElementById('reportExportCsvBtn')?.addEventListener('click', exportReportCsv);

        wrapConfirmableActions();
    });
})();
