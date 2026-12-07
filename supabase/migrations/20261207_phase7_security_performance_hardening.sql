-- =============================================================================
-- Kanishk Services HRM — Phase 7 Security & Performance Hardening Migration
-- Target: Supabase PostgreSQL 17 (public.hr_* tables)
-- Status: GENERATED FOR MANUAL REVIEW ONLY — DO NOT AUTO-EXECUTE
-- Safety: Strictly additive & idempotent (CREATE INDEX IF NOT EXISTS).
--         Zero destructive DDL; no tables, columns, rows, or RLS policies dropped.
--
-- Production Zero-Downtime Tip:
--   For large live tables, add CONCURRENTLY to each CREATE INDEX statement and
--   execute each statement outside a transaction block in Supabase SQL Editor.
-- =============================================================================

-- 1. Remediate Supabase Performance Advisor finding (lint 0001_unindexed_foreign_keys)
--    Covers hr_user_role_role_id_fkey for Clerk role-resolution & RBAC joins.
create index if not exists idx_hr_user_role_role_id
    on public.hr_user_role (role_id);

-- 2. Covering indexes for Individual, Comparative, Departmental & Org Analytics
--    Matches leading predicates (employee_id / department_id / date bounds) for Index-Only Scans.
create index if not exists idx_hr_session_emp_clockin_cov
    on public.hr_session (employee_id, clock_in_at)
    include (clock_out_at, location, status);

create index if not exists idx_hr_leave_emp_range_cov
    on public.hr_leave (employee_id, start_date, end_date)
    include (type, status);

create index if not exists idx_hr_sheet_emp_period_cov
    on public.hr_sheet (employee_id, start_period, end_period)
    include (total_regular_hours, overtime_hours, status);

create index if not exists idx_hr_payroll_emp_sheet_cov
    on public.hr_payroll (employee_id, timesheet_id)
    include (regular_hours, overtime_hours, regular_rate, overtime_rate, gross_pay, deductions, net_pay, currency, status);

create index if not exists idx_hr_goal_emp_due_cov
    on public.hr_goal (employee_id, due_date)
    include (progress_percent, priority);

create index if not exists idx_hr_enrollment_emp_cov
    on public.hr_enrollment (employee_id)
    include (module_id, status, completion_percent, completed_at);

create index if not exists idx_hr_employee_dept_status_loc_cov
    on public.hr_employee (department_id, employment_status, location)
    include (employee_code, full_name, position, hire_date);

create index if not exists idx_hr_employee_hire_status
    on public.hr_employee (hire_date, employment_status);

create index if not exists idx_hr_attendee_emp_meeting
    on public.hr_attendee (employee_id, meeting_id);

-- 3. Partial index for holiday calendar lookups (minimal index footprint)
create index if not exists idx_hr_calendar_holiday_range
    on public.hr_calendar (starts_at, ends_at)
    where kind = 'HOLIDAY';

-- =============================================================================
-- OPTIONAL LEAST-PRIVILEGE READ-ONLY ANALYTICS ROLE TEMPLATE (MANUAL REVIEW)
-- Uncomment and customize a strong secret password ONLY when configuring a
-- dedicated read-only datasource for the analytics module.
-- =============================================================================
-- do $$
-- begin
--     if not exists (select 1 from pg_roles where rolname = 'hrm_analytics_reader') then
--         create role hrm_analytics_reader login password '<REPLACE_WITH_STRONG_SECRET>';
--     end if;
-- end $$;
--
-- alter role hrm_analytics_reader set default_transaction_read_only = on;
-- alter role hrm_analytics_reader set statement_timeout = '10s';
-- grant usage on schema public to hrm_analytics_reader;
-- grant select on
--     public.hr_department,
--     public.hr_employee,
--     public.hr_session,
--     public.hr_sheet,
--     public.hr_leave,
--     public.hr_payroll,
--     public.hr_goal,
--     public.hr_module,
--     public.hr_enrollment,
--     public.hr_meeting,
--     public.hr_attendee,
--     public.hr_calendar,
--     public.hr_office_hours
-- to hrm_analytics_reader;
-- -- Explicitly NO access to hr_token, hr_user.password_hash, hr_audit, or write privileges.
