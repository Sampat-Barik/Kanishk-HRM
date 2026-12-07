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
import java.util.List;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:org_analytics;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.org.test",
        "hrm.clerk-secret-key="
})
@AutoConfigureMockMvc
class OrganizationalAnalyticsTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;

    private static final String ISSUER = "https://clerk.org.test";
    private static final String KID = "org-rs256-key";

    private static final String SECRET_EMAIL = "alice.secret@test.com";
    private static final String SECRET_PHONE = "+91-99999-SECRET";
    private static final String SECRET_ADDRESS = "42 Confidential Plaza";
    private static final String SECRET_EMERGENCY = "Emergency-999-SECRET";

    private KeyPair rsaKeys;
    private String adminToken;
    private String hrToken;
    private String empToken;

    private UUID deptEng;
    private UUID deptFin;
    private UUID deptHr;
    private UUID empAlice;
    private UUID empBob;
    private UUID empCarol;

    @BeforeEach
    void setup() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        rsaKeys = gen.generateKeyPair();
        jwtVerifier.registerKey(KID, rsaKeys.getPublic());

        db.update("delete from hr_payroll");
        db.update("delete from hr_session");
        db.update("delete from hr_sheet");
        db.update("delete from hr_leave");
        db.update("delete from hr_goal");
        db.update("delete from hr_attendee");
        db.update("delete from hr_meeting");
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
        deptFin = UUID.randomUUID();
        deptHr = UUID.randomUUID();
        db.update("insert into hr_department (id, name) values (?, ?)", deptEng, "Engineering");
        db.update("insert into hr_department (id, name) values (?, ?)", deptFin, "Finance");
        db.update("insert into hr_department (id, name) values (?, ?)", deptHr, "Human Resources");

        UUID adminUser = createUser("admin.org@test.com", "clerk_org_admin", adminRole);
        UUID hrUser = createUser("hr.org@test.com", "clerk_org_hr", hrRole);
        UUID aliceUser = createUser(SECRET_EMAIL, "clerk_org_alice", empRole);
        UUID bobUser = createUser("bob.org@test.com", "clerk_org_bob", empRole);
        UUID carolUser = createUser("carol.org@test.com", "clerk_org_carol", empRole);

        // Baseline hires before 2026-01-01 (2 active in 2025)
        createEmployee(adminUser, "ADM-01", "Admin Lead", deptHr, "ACTIVE", LocalDate.of(2025, 1, 10), "ONSITE", "Director", null, null, null);
        createEmployee(hrUser, "HR-01", "HR Partner", deptHr, "ACTIVE", LocalDate.of(2025, 6, 15), "ONSITE", "HR Manager", null, null, null);

        // Hires in 2026 (Alice ACTIVE in Jan, Bob TERMINATED in Feb, Carol ACTIVE in Mar)
        empAlice = createEmployee(aliceUser, "ENG-01", "Alice Dev", deptEng, "ACTIVE", LocalDate.of(2026, 1, 10), "REMOTE", "Senior Engineer",
                SECRET_PHONE, SECRET_ADDRESS, SECRET_EMERGENCY);
        empBob = createEmployee(bobUser, "ENG-02", "Bob Former", deptEng, "TERMINATED", LocalDate.of(2026, 2, 5), "ONSITE", "Engineer",
                null, null, null);
        empCarol = createEmployee(carolUser, "FIN-01", "Carol Analyst", deptFin, "ACTIVE", LocalDate.of(2026, 3, 1), "ONSITE", "Analyst",
                null, null, null);

        // Attendance sessions in March 2026
        UUID aliceSheet = UUID.randomUUID();
        db.update("insert into hr_sheet (id, employee_id, start_period, end_period, total_regular_hours, overtime_hours, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                aliceSheet, empAlice, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), 16.0, 4.0, "APPROVED");
        db.update("insert into hr_session (id, employee_id, timesheet_id, clock_in_at, clock_out_at, location, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empAlice, aliceSheet,
                OffsetDateTime.of(2026, 3, 10, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 10, 12, 0, 0, 0, ZoneOffset.UTC), "REMOTE", "CLOSED");
        db.update("insert into hr_session (id, employee_id, timesheet_id, clock_in_at, clock_out_at, location, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empAlice, aliceSheet,
                OffsetDateTime.of(2026, 3, 11, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 11, 12, 0, 0, 0, ZoneOffset.UTC), "REMOTE", "CLOSED");

        // Approved leave for Alice (2 days)
        db.update("insert into hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empAlice, "Vacation", LocalDate.of(2026, 3, 18), LocalDate.of(2026, 3, 19),
                "Break", "APPROVED", OffsetDateTime.now());

        // Payroll for Alice (Engineering): Gross 1200.00, Deductions 100.00, Net 1100.00 INR
        db.update("insert into hr_payroll (id, timesheet_id, employee_id, regular_hours, overtime_hours, regular_rate, overtime_rate, gross_pay, deductions, net_pay, currency, status)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), aliceSheet, empAlice, 16.0, 4.0, 5000, 10000, 120000, 10000, 110000, "INR", "APPROVED");

        // Goals: 2 in Engineering (100% and 50% -> avg 75%, completion 50%), 0 in Finance (null!), 1 in HR (100%)
        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empAlice, "API Architecture", "Design", "HIGH", 100, LocalDate.of(2026, 3, 20));
        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empBob, "Legacy Migration", "Migrate", "MEDIUM", 50, LocalDate.of(2026, 3, 25));

        // Verified meeting & training relationships
        UUID meetingId = UUID.randomUUID();
        db.update("insert into hr_meeting (id, title, starts_at, duration_minutes, join_url) values (?, ?, ?, ?, ?)",
                meetingId, "Architecture Sync", OffsetDateTime.of(2026, 3, 12, 10, 0, 0, 0, ZoneOffset.UTC), 45, "https://meet.test/arch");
        db.update("insert into hr_attendee (meeting_id, employee_id) values (?, ?)", meetingId, empAlice);
        db.update("insert into hr_attendee (meeting_id, employee_id) values (?, ?)", meetingId, empCarol);

        UUID modId = UUID.randomUUID();
        db.update("insert into hr_module (id, title, description, duration_minutes, mandatory) values (?, ?, ?, ?, ?)",
                modId, "Security Fundamentals", "Sec", 30, true);
        db.update("insert into hr_enrollment (id, employee_id, module_id, status, completion_percent, completed_at)"
                + " values (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empAlice, modId, "COMPLETED", 100, OffsetDateTime.now());

        adminToken = signJwt("clerk_org_admin", "admin.org@test.com");
        hrToken = signJwt("clerk_org_hr", "hr.org@test.com");
        empToken = signJwt("clerk_org_alice", SECRET_EMAIL);
    }

    @Test
    void supportsComparativeDepartmentalAndWorkforceAnalyticsWithConsistentUnits() throws Exception {
        // 1. Employee-to-employee comparisons (overtime, payroll, goals)
        JsonNode cmpOt = json.readTree(mvc.perform(get("/api/analytics/employees/compare")
                        .param("employeeIds", empAlice.toString(), empCarol.toString())
                        .param("metric", "overtime")
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("hours", cmpOt.get("unit").asText());
        assertEquals(4.0, cmpOt.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertEquals(0.0, cmpOt.get("datasets").get(0).get("data").get(1).asDouble(), 0.01);

        JsonNode cmpPay = json.readTree(mvc.perform(get("/api/analytics/employees/compare")
                        .param("employeeIds", empAlice.toString(), empCarol.toString())
                        .param("metric", "payroll")
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("INR", cmpPay.get("unit").asText());
        assertEquals(1100.0, cmpPay.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertTrue(cmpPay.get("datasets").get(0).get("data").get(1).isNull()); // Carol has no payroll -> null

        // 2. Department-wise attendance (all & single department)
        JsonNode allDeptAtt = json.readTree(mvc.perform(get("/api/analytics/departments/attendance")
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("days", allDeptAtt.get("unit").asText());
        assertEquals("AVAILABLE", allDeptAtt.get("metadata").get("dataAvailability").asText());

        JsonNode engAtt = json.readTree(mvc.perform(get("/api/analytics/departments/{id}/attendance", deptEng)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .param("interval", "month")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(2, engAtt.get("datasets").get(0).get("data").get(0).asInt()); // 2 present employee-days
        assertEquals(2, engAtt.get("datasets").get(1).get("data").get(0).asInt()); // 2 approved leave days

        // 3. Department-wise payroll expenditure & single-department payroll time-series
        JsonNode deptPayAll = json.readTree(mvc.perform(get("/api/analytics/departments/payroll")
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("Engineering", deptPayAll.get("labels").get(0).asText());
        assertEquals(1200.0, deptPayAll.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertEquals(1100.0, deptPayAll.get("datasets").get(1).get("data").get(0).asDouble(), 0.01);

        JsonNode engPay = json.readTree(mvc.perform(get("/api/analytics/departments/{id}/payroll", deptEng)
                        .param("startDate", "2026-02-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertTrue(engPay.get("datasets").get(0).get("data").get(0).isNull()); // Feb: no payroll
        assertEquals(1200.0, engPay.get("datasets").get(0).get("data").get(1).asDouble(), 0.01);

        // 4. Departmental performance statistics (Engineering avg 75%, Finance null)
        JsonNode deptPerf = json.readTree(mvc.perform(get("/api/analytics/departments/performance")
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("PARTIAL", deptPerf.get("metadata").get("dataAvailability").asText());
        assertEquals("Engineering", deptPerf.get("labels").get(0).asText());
        assertEquals(75.0, deptPerf.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertEquals(50.0, deptPerf.get("datasets").get(1).get("data").get(0).asDouble(), 0.01);
        assertEquals(100.0, deptPerf.get("datasets").get(2).get("data").get(0).asDouble(), 0.01);
        assertEquals("Finance", deptPerf.get("labels").get(1).asText());
        assertTrue(deptPerf.get("datasets").get(0).get("data").get(1).isNull()); // Finance has 0 goals -> null

        // 5. Joining trends, Workforce growth (baseline 2 -> Jan 3 -> Feb 4 -> Mar 5) & Retention/Attrition (4 active / 1 terminated = 80%)
        JsonNode growth = json.readTree(mvc.perform(get("/api/analytics/organization/workforce-growth")
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-03-31")
                        .param("interval", "month")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(2, growth.get("metadata").get("extra").get("startingHeadcount").asInt());
        assertEquals(5, growth.get("metadata").get("extra").get("endingHeadcount").asInt());
        assertEquals(3, growth.get("datasets").get(0).get("data").get(0).asInt()); // Jan cum
        assertEquals(4, growth.get("datasets").get(0).get("data").get(1).asInt()); // Feb cum
        assertEquals(5, growth.get("datasets").get(0).get("data").get(2).asInt()); // Mar cum

        JsonNode retention = json.readTree(mvc.perform(get("/api/analytics/organization/retention-attrition")
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(4, retention.get("datasets").get(0).get("data").get(2).asInt()); // Active
        assertEquals(1, retention.get("datasets").get(1).get("data").get(2).asInt()); // Terminated
        assertEquals(80.0, retention.get("metadata").get("extra").get("retentionRatePercent").asDouble(), 0.01);
        assertEquals(20.0, retention.get("metadata").get("extra").get("attritionRatePercent").asDouble(), 0.01);
    }

    @Test
    void buildsVerifiedHierarchyTreeRelationshipGraphHonestReportingAndLeaksZeroPii() throws Exception {
        // 1. Organization Hierarchy Tree
        String hierarchyBody = mvc.perform(get("/api/analytics/organization/hierarchy")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertNoSensitivePii(hierarchyBody);
        JsonNode tree = json.readTree(hierarchyBody);
        assertEquals("hierarchy_tree", tree.get("chartType").asText());
        assertEquals("PARTIAL", tree.get("metadata").get("dataAvailability").asText());
        assertEquals("org:kanishk-services", tree.get("hierarchy").get("id").asText());
        assertEquals(3, tree.get("hierarchy").get("children").size());
        assertFalse(tree.get("metadata").get("extra").get("managerSubordinateSupported").asBoolean());

        // 2. Verified Node-Edge Relationship Graph
        String graphBody = mvc.perform(get("/api/analytics/organization/relationship-graph")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertNoSensitivePii(graphBody);
        JsonNode graph = json.readTree(graphBody);
        assertEquals("node_edge_graph", graph.get("chartType").asText());
        assertEquals("AVAILABLE", graph.get("metadata").get("dataAvailability").asText());
        assertEquals(5, graph.get("metadata").get("extra").get("edgeCountsByRelation").get("MEMBER_OF").asInt());
        assertEquals(2, graph.get("metadata").get("extra").get("edgeCountsByRelation").get("ATTENDS").asInt());
        assertEquals(1, graph.get("metadata").get("extra").get("edgeCountsByRelation").get("ENROLLED_IN").asInt());

        // 3. Department-scoped hierarchy & relationship graph
        JsonNode engGraph = json.readTree(mvc.perform(get("/api/analytics/departments/{id}/relationship-graph", deptEng)
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(2, engGraph.get("metadata").get("extra").get("nodeCountsByType").get("EMPLOYEE").asInt());
        assertEquals(1, engGraph.get("metadata").get("extra").get("edgeCountsByRelation").get("ATTENDS").asInt());

        // 4. Honest UNAVAILABLE Manager-Subordinate Reporting Relationships (never fabricated!)
        mvc.perform(get("/api/analytics/organization/reporting-hierarchy")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chartType").value("node_edge_graph"))
                .andExpect(jsonPath("$.nodes.length()").value(0))
                .andExpect(jsonPath("$.edges.length()").value(0))
                .andExpect(jsonPath("$.metadata.dataAvailability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.metadata.schemaSupported").value(false));

        // Employee can query their own reporting-hierarchy status (also honest UNAVAILABLE)
        mvc.perform(get("/api/analytics/employees/{id}/reporting-hierarchy", empAlice)
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata.dataAvailability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.metadata.schemaSupported").value(false));

        // 5. Organization overview bundles everything & leaks zero PII
        String overviewBody = mvc.perform(get("/api/analytics/organization/overview")
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.totalDepartments").value(3))
                .andExpect(jsonPath("$.summary.totalEmployees").value(5))
                .andExpect(jsonPath("$.charts.workforceGrowth.success").value(true))
                .andExpect(jsonPath("$.charts.departmentPerformance.success").value(true))
                .andExpect(jsonPath("$.charts.organizationHierarchy.chartType").value("hierarchy_tree"))
                .andExpect(jsonPath("$.charts.relationshipGraph.chartType").value("node_edge_graph"))
                .andExpect(jsonPath("$.charts.reportingHierarchy.metadata.dataAvailability").value("UNAVAILABLE"))
                .andReturn().getResponse().getContentAsString();
        assertNoSensitivePii(overviewBody);

        // 6. POST /api/analytics/generate supports new org/graph metrics
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of(
                                "metric", "employee_relationship_graph",
                                "startDate", "2026-01-01",
                                "endDate", "2026-03-31"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chartType").value("node_edge_graph"));
    }

    @Test
    void enforcesDepartmentAndOrganizationAuthorizationGuardrails() throws Exception {
        List<String> protectedOrgAndDeptPaths = List.of(
                "/api/analytics/departments/distribution",
                "/api/analytics/departments/attendance",
                "/api/analytics/departments/payroll",
                "/api/analytics/departments/performance",
                "/api/analytics/departments/" + deptEng + "/attendance",
                "/api/analytics/departments/" + deptEng + "/payroll",
                "/api/analytics/departments/" + deptEng + "/performance",
                "/api/analytics/departments/" + deptEng + "/hierarchy",
                "/api/analytics/departments/" + deptEng + "/relationship-graph",
                "/api/analytics/organization/overview",
                "/api/analytics/organization/joining-trends",
                "/api/analytics/organization/workforce-growth",
                "/api/analytics/organization/retention-attrition",
                "/api/analytics/organization/payroll-expenditure",
                "/api/analytics/organization/hierarchy",
                "/api/analytics/organization/relationship-graph",
                "/api/analytics/organization/reporting-hierarchy"
        );

        for (String path : protectedOrgAndDeptPaths) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).header("Authorization", "Bearer " + empToken))
                    .andExpect(status().isForbidden());
        }

        // Employee attempting another employee's reporting-hierarchy -> 403
        mvc.perform(get("/api/analytics/employees/{id}/reporting-hierarchy", empCarol)
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden());

        // Non-existent department -> 404 DEPARTMENT_NOT_FOUND
        mvc.perform(get("/api/analytics/departments/{id}/performance", UUID.randomUUID())
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("DEPARTMENT_NOT_FOUND"));
    }

    private static void assertNoSensitivePii(String jsonBody) {
        assertFalse(jsonBody.contains(SECRET_EMAIL), "Response leaked employee email");
        assertFalse(jsonBody.contains(SECRET_PHONE), "Response leaked employee phone");
        assertFalse(jsonBody.contains(SECRET_ADDRESS), "Response leaked employee address");
        assertFalse(jsonBody.contains(SECRET_EMERGENCY), "Response leaked employee emergency contact");
        assertFalse(jsonBody.contains("CLERK_MANAGED"), "Response leaked password hash");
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

    private UUID createEmployee(UUID userId, String code, String name, UUID deptId, String status,
                                LocalDate hireDate, String loc, String position,
                                String phone, String address, String emergency) {
        UUID id = UUID.randomUUID();
        db.update("insert into hr_employee (id, user_id, employee_code, full_name, department_id, employment_status, hire_date, position, phone, address, emergency_contact, location)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, userId, code, name, deptId, status, hireDate, position, phone, address, emergency, loc);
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
