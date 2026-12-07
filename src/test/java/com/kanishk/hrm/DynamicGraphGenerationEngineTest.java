package com.kanishk.hrm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import com.kanishk.hrm.analytics.registry.MetricRegistry;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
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
        "spring.datasource.url=jdbc:h2:mem:dynamic_engine;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.engine.test",
        "hrm.clerk-secret-key="
})
@AutoConfigureMockMvc
class DynamicGraphGenerationEngineTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;
    @Autowired MetricRegistry metricRegistry;

    private static final String ISSUER = "https://clerk.engine.test";
    private static final String KID = "engine-rs256-key";

    private KeyPair rsaKeys;
    private String adminToken;
    private String hrToken;
    private String emp1Token;

    private UUID deptEng;
    private UUID deptHr;
    private UUID emp1Id;
    private UUID emp2Id;
    private UUID empRoleId;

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
        empRoleId = roleId("EMPLOYEE");

        deptEng = UUID.randomUUID();
        deptHr = UUID.randomUUID();
        db.update("insert into hr_department (id, name) values (?, ?)", deptEng, "Engineering");
        db.update("insert into hr_department (id, name) values (?, ?)", deptHr, "Human Resources");

        UUID adminUser = createUser("admin.eng@test.com", "clerk_eng_admin", adminRole);
        UUID hrUser = createUser("hr.eng@test.com", "clerk_eng_hr", hrRole);
        UUID emp1User = createUser("alice.eng@test.com", "clerk_eng_alice", empRoleId);
        UUID emp2User = createUser("bob.eng@test.com", "clerk_eng_bob", empRoleId);

        createEmployee(adminUser, "ADM-1", "Admin One", deptHr, "ACTIVE", LocalDate.of(2025, 1, 1), "ONSITE");
        createEmployee(hrUser, "HR-1", "HR One", deptHr, "ACTIVE", LocalDate.of(2025, 2, 1), "ONSITE");
        emp1Id = createEmployee(emp1User, "ENG-1", "Alice Remote", deptEng, "ACTIVE", LocalDate.of(2026, 1, 10), "REMOTE");
        emp2Id = createEmployee(emp2User, "ENG-2", "Bob Onsite", deptEng, "INACTIVE", LocalDate.of(2026, 2, 1), "ONSITE");

        UUID sheetId = UUID.randomUUID();
        db.update("insert into hr_sheet (id, employee_id, start_period, end_period, total_regular_hours, overtime_hours, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                sheetId, emp1Id, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), 16.0, 2.0, "APPROVED");
        db.update("insert into hr_session (id, employee_id, timesheet_id, clock_in_at, clock_out_at, location, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, sheetId,
                OffsetDateTime.of(2026, 3, 10, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 10, 12, 0, 0, 0, ZoneOffset.UTC), "REMOTE", "CLOSED");

        db.update("insert into hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, "Vacation", LocalDate.of(2026, 3, 16), LocalDate.of(2026, 3, 18),
                "Holiday", "APPROVED", OffsetDateTime.now());
        db.update("insert into hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, "Sick", LocalDate.of(2026, 3, 20), LocalDate.of(2026, 3, 21),
                "Cold", "PENDING", OffsetDateTime.now());

        db.update("insert into hr_payroll (id, timesheet_id, employee_id, regular_hours, overtime_hours, regular_rate, overtime_rate, gross_pay, deductions, net_pay, currency, status)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), sheetId, emp1Id, 16.0, 2.0, 5000, 7500, 95000, 5000, 90000, "INR", "APPROVED");

        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, "Critical Milestone", "High priority", "HIGH", 100, LocalDate.of(2026, 3, 20));
        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, "Minor Cleanup", "Low priority", "LOW", 25, LocalDate.of(2026, 3, 25));

        UUID meetingId = UUID.randomUUID();
        db.update("insert into hr_meeting (id, title, starts_at, duration_minutes, join_url) values (?, ?, ?, ?, ?)",
                meetingId, "Weekly Sync", OffsetDateTime.of(2026, 3, 12, 9, 0, 0, 0, ZoneOffset.UTC), 30, "https://meet.test/sync");
        db.update("insert into hr_attendee (meeting_id, employee_id) values (?, ?)", meetingId, emp1Id);

        UUID modId = UUID.randomUUID();
        db.update("insert into hr_module (id, title, description, duration_minutes, mandatory) values (?, ?, ?, ?, ?)",
                modId, "Cloud Security", "Sec", 45, true);
        db.update("insert into hr_enrollment (id, employee_id, module_id, status, completion_percent, completed_at)"
                + " values (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), emp1Id, modId, "COMPLETED", 100, OffsetDateTime.now());

        adminToken = signJwt("clerk_eng_admin", "admin.eng@test.com");
        hrToken = signJwt("clerk_eng_hr", "hr.eng@test.com");
        emp1Token = signJwt("clerk_eng_alice", "alice.eng@test.com");
    }

    @Test
    void availableMetricsReturnsStrictlyRoleAuthorizedMetricsAndChartTypes() throws Exception {
        // Unauthenticated -> 401
        mvc.perform(get("/api/analytics/available-metrics"))
                .andExpect(status().isUnauthorized());

        // EMPLOYEE -> only EMPLOYEE scope metrics (12 supported, 1 unavailable = leave_balance) & 6 statistical chart types
        JsonNode empAvail = json.readTree(mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + emp1Token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("EMPLOYEE", empAvail.get("role").asText());
        assertEquals(1, empAvail.get("allowedScopes").size());
        assertEquals("employee", empAvail.get("allowedScopes").get(0).asText());
        assertEquals(12, empAvail.get("count").asInt());
        assertEquals(6, empAvail.get("availableChartTypes").size()); // no hierarchy_tree or node_edge_graph
        assertEquals(1, empAvail.get("unavailableMetrics").size());
        assertEquals("leave_balance", empAvail.get("unavailableMetrics").get(0).get("code").asText());
        for (JsonNode m : empAvail.get("metrics")) {
            assertEquals("employee", m.get("scope").asText());
            assertTrue(m.get("schemaSupported").asBoolean());
        }

        // HR & ADMIN -> all 4 scopes, 23 supported metrics, all 8 chart types (including hierarchy_tree & node_edge_graph)
        for (String token : List.of(hrToken, adminToken)) {
            JsonNode elevAvail = json.readTree(mvc.perform(get("/api/analytics/available-metrics")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            assertEquals(4, elevAvail.get("allowedScopes").size());
            assertEquals(23, elevAvail.get("count").asInt());
            assertEquals(8, elevAvail.get("availableChartTypes").size());
            assertEquals(2, elevAvail.get("unavailableMetrics").size());
        }
    }

    @Test
    void centralizedGenerateSupportsAll25RegisteredMetricsAndAutoSelectsChartTypes() throws Exception {
        for (MetricDefinition def : metricRegistry.listAll()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("metric", def.getCode());
            payload.put("startDate", "2026-01-01");
            payload.put("endDate", "2026-03-31");
            if (def.getScope() == AnalyticsScope.EMPLOYEE) {
                payload.put("employeeId", emp1Id.toString());
            } else if (def.getScope() == AnalyticsScope.COMPARISON) {
                payload.put("employeeIds", List.of(emp1Id.toString(), emp2Id.toString()));
            } else if (def.getScope() == AnalyticsScope.DEPARTMENT) {
                payload.put("departmentId", deptEng.toString());
            }

            // Omit chartType -> engine must automatically select MetricDefinition's defaultChartType
            JsonNode res = json.readTree(mvc.perform(post("/api/analytics/generate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("Authorization", "Bearer " + adminToken)
                            .content(json.writeValueAsString(payload)))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());

            assertTrue(res.get("success").asBoolean(), "Failed for metric: " + def.getCode());
            assertEquals(def.getDefaultChartType().getWireValue(), res.get("chartType").asText(),
                    "Wrong auto chartType for metric: " + def.getCode());
            assertEquals("DynamicGraphGenerationEngine", res.get("metadata").get("extra").get("engine").asText());
            assertTrue(res.get("metadata").get("extra").get("autoSelectedChartType").asBoolean());

            if (!def.isSchemaSupported()) {
                assertEquals("UNAVAILABLE", res.get("metadata").get("dataAvailability").asText());
                assertFalse(res.get("metadata").get("schemaSupported").asBoolean());
            } else if (def.getDefaultChartType().getWireValue().equals("hierarchy_tree")) {
                assertTrue(res.has("hierarchy") && !res.get("hierarchy").isNull());
            } else if (def.getDefaultChartType().getWireValue().equals("node_edge_graph")) {
                assertTrue(res.has("nodes") && res.has("edges"));
            } else {
                assertTrue(res.has("labels") && res.has("datasets"));
            }
        }
    }

    @Test
    void supportsChartOverridesWhitelistedFiltersDynamicNewEmployeesAndLiveMutations() throws Exception {
        // 1. Explicit chartType overrides (stacked_bar, scatter, node_edge_graph)
        JsonNode stacked = json.readTree(mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", emp1Id.toString(),
                                "metric", "monthly_attendance",
                                "chartType", "stacked_bar",
                                "interval", "month",
                                "startDate", "2026-03-01",
                                "endDate", "2026-03-31"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("stacked_bar", stacked.get("chartType").asText());
        assertFalse(stacked.get("metadata").get("extra").get("autoSelectedChartType").asBoolean());

        // 2. Whitelisted filters: priority=HIGH on task_completion filters out LOW goal
        JsonNode highTasks = json.readTree(mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + emp1Token)
                        .content(json.writeValueAsString(Map.of(
                                "metric", "task_completion",
                                "startDate", "2026-03-01",
                                "endDate", "2026-03-31",
                                "filters", Map.of("priority", "HIGH")))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(1, highTasks.get("metadata").get("extra").get("totalGoals").asInt());
        assertEquals("HIGH", highTasks.get("metadata").get("extra").get("appliedFilters").get("priority").asText());

        // 3. Whitelisted filters: leaveType=Vacation & leaveStatus=APPROVED on leave_utilization
        JsonNode filteredLeaves = json.readTree(mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + emp1Token)
                        .content(json.writeValueAsString(Map.of(
                                "metric", "leave_utilization",
                                "startDate", "2026-03-01",
                                "endDate", "2026-03-31",
                                "filters", Map.of("leaveType", "Vacation", "leaveStatus", "APPROVED")))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(1, filteredLeaves.get("labels").size());
        assertEquals("Vacation", filteredLeaves.get("labels").get(0).asText());
        assertEquals(3, filteredLeaves.get("datasets").get(0).get("data").get(0).asInt());

        // 4. Whitelisted filters on relationship graph: location=REMOTE & employmentStatus=ACTIVE
        JsonNode filteredGraph = json.readTree(mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of(
                                "metric", "employee_relationship_graph",
                                "departmentId", deptEng.toString(),
                                "filters", Map.of("location", "REMOTE", "employmentStatus", "ACTIVE")))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(1, filteredGraph.get("metadata").get("extra").get("nodeCountsByType").get("EMPLOYEE").asInt());

        // 5. Newly created employee works automatically without code changes + live DB mutation updates graph immediately
        UUID brandNewUser = createUser("newbie.eng@test.com", "clerk_eng_newbie", empRoleId);
        UUID brandNewEmpId = createEmployee(brandNewUser, "ENG-999", "Dana NewHire", deptEng, "ACTIVE",
                LocalDate.of(2026, 3, 1), "REMOTE");

        JsonNode beforeSession = json.readTree(mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", brandNewEmpId.toString(),
                                "metric", "monthly_working_hours",
                                "startDate", "2026-03-01",
                                "endDate", "2026-03-31"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("NO_DATA", beforeSession.get("metadata").get("dataAvailability").asText());
        assertEquals(0.0, beforeSession.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);

        // Insert a live 6-hour session -> subsequent request reflects 6.0 hours immediately
        db.update("insert into hr_session (id, employee_id, clock_in_at, clock_out_at, location, status)"
                + " values (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), brandNewEmpId,
                OffsetDateTime.of(2026, 3, 15, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 15, 10, 0, 0, 0, ZoneOffset.UTC), "REMOTE", "CLOSED");

        JsonNode afterSession = json.readTree(mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", brandNewEmpId.toString(),
                                "metric", "monthly_working_hours",
                                "startDate", "2026-03-01",
                                "endDate", "2026-03-31"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("AVAILABLE", afterSession.get("metadata").get("dataAvailability").asText());
        assertEquals(6.0, afterSession.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
    }

    @Test
    void blocksArbitrarySqlCodeTableNamesMaliciousFiltersAndUnauthorizedScopes() throws Exception {
        // 1. Unauthenticated -> 401
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("metric", "monthly_attendance"))))
                .andExpect(status().isUnauthorized());

        // 2. Arbitrary SQL, table names, and code expressions rejected by whitelist MetricRegistry
        for (String maliciousMetric : List.of(
                "SELECT * FROM hr_payroll",
                "hr_user",
                "hr_employee; DROP TABLE hr_user--",
                "Runtime.getRuntime().exec('whoami')")) {
            mvc.perform(post("/api/analytics/generate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("Authorization", "Bearer " + adminToken)
                            .content(json.writeValueAsString(Map.of("metric", maliciousMetric))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("UNREGISTERED_METRIC"));
        }

        // 3. Unknown / malicious filter keys & invalid filter values rejected
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + adminToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", emp1Id.toString(),
                                "metric", "monthly_attendance",
                                "filters", Map.of("sql", "1=1 OR true")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_FILTER"));

        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + adminToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", emp1Id.toString(),
                                "metric", "leave_utilization",
                                "filters", Map.of("leaveType", "Vacation; DROP TABLE hr_leave")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_FILTER_VALUE"));

        // 4. Incompatible chartType rejected
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + adminToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", emp1Id.toString(),
                                "metric", "monthly_attendance",
                                "chartType", "hierarchy_tree"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INCOMPATIBLE_CHART_TYPE"));

        // 5. EMPLOYEE permission isolation
        // Self-service without employeeId -> 200 (auto-scoped to own employeeId)
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + emp1Token)
                        .content(json.writeValueAsString(Map.of(
                                "metric", "monthly_working_hours",
                                "startDate", "2026-03-01",
                                "endDate", "2026-03-31"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeId").value(emp1Id.toString()));

        // Targeting another employee -> 403
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + emp1Token)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", emp2Id.toString(),
                                "metric", "monthly_attendance"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN_EMPLOYEE_ANALYTICS"));

        // Targeting org / department / comparison metrics -> 403
        for (Map<String, ?> forbiddenBody : List.of(
                Map.of("metric", "department_payroll_expenditure"),
                Map.of("metric", "organization_hierarchy"),
                Map.of("metric", "employee_relationship_graph"),
                Map.of("metric", "department_attendance", "departmentId", deptEng.toString()),
                Map.of("metric", "working_hours", "employeeIds", List.of(emp1Id.toString(), emp2Id.toString())))) {
            mvc.perform(post("/api/analytics/generate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("Authorization", "Bearer " + emp1Token)
                            .content(json.writeValueAsString(forbiddenBody)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("FORBIDDEN_ANALYTICS_SCOPE"));
        }

        // 6. HR missing employeeId -> 400; unknown employeeId -> 404; unknown departmentId -> 404
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of("metric", "monthly_attendance"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MISSING_EMPLOYEE_ID"));

        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", UUID.randomUUID().toString(),
                                "metric", "monthly_attendance"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("EMPLOYEE_NOT_FOUND"));

        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of(
                                "departmentId", UUID.randomUUID().toString(),
                                "metric", "department_performance"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("DEPARTMENT_NOT_FOUND"));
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
