package com.kanishk.hrm.analytics.security;

import com.kanishk.hrm.analytics.exception.AnalyticsException;
import com.kanishk.hrm.analytics.repository.AnalyticsRepository;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class AnalyticsAccessGuard {

    private final AnalyticsRepository repository;

    public AnalyticsAccessGuard(AnalyticsRepository repository) {
        this.repository = repository;
    }

    public boolean isAdmin() {
        return hasAuthority("ROLE_ADMIN");
    }

    public boolean isHr() {
        return hasAuthority("ROLE_HR");
    }

    public boolean isHrOrAdmin() {
        return isAdmin() || isHr();
    }

    public UUID currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getName() == null) {
            throw new AnalyticsException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED",
                    "Valid Clerk authentication is required.");
        }
        try {
            return UUID.fromString(auth.getName());
        } catch (IllegalArgumentException ex) {
            throw new AnalyticsException(HttpStatus.UNAUTHORIZED, "INVALID_PRINCIPAL",
                    "Authenticated principal is not a valid user UUID.");
        }
    }

    public UUID currentEmployeeId() {
        UUID userId = currentUserId();
        return repository.findEmployeeIdByUserId(userId)
                .orElseThrow(() -> new AnalyticsException(HttpStatus.FORBIDDEN, "EMPLOYEE_PROFILE_MISSING",
                        "No active employee profile is linked to this authenticated user."));
    }

    /**
     * Enforces resource-level authorization for individual employee analytics.
     * - ADMIN & HR: authorized for any existing employee.
     * - EMPLOYEE: authorized ONLY for their own employeeId (blocks ID manipulation).
     */
    public void authorizeEmployeeAccess(UUID targetEmployeeId) {
        if (targetEmployeeId == null) {
            throw new AnalyticsException(HttpStatus.BAD_REQUEST, "MISSING_EMPLOYEE_ID", "employeeId is required.");
        }
        if (!isHrOrAdmin()) {
            UUID selfId = currentEmployeeId();
            if (!selfId.equals(targetEmployeeId)) {
                throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_EMPLOYEE_ANALYTICS",
                        "Employees are only authorized to view their own analytics.");
            }
        }
        if (!repository.employeeExists(targetEmployeeId)) {
            throw new AnalyticsException(HttpStatus.NOT_FOUND, "EMPLOYEE_NOT_FOUND",
                    "Employee not found: " + targetEmployeeId);
        }
    }

    /**
     * Additional permission check for sensitive payroll & performance analytics.
     * - ADMIN: full access.
     * - HR: authorized for employee payroll & performance views.
     * - EMPLOYEE: strictly own records only.
     */
    public void authorizeSensitiveEmployeeAccess(UUID targetEmployeeId, String domain) {
        authorizeEmployeeAccess(targetEmployeeId);
        if (!isHrOrAdmin() && !currentEmployeeId().equals(targetEmployeeId)) {
            throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_" + domain.toUpperCase(),
                    "Insufficient permissions to access " + domain + " analytics for another employee.");
        }
    }

    public void authorizeMultiEmployeeComparison(List<UUID> employeeIds) {
        if (!isHrOrAdmin()) {
            throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_COMPARISON",
                    "Multi-employee comparison analytics require HR or Admin role.");
        }
        Set<UUID> existing = repository.findExistingEmployeeIds(employeeIds);
        for (UUID id : employeeIds) {
            if (!existing.contains(id)) {
                throw new AnalyticsException(HttpStatus.NOT_FOUND, "EMPLOYEE_NOT_FOUND",
                        "Employee not found: " + id);
            }
        }
    }

    public void authorizeDepartmentAccess(UUID departmentId) {
        if (!isHrOrAdmin()) {
            throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_DEPARTMENT_ANALYTICS",
                    "Department analytics require HR or Admin role.");
        }
        if (departmentId == null || !repository.departmentExists(departmentId)) {
            throw new AnalyticsException(HttpStatus.NOT_FOUND, "DEPARTMENT_NOT_FOUND",
                    "Department not found: " + departmentId);
        }
    }

    public void authorizeOrganizationAccess() {
        if (!isHrOrAdmin()) {
            throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_ORGANIZATION_ANALYTICS",
                    "Organization-level analytics require HR or Admin role.");
        }
    }

    public void authorizeOrganizationPayrollAccess() {
        if (!isAdmin() && !isHr()) {
            throw new AnalyticsException(HttpStatus.FORBIDDEN, "FORBIDDEN_PAYROLL_ANALYTICS",
                    "Payroll expenditure analytics require HR or Admin role.");
        }
    }

    private boolean hasAuthority(String role) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities() == null) return false;
        return auth.getAuthorities().stream().anyMatch(a -> role.equals(a.getAuthority()));
    }
}
