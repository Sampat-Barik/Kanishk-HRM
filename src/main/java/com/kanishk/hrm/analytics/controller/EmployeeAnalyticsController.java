package com.kanishk.hrm.analytics.controller;

import com.kanishk.hrm.analytics.cache.AnalyticsResponseCache;
import com.kanishk.hrm.analytics.dto.AnalyticsCapabilitiesDto;
import com.kanishk.hrm.analytics.dto.AvailableMetricsDto;
import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.dto.GenerateAnalyticsRequestDto;
import com.kanishk.hrm.analytics.engine.DynamicGraphGenerationEngine;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import com.kanishk.hrm.analytics.monitoring.AnalyticsQueryMonitor;
import com.kanishk.hrm.analytics.service.AnalyticsCatalogService;
import com.kanishk.hrm.analytics.service.IndividualEmployeeAnalyticsService;
import com.kanishk.hrm.analytics.service.OrganizationalAnalyticsService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/analytics")
public class EmployeeAnalyticsController {

    private final IndividualEmployeeAnalyticsService individualService;
    private final OrganizationalAnalyticsService organizationalService;
    private final AnalyticsCatalogService catalogService;
    private final DynamicGraphGenerationEngine graphEngine;
    private final AnalyticsQueryMonitor queryMonitor;
    private final AnalyticsResponseCache responseCache;

    public EmployeeAnalyticsController(
            IndividualEmployeeAnalyticsService individualService,
            OrganizationalAnalyticsService organizationalService,
            AnalyticsCatalogService catalogService,
            DynamicGraphGenerationEngine graphEngine,
            AnalyticsQueryMonitor queryMonitor,
            AnalyticsResponseCache responseCache) {
        this.individualService = individualService;
        this.organizationalService = organizationalService;
        this.catalogService = catalogService;
        this.graphEngine = graphEngine;
        this.queryMonitor = queryMonitor;
        this.responseCache = responseCache;
    }

    @GetMapping("/capabilities")
    public AnalyticsCapabilitiesDto capabilities() {
        return catalogService.getCapabilities();
    }

    @GetMapping("/available-metrics")
    public AvailableMetricsDto availableMetrics(
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String chartType) {
        return catalogService.getAvailableMetricsForCurrentUser(scope, chartType);
    }

    @GetMapping("/metrics")
    public Map<String, Object> listMetrics(
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String chartType) {
        List<MetricDefinition> metrics = catalogService.listMetrics(scope, chartType);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("count", metrics.size());
        response.put("metrics", metrics);
        return response;
    }

    @GetMapping("/metrics/{metricCode}")
    public Map<String, Object> metricDefinition(@PathVariable String metricCode) {
        MetricDefinition metric = catalogService.getMetric(metricCode);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("metric", metric);
        return response;
    }

    @GetMapping("/employees/{employeeId}/overview")
    public Map<String, Object> employeeOverview(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy) {
        return individualService.getEmployeeOverview(employeeId, startDate, endDate, interval, groupBy);
    }

    @GetMapping("/employees/{employeeId}/attendance")
    public ChartResponseDto employeeAttendance(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String metric,
            @RequestParam(required = false) String chartType) {
        return individualService.getEmployeeAttendance(employeeId, startDate, endDate, interval, groupBy, metric, chartType);
    }

    @GetMapping("/employees/{employeeId}/attendance/trends")
    public ChartResponseDto employeeAttendanceTrends(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return individualService.getAttendanceTrends(employeeId, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/employees/{employeeId}/attendance/distribution")
    public ChartResponseDto employeeAttendanceDistribution(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String chartType) {
        return individualService.getAttendanceDistribution(employeeId, startDate, endDate, chartType);
    }

    @GetMapping("/employees/{employeeId}/leaves")
    public ChartResponseDto employeeLeaves(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String metric,
            @RequestParam(required = false) String chartType) {
        return individualService.getEmployeeLeaves(employeeId, startDate, endDate, interval, groupBy, metric, chartType);
    }

    @GetMapping("/employees/{employeeId}/leave-balance")
    public ChartResponseDto employeeLeaveBalance(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate) {
        return individualService.getLeaveBalance(employeeId, startDate, endDate);
    }

    @GetMapping("/employees/{employeeId}/working-hours")
    public ChartResponseDto employeeWorkingHours(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String metric,
            @RequestParam(required = false) String chartType) {
        return individualService.getEmployeeWorkingHours(employeeId, startDate, endDate, interval, groupBy, metric, chartType);
    }

    @GetMapping("/employees/{employeeId}/overtime")
    public ChartResponseDto employeeOvertime(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return individualService.getOvertimeHistory(employeeId, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/employees/{employeeId}/payroll")
    public ChartResponseDto employeePayroll(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String metric,
            @RequestParam(required = false) String chartType) {
        return individualService.getEmployeePayroll(employeeId, startDate, endDate, interval, groupBy, metric, chartType);
    }

    @GetMapping("/employees/{employeeId}/payroll/breakdown")
    public ChartResponseDto employeePayrollBreakdown(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String chartType) {
        return individualService.getSalaryBreakdown(employeeId, startDate, endDate, chartType);
    }

    @GetMapping("/employees/{employeeId}/performance")
    public ChartResponseDto employeePerformance(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String metric,
            @RequestParam(required = false) String chartType) {
        return individualService.getEmployeePerformance(employeeId, startDate, endDate, interval, groupBy, metric, chartType);
    }

    @GetMapping("/employees/{employeeId}/performance/history")
    public ChartResponseDto employeePerformanceHistory(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return individualService.getPerformanceHistory(employeeId, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/employees/{employeeId}/tasks")
    public ChartResponseDto employeeTasks(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String chartType) {
        return individualService.getTaskCompletion(employeeId, startDate, endDate, chartType);
    }

    @GetMapping("/employees/{employeeId}/reporting-hierarchy")
    public ChartResponseDto employeeReportingHierarchy(
            @PathVariable UUID employeeId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate) {
        return organizationalService.getManagerSubordinateRelationships(employeeId, startDate, endDate);
    }

    @GetMapping("/employees/compare")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto compareEmployees(
            @RequestParam List<UUID> employeeIds,
            @RequestParam(required = false) String metric,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.compareEmployees(employeeIds, metric, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/distribution")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentDistribution(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentDistribution(startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/attendance")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentsAttendance(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentAttendanceAll(startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/payroll")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentsPayroll(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentPayrollExpenditureAll(startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/performance")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentsPerformance(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentPerformance(null, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/{departmentId}")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> departmentAnalytics(
            @PathVariable UUID departmentId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentOverview(departmentId, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/{departmentId}/attendance")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentAttendanceById(
            @PathVariable UUID departmentId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentAttendanceById(departmentId, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/{departmentId}/payroll")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentPayrollById(
            @PathVariable UUID departmentId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentPayrollById(departmentId, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/{departmentId}/performance")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentPerformanceById(
            @PathVariable UUID departmentId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentPerformance(departmentId, startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/departments/{departmentId}/hierarchy")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentHierarchy(
            @PathVariable UUID departmentId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return organizationalService.getOrganizationHierarchyFiltered(departmentId, startDate, endDate, null, null, page, size);
    }

    @GetMapping("/departments/{departmentId}/relationship-graph")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto departmentRelationshipGraph(
            @PathVariable UUID departmentId,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return organizationalService.getRelationshipGraphFiltered(departmentId, startDate, endDate, null, null, page, size);
    }

    @GetMapping("/organization/overview")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> organizationOverview(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy) {
        return organizationalService.getOrganizationOverview(startDate, endDate, interval, groupBy);
    }

    @GetMapping("/organization/joining-trends")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto organizationJoiningTrends(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getEmployeeJoiningTrends(startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/organization/workforce-growth")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto organizationWorkforceGrowth(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getWorkforceGrowth(startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/organization/retention-attrition")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto organizationRetentionAttrition(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getRetentionAndAttrition(startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/organization/payroll-expenditure")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto organizationPayrollExpenditure(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String interval,
            @RequestParam(required = false) String groupBy,
            @RequestParam(required = false) String chartType) {
        return organizationalService.getDepartmentPayrollExpenditureAll(startDate, endDate, interval, groupBy, chartType);
    }

    @GetMapping("/organization/hierarchy")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto organizationHierarchy(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return organizationalService.getOrganizationHierarchyFiltered(null, startDate, endDate, null, null, page, size);
    }

    @GetMapping("/organization/relationship-graph")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto organizationRelationshipGraph(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return organizationalService.getRelationshipGraphFiltered(null, startDate, endDate, null, null, page, size);
    }

    @GetMapping("/organization/reporting-hierarchy")
    @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public ChartResponseDto organizationReportingHierarchy(
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate) {
        return organizationalService.getManagerSubordinateRelationships(null, startDate, endDate);
    }

    @GetMapping("/health/metrics")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> analyticsOperationalMetrics() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("monitoring", queryMonitor.snapshot());
        out.put("cache", responseCache.stats());
        return out;
    }

    @PostMapping("/cache/invalidate")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> invalidateAnalyticsCache() {
        int removed = responseCache.invalidateAll();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("invalidatedEntries", removed);
        out.put("cache", responseCache.stats());
        return out;
    }

    @PostMapping("/generate")
    public ChartResponseDto generateGraph(@RequestBody GenerateAnalyticsRequestDto request) {
        return graphEngine.generate(request);
    }
}
