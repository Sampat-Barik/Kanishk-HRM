package com.kanishk.hrm.analytics.service;

import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.dto.GenerateAnalyticsRequestDto;
import com.kanishk.hrm.analytics.engine.DynamicGraphGenerationEngine;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Unified facade coordinating individual, comparative, departmental, organizational,
 * and centralized dynamic graph-generation pipelines.
 */
@Service
@Transactional(readOnly = true)
public class EmployeeAnalyticsService {

    private final IndividualEmployeeAnalyticsService individualService;
    private final OrganizationalAnalyticsService organizationalService;
    private final DynamicGraphGenerationEngine graphEngine;

    public EmployeeAnalyticsService(
            IndividualEmployeeAnalyticsService individualService,
            OrganizationalAnalyticsService organizationalService,
            DynamicGraphGenerationEngine graphEngine) {
        this.individualService = individualService;
        this.organizationalService = organizationalService;
        this.graphEngine = graphEngine;
    }

    public Map<String, Object> getEmployeeOverview(UUID employeeId, String startDate, String endDate, String groupBy) {
        return individualService.getEmployeeOverview(employeeId, startDate, endDate, null, groupBy);
    }

    public ChartResponseDto getEmployeeAttendance(
            UUID employeeId, String startDate, String endDate, String groupBy, String chartType) {
        return individualService.getEmployeeAttendance(employeeId, startDate, endDate, null, groupBy, null, chartType);
    }

    public ChartResponseDto getEmployeeLeaves(UUID employeeId, String startDate, String endDate, String chartType) {
        return individualService.getEmployeeLeaves(employeeId, startDate, endDate, null, null, null, chartType);
    }

    public ChartResponseDto getEmployeeWorkingHours(
            UUID employeeId, String startDate, String endDate, String groupBy, String metric, String chartType) {
        return individualService.getEmployeeWorkingHours(employeeId, startDate, endDate, null, groupBy, metric, chartType);
    }

    public ChartResponseDto getEmployeePayroll(
            UUID employeeId, String startDate, String endDate, String groupBy, String metric, String chartType) {
        return individualService.getEmployeePayroll(employeeId, startDate, endDate, null, groupBy, metric, chartType);
    }

    public ChartResponseDto getEmployeePerformance(
            UUID employeeId, String startDate, String endDate, String groupBy, String metric, String chartType) {
        return individualService.getEmployeePerformance(employeeId, startDate, endDate, null, groupBy, metric, chartType);
    }

    public ChartResponseDto compareEmployees(
            List<UUID> rawEmployeeIds, String metric, String startDate, String endDate, String groupBy, String chartType) {
        return organizationalService.compareEmployees(rawEmployeeIds, metric, startDate, endDate, null, groupBy, chartType);
    }

    public Map<String, Object> getDepartmentAnalytics(
            UUID departmentId, String startDate, String endDate, String groupBy, String chartType) {
        return organizationalService.getDepartmentOverview(departmentId, startDate, endDate, null, groupBy, chartType);
    }

    public Map<String, Object> getOrganizationOverview(String startDate, String endDate, String groupBy) {
        return organizationalService.getOrganizationOverview(startDate, endDate, null, groupBy);
    }

    public ChartResponseDto generateGraph(GenerateAnalyticsRequestDto req) {
        return graphEngine.generate(req);
    }
}
