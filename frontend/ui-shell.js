/* ==========================================================================
   Kanishk Services HRM — Application Shell & Shared UI Interactions (Phase 1)
   Enhances navigation popovers, global command search (Ctrl+K), live workspace
   notifications, breadcrumbs, toast stack, confirmation dialog, slide-over
   drawer, and theme sync without altering backend API or Clerk auth logic.
   ========================================================================== */
(function () {
    'use strict';

    const SECTION_META = {
        dashboard:    { index: '01', group: 'Workspace',           label: 'Overview',             keywords: 'home summary kpi dashboard overview' },
        employees:    { index: '02', group: 'People & Operations', label: 'Employee Directory',   keywords: 'staff directory people team departments hr', hrOnly: true },
        timetracking: { index: '03', group: 'Workspace',           label: 'Time Tracking',        keywords: 'clock in out attendance remote onsite hours' },
        timesheet:    { index: '04', group: 'Workspace',           label: 'Timesheets',           keywords: 'weekly monthly hours csv report export' },
        leave:        { index: '05', group: 'People & Operations', label: 'Leave Management',     keywords: 'pto vacation sick time off approvals' },
        payroll:      { index: '06', group: 'People & Operations', label: 'Payroll',              keywords: 'salary pay period overtime compensation' },
        calendar:     { index: '07', group: 'Organization',        label: 'Office Calendar',      keywords: 'holidays hours schedule events', inMore: true },
        training:     { index: '08', group: 'Organization',        label: 'Training & Learning',  keywords: 'courses modules progress development', inMore: true },
        meetings:     { index: '09', group: 'Organization',        label: 'Meetings & Events',    keywords: 'calendar call join link schedule', inMore: true },
        recruitment:  { index: '10', group: 'People & Operations', label: 'Recruitment',          keywords: 'hiring jobs candidates applications pipeline', hrOnly: true, inMore: true },
        performance:  { index: '11', group: 'People & Operations', label: 'Performance',          keywords: 'goals reviews progress tasks milestones performance', inMore: true },
        hierarchy:    { index: '12', group: 'Organization',        label: 'Org Hierarchy',        keywords: 'org chart structure departments reporting hierarchy graph', hrOnly: true, inMore: true },
        reports:      { index: '13', group: 'Analytics',           label: 'Reports & Analytics',  keywords: 'reports analytics chart builder export csv metrics studio', inMore: true },
        settings:     { index: '14', group: 'Account',             label: 'Settings',             keywords: 'theme dark mode appearance profile account' }
    };

    const THEME_KEY = 'kanishk_hrm_theme';

    function isHrVisible() {
        return document.body.classList.contains('show-hr-only');
    }

    function escapeText(value) {
        return String(value == null ? '' : value)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    /* ----------------------------------------------------------------------
       1. Dropdown & Popover Manager (More Nav, Notifications, Profile Menu)
       ---------------------------------------------------------------------- */
    const popoverPairs = [
        { triggerId: 'moreNavTrigger',   menuId: 'moreNavMenu' },
        { triggerId: 'notificationsBtn', menuId: 'notificationsPopover' },
        { triggerId: 'profileMenuBtn',   menuId: 'profileMenuPopover' }
    ];

    function closeAllPopovers(exceptMenuId) {
        popoverPairs.forEach(({ triggerId, menuId }) => {
            if (menuId === exceptMenuId) return;
            const trigger = document.getElementById(triggerId);
            const menu = document.getElementById(menuId);
            if (menu && !menu.classList.contains('hidden')) {
                menu.classList.add('hidden');
            }
            if (trigger) trigger.setAttribute('aria-expanded', 'false');
        });
    }

    function togglePopover(triggerId, menuId) {
        const trigger = document.getElementById(triggerId);
        const menu = document.getElementById(menuId);
        if (!trigger || !menu) return;
        const willOpen = menu.classList.contains('hidden');
        closeAllPopovers(willOpen ? menuId : null);
        menu.classList.toggle('hidden', !willOpen);
        trigger.setAttribute('aria-expanded', String(willOpen));
        if (willOpen && menuId === 'notificationsPopover') {
            refreshNotificationsPopover();
        }
        if (willOpen && menuId === 'profileMenuPopover') {
            syncProfileMenuIdentity();
            syncThemeControls();
        }
    }

    /* ----------------------------------------------------------------------
       2. Theme Synchronization (Settings Switch, Profile Menu, Login Screen)
       ---------------------------------------------------------------------- */
    function isDarkThemeActive() {
        return document.documentElement.getAttribute('data-color-scheme') === 'dark';
    }

    function syncThemeControls() {
        const isDark = isDarkThemeActive();
        const profileThemeLabel = document.getElementById('profileMenuThemeLabel');
        if (profileThemeLabel) {
            profileThemeLabel.textContent = isDark ? 'Switch to Light Mode' : 'Switch to Dark Mode';
        }
        const darkModeToggle = document.getElementById('darkModeToggle');
        const darkModeStateText = document.getElementById('darkModeStateText');
        if (darkModeToggle) darkModeToggle.setAttribute('aria-checked', String(isDark));
        if (darkModeStateText) darkModeStateText.textContent = isDark ? 'On' : 'Off';
    }

    function toggleThemePreference() {
        const nextIsDark = !isDarkThemeActive();
        if (nextIsDark) {
            document.documentElement.setAttribute('data-color-scheme', 'dark');
        } else {
            document.documentElement.removeAttribute('data-color-scheme');
        }
        try {
            localStorage.setItem(THEME_KEY, nextIsDark ? 'dark' : 'light');
        } catch (_) {}
        syncThemeControls();
    }

    /* ----------------------------------------------------------------------
       3. Breadcrumbs, Active More-Pill Sync & Profile Identity Sync
       ---------------------------------------------------------------------- */
    function updateShellNavigationState(sectionName) {
        const meta = SECTION_META[sectionName] || SECTION_META.dashboard;
        const groupEl = document.getElementById('breadcrumbGroup');
        const currentEl = document.getElementById('breadcrumbCurrent');
        const indexEl = document.getElementById('sectionEditorialIndex');

        if (groupEl) groupEl.textContent = meta.group;
        if (currentEl) currentEl.textContent = meta.label;
        if (indexEl) indexEl.textContent = `${meta.index} / ${meta.label}`;

        const moreTrigger = document.getElementById('moreNavTrigger');
        if (moreTrigger) {
            moreTrigger.classList.toggle('is-active', Boolean(meta.inMore));
        }

        const settingsBtn = document.getElementById('headerSettingsBtn');
        if (settingsBtn) {
            settingsBtn.classList.toggle('is-active', sectionName === 'settings');
        }
    }

    function syncProfileMenuIdentity() {
        const userInfo = document.getElementById('userInfo');
        const sidebarEmail = document.getElementById('sidebarUserEmail');
        const nameEl = document.getElementById('profileMenuName');
        const emailEl = document.getElementById('profileMenuEmail');
        const roleEl = document.getElementById('profileMenuRole');

        if (userInfo && nameEl) {
            const raw = (userInfo.textContent || '').trim();
            const match = raw.match(/^(.*)\s+\(([^)]+)\)$/);
            if (match) {
                nameEl.textContent = match[1].trim();
                if (roleEl) roleEl.textContent = match[2].trim();
            } else if (raw) {
                nameEl.textContent = raw;
            }
        }
        if (sidebarEmail && emailEl) {
            emailEl.textContent = (sidebarEmail.textContent || '').trim() || '—';
        }
    }

    /* ----------------------------------------------------------------------
       4. Live Workspace Notifications Popover (Zero Mock Data)
       ---------------------------------------------------------------------- */
    function collectLiveNotifications() {
        const items = [];

        // 1. Live approval queue counts rendered by app.js for HR/Admin
        const approvalRows = document.querySelectorAll('#hrApprovalSummary .approval-hub-row');
        approvalRows.forEach(row => {
            const title = row.querySelector('.approval-row-title')?.textContent?.trim();
            const desc = row.querySelector('.approval-row-desc')?.textContent?.trim();
            const countText = row.querySelector('.approval-row-count')?.textContent?.trim() || '0';
            const count = parseInt(countText, 10) || 0;
            if (count > 0 && title) {
                const lower = title.toLowerCase();
                const target = lower.includes('leave') ? 'leave'
                    : lower.includes('timesheet') ? 'timesheet'
                    : lower.includes('payroll') ? 'payroll'
                    : 'dashboard';
                items.push({
                    title: `${count} ${title}`,
                    meta: desc || 'Awaiting review',
                    section: target,
                    tone: 'warning'
                });
            }
        });

        // 2. Upcoming meetings badge synced from /dashboard API
        const meetingsBadge = document.getElementById('meetingsCountBadge');
        const meetingsCount = parseInt(meetingsBadge?.textContent || '0', 10) || 0;
        if (meetingsCount > 0) {
            items.push({
                title: `${meetingsCount} upcoming meeting${meetingsCount === 1 ? '' : 's'}`,
                meta: 'View schedule and join links',
                section: 'meetings',
                tone: 'info'
            });
        }

        // 3. Employee active clock-in status
        const clockStatus = document.getElementById('clockStatus')?.textContent?.trim();
        if (clockStatus && clockStatus.toLowerCase().includes('clocked in')) {
            items.push({
                title: 'Attendance session active',
                meta: 'Currently clocked in for today',
                section: 'timetracking',
                tone: 'success'
            });
        }

        return items;
    }

    function refreshNotificationsPopover() {
        const listEl = document.getElementById('notificationsList');
        const countPill = document.getElementById('notificationsCountPill');
        const dotEl = document.getElementById('notificationsDot');
        const items = collectLiveNotifications();

        if (countPill) countPill.textContent = String(items.length);
        if (dotEl) dotEl.classList.toggle('hidden', items.length === 0);

        if (!listEl) return;
        if (!items.length) {
            listEl.innerHTML = `
                <div class="popover-empty">
                    <p class="popover-empty-title">All caught up</p>
                    <p class="popover-empty-desc">Live approvals, active sessions, and scheduled meetings appear here.</p>
                </div>
            `;
            return;
        }

        listEl.innerHTML = items.map(item => `
            <button type="button" class="notify-item" data-jump-section="${escapeText(item.section)}">
                <span class="status-dot status-dot--${escapeText(item.tone)}" aria-hidden="true"></span>
                <span class="notify-item-content">
                    <span class="notify-item-title">${escapeText(item.title)}</span>
                    <span class="notify-item-meta">${escapeText(item.meta)}</span>
                </span>
                <svg class="notify-item-chevron" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="9 18 15 12 9 6"></polyline></svg>
            </button>
        `).join('');

        listEl.querySelectorAll('[data-jump-section]').forEach(btn => {
            btn.addEventListener('click', () => {
                const sec = btn.getAttribute('data-jump-section');
                closeAllPopovers(null);
                if (sec && typeof window.showSection === 'function') {
                    window.showSection(sec);
                }
            });
        });
    }

    /* ----------------------------------------------------------------------
       5. Global Command Search Dialog (Ctrl+K / Cmd+K)
       ---------------------------------------------------------------------- */
    let searchActiveIndex = 0;
    let currentSearchItems = [];

    function buildSearchCatalog() {
        const hr = isHrVisible();
        const items = [];

        Object.entries(SECTION_META).forEach(([key, meta]) => {
            if (meta.hrOnly && !hr) return;
            items.push({
                id: 'sec:' + key,
                title: meta.label,
                subtitle: meta.group,
                badge: meta.index,
                keywords: `${meta.label} ${meta.group} ${meta.keywords}`.toLowerCase(),
                run: () => {
                    if (typeof window.showSection === 'function') window.showSection(key);
                }
            });
        });

        items.push(
            {
                id: 'act:profile',
                title: 'Edit My Profile',
                subtitle: 'Account action',
                badge: 'Action',
                keywords: 'edit profile phone address emergency contact account',
                run: () => {
                    const btn = document.getElementById('headerProfileBtn');
                    if (btn) btn.click();
                }
            },
            {
                id: 'act:theme',
                title: isDarkThemeActive() ? 'Switch to Light Mode' : 'Switch to Dark Mode',
                subtitle: 'Appearance preference',
                badge: 'Theme',
                keywords: 'theme dark light appearance color mode',
                run: () => toggleThemePreference()
            }
        );

        return items;
    }

    function renderSearchResults(query) {
        const resultsEl = document.getElementById('globalSearchResults');
        if (!resultsEl) return;
        const q = (query || '').trim().toLowerCase();
        const catalog = buildSearchCatalog();
        currentSearchItems = q
            ? catalog.filter(item => item.keywords.includes(q) || item.title.toLowerCase().includes(q))
            : catalog;
        searchActiveIndex = 0;

        if (!currentSearchItems.length) {
            resultsEl.innerHTML = `
                <div class="command-empty">
                    No matching modules or actions for &ldquo;${escapeText(query)}&rdquo;.
                </div>
            `;
            return;
        }

        resultsEl.innerHTML = currentSearchItems.map((item, idx) => `
            <button type="button" class="command-item ${idx === 0 ? 'is-selected' : ''}" role="option" aria-selected="${idx === 0 ? 'true' : 'false'}" data-cmd-idx="${idx}">
                <span class="command-item-main">
                    <span class="command-item-title">${escapeText(item.title)}</span>
                    <span class="command-item-sub">${escapeText(item.subtitle)}</span>
                </span>
                <span class="command-item-badge">${escapeText(item.badge)}</span>
            </button>
        `).join('');

        resultsEl.querySelectorAll('.command-item').forEach(btn => {
            btn.addEventListener('click', () => {
                const idx = Number(btn.getAttribute('data-cmd-idx'));
                executeSearchItem(idx);
            });
            btn.addEventListener('mouseenter', () => {
                setSelectedSearchIndex(Number(btn.getAttribute('data-cmd-idx')));
            });
        });
    }

    function setSelectedSearchIndex(nextIndex) {
        if (!currentSearchItems.length) return;
        searchActiveIndex = (nextIndex + currentSearchItems.length) % currentSearchItems.length;
        const buttons = document.querySelectorAll('#globalSearchResults .command-item');
        buttons.forEach((btn, idx) => {
            const active = idx === searchActiveIndex;
            btn.classList.toggle('is-selected', active);
            btn.setAttribute('aria-selected', String(active));
            if (active) btn.scrollIntoView({ block: 'nearest' });
        });
    }

    function executeSearchItem(idx) {
        const item = currentSearchItems[idx];
        closeGlobalSearch();
        if (item && typeof item.run === 'function') item.run();
    }

    function openGlobalSearch() {
        const appContainer = document.getElementById('appContainer');
        if (!appContainer || appContainer.classList.contains('hidden')) return;
        closeAllPopovers(null);
        const modal = document.getElementById('globalSearchModal');
        const input = document.getElementById('globalSearchInput');
        if (!modal || !input) return;
        modal.classList.remove('hidden');
        input.value = '';
        renderSearchResults('');
        setTimeout(() => input.focus(), 10);
    }

    function closeGlobalSearch() {
        const modal = document.getElementById('globalSearchModal');
        if (modal) modal.classList.add('hidden');
    }

    /* ----------------------------------------------------------------------
       6. Toast Notification System (Synced with #appNotice)
       ---------------------------------------------------------------------- */
    window.showToast = function (message, variant = 'info', durationMs = 4200) {
        const container = document.getElementById('toastContainer');
        if (!container || !message) return;

        const toast = document.createElement('div');
        toast.className = `toast toast--${variant}`;
        toast.setAttribute('role', 'status');
        toast.innerHTML = `
            <span class="status-dot status-dot--${escapeText(variant)}" aria-hidden="true"></span>
            <span class="toast-message">${escapeText(message)}</span>
            <button type="button" class="toast-dismiss" aria-label="Dismiss notification">
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><line x1="18" y1="6" x2="6" y2="18"></line><line x1="6" y1="6" x2="18" y2="18"></line></svg>
            </button>
        `;

        const removeToast = () => {
            toast.classList.add('is-leaving');
            setTimeout(() => toast.remove(), 180);
        };

        toast.querySelector('.toast-dismiss').addEventListener('click', removeToast);
        container.appendChild(toast);

        if (durationMs > 0) {
            setTimeout(removeToast, durationMs);
        }
    };

    /* ----------------------------------------------------------------------
       7. Accessible Confirmation Dialog Primitive
       ---------------------------------------------------------------------- */
    window.showConfirmDialog = function ({
        title = 'Confirm Action',
        message = 'Are you sure you want to continue?',
        confirmLabel = 'Confirm',
        cancelLabel = 'Cancel',
        danger = false
    } = {}) {
        return new Promise((resolve) => {
            const modal = document.getElementById('confirmModal');
            const titleEl = document.getElementById('confirmModalTitle');
            const descEl = document.getElementById('confirmModalDesc');
            const acceptBtn = document.getElementById('confirmModalAccept');
            const cancelBtn = document.getElementById('confirmModalCancel');
            if (!modal || !acceptBtn || !cancelBtn) return resolve(false);

            if (titleEl) titleEl.textContent = title;
            if (descEl) descEl.textContent = message;
            acceptBtn.textContent = confirmLabel;
            cancelBtn.textContent = cancelLabel;
            acceptBtn.classList.toggle('btn--danger', Boolean(danger));
            acceptBtn.classList.toggle('btn--primary', !danger);

            let settled = false;
            const cleanup = (result) => {
                if (settled) return;
                settled = true;
                modal.classList.add('hidden');
                acceptBtn.removeEventListener('click', onAccept);
                cancelBtn.removeEventListener('click', onCancel);
                modal.removeEventListener('click', onBackdrop);
                resolve(result);
            };
            const onAccept = () => cleanup(true);
            const onCancel = () => cleanup(false);
            const onBackdrop = (e) => { if (e.target === modal) cleanup(false); };

            acceptBtn.addEventListener('click', onAccept);
            cancelBtn.addEventListener('click', onCancel);
            modal.addEventListener('click', onBackdrop);
            modal.classList.remove('hidden');
            acceptBtn.focus();
        });
    };

    /* ----------------------------------------------------------------------
       8. Reusable Slide-Over Detail Drawer Primitive
       ---------------------------------------------------------------------- */
    window.openUiDrawer = function ({ kicker = 'Details', title = 'Details', bodyHtml = '', footerHtml = '' } = {}) {
        const drawer = document.getElementById('uiDrawer');
        const backdrop = document.getElementById('uiDrawerBackdrop');
        if (!drawer || !backdrop) return;
        const kickerEl = document.getElementById('uiDrawerKicker');
        const titleEl = document.getElementById('uiDrawerTitle');
        const bodyEl = document.getElementById('uiDrawerBody');
        const footerEl = document.getElementById('uiDrawerFooter');
        if (kickerEl) kickerEl.textContent = kicker;
        if (titleEl) titleEl.textContent = title;
        if (bodyEl) bodyEl.innerHTML = bodyHtml;
        if (footerEl) {
            footerEl.innerHTML = footerHtml;
            footerEl.classList.toggle('hidden', !footerHtml);
        }
        backdrop.classList.remove('hidden');
        drawer.classList.remove('hidden');
        requestAnimationFrame(() => drawer.classList.add('is-open'));
        document.getElementById('uiDrawerClose')?.focus();
    };

    window.closeUiDrawer = function () {
        const drawer = document.getElementById('uiDrawer');
        const backdrop = document.getElementById('uiDrawerBackdrop');
        if (!drawer || !backdrop) return;
        drawer.classList.remove('is-open');
        setTimeout(() => {
            drawer.classList.add('hidden');
            backdrop.classList.add('hidden');
        }, 200);
    };

    /* ----------------------------------------------------------------------
       9. Bootstrap Event Listeners & Non-Invasive Hooks into app.js
       ---------------------------------------------------------------------- */
    document.addEventListener('DOMContentLoaded', () => {
        // Wrap window.showSection cleanly without altering its API or behavior
        if (typeof window.showSection === 'function') {
            const originalShowSection = window.showSection;
            window.showSection = async function (sectionName) {
                closeAllPopovers(null);
                updateShellNavigationState(sectionName);
                const result = await originalShowSection.apply(this, arguments);
                setTimeout(refreshNotificationsPopover, 120);
                return result;
            };
        }

        // Bind header popovers
        popoverPairs.forEach(({ triggerId, menuId }) => {
            const trigger = document.getElementById(triggerId);
            if (trigger) {
                trigger.addEventListener('click', (e) => {
                    e.stopPropagation();
                    togglePopover(triggerId, menuId);
                });
            }
        });

        // Close popovers when clicking menu items or outside
        document.addEventListener('click', (e) => {
            const inPopover = e.target.closest('.popover-anchor, .topnav-more-wrap');
            if (!inPopover) closeAllPopovers(null);
        });

        document.querySelectorAll('#profileMenuPopover .dropdown-item').forEach(item => {
            if (item.id !== 'profileMenuThemeBtn') {
                item.addEventListener('click', () => closeAllPopovers(null));
            }
        });

        // Theme toggles on Login screen & Profile dropdown
        document.getElementById('loginThemeToggle')?.addEventListener('click', toggleThemePreference);
        document.getElementById('profileMenuThemeBtn')?.addEventListener('click', () => {
            toggleThemePreference();
        });
        document.getElementById('darkModeToggle')?.addEventListener('click', () => {
            setTimeout(syncThemeControls, 10);
        });
        syncThemeControls();

        // Password visibility toggle on Login screen
        const pwdToggle = document.getElementById('togglePasswordBtn');
        const pwdInput = document.getElementById('password');
        if (pwdToggle && pwdInput) {
            pwdToggle.addEventListener('click', () => {
                const showing = pwdInput.type === 'text';
                pwdInput.type = showing ? 'password' : 'text';
                pwdToggle.setAttribute('aria-pressed', String(!showing));
                pwdToggle.setAttribute('aria-label', showing ? 'Show password' : 'Hide password');
                pwdToggle.setAttribute('title', showing ? 'Show password' : 'Hide password');
                pwdToggle.innerHTML = showing
                    ? '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"></path><circle cx="12" cy="12" r="3"></circle></svg>'
                    : '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19m-6.72-1.07a3 3 0 1 1-4.24-4.24"></path><line x1="1" y1="1" x2="23" y2="23"></line></svg>';
            });
        }

        // Global search triggers & keyboard navigation
        document.getElementById('globalSearchBtn')?.addEventListener('click', openGlobalSearch);
        const searchInput = document.getElementById('globalSearchInput');
        if (searchInput) {
            searchInput.addEventListener('input', () => renderSearchResults(searchInput.value));
            searchInput.addEventListener('keydown', (e) => {
                if (e.key === 'ArrowDown') {
                    e.preventDefault();
                    setSelectedSearchIndex(searchActiveIndex + 1);
                } else if (e.key === 'ArrowUp') {
                    e.preventDefault();
                    setSelectedSearchIndex(searchActiveIndex - 1);
                } else if (e.key === 'Enter') {
                    e.preventDefault();
                    executeSearchItem(searchActiveIndex);
                }
            });
        }

        // Global shortcuts (Ctrl+K / Cmd+K and Escape)
        document.addEventListener('keydown', (e) => {
            if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
                e.preventDefault();
                openGlobalSearch();
                return;
            }
            if (e.key === 'Escape') {
                closeAllPopovers(null);
                closeGlobalSearch();
                window.closeUiDrawer();
            }
        });

        // Reusable Drawer close handlers
        document.getElementById('uiDrawerClose')?.addEventListener('click', window.closeUiDrawer);
        document.getElementById('uiDrawerBackdrop')?.addEventListener('click', window.closeUiDrawer);

        // Observe #appNotice to mirror notifications as non-blocking toasts
        const appNotice = document.getElementById('appNotice');
        if (appNotice) {
            let lastToastMsg = '';
            const observer = new MutationObserver(() => {
                const msg = (appNotice.textContent || '').trim();
                if (msg && msg !== lastToastMsg) {
                    lastToastMsg = msg;
                    const isSuccess = appNotice.classList.contains('app-notice--success');
                    window.showToast(msg, isSuccess ? 'success' : 'error');
                } else if (!msg) {
                    lastToastMsg = '';
                }
            });
            observer.observe(appNotice, { childList: true, characterData: true, subtree: true, attributes: true });
        }

        // Observe identity & dashboard updates so Profile dropdown and Notifications stay live
        const userInfo = document.getElementById('userInfo');
        if (userInfo) {
            new MutationObserver(syncProfileMenuIdentity).observe(userInfo, { childList: true, characterData: true, subtree: true });
        }
        const approvalSummary = document.getElementById('hrApprovalSummary');
        if (approvalSummary) {
            new MutationObserver(refreshNotificationsPopover).observe(approvalSummary, { childList: true, subtree: true });
        }
        const meetingsBadge = document.getElementById('meetingsCountBadge');
        if (meetingsBadge) {
            new MutationObserver(refreshNotificationsPopover).observe(meetingsBadge, { childList: true, characterData: true, subtree: true });
        }
    });
})();
