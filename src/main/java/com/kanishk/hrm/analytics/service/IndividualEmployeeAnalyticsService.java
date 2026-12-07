package com.kanishk.hrm.analytics.service;

import com.kanishk.hrm.analytics.dto.ChartResponseDto;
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
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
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
 * Individual employee analytics backed strictly by real Supabase PostgreSQL records.
 * Enforces Clerk authentication, employee-level RBAC, MetricRegistry validation,
 * custom date ranges, multi-granularity aggregation, and zero-vs-unavailable semantics.
 */
@Service
@Transactional(readOnly = true)
public class IndividualEmployeeAnalyticsService {

    private static final String LEAVE_BALANCE_SCHEMA_NOTE =
            "Leave balance is unavailable in the current database schema: no leave entitlement, accrual, or quota table exists in schema.sql. Real utilized leave days from hr_leave are provided in metadata.extra.";
    private static final String PERFORMANCE_SCHEMA_NOTE =
            "No standalone performance_review table exists in schema.sql; metrics reflect real goal progress from hr_goal and training progress from hr_enrollment without fabricating review ratings.";

    private final AnalyticsRepository repository;
    private final AnalyticsAccessGuard guard;
    private final AnalyticsRequestValidator validator;
    private final MetricRegistry metricRegistry;

    public IndividualEmployeeAnalyticsService(
            AnalyticsRepository repository,
            AnalyticsAccessGuard guard,
            AnalyticsRequestValidator validator,
            MetricRegistry metricRegistry) {
        this.repository = repository;
        this.guard = guard;
        this.validator = validator;
        this.metricRegistry = metricRegistry;
    }

    // 1. Composite Employee Overview
    public Map<String, Object> getEmployeeOverview(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy) {
        long started = System.nanoTime();
        guard.authorizeEmployeeAccess(employeeId);
        AggregationInterval resolvedInterval = validator.resolveIntervalParam(interval, groupBy);
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        String intervalWire = resolvedInterval.getWireValue();
        String payrollInterval = (resolvedInterval == AggregationInterval.DAY || resolvedInterval == AggregationInterval.WEEK)
                ? AggregationInterval.MONTH.getWireValue()
                : intervalWire;

        Map<String, Object> charts = new LinkedHashMap<>();
        charts.put("monthlyAttendance", getAttendanceHistory(employeeId, startDate, endDate, intervalWire, null, "bar"));
        charts.put("attendanceTrends", getAttendanceTrends(employeeId, startDate, endDate, intervalWire, null, "line"));
        charts.put("attendanceDistribution", getAttendanceDistribution(employeeId, startDate, endDate, "doughnut"));
        charts.put("leaveUtilization", getLeaveUtilization(employeeId, startDate, endDate, null, null, "pie"));
        charts.put("leaveBalance", getLeaveBalance(employeeId, startDate, endDate));
        charts.put("workingHours", getWorkingHours(employeeId, startDate, endDate, intervalWire, null, "line"));
        charts.put("overtimeHistory", getOvertimeHistory(employeeId, startDate, endDate, intervalWire, null, "bar"));
        charts.put("salaryProgression", getSalaryProgression(employeeId, startDate, endDate, payrollInterval, null, "line"));
        charts.put("salaryBreakdown", getSalaryBreakdown(employeeId, startDate, endDate, "doughnut"));
        charts.put("performanceHistory", getPerformanceHistory(employeeId, startDate, endDate, payrollInterval, null, "line"));
        charts.put("goalCompletion", getTaskCompletion(employeeId, startDate, endDate, "bar"));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("employeeId", employeeId.toString());
        response.put("employee", repository.findEmployeeSummary(employeeId));
        response.put("charts", charts);
        response.put("metadata", Map.of(
                "startDate", range.getStartDate().toString(),
                "endDate", range.getEndDate().toString(),
                "groupBy", intervalWire,
                "interval", intervalWire,
                "executionTimeMs", Math.max(0L, (System.nanoTime() - started) / 1_000_000L),
                "source", ChartResponseMapper.DATA_SOURCE
        ));
        return response;
    }

    // 2. Attendance History (Daily, Weekly, Monthly, Quarterly, Yearly)
    public ChartResponseDto getAttendanceHistory(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeEmployeeAccess(employeeId);
        MetricDefinition def = metricRegistry.requireMetric("attendance_history");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        AttendanceComputed computed = computeAttendance(employeeId, range, resolvedInterval);
        List<String> labels = computed.keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        List<Number> presentSeries = new ArrayList<>();
        List<Number> absentSeries = new ArrayList<>();
        List<Number> leaveSeries = new ArrayList<>();
        int totalPresent = 0;
        int totalAbsent = 0;
        int totalLeave = 0;

        for (String k : computed.keys) {
            int present = computed.presentDaysByBucket.getOrDefault(k, Set.of()).size();
            int leave = computed.leaveDaysByBucket.getOrDefault(k, Set.of()).size();
            int scheduled = computed.scheduledWorkingDaysByBucket.getOrDefault(k, 0);
            int absent = Math.max(0, scheduled - present - leave);
            presentSeries.add(present);
            absentSeries.add(absent);
            leaveSeries.add(leave);
            totalPresent += present;
            totalAbsent += absent;
            totalLeave += leave;
        }

        int totalRecords = computed.sessionSummary.totalSessions + computed.approvedLeaveRecords;
        DataAvailability availability = totalRecords == 0
                ? DataAvailability.NO_DATA
                : (computed.sessionSummary.openSessions > 0 ? DataAvailability.PARTIAL : DataAvailability.AVAILABLE);

        String title = resolvedChart == ChartType.LINE ? "Attendance Trends"
                : (resolvedInterval == AggregationInterval.MONTH ? "Monthly Attendance" : "Attendance History");

        ChartResponseBuilder builder = ChartResponseBuilder.of(resolvedChart)
                .employeeId(employeeId)
                .scope(AnalyticsScope.EMPLOYEE)
                .metric("attendance_history")
                .title(title)
                .unit("days")
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(totalRecords)
                .dataAvailability(availability)
                .schemaSupported(true)
                .hasRecords(totalRecords > 0)
                .putExtra("scheduledWorkingDays", computed.totalScheduledWorkingDays)
                .putExtra("totalPresentDays", totalPresent)
                .putExtra("totalAbsentDays", totalAbsent)
                .putExtra("totalApprovedLeaveDays", totalLeave)
                .putExtra("openSessions", computed.sessionSummary.openSessions)
                .putExtra("onsiteSessions", computed.sessionSummary.onsiteSessions)
                .putExtra("remoteSessions", computed.sessionSummary.remoteSessions);

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Days Present", "attendance", presentSeries)
                    .addStackedDataset("Days Absent", "attendance", absentSeries)
                    .addStackedDataset("Approved Leave", "attendance", leaveSeries);
        } else {
            builder.addDataset("Days Present", presentSeries)
                    .addDataset("Days Absent", absentSeries)
                    .addDataset("Approved Leave", leaveSeries);
        }
        return builder.build();
    }

    // 3. Monthly / Period Attendance Trends (Attendance Rate % + Present Days)
    public ChartResponseDto getAttendanceTrends(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeEmployeeAccess(employeeId);
        MetricDefinition def = metricRegistry.requireMetric("attendance_trends");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        AttendanceComputed computed = computeAttendance(employeeId, range, resolvedInterval);
        List<String> labels = computed.keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        List<Number> rateSeries = new ArrayList<>();
        List<Number> presentSeries = new ArrayList<>();
        List<ScatterPointDto> scatterPoints = new ArrayList<>();
        int totalPresent = 0;

        for (int idx = 0; idx < computed.keys.size(); idx++) {
            String k = computed.keys.get(idx);
            int present = computed.presentDaysByBucket.getOrDefault(k, Set.of()).size();
            int scheduled = computed.scheduledWorkingDaysByBucket.getOrDefault(k, 0);
            totalPresent += present;
            presentSeries.add(present);
            // Distinguish zero scheduled working days (null = unavailable) from 0.0% actual attendance
            Double rate = scheduled > 0
                    ? PeriodBucketingUtils.round2(100.0 * Math.min(present, scheduled) / scheduled)
                    : null;
            rateSeries.add(rate);
            if (rate != null) {
                scatterPoints.add(new ScatterPointDto(
                        idx + 1, rate, labels.get(idx),
                        Map.of("daysPresent", present, "scheduledWorkingDays", scheduled)));
            }
        }

        int totalRecords = computed.sessionSummary.totalSessions + computed.approvedLeaveRecords;
        DataAvailability availability = totalRecords == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE;
        Double overallRate = computed.totalScheduledWorkingDays > 0
                ? PeriodBucketingUtils.round2(100.0 * Math.min(totalPresent, computed.totalScheduledWorkingDays)
                        / computed.totalScheduledWorkingDays)
                : null;

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(totalRecords)
                .dataAvailability(availability)
                .hasRecords(totalRecords > 0)
                .putExtra("scheduledWorkingDays", computed.totalScheduledWorkingDays)
                .putExtra("totalPresentDays", totalPresent)
                .putExtra("overallAttendanceRatePercent", overallRate);

        if (resolvedChart == ChartType.SCATTER) {
            builder.addScatterDataset("Attendance Rate (%)", scatterPoints);
        } else {
            builder.addDataset("Attendance Rate (%)", rateSeries)
                    .addDataset("Days Present", presentSeries);
        }
        return builder.build();
    }

    // 4. Present vs Absent Days Distribution
    public ChartResponseDto getAttendanceDistribution(
            UUID employeeId, String startDate, String endDate, String chartType) {
        long started = System.nanoTime();
        guard.authorizeEmployeeAccess(employeeId);
        MetricDefinition def = metricRegistry.requireMetric("present_vs_absent");
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        AttendanceComputed computed = computeAttendance(employeeId, range, AggregationInterval.MONTH);
        int totalPresent = computed.presentDaysByBucket.values().stream().mapToInt(Set::size).sum();
        int totalLeave = computed.leaveDaysByBucket.values().stream().mapToInt(Set::size).sum();
        int totalWorking = computed.totalScheduledWorkingDays;
        int totalAbsent = Math.max(0, totalWorking - totalPresent - totalLeave);
        int totalRecords = computed.sessionSummary.totalSessions + computed.approvedLeaveRecords;

        Double attendanceRate = totalWorking > 0
                ? PeriodBucketingUtils.round2(100.0 * Math.min(totalPresent, totalWorking) / totalWorking)
                : null;

        return ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .labels(List.of("Days Present", "Approved Leave", "Days Absent"))
                .addDataset("Attendance Breakdown", List.of(totalPresent, totalLeave, totalAbsent))
                .dateRange(range)
                .interval(AggregationInterval.MONTH)
                .startedNanos(started)
                .recordCount(totalRecords)
                .dataAvailability(totalRecords == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .hasRecords(totalRecords > 0)
                .putExtra("scheduledWorkingDays", totalWorking)
                .putExtra("attendanceRatePercent", attendanceRate)
                .putExtra("openSessions", computed.sessionSummary.openSessions)
                .build();
    }

    // 5. Leave Utilization (SQL-aggregated by leave type, or time-bucketed when interval specified)
    public ChartResponseDto getLeaveUtilization(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        return getLeaveUtilizationFiltered(employeeId, startDate, endDate, interval, groupBy, chartType, null, null);
    }

    public ChartResponseDto getLeaveUtilizationFiltered(
            UUID employeeId,
            String startDate,
            String endDate,
            String interval,
            String groupBy,
            String chartType,
            String leaveTypeFilter,
            String leaveStatusFilter) {
        long started = System.nanoTime();
        guard.authorizeEmployeeAccess(employeeId);
        MetricDefinition def = metricRegistry.requireMetric("leave_utilization");
        boolean timeBucketed = (interval != null && !interval.isBlank()) || (groupBy != null && !groupBy.isBlank());
        AggregationInterval resolvedInterval = timeBucketed
                ? metricRegistry.resolveAndValidateInterval(def, resolveRawInterval(interval, groupBy))
                : AggregationInterval.MONTH;
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        List<LeaveTypeAggRow> rows = repository.aggregateEmployeeLeaveByType(
                employeeId, range.getStartDate(), range.getEndDate());

        int approvedRequests = 0;
        int pendingRequests = 0;
        int rejectedRequests = 0;
        int cancelledRequests = 0;
        long totalApprovedDays = 0L;
        long totalPendingDays = 0L;
        int totalRequests = 0;

        Map<String, Long> approvedByType = new LinkedHashMap<>();
        Map<String, Long> pendingByType = new LinkedHashMap<>();
        Map<String, Long> totalByType = new LinkedHashMap<>();

        for (LeaveTypeAggRow row : rows) {
            if (leaveTypeFilter != null && !leaveTypeFilter.equalsIgnoreCase(row.type)) continue;
            if (leaveStatusFilter != null && !leaveStatusFilter.equalsIgnoreCase(row.status)) continue;
            totalRequests += row.requestCount;
            switch (row.status) {
                case "APPROVED":
                    approvedRequests += row.requestCount;
                    totalApprovedDays += row.overlapDays;
                    approvedByType.merge(row.type, row.overlapDays, Long::sum);
                    totalByType.merge(row.type, row.overlapDays, Long::sum);
                    break;
                case "PENDING":
                    pendingRequests += row.requestCount;
                    totalPendingDays += row.overlapDays;
                    pendingByType.merge(row.type, row.overlapDays, Long::sum);
                    totalByType.merge(row.type, row.overlapDays, Long::sum);
                    break;
                case "REJECTED":
                    rejectedRequests += row.requestCount;
                    if ("REJECTED".equalsIgnoreCase(leaveStatusFilter)) {
                        totalByType.merge(row.type, row.overlapDays, Long::sum);
                    }
                    break;
                case "CANCELLED":
                    cancelledRequests += row.requestCount;
                    if ("CANCELLED".equalsIgnoreCase(leaveStatusFilter)) {
                        totalByType.merge(row.type, row.overlapDays, Long::sum);
                    }
                    break;
                default:
                    totalByType.merge(row.type, row.overlapDays, Long::sum);
                    break;
            }
        }

        int matchingRequests = leaveStatusFilter != null ? totalRequests : (approvedRequests + pendingRequests);
        DataAvailability availability = matchingRequests == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE;

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(totalRequests)
                .dataAvailability(availability)
                .hasRecords(matchingRequests > 0)
                .putExtra("approvedRequests", approvedRequests)
                .putExtra("pendingRequests", pendingRequests)
                .putExtra("rejectedRequests", rejectedRequests)
                .putExtra("cancelledRequests", cancelledRequests)
                .putExtra("totalApprovedDays", totalApprovedDays)
                .putExtra("totalPendingDays", totalPendingDays);

        if (timeBucketed && (resolvedChart == ChartType.BAR || resolvedChart == ChartType.STACKED_BAR)) {
            List<LeaveRecord> leaves = repository.findLeavesForEmployee(employeeId, range.getStartDate(), range.getEndDate());
            List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
            List<String> labels = keys.stream()
                    .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                    .collect(Collectors.toList());
            Map<String, Long> approvedBuckets = new LinkedHashMap<>();
            Map<String, Long> pendingBuckets = new LinkedHashMap<>();
            for (String k : keys) {
                approvedBuckets.put(k, 0L);
                pendingBuckets.put(k, 0L);
            }
            for (LeaveRecord l : leaves) {
                String typeName = (l.type == null || l.type.isBlank()) ? "Other" : l.type.trim();
                if (leaveTypeFilter != null && !leaveTypeFilter.equalsIgnoreCase(typeName)) continue;
                if (leaveStatusFilter != null && !leaveStatusFilter.equalsIgnoreCase(l.status)) continue;
                boolean isApproved = "APPROVED".equalsIgnoreCase(l.status);
                boolean isPending = "PENDING".equalsIgnoreCase(l.status);
                if (!isApproved && !isPending) continue;
                LocalDate cur = l.startDate.isBefore(range.getStartDate()) ? range.getStartDate() : l.startDate;
                LocalDate end = l.endDate.isAfter(range.getEndDate()) ? range.getEndDate() : l.endDate;
                while (!cur.isAfter(end)) {
                    String k = PeriodBucketingUtils.bucketKey(cur, resolvedInterval);
                    if (isApproved && approvedBuckets.containsKey(k)) {
                        approvedBuckets.put(k, approvedBuckets.get(k) + 1L);
                    } else if (isPending && pendingBuckets.containsKey(k)) {
                        pendingBuckets.put(k, pendingBuckets.get(k) + 1L);
                    }
                    cur = cur.plusDays(1);
                }
            }
            List<Number> appSeries = keys.stream().map(k -> (Number) approvedBuckets.get(k)).collect(Collectors.toList());
            List<Number> pendSeries = keys.stream().map(k -> (Number) pendingBuckets.get(k)).collect(Collectors.toList());
            builder.labels(labels);
            if (resolvedChart == ChartType.STACKED_BAR) {
                builder.addStackedDataset("Approved Leave Days", "leaves", appSeries)
                        .addStackedDataset("Pending Leave Days", "leaves", pendSeries);
            } else {
                builder.addDataset("Approved Leave Days", appSeries)
                        .addDataset("Pending Leave Days", pendSeries);
            }
            return builder.build();
        }

        List<String> labels = new ArrayList<>(totalByType.keySet());
        builder.labels(labels);
        if (resolvedChart == ChartType.STACKED_BAR) {
            List<Number> appSeries = labels.stream().map(t -> (Number) approvedByType.getOrDefault(t, 0L)).collect(Collectors.toList());
            List<Number> pendSeries = labels.stream().map(t -> (Number) pendingByType.getOrDefault(t, 0L)).collect(Collectors.toList());
            builder.addStackedDataset("Approved Leave Days", "leaves", appSeries)
                    .addStackedDataset("Pending Leave Days", "leaves", pendSeries);
        } else {
            List<Number> values = labels.stream().map(t -> (Number) totalByType.get(t)).collect(Collectors.toList());
            builder.addDataset("Leave Days", values);
        }
        return builder.build();
    }

    // 6. Leave Balance (Explicitly UNAVAILABLE in current schema — never fabricates quotas!)
    public ChartResponseDto getLeaveBalance(UUID employeeId, String startDate, String endDate) {
        long started = System.nanoTime();
        guard.authorizeEmployeeAccess(employeeId);
        MetricDefinition def = metricRegistry.requireMetric("leave_balance");
        DateRange range = validator.resolveDateRange(startDate, endDate);

        List<LeaveTypeAggRow> rows = repository.aggregateEmployeeLeaveByType(
                employeeId, range.getStartDate(), range.getEndDate());
        long approvedDays = 0L;
        long pendingDays = 0L;
        for (LeaveTypeAggRow row : rows) {
            if ("APPROVED".equals(row.status)) approvedDays += row.overlapDays;
            else if ("PENDING".equals(row.status)) pendingDays += row.overlapDays;
        }

        return ChartResponseBuilder.forMetric(def)
                .employeeId(employeeId)
                .labels(List.of())
                .datasets(List.of())
                .dateRange(range)
                .interval(AggregationInterval.YEAR)
                .startedNanos(started)
                .recordCount(0)
                .dataAvailability(DataAvailability.UNAVAILABLE)
                .schemaSupported(false)
                .hasRecords(false)
                .schemaNote(LEAVE_BALANCE_SCHEMA_NOTE)
                .putExtra("utilizedApprovedDays", approvedDays)
                .putExtra("utilizedPendingDays", pendingDays)
                .putExtra("remainingBalance", null)
                .putExtra("missingSchemaRequirement", "No leave entitlement or quota table exists in schema.sql")
                .build();
    }

    // 7. Monthly / Period Working Hours (Daily, Weekly, Monthly, Quarterly, Yearly)
    public ChartResponseDto getWorkingHours(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeEmployeeAccess(employeeId);
        MetricDefinition def = metricRegistry.requireMetric("monthly_working_hours");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        ZoneId zone = validator.getZone();
        OffsetDateTime fromTs = range.getStartDate().atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime toTs = range.getEndDate().plusDays(1).atStartOfDay(zone).toOffsetDateTime();

        SessionSummaryRow summary = repository.aggregateEmployeeSessionSummary(employeeId, fromTs, toTs);
        List<SessionRecord> sessions = repository.findSessionsForEmployee(employeeId, fromTs, toTs);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        Map<String, Long> secondsByBucket = new LinkedHashMap<>();
        for (String k : keys) secondsByBucket.put(k, 0L);

        long totalClosedSeconds = 0L;
        for (SessionRecord s : sessions) {
            if (s.clockInAt == null || s.clockOutAt == null) continue;
            LocalDate day = s.clockInAt.atZoneSameInstant(zone).toLocalDate();
            String k = PeriodBucketingUtils.bucketKey(day, resolvedInterval);
            if (secondsByBucket.containsKey(k)) {
                long sec = Math.max(0L, Duration.between(s.clockInAt, s.clockOutAt).getSeconds());
                secondsByBucket.put(k, secondsByBucket.get(k) + sec);
                totalClosedSeconds += sec;
            }
        }

        List<Number> hoursSeries = new ArrayList<>();
        List<ScatterPointDto> scatterPoints = new ArrayList<>();
        int activeBuckets = 0;
        for (int idx = 0; idx < keys.size(); idx++) {
            double hrs = PeriodBucketingUtils.round2(secondsByBucket.get(keys.get(idx)) / 3600.0);
            hoursSeries.add(hrs);
            if (hrs > 0.0) {
                activeBuckets++;
                scatterPoints.add(new ScatterPointDto(idx + 1, hrs, labels.get(idx)));
            }
        }

        DataAvailability availability = summary.totalSessions == 0
                ? DataAvailability.NO_DATA
                : (summary.openSessions > 0 ? DataAvailability.PARTIAL : DataAvailability.AVAILABLE);
        String note = summary.openSessions > 0
                ? summary.openSessions + " open session(s) without clock_out_at excluded from logged hours."
                : null;
        double totalHours = PeriodBucketingUtils.round2(totalClosedSeconds / 3600.0);
        Double avgPerActiveBucket = activeBuckets > 0
                ? PeriodBucketingUtils.round2(totalHours / activeBuckets)
                : null;

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .title(resolvedInterval == AggregationInterval.MONTH ? "Monthly Working Hours" : "Working Hours History")
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(summary.totalSessions)
                .dataAvailability(availability)
                .hasRecords(summary.totalSessions > 0)
                .schemaNote(note)
                .putExtra("totalLoggedHours", totalHours)
                .putExtra("closedSessions", summary.closedSessions)
                .putExtra("openSessions", summary.openSessions)
                .putExtra("averageHoursPerActivePeriod", avgPerActiveBucket);

        if (resolvedChart == ChartType.SCATTER) {
            builder.addScatterDataset("Logged Hours", scatterPoints);
        } else {
            builder.addDataset("Logged Hours", hoursSeries);
        }
        return builder.build();
    }

    // 8. Overtime History (SQL-aggregated from hr_sheet)
    public ChartResponseDto getOvertimeHistory(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeEmployeeAccess(employeeId);
        MetricDefinition def = metricRegistry.requireMetric("overtime_history");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRangeForInterval(startDate, endDate, resolvedInterval);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        List<TimesheetPeriodAggRow> rows = repository.aggregateEmployeeTimesheetsByPeriod(
                employeeId, range.getStartDate(), range.getEndDate(), resolvedInterval);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        Map<String, Double> overtimeByBucket = new LinkedHashMap<>();
        Map<String, Double> regularByBucket = new LinkedHashMap<>();
        for (String k : keys) {
            overtimeByBucket.put(k, 0.0);
            regularByBucket.put(k, 0.0);
        }

        int totalSheets = 0;
        int approvedSheets = 0;
        double totalOvertime = 0.0;
        double totalRegular = 0.0;
        for (TimesheetPeriodAggRow row : rows) {
            totalSheets += row.sheetCount;
            approvedSheets += row.approvedCount;
            double ot = row.overtimeHours.doubleValue();
            double reg = row.regularHours.doubleValue();
            totalOvertime += ot;
            totalRegular += reg;
            if (overtimeByBucket.containsKey(row.bucketKey)) {
                overtimeByBucket.put(row.bucketKey, overtimeByBucket.get(row.bucketKey) + ot);
                regularByBucket.put(row.bucketKey, regularByBucket.get(row.bucketKey) + reg);
            }
        }

        List<Number> otSeries = keys.stream()
                .map(k -> (Number) PeriodBucketingUtils.round2(overtimeByBucket.get(k)))
                .collect(Collectors.toList());
        List<Number> regSeries = keys.stream()
                .map(k -> (Number) PeriodBucketingUtils.round2(regularByBucket.get(k)))
                .collect(Collectors.toList());

        DataAvailability availability = totalSheets == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE;

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(totalSheets)
                .dataAvailability(availability)
                .hasRecords(totalSheets > 0)
                .putExtra("totalOvertimeHours", PeriodBucketingUtils.round2(totalOvertime))
                .putExtra("totalRegularHours", PeriodBucketingUtils.round2(totalRegular))
                .putExtra("approvedTimesheets", approvedSheets);

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Overtime Hours", "hours", otSeries)
                    .addStackedDataset("Regular Hours", "hours", regSeries);
        } else {
            builder.addDataset("Overtime Hours", otSeries)
                    .addDataset("Regular Hours", regSeries);
        }
        return builder.build();
    }

    // 9. Salary Progression (SQL-aggregated from hr_payroll JOIN hr_sheet)
    public ChartResponseDto getSalaryProgression(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeSensitiveEmployeeAccess(employeeId, "payroll");
        MetricDefinition def = metricRegistry.requireMetric("salary_progression");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        List<PayrollPeriodAggRow> rows = repository.aggregateEmployeePayrollByPeriod(
                employeeId, range.getStartDate(), range.getEndDate(), resolvedInterval);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        Map<String, PayrollPeriodAggRow> byBucket = new LinkedHashMap<>();
        int totalRecords = 0;
        long totalGross = 0L;
        long totalNet = 0L;
        long totalDeductions = 0L;
        String currency = null;
        for (PayrollPeriodAggRow row : rows) {
            byBucket.put(row.bucketKey, row);
            totalRecords += row.recordCount;
            totalGross += row.grossPay;
            totalNet += row.netPay;
            totalDeductions += row.deductions;
            if (currency == null && row.currency != null && !row.currency.isBlank()) {
                currency = row.currency;
            }
        }

        // Distinguish periods without payroll records (null) from recorded payroll runs
        List<Number> grossSeries = new ArrayList<>();
        List<Number> netSeries = new ArrayList<>();
        int bucketsWithPayroll = 0;
        for (String k : keys) {
            PayrollPeriodAggRow row = byBucket.get(k);
            if (row == null || row.recordCount == 0) {
                grossSeries.add(null);
                netSeries.add(null);
            } else {
                bucketsWithPayroll++;
                grossSeries.add(PeriodBucketingUtils.minorToMajor(row.grossPay));
                netSeries.add(PeriodBucketingUtils.minorToMajor(row.netPay));
            }
        }

        String suffix = currency != null ? " (" + currency + ")" : "";
        DataAvailability availability = totalRecords == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE;

        return ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .unit(currency != null ? currency : "currency")
                .labels(labels)
                .addDataset("Gross Pay" + suffix, grossSeries)
                .addDataset("Net Pay" + suffix, netSeries)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(totalRecords)
                .dataAvailability(availability)
                .hasRecords(totalRecords > 0)
                .currency(currency)
                .putExtra("bucketsWithPayroll", bucketsWithPayroll)
                .putExtra("totalGrossPay", totalRecords > 0 ? PeriodBucketingUtils.minorToMajor(totalGross) : null)
                .putExtra("totalNetPay", totalRecords > 0 ? PeriodBucketingUtils.minorToMajor(totalNet) : null)
                .putExtra("totalDeductions", totalRecords > 0 ? PeriodBucketingUtils.minorToMajor(totalDeductions) : null)
                .build();
    }

    // 10. Salary Component Breakdown (SQL-aggregated from hr_payroll JOIN hr_sheet)
    public ChartResponseDto getSalaryBreakdown(
            UUID employeeId, String startDate, String endDate, String chartType) {
        long started = System.nanoTime();
        guard.authorizeSensitiveEmployeeAccess(employeeId, "payroll");
        MetricDefinition def = metricRegistry.requireMetric("salary_component_breakdown");
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        PayrollComponentAggRow agg = repository.aggregateEmployeePayrollComponents(
                employeeId, range.getStartDate(), range.getEndDate());

        boolean hasData = agg != null && agg.recordCount > 0;
        String currency = hasData ? agg.currency : null;
        DataAvailability availability = hasData ? DataAvailability.AVAILABLE : DataAvailability.NO_DATA;

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .unit(currency != null ? currency : "currency")
                .labels(List.of("Regular Pay", "Overtime Pay", "Deductions"))
                .dateRange(range)
                .interval(AggregationInterval.MONTH)
                .startedNanos(started)
                .recordCount(hasData ? agg.recordCount : 0)
                .dataAvailability(availability)
                .hasRecords(hasData)
                .currency(currency)
                .putExtra("approvedPayrollRecords", hasData ? agg.approvedCount : 0)
                .putExtra("totalGrossPay", hasData ? PeriodBucketingUtils.minorToMajor(agg.grossPay) : null)
                .putExtra("totalNetPay", hasData ? PeriodBucketingUtils.minorToMajor(agg.netPay) : null);

        if (hasData) {
            double reg = PeriodBucketingUtils.minorToMajor(agg.regularPay);
            double ot = PeriodBucketingUtils.minorToMajor(agg.overtimePay);
            double ded = PeriodBucketingUtils.minorToMajor(agg.deductions);
            if (resolvedChart == ChartType.STACKED_BAR) {
                builder.addStackedDataset("Regular Pay (" + currency + ")", "salary", List.of(reg, 0.0, 0.0))
                        .addStackedDataset("Overtime Pay (" + currency + ")", "salary", List.of(0.0, ot, 0.0))
                        .addStackedDataset("Deductions (" + currency + ")", "salary", List.of(0.0, 0.0, ded));
            } else {
                builder.addDataset("Amount (" + currency + ")", List.of(reg, ot, ded));
            }
        }
        return builder.build();
    }

    // 11. Performance Review History (Schema-honest proxy from hr_goal + hr_enrollment)
    public ChartResponseDto getPerformanceHistory(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String chartType) {
        long started = System.nanoTime();
        guard.authorizeSensitiveEmployeeAccess(employeeId, "performance");
        MetricDefinition def = metricRegistry.requireMetric("performance_history");
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(
                def, resolveRawInterval(interval, groupBy));
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        List<GoalPeriodAggRow> rows = repository.aggregateEmployeeGoalsByPeriod(
                employeeId, range.getStartDate(), range.getEndDate(), resolvedInterval);
        EnrollmentSummaryAggRow training = repository.aggregateEmployeeEnrollmentSummary(employeeId);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), resolvedInterval);
        List<String> labels = keys.stream()
                .map(k -> PeriodBucketingUtils.bucketLabel(k, resolvedInterval))
                .collect(Collectors.toList());

        Map<String, GoalPeriodAggRow> byBucket = new LinkedHashMap<>();
        int totalGoals = 0;
        int totalCompleted = 0;
        for (GoalPeriodAggRow row : rows) {
            byBucket.put(row.bucketKey, row);
            totalGoals += row.goalCount;
            totalCompleted += row.completedCount;
        }

        List<Number> avgSeries = new ArrayList<>();
        Map<String, Integer> goalCountsByLabel = new LinkedHashMap<>();
        List<ScatterPointDto> scatterPoints = new ArrayList<>();
        for (int idx = 0; idx < keys.size(); idx++) {
            String k = keys.get(idx);
            String label = labels.get(idx);
            GoalPeriodAggRow row = byBucket.get(k);
            if (row == null || row.goalCount == 0 || row.avgProgressPercent == null) {
                // Distinguish "no goals due in period" (null) from 0.0% recorded progress
                avgSeries.add(null);
                goalCountsByLabel.put(label, 0);
            } else {
                double avg = PeriodBucketingUtils.round2(row.avgProgressPercent);
                avgSeries.add(avg);
                goalCountsByLabel.put(label, row.goalCount);
                scatterPoints.add(new ScatterPointDto(
                        idx + 1, avg, label, Map.of("goalCount", row.goalCount, "completedCount", row.completedCount)));
            }
        }

        boolean hasAnyRecords = totalGoals > 0 || (training != null && training.totalEnrollments > 0);
        DataAvailability availability = hasAnyRecords ? DataAvailability.PARTIAL : DataAvailability.NO_DATA;

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .labels(labels)
                .dateRange(range)
                .interval(resolvedInterval)
                .startedNanos(started)
                .recordCount(totalGoals)
                .dataAvailability(availability)
                .schemaSupported(true)
                .hasRecords(hasAnyRecords)
                .schemaNote(PERFORMANCE_SCHEMA_NOTE)
                .putExtra("totalGoalsInRange", totalGoals)
                .putExtra("completedGoalsInRange", totalCompleted)
                .putExtra("goalCountByPeriod", goalCountsByLabel)
                .putExtra("trainingEnrollments", training != null ? training.totalEnrollments : 0)
                .putExtra("trainingCompleted", training != null ? training.completedEnrollments : 0)
                .putExtra("trainingAverageCompletionPercent",
                        (training != null && training.avgCompletionPercent != null)
                                ? PeriodBucketingUtils.round2(training.avgCompletionPercent) : null);

        if (resolvedChart == ChartType.SCATTER) {
            builder.addScatterDataset("Average Goal Progress (%)", scatterPoints);
        } else {
            builder.addDataset("Average Goal Progress (%)", avgSeries);
        }
        return builder.build();
    }

    // 12. Task / Goal Completion Statistics (SQL-aggregated from hr_goal + training summary)
    public ChartResponseDto getTaskCompletion(
            UUID employeeId, String startDate, String endDate, String chartType) {
        return getTaskCompletionFiltered(employeeId, startDate, endDate, chartType, null);
    }

    public ChartResponseDto getTaskCompletionFiltered(
            UUID employeeId, String startDate, String endDate, String chartType, String priorityFilter) {
        long started = System.nanoTime();
        guard.authorizeSensitiveEmployeeAccess(employeeId, "performance");
        MetricDefinition def = metricRegistry.requireMetric("task_completion");
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        LocalDate today = LocalDate.now(validator.getZone());
        GoalStatsAggRow stats = repository.aggregateEmployeeGoalStats(
                employeeId, range.getStartDate(), range.getEndDate(), today, priorityFilter);
        EnrollmentSummaryAggRow training = repository.aggregateEmployeeEnrollmentSummary(employeeId);

        int total = stats != null ? stats.totalGoals : 0;
        int completed = stats != null ? stats.completedGoals : 0;
        int inProgress = stats != null ? stats.inProgressGoals : 0;
        int pending = stats != null ? stats.pendingGoals : 0;
        int overdue = stats != null ? stats.overdueGoals : 0;

        Double completionRate = total > 0 ? PeriodBucketingUtils.round2(100.0 * completed / total) : null;
        Double avgProgress = (stats != null && stats.avgProgressPercent != null)
                ? PeriodBucketingUtils.round2(stats.avgProgressPercent)
                : null;
        DataAvailability availability = total == 0 ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE;

        Map<String, Integer> priorityBreakdown = new LinkedHashMap<>();
        priorityBreakdown.put("HIGH", stats != null ? stats.highPriority : 0);
        priorityBreakdown.put("MEDIUM", stats != null ? stats.mediumPriority : 0);
        priorityBreakdown.put("LOW", stats != null ? stats.lowPriority : 0);

        ChartResponseBuilder builder = ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .labels(List.of("Completed (100%)", "In Progress (1-99%)", "Pending (0%)"))
                .dateRange(range)
                .interval(AggregationInterval.MONTH)
                .startedNanos(started)
                .recordCount(total)
                .dataAvailability(availability)
                .hasRecords(total > 0)
                .schemaNote(PERFORMANCE_SCHEMA_NOTE)
                .putExtra("totalGoals", total)
                .putExtra("overdueGoals", overdue)
                .putExtra("completionRatePercent", completionRate)
                .putExtra("averageProgressPercent", avgProgress)
                .putExtra("priorityBreakdown", priorityBreakdown)
                .putExtra("trainingEnrollments", training != null ? training.totalEnrollments : 0)
                .putExtra("trainingCompleted", training != null ? training.completedEnrollments : 0);

        if (resolvedChart == ChartType.STACKED_BAR) {
            builder.addStackedDataset("Completed", "tasks", List.of(completed, 0, 0))
                    .addStackedDataset("In Progress", "tasks", List.of(0, inProgress, 0))
                    .addStackedDataset("Pending", "tasks", List.of(0, 0, pending));
        } else {
            builder.addDataset("Goals", List.of(completed, inProgress, pending));
        }
        return builder.build();
    }

    // 13. Training Completion Progress (from hr_enrollment JOIN hr_module)
    public ChartResponseDto getTrainingCompletion(
            UUID employeeId, String startDate, String endDate, String chartType) {
        long started = System.nanoTime();
        guard.authorizeSensitiveEmployeeAccess(employeeId, "performance");
        MetricDefinition def = metricRegistry.requireMetric("training_completion");
        DateRange range = validator.resolveDateRange(startDate, endDate);
        ChartType resolvedChart = metricRegistry.resolveAndValidateChartType(def, chartType);

        List<EnrollmentRecord> enrollments = repository.findEnrollmentsForEmployee(employeeId);
        List<String> labels = enrollments.stream().map(e -> e.moduleTitle).collect(Collectors.toList());
        List<Number> pct = enrollments.stream().map(e -> (Number) e.completionPercent).collect(Collectors.toList());
        int completedCount = (int) enrollments.stream()
                .filter(e -> "COMPLETED".equalsIgnoreCase(e.status) || "APPROVED".equalsIgnoreCase(e.status))
                .count();
        Double avg = enrollments.isEmpty() ? null
                : PeriodBucketingUtils.round2(enrollments.stream().mapToInt(e -> e.completionPercent).average().orElse(0.0));

        return ChartResponseBuilder.forMetric(def, resolvedChart)
                .employeeId(employeeId)
                .labels(labels)
                .addDataset("Completion %", pct)
                .dateRange(range)
                .interval(AggregationInterval.MONTH)
                .startedNanos(started)
                .recordCount(enrollments.size())
                .dataAvailability(enrollments.isEmpty() ? DataAvailability.NO_DATA : DataAvailability.AVAILABLE)
                .hasRecords(!enrollments.isEmpty())
                .schemaNote(PERFORMANCE_SCHEMA_NOTE)
                .putExtra("completedModules", completedCount)
                .putExtra("averageCompletionPercent", avg)
                .build();
    }

    // Unified router helpers for backwards-compatible parameterized endpoints
    public ChartResponseDto getEmployeeAttendance(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String metric, String chartType) {
        String normalizedMetric = metric == null ? "" : metric.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if ("trends".equals(normalizedMetric) || "attendance_trends".equals(normalizedMetric)) {
            return getAttendanceTrends(employeeId, startDate, endDate, interval, groupBy, chartType);
        }
        if ("distribution".equals(normalizedMetric) || "present_vs_absent".equals(normalizedMetric)
                || "doughnut".equalsIgnoreCase(chartType) || "pie".equalsIgnoreCase(chartType)) {
            return getAttendanceDistribution(employeeId, startDate, endDate, chartType);
        }
        return getAttendanceHistory(employeeId, startDate, endDate, interval, groupBy, chartType);
    }

    public ChartResponseDto getEmployeeLeaves(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String metric, String chartType) {
        String normalizedMetric = metric == null ? "" : metric.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if ("balance".equals(normalizedMetric) || "leave_balance".equals(normalizedMetric)) {
            return getLeaveBalance(employeeId, startDate, endDate);
        }
        if (!normalizedMetric.isEmpty() && !"utilization".equals(normalizedMetric) && !"leave_utilization".equals(normalizedMetric)) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_METRIC",
                    "Leave metric must be 'utilization' or 'balance'.");
        }
        return getLeaveUtilization(employeeId, startDate, endDate, interval, groupBy, chartType);
    }

    public ChartResponseDto getEmployeeWorkingHours(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String metric, String chartType) {
        String mode = (metric == null || metric.isBlank()) ? "hours" : metric.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if ("overtime".equals(mode) || "overtime_history".equals(mode)) {
            return getOvertimeHistory(employeeId, startDate, endDate, interval, groupBy, chartType);
        }
        if ("hours".equals(mode) || "working_hours".equals(mode) || "monthly_working_hours".equals(mode)) {
            return getWorkingHours(employeeId, startDate, endDate, interval, groupBy, chartType);
        }
        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_METRIC",
                "Working hours metric must be 'hours' or 'overtime'.");
    }

    public ChartResponseDto getEmployeePayroll(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String metric, String chartType) {
        String mode = (metric == null || metric.isBlank()) ? "progression" : metric.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if ("breakdown".equals(mode) || "salary_component_breakdown".equals(mode)) {
            return getSalaryBreakdown(employeeId, startDate, endDate, chartType);
        }
        if ("progression".equals(mode) || "salary_progression".equals(mode)) {
            return getSalaryProgression(employeeId, startDate, endDate, interval, groupBy, chartType);
        }
        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_METRIC",
                "Payroll metric must be 'progression' or 'breakdown'.");
    }

    public ChartResponseDto getEmployeePerformance(
            UUID employeeId, String startDate, String endDate, String interval, String groupBy, String metric, String chartType) {
        String mode = (metric == null || metric.isBlank()) ? "goals" : metric.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if ("training".equals(mode) || "training_completion".equals(mode)) {
            return getTrainingCompletion(employeeId, startDate, endDate, chartType);
        }
        if ("history".equals(mode) || "performance_history".equals(mode) || "review_history".equals(mode)) {
            return getPerformanceHistory(employeeId, startDate, endDate, interval, groupBy, chartType);
        }
        if ("goals".equals(mode) || "tasks".equals(mode) || "task_completion".equals(mode)) {
            return getTaskCompletion(employeeId, startDate, endDate, chartType);
        }
        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_METRIC",
                "Performance metric must be 'goals', 'tasks', 'training', or 'history'.");
    }

    private static String resolveRawInterval(String interval, String groupBy) {
        return (interval != null && !interval.isBlank()) ? interval : groupBy;
    }

    private AttendanceComputed computeAttendance(UUID employeeId, DateRange range, AggregationInterval interval) {
        ZoneId zone = validator.getZone();
        LocalDate today = LocalDate.now(zone);
        OffsetDateTime fromTs = range.getStartDate().atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime toTs = range.getEndDate().plusDays(1).atStartOfDay(zone).toOffsetDateTime();

        SessionSummaryRow summary = repository.aggregateEmployeeSessionSummary(employeeId, fromTs, toTs);
        List<SessionRecord> sessions = repository.findSessionsForEmployee(employeeId, fromTs, toTs);
        List<LeaveRecord> leaves = repository.findLeavesForEmployee(employeeId, range.getStartDate(), range.getEndDate());
        Set<Integer> closedWeekdays = repository.findClosedWeekdays();
        Set<LocalDate> holidays = repository.findHolidayDates(fromTs, toTs);

        List<String> keys = PeriodBucketingUtils.generateBucketKeys(range.getStartDate(), range.getEndDate(), interval);

        // Clamp scheduled working days to today so future days in an ongoing month are never counted as absent
        Map<String, Integer> scheduledWorkingDaysByBucket = new LinkedHashMap<>();
        for (String k : keys) scheduledWorkingDaysByBucket.put(k, 0);
        LocalDate effectiveEnd = range.getEndDate().isAfter(today) ? today : range.getEndDate();
        if (!effectiveEnd.isBefore(range.getStartDate())) {
            Map<String, Integer> computedWorking = PeriodBucketingUtils.countWorkingDaysByBucket(
                    range.getStartDate(), effectiveEnd, interval, closedWeekdays, holidays);
            for (Map.Entry<String, Integer> entry : computedWorking.entrySet()) {
                if (scheduledWorkingDaysByBucket.containsKey(entry.getKey())) {
                    scheduledWorkingDaysByBucket.put(entry.getKey(), entry.getValue());
                }
            }
        }

        Map<String, Set<LocalDate>> presentDaysByBucket = new LinkedHashMap<>();
        Map<String, Set<LocalDate>> leaveDaysByBucket = new LinkedHashMap<>();
        for (String k : keys) {
            presentDaysByBucket.put(k, new HashSet<>());
            leaveDaysByBucket.put(k, new HashSet<>());
        }

        for (SessionRecord s : sessions) {
            if (s.clockInAt == null) continue;
            LocalDate day = s.clockInAt.atZoneSameInstant(zone).toLocalDate();
            if (!day.isBefore(range.getStartDate()) && !day.isAfter(range.getEndDate())) {
                String k = PeriodBucketingUtils.bucketKey(day, interval);
                if (presentDaysByBucket.containsKey(k)) {
                    presentDaysByBucket.get(k).add(day);
                }
            }
        }

        int approvedLeaveRecords = 0;
        for (LeaveRecord l : leaves) {
            if (!"APPROVED".equalsIgnoreCase(l.status)) continue;
            approvedLeaveRecords++;
            LocalDate cur = l.startDate.isBefore(range.getStartDate()) ? range.getStartDate() : l.startDate;
            LocalDate end = l.endDate.isAfter(range.getEndDate()) ? range.getEndDate() : l.endDate;
            while (!cur.isAfter(end)) {
                String k = PeriodBucketingUtils.bucketKey(cur, interval);
                if (leaveDaysByBucket.containsKey(k)) {
                    leaveDaysByBucket.get(k).add(cur);
                }
                cur = cur.plusDays(1);
            }
        }

        int totalWorking = scheduledWorkingDaysByBucket.values().stream().mapToInt(Integer::intValue).sum();
        return new AttendanceComputed(
                keys, scheduledWorkingDaysByBucket, presentDaysByBucket, leaveDaysByBucket,
                summary, approvedLeaveRecords, totalWorking);
    }

    private static final class AttendanceComputed {
        final List<String> keys;
        final Map<String, Integer> scheduledWorkingDaysByBucket;
        final Map<String, Set<LocalDate>> presentDaysByBucket;
        final Map<String, Set<LocalDate>> leaveDaysByBucket;
        final SessionSummaryRow sessionSummary;
        final int approvedLeaveRecords;
        final int totalScheduledWorkingDays;

        AttendanceComputed(
                List<String> keys,
                Map<String, Integer> scheduledWorkingDaysByBucket,
                Map<String, Set<LocalDate>> presentDaysByBucket,
                Map<String, Set<LocalDate>> leaveDaysByBucket,
                SessionSummaryRow sessionSummary,
                int approvedLeaveRecords,
                int totalScheduledWorkingDays) {
            this.keys = keys;
            this.scheduledWorkingDaysByBucket = scheduledWorkingDaysByBucket;
            this.presentDaysByBucket = presentDaysByBucket;
            this.leaveDaysByBucket = leaveDaysByBucket;
            this.sessionSummary = sessionSummary;
            this.approvedLeaveRecords = approvedLeaveRecords;
            this.totalScheduledWorkingDays = totalScheduledWorkingDays;
        }
    }
}
