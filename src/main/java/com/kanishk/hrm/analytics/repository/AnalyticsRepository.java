package com.kanishk.hrm.analytics.repository;

import com.kanishk.hrm.analytics.config.AnalyticsJdbcClient;
import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.utils.PeriodBucketingUtils;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AnalyticsRepository {

    private final JdbcTemplate db;

    public AnalyticsRepository(AnalyticsJdbcClient jdbcClient) {
        this.db = jdbcClient.jdbc();
    }

    public Optional<UUID> findEmployeeIdByUserId(UUID userId) {
        List<UUID> ids = db.query(
                "select id from hr_employee where user_id=?",
                (rs, i) -> rs.getObject(1, UUID.class),
                userId);
        return ids.stream().findFirst();
    }

    public boolean employeeExists(UUID employeeId) {
        Long c = db.queryForObject("select count(*) from hr_employee where id=?", Long.class, employeeId);
        return c != null && c > 0;
    }

    public Set<UUID> findExistingEmployeeIds(List<UUID> employeeIds) {
        if (employeeIds == null || employeeIds.isEmpty()) return Set.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        Set<UUID> existing = new HashSet<>();
        db.query("select id from hr_employee where id in (" + placeholders + ")",
                rs -> {
                    existing.add(rs.getObject("id", UUID.class));
                },
                employeeIds.toArray());
        return existing;
    }

    public boolean departmentExists(UUID departmentId) {
        Long c = db.queryForObject("select count(*) from hr_department where id=?", Long.class, departmentId);
        return c != null && c > 0;
    }

    public Map<String, Object> findEmployeeSummary(UUID employeeId) {
        List<Map<String, Object>> rows = db.query(
                "select e.id, e.employee_code, e.full_name, e.employment_status, e.hire_date, e.position, e.location,"
                        + " d.id as department_id, d.name as department_name"
                        + " from hr_employee e join hr_department d on d.id=e.department_id where e.id=?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("id", UUID.class).toString());
                    m.put("employeeCode", rs.getString("employee_code"));
                    m.put("fullName", rs.getString("full_name"));
                    m.put("employmentStatus", rs.getString("employment_status"));
                    Date hire = rs.getDate("hire_date");
                    m.put("hireDate", hire != null ? hire.toLocalDate().toString() : null);
                    m.put("position", rs.getString("position"));
                    m.put("location", rs.getString("location"));
                    m.put("departmentId", rs.getObject("department_id", UUID.class).toString());
                    m.put("departmentName", rs.getString("department_name"));
                    return m;
                },
                employeeId);
        return rows.isEmpty() ? Map.of() : rows.get(0);
    }

    public Map<UUID, String> findEmployeeNames(List<UUID> employeeIds) {
        if (employeeIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        Map<UUID, String> result = new LinkedHashMap<>();
        db.query("select id, full_name from hr_employee where id in (" + placeholders + ") order by full_name",
                rs -> {
                    result.put(rs.getObject("id", UUID.class), rs.getString("full_name"));
                },
                employeeIds.toArray());
        return result;
    }

    public String findDepartmentName(UUID departmentId) {
        List<String> names = db.query("select name from hr_department where id=?", (rs, i) -> rs.getString(1), departmentId);
        return names.isEmpty() ? "Department" : names.get(0);
    }

    public Set<Integer> findClosedWeekdays() {
        Set<Integer> closed = new HashSet<>();
        db.query("select weekday from hr_office_hours where closed = true", rs -> {
            closed.add(rs.getInt(1));
        });
        return closed;
    }

    public Set<LocalDate> findHolidayDates(OffsetDateTime from, OffsetDateTime to) {
        Set<LocalDate> holidays = new HashSet<>();
        db.query("select starts_at, ends_at from hr_calendar where kind='HOLIDAY' and starts_at < ? and ends_at >= ?",
                rs -> {
                    OffsetDateTime s = readOffsetDateTime(rs, 1);
                    OffsetDateTime e = readOffsetDateTime(rs, 2);
                    if (s != null && e != null) {
                        LocalDate cur = s.toLocalDate();
                        LocalDate end = e.toLocalDate();
                        while (!cur.isAfter(end)) {
                            holidays.add(cur);
                            cur = cur.plusDays(1);
                        }
                    }
                },
                to, from);
        return holidays;
    }

    public List<SessionRecord> findSessionsForEmployee(UUID employeeId, OffsetDateTime from, OffsetDateTime to) {
        return db.query(
                "select employee_id, clock_in_at, clock_out_at, location, status from hr_session"
                        + " where employee_id=? and clock_in_at>=? and clock_in_at<? order by clock_in_at",
                (rs, i) -> new SessionRecord(
                        rs.getObject("employee_id", UUID.class),
                        readOffsetDateTime(rs, 2),
                        readOffsetDateTime(rs, 3),
                        rs.getString("location"),
                        rs.getString("status")
                ),
                employeeId, from, to);
    }

    public List<SessionRecord> findSessionsForEmployees(List<UUID> employeeIds, OffsetDateTime from, OffsetDateTime to) {
        if (employeeIds.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>(employeeIds);
        args.add(from);
        args.add(to);
        return db.query(
                "select employee_id, clock_in_at, clock_out_at, location, status from hr_session"
                        + " where employee_id in (" + placeholders + ") and clock_in_at>=? and clock_in_at<? order by clock_in_at",
                (rs, i) -> new SessionRecord(
                        rs.getObject("employee_id", UUID.class),
                        readOffsetDateTime(rs, 2),
                        readOffsetDateTime(rs, 3),
                        rs.getString("location"),
                        rs.getString("status")
                ),
                args.toArray());
    }

    public List<SessionRecord> findSessionsForDepartment(UUID departmentId, OffsetDateTime from, OffsetDateTime to) {
        return db.query(
                "select s.employee_id, s.clock_in_at, s.clock_out_at, s.location, s.status"
                        + " from hr_session s join hr_employee e on e.id=s.employee_id"
                        + " where e.department_id=? and s.clock_in_at>=? and s.clock_in_at<? order by s.clock_in_at",
                (rs, i) -> new SessionRecord(
                        rs.getObject("employee_id", UUID.class),
                        readOffsetDateTime(rs, 2),
                        readOffsetDateTime(rs, 3),
                        rs.getString("location"),
                        rs.getString("status")
                ),
                departmentId, from, to);
    }

    public List<LeaveRecord> findLeavesForEmployee(UUID employeeId, LocalDate from, LocalDate to) {
        return db.query(
                "select employee_id, type, start_date, end_date, status from hr_leave"
                        + " where employee_id=? and start_date<=? and end_date>=? order by start_date",
                (rs, i) -> new LeaveRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getString("type"),
                        rs.getDate("start_date").toLocalDate(),
                        rs.getDate("end_date").toLocalDate(),
                        rs.getString("status")
                ),
                employeeId, to, from);
    }

    public List<LeaveRecord> findLeavesForEmployees(List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>(employeeIds);
        args.add(to);
        args.add(from);
        return db.query(
                "select employee_id, type, start_date, end_date, status from hr_leave"
                        + " where employee_id in (" + placeholders + ") and start_date<=? and end_date>=? order by start_date",
                (rs, i) -> new LeaveRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getString("type"),
                        rs.getDate("start_date").toLocalDate(),
                        rs.getDate("end_date").toLocalDate(),
                        rs.getString("status")
                ),
                args.toArray());
    }

    public List<TimesheetRecord> findTimesheetsForEmployee(UUID employeeId, LocalDate from, LocalDate to) {
        return db.query(
                "select employee_id, start_period, end_period, total_regular_hours, overtime_hours, status from hr_sheet"
                        + " where employee_id=? and start_period<=? and end_period>=? order by start_period",
                (rs, i) -> new TimesheetRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getDate("start_period").toLocalDate(),
                        rs.getDate("end_period").toLocalDate(),
                        rs.getBigDecimal("total_regular_hours"),
                        rs.getBigDecimal("overtime_hours"),
                        rs.getString("status")
                ),
                employeeId, to, from);
    }

    public List<TimesheetRecord> findTimesheetsForEmployees(List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>(employeeIds);
        args.add(to);
        args.add(from);
        return db.query(
                "select employee_id, start_period, end_period, total_regular_hours, overtime_hours, status from hr_sheet"
                        + " where employee_id in (" + placeholders + ") and start_period<=? and end_period>=? order by start_period",
                (rs, i) -> new TimesheetRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getDate("start_period").toLocalDate(),
                        rs.getDate("end_period").toLocalDate(),
                        rs.getBigDecimal("total_regular_hours"),
                        rs.getBigDecimal("overtime_hours"),
                        rs.getString("status")
                ),
                args.toArray());
    }

    public List<PayrollRecord> findPayrollForEmployee(UUID employeeId, LocalDate from, LocalDate to) {
        return db.query(
                "select p.employee_id, s.start_period, s.end_period, p.regular_hours, p.overtime_hours,"
                        + " p.regular_rate, p.overtime_rate, p.gross_pay, p.deductions, p.net_pay, p.currency, p.status"
                        + " from hr_payroll p join hr_sheet s on s.id=p.timesheet_id"
                        + " where p.employee_id=? and s.start_period<=? and s.end_period>=? order by s.start_period",
                (rs, i) -> new PayrollRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getDate("start_period").toLocalDate(),
                        rs.getDate("end_period").toLocalDate(),
                        rs.getBigDecimal("regular_hours"),
                        rs.getBigDecimal("overtime_hours"),
                        rs.getLong("regular_rate"),
                        rs.getLong("overtime_rate"),
                        rs.getLong("gross_pay"),
                        rs.getLong("deductions"),
                        rs.getLong("net_pay"),
                        rs.getString("currency"),
                        rs.getString("status")
                ),
                employeeId, to, from);
    }

    public List<PayrollRecord> findPayrollForEmployees(List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>(employeeIds);
        args.add(to);
        args.add(from);
        return db.query(
                "select p.employee_id, s.start_period, s.end_period, p.regular_hours, p.overtime_hours,"
                        + " p.regular_rate, p.overtime_rate, p.gross_pay, p.deductions, p.net_pay, p.currency, p.status"
                        + " from hr_payroll p join hr_sheet s on s.id=p.timesheet_id"
                        + " where p.employee_id in (" + placeholders + ") and s.start_period<=? and s.end_period>=? order by s.start_period",
                (rs, i) -> new PayrollRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getDate("start_period").toLocalDate(),
                        rs.getDate("end_period").toLocalDate(),
                        rs.getBigDecimal("regular_hours"),
                        rs.getBigDecimal("overtime_hours"),
                        rs.getLong("regular_rate"),
                        rs.getLong("overtime_rate"),
                        rs.getLong("gross_pay"),
                        rs.getLong("deductions"),
                        rs.getLong("net_pay"),
                        rs.getString("currency"),
                        rs.getString("status")
                ),
                args.toArray());
    }

    public List<GoalRecord> findGoalsForEmployee(UUID employeeId, LocalDate from, LocalDate to) {
        return db.query(
                "select employee_id, title, priority, progress_percent, due_date from hr_goal"
                        + " where employee_id=? and due_date>=? and due_date<=? order by due_date",
                (rs, i) -> new GoalRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("priority"),
                        rs.getInt("progress_percent"),
                        rs.getDate("due_date").toLocalDate()
                ),
                employeeId, from, to);
    }

    public List<GoalRecord> findGoalsForEmployees(List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>(employeeIds);
        args.add(from);
        args.add(to);
        return db.query(
                "select employee_id, title, priority, progress_percent, due_date from hr_goal"
                        + " where employee_id in (" + placeholders + ") and due_date>=? and due_date<=? order by due_date",
                (rs, i) -> new GoalRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("priority"),
                        rs.getInt("progress_percent"),
                        rs.getDate("due_date").toLocalDate()
                ),
                args.toArray());
    }

    public List<EnrollmentRecord> findEnrollmentsForEmployee(UUID employeeId) {
        return db.query(
                "select e.employee_id, m.title, e.status, e.completion_percent, e.completed_at"
                        + " from hr_enrollment e join hr_module m on m.id=e.module_id"
                        + " where e.employee_id=? order by m.title",
                (rs, i) -> new EnrollmentRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("status"),
                        rs.getInt("completion_percent"),
                        readOffsetDateTime(rs, 5)
                ),
                employeeId);
    }

    public List<DepartmentHeadcountRow> findDepartmentEmployeeDistribution() {
        return db.query(
                "select d.id, d.name,"
                        + " count(e.id) as total_count,"
                        + " sum(case when e.employment_status='ACTIVE' then 1 else 0 end) as active_count,"
                        + " sum(case when e.employment_status='ACTIVE' and e.location='ONSITE' then 1 else 0 end) as onsite_count,"
                        + " sum(case when e.employment_status='ACTIVE' and e.location='REMOTE' then 1 else 0 end) as remote_count"
                        + " from hr_department d left join hr_employee e on e.department_id=d.id"
                        + " group by d.id, d.name order by active_count desc, d.name asc",
                (rs, i) -> new DepartmentHeadcountRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getLong("total_count"),
                        rs.getLong("active_count"),
                        rs.getLong("onsite_count"),
                        rs.getLong("remote_count")
                ));
    }

    public List<DepartmentPayrollRow> findDepartmentPayrollExpenditure(LocalDate from, LocalDate to) {
        return db.query(
                "select d.id, d.name,"
                        + " coalesce(sum(case when s.id is not null then p.gross_pay else 0 end), 0) as total_gross,"
                        + " coalesce(sum(case when s.id is not null then p.net_pay else 0 end), 0) as total_net,"
                        + " coalesce(sum(case when s.id is not null then p.deductions else 0 end), 0) as total_deductions,"
                        + " count(s.id) as payroll_count,"
                        + " max(case when s.id is not null then p.currency else null end) as currency"
                        + " from hr_department d"
                        + " left join hr_employee e on e.department_id=d.id"
                        + " left join hr_payroll p on p.employee_id=e.id"
                        + " left join hr_sheet s on s.id=p.timesheet_id and s.start_period<=? and s.end_period>=?"
                        + " group by d.id, d.name order by total_gross desc, d.name asc",
                (rs, i) -> new DepartmentPayrollRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getLong("total_gross"),
                        rs.getLong("total_net"),
                        rs.getLong("total_deductions"),
                        rs.getLong("payroll_count"),
                        rs.getString("currency")
                ),
                to, from);
    }

    public List<EmployeeStatusRow> findAllEmployeeStatusAndHireDates() {
        return db.query(
                "select id, department_id, employment_status, hire_date, location from hr_employee order by hire_date",
                (rs, i) -> new EmployeeStatusRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("employment_status"),
                        rs.getDate("hire_date").toLocalDate(),
                        rs.getString("location")
                ));
    }

    public List<EmployeeStatusRow> findDepartmentEmployees(UUID departmentId) {
        return db.query(
                "select id, department_id, employment_status, hire_date, location from hr_employee where department_id=? order by hire_date",
                (rs, i) -> new EmployeeStatusRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("employment_status"),
                        rs.getDate("hire_date").toLocalDate(),
                        rs.getString("location")
                ),
                departmentId);
    }

    // =========================================================================
    // Parameterized SQL Aggregation Queries for Individual Employee Analytics
    // =========================================================================

    public SessionSummaryRow aggregateEmployeeSessionSummary(UUID employeeId, OffsetDateTime from, OffsetDateTime to) {
        return db.queryForObject(
                "select count(*) as total_sessions,"
                        + " coalesce(sum(case when clock_out_at is not null then 1 else 0 end), 0) as closed_sessions,"
                        + " coalesce(sum(case when clock_out_at is null then 1 else 0 end), 0) as open_sessions,"
                        + " coalesce(sum(case when location='ONSITE' then 1 else 0 end), 0) as onsite_sessions,"
                        + " coalesce(sum(case when location='REMOTE' then 1 else 0 end), 0) as remote_sessions"
                        + " from hr_session where employee_id=? and clock_in_at>=? and clock_in_at<?",
                (rs, i) -> new SessionSummaryRow(
                        rs.getInt("total_sessions"),
                        rs.getInt("closed_sessions"),
                        rs.getInt("open_sessions"),
                        rs.getInt("onsite_sessions"),
                        rs.getInt("remote_sessions")
                ),
                employeeId, from, to);
    }

    public List<LeaveTypeAggRow> aggregateEmployeeLeaveByType(UUID employeeId, LocalDate from, LocalDate to) {
        return db.query(
                "select coalesce(nullif(trim(type), ''), 'Other') as leave_type,"
                        + " upper(status) as leave_status,"
                        + " count(*) as request_count,"
                        + " coalesce(sum(cast(extract(day from (cast(least(end_date, ?) as timestamp)"
                        + " - cast(greatest(start_date, ?) as timestamp))) as bigint) + 1), 0) as overlap_days"
                        + " from hr_leave"
                        + " where employee_id=? and start_date<=? and end_date>=?"
                        + " group by coalesce(nullif(trim(type), ''), 'Other'), upper(status)"
                        + " order by leave_type asc, leave_status asc",
                (rs, i) -> new LeaveTypeAggRow(
                        rs.getString("leave_type"),
                        rs.getString("leave_status"),
                        rs.getInt("request_count"),
                        rs.getLong("overlap_days")
                ),
                to, from, employeeId, to, from);
    }

    public List<TimesheetPeriodAggRow> aggregateEmployeeTimesheetsByPeriod(
            UUID employeeId, LocalDate from, LocalDate to, AggregationInterval interval) {
        if (interval == AggregationInterval.DAY || interval == AggregationInterval.WEEK) {
            return db.query(
                    "select start_period,"
                            + " coalesce(sum(total_regular_hours), 0) as regular_hours,"
                            + " coalesce(sum(overtime_hours), 0) as overtime_hours,"
                            + " count(*) as sheet_count,"
                            + " coalesce(sum(case when upper(status)='APPROVED' then 1 else 0 end), 0) as approved_count"
                            + " from hr_sheet"
                            + " where employee_id=? and start_period<=? and end_period>=?"
                            + " group by start_period order by start_period asc",
                    (rs, i) -> new TimesheetPeriodAggRow(
                            PeriodBucketingUtils.bucketKey(rs.getDate("start_period").toLocalDate(), interval),
                            rs.getBigDecimal("regular_hours"),
                            rs.getBigDecimal("overtime_hours"),
                            rs.getInt("sheet_count"),
                            rs.getInt("approved_count")
                    ),
                    employeeId, to, from);
        }
        String periodSelect;
        String periodGroup;
        if (interval == AggregationInterval.YEAR) {
            periodSelect = "cast(extract(year from start_period) as int) as yr, 0 as part";
            periodGroup = "cast(extract(year from start_period) as int)";
        } else if (interval == AggregationInterval.QUARTER) {
            periodSelect = "cast(extract(year from start_period) as int) as yr, cast(extract(quarter from start_period) as int) as part";
            periodGroup = "cast(extract(year from start_period) as int), cast(extract(quarter from start_period) as int)";
        } else {
            periodSelect = "cast(extract(year from start_period) as int) as yr, cast(extract(month from start_period) as int) as part";
            periodGroup = "cast(extract(year from start_period) as int), cast(extract(month from start_period) as int)";
        }
        return db.query(
                "select " + periodSelect + ","
                        + " coalesce(sum(total_regular_hours), 0) as regular_hours,"
                        + " coalesce(sum(overtime_hours), 0) as overtime_hours,"
                        + " count(*) as sheet_count,"
                        + " coalesce(sum(case when upper(status)='APPROVED' then 1 else 0 end), 0) as approved_count"
                        + " from hr_sheet"
                        + " where employee_id=? and start_period<=? and end_period>=?"
                        + " group by " + periodGroup + " order by yr asc, part asc",
                (rs, i) -> new TimesheetPeriodAggRow(
                        formatPeriodKey(rs.getInt("yr"), rs.getInt("part"), interval),
                        rs.getBigDecimal("regular_hours"),
                        rs.getBigDecimal("overtime_hours"),
                        rs.getInt("sheet_count"),
                        rs.getInt("approved_count")
                ),
                employeeId, to, from);
    }

    public List<PayrollPeriodAggRow> aggregateEmployeePayrollByPeriod(
            UUID employeeId, LocalDate from, LocalDate to, AggregationInterval interval) {
        String periodSelect;
        String periodGroup;
        if (interval == AggregationInterval.YEAR) {
            periodSelect = "cast(extract(year from s.start_period) as int) as yr, 0 as part";
            periodGroup = "cast(extract(year from s.start_period) as int)";
        } else if (interval == AggregationInterval.QUARTER) {
            periodSelect = "cast(extract(year from s.start_period) as int) as yr, cast(extract(quarter from s.start_period) as int) as part";
            periodGroup = "cast(extract(year from s.start_period) as int), cast(extract(quarter from s.start_period) as int)";
        } else {
            periodSelect = "cast(extract(year from s.start_period) as int) as yr, cast(extract(month from s.start_period) as int) as part";
            periodGroup = "cast(extract(year from s.start_period) as int), cast(extract(month from s.start_period) as int)";
        }
        return db.query(
                "select " + periodSelect + ","
                        + " coalesce(sum(p.gross_pay), 0) as total_gross,"
                        + " coalesce(sum(p.net_pay), 0) as total_net,"
                        + " coalesce(sum(p.deductions), 0) as total_deductions,"
                        + " coalesce(sum(cast(round(p.regular_hours * p.regular_rate, 0) as bigint)), 0) as total_regular_pay,"
                        + " coalesce(sum(cast(round(p.overtime_hours * p.overtime_rate, 0) as bigint)), 0) as total_overtime_pay,"
                        + " count(*) as payroll_count,"
                        + " max(p.currency) as currency"
                        + " from hr_payroll p join hr_sheet s on s.id=p.timesheet_id"
                        + " where p.employee_id=? and s.start_period<=? and s.end_period>=?"
                        + " group by " + periodGroup + " order by yr asc, part asc",
                (rs, i) -> new PayrollPeriodAggRow(
                        formatPeriodKey(rs.getInt("yr"), rs.getInt("part"), interval),
                        rs.getLong("total_gross"),
                        rs.getLong("total_net"),
                        rs.getLong("total_deductions"),
                        rs.getLong("total_regular_pay"),
                        rs.getLong("total_overtime_pay"),
                        rs.getInt("payroll_count"),
                        rs.getString("currency")
                ),
                employeeId, to, from);
    }

    public PayrollComponentAggRow aggregateEmployeePayrollComponents(UUID employeeId, LocalDate from, LocalDate to) {
        return db.queryForObject(
                "select coalesce(sum(cast(round(p.regular_hours * p.regular_rate, 0) as bigint)), 0) as total_regular_pay,"
                        + " coalesce(sum(cast(round(p.overtime_hours * p.overtime_rate, 0) as bigint)), 0) as total_overtime_pay,"
                        + " coalesce(sum(p.deductions), 0) as total_deductions,"
                        + " coalesce(sum(p.gross_pay), 0) as total_gross,"
                        + " coalesce(sum(p.net_pay), 0) as total_net,"
                        + " count(*) as payroll_count,"
                        + " coalesce(sum(case when upper(p.status)='APPROVED' then 1 else 0 end), 0) as approved_count,"
                        + " max(p.currency) as currency"
                        + " from hr_payroll p join hr_sheet s on s.id=p.timesheet_id"
                        + " where p.employee_id=? and s.start_period<=? and s.end_period>=?",
                (rs, i) -> new PayrollComponentAggRow(
                        rs.getLong("total_regular_pay"),
                        rs.getLong("total_overtime_pay"),
                        rs.getLong("total_deductions"),
                        rs.getLong("total_gross"),
                        rs.getLong("total_net"),
                        rs.getInt("payroll_count"),
                        rs.getInt("approved_count"),
                        rs.getString("currency")
                ),
                employeeId, to, from);
    }

    public GoalStatsAggRow aggregateEmployeeGoalStats(UUID employeeId, LocalDate from, LocalDate to, LocalDate asOfDate) {
        return aggregateEmployeeGoalStats(employeeId, from, to, asOfDate, null);
    }

    public GoalStatsAggRow aggregateEmployeeGoalStats(
            UUID employeeId, LocalDate from, LocalDate to, LocalDate asOfDate, String optionalPriority) {
        StringBuilder sql = new StringBuilder(
                "select count(*) as total_goals,"
                        + " coalesce(sum(case when progress_percent >= 100 then 1 else 0 end), 0) as completed_goals,"
                        + " coalesce(sum(case when progress_percent > 0 and progress_percent < 100 then 1 else 0 end), 0) as in_progress_goals,"
                        + " coalesce(sum(case when progress_percent = 0 then 1 else 0 end), 0) as pending_goals,"
                        + " coalesce(sum(case when due_date < ? and progress_percent < 100 then 1 else 0 end), 0) as overdue_goals,"
                        + " coalesce(sum(case when priority = 'HIGH' then 1 else 0 end), 0) as high_priority,"
                        + " coalesce(sum(case when priority = 'MEDIUM' then 1 else 0 end), 0) as medium_priority,"
                        + " coalesce(sum(case when priority = 'LOW' then 1 else 0 end), 0) as low_priority,"
                        + " avg(cast(progress_percent as double precision)) as avg_progress"
                        + " from hr_goal"
                        + " where employee_id=? and due_date>=? and due_date<=?");
        List<Object> args = new ArrayList<>();
        args.add(asOfDate);
        args.add(employeeId);
        args.add(from);
        args.add(to);
        if (optionalPriority != null && !optionalPriority.isBlank()) {
            sql.append(" and priority=?");
            args.add(optionalPriority);
        }
        return db.queryForObject(sql.toString(), (rs, i) -> {
            Number avgVal = (Number) rs.getObject("avg_progress");
            return new GoalStatsAggRow(
                    rs.getInt("total_goals"),
                    rs.getInt("completed_goals"),
                    rs.getInt("in_progress_goals"),
                    rs.getInt("pending_goals"),
                    rs.getInt("overdue_goals"),
                    rs.getInt("high_priority"),
                    rs.getInt("medium_priority"),
                    rs.getInt("low_priority"),
                    avgVal == null ? null : avgVal.doubleValue()
            );
        }, args.toArray());
    }

    public List<GoalPeriodAggRow> aggregateEmployeeGoalsByPeriod(
            UUID employeeId, LocalDate from, LocalDate to, AggregationInterval interval) {
        String periodSelect;
        String periodGroup;
        if (interval == AggregationInterval.YEAR) {
            periodSelect = "cast(extract(year from due_date) as int) as yr, 0 as part";
            periodGroup = "cast(extract(year from due_date) as int)";
        } else if (interval == AggregationInterval.QUARTER) {
            periodSelect = "cast(extract(year from due_date) as int) as yr, cast(extract(quarter from due_date) as int) as part";
            periodGroup = "cast(extract(year from due_date) as int), cast(extract(quarter from due_date) as int)";
        } else {
            periodSelect = "cast(extract(year from due_date) as int) as yr, cast(extract(month from due_date) as int) as part";
            periodGroup = "cast(extract(year from due_date) as int), cast(extract(month from due_date) as int)";
        }
        return db.query(
                "select " + periodSelect + ","
                        + " count(*) as goal_count,"
                        + " coalesce(sum(case when progress_percent >= 100 then 1 else 0 end), 0) as completed_count,"
                        + " avg(cast(progress_percent as double precision)) as avg_progress"
                        + " from hr_goal"
                        + " where employee_id=? and due_date>=? and due_date<=?"
                        + " group by " + periodGroup + " order by yr asc, part asc",
                (rs, i) -> {
                    Number avgVal = (Number) rs.getObject("avg_progress");
                    return new GoalPeriodAggRow(
                            formatPeriodKey(rs.getInt("yr"), rs.getInt("part"), interval),
                            rs.getInt("goal_count"),
                            rs.getInt("completed_count"),
                            avgVal == null ? null : avgVal.doubleValue()
                    );
                },
                employeeId, from, to);
    }

    public EnrollmentSummaryAggRow aggregateEmployeeEnrollmentSummary(UUID employeeId) {
        return db.queryForObject(
                "select count(*) as total_enrollments,"
                        + " coalesce(sum(case when upper(status) in ('COMPLETED', 'APPROVED') then 1 else 0 end), 0) as completed_enrollments,"
                        + " coalesce(sum(case when upper(status) = 'IN_PROGRESS' then 1 else 0 end), 0) as in_progress_enrollments,"
                        + " coalesce(sum(case when upper(status) = 'ASSIGNED' then 1 else 0 end), 0) as assigned_enrollments,"
                        + " avg(cast(completion_percent as double precision)) as avg_completion"
                        + " from hr_enrollment where employee_id=?",
                (rs, i) -> {
                    Number avgVal = (Number) rs.getObject("avg_completion");
                    return new EnrollmentSummaryAggRow(
                            rs.getInt("total_enrollments"),
                            rs.getInt("completed_enrollments"),
                            rs.getInt("in_progress_enrollments"),
                            rs.getInt("assigned_enrollments"),
                            avgVal == null ? null : avgVal.doubleValue()
                    );
                },
                employeeId);
    }

    private static String formatPeriodKey(int year, int part, AggregationInterval interval) {
        if (interval == AggregationInterval.YEAR) {
            return String.valueOf(year);
        }
        if (interval == AggregationInterval.QUARTER) {
            return year + "-Q" + part;
        }
        return String.format("%04d-%02d", year, part);
    }

    // =========================================================================
    // Database-Level Aggregation & Graph Queries (Comparative, Dept, Org)
    // =========================================================================

    public Map<UUID, EmployeeOvertimeAggRow> aggregateComparisonOvertimeByEmployee(
            List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>(employeeIds);
        args.add(to);
        args.add(from);
        Map<UUID, EmployeeOvertimeAggRow> result = new LinkedHashMap<>();
        db.query("select employee_id,"
                        + " coalesce(sum(overtime_hours), 0) as overtime_hours,"
                        + " coalesce(sum(total_regular_hours), 0) as regular_hours,"
                        + " count(*) as sheet_count"
                        + " from hr_sheet"
                        + " where employee_id in (" + placeholders + ") and start_period<=? and end_period>=?"
                        + " group by employee_id",
                rs -> {
                    UUID id = rs.getObject("employee_id", UUID.class);
                    result.put(id, new EmployeeOvertimeAggRow(
                            id,
                            rs.getBigDecimal("overtime_hours"),
                            rs.getBigDecimal("regular_hours"),
                            rs.getInt("sheet_count")
                    ));
                },
                args.toArray());
        return result;
    }

    public Map<UUID, EmployeeLeaveAggRow> aggregateComparisonLeavesByEmployee(
            List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(to);
        args.add(from);
        args.addAll(employeeIds);
        args.add(to);
        args.add(from);
        Map<UUID, EmployeeLeaveAggRow> result = new LinkedHashMap<>();
        db.query("select employee_id,"
                        + " count(*) as request_count,"
                        + " coalesce(sum(cast(extract(day from (cast(least(end_date, ?) as timestamp)"
                        + " - cast(greatest(start_date, ?) as timestamp))) as bigint) + 1), 0) as approved_days"
                        + " from hr_leave"
                        + " where employee_id in (" + placeholders + ") and upper(status)='APPROVED'"
                        + " and start_date<=? and end_date>=?"
                        + " group by employee_id",
                rs -> {
                    UUID id = rs.getObject("employee_id", UUID.class);
                    result.put(id, new EmployeeLeaveAggRow(
                            id, rs.getInt("request_count"), rs.getLong("approved_days")));
                },
                args.toArray());
        return result;
    }

    public Map<UUID, EmployeePayrollAggRow> aggregateComparisonPayrollByEmployee(
            List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>(employeeIds);
        args.add(to);
        args.add(from);
        Map<UUID, EmployeePayrollAggRow> result = new LinkedHashMap<>();
        db.query("select p.employee_id,"
                        + " coalesce(sum(p.gross_pay), 0) as total_gross,"
                        + " coalesce(sum(p.net_pay), 0) as total_net,"
                        + " coalesce(sum(p.deductions), 0) as total_deductions,"
                        + " count(*) as payroll_count,"
                        + " max(p.currency) as currency"
                        + " from hr_payroll p join hr_sheet s on s.id=p.timesheet_id"
                        + " where p.employee_id in (" + placeholders + ") and s.start_period<=? and s.end_period>=?"
                        + " group by p.employee_id",
                rs -> {
                    UUID id = rs.getObject("employee_id", UUID.class);
                    result.put(id, new EmployeePayrollAggRow(
                            id,
                            rs.getLong("total_gross"),
                            rs.getLong("total_net"),
                            rs.getLong("total_deductions"),
                            rs.getInt("payroll_count"),
                            rs.getString("currency")
                    ));
                },
                args.toArray());
        return result;
    }

    public Map<UUID, EmployeeGoalAggRow> aggregateComparisonGoalsByEmployee(
            List<UUID> employeeIds, LocalDate from, LocalDate to) {
        if (employeeIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(employeeIds.size(), "?"));
        List<Object> args = new ArrayList<>(employeeIds);
        args.add(from);
        args.add(to);
        Map<UUID, EmployeeGoalAggRow> result = new LinkedHashMap<>();
        db.query("select employee_id,"
                        + " count(*) as goal_count,"
                        + " coalesce(sum(case when progress_percent >= 100 then 1 else 0 end), 0) as completed_count,"
                        + " avg(cast(progress_percent as double precision)) as avg_progress"
                        + " from hr_goal"
                        + " where employee_id in (" + placeholders + ") and due_date>=? and due_date<=?"
                        + " group by employee_id",
                rs -> {
                    UUID id = rs.getObject("employee_id", UUID.class);
                    Number avg = (Number) rs.getObject("avg_progress");
                    result.put(id, new EmployeeGoalAggRow(
                            id,
                            rs.getInt("goal_count"),
                            rs.getInt("completed_count"),
                            avg == null ? null : avg.doubleValue()
                    ));
                },
                args.toArray());
        return result;
    }

    public List<DepartmentSessionRow> findAllSessionsWithDepartment(OffsetDateTime from, OffsetDateTime to) {
        return db.query(
                "select e.department_id, s.employee_id, s.clock_in_at, s.clock_out_at"
                        + " from hr_session s join hr_employee e on e.id=s.employee_id"
                        + " where s.clock_in_at>=? and s.clock_in_at<? order by s.clock_in_at",
                (rs, i) -> new DepartmentSessionRow(
                        rs.getObject("department_id", UUID.class),
                        rs.getObject("employee_id", UUID.class),
                        readOffsetDateTime(rs, 3),
                        readOffsetDateTime(rs, 4)
                ),
                from, to);
    }

    public Map<UUID, Long> aggregateDepartmentApprovedLeaveDays(LocalDate from, LocalDate to) {
        Map<UUID, Long> result = new LinkedHashMap<>();
        db.query("select e.department_id,"
                        + " coalesce(sum(cast(extract(day from (cast(least(l.end_date, ?) as timestamp)"
                        + " - cast(greatest(l.start_date, ?) as timestamp))) as bigint) + 1), 0) as approved_days"
                        + " from hr_leave l join hr_employee e on e.id=l.employee_id"
                        + " where upper(l.status)='APPROVED' and l.start_date<=? and l.end_date>=?"
                        + " group by e.department_id",
                rs -> {
                    result.put(rs.getObject("department_id", UUID.class), rs.getLong("approved_days"));
                },
                to, from, to, from);
        return result;
    }

    public List<LeaveRecord> findLeavesForDepartment(UUID departmentId, LocalDate from, LocalDate to) {
        return db.query(
                "select l.employee_id, l.type, l.start_date, l.end_date, l.status"
                        + " from hr_leave l join hr_employee e on e.id=l.employee_id"
                        + " where e.department_id=? and l.start_date<=? and l.end_date>=? order by l.start_date",
                (rs, i) -> new LeaveRecord(
                        rs.getObject("employee_id", UUID.class),
                        rs.getString("type"),
                        rs.getDate("start_date").toLocalDate(),
                        rs.getDate("end_date").toLocalDate(),
                        rs.getString("status")
                ),
                departmentId, to, from);
    }

    public List<PayrollPeriodAggRow> aggregateDepartmentPayrollByPeriod(
            UUID departmentId, LocalDate from, LocalDate to, AggregationInterval interval) {
        String periodSelect;
        String periodGroup;
        if (interval == AggregationInterval.YEAR) {
            periodSelect = "cast(extract(year from s.start_period) as int) as yr, 0 as part";
            periodGroup = "cast(extract(year from s.start_period) as int)";
        } else if (interval == AggregationInterval.QUARTER) {
            periodSelect = "cast(extract(year from s.start_period) as int) as yr, cast(extract(quarter from s.start_period) as int) as part";
            periodGroup = "cast(extract(year from s.start_period) as int), cast(extract(quarter from s.start_period) as int)";
        } else {
            periodSelect = "cast(extract(year from s.start_period) as int) as yr, cast(extract(month from s.start_period) as int) as part";
            periodGroup = "cast(extract(year from s.start_period) as int), cast(extract(month from s.start_period) as int)";
        }
        return db.query(
                "select " + periodSelect + ","
                        + " coalesce(sum(p.gross_pay), 0) as total_gross,"
                        + " coalesce(sum(p.net_pay), 0) as total_net,"
                        + " coalesce(sum(p.deductions), 0) as total_deductions,"
                        + " coalesce(sum(cast(round(p.regular_hours * p.regular_rate, 0) as bigint)), 0) as total_regular_pay,"
                        + " coalesce(sum(cast(round(p.overtime_hours * p.overtime_rate, 0) as bigint)), 0) as total_overtime_pay,"
                        + " count(*) as payroll_count,"
                        + " max(p.currency) as currency"
                        + " from hr_payroll p"
                        + " join hr_sheet s on s.id=p.timesheet_id"
                        + " join hr_employee e on e.id=p.employee_id"
                        + " where e.department_id=? and s.start_period<=? and s.end_period>=?"
                        + " group by " + periodGroup + " order by yr asc, part asc",
                (rs, i) -> new PayrollPeriodAggRow(
                        formatPeriodKey(rs.getInt("yr"), rs.getInt("part"), interval),
                        rs.getLong("total_gross"),
                        rs.getLong("total_net"),
                        rs.getLong("total_deductions"),
                        rs.getLong("total_regular_pay"),
                        rs.getLong("total_overtime_pay"),
                        rs.getInt("payroll_count"),
                        rs.getString("currency")
                ),
                departmentId, to, from);
    }

    public List<DepartmentGoalAggRow> aggregateDepartmentGoalStats(
            LocalDate from, LocalDate to, LocalDate asOfDate, UUID optionalDepartmentId) {
        StringBuilder sql = new StringBuilder(
                "select d.id as department_id, d.name as department_name,"
                        + " count(g.id) as total_goals,"
                        + " coalesce(sum(case when g.progress_percent >= 100 then 1 else 0 end), 0) as completed_goals,"
                        + " coalesce(sum(case when g.progress_percent > 0 and g.progress_percent < 100 then 1 else 0 end), 0) as in_progress_goals,"
                        + " coalesce(sum(case when g.progress_percent = 0 then 1 else 0 end), 0) as pending_goals,"
                        + " coalesce(sum(case when g.due_date < ? and g.progress_percent < 100 then 1 else 0 end), 0) as overdue_goals,"
                        + " avg(cast(g.progress_percent as double precision)) as avg_progress"
                        + " from hr_department d"
                        + " left join hr_employee e on e.department_id=d.id"
                        + " left join hr_goal g on g.employee_id=e.id and g.due_date>=? and g.due_date<=?");
        List<Object> args = new ArrayList<>();
        args.add(asOfDate);
        args.add(from);
        args.add(to);
        if (optionalDepartmentId != null) {
            sql.append(" where d.id=?");
            args.add(optionalDepartmentId);
        }
        sql.append(" group by d.id, d.name order by d.name asc");
        return db.query(sql.toString(), (rs, i) -> {
            Number avg = (Number) rs.getObject("avg_progress");
            return new DepartmentGoalAggRow(
                    rs.getObject("department_id", UUID.class),
                    rs.getString("department_name"),
                    rs.getInt("total_goals"),
                    rs.getInt("completed_goals"),
                    rs.getInt("in_progress_goals"),
                    rs.getInt("pending_goals"),
                    rs.getInt("overdue_goals"),
                    avg == null ? null : avg.doubleValue()
            );
        }, args.toArray());
    }

    public Map<UUID, DepartmentEnrollmentAggRow> aggregateDepartmentEnrollmentStats(UUID optionalDepartmentId) {
        StringBuilder sql = new StringBuilder(
                "select d.id as department_id,"
                        + " count(en.id) as total_enrollments,"
                        + " coalesce(sum(case when upper(en.status) in ('COMPLETED', 'APPROVED') then 1 else 0 end), 0) as completed_enrollments,"
                        + " avg(cast(en.completion_percent as double precision)) as avg_completion"
                        + " from hr_department d"
                        + " left join hr_employee e on e.department_id=d.id"
                        + " left join hr_enrollment en on en.employee_id=e.id");
        List<Object> args = new ArrayList<>();
        if (optionalDepartmentId != null) {
            sql.append(" where d.id=?");
            args.add(optionalDepartmentId);
        }
        sql.append(" group by d.id");
        Map<UUID, DepartmentEnrollmentAggRow> result = new LinkedHashMap<>();
        db.query(sql.toString(), rs -> {
            UUID deptId = rs.getObject("department_id", UUID.class);
            Number avg = (Number) rs.getObject("avg_completion");
            result.put(deptId, new DepartmentEnrollmentAggRow(
                    deptId,
                    rs.getInt("total_enrollments"),
                    rs.getInt("completed_enrollments"),
                    avg == null ? null : avg.doubleValue()
            ));
        }, args.toArray());
        return result;
    }

    public OrganizationSummaryRow aggregateOrganizationSummary() {
        return db.queryForObject(
                "select (select count(*) from hr_department) as total_departments,"
                        + " count(*) as total_employees,"
                        + " coalesce(sum(case when employment_status='ACTIVE' then 1 else 0 end), 0) as active_employees,"
                        + " coalesce(sum(case when employment_status='INACTIVE' then 1 else 0 end), 0) as inactive_employees,"
                        + " coalesce(sum(case when employment_status='TERMINATED' then 1 else 0 end), 0) as terminated_employees,"
                        + " coalesce(sum(case when employment_status='ACTIVE' and location='ONSITE' then 1 else 0 end), 0) as onsite_active,"
                        + " coalesce(sum(case when employment_status='ACTIVE' and location='REMOTE' then 1 else 0 end), 0) as remote_active"
                        + " from hr_employee",
                (rs, i) -> new OrganizationSummaryRow(
                        rs.getLong("total_departments"),
                        rs.getLong("total_employees"),
                        rs.getLong("active_employees"),
                        rs.getLong("inactive_employees"),
                        rs.getLong("terminated_employees"),
                        rs.getLong("onsite_active"),
                        rs.getLong("remote_active")
                ));
    }

    public HireBaselineRow aggregateEmployeeHiresBefore(LocalDate beforeDate) {
        return db.queryForObject(
                "select count(*) as total_count,"
                        + " coalesce(sum(case when employment_status='ACTIVE' then 1 else 0 end), 0) as active_count,"
                        + " coalesce(sum(case when employment_status<>'ACTIVE' then 1 else 0 end), 0) as attrited_count"
                        + " from hr_employee where hire_date < ?",
                (rs, i) -> new HireBaselineRow(
                        rs.getLong("total_count"),
                        rs.getLong("active_count"),
                        rs.getLong("attrited_count")
                ),
                beforeDate);
    }

    public List<HirePeriodAggRow> aggregateEmployeeHiresByPeriod(
            LocalDate from, LocalDate to, AggregationInterval interval) {
        String periodSelect;
        String periodGroup;
        if (interval == AggregationInterval.YEAR) {
            periodSelect = "cast(extract(year from hire_date) as int) as yr, 0 as part";
            periodGroup = "cast(extract(year from hire_date) as int)";
        } else if (interval == AggregationInterval.QUARTER) {
            periodSelect = "cast(extract(year from hire_date) as int) as yr, cast(extract(quarter from hire_date) as int) as part";
            periodGroup = "cast(extract(year from hire_date) as int), cast(extract(quarter from hire_date) as int)";
        } else {
            periodSelect = "cast(extract(year from hire_date) as int) as yr, cast(extract(month from hire_date) as int) as part";
            periodGroup = "cast(extract(year from hire_date) as int), cast(extract(month from hire_date) as int)";
        }
        return db.query(
                "select " + periodSelect + ","
                        + " count(*) as hired_total,"
                        + " coalesce(sum(case when employment_status='ACTIVE' then 1 else 0 end), 0) as hired_active,"
                        + " coalesce(sum(case when employment_status<>'ACTIVE' then 1 else 0 end), 0) as hired_attrited"
                        + " from hr_employee"
                        + " where hire_date>=? and hire_date<=?"
                        + " group by " + periodGroup + " order by yr asc, part asc",
                (rs, i) -> new HirePeriodAggRow(
                        formatPeriodKey(rs.getInt("yr"), rs.getInt("part"), interval),
                        rs.getLong("hired_total"),
                        rs.getLong("hired_active"),
                        rs.getLong("hired_attrited")
                ),
                from, to);
    }

    /**
     * Minimal non-sensitive projection for organizational hierarchy trees and relationship graphs.
     * Deliberately excludes email, phone, address, emergency_contact, avatar_url, user_id, and payroll data.
     */
    public List<HierarchyMemberRow> findHierarchyMembers(UUID optionalDepartmentId) {
        StringBuilder sql = new StringBuilder(
                "select d.id as dept_id, d.name as dept_name,"
                        + " e.id as emp_id, e.employee_code, e.full_name, e.position, e.employment_status, e.location"
                        + " from hr_department d"
                        + " left join hr_employee e on e.department_id=d.id");
        List<Object> args = new ArrayList<>();
        if (optionalDepartmentId != null) {
            sql.append(" where d.id=?");
            args.add(optionalDepartmentId);
        }
        sql.append(" order by d.name asc, e.full_name asc");
        return db.query(sql.toString(), (rs, i) -> new HierarchyMemberRow(
                rs.getObject("dept_id", UUID.class),
                rs.getString("dept_name"),
                rs.getObject("emp_id", UUID.class),
                rs.getString("employee_code"),
                rs.getString("full_name"),
                rs.getString("position"),
                rs.getString("employment_status"),
                rs.getString("location")
        ), args.toArray());
    }

    public List<MeetingRelationRow> findVerifiedMeetingRelationships(UUID optionalDepartmentId) {
        StringBuilder sql = new StringBuilder(
                "select m.id as meeting_id, m.title as meeting_title, m.duration_minutes, a.employee_id"
                        + " from hr_attendee a"
                        + " join hr_meeting m on m.id=a.meeting_id"
                        + " join hr_employee e on e.id=a.employee_id");
        List<Object> args = new ArrayList<>();
        if (optionalDepartmentId != null) {
            sql.append(" where e.department_id=?");
            args.add(optionalDepartmentId);
        }
        sql.append(" order by m.title asc");
        return db.query(sql.toString(), (rs, i) -> new MeetingRelationRow(
                rs.getObject("meeting_id", UUID.class),
                rs.getString("meeting_title"),
                rs.getInt("duration_minutes"),
                rs.getObject("employee_id", UUID.class)
        ), args.toArray());
    }

    public List<EnrollmentRelationRow> findVerifiedEnrollmentRelationships(UUID optionalDepartmentId) {
        StringBuilder sql = new StringBuilder(
                "select m.id as module_id, m.title as module_title, m.mandatory,"
                        + " en.employee_id, en.status, en.completion_percent"
                        + " from hr_enrollment en"
                        + " join hr_module m on m.id=en.module_id"
                        + " join hr_employee e on e.id=en.employee_id");
        List<Object> args = new ArrayList<>();
        if (optionalDepartmentId != null) {
            sql.append(" where e.department_id=?");
            args.add(optionalDepartmentId);
        }
        sql.append(" order by m.title asc");
        return db.query(sql.toString(), (rs, i) -> new EnrollmentRelationRow(
                rs.getObject("module_id", UUID.class),
                rs.getString("module_title"),
                rs.getBoolean("mandatory"),
                rs.getObject("employee_id", UUID.class),
                rs.getString("status"),
                rs.getInt("completion_percent")
        ), args.toArray());
    }

    private static OffsetDateTime readOffsetDateTime(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        Object val = rs.getObject(index);
        if (val == null) return null;
        if (val instanceof OffsetDateTime) return (OffsetDateTime) val;
        if (rs.getMetaData().getColumnType(index) == Types.TIMESTAMP_WITH_TIMEZONE) {
            return rs.getObject(index, OffsetDateTime.class);
        }
        if (val instanceof Timestamp) {
            return ((Timestamp) val).toInstant().atOffset(ZoneOffset.UTC);
        }
        return OffsetDateTime.parse(val.toString());
    }

    // Lightweight immutable projection records
    public static final class SessionRecord {
        public final UUID employeeId;
        public final OffsetDateTime clockInAt;
        public final OffsetDateTime clockOutAt;
        public final String location;
        public final String status;
        public SessionRecord(UUID employeeId, OffsetDateTime clockInAt, OffsetDateTime clockOutAt, String location, String status) {
            this.employeeId = employeeId; this.clockInAt = clockInAt; this.clockOutAt = clockOutAt; this.location = location; this.status = status;
        }
    }

    public static final class LeaveRecord {
        public final UUID employeeId;
        public final String type;
        public final LocalDate startDate;
        public final LocalDate endDate;
        public final String status;
        public LeaveRecord(UUID employeeId, String type, LocalDate startDate, LocalDate endDate, String status) {
            this.employeeId = employeeId; this.type = type; this.startDate = startDate; this.endDate = endDate; this.status = status;
        }
    }

    public static final class TimesheetRecord {
        public final UUID employeeId;
        public final LocalDate startPeriod;
        public final LocalDate endPeriod;
        public final BigDecimal regularHours;
        public final BigDecimal overtimeHours;
        public final String status;
        public TimesheetRecord(UUID employeeId, LocalDate startPeriod, LocalDate endPeriod, BigDecimal regularHours, BigDecimal overtimeHours, String status) {
            this.employeeId = employeeId; this.startPeriod = startPeriod; this.endPeriod = endPeriod;
            this.regularHours = regularHours != null ? regularHours : BigDecimal.ZERO;
            this.overtimeHours = overtimeHours != null ? overtimeHours : BigDecimal.ZERO;
            this.status = status;
        }
    }

    public static final class PayrollRecord {
        public final UUID employeeId;
        public final LocalDate startPeriod;
        public final LocalDate endPeriod;
        public final BigDecimal regularHours;
        public final BigDecimal overtimeHours;
        public final long regularRate;
        public final long overtimeRate;
        public final long grossPay;
        public final long deductions;
        public final long netPay;
        public final String currency;
        public final String status;
        public PayrollRecord(UUID employeeId, LocalDate startPeriod, LocalDate endPeriod, BigDecimal regularHours, BigDecimal overtimeHours,
                             long regularRate, long overtimeRate, long grossPay, long deductions, long netPay, String currency, String status) {
            this.employeeId = employeeId; this.startPeriod = startPeriod; this.endPeriod = endPeriod;
            this.regularHours = regularHours != null ? regularHours : BigDecimal.ZERO;
            this.overtimeHours = overtimeHours != null ? overtimeHours : BigDecimal.ZERO;
            this.regularRate = regularRate; this.overtimeRate = overtimeRate; this.grossPay = grossPay;
            this.deductions = deductions; this.netPay = netPay; this.currency = currency; this.status = status;
        }
    }

    public static final class GoalRecord {
        public final UUID employeeId;
        public final String title;
        public final String priority;
        public final int progressPercent;
        public final LocalDate dueDate;
        public GoalRecord(UUID employeeId, String title, String priority, int progressPercent, LocalDate dueDate) {
            this.employeeId = employeeId; this.title = title; this.priority = priority;
            this.progressPercent = progressPercent; this.dueDate = dueDate;
        }
    }

    public static final class EnrollmentRecord {
        public final UUID employeeId;
        public final String moduleTitle;
        public final String status;
        public final int completionPercent;
        public final OffsetDateTime completedAt;
        public EnrollmentRecord(UUID employeeId, String moduleTitle, String status, int completionPercent, OffsetDateTime completedAt) {
            this.employeeId = employeeId; this.moduleTitle = moduleTitle; this.status = status;
            this.completionPercent = completionPercent; this.completedAt = completedAt;
        }
    }

    public static final class DepartmentHeadcountRow {
        public final UUID departmentId;
        public final String name;
        public final long totalCount;
        public final long activeCount;
        public final long onsiteCount;
        public final long remoteCount;
        public DepartmentHeadcountRow(UUID departmentId, String name, long totalCount, long activeCount, long onsiteCount, long remoteCount) {
            this.departmentId = departmentId; this.name = name; this.totalCount = totalCount;
            this.activeCount = activeCount; this.onsiteCount = onsiteCount; this.remoteCount = remoteCount;
        }
    }

    public static final class DepartmentPayrollRow {
        public final UUID departmentId;
        public final String name;
        public final long totalGross;
        public final long totalNet;
        public final long totalDeductions;
        public final long payrollCount;
        public final String currency;
        public DepartmentPayrollRow(UUID departmentId, String name, long totalGross, long totalNet, long totalDeductions, long payrollCount, String currency) {
            this.departmentId = departmentId; this.name = name; this.totalGross = totalGross;
            this.totalNet = totalNet; this.totalDeductions = totalDeductions; this.payrollCount = payrollCount; this.currency = currency;
        }
    }

    public static final class EmployeeStatusRow {
        public final UUID id;
        public final UUID departmentId;
        public final String employmentStatus;
        public final LocalDate hireDate;
        public final String location;
        public EmployeeStatusRow(UUID id, UUID departmentId, String employmentStatus, LocalDate hireDate, String location) {
            this.id = id; this.departmentId = departmentId; this.employmentStatus = employmentStatus;
            this.hireDate = hireDate; this.location = location;
        }
    }

    public static final class SessionSummaryRow {
        public final int totalSessions;
        public final int closedSessions;
        public final int openSessions;
        public final int onsiteSessions;
        public final int remoteSessions;
        public SessionSummaryRow(int totalSessions, int closedSessions, int openSessions, int onsiteSessions, int remoteSessions) {
            this.totalSessions = totalSessions; this.closedSessions = closedSessions;
            this.openSessions = openSessions; this.onsiteSessions = onsiteSessions; this.remoteSessions = remoteSessions;
        }
    }

    public static final class LeaveTypeAggRow {
        public final String type;
        public final String status;
        public final int requestCount;
        public final long overlapDays;
        public LeaveTypeAggRow(String type, String status, int requestCount, long overlapDays) {
            this.type = type; this.status = status; this.requestCount = requestCount; this.overlapDays = overlapDays;
        }
    }

    public static final class TimesheetPeriodAggRow {
        public final String bucketKey;
        public final BigDecimal regularHours;
        public final BigDecimal overtimeHours;
        public final int sheetCount;
        public final int approvedCount;
        public TimesheetPeriodAggRow(String bucketKey, BigDecimal regularHours, BigDecimal overtimeHours, int sheetCount, int approvedCount) {
            this.bucketKey = bucketKey;
            this.regularHours = regularHours != null ? regularHours : BigDecimal.ZERO;
            this.overtimeHours = overtimeHours != null ? overtimeHours : BigDecimal.ZERO;
            this.sheetCount = sheetCount;
            this.approvedCount = approvedCount;
        }
    }

    public static final class PayrollPeriodAggRow {
        public final String bucketKey;
        public final long grossPay;
        public final long netPay;
        public final long deductions;
        public final long regularPay;
        public final long overtimePay;
        public final int recordCount;
        public final String currency;
        public PayrollPeriodAggRow(String bucketKey, long grossPay, long netPay, long deductions,
                                   long regularPay, long overtimePay, int recordCount, String currency) {
            this.bucketKey = bucketKey; this.grossPay = grossPay; this.netPay = netPay;
            this.deductions = deductions; this.regularPay = regularPay; this.overtimePay = overtimePay;
            this.recordCount = recordCount; this.currency = currency;
        }
    }

    public static final class PayrollComponentAggRow {
        public final long regularPay;
        public final long overtimePay;
        public final long deductions;
        public final long grossPay;
        public final long netPay;
        public final int recordCount;
        public final int approvedCount;
        public final String currency;
        public PayrollComponentAggRow(long regularPay, long overtimePay, long deductions, long grossPay,
                                      long netPay, int recordCount, int approvedCount, String currency) {
            this.regularPay = regularPay; this.overtimePay = overtimePay; this.deductions = deductions;
            this.grossPay = grossPay; this.netPay = netPay; this.recordCount = recordCount;
            this.approvedCount = approvedCount; this.currency = currency;
        }
    }

    public static final class GoalStatsAggRow {
        public final int totalGoals;
        public final int completedGoals;
        public final int inProgressGoals;
        public final int pendingGoals;
        public final int overdueGoals;
        public final int highPriority;
        public final int mediumPriority;
        public final int lowPriority;
        public final Double avgProgressPercent;
        public GoalStatsAggRow(int totalGoals, int completedGoals, int inProgressGoals, int pendingGoals,
                               int overdueGoals, int highPriority, int mediumPriority, int lowPriority, Double avgProgressPercent) {
            this.totalGoals = totalGoals; this.completedGoals = completedGoals; this.inProgressGoals = inProgressGoals;
            this.pendingGoals = pendingGoals; this.overdueGoals = overdueGoals; this.highPriority = highPriority;
            this.mediumPriority = mediumPriority; this.lowPriority = lowPriority; this.avgProgressPercent = avgProgressPercent;
        }
    }

    public static final class GoalPeriodAggRow {
        public final String bucketKey;
        public final int goalCount;
        public final int completedCount;
        public final Double avgProgressPercent;
        public GoalPeriodAggRow(String bucketKey, int goalCount, int completedCount, Double avgProgressPercent) {
            this.bucketKey = bucketKey; this.goalCount = goalCount;
            this.completedCount = completedCount; this.avgProgressPercent = avgProgressPercent;
        }
    }

    public static final class EnrollmentSummaryAggRow {
        public final int totalEnrollments;
        public final int completedEnrollments;
        public final int inProgressEnrollments;
        public final int assignedEnrollments;
        public final Double avgCompletionPercent;
        public EnrollmentSummaryAggRow(int totalEnrollments, int completedEnrollments,
                                       int inProgressEnrollments, int assignedEnrollments, Double avgCompletionPercent) {
            this.totalEnrollments = totalEnrollments; this.completedEnrollments = completedEnrollments;
            this.inProgressEnrollments = inProgressEnrollments; this.assignedEnrollments = assignedEnrollments;
            this.avgCompletionPercent = avgCompletionPercent;
        }
    }

    public static final class EmployeeOvertimeAggRow {
        public final UUID employeeId;
        public final BigDecimal overtimeHours;
        public final BigDecimal regularHours;
        public final int sheetCount;
        public EmployeeOvertimeAggRow(UUID employeeId, BigDecimal overtimeHours, BigDecimal regularHours, int sheetCount) {
            this.employeeId = employeeId;
            this.overtimeHours = overtimeHours != null ? overtimeHours : BigDecimal.ZERO;
            this.regularHours = regularHours != null ? regularHours : BigDecimal.ZERO;
            this.sheetCount = sheetCount;
        }
    }

    public static final class EmployeeLeaveAggRow {
        public final UUID employeeId;
        public final int requestCount;
        public final long approvedDays;
        public EmployeeLeaveAggRow(UUID employeeId, int requestCount, long approvedDays) {
            this.employeeId = employeeId; this.requestCount = requestCount; this.approvedDays = approvedDays;
        }
    }

    public static final class EmployeePayrollAggRow {
        public final UUID employeeId;
        public final long grossPay;
        public final long netPay;
        public final long deductions;
        public final int recordCount;
        public final String currency;
        public EmployeePayrollAggRow(UUID employeeId, long grossPay, long netPay, long deductions, int recordCount, String currency) {
            this.employeeId = employeeId; this.grossPay = grossPay; this.netPay = netPay;
            this.deductions = deductions; this.recordCount = recordCount; this.currency = currency;
        }
    }

    public static final class EmployeeGoalAggRow {
        public final UUID employeeId;
        public final int goalCount;
        public final int completedCount;
        public final Double avgProgressPercent;
        public EmployeeGoalAggRow(UUID employeeId, int goalCount, int completedCount, Double avgProgressPercent) {
            this.employeeId = employeeId; this.goalCount = goalCount;
            this.completedCount = completedCount; this.avgProgressPercent = avgProgressPercent;
        }
    }

    public static final class DepartmentSessionRow {
        public final UUID departmentId;
        public final UUID employeeId;
        public final OffsetDateTime clockInAt;
        public final OffsetDateTime clockOutAt;
        public DepartmentSessionRow(UUID departmentId, UUID employeeId, OffsetDateTime clockInAt, OffsetDateTime clockOutAt) {
            this.departmentId = departmentId; this.employeeId = employeeId;
            this.clockInAt = clockInAt; this.clockOutAt = clockOutAt;
        }
    }

    public static final class DepartmentGoalAggRow {
        public final UUID departmentId;
        public final String departmentName;
        public final int totalGoals;
        public final int completedGoals;
        public final int inProgressGoals;
        public final int pendingGoals;
        public final int overdueGoals;
        public final Double avgProgressPercent;
        public DepartmentGoalAggRow(UUID departmentId, String departmentName, int totalGoals, int completedGoals,
                                    int inProgressGoals, int pendingGoals, int overdueGoals, Double avgProgressPercent) {
            this.departmentId = departmentId; this.departmentName = departmentName; this.totalGoals = totalGoals;
            this.completedGoals = completedGoals; this.inProgressGoals = inProgressGoals;
            this.pendingGoals = pendingGoals; this.overdueGoals = overdueGoals; this.avgProgressPercent = avgProgressPercent;
        }
    }

    public static final class DepartmentEnrollmentAggRow {
        public final UUID departmentId;
        public final int totalEnrollments;
        public final int completedEnrollments;
        public final Double avgCompletionPercent;
        public DepartmentEnrollmentAggRow(UUID departmentId, int totalEnrollments, int completedEnrollments, Double avgCompletionPercent) {
            this.departmentId = departmentId; this.totalEnrollments = totalEnrollments;
            this.completedEnrollments = completedEnrollments; this.avgCompletionPercent = avgCompletionPercent;
        }
    }

    public static final class OrganizationSummaryRow {
        public final long totalDepartments;
        public final long totalEmployees;
        public final long activeEmployees;
        public final long inactiveEmployees;
        public final long terminatedEmployees;
        public final long onsiteActive;
        public final long remoteActive;
        public OrganizationSummaryRow(long totalDepartments, long totalEmployees, long activeEmployees,
                                      long inactiveEmployees, long terminatedEmployees, long onsiteActive, long remoteActive) {
            this.totalDepartments = totalDepartments; this.totalEmployees = totalEmployees;
            this.activeEmployees = activeEmployees; this.inactiveEmployees = inactiveEmployees;
            this.terminatedEmployees = terminatedEmployees; this.onsiteActive = onsiteActive; this.remoteActive = remoteActive;
        }
    }

    public static final class HireBaselineRow {
        public final long totalCount;
        public final long activeCount;
        public final long attritedCount;
        public HireBaselineRow(long totalCount, long activeCount, long attritedCount) {
            this.totalCount = totalCount; this.activeCount = activeCount; this.attritedCount = attritedCount;
        }
    }

    public static final class HirePeriodAggRow {
        public final String bucketKey;
        public final long hiredTotal;
        public final long hiredActive;
        public final long hiredAttrited;
        public HirePeriodAggRow(String bucketKey, long hiredTotal, long hiredActive, long hiredAttrited) {
            this.bucketKey = bucketKey; this.hiredTotal = hiredTotal;
            this.hiredActive = hiredActive; this.hiredAttrited = hiredAttrited;
        }
    }

    public static final class HierarchyMemberRow {
        public final UUID departmentId;
        public final String departmentName;
        public final UUID employeeId;
        public final String employeeCode;
        public final String fullName;
        public final String position;
        public final String employmentStatus;
        public final String location;
        public HierarchyMemberRow(UUID departmentId, String departmentName, UUID employeeId, String employeeCode,
                                  String fullName, String position, String employmentStatus, String location) {
            this.departmentId = departmentId; this.departmentName = departmentName; this.employeeId = employeeId;
            this.employeeCode = employeeCode; this.fullName = fullName; this.position = position;
            this.employmentStatus = employmentStatus; this.location = location;
        }
    }

    public static final class MeetingRelationRow {
        public final UUID meetingId;
        public final String meetingTitle;
        public final int durationMinutes;
        public final UUID employeeId;
        public MeetingRelationRow(UUID meetingId, String meetingTitle, int durationMinutes, UUID employeeId) {
            this.meetingId = meetingId; this.meetingTitle = meetingTitle;
            this.durationMinutes = durationMinutes; this.employeeId = employeeId;
        }
    }

    public static final class EnrollmentRelationRow {
        public final UUID moduleId;
        public final String moduleTitle;
        public final boolean mandatory;
        public final UUID employeeId;
        public final String status;
        public final int completionPercent;
        public EnrollmentRelationRow(UUID moduleId, String moduleTitle, boolean mandatory,
                                     UUID employeeId, String status, int completionPercent) {
            this.moduleId = moduleId; this.moduleTitle = moduleTitle; this.mandatory = mandatory;
            this.employeeId = employeeId; this.status = status; this.completionPercent = completionPercent;
        }
    }
}
