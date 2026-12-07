package com.kanishk.hrm.analytics.exception;

import com.kanishk.hrm.analytics.dto.AnalyticsErrorResponseDto;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Centralized, sanitized exception handling for all /api/analytics endpoints.
 * Guarantees consistent AnalyticsErrorResponseDto payloads and HTTP status codes
 * without ever leaking raw SQL, JDBC connection strings, credentials, or stack traces.
 */
@RestControllerAdvice(basePackages = "com.kanishk.hrm.analytics")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AnalyticsExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsExceptionHandler.class);

    @ExceptionHandler(AnalyticsException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleAnalyticsException(AnalyticsException ex) {
        AnalyticsErrorResponseDto body = new AnalyticsErrorResponseDto(
                ex.getStatus().value(), ex.getCode(), ex.getMessage(), ex.getDetails());
        return ResponseEntity.status(ex.getStatus()).body(body);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleAccessDenied(AccessDeniedException ex) {
        AnalyticsErrorResponseDto body = AnalyticsErrorResponseDto.of(
                HttpStatus.FORBIDDEN.value(),
                "FORBIDDEN",
                "You do not have permission to access this analytics resource.");
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(body);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        AnalyticsErrorResponseDto body = new AnalyticsErrorResponseDto(
                HttpStatus.BAD_REQUEST.value(),
                "INVALID_PARAMETER",
                "Invalid value for parameter '" + ex.getName() + "'",
                Map.of("parameter", ex.getName()));
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleMissingParameter(MissingServletRequestParameterException ex) {
        AnalyticsErrorResponseDto body = new AnalyticsErrorResponseDto(
                HttpStatus.BAD_REQUEST.value(),
                "MISSING_PARAMETER",
                "Required parameter '" + ex.getParameterName() + "' is missing.",
                Map.of("parameter", ex.getParameterName()));
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleUnreadableBody(HttpMessageNotReadableException ex) {
        AnalyticsErrorResponseDto body = AnalyticsErrorResponseDto.of(
                HttpStatus.BAD_REQUEST.value(),
                "MALFORMED_REQUEST_BODY",
                "Request body is missing or contains malformed JSON.");
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex) {
        AnalyticsErrorResponseDto body = AnalyticsErrorResponseDto.of(
                HttpStatus.METHOD_NOT_ALLOWED.value(),
                "METHOD_NOT_ALLOWED",
                "HTTP method '" + ex.getMethod() + "' is not supported for this analytics endpoint.");
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(body);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex) {
        AnalyticsErrorResponseDto body = AnalyticsErrorResponseDto.of(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE.value(),
                "UNSUPPORTED_MEDIA_TYPE",
                "Content-Type must be application/json.");
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(body);
    }

    @ExceptionHandler(QueryTimeoutException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleQueryTimeout(QueryTimeoutException ex) {
        String refId = UUID.randomUUID().toString().substring(0, 8);
        log.warn("Analytics query timed out [ref={}]: {}", refId, ex.getClass().getSimpleName());
        AnalyticsErrorResponseDto body = new AnalyticsErrorResponseDto(
                HttpStatus.GATEWAY_TIMEOUT.value(),
                "QUERY_TIMEOUT",
                "Analytics query exceeded the maximum execution time. Try narrowing the date range.",
                Map.of("referenceId", refId));
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(body);
    }

    @ExceptionHandler(DataAccessResourceFailureException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleDatabaseUnavailable(DataAccessResourceFailureException ex) {
        String refId = UUID.randomUUID().toString().substring(0, 8);
        log.error("Analytics database connection failure [ref={}]: {}", refId, ex.getClass().getSimpleName());
        AnalyticsErrorResponseDto body = new AnalyticsErrorResponseDto(
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                "DATABASE_UNAVAILABLE",
                "Analytics database is temporarily unavailable. Please retry shortly.",
                Map.of("referenceId", refId));
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleDataAccessError(DataAccessException ex) {
        String refId = UUID.randomUUID().toString().substring(0, 8);
        log.error("Analytics database query error [ref={}]: {}", refId, ex.getClass().getSimpleName());
        AnalyticsErrorResponseDto body = new AnalyticsErrorResponseDto(
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                "ANALYTICS_DATA_ERROR",
                "Unable to retrieve analytics data at this time.",
                Map.of("referenceId", refId));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<AnalyticsErrorResponseDto> handleUnexpectedException(Exception ex) {
        String refId = UUID.randomUUID().toString().substring(0, 8);
        log.error("Unexpected analytics error [ref={}]: {}", refId, ex.getClass().getSimpleName());
        AnalyticsErrorResponseDto body = new AnalyticsErrorResponseDto(
                HttpStatus.INTERNAL_SERVER_ERROR.value(),
                "INTERNAL_ANALYTICS_ERROR",
                "An unexpected error occurred while processing the analytics request.",
                Map.of("referenceId", refId));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }
}
