package com.kanishk.hrm.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class GraphEdgeDto {
    private final String source;
    private final String target;
    private final String relation;
    private final Number weight;
    private final String label;

    public GraphEdgeDto(String source, String target, String relation, Number weight, String label) {
        this.source = source;
        this.target = target;
        this.relation = relation;
        this.weight = weight;
        this.label = label;
    }

    public String getSource() { return source; }
    public String getTarget() { return target; }
    public String getRelation() { return relation; }
    public Number getWeight() { return weight; }
    public String getLabel() { return label; }
}
