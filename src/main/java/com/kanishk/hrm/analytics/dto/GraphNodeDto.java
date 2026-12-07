package com.kanishk.hrm.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Collections;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class GraphNodeDto {
    private final String id;
    private final String label;
    private final String type;
    private final String group;
    private final Map<String, Object> attributes;

    public GraphNodeDto(String id, String label, String type, String group, Map<String, Object> attributes) {
        this.id = id;
        this.label = label;
        this.type = type;
        this.group = group;
        this.attributes = attributes == null ? null : Collections.unmodifiableMap(attributes);
    }

    public String getId() { return id; }
    public String getLabel() { return label; }
    public String getType() { return type; }
    public String getGroup() { return group; }
    public Map<String, Object> getAttributes() { return attributes; }
}
