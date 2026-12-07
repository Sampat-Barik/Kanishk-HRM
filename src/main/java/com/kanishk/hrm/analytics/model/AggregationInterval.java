package com.kanishk.hrm.analytics.model;

import com.fasterxml.jackson.annotation.JsonValue;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;

public enum AggregationInterval {
    DAY("day"),
    WEEK("week"),
    MONTH("month"),
    QUARTER("quarter"),
    YEAR("year");

    private final String wireValue;

    AggregationInterval(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String getWireValue() {
        return wireValue;
    }

    public static AggregationInterval fromWireValue(String raw, AggregationInterval defaultInterval) {
        if (raw == null || raw.isBlank()) {
            return defaultInterval;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (AggregationInterval interval : values()) {
            if (interval.wireValue.equals(normalized) || interval.name().equalsIgnoreCase(normalized)) {
                return interval;
            }
        }
        String allowed = Arrays.stream(values()).map(AggregationInterval::getWireValue).collect(Collectors.joining(", "));
        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_INTERVAL",
                "Unsupported interval '" + raw + "'. Supported values: " + allowed);
    }
}
