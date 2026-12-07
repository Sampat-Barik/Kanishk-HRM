package com.kanishk.hrm.analytics.registry;

import com.kanishk.hrm.analytics.exception.AnalyticsException;
import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Strict allow-listed registry of supported HRM analytics metrics.
 * Prevents arbitrary or unvalidated database queries from being requested by clients.
 */
@Component
public class MetricRegistry {

    private static final Set<AggregationInterval> STANDARD_PERIODS = Set.of(
            AggregationInterval.MONTH, AggregationInterval.QUARTER, AggregationInterval.YEAR);
    private static final Set<AggregationInterval> ALL_PERIODS = Set.of(
            AggregationInterval.DAY, AggregationInterval.WEEK,
            AggregationInterval.MONTH, AggregationInterval.QUARTER, AggregationInterval.YEAR);

    private final Map<String, MetricDefinition> definitions;

    public MetricRegistry() {
        Map<String, MetricDefinition> map = new LinkedHashMap<>();

        register(map, new MetricDefinition(
                "monthly_attendance", "Monthly Attendance", "days", AnalyticsScope.EMPLOYEE,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.LINE),
                ALL_PERIODS, false,
                List.of("hr_session", "hr_leave", "hr_office_hours", "hr_calendar"), null));

        register(map, new MetricDefinition(
                "attendance_history", "Attendance History", "days", AnalyticsScope.EMPLOYEE,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.LINE),
                ALL_PERIODS, false,
                List.of("hr_session", "hr_leave", "hr_office_hours", "hr_calendar"), null));

        register(map, new MetricDefinition(
                "attendance_trends", "Attendance Trends", "percent", AnalyticsScope.EMPLOYEE,
                ChartType.LINE, Set.of(ChartType.LINE, ChartType.BAR, ChartType.SCATTER),
                ALL_PERIODS, false,
                List.of("hr_session", "hr_leave", "hr_office_hours", "hr_calendar"), null));

        register(map, new MetricDefinition(
                "present_vs_absent", "Present vs Absent Distribution", "days", AnalyticsScope.EMPLOYEE,
                ChartType.DOUGHNUT, Set.of(ChartType.DOUGHNUT, ChartType.PIE, ChartType.BAR),
                STANDARD_PERIODS, false,
                List.of("hr_session", "hr_leave", "hr_office_hours", "hr_calendar"), null));

        register(map, new MetricDefinition(
                "leave_utilization", "Leave Utilization", "days", AnalyticsScope.EMPLOYEE,
                ChartType.PIE, Set.of(ChartType.PIE, ChartType.DOUGHNUT, ChartType.BAR, ChartType.STACKED_BAR),
                ALL_PERIODS, false,
                List.of("hr_leave"), "Derived from submitted/approved leave requests in hr_leave; no leave-quota balance table exists."));

        register(map, new MetricDefinition(
                "leave_balance", "Leave Balance", "days", AnalyticsScope.EMPLOYEE,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.DOUGHNUT),
                STANDARD_PERIODS, false, false,
                List.of(),
                "Unavailable in the current database schema: no leave entitlement, accrual, or quota table exists in schema.sql. Use leave_utilization for actual leave days recorded in hr_leave."));

        register(map, new MetricDefinition(
                "monthly_working_hours", "Monthly Working Hours", "hours", AnalyticsScope.EMPLOYEE,
                ChartType.LINE, Set.of(ChartType.LINE, ChartType.BAR, ChartType.SCATTER),
                ALL_PERIODS, false,
                List.of("hr_session"), null));

        register(map, new MetricDefinition(
                "overtime_history", "Overtime History", "hours", AnalyticsScope.EMPLOYEE,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.LINE),
                ALL_PERIODS, false,
                List.of("hr_sheet"), null));

        register(map, new MetricDefinition(
                "salary_progression", "Salary Progression", "currency", AnalyticsScope.EMPLOYEE,
                ChartType.LINE, Set.of(ChartType.LINE, ChartType.BAR),
                STANDARD_PERIODS, true,
                List.of("hr_payroll", "hr_sheet"), null));

        register(map, new MetricDefinition(
                "salary_component_breakdown", "Salary Component Breakdown", "currency", AnalyticsScope.EMPLOYEE,
                ChartType.DOUGHNUT, Set.of(ChartType.DOUGHNUT, ChartType.PIE, ChartType.STACKED_BAR, ChartType.BAR),
                STANDARD_PERIODS, true,
                List.of("hr_payroll", "hr_sheet"), null));

        register(map, new MetricDefinition(
                "performance_history", "Goal Progress History", "percent", AnalyticsScope.EMPLOYEE,
                ChartType.LINE, Set.of(ChartType.LINE, ChartType.BAR, ChartType.SCATTER),
                STANDARD_PERIODS, true,
                List.of("hr_goal", "hr_enrollment"),
                "Derived from hr_goal and hr_enrollment; no standalone performance_review table exists in schema.sql."));

        register(map, new MetricDefinition(
                "task_completion", "Goal & Task Completion Statistics", "count", AnalyticsScope.EMPLOYEE,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.DOUGHNUT, ChartType.PIE),
                STANDARD_PERIODS, true,
                List.of("hr_goal"),
                "Derived from hr_goal task/goal progress records (progress_percent, priority, due_date)."));

        register(map, new MetricDefinition(
                "training_completion", "Training Completion Progress", "percent", AnalyticsScope.EMPLOYEE,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.DOUGHNUT),
                STANDARD_PERIODS, false,
                List.of("hr_enrollment", "hr_module"), null));

        register(map, new MetricDefinition(
                "employee_comparison", "Employee Comparison", "varies", AnalyticsScope.COMPARISON,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.LINE, ChartType.SCATTER),
                STANDARD_PERIODS, true,
                List.of("hr_employee", "hr_session", "hr_sheet", "hr_leave", "hr_payroll", "hr_goal"),
                "Supports working_hours, attendance, overtime, leaves, payroll, and goals across up to 10 employees."));

        register(map, new MetricDefinition(
                "department_attendance", "Department-Wise Attendance", "days", AnalyticsScope.DEPARTMENT,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.LINE),
                ALL_PERIODS, false,
                List.of("hr_department", "hr_employee", "hr_session", "hr_leave", "hr_office_hours", "hr_calendar"), null));

        register(map, new MetricDefinition(
                "department_performance", "Departmental Performance Statistics", "percent", AnalyticsScope.DEPARTMENT,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.LINE),
                STANDARD_PERIODS, true,
                List.of("hr_department", "hr_employee", "hr_goal", "hr_enrollment"),
                "Aggregated from hr_goal and hr_enrollment per department; no standalone performance_review table exists in schema.sql."));

        register(map, new MetricDefinition(
                "department_payroll", "Department Payroll History", "currency", AnalyticsScope.DEPARTMENT,
                ChartType.LINE, Set.of(ChartType.LINE, ChartType.BAR, ChartType.STACKED_BAR),
                STANDARD_PERIODS, true,
                List.of("hr_department", "hr_employee", "hr_payroll", "hr_sheet"), null));

        register(map, new MetricDefinition(
                "department_employee_distribution", "Department Employee Distribution", "employees", AnalyticsScope.ORGANIZATION,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.PIE, ChartType.DOUGHNUT),
                STANDARD_PERIODS, false,
                List.of("hr_department", "hr_employee"), null));

        register(map, new MetricDefinition(
                "employee_joining_trends", "Employee Joining Trends", "employees", AnalyticsScope.ORGANIZATION,
                ChartType.LINE, Set.of(ChartType.LINE, ChartType.BAR),
                STANDARD_PERIODS, false,
                List.of("hr_employee"), null));

        register(map, new MetricDefinition(
                "workforce_growth", "Workforce Growth", "employees", AnalyticsScope.ORGANIZATION,
                ChartType.LINE, Set.of(ChartType.LINE, ChartType.BAR, ChartType.STACKED_BAR),
                STANDARD_PERIODS, false,
                List.of("hr_employee"),
                "Computed from cumulative hr_employee.hire_date counts and current employment_status; schema.sql has no terminated_at column."));

        register(map, new MetricDefinition(
                "employee_retention_attrition", "Employee Retention & Attrition", "employees", AnalyticsScope.ORGANIZATION,
                ChartType.LINE, Set.of(ChartType.LINE, ChartType.STACKED_BAR, ChartType.BAR),
                STANDARD_PERIODS, false,
                List.of("hr_employee"),
                "Computed from hr_employee.hire_date and employment_status; schema.sql has no terminated_at column."));

        register(map, new MetricDefinition(
                "department_payroll_expenditure", "Department-Wise Payroll Expenditure", "currency", AnalyticsScope.ORGANIZATION,
                ChartType.BAR, Set.of(ChartType.BAR, ChartType.STACKED_BAR, ChartType.DOUGHNUT, ChartType.PIE),
                STANDARD_PERIODS, true,
                List.of("hr_department", "hr_employee", "hr_payroll", "hr_sheet"), null));

        register(map, new MetricDefinition(
                "organization_hierarchy", "Organization & Department Hierarchy", "nodes", AnalyticsScope.ORGANIZATION,
                ChartType.HIERARCHY_TREE, Set.of(ChartType.HIERARCHY_TREE, ChartType.NODE_EDGE_GRAPH),
                STANDARD_PERIODS, false,
                List.of("hr_department", "hr_employee"),
                "Reflects verified Organization -> Department -> Employee structure from hr_department and hr_employee; no manager_id or parent_department_id column exists in schema.sql."));

        register(map, new MetricDefinition(
                "employee_relationship_graph", "Employee & Module Relationship Graph", "nodes", AnalyticsScope.ORGANIZATION,
                ChartType.NODE_EDGE_GRAPH, Set.of(ChartType.NODE_EDGE_GRAPH, ChartType.HIERARCHY_TREE),
                STANDARD_PERIODS, false,
                List.of("hr_department", "hr_employee", "hr_meeting", "hr_attendee", "hr_enrollment", "hr_module"),
                "Derived from verified foreign keys (department membership, meeting attendance, and training enrollments) with sensitive employee PII excluded."));

        register(map, new MetricDefinition(
                "manager_subordinate_relationships", "Manager-Subordinate Reporting Hierarchy", "nodes", AnalyticsScope.ORGANIZATION,
                ChartType.NODE_EDGE_GRAPH, Set.of(ChartType.NODE_EDGE_GRAPH, ChartType.HIERARCHY_TREE),
                STANDARD_PERIODS, false, false,
                List.of(),
                "Unavailable in the current database schema: hr_employee has no manager_id/reports_to column and hr_department has no head_employee_id/parent_department_id column."));

        this.definitions = Collections.unmodifiableMap(map);
    }

    private static void register(Map<String, MetricDefinition> map, MetricDefinition def) {
        map.put(def.getCode(), def);
    }

    public MetricDefinition requireMetric(String metricCode) {
        if (metricCode == null || metricCode.isBlank()) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_METRIC", "metric is required.");
        }
        String normalized = metricCode.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        MetricDefinition def = definitions.get(normalized);
        if (def == null) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "UNREGISTERED_METRIC",
                    "Metric '" + metricCode + "' is not in the validated analytics registry.");
        }
        return def;
    }

    public ChartType resolveAndValidateChartType(MetricDefinition metric, String requestedChartType) {
        if (requestedChartType == null || requestedChartType.isBlank()) {
            return metric.getDefaultChartType();
        }
        ChartType parsed = ChartType.fromWireValue(requestedChartType);
        if (!metric.getAllowedChartTypes().contains(parsed)) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "INCOMPATIBLE_CHART_TYPE",
                    "Chart type '" + parsed.getWireValue() + "' is not supported for metric '" + metric.getCode() + "'.");
        }
        return parsed;
    }

    public AggregationInterval resolveAndValidateInterval(MetricDefinition metric, String requestedInterval) {
        AggregationInterval interval = AggregationInterval.fromWireValue(requestedInterval, AggregationInterval.MONTH);
        if (!metric.getSupportedIntervals().contains(interval)) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_INTERVAL",
                    "Interval '" + interval.getWireValue() + "' is not supported for metric '" + metric.getCode() + "'.");
        }
        return interval;
    }

    public boolean isRegistered(String metricCode) {
        if (metricCode == null || metricCode.isBlank()) return false;
        return definitions.containsKey(metricCode.trim().toLowerCase(Locale.ROOT).replace('-', '_'));
    }

    public Collection<MetricDefinition> listAll() {
        return definitions.values();
    }
}
