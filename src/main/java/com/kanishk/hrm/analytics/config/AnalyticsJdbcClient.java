package com.kanishk.hrm.analytics.config;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Provides a dedicated, bounded JdbcTemplate for analytics queries without interfering
 * with Spring Boot's default JdbcTemplate bean used by core HRM modules.
 * Enforces statement query timeout, JDBC fetch size, and maximum row cap to protect
 * Supabase PostgreSQL and JVM heap memory.
 */
@Component
public class AnalyticsJdbcClient {

    private final JdbcTemplate jdbcTemplate;
    private final int queryTimeoutSeconds;
    private final int fetchSize;
    private final int maxRows;

    public AnalyticsJdbcClient(
            DataSource dataSource,
            @Value("${hrm.analytics.query-timeout-seconds:10}") int queryTimeoutSeconds,
            @Value("${hrm.analytics.fetch-size:500}") int fetchSize,
            @Value("${hrm.analytics.max-rows:50000}") int maxRows) {
        this.queryTimeoutSeconds = Math.max(1, queryTimeoutSeconds);
        this.fetchSize = Math.max(50, fetchSize);
        this.maxRows = Math.max(1000, maxRows);

        JdbcTemplate tpl = new JdbcTemplate(dataSource);
        tpl.setQueryTimeout(this.queryTimeoutSeconds);
        tpl.setFetchSize(this.fetchSize);
        tpl.setMaxRows(this.maxRows);
        this.jdbcTemplate = tpl;
    }

    public JdbcTemplate jdbc() {
        return jdbcTemplate;
    }

    public int getQueryTimeoutSeconds() { return queryTimeoutSeconds; }
    public int getFetchSize() { return fetchSize; }
    public int getMaxRows() { return maxRows; }
}
