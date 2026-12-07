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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:individual_analytics;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.individual.test",
        "hrm.clerk-secret-key="
})
@AutoConfigureMockMvc
class IndividualEmployeeAnalyticsTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;

    private static final String ISSUER = "https://clerk.individual.test";
    private static final String KID = "individual-rs256-key";

    private KeyPair rsaKeys;
    private String hrToken;
    private String empFullToken;
    private String empZeroOtToken;
    private String empEmptyToken;

    private UUID empFullId;
    private UUID empZeroOtId;
    private UUID empEmptyId;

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
        db.update("delete from hr_enrollment");
        db.update("delete from hr_module");
        db.update("delete from hr_calendar");
        db.update("delete from hr_employee");
        db.update("delete from hr_user_role");
        db.update("delete from hr_user");
        db.update("delete from hr_department");

        UUID hrRole = roleId("HR");
        UUID empRole = roleId("EMPLOYEE");

        UUID deptEng = UUID.randomUUID();
        db.update("insert into hr_department (id, name) values (?, ?)", deptEng, "Engineering");

        UUID hrUser = createUser("hr.ind@test.com", "clerk_ind_hr", hrRole);
        UUID empFullUser = createUser("alice.ind@test.com", "clerk_ind_alice", empRole);
        UUID empZeroOtUser = createUser("charlie.ind@test.com", "clerk_ind_charlie", empRole);
        UUID empEmptyUser = createUser("bob.ind@test.com", "clerk_ind_bob", empRole);

        createEmployee(hrUser, "HR-100", "HR Manager", deptEng, LocalDate.of(2025, 1, 1));
        empFullId = createEmployee(empFullUser, "EMP-101", "Alice Full", deptEng, LocalDate.of(2025, 6, 1));
        empZeroOtId = createEmployee(empZeroOtUser, "EMP-102", "Charlie ZeroOT", deptEng, LocalDate.of(2025, 6, 1));
        empEmptyId = createEmployee(empEmptyUser, "EMP-103", "Bob Empty", deptEng, LocalDate.of(2025, 6, 1));

        // Holiday on 2026-03-04 (Wed)
        db.update("insert into hr_calendar (id, title, kind, starts_at, ends_at, location) values (?, ?, 'HOLIDAY', ?, ?, 'HQ')",
                UUID.randomUUID(), "Spring Holiday",
                OffsetDateTime.of(2026, 3, 4, 0, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 4, 23, 59, 0, 0, ZoneOffset.UTC));

        // Seed Alice (empFullId): 2 closed sessions in Feb + 2 closed sessions + 1 open session in Mar 2026
        UUID febSheet = UUID.randomUUID();
        db.update("insert into hr_sheet (id, employee_id, start_period, end_period, total_regular_hours, overtime_hours, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                febSheet, empFullId, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28), 16.0, 2.0, "APPROVED");

        UUID marSheet = UUID.randomUUID();
        db.update("insert into hr_sheet (id, employee_id, start_period, end_period, total_regular_hours, overtime_hours, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                marSheet, empFullId, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), 16.0, 3.5, "APPROVED");

        // Feb 2 (Mon, 8h) & Feb 3 (Tue, 8h)
        insertSession(empFullId, febSheet,
                OffsetDateTime.of(2026, 2, 2, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 2, 2, 12, 0, 0, 0, ZoneOffset.UTC), "ONSITE", "CLOSED");
        insertSession(empFullId, febSheet,
                OffsetDateTime.of(2026, 2, 3, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 2, 3, 12, 0, 0, 0, ZoneOffset.UTC), "REMOTE", "CLOSED");

        // Mar 2 (Mon, 9h), Mar 3 (Tue, 10.5h), Mar 5 (Thu, OPEN - no clock_out_at)
        insertSession(empFullId, marSheet,
                OffsetDateTime.of(2026, 3, 2, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 2, 13, 0, 0, 0, ZoneOffset.UTC), "REMOTE", "CLOSED");
        insertSession(empFullId, marSheet,
                OffsetDateTime.of(2026, 3, 3, 4, 0, 0, 0, ZoneOffset.UTC),
                OffsetDateTime.of(2026, 3, 3, 14, 30, 0, 0, ZoneOffset.UTC), "ONSITE", "CLOSED");
        insertSession(empFullId, null,
                OffsetDateTime.of(2026, 3, 5, 4, 0, 0, 0, ZoneOffset.UTC),
                null, "REMOTE", "OPEN");

        // Leaves for Alice: 3d APPROVED Vacation, 2d PENDING Sick, 1d REJECTED Personal (excluded from utilization)
        db.update("insert into hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empFullId, "Vacation", LocalDate.of(2026, 3, 9), LocalDate.of(2026, 3, 11),
                "Family trip", "APPROVED", OffsetDateTime.now());
        db.update("insert into hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empFullId, "Sick", LocalDate.of(2026, 3, 16), LocalDate.of(2026, 3, 17),
                "Flu", "PENDING", OffsetDateTime.now());
        db.update("insert into hr_leave (id, employee_id, type, start_date, end_date, reason, status, submitted_at)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empFullId, "Personal", LocalDate.of(2026, 3, 20), LocalDate.of(2026, 3, 20),
                "Errand", "REJECTED", OffsetDateTime.now());

        // Payroll for Alice ONLY in March 2026 (none in Feb 2026 -> tests null vs recorded pay)
        db.update("insert into hr_payroll (id, timesheet_id, employee_id, regular_hours, overtime_hours, regular_rate, overtime_rate, gross_pay, deductions, net_pay, currency, status)"
                + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), marSheet, empFullId, 16.0, 3.5, 5000, 7500, 106250, 10000, 96250, "INR", "APPROVED");

        // Goals for Alice: 1 Completed (100%, HIGH, Mar), 1 In-Progress Overdue (40%, MEDIUM, Feb), 1 Pending (0%, LOW, Mar)
        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empFullId, "Ship Analytics", "Complete phase 4", "HIGH", 100, LocalDate.of(2026, 3, 20));
        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empFullId, "Write Docs", "Architecture docs", "MEDIUM", 40, LocalDate.of(2026, 2, 15));
        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empFullId, "Security Audit", "Pending audit", "LOW", 0, LocalDate.of(2026, 3, 25));

        // Training module & enrollment for Alice
        UUID modId = UUID.randomUUID();
        db.update("insert into hr_module (id, title, description, duration_minutes, mandatory) values (?, ?, ?, ?, ?)",
                modId, "PostgreSQL Performance", "Indexing", 60, true);
        db.update("insert into hr_enrollment (id, employee_id, module_id, status, completion_percent, completed_at)"
                + " values (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empFullId, modId, "COMPLETED", 100, OffsetDateTime.now());

        // Seed Charlie (empZeroOtId): submitted timesheet with legitimately 0.00 overtime hours + 0%-progress goal
        db.update("insert into hr_sheet (id, employee_id, start_period, end_period, total_regular_hours, overtime_hours, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empZeroOtId, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), 40.0, 0.0, "APPROVED");
        db.update("insert into hr_goal (id, employee_id, title, description, priority, progress_percent, due_date)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empZeroOtId, "Not Started Goal", "Zero percent", "LOW", 0, LocalDate.of(2026, 3, 15));

        hrToken = signJwt("clerk_ind_hr", "hr.ind@test.com");
        empFullToken = signJwt("clerk_ind_alice", "alice.ind@test.com");
        empZeroOtToken = signJwt("clerk_ind_charlie", "charlie.ind@test.com");
        empEmptyToken = signJwt("clerk_ind_bob", "bob.ind@test.com");
    }

    @Test
    void supportsAttendanceHistoryTrendsDistributionAndGranularities() throws Exception {
        // Daily attendance history & trends (Mar 2 Mon worked, Mar 3 Tue worked, Mar 4 Wed holiday -> null rate, Mar 5 Thu open session)
        JsonNode dailyTrends = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/attendance/trends", empFullId)
                        .param("startDate", "2026-03-02")
                        .param("endDate", "2026-03-06")
                        .param("interval", "day")
                        .header("Authorization", "Bearer " + empFullToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        assertEquals("line", dailyTrends.get("chartType").asText());
        assertEquals("day", dailyTrends.get("metadata").get("interval").asText());
        assertEquals(5, dailyTrends.get("labels").size());
        // Mar 2 (worked) -> 100.0%, Mar 3 (worked) -> 100.0%, Mar 4 (holiday, 0 scheduled) -> null, Mar 6 (unworked weekday) -> 0.0%
        assertEquals(100.0, dailyTrends.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertTrue(dailyTrends.get("datasets").get(0).get("data").get(2).isNull());
        assertEquals(0.0, dailyTrends.get("datasets").get(0).get("data").get(4).asDouble(), 0.01);

        // Quarterly & yearly attendance history with stacked_bar
        JsonNode quarterly = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/attendance", empFullId)
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-03-31")
                        .param("interval", "quarter")
                        .param("chartType", "stacked_bar")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("stacked_bar", quarterly.get("chartType").asText());
        assertEquals("2026-Q1", quarterly.get("labels").get(0).asText());
        assertEquals("attendance", quarterly.get("datasets").get(0).get("stack").asText());
        assertEquals(5, quarterly.get("datasets").get(0).get("data").get(0).asInt()); // 2 Feb + 3 Mar days with clock-in
        assertEquals("PARTIAL", quarterly.get("metadata").get("dataAvailability").asText()); // 1 open session

        // Present vs absent distribution
        JsonNode dist = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/attendance/distribution", empFullId)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empFullToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("doughnut", dist.get("chartType").asText());
        assertEquals(3, dist.get("datasets").get(0).get("data").get(0).asInt()); // Days present in Mar
        assertEquals(3, dist.get("datasets").get(0).get("data").get(1).asInt()); // Approved leave (Mar 9-11)
        assertEquals("AVAILABLE", dist.get("metadata").get("dataAvailability").asText());
    }

    @Test
    void supportsLeaveUtilizationAndSchemaHonestUnavailableLeaveBalance() throws Exception {
        // Leave utilization excludes REJECTED, includes APPROVED (3d Vacation) & PENDING (2d Sick)
        JsonNode util = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/leaves", empFullId)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empFullToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("pie", util.get("chartType").asText());
        assertEquals("AVAILABLE", util.get("metadata").get("dataAvailability").asText());
        assertEquals(1, util.get("metadata").get("extra").get("approvedRequests").asInt());
        assertEquals(1, util.get("metadata").get("extra").get("pendingRequests").asInt());
        assertEquals(1, util.get("metadata").get("extra").get("rejectedRequests").asInt());
        assertEquals(3, util.get("metadata").get("extra").get("totalApprovedDays").asInt());
        assertEquals(2, util.get("metadata").get("extra").get("totalPendingDays").asInt());

        // Leave balance MUST explicitly return UNAVAILABLE (never fabricate quotas!)
        JsonNode balance = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/leave-balance", empFullId)
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-12-31")
                        .header("Authorization", "Bearer " + empFullToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("UNAVAILABLE", balance.get("metadata").get("dataAvailability").asText());
        assertFalse(balance.get("metadata").get("schemaSupported").asBoolean());
        assertFalse(balance.get("metadata").get("hasRecords").asBoolean());
        assertEquals(0, balance.get("datasets").size());
        assertTrue(balance.get("metadata").get("extra").get("remainingBalance").isNull());
        assertEquals(3, balance.get("metadata").get("extra").get("utilizedApprovedDays").asInt());
        assertFalse(balance.get("metadata").get("schemaNote").asText().isBlank());
    }

    @Test
    void supportsWorkingHoursOvertimePayrollPerformanceTasksAndZeroVsMissingDistinction() throws Exception {
        // Working hours: Alice has 9h + 10.5h = 19.5h closed + 1 open session -> PARTIAL
        JsonNode hours = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/working-hours", empFullId)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .param("interval", "month")
                        .header("Authorization", "Bearer " + empFullToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(19.5, hours.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertEquals("PARTIAL", hours.get("metadata").get("dataAvailability").asText());
        assertEquals(1, hours.get("metadata").get("extra").get("openSessions").asInt());

        // Overtime: Alice across Feb & Mar (2.0h + 3.5h = 5.5h in 2026 yearly aggregation)
        JsonNode otYearly = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/overtime", empFullId)
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-12-31")
                        .param("interval", "year")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("2026", otYearly.get("labels").get(0).asText());
        assertEquals(5.5, otYearly.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertEquals(32.0, otYearly.get("datasets").get(1).get("data").get(0).asDouble(), 0.01);
        assertEquals("AVAILABLE", otYearly.get("metadata").get("dataAvailability").asText());

        // Zero-value vs Missing-data distinction on Overtime:
        // Charlie has a real timesheet with 0.0 overtime -> AVAILABLE & hasRecords=true
        JsonNode charlieOt = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/overtime", empZeroOtId)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empZeroOtToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("AVAILABLE", charlieOt.get("metadata").get("dataAvailability").asText());
        assertTrue(charlieOt.get("metadata").get("hasRecords").asBoolean());
        assertEquals(0.0, charlieOt.get("datasets").get(0).get("data").get(0).asDouble(), 0.01);
        assertEquals(40.0, charlieOt.get("datasets").get(1).get("data").get(0).asDouble(), 0.01);

        // Bob has NO timesheets -> NO_DATA & hasRecords=false
        JsonNode bobOt = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/overtime", empEmptyId)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empEmptyToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("NO_DATA", bobOt.get("metadata").get("dataAvailability").asText());
        assertFalse(bobOt.get("metadata").get("hasRecords").asBoolean());

        // Salary progression across Feb & Mar: Feb has NO payroll (null), Mar has real payroll (1062.5 / 962.5)
        JsonNode salaryProg = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/payroll", empFullId)
                        .param("startDate", "2026-02-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empFullToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("INR", salaryProg.get("metadata").get("currency").asText());
        assertTrue(salaryProg.get("datasets").get(0).get("data").get(0).isNull()); // Feb: no payroll run
        assertEquals(1062.5, salaryProg.get("datasets").get(0).get("data").get(1).asDouble(), 0.01); // Mar gross
        assertEquals(962.5, salaryProg.get("datasets").get(1).get("data").get(1).asDouble(), 0.01); // Mar net

        // Salary breakdown: Alice has INR components; Bob has NO_DATA & null currency & empty datasets
        JsonNode aliceBreak = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/payroll/breakdown", empFullId)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(800.0, aliceBreak.get("datasets").get(0).get("data").get(0).asDouble(), 0.01); // 16 * 5000 / 100
        assertEquals(262.5, aliceBreak.get("datasets").get(0).get("data").get(1).asDouble(), 0.01); // 3.5 * 7500 / 100
        assertEquals(100.0, aliceBreak.get("datasets").get(0).get("data").get(2).asDouble(), 0.01); // deductions

        JsonNode bobBreak = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/payroll/breakdown", empEmptyId)
                        .param("startDate", "2026-03-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empEmptyToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("NO_DATA", bobBreak.get("metadata").get("dataAvailability").asText());
        assertTrue(bobBreak.get("metadata").get("currency").isNull());
        assertEquals(0, bobBreak.get("datasets").size());

        // Performance review history proxy: Jan has null (no goals due), Feb has 40.0%, Mar has avg(100, 0) = 50.0%
        JsonNode perfHist = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/performance/history", empFullId)
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empFullToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals("PARTIAL", perfHist.get("metadata").get("dataAvailability").asText());
        assertTrue(perfHist.get("datasets").get(0).get("data").get(0).isNull()); // Jan: no goals due
        assertEquals(40.0, perfHist.get("datasets").get(0).get("data").get(1).asDouble(), 0.01);
        assertEquals(50.0, perfHist.get("datasets").get(0).get("data").get(2).asDouble(), 0.01);
        assertEquals(1, perfHist.get("metadata").get("extra").get("trainingCompleted").asInt());

        // Charlie has a real 0%-progress goal in Mar (distinguished from null in Feb!)
        JsonNode charliePerf = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/performance/history", empZeroOtId)
                        .param("startDate", "2026-02-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empZeroOtToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertTrue(charliePerf.get("datasets").get(0).get("data").get(0).isNull()); // Feb: no goal
        assertFalse(charliePerf.get("datasets").get(0).get("data").get(1).isNull()); // Mar: 0.0% goal
        assertEquals(0.0, charliePerf.get("datasets").get(0).get("data").get(1).asDouble(), 0.01);

        // Task completion statistics for Alice: 1 completed, 1 in-progress (overdue), 1 pending (overdue)
        JsonNode tasks = json.readTree(mvc.perform(get("/api/analytics/employees/{id}/tasks", empFullId)
                        .param("startDate", "2026-01-01")
                        .param("endDate", "2026-03-31")
                        .header("Authorization", "Bearer " + empFullToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(1, tasks.get("datasets").get(0).get("data").get(0).asInt()); // Completed
        assertEquals(1, tasks.get("datasets").get(0).get("data").get(1).asInt()); // In Progress
        assertEquals(1, tasks.get("datasets").get(0).get("data").get(2).asInt()); // Pending
        assertEquals(2, tasks.get("metadata").get("extra").get("overdueGoals").asInt());
        assertEquals(33.33, tasks.get("metadata").get("extra").get("completionRatePercent").asDouble(), 0.01);
        assertEquals(1, tasks.get("metadata").get("extra").get("priorityBreakdown").get("HIGH").asInt());

        // POST /api/analytics/generate with interval=day & leave_balance
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + hrToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", empFullId.toString(),
                                "metric", "leave_balance",
                                "startDate", "2026-01-01",
                                "endDate", "2026-12-31"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata.dataAvailability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.metadata.schemaSupported").value(false));
    }

    @Test
    void enforcesAuthEmployeeIsolationInvalidIdsAndDateRangeValidation() throws Exception {
        // 1. Unauthenticated -> 401
        mvc.perform(get("/api/analytics/employees/{id}/attendance/trends", empFullId))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/analytics/employees/{id}/leave-balance", empFullId))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/analytics/employees/{id}/payroll/breakdown", empFullId))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/analytics/employees/{id}/tasks", empFullId))
                .andExpect(status().isUnauthorized());

        // 2. Invalid/tampered bearer token -> 401
        mvc.perform(get("/api/analytics/employees/{id}/overtime", empFullId)
                        .header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized());

        // 3. Employee ID manipulation -> 403 across all individual endpoints
        for (String path : new String[]{
                "/attendance/trends", "/attendance/distribution", "/leave-balance",
                "/overtime", "/payroll/breakdown", "/performance/history", "/tasks"}) {
            mvc.perform(get("/api/analytics/employees/{id}" + path, empFullId)
                            .header("Authorization", "Bearer " + empEmptyToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("FORBIDDEN_EMPLOYEE_ANALYTICS"));
        }

        // 4. Invalid UUID syntax -> 400 INVALID_PARAMETER
        mvc.perform(get("/api/analytics/employees/not-a-valid-uuid/attendance")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_PARAMETER"));

        // 5. Non-existent employee UUID -> 404 EMPLOYEE_NOT_FOUND for HR
        mvc.perform(get("/api/analytics/employees/{id}/tasks", UUID.randomUUID())
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("EMPLOYEE_NOT_FOUND"));

        // 6. Invalid date ranges -> 400
        mvc.perform(get("/api/analytics/employees/{id}/overtime", empFullId)
                        .param("startDate", "2026-06-01")
                        .param("endDate", "2026-01-01")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_DATE_RANGE"));

        mvc.perform(get("/api/analytics/employees/{id}/working-hours", empFullId)
                        .param("startDate", "2024-01-01")
                        .param("endDate", "2026-06-01")
                        .param("interval", "day")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("DAILY_RANGE_TOO_LARGE"));

        mvc.perform(get("/api/analytics/employees/{id}/attendance", empFullId)
                        .param("startDate", "2026/03/01")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_DATE"));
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

    private UUID createEmployee(UUID userId, String code, String name, UUID deptId, LocalDate hireDate) {
        UUID id = UUID.randomUUID();
        db.update("insert into hr_employee (id, user_id, employee_code, full_name, department_id, employment_status, hire_date, position, location)"
                + " values (?, ?, ?, ?, ?, 'ACTIVE', ?, 'Engineer', 'REMOTE')",
                id, userId, code, name, deptId, hireDate);
        return id;
    }

    private void insertSession(UUID empId, UUID sheetId, OffsetDateTime in, OffsetDateTime out, String loc, String status) {
        db.update("insert into hr_session (id, employee_id, timesheet_id, clock_in_at, clock_out_at, location, status)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), empId, sheetId, in, out, loc, status);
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
