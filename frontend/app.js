// Kanishk HRM Frontend - Connected to Spring Boot REST API
const IS_GITHUB_PAGES = window.location.hostname.endsWith('.github.io');
const IS_LOCAL_SEPARATE_PORT =
    window.location.protocol === 'file:' ||
    ((window.location.hostname === 'localhost' || window.location.hostname === '127.0.0.1') &&
        window.location.port && window.location.port !== '8080');
const API_BASE = (window.HRM_API_BASE || '').trim().replace(/\/+$/, '') ||
    (IS_LOCAL_SEPARATE_PORT ? 'http://127.0.0.1:8080/api' : (IS_GITHUB_PAGES ? '' : '/api'));

// Application State (100% Clerk authentication - no local sessions)
let clerkInstance = null;
let clerkReadyPromise = null;
let currentUser = null;
let isAdminUser = false;
let isHRUser = false;
let currentSection = 'dashboard';
let currentDashboard = null;
let currentGoalId = null;
let currentTrainingEnrollment = null;
let currentTrainingModule = null;
let lastTimesheetReport = null;
let actionModalHandler = null;
let lastFocusedBeforeModal = null;

function getFocusableElements(container) {
    if (!container) return [];
    return Array.from(container.querySelectorAll(
        'a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'
    )).filter(el => !el.classList.contains('hidden') && el.offsetParent !== null);
}

function openModalElement(modal) {
    if (!modal) return;
    if (document.activeElement && !modal.contains(document.activeElement)) {
        lastFocusedBeforeModal = document.activeElement;
    }
    modal.classList.remove('hidden');
    const focusables = getFocusableElements(modal);
    const preferred = focusables.find(el => !el.classList.contains('modal-close')) || focusables[0];
    if (preferred && typeof preferred.focus === 'function') {
        preferred.focus();
    }
}

// API Helper (always authenticates via Clerk RS256 session JWT)
async function apiRequest(path, { method = 'GET', body } = {}) {
    if (!API_BASE) {
        throw new Error('Backend API URL is not configured.');
    }
    const headers = {};
    let token = clerkInstance?.session ? await clerkInstance.session.getToken() : null;
    if (!token && clerkInstance?.session) {
        token = await clerkInstance.session.getToken({ skipCache: true }).catch(() => null);
    }
    if (token) headers['Authorization'] = 'Bearer ' + token;
    if (body !== undefined) headers['Content-Type'] = 'application/json';

    let response;
    try {
        response = await fetch(API_BASE.replace(/\/$/, '') + path, {
            method,
            headers,
            body: body === undefined ? undefined : JSON.stringify(body)
        });
    } catch (_) {
        throw new Error('Unable to reach the HRM API server. Please verify the backend service is active and try again.');
    }

    if (!response.ok) {
        const detail = await response.json().catch(() => ({}));
        const message = detail.message || detail.error || response.statusText || 'Request failed';
        if (response.status === 401 && currentUser) {
            signOutLocal('Your Clerk session expired. Please sign in again.');
        }
        const err = new Error(message);
        err.status = response.status;
        throw err;
    }

    if (response.status === 204) return null;
    const contentType = response.headers.get('content-type') || '';
    return contentType.includes('application/json') ? response.json() : response.text();
}

function escapeHtml(value) {
    if (value == null) return '';
    return String(value)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#39;');
}

function setNotice(message = '', isSuccess = false) {
    const el = document.getElementById('appNotice');
    if (!el) return;
    el.textContent = message;
    el.classList.toggle('app-notice--success', Boolean(message) && Boolean(isSuccess));
}

function setLoginError(message = '') {
    const el = document.getElementById('loginError');
    if (el) el.textContent = message;
}

function formatDate(isoDate) {
    if (!isoDate) return '—';
    const d = new Date(isoDate.length === 10 ? isoDate + 'T12:00:00' : isoDate);
    return Number.isNaN(d.getTime()) ? isoDate : d.toLocaleDateString('en-US', {
        weekday: 'long', year: 'numeric', month: 'long', day: 'numeric'
    });
}

function formatShortDate(iso) {
    if (!iso) return '—';
    const d = new Date(iso.length === 10 ? iso + 'T12:00:00' : iso);
    return Number.isNaN(d.getTime()) ? iso : d.toLocaleDateString('en-US', {
        year: 'numeric', month: 'short', day: 'numeric'
    });
}

function formatTime(iso) {
    if (!iso) return '—';
    const d = new Date(iso);
    return Number.isNaN(d.getTime()) ? iso : d.toLocaleTimeString('en-US', {
        hour: '2-digit', minute: '2-digit', hour12: true
    });
}

function formatDateTime(iso) {
    if (!iso) return '—';
    const d = new Date(iso);
    return Number.isNaN(d.getTime()) ? iso : d.toLocaleString('en-US', {
        month: 'short', day: 'numeric', year: 'numeric', hour: '2-digit', minute: '2-digit'
    });
}

function formatMoney(minorUnits, currencyCode) {
    try {
        const fmt = new Intl.NumberFormat(undefined, { style: 'currency', currency: currencyCode || 'INR' });
        const digits = fmt.resolvedOptions().maximumFractionDigits;
        return fmt.format((minorUnits || 0) / Math.pow(10, digits));
    } catch (_) {
        return `${currencyCode || ''} ${(minorUnits || 0) / 100}`;
    }
}

function statusClass(status) {
    const s = String(status || '').toUpperCase();
    if (['APPROVED', 'PUBLISHED', 'ACTIVE', 'HIRED', 'COMPLETED', 'ONLINE', 'OPEN', 'CLOCKED_IN'].includes(s)) return 'status--success';
    if (['REJECTED', 'CANCELLED', 'CLOSED', 'TERMINATED', 'INACTIVE', 'OFFLINE'].includes(s)) return 'status--error';
    if (['IN_PROGRESS', 'INTERVIEW', 'OFFERED', 'REMOTE', 'EVENT'].includes(s)) return 'status--info';
    return 'status--warning';
}

function renderStatusPill(status, labelOverride) {
    const cls = statusClass(status);
    const symbol = cls === 'status--success' ? '&#10003;' : (cls === 'status--error' ? '&#10005;' : (cls === 'status--info' ? '&#9679;' : '&#9675;'));
    const raw = labelOverride || String(status || '').replace(/_/g, ' ').toLowerCase();
    return `<span class="status ${cls}" title="Status: ${escapeHtml(raw)}"><span class="status-symbol" aria-hidden="true">${symbol}</span>${escapeHtml(raw)}</span>`;
}

function renderSkeletonRows(container, count = 3, label = 'Loading content') {
    if (!container || container.dataset.loaded === 'true') return;
    container.setAttribute('aria-busy', 'true');
    const items = Array.from({ length: count }, () => `
        <div class="skeleton-card" aria-hidden="true">
            <div class="skeleton-line skeleton-line--title"></div>
            <div class="skeleton-line skeleton-line--full"></div>
            <div class="skeleton-line skeleton-line--mid"></div>
        </div>
    `).join('');
    container.innerHTML = `<span class="sr-only">${escapeHtml(label)}</span>${items}`;
}

function renderSkeletonKpis(container, count = 4) {
    if (!container || container.dataset.loaded === 'true') return;
    container.setAttribute('aria-busy', 'true');
    const items = Array.from({ length: count }, () => `
        <div class="skeleton-card" aria-hidden="true">
            <div class="skeleton-line skeleton-line--short"></div>
            <div class="skeleton-line skeleton-line--value"></div>
            <div class="skeleton-line skeleton-line--full"></div>
        </div>
    `).join('');
    container.innerHTML = `<span class="sr-only">Loading metrics</span>${items}`;
}

function markContainerLoaded(container) {
    if (!container) return;
    container.dataset.loaded = 'true';
    container.removeAttribute('aria-busy');
}

function getPeriodRange(anchorDate) {
    const viewEl = document.getElementById('timesheetView');
    const periodEl = document.getElementById('timesheetPeriod');
    const monthly = viewEl && viewEl.value === 'monthly';
    const previous = periodEl && periodEl.value === 'previous';

    const base = anchorDate ? new Date(anchorDate + 'T00:00:00Z') : new Date();
    const start = new Date(Date.UTC(base.getUTCFullYear(), base.getUTCMonth(), base.getUTCDate()));

    if (monthly) {
        start.setUTCDate(1);
        if (previous) start.setUTCMonth(start.getUTCMonth() - 1);
    } else {
        const offsetToMonday = (start.getUTCDay() + 6) % 7;
        start.setUTCDate(start.getUTCDate() - offsetToMonday - (previous ? 7 : 0));
    }

    const end = new Date(start.getTime());
    if (monthly) {
        end.setUTCMonth(end.getUTCMonth() + 1, 0);
    } else {
        end.setUTCDate(end.getUTCDate() + 6);
    }

    return {
        from: start.toISOString().slice(0, 10),
        to: end.toISOString().slice(0, 10)
    };
}

function downloadCsv(filename, csvContent) {
    const blob = new Blob([csvContent], { type: 'text/csv;charset=utf-8' });
    const url = window.URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => window.URL.revokeObjectURL(url), 1000);
}

// Generic Action Modal
function openActionModal(title, fields, onSubmit) {
    const modal = document.getElementById('actionModal');
    const titleEl = document.getElementById('actionModalTitle');
    const form = document.getElementById('actionModalForm');
    const errEl = document.getElementById('actionModalError');
    if (!modal || !form) return;

    titleEl.textContent = title;
    errEl.textContent = '';
    form.innerHTML = '';

    for (const field of fields) {
        const group = document.createElement('div');
        group.className = 'form-group';

        const label = document.createElement('label');
        label.className = 'form-label';
        label.textContent = field.label;
        label.htmlFor = 'action_field_' + field.name;
        if (field.type === 'checkbox') {
            const row = document.createElement('div');
            row.className = 'form-checkbox-row';
            const checkbox = document.createElement('input');
            checkbox.type = 'checkbox';
            checkbox.id = 'action_field_' + field.name;
            checkbox.name = field.name;
            checkbox.checked = Boolean(field.value);
            if (field.required) checkbox.required = true;
            row.appendChild(checkbox);
            row.appendChild(label);
            group.appendChild(row);
            form.appendChild(group);
            continue;
        }

        group.appendChild(label);

        let input;
        if (field.type === 'select') {
            input = document.createElement('select');
            input.className = 'form-control';
            if (field.multiple) input.multiple = true;
            for (const opt of field.options || []) {
                const option = document.createElement('option');
                option.value = opt.value;
                option.textContent = opt.label;
                if (field.value !== undefined && String(field.value) === String(opt.value)) option.selected = true;
                input.appendChild(option);
            }
        } else if (field.type === 'textarea') {
            input = document.createElement('textarea');
            input.className = 'form-control';
            input.rows = 3;
            if (field.value != null) input.value = field.value;
        } else {
            input = document.createElement('input');
            input.type = field.type || 'text';
            input.className = 'form-control';
            if (field.value != null) input.value = field.value;
            if (field.placeholder) input.placeholder = field.placeholder;
            if (field.min !== undefined) input.min = field.min;
            if (field.max !== undefined) input.max = field.max;
        }

        input.id = 'action_field_' + field.name;
        input.name = field.name;
        if (field.required) input.required = true;
        group.appendChild(input);
        form.appendChild(group);
    }

    actionModalHandler = async (e) => {
        e.preventDefault();
        errEl.textContent = '';
        const values = {};
        for (const field of fields) {
            const el = form.elements[field.name];
            if (!el) continue;
            if (field.type === 'checkbox') {
                values[field.name] = el.checked;
            } else if (field.type === 'select' && field.multiple) {
                values[field.name] = Array.from(el.selectedOptions).map(o => o.value);
            } else if (field.type === 'number') {
                if (el.value !== '') values[field.name] = Number(el.value);
            } else {
                if (el.value !== '' || field.allowEmpty) values[field.name] = el.value;
            }
        }
        try {
            await onSubmit(values);
            closeModal();
        } catch (err) {
            errEl.textContent = err.message || 'Action failed.';
        }
    };

    openModalElement(modal);
}

function toggleMobileSidebar(forceOpen) {
    const sidebar = document.getElementById('sidebar');
    const backdrop = document.getElementById('sidebarBackdrop');
    const btn = document.getElementById('mobileMenuBtn');
    const closeBtn = document.getElementById('sidebarCloseBtn');
    if (!sidebar || !backdrop) return;
    const wasOpen = sidebar.classList.contains('is-open');
    const shouldOpen = forceOpen !== undefined ? Boolean(forceOpen) : !wasOpen;
    sidebar.classList.toggle('is-open', shouldOpen);
    backdrop.classList.toggle('hidden', !shouldOpen);
    document.body.classList.toggle('sidebar-open', shouldOpen);
    if (btn) btn.setAttribute('aria-expanded', String(shouldOpen));
    if (shouldOpen && !wasOpen && closeBtn && typeof closeBtn.focus === 'function') {
        closeBtn.focus();
    } else if (!shouldOpen && wasOpen && btn && sidebar.contains(document.activeElement) && typeof btn.focus === 'function') {
        btn.focus();
    }
}

const THEME_STORAGE_KEY = 'kanishk_hrm_theme';

function applyTheme(theme, persist = false) {
    const isDark = theme === 'dark';
    if (isDark) {
        document.documentElement.setAttribute('data-color-scheme', 'dark');
    } else {
        document.documentElement.removeAttribute('data-color-scheme');
    }
    if (persist) {
        try {
            localStorage.setItem(THEME_STORAGE_KEY, isDark ? 'dark' : 'light');
        } catch (_) {}
    }
    const toggleBtn = document.getElementById('darkModeToggle');
    const stateText = document.getElementById('darkModeStateText');
    if (toggleBtn) toggleBtn.setAttribute('aria-checked', String(isDark));
    if (stateText) stateText.textContent = isDark ? 'On' : 'Off';
}

function initTheme() {
    let saved = 'light';
    try {
        if (localStorage.getItem(THEME_STORAGE_KEY) === 'dark') saved = 'dark';
    } catch (_) {}
    applyTheme(saved, false);
}

function loadSettings() {
    initTheme();
    const nameEl = document.getElementById('settingsUserName');
    const emailEl = document.getElementById('settingsUserEmail');
    const roleEl = document.getElementById('settingsUserRole');
    const deptEl = document.getElementById('settingsUserDept');
    if (nameEl) nameEl.textContent = currentUser?.fullName || '—';
    if (emailEl) emailEl.textContent = currentUser?.email || '—';
    if (roleEl) roleEl.textContent = isAdminUser ? 'Admin' : (isHRUser ? 'HR' : 'Employee');
    if (deptEl) deptEl.textContent = currentUser?.department || '—';
}

// Global Navigation Function
window.showSection = async function (sectionName) {
    if (!isHRUser && ['employees', 'recruitment'].includes(sectionName)) return;
    currentSection = sectionName;
    toggleMobileSidebar(false);
    setNotice('');

    document.querySelectorAll('.content-section').forEach(section => {
        section.classList.remove('active');
    });
    const targetSection = document.getElementById(sectionName + 'Section');
    if (targetSection) targetSection.classList.add('active');

    document.querySelectorAll('.nav-link').forEach(link => {
        const isCurrent = link.dataset.section === sectionName;
        link.classList.toggle('active', isCurrent);
        if (isCurrent) link.setAttribute('aria-current', 'page');
        else link.removeAttribute('aria-current');
    });

    try {
        switch (sectionName) {
            case 'dashboard': await loadDashboard(); break;
            case 'employees': await loadEmployees(); break;
            case 'timesheet': await loadTimesheetSection(); break;
            case 'timetracking': await loadTimeTracking(); break;
            case 'leave': await loadLeaveRequests(); break;
            case 'payroll': await loadPayroll(); break;
            case 'calendar': await loadCalendar(); break;
            case 'training': await loadTraining(); break;
            case 'meetings': await loadMeetings(); break;
            case 'recruitment': await loadRecruitment(); break;
            case 'settings': loadSettings(); break;
        }
    } catch (err) {
        if (targetSection) {
            targetSection.querySelectorAll('[aria-busy="true"]').forEach(el => {
                el.removeAttribute('aria-busy');
                if (el.dataset.loaded !== 'true') {
                    el.innerHTML = `<div class="empty-state">${escapeHtml(err.message || 'Unable to load data right now.')}</div>`;
                }
            });
        }
        setNotice(err.message);
    }
};

// Initialize when DOM is loaded
document.addEventListener('DOMContentLoaded', () => {
    initTheme();
    setupEventListeners();
    clerkReadyPromise = initClerk();
    updateCurrentTime();
    setInterval(updateCurrentTime, 1000);
});

function deriveClerkHost(publishableKey) {
    try {
        const encoded = String(publishableKey || '').replace(/^pk_(test|live)_/, '');
        return atob(encoded).replace(/\$$/, '');
    } catch (_) {
        return '';
    }
}

async function initClerk() {
    const pk = (window.CLERK_PUBLISHABLE_KEY || '').trim();
    if (!pk) {
        setLoginError('Clerk publishable key is not configured.');
        return null;
    }
    const host = deriveClerkHost(pk);
    if (!host) {
        setLoginError('Invalid Clerk publishable key.');
        return null;
    }

    await new Promise((resolve, reject) => {
        if (window.Clerk) return resolve();
        const script = document.createElement('script');
        script.src = `https://${host}/npm/@clerk/clerk-js@6/dist/clerk.browser.js`;
        script.async = true;
        script.crossOrigin = 'anonymous';
        script.setAttribute('data-clerk-publishable-key', pk);
        script.onload = resolve;
        script.onerror = () => reject(new Error('Failed to load Clerk authentication SDK.'));
        document.head.appendChild(script);
    });

    await window.Clerk.load();
    clerkInstance = window.Clerk;

    if (clerkInstance.session) {
        try {
            await hydrateSignedInUser();
        } catch (err) {
            setLoginError(err.message || 'Unable to load your profile. Please sign in again.');
            await clerkInstance.signOut().catch(() => {});
        }
    }
    return clerkInstance;
}

async function hydrateSignedInUser() {
    currentUser = await apiRequest('/me');
    const role = String(currentUser.role || 'EMPLOYEE').toUpperCase();
    isAdminUser = role === 'ADMIN' || role === 'HR_ADMIN';
    isHRUser = isAdminUser || role === 'HR';
    showMainApp();
}

function setupEventListeners() {
    const loginForm = document.getElementById('loginForm');
    if (loginForm) {
        loginForm.addEventListener('submit', async (e) => {
            e.preventDefault();
            const email = document.getElementById('email').value.trim();
            const password = document.getElementById('password').value;
            await performLogin(email, password);
        });
    }

    const logoutBtn = document.getElementById('logoutBtn');
    if (logoutBtn) logoutBtn.addEventListener('click', handleLogout);
    const headerLogoutBtn = document.getElementById('headerLogoutBtn');
    if (headerLogoutBtn) headerLogoutBtn.addEventListener('click', handleLogout);

    const editProfileBtn = document.getElementById('editProfileBtn');
    if (editProfileBtn) editProfileBtn.addEventListener('click', openProfileModal);
    const headerProfileBtn = document.getElementById('headerProfileBtn');
    if (headerProfileBtn) headerProfileBtn.addEventListener('click', openProfileModal);

    const saveProfileBtn = document.getElementById('saveProfileBtn');
    if (saveProfileBtn) saveProfileBtn.addEventListener('click', saveProfile);

    document.querySelectorAll('.nav-link').forEach(link => {
        link.addEventListener('click', (e) => {
            e.preventDefault();
            if (link.dataset.section) window.showSection(link.dataset.section);
        });
    });

    // Clock & location controls
    const clockInOutBtn = document.getElementById('clockInOutBtn');
    const clockInBtn = document.getElementById('clockInBtn');
    const clockOutBtn = document.getElementById('clockOutBtn');
    if (clockInOutBtn) clockInOutBtn.addEventListener('click', toggleClockInOut);
    if (clockInBtn) clockInBtn.addEventListener('click', clockIn);
    if (clockOutBtn) clockOutBtn.addEventListener('click', clockOut);

    const remoteBtn = document.getElementById('remoteBtn');
    const onsiteBtn = document.getElementById('onsiteBtn');
    if (remoteBtn) remoteBtn.addEventListener('click', () => setWorkLocation('REMOTE'));
    if (onsiteBtn) onsiteBtn.addEventListener('click', () => setWorkLocation('ONSITE'));

    // Leave controls
    const newRequestBtn = document.getElementById('newLeaveRequestBtn');
    const cancelLeaveBtn = document.getElementById('cancelLeaveForm');
    const leaveForm = document.getElementById('leaveForm');
    if (newRequestBtn) newRequestBtn.addEventListener('click', () => {
        document.getElementById('leaveRequestForm').classList.remove('hidden');
    });
    if (cancelLeaveBtn) cancelLeaveBtn.addEventListener('click', hideLeaveRequestForm);
    if (leaveForm) leaveForm.addEventListener('submit', submitLeaveRequest);

    // Timesheet controls
    const timesheetView = document.getElementById('timesheetView');
    const timesheetPeriod = document.getElementById('timesheetPeriod');
    const exportBtn = document.getElementById('exportTimesheetBtn');
    if (timesheetView) timesheetView.addEventListener('change', () => {
        const unit = timesheetView.value === 'monthly' ? 'Month' : 'Week';
        if (timesheetPeriod) {
            timesheetPeriod.options[0].textContent = 'Current ' + unit;
            timesheetPeriod.options[1].textContent = 'Previous ' + unit;
        }
        loadTimesheetSection().catch(err => setNotice(err.message));
    });
    if (timesheetPeriod) timesheetPeriod.addEventListener('change', () => {
        loadTimesheetSection().catch(err => setNotice(err.message));
    });
    if (exportBtn) exportBtn.addEventListener('click', exportCurrentTimesheetReport);

    // Payroll period filter & calculation
    const payPeriodSelect = document.getElementById('payPeriodSelect');
    if (payPeriodSelect) payPeriodSelect.addEventListener('change', () => {
        loadPayroll().catch(err => setNotice(err.message));
    });
    const calcPayrollBtn = document.getElementById('calculatePayrollBtn');
    if (calcPayrollBtn) calcPayrollBtn.addEventListener('click', openCalculatePayrollModal);

    // Goals
    const addGoalBtn = document.getElementById('addGoalBtn');
    if (addGoalBtn) addGoalBtn.addEventListener('click', openAddGoalModal);
    const goalProgress = document.getElementById('goalProgress');
    const progressValue = document.getElementById('progressValue');
    const goalStatus = document.getElementById('goalStatus');
    const updateGoalBtn = document.getElementById('updateGoalBtn');
    if (goalProgress && progressValue) {
        goalProgress.addEventListener('input', () => {
            const val = Number(goalProgress.value);
            progressValue.textContent = val;
            if (goalStatus) {
                goalStatus.value = val === 100 ? 'completed' : val > 0 ? 'in-progress' : 'pending';
            }
        });
    }
    if (goalStatus && goalProgress && progressValue) {
        goalStatus.addEventListener('change', () => {
            if (goalStatus.value === 'completed') {
                goalProgress.value = 100;
                progressValue.textContent = '100';
            } else if (goalStatus.value === 'pending') {
                goalProgress.value = 0;
                progressValue.textContent = '0';
            }
        });
    }
    if (updateGoalBtn) updateGoalBtn.addEventListener('click', saveGoalUpdate);

    // Training modal & add module
    const completeTrainingBtn = document.getElementById('completeTrainingBtn');
    if (completeTrainingBtn) completeTrainingBtn.addEventListener('click', completeActiveTraining);
    const addTrainingBtn = document.getElementById('addTrainingBtn');
    if (addTrainingBtn) addTrainingBtn.addEventListener('click', openAddTrainingModal);

    // Employees & departments
    const addEmployeeBtn = document.getElementById('addEmployeeBtn');
    if (addEmployeeBtn) addEmployeeBtn.addEventListener('click', openAddEmployeeModal);
    const addDepartmentBtn = document.getElementById('addDepartmentBtn');
    if (addDepartmentBtn) addDepartmentBtn.addEventListener('click', openAddDepartmentModal);

    // Calendar & meetings
    const setOfficeHoursBtn = document.getElementById('setOfficeHoursBtn');
    if (setOfficeHoursBtn) setOfficeHoursBtn.addEventListener('click', openOfficeHoursModal);
    const addCalendarEventBtn = document.getElementById('addCalendarEventBtn');
    if (addCalendarEventBtn) addCalendarEventBtn.addEventListener('click', openCalendarEventModal);
    const scheduleMeetingBtn = document.getElementById('scheduleMeetingBtn');
    if (scheduleMeetingBtn) scheduleMeetingBtn.addEventListener('click', openScheduleMeetingModal);

    // Recruitment
    const postJobBtn = document.getElementById('postJobBtn');
    if (postJobBtn) postJobBtn.addEventListener('click', openPostJobModal);
    const addApplicationBtn = document.getElementById('addApplicationBtn');
    if (addApplicationBtn) addApplicationBtn.addEventListener('click', openAddApplicationModal);

    // Settings & Theme Toggle
    const darkModeToggle = document.getElementById('darkModeToggle');
    if (darkModeToggle) {
        darkModeToggle.addEventListener('click', () => {
            const isDark = document.documentElement.getAttribute('data-color-scheme') === 'dark';
            applyTheme(isDark ? 'light' : 'dark', true);
        });
    }
    const settingsEditProfileBtn = document.getElementById('settingsEditProfileBtn');
    if (settingsEditProfileBtn) settingsEditProfileBtn.addEventListener('click', openProfileModal);

    // Generic action modal form submit
    const actionModalForm = document.getElementById('actionModalForm');
    if (actionModalForm) {
        actionModalForm.addEventListener('submit', (e) => {
            if (actionModalHandler) actionModalHandler(e);
        });
    }

    const mobileMenuBtn = document.getElementById('mobileMenuBtn');
    if (mobileMenuBtn) mobileMenuBtn.addEventListener('click', () => toggleMobileSidebar());
    const sidebarCloseBtn = document.getElementById('sidebarCloseBtn');
    if (sidebarCloseBtn) sidebarCloseBtn.addEventListener('click', () => toggleMobileSidebar(false));
    const sidebarBackdrop = document.getElementById('sidebarBackdrop');
    if (sidebarBackdrop) sidebarBackdrop.addEventListener('click', () => toggleMobileSidebar(false));

    // Modal close buttons, backdrop click & Escape key
    document.querySelectorAll('.modal-close').forEach(btn => {
        btn.addEventListener('click', closeModal);
    });
    document.querySelectorAll('.modal').forEach(modal => {
        modal.addEventListener('click', (e) => {
            if (e.target === modal) closeModal();
        });
    });
    document.addEventListener('keydown', (e) => {
        if (e.key === 'Escape') {
            closeModal();
            toggleMobileSidebar(false);
            return;
        }
        if (e.key === 'Tab') {
            const activeModal = Array.from(document.querySelectorAll('.modal')).find(m => !m.classList.contains('hidden'));
            if (!activeModal) return;
            const focusables = getFocusableElements(activeModal);
            if (!focusables.length) return;
            const first = focusables[0];
            const last = focusables[focusables.length - 1];
            if (e.shiftKey && (document.activeElement === first || !activeModal.contains(document.activeElement))) {
                e.preventDefault();
                last.focus();
            } else if (!e.shiftKey && (document.activeElement === last || !activeModal.contains(document.activeElement))) {
                e.preventDefault();
                first.focus();
            }
        }
    });
}

// Authentication (100% Clerk email + password flow; no local auth or public sign-up)
async function performLogin(email, password) {
    setLoginError('');
    const submitBtn = document.getElementById('loginSubmitBtn');
    if (submitBtn) {
        submitBtn.disabled = true;
        submitBtn.textContent = 'Signing In...';
    }
    try {
        const clerk = clerkInstance || await clerkReadyPromise;
        if (!clerk) throw new Error('Clerk authentication is not ready. Please refresh the page.');

        if (clerk.session) {
            await clerk.signOut();
        }

        let attempt = await clerk.client.signIn.create({ identifier: email, password });
        if (attempt.status === 'needs_first_factor') {
            attempt = await attempt.attemptFirstFactor({ strategy: 'password', password });
        }
        if (attempt.status !== 'complete' || !attempt.createdSessionId) {
            throw new Error('Unable to complete sign-in. Contact HR if your account requires verification.');
        }

        await clerk.setActive({ session: attempt.createdSessionId });
        await hydrateSignedInUser();

        const passwordInput = document.getElementById('password');
        if (passwordInput) passwordInput.value = '';
    } catch (err) {
        const clerkMsg = err?.errors?.[0]?.longMessage || err?.errors?.[0]?.message;
        setLoginError(clerkMsg || err.message || 'Invalid company email or password.');
        if (clerkInstance?.session && !currentUser) {
            await clerkInstance.signOut().catch(() => {});
        }
    } finally {
        if (submitBtn) {
            submitBtn.disabled = false;
            submitBtn.textContent = 'Sign In';
        }
    }
}

async function handleLogout() {
    try {
        if (clerkInstance) {
            await clerkInstance.signOut();
        }
    } catch (_) {
        // Ignore network errors on sign-out
    }
    signOutLocal('');
}

function signOutLocal(message) {
    currentUser = null;
    isAdminUser = false;
    isHRUser = false;
    currentDashboard = null;
    closeModal();
    toggleMobileSidebar(false);
    setNotice('');
    setLoginError(message || '');

    document.body.classList.remove('show-hr-only', 'show-admin-only');
    ['hrKpiGrid', 'hrFunnelCard', 'hrVolumeCard', 'employeeGoals', 'upcomingMeetings', 'employeesList', 'timesheetRecords',
     'leaveRequestsList', 'payrollData', 'officeHours', 'trainingModules', 'meetingsList', 'recruitmentContent']
        .forEach(id => {
            const el = document.getElementById(id);
            if (el) { delete el.dataset.loaded; el.removeAttribute('aria-busy'); }
        });
    const loginScreen = document.getElementById('loginScreen');
    const appContainer = document.getElementById('appContainer');
    if (loginScreen) loginScreen.classList.remove('hidden');
    if (appContainer) appContainer.classList.add('hidden');

    const emailInput = document.getElementById('email');
    const passwordInput = document.getElementById('password');
    if (emailInput) emailInput.value = '';
    if (passwordInput) passwordInput.value = '';
}

function showMainApp() {
    const loginScreen = document.getElementById('loginScreen');
    const appContainer = document.getElementById('appContainer');
    if (loginScreen) loginScreen.classList.add('hidden');
    if (appContainer) appContainer.classList.remove('hidden');

    updateHeaderUserInfo();

    document.body.classList.toggle('show-hr-only', isHRUser);
    document.body.classList.toggle('show-admin-only', isAdminUser);
    document.querySelectorAll('.hr-only').forEach(el => {
        el.classList.toggle('hidden', !isHRUser);
    });
    document.querySelectorAll('.admin-only').forEach(el => {
        el.classList.toggle('hidden', !isAdminUser);
    });

    const dashTitle = document.querySelector('#dashboardSection .dashboard-header h2');
    if (dashTitle) {
        dashTitle.textContent = isAdminUser ? 'Admin Dashboard' : (isHRUser ? 'HR Dashboard' : 'Employee Dashboard');
    }

    const hrDashboard = document.getElementById('hrDashboard');
    const employeeDashboard = document.getElementById('employeeDashboard');
    if (hrDashboard) hrDashboard.classList.toggle('hidden', !isHRUser);
    if (employeeDashboard) employeeDashboard.classList.toggle('hidden', isHRUser);

    window.showSection('dashboard');
}

function updateHeaderUserInfo() {
    const userInfo = document.getElementById('userInfo');
    if (userInfo && currentUser) {
        const roleLabel = isAdminUser ? 'Admin' : (isHRUser ? 'HR' : 'Employee');
        userInfo.textContent = `${currentUser.fullName} (${roleLabel})`;
    }
    const emailEl = document.getElementById('sidebarUserEmail');
    if (emailEl && currentUser) {
        emailEl.textContent = currentUser.email || '';
    }
    const avatarEl = document.getElementById('sidebarUserAvatar');
    const headerAvatarEl = document.getElementById('headerUserAvatar');
    if (currentUser) {
        const initials = (currentUser.fullName || 'KH').trim().split(/\s+/).map(p => p[0]).join('').slice(0, 2).toUpperCase() || 'KH';
        if (avatarEl) avatarEl.textContent = initials;
        if (headerAvatarEl) headerAvatarEl.textContent = initials;
    }
}

// Profile Management
function openProfileModal() {
    if (!currentUser) return;
    document.getElementById('profileName').value = currentUser.fullName || '';
    const emailEl = document.getElementById('profileEmail');
    emailEl.value = currentUser.email || '';
    emailEl.readOnly = !isAdminUser;
    emailEl.title = isAdminUser ? '' : 'Company login email is managed by Admin';
    document.getElementById('profilePhone').value = currentUser.phone || '';
    document.getElementById('profileAddress').value = currentUser.address || '';
    document.getElementById('profileEmergency').value = currentUser.emergencyContact || '';
    openModalElement(document.getElementById('profileModal'));
}

async function saveProfile() {
    if (!currentUser) return;
    try {
        const body = {
            fullName: document.getElementById('profileName').value.trim(),
            phone: document.getElementById('profilePhone').value.trim(),
            address: document.getElementById('profileAddress').value.trim(),
            emergencyContact: document.getElementById('profileEmergency').value.trim()
        };
        if (isAdminUser) {
            body.email = document.getElementById('profileEmail').value.trim();
        }
        currentUser = await apiRequest('/me/profile', { method: 'PATCH', body });
        updateHeaderUserInfo();
        closeModal();
        setNotice('Profile updated successfully.', true);
    } catch (err) {
        setNotice(err.message);
    }
}

// Dashboard
async function loadDashboard() {
    if (isHRUser) renderSkeletonKpis(document.getElementById('hrKpiGrid'), 4);
    else renderSkeletonRows(document.getElementById('employeeGoals'), 2, 'Loading goals');
    renderSkeletonRows(document.getElementById('upcomingMeetings'), 2, 'Loading upcoming meetings');

    const d = await apiRequest('/dashboard');
    currentDashboard = d;

    const dateEl = document.querySelector('.current-date');
    if (dateEl) dateEl.textContent = 'Today is ' + formatDate(d.date);

    // Employee "Today" Status, Worked Hours & Clock Action
    const statusEl = document.querySelector('#employeeStatus .status');
    if (statusEl) {
        statusEl.textContent = d.myStatus.online ? 'Online' : 'Offline';
        statusEl.className = 'status ' + (d.myStatus.online ? 'status--success' : 'status--error');
    }
    const workLocationEl = document.getElementById('workLocation');
    if (workLocationEl) workLocationEl.textContent = d.myStatus.location === 'REMOTE' ? 'Remote' : 'On-site';

    const clockedIn = d.myStatus.clockStatus === 'CLOCKED_IN';
    const clockStatusEl = document.getElementById('clockStatus');
    if (clockStatusEl) clockStatusEl.textContent = clockedIn ? 'Clocked In' : 'Not Clocked In';

    const hoursToday = (Number(d.todaySeconds) || 0) / 3600;
    const hoursEl = document.getElementById('empTodayHours');
    if (hoursEl) hoursEl.textContent = hoursToday.toFixed(2) + 'h';
    const sessionsEl = document.getElementById('empTodaySessions');
    if (sessionsEl) sessionsEl.textContent = String((d.sessions || []).length);
    const pctDay = Math.min(100, Math.round((hoursToday / 8) * 100));
    const progressEl = document.getElementById('empTodayProgress');
    if (progressEl) {
        progressEl.style.width = pctDay + '%';
        progressEl.classList.toggle('today-progress-fill--complete', pctDay >= 100);
    }
    const targetLabelEl = document.getElementById('empTodayTargetLabel');
    if (targetLabelEl) {
        targetLabelEl.textContent = `${pctDay}% of 8h standard day`;
    }

    const clockInOutBtn = document.getElementById('clockInOutBtn');
    if (clockInOutBtn) {
        clockInOutBtn.textContent = clockedIn ? 'Clock Out' : 'Clock In';
        clockInOutBtn.classList.toggle('btn--primary', !clockedIn);
        clockInOutBtn.classList.toggle('btn--secondary', clockedIn);
    }

    // Employee Metric Cards (strictly from available API data; non-blocking auxiliary reads)
    if (!isHRUser) {
        const [leaveRes, trainRes] = await Promise.allSettled([
            apiRequest('/leave-requests'),
            apiRequest('/training-enrollments')
        ]);
        const myLeave = leaveRes.status === 'fulfilled' && Array.isArray(leaveRes.value) ? leaveRes.value : null;
        const myEnrollments = trainRes.status === 'fulfilled' && Array.isArray(trainRes.value) ? trainRes.value : null;
        renderEmployeeMetrics(d, myLeave, myEnrollments);
    }

    // HR / Admin Executive Dashboard (rendered strictly from /dashboard payload)
    if (isHRUser) {
        renderHrDashboard(d);
    }

    renderGoals(d.goals || []);
    renderUpcomingMeetings(d.upcomingMeetings || []);
}

function renderEmployeeMetrics(d, leaveList, enrollments) {
    const goals = d.goals || [];
    const goalsEl = document.getElementById('empMetricGoals');
    if (goalsEl) {
        const total = goals.length;
        const avg = total ? Math.round(goals.reduce((sum, g) => sum + (Number(g.progressPercent) || 0), 0) / total) : 0;
        const done = goals.filter(g => (Number(g.progressPercent) || 0) >= 100).length;
        goalsEl.innerHTML = `
            <div class="card__body">
                <div class="kpi-head">
                    <span class="kpi-label">Goals Progress</span>
                    <span class="kpi-trend ${done === total && total > 0 ? 'kpi-trend--good' : 'kpi-trend--neutral'}">${total ? `${done}/${total} done` : 'No goals'}</span>
                </div>
                <div class="kpi-value-row">
                    <span class="kpi-value">${total ? avg + '%' : '0%'}</span>
                    <span class="kpi-unit">${total === 1 ? '1 active goal' : `${total} active goals`}</span>
                </div>
                <div class="mini-track"><div class="mini-fill mini-fill--success" style="width:${avg}%"></div></div>
                <p class="kpi-footnote">${total ? 'Average completion across your assigned objectives.' : 'Add your first objective in My Goals below.'}</p>
            </div>
        `;
    }

    const leaveEl = document.getElementById('empMetricLeave');
    if (leaveEl) {
        if (leaveList === null) {
            leaveEl.innerHTML = `
                <div class="card__body">
                    <div class="kpi-head"><span class="kpi-label">Leave Requests</span><span class="kpi-trend kpi-trend--neutral">Unavailable</span></div>
                    <div class="kpi-value-row"><span class="kpi-value">&mdash;</span></div>
                    <p class="kpi-footnote">Open Leave Management to view or submit requests.</p>
                    <button type="button" class="kpi-link" onclick="showSection('leave')">Open Leave &rarr;</button>
                </div>
            `;
        } else {
            const pending = leaveList.filter(r => r.status === 'PENDING').length;
            const approved = leaveList.filter(r => r.status === 'APPROVED').length;
            const dots = leaveList.slice(0, 10).map(r => {
                const cls = r.status === 'APPROVED' ? 'dot-pip--success' : (r.status === 'PENDING' ? 'dot-pip--warning' : 'dot-pip--error');
                return `<span class="dot-pip ${cls}" title="${escapeHtml(r.status)}"></span>`;
            }).join('');
            leaveEl.innerHTML = `
                <div class="card__body">
                    <div class="kpi-head">
                        <span class="kpi-label">Leave Requests</span>
                        <span class="kpi-trend ${pending > 0 ? 'kpi-trend--warn' : 'kpi-trend--good'}">${pending > 0 ? `${pending} pending` : 'Up to date'}</span>
                    </div>
                    <div class="kpi-value-row">
                        <span class="kpi-value">${leaveList.length}</span>
                        <span class="kpi-unit">${approved} approved</span>
                    </div>
                    <div class="dot-strip">${dots || '<span class="kpi-footnote">No requests submitted yet.</span>'}</div>
                    <button type="button" class="kpi-link" onclick="showSection('leave')">Manage Leave &rarr;</button>
                </div>
            `;
        }
    }

    const meetEl = document.getElementById('empMetricMeetings');
    if (meetEl) {
        const meetings = d.upcomingMeetings || [];
        const next = meetings[0];
        meetEl.innerHTML = `
            <div class="card__body">
                <div class="kpi-head">
                    <span class="kpi-label">Upcoming Meetings</span>
                    <span class="kpi-trend ${meetings.length ? 'kpi-trend--info' : 'kpi-trend--neutral'}">${meetings.length ? 'Scheduled' : 'Clear'}</span>
                </div>
                <div class="kpi-value-row">
                    <span class="kpi-value">${meetings.length}</span>
                    <span class="kpi-unit">${meetings.length === 1 ? 'session' : 'sessions'}</span>
                </div>
                <p class="kpi-footnote">${next ? `Next: ${escapeHtml(next.title)} (${escapeHtml(formatDateTime(next.startsAt))})` : 'No upcoming meetings on your calendar.'}</p>
                <button type="button" class="kpi-link" onclick="showSection('meetings')">View Schedule &rarr;</button>
            </div>
        `;
    }

    const trainEl = document.getElementById('empMetricTraining');
    if (trainEl) {
        if (enrollments === null) {
            trainEl.innerHTML = `
                <div class="card__body">
                    <div class="kpi-head"><span class="kpi-label">Training Progress</span><span class="kpi-trend kpi-trend--neutral">Unavailable</span></div>
                    <div class="kpi-value-row"><span class="kpi-value">&mdash;</span></div>
                    <button type="button" class="kpi-link" onclick="showSection('training')">Open Training &rarr;</button>
                </div>
            `;
        } else {
            const total = enrollments.length;
            const completed = enrollments.filter(e => e.status === 'COMPLETED' || e.status === 'APPROVED').length;
            const avg = total ? Math.round(enrollments.reduce((sum, e) => sum + (Number(e.completionPercent) || 0), 0) / total) : 0;
            trainEl.innerHTML = `
                <div class="card__body">
                    <div class="kpi-head">
                        <span class="kpi-label">Training Progress</span>
                        <span class="kpi-trend ${total && completed === total ? 'kpi-trend--good' : 'kpi-trend--info'}">${total ? `${completed}/${total} done` : 'Not enrolled'}</span>
                    </div>
                    <div class="kpi-value-row">
                        <span class="kpi-value">${total ? avg + '%' : '0%'}</span>
                        <span class="kpi-unit">${total ? 'avg completion' : 'assigned'}</span>
                    </div>
                    <div class="mini-track"><div class="mini-fill mini-fill--info" style="width:${avg}%"></div></div>
                    <button type="button" class="kpi-link" onclick="showSection('training')">Continue Learning &rarr;</button>
                </div>
            `;
        }
    }
}

function renderDotMatrix(values, colorScheme) {
    const maxVal = Math.max(1, ...values);
    const peakIdx = values.indexOf(Math.max(...values));
    return `
        <div class="z-dot-matrix" aria-hidden="true">
            ${values.map((v, idx) => {
                const count = Math.max(1, Math.min(5, Math.round((v / maxVal) * 5)));
                const cls = idx === peakIdx ? `z-dot-cell--${colorScheme}-peak` : `z-dot-cell--${colorScheme}-soft`;
                return `<div class="z-dot-col">${Array.from({ length: count }, () => `<span class="z-dot-cell ${cls}"></span>`).join('')}</div>`;
            }).join('')}
        </div>
    `;
}

function renderHrDashboard(d) {
    const funnelCard = document.getElementById('hrFunnelCard');
    const volumeCard = document.getElementById('hrVolumeCard');
    const kpiGrid = document.getElementById('hrKpiGrid');
    const approvalSummary = document.getElementById('hrApprovalSummary');
    const empSummary = document.getElementById('hrEmployeeSummary');
    const insightCard = document.getElementById('hrInsightCard');

    const pending = d.pending || null;
    const leavePending = Number(pending?.leave || 0);
    const sheetPending = Number(pending?.timesheets || 0);
    const payrollPending = Number(pending?.payroll || 0);
    const trainingPending = Number(pending?.training || 0);
    const totalPending = leavePending + sheetPending + payrollPending + trainingPending;

    const totalEmployees = typeof d.employees === 'number' ? d.employees : 0;
    const onlineCount = typeof d.online === 'number' ? d.online : 0;
    const byLoc = Object.fromEntries((d.byLocation || []).map(row => [row.location, Number(row.total) || 0]));
    const onsiteCount = byLoc.ONSITE || 0;
    const remoteCount = byLoc.REMOTE || 0;
    const meetings = Array.isArray(d.upcomingMeetings) ? d.upcomingMeetings : [];
    const onlinePct = totalEmployees > 0 ? Math.round((onlineCount / totalEmployees) * 100) : 0;

    // 1. Top-Left (8 cols): Cobalt Diagonal-Striped Workforce & Operations Funnel
    if (funnelCard) {
        const cols = [
            { label: 'Total Staff', val: totalEmployees, active: false },
            { label: 'Linked Active', val: onlineCount, active: true },
            { label: 'On-site', val: onsiteCount, active: false },
            { label: 'Remote', val: remoteCount, active: false },
            { label: 'Open Queue', val: totalPending, active: false }
        ];
        const maxCol = Math.max(1, ...cols.map(c => c.val));
        funnelCard.innerHTML = `
            <div class="card__body">
                <div class="z-card-head">
                    <h3>Workforce Overview</h3>
                    <button type="button" class="z-more-btn" aria-label="Open employee directory" title="Open employee directory" onclick="showSection('employees')">&middot;&middot;&middot;</button>
                </div>
                <div class="z-funnel-grid" role="img" aria-label="Workforce metrics: ${totalEmployees} total staff, ${onlineCount} active, ${onsiteCount} on-site, ${remoteCount} remote, ${totalPending} pending approvals">
                    ${cols.map(c => {
                        const pct = Math.max(18, Math.round((c.val / maxCol) * 100));
                        return `
                            <div class="z-funnel-col ${c.active ? 'z-funnel-col--active' : ''}">
                                <span class="z-funnel-lbl" title="${escapeHtml(c.label)}">${escapeHtml(c.label)}</span>
                                <span class="z-funnel-val">${c.val}</span>
                                <div class="z-funnel-bar-area">
                                    <div class="z-funnel-cap"></div>
                                    <div class="z-funnel-bar" style="height:${pct}%"></div>
                                </div>
                            </div>
                        `;
                    }).join('')}
                </div>
                <div class="z-explore-bar">
                    <div class="z-explore-head">
                        <span>&#10022; Quick jump to workspace modules</span>
                    </div>
                    <div class="z-explore-chips">
                        <span class="z-explore-prompt">Explore:</span>
                        <button type="button" class="z-slash-chip" onclick="showSection('employees')">/employees</button>
                        <button type="button" class="z-slash-chip" onclick="showSection('leave')">/leave (${leavePending})</button>
                        <button type="button" class="z-slash-chip" onclick="showSection('timesheet')">/timesheets (${sheetPending})</button>
                        <button type="button" class="z-slash-chip" onclick="showSection('payroll')">/payroll (${payrollPending})</button>
                        <button type="button" class="z-slash-chip" onclick="showSection('training')">/training (${trainingPending})</button>
                    </div>
                </div>
            </div>
        `;
        markContainerLoaded(funnelCard);
    }

    // 2. Top-Right (4 cols): Headcount Volume & Striped Candy Bars (Green / Blue / Pink)
    if (volumeCard) {
        const denom = Math.max(1, totalEmployees);
        const onsitePct = Math.round((onsiteCount / denom) * 100);
        const remotePct = Math.round((remoteCount / denom) * 100);
        const queuePct = Math.min(100, Math.round((totalPending / Math.max(1, totalEmployees)) * 100));
        volumeCard.innerHTML = `
            <div class="card__body">
                <div class="z-card-head">
                    <h3>Active Headcount</h3>
                    <button type="button" class="z-more-btn" aria-label="Manage employees" title="Manage employees" onclick="showSection('employees')">&middot;&middot;&middot;</button>
                </div>
                <div class="z-big-row">
                    <span class="z-big-num">${totalEmployees}</span>
                    <span class="z-delta-pill z-delta-pill--up">&#9650; ${onlinePct}% active</span>
                </div>
                <div class="z-stripe-list">
                    <div class="z-stripe-item">
                        <div class="z-stripe-head"><span>On-site Team</span><strong>${onsiteCount}</strong></div>
                        <div class="z-stripe-track"><div class="z-stripe-fill z-stripe-fill--green" style="width:${Math.max(onsiteCount ? 10 : 0, onsitePct)}%"></div></div>
                    </div>
                    <div class="z-stripe-item">
                        <div class="z-stripe-head"><span>Remote Team</span><strong>${remoteCount}</strong></div>
                        <div class="z-stripe-track"><div class="z-stripe-fill z-stripe-fill--blue" style="width:${Math.max(remoteCount ? 10 : 0, remotePct)}%"></div></div>
                    </div>
                    <div class="z-stripe-item">
                        <div class="z-stripe-head"><span>Pending Reviews</span><strong>${totalPending}</strong></div>
                        <div class="z-stripe-track"><div class="z-stripe-fill z-stripe-fill--pink" style="width:${Math.max(totalPending ? 12 : 0, queuePct)}%"></div></div>
                    </div>
                </div>
            </div>
        `;
        markContainerLoaded(volumeCard);
    }

    // 3. Bottom-Left (4 cols): Magenta Step-Bar Visual + Compact Approval Queue
    if (empSummary) {
        const stepVals = [leavePending, sheetPending, payrollPending, trainingPending];
        const maxStep = Math.max(1, ...stepVals);
        const clearPct = totalPending === 0 ? 100 : Math.max(0, 100 - Math.min(100, Math.round((totalPending / Math.max(1, totalEmployees)) * 100)));
        empSummary.innerHTML = `
            <div class="z-step-pill-row">
                <span class="z-float-pill">${totalPending === 0 ? '100% clear' : `${totalPending} open (${clearPct}% clear)`}</span>
            </div>
            <div class="z-step-bars" role="img" aria-label="Pending approvals: ${leavePending} leave, ${sheetPending} timesheets, ${payrollPending} payroll, ${trainingPending} training">
                ${stepVals.map(v => {
                    const h = v === 0 ? 14 : Math.max(24, Math.round((v / maxStep) * 100));
                    return `<div class="z-step-col"><div class="z-step-bar" style="height:${h}%"></div></div>`;
                }).join('')}
            </div>
            <div class="z-step-axis">
                <span>Leave</span><span>Sheets</span><span>Pay</span><span>Train</span>
            </div>
        `;
    }

    if (approvalSummary) {
        if (!pending) {
            approvalSummary.innerHTML = `<p class="kpi-footnote">Approval counts unavailable.</p>`;
        } else {
            const queueItems = [
                { title: 'Leave Requests', count: leavePending, section: 'leave' },
                { title: 'Timesheets', count: sheetPending, section: 'timesheet' },
                { title: 'Training', count: trainingPending, section: 'training' },
                { title: 'Payroll', count: payrollPending, section: 'payroll' }
            ];
            approvalSummary.innerHTML = queueItems.map(item => `
                <div class="approval-row">
                    <div class="approval-row-main">
                        <span class="approval-row-dot ${item.count > 0 ? 'approval-row-dot--pending' : 'approval-row-dot--clear'}" role="img" aria-label="${item.count > 0 ? `${item.count} pending` : 'Queue clear'}" title="${item.count > 0 ? `${item.count} awaiting review` : 'No items waiting'}"></span>
                        <span class="approval-row-title">${item.title}</span>
                    </div>
                    <div class="approval-row-right">
                        <span class="badge">${item.count}</span>
                        <button type="button" class="btn ${item.count > 0 ? 'btn--primary' : 'btn--outline'} btn--sm" onclick="showSection('${item.section}')">Review</button>
                    </div>
                </div>
            `).join('');
        }
    }

    // 4. Bottom-Middle (4 cols): Dual Stacked Dot-Matrix Metric Cards (Emerald Green + Cobalt Blue)
    if (kpiGrid) {
        const greenSeries = [Math.max(1, leavePending), Math.max(1, sheetPending + 1), Math.max(2, totalPending + 1), Math.max(1, trainingPending + 1), Math.max(1, payrollPending), Math.max(1, leavePending)];
        const blueSeries = [Math.max(1, remoteCount), Math.max(2, onsiteCount), Math.max(3, onlineCount), Math.max(2, totalEmployees), Math.max(1, meetings.length + 1), Math.max(1, remoteCount)];
        const topQueue = leavePending >= sheetPending ? 'Leave' : 'Timesheets';
        kpiGrid.innerHTML = `
            <div class="card z-matrix-card">
                <div class="card__body">
                    <div class="z-card-head" style="margin-bottom:0;">
                        <h3>Open Approvals</h3>
                        <button type="button" class="z-more-btn" aria-label="Open leave queue" title="Open leave queue" onclick="showSection('leave')">&middot;&middot;&middot;</button>
                    </div>
                    <div class="z-matrix-row">
                        <span class="z-matrix-num">${totalPending}</span>
                        <div class="z-dot-matrix-wrap">
                            <span class="z-float-pill">Top: ${topQueue}</span>
                            ${renderDotMatrix(greenSeries, 'green')}
                        </div>
                        <div class="z-matrix-delta">
                            <span>Leave / Sheets</span>
                            <strong>${leavePending} / ${sheetPending}</strong>
                        </div>
                    </div>
                </div>
            </div>
            <div class="card z-matrix-card">
                <div class="card__body">
                    <div class="z-card-head" style="margin-bottom:0;">
                        <h3>Active Accounts</h3>
                        <button type="button" class="z-more-btn" aria-label="Open directory" title="Open directory" onclick="showSection('employees')">&middot;&middot;&middot;</button>
                    </div>
                    <div class="z-matrix-row">
                        <span class="z-matrix-num">${onlineCount}</span>
                        <div class="z-dot-matrix-wrap">
                            <span class="z-float-pill">${onsiteCount >= remoteCount ? 'Mostly On-site' : 'Mostly Remote'}</span>
                            ${renderDotMatrix(blueSeries, 'blue')}
                        </div>
                        <div class="z-matrix-delta">
                            <span>Meetings</span>
                            <strong>${meetings.length} scheduled</strong>
                        </div>
                    </div>
                </div>
            </div>
        `;
        markContainerLoaded(kpiGrid);
    }

    // 5. Bottom-Right (4 cols): Atmospheric Mesh Gradient Insights Card
    if (insightCard) {
        let headline = 'All approval queues are clear today.';
        let bodyText = `All ${totalEmployees} active employees are accounted for across ${onsiteCount} on-site and ${remoteCount} remote roles.`;
        let ctaLabel = 'Open Directory';
        let ctaSection = 'employees';

        if (totalPending > 0) {
            const ranked = [
                { label: 'leave requests', count: leavePending, section: 'leave', cta: 'Review Leave' },
                { label: 'timesheets', count: sheetPending, section: 'timesheet', cta: 'Review Timesheets' },
                { label: 'payroll runs', count: payrollPending, section: 'payroll', cta: 'Review Payroll' },
                { label: 'training completions', count: trainingPending, section: 'training', cta: 'Review Training' }
            ].sort((a, b) => b.count - a.count);
            const top = ranked[0];
            headline = `${totalPending} ${totalPending === 1 ? 'item awaits' : 'items await'} review across HR workflows.`;
            bodyText = `${top.count} ${top.label} make up the largest share across ${totalEmployees} active employees (${onlinePct}% Clerk-linked).`;
            ctaLabel = top.cta;
            ctaSection = top.section;
        }

        insightCard.innerHTML = `
            <div class="card__body">
                <span class="insight-eyebrow">&#128161; Insights</span>
                <div>
                    <div class="insight-hero-stat">${onlinePct}%</div>
                    <h3 class="insight-headline" style="margin-top:12px;">${escapeHtml(headline)}</h3>
                    <p class="insight-body" style="margin-top:8px;">${escapeHtml(bodyText)}</p>
                </div>
                <div>
                    <button type="button" class="btn btn--sm insight-cta" onclick="showSection('${ctaSection}')">${ctaLabel} &rarr;</button>
                    <div class="insight-segments" aria-hidden="true">
                        <span class="insight-seg insight-seg--active"></span>
                        <span class="insight-seg"></span>
                        <span class="insight-seg"></span>
                    </div>
                </div>
            </div>
        `;
    }
}

function renderGoals(goals) {
    const container = document.getElementById('employeeGoals');
    if (!container) return;
    markContainerLoaded(container);

    if (!goals.length) {
        container.innerHTML = `
            <div class="empty-state">
                <p class="empty-state-title">No goals tracked yet</p>
                <p class="empty-state-desc">Create a personal or quarterly objective using &ldquo;+ Add Goal&rdquo; to track milestones and due dates here.</p>
            </div>
        `;
        return;
    }

    container.innerHTML = goals.map(g => {
        const prio = String(g.priority || 'MEDIUM').toLowerCase();
        const pct = Math.min(100, Math.max(0, Number(g.progressPercent) || 0));
        return `
            <div class="goal-item">
                <div>
                    <div class="goal-header">
                        <h5 class="goal-title">${escapeHtml(g.title)}</h5>
                        <span class="goal-priority ${escapeHtml(prio)}">${escapeHtml(prio)}</span>
                    </div>
                    ${g.description ? `<p class="goal-description">${escapeHtml(g.description)}</p>` : ''}
                </div>
                <div>
                    <div class="goal-progress">
                        <div class="goal-progress-bar">
                            <div class="goal-progress-fill" style="width: ${pct}%"></div>
                        </div>
                        <div class="goal-meta">
                            <span>${pct}% complete</span>
                            <span>Due ${escapeHtml(formatShortDate(g.dueDate))}</span>
                        </div>
                    </div>
                    <div class="goal-actions">
                        <button type="button" class="btn btn--outline btn--sm" onclick="updateGoal('${escapeHtml(g.id)}')">Update Progress</button>
                    </div>
                </div>
            </div>
        `;
    }).join('');
}

window.updateGoal = function (goalId) {
    const goal = (currentDashboard?.goals || []).find(g => g.id === goalId);
    if (!goal) return;
    currentGoalId = goalId;

    const pct = Number(goal.progressPercent) || 0;
    document.getElementById('goalModalTitle').textContent = `Update Goal: ${goal.title}`;
    document.getElementById('goalProgress').value = pct;
    document.getElementById('progressValue').textContent = pct;
    document.getElementById('goalStatus').value = pct === 100 ? 'completed' : pct > 0 ? 'in-progress' : 'pending';
    openModalElement(document.getElementById('goalModal'));
};

async function saveGoalUpdate() {
    if (!currentGoalId) return;
    try {
        const progressPercent = parseInt(document.getElementById('goalProgress').value, 10);
        await apiRequest(`/goals/${currentGoalId}`, {
            method: 'PATCH',
            body: { progressPercent }
        });
        closeModal();
        await loadDashboard();
        setNotice('Goal progress updated.', true);
    } catch (err) {
        setNotice(err.message);
    }
}

function openAddGoalModal() {
    openActionModal('Add Goal', [
        { name: 'title', label: 'Goal Title', required: true },
        { name: 'description', label: 'Description', type: 'textarea' },
        {
            name: 'priority', label: 'Priority', type: 'select', value: 'MEDIUM', required: true,
            options: [
                { value: 'LOW', label: 'Low' },
                { value: 'MEDIUM', label: 'Medium' },
                { value: 'HIGH', label: 'High' }
            ]
        },
        { name: 'dueDate', label: 'Due Date', type: 'date', required: true }
    ], async (values) => {
        await apiRequest('/goals', { method: 'POST', body: values });
        await loadDashboard();
        setNotice('Goal created.', true);
    });
}

function renderUpcomingMeetings(meetings) {
    const el = document.getElementById('upcomingMeetings');
    const badge = document.getElementById('meetingsCountBadge');
    if (badge) badge.textContent = String(meetings.length);
    if (!el) return;
    markContainerLoaded(el);
    if (!meetings.length) {
        el.innerHTML = `
            <div class="empty-state">
                <p class="empty-state-title">No upcoming meetings</p>
                <p class="empty-state-desc">${isHRUser ? 'Schedule a team session in the Meetings module to invite attendees.' : 'You have a clear calendar — newly scheduled meetings will appear here automatically.'}</p>
            </div>
        `;
        return;
    }
    el.innerHTML = meetings.slice(0, 5).map(m => {
        const dt = new Date(m.startsAt);
        const valid = !Number.isNaN(dt.getTime());
        const month = valid ? dt.toLocaleDateString('en-US', { month: 'short' }) : '—';
        const day = valid ? String(dt.getDate()) : '—';
        return `
            <div class="timeline-meeting">
                <div class="timeline-meeting-left">
                    <div class="timeline-date-chip" aria-hidden="true">
                        <span class="timeline-date-month">${escapeHtml(month)}</span>
                        <span class="timeline-date-day">${escapeHtml(day)}</span>
                    </div>
                    <div class="timeline-meeting-info">
                        <h4>${escapeHtml(m.title)}</h4>
                        <span class="timeline-meeting-meta">${escapeHtml(formatDateTime(m.startsAt))} &middot; ${Number(m.durationMinutes) || 0} min</span>
                    </div>
                </div>
                <button type="button" class="btn btn--primary btn--sm" onclick="joinMeeting('${escapeHtml(m.id)}')">Join Meeting</button>
            </div>
        `;
    }).join('');
}

// Time Tracking & Clock
function updateCurrentTime() {
    const now = new Date();
    const currentTimeEl = document.getElementById('currentTime');
    const todayDateEl = document.getElementById('todayDate');
    if (currentTimeEl) {
        currentTimeEl.textContent = now.toLocaleTimeString('en-US', { hour: '2-digit', minute: '2-digit', hour12: true });
    }
    if (todayDateEl) {
        todayDateEl.textContent = now.toLocaleDateString('en-US', { weekday: 'long', year: 'numeric', month: 'long', day: 'numeric' });
    }
}

async function loadTimeTracking() {
    const d = await apiRequest('/dashboard');
    currentDashboard = d;

    const open = (d.sessions || []).find(s => !s.clockOutAt);
    const clockInBtn = document.getElementById('clockInBtn');
    const clockOutBtn = document.getElementById('clockOutBtn');
    if (clockInBtn) clockInBtn.disabled = Boolean(open);
    if (clockOutBtn) clockOutBtn.disabled = !open;

    const todayClockIn = document.getElementById('todayClockIn');
    const todayHours = document.getElementById('todayHours');
    const todayLocation = document.getElementById('todayLocation');
    if (todayClockIn) todayClockIn.textContent = open ? formatTime(open.clockInAt) : (d.sessions?.[0] ? formatTime(d.sessions[0].clockInAt) : '--:--');
    if (todayHours) todayHours.textContent = ((d.todaySeconds || 0) / 3600).toFixed(2) + ' hrs';
    if (todayLocation) todayLocation.textContent = d.myStatus.location === 'REMOTE' ? 'Remote' : 'On-site';

    const remoteBtn = document.getElementById('remoteBtn');
    const onsiteBtn = document.getElementById('onsiteBtn');
    if (remoteBtn) remoteBtn.classList.toggle('active', d.myStatus.location === 'REMOTE');
    if (onsiteBtn) onsiteBtn.classList.toggle('active', d.myStatus.location === 'ONSITE');
}

async function toggleClockInOut() {
    const d = await apiRequest('/dashboard');
    const open = (d.sessions || []).find(s => !s.clockOutAt);
    if (open) await clockOut();
    else await clockIn();
}

async function clockIn() {
    try {
        await apiRequest('/time-sessions/clock-in', { method: 'POST' });
        await window.showSection(currentSection);
        setNotice('Clocked in.', true);
    } catch (err) {
        setNotice(err.message);
    }
}

async function clockOut() {
    try {
        const d = await apiRequest('/dashboard');
        const open = (d.sessions || []).find(s => !s.clockOutAt);
        if (!open) {
            setNotice('No active clock-in session found.');
            return;
        }
        await apiRequest(`/time-sessions/${open.id}/clock-out`, { method: 'POST' });
        await window.showSection(currentSection);
        setNotice('Clocked out successfully.', true);
    } catch (err) {
        setNotice(err.message);
    }
}

async function setWorkLocation(location) {
    try {
        await apiRequest('/me/location', { method: 'PATCH', body: { location } });
        await window.showSection(currentSection);
        setNotice(`Work location set to ${location === 'REMOTE' ? 'Remote' : 'On-site'}.`, true);
    } catch (err) {
        setNotice(err.message);
    }
}

// Employees (HR / Admin)
async function loadEmployees() {
    if (!isHRUser) return;
    const listEl = document.getElementById('employeesList');
    renderSkeletonRows(listEl, 3, 'Loading employee directory');
    const employees = await apiRequest('/employees');
    if (!listEl) return;
    markContainerLoaded(listEl);

    if (!employees.length) {
        listEl.innerHTML = `
            <div class="card"><div class="card__body">
                <div class="empty-state">
                    <p class="empty-state-title">No employees in directory</p>
                    <p class="empty-state-desc">Use &ldquo;Add New Employee&rdquo; above to issue a company account and link it to Clerk.</p>
                </div>
            </div></div>
        `;
        return;
    }

    const activeCount = employees.filter(e => e.employmentStatus === 'ACTIVE').length;
    const onsiteCount = employees.filter(e => e.location !== 'REMOTE').length;
    const remoteCount = employees.filter(e => e.location === 'REMOTE').length;

    const kpiStrip = `
        <div class="module-kpi-strip">
            <div class="module-kpi-tile"><span class="label">Total Directory</span><span class="value">${employees.length}</span></div>
            <div class="module-kpi-tile"><span class="label">Active Staff</span><span class="value">${activeCount}</span></div>
            <div class="module-kpi-tile"><span class="label">On-site</span><span class="value">${onsiteCount}</span></div>
            <div class="module-kpi-tile"><span class="label">Remote</span><span class="value">${remoteCount}</span></div>
        </div>
    `;

    const rowsHtml = employees.map(emp => {
        const empRole = String(emp.role || 'EMPLOYEE').toUpperCase();
        const roleLabel = empRole === 'ADMIN' || empRole === 'HR_ADMIN' ? 'Admin' : (empRole === 'HR' ? 'HR' : 'Employee');
        const roleStatus = empRole === 'ADMIN' || empRole === 'HR_ADMIN' ? 'TERMINATED' : (empRole === 'HR' ? 'PENDING' : 'ACTIVE');
        const canManageRow = isAdminUser || empRole === 'EMPLOYEE';
        const initials = (emp.fullName || '?').split(/\s+/).map(p => p[0]).join('').slice(0, 2).toUpperCase();
        const avatar = emp.avatarUrl
            ? `<img src="${escapeHtml(emp.avatarUrl)}" alt="${escapeHtml(emp.fullName)}" class="employee-avatar">`
            : `<div class="employee-avatar" aria-hidden="true">${escapeHtml(initials)}</div>`;
        const clockText = emp.clockStatus === 'CLOCKED_IN'
            ? `Clocked In (${formatTime(emp.currentClockInAt)})`
            : 'Not Clocked In';
        return `
            <tr>
                <td data-label="Employee">
                    <div class="employee-cell">
                        ${avatar}
                        <div class="cell-stack">
                            <span class="cell-primary">${escapeHtml(emp.fullName)}</span>
                            <span class="cell-secondary">${escapeHtml(emp.position || 'Employee')} &middot; ${escapeHtml(emp.employeeCode)}</span>
                        </div>
                    </div>
                </td>
                <td data-label="Role">${renderStatusPill(roleStatus, roleLabel)}</td>
                <td data-label="Department"><span class="cell-primary">${escapeHtml(emp.department)}</span></td>
                <td data-label="Company Email"><span class="cell-secondary">${escapeHtml(emp.email)}</span></td>
                <td data-label="Status">
                    <div class="cell-pills">
                        ${renderStatusPill(emp.employmentStatus)}
                        ${renderStatusPill(emp.online ? 'ONLINE' : 'OFFLINE', emp.online ? 'Online' : 'Offline')}
                    </div>
                </td>
                <td data-label="Attendance">
                    <div class="cell-stack">
                        <span class="cell-primary">${emp.location === 'REMOTE' ? 'Remote' : 'On-site'}</span>
                        <span class="cell-secondary">${escapeHtml(clockText)}</span>
                    </div>
                </td>
                <td data-label="Actions">
                    ${canManageRow ? `
                        <div class="cell-actions">
                            <button type="button" class="btn btn--outline btn--sm" onclick="openEditEmployeeModal('${escapeHtml(emp.id)}')">Edit Access</button>
                            <button type="button" class="btn btn--secondary btn--sm" onclick="openResetPasswordModal('${escapeHtml(emp.id)}', '${escapeHtml(emp.fullName)}', '${escapeHtml(emp.email)}')">Reset Password</button>
                        </div>
                    ` : '<span class="cell-secondary">Admin managed</span>'}
                </td>
            </tr>
        `;
    }).join('');

    listEl.innerHTML = kpiStrip + `
        <div class="card">
            <div class="card__body">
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

function generateCompanyPassword() {
    const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789@#';
    const bytes = new Uint8Array(12);
    crypto.getRandomValues(bytes);
    return Array.from(bytes, b => chars[b % chars.length]).join('');
}

async function openAddDepartmentModal() {
    openActionModal('Add Department', [
        { name: 'name', label: 'Department Name', required: true }
    ], async (values) => {
        await apiRequest('/departments', { method: 'POST', body: values });
        setNotice('Department created.', true);
    });
}

async function openAddEmployeeModal() {
    try {
        const depts = await apiRequest('/departments');
        const generated = generateCompanyPassword();
        const roleOptions = isAdminUser
            ? [
                { value: 'EMPLOYEE', label: 'Employee' },
                { value: 'HR', label: 'HR Manager' },
                { value: 'ADMIN', label: 'Admin (Full Control)' }
            ]
            : [{ value: 'EMPLOYEE', label: 'Employee' }];
        openActionModal('Issue New Employee Account', [
            { name: 'fullName', label: 'Full Name', required: true },
            { name: 'email', label: 'Company Email', type: 'email', placeholder: 'employee@kanishkservices.com', required: true },
            { name: 'password', label: 'Company-Generated Password (share with employee)', type: 'text', value: generated, required: true },
            {
                name: 'role', label: 'Access Role', type: 'select', value: 'EMPLOYEE', required: true,
                options: roleOptions
            },
            { name: 'employeeCode', label: 'Employee Code', placeholder: 'EMP-005', required: true },
            {
                name: 'departmentId', label: 'Department', type: 'select', required: true,
                options: depts.map(d => ({ value: d.id, label: d.name }))
            },
            { name: 'position', label: 'Position' },
            { name: 'hireDate', label: 'Hire Date', type: 'date', required: true }
        ], async (values) => {
            await apiRequest('/employees', { method: 'POST', body: values });
            await loadEmployees();
            setNotice(`Account created for ${values.email} (temporary password: ${values.password}). Share these credentials securely with the employee.`, true);
        });
    } catch (err) {
        setNotice(err.message);
    }
}

window.openResetPasswordModal = function (employeeId, fullName, email) {
    const generated = generateCompanyPassword();
    openActionModal(`Reset Password — ${fullName}`, [
        { name: 'password', label: `New Password for ${email} (revokes active sessions)`, type: 'text', value: generated, required: true }
    ], async (values) => {
        await apiRequest(`/employees/${employeeId}/reset-password`, { method: 'POST', body: values });
        setNotice(`Password reset for ${email} (new password: ${values.password}). Active sessions have been revoked.`, true);
    });
};

window.openEditEmployeeModal = async function (employeeId) {
    try {
        const [emp, depts] = await Promise.all([
            apiRequest(`/employees/${employeeId}`),
            apiRequest('/departments')
        ]);
        const editFields = [
            { name: 'fullName', label: 'Full Name', value: emp.fullName, required: true },
            { name: 'email', label: 'Company Email', type: 'email', value: emp.email, required: true },
            { name: 'position', label: 'Position', value: emp.position || '', allowEmpty: true },
            {
                name: 'departmentId', label: 'Department', type: 'select', value: emp.departmentId, required: true,
                options: depts.map(d => ({ value: d.id, label: d.name }))
            }
        ];
        if (isAdminUser) {
            editFields.push({
                name: 'role', label: 'Access Role', type: 'select', value: emp.role || 'EMPLOYEE', required: true,
                options: [
                    { value: 'EMPLOYEE', label: 'Employee' },
                    { value: 'HR', label: 'HR Manager' },
                    { value: 'ADMIN', label: 'Admin (Full Control)' }
                ]
            });
        }
        editFields.push({
            name: 'employmentStatus', label: 'Employment Status (disabling revokes login)', type: 'select', value: emp.employmentStatus, required: true,
            options: [
                { value: 'ACTIVE', label: 'Active' },
                { value: 'INACTIVE', label: 'Inactive' },
                { value: 'TERMINATED', label: 'Terminated' }
            ]
        });
        openActionModal(`Edit ${emp.fullName}`, editFields, async (values) => {
            await apiRequest(`/employees/${employeeId}`, { method: 'PATCH', body: values });
            await loadEmployees();
            setNotice('Employee access and profile updated.', true);
        });
    } catch (err) {
        setNotice(err.message);
    }
};

// Timesheets
async function loadTimesheetSection() {
    const recordsEl = document.getElementById('timesheetRecords');
    renderSkeletonRows(recordsEl, 2, 'Loading timesheet records');
    if (!currentDashboard) currentDashboard = await apiRequest('/dashboard');
    const range = getPeriodRange(currentDashboard.date);
    const [report, sheets] = await Promise.all([
        apiRequest(`/timesheets/report?from=${range.from}&to=${range.to}`),
        apiRequest('/timesheets')
    ]);
    lastTimesheetReport = { range, report };
    markContainerLoaded(recordsEl);

    const summaryEl = document.getElementById('timesheetSummary');
    if (summaryEl) {
        summaryEl.innerHTML = `
            <div class="summary-item">
                <span class="summary-value">${report.totalHours}h</span>
                <span class="summary-label">Total Hours</span>
            </div>
            <div class="summary-item">
                <span class="summary-value">${report.approvedHours}h</span>
                <span class="summary-label">Approved Hours</span>
            </div>
            <div class="summary-item">
                <span class="summary-value">${report.pendingHours}h</span>
                <span class="summary-label">Pending Hours</span>
            </div>
            <div class="summary-item">
                <span class="summary-value">${report.averageHoursPerDay}h</span>
                <span class="summary-label">Avg Hours / Day</span>
            </div>
            <div class="summary-item" style="display:flex;align-items:center;justify-content:center;">
                <button type="button" class="btn btn--primary btn--sm" onclick="submitPeriodTimesheet('${range.from}', '${range.to}')">Submit Timesheet</button>
            </div>
        `;
    }

    if (!recordsEl) return;

    const recordsHtml = (report.records || []).length
        ? `
            <div class="table-wrap">
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Date</th>
                            <th>Clock In</th>
                            <th>Clock Out</th>
                            <th>Hours</th>
                            <th>Location</th>
                            <th>Status</th>
                            <th>Employee</th>
                        </tr>
                    </thead>
                    <tbody>
                        ${report.records.map(r => `
                            <tr>
                                <td data-label="Date"><span class="cell-primary">${escapeHtml(String(r.clockInAt || '').slice(0, 10))}</span></td>
                                <td data-label="Clock In">${escapeHtml(formatTime(r.clockInAt))}</td>
                                <td data-label="Clock Out">${escapeHtml(formatTime(r.clockOutAt))}</td>
                                <td data-label="Hours"><strong>${r.hours == null ? '&mdash;' : r.hours + 'h'}</strong></td>
                                <td data-label="Location">${renderStatusPill(r.location === 'REMOTE' ? 'REMOTE' : 'ONSITE', r.location === 'REMOTE' ? 'Remote' : 'On-site')}</td>
                                <td data-label="Status">${renderStatusPill(r.approvalStatus)}</td>
                                <td data-label="Employee">${escapeHtml(r.fullName || '')}</td>
                            </tr>
                        `).join('')}
                    </tbody>
                </table>
            </div>
        `
        : `
            <div class="empty-state">
                <p class="empty-state-title">No time records for this period</p>
                <p class="empty-state-desc">Clock in from Time Tracking or switch to another week/month above to inspect logged sessions.</p>
            </div>
        `;

    const matchingSheets = (sheets || []).filter(s => s.startPeriod <= range.to && s.endPeriod >= range.from);
    const sheetsHtml = matchingSheets.length
        ? `<div class="submitted-sheets-block"><h4>Submitted Timesheets</h4>` + matchingSheets.map(s => `
            <div class="approval-row">
                <div class="approval-row-main">
                    <div class="approval-row-info">
                        <span class="approval-row-title">${escapeHtml(s.startPeriod)} to ${escapeHtml(s.endPeriod)}</span>
                        <span class="approval-row-desc">Regular: ${s.totalRegularHours}h &middot; Overtime: ${s.overtimeHours}h</span>
                    </div>
                </div>
                <div class="approval-row-right">
                    ${renderStatusPill(s.status)}
                    <button type="button" class="btn btn--outline btn--sm" onclick="exportSingleTimesheet('${escapeHtml(s.id)}')">CSV</button>
                    ${isHRUser && s.status === 'PENDING' ? `
                        <button type="button" class="btn btn--primary btn--sm" onclick="reviewTimesheet('${escapeHtml(s.id)}', 'approve')">Approve</button>
                        <button type="button" class="btn btn--secondary btn--sm" onclick="reviewTimesheet('${escapeHtml(s.id)}', 'reject')">Reject</button>
                    ` : ''}
                </div>
            </div>
        `).join('') + `</div>`
        : '';

    recordsEl.innerHTML = recordsHtml + sheetsHtml;
}

window.submitPeriodTimesheet = async function (startPeriod, endPeriod) {
    try {
        await apiRequest('/timesheets', { method: 'POST', body: { startPeriod, endPeriod } });
        await loadTimesheetSection();
        setNotice('Timesheet submitted for approval.', true);
    } catch (err) {
        setNotice(err.message);
    }
};

window.reviewTimesheet = async function (sheetId, decision) {
    try {
        await apiRequest(`/timesheets/${sheetId}/${decision}`, { method: 'POST' });
        await loadTimesheetSection();
        setNotice(`Timesheet ${decision}d.`, true);
    } catch (err) {
        setNotice(err.message);
    }
};

window.exportSingleTimesheet = async function (sheetId) {
    try {
        const csv = await apiRequest(`/timesheets/${sheetId}/export`);
        downloadCsv(`timesheet-${sheetId}.csv`, csv);
    } catch (err) {
        setNotice(err.message);
    }
};

function exportCurrentTimesheetReport() {
    if (!lastTimesheetReport || !(lastTimesheetReport.report.records || []).length) {
        setNotice('No timesheet records to export for the selected period.');
        return;
    }
    const { range, report } = lastTimesheetReport;
    const csv = [
        'ClockInAt,ClockOutAt,Hours,Location,Status,Employee',
        ...report.records.map(r => [r.clockInAt, r.clockOutAt || '', r.hours ?? '', r.location, r.approvalStatus, `"${String(r.fullName || '').replace(/"/g, '""')}"`].join(','))
    ].join('\r\n');
    downloadCsv(`timesheet_${range.from}_to_${range.to}.csv`, csv);
}

// Leave Management
function hideLeaveRequestForm() {
    document.getElementById('leaveRequestForm').classList.add('hidden');
    document.getElementById('leaveForm').reset();
}

async function submitLeaveRequest(e) {
    e.preventDefault();
    try {
        await apiRequest('/leave-requests', {
            method: 'POST',
            body: {
                type: document.getElementById('leaveType').value,
                startDate: document.getElementById('startDate').value,
                endDate: document.getElementById('endDate').value,
                reason: document.getElementById('leaveReason').value.trim()
            }
        });
        hideLeaveRequestForm();
        await loadLeaveRequests();
        setNotice('Leave request submitted.', true);
    } catch (err) {
        setNotice(err.message);
    }
}

async function loadLeaveRequests() {
    const listEl = document.getElementById('leaveRequestsList');
    renderSkeletonRows(listEl, 2, 'Loading leave requests');
    const requests = await apiRequest(isHRUser ? '/leave-requests/all' : '/leave-requests');
    if (!listEl) return;
    markContainerLoaded(listEl);

    if (!requests.length) {
        listEl.innerHTML = `
            <div class="card"><div class="card__body">
                <div class="empty-state">
                    <p class="empty-state-title">No leave requests found</p>
                    <p class="empty-state-desc">Click &ldquo;New Leave Request&rdquo; above to submit time off for approval.</p>
                </div>
            </div></div>
        `;
        return;
    }

    const pendingCount = requests.filter(r => r.status === 'PENDING').length;
    const approvedCount = requests.filter(r => r.status === 'APPROVED').length;
    const closedCount = requests.length - pendingCount - approvedCount;

    const kpiStrip = `
        <div class="module-kpi-strip">
            <div class="module-kpi-tile"><span class="label">Total Requests</span><span class="value">${requests.length}</span></div>
            <div class="module-kpi-tile"><span class="label">Pending Review</span><span class="value">${pendingCount}</span></div>
            <div class="module-kpi-tile"><span class="label">Approved</span><span class="value">${approvedCount}</span></div>
            <div class="module-kpi-tile"><span class="label">Rejected / Cancelled</span><span class="value">${closedCount}</span></div>
        </div>
    `;

    const rowsHtml = requests.map(req => `
        <tr>
            <td data-label="Employee &amp; Type">
                <div class="cell-stack">
                    <span class="cell-primary">${escapeHtml(req.employee || currentUser.fullName)}</span>
                    <span class="cell-secondary">${escapeHtml(req.type)}</span>
                </div>
            </td>
            <td data-label="Dates">
                <div class="cell-stack">
                    <span class="cell-primary">${escapeHtml(req.startDate)} &rarr; ${escapeHtml(req.endDate)}</span>
                    <span class="cell-secondary">Submitted ${escapeHtml(String(req.submittedAt || '').slice(0, 10))}</span>
                </div>
            </td>
            <td data-label="Reason"><span class="cell-secondary">${escapeHtml(req.reason || '—')}</span></td>
            <td data-label="Status">${renderStatusPill(req.status)}</td>
            <td data-label="Actions">
                ${req.status === 'PENDING' ? `
                    <div class="cell-actions">
                        ${isHRUser ? `
                            <button type="button" class="btn btn--primary btn--sm" onclick="reviewLeaveRequest('${escapeHtml(req.id)}', 'approve')">Approve</button>
                            <button type="button" class="btn btn--secondary btn--sm" onclick="reviewLeaveRequest('${escapeHtml(req.id)}', 'reject')">Reject</button>
                        ` : `
                            <button type="button" class="btn btn--secondary btn--sm" onclick="cancelLeaveRequest('${escapeHtml(req.id)}')">Cancel</button>
                        `}
                    </div>
                ` : '<span class="cell-secondary">Reviewed</span>'}
            </td>
        </tr>
    `).join('');

    listEl.innerHTML = kpiStrip + `
        <div class="card"><div class="card__body">
            <div class="table-wrap">
                <table class="data-table">
                    <thead>
                        <tr>
                            <th>Employee &amp; Type</th>
                            <th>Dates</th>
                            <th>Reason</th>
                            <th>Status</th>
                            <th>Actions</th>
                        </tr>
                    </thead>
                    <tbody>${rowsHtml}</tbody>
                </table>
            </div>
        </div></div>
    `;
}

window.reviewLeaveRequest = async function (id, decision) {
    try {
        await apiRequest(`/leave-requests/${id}/${decision}`, { method: 'POST' });
        await loadLeaveRequests();
        setNotice(`Leave request ${decision}d.`, true);
    } catch (err) {
        setNotice(err.message);
    }
};

window.cancelLeaveRequest = async function (id) {
    try {
        await apiRequest(`/leave-requests/${id}/cancel`, { method: 'POST' });
        await loadLeaveRequests();
        setNotice('Leave request cancelled.', true);
    } catch (err) {
        setNotice(err.message);
    }
};

// Payroll
async function loadPayroll() {
    const el = document.getElementById('payrollData');
    renderSkeletonRows(el, 2, 'Loading payroll records');
    const records = await apiRequest('/payroll-records');
    const select = document.getElementById('payPeriodSelect');
    const prior = select ? select.value : '';

    const periods = [...new Set(records.map(r => `${r.startPeriod} to ${r.endPeriod}`))];
    if (select) {
        select.innerHTML = `<option value="">All Periods</option>` +
            periods.map(p => `<option value="${escapeHtml(p)}">${escapeHtml(p)}</option>`).join('');
        if (periods.includes(prior)) select.value = prior;
    }

    const filtered = (select && select.value)
        ? records.filter(r => `${r.startPeriod} to ${r.endPeriod}` === select.value)
        : records;

    if (!el) return;
    markContainerLoaded(el);

    if (!filtered.length) {
        el.innerHTML = `
            <div class="card"><div class="card__body">
                <div class="empty-state">
                    <p class="empty-state-title">No payroll records found</p>
                    <p class="empty-state-desc">${isAdminUser ? 'Approve a timesheet first, then use &ldquo;Calculate Payroll&rdquo; to generate a pay run.' : 'Approved pay statements will appear here once processed.'}</p>
                </div>
            </div></div>
        `;
        return;
    }

    el.innerHTML = filtered.map(p => `
        <div class="card payroll-card payroll-enhanced">
            <div class="card__body">
                <div class="payroll-header">
                    <div>
                        <h4>${escapeHtml(p.employeeName || currentUser.fullName)}</h4>
                        <p class="card-subtitle">Pay Period: ${escapeHtml(p.startPeriod)} to ${escapeHtml(p.endPeriod)}</p>
                    </div>
                    ${renderStatusPill(p.status)}
                </div>
                <div class="payroll-tracking">
                    <div class="tracking-item">
                        <span class="label">Clock Ins</span>
                        <span class="value">${p.clockIns ?? 0}</span>
                    </div>
                    <div class="tracking-item">
                        <span class="label">Clock Outs</span>
                        <span class="value">${p.clockOuts ?? 0}</span>
                    </div>
                    <div class="tracking-item">
                        <span class="label">Timesheet</span>
                        ${renderStatusPill(p.timesheetStatus)}
                    </div>
                </div>
                <div class="payroll-details">
                    <div class="payroll-item">
                        <span class="label">Regular Hours</span>
                        <span class="value">${p.regularHours}h</span>
                    </div>
                    <div class="payroll-item">
                        <span class="label">Overtime</span>
                        <span class="value">${p.overtimeHours}h</span>
                    </div>
                    <div class="payroll-item">
                        <span class="label">Gross Pay</span>
                        <span class="value">${escapeHtml(formatMoney(p.grossPay, p.currency))}</span>
                    </div>
                    <div class="payroll-item payroll-net-tile">
                        <span class="label">Net Pay</span>
                        <span class="value">${escapeHtml(formatMoney(p.netPay, p.currency))}</span>
                    </div>
                </div>
                ${isAdminUser && p.status === 'PENDING' ? `
                    <div class="request-actions">
                        <button type="button" class="btn btn--primary btn--sm" onclick="approvePayroll('${escapeHtml(p.id)}')">Approve Payroll</button>
                    </div>
                ` : ''}
            </div>
        </div>
    `).join('');
}

window.approvePayroll = async function (id) {
    try {
        await apiRequest(`/payroll-records/${id}/approve`, { method: 'POST' });
        await loadPayroll();
        setNotice('Payroll approved.', true);
    } catch (err) {
        setNotice(err.message);
    }
};

async function openCalculatePayrollModal() {
    try {
        const sheets = (await apiRequest('/timesheets')).filter(s => s.status === 'APPROVED');
        if (!sheets.length) {
            setNotice('Approve a timesheet first before calculating payroll.');
            return;
        }
        openActionModal('Calculate Payroll', [
            {
                name: 'timesheetId', label: 'Approved Timesheet', type: 'select', required: true,
                options: sheets.map(s => ({ value: s.id, label: `${s.startPeriod} to ${s.endPeriod} (${s.totalRegularHours}h reg / ${s.overtimeHours}h OT)` }))
            },
            { name: 'regularRate', label: 'Regular Rate (minor units, e.g. paise/cents)', type: 'number', min: 0, value: 10000, required: true },
            { name: 'overtimeRate', label: 'Overtime Rate (minor units)', type: 'number', min: 0, value: 15000, required: true },
            { name: 'deductions', label: 'Deductions (minor units)', type: 'number', min: 0, value: 0, required: true },
            { name: 'currency', label: 'Currency (ISO 4217)', value: 'INR', required: true }
        ], async (values) => {
            await apiRequest('/payroll-records', { method: 'POST', body: values });
            await loadPayroll();
            setNotice('Payroll record calculated.', true);
        });
    } catch (err) {
        setNotice(err.message);
    }
}

// Office Calendar
async function loadCalendar() {
    const hoursEl = document.getElementById('officeHours');
    renderSkeletonRows(hoursEl, 2, 'Loading calendar');
    const data = await apiRequest('/calendar');
    const dayNames = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
    markContainerLoaded(hoursEl);
    if (hoursEl) {
        const rows = data.officeHours || [];
        hoursEl.innerHTML = rows.length
            ? rows.map(r => `
                <div class="office-hour-item">
                    <span class="day-name">${dayNames[(r.weekday || 1) - 1]}</span>
                    ${r.closed
                        ? renderStatusPill('CLOSED', 'Closed')
                        : `<span class="hours">${escapeHtml(r.opensAt)} &ndash; ${escapeHtml(r.closesAt)}</span>`}
                </div>
            `).join('')
            : '<div class="empty-state"><p class="empty-state-title">No office hours set</p><p class="empty-state-desc">Standard weekday hours will appear here once configured by Admin.</p></div>';
    }

    const holidays = (data.events || []).filter(e => e.kind === 'HOLIDAY');
    const holidaysEl = document.getElementById('companyHolidays');
    if (holidaysEl) {
        holidaysEl.innerHTML = holidays.length
            ? holidays.map(h => `
                <div class="holiday-item">
                    <div class="holiday-header">
                        <h4 class="holiday-name">${escapeHtml(h.title)}</h4>
                        ${renderStatusPill('APPROVED', 'Holiday')}
                    </div>
                    <p class="holiday-date">${escapeHtml(formatDateTime(h.startsAt))}</p>
                </div>
            `).join('')
            : '<div class="empty-state"><p class="empty-state-title">No holidays scheduled</p><p class="empty-state-desc">Upcoming company holidays will be posted here.</p></div>';
    }

    const events = (data.events || []).filter(e => e.kind === 'EVENT');
    const eventsEl = document.getElementById('specialEvents');
    if (eventsEl) {
        eventsEl.innerHTML = events.length
            ? events.map(ev => `
                <div class="event-item">
                    <div class="event-header">
                        <h4 class="event-name">${escapeHtml(ev.title)}</h4>
                        ${renderStatusPill('EVENT', 'Event')}
                    </div>
                    <p class="event-date">${escapeHtml(formatDateTime(ev.startsAt))} &ndash; ${escapeHtml(formatDateTime(ev.endsAt))}</p>
                    ${ev.location ? `<p class="card-subtitle">Location: ${escapeHtml(ev.location)}</p>` : ''}
                </div>
            `).join('')
            : '<div class="empty-state"><p class="empty-state-title">No special events</p><p class="empty-state-desc">Workshops, town halls, and company events will appear here.</p></div>';
    }
}

function openOfficeHoursModal() {
    openActionModal('Set Office Hours', [
        {
            name: 'weekday', label: 'Day of Week', type: 'select', value: '1', required: true,
            options: [
                { value: '1', label: 'Monday' }, { value: '2', label: 'Tuesday' },
                { value: '3', label: 'Wednesday' }, { value: '4', label: 'Thursday' },
                { value: '5', label: 'Friday' }, { value: '6', label: 'Saturday' },
                { value: '7', label: 'Sunday' }
            ]
        },
        { name: 'closed', label: 'Closed all day', type: 'checkbox', value: false },
        { name: 'opensAt', label: 'Opens At (HH:MM)', type: 'time', value: '09:00' },
        { name: 'closesAt', label: 'Closes At (HH:MM)', type: 'time', value: '18:00' }
    ], async (values) => {
        const body = { weekday: Number(values.weekday), closed: Boolean(values.closed) };
        if (!body.closed) {
            body.opensAt = values.opensAt;
            body.closesAt = values.closesAt;
        }
        await apiRequest('/calendar/office-hours', { method: 'POST', body });
        await loadCalendar();
        setNotice('Office hours updated.', true);
    });
}

function openCalendarEventModal() {
    openActionModal('Add Calendar Event / Holiday', [
        { name: 'title', label: 'Title', required: true },
        {
            name: 'kind', label: 'Type', type: 'select', value: 'EVENT', required: true,
            options: [{ value: 'HOLIDAY', label: 'Holiday' }, { value: 'EVENT', label: 'Special Event' }]
        },
        { name: 'startsAt', label: 'Starts At', type: 'datetime-local', required: true },
        { name: 'endsAt', label: 'Ends At', type: 'datetime-local', required: true },
        { name: 'location', label: 'Location' }
    ], async (values) => {
        await apiRequest('/calendar/events', {
            method: 'POST',
            body: {
                title: values.title,
                kind: values.kind,
                startsAt: new Date(values.startsAt).toISOString(),
                endsAt: new Date(values.endsAt).toISOString(),
                location: values.location
            }
        });
        await loadCalendar();
        setNotice('Calendar entry added.', true);
    });
}

// Training & Development
async function loadTraining() {
    const el = document.getElementById('trainingModules');
    renderSkeletonRows(el, 2, 'Loading training modules');
    const [modules, enrollments] = await Promise.all([
        apiRequest('/training-modules'),
        apiRequest('/training-enrollments')
    ]);
    if (!el) return;
    markContainerLoaded(el);

    if (!modules.length) {
        el.innerHTML = `
            <div class="card"><div class="card__body">
                <div class="empty-state">
                    <p class="empty-state-title">No training modules available</p>
                    <p class="empty-state-desc">${isHRUser ? 'Add your first module using &ldquo;Add Training Module&rdquo; above.' : 'Assigned training courses will appear here once published by HR.'}</p>
                </div>
            </div></div>
        `;
        return;
    }

    el.innerHTML = modules.map(m => {
        const mine = enrollments.find(e => e.moduleId === m.id && e.employeeId === currentUser.employeeId);
        const pendingApprovals = isHRUser ? enrollments.filter(e => e.moduleId === m.id && e.status === 'COMPLETED') : [];
        let btnLabel = 'Enroll & Start';
        if (mine?.status === 'ASSIGNED') btnLabel = 'Start Training';
        else if (mine?.status === 'IN_PROGRESS') btnLabel = 'Continue Training';
        else if (mine?.status === 'COMPLETED' || mine?.status === 'APPROVED') btnLabel = 'Review';

        return `
            <div class="card training-card">
                <div class="card__body">
                    <div class="training-header">
                        <h4>${escapeHtml(m.title)}</h4>
                        ${m.mandatory ? '<span class="training-badge">Mandatory</span>' : '<span class="badge">Optional</span>'}
                    </div>
                    ${m.description ? `<p class="card-subtitle" style="margin-bottom:12px;">${escapeHtml(m.description)}</p>` : ''}
                    <div class="cell-pills" style="margin-bottom:12px;">
                        <span class="today-pill"><span class="today-pill-label">Duration</span><strong>${Number(m.durationMinutes) || 0} min</strong></span>
                        ${mine ? renderStatusPill(mine.status, `${String(mine.status).replace(/_/g, ' ').toLowerCase()} (${mine.completionPercent}%)`) : ''}
                    </div>
                    <div class="training-progress">
                        <div class="progress-bar">
                            <div class="progress-fill" style="width: ${Number(m.completionRate) || 0}%"></div>
                        </div>
                        <p>Team completion rate: ${Number(m.completionRate) || 0}%</p>
                    </div>
                    <div class="cell-actions">
                        <button type="button" class="btn btn--primary btn--sm" onclick="openTrainingModule('${escapeHtml(m.id)}')">${btnLabel}</button>
                        ${pendingApprovals.map(e => `
                            <button type="button" class="btn btn--outline btn--sm" onclick="approveTrainingEnrollment('${escapeHtml(e.id)}')">Approve Completion</button>
                        `).join('')}
                    </div>
                </div>
            </div>
        `;
    }).join('');
}

window.openTrainingModule = async function (moduleId) {
    try {
        const [modules, enrollments] = await Promise.all([
            apiRequest('/training-modules'),
            apiRequest('/training-enrollments')
        ]);
        const mod = modules.find(m => m.id === moduleId);
        if (!mod) return;

        let mine = enrollments.find(e => e.moduleId === moduleId && e.employeeId === currentUser.employeeId);
        if (!mine) {
            mine = await apiRequest(`/training-modules/${moduleId}/enroll`, { method: 'POST' });
        }
        if (mine.status === 'ASSIGNED') {
            mine = await apiRequest(`/training-enrollments/${mine.id}/start`, { method: 'POST' });
        }

        currentTrainingModule = mod;
        currentTrainingEnrollment = mine;

        document.getElementById('trainingModalTitle').textContent = mod.title;
        document.getElementById('trainingModalContent').innerHTML = `
            <p>${escapeHtml(mod.description || 'No description provided.')}</p>
            <p><strong>Duration:</strong> ${Number(mod.durationMinutes) || 0} minutes</p>
            <p><strong>Status:</strong> ${renderStatusPill(mine.status)}</p>
        `;
        const pct = Number(mine.completionPercent) || 0;
        document.getElementById('trainingProgress').style.width = pct + '%';
        document.getElementById('progressText').textContent = pct + '%';

        const completeBtn = document.getElementById('completeTrainingBtn');
        if (completeBtn) completeBtn.classList.toggle('hidden', mine.status !== 'IN_PROGRESS');

        openModalElement(document.getElementById('trainingModal'));
        await loadTraining();
    } catch (err) {
        setNotice(err.message);
    }
};

async function completeActiveTraining() {
    if (!currentTrainingEnrollment) return;
    try {
        await apiRequest(`/training-enrollments/${currentTrainingEnrollment.id}/complete`, { method: 'POST' });
        closeModal();
        await loadTraining();
        setNotice('Training module marked complete.', true);
    } catch (err) {
        setNotice(err.message);
    }
}

window.approveTrainingEnrollment = async function (enrollmentId) {
    try {
        await apiRequest(`/training-enrollments/${enrollmentId}/approve`, { method: 'POST' });
        await loadTraining();
        setNotice('Training completion approved.', true);
    } catch (err) {
        setNotice(err.message);
    }
};

function openAddTrainingModal() {
    openActionModal('Add Training Module', [
        { name: 'title', label: 'Module Title', required: true },
        { name: 'description', label: 'Description', type: 'textarea' },
        { name: 'durationMinutes', label: 'Duration (minutes)', type: 'number', min: 1, value: 30, required: true },
        { name: 'mandatory', label: 'Mandatory', type: 'checkbox', value: true }
    ], async (values) => {
        await apiRequest('/training-modules', { method: 'POST', body: values });
        await loadTraining();
        setNotice('Training module created.', true);
    });
}

// Meetings
async function loadMeetings() {
    const el = document.getElementById('meetingsList');
    renderSkeletonRows(el, 2, 'Loading meetings');
    const meetings = await apiRequest('/meetings');
    if (!el) return;
    markContainerLoaded(el);

    if (!meetings.length) {
        el.innerHTML = `
            <div class="card"><div class="card__body">
                <div class="empty-state">
                    <p class="empty-state-title">No meetings scheduled</p>
                    <p class="empty-state-desc">${isHRUser ? 'Click &ldquo;Schedule Meeting&rdquo; above to invite team members.' : 'Invited sessions and join links will appear here once scheduled.'}</p>
                </div>
            </div></div>
        `;
        return;
    }

    el.innerHTML = `
        <div class="card"><div class="card__body">
            <div class="meetings-timeline">
                ${meetings.map(m => {
                    const names = (m.attendees || []).map(a => a.fullName).join(', ') || '—';
                    const dt = new Date(m.startsAt);
                    const valid = !Number.isNaN(dt.getTime());
                    const month = valid ? dt.toLocaleDateString('en-US', { month: 'short' }) : '—';
                    const day = valid ? String(dt.getDate()) : '—';
                    return `
                        <div class="timeline-meeting">
                            <div class="timeline-meeting-left">
                                <div class="timeline-date-chip" aria-hidden="true">
                                    <span class="timeline-date-month">${escapeHtml(month)}</span>
                                    <span class="timeline-date-day">${escapeHtml(day)}</span>
                                </div>
                                <div class="timeline-meeting-info">
                                    <h4>${escapeHtml(m.title)}</h4>
                                    <span class="timeline-meeting-meta">${escapeHtml(formatDateTime(m.startsAt))} &middot; ${Number(m.durationMinutes) || 0} min</span>
                                    <span class="timeline-meeting-meta">Attendees: ${escapeHtml(names)}</span>
                                </div>
                            </div>
                            <button type="button" class="btn btn--primary btn--sm" onclick="joinMeeting('${escapeHtml(m.id)}')">Join Meeting</button>
                        </div>
                    `;
                }).join('')}
            </div>
        </div></div>
    `;
}

window.joinMeeting = async function (meetingId) {
    try {
        const res = await apiRequest(`/meetings/${meetingId}/join`);
        if (res && res.joinUrl && res.joinUrl.startsWith('https://')) {
            window.open(res.joinUrl, '_blank', 'noopener,noreferrer');
        }
    } catch (err) {
        setNotice(err.message);
    }
};

async function openScheduleMeetingModal() {
    try {
        const employees = await apiRequest('/employees');
        openActionModal('Schedule Meeting', [
            { name: 'title', label: 'Meeting Title', required: true },
            { name: 'startsAt', label: 'Start Time', type: 'datetime-local', required: true },
            { name: 'durationMinutes', label: 'Duration (minutes)', type: 'number', min: 1, max: 1440, value: 30, required: true },
            { name: 'joinUrl', label: 'HTTPS Join URL', type: 'url', placeholder: 'https://meet.example.com/room', required: true },
            {
                name: 'attendeeIds', label: 'Attendees (hold Ctrl/Cmd for multiple)', type: 'select', multiple: true, required: true,
                options: employees.map(e => ({ value: e.id, label: `${e.fullName} (${e.email})` }))
            }
        ], async (values) => {
            await apiRequest('/meetings', {
                method: 'POST',
                body: {
                    title: values.title,
                    startsAt: new Date(values.startsAt).toISOString(),
                    durationMinutes: values.durationMinutes,
                    joinUrl: values.joinUrl,
                    attendeeIds: values.attendeeIds
                }
            });
            await loadMeetings();
            setNotice('Meeting scheduled.', true);
        });
    } catch (err) {
        setNotice(err.message);
    }
}

// Recruitment (HR Admin)
async function loadRecruitment() {
    if (!isHRUser) return;
    const container = document.getElementById('recruitmentContent');
    renderSkeletonRows(container, 2, 'Loading recruitment pipeline');
    const [jobs, applications] = await Promise.all([
        apiRequest('/job-postings'),
        apiRequest('/applications')
    ]);
    if (!container) return;
    markContainerLoaded(container);

    const inReview = applications.filter(a => a.stage === 'IN_REVIEW').length;
    const interviews = applications.filter(a => a.stage === 'INTERVIEW').length;

    container.innerHTML = `
        <div class="card">
            <div class="card__body">
                <h3>Job Postings</h3>
                <div class="job-listings">
                    ${jobs.length ? jobs.map(j => `
                        <div class="job-item">
                            <div class="goal-header">
                                <h4>${escapeHtml(j.title)}</h4>
                                ${renderStatusPill(j.status)}
                            </div>
                            <p>Applications: ${j.applicationCount ?? 0}${j.publishedAt ? ' &middot; Published ' + escapeHtml(formatShortDate(j.publishedAt)) : ''}</p>
                            ${(j.status === 'DRAFT' || j.status === 'PUBLISHED') ? `
                                <div class="cell-actions" style="margin-top: 12px;">
                                    ${j.status === 'DRAFT' ? `<button type="button" class="btn btn--primary btn--sm" onclick="changeJobStatus('${escapeHtml(j.id)}', 'publish')">Publish</button>` : ''}
                                    ${j.status === 'PUBLISHED' ? `<button type="button" class="btn btn--secondary btn--sm" onclick="changeJobStatus('${escapeHtml(j.id)}', 'close')">Close</button>` : ''}
                                </div>
                            ` : ''}
                        </div>
                    `).join('') : '<div class="empty-state"><p class="empty-state-title">No job postings yet</p><p class="empty-state-desc">Create an opening using &ldquo;Post New Job&rdquo; above.</p></div>'}
                </div>
            </div>
        </div>
        <div class="card">
            <div class="card__body">
                <h3>Recruitment Pipeline</h3>
                <div class="pipeline-stats">
                    <div class="stat-item">
                        <span class="stat-number">${applications.length}</span>
                        <span class="stat-label">Total Applications</span>
                    </div>
                    <div class="stat-item">
                        <span class="stat-number">${inReview}</span>
                        <span class="stat-label">In Review</span>
                    </div>
                    <div class="stat-item">
                        <span class="stat-number">${interviews}</span>
                        <span class="stat-label">Interviews</span>
                    </div>
                </div>
                <div style="margin-top: 20px;">
                    ${applications.length ? `
                        <div class="table-wrap">
                            <table class="data-table">
                                <thead>
                                    <tr>
                                        <th>Candidate</th>
                                        <th>Opening</th>
                                        <th>Stage</th>
                                        <th>Action</th>
                                    </tr>
                                </thead>
                                <tbody>
                                    ${applications.map(a => {
                                        const job = jobs.find(j => j.id === a.jobId);
                                        const locked = a.stage === 'HIRED' || a.stage === 'REJECTED';
                                        return `
                                            <tr>
                                                <td data-label="Candidate">
                                                    <div class="cell-stack">
                                                        <span class="cell-primary">${escapeHtml(a.candidateName)}</span>
                                                        <span class="cell-secondary">${escapeHtml(a.email)}</span>
                                                    </div>
                                                </td>
                                                <td data-label="Opening"><span class="cell-secondary">${escapeHtml(job ? job.title : a.jobId)}</span></td>
                                                <td data-label="Stage">${renderStatusPill(a.stage)}</td>
                                                <td data-label="Action">
                                                    <div class="cell-actions">
                                                        ${locked ? '<span class="cell-secondary">Closed</span>' : `
                                                            <select class="form-control" aria-label="Move stage for ${escapeHtml(a.candidateName)}" onchange="updateApplicationStage('${escapeHtml(a.id)}', this.value)">
                                                                <option value="">Move stage...</option>
                                                                <option value="IN_REVIEW">In Review</option>
                                                                <option value="INTERVIEW">Interview</option>
                                                                <option value="OFFERED">Offered</option>
                                                                <option value="HIRED">Hired</option>
                                                                <option value="REJECTED">Rejected</option>
                                                            </select>
                                                        `}
                                                    </div>
                                                </td>
                                            </tr>
                                        `;
                                    }).join('')}
                                </tbody>
                            </table>
                        </div>
                    ` : '<div class="empty-state"><p class="empty-state-title">No candidate applications yet</p><p class="empty-state-desc">Publish a job posting and use &ldquo;Add Application&rdquo; to track candidates.</p></div>'}
                </div>
            </div>
        </div>
    `;
}

window.changeJobStatus = async function (jobId, action) {
    try {
        await apiRequest(`/job-postings/${jobId}/${action}`, { method: 'POST' });
        await loadRecruitment();
        setNotice(`Job posting ${action === 'publish' ? 'published' : 'closed'}.`, true);
    } catch (err) {
        setNotice(err.message);
    }
};

window.updateApplicationStage = async function (appId, stage) {
    if (!stage) return;
    try {
        await apiRequest(`/applications/${appId}`, { method: 'PATCH', body: { stage } });
        await loadRecruitment();
        setNotice(`Application moved to ${stage}.`, true);
    } catch (err) {
        setNotice(err.message);
    }
};

function openPostJobModal() {
    openActionModal('Post New Job', [
        { name: 'title', label: 'Job Title', required: true },
        { name: 'description', label: 'Description', type: 'textarea' },
        {
            name: 'status', label: 'Initial Status', type: 'select', value: 'PUBLISHED', required: true,
            options: [{ value: 'PUBLISHED', label: 'Published' }, { value: 'DRAFT', label: 'Draft' }]
        }
    ], async (values) => {
        await apiRequest('/job-postings', { method: 'POST', body: values });
        await loadRecruitment();
        setNotice('Job posting created.', true);
    });
}

async function openAddApplicationModal() {
    try {
        const jobs = (await apiRequest('/job-postings')).filter(j => j.status === 'PUBLISHED');
        if (!jobs.length) {
            setNotice('Publish a job posting first before adding an application.');
            return;
        }
        openActionModal('Add Candidate Application', [
            {
                name: 'jobId', label: 'Job Posting', type: 'select', required: true,
                options: jobs.map(j => ({ value: j.id, label: j.title }))
            },
            { name: 'candidateName', label: 'Candidate Name', required: true },
            { name: 'email', label: 'Candidate Email', type: 'email', required: true }
        ], async (values) => {
            await apiRequest('/applications', { method: 'POST', body: values });
            await loadRecruitment();
            setNotice('Application added.', true);
        });
    } catch (err) {
        setNotice(err.message);
    }
}

function closeModal() {
    let wasOpen = false;
    document.querySelectorAll('.modal').forEach(modal => {
        if (!modal.classList.contains('hidden')) {
            wasOpen = true;
            modal.classList.add('hidden');
        }
    });
    actionModalHandler = null;
    if (wasOpen && lastFocusedBeforeModal && typeof lastFocusedBeforeModal.focus === 'function' && document.contains(lastFocusedBeforeModal)) {
        lastFocusedBeforeModal.focus();
    }
    lastFocusedBeforeModal = null;
}
