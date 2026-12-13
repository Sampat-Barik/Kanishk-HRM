-- =============================================================================
-- Kanishk HRM — Non-Destructive Migration: Week-Off Exchange Workflow
-- Date: 2026-12-13
-- Review before executing manually in Supabase SQL Editor.
-- DO NOT run automatically against production.
--
-- Keeps week-off exchange requests completely distinct from ordinary hr_leave
-- records and never alters attendance, leave balances, or payroll tables.
-- =============================================================================

begin;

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

create index if not exists idx_hr_week_off_exchange_employee
    on public.hr_week_off_exchange(employee_id);

create index if not exists idx_hr_week_off_exchange_status
    on public.hr_week_off_exchange(status);

create index if not exists idx_hr_week_off_exchange_dates
    on public.hr_week_off_exchange(employee_id, proposed_work_date, requested_leave_date);

-- Security hardening matching existing hr_* tables (RLS enabled, PostgREST default-deny)
alter table public.hr_week_off_exchange enable row level security;
revoke all on table public.hr_week_off_exchange from public;

do $$
begin
    if exists (select 1 from pg_roles where rolname = 'anon') then
        revoke all on table public.hr_week_off_exchange from anon;
    end if;
    if exists (select 1 from pg_roles where rolname = 'authenticated') then
        revoke all on table public.hr_week_off_exchange from authenticated;
    end if;
end $$;

commit;
