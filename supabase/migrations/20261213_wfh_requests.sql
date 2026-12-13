-- Kanishk HRM — Non-Destructive Migration: Partial-Day & Full-Day WFH Requests
-- Review manually before applying in Supabase SQL Editor (staging first, then production).
-- Strictly additive: does not alter hr_session, hr_leave, hr_sheet, or hr_payroll.

begin;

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

create index if not exists idx_hr_wfh_request_employee
    on public.hr_wfh_request(employee_id, submitted_at desc);

create index if not exists idx_hr_wfh_request_status
    on public.hr_wfh_request(status, submitted_at desc);

create index if not exists idx_hr_wfh_request_date
    on public.hr_wfh_request(employee_id, work_date);

alter table public.hr_wfh_request enable row level security;
revoke all on table public.hr_wfh_request from public;

do $$
begin
    if exists (select 1 from pg_roles where rolname = 'anon') then
        revoke all on table public.hr_wfh_request from anon;
    end if;
    if exists (select 1 from pg_roles where rolname = 'authenticated') then
        revoke all on table public.hr_wfh_request from authenticated;
    end if;
end $$;

commit;
