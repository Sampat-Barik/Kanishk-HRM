package com.kanishk.hrm.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class HierarchyNodeDto {
    private final String id;
    private final String label;
    private final String role;
    private final Number value;
    private final Map<String, Object> attributes;
    private final List<HierarchyNodeDto> children;

    public HierarchyNodeDto(
            String id,
            String label,
            String role,
            Number value,
            Map<String, Object> attributes,
            List<HierarchyNodeDto> children) {
        this.id = id;
        this.label = label;
        this.role = role;
        this.value = value;
        this.attributes = attributes == null ? null : Collections.unmodifiableMap(attributes);
        this.children = children == null ? List.of() : List.copyOf(children);
    }

    public String getId() { return id; }
    public String getLabel() { return label; }
    public String getRole() { return role; }
    public Number getValue() { return value; }
    public Map<String, Object> getAttributes() { return attributes; }
    public List<HierarchyNodeDto> getChildren() { return children; }
}
