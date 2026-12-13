/* ==========================================================================
   Kanishk Services HRM — Partial-Day & Full-Day WFH Request Workflow UI
   Request & HR review workflow only (/api/wfh-requests). Does not alter
   clock-in/out, attendance classification, leave balances, or payroll.
   ========================================================================== */
(function () {
    'use strict';

    let cachedWfh = [];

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

    function statusPill(status, labelOverride) {
        if (typeof renderStatusPill === 'function') return renderStatusPill(status, labelOverride);
        return `<span class="status">${esc(labelOverride || status)}</span>`;
    }

    function fmtStamp(iso) {
        if (!iso) return '—';
        if (typeof formatDateTime === 'function') return formatDateTime(iso);
        return String(iso).slice(0, 16).replace('T', ' ');
    }

    function activateWfhTab() {
        const ordBtn = document.getElementById('tabOrdinaryLeave');
        const woBtn = document.getElementById('tabWeekOffExchange');
        const wfhBtn = document.getElementById('tabWfhRequests');
        const ordPanel = document.getElementById('ordinaryLeavePanel');
        const woPanel = document.getElementById('weekOffExchangePanel');
        const wfhPanel = document.getElementById('wfhRequestPanel');

        ordBtn?.classList.remove('is-active');
        ordBtn?.setAttribute('aria-selected', 'false');
        woBtn?.classList.remove('is-active');
        woBtn?.setAttribute('aria-selected', 'false');
        wfhBtn?.classList.add('is-active');
        wfhBtn?.setAttribute('aria-selected', 'true');

        ordPanel?.classList.add('hidden');
        woPanel?.classList.add('hidden');
        wfhPanel?.classList.remove('hidden');

        loadWfhRequests();
    }

    function syncWfhTimeFields() {
        const typeEl = document.getElementById('wfhRequestType');
        const timeGroup = document.getElementById('wfhTimeFields');
        const startEl = document.getElementById('wfhStartTime');
        const endEl = document.getElementById('wfhEndTime');
        const isPartial = !typeEl || typeEl.value === 'PARTIAL_DAY';

        timeGroup?.classList.toggle('hidden', !isPartial);
        if (startEl) {
            startEl.required = isPartial;
            if (!isPartial) startEl.value = '';
        }
        if (endEl) {
            endEl.required = isPartial;
            if (!isPartial) endEl.value = '';
        }
    }

    function setWfhError(msg) {
        const el = document.getElementById('wfhFormError');
        if (el) el.textContent = msg || '';
    }

    function hideWfhForm() {
        document.getElementById('wfhRequestFormCard')?.classList.add('hidden');
        document.getElementById('wfhRequestForm')?.reset();
        syncWfhTimeFields();
        setWfhError('');
    }

    function openWfhForm() {
        activateWfhTab();
        const card = document.getElementById('wfhRequestFormCard');
        if (card) {
            card.classList.remove('hidden');
            syncWfhTimeFields();
            setWfhError('');
            document.getElementById('wfhRequestType')?.focus();
        }
    }

    async function loadWfhRequests() {
        const listEl = document.getElementById('wfhRequestList');
        const summaryEl = document.getElementById('wfhSummaryStrip');
        const badgeEl = document.getElementById('wfhPendingBadge');
        if (!listEl || typeof apiRequest !== 'function') return;

        listEl.innerHTML = '<div class="card"><div class="card__body"><p class="empty-state">Loading work-from-home requests…</p></div></div>';

        try {
            const endpoint = isHr() ? '/wfh-requests/all' : '/wfh-requests';
            const rows = await apiRequest(endpoint);
            const submitBtn = document.getElementById('submitWfhBtn');
            if (submitBtn) submitBtn.disabled = false;
            cachedWfh = Array.isArray(rows) ? rows : [];

            const pending = cachedWfh.filter(r => r.status === 'PENDING').length;
            const approved = cachedWfh.filter(r => r.status === 'APPROVED').length;
            const partialCount = cachedWfh.filter(r => r.requestType === 'PARTIAL_DAY').length;
            const fullCount = cachedWfh.filter(r => r.requestType === 'FULL_DAY').length;

            if (badgeEl) {
                badgeEl.textContent = String(pending);
                badgeEl.classList.toggle('hidden', pending === 0);
            }

            if (summaryEl) {
                summaryEl.classList.remove('hidden');
                summaryEl.innerHTML = `
                    <div class="module-kpi-tile"><span class="label">${isHr() ? 'HR Review Queue' : 'My WFH Requests'}</span><span class="value">${cachedWfh.length}</span></div>
                    <div class="module-kpi-tile"><span class="label">Pending Review</span><span class="value">${pending}</span></div>
                    <div class="module-kpi-tile"><span class="label">Approved</span><span class="value">${approved}</span></div>
                    <div class="module-kpi-tile"><span class="label">Partial / Full-Day</span><span class="value">${partialCount} / ${fullCount}</span></div>
                `;
            }

            renderWfhList(listEl, cachedWfh);
        } catch (err) {
            if (summaryEl) summaryEl.classList.add('hidden');
            if (badgeEl) badgeEl.classList.add('hidden');
            const msg = String(err?.message || '');
            const isUnavailable = /\b404\b|route not found|not found/i.test(msg);
            const submitBtn = document.getElementById('submitWfhBtn');
            if (submitBtn && isUnavailable) submitBtn.disabled = true;
            listEl.innerHTML = `
                <div class="error-state" role="alert">
                    <p class="error-state__title">${isUnavailable ? 'WFH Request API Not Enabled on Connected Server' : 'Unable to load WFH requests'}</p>
                    <p class="error-state__desc">${isUnavailable
                        ? 'The connected API server does not yet serve /wfh-requests. Deploy the updated Supabase Edge Function (after applying the database migration) or connect to the Spring Boot backend to use this workflow.'
                        : esc(msg || 'Check backend availability and try again.')}</p>
                    <button type="button" id="retryWfhLoadBtn" class="btn btn--outline btn--sm">Retry</button>
                </div>
            `;
            listEl.querySelector('#retryWfhLoadBtn')?.addEventListener('click', loadWfhRequests);
        }
    }

    function renderWfhList(container, rows) {
        if (!rows.length) {
            container.innerHTML = `
                <div class="card"><div class="card__body">
                    <p class="empty-state">No work-from-home requests yet. Use <strong>Request WFH</strong> to submit a partial-day or full-day request.</p>
                </div></div>
            `;
            return;
        }

        const hrMode = isHr();
        const myEmpId = typeof currentUser !== 'undefined' && currentUser
            ? (currentUser.employeeId || currentUser.id)
            : null;

        container.innerHTML = rows.map(req => {
            const isPending = req.status === 'PENDING';
            const isApproved = req.status === 'APPROVED';
            const isOwner = !hrMode || (myEmpId && req.employeeId === myEmpId);
            const isPartial = req.requestType === 'PARTIAL_DAY';
            const typeLabel = isPartial ? 'Partial-Day WFH' : 'Full-Day WFH';
            const windowText = isPartial
                ? `${esc(req.startTime || '—')} – ${esc(req.endTime || '—')} (${esc(req.businessZone || 'Asia/Kolkata')})`
                : 'Full working day (deadline/shift policy pending HR confirmation)';

            const employeeMeta = hrMode
                ? `<div class="request-meta-row"><strong>${esc(req.employee || 'Employee')}</strong>${req.employeeCode ? ` · ${esc(req.employeeCode)}` : ''}${req.department ? ` · ${esc(req.department)}` : ''}</div>`
                : '';

            const decisionMeta = req.decidedAt
                ? `<div class="wo-decision-note"><strong>${esc(req.status)}</strong> by ${esc(req.reviewerName || 'HR')} on ${esc(fmtStamp(req.decidedAt))}${req.decisionNote ? ` — “${esc(req.decisionNote)}”` : ''}</div>`
                : (req.cancelledAt
                    ? `<div class="wo-decision-note">Cancelled on ${esc(fmtStamp(req.cancelledAt))}</div>`
                    : '');

            const scopeNote = isApproved
                ? `<div class="wo-completion-note">Request consent recorded. Attendance enforcement and payroll rules are not automatically applied in this phase.</div>`
                : '';

            const actions = [];
            if (isPending && hrMode) {
                actions.push(`<button type="button" class="btn btn--primary btn--sm" data-wfh-action="approve" data-wfh-id="${esc(req.id)}">Approve</button>`);
                actions.push(`<button type="button" class="btn btn--danger btn--sm" data-wfh-action="reject" data-wfh-id="${esc(req.id)}">Reject</button>`);
            }
            if (isPending && isOwner) {
                actions.push(`<button type="button" class="btn btn--outline btn--sm" data-wfh-action="cancel" data-wfh-id="${esc(req.id)}">Cancel Request</button>`);
            }

            return `
                <article class="card request-card wo-request-card" aria-label="${esc(typeLabel)} request">
                    <div class="card__body">
                        <div class="request-card-head">
                            <div>
                                ${employeeMeta}
                                <h4 class="request-card-title">${esc(typeLabel)} · ${esc(req.workDate)}</h4>
                                <p class="card-subtitle">Submitted ${esc(fmtStamp(req.submittedAt))} · ${windowText}</p>
                            </div>
                            <div class="request-card-badges">
                                <span class="wo-proposed-tag">${isPartial ? 'Provisional 48h rule' : 'Deadline unconfirmed'}</span>
                                ${statusPill(req.status)}
                            </div>
                        </div>

                        <p class="request-reason">${esc(req.reason)}</p>
                        ${decisionMeta}
                        ${scopeNote}
                        ${actions.length ? `<div class="form-actions" style="margin-top: var(--space-12);">${actions.join('')}</div>` : ''}
                    </div>
                </article>
            `;
        }).join('');

        container.querySelectorAll('[data-wfh-action]').forEach(btn => {
            btn.addEventListener('click', () => {
                const id = btn.getAttribute('data-wfh-id');
                const action = btn.getAttribute('data-wfh-action');
                if (action === 'cancel') {
                    handleCancelWfh(id);
                } else if (action === 'approve' || action === 'reject') {
                    handleReviewWfh(id, action);
                }
            });
        });
    }

    async function handleSubmitWfh(e) {
        e.preventDefault();
        setWfhError('');

        const requestType = document.getElementById('wfhRequestType')?.value || 'PARTIAL_DAY';
        const workDate = document.getElementById('wfhWorkDate')?.value?.trim();
        const startTime = document.getElementById('wfhStartTime')?.value?.trim();
        const endTime = document.getElementById('wfhEndTime')?.value?.trim();
        const reason = document.getElementById('wfhReason')?.value?.trim();
        const submitBtn = document.getElementById('submitWfhBtn');

        if (!workDate || !reason) {
            setWfhError('Please provide the date and reason.');
            return;
        }
        if (requestType === 'PARTIAL_DAY') {
            if (!startTime || !endTime) {
                setWfhError('Please provide both remote start time and end time for partial-day WFH.');
                return;
            }
            if (endTime <= startTime) {
                setWfhError('Remote end time must be after start time.');
                return;
            }
        }

        const payload = { requestType, workDate, reason };
        if (requestType === 'PARTIAL_DAY') {
            payload.startTime = startTime;
            payload.endTime = endTime;
        }

        if (submitBtn) submitBtn.disabled = true;
        try {
            await apiRequest('/wfh-requests', { method: 'POST', body: payload });
            hideWfhForm();
            await loadWfhRequests();
            if (typeof setNotice === 'function') {
                setNotice('Work-from-home request submitted for HR review.', true);
            }
        } catch (err) {
            setWfhError(err.message || 'Unable to submit WFH request.');
        } finally {
            if (submitBtn) submitBtn.disabled = false;
        }
    }

    async function handleCancelWfh(id) {
        if (!id) return;
        if (!window.confirm('Cancel this pending work-from-home request?')) return;
        try {
            await apiRequest(`/wfh-requests/${encodeURIComponent(id)}/cancel`, { method: 'POST' });
            await loadWfhRequests();
            if (typeof setNotice === 'function') setNotice('Work-from-home request cancelled.', true);
        } catch (err) {
            if (typeof setNotice === 'function') setNotice(err.message || 'Unable to cancel WFH request.');
        }
    }

    function handleReviewWfh(id, decision) {
        if (!id || !decision || typeof openActionModal !== 'function') return;
        const isApprove = decision === 'approve';
        const req = cachedWfh.find(r => r.id === id);
        const title = isApprove ? 'Approve WFH Request' : 'Reject WFH Request';
        const detail = req
            ? `${req.requestType === 'PARTIAL_DAY' ? `Partial-Day (${req.startTime}–${req.endTime})` : 'Full-Day'} on ${req.workDate}. Optional note for audit record.`
            : 'Optional HR decision note.';

        openActionModal(title, [
            { name: 'decisionNote', label: `Decision Note (optional) — ${detail}`, type: 'textarea', required: false, allowEmpty: true }
        ], async (values) => {
            const payload = values.decisionNote && values.decisionNote.trim()
                ? { decisionNote: values.decisionNote.trim() }
                : {};
            await apiRequest(`/wfh-requests/${encodeURIComponent(id)}/${decision}`, {
                method: 'POST',
                body: payload
            });
            await loadWfhRequests();
            if (typeof setNotice === 'function') {
                setNotice(`Work-from-home request ${isApprove ? 'approved' : 'rejected'}.`, true);
            }
        });
    }

    document.addEventListener('DOMContentLoaded', () => {
        document.getElementById('tabWfhRequests')?.addEventListener('click', activateWfhTab);
        document.getElementById('newWfhRequestBtn')?.addEventListener('click', openWfhForm);
        document.getElementById('cancelWfhFormBtn')?.addEventListener('click', hideWfhForm);
        document.getElementById('wfhRequestType')?.addEventListener('change', syncWfhTimeFields);
        document.getElementById('wfhRequestForm')?.addEventListener('submit', handleSubmitWfh);

        if (typeof window.showSection === 'function') {
            const prevShow = window.showSection;
            window.showSection = async function (sectionName) {
                const res = await prevShow.apply(this, arguments);
                if (sectionName === 'leave') {
                    loadWfhRequests().catch(() => {});
                }
                return res;
            };
        }
    });
})();
