package com.kanishk.hrm.analytics.validator;

import com.kanishk.hrm.analytics.dto.AnalyticsQueryRequestDto;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import com.kanishk.hrm.analytics.registry.MetricRegistry;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class AnalyticsRequestValidator {

    private static final long MAX_RANGE_DAYS = 1826L; // 5 years max bounded window
    private static final long MAX_DAILY_RANGE_DAYS = 366L; // 1 year max for daily granularity
    private static final int MAX_COMPARE_EMPLOYEES = 10;
    private static final int MAX_PAGE_SIZE = 500;
    public static final int DEFAULT_GRAPH_PAGE_SIZE = 250;
    private static final int MAX_METRIC_LENGTH = 100;
    private static final int MAX_FILTER_COUNT = 10;
    private static final Set<String> VALID_GROUP_BY = Set.of("month", "quarter", "year");
    private static final Set<String> VALID_CHART_TYPES = ChartType.allWireValues();

    public static final List<String> SUPPORTED_FILTER_KEYS = List.of(
            "employmentStatus", "location", "leaveStatus", "leaveType", "priority", "comparisonMetric");
    private static final Set<String> VALID_EMPLOYMENT_STATUS = Set.of("ACTIVE", "INACTIVE", "TERMINATED");
    private static final Set<String> VALID_LOCATIONS = Set.of("ONSITE", "REMOTE");
    private static final Set<String> VALID_LEAVE_STATUS = Set.of("APPROVED", "PENDING", "REJECTED", "CANCELLED");
    private static final Set<String> VALID_PRIORITIES = Set.of("LOW", "MEDIUM", "HIGH");
    private static final Set<String> VALID_COMPARISON_METRICS = Set.of(
            "working_hours", "attendance", "overtime", "leaves", "payroll", "goals");
    private static final Pattern SAFE_LEAVE_TYPE_PATTERN = Pattern.compile("^[A-Za-z0-9 _-]{1,80}$");

    private final ZoneId zone;

    public AnalyticsRequestValidator(@Value("${hrm.zone:Asia/Kolkata}") String zone) {
        this.zone = ZoneId.of(zone);
    }

    public ZoneId getZone() {
        return zone;
    }

    public DateRange resolveDateRange(String startDateStr, String endDateStr) {
        LocalDate today = LocalDate.now(zone);
        LocalDate end = parseDate(endDateStr, today, "endDate");
        LocalDate start = parseDate(startDateStr, end.minusMonths(5).withDayOfMonth(1), "startDate");

        if (end.isBefore(start)) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_DATE_RANGE",
                    "endDate must be on or after startDate.");
        }
        long days = ChronoUnit.DAYS.between(start, end);
        if (days > MAX_RANGE_DAYS) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "DATE_RANGE_TOO_LARGE",
                    "Date range cannot exceed " + MAX_RANGE_DAYS + " days (5 years).");
        }
        return new DateRange(start, end);
    }

    public String normalizeGroupBy(String groupBy) {
        if (groupBy == null || groupBy.isBlank()) {
            return "month";
        }
        String normalized = groupBy.trim().toLowerCase(Locale.ROOT);
        if (!VALID_GROUP_BY.contains(normalized)) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_GROUP_BY",
                    "groupBy must be one of: month, quarter, year.");
        }
        return normalized;
    }

    public AggregationInterval resolveInterval(String rawInterval) {
        return AggregationInterval.fromWireValue(rawInterval, AggregationInterval.MONTH);
    }

    public AggregationInterval resolveIntervalParam(String interval, String groupBy) {
        String raw = (interval != null && !interval.isBlank()) ? interval : groupBy;
        return AggregationInterval.fromWireValue(raw, AggregationInterval.MONTH);
    }

    public DateRange resolveDateRangeForInterval(String startDateStr, String endDateStr, AggregationInterval interval) {
        DateRange range = resolveDateRange(startDateStr, endDateStr);
        if (interval == AggregationInterval.DAY) {
            long days = ChronoUnit.DAYS.between(range.getStartDate(), range.getEndDate());
            if (days > MAX_DAILY_RANGE_DAYS) {
                throw new AnalyticsException(HttpStatus.BAD_REQUEST, "DAILY_RANGE_TOO_LARGE",
                        "Daily aggregation cannot exceed " + MAX_DAILY_RANGE_DAYS + " days.");
            }
        }
        return range;
    }

    public ChartType resolveChartType(String requestedChartType, ChartType defaultChartType, Set<ChartType> allowedTypes) {
        if (requestedChartType == null || requestedChartType.isBlank()) {
            return defaultChartType;
        }
        ChartType parsed = ChartType.fromWireValue(requestedChartType);
        if (allowedTypes != null && !allowedTypes.contains(parsed)) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INCOMPATIBLE_CHART_TYPE",
                    "Chart type '" + parsed.getWireValue() + "' is not allowed for this analytics request.");
        }
        return parsed;
    }

    public String resolveChartType(String requestedChartType, String defaultChartType, Set<String> allowedTypes) {
        if (requestedChartType == null || requestedChartType.isBlank()) {
            return defaultChartType;
        }
        String normalized = requestedChartType.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (!VALID_CHART_TYPES.contains(normalized) || (allowedTypes != null && !allowedTypes.contains(normalized))) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_CHART_TYPE",
                    "Unsupported chartType '" + requestedChartType + "'. Allowed: " + (allowedTypes != null ? allowedTypes : VALID_CHART_TYPES));
        }
        return normalized;
    }

    public List<UUID> validateEmployeeIds(List<UUID> employeeIds) {
        if (employeeIds == null || employeeIds.isEmpty()) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_EMPLOYEE_IDS",
                    "At least one employeeId must be provided.");
        }
        List<UUID> distinct = new ArrayList<>(new LinkedHashSet<>(employeeIds));
        if (distinct.size() > MAX_COMPARE_EMPLOYEES) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "TOO_MANY_EMPLOYEES",
                    "At most " + MAX_COMPARE_EMPLOYEES + " employees may be compared in a single request.");
        }
        return distinct;
    }

    public void validateMetricLength(String metric) {
        if (metric != null && metric.length() > MAX_METRIC_LENGTH) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_METRIC_LENGTH",
                    "metric exceeds maximum length of " + MAX_METRIC_LENGTH + " characters.");
        }
    }

    public PageSpec validatePagination(Integer rawPage, Integer rawSize, int defaultSize) {
        int page = rawPage == null ? 0 : rawPage;
        int size = rawSize == null ? defaultSize : rawSize;
        if (page < 0) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION", "page must be >= 0.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION",
                    "size must be between 1 and " + MAX_PAGE_SIZE + ".");
        }
        return new PageSpec(page, size);
    }

    public Map<String, String> validateFilters(Map<String, String> rawFilters) {
        if (rawFilters == null || rawFilters.isEmpty()) {
            return Map.of();
        }
        if (rawFilters.size() > MAX_FILTER_COUNT) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "TOO_MANY_FILTERS",
                    "At most " + MAX_FILTER_COUNT + " filters may be supplied per request.");
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : rawFilters.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            String val = entry.getValue() == null ? "" : entry.getValue().trim();
            if (!SUPPORTED_FILTER_KEYS.contains(key)) {
                throw new AnalyticsException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_FILTER",
                        "Unsupported filter '" + key + "'. Allowed filters: " + SUPPORTED_FILTER_KEYS);
            }
            if (val.isEmpty()) {
                continue;
            }
            switch (key) {
                case "employmentStatus": {
                    String upper = val.toUpperCase(Locale.ROOT);
                    if (!VALID_EMPLOYMENT_STATUS.contains(upper)) {
                        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_FILTER_VALUE",
                                "employmentStatus must be one of: ACTIVE, INACTIVE, TERMINATED.");
                    }
                    normalized.put(key, upper);
                    break;
                }
                case "location": {
                    String upper = val.toUpperCase(Locale.ROOT);
                    if (!VALID_LOCATIONS.contains(upper)) {
                        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_FILTER_VALUE",
                                "location must be one of: ONSITE, REMOTE.");
                    }
                    normalized.put(key, upper);
                    break;
                }
                case "leaveStatus": {
                    String upper = val.toUpperCase(Locale.ROOT);
                    if (!VALID_LEAVE_STATUS.contains(upper)) {
                        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_FILTER_VALUE",
                                "leaveStatus must be one of: APPROVED, PENDING, REJECTED, CANCELLED.");
                    }
                    normalized.put(key, upper);
                    break;
                }
                case "priority": {
                    String upper = val.toUpperCase(Locale.ROOT);
                    if (!VALID_PRIORITIES.contains(upper)) {
                        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_FILTER_VALUE",
                                "priority must be one of: LOW, MEDIUM, HIGH.");
                    }
                    normalized.put(key, upper);
                    break;
                }
                case "comparisonMetric": {
                    String lower = val.toLowerCase(Locale.ROOT).replace('-', '_');
                    if (!VALID_COMPARISON_METRICS.contains(lower)) {
                        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_FILTER_VALUE",
                                "comparisonMetric must be one of: " + VALID_COMPARISON_METRICS);
                    }
                    normalized.put(key, lower);
                    break;
                }
                case "leaveType": {
                    if (!SAFE_LEAVE_TYPE_PATTERN.matcher(val).matches()) {
                        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_FILTER_VALUE",
                                "leaveType must contain only letters, digits, spaces, hyphens, or underscores (max 80 chars).");
                    }
                    normalized.put(key, val);
                    break;
                }
                default:
                    throw new AnalyticsException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_FILTER",
                            "Unsupported filter '" + key + "'.");
            }
        }
        return Collections.unmodifiableMap(normalized);
    }

    public ValidatedAnalyticsQuery validateQueryRequest(AnalyticsQueryRequestDto request, MetricRegistry registry) {
        if (request == null) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_REQUEST", "Analytics query request is required.");
        }
        MetricDefinition metric = registry.requireMetric(request.getMetric());
        ChartType chartType = registry.resolveAndValidateChartType(metric, request.getChartType());
        AggregationInterval interval = registry.resolveAndValidateInterval(metric, request.getInterval());
        DateRange dateRange = resolveDateRange(request.getStartDate(), request.getEndDate());

        List<UUID> validatedIds = null;
        if (request.getEmployeeIds() != null && !request.getEmployeeIds().isEmpty()) {
            validatedIds = validateEmployeeIds(request.getEmployeeIds());
        }

        int page = request.getPage() == null ? 0 : request.getPage();
        int size = request.getSize() == null ? 100 : request.getSize();
        if (page < 0) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION", "page must be >= 0.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION",
                    "size must be between 1 and " + MAX_PAGE_SIZE + ".");
        }

        return new ValidatedAnalyticsQuery(
                metric,
                chartType,
                interval,
                dateRange,
                request.getEmployeeId(),
                validatedIds,
                request.getDepartmentId(),
                page,
                size
        );
    }

    private LocalDate parseDate(String raw, LocalDate fallback, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException ex) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_DATE",
                    fieldName + " must be a valid ISO date (YYYY-MM-DD).");
        }
    }

    public static final class PageSpec {
        private final int page;
        private final int size;

        public PageSpec(int page, int size) {
            this.page = page;
            this.size = size;
        }

        public int getPage() { return page; }
        public int getSize() { return size; }
    }

    public static final class DateRange {
        private final LocalDate startDate;
        private final LocalDate endDate;

        public DateRange(LocalDate startDate, LocalDate endDate) {
            this.startDate = startDate;
            this.endDate = endDate;
        }

        public LocalDate getStartDate() { return startDate; }
        public LocalDate getEndDate() { return endDate; }
    }

    public static final class ValidatedAnalyticsQuery {
        private final MetricDefinition metric;
        private final ChartType chartType;
        private final AggregationInterval interval;
        private final DateRange dateRange;
        private final UUID employeeId;
        private final List<UUID> employeeIds;
        private final UUID departmentId;
        private final int page;
        private final int size;

        public ValidatedAnalyticsQuery(
                MetricDefinition metric,
                ChartType chartType,
                AggregationInterval interval,
                DateRange dateRange,
                UUID employeeId,
                List<UUID> employeeIds,
                UUID departmentId,
                int page,
                int size) {
            this.metric = metric;
            this.chartType = chartType;
            this.interval = interval;
            this.dateRange = dateRange;
            this.employeeId = employeeId;
            this.employeeIds = employeeIds == null ? null : List.copyOf(employeeIds);
            this.departmentId = departmentId;
            this.page = page;
            this.size = size;
        }

        public MetricDefinition getMetric() { return metric; }
        public ChartType getChartType() { return chartType; }
        public AggregationInterval getInterval() { return interval; }
        public DateRange getDateRange() { return dateRange; }
        public UUID getEmployeeId() { return employeeId; }
        public List<UUID> getEmployeeIds() { return employeeIds; }
        public UUID getDepartmentId() { return departmentId; }
        public int getPage() { return page; }
        public int getSize() { return size; }
    }
}
