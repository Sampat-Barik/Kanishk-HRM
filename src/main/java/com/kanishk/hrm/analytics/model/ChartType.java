package com.kanishk.hrm.analytics.model;

import com.fasterxml.jackson.annotation.JsonValue;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;

public enum ChartType {
    BAR("bar"),
    LINE("line"),
    PIE("pie"),
    DOUGHNUT("doughnut"),
    STACKED_BAR("stacked_bar"),
    SCATTER("scatter"),
    HIERARCHY_TREE("hierarchy_tree"),
    NODE_EDGE_GRAPH("node_edge_graph");

    private final String wireValue;

    ChartType(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String getWireValue() {
        return wireValue;
    }

    public boolean isStructuralGraph() {
        return this == HIERARCHY_TREE || this == NODE_EDGE_GRAPH;
    }

    public static ChartType fromWireValue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_CHART_TYPE", "chartType must not be blank.");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        for (ChartType type : values()) {
            if (type.wireValue.equals(normalized) || type.name().equalsIgnoreCase(normalized)) {
                return type;
            }
        }
        String allowed = Arrays.stream(values()).map(ChartType::getWireValue).collect(Collectors.joining(", "));
        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_CHART_TYPE",
                "Unsupported chartType '" + raw + "'. Supported values: " + allowed);
    }

    public static Set<String> allWireValues() {
        return Arrays.stream(values()).map(ChartType::getWireValue).collect(Collectors.toUnmodifiableSet());
    }
}
