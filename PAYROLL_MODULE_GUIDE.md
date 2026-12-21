# Kanishk Services Private Limited — Payroll & Payslip Module Guide

## 1. Overview & Workbook Analysis (`PaySlip.xlsx`)

Implemented end-to-end across PostgreSQL/Supabase migration, Spring Boot 2.7 (Java 11, JDBC, Clerk RS256 RBAC), dependency-free A4 PDF generator, controlled `.xlsx` importer, and responsive vanilla HTML/CSS/JS frontend.

### Observed Workbook Structure
- **`PaySlip` sheet**: Printable single-employee payslip (`B2:E24`) with company branding, salary month header, employee metadata (`EMP ID`, `NAME`, `DOJ`, `DEPARTMENT`, `DESIGNATION`, `LOCATION`, `UAN NUMBER`, `PAN NUMBER`, `PF NUMBER`, `PAID DAYS CURRENT MONTH`, `BANK NAME`, `BANK IFSC CODE`, `ACCOUNT NUMBER`), side-by-side Earnings & Deductions, Gross totals, Net Pay, Reimbursement, Net Transfer, Indian numbering Amount in Words, and computer-generated footer.
- **`SalarySlip` sheet**: Multi-row payroll calculation sheet (`A1:AC249`) feeding `PaySlip` via `VLOOKUP`.

### Discrepancies Identified in `PaySlip.xlsx` (Reconciled in Implementation)
1. **Conflicting month labels**: `PaySlip` header reads *"October 2026"* while `SalarySlip` header reads *"January 2025"*. → Replaced by explicit `hr_payroll_period` (`pay_year`, `pay_month`, `period_code`, `period_label`).
2. **Hardcoded PF vs. formula**: Row 4 overrides Employer PF / Employee PF to `0.00` (and displays `NA` on `PaySlip`), whereas rows 5–249 use `=Basic * 0.12`. → Handled explicitly via `pf_eligible` + optional override; Employer PF is tracked separately and **never** deducted from take-home pay.
3. **Hardcoded Professional Tax**: Fixed `200.00` across rows regardless of state or zero-gross cases. → Configurable `default_professional_tax_paise` per rule version + `pt_applicable` flag + per-run override.
4. **Simplified TDS formula**: `SalarySlip` uses a fixed annual-CTC slab formula without standard deduction, Chapter VI-A, cess, surcharge, or regime selection. → **Not treated as statutory tax law.** TDS is stored from verified HR input (`tds_paise` / `default_tds_paise`).
5. **Reimbursement handling**: `NA` vs `0` text/number inconsistencies. → Normalized to exact integer paise (`>= 0`), added **only** to `Net Transfer` (never to `Gross Earnings`), with double-counting validation.
6. **Hardcoded `Stipend` / `Medical Allowance` / `DOJ` / `Location` on `PaySlip`**: → Wired dynamically from salary structure and employee payroll profile.

### Payroll Calculation Formula (Versioned Rule v1 — Exact Integer Paise)
All amounts are stored in integer **paise** (`BIGINT`, `1 INR = 100 paise`). Intermediate ratios use `BigDecimal` scale 12 and explicit `RoundingMode.HALF_UP`:

- `monthlyBasic = round((annualCtc / 12) * (basicPct / 100))` *(or explicit override)*
- `proratedBasic = round((monthlyBasic * paidDays) / standardDays)`
- `allowanceBase = prorateAllowances ? proratedBasic : monthlyBasic`
- `hra = round(allowanceBase * hraPct / 100)` *(default 40%)*
- `ta = round(allowanceBase * taPct / 100)` *(default 10%)*
- `da = round(allowanceBase * daPct / 100)` *(default 10%)*
- `overtimeAllowance = round((monthlyBasic / standardDays / standardDailyHours) * overtimeHours * overtimeMultiplier)` *(default divisor `30 * 8`, multiplier `1.0`)*
- `grossEarnings = proratedBasic + hra + ta + da + overtimeAllowance + stipend + medical + bonus + additionalEarnings`
- `employeePf = pfEligible ? round(pfBase * employeePfPct / 100) : 0` *(default 12%; optional wage ceiling)*
- `employerPf = pfEligible ? round(pfBase * employerPfPct / 100) : 0` *(informational — never deducted from take-home)*
- `totalDeductions = employeePf + professionalTax + tds + otherDeductions` *(must be ≤ grossEarnings)*
- `netPay = grossEarnings - totalDeductions`
- `netTransfer = netPay + reimbursement`

---

## 2. Database Migration Instructions

Migration file (strictly additive & idempotent — does **not** alter existing `hr_payroll`, attendance, leave, timesheet, or audit data):

```
supabase/migrations/20261222_payroll_and_payslip_module.sql
```

Also synchronized into `src/main/resources/schema.sql` (H2/local dev) and `supabase/schema.sql` (full Supabase reference schema).

### Apply Safely (Staging First, Then Production)
1. **Back up the target database** and confirm recovery point.
2. Run `supabase/migrations/20261222_payroll_and_payslip_module.sql` in **Supabase SQL Editor** (or via `psql`).
3. Verify tables created:
   - `hr_payroll_rule`
   - `hr_employee_payroll_profile`
   - `hr_salary_structure`
   - `hr_manager_assignment`
   - `hr_payroll_period`
   - `hr_payroll_run_item` (includes partial unique index `uq_hr_payroll_run_item_active` preventing duplicate active payroll per employee + period)
   - `hr_payroll_line_item`
   - `hr_payslip_snapshot` (includes `trg_hr_payslip_snapshot_immutable` trigger blocking historical mutation or deletion)
4. Verify `MANAGER` role exists in `public.hr_role`.
5. Verify RLS is enabled and `PUBLIC` / `anon` / `authenticated` have zero grants on all 8 new tables.

### Security Model & Database Role Note
- Spring Boot connects via PostgreSQL JDBC and enforces authentication (Clerk RS256 JWT) and role/object-level authorization on every endpoint.
- All new tables enable RLS with default-deny (no `anon`/`authenticated` Data API policies) so Supabase PostgREST cannot expose payroll records directly.
- Use a least-privilege database user in production where possible (remember privileged roles/owners can bypass RLS).

---

## 3. Required Environment Variables (No Secrets)

Existing backend variables remain unchanged:
- `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `DB_DRIVER` (`org.postgresql.Driver`)
- `CLERK_ISSUER`, `CLERK_AUDIENCE`, `CLERK_SECRET_KEY`
- `HRM_FRONTEND_ORIGIN`, `HRM_ZONE` (`Asia/Kolkata`), `PORT` (`8080`)

No new secret environment variables are required for Payroll or PDF generation.

---

## 4. Backend REST API Reference

All endpoints require a valid Clerk `Authorization: Bearer <token>` header. Existing `/api/payroll-records` endpoints remain preserved for backward compatibility.

| Method | Path | Allowed Roles | Purpose |
|---|---|---|---|
| `GET` / `POST` | `/api/payroll/rules` | `ADMIN`, `HR` | List / create versioned payroll calculation rules |
| `GET` | `/api/payroll/profiles` | `ADMIN`, `HR` | List employee statutory/bank profiles (masked on read) |
| `GET` / `PUT` | `/api/payroll/profiles/{employeeId}` | `ADMIN`, `HR` | Get (masked) / update statutory & bank details |
| `GET` / `POST` | `/api/payroll/salary-structures` | `ADMIN`, `HR` | List / create effective-dated CTC salary structures |
| `GET` / `POST` | `/api/payroll/manager-assignments` | `ADMIN`, `HR`, `MANAGER` (own GET) | List / assign explicit manager-to-employee scope |
| `POST` | `/api/payroll/manager-assignments/{id}/revoke` | `ADMIN`, `HR` | Revoke manager assignment |
| `GET` / `POST` | `/api/payroll/periods` | `ADMIN`, `HR`, `MANAGER` (GET) | List / create monthly payroll periods |
| `POST` | `/api/payroll/periods/{periodId}/calculate-all` | `ADMIN`, `HR` | Batch-calculate active employees with salary structures |
| `POST` | `/api/payroll/periods/{periodId}/import` | `ADMIN`, `HR` | Controlled `.xlsx` import (`confirm: false` preview, `confirm: true` write) |
| `POST` | `/api/payroll/items/calculate` | `ADMIN`, `HR` | Calculate single item (`dryRun: true` or persist DRAFT) |
| `GET` | `/api/payroll/items` | `ADMIN`, `HR`, `MANAGER` (scoped) | List items with summary KPIs (`periodId`, `departmentId`, `status`, `search`) |
| `GET` | `/api/payroll/items/{id}` | `ADMIN`, `HR`, `MANAGER` (scoped) | Detail view with line items (sensitive fields stripped for Manager) |
| `POST` | `/api/payroll/items/{id}/submit` | `ADMIN`, `HR` | Move `DRAFT` → `PENDING_REVIEW` |
| `POST` | `/api/payroll/items/{id}/manager-review` | `ADMIN`, `HR`, `MANAGER` (assigned) | Record manager review (`PENDING_REVIEW`) |
| `POST` | `/api/payroll/items/{id}/approve` | `ADMIN`, `HR` | Approve (`DRAFT` / `PENDING_REVIEW` → `APPROVED`) |
| `POST` | `/api/payroll/items/{id}/publish` | `ADMIN`, `HR` | Publish (`APPROVED` → `PUBLISHED`) & create immutable snapshot |
| `POST` | `/api/payroll/items/{id}/revise` | `ADMIN`, `HR` | Supersede `APPROVED` / `PUBLISHED` record & create next DRAFT revision |
| `GET` | `/api/payroll/my-payslips` | Any authenticated | List caller's own **published** payslips only |
| `GET` | `/api/payroll/payslips/{id}` | Owner / `ADMIN` / `HR` | View immutable published payslip snapshot |
| `GET` | `/api/payroll/payslips/{id}/pdf` | Owner / `ADMIN` / `HR` | Download A4 PDF (`Cache-Control: no-store, private`) |

---

## 5. Configuring Manager Assignments

1. Assign the `MANAGER` role to the user (via Admin `/api/admin/users/{userId}/role` or SQL `hr_user_role`).
2. In the HRM UI: **Payroll & Payslips → Manager Scopes → Assign Employee to Manager**.
3. Choose whether `canReviewPayroll` is enabled (**Yes**) or **View Only**.
4. Managers automatically see only assigned employees; PAN, UAN, PF number, bank account, annual CTC, and employer PF are stripped on the server. Managers cannot approve or publish payroll.

---

## 6. Payroll Rule Assumptions Requiring HR Confirmation

Please review and confirm with HR/Finance before publishing live payroll:
1. **Proration of allowances & PF**: Default rule v1 sets `prorate_allowances = false` to match the observed `PaySlip.xlsx` formulas (HRA/TA/DA and PF calculated on full monthly basic). Confirm whether partial-month unpaid absences should prorate HRA, TA, DA, and PF too.
2. **PF wage ceiling & applicability**: Default `pf_wage_ceiling_paise` is `null` (12% of basic when `pf_eligible = true`). Confirm whether statutory ₹15,000 wage ceiling or capped ₹1,800 contribution applies per employee category.
3. **Professional Tax (PT)**: Default ₹200/month when `pt_applicable = true`. Confirm state-wise slabs (e.g., Telangana/Maharashtra/Karnataka) and February adjustments if applicable.
4. **Overtime multiplier**: Default `1.0x` of hourly basic (`monthlyBasic / 30 / 8`). Confirm whether statutory `2.0x` or company-specific OT policy applies.
5. **Standard month divisor**: Default `30` days (matches workbook). Confirm fixed 30 days vs. actual calendar days (28/29/30/31).
6. **TDS calculation**: Always supplied via verified HR input (`tds_paise`) — confirm tax regime declarations and monthly projection process externally.
7. **Full bank account on PDF**: PDF displays **masked** account number (`XXXXXXXXXX1234`) by default for security. Confirm whether HR requires full account visibility on printed slips.

---

## 7. Remaining Deployment Steps

1. Apply `supabase/migrations/20261222_payroll_and_payslip_module.sql` to staging Supabase, verify, then apply to production.
2. Deploy the updated Spring Boot backend (Docker/Hostinger or chosen host) with Clerk & PostgreSQL env vars.
3. *(Optional if continuing GitHub Pages + Supabase Edge Function)* Port `/api/payroll/*` endpoints or point `HRM_API_BASE` at the deployed Spring Boot API (recommended so Java PDF rendering and transactional payroll locking are used directly).
4. Review and push the frontend changes (`frontend/payroll-module.js`, `frontend/index.html`, `frontend/app.js`, `frontend/style.css`, and Kanishk official logo assets).
