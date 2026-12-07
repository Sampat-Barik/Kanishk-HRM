package com.kanishk.hrm.analytics.model;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Distinguishes real numeric values (including legitimate zeros) from missing records
 * and metrics unsupported by the current database schema.
 */
public enum DataAvailability {
    /** Schema supports the metric and matching records exist in the requested range. */
    AVAILABLE("AVAILABLE"),
    /** Backing records exist, but rely on proxy tables or contain incomplete/open entries. */
    PARTIAL("PARTIAL"),
    /** Schema supports the metric, but no records exist for the employee in the requested range. */
    NO_DATA("NO_DATA"),
    /** Metric is not supported by the current database schema (e.g., no leave quota table). */
    UNAVAILABLE("UNAVAILABLE");

    private final String wireValue;

    DataAvailability(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String getWireValue() {
        return wireValue;
    }
}
