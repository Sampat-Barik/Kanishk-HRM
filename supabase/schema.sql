-- =============================================================================
-- Kanishk HRM - Production PostgreSQL Schema for Supabase
-- Execute in: Supabase Dashboard -> SQL Editor -> New Query -> Run
--
-- Target schema: public
-- Tables: 21 (all existing hr_* tables preserved in dependency order)
-- Safe for fresh Supabase databases and idempotent re-runs.
-- Enables Row Level Security (RLS) and revokes anon/authenticated Data API
-- privileges so HRM data is accessible only through the Spring Boot backend.
-- =============================================================================

begin;

-- 1. Identity & Organization
create table if not exists public.hr_role (
    id uuid primary key,
    name varchar(32) unique not null
);

create table if not exists public.hr_user (
    id uuid primary key,
    email varchar(254) unique not null,
    password_hash varchar(100) not null default 'CLERK_MANAGED',
    status varchar(20) not null check (status in ('ACTIVE', 'DISABLED')),
    clerk_user_id varchar(128) unique,
    display_name varchar(180),
    created_at timestamp with time zone not null default now(),
    updated_at timestamp with time zone not null default now()
);

create table if not exists public.hr_user_role (
    user_id uuid not null references public.hr_user(id),
    role_id uuid not null references public.hr_role(id),
    primary key (user_id, role_id)
);

create table if not exists public.hr_department (
    id uuid primary key,
    name varchar(120) unique not null
);

create table if not exists public.hr_employee (
    id uuid primary key,
    user_id uuid not null unique references public.hr_user(id),
    employee_code varchar(64) unique not null,
    full_name varchar(180) not null,
    department_id uuid not null references public.hr_department(id),
    employment_status varchar(32) not null check (employment_status in ('ACTIVE', 'INACTIVE', 'TERMINATED')),
    hire_date date not null,
    position varchar(160),
    phone varchar(50),
    address varchar(500),
    emergency_contact varchar(250),
    location varchar(16) not null default 'ONSITE' check (location in ('ONSITE', 'REMOTE')),
    avatar_url varchar(2000)
);

-- 2. Authentication
create table if not exists public.hr_token (
    digest varchar(64) primary key,
    user_id uuid not null references public.hr_user(id),
    expires_at timestamp with time zone not null
);

-- 3. Attendance & Timesheets
create table if not exists public.hr_sheet (
    id uuid primary key,
    employee_id uuid not null references public.hr_employee(id),
    start_period date not null,
    end_period date not null,
    total_regular_hours numeric(12,4) not null check (total_regular_hours >= 0),
    overtime_hours numeric(12,4) not null check (overtime_hours >= 0),
    status varchar(20) not null,
    check (end_period >= start_period)
);

create table if not exists public.hr_session (
    id uuid primary key,
    employee_id uuid not null references public.hr_employee(id),
    timesheet_id uuid references public.hr_sheet(id),
    clock_in_at timestamp with time zone not null,
    clock_out_at timestamp with time zone,
    location varchar(16) not null check (location in ('ONSITE', 'REMOTE')),
    status varchar(20) not null,
    check (clock_out_at is null or clock_out_at >= clock_in_at)
);

-- 4. Leave & Payroll
create table if not exists public.hr_leave (
    id uuid primary key,
    employee_id uuid not null references public.hr_employee(id),
    type varchar(80) not null,
    start_date date not null,
    end_date date not null,
    reason varchar(2000),
    status varchar(20) not null,
    submitted_at timestamp with time zone not null,
    check (end_date >= start_date)
);

create table if not exists public.hr_week_off_exchange (
    id uuid primary key,
    employee_id uuid not null references public.hr_employee(id),
    proposed_work_date date not null,
    requested_leave_date date not null,
    reason varchar(2000) not null,
    status varchar(20) not null check (status in ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    submitted_at timestamp with time zone not null,
    reviewer_id uuid references public.hr_user(id),
    decision_note varchar(2000),
    decided_at timestamp with time zone,
    cancelled_at timestamp with time zone,
    check (proposed_work_date <> requested_leave_date)
);

create table if not exists public.hr_wfh_request (
    id uuid primary key,
    employee_id uuid not null references public.hr_employee(id),
    request_type varchar(16) not null check (request_type in ('PARTIAL_DAY', 'FULL_DAY')),
    work_date date not null,
    start_time time,
    end_time time,
    reason varchar(2000) not null,
    status varchar(20) not null check (status in ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    submitted_at timestamp with time zone not null,
    reviewer_id uuid references public.hr_user(id),
    decision_note varchar(2000),
    decided_at timestamp with time zone,
    cancelled_at timestamp with time zone,
    check (
        (request_type = 'FULL_DAY' and start_time is null and end_time is null)
        or (request_type = 'PARTIAL_DAY' and start_time is not null and end_time is not null and end_time > start_time)
    )
);

create table if not exists public.hr_payroll (
    id uuid primary key,
    timesheet_id uuid not null unique references public.hr_sheet(id),
    employee_id uuid not null references public.hr_employee(id),
    regular_hours numeric(12,4) not null check (regular_hours >= 0),
    overtime_hours numeric(12,4) not null check (overtime_hours >= 0),
    regular_rate bigint not null check (regular_rate >= 0),
    overtime_rate bigint not null check (overtime_rate >= 0),
    gross_pay bigint not null check (gross_pay >= 0),
    deductions bigint not null check (deductions >= 0 and deductions <= gross_pay),
    net_pay bigint not null check (net_pay >= 0),
    currency varchar(3) not null,
    status varchar(20) not null
);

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

create unique index if not exists uq_hr_payroll_run_item_active
    on public.hr_payroll_run_item(period_id, employee_id)
    where active_revision = true;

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

-- 5. Employee Development
create table if not exists public.hr_goal (
    id uuid primary key,
    employee_id uuid not null references public.hr_employee(id),
    title varchar(200) not null,
    description varchar(2000),
    priority varchar(16) not null check (priority in ('LOW', 'MEDIUM', 'HIGH')),
    progress_percent int not null check (progress_percent between 0 and 100),
    due_date date not null
);

create table if not exists public.hr_module (
    id uuid primary key,
    title varchar(200) not null,
    description varchar(2000),
    duration_minutes int not null check (duration_minutes > 0),
    mandatory boolean not null
);

create table if not exists public.hr_enrollment (
    id uuid primary key,
    employee_id uuid not null references public.hr_employee(id),
    module_id uuid not null references public.hr_module(id),
    status varchar(24) not null,
    completion_percent int not null check (completion_percent between 0 and 100),
    completed_at timestamp with time zone,
    unique (employee_id, module_id)
);

-- 6. Meetings
create table if not exists public.hr_meeting (
    id uuid primary key,
    title varchar(200) not null,
    starts_at timestamp with time zone not null,
    duration_minutes int not null check (duration_minutes > 0),
    join_url varchar(2000) not null
);

create table if not exists public.hr_attendee (
    meeting_id uuid not null references public.hr_meeting(id),
    employee_id uuid not null references public.hr_employee(id),
    primary key (meeting_id, employee_id)
);

-- 7. Recruitment
create table if not exists public.hr_job (
    id uuid primary key,
    title varchar(200) not null,
    description varchar(2000),
    status varchar(24) not null,
    published_at timestamp with time zone
);

create table if not exists public.hr_application (
    id uuid primary key,
    job_id uuid not null references public.hr_job(id),
    candidate_name varchar(180) not null,
    email varchar(254) not null,
    stage varchar(24) not null,
    unique (job_id, email)
);

-- 8. Administration, Calendar & Auditing
create table if not exists public.hr_approval (
    id uuid primary key,
    entity_type varchar(24) not null,
    entity_id uuid not null,
    status varchar(24) not null,
    reviewer_id uuid not null references public.hr_user(id),
    actioned_at timestamp with time zone not null
);

create table if not exists public.hr_calendar (
    id uuid primary key,
    title varchar(180) not null,
    kind varchar(24) not null check (kind in ('HOLIDAY', 'EVENT')),
    starts_at timestamp with time zone not null,
    ends_at timestamp with time zone not null,
    location varchar(200),
    check (ends_at >= starts_at)
);

create table if not exists public.hr_office_hours (
    weekday integer primary key check (weekday between 1 and 7),
    closed boolean not null,
    opens_at time,
    closes_at time,
    check (
        (closed and opens_at is null and closes_at is null)
        or (not closed and opens_at is not null and closes_at is not null and closes_at > opens_at)
    )
);

create table if not exists public.hr_audit (
    id uuid primary key,
    actor_id uuid not null references public.hr_user(id),
    entity_type varchar(24) not null,
    entity_id uuid not null,
    action varchar(64) not null,
    created_at timestamp with time zone not null
);

-- Indexes for foreign keys and frequent query filters (non-redundant with PK/UNIQUE)
create index if not exists idx_hr_employee_department on public.hr_employee(department_id);
create index if not exists idx_hr_employee_status on public.hr_employee(employment_status);
create index if not exists idx_hr_token_user on public.hr_token(user_id);
create index if not exists idx_hr_session_employee on public.hr_session(employee_id);
create index if not exists idx_hr_session_timesheet on public.hr_session(timesheet_id);
create index if not exists idx_hr_sheet_employee on public.hr_sheet(employee_id);
create index if not exists idx_hr_leave_employee on public.hr_leave(employee_id);
create index if not exists idx_hr_leave_status on public.hr_leave(status);
create index if not exists idx_hr_week_off_exchange_employee on public.hr_week_off_exchange(employee_id);
create index if not exists idx_hr_week_off_exchange_status on public.hr_week_off_exchange(status);
create index if not exists idx_hr_week_off_exchange_dates on public.hr_week_off_exchange(employee_id, proposed_work_date, requested_leave_date);
create index if not exists idx_hr_wfh_request_employee on public.hr_wfh_request(employee_id, submitted_at desc);
create index if not exists idx_hr_wfh_request_status on public.hr_wfh_request(status, submitted_at desc);
create index if not exists idx_hr_wfh_request_date on public.hr_wfh_request(employee_id, work_date);
create index if not exists idx_hr_payroll_employee on public.hr_payroll(employee_id);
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
create index if not exists idx_hr_goal_employee on public.hr_goal(employee_id);
create index if not exists idx_hr_enrollment_module on public.hr_enrollment(module_id);
create index if not exists idx_hr_attendee_employee on public.hr_attendee(employee_id);
create index if not exists idx_hr_approval_reviewer on public.hr_approval(reviewer_id);
create index if not exists idx_hr_audit_actor on public.hr_audit(actor_id);
create index if not exists idx_hr_audit_created on public.hr_audit(created_at);

-- =============================================================================
-- Supabase Security Hardening
-- Enable RLS on all 21 HRM tables (default-deny for PostgREST Data API) and
-- revoke direct access from PUBLIC, anon, and authenticated roles.
-- The Spring Boot backend connects via PostgreSQL JDBC (postgres / owner role)
-- and enforces its own authentication and role-based access control.
-- =============================================================================
do $$
declare
    tbl text;
    hrm_tables text[] := array[
        'hr_role', 'hr_user', 'hr_user_role', 'hr_department', 'hr_employee',
        'hr_token', 'hr_sheet', 'hr_session', 'hr_leave', 'hr_week_off_exchange', 'hr_wfh_request', 'hr_payroll',
        'hr_payroll_rule', 'hr_employee_payroll_profile', 'hr_salary_structure', 'hr_manager_assignment',
        'hr_payroll_period', 'hr_payroll_run_item', 'hr_payroll_line_item', 'hr_payslip_snapshot',
        'hr_goal', 'hr_module', 'hr_enrollment', 'hr_meeting', 'hr_attendee',
        'hr_job', 'hr_application', 'hr_approval', 'hr_calendar',
        'hr_office_hours', 'hr_audit'
    ];
begin
    foreach tbl in array hrm_tables loop
        execute format('alter table public.%I enable row level security', tbl);
        execute format('revoke all on table public.%I from public', tbl);
        if exists (select 1 from pg_roles where rolname = 'anon') then
            execute format('revoke all on table public.%I from anon', tbl);
        end if;
        if exists (select 1 from pg_roles where rolname = 'authenticated') then
            execute format('revoke all on table public.%I from authenticated', tbl);
        end if;
    end loop;
end $$;

commit;
 