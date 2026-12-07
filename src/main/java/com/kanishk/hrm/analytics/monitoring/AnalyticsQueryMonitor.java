package com.kanishk.hrm.analytics.monitoring;

import com.kanishk.hrm.analytics.config.AnalyticsJdbcClient;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Lightweight, PII-free query execution monitor for the analytics engine.
 * Logs slow analytics executions above threshold and exposes aggregate operational metrics
 * strictly to administrators.
 */
@Component
public class AnalyticsQueryMonitor {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsQueryMonitor.class);

    private final long slowThresholdMs;
    private final AnalyticsJdbcClient jdbcClient;
    private final AtomicLong totalRequests = new AtomicLong();
    private final AtomicLong slowQueries = new AtomicLong();
    private final AtomicLong failedRequests = new AtomicLong();
    private final AtomicLong cacheHits = new AtomicLong();
    private final AtomicLong totalDurationMs = new AtomicLong();
    private final AtomicLong maxDurationMs = new AtomicLong();

    public AnalyticsQueryMonitor(
            AnalyticsJdbcClient jdbcClient,
            @Value("${hrm.analytics.slow-query-threshold-ms:500}") long slowThresholdMs) {
        this.jdbcClient = jdbcClient;
        this.slowThresholdMs = Math.max(50L, slowThresholdMs);
    }

    public void recordSuccess(String metric, String scope, long elapsedMs, int recordCount, boolean cacheHit) {
        totalRequests.incrementAndGet();
        totalDurationMs.addAndGet(Math.max(0L, elapsedMs));
        maxDurationMs.accumulateAndGet(Math.max(0L, elapsedMs), Math::max);
        if (cacheHit) {
            cacheHits.incrementAndGet();
        }
        if (elapsedMs >= slowThresholdMs) {
            slowQueries.incrementAndGet();
            log.warn("Slow analytics execution detected: metric={} scope={} elapsedMs={} recordCount={}",
                    metric, scope, elapsedMs, recordCount);
        }
    }

    public void recordFailure(String metric, String errorCode, long elapsedMs) {
        totalRequests.incrementAndGet();
        failedRequests.incrementAndGet();
        totalDurationMs.addAndGet(Math.max(0L, elapsedMs));
        log.debug("Analytics request failed: metric={} errorCode={} elapsedMs={}", metric, errorCode, elapsedMs);
    }

    public Map<String, Object> snapshot() {
        long total = totalRequests.get();
        long avgMs = total == 0L ? 0L : totalDurationMs.get() / total;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalRequests", total);
        out.put("cacheHits", cacheHits.get());
        out.put("slowQueries", slowQueries.get());
        out.put("failedRequests", failedRequests.get());
        out.put("averageExecutionMs", avgMs);
        out.put("maxExecutionMs", maxDurationMs.get());
        out.put("slowThresholdMs", slowThresholdMs);
        out.put("queryTimeoutSeconds", jdbcClient.getQueryTimeoutSeconds());
        out.put("fetchSize", jdbcClient.getFetchSize());
        out.put("maxRows", jdbcClient.getMaxRows());
        return out;
    }
}
