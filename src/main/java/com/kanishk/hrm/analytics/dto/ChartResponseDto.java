package com.kanishk.hrm.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ChartResponseDto {
    private final boolean success;
    private final String employeeId;
    private final String departmentId;
    private final String scope;
    private final String metric;
    private final String chartType;
    private final String title;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String unit;
    private final List<String> labels;
    private final List<ChartDatasetDto> datasets;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final HierarchyNodeDto hierarchy;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final List<GraphNodeDto> nodes;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final List<GraphEdgeDto> edges;
    private final ChartMetadataDto metadata;

    public ChartResponseDto(
            boolean success,
            String employeeId,
            String departmentId,
            String scope,
            String metric,
            String chartType,
            String title,
            List<String> labels,
            List<ChartDatasetDto> datasets,
            ChartMetadataDto metadata) {
        this(success, employeeId, departmentId, scope, metric, chartType, title,
                null, labels, datasets, null, null, null, metadata);
    }

    public ChartResponseDto(
            boolean success,
            String employeeId,
            String departmentId,
            String scope,
            String metric,
            String chartType,
            String title,
            String unit,
            List<String> labels,
            List<ChartDatasetDto> datasets,
            HierarchyNodeDto hierarchy,
            List<GraphNodeDto> nodes,
            List<GraphEdgeDto> edges,
            ChartMetadataDto metadata) {
        this.success = success;
        this.employeeId = employeeId;
        this.departmentId = departmentId;
        this.scope = scope;
        this.metric = metric;
        this.chartType = chartType;
        this.title = title;
        this.unit = unit;
        this.labels = labels == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(labels));
        this.datasets = datasets == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(datasets));
        this.hierarchy = hierarchy;
        this.nodes = nodes == null ? null : Collections.unmodifiableList(new ArrayList<>(nodes));
        this.edges = edges == null ? null : Collections.unmodifiableList(new ArrayList<>(edges));
        this.metadata = metadata;
    }

    public boolean isSuccess() { return success; }
    public String getEmployeeId() { return employeeId; }
    public String getDepartmentId() { return departmentId; }
    public String getScope() { return scope; }
    public String getMetric() { return metric; }
    public String getChartType() { return chartType; }
    public String getTitle() { return title; }
    public String getUnit() { return unit; }
    public List<String> getLabels() { return labels; }
    public List<ChartDatasetDto> getDatasets() { return datasets; }
    public HierarchyNodeDto getHierarchy() { return hierarchy; }
    public List<GraphNodeDto> getNodes() { return nodes; }
    public List<GraphEdgeDto> getEdges() { return edges; }
    public ChartMetadataDto getMetadata() { return metadata; }
}
