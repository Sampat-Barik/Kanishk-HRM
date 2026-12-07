package com.kanishk.hrm.analytics.cache;

import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Permission-scoped, memory-bounded (LRU), TTL-expiring analytics response cache.
 *
 * Security invariants:
 * - Cache keys ALWAYS include caller role and (for non-admin/non-HR principals) caller userId,
 *   making cross-user and privilege-escalation cache poisoning impossible.
 * - Disabled by default (ttlSeconds = 0) so every Supabase update is immediately reflected;
 *   can be opted in via hrm.analytics.cache.ttl-seconds for read-heavy deployments with
 *   explicit invalidation support.
 */
@Component
public class AnalyticsResponseCache {

    private final long ttlMillis;
    private final int maxEntries;
    private final Map<String, CacheEntry> entries;
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong invalidations = new AtomicLong();

    public AnalyticsResponseCache(
            @Value("${hrm.analytics.cache.ttl-seconds:0}") long ttlSeconds,
            @Value("${hrm.analytics.cache.max-entries:500}") int maxEntries) {
        this.ttlMillis = Math.max(0L, ttlSeconds) * 1000L;
        this.maxEntries = Math.max(10, maxEntries);
        this.entries = new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > AnalyticsResponseCache.this.maxEntries;
            }
        };
    }

    public boolean isEnabled() {
        return ttlMillis > 0L;
    }

    public static String buildKey(
            String role,
            UUID principalUserId,
            AnalyticsScope scope,
            String metricCode,
            UUID targetEmployeeId,
            UUID targetDepartmentId,
            List<UUID> employeeIds,
            String startDate,
            String endDate,
            String interval,
            String chartType,
            Map<String, String> filters,
            int page,
            int size) {
        // Always include principal identity for EMPLOYEE scope/role so cross-employee cache hits are impossible
        String authPartition = ("ADMIN".equals(role) || "HR".equals(role))
                ? role
                : role + ":" + (principalUserId != null ? principalUserId : "anon");
        String sortedFilters = (filters == null || filters.isEmpty())
                ? ""
                : new TreeMap<>(filters).toString();
        String empList = (employeeIds == null || employeeIds.isEmpty()) ? "" : employeeIds.toString();
        return String.join("|",
                authPartition,
                scope != null ? scope.getWireValue() : "",
                metricCode != null ? metricCode : "",
                targetEmployeeId != null ? targetEmployeeId.toString() : "",
                targetDepartmentId != null ? targetDepartmentId.toString() : "",
                empList,
                startDate != null ? startDate : "",
                endDate != null ? endDate : "",
                interval != null ? interval : "",
                chartType != null ? chartType : "",
                sortedFilters,
                String.valueOf(page),
                String.valueOf(size));
    }

    public Optional<ChartResponseDto> get(String key) {
        if (!isEnabled() || key == null) {
            return Optional.empty();
        }
        long now = Instant.now().toEpochMilli();
        synchronized (entries) {
            CacheEntry entry = entries.get(key);
            if (entry == null) {
                misses.incrementAndGet();
                return Optional.empty();
            }
            if (now >= entry.expiresAtMillis) {
                entries.remove(key);
                misses.incrementAndGet();
                return Optional.empty();
            }
            hits.incrementAndGet();
            return Optional.of(entry.value);
        }
    }

    public void put(String key, AnalyticsScope scope, UUID principalUserId, ChartResponseDto value) {
        if (!isEnabled() || key == null || value == null) {
            return;
        }
        long expiresAt = Instant.now().toEpochMilli() + ttlMillis;
        synchronized (entries) {
            entries.put(key, new CacheEntry(value, scope, principalUserId, expiresAt));
        }
    }

    public int invalidateAll() {
        synchronized (entries) {
            int removed = entries.size();
            entries.clear();
            invalidations.incrementAndGet();
            return removed;
        }
    }

    public int invalidateScope(AnalyticsScope scope) {
        if (scope == null) return 0;
        synchronized (entries) {
            int removed = 0;
            Iterator<Map.Entry<String, CacheEntry>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                if (it.next().getValue().scope == scope) {
                    it.remove();
                    removed++;
                }
            }
            invalidations.incrementAndGet();
            return removed;
        }
    }

    public int invalidatePrincipal(UUID principalUserId) {
        if (principalUserId == null) return 0;
        synchronized (entries) {
            int removed = 0;
            Iterator<Map.Entry<String, CacheEntry>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                if (principalUserId.equals(it.next().getValue().principalUserId)) {
                    it.remove();
                    removed++;
                }
            }
            invalidations.incrementAndGet();
            return removed;
        }
    }

    public Map<String, Object> stats() {
        int currentSize;
        synchronized (entries) {
            currentSize = entries.size();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", isEnabled());
        out.put("ttlSeconds", ttlMillis / 1000L);
        out.put("maxEntries", maxEntries);
        out.put("currentEntries", currentSize);
        out.put("hits", hits.get());
        out.put("misses", misses.get());
        out.put("invalidations", invalidations.get());
        return out;
    }

    private static final class CacheEntry {
        final ChartResponseDto value;
        final AnalyticsScope scope;
        final UUID principalUserId;
        final long expiresAtMillis;

        CacheEntry(ChartResponseDto value, AnalyticsScope scope, UUID principalUserId, long expiresAtMillis) {
            this.value = value;
            this.scope = scope;
            this.principalUserId = principalUserId;
            this.expiresAtMillis = expiresAtMillis;
        }
    }
}
