package com.kanishk.hrm.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Collections;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class ScatterPointDto {
    private final Number x;
    private final Number y;
    private final String label;
    private final Map<String, Object> metadata;

    public ScatterPointDto(Number x, Number y, String label) {
        this(x, y, label, null);
    }

    public ScatterPointDto(Number x, Number y, String label, Map<String, Object> metadata) {
        this.x = x;
        this.y = y;
        this.label = label;
        this.metadata = metadata == null ? null : Collections.unmodifiableMap(metadata);
    }

    public Number getX() { return x; }
    public Number getY() { return y; }
    public String getLabel() { return label; }
    public Map<String, Object> getMetadata() { return metadata; }
}
