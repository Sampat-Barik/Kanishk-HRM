-- =============================================================================
-- Kanishk Services Private Limited — HRM Payroll & Payslip Module Migration
-- File: supabase/migrations/20261222_payroll_and_payslip_module.sql
--
-- Strictly additive & idempotent:
--   - Preserves existing public.hr_payroll (timesheet-based payroll) and all
--     existing attendance, leave, timesheet, employee, and audit records.
--   - Adds MANAGER role support, configurable versioned payroll rules,
--     restricted employee statutory/bank profiles, effective-dated CTC salary
--     structures, explicit manager-to-employee assignments, monthly payroll
--     periods, controlled-revision payroll run items, line items, and
--     immutable published payslip snapshots.
--   - Stores all monetary amounts in exact integer paise (BIGINT, INR default).
--   - Indexes every foreign key, enables Row Level Security (RLS), and revokes
--     PUBLIC / anon / authenticated Data API access (consistent with HRM model).
-- =============================================================================

begin;

-- 0. Ensure MANAGER role exists alongside ADMIN, HR, EMPLOYEE
insert into public.hr_role (id, name)
select '00000000-0000-4000-8000-000000000004'::uuid, 'MANAGER'
where not exists (select 1 from public.hr_role where name = 'MANAGER');

-- 1. Configurable, Versioned Payroll Calculation Rules
create table if not exists public.hr_payroll_rule (
    id uuid primary key,
    rule_version integer not null unique check (rule_version > 0),
    rule_name varchar(120) not null,
    company_legal_name varchar(200) not null default 'Kanishk Services Private Limited',
    standard_month_days numeric(6,2) not null default 30.00 check (standard_month_days > 0 and standard_month_days <= 31),
    standard_daily_hours numeric(6,2) not null default 8.00 check (standard_daily_hours > 0 and standard_daily_hours <= 24),
    basic_pct_of_monthly_ctc numeric(8,4) not null default 60.0000 check (basic_pct_of_monthly_ctc > 0 and basic_pct_of_monthly_ctc <= 100),
    hra_pct_of_basic numeric(8,4) not null default 40.0000 check (hra_pct_of_basic >= 0 and hra_pct_of_basic <= 200),
    ta_pct_of_basic numeric(8,4) not null default 10.0000 check (ta_pct_of_basic >= 0 and ta_pct_of_basic <= 200),
    da_pct_of_basic numeric(8,4) not null default 10.0000 check (da_pct_of_basic >= 0 and da_pct_of_basic <= 200),
    prorate_allowances boolean not null default false,
    employee_pf_pct_of_basic numeric(8,4) not null default 12.0000 check (employee_pf_pct_of_basic >= 0 and employee_pf_pct_of_basic <= 100),
    employer_pf_pct_of_basic numeric(8,4) not null default 12.0000 check (employer_pf_pct_of_basic >= 0 and employer_pf_pct_of_basic <= 100),
    pf_wage_ceiling_paise bigint check (pf_wage_ceiling_paise is null or pf_wage_ceiling_paise > 0),
    default_professional_tax_paise bigint not null default 20000 check (default_professional_tax_paise >= 0),
    overtime_multiplier numeric(6,4) not null default 1.0000 check (overtime_multiplier > 0 and overtime_multiplier <= 10),
    active boolean not null default true,
    notes varchar(2000),
    created_by uuid references public.hr_user(id),
    created_at timestamp with time zone not null default now()
);

-- 2. Sensitive Employee Statutory & Banking Profile (Restricted Access)
create table if not exists public.hr_employee_payroll_profile (
    employee_id uuid primary key references public.hr_employee(id),
    work_location varchar(160),
    pan_number varchar(32),
    uan_number varchar(32),
    pf_number varchar(64),
    bank_name varchar(160),
    ifsc_code varchar(32),
    account_number varchar(64),
    updated_by uuid references public.hr_user(id),
    updated_at timestamp with time zone not null default now()
);

-- 3. Effective-Dated Employee Salary Structures
create table if not exists public.hr_salary_structure (
    id uuid primary key,
    employee_id uuid not null references public.hr_employee(id),
    effective_from date not null,
    effective_to date,
    annual_ctc_paise bigint not null check (annual_ctc_paise >= 0),
    monthly_basic_override_paise bigint check (monthly_basic_override_paise is null or monthly_basic_override_paise >= 0),
    stipend_paise bigint not null default 0 check (stipend_paise >= 0),
    medical_allowance_paise bigint not null default 0 check (medical_allowance_paise >= 0),
    pf_eligible boolean not null default true,
    pt_applicable boolean not null default true,
    default_tds_paise bigint not null default 0 check (default_tds_paise >= 0),
    currency varchar(3) not null default 'INR',
    active boolean not null default true,
    notes varchar(1000),
    created_by uuid not null references public.hr_user(id),
    created_at timestamp with time zone not null default now(),
    unique (employee_id, effective_from),
    check (effective_to is null or effective_to >= effective_from)
);

-- 4. Explicit Manager-to-Employee Reporting Scope Assignments
create table if not exists public.hr_manager_assignment (
    id uuid primary key,
    manager_employee_id uuid not null references public.hr_employee(id),
    employee_id uuid not null references public.hr_employee(id),
    active boolean not null default true,
    can_review_payroll boolean not null default true,
    assigned_by uuid not null references public.hr_user(id),
    assigned_at timestamp with time zone not null default now(),
    revoked_at timestamp with time zone,
    unique (manager_employee_id, employee_id),
    check (manager_employee_id <> employee_id)
);

-- 5. Monthly Payroll Periods
create table if not exists public.hr_payroll_period (
    id uuid primary key,
    pay_year integer not null check (pay_year between 2000 and 2100),
    pay_month integer not null check (pay_month between 1 and 12),
    period_code varchar(7) not null unique,
    period_label varchar(64) not null,
    start_date date not null,
    end_date date not null,
    standard_days numeric(6,2) not null check (standard_days > 0 and standard_days <= 31),
    rule_id uuid not null references public.hr_payroll_rule(id),
    status varchar(20) not null check (status in ('OPEN', 'CLOSED')),
    created_by uuid not null references public.hr_user(id),
    created_at timestamp with time zone not null default now(),
    unique (pay_year, pay_month),
    check (end_date >= start_date)
);

-- 6. Employee Monthly Payroll Records with Controlled Revisions
create table if not exists public.hr_payroll_run_item (
    id uuid primary key,
    period_id uuid not null references public.hr_payroll_period(id),
    employee_id uuid not null references public.hr_employee(id),
    salary_structure_id uuid references public.hr_salary_structure(id),
    rule_id uuid not null references public.hr_payroll_rule(id),
    rule_version integer not null check (rule_version > 0),
    revision_number integer not null default 1 check (revision_number > 0),
    active_revision boolean not null default true,
    active_key varchar(80) unique,
    supersedes_item_id uuid references public.hr_payroll_run_item(id),
    revision_reason varchar(1000),
    status varchar(24) not null check (status in ('DRAFT', 'PENDING_REVIEW', 'APPROVED', 'PUBLISHED', 'SUPERSEDED')),
    annual_ctc_paise bigint not null check (annual_ctc_paise >= 0),
    monthly_basic_paise bigint not null check (monthly_basic_paise >= 0),
    standard_days numeric(6,2) not null check (standard_days > 0),
    paid_days numeric(6,2) not null check (paid_days >= 0 and paid_days <= standard_days),
    overtime_hours numeric(8,2) not null default 0 check (overtime_hours >= 0),
    prorated_basic_paise bigint not null check (prorated_basic_paise >= 0),
    hra_paise bigint not null check (hra_paise >= 0),
    ta_paise bigint not null check (ta_paise >= 0),
    da_paise bigint not null check (da_paise >= 0),
    overtime_allowance_paise bigint not null check (overtime_allowance_paise >= 0),
    stipend_paise bigint not null default 0 check (stipend_paise >= 0),
    medical_allowance_paise bigint not null default 0 check (medical_allowance_paise >= 0),
    bonus_paise bigint not null default 0 check (bonus_paise >= 0),
    additional_earnings_paise bigint not null default 0 check (additional_earnings_paise >= 0),
    gross_earnings_paise bigint not null check (gross_earnings_paise >= 0),
    pf_applicable boolean not null default true,
    employer_pf_paise bigint not null default 0 check (employer_pf_paise >= 0),
    employee_pf_paise bigint not null default 0 check (employee_pf_paise >= 0),
    professional_tax_paise bigint not null default 0 check (professional_tax_paise >= 0),
    tds_paise bigint not null default 0 check (tds_paise >= 0),
    other_deductions_paise bigint not null default 0 check (other_deductions_paise >= 0),
    total_deductions_paise bigint not null check (total_deductions_paise >= 0 and total_deductions_paise <= gross_earnings_paise),
    net_pay_paise bigint not null check (net_pay_paise >= 0 and net_pay_paise = gross_earnings_paise - total_deductions_paise),
    reimbursement_paise bigint not null default 0 check (reimbursement_paise >= 0),
    net_transfer_paise bigint not null check (net_transfer_paise >= 0 and net_transfer_paise = net_pay_paise + reimbursement_paise),
    currency varchar(3) not null default 'INR',
    inputs_json varchar(4000) not null,
    manager_reviewed_by uuid references public.hr_user(id),
    manager_reviewed_at timestamp with time zone,
    manager_review_note varchar(1000),
    approved_by uuid references public.hr_user(id),
    approved_at timestamp with time zone,
    approval_note varchar(1000),
    published_by uuid references public.hr_user(id),
    published_at timestamp with time zone,
    created_by uuid not null references public.hr_user(id),
    created_at timestamp with time zone not null default now(),
    updated_at timestamp with time zone not null default now(),
    unique (period_id, employee_id, revision_number),
    check ((active_revision and active_key is not null and status <> 'SUPERSEDED')
        or (not active_revision and active_key is null and status = 'SUPERSEDED'))
);

-- Partial unique index guaranteeing at most one active payroll record per employee + period
create unique index if not exists uq_hr_payroll_run_item_active
    on public.hr_payroll_run_item(period_id, employee_id)
    where active_revision = true;

-- 7. Payroll Earnings, Deductions, Employer Contribution, and Reimbursement Line Items
create table if not exists public.hr_payroll_line_item (
    id uuid primary key,
    run_item_id uuid not null references public.hr_payroll_run_item(id),
    category varchar(24) not null check (category in ('EARNING', 'DEDUCTION', 'EMPLOYER_CONTRIBUTION', 'REIMBURSEMENT')),
    code varchar(48) not null,
    label varchar(160) not null,
    amount_paise bigint not null check (amount_paise >= 0),
    display_value varchar(64),
    sort_order integer not null default 0
);

-- 8. Immutable Published Payslip Snapshots
create table if not exists public.hr_payslip_snapshot (
    id uuid primary key,
    run_item_id uuid not null unique references public.hr_payroll_run_item(id),
    period_id uuid not null references public.hr_payroll_period(id),
    employee_id uuid not null references public.hr_employee(id),
    period_code varchar(7) not null,
    period_label varchar(64) not null,
    revision_number integer not null check (revision_number > 0),
    is_latest boolean not null default true,
    payslip_number varchar(64) not null unique,
    company_legal_name varchar(200) not null,
    employee_code varchar(64) not null,
    employee_name varchar(180) not null,
    hire_date date not null,
    department_name varchar(120) not null,
    designation varchar(160),
    work_location varchar(160),
    pan_number varchar(32),
    pf_number varchar(64),
    uan_number varchar(32),
    bank_name varchar(160),
    ifsc_code varchar(32),
    account_number varchar(64),
    paid_days numeric(6,2) not null,
    standard_days numeric(6,2) not null,
    overtime_hours numeric(8,2) not null,
    gross_earnings_paise bigint not null check (gross_earnings_paise >= 0),
    total_deductions_paise bigint not null check (total_deductions_paise >= 0),
    employer_pf_paise bigint not null check (employer_pf_paise >= 0),
    net_pay_paise bigint not null check (net_pay_paise >= 0),
    reimbursement_paise bigint not null check (reimbursement_paise >= 0),
    net_transfer_paise bigint not null check (net_transfer_paise >= 0),
    currency varchar(3) not null default 'INR',
    amount_in_words varchar(500) not null,
    rule_version integer not null,
    snapshot_payload_json varchar(12000) not null,
    published_by uuid not null references public.hr_user(id),
    published_at timestamp with time zone not null default now()
);

-- Enforce immutability of historical snapshot fields at database level
create or replace function public.prevent_hr_payslip_snapshot_mutation()
returns trigger
language plpgsql
security invoker
as $$
begin
    if tg_op = 'DELETE' then
        raise exception 'Published payslip snapshots are immutable and cannot be deleted';
    end if;
    if new.run_item_id <> old.run_item_id
        or new.period_id <> old.period_id
        or new.employee_id <> old.employee_id
        or new.period_code <> old.period_code
        or new.revision_number <> old.revision_number
        or new.payslip_number <> old.payslip_number
        or new.employee_code <> old.employee_code
        or new.employee_name <> old.employee_name
        or new.department_name <> old.department_name
        or coalesce(new.designation, '') <> coalesce(old.designation, '')
        or coalesce(new.pan_number, '') <> coalesce(old.pan_number, '')
        or coalesce(new.uan_number, '') <> coalesce(old.uan_number, '')
        or coalesce(new.account_number, '') <> coalesce(old.account_number, '')
        or new.gross_earnings_paise <> old.gross_earnings_paise
        or new.total_deductions_paise <> old.total_deductions_paise
        or new.net_pay_paise <> old.net_pay_paise
        or new.reimbursement_paise <> old.reimbursement_paise
        or new.net_transfer_paise <> old.net_transfer_paise
        or new.snapshot_payload_json <> old.snapshot_payload_json then
        raise exception 'Published payslip snapshot historical values are immutable';
    end if;
    return new;
end;
$$;

revoke all on function public.prevent_hr_payslip_snapshot_mutation() from public;

do $$
begin
    if not exists (
        select 1 from pg_trigger
        where tgname = 'trg_hr_payslip_snapshot_immutable'
          and tgrelid = 'public.hr_payslip_snapshot'::regclass
    ) then
        create trigger trg_hr_payslip_snapshot_immutable
            before update or delete on public.hr_payslip_snapshot
            for each row execute function public.prevent_hr_payslip_snapshot_mutation();
    end if;
end $$;

-- Foreign-key and query filter indexes
create index if not exists idx_hr_payroll_rule_created_by on public.hr_payroll_rule(created_by);
create index if not exists idx_hr_emp_payroll_profile_updated_by on public.hr_employee_payroll_profile(updated_by);
create index if not exists idx_hr_salary_structure_employee on public.hr_salary_structure(employee_id, effective_from desc);
create index if not exists idx_hr_salary_structure_created_by on public.hr_salary_structure(created_by);
create index if not exists idx_hr_manager_assignment_manager on public.hr_manager_assignment(manager_employee_id, active);
create index if not exists idx_hr_manager_assignment_employee on public.hr_manager_assignment(employee_id, active);
create index if not exists idx_hr_manager_assignment_assigned_by on public.hr_manager_assignment(assigned_by);
create index if not exists idx_hr_payroll_period_rule on public.hr_payroll_period(rule_id);
create index if not exists idx_hr_payroll_period_created_by on public.hr_payroll_period(created_by);
create index if not exists idx_hr_payroll_run_item_period on public.hr_payroll_run_item(period_id, status);
create index if not exists idx_hr_payroll_run_item_employee on public.hr_payroll_run_item(employee_id, created_at desc);
create index if not exists idx_hr_payroll_run_item_structure on public.hr_payroll_run_item(salary_structure_id);
create index if not exists idx_hr_payroll_run_item_rule on public.hr_payroll_run_item(rule_id);
create index if not exists idx_hr_payroll_run_item_supersedes on public.hr_payroll_run_item(supersedes_item_id);
create index if not exists idx_hr_payroll_run_item_mgr_reviewer on public.hr_payroll_run_item(manager_reviewed_by);
create index if not exists idx_hr_payroll_run_item_approved_by on public.hr_payroll_run_item(approved_by);
create index if not exists idx_hr_payroll_run_item_published_by on public.hr_payroll_run_item(published_by);
create index if not exists idx_hr_payroll_run_item_created_by on public.hr_payroll_run_item(created_by);
create index if not exists idx_hr_payroll_line_item_run_item on public.hr_payroll_line_item(run_item_id, sort_order);
create index if not exists idx_hr_payslip_snapshot_employee on public.hr_payslip_snapshot(employee_id, is_latest, period_code desc);
create index if not exists idx_hr_payslip_snapshot_period on public.hr_payslip_snapshot(period_id);
create index if not exists idx_hr_payslip_snapshot_published_by on public.hr_payslip_snapshot(published_by);

-- Enable Row Level Security (default-deny for PostgREST Data API) and revoke public/anon/authenticated grants
do $$
declare
    tbl text;
    payroll_tables text[] := array[
        'hr_payroll_rule',
        'hr_employee_payroll_profile',
        'hr_salary_structure',
        'hr_manager_assignment',
        'hr_payroll_period',
        'hr_payroll_run_item',
        'hr_payroll_line_item',
        'hr_payslip_snapshot'
    ];
begin
    foreach tbl in array payroll_tables loop
        execute format('alter table public.%I enable row level security', tbl);
        execute format('revoke all on table public.%I from public', tbl);
        if exists (select 1 from pg_roles where rolname = 'anon') then
            execute format('revoke all on table public.%I from anon', tbl);
        end if;
        if exists (select 1 from pg_roles where rolname = 'authenticated') then
            execute format('revoke all on table public.%I from authenticated', tbl);
        end if;
    end loop;
    if exists (select 1 from pg_roles where rolname = 'anon') then
        revoke all on function public.prevent_hr_payslip_snapshot_mutation() from anon;
    end if;
    if exists (select 1 from pg_roles where rolname = 'authenticated') then
        revoke all on function public.prevent_hr_payslip_snapshot_mutation() from authenticated;
    end if;
end $$;

commit;
