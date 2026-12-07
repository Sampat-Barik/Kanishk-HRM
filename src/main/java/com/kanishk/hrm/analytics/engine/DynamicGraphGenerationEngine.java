package com.kanishk.hrm.analytics.engine;

import com.kanishk.hrm.analytics.cache.AnalyticsResponseCache;
import com.kanishk.hrm.analytics.dto.ChartMetadataDto;
import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.dto.GenerateAnalyticsRequestDto;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import com.kanishk.hrm.analytics.monitoring.AnalyticsQueryMonitor;
import com.kanishk.hrm.analytics.registry.MetricRegistry;
import com.kanishk.hrm.analytics.security.AnalyticsAccessGuard;
import com.kanishk.hrm.analytics.service.IndividualEmployeeAnalyticsService;
import com.kanishk.hrm.analytics.service.OrganizationalAnalyticsService;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator.PageSpec;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Centralized dynamic graph-generation engine backing POST /api/analytics/generate.
 *
 * Execution pipeline:
 * 1. Authenticate the request using Clerk (Security filter + AnalyticsAccessGuard).
 * 2. Validate user permissions for the requested analytics scope & target resources.
 * 3. Validate metric against whitelist MetricRegistry, plus filters, interval, and date range.
 * 4. Resolve the appropriate analytics service (individual vs. comparative/departmental/org).
 * 5. Retrieve live Supabase PostgreSQL records via parameterized repository queries.
 * 6. Aggregate records at the database and period-bucket levels.
 * 7. Automatically select the metric's default ChartType when omitted (or validate override).
 * 8. Generate standardized chart-ready datasets, hierarchy trees, or node-edge graphs.
 * 9. Return the standardized ChartResponseDto envelope with engine & filter metadata.
 *
 * Strictly deterministic: never invokes LLMs, never invokes Graphify, and never accepts
 * arbitrary SQL, table names, or dynamic code expressions.
 */
@Service
@Transactional(readOnly = true)
public class DynamicGraphGenerationEngine {

    private static final Set<String> COMPARISON_SHORTHAND_METRICS = Set.of(
            "working_hours", "attendance", "overtime", "leaves", "payroll", "goals");

    private final AnalyticsAccessGuard guard;
    private final MetricRegistry metricRegistry;
    private final AnalyticsRequestValidator validator;
    private final IndividualEmployeeAnalyticsService individualService;
    private final OrganizationalAnalyticsService organizationalService;
    private final AnalyticsQueryMonitor queryMonitor;
    private final AnalyticsResponseCache responseCache;

    public DynamicGraphGenerationEngine(
            AnalyticsAccessGuard guard,
            MetricRegistry metricRegistry,
            AnalyticsRequestValidator validator,
            IndividualEmployeeAnalyticsService individualService,
            OrganizationalAnalyticsService organizationalService,
            AnalyticsQueryMonitor queryMonitor,
            AnalyticsResponseCache responseCache) {
        this.guard = guard;
        this.metricRegistry = metricRegistry;
        this.validator = validator;
        this.individualService = individualService;
        this.organizationalService = organizationalService;
        this.queryMonitor = queryMonitor;
        this.responseCache = responseCache;
    }

    public ChartResponseDto generate(GenerateAnalyticsRequestDto req) {
        long startedNanos = System.nanoTime();
        String requestedMetricLabel = (req != null && req.getMetric() != null) ? req.getMetric() : "unknown";
        try {
            return executePipeline(req, startedNanos);
        } catch (AnalyticsException ex) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
            queryMonitor.recordFailure(requestedMetricLabel, ex.getCode(), elapsedMs);
            throw ex;
        } catch (RuntimeException ex) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
            queryMonitor.recordFailure(requestedMetricLabel, ex.getClass().getSimpleName(), elapsedMs);
            throw ex;
        }
    }

    private ChartResponseDto executePipeline(GenerateAnalyticsRequestDto req, long startedNanos) {
        // Step 1: Verify Clerk-authenticated principal
        UUID principalUserId = guard.currentUserId();
        String callerRole = guard.isAdmin() ? "ADMIN" : (guard.isHr() ? "HR" : "EMPLOYEE");

        if (req == null) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_REQUEST", "Analytics request body is required.");
        }
        if (req.getMetric() == null || req.getMetric().isBlank()) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_METRIC", "metric is required.");
        }
        validator.validateMetricLength(req.getMetric());

        // Step 3 (part A): Whitelist metric resolution & filter validation (never accepts raw SQL/table names)
        String normalizedMetric = req.getMetric().trim().toLowerCase(Locale.ROOT).replace('-', '_');
        boolean isComparisonRequest = (req.getEmployeeIds() != null && !req.getEmployeeIds().isEmpty())
                || "employee_comparison".equals(normalizedMetric);

        MetricDefinition metricDef;
        String comparisonSubMetric = null;
        if (isComparisonRequest) {
            metricDef = metricRegistry.requireMetric("employee_comparison");
            if (!"employee_comparison".equals(normalizedMetric)) {
                if (!COMPARISON_SHORTHAND_METRICS.contains(normalizedMetric)) {
                    throw new AnalyticsException(HttpStatus.BAD_REQUEST, "UNREGISTERED_METRIC",
                            "Metric '" + req.getMetric() + "' is not in the validated analytics registry.");
                }
                comparisonSubMetric = normalizedMetric;
            }
        } else {
            metricDef = metricRegistry.requireMetric(normalizedMetric);
        }

        Map<String, String> appliedFilters = validator.validateFilters(req.getFilters());
        if (isComparisonRequest && comparisonSubMetric == null) {
            comparisonSubMetric = appliedFilters.getOrDefault("comparisonMetric", "working_hours");
        }

        // Step 2: Enforce role & resource-level permissions BEFORE any data retrieval
        UUID resolvedEmployeeId = req.getEmployeeId();
        AnalyticsScope scope = metricDef.getScope();
        if (scope == AnalyticsScope.COMPARISON) {
            if (!guard.isHrOrAdmin()) {
                throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_ANALYTICS_SCOPE",
                        "Comparative employee analytics require HR or Admin role.");
            }
            if ("payroll".equals(comparisonSubMetric)) {
                guard.authorizeOrganizationPayrollAccess();
            }
        } else if (scope == AnalyticsScope.ORGANIZATION || scope == AnalyticsScope.DEPARTMENT) {
            if ("manager_subordinate_relationships".equals(metricDef.getCode()) && resolvedEmployeeId != null) {
                guard.authorizeEmployeeAccess(resolvedEmployeeId);
            } else {
                if (!guard.isHrOrAdmin()) {
                    throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_ANALYTICS_SCOPE",
                            "Department and organization analytics require HR or Admin role.");
                }
                if (req.getDepartmentId() != null) {
                    guard.authorizeDepartmentAccess(req.getDepartmentId());
                } else {
                    guard.authorizeOrganizationAccess();
                }
                if ("department_payroll_expenditure".equals(metricDef.getCode())
                        || "department_payroll".equals(metricDef.getCode())) {
                    guard.authorizeOrganizationPayrollAccess();
                }
            }
        } else { // EMPLOYEE scope
            if (!guard.isHrOrAdmin()) {
                UUID selfId = guard.currentEmployeeId();
                if (resolvedEmployeeId == null) {
                    resolvedEmployeeId = selfId;
                } else if (!selfId.equals(resolvedEmployeeId)) {
                    throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_EMPLOYEE_ANALYTICS",
                            "Employees are only authorized to generate analytics for their own employee profile.");
                }
            } else if (resolvedEmployeeId == null) {
                throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_EMPLOYEE_ID",
                        "employeeId is required for employee-scoped metric '" + metricDef.getCode() + "'.");
            }
            guard.authorizeEmployeeAccess(resolvedEmployeeId);
        }

        // Step 3 (part B) & Step 7: Validate interval, date range, pagination, and auto-select/validate chart type
        String rawInterval = (req.getInterval() != null && !req.getInterval().isBlank())
                ? req.getInterval()
                : req.getGroupBy();
        AggregationInterval resolvedInterval = metricRegistry.resolveAndValidateInterval(metricDef, rawInterval);
        validator.resolveDateRangeForInterval(req.getStartDate(), req.getEndDate(), resolvedInterval);
        PageSpec pageSpec = validator.validatePagination(
                req.getPage(), req.getSize(), AnalyticsRequestValidator.DEFAULT_GRAPH_PAGE_SIZE);

        boolean autoSelectedChartType = (req.getChartType() == null || req.getChartType().isBlank());
        ChartType resolvedChartType = metricRegistry.resolveAndValidateChartType(metricDef, req.getChartType());
        String chartWire = resolvedChartType.getWireValue();
        String intervalWire = resolvedInterval.getWireValue();

        // Optional permission-scoped cache lookup (strictly partitioned by role & principal identity)
        String cacheKey = responseCache.isEnabled()
                ? AnalyticsResponseCache.buildKey(
                        callerRole, principalUserId, scope, metricDef.getCode(),
                        resolvedEmployeeId, req.getDepartmentId(), req.getEmployeeIds(),
                        req.getStartDate(), req.getEndDate(), intervalWire, chartWire,
                        appliedFilters, pageSpec.getPage(), pageSpec.getSize())
                : null;
        Optional<ChartResponseDto> cached = responseCache.get(cacheKey);
        if (cached.isPresent()) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
            ChartResponseDto hit = cached.get();
            int recCount = hit.getMetadata() != null ? hit.getMetadata().getRecordCount() : 0;
            queryMonitor.recordSuccess(metricDef.getCode(), scope.getWireValue(), elapsedMs, recCount, true);
            return hit;
        }

        // Steps 4–8: Resolve analytics service, retrieve & aggregate from Supabase, build chart/graph JSON
        ChartResponseDto rawResponse = dispatch(
                metricDef,
                resolvedEmployeeId,
                req,
                comparisonSubMetric,
                intervalWire,
                chartWire,
                appliedFilters,
                pageSpec);

        // Step 9: Return standardized response with engine pipeline metadata
        ChartResponseDto finalResponse = enrichWithEngineMetadata(
                rawResponse, autoSelectedChartType, resolvedChartType, appliedFilters);
        responseCache.put(cacheKey, scope, principalUserId, finalResponse);
        long elapsedMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
        int recCount = finalResponse.getMetadata() != null ? finalResponse.getMetadata().getRecordCount() : 0;
        queryMonitor.recordSuccess(metricDef.getCode(), scope.getWireValue(), elapsedMs, recCount, false);
        return finalResponse;
    }

    private ChartResponseDto dispatch(
            MetricDefinition metricDef,
            UUID resolvedEmployeeId,
            GenerateAnalyticsRequestDto req,
            String comparisonSubMetric,
            String intervalWire,
            String chartWire,
            Map<String, String> filters,
            PageSpec pageSpec) {

        String startDate = req.getStartDate();
        String endDate = req.getEndDate();
        UUID departmentId = req.getDepartmentId();

        switch (metricDef.getCode()) {
            // Individual Employee Analytics
            case "monthly_attendance":
            case "attendance_history":
                return individualService.getAttendanceHistory(resolvedEmployeeId, startDate, endDate, intervalWire, null, chartWire);
            case "attendance_trends":
                return individualService.getAttendanceTrends(resolvedEmployeeId, startDate, endDate, intervalWire, null, chartWire);
            case "present_vs_absent":
                return individualService.getAttendanceDistribution(resolvedEmployeeId, startDate, endDate, chartWire);
            case "leave_utilization":
                return individualService.getLeaveUtilizationFiltered(
                        resolvedEmployeeId, startDate, endDate,
                        (req.getInterval() != null || req.getGroupBy() != null) ? intervalWire : null,
                        null, chartWire,
                        filters.get("leaveType"), filters.get("leaveStatus"));
            case "leave_balance":
                return individualService.getLeaveBalance(resolvedEmployeeId, startDate, endDate);
            case "monthly_working_hours":
                return individualService.getWorkingHours(resolvedEmployeeId, startDate, endDate, intervalWire, null, chartWire);
            case "overtime_history":
                return individualService.getOvertimeHistory(resolvedEmployeeId, startDate, endDate, intervalWire, null, chartWire);
            case "salary_progression":
                return individualService.getSalaryProgression(resolvedEmployeeId, startDate, endDate, intervalWire, null, chartWire);
            case "salary_component_breakdown":
                return individualService.getSalaryBreakdown(resolvedEmployeeId, startDate, endDate, chartWire);
            case "performance_history":
                return individualService.getPerformanceHistory(resolvedEmployeeId, startDate, endDate, intervalWire, null, chartWire);
            case "task_completion":
                return individualService.getTaskCompletionFiltered(
                        resolvedEmployeeId, startDate, endDate, chartWire, filters.get("priority"));
            case "training_completion":
                return individualService.getTrainingCompletion(resolvedEmployeeId, startDate, endDate, chartWire);

            // Comparative Analytics
            case "employee_comparison":
                return organizationalService.compareEmployees(
                        req.getEmployeeIds(), comparisonSubMetric, startDate, endDate, intervalWire, null, chartWire);

            // Departmental Analytics
            case "department_attendance":
                return departmentId != null
                        ? organizationalService.getDepartmentAttendanceById(departmentId, startDate, endDate, intervalWire, null, chartWire)
                        : organizationalService.getDepartmentAttendanceAll(startDate, endDate, intervalWire, null, chartWire);
            case "department_performance":
                return organizationalService.getDepartmentPerformance(departmentId, startDate, endDate, intervalWire, null, chartWire);
            case "department_payroll":
                return departmentId != null
                        ? organizationalService.getDepartmentPayrollById(departmentId, startDate, endDate, intervalWire, null, chartWire)
                        : organizationalService.getDepartmentPayrollExpenditureAll(startDate, endDate, intervalWire, null, chartWire);

            // Organizational & Structural Graph Analytics
            case "department_employee_distribution":
                return organizationalService.getDepartmentDistribution(startDate, endDate, intervalWire, null, chartWire);
            case "employee_joining_trends":
                return organizationalService.getEmployeeJoiningTrends(startDate, endDate, intervalWire, null, chartWire);
            case "workforce_growth":
                return organizationalService.getWorkforceGrowth(startDate, endDate, intervalWire, null, chartWire);
            case "employee_retention_attrition":
                return organizationalService.getRetentionAndAttrition(startDate, endDate, intervalWire, null, chartWire);
            case "department_payroll_expenditure":
                return organizationalService.getDepartmentPayrollExpenditureAll(startDate, endDate, intervalWire, null, chartWire);
            case "organization_hierarchy":
                return "node_edge_graph".equals(chartWire)
                        ? organizationalService.getRelationshipGraphFiltered(
                                departmentId, startDate, endDate, filters.get("location"), filters.get("employmentStatus"),
                                pageSpec.getPage(), pageSpec.getSize())
                        : organizationalService.getOrganizationHierarchyFiltered(
                                departmentId, startDate, endDate, filters.get("location"), filters.get("employmentStatus"),
                                pageSpec.getPage(), pageSpec.getSize());
            case "employee_relationship_graph":
                return "hierarchy_tree".equals(chartWire)
                        ? organizationalService.getOrganizationHierarchyFiltered(
                                departmentId, startDate, endDate, filters.get("location"), filters.get("employmentStatus"),
                                pageSpec.getPage(), pageSpec.getSize())
                        : organizationalService.getRelationshipGraphFiltered(
                                departmentId, startDate, endDate, filters.get("location"), filters.get("employmentStatus"),
                                pageSpec.getPage(), pageSpec.getSize());
            case "manager_subordinate_relationships":
                return organizationalService.getManagerSubordinateRelationships(resolvedEmployeeId, startDate, endDate);

            default:
                throw new AnalyticsException(HttpStatus.BAD_REQUEST, "UNREGISTERED_METRIC",
                        "Metric '" + metricDef.getCode() + "' is not supported by the graph-generation engine.");
        }
    }

    private static ChartResponseDto enrichWithEngineMetadata(
            ChartResponseDto dto,
            boolean autoSelectedChartType,
            ChartType resolvedChartType,
            Map<String, String> appliedFilters) {
        ChartMetadataDto existing = dto.getMetadata();
        Map<String, Object> mergedExtra = new LinkedHashMap<>();
        if (existing != null && existing.getExtra() != null) {
            mergedExtra.putAll(existing.getExtra());
        }
        mergedExtra.put("engine", "DynamicGraphGenerationEngine");
        mergedExtra.put("autoSelectedChartType", autoSelectedChartType);
        mergedExtra.put("resolvedChartType", resolvedChartType.getWireValue());
        if (!appliedFilters.isEmpty()) {
            mergedExtra.put("appliedFilters", appliedFilters);
        }

        ChartMetadataDto enrichedMeta = existing == null ? null : new ChartMetadataDto(
                existing.getStartDate(),
                existing.getEndDate(),
                existing.getGroupBy(),
                existing.getInterval(),
                existing.getUnit(),
                existing.getGeneratedAt(),
                existing.getSource(),
                existing.getExecutionTimeMs(),
                existing.getRecordCount(),
                existing.getDataAvailability(),
                existing.getSchemaSupported(),
                existing.getHasRecords(),
                existing.getCurrency(),
                existing.getSchemaNote(),
                Collections.unmodifiableMap(mergedExtra)
        );

        return new ChartResponseDto(
                dto.isSuccess(),
                dto.getEmployeeId(),
                dto.getDepartmentId(),
                dto.getScope(),
                dto.getMetric(),
                dto.getChartType(),
                dto.getTitle(),
                dto.getUnit(),
                dto.getLabels(),
                dto.getDatasets(),
                dto.getHierarchy(),
                dto.getNodes(),
                dto.getEdges(),
                enrichedMeta
        );
    }
}
