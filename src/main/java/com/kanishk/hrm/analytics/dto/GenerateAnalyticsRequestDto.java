package com.kanishk.hrm.analytics.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public class GenerateAnalyticsRequestDto {
    private UUID employeeId;
    private List<UUID> employeeIds;
    private UUID departmentId;
    private String startDate;
    private String endDate;
    private String metric;
    private String chartType;
    private String groupBy;
    private String interval;
    private Map<String, String> filters;
    private Integer page;
    private Integer size;

    public UUID getEmployeeId() { return employeeId; }
    public void setEmployeeId(UUID employeeId) { this.employeeId = employeeId; }
    public List<UUID> getEmployeeIds() { return employeeIds; }
    public void setEmployeeIds(List<UUID> employeeIds) { this.employeeIds = employeeIds; }
    public UUID getDepartmentId() { return departmentId; }
    public void setDepartmentId(UUID departmentId) { this.departmentId = departmentId; }
    public String getStartDate() { return startDate; }
    public void setStartDate(String startDate) { this.startDate = startDate; }
    public String getEndDate() { return endDate; }
    public void setEndDate(String endDate) { this.endDate = endDate; }
    public String getMetric() { return metric; }
    public void setMetric(String metric) { this.metric = metric; }
    public String getChartType() { return chartType; }
    public void setChartType(String chartType) { this.chartType = chartType; }
    public String getGroupBy() { return groupBy; }
    public void setGroupBy(String groupBy) { this.groupBy = groupBy; }
    public String getInterval() { return interval; }
    public void setInterval(String interval) { this.interval = interval; }
    public Map<String, String> getFilters() { return filters; }
    public void setFilters(Map<String, String> filters) { this.filters = filters; }
    public Integer getPage() { return page; }
    public void setPage(Integer page) { this.page = page; }
    public Integer getSize() { return size; }
    public void setSize(Integer size) { this.size = size; }
}
