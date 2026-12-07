package com.kanishk.hrm.analytics.dto;

import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import java.util.List;

/**
 * Role-scoped response contract for GET /api/analytics/available-metrics.
 * Exposes only metrics, scopes, and chart types permitted for the authenticated Clerk user.
 */
public class AvailableMetricsDto {
    private final boolean success;
    private final String role;
    private final List<AnalyticsScope> allowedScopes;
    private final int count;
    private final List<ChartType> availableChartTypes;
    private final List<AggregationInterval> supportedIntervals;
    private final List<String> supportedFilters;
    private final List<MetricDefinition> metrics;
    private final List<MetricDefinition> unavailableMetrics;

    public AvailableMetricsDto(
            String role,
            List<AnalyticsScope> allowedScopes,
            List<ChartType> availableChartTypes,
            List<AggregationInterval> supportedIntervals,
            List<String> supportedFilters,
            List<MetricDefinition> metrics,
            List<MetricDefinition> unavailableMetrics) {
        this.success = true;
        this.role = role;
        this.allowedScopes = List.copyOf(allowedScopes);
        this.count = metrics.size();
        this.availableChartTypes = List.copyOf(availableChartTypes);
        this.supportedIntervals = List.copyOf(supportedIntervals);
        this.supportedFilters = List.copyOf(supportedFilters);
        this.metrics = List.copyOf(metrics);
        this.unavailableMetrics = List.copyOf(unavailableMetrics);
    }

    public boolean isSuccess() { return success; }
    public String getRole() { return role; }
    public List<AnalyticsScope> getAllowedScopes() { return allowedScopes; }
    public int getCount() { return count; }
    public List<ChartType> getAvailableChartTypes() { return availableChartTypes; }
    public List<AggregationInterval> getSupportedIntervals() { return supportedIntervals; }
    public List<String> getSupportedFilters() { return supportedFilters; }
    public List<MetricDefinition> getMetrics() { return metrics; }
    public List<MetricDefinition> getUnavailableMetrics() { return unavailableMetrics; }
}
