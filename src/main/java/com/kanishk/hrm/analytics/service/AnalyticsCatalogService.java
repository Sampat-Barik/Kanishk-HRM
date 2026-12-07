package com.kanishk.hrm.analytics.service;

import com.kanishk.hrm.analytics.dto.AnalyticsCapabilitiesDto;
import com.kanishk.hrm.analytics.dto.AnalyticsQueryRequestDto;
import com.kanishk.hrm.analytics.dto.AvailableMetricsDto;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import com.kanishk.hrm.analytics.mapper.ChartResponseMapper;
import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import com.kanishk.hrm.analytics.registry.MetricRegistry;
import com.kanishk.hrm.analytics.security.AnalyticsAccessGuard;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator.ValidatedAnalyticsQuery;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Pure metadata, capability discovery, role-aware metric listing, and request validation service
 * backed by MetricRegistry. Performs no database queries.
 */
@Service
public class AnalyticsCatalogService {

    private final MetricRegistry metricRegistry;
    private final AnalyticsRequestValidator validator;
    private final AnalyticsAccessGuard guard;

    public AnalyticsCatalogService(
            MetricRegistry metricRegistry,
            AnalyticsRequestValidator validator,
            AnalyticsAccessGuard guard) {
        this.metricRegistry = metricRegistry;
        this.validator = validator;
        this.guard = guard;
    }

    public List<MetricDefinition> listMetrics(String scopeFilter, String chartTypeFilter) {
        AnalyticsScope scope = (scopeFilter == null || scopeFilter.isBlank())
                ? null
                : AnalyticsScope.fromWireValue(scopeFilter);
        ChartType chartType = (chartTypeFilter == null || chartTypeFilter.isBlank())
                ? null
                : ChartType.fromWireValue(chartTypeFilter);
        boolean elevated = guard.isHrOrAdmin();

        return metricRegistry.listAll().stream()
                .filter(def -> elevated || def.getScope() == AnalyticsScope.EMPLOYEE)
                .filter(def -> scope == null || def.getScope() == scope)
                .filter(def -> chartType == null || def.getAllowedChartTypes().contains(chartType))
                .collect(Collectors.toList());
    }

    /**
     * Returns only the metrics, scopes, intervals, and chart types authorized for the
     * currently authenticated Clerk user.
     */
    public AvailableMetricsDto getAvailableMetricsForCurrentUser(String scopeFilter, String chartTypeFilter) {
        guard.currentUserId();
        boolean elevated = guard.isHrOrAdmin();
        String role = guard.isAdmin() ? "ADMIN" : (guard.isHr() ? "HR" : "EMPLOYEE");
        List<AnalyticsScope> allowedScopes = elevated
                ? List.of(AnalyticsScope.EMPLOYEE, AnalyticsScope.COMPARISON, AnalyticsScope.DEPARTMENT, AnalyticsScope.ORGANIZATION)
                : List.of(AnalyticsScope.EMPLOYEE);

        AnalyticsScope requestedScope = (scopeFilter == null || scopeFilter.isBlank())
                ? null
                : AnalyticsScope.fromWireValue(scopeFilter);
        ChartType requestedChart = (chartTypeFilter == null || chartTypeFilter.isBlank())
                ? null
                : ChartType.fromWireValue(chartTypeFilter);

        List<MetricDefinition> available = new ArrayList<>();
        List<MetricDefinition> unavailable = new ArrayList<>();
        Set<ChartType> chartTypes = EnumSet.noneOf(ChartType.class);
        Set<AggregationInterval> intervals = EnumSet.noneOf(AggregationInterval.class);

        for (MetricDefinition def : metricRegistry.listAll()) {
            if (!allowedScopes.contains(def.getScope())) continue;
            if (requestedScope != null && def.getScope() != requestedScope) continue;
            if (requestedChart != null && !def.getAllowedChartTypes().contains(requestedChart)) continue;

            if (def.isSchemaSupported()) {
                available.add(def);
                chartTypes.addAll(def.getAllowedChartTypes());
                intervals.addAll(def.getSupportedIntervals());
            } else {
                unavailable.add(def);
            }
        }

        List<ChartType> orderedCharts = Arrays.stream(ChartType.values())
                .filter(chartTypes::contains)
                .collect(Collectors.toList());
        List<AggregationInterval> orderedIntervals = Arrays.stream(AggregationInterval.values())
                .filter(intervals::contains)
                .collect(Collectors.toList());

        List<String> supportedFilters = elevated
                ? AnalyticsRequestValidator.SUPPORTED_FILTER_KEYS
                : List.of("leaveStatus", "leaveType", "priority");

        return new AvailableMetricsDto(
                role,
                allowedScopes,
                orderedCharts,
                orderedIntervals,
                supportedFilters,
                available,
                unavailable
        );
    }

    public MetricDefinition getMetric(String metricCode) {
        MetricDefinition def = metricRegistry.requireMetric(metricCode);
        if (!guard.isHrOrAdmin() && def.getScope() != AnalyticsScope.EMPLOYEE) {
            throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_ANALYTICS_SCOPE",
                    "Insufficient permissions to view definition for metric '" + def.getCode() + "'.");
        }
        return def;
    }

    public AnalyticsCapabilitiesDto getCapabilities() {
        return new AnalyticsCapabilitiesDto(
                Arrays.asList(ChartType.values()),
                Arrays.asList(AggregationInterval.values()),
                Arrays.asList(AnalyticsScope.values()),
                metricRegistry.listAll().size(),
                ChartResponseMapper.DATA_SOURCE
        );
    }

    public ValidatedAnalyticsQuery validateQuery(AnalyticsQueryRequestDto request) {
        return validator.validateQueryRequest(request, metricRegistry);
    }
}
