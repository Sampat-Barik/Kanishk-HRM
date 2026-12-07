package com.kanishk.hrm.analytics.exception;

import com.kanishk.hrm.analytics.dto.AnalyticsErrorResponseDto;
import javax.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Ensures pre-controller MVC protocol errors (405 / 415) under /api/analytics/**
 * return the same standardized AnalyticsErrorResponseDto contract without affecting
 * any non-analytics HRM endpoints.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AnalyticsProtocolExceptionHandler {

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleMethodNotAllowed(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest request) throws HttpRequestMethodNotSupportedException {
        if (request == null || request.getRequestURI() == null || !request.getRequestURI().startsWith("/api/analytics")) {
            throw ex;
        }
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(AnalyticsErrorResponseDto.of(
                        HttpStatus.METHOD_NOT_ALLOWED.value(),
                        "METHOD_NOT_ALLOWED",
                        "HTTP method '" + ex.getMethod() + "' is not supported for this analytics endpoint."));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException ex, HttpServletRequest request) throws HttpMediaTypeNotSupportedException {
        if (request == null || request.getRequestURI() == null || !request.getRequestURI().startsWith("/api/analytics")) {
            throw ex;
        }
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(AnalyticsErrorResponseDto.of(
                        HttpStatus.UNSUPPORTED_MEDIA_TYPE.value(),
                        "UNSUPPORTED_MEDIA_TYPE",
                        "Content-Type must be application/json."));
    }
}
