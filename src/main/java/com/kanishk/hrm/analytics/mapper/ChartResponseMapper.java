package com.kanishk.hrm.analytics.mapper;

import com.kanishk.hrm.analytics.dto.ChartDatasetDto;
import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator.DateRange;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ChartResponseMapper {

    public static final String DATA_SOURCE = "Supabase";

    public ChartResponseDto buildChart(
            UUID employeeId,
            UUID departmentId,
            String scope,
            String metric,
            String chartType,
            String title,
            List<String> labels,
            List<ChartDatasetDto> datasets,
            DateRange range,
            String groupBy,
            long startedNanos,
            int recordCount,
            String currency,
            String schemaNote,
            Map<String, Object> extra) {
        return ChartResponseBuilder.of(ChartType.fromWireValue(chartType))
                .employeeId(employeeId)
                .departmentId(departmentId)
                .scope(scope)
                .metric(metric)
                .title(title)
                .labels(labels)
                .datasets(datasets)
                .dateRange(range)
                .groupBy(groupBy)
                .startedNanos(startedNanos)
                .recordCount(recordCount)
                .currency(currency)
                .source(DATA_SOURCE)
                .schemaNote(schemaNote)
                .extra(extra)
                .build();
    }
}
