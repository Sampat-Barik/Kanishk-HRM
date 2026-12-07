package com.kanishk.hrm.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class ChartDatasetDto {
    private final String label;
    private final List<Number> data;
    private final String unit;
    private final String stack;
    private final List<ScatterPointDto> points;

    public ChartDatasetDto(String label, List<Number> data) {
        this(label, data, null, null, null);
    }

    public ChartDatasetDto(
            String label,
            List<Number> data,
            String unit,
            String stack,
            List<ScatterPointDto> points) {
        this.label = label;
        this.data = data == null ? null : Collections.unmodifiableList(new ArrayList<>(data));
        this.unit = unit;
        this.stack = stack;
        this.points = points == null ? null : Collections.unmodifiableList(new ArrayList<>(points));
    }

    public static ChartDatasetDto series(String label, List<Number> data, String unit) {
        return new ChartDatasetDto(label, data, unit, null, null);
    }

    public static ChartDatasetDto stacked(String label, String stack, List<Number> data, String unit) {
        return new ChartDatasetDto(label, data, unit, stack, null);
    }

    public static ChartDatasetDto scatter(String label, List<ScatterPointDto> points, String unit) {
        return new ChartDatasetDto(label, null, unit, null, points);
    }

    public String getLabel() { return label; }
    public List<Number> getData() { return data; }
    public String getUnit() { return unit; }
    public String getStack() { return stack; }
    public List<ScatterPointDto> getPoints() { return points; }
}
