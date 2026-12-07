package com.kanishk.hrm.analytics.mapper;

import com.kanishk.hrm.analytics.dto.ChartDatasetDto;
import com.kanishk.hrm.analytics.dto.ChartMetadataDto;
import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.dto.GraphEdgeDto;
import com.kanishk.hrm.analytics.dto.GraphNodeDto;
import com.kanishk.hrm.analytics.dto.HierarchyNodeDto;
import com.kanishk.hrm.analytics.dto.ScatterPointDto;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.model.DataAvailability;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator.DateRange;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * Fluent builder for standardized chart and graph responses across all 8 supported ChartType formats:
 * bar, line, pie, doughnut, stacked_bar, scatter, hierarchy_tree, and node_edge_graph.
 */
public final class ChartResponseBuilder {

    private final ChartType chartType;
    private UUID employeeId;
    private UUID departmentId;
    private String scope;
    private String metric;
    private String title;
    private String unit;
    private List<String> labels = new ArrayList<>();
    private final List<ChartDatasetDto> datasets = new ArrayList<>();
    private HierarchyNodeDto hierarchy;
    private List<GraphNodeDto> nodes;
    private List<GraphEdgeDto> edges;
    private LocalDate startDate;
    private LocalDate endDate;
    private String interval;
    private long startedNanos = -1L;
    private Instant generatedAt;
    private int recordCount;
    private DataAvailability dataAvailability;
    private Boolean schemaSupported;
    private Boolean hasRecords;
    private String currency;
    private String source = ChartResponseMapper.DATA_SOURCE;
    private String schemaNote;
    private Map<String, Object> extra;

    private ChartResponseBuilder(ChartType chartType) {
        if (chartType == null) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_CHART_TYPE", "chartType is required.");
        }
        this.chartType = chartType;
    }

    public static ChartResponseBuilder of(ChartType chartType) {
        return new ChartResponseBuilder(chartType);
    }

    public static ChartResponseBuilder forMetric(MetricDefinition metric) {
        if (metric == null) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_METRIC", "metric definition is required.");
        }
        return forMetric(metric, metric.getDefaultChartType());
    }

    public static ChartResponseBuilder forMetric(MetricDefinition metric, ChartType chartType) {
        if (metric == null) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_METRIC", "metric definition is required.");
        }
        return new ChartResponseBuilder(chartType)
                .metric(metric.getCode())
                .title(metric.getTitle())
                .unit(metric.getUnit())
                .scope(metric.getScope())
                .schemaSupported(metric.isSchemaSupported())
                .schemaNote(metric.getSchemaNote());
    }

    public ChartResponseBuilder employeeId(UUID employeeId) {
        this.employeeId = employeeId;
        return this;
    }

    public ChartResponseBuilder departmentId(UUID departmentId) {
        this.departmentId = departmentId;
        return this;
    }

    public ChartResponseBuilder scope(AnalyticsScope scope) {
        this.scope = scope == null ? null : scope.getWireValue();
        return this;
    }

    public ChartResponseBuilder scope(String scope) {
        this.scope = scope;
        return this;
    }

    public ChartResponseBuilder metric(String metric) {
        this.metric = metric;
        return this;
    }

    public ChartResponseBuilder title(String title) {
        this.title = title;
        return this;
    }

    public ChartResponseBuilder unit(String unit) {
        this.unit = unit;
        return this;
    }

    public ChartResponseBuilder labels(List<String> labels) {
        this.labels = labels == null ? new ArrayList<>() : new ArrayList<>(labels);
        return this;
    }

    public ChartResponseBuilder addDataset(String label, List<Number> data) {
        this.datasets.add(ChartDatasetDto.series(label, data, this.unit));
        return this;
    }

    public ChartResponseBuilder addStackedDataset(String label, String stack, List<Number> data) {
        this.datasets.add(ChartDatasetDto.stacked(label, stack, data, this.unit));
        return this;
    }

    public ChartResponseBuilder addScatterDataset(String label, List<ScatterPointDto> points) {
        this.datasets.add(ChartDatasetDto.scatter(label, points, this.unit));
        return this;
    }

    public ChartResponseBuilder addDataset(ChartDatasetDto dataset) {
        if (dataset != null) {
            this.datasets.add(dataset);
        }
        return this;
    }

    public ChartResponseBuilder datasets(List<ChartDatasetDto> datasets) {
        this.datasets.clear();
        if (datasets != null) {
            this.datasets.addAll(datasets);
        }
        return this;
    }

    public ChartResponseBuilder hierarchy(HierarchyNodeDto root) {
        this.hierarchy = root;
        return this;
    }

    public ChartResponseBuilder nodes(List<GraphNodeDto> nodes) {
        this.nodes = nodes == null ? new ArrayList<>() : new ArrayList<>(nodes);
        return this;
    }

    public ChartResponseBuilder addNode(GraphNodeDto node) {
        if (this.nodes == null) {
            this.nodes = new ArrayList<>();
        }
        if (node != null) {
            this.nodes.add(node);
        }
        return this;
    }

    public ChartResponseBuilder edges(List<GraphEdgeDto> edges) {
        this.edges = edges == null ? new ArrayList<>() : new ArrayList<>(edges);
        return this;
    }

    public ChartResponseBuilder addEdge(GraphEdgeDto edge) {
        if (this.edges == null) {
            this.edges = new ArrayList<>();
        }
        if (edge != null) {
            this.edges.add(edge);
        }
        return this;
    }

    public ChartResponseBuilder dateRange(DateRange range) {
        if (range != null) {
            this.startDate = range.getStartDate();
            this.endDate = range.getEndDate();
        }
        return this;
    }

    public ChartResponseBuilder dateRange(LocalDate startDate, LocalDate endDate) {
        this.startDate = startDate;
        this.endDate = endDate;
        return this;
    }

    public ChartResponseBuilder interval(AggregationInterval interval) {
        this.interval = interval == null ? null : interval.getWireValue();
        return this;
    }

    public ChartResponseBuilder groupBy(String groupBy) {
        this.interval = groupBy;
        return this;
    }

    public ChartResponseBuilder startedNanos(long startedNanos) {
        this.startedNanos = startedNanos;
        return this;
    }

    public ChartResponseBuilder generatedAt(Instant generatedAt) {
        this.generatedAt = generatedAt;
        return this;
    }

    public ChartResponseBuilder recordCount(int recordCount) {
        this.recordCount = recordCount;
        return this;
    }

    public ChartResponseBuilder dataAvailability(DataAvailability dataAvailability) {
        this.dataAvailability = dataAvailability;
        return this;
    }

    public ChartResponseBuilder schemaSupported(Boolean schemaSupported) {
        this.schemaSupported = schemaSupported;
        return this;
    }

    public ChartResponseBuilder hasRecords(Boolean hasRecords) {
        this.hasRecords = hasRecords;
        return this;
    }

    public ChartResponseBuilder currency(String currency) {
        this.currency = currency;
        return this;
    }

    public ChartResponseBuilder source(String source) {
        this.source = source;
        return this;
    }

    public ChartResponseBuilder schemaNote(String schemaNote) {
        this.schemaNote = schemaNote;
        return this;
    }

    public ChartResponseBuilder extra(Map<String, Object> extra) {
        this.extra = extra == null ? null : new LinkedHashMap<>(extra);
        return this;
    }

    public ChartResponseBuilder putExtra(String key, Object value) {
        if (this.extra == null) {
            this.extra = new LinkedHashMap<>();
        }
        this.extra.put(key, value);
        return this;
    }

    public ChartResponseDto build() {
        if (title == null || title.isBlank()) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_CHART_TITLE", "Chart title is required.");
        }
        if (chartType == ChartType.HIERARCHY_TREE && hierarchy == null) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_HIERARCHY_ROOT",
                    "hierarchy_tree chart responses require a root HierarchyNodeDto.");
        }

        List<GraphNodeDto> finalNodes = chartType == ChartType.NODE_EDGE_GRAPH
                ? (nodes == null ? List.of() : List.copyOf(nodes))
                : nodes;
        List<GraphEdgeDto> finalEdges = chartType == ChartType.NODE_EDGE_GRAPH
                ? (edges == null ? List.of() : List.copyOf(edges))
                : edges;

        long elapsedMs = startedNanos < 0L ? 0L : Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
        String ts = (generatedAt == null ? Instant.now() : generatedAt).toString();
        Map<String, Object> finalExtra = extra == null ? null : Collections.unmodifiableMap(extra);

        Boolean resolvedHasRecords = hasRecords != null ? hasRecords
                : (dataAvailability == null ? null : (recordCount > 0));
        ChartMetadataDto metadata = new ChartMetadataDto(
                startDate != null ? startDate.toString() : null,
                endDate != null ? endDate.toString() : null,
                interval,
                interval,
                unit,
                ts,
                source,
                elapsedMs,
                recordCount,
                dataAvailability,
                schemaSupported,
                resolvedHasRecords,
                currency,
                schemaNote,
                finalExtra
        );

        return new ChartResponseDto(
                true,
                employeeId != null ? employeeId.toString() : null,
                departmentId != null ? departmentId.toString() : null,
                scope,
                metric,
                chartType.getWireValue(),
                title,
                unit,
                labels,
                datasets,
                hierarchy,
                finalNodes,
                finalEdges,
                metadata
        );
    }
}
