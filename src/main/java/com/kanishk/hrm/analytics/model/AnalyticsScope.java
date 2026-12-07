package com.kanishk.hrm.analytics.model;

import com.fasterxml.jackson.annotation.JsonValue;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;

public enum AnalyticsScope {
    EMPLOYEE("employee"),
    COMPARISON("comparison"),
    DEPARTMENT("department"),
    ORGANIZATION("organization");

    private final String wireValue;

    AnalyticsScope(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String getWireValue() {
        return wireValue;
    }

    public static AnalyticsScope fromWireValue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_SCOPE", "scope must not be blank.");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (AnalyticsScope scope : values()) {
            if (scope.wireValue.equals(normalized) || scope.name().equalsIgnoreCase(normalized)) {
                return scope;
            }
        }
        String allowed = Arrays.stream(values()).map(AnalyticsScope::getWireValue).collect(Collectors.joining(", "));
        throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INVALID_SCOPE",
                "Unsupported scope '" + raw + "'. Supported values: " + allowed);
    }
}
