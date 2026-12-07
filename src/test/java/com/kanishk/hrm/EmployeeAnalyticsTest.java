package com.kanishk.hrm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:analytics;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.test",
        "hrm.clerk-secret-key="
})
@AutoConfigureMockMvc
class EmployeeAnalyticsTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;

    private static final String ISSUER = "https://clerk.test";
    private static final String KID = "analytics-rs256-key";

    private KeyPair rsaKeys;
    private String adminToken;
    private String hrToken;
    private String emp1Token;
    private String emp2Token;

    private UUID deptEng;
    private UUID deptHr;
    private UUID emp1Id;
    private UUID emp2Id;

    @BeforeEach
    void setup() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        rsaKeys = gen.generateKeyPair();
        jwtVerifier.registerKey(KID, rsaKeys.getPublic());

        // Clean operational tables for isolated deterministic test state
        db.update("delete from hr_payroll");
        db.update("delete from hr_session");
        db.update("delete from hr_sheet");
        db.update("delete from hr_leave");
        db.update("delete from hr_goal");
        db.update("delete from hr_enrollment");
        db.update("delete from hr_module");
        db.update("delete from hr_employee");
        db.update("delete from hr_user_role");
        db.update("delete from hr_user");
        db.update("delete from hr_department");

        UUID adminRole = roleId("ADMIN");
        UUID hrRole = roleId("HR");
        UUID empRole = roleId("EMPLOYEE");

        deptEng = UUID.randomUUID();
        deptHr = UUID.randomUUID();
        db.update("insert into hr_department (id, name) values (?, ?)", deptEng, "Engineering");
        db.update("insert into hr_department (id, name) values (?, ?)", deptHr, "Human Resources");

        UUID adminUser = createUser("admin@test.com", "user_admin_1", adminRole);
        UUID hrUser = createUser("hr@test.com", "user_hr_1", hrRole);
        UUID emp1User = createUser("emp1@test.com", "user_emp_1", empRole);
        UUID emp2User = createUser("emp2@test.com", "user_emp_2", empRole);

        createEmployee(adminUser, "ADM-01", "Admin One", deptHr, "ACTIVE", LocalDate.of(2025, 1, 10), "ONSITE");
        createEmployee(hrUser, "HR-01", "HR One", deptHr, "ACTIVE", LocalDate.of(2025, 2, 15), "ONSITE");
        emp1Id = createEmployee(emp1User, "EMP-01", "Alice Dev", deptEng, "ACTIVE", LocalDate.of(2026, 1, 5), "REMOTE");
        emp2Id = createEmployee(emp2User, "EMP-02", "Bob Empty", deptEng, "INACTIVE", LocalDate.of(2026, 2, 1), "ONSITE");

        // Seed real records for emp1 in 2026-03
        UUID sheetId = UUID.randomUUID();
        db.update("insert into hr_sheet (id, employee_id, start_period, end_period, total_regular_hours, overtime_hours, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                sheetId, emp1Id, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), 16.0, 2.5, "APPROVED");

        db.update("insert into hr_session (id, employee_id, timesheet_id, clock_in_at, clock_out_at, location, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, sheetId,
                OffsetDateTime.of(2026, 3, 10, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 10, 12, 0, 0, 0, ZoneOffset.UTC),
                "REMOTE", "CLOSED");

        db.update("insert into hr_session (id, employee_id, timesheet_id, clock_in_at, clock_out_at, location, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, sheetId,
                OffsetDateTime.of(2026, 3, 11, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 11, 14, 30, 0, 0, ZoneOffset.UTC),
                "REMOTE", "CLOSED");

        db.update("insert into hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, "Vacation", LocalDate.of(2026, 3, 16), LocalDate.of(2026, 3, 18),
                "Spring break", "APPROVED", OffsetDateTime.now());

        db.update("insert into hr_payroll (id, timesheet_id, employee_id, regular_hours, overtime_hours, regular_rate, overtime_rate, gross_pay, deductions, net_pay, currency, status)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), sheetId, emp1Id, 16.0, 2.5, 5000, 7500, 98750, 8750, 90000, "INR", "APPROVED");

        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, "Ship Analytics", "Build charts", "HIGH", 100, LocalDate.of(2026, 3, 25));

        adminToken = signJwt("user_admin_1", "admin@test.com");
        hrToken = signJwt("user_hr_1", "hr@test.com");
        emp1Token = signJwt("user_emp_1", "emp1@test.com");
        emp2Token = signJwt("user_emp_2", "emp2@test.com");
    }

    @Test
    void analyticsEndpointsReflectDatabaseRecordsAndDynamicMutations() throws Exception {
        // 1. Attendance bar chart for emp1 in March 2026 (2 sessions on Mar 10 & 11 => 2 days present)
        String body1 = mvc.perform(get("/api/analytics/employees/{id}/attendance", emp1Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .param("chartType", "bar")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode att = json.readTree(body1);
        assertTrue(att.get("success").asBoolean());
        assertEquals("bar", att.get("chartType").asText());
        assertEquals(2, att.get("datasets").get(0).get("data").get(0).asInt()); // Days Present
        assertEquals(3, att.get("datasets").get(2).get("data").get(0).asInt()); // Approved Leave (Mar 16-18)
        assertEquals("Supabase", att.get("metadata").get("source").asText());

        // Dynamic DB mutation check: insert a 3rd session on Mar 12 -> Days Present must immediately become 3
        db.update("insert into hr_session (id, employee_id, clock_in_at, clock_out_at, location, status)"
                + " values (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id,
                OffsetDateTime.of(2026, 3, 12, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 12, 10, 0, 0, 0, ZoneOffset.UTC),
                "ONSITE", "CLOSED");

        String bodyAfter = mvc.perform(get("/api/analytics/employees/{id}/attendance", emp1Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertEquals(3, json.readTree(bodyAfter).get("datasets").get(0).get("data").get(0).asInt());

        // 2. Working hours (8h + 10.5h + 6h = 24.5h) & Overtime (2.5h)
        JsonNode hours = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/working-hours", emp1Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + emp1Token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(24.5, hours.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);

        JsonNode ot = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/working-hours", emp1Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .param("metric", "overtime")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(2.5, ot.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);

        // 3. Payroll progression & breakdown (987.50 gross, 900.00 net)
        JsonNode pay = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/payroll", emp1Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + emp1Token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(987.5, pay.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertEquals(900.0, pay.get("datasets").get(1).get("data").get(0).asDouble(), 0.01);

        // 4. Leave utilization pie chart (Vacation = 3 days)
        JsonNode leaves = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/leaves", emp1Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + emp1Token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("pie", leaves.get("chartType").asText());
        assertEquals("Vacation", leaves.get("labels").get(0).asText());
        assertEquals(3, leaves.get("datasets").get(0).get("data").get(0).asInt());

        // 5. Performance / Goal completion (1 completed goal)
        JsonNode perf = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/performance", emp1Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + emp1Token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(1, perf.get("datasets").get(0).get("data").get(0).asInt());
        assertFalse(perf.get("metadata").get("schemaNote").asText().isBlank());

        // 6. Overview, Compare, Department, Organization, and POST /generate
        mvc.perform(get("/api/analytics/employees/{id}/overview", emp1Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.charts.monthlyAttendance.success").value(true))
                .andExpect(jsonPath("$.charts.salaryBreakdown.chartType").value("doughnut"));

        mvc.perform(get("/api/analytics/employees/compare")
                        .param("employeeIds", emp1Id.toString(), emp2Id.toString())
                        .param("metric", "working_hours")
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasets[0].data[0]").value(24.5))
                .andExpect(jsonPath("$.datasets[0].data[1]").value(0.0));

        mvc.perform(get("/api/analytics/departments/{id}", deptEng)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.departmentName").value("Engineering"));

        mvc.perform(get("/api/analytics/organization/overview")
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.charts.departmentDistribution.success").value(true))
                .andExpect(jsonPath("$.charts.departmentPayrollExpenditure.success").value(true));

        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + adminToken)
                        .content(json.writeValueAsString(Map.of(
                                "metric", "department_payroll_expenditure",
                                "startDate", "2026-01-01",
                                "endDate", "2026-03-31",
                                "chartType", "bar"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.chartType").value("bar"));
    }

    @Test
    void enforcesRbacMissingDataAndValidationGuardrails() throws Exception {
        // Unauthenticated -> 401
        mvc.perform(get("/api/analytics/employees/{id}/attendance", emp1Id))
                .andExpect(status().isUnauthorized());

        // Employee accessing another employee's ID -> 403 (ID manipulation blocked)
        mvc.perform(get("/api/analytics/employees/{id}/payroll", emp1Id)
                        .header("Authorization", "Bearer " + emp2Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN_EMPLOYEE_ANALYTICS"));

        // Employee accessing compare / department / org -> 403
        mvc.perform(get("/api/analytics/employees/compare")
                        .param("employeeIds", emp1Id.toString())
                        .header("Authorization", "Bearer " + emp1Token))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/analytics/departments/{id}", deptEng)
                        .header("Authorization", "Bearer " + emp1Token))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/analytics/organization/overview")
                        .header("Authorization", "Bearer " + emp1Token))
                .andExpect(status().isForbidden());

        // Missing-data handling: emp2 has zero sessions/leaves/payroll/goals -> clean 200 with 0 values
        mvc.perform(get("/api/analytics/employees/{id}/overview", emp2Id)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + emp2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.charts.workingHours.datasets[0].data[0]").value(0.0));

        // Invalid date range (end < start) -> 400
        mvc.perform(get("/api/analytics/employees/{id}/attendance", emp1Id)
                        .param("startDate", "2026-05-01")
                        .param("endDate", "2026-03-01")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_DATE_RANGE"));
    }

    private UUID roleId(String name) {
        var existing = db.query("select id from hr_role where name=?", (rs, i) -> rs.getObject(1, UUID.class), name);
        if (!existing.isEmpty()) return existing.get(0);
        UUID id = UUID.randomUUID();
        db.update("insert into hr_role (id, name) values (?, ?)", id, name);
        return id;
    }

    private UUID createUser(String email, String clerkId, UUID roleId) {
        UUID id = UUID.randomUUID();
        db.update("insert into hr_user (id, email, password_hash, status, clerk_user_id, display_name) values (?, ?, 'CLERK_MANAGED', 'ACTIVE', ?, ?)",
                id, email, clerkId, email);
        db.update("insert into hr_user_role (user_id, role_id) values (?, ?)", id, roleId);
        return id;
    }

    private UUID createEmployee(UUID userId, String code, String name, UUID deptId, String status, LocalDate hireDate, String loc) {
        UUID id = UUID.randomUUID();
        db.update("insert into hr_employee (id, user_id, employee_code, full_name, department_id, employment_status, hire_date, position, location)"
                + " values (?, ?, ?, ?, ?, ?, ?, 'Engineer', ?)",
                id, userId, code, name, deptId, status, hireDate, loc);
        return id;
    }

    private String signJwt(String sub, String email) throws Exception {
        String header = Base64.getUrlEncoder().withoutPadding().encodeToString(
                json.writeValueAsBytes(Map.of("alg", "RS256", "typ", "JWT", "kid", KID)));
        long now = Instant.now().getEpochSecond();
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                json.writeValueAsBytes(Map.of("sub", sub, "email", email, "iss", ISSUER, "iat", now, "exp", now + 3600)));
        String input = header + "." + payload;
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(rsaKeys.getPrivate());
        sig.update(input.getBytes(StandardCharsets.US_ASCII));
        String encodedSig = Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
        return input + "." + encodedSig;
    }
}
