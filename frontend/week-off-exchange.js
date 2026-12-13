/* ==========================================================================
   Kanishk Services HRM — Week-Off Exchange Request Workflow UI
   Completely distinct from ordinary Leave Requests (/api/leave-requests).
   Uses /api/week-off-exchanges with accessible light-theme controls, clear
   employee-proposed date labels, and explicit Approval vs. Completion status.
   ========================================================================== */
(function () {
    'use strict';

    let activeLeaveTab = 'ordinary'; // 'ordinary' | 'weekoff'
    let cachedExchanges = [];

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

    function switchLeaveTab(tab) {
        activeLeaveTab = tab === 'weekoff' ? 'weekoff' : 'ordinary';
        const ordBtn = document.getElementById('tabOrdinaryLeave');
        const woBtn = document.getElementById('tabWeekOffExchange');
        const wfhBtn = document.getElementById('tabWfhRequests');
        const ordPanel = document.getElementById('ordinaryLeavePanel');
        const woPanel = document.getElementById('weekOffExchangePanel');
        const wfhPanel = document.getElementById('wfhRequestPanel');

        const isWo = activeLeaveTab === 'weekoff';
        ordBtn?.classList.toggle('is-active', !isWo);
        ordBtn?.setAttribute('aria-selected', String(!isWo));
        woBtn?.classList.toggle('is-active', isWo);
        woBtn?.setAttribute('aria-selected', String(isWo));
        wfhBtn?.classList.remove('is-active');
        wfhBtn?.setAttribute('aria-selected', 'false');
        ordPanel?.classList.toggle('hidden', isWo);
        woPanel?.classList.toggle('hidden', !isWo);
        wfhPanel?.classList.add('hidden');

        if (isWo) {
            loadWeekOffExchanges();
        }
    }

    function setFormError(msg) {
        const el = document.getElementById('woFormError');
        if (el) el.textContent = msg || '';
    }

    function hideWeekOffForm() {
        document.getElementById('weekOffExchangeFormCard')?.classList.add('hidden');
        document.getElementById('weekOffExchangeForm')?.reset();
        setFormError('');
    }

    function openWeekOffForm() {
        switchLeaveTab('weekoff');
        const card = document.getElementById('weekOffExchangeFormCard');
        if (card) {
            card.classList.remove('hidden');
            setFormError('');
            document.getElementById('woWorkDate')?.focus();
        }
    }

    async function loadWeekOffExchanges() {
        const listEl = document.getElementById('weekOffExchangeList');
        const stripEl = document.getElementById('weekOffSummaryStrip');
        const badgeEl = document.getElementById('weekOffPendingBadge');
        if (!listEl) return;

        if (typeof renderSkeletonRows === 'function') {
            delete listEl.dataset.loaded;
            renderSkeletonRows(listEl, 2, 'Loading week-off exchange requests');
        }

        try {
            const endpoint = isHr() ? '/week-off-exchanges/all' : '/week-off-exchanges';
            const data = await apiRequest(endpoint);
            const submitBtn = document.getElementById('submitWeekOffBtn');
            if (submitBtn) submitBtn.disabled = false;
            cachedExchanges = Array.isArray(data) ? data : [];
            if (typeof markContainerLoaded === 'function') markContainerLoaded(listEl);

            const pending = cachedExchanges.filter(r => r.status === 'PENDING').length;
            const approved = cachedExchanges.filter(r => r.status === 'APPROVED').length;
            const rejected = cachedExchanges.filter(r => r.status === 'REJECTED').length;
            const cancelled = cachedExchanges.filter(r => r.status === 'CANCELLED').length;

            if (badgeEl) {
                badgeEl.textContent = String(pending);
                badgeEl.classList.toggle('hidden', pending === 0);
            }

            if (stripEl) {
                stripEl.classList.remove('hidden');
                stripEl.innerHTML = `
                    <div class="dir-summary-stat"><span class="label">Total Exchanges</span><strong>${cachedExchanges.length}</strong></div>
                    <div class="dir-summary-stat"><span class="label">Pending Review</span><strong>${pending}</strong></div>
                    <div class="dir-summary-stat"><span class="label">Approved (Unverified Work)</span><strong>${approved}</strong></div>
                    <div class="dir-summary-stat"><span class="label">Rejected / Cancelled</span><strong>${rejected + cancelled}</strong></div>
                `;
            }

            if (!cachedExchanges.length) {
                listEl.innerHTML = `
                    <div class="card"><div class="card__body">
                        <div class="empty-state">
                            <p class="empty-state-title">No week-off exchange requests yet</p>
                            <p class="empty-state-desc">Use &ldquo;Request week-off exchange&rdquo; above to propose working a weekly off day in exchange for a working-day leave.</p>
                        </div>
                    </div></div>
                `;
                return;
            }

            const hrMode = isHr();
            const myEmployeeId = (typeof currentUser !== 'undefined' && currentUser)
                ? (currentUser.employeeId || currentUser.id)
                : null;

            const rowsHtml = cachedExchanges.map(req => {
                const isMine = myEmployeeId && String(req.employeeId) === String(myEmployeeId);
                const completionTag = req.status === 'APPROVED'
                    ? `<span class="wo-completion-note">Approval recorded &middot; Work completion not yet verified</span>`
                    : '';
                const reviewMeta = req.reviewerName || req.decidedAt || req.decisionNote
                    ? `
                        <div class="cell-stack">
                            ${req.reviewerName ? `<span class="cell-primary">${esc(req.reviewerName)}</span>` : ''}
                            ${req.decidedAt ? `<span class="cell-secondary">${esc(fmtStamp(req.decidedAt))}</span>` : ''}
                            ${req.decisionNote ? `<span class="wo-decision-note">&ldquo;${esc(req.decisionNote)}&rdquo;</span>` : ''}
                        </div>
                    `
                    : (req.cancelledAt ? `<span class="cell-secondary">Cancelled ${esc(fmtStamp(req.cancelledAt))}</span>` : '<span class="cell-secondary">Awaiting HR review</span>');

                let actionsHtml = '<span class="cell-secondary">Closed</span>';
                if (req.status === 'PENDING') {
                    const btns = [];
                    if (hrMode) {
                        btns.push(`<button type="button" class="btn btn--primary btn--sm" data-wo-review="${esc(req.id)}" data-wo-decision="approve">Approve</button>`);
                        btns.push(`<button type="button" class="btn btn--secondary btn--sm" data-wo-review="${esc(req.id)}" data-wo-decision="reject">Reject</button>`);
                    }
                    if (isMine) {
                        btns.push(`<button type="button" class="btn btn--outline btn--sm" data-wo-cancel="${esc(req.id)}">Cancel</button>`);
                    }
                    actionsHtml = btns.length ? `<div class="cell-actions">${btns.join('')}</div>` : '<span class="cell-secondary">Pending</span>';
                }

                return `
                    <tr>
                        ${hrMode ? `
                            <td data-label="Employee">
                                <div class="cell-stack">
                                    <span class="cell-primary">${esc(req.employee || '—')}</span>
                                    <span class="cell-secondary">${esc(req.department || '')}${req.employeeCode ? ' · ' + esc(req.employeeCode) : ''}</span>
                                </div>
                            </td>
                        ` : ''}
                        <td data-label="Proposed Dates (Employee-proposed)">
                            <div class="cell-stack">
                                <span class="cell-primary">Work: ${esc(req.proposedWorkDate)}</span>
                                <span class="cell-primary">Leave: ${esc(req.requestedLeaveDate)}</span>
                                <span class="wo-proposed-tag">Employee-proposed &middot; Submitted ${esc(fmtStamp(req.submittedAt))}</span>
                            </div>
                        </td>
                        <td data-label="Reason"><span class="cell-secondary">${esc(req.reason || '—')}</span></td>
                        <td data-label="Status">
                            <div class="cell-stack">
                                ${statusPill(req.status)}
                                ${completionTag}
                            </div>
                        </td>
                        <td data-label="Review">${reviewMeta}</td>
                        <td data-label="Actions">${actionsHtml}</td>
                    </tr>
                `;
            }).join('');

            listEl.innerHTML = `
                <div class="card dir-table-card"><div class="card__body" style="padding:0;">
                    <div class="table-wrap">
                        <table class="data-table">
                            <thead>
                                <tr>
                                    ${hrMode ? '<th>Employee</th>' : ''}
                                    <th>Proposed Dates</th>
                                    <th>Reason</th>
                                    <th>Status</th>
                                    <th>Review &amp; Note</th>
                                    <th>Actions</th>
                                </tr>
                            </thead>
                            <tbody>${rowsHtml}</tbody>
                        </table>
                    </div>
                </div></div>
            `;

            listEl.querySelectorAll('[data-wo-cancel]').forEach(btn => {
                btn.addEventListener('click', () => handleCancelExchange(btn.getAttribute('data-wo-cancel')));
            });
            listEl.querySelectorAll('[data-wo-review]').forEach(btn => {
                btn.addEventListener('click', () => handleReviewExchange(
                    btn.getAttribute('data-wo-review'),
                    btn.getAttribute('data-wo-decision')
                ));
            });
        } catch (err) {
            listEl.removeAttribute('aria-busy');
            if (stripEl) stripEl.classList.add('hidden');
            if (badgeEl) badgeEl.classList.add('hidden');
            const msg = String(err?.message || '');
            const isUnavailable = /\b404\b|route not found|not found/i.test(msg);
            const submitBtn = document.getElementById('submitWeekOffBtn');
            if (submitBtn && isUnavailable) submitBtn.disabled = true;
            listEl.innerHTML = `
                <div class="error-state" role="alert">
                    <p class="error-state__title">${isUnavailable ? 'Week-Off Exchange API Not Enabled on Connected Server' : 'Unable to load week-off exchange requests'}</p>
                    <p class="error-state__desc">${isUnavailable
                        ? 'The connected API server does not yet serve /week-off-exchanges. Deploy the updated Supabase Edge Function (after applying the database migration) or connect to the Spring Boot backend to use this workflow.'
                        : esc(msg || 'Check backend availability and try again.')}</p>
                    <button type="button" id="retryWeekOffLoadBtn" class="btn btn--outline btn--sm">Retry</button>
                </div>
            `;
            listEl.querySelector('#retryWeekOffLoadBtn')?.addEventListener('click', loadWeekOffExchanges);
        }
    }

    async function handleSubmitExchange(e) {
        e.preventDefault();
        setFormError('');
        const workDate = document.getElementById('woWorkDate')?.value || '';
        const leaveDate = document.getElementById('woLeaveDate')?.value || '';
        const reason = (document.getElementById('woReason')?.value || '').trim();

        if (!workDate || !leaveDate) {
            setFormError('Please select both the proposed week-off work date and the requested leave date.');
            return;
        }
        if (workDate === leaveDate) {
            setFormError('Proposed week-off work date and requested leave date must be different dates.');
            return;
        }
        if (!reason) {
            setFormError('Please provide a reason for this week-off exchange request.');
            return;
        }

        const submitBtn = document.getElementById('submitWeekOffBtn');
        if (submitBtn) {
            submitBtn.disabled = true;
            submitBtn.textContent = 'Submitting...';
        }
        try {
            await apiRequest('/week-off-exchanges', {
                method: 'POST',
                body: { proposedWorkDate: workDate, requestedLeaveDate: leaveDate, reason }
            });
            hideWeekOffForm();
            await loadWeekOffExchanges();
            if (typeof setNotice === 'function') setNotice('Week-off exchange request submitted for HR review.', true);
        } catch (err) {
            setFormError(err.message || 'Unable to submit week-off exchange request.');
        } finally {
            if (submitBtn) {
                submitBtn.disabled = false;
                submitBtn.textContent = 'Submit Exchange Request';
            }
        }
    }

    async function handleCancelExchange(id) {
        if (!id) return;
        const ok = typeof window.showConfirmDialog === 'function'
            ? await window.showConfirmDialog({
                title: 'Cancel Week-Off Exchange Request',
                message: 'Cancel this pending week-off exchange request? Cancelled requests cannot be reopened.',
                confirmLabel: 'Cancel Request',
                danger: true
            })
            : true;
        if (!ok) return;

        try {
            await apiRequest(`/week-off-exchanges/${encodeURIComponent(id)}/cancel`, { method: 'POST' });
            await loadWeekOffExchanges();
            if (typeof setNotice === 'function') setNotice('Week-off exchange request cancelled.', true);
        } catch (err) {
            if (typeof setNotice === 'function') setNotice(err.message || 'Unable to cancel request.');
        }
    }

    function handleReviewExchange(id, decision) {
        if (!id || !decision || typeof openActionModal !== 'function') return;
        const isApprove = decision === 'approve';
        const req = cachedExchanges.find(r => r.id === id);
        const title = isApprove ? 'Approve Week-Off Exchange' : 'Reject Week-Off Exchange';
        const hint = req
            ? `Employee-proposed work: ${req.proposedWorkDate}, leave: ${req.requestedLeaveDate}. Optional note for audit record.`
            : 'Optional HR decision note.';

        openActionModal(title, [
            { name: 'decisionNote', label: `Decision Note (optional) — ${hint}`, type: 'textarea', required: false, allowEmpty: true }
        ], async (values) => {
            const payload = values.decisionNote && values.decisionNote.trim()
                ? { decisionNote: values.decisionNote.trim() }
                : {};
            await apiRequest(`/week-off-exchanges/${encodeURIComponent(id)}/${decision}`, {
                method: 'POST',
                body: payload
            });
            await loadWeekOffExchanges();
            if (typeof setNotice === 'function') {
                setNotice(`Week-off exchange request ${isApprove ? 'approved' : 'rejected'}.`, true);
            }
        });
    }

    document.addEventListener('DOMContentLoaded', () => {
        document.getElementById('tabOrdinaryLeave')?.addEventListener('click', () => switchLeaveTab('ordinary'));
        document.getElementById('tabWeekOffExchange')?.addEventListener('click', () => switchLeaveTab('weekoff'));
        document.getElementById('newWeekOffExchangeBtn')?.addEventListener('click', openWeekOffForm);
        document.getElementById('cancelWeekOffFormBtn')?.addEventListener('click', hideWeekOffForm);
        document.getElementById('weekOffExchangeForm')?.addEventListener('submit', handleSubmitExchange);

        // Ensure clicking "New Leave Request" switches back to Ordinary Leave tab cleanly
        document.getElementById('newLeaveRequestBtn')?.addEventListener('click', () => {
            switchLeaveTab('ordinary');
        });

        // Refresh pending badge whenever Leave section opens
        if (typeof window.showSection === 'function') {
            const prevShow = window.showSection;
            window.showSection = async function (sectionName) {
                const res = await prevShow.apply(this, arguments);
                if (sectionName === 'leave') {
                    loadWeekOffExchanges().catch(() => {});
                }
                return res;
            };
        }
    });
})();
