package com.kanishk.hrm.analytics.dto;

import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.ChartType;
import java.util.List;

public class AnalyticsCapabilitiesDto {
    private final boolean success;
    private final List<ChartType> chartTypes;
    private final List<AggregationInterval> intervals;
    private final List<AnalyticsScope> scopes;
    private final int metricCount;
    private final String dataSource;

    public AnalyticsCapabilitiesDto(
            List<ChartType> chartTypes,
            List<AggregationInterval> intervals,
            List<AnalyticsScope> scopes,
            int metricCount,
            String dataSource) {
        this.success = true;
        this.chartTypes = List.copyOf(chartTypes);
        this.intervals = List.copyOf(intervals);
        this.scopes = List.copyOf(scopes);
        this.metricCount = metricCount;
        this.dataSource = dataSource;
    }

    public boolean isSuccess() { return success; }
    public List<ChartType> getChartTypes() { return chartTypes; }
    public List<AggregationInterval> getIntervals() { return intervals; }
    public List<AnalyticsScope> getScopes() { return scopes; }
    public int getMetricCount() { return metricCount; }
    public String getDataSource() { return dataSource; }
}
