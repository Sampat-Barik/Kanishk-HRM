package com.kanishk.hrm.analytics.service;

import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.dto.GraphEdgeDto;
import com.kanishk.hrm.analytics.dto.GraphNodeDto;
import com.kanishk.hrm.analytics.dto.HierarchyNodeDto;
import com.kanishk.hrm.analytics.dto.ScatterPointDto;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import com.kanishk.hrm.analytics.mapper.ChartResponseBuilder;
import com.kanishk.hrm.analytics.mapper.ChartResponseMapper;
import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.model.DataAvailability;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import com.kanishk.hrm.analytics.registry.MetricRegistry;
import com.kanishk.hrm.analytics.repository.AnalyticsRepository;
import com.kanishk.hrm.analytics.repository.AnalyticsRepository.*;
import com.kanishk.hrm.analytics.security.AnalyticsAccessGuard;
import com.kanishk.hrm.analytics.utils.PeriodBucketingUtils;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator.DateRange;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator.PageSpec;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Comparative, departmental, organizational, hierarchy-tree, and node-edge graph analytics.
 * Uses database-level parameterized SQL aggregations, enforces department/organization RBAC,
 * strips all sensitive employee PII from aggregate & graph payloads, and never fabricates
 * unsupported reporting links.
 */
@Service
@Transactional(readOnly = true)
public class OrganizationalAnalyticsService {

    private static final String HIERARCHY_SCHEMA_NOTE =
            "Reflects verified Organization -> Department -> Employee membership from hr_department and hr_employee. No manager_id or parent_department_id column exists in schema.sql, so direct manager-subordinate links are not fabricated.";
    private static final String REPORTING_UNAVAILABLE_NOTE =
            "Manager-subordinate reporting relationships are unavailable in the current database schema: hr_employee has no manager_id/reports_to column and hr_department has no head_employee_id or parent_department_id column. Use /api/analytics/organization/hierarchy for verified department structure or /api/analytics/organization/relationship-graph for verified department, meeting, and training relationships.";
    private static final String DEPT_PERFORMANCE_SCHEMA_NOTE =
            "Departmental performance statistics are aggregated from hr_goal and hr_enrollment without exposing individual employee scores; no standalone performance_review table exists in schema.sql.";
    private static final String RETENTION_SCHEMA_NOTE =
            "Computed from hr_employee.hire_date and current employment_status (ACTIVE vs INACTIVE/TERMINATED); schema.sql has no terminated_at timestamp column.";

    private final AnalyticsRepository repository;
    private final AnalyticsAccessGuard guard;
    private final AnalyticsRequestValidator validator;
    private final MetricRegistry metricRegistry;

    public OrganizationalAnalyticsService(
            AnalyticsRepository repository,
            AnalyticsAccessGuard guard,
            AnalyticsRequestValidator validator,
            MetricRegistry metricRegistry) {
        this.repository = repository;
        this.guard = guard;
        this.validator = validator;
        this.metricRegistry = metricRegistry;
    }

    // =========================================================================
    // 1. Employee-to-Employee Comparisons (SQL GROUP BY — zero N+1)
    // =========================================================================

    public ChartResponseDto compareEmployees(
            List<UUID> rawEmployeeIds,
            String metric,
            String startDate,
            String endDate,
            String interval,
            String groupBy,
            String chartType) {
        long started = System.nanoTime();
        List<UUID> employeeIds = validator.validateEmployeeIds(rawEmployeeIds);
        guard.authorizeMultiEmployeeComparison(employeeIds);

        MetricDefinition def = metricRegistry.requireMetric("employee_comparison");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        String mode = (metric == null || metric.isBlank()) ? "working_hours" : metric.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (!Set.of("working_hours", "attendance", "overtime", "leaves", "payroll", "goals").contains(mode)) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_METRIC",
                    "Comparison metric must be one of: working_hours, attendance, overtime, leaves, payroll, goals.");
        }
        if ("payroll".equals(mode)) {
            guard.authorizeOrganizationPayrollAccess();
        }

        Map<UUID, String> namesById = repository.findEmployeeNames(employeeIds);
        List<String> labels = employeeIds.stream()
                .map(id -> namesById.getOrDefault(id, id.toString()))
                .collect(Collectors.toList());

        ZoneId zone = validator.getZone();
        OffsetDateTime fromTs = range.getStartDate().atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime toTs = range.getEndDate().plusDays(1).atStartOfDay(zone).toOffsetDateTime();

        List<Number> values = new ArrayList<>();
        String datasetLabel;
        String title;
        String unit;
        int recordCount = 0;
        String currency = null;
        String schemaNote = null;

        switch (mode) {
            case "attendance": {
                List<SessionRecord> sessions = repository.findSessionsForEmployees(employeeIds, fromTs, toTs);
                recordCount = sessions.size();
                Map<UUID, Set<LocalDate>> daysByEmp = new HashMap<>();
                for (SessionRecord s : sessions) {
                    if (s.clockInAt != null) {
                        daysByEmp.computeIfAbsent(s.employeeId, x -> new HashSet<>())
                                .add(s.clockInAt.atZoneSameInstant(zone).toLocalDate());
                    }
                }
                for (UUID id : employeeIds) values.add(daysByEmp.getOrDefault(id, Set.of()).size());
                datasetLabel = "Days Present";
                title = "Employee Attendance Comparison";
                unit = "days";
                break;
            }
            case "overtime": {
                Map<UUID, EmployeeOvertimeAggRow> agg = repository.aggregateComparisonOvertimeByEmployee(
                        employeeIds, range.getStartDate(), range.getEndDate());
                for (EmployeeOvertimeAggRow row : agg.values()) recordCount += row.sheetCount;
                for (UUID id : employeeIds) {
                    EmployeeOvertimeAggRow row = agg.get(id);
                    values.add(row == null ? 0.0 : PeriodBucketingUtils.round2(row.overtimeHours.doubleValue()));
                }
                datasetLabel = "Overtime Hours";
                title = "Employee Overtime Comparison";
                unit = "hours";
                break;
            }
            case "leaves": {
                Map<UUID, EmployeeLeaveAggRow> agg = repository.aggregateComparisonLeavesByEmployee(
                        employeeIds, range.getStartDate(), range.getEndDate());
                for (EmployeeLeaveAggRow row : agg.values()) recordCount += row.requestCount;
                for (UUID id : employeeIds) {
                    EmployeeLeaveAggRow row = agg.get(id);
                    values.add(row == null ? 0L : row.approvedDays);
                }
                datasetLabel = "Approved Leave Days";
                title = "Employee Leave Comparison";
                unit = "days";
                break;
            }
            case "payroll": {
                Map<UUID, EmployeePayrollAggRow> agg = repository.aggregateComparisonPayrollByEmployee(
                        employeeIds, range.getStartDate(), range.getEndDate());
                for (EmployeePayrollAggRow row : agg.values()) {
                    recordCount += row.recordCount;
                    if (currency == null && row.currency != null && !row.currency.isBlank()) {
                        currency = row.currency;
                    }
                }
                for (UUID id : employeeIds) {
                    EmployeePayrollAggRow row = agg.get(id);
                    values.add((row == null || row.recordCount == 0) ? null : PeriodBucketingUtils.minorToMajor(row.netPay));
                }
                datasetLabel = currency != null ? "Net Pay (" + currency + ")" : "Net Pay";
                title = "Employee Payroll Comparison";
                unit = currency != null ? currency : "currency";
                break;
            }
            case "goals": {
                Map<UUID, EmployeeGoalAggRow> agg = repository.aggregateComparisonGoalsByEmployee(
                        employeeIds, range.getStartDate(), range.getEndDate());
                for (EmployeeGoalAggRow row : agg.values()) recordCount += row.goalCount;
                for (UUID id : employeeIds) {
                    EmployeeGoalAggRow row = agg.get(id);
                    values.add((row == null || row.avgProgressPercent == null)
                            ? null : PeriodBucketingUtils.round2(row.avgProgressPercent));
                }
                datasetLabel = "Avg Goal Progress (%)";
                title = "Employee Goal Progress Comparison";
                unit = "percent";
                schemaNote = "Derived from hr_goal; null indicates the employee has no goals due in the selected date range.";
                break;
            }
            default: { // working_hours
                List<SessionRecord> sessions = repository.findSessionsForEmployees(employeeIds, fromTs, toTs);
                recordCount = sessions.size();
                Map<UUID, Long> secByEmp = new HashMap<>();
                for (SessionRecord s : sessions) {
                    if (s.clockInAt != null && s.clockOutAt != null) {
                        secByEmp.merge(s.employeeId, Math.max(0L, Duration.between(s.clockInAt, s.clockOutAt).getSeconds()), Long::sum);
                    }
                }
                for (UUID id : employeeIds) values.add(PeriodBucketingUtils.round2(secByEmp.getOrDefault(id, 0L) / 3600.0));
                datasetLabel = "Logged Hours";
                title = "Employee Working Hours Comparison";
                unit = "hours";
                break;
            }
        }

        ChartResponseBuilder builder = ChartResponseBuilder.of(resolvedChart)
                .scope(AnalyticsScope.COMPARISON)
                .metric(mode)
                .title(title)
                .unit(unit)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(recordCount)
                .dataAvailability(recordCount == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .schemaSupported(true)
                .hasRecords(recordCount > 0)
                .currency(currency)
                .schemaNote(schemaNote)
                .putExtra("comparedEmployees", employeeIds.size())
                .putExtra("comparisonMetric", mode);

        if (resolvedChart == ChartType.SCATTER) {
            List<ScatterPointDto> pts = new ArrayList<>();
            for (int i = 0; i < labels.size(); i++) {
                Number v = values.get(i);
                if (v != null) {
                    pts.add(new ScatterPointDto(i + 1, v, labels.get(i)));
                }
            }
            builder.addScatterDataset(datasetLabel, pts);
        } else if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset(datasetLabel, "comparison", values);
        } else {
            builder.addDataset(datasetLabel, values);
        }
        return builder.build();
    }

    // =========================================================================
    // 2. Department-Wise Attendance (All Departments + Single Department)
    // =========================================================================

    public ChartResponseDto getDepartmentAttendanceAll(
            String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeOrganizationAccess();
        MetricDefinition def = metricRegistry.requireMetric("department_attendance");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        ZoneId zone = validator.getZone();
        LocalDate today = LocalDate.now(zone);
        OffsetDateTime fromTs = range.getStartDate().atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime toTs = range.getEndDate().plusDays(1).atStartOfDay(zone).toOffsetDateTime();

        List<DepartmentHeadcountRow> departments = repository.findDepartmentEmployeeDistribution();
        List<DepartmentSessionRow> sessions = repository.findAllSessionsWithDepartment(fromTs, toTs);
        Map<UUID, Long> leaveDaysByDept = repository.aggregateDepartmentApprovedLeaveDays(range.getStartDate(), range.getEndDate());
        int scheduledWorkingDays = computeScheduledWorkingDays(range, today, fromTs, toTs);

        // Distinct (employeeId, localDate) per department
        Map<UUID, Set<String>> presentEmpDaysByDept = new HashMap<>();
        for (DepartmentSessionRow s : sessions) {
            if (s.clockInAt == null) continue;
            LocalDate day = s.clockInAt.atZoneSameInstant(zone).toLocalDate();
            if (!day.isBefore(range.getStartDate()) && !day.isAfter(range.getEndDate())) {
                presentEmpDaysByDept.computeIfAbsent(s.departmentId, x -> new HashSet<>())
                        .add(s.employeeId + ":" + day);
            }
        }

        List<String> labels = new ArrayList<>();
        List<Number> presentSeries = new ArrayList<>();
        List<Number> leaveSeries = new ArrayList<>();
        List<Number> rateSeries = new ArrayList<>();
        long totalLeaveDays = 0L;

        for (DepartmentHeadcountRow d : departments) {
            labels.add(d.name);
            int present = presentEmpDaysByDept.getOrDefault(d.departmentId, Set.of()).size();
            long leaves = leaveDaysByDept.getOrDefault(d.departmentId, 0L);
            totalLeaveDays += leaves;
            presentSeries.add(present);
            leaveSeries.add(leaves);
            long expected = d.activeCount * scheduledWorkingDays;
            Double rate = expected > 0
                    ? PeriodBucketingUtils.round2(100.0 * Math.min(present, expected) / expected)
                    : null;
            rateSeries.add(rate);
        }

        int recordCount = sessions.size() + (int) Math.min(Integer.MAX_VALUE, totalLeaveDays);
        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .scope(AnalyticsScope.ORGANIZATION)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(recordCount)
                .dataAvailability(recordCount == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .hasRecords(recordCount > 0)
                .putExtra("scheduledWorkingDaysPerEmployee", scheduledWorkingDays)
                .putExtra("departmentCount", departments.size())
                .putExtra("attendanceRatePercentByDepartment", pairLabels(labels, rateSeries));

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Present Employee-Days", "dept_attendance", presentSeries)
                    .addStackedDataset("Approved Leave Days", "dept_attendance", leaveSeries);
        } else {
            builder.addDataset("Present Employee-Days", presentSeries)
                    .addDataset("Approved Leave Days", leaveSeries);
        }
        return builder.build();
    }

    public ChartResponseDto getDepartmentAttendanceById(
            UUID departmentId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeDepartmentAccess(departmentId);
        MetricDefinition def = metricRegistry.requireMetric("department_attendance");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        ZoneId zone = validator.getZone();
        LocalDate today = LocalDate.now(zone);
        OffsetDateTime fromTs = range.getStartDate().atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime toTs = range.getEndDate().plusDays(1).atStartOfDay(zone).toOffsetDateTime();

        String deptName = repository.findDepartmentName(departmentId);
        List<EmployeeStatusRow> deptEmployees = repository.findDepartmentEmployees(departmentId);
        long activeCount = deptEmployees.stream().filter(e -> "ACTIVE".equals(e.employmentStatus)).count();
        List<SessionRecord> sessions = repository.findSessionsForDepartment(departmentId, fromTs, toTs);
        List<LeaveRecord> leaves = repository.findLeavesForDepartment(departmentId, range.getStartDate(), range.getEndDate());
        Set<Integer> closedWeekdays = repository.findClosedWeekdays();
        Set<LocalDate> holidays = repository.findHolidayDates(fromTs, toTs);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        Map<String, Integer> workingDaysByBucket = new LinkedHashMap<>();
        for (String k : keys) workingDaysByBucket.put(k, 0);
        LocalDate effectiveEnd = range.getEndDate().isAfter(today) ? today : range.getEndDate();
        if (!effectiveEnd.isBefore(range.getStartDate())) {
            Map<String, Integer> computed = PeriodBucketingUtils.countWorkingDaysByBucket(
                    range.getStartDate(), effectiveEnd, resolvedInterval, closedWeekdays, holidays);
            for (Map.Entry<String, Integer> e : computed.entrySet()) {
                if (workingDaysByBucket.containsKey(e.getKey())) workingDaysByBucket.put(e.getKey(), e.getValue());
            }
        }

        Map<String, Set<String>> presentByBucket = new LinkedHashMap<>();
        Map<String, Long> leaveByBucket = new LinkedHashMap<>();
        for (String k : keys) {
            presentByBucket.put(k, new HashSet<>());
            leaveByBucket.put(k, 0L);
        }

        for (SessionRecord s : sessions) {
            if (s.clockInAt == null) continue;
            LocalDate day = s.clockInAt.atZoneSameInstant(zone).toLocalDate();
            if (!day.isBefore(range.getStartDate()) && !day.isAfter(range.getEndDate())) {
                String k = PeriodBucketingUtils.bucketKey(day, resolvedInterval);
                if (presentByBucket.containsKey(k)) {
                    presentByBucket.get(k).add(s.employeeId + ":" + day);
                }
            }
        }
        int approvedLeaves = 0;
        for (LeaveRecord l : leaves) {
            if (!"APPROVED".equalsIgnoreCase(l.status)) continue;
            approvedLeaves++;
            LocalDate cur = l.startDate.isBefore(range.getStartDate()) ? range.getStartDate() : l.startDate;
            LocalDate end = l.endDate.isAfter(range.getEndDate()) ? range.getEndDate() : l.endDate;
            while (!cur.isAfter(end)) {
                String k = PeriodBucketingUtils.bucketKey(cur, resolvedInterval);
                if (leaveByBucket.containsKey(k)) {
                    leaveByBucket.put(k, leaveByBucket.get(k) + 1L);
                }
                cur = cur.plusDays(1);
            }
        }

        List<Number> presentSeries = new ArrayList<>();
        List<Number> leaveSeries = new ArrayList<>();
        List<Number> rateSeries = new ArrayList<>();
        for (String k : keys) {
            int present = presentByBucket.get(k).size();
            long leaveDays = leaveByBucket.get(k);
            presentSeries.add(present);
            leaveSeries.add(leaveDays);
            long expected = activeCount * workingDaysByBucket.get(k);
            rateSeries.add(expected > 0
                    ? PeriodBucketingUtils.round2(100.0 * Math.min(present, expected) / expected)
                    : null);
        }

        int recordCount = sessions.size() + approvedLeaves;
        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .departmentId(departmentId)
                .title(deptName + " — Attendance")
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(recordCount)
                .dataAvailability(recordCount == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .hasRecords(recordCount > 0)
                .putExtra("departmentName", deptName)
                .putExtra("activeEmployees", activeCount)
                .putExtra("attendanceRatePercentByPeriod", pairLabels(labels, rateSeries));

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Present Employee-Days", "dept_attendance", presentSeries)
                    .addStackedDataset("Approved Leave Days", "dept_attendance", leaveSeries);
        } else {
            builder.addDataset("Present Employee-Days", presentSeries)
                    .addDataset("Approved Leave Days", leaveSeries);
        }
        return builder.build();
    }

    // =========================================================================
    // 3. Department-Wise Payroll Expenditure & Single-Department Payroll
    // =========================================================================

    public ChartResponseDto getDepartmentPayrollExpenditureAll(
            String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeOrganizationPayrollAccess();
        MetricDefinition def = metricRegistry.requireMetric("department_payroll_expenditure");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        List<DepartmentPayrollRow> rows = repository.findDepartmentPayrollExpenditure(range.getStartDate(), range.getEndDate());
        long totalRecords = rows.stream().mapToLong(r -> r.payrollCount).sum();
        String currency = rows.stream()
                .map(r -> r.currency)
                .filter(c -> c != null && !c.isBlank())
                .findFirst()
                .orElse(null);

        List<String> labels = rows.stream().map(r -> r.name).collect(Collectors.toList());
        List<Number> grossSeries = rows.stream().map(r -> (Number) PeriodBucketingUtils.minorToMajor(r.totalGross)).collect(Collectors.toList());
        List<Number> netSeries = rows.stream().map(r -> (Number) PeriodBucketingUtils.minorToMajor(r.totalNet)).collect(Collectors.toList());
        List<Number> deductionSeries = rows.stream().map(r -> (Number) PeriodBucketingUtils.minorToMajor(r.totalDeductions)).collect(Collectors.toList());

        long orgGross = rows.stream().mapToLong(r -> r.totalGross).sum();
        long orgNet = rows.stream().mapToLong(r -> r.totalNet).sum();
        String suffix = currency != null ? " (" + currency + ")" : "";

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .unit(currency != null ? currency : "currency")
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount((int) Math.min(Integer.MAX_VALUE, totalRecords))
                .dataAvailability(totalRecords == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .hasRecords(totalRecords > 0)
                .currency(currency)
                .putExtra("totalGrossPayroll", totalRecords > 0 ? PeriodBucketingUtils.minorToMajor(orgGross) : null)
                .putExtra("totalNetPayroll", totalRecords > 0 ? PeriodBucketingUtils.minorToMajor(orgNet) : null)
                .putExtra("payrollRecordCount", totalRecords);

        if (resolvedChart == ChartType.DOUGHNUT || resolvedChart == ChartType.PIE) {
            builder.addDataset("Gross Payroll" + suffix, grossSeries);
        } else if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Net Payroll" + suffix, "payroll", netSeries)
                    .addStackedDataset("Deductions" + suffix, "payroll", deductionSeries);
        } else {
            builder.addDataset("Gross Payroll" + suffix, grossSeries)
                    .addDataset("Net Payroll" + suffix, netSeries);
        }
        return builder.build();
    }

    public ChartResponseDto getDepartmentPayrollById(
            UUID departmentId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeDepartmentAccess(departmentId);
        guard.authorizeOrganizationPayrollAccess();
        MetricDefinition def = metricRegistry.requireMetric("department_payroll");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        String deptName = repository.findDepartmentName(departmentId);
        List<PayrollPeriodAggRow> rows = repository.aggregateDepartmentPayrollByPeriod(
                departmentId, range.getStartDate(), range.getEndDate(), resolvedInterval);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        Map<String, PayrollPeriodAggRow> byBucket = new LinkedHashMap<>();
        int totalRecords = 0;
        long totalGross = 0L;
        long totalNet = 0L;
        String currency = null;
        for (PayrollPeriodAggRow row : rows) {
            byBucket.put(row.bucketKey, row);
            totalRecords += row.recordCount;
            totalGross += row.grossPay;
            totalNet += row.netPay;
            if (currency == null && row.currency != null && !row.currency.isBlank()) {
                currency = row.currency;
            }
        }

        List<Number> grossSeries = new ArrayList<>();
        List<Number> netSeries = new ArrayList<>();
        for (String k : keys) {
            PayrollPeriodAggRow row = byBucket.get(k);
            if (row == null || row.recordCount == 0) {
                grossSeries.add(null);
                netSeries.add(null);
            } else {
                grossSeries.add(PeriodBucketingUtils.minorToMajor(row.grossPay));
                netSeries.add(PeriodBucketingUtils.minorToMajor(row.netPay));
            }
        }

        String suffix = currency != null ? " (" + currency + ")" : "";
        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .departmentId(departmentId)
                .title(deptName + " — Payroll Expenditure")
                .unit(currency != null ? currency : "currency")
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(totalRecords)
                .dataAvailability(totalRecords == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .hasRecords(totalRecords > 0)
                .currency(currency)
                .putExtra("departmentName", deptName)
                .putExtra("totalGrossPayroll", totalRecords > 0 ? PeriodBucketingUtils.minorToMajor(totalGross) : null)
                .putExtra("totalNetPayroll", totalRecords > 0 ? PeriodBucketingUtils.minorToMajor(totalNet) : null);

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Gross Payroll" + suffix, "dept_payroll", grossSeries)
                    .addStackedDataset("Net Payroll" + suffix, "dept_payroll", netSeries);
        } else {
            builder.addDataset("Gross Payroll" + suffix, grossSeries)
                    .addDataset("Net Payroll" + suffix, netSeries);
        }
        return builder.build();
    }

    // =========================================================================
    // 4. Department Employee Distribution
    // =========================================================================

    public ChartResponseDto getDepartmentDistribution(
            String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeOrganizationAccess();
        MetricDefinition def = metricRegistry.requireMetric("department_employee_distribution");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        List<DepartmentHeadcountRow> rows = repository.findDepartmentEmployeeDistribution();
        List<String> labels = rows.stream().map(r -> r.name).collect(Collectors.toList());
        List<Number> activeCounts = rows.stream().map(r -> (Number) r.activeCount).collect(Collectors.toList());
        List<Number> onsiteCounts = rows.stream().map(r -> (Number) r.onsiteCount).collect(Collectors.toList());
        List<Number> remoteCounts = rows.stream().map(r -> (Number) r.remoteCount).collect(Collectors.toList());
        long totalEmployees = rows.stream().mapToLong(r -> r.totalCount).sum();

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount((int) Math.min(Integer.MAX_VALUE, totalEmployees))
                .dataAvailability(rows.isEmpty() ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .hasRecords(totalEmployees > 0)
                .putExtra("departmentCount", rows.size())
                .putExtra("totalEmployees", totalEmployees);

        if (resolvedChart == ChartType.PIE || resolvedChart == ChartType.DOUGHNUT) {
            builder.addDataset("Active Employees", activeCounts);
        } else if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("On-site", "location", onsiteCounts)
                    .addStackedDataset("Remote", "location", remoteCounts);
        } else {
            builder.addDataset("Active Employees", activeCounts)
                    .addDataset("On-site", onsiteCounts)
                    .addDataset("Remote", remoteCounts);
        }
        return builder.build();
    }

    // =========================================================================
    // 5. Departmental Performance Statistics (Zero Individual Scores Exposed)
    // =========================================================================

    public ChartResponseDto getDepartmentPerformance(
            UUID optionalDepartmentId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        if (optionalDepartmentId != null) {
            guard.authorizeDepartmentAccess(optionalDepartmentId);
        } else {
            guard.authorizeOrganizationAccess();
        }
        MetricDefinition def = metricRegistry.requireMetric("department_performance");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        LocalDate today = LocalDate.now(validator.getZone());
        List<DepartmentGoalAggRow> goalRows = repository.aggregateDepartmentGoalStats(
                range.getStartDate(), range.getEndDate(), today, optionalDepartmentId);
        Map<UUID, DepartmentEnrollmentAggRow> enrollmentByDept = repository.aggregateDepartmentEnrollmentStats(optionalDepartmentId);

        List<String> labels = new ArrayList<>();
        List<Number> avgGoalProgressSeries = new ArrayList<>();
        List<Number> goalCompletionRateSeries = new ArrayList<>();
        List<Number> trainingCompletionRateSeries = new ArrayList<>();
        List<Map<String, Object>> departmentDetails = new ArrayList<>();

        int totalGoals = 0;
        int totalEnrollments = 0;
        for (DepartmentGoalAggRow g : goalRows) {
            DepartmentEnrollmentAggRow en = enrollmentByDept.get(g.departmentId);
            int deptEnrollments = en != null ? en.totalEnrollments : 0;
            int deptCompletedEnrollments = en != null ? en.completedEnrollments : 0;
            totalGoals += g.totalGoals;
            totalEnrollments += deptEnrollments;

            Double avgProgress = g.avgProgressPercent == null ? null : PeriodBucketingUtils.round2(g.avgProgressPercent);
            Double goalCompRate = g.totalGoals > 0
                    ? PeriodBucketingUtils.round2(100.0 * g.completedGoals / g.totalGoals)
                    : null;
            Double trainCompRate = deptEnrollments > 0
                    ? PeriodBucketingUtils.round2(100.0 * deptCompletedEnrollments / deptEnrollments)
                    : null;

            labels.add(g.departmentName);
            avgGoalProgressSeries.add(avgProgress);
            goalCompletionRateSeries.add(goalCompRate);
            trainingCompletionRateSeries.add(trainCompRate);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("departmentId", g.departmentId.toString());
            item.put("departmentName", g.departmentName);
            item.put("totalGoals", g.totalGoals);
            item.put("completedGoals", g.completedGoals);
            item.put("overdueGoals", g.overdueGoals);
            item.put("averageGoalProgressPercent", avgProgress);
            item.put("goalCompletionRatePercent", goalCompRate);
            item.put("trainingEnrollments", deptEnrollments);
            item.put("trainingCompleted", deptCompletedEnrollments);
            item.put("trainingCompletionRatePercent", trainCompRate);
            departmentDetails.add(item);
        }

        int totalRecords = totalGoals + totalEnrollments;
        DataAvailability availability = totalRecords == 0 ? DataAvailability.NO_DATA : DataAvailability.PARTIAL;
        String title = optionalDepartmentId != null && !goalRows.isEmpty()
                ? goalRows.get(0).departmentName + " — Departmental Performance Statistics"
                : "Departmental Performance Statistics";

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .departmentId(optionalDepartmentId)
                .scope(optionalDepartmentId != null ? AnalyticsScope.DEPARTMENT : AnalyticsScope.ORGANIZATION)
                .title(title)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(totalRecords)
                .dataAvailability(availability)
                .hasRecords(totalRecords > 0)
                .schemaNote(DEPT_PERFORMANCE_SCHEMA_NOTE)
                .putExtra("totalGoals", totalGoals)
                .putExtra("totalTrainingEnrollments", totalEnrollments)
                .putExtra("departments", departmentDetails);

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Avg Goal Progress (%)", "performance", avgGoalProgressSeries)
                    .addStackedDataset("Goal Completion Rate (%)", "performance", goalCompletionRateSeries)
                    .addStackedDataset("Training Completion Rate (%)", "performance", trainingCompletionRateSeries);
        } else {
            builder.addDataset("Avg Goal Progress (%)", avgGoalProgressSeries)
                    .addDataset("Goal Completion Rate (%)", goalCompletionRateSeries)
                    .addDataset("Training Completion Rate (%)", trainingCompletionRateSeries);
        }
        return builder.build();
    }

    // =========================================================================
    // 6. Department Overview Composite Bundle
    // =========================================================================

    public Map<String, Object> getDepartmentOverview(
            UUID departmentId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeDepartmentAccess(departmentId);
        AggregationInterval resolvedInterval = validator.resolveIntervalParam(interval, groupBy);
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        String intervalWire = resolvedInterval.getWireValue();
        String stdInterval = (resolvedInterval == AggregationInterval.DAY || resolvedInterval == AggregationInterval.WEEK)
                ? AggregationInterval.MONTH.getWireValue()
                : intervalWire;

        String deptName = repository.findDepartmentName(departmentId);
        List<EmployeeStatusRow> deptEmployees = repository.findDepartmentEmployees(departmentId);
        ZoneId zone = validator.getZone();
        OffsetDateTime fromTs = range.getStartDate().atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime toTs = range.getEndDate().plusDays(1).atStartOfDay(zone).toOffsetDateTime();
        List<SessionRecord> sessions = repository.findSessionsForDepartment(departmentId, fromTs, toTs);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        Map<String, Long> secByBucket = new LinkedHashMap<>();
        for (String k : keys) secByBucket.put(k, 0L);
        for (SessionRecord s : sessions) {
            if (s.clockInAt == null || s.clockOutAt == null) continue;
            String k = PeriodBucketingUtils.bucketKey(s.clockInAt.atZoneSameInstant(zone).toLocalDate(), resolvedInterval);
            if (secByBucket.containsKey(k)) {
                secByBucket.put(k, secByBucket.get(k) + Math.max(0L, Duration.between(s.clockInAt, s.clockOutAt).getSeconds()));
            }
        }
        List<Number> hoursSeries = keys.stream()
                .map(k -> (Number) PeriodBucketingUtils.round2(secByBucket.get(k) / 3600.0))
                .collect(Collectors.toList());

        ChartType hoursChartType = validator.resolveChartType(chartType, ChartType.BAR, Set.of(ChartType.BAR, ChartType.LINE));
        ChartResponseDto hoursChart = ChartResponseBuilder.of(hoursChartType)
                .departmentId(departmentId)
                .scope(AnalyticsScope.DEPARTMENT)
                .metric("department_working_hours")
                .title(deptName + " — Working Hours")
                .unit("hours")
                .labels(labels)
                .addDataset("Logged Hours", hoursSeries)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(sessions.size())
                .dataAvailability(sessions.isEmpty() ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .schemaSupported(true)
                .hasRecords(!sessions.isEmpty())
                .build();

        long active = deptEmployees.stream().filter(e -> "ACTIVE".equals(e.employmentStatus)).count();
        long onsite = deptEmployees.stream().filter(e -> "ACTIVE".equals(e.employmentStatus) && "ONSITE".equals(e.location)).count();
        long remote = deptEmployees.stream().filter(e -> "ACTIVE".equals(e.employmentStatus) && "REMOTE".equals(e.location)).count();

        ChartResponseDto locationChart = ChartResponseBuilder.of(ChartType.DOUGHNUT)
                .departmentId(departmentId)
                .scope(AnalyticsScope.DEPARTMENT)
                .metric("department_location")
                .title(deptName + " — Work Location Split")
                .unit("employees")
                .labels(List.of("On-site", "Remote"))
                .addDataset("Active Employees", List.of(onsite, remote))
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(deptEmployees.size())
                .dataAvailability(deptEmployees.isEmpty() ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .schemaSupported(true)
                .hasRecords(!deptEmployees.isEmpty())
                .build();

        Map<String, Object> charts = new LinkedHashMap<>();
        charts.put("workingHours", hoursChart);
        charts.put("locationSplit", locationChart);
        charts.put("attendance", getDepartmentAttendanceById(departmentId, startDate, endDate, intervalWire, null, "bar"));
        charts.put("payroll", getDepartmentPayrollById(departmentId, startDate, endDate, stdInterval, null, "line"));
        charts.put("performance", getDepartmentPerformance(departmentId, startDate, endDate, stdInterval, null, "bar"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("departmentId", departmentId.toString());
        out.put("departmentName", deptName);
        out.put("summary", Map.of("totalEmployees", deptEmployees.size(), "activeEmployees", active, "onsite", onsite, "remote", remote));
        out.put("charts", charts);
        out.put("metadata", Map.of(
                "startDate", range.getStartDate().toString(),
                "endDate", range.getEndDate().toString(),
                "groupBy", intervalWire,
                "interval", intervalWire,
                "executionTimeMs", Math.max(0L, (System.nanoTime() - started) / 1_000_000L),
                "source", ChartResponseMapper.DATA_SOURCE
        ));
        return out;
    }

    // =========================================================================
    // 7. Employee Joining Trends, Workforce Growth & Retention / Attrition
    // =========================================================================

    public ChartResponseDto getEmployeeJoiningTrends(
            String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeOrganizationAccess();
        MetricDefinition def = metricRegistry.requireMetric("employee_joining_trends");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        List<HirePeriodAggRow> rows = repository.aggregateEmployeeHiresByPeriod(
                range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        Map<String, Long> joinedByBucket = new LinkedHashMap<>();
        long totalJoined = 0L;
        for (HirePeriodAggRow row : rows) {
            joinedByBucket.put(row.bucketKey, row.hiredTotal);
            totalJoined += row.hiredTotal;
        }
        List<Number> joinedSeries = keys.stream()
                .map(k -> (Number) joinedByBucket.getOrDefault(k, 0L))
                .collect(Collectors.toList());

        return ChartResponseBuilder.forMetric(def, resolvedChart)
                .labels(labels)
                .addDataset("Employees Joined", joinedSeries)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount((int) Math.min(Integer.MAX_VALUE, totalJoined))
                .dataAvailability(totalJoined == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .hasRecords(totalJoined > 0)
                .putExtra("totalJoinedInRange", totalJoined)
                .build();
    }

    public ChartResponseDto getWorkforceGrowth(
            String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeOrganizationAccess();
        MetricDefinition def = metricRegistry.requireMetric("workforce_growth");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        HireBaselineRow baseline = repository.aggregateEmployeeHiresBefore(range.getStartDate());
        List<HirePeriodAggRow> rows = repository.aggregateEmployeeHiresByPeriod(
                range.getStartDate(), range.getEndDate(), resolvedInterval);
        Map<String, HirePeriodAggRow> byBucket = new LinkedHashMap<>();
        for (HirePeriodAggRow r : rows) byBucket.put(r.bucketKey, r);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        long cumTotal = baseline != null ? baseline.totalCount : 0L;
        long cumActive = baseline != null ? baseline.activeCount : 0L;
        long startingHeadcount = cumTotal;
        long totalNewHires = 0L;

        List<Number> totalSeries = new ArrayList<>();
        List<Number> activeSeries = new ArrayList<>();
        List<Number> newHiresSeries = new ArrayList<>();
        Map<String, Double> periodGrowthRates = new LinkedHashMap<>();

        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            HirePeriodAggRow row = byBucket.get(k);
            long prevTotal = cumTotal;
            long added = row != null ? row.hiredTotal : 0L;
            long addedActive = row != null ? row.hiredActive : 0L;
            cumTotal += added;
            cumActive += addedActive;
            totalNewHires += added;

            totalSeries.add(cumTotal);
            activeSeries.add(cumActive);
            newHiresSeries.add(added);
            Double growthPct = prevTotal > 0 ? PeriodBucketingUtils.round2(100.0 * added / prevTotal) : null;
            periodGrowthRates.put(labels.get(i), growthPct);
        }

        Double overallGrowthPct = startingHeadcount > 0
                ? PeriodBucketingUtils.round2(100.0 * totalNewHires / startingHeadcount)
                : null;
        long endingHeadcount = cumTotal;

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount((int) Math.min(Integer.MAX_VALUE, endingHeadcount))
                .dataAvailability(endingHeadcount == 0 ? DataAvailability.NO_DATA : DataAvailability.PARTIAL)
                .hasRecords(endingHeadcount > 0)
                .schemaNote(RETENTION_SCHEMA_NOTE)
                .putExtra("startingHeadcount", startingHeadcount)
                .putExtra("endingHeadcount", endingHeadcount)
                .putExtra("netNewHiresInRange", totalNewHires)
                .putExtra("overallGrowthRatePercent", overallGrowthPct)
                .putExtra("periodGrowthRatesPercent", periodGrowthRates);

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Cumulative Active", "workforce", activeSeries)
                    .addStackedDataset("New Hires in Period", "workforce", newHiresSeries);
        } else {
            builder.addDataset("Cumulative Workforce", totalSeries)
                    .addDataset("Cumulative Active", activeSeries)
                    .addDataset("New Hires", newHiresSeries);
        }
        return builder.build();
    }

    public ChartResponseDto getRetentionAndAttrition(
            String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeOrganizationAccess();
        MetricDefinition def = metricRegistry.requireMetric("employee_retention_attrition");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        HireBaselineRow baseline = repository.aggregateEmployeeHiresBefore(range.getStartDate());
        List<HirePeriodAggRow> rows = repository.aggregateEmployeeHiresByPeriod(
                range.getStartDate(), range.getEndDate(), resolvedInterval);
        Map<String, HirePeriodAggRow> byBucket = new LinkedHashMap<>();
        for (HirePeriodAggRow r : rows) byBucket.put(r.bucketKey, r);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        long cumActive = baseline != null ? baseline.activeCount : 0L;
        long cumAttrited = baseline != null ? baseline.attritedCount : 0L;
        List<Number> activeSeries = new ArrayList<>();
        List<Number> attritedSeries = new ArrayList<>();

        for (String k : keys) {
            HirePeriodAggRow row = byBucket.get(k);
            if (row != null) {
                cumActive += row.hiredActive;
                cumAttrited += row.hiredAttrited;
            }
            activeSeries.add(cumActive);
            attritedSeries.add(cumAttrited);
        }

        long totalCohort = cumActive + cumAttrited;
        Double retentionRate = totalCohort > 0 ? PeriodBucketingUtils.round2(100.0 * cumActive / totalCohort) : null;
        Double attritionRate = totalCohort > 0 ? PeriodBucketingUtils.round2(100.0 * cumAttrited / totalCohort) : null;

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount((int) Math.min(Integer.MAX_VALUE, totalCohort))
                .dataAvailability(totalCohort == 0 ? DataAvailability.NO_DATA : DataAvailability.PARTIAL)
                .hasRecords(totalCohort > 0)
                .schemaNote(RETENTION_SCHEMA_NOTE)
                .putExtra("retentionRatePercent", retentionRate)
                .putExtra("attritionRatePercent", attritionRate);

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Active Headcount", "retention", activeSeries)
                    .addStackedDataset("Inactive / Terminated", "retention", attritedSeries);
        } else {
            builder.addDataset("Active Headcount", activeSeries)
                    .addDataset("Inactive / Terminated", attritedSeries);
        }
        return builder.build();
    }

    // =========================================================================
    // 8. Organizational Hierarchy Tree & Verified Relationship Graph (Zero PII)
    // =========================================================================

    public ChartResponseDto getOrganizationHierarchy(UUID optionalDepartmentId, String startDate, String endDate) {
        return getOrganizationHierarchyFiltered(optionalDepartmentId, startDate, endDate, null, null, null, null);
    }

    public ChartResponseDto getOrganizationHierarchyFiltered(
            UUID optionalDepartmentId, String startDate, String endDate, String locationFilter, String statusFilter) {
        return getOrganizationHierarchyFiltered(optionalDepartmentId, startDate, endDate, locationFilter, statusFilter, null, null);
    }

    public ChartResponseDto getOrganizationHierarchyFiltered(
            UUID optionalDepartmentId,
            String startDate,
            String endDate,
            String locationFilter,
            String statusFilter,
            Integer page,
            Integer size) {
        long started = System.nanoTime();
        if (optionalDepartmentId != null) {
            guard.authorizeDepartmentAccess(optionalDepartmentId);
        } else {
            guard.authorizeOrganizationAccess();
        }
        MetricDefinition def = metricRegistry.requireMetric("organization_hierarchy");
        DateRange range = validator.resolveDateRange(startDate, endDate);
        PageSpec pageSpec = validator.validatePagination(page, size, AnalyticsRequestValidator.DEFAULT_GRAPH_PAGE_SIZE);

        List<HierarchyMemberRow> rows = repository.findHierarchyMembers(optionalDepartmentId);
        Map<UUID, String> deptNames = new LinkedHashMap<>();
        Map<UUID, List<HierarchyNodeDto>> membersByDept = new LinkedHashMap<>();
        Map<UUID, Integer> activeByDept = new HashMap<>();
        List<HierarchyMemberRow> matchingEmployees = new ArrayList<>();

        for (HierarchyMemberRow r : rows) {
            deptNames.putIfAbsent(r.departmentId, r.departmentName);
            membersByDept.computeIfAbsent(r.departmentId, x -> new ArrayList<>());
            if (r.employeeId != null) {
                if (locationFilter != null && !locationFilter.equalsIgnoreCase(r.location)) continue;
                if (statusFilter != null && !statusFilter.equalsIgnoreCase(r.employmentStatus)) continue;
                matchingEmployees.add(r);
            }
        }

        int totalEmployees = matchingEmployees.size();
        int fromIdx = Math.min(totalEmployees, pageSpec.getPage() * pageSpec.getSize());
        int toIdx = Math.min(totalEmployees, fromIdx + pageSpec.getSize());
        List<HierarchyMemberRow> pageSlice = matchingEmployees.subList(fromIdx, toIdx);

        for (HierarchyMemberRow r : pageSlice) {
            if ("ACTIVE".equals(r.employmentStatus)) {
                activeByDept.merge(r.departmentId, 1, Integer::sum);
            }
            Map<String, Object> safeAttrs = new LinkedHashMap<>();
            safeAttrs.put("employeeCode", r.employeeCode);
            safeAttrs.put("employmentStatus", r.employmentStatus);
            safeAttrs.put("location", r.location);
            membersByDept.get(r.departmentId).add(new HierarchyNodeDto(
                    "emp:" + r.employeeId,
                    r.fullName,
                    (r.position == null || r.position.isBlank()) ? "Employee" : r.position,
                    1,
                    safeAttrs,
                    List.of()
            ));
        }

        List<HierarchyNodeDto> deptNodes = new ArrayList<>();
        for (Map.Entry<UUID, String> entry : deptNames.entrySet()) {
            UUID deptId = entry.getKey();
            List<HierarchyNodeDto> children = membersByDept.getOrDefault(deptId, List.of());
            int active = activeByDept.getOrDefault(deptId, 0);
            deptNodes.add(new HierarchyNodeDto(
                    "dept:" + deptId,
                    entry.getValue(),
                    "DEPARTMENT",
                    children.size(),
                    Map.of("totalMembers", children.size(), "activeMembers", active),
                    children
            ));
        }

        HierarchyNodeDto root;
        String title;
        if (optionalDepartmentId != null && deptNodes.size() == 1) {
            root = deptNodes.get(0);
            title = root.getLabel() + " — Department Hierarchy";
        } else {
            root = new HierarchyNodeDto(
                    "org:kanishk-services",
                    "Kanishk Services",
                    "ORGANIZATION",
                    pageSlice.size(),
                    Map.of("departmentCount", deptNodes.size(), "totalEmployees", totalEmployees),
                    deptNodes
            );
            title = "Organization & Department Hierarchy";
        }

        int totalPages = totalEmployees == 0 ? 0 : (int) Math.ceil((double) totalEmployees / pageSpec.getSize());
        boolean hasData = !deptNodes.isEmpty();
        return ChartResponseBuilder.forMetric(def, ChartType.HIERARCHY_TREE)
                .departmentId(optionalDepartmentId)
                .scope(optionalDepartmentId != null ? AnalyticsScope.DEPARTMENT : AnalyticsScope.ORGANIZATION)
                .title(title)
                .hierarchy(root)
                .dateRange(range)
                .interval(AggregationInterval.MONTH)
                .startedNanos(started)
                .recordCount(deptNodes.size() + pageSlice.size())
                .dataAvailability(hasData ? DataAvailability.PARTIAL : DataAvailability.NO_DATA)
                .schemaSupported(true)
                .hasRecords(hasData)
                .schemaNote(HIERARCHY_SCHEMA_NOTE)
                .putExtra("departmentCount", deptNodes.size())
                .putExtra("employeeCount", pageSlice.size())
                .putExtra("managerSubordinateSupported", false)
                .putExtra("pagination", Map.of(
                        "page", pageSpec.getPage(),
                        "size", pageSpec.getSize(),
                        "totalEmployees", totalEmployees,
                        "returnedEmployees", pageSlice.size(),
                        "totalPages", totalPages,
                        "truncated", toIdx < totalEmployees))
                .build();
    }

    public ChartResponseDto getRelationshipGraph(UUID optionalDepartmentId, String startDate, String endDate) {
        return getRelationshipGraphFiltered(optionalDepartmentId, startDate, endDate, null, null, null, null);
    }

    public ChartResponseDto getRelationshipGraphFiltered(
            UUID optionalDepartmentId, String startDate, String endDate, String locationFilter, String statusFilter) {
        return getRelationshipGraphFiltered(optionalDepartmentId, startDate, endDate, locationFilter, statusFilter, null, null);
    }

    public ChartResponseDto getRelationshipGraphFiltered(
            UUID optionalDepartmentId,
            String startDate,
            String endDate,
            String locationFilter,
            String statusFilter,
            Integer page,
            Integer size) {
        long started = System.nanoTime();
        if (optionalDepartmentId != null) {
            guard.authorizeDepartmentAccess(optionalDepartmentId);
        } else {
            guard.authorizeOrganizationAccess();
        }
        MetricDefinition def = metricRegistry.requireMetric("employee_relationship_graph");
        DateRange range = validator.resolveDateRange(startDate, endDate);
        PageSpec pageSpec = validator.validatePagination(page, size, AnalyticsRequestValidator.DEFAULT_GRAPH_PAGE_SIZE);

        List<HierarchyMemberRow> members = repository.findHierarchyMembers(optionalDepartmentId);
        List<MeetingRelationRow> meetings = repository.findVerifiedMeetingRelationships(optionalDepartmentId);
        List<EnrollmentRelationRow> enrollments = repository.findVerifiedEnrollmentRelationships(optionalDepartmentId);

        Map<String, GraphNodeDto> nodeMap = new LinkedHashMap<>();
        List<GraphEdgeDto> edges = new ArrayList<>();
        int deptCount = 0, empCount = 0, meetingCount = 0, moduleCount = 0;
        int memberEdges = 0, meetingEdges = 0, enrollmentEdges = 0;
        List<HierarchyMemberRow> matchingEmployees = new ArrayList<>();

        for (HierarchyMemberRow r : members) {
            String deptNodeId = "dept:" + r.departmentId;
            if (!nodeMap.containsKey(deptNodeId)) {
                deptCount++;
                nodeMap.put(deptNodeId, new GraphNodeDto(deptNodeId, r.departmentName, "DEPARTMENT", "Organization", null));
            }
            if (r.employeeId != null) {
                if (locationFilter != null && !locationFilter.equalsIgnoreCase(r.location)) continue;
                if (statusFilter != null && !statusFilter.equalsIgnoreCase(r.employmentStatus)) continue;
                matchingEmployees.add(r);
            }
        }

        int totalEmployees = matchingEmployees.size();
        int fromIdx = Math.min(totalEmployees, pageSpec.getPage() * pageSpec.getSize());
        int toIdx = Math.min(totalEmployees, fromIdx + pageSpec.getSize());
        List<HierarchyMemberRow> pageSlice = matchingEmployees.subList(fromIdx, toIdx);

        for (HierarchyMemberRow r : pageSlice) {
            String deptNodeId = "dept:" + r.departmentId;
            String empNodeId = "emp:" + r.employeeId;
            if (!nodeMap.containsKey(empNodeId)) {
                empCount++;
                Map<String, Object> safeAttrs = new LinkedHashMap<>();
                safeAttrs.put("employeeCode", r.employeeCode);
                safeAttrs.put("position", r.position);
                safeAttrs.put("location", r.location);
                safeAttrs.put("employmentStatus", r.employmentStatus);
                nodeMap.put(empNodeId, new GraphNodeDto(empNodeId, r.fullName, "EMPLOYEE", r.departmentName, safeAttrs));
            }
            edges.add(new GraphEdgeDto(empNodeId, deptNodeId, "MEMBER_OF", 1, "Member of " + r.departmentName));
            memberEdges++;
        }

        for (MeetingRelationRow m : meetings) {
            String empNodeId = "emp:" + m.employeeId;
            if (!nodeMap.containsKey(empNodeId)) continue;
            String mtgNodeId = "mtg:" + m.meetingId;
            if (!nodeMap.containsKey(mtgNodeId)) {
                meetingCount++;
                nodeMap.put(mtgNodeId, new GraphNodeDto(
                        mtgNodeId, m.meetingTitle, "MEETING", "Collaboration",
                        Map.of("durationMinutes", m.durationMinutes)));
            }
            edges.add(new GraphEdgeDto(empNodeId, mtgNodeId, "ATTENDS", m.durationMinutes, "Attends"));
            meetingEdges++;
        }

        for (EnrollmentRelationRow en : enrollments) {
            String empNodeId = "emp:" + en.employeeId;
            if (!nodeMap.containsKey(empNodeId)) continue;
            String modNodeId = "mod:" + en.moduleId;
            if (!nodeMap.containsKey(modNodeId)) {
                moduleCount++;
                nodeMap.put(modNodeId, new GraphNodeDto(
                        modNodeId, en.moduleTitle, "TRAINING_MODULE", "Development",
                        Map.of("mandatory", en.mandatory)));
            }
            edges.add(new GraphEdgeDto(empNodeId, modNodeId, "ENROLLED_IN", en.completionPercent, en.status));
            enrollmentEdges++;
        }

        List<GraphNodeDto> nodes = new ArrayList<>(nodeMap.values());
        boolean hasData = !nodes.isEmpty();
        int totalPages = totalEmployees == 0 ? 0 : (int) Math.ceil((double) totalEmployees / pageSpec.getSize());

        return ChartResponseBuilder.forMetric(def, ChartType.NODE_EDGE_GRAPH)
                .departmentId(optionalDepartmentId)
                .scope(optionalDepartmentId != null ? AnalyticsScope.DEPARTMENT : AnalyticsScope.ORGANIZATION)
                .nodes(nodes)
                .edges(edges)
                .dateRange(range)
                .interval(AggregationInterval.MONTH)
                .startedNanos(started)
                .recordCount(nodes.size() + edges.size())
                .dataAvailability(hasData ? DataAvailability.AVAILABLE : DataAvailability.NO_DATA)
                .schemaSupported(true)
                .hasRecords(hasData)
                .putExtra("nodeCountsByType", Map.of(
                        "DEPARTMENT", deptCount,
                        "EMPLOYEE", empCount,
                        "MEETING", meetingCount,
                        "TRAINING_MODULE", moduleCount))
                .putExtra("edgeCountsByRelation", Map.of(
                        "MEMBER_OF", memberEdges,
                        "ATTENDS", meetingEdges,
                        "ENROLLED_IN", enrollmentEdges))
                .putExtra("pagination", Map.of(
                        "page", pageSpec.getPage(),
                        "size", pageSpec.getSize(),
                        "totalEmployees", totalEmployees,
                        "returnedEmployees", pageSlice.size(),
                        "totalPages", totalPages,
                        "truncated", toIdx < totalEmployees))
                .build();
    }

    // =========================================================================
    // 9. Manager-Subordinate Relationships (Honest UNAVAILABLE — Never Fabricated)
    // =========================================================================

    public ChartResponseDto getManagerSubordinateRelationships(
            UUID optionalEmployeeId, String startDate, String endDate) {
        long started = System.nanoTime();
        if (optionalEmployeeId != null) {
            guard.authorizeEmployeeAccess(optionalEmployeeId);
        } else {
            guard.authorizeOrganizationAccess();
        }
        MetricDefinition def = metricRegistry.requireMetric("manager_subordinate_relationships");
        DateRange range = validator.resolveDateRange(startDate, endDate);

        return ChartResponseBuilder.forMetric(def, ChartType.NODE_EDGE_GRAPH)
                .employeeId(optionalEmployeeId)
                .scope(optionalEmployeeId != null ? AnalyticsScope.EMPLOYEE : AnalyticsScope.ORGANIZATION)
                .nodes(List.of())
                .edges(List.of())
                .dateRange(range)
                .interval(AggregationInterval.MONTH)
                .startedNanos(started)
                .recordCount(0)
                .dataAvailability(DataAvailability.UNAVAILABLE)
                .schemaSupported(false)
                .hasRecords(false)
                .schemaNote(REPORTING_UNAVAILABLE_NOTE)
                .putExtra("missingSchemaColumns", List.of("hr_employee.manager_id", "hr_department.parent_department_id"))
                .putExtra("supportedAlternativeEndpoints", List.of(
                        "/api/analytics/organization/hierarchy",
                        "/api/analytics/organization/relationship-graph"))
                .build();
    }

    // =========================================================================
    // 10. Organization-Wide Analytics Composite Overview
    // =========================================================================

    public Map<String, Object> getOrganizationOverview(
            String startDate, String endDate, String interval, String groupBy) {
        long started = System.nanoTime();
        guard.authorizeOrganizationAccess();
        AggregationInterval resolvedInterval = validator.resolveIntervalParam(interval, groupBy);
        String stdInterval = (resolvedInterval == AggregationInterval.DAY || resolvedInterval == AggregationInterval.WEEK)
                ? AggregationInterval.MONTH.getWireValue()
                : resolvedInterval.getWireValue();
        DateRange range = validator.resolveDateRange(startDate, endDate);

        OrganizationSummaryRow summaryRow = repository.aggregateOrganizationSummary();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalDepartments", summaryRow != null ? summaryRow.totalDepartments : 0L);
        summary.put("totalEmployees", summaryRow != null ? summaryRow.totalEmployees : 0L);
        summary.put("activeEmployees", summaryRow != null ? summaryRow.activeEmployees : 0L);
        summary.put("inactiveEmployees", summaryRow != null ? summaryRow.inactiveEmployees : 0L);
        summary.put("terminatedEmployees", summaryRow != null ? summaryRow.terminatedEmployees : 0L);
        summary.put("onsiteActive", summaryRow != null ? summaryRow.onsiteActive : 0L);
        summary.put("remoteActive", summaryRow != null ? summaryRow.remoteActive : 0L);

        Map<String, Object> charts = new LinkedHashMap<>();
        charts.put("departmentDistribution", getDepartmentDistribution(startDate, endDate, stdInterval, null, "bar"));
        charts.put("departmentAttendance", getDepartmentAttendanceAll(startDate, endDate, stdInterval, null, "bar"));
        charts.put("departmentPayrollExpenditure", getDepartmentPayrollExpenditureAll(startDate, endDate, stdInterval, null, "bar"));
        charts.put("departmentPerformance", getDepartmentPerformance(null, startDate, endDate, stdInterval, null, "bar"));
        charts.put("joiningTrends", getEmployeeJoiningTrends(startDate, endDate, stdInterval, null, "line"));
        charts.put("workforceGrowth", getWorkforceGrowth(startDate, endDate, stdInterval, null, "line"));
        charts.put("retentionAndAttrition", getRetentionAndAttrition(startDate, endDate, stdInterval, null, "line"));
        charts.put("organizationHierarchy", getOrganizationHierarchy(null, startDate, endDate));
        charts.put("relationshipGraph", getRelationshipGraph(null, startDate, endDate));
        charts.put("reportingHierarchy", getManagerSubordinateRelationships(null, startDate, endDate));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("scope", "organization");
        out.put("summary", summary);
        out.put("charts", charts);
        out.put("metadata", Map.of(
                "startDate", range.getStartDate().toString(),
                "endDate", range.getEndDate().toString(),
                "groupBy", stdInterval,
                "interval", stdInterval,
                "executionTimeMs", Math.max(0L, (System.nanoTime() - started) / 1_000_000L),
                "source", ChartResponseMapper.DATA_SOURCE
        ));
        return out;
    }

    private int computeScheduledWorkingDays(DateRange range, LocalDate today, OffsetDateTime fromTs, OffsetDateTime toTs) {
        LocalDate effectiveEnd = range.getEndDate().isAfter(today) ? today : range.getEndDate();
        if (effectiveEnd.isBefore(range.getStartDate())) return 0;
        Set<Integer> closedWeekdays = repository.findClosedWeekdays();
        Set<LocalDate> holidays = repository.findHolidayDates(fromTs, toTs);
        return PeriodBucketingUtils.countWorkingDaysByBucket(
                        range.getStartDate(), effectiveEnd, AggregationInterval.YEAR, closedWeekdays, holidays)
                .values().stream().mapToInt(Integer::intValue).sum();
    }

    private static Map<String, Object> pairLabels(List<String> labels, List<Number> values) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(labels.size(), values.size()); i++) {
            out.put(labels.get(i), values.get(i));
        }
        return out;
    }

    private static String resolveRawInterval(String interval, String groupBy) {
        return (interval != null && !interval.isBlank()) ? interval : groupBy;
    }
}
