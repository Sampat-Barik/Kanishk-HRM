package com.kanishk.hrm.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class AnalyticsErrorResponseDto {
    private final boolean success;
    private final int status;
    private final String errorCode;
    private final String message;
    private final String timestamp;
    private final Map<String, Object> details;

    public AnalyticsErrorResponseDto(int status, String errorCode, String message, Map<String, Object> details) {
        this.success = false;
        this.status = status;
        this.errorCode = errorCode;
        this.message = message;
        this.timestamp = Instant.now().toString();
        this.details = details == null ? null : Collections.unmodifiableMap(details);
    }

    public static AnalyticsErrorResponseDto of(int status, String errorCode, String message) {
        return new AnalyticsErrorResponseDto(status, errorCode, message, null);
    }

    public boolean isSuccess() { return success; }
    public int getStatus() { return status; }
    public String getErrorCode() { return errorCode; }
    public String getMessage() { return message; }
    public String getTimestamp() { return timestamp; }
    public Map<String, Object> getDetails() { return details; }
}
