package com.kanishk.hrm.analytics.model;

import java.util.List;
import java.util.Set;

public final class MetricDefinition {
    private final String code;
    private final String title;
    private final String unit;
    private final AnalyticsScope scope;
    private final ChartType defaultChartType;
    private final Set<ChartType> allowedChartTypes;
    private final Set<AggregationInterval> supportedIntervals;
    private final boolean sensitive;
    private final boolean schemaSupported;
    private final List<String> backingTables;
    private final String schemaNote;

    public MetricDefinition(
            String code,
            String title,
            String unit,
            AnalyticsScope scope,
            ChartType defaultChartType,
            Set<ChartType> allowedChartTypes,
            Set<AggregationInterval> supportedIntervals,
            boolean sensitive,
            List<String> backingTables,
            String schemaNote) {
        this(code, title, unit, scope, defaultChartType, allowedChartTypes, supportedIntervals,
                sensitive, true, backingTables, schemaNote);
    }

    public MetricDefinition(
            String code,
            String title,
            String unit,
            AnalyticsScope scope,
            ChartType defaultChartType,
            Set<ChartType> allowedChartTypes,
            Set<AggregationInterval> supportedIntervals,
            boolean sensitive,
            boolean schemaSupported,
            List<String> backingTables,
            String schemaNote) {
        this.code = code;
        this.title = title;
        this.unit = unit;
        this.scope = scope;
        this.defaultChartType = defaultChartType;
        this.allowedChartTypes = Set.copyOf(allowedChartTypes);
        this.supportedIntervals = Set.copyOf(supportedIntervals);
        this.sensitive = sensitive;
        this.schemaSupported = schemaSupported;
        this.backingTables = List.copyOf(backingTables);
        this.schemaNote = schemaNote;
    }

    public String getCode() { return code; }
    public String getTitle() { return title; }
    public String getUnit() { return unit; }
    public AnalyticsScope getScope() { return scope; }
    public ChartType getDefaultChartType() { return defaultChartType; }
    public Set<ChartType> getAllowedChartTypes() { return allowedChartTypes; }
    public Set<AggregationInterval> getSupportedIntervals() { return supportedIntervals; }
    public boolean isSensitive() { return sensitive; }
    public boolean isSchemaSupported() { return schemaSupported; }
    public List<String> getBackingTables() { return backingTables; }
    public String getSchemaNote() { return schemaNote; }
}
