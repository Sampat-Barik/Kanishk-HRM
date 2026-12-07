# Kanishk Services HRM — Frontend Visual Overhaul (Phase 1 Inventory & Verification)

## 1. Rollback Checkpoint

- **Git Tag Created Prior to Any Frontend Edits:** `checkpoint/pre-ui-overhaul-2026-12-07` (points to clean baseline commit `4a72396` on `main`).
- **Rollback Command:** `git checkout checkpoint/pre-ui-overhaul-2026-12-07 -- frontend/`

---

## 2. Repository & Architecture Inventory

### Frontend Stack & Packaging
- **Framework:** Pure HTML5, CSS3 Custom Properties, and Vanilla JavaScript (zero third-party CSS frameworks, zero build-bundler lock-in).
- **Packaging:** Spring Boot Maven resources (`pom.xml` lines 19–20) automatically bundle `frontend/` and `integration/hrm-client.mjs` into `target/classes/static/hrm`.
- **Authentication:** Clerk Browser SDK (`@clerk/clerk-js@6`) loaded dynamically using `window.CLERK_PUBLISHABLE_KEY` (`frontend/config.js`), authenticating every REST request with a live Clerk RS256 Bearer JWT.
- **API Integration:** All API requests target `window.HRM_API_BASE` (`/api` on port `8080`, or Supabase Edge Function `/functions/v1/api` otherwise) with zero hardcoded employee records.
- **Theme Persistence:** Existing `localStorage['kanishk_hrm_theme']` + `<html data-color-scheme="dark">` contract preserved across Login Screen, Profile Menu, and Settings toggle (`#darkModeToggle`).

### Application Routes / SPA Sections (11 Real Modules)
| Index | `data-section` | Group | Role Scope | Primary Placement |
| :--- | :--- | :--- | :--- | :--- |
| `01` | `dashboard` | Workspace | All | Top Nav Pill (`Overview`) + Mobile Drawer |
| `02` | `employees` | People & Operations | HR / Admin (`.hr-only`) | Top Nav Pill (`Employees`) + Mobile Drawer |
| `03` | `timetracking` | Workspace | All | Top Nav Pill (`Time`) + Mobile Drawer |
| `04` | `timesheet` | Workspace | All | Top Nav Pill (`Timesheets`) + Mobile Drawer |
| `05` | `leave` | People & Operations | All | Top Nav Pill (`Leave`) + Mobile Drawer |
| `06` | `payroll` | People & Operations | All (calc: `.admin-only`) | Top Nav Pill (`Payroll`) + Mobile Drawer |
| `07` | `calendar` | Organization | All (edit: `.hr-only`) | Top Nav `More` Dropdown + Mobile Drawer |
| `08` | `training` | Organization | All (add: `.hr-only`) | Top Nav `More` Dropdown + Mobile Drawer |
| `09` | `meetings` | Organization | All (schedule: `.hr-only`) | Top Nav `More` Dropdown + Mobile Drawer |
| `10` | `recruitment` | People & Operations | HR / Admin (`.hr-only`) | Top Nav `More` Dropdown + Mobile Drawer |
| `11` | `settings` | Account | All | Header Utility Icon + Profile Menu + Mobile Drawer |

---

## 3. Centralized Design Token & Typography System (`frontend/tokens.css`)

### Exact Surface, Text, Border & Accent Palette
| Token | Light Mode | Dark Mode | Purpose |
| :--- | :--- | :--- | :--- |
| `--bg-app` | `#F0F0EE` | `#141413` | Soft warm off-white outer canvas |
| `--bg-card` | `#FAFAF9` | `#1C1C1B` | Primary card and editorial surface |
| `--bg-elevated` | `#FFFFFF` | `#222220` | Elevated panels, modals, popovers, inputs |
| `--text-primary` | `#111111` | `#F4F4F2` | High-contrast primary ink |
| `--text-secondary` | `#737373` | `#A6A6A2` | Body secondary text and subtitles |
| `--text-muted` | `#A3A3A3` | `#787874` | Axis micro-labels and separators |
| `--border-default` | `#E3E3E3` | `#2E2E2B` | Subtle `1px` component borders |
| `--accent-blue` | `#2563EB` | `#60A5FA` | Primary data/interactive blue |
| `--accent-green` | `#16A34A` | `#4ADE80` | Positive growth and active status |
| `--accent-pink` | `#EC4899` | `#F472B6` | Secondary chart highlight |
| `--accent-editorial` | `#C56A24` | `#E08A48` | Selective editorial warm accent |
| `--accent-warm-brown` | `#784019` | `#C48A5A` | Editorial typographic & metadata accent |

### Typography Scale (2 Font Families Max)
- **Primary Sans:** `Inter` (weights `400`, `500`, `600`) with system sans fallback.
- **Selective Editorial Serif:** `Instrument Serif` (italic accent on the authentication hero).
- **Scale:** Page Display `clamp(2.125rem, 3.2vw, 3rem)` (`34–48px`, weight `400`, tracking `-0.035em`), Hero Display `clamp(2.5rem, 4.4vw, 3.5rem)` (`40–56px`), Metric Display `clamp(2.25rem, 3.4vw, 3.5rem)` (`tabular-nums`), Section Headings `22–28px`, Card Headings `18–20px`, Body `14–16px`, Metadata `12–13px`.

### Radii, Spacing & Motion
- **Grid:** 4px/8px spacing tokens (`--space-4` through `--space-64`).
- **Radii:** `--radius-control: 8px`, `--radius-input: 10px`, `--radius-button: 10px`, `--radius-card: 20px`, `--radius-panel: 24px`, `--radius-full: 9999px`.
- **Motion:** `150ms` / `220ms` / `260ms` / `300ms` with `cubic-bezier(0.16, 1, 0.3, 1)` and full `@media (prefers-reduced-motion: reduce)` handling.

---

## 4. Shared UI Components & Shell Overhaul

### Application Shell
- **Editorial Authentication View (`#loginScreen`):** Two-column architectural hairline layout with brand lockup, theme toggle (`#loginThemeToggle`), editorial platform capability grid, elevated `#FFFFFF` sign-in card preserving `#loginForm`, `#email`, `#password`, `#loginSubmitBtn`, `#loginError`, and accessible SVG password visibility toggle (`#togglePasswordBtn`).
- **Desktop Top Navigation Bar (`.app-header`):** Custom geometric SVG Kanishk mark left, balanced centered pill nav with `#111111` active pill + `More` dropdown (`#moreNavTrigger` / `#moreNavMenu`), and right utility cluster:
  - **Global Command Search (`#globalSearchBtn` / `Ctrl+K`):** Filters role-permitted modules & actions with keyboard arrow navigation.
  - **Live Workspace Notifications (`#notificationsBtn` / `#notificationsPopover`):** Displays live approval queue items, upcoming meetings, and active clock-in status with direct module navigation (zero mock data).
  - **Settings Shortcut (`#headerSettingsBtn`):** Preserved direct navigation.
  - **Profile Dropdown (`#profileMenuBtn` / `#profileMenuPopover`):** Displays live signed-in identity, Edit Profile (`#headerProfileBtn`), synced Dark Mode toggle (`#profileMenuThemeBtn`), Settings, and Clerk Sign Out (`#headerLogoutBtn`).
- **Responsive Mobile Drawer (`#sidebar`):** Activated cleanly below `1024px` (`@media (max-width: 1023px)`), preserving all 11 sections, keyboard focus return, and `Escape` close.
- **Contextual Breadcrumbs & Editorial Index (`.breadcrumbs-bar`):** Auto-synced on every `showSection()` call (`Kanishk HRM / <Group> / <Module>` + `01 / Overview`).

### Shared Component Primitives
- **Buttons & Icon Buttons:** `.btn--primary`, `.btn--secondary`, `.btn--outline`, `.btn--ghost`, `.btn--editorial`, `.btn--danger`, `.btn--sm`, `.btn--lg`, `.icon-btn`.
- **Form & Filter Controls:** `.form-control`, `.input-with-action`, `.search-field`, `.filter-bar`, `.tabs`, `.segmented-control`.
- **Overlays & Feedback:** `.dropdown-menu`, `.popover-panel`, `[data-tooltip]`, `.modal`, `.modal--command`, `#confirmModal` (`window.showConfirmDialog`), `#uiDrawer` (`window.openUiDrawer` / `window.closeUiDrawer`), `#toastContainer` (`window.showToast` auto-synced with `#appNotice`).
- **Data Display & States:** `.data-table` (responsive card collapse on narrow viewports), `.pagination`, `.status` + `.status-dot` (non-color-only indicators), `.empty-state`, `.skeleton-card` / `.skeleton-line`, `.error-state`, `.editorial-info-card` / `.editorial-hairline-grid`.

---

## 5. Files Created & Modified

| File | Action | Summary |
| :--- | :--- | :--- |
| `frontend/tokens.css` | **Created** | Centralized Phase 1 design tokens (light + dark mode, palette, typography, spacing, radii, shadows, motion, chart palettes, backward-compatible aliases). |
| `frontend/ui-shell.js` | **Created** | Non-invasive shell interaction layer (Global Search `Ctrl+K`, live Notifications popover, Profile & More dropdowns, Breadcrumbs sync, Toast bridge, Confirmation Dialog, Slide-Over Drawer, Password & Theme toggles). |
| `frontend/index.html` | **Modified** | Linked Google Fonts (`Inter`, `Instrument Serif`), `tokens.css`, `ui-shell.js`; redesigned editorial `#loginScreen`, top navigation bar + popovers, breadcrumbs, SVG icons, and reusable modal/drawer/toast containers while preserving 100% of existing element IDs. |
| `frontend/style.css` | **Modified** | Migrated token source to `tokens.css`; removed decorative gradients and `backdrop-filter` glassmorphism; styled editorial login view, popovers, command search, breadcrumbs, tabs, segmented controls, pagination, drawers, toasts, error states, and responsive rules (`360px`–`1920px`). |
| `FRONTEND_PHASE1_INVENTORY.md` | **Created** | Phase 1 architecture inventory, design token reference, and verification log. |

**Backend / Schema / Auth Impact:** None (`git diff` confirms zero modifications to Java code, `pom.xml`, `schema.sql`, Clerk configuration, Supabase tables, or `frontend/app.js`). Advanced dashboard analytics charts were intentionally deferred to the next phase.

---

## 6. Verification Summary

| Check | Result | Details |
| :--- | :--- | :--- |
| **JS Syntax Verification** (`node --check`) | **PASS** | `config.js`, `app.js`, and `ui-shell.js` all parsed cleanly. |
| **DOM Binding Integrity** | **PASS** | `0` missing IDs across `app.js` and `ui-shell.js` (`175` static IDs verified). |
| **CSS Brace & Token Audit** | **PASS** | `tokens.css` & `style.css` balanced (`depth: 0, min: 0`); all 12 required Phase 1 hex values verified; `0` `backdrop-filter` rules; `0` emoji characters across all frontend files. |
| **Maven Build & Test Suite** (`.\mvnw.cmd clean package`) | **PASS** | `BUILD SUCCESS` in 15.1s; `26/26` JUnit tests passed; all 7 static assets (`app.js`, `config.js`, `hrm-client.mjs`, `index.html`, `style.css`, `tokens.css`, `ui-shell.js`) packaged into `target/classes/static/hrm`. |
| **Automated Chrome Visual Inspection** | **BLOCKED (Local Chrome Debugging Off)** | Local preview server is running at `http://127.0.0.1:5500/`, but Chrome DevTools MCP could not attach because Chrome remote debugging (`DevToolsActivePort`) is not enabled on this machine. Enable `chrome://inspect/#remote-debugging` if you would like automated viewport screenshots captured. |
