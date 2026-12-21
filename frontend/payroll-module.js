/* ==========================================================================
   Kanishk Services Private Limited — Payroll & Payslip Module
   Supports HR_ADMIN, HR, MANAGER (explicit reporting scope), and EMPLOYEE
   (own published payslips only). Exact integer-paise arithmetic formatted in
   Indian numbering (INR). Zero hardcoded payroll values.
   ========================================================================== */
(function () {
    'use strict';

    let activeTab = null;
    let cachedPeriods = [];
    let cachedDepartments = [];
    let cachedEmployees = [];
    let currentPreviewPayslipId = null;
    let currentPreviewFileName = 'Payslip.pdf';
    let lastImportPayload = null;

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

    function isMgr() {
        return typeof isManagerUser !== 'undefined' ? Boolean(isManagerUser) : document.body.classList.contains('show-manager-only');
    }

    function isStaff() {
        return isHr() || isMgr();
    }

    function formatPaise(paise, currency) {
        const val = Number(paise || 0) / 100;
        const curr = String(currency || 'INR').toUpperCase();
        try {
            return new Intl.NumberFormat('en-IN', {
                style: 'currency',
                currency: curr,
                minimumFractionDigits: 2,
                maximumFractionDigits: 2
            }).format(val);
        } catch (_) {
            return `${curr} ${val.toFixed(2)}`;
        }
    }

    function formatPaisePlain(paise) {
        const val = Number(paise || 0) / 100;
        try {
            return new Intl.NumberFormat('en-IN', {
                minimumFractionDigits: 2,
                maximumFractionDigits: 2
            }).format(val);
        } catch (_) {
            return val.toFixed(2);
        }
    }

    function rupeesToPaise(input) {
        const raw = String(input ?? '').trim().replace(/,/g, '');
        if (!raw) return 0;
        const n = Number(raw);
        if (!Number.isFinite(n) || n < 0) {
            throw new Error('Amount must be a non-negative number');
        }
        return Math.round(n * 100);
    }

    function formatDoj(iso) {
        if (!iso) return 'NA';
        const d = new Date(String(iso).length === 10 ? iso + 'T12:00:00' : iso);
        if (Number.isNaN(d.getTime())) return String(iso);
        return d.toLocaleDateString('en-GB', { day: '2-digit', month: 'short', year: 'numeric' }).replace(/ (\d{4})$/, ', $1');
    }

    function statusPill(status) {
        const label = String(status || '').replace(/_/g, ' ');
        if (typeof renderStatusPill === 'function') {
            return renderStatusPill(status, label);
        }
        return `<span class="status">${esc(label)}</span>`;
    }

    function setApiNotice(msg) {
        const el = document.getElementById('prApiNotice');
        if (!el) return;
        if (msg) {
            el.textContent = msg;
            el.classList.remove('hidden');
        } else {
            el.textContent = '';
            el.classList.add('hidden');
        }
    }

    function showUnavailable(container, err) {
        if (!container) return;
        const isMissingRoute = err && (err.status === 404 || /route not found|not found/i.test(String(err.message || '')));
        const title = isMissingRoute
            ? 'Payroll & Payslip API is not yet deployed on the active backend'
            : 'Unable to load payroll data';
        const desc = isMissingRoute
            ? 'The Spring Boot backend includes the new /api/payroll/* endpoints and migration 20261222_payroll_and_payslip_module.sql. Deploy the updated backend or switch to the Timesheet Payroll tab for existing records.'
            : (err?.message || 'Please check your permissions and try again.');
        container.innerHTML = `
            <div class="empty-state">
                <p class="empty-state-title">${esc(title)}</p>
                <p class="empty-state-desc">${esc(desc)}</p>
            </div>
        `;
    }

    async function fetchAuthorizedPdf(payslipId, fileName) {
        if (typeof API_BASE === 'undefined' || !API_BASE) {
            throw new Error('Backend API URL is not configured.');
        }
        const headers = {};
        if (typeof clerkInstance !== 'undefined' && clerkInstance?.session) {
            let token = await clerkInstance.session.getToken();
            if (!token) {
                token = await clerkInstance.session.getToken({ skipCache: true }).catch(() => null);
            }
            if (token) headers['Authorization'] = 'Bearer ' + token;
        }
        const url = API_BASE.replace(/\/$/, '') + `/payroll/payslips/${encodeURIComponent(payslipId)}/pdf`;
        const resp = await fetch(url, { method: 'GET', headers });
        if (!resp.ok) {
            const detail = await resp.json().catch(() => ({}));
            throw new Error(detail.message || `PDF download failed (${resp.status})`);
        }
        const cd = resp.headers.get('Content-Disposition') || '';
        const match = cd.match(/filename="?([^";]+)"?/i);
        const resolvedName = match ? match[1] : (fileName || `Payslip_${payslipId}.pdf`);
        const blob = await resp.blob();
        const objectUrl = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = objectUrl;
        a.download = resolvedName;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(objectUrl), 1500);
    }

    function syncRoleTabs() {
        const hr = isHr();
        const mgr = isMgr();
        const staff = hr || mgr;

        const tabRuns = document.getElementById('prTabRuns');
        const tabMine = document.getElementById('prTabMyPayslips');
        const tabLegacy = document.getElementById('prTabLegacy');
        const mgrNotice = document.getElementById('prManagerNotice');
        const sub = document.getElementById('payrollSectionSubtitle');

        if (tabRuns) {
            tabRuns.textContent = mgr ? 'Team Payroll' : 'Monthly Payroll';
            tabRuns.classList.toggle('hidden', !staff);
        }
        if (mgrNotice) {
            mgrNotice.classList.toggle('hidden', !mgr);
        }
        if (tabLegacy) {
            tabLegacy.classList.toggle('hidden', mgr);
        }
        if (sub) {
            sub.textContent = hr
                ? 'Manage salary structures, monthly payroll runs, reviews, approvals, and official INR payslips.'
                : mgr
                    ? 'Review payroll within your explicitly assigned reporting scope and download your own published payslips.'
                    : 'View and download your official published monthly payslips in INR.';
        }

        const defaultTab = staff ? 'runs' : 'mine';
        if (!activeTab || (!staff && activeTab !== 'mine' && activeTab !== 'legacy') || (!hr && ['structures', 'profiles', 'managers'].includes(activeTab))) {
            activeTab = defaultTab;
        }
        if (tabMine && !staff) {
            tabMine.classList.remove('hidden');
        }
        applyActiveTab(activeTab);
    }

    function applyActiveTab(tab) {
        activeTab = tab;
        const map = {
            runs: ['prTabRuns', 'prPanelRuns'],
            mine: ['prTabMyPayslips', 'prPanelMyPayslips'],
            structures: ['prTabStructures', 'prPanelStructures'],
            profiles: ['prTabProfiles', 'prPanelProfiles'],
            managers: ['prTabManagers', 'prPanelManagers'],
            legacy: ['prTabLegacy', 'prPanelLegacy']
        };
        Object.entries(map).forEach(([key, [btnId, panelId]]) => {
            const btn = document.getElementById(btnId);
            const panel = document.getElementById(panelId);
            const active = key === tab;
            btn?.classList.toggle('is-active', active);
            btn?.setAttribute('aria-selected', String(active));
            panel?.classList.toggle('hidden', !active);
        });
    }

    async function switchTab(tab) {
        applyActiveTab(tab);
        setApiNotice('');
        if (tab === 'runs') await loadRunsTab();
        else if (tab === 'mine') await loadMyPayslips();
        else if (tab === 'structures') await loadStructuresTab();
        else if (tab === 'profiles') await loadRulesAndProfilesTab();
        else if (tab === 'managers') await loadManagerAssignmentsTab();
    }

    async function loadReferenceLists() {
        if (!isStaff()) return;
        try {
            cachedPeriods = await apiRequest('/payroll/periods');
            const pSel = document.getElementById('prPeriodFilter');
            if (pSel) {
                const prior = pSel.value;
                pSel.innerHTML = `<option value="">All Periods</option>` +
                    (cachedPeriods || []).map(p =>
                        `<option value="${esc(p.id)}">${esc(p.periodLabel)} (${esc(p.periodCode)})</option>`
                    ).join('');
                if (prior && (cachedPeriods || []).some(p => p.id === prior)) {
                    pSel.value = prior;
                }
            }
        } catch (err) {
            cachedPeriods = [];
            throw err;
        }
        if (isHr()) {
            try {
                cachedDepartments = await apiRequest('/departments');
                const dSel = document.getElementById('prDeptFilter');
                if (dSel) {
                    const prior = dSel.value;
                    dSel.innerHTML = `<option value="">All Departments</option>` +
                        (cachedDepartments || []).map(d =>
                            `<option value="${esc(d.id)}">${esc(d.name)}</option>`
                        ).join('');
                    if (prior) dSel.value = prior;
                }
                cachedEmployees = await apiRequest('/employees');
            } catch (_) {}
        }
    }

    async function loadRunsTab() {
        const sumEl = document.getElementById('prSummaryCards');
        const listEl = document.getElementById('prItemsContainer');
        if (!listEl) return;
        listEl.innerHTML = `<div class="empty-state">Loading payroll records...</div>`;
        setApiNotice('');

        try {
            await loadReferenceLists();
            const params = new URLSearchParams();
            const pId = document.getElementById('prPeriodFilter')?.value;
            const dId = document.getElementById('prDeptFilter')?.value;
            const st = document.getElementById('prStatusFilter')?.value;
            const q = document.getElementById('prSearchInput')?.value?.trim();
            if (pId) params.set('periodId', pId);
            if (dId && isHr()) params.set('departmentId', dId);
            if (st) params.set('status', st);
            if (q) params.set('search', q);

            const qs = params.toString() ? '?' + params.toString() : '';
            const data = await apiRequest('/payroll/items' + qs);
            const summary = data?.summary || {};
            const items = Array.isArray(data?.items) ? data.items : [];

            if (sumEl) {
                sumEl.innerHTML = `
                    <div class="pr-kpi-card">
                        <span class="pr-kpi-label">Employees</span>
                        <span class="pr-kpi-value">${Number(summary.employeeCount || 0)}</span>
                    </div>
                    <div class="pr-kpi-card">
                        <span class="pr-kpi-label">Gross Payroll</span>
                        <span class="pr-kpi-value">${esc(formatPaise(summary.grossPayrollPaise, 'INR'))}</span>
                    </div>
                    <div class="pr-kpi-card">
                        <span class="pr-kpi-label">Deductions</span>
                        <span class="pr-kpi-value">${esc(formatPaise(summary.totalDeductionsPaise, 'INR'))}</span>
                    </div>
                    <div class="pr-kpi-card pr-kpi-card--highlight">
                        <span class="pr-kpi-label">Net Payroll</span>
                        <span class="pr-kpi-value">${esc(formatPaise(summary.netPayrollPaise, 'INR'))}</span>
                    </div>
                    <div class="pr-kpi-card">
                        <span class="pr-kpi-label">Pending Reviews</span>
                        <span class="pr-kpi-value">${Number(summary.pendingReviews || 0)}</span>
                    </div>
                `;
            }

            if (!items.length) {
                listEl.innerHTML = `
                    <div class="empty-state">
                        <p class="empty-state-title">No payroll items found</p>
                        <p class="empty-state-desc">${isHr() ? 'Create a payroll period, then calculate individual or batch payroll to generate records.' : 'No payroll records are currently assigned within your reporting scope for this filter.'}</p>
                    </div>
                `;
                return;
            }

            const hr = isHr();
            listEl.innerHTML = `
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Employee</th>
                            <th>Department</th>
                            <th>Month</th>
                            <th class="pr-num">Paid Days</th>
                            <th class="pr-num">Gross</th>
                            <th class="pr-num">Deductions</th>
                            <th class="pr-num">Net Pay</th>
                            <th>Status</th>
                            <th>Actions</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${items.map(row => {
                            const acts = [];
                            acts.push(`<button type="button" class="btn btn--outline btn--sm" data-pr-action="preview" data-id="${esc(row.id)}">Preview</button>`);
                            if (hr && row.status === 'DRAFT') {
                                acts.push(`<button type="button" class="btn btn--outline btn--sm" data-pr-action="submit" data-id="${esc(row.id)}">Submit</button>`);
                            }
                            if ((row.status === 'DRAFT' || row.status === 'PENDING_REVIEW') && isMgr()) {
                                acts.push(`<button type="button" class="btn btn--primary btn--sm" data-pr-action="review" data-id="${esc(row.id)}">Mark Reviewed</button>`);
                            }
                            if (hr && (row.status === 'DRAFT' || row.status === 'PENDING_REVIEW')) {
                                acts.push(`<button type="button" class="btn btn--primary btn--sm" data-pr-action="approve" data-id="${esc(row.id)}">Approve</button>`);
                            }
                            if (hr && row.status === 'APPROVED') {
                                acts.push(`<button type="button" class="btn btn--primary btn--sm" data-pr-action="publish" data-id="${esc(row.id)}">Publish</button>`);
                            }
                            if (hr && (row.status === 'APPROVED' || row.status === 'PUBLISHED')) {
                                acts.push(`<button type="button" class="btn btn--outline btn--sm" data-pr-action="revise" data-id="${esc(row.id)}" data-emp="${esc(row.employeeId)}" data-period="${esc(row.periodId)}" data-ctc="${esc(row.annualCtcPaise)}" data-days="${esc(row.paidDays)}" data-ot="${esc(row.overtimeHours)}" data-bonus="${esc(row.bonusPaise)}" data-tds="${esc(row.tdsPaise)}" data-reimb="${esc(row.reimbursementPaise)}">Revise</button>`);
                            }
                            if (row.snapshotId && hr) {
                                acts.push(`<button type="button" class="btn btn--outline btn--sm" data-pr-action="pdf" data-id="${esc(row.snapshotId)}" data-code="${esc(row.employeeCode)}" data-period-code="${esc(row.periodCode)}">PDF</button>`);
                            }
                            return `
                                <tr>
                                    <td data-label="Employee"><strong>${esc(row.employeeName)}</strong><br><span class="text-muted">${esc(row.employeeCode)}${row.revisionNumber > 1 ? ` · Rev ${row.revisionNumber}` : ''}</span></td>
                                    <td data-label="Department">${esc(row.departmentName)}</td>
                                    <td data-label="Month">${esc(row.periodLabel)}</td>
                                    <td data-label="Paid Days" class="pr-num">${esc(row.paidDays)} / ${esc(row.standardDays)}</td>
                                    <td data-label="Gross" class="pr-num">${esc(formatPaise(row.grossEarningsPaise, row.currency))}</td>
                                    <td data-label="Deductions" class="pr-num">${esc(formatPaise(row.totalDeductionsPaise, row.currency))}</td>
                                    <td data-label="Net Pay" class="pr-num"><strong>${esc(formatPaise(row.netPayPaise, row.currency))}</strong></td>
                                    <td data-label="Status">${statusPill(row.status)}</td>
                                    <td data-label="Actions"><div class="pr-actions-cell">${acts.join('')}</div></td>
                                </tr>
                            `;
                        }).join('')}
                    </tbody>
                </table>
            `;
        } catch (err) {
            if (sumEl) sumEl.innerHTML = '';
            showUnavailable(listEl, err);
        }
    }

    async function loadMyPayslips() {
        const el = document.getElementById('prMyPayslipsContainer');
        if (!el) return;
        el.innerHTML = `<div class="empty-state">Loading published payslips...</div>`;
        try {
            const slips = await apiRequest('/payroll/my-payslips');
            if (!Array.isArray(slips) || !slips.length) {
                el.innerHTML = `
                    <div class="empty-state">
                        <p class="empty-state-title">No published payslips yet</p>
                        <p class="empty-state-desc">Once HR publishes your monthly payslip, it will appear here for preview and PDF download.</p>
                    </div>
                `;
                return;
            }
            el.innerHTML = `
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Salary Month</th>
                            <th>Payslip Ref</th>
                            <th class="pr-num">Paid Days</th>
                            <th class="pr-num">Gross Earnings</th>
                            <th class="pr-num">Deductions</th>
                            <th class="pr-num">Net Transfer</th>
                            <th>Actions</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${slips.map(s => `
                            <tr>
                                <td data-label="Salary Month"><strong>${esc(s.periodLabel)}</strong></td>
                                <td data-label="Payslip Ref">${esc(s.payslipNumber)}</td>
                                <td data-label="Paid Days" class="pr-num">${esc(s.paidDays)} / ${esc(s.standardDays)}</td>
                                <td data-label="Gross Earnings" class="pr-num">${esc(formatPaise(s.grossEarningsPaise, s.currency))}</td>
                                <td data-label="Deductions" class="pr-num">${esc(formatPaise(s.totalDeductionsPaise, s.currency))}</td>
                                <td data-label="Net Transfer" class="pr-num"><strong>${esc(formatPaise(s.netTransferPaise, s.currency))}</strong></td>
                                <td data-label="Actions">
                                    <div class="pr-actions-cell">
                                        <button type="button" class="btn btn--outline btn--sm" data-pr-action="view-slip" data-id="${esc(s.id)}">View Payslip</button>
                                        <button type="button" class="btn btn--primary btn--sm" data-pr-action="pdf" data-id="${esc(s.id)}" data-code="${esc(s.employeeCode)}" data-period-code="${esc(s.periodCode)}">Download PDF</button>
                                    </div>
                                </td>
                            </tr>
                        `).join('')}
                    </tbody>
                </table>
            `;
        } catch (err) {
            showUnavailable(el, err);
        }
    }

    async function loadStructuresTab() {
        const el = document.getElementById('prStructuresContainer');
        if (!el) return;
        el.innerHTML = `<div class="empty-state">Loading salary structures...</div>`;
        try {
            await loadReferenceLists();
            const list = await apiRequest('/payroll/salary-structures');
            if (!Array.isArray(list) || !list.length) {
                el.innerHTML = `<div class="empty-state"><p class="empty-state-title">No salary structures configured</p><p class="empty-state-desc">Add an effective-dated annual CTC structure to enable batch payroll calculation.</p></div>`;
                return;
            }
            el.innerHTML = `
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Employee</th>
                            <th>Department</th>
                            <th>Effective From</th>
                            <th>Effective To</th>
                            <th class="pr-num">Annual CTC</th>
                            <th>PF / PT</th>
                            <th class="pr-num">Default TDS / mo</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${list.map(s => `
                            <tr>
                                <td data-label="Employee"><strong>${esc(s.employeeName)}</strong><br><span class="text-muted">${esc(s.employeeCode)}</span></td>
                                <td data-label="Department">${esc(s.departmentName)}</td>
                                <td data-label="Effective From">${esc(s.effectiveFrom)}</td>
                                <td data-label="Effective To">${esc(s.effectiveTo || 'Current')}</td>
                                <td data-label="Annual CTC" class="pr-num"><strong>${esc(formatPaise(s.annualCtcPaise, s.currency))}</strong></td>
                                <td data-label="PF / PT">${s.pfEligible ? 'PF Yes' : 'PF No'} / ${s.ptApplicable ? 'PT Yes' : 'PT No'}</td>
                                <td data-label="Default TDS" class="pr-num">${esc(formatPaise(s.defaultTdsPaise, s.currency))}</td>
                            </tr>
                        `).join('')}
                    </tbody>
                </table>
            `;
        } catch (err) {
            showUnavailable(el, err);
        }
    }

    async function loadRulesAndProfilesTab() {
        const rulesEl = document.getElementById('prRulesContainer');
        const profEl = document.getElementById('prProfilesContainer');
        if (!rulesEl || !profEl) return;
        rulesEl.innerHTML = `<div class="empty-state">Loading payroll rules...</div>`;
        profEl.innerHTML = `<div class="empty-state">Loading statutory profiles...</div>`;
        try {
            const [rules, profiles] = await Promise.all([
                apiRequest('/payroll/rules'),
                apiRequest('/payroll/profiles')
            ]);
            rulesEl.innerHTML = `
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Version</th>
                            <th>Rule Name</th>
                            <th>Month Days / OT Hrs</th>
                            <th>Basic / HRA / TA / DA</th>
                            <th>PF (Emp / Er)</th>
                            <th class="pr-num">Default PT</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${(rules || []).map(r => `
                            <tr>
                                <td data-label="Version"><strong>v${esc(r.ruleVersion)}</strong></td>
                                <td data-label="Rule Name">${esc(r.ruleName)}<br><span class="text-muted">${esc(r.companyLegalName)}</span></td>
                                <td data-label="Divisors">${esc(r.standardMonthDays)} days / ${esc(r.standardDailyHours)}h</td>
                                <td data-label="Percentages">${esc(r.basicPctOfMonthlyCtc)}% / ${esc(r.hraPctOfBasic)}% / ${esc(r.taPctOfBasic)}% / ${esc(r.daPctOfBasic)}%</td>
                                <td data-label="PF">${esc(r.employeePfPctOfBasic)}% / ${esc(r.employerPfPctOfBasic)}%</td>
                                <td data-label="Default PT" class="pr-num">${esc(formatPaise(r.defaultProfessionalTaxPaise, 'INR'))}</td>
                            </tr>
                        `).join('')}
                    </tbody>
                </table>
            `;

            profEl.innerHTML = `
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Employee</th>
                            <th>Location</th>
                            <th>PAN (Masked)</th>
                            <th>UAN (Masked)</th>
                            <th>Bank / IFSC</th>
                            <th>Account (Masked)</th>
                            <th>Action</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${(profiles || []).map(p => `
                            <tr>
                                <td data-label="Employee"><strong>${esc(p.fullName)}</strong><br><span class="text-muted">${esc(p.employeeCode)}</span></td>
                                <td data-label="Location">${esc(p.workLocation)}</td>
                                <td data-label="PAN">${esc(p.panNumberMasked)}</td>
                                <td data-label="UAN">${esc(p.uanNumberMasked)}</td>
                                <td data-label="Bank">${esc(p.bankName)}<br><span class="text-muted">${esc(p.ifscCode)}</span></td>
                                <td data-label="Account">${esc(p.accountNumberMasked)}</td>
                                <td data-label="Action"><button type="button" class="btn btn--outline btn--sm" data-pr-action="edit-profile" data-id="${esc(p.employeeId)}" data-name="${esc(p.fullName)}">Update</button></td>
                            </tr>
                        `).join('')}
                    </tbody>
                </table>
            `;
        } catch (err) {
            showUnavailable(rulesEl, err);
            profEl.innerHTML = '';
        }
    }

    async function loadManagerAssignmentsTab() {
        const el = document.getElementById('prManagerAssignmentsContainer');
        if (!el) return;
        el.innerHTML = `<div class="empty-state">Loading manager assignments...</div>`;
        try {
            await loadReferenceLists();
            const list = await apiRequest('/payroll/manager-assignments');
            if (!Array.isArray(list) || !list.length) {
                el.innerHTML = `<div class="empty-state"><p class="empty-state-title">No manager assignments yet</p><p class="empty-state-desc">Assign specific employees to a MANAGER user so they can review only their assigned team payroll.</p></div>`;
                return;
            }
            el.innerHTML = `
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Manager</th>
                            <th>Assigned Employee</th>
                            <th>Department</th>
                            <th>Can Review Payroll</th>
                            <th>Status</th>
                            <th>Action</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${list.map(a => `
                            <tr>
                                <td data-label="Manager"><strong>${esc(a.managerName)}</strong><br><span class="text-muted">${esc(a.managerCode)}</span></td>
                                <td data-label="Employee"><strong>${esc(a.employeeName)}</strong><br><span class="text-muted">${esc(a.employeeCode)}</span></td>
                                <td data-label="Department">${esc(a.departmentName)}</td>
                                <td data-label="Can Review">${a.canReviewPayroll ? 'Yes' : 'View Only'}</td>
                                <td data-label="Status">${statusPill(a.active ? 'ACTIVE' : 'REVOKED')}</td>
                                <td data-label="Action">${a.active ? `<button type="button" class="btn btn--outline btn--sm" data-pr-action="revoke-mgr" data-id="${esc(a.id)}">Revoke</button>` : '—'}</td>
                            </tr>
                        `).join('')}
                    </tbody>
                </table>
            `;
        } catch (err) {
            showUnavailable(el, err);
        }
    }

    function renderPayslipSheet(data) {
        const lines = Array.isArray(data.lineItems) ? data.lineItems : [];
        const earnings = lines.filter(l => l.category === 'EARNING');
        const deductions = lines.filter(l => l.category === 'DEDUCTION');
        const rows = Math.max(earnings.length, deductions.length, 8);
        const curr = data.currency || 'INR';

        const panDisplay = data.panNumber || data.panNumberMasked || 'NA';
        const uanDisplay = data.uanNumber || data.uanNumberMasked || 'NA';
        const acctDisplay = data.accountNumberMasked || 'NA';
        const showSensitive = Boolean(data.panNumber || data.panNumberMasked || data.accountNumberMasked);
        const employerPf = Number(data.employerPfPaise || 0);

        let bodyRows = '';
        for (let i = 0; i < rows; i++) {
            const e = earnings[i];
            const d = deductions[i];
            bodyRows += `
                <tr>
                    <td>${e ? esc(String(e.label).toUpperCase() + ' :') : '&nbsp;'}</td>
                    <td class="ps-amt">${e ? esc(e.displayValue || formatPaisePlain(e.amountPaise)) : ''}</td>
                    <td class="ps-split">${d ? esc(String(d.label).toUpperCase() + ' :') : '&nbsp;'}</td>
                    <td class="ps-amt">${d ? esc(d.displayValue || formatPaisePlain(d.amountPaise)) : ''}</td>
                </tr>
            `;
        }

        const company = data.companyLegalName || 'Kanishk Services Private Limited';
        const slipRef = data.payslipNumber || (data.status ? `Preview (${data.status})` : 'Draft Preview');
        const area = document.getElementById('payslipPrintArea');
        if (!area) return;

        area.innerHTML = `
            <div class="ps-header">
                <img src="assets/kanishk-logo.png" alt="Kanishk Services" class="ps-logo">
                <div class="ps-header-titles">
                    <p class="ps-company">${esc(company)}</p>
                    <p class="ps-month">Pay Slip for the Month of ${esc(data.periodLabel || data.periodCode || '')}</p>
                    <p class="ps-ref">Ref: ${esc(slipRef)} &middot; Rule v${esc(data.ruleVersion || 1)}</p>
                </div>
            </div>
            <table class="ps-grid-meta">
                <tbody>
                    <tr>
                        <td class="ps-meta-label">EMP ID :</td>
                        <td class="ps-meta-val">${esc(data.employeeCode || 'NA')}</td>
                        <td class="ps-meta-label ps-meta-divider">PAN NUMBER :</td>
                        <td class="ps-meta-val">${showSensitive ? esc(panDisplay) : 'Restricted'}</td>
                    </tr>
                    <tr>
                        <td class="ps-meta-label">NAME :</td>
                        <td class="ps-meta-val">${esc(data.employeeName || 'NA')}</td>
                        <td class="ps-meta-label ps-meta-divider">PF NUMBER :</td>
                        <td class="ps-meta-val">${showSensitive ? esc(data.pfNumber || 'NA') : 'Restricted'}</td>
                    </tr>
                    <tr>
                        <td class="ps-meta-label">DOJ :</td>
                        <td class="ps-meta-val">${esc(formatDoj(data.hireDate))}</td>
                        <td class="ps-meta-label ps-meta-divider">PAID DAYS CURRENT MONTH :</td>
                        <td class="ps-meta-val">${esc(data.paidDays ?? '0')}</td>
                    </tr>
                    <tr>
                        <td class="ps-meta-label">DEPARTMENT :</td>
                        <td class="ps-meta-val">${esc(data.departmentName || 'NA')}</td>
                        <td class="ps-meta-label ps-meta-divider">BANK NAME :</td>
                        <td class="ps-meta-val">${showSensitive ? esc(data.bankName || 'NA') : 'Restricted'}</td>
                    </tr>
                    <tr>
                        <td class="ps-meta-label">DESIGNATION :</td>
                        <td class="ps-meta-val">${esc(data.designation || 'NA')}</td>
                        <td class="ps-meta-label ps-meta-divider">BANK IFSC CODE :</td>
                        <td class="ps-meta-val">${showSensitive ? esc(data.ifscCode || 'NA') : 'Restricted'}</td>
                    </tr>
                    <tr>
                        <td class="ps-meta-label">LOCATION :</td>
                        <td class="ps-meta-val">${showSensitive ? esc(data.workLocation || 'NA') : 'Restricted'}</td>
                        <td class="ps-meta-label ps-meta-divider">ACCOUNT NUMBER :</td>
                        <td class="ps-meta-val">${showSensitive ? esc(acctDisplay) : 'Restricted'}</td>
                    </tr>
                    <tr>
                        <td class="ps-meta-label">UAN NUMBER :</td>
                        <td class="ps-meta-val">${showSensitive ? esc(uanDisplay) : 'Restricted'}</td>
                        <td class="ps-meta-label ps-meta-divider">CURRENCY :</td>
                        <td class="ps-meta-val">${esc(curr)}</td>
                    </tr>
                </tbody>
            </table>
            <table class="ps-table">
                <thead>
                    <tr>
                        <th>Earnings</th>
                        <th class="ps-amt">Amount (${esc(curr)})</th>
                        <th class="ps-split">Deductions</th>
                        <th class="ps-amt">Amount (${esc(curr)})</th>
                    </tr>
                </thead>
                <tbody>
                    ${bodyRows}
                    <tr class="ps-gross-row">
                        <td>GROSS EARNINGS :</td>
                        <td class="ps-amt">${esc(formatPaise(data.grossEarningsPaise, curr))}</td>
                        <td class="ps-split">GROSS DEDUCTIONS :</td>
                        <td class="ps-amt">${esc(formatPaise(data.totalDeductionsPaise, curr))}</td>
                    </tr>
                </tbody>
            </table>
            <table class="ps-summary-table">
                <tbody>
                    <tr>
                        <td class="ps-sum-label">NET PAY :</td>
                        <td class="ps-sum-val">${esc(formatPaise(data.netPayPaise, curr))}</td>
                    </tr>
                    <tr>
                        <td class="ps-sum-label">TOTAL REIMBURSEMENT :</td>
                        <td class="ps-sum-val">${esc(formatPaise(data.reimbursementPaise, curr))}</td>
                    </tr>
                    <tr class="ps-net-highlight">
                        <td class="ps-sum-label">NET TRANSFER :</td>
                        <td class="ps-sum-val">${esc(formatPaise(data.netTransferPaise, curr))}</td>
                    </tr>
                    <tr>
                        <td class="ps-sum-label">IN WORDS :</td>
                        <td class="ps-sum-val">${esc(data.amountInWords || '')}</td>
                    </tr>
                </tbody>
            </table>
            ${employerPf > 0 ? `<div class="ps-note">Employer PF Contribution (not deducted from Net Pay): ${esc(formatPaise(employerPf, curr))}</div>` : ''}
            <div class="ps-footer">This is a computer generated document, hence no signature is required.</div>
        `;
    }

    function openPreviewModal(data, pdfSnapshotId) {
        renderPayslipSheet(data);
        currentPreviewPayslipId = pdfSnapshotId || null;
        currentPreviewFileName = `Payslip_${data.employeeCode || 'EMP'}_${data.periodCode || 'MONTH'}.pdf`;

        const meta = document.getElementById('payslipPreviewMeta');
        if (meta) meta.textContent = `${data.employeeName || ''} · ${data.periodLabel || ''}`;
        const dlBtn = document.getElementById('prDownloadPdfBtn');
        if (dlBtn) dlBtn.classList.toggle('hidden', !currentPreviewPayslipId);

        const modal = document.getElementById('payslipPreviewModal');
        if (typeof openModalElement === 'function') openModalElement(modal);
        else modal?.classList.remove('hidden');
    }

    function closePreviewModal() {
        document.getElementById('payslipPreviewModal')?.classList.add('hidden');
    }

    function openCreatePeriodModal() {
        const now = new Date();
        openActionModal('Create Monthly Payroll Period', [
            { name: 'payYear', label: 'Year', type: 'number', min: 2000, max: 2100, value: now.getFullYear(), required: true },
            { name: 'payMonth', label: 'Month (1–12)', type: 'number', min: 1, max: 12, value: now.getMonth() + 1, required: true },
            { name: 'standardDays', label: 'Standard Days in Month', type: 'number', min: 1, max: 31, value: 30, required: true }
        ], async (values) => {
            await apiRequest('/payroll/periods', {
                method: 'POST',
                body: {
                    payYear: Number(values.payYear),
                    payMonth: Number(values.payMonth),
                    standardDays: Number(values.standardDays)
                }
            });
            setNotice('Payroll period created.', true);
            await loadRunsTab();
        });
    }

    function openCalculateOrReviseModal(revisionCtx) {
        if (!cachedPeriods.length) {
            setNotice('Create a monthly payroll period first.');
            return;
        }
        const title = revisionCtx ? 'Create Controlled Payroll Revision' : 'Calculate Employee Payroll';
        const fields = [];
        if (revisionCtx) {
            fields.push({ name: 'revisionReason', label: 'Reason for Revision (Audit Trail)', required: true });
        } else {
            fields.push({
                name: 'periodId', label: 'Payroll Period', type: 'select', required: true,
                options: cachedPeriods.map(p => ({ value: p.id, label: `${p.periodLabel} (${p.periodCode})` }))
            });
            fields.push({
                name: 'employeeId', label: 'Employee', type: 'select', required: true,
                options: cachedEmployees.map(e => ({ value: e.id, label: `${e.fullName} (${e.employeeCode})` }))
            });
        }
        fields.push(
            { name: 'annualCtcInr', label: 'Annual CTC (INR) — leave blank to use structure', type: 'number', min: 0, value: revisionCtx ? (Number(revisionCtx.ctc || 0) / 100).toFixed(2) : '' },
            { name: 'paidDays', label: 'Paid Days', type: 'number', min: 0, value: revisionCtx ? revisionCtx.days : 30, required: true },
            { name: 'overtimeHours', label: 'Overtime Hours', type: 'number', min: 0, value: revisionCtx ? revisionCtx.ot : 0, required: true },
            { name: 'bonusInr', label: 'Bonus (INR)', type: 'number', min: 0, value: revisionCtx ? (Number(revisionCtx.bonus || 0) / 100).toFixed(2) : 0 },
            { name: 'tdsInr', label: 'Verified TDS (INR)', type: 'number', min: 0, value: revisionCtx ? (Number(revisionCtx.tds || 0) / 100).toFixed(2) : 0 },
            { name: 'reimbursementInr', label: 'Reimbursement (INR)', type: 'number', min: 0, value: revisionCtx ? (Number(revisionCtx.reimb || 0) / 100).toFixed(2) : 0 }
        );

        openActionModal(title, fields, async (values) => {
            const payload = {
                paidDays: Number(values.paidDays),
                overtimeHours: Number(values.overtimeHours || 0),
                bonusPaise: rupeesToPaise(values.bonusInr),
                tdsPaise: rupeesToPaise(values.tdsInr),
                reimbursementPaise: rupeesToPaise(values.reimbursementInr)
            };
            if (String(values.annualCtcInr || '').trim() !== '') {
                payload.annualCtcPaise = rupeesToPaise(values.annualCtcInr);
            }
            if (revisionCtx) {
                payload.revisionReason = values.revisionReason;
                await apiRequest(`/payroll/items/${encodeURIComponent(revisionCtx.id)}/revise`, { method: 'POST', body: payload });
                setNotice('Controlled payroll revision created in DRAFT.', true);
            } else {
                payload.periodId = values.periodId;
                payload.employeeId = values.employeeId;
                payload.updateExistingDraft = true;
                await apiRequest('/payroll/items/calculate', { method: 'POST', body: payload });
                setNotice('Payroll calculated and saved.', true);
            }
            await loadRunsTab();
        });
    }

    function openImportExcelModal() {
        if (!cachedPeriods.length) {
            setNotice('Create a payroll period before importing an Excel workbook.');
            return;
        }
        const options = cachedPeriods.map(p => `<option value="${esc(p.id)}">${esc(p.periodLabel)} (${esc(p.periodCode)})</option>`).join('');
        openActionModal('Controlled Excel Payroll Import (.xlsx)', [
            { name: 'periodId', label: 'Target Payroll Period', type: 'select', required: true,
              options: cachedPeriods.map(p => ({ value: p.id, label: `${p.periodLabel} (${p.periodCode})` })) },
            { name: 'fileBase64', label: 'Base64 .xlsx Content (or use upload button below)', required: false }
        ], async (values) => {
            if (!lastImportPayload && !values.fileBase64) {
                throw new Error('Select an .xlsx file or paste base64 content first.');
            }
            const b64 = lastImportPayload || values.fileBase64;
            const preview = await apiRequest(`/payroll/periods/${encodeURIComponent(values.periodId)}/import`, {
                method: 'POST',
                body: { fileBase64: b64, confirm: false }
            });
            const proceed = typeof window.showConfirmDialog === 'function'
                ? await window.showConfirmDialog({
                    title: 'Confirm Payroll Import',
                    message: `Parsed ${preview.totalParsedRows} rows: ${preview.validRowCount} valid to import, ${preview.skippedRowCount} skipped/duplicate. Proceed and save as DRAFT?`,
                    confirmLabel: 'Confirm Import',
                    danger: false
                })
                : window.confirm(`Import ${preview.validRowCount} valid rows (${preview.skippedRowCount} skipped)?`);
            if (proceed && preview.validRowCount > 0) {
                const res = await apiRequest(`/payroll/periods/${encodeURIComponent(values.periodId)}/import`, {
                    method: 'POST',
                    body: { fileBase64: b64, confirm: true }
                });
                setNotice(`Imported ${res.importedCount} payroll record(s) as DRAFT.`, true);
                lastImportPayload = null;
                await loadRunsTab();
            } else {
                setNotice(`Import preview complete: ${preview.validRowCount} valid, ${preview.skippedRowCount} skipped.`, true);
            }
        });
        // Attach a real file picker inside the opened modal
        const body = document.querySelector('#actionModal .modal-body');
        if (body && !document.getElementById('prXlsxFileInput')) {
            const wrap = document.createElement('div');
            wrap.className = 'form-group';
            wrap.innerHTML = `<label for="prXlsxFileInput" class="form-label">Upload .xlsx Workbook (SalarySlip sheet)</label>
                <input type="file" id="prXlsxFileInput" class="form-control" accept=".xlsx">
                <p class="card-subtitle" style="margin-top:4px;">First step runs a dry-run preview &amp; duplicate check before writing any records.</p>`;
            body.insertBefore(wrap, body.firstChild);
            document.getElementById('prXlsxFileInput')?.addEventListener('change', (ev) => {
                const file = ev.target.files?.[0];
                if (!file) return;
                const reader = new FileReader();
                reader.onload = () => {
                    lastImportPayload = String(reader.result || '');
                };
                reader.readAsDataURL(file);
            });
        }
        void options;
    }

    function openAddStructureModal() {
        openActionModal('Add Employee Salary Structure', [
            { name: 'employeeId', label: 'Employee', type: 'select', required: true,
              options: cachedEmployees.map(e => ({ value: e.id, label: `${e.fullName} (${e.employeeCode})` })) },
            { name: 'effectiveFrom', label: 'Effective From', type: 'date', required: true },
            { name: 'annualCtcInr', label: 'Annual CTC (INR)', type: 'number', min: 0, required: true },
            { name: 'defaultTdsInr', label: 'Default Monthly TDS (INR)', type: 'number', min: 0, value: 0 },
            { name: 'pfEligible', label: 'PF Eligible', type: 'select', options: [{ value: 'true', label: 'Yes' }, { value: 'false', label: 'No' }] },
            { name: 'ptApplicable', label: 'Professional Tax Applicable', type: 'select', options: [{ value: 'true', label: 'Yes' }, { value: 'false', label: 'No' }] }
        ], async (values) => {
            await apiRequest('/payroll/salary-structures', {
                method: 'POST',
                body: {
                    employeeId: values.employeeId,
                    effectiveFrom: values.effectiveFrom,
                    annualCtcPaise: rupeesToPaise(values.annualCtcInr),
                    defaultTdsPaise: rupeesToPaise(values.defaultTdsInr),
                    pfEligible: values.pfEligible !== 'false',
                    ptApplicable: values.ptApplicable !== 'false',
                    currency: 'INR'
                }
            });
            setNotice('Salary structure saved.', true);
            await loadStructuresTab();
        });
    }

    function openAddRuleModal() {
        openActionModal('Create New Payroll Rule Version', [
            { name: 'ruleName', label: 'Rule Name', required: true, value: 'Kanishk Payroll Rule Update' },
            { name: 'companyLegalName', label: 'Company Legal Name', required: true, value: 'Kanishk Services Private Limited' },
            { name: 'standardMonthDays', label: 'Standard Month Days', type: 'number', min: 1, max: 31, value: 30, required: true },
            { name: 'standardDailyHours', label: 'Standard Daily Hours (OT divisor)', type: 'number', min: 1, max: 24, value: 8, required: true },
            { name: 'basicPctOfMonthlyCtc', label: 'Basic % of Monthly CTC', type: 'number', min: 1, max: 100, value: 60, required: true },
            { name: 'hraPctOfBasic', label: 'HRA % of Basic', type: 'number', min: 0, max: 200, value: 40, required: true },
            { name: 'taPctOfBasic', label: 'TA % of Basic', type: 'number', min: 0, max: 200, value: 10, required: true },
            { name: 'daPctOfBasic', label: 'DA % of Basic', type: 'number', min: 0, max: 200, value: 10, required: true },
            { name: 'employeePfPctOfBasic', label: 'Employee PF % of Basic', type: 'number', min: 0, max: 100, value: 12, required: true },
            { name: 'employerPfPctOfBasic', label: 'Employer PF % of Basic', type: 'number', min: 0, max: 100, value: 12, required: true },
            { name: 'defaultPtInr', label: 'Default Professional Tax (INR)', type: 'number', min: 0, value: 200, required: true }
        ], async (values) => {
            await apiRequest('/payroll/rules', {
                method: 'POST',
                body: {
                    ruleName: values.ruleName,
                    companyLegalName: values.companyLegalName,
                    standardMonthDays: Number(values.standardMonthDays),
                    standardDailyHours: Number(values.standardDailyHours),
                    basicPctOfMonthlyCtc: Number(values.basicPctOfMonthlyCtc),
                    hraPctOfBasic: Number(values.hraPctOfBasic),
                    taPctOfBasic: Number(values.taPctOfBasic),
                    daPctOfBasic: Number(values.daPctOfBasic),
                    employeePfPctOfBasic: Number(values.employeePfPctOfBasic),
                    employerPfPctOfBasic: Number(values.employerPfPctOfBasic),
                    defaultProfessionalTaxPaise: rupeesToPaise(values.defaultPtInr)
                }
            });
            setNotice('New payroll rule version created.', true);
            await loadRulesAndProfilesTab();
        });
    }

    function openEditProfileModal(employeeId, name) {
        openActionModal(`Update Statutory & Bank Profile — ${name}`, [
            { name: 'workLocation', label: 'Work Location' },
            { name: 'panNumber', label: 'PAN Number (leave blank to keep existing)' },
            { name: 'uanNumber', label: 'UAN Number (leave blank to keep existing)' },
            { name: 'pfNumber', label: 'PF Number (or NA)' },
            { name: 'bankName', label: 'Bank Name' },
            { name: 'ifscCode', label: 'Bank IFSC Code' },
            { name: 'accountNumber', label: 'Bank Account Number (leave blank to keep existing)' }
        ], async (values) => {
            const body = {};
            ['workLocation', 'panNumber', 'uanNumber', 'pfNumber', 'bankName', 'ifscCode', 'accountNumber'].forEach(k => {
                if (String(values[k] || '').trim() !== '') body[k] = String(values[k]).trim();
            });
            await apiRequest(`/payroll/profiles/${encodeURIComponent(employeeId)}`, { method: 'PUT', body });
            setNotice('Payroll profile updated (masked on read).', true);
            await loadRulesAndProfilesTab();
        });
    }

    function openAssignManagerModal() {
        const opts = cachedEmployees.map(e => ({ value: e.id, label: `${e.fullName} (${e.employeeCode})` }));
        openActionModal('Assign Employee to Manager Scope', [
            { name: 'managerEmployeeId', label: 'Manager', type: 'select', required: true, options: opts },
            { name: 'employeeId', label: 'Employee', type: 'select', required: true, options: opts },
            { name: 'canReviewPayroll', label: 'Allow Payroll Review', type: 'select', options: [{ value: 'true', label: 'Yes' }, { value: 'false', label: 'View Only' }] }
        ], async (values) => {
            await apiRequest('/payroll/manager-assignments', {
                method: 'POST',
                body: {
                    managerEmployeeId: values.managerEmployeeId,
                    employeeId: values.employeeId,
                    canReviewPayroll: values.canReviewPayroll !== 'false'
                }
            });
            setNotice('Manager reporting scope saved.', true);
            await loadManagerAssignmentsTab();
        });
    }

    async function handleActionClick(ev) {
        const btn = ev.target.closest('[data-pr-action]');
        if (!btn) return;
        const action = btn.dataset.prAction;
        const id = btn.dataset.id;
        try {
            if (action === 'preview') {
                const detail = await apiRequest(`/payroll/items/${encodeURIComponent(id)}`);
                openPreviewModal(detail, detail.snapshotId || null);
            } else if (action === 'view-slip') {
                const slip = await apiRequest(`/payroll/payslips/${encodeURIComponent(id)}`);
                openPreviewModal(slip, slip.id);
            } else if (action === 'pdf') {
                await fetchAuthorizedPdf(id, `Payslip_${btn.dataset.code || 'EMP'}_${btn.dataset.periodCode || ''}.pdf`);
                setNotice('Payslip PDF downloaded.', true);
            } else if (action === 'submit') {
                await apiRequest(`/payroll/items/${encodeURIComponent(id)}/submit`, { method: 'POST' });
                setNotice('Submitted for review.', true);
                await loadRunsTab();
            } else if (action === 'review') {
                await apiRequest(`/payroll/items/${encodeURIComponent(id)}/manager-review`, { method: 'POST', body: { note: 'Reviewed by manager' } });
                setNotice('Payroll marked as reviewed.', true);
                await loadRunsTab();
            } else if (action === 'approve') {
                await apiRequest(`/payroll/items/${encodeURIComponent(id)}/approve`, { method: 'POST', body: { note: 'Approved by HR' } });
                setNotice('Payroll approved.', true);
                await loadRunsTab();
            } else if (action === 'publish') {
                await apiRequest(`/payroll/items/${encodeURIComponent(id)}/publish`, { method: 'POST' });
                setNotice('Payslip published and snapshot locked.', true);
                await loadRunsTab();
            } else if (action === 'revise') {
                openCalculateOrReviseModal({
                    id,
                    ctc: btn.dataset.ctc,
                    days: btn.dataset.days,
                    ot: btn.dataset.ot,
                    bonus: btn.dataset.bonus,
                    tds: btn.dataset.tds,
                    reimb: btn.dataset.reimb
                });
            } else if (action === 'edit-profile') {
                openEditProfileModal(id, btn.dataset.name || 'Employee');
            } else if (action === 'revoke-mgr') {
                await apiRequest(`/payroll/manager-assignments/${encodeURIComponent(id)}/revoke`, { method: 'POST' });
                setNotice('Manager assignment revoked.', true);
                await loadManagerAssignmentsTab();
            }
        } catch (err) {
            setNotice(err.message);
        }
    }

    async function initPayrollSection() {
        syncRoleTabs();
        if (activeTab === 'runs') await loadRunsTab();
        else if (activeTab === 'mine') await loadMyPayslips();
        else if (activeTab === 'structures') await loadStructuresTab();
        else if (activeTab === 'profiles') await loadRulesAndProfilesTab();
        else if (activeTab === 'managers') await loadManagerAssignmentsTab();
    }

    document.addEventListener('DOMContentLoaded', () => {
        const payrollSection = document.getElementById('payrollSection');
        if (!payrollSection) return;

        // Wire tab switches
        document.getElementById('prTabRuns')?.addEventListener('click', () => switchTab('runs'));
        document.getElementById('prTabMyPayslips')?.addEventListener('click', () => switchTab('mine'));
        document.getElementById('prTabStructures')?.addEventListener('click', () => switchTab('structures'));
        document.getElementById('prTabProfiles')?.addEventListener('click', () => switchTab('profiles'));
        document.getElementById('prTabManagers')?.addEventListener('click', () => switchTab('managers'));
        document.getElementById('prTabLegacy')?.addEventListener('click', () => switchTab('legacy'));

        // Wire filters
        document.getElementById('prPeriodFilter')?.addEventListener('change', () => loadRunsTab());
        document.getElementById('prDeptFilter')?.addEventListener('change', () => loadRunsTab());
        document.getElementById('prStatusFilter')?.addEventListener('change', () => loadRunsTab());
        let searchTimer = null;
        document.getElementById('prSearchInput')?.addEventListener('input', () => {
            clearTimeout(searchTimer);
            searchTimer = setTimeout(() => loadRunsTab(), 220);
        });

        // Wire top & tab action buttons
        document.getElementById('prCreatePeriodBtn')?.addEventListener('click', openCreatePeriodModal);
        document.getElementById('prCalcItemBtn')?.addEventListener('click', () => openCalculateOrReviseModal(null));
        document.getElementById('prBatchCalcBtn')?.addEventListener('click', async () => {
            const pId = document.getElementById('prPeriodFilter')?.value || cachedPeriods[0]?.id;
            if (!pId) {
                setNotice('Create and select a payroll period first.');
                return;
            }
            try {
                const res = await apiRequest(`/payroll/periods/${encodeURIComponent(pId)}/calculate-all`, { method: 'POST' });
                setNotice(`Batch calculated ${res.createdCount} employee(s) (${res.skippedCount} skipped).`, true);
                await loadRunsTab();
            } catch (err) {
                setNotice(err.message);
            }
        });
        document.getElementById('prImportExcelBtn')?.addEventListener('click', openImportExcelModal);
        document.getElementById('prAddStructureBtn')?.addEventListener('click', openAddStructureModal);
        document.getElementById('prAddRuleBtn')?.addEventListener('click', openAddRuleModal);
        document.getElementById('prAddManagerAssignBtn')?.addEventListener('click', openAssignManagerModal);

        // Delegated action clicks
        payrollSection.addEventListener('click', handleActionClick);

        // Preview modal controls
        document.getElementById('prClosePayslipBtn')?.addEventListener('click', closePreviewModal);
        document.getElementById('prPrintPayslipBtn')?.addEventListener('click', () => window.print());
        document.getElementById('prDownloadPdfBtn')?.addEventListener('click', async () => {
            if (!currentPreviewPayslipId) return;
            try {
                await fetchAuthorizedPdf(currentPreviewPayslipId, currentPreviewFileName);
                setNotice('Payslip PDF downloaded.', true);
            } catch (err) {
                setNotice(err.message);
            }
        });
        document.getElementById('payslipPreviewModal')?.addEventListener('click', (ev) => {
            if (ev.target.id === 'payslipPreviewModal') closePreviewModal();
        });
        document.addEventListener('keydown', (ev) => {
            if (ev.key === 'Escape') closePreviewModal();
        });

        // Hook into showSection so opening Payroll initializes the new module cleanly
        if (typeof window.showSection === 'function') {
            const prev = window.showSection;
            window.showSection = async function (sectionName) {
                const out = await prev.apply(this, arguments);
                if (sectionName === 'payroll') {
                    await initPayrollSection();
                }
                return out;
            };
        }
    });
})();
