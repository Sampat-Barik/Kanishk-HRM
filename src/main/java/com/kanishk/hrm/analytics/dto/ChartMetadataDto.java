package com.kanishk.hrm.analytics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.kanishk.hrm.analytics.model.DataAvailability;
import java.util.Map;

public class ChartMetadataDto {
    private final String startDate;
    private final String endDate;
    private final String groupBy;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String interval;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String unit;
    private final String generatedAt;
    private final String source;
    private final long executionTimeMs;
    private final int recordCount;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final DataAvailability dataAvailability;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final Boolean schemaSupported;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final Boolean hasRecords;
    private final String currency;
    private final String schemaNote;
    private final Map<String, Object> extra;

    public ChartMetadataDto(
            String startDate,
            String endDate,
            String groupBy,
            String generatedAt,
            String source,
            long executionTimeMs,
            int recordCount,
            String currency,
            String schemaNote,
            Map<String, Object> extra) {
        this(startDate, endDate, groupBy, null, null, generatedAt, source, executionTimeMs,
                recordCount, null, null, null, currency, schemaNote, extra);
    }

    public ChartMetadataDto(
            String startDate,
            String endDate,
            String groupBy,
            String interval,
            String unit,
            String generatedAt,
            String source,
            long executionTimeMs,
            int recordCount,
            String currency,
            String schemaNote,
            Map<String, Object> extra) {
        this(startDate, endDate, groupBy, interval, unit, generatedAt, source, executionTimeMs,
                recordCount, null, null, null, currency, schemaNote, extra);
    }

    public ChartMetadataDto(
            String startDate,
            String endDate,
            String groupBy,
            String interval,
            String unit,
            String generatedAt,
            String source,
            long executionTimeMs,
            int recordCount,
            DataAvailability dataAvailability,
            Boolean schemaSupported,
            Boolean hasRecords,
            String currency,
            String schemaNote,
            Map<String, Object> extra) {
        this.startDate = startDate;
        this.endDate = endDate;
        this.groupBy = groupBy;
        this.interval = interval;
        this.unit = unit;
        this.generatedAt = generatedAt;
        this.source = source;
        this.executionTimeMs = executionTimeMs;
        this.recordCount = recordCount;
        this.dataAvailability = dataAvailability;
        this.schemaSupported = schemaSupported;
        this.hasRecords = hasRecords;
        this.currency = currency;
        this.schemaNote = schemaNote;
        this.extra = extra;
    }

    public String getStartDate() { return startDate; }
    public String getEndDate() { return endDate; }
    public String getGroupBy() { return groupBy; }
    public String getInterval() { return interval; }
    public String getUnit() { return unit; }
    public String getGeneratedAt() { return generatedAt; }
    public String getSource() { return source; }
    public long getExecutionTimeMs() { return executionTimeMs; }
    public int getRecordCount() { return recordCount; }
    public DataAvailability getDataAvailability() { return dataAvailability; }
    public Boolean getSchemaSupported() { return schemaSupported; }
    public Boolean getHasRecords() { return hasRecords; }
    public String getCurrency() { return currency; }
    public String getSchemaNote() { return schemaNote; }
    public Map<String, Object> getExtra() { return extra; }
}
