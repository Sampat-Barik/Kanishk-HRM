package com.kanishk.hrm;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:weekoff;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.test",
        "hrm.clerk-secret-key=",
        "hrm.zone=Asia/Kolkata"
})
@AutoConfigureMockMvc
@Import(WeekOffExchangeTest.ControlledClockConfig.class)
class WeekOffExchangeTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String TEST_ISSUER = "https://clerk.test";
    private static final String TEST_KID = "weekoff-rs256-key";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;
    @Autowired MutableClock serverClock;

    private static KeyPair rsaKeys;
    private String adminToken;
    private String hrToken;
    private String emp1Token;
    private String emp2Token;
    private UUID emp1Id;
    private UUID emp2Id;
    private UUID hrUserId;
    private UUID adminUserId;

    @TestConfiguration
    static class ControlledClockConfig {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, IST).toInstant());
        }
    }

    static class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void setInstant(Instant instant) {
            current.set(instant);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(current.get(), zone);
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        db.update("delete from hr_week_off_exchange");
        db.update("delete from hr_leave");
        db.update("delete from hr_approval");
        db.update("delete from hr_audit");
        db.update("delete from hr_payroll");
        db.update("delete from hr_employee");
        db.update("delete from hr_user_role");
        db.update("delete from hr_user");

        // Default server clock: 2026-06-01 09:00:00 IST
        serverClock.setInstant(ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, IST).toInstant());

        UUID deptId = db.queryForObject("select id from hr_department limit 1", UUID.class);

        UUID[] adminIds = seedAccount("clerk_wo_admin", "wo.admin@kanishk.test", "ADMIN", "ADM-WO1", "Admin Reviewer", deptId);
        UUID[] hrIds = seedAccount("clerk_wo_hr", "wo.hr@kanishk.test", "HR", "HR-WO1", "HR Reviewer", deptId);
        UUID[] e1Ids = seedAccount("clerk_wo_emp1", "wo.emp1@kanishk.test", "EMPLOYEE", "EMP-WO1", "Aarav Patel", deptId);
        UUID[] e2Ids = seedAccount("clerk_wo_emp2", "wo.emp2@kanishk.test", "EMPLOYEE", "EMP-WO2", "Meera Nair", deptId);

        adminUserId = adminIds[0];
        hrUserId = hrIds[0];
        emp1Id = e1Ids[1];
        emp2Id = e2Ids[1];

        adminToken = mintClerkJwt("clerk_wo_admin", "wo.admin@kanishk.test", adminUserId);
        hrToken = mintClerkJwt("clerk_wo_hr", "wo.hr@kanishk.test", hrUserId);
        emp1Token = mintClerkJwt("clerk_wo_emp1", "wo.emp1@kanishk.test", e1Ids[0]);
        emp2Token = mintClerkJwt("clerk_wo_emp2", "wo.emp2@kanishk.test", e2Ids[0]);
    }

    private UUID[] seedAccount(String clerkUserId, String email, String role, String code, String fullName, UUID deptId) {
        UUID userId = UUID.randomUUID();
        UUID empId = UUID.randomUUID();
        db.update("insert into hr_user (id,email,password_hash,status,clerk_user_id,display_name) values (?,?,?,?,?,?)",
                userId, email, "CLERK_MANAGED", "ACTIVE", clerkUserId, fullName);
        db.update("insert into hr_user_role select ?,id from hr_role where name=?", userId, role);
        db.update("insert into hr_employee (id,user_id,employee_code,full_name,department_id,employment_status,hire_date) values (?,?,?,?,?,?,?)",
                empId, userId, code, fullName, deptId, "ACTIVE", LocalDate.of(2025, 1, 1));
        return new UUID[]{userId, empId};
    }

    private String mintClerkJwt(String clerkUserId, String email, UUID externalId) throws Exception {
        if (rsaKeys == null) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            rsaKeys = kpg.generateKeyPair();
        }
        jwtVerifier.registerKey(TEST_KID, rsaKeys.getPublic());
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String header = enc.encodeToString(json.writeValueAsBytes(Map.of("alg", "RS256", "typ", "JWT", "kid", TEST_KID)));
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", TEST_ISSUER);
        claims.put("sub", clerkUserId);
        claims.put("email", email);
        claims.put("external_id", externalId.toString());
        claims.put("exp", Instant.now().getEpochSecond() + 3600);
        String payload = enc.encodeToString(json.writeValueAsBytes(claims));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(rsaKeys.getPrivate());
        sig.update((header + "." + payload).getBytes(StandardCharsets.US_ASCII));
        return header + "." + payload + "." + enc.encodeToString(sig.sign());
    }

    private String request(String method, String path, String token, Object data, int expected) throws Exception {
        var req = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), "/api" + path);
        if (token != null) req.header("Authorization", "Bearer " + token);
        if (data != null) req.contentType("application/json").content(json.writeValueAsBytes(data));
        var response = mvc.perform(req).andReturn().getResponse();
        assertEquals(expected, response.getStatus(),
                method + " " + path + " -> body=" + response.getContentAsString() + " err=" + response.getErrorMessage());
        return response.getContentAsString();
    }

    private JsonNode call(String method, String path, String token, Object data) throws Exception {
        return json.readTree(request(method, path, token, data, 200));
    }

    @Test
    void enforcesProvisional48HourAdvanceNoticeAtExactBoundaryUsingServerClock() throws Exception {
        // Earlier date = 2026-06-13 (00:00:00 IST). Exact 48h boundary = 2026-06-11 00:00:00 IST.
        Instant exactBoundary = ZonedDateTime.of(2026, 6, 11, 0, 0, 0, 0, IST).toInstant();

        // 1) Just under 48 hours (47h 59m 59s before 2026-06-13 00:00 IST) -> 400
        serverClock.setInstant(exactBoundary.plusSeconds(1));
        request("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Work Saturday in exchange for Friday off"
        ), 400);

        // Also verify when requestedLeaveDate is earlier than proposedWorkDate (47h 59m 59s) -> 400
        request("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-20",
                "requestedLeaveDate", "2026-06-13",
                "reason", "Take leave first, work week-off later"
        ), 400);

        // 2) Exactly 48 hours (48h 00m 00s before 2026-06-13 00:00 IST) -> permitted (200)
        serverClock.setInstant(exactBoundary);
        JsonNode atBoundary = call("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Exact 48h boundary request"
        ));
        assertEquals("PENDING", atBoundary.get("status").asText());
        assertEquals("2026-06-13", atBoundary.get("proposedWorkDate").asText());
        assertEquals("2026-06-19", atBoundary.get("requestedLeaveDate").asText());
        assertTrue(atBoundary.get("datesEmployeeProposed").asBoolean());
        assertFalse(atBoundary.get("scheduleValidated").asBoolean());
        assertFalse(atBoundary.get("workCompletionVerified").asBoolean());
        assertEquals("PROVISIONAL_48H_EARLIER_DATE_START", atBoundary.get("advanceNoticePolicy").asText());
        assertEquals("Asia/Kolkata", atBoundary.get("businessZone").asText());

        // 3) Over 48 hours (48h 00m 01s before 2026-06-20 00:00 IST) -> permitted (200)
        serverClock.setInstant(ZonedDateTime.of(2026, 6, 17, 23, 59, 59, 0, IST).toInstant());
        JsonNode overBoundary = call("POST", "/week-off-exchanges", emp2Token, Map.of(
                "proposedWorkDate", "2026-06-20",
                "requestedLeaveDate", "2026-06-26",
                "reason", "Over 48h advance notice request"
        ));
        assertEquals("PENDING", overBoundary.get("status").asText());
    }

    @Test
    void rejectsInvalidInputDatesAndReason() throws Exception {
        // Same date for work and leave -> 400
        request("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-13",
                "reason", "Same date invalid"
        ), 400);

        // Blank reason -> 400
        request("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "   "
        ), 400);

        // Malformed date -> 400
        request("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "not-a-date",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Invalid date format"
        ), 400);
    }

    @Test
    void enforcesEmployeeOwnershipAndHrAdminPermissions() throws Exception {
        // Unauthenticated -> 401
        request("GET", "/week-off-exchanges", null, null, 401);

        JsonNode emp1Req = call("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Client release support on Saturday"
        ));
        String reqId = emp1Req.get("id").asText();

        // Employee 1 sees own request; Employee 2 does not see Employee 1's request
        assertEquals(1, call("GET", "/week-off-exchanges", emp1Token, null).size());
        assertEquals(0, call("GET", "/week-off-exchanges", emp2Token, null).size());

        // Employees cannot list /all or approve/reject
        request("GET", "/week-off-exchanges/all", emp1Token, null, 403);
        request("POST", "/week-off-exchanges/" + reqId + "/approve", emp1Token, Map.of("decisionNote", "Self approve"), 403);
        request("POST", "/week-off-exchanges/" + reqId + "/reject", emp2Token, Map.of("decisionNote", "Peer reject"), 403);

        // Another employee and HR cannot cancel Employee 1's request via /cancel
        request("POST", "/week-off-exchanges/" + reqId + "/cancel", emp2Token, null, 403);
        request("POST", "/week-off-exchanges/" + reqId + "/cancel", hrToken, null, 403);

        // HR and Admin can list /all with both dates, employee name/code/department, and reason
        JsonNode allForHr = call("GET", "/week-off-exchanges/all", hrToken, null);
        assertEquals(1, allForHr.size());
        assertEquals("Aarav Patel", allForHr.get(0).get("employee").asText());
        assertEquals("EMP-WO1", allForHr.get(0).get("employeeCode").asText());
        assertEquals("2026-06-13", allForHr.get(0).get("proposedWorkDate").asText());
        assertEquals("2026-06-19", allForHr.get(0).get("requestedLeaveDate").asText());
        assertEquals("Client release support on Saturday", allForHr.get(0).get("reason").asText());

        JsonNode allForAdmin = call("GET", "/week-off-exchanges/all", adminToken, null);
        assertEquals(1, allForAdmin.size());
    }

    @Test
    void handlesApproveRejectCancelRepeatedDecisionsAndAuditPreservingOrdinaryLeave() throws Exception {
        // 1) Approve flow (HR)
        String id1 = call("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Weekend deployment coverage"
        )).get("id").asText();

        JsonNode approved = call("POST", "/week-off-exchanges/" + id1 + "/approve", hrToken, Map.of(
                "decisionNote", "Approved pending completion verification"
        ));
        assertEquals("APPROVED", approved.get("status").asText());
        assertEquals(hrUserId.toString(), approved.get("reviewerId").asText());
        assertEquals("HR Reviewer", approved.get("reviewerName").asText());
        assertEquals("Approved pending completion verification", approved.get("decisionNote").asText());
        assertFalse(approved.get("decidedAt").isNull());
        assertFalse(approved.get("workCompletionVerified").asBoolean());

        // Repeated approve/reject/cancel on APPROVED -> 409
        request("POST", "/week-off-exchanges/" + id1 + "/approve", adminToken, null, 409);
        request("POST", "/week-off-exchanges/" + id1 + "/reject", hrToken, null, 409);
        request("POST", "/week-off-exchanges/" + id1 + "/cancel", emp1Token, null, 409);

        // Verify approval does NOT touch hr_leave or hr_payroll
        assertEquals(0, db.queryForObject("select count(*) from hr_leave", Integer.class));
        assertEquals(0, db.queryForObject("select count(*) from hr_payroll", Integer.class));

        // Verify hr_approval and hr_audit rows for id1
        assertEquals(1, db.queryForObject(
                "select count(*) from hr_approval where entity_type='week_off_exchange' and entity_id=? and status='APPROVED'",
                Integer.class, UUID.fromString(id1)));
        assertEquals(2, db.queryForObject(
                "select count(*) from hr_audit where entity_type='week_off_exchange' and entity_id=? and action in ('SUBMITTED','APPROVED')",
                Integer.class, UUID.fromString(id1)));

        // 2) Reject flow (Admin)
        String id2 = call("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-20",
                "requestedLeaveDate", "2026-06-26",
                "reason", "Exchange for family travel"
        )).get("id").asText();

        JsonNode rejected = call("POST", "/week-off-exchanges/" + id2 + "/reject", adminToken, Map.of(
                "decisionNote", "Team coverage already thin on 2026-06-26"
        ));
        assertEquals("REJECTED", rejected.get("status").asText());
        assertEquals(adminUserId.toString(), rejected.get("reviewerId").asText());
        assertEquals("Team coverage already thin on 2026-06-26", rejected.get("decisionNote").asText());
        request("POST", "/week-off-exchanges/" + id2 + "/approve", hrToken, null, 409);
        request("POST", "/week-off-exchanges/" + id2 + "/cancel", emp1Token, null, 409);

        // 3) Cancel flow (Employee)
        String id3 = call("POST", "/week-off-exchanges", emp2Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Plans changed"
        )).get("id").asText();

        JsonNode cancelled = call("POST", "/week-off-exchanges/" + id3 + "/cancel", emp2Token, null);
        assertEquals("CANCELLED", cancelled.get("status").asText());
        assertFalse(cancelled.get("cancelledAt").isNull());
        request("POST", "/week-off-exchanges/" + id3 + "/cancel", emp2Token, null, 409);
        request("POST", "/week-off-exchanges/" + id3 + "/approve", hrToken, null, 409);

        assertEquals(1, db.queryForObject(
                "select count(*) from hr_audit where entity_type='week_off_exchange' and entity_id=? and action='CANCELLED'",
                Integer.class, UUID.fromString(id3)));

        // 4) Ordinary leave workflow remains completely preserved
        JsonNode ordinaryLeave = call("POST", "/leave-requests", emp2Token, Map.of(
                "type", "CASUAL",
                "startDate", "2026-07-01",
                "endDate", "2026-07-02",
                "reason", "Regular casual leave"
        ));
        assertEquals("PENDING", ordinaryLeave.get("status").asText());
        JsonNode approvedLeave = call("POST", "/leave-requests/" + ordinaryLeave.get("id").asText() + "/approve", hrToken, null);
        assertEquals("APPROVED", approvedLeave.get("status").asText());
    }

    @Test
    void rejectsDuplicateAndConflictingExchangeAndOrdinaryLeaveRequests() throws Exception {
        // Active week-off exchange for emp1: work 2026-06-13, leave 2026-06-19
        String id1 = call("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Initial exchange"
        )).get("id").asText();

        // Exact duplicate -> 409
        request("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Duplicate exchange"
        ), 409);

        // Overlapping work date -> 409
        request("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-22",
                "reason", "Overlapping work date"
        ), 409);

        // Overlapping leave date -> 409
        request("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-14",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Overlapping leave date"
        ), 409);

        // After cancellation, same dates can be re-submitted -> 200
        call("POST", "/week-off-exchanges/" + id1 + "/cancel", emp1Token, null);
        call("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Resubmitted after cancel"
        ));

        // Existing ordinary leave for emp2: 2026-06-18..2026-06-20
        call("POST", "/leave-requests", emp2Token, Map.of(
                "type", "ANNUAL",
                "startDate", "2026-06-18",
                "endDate", "2026-06-20",
                "reason", "Annual vacation"
        ));

        // Exchange whose requestedLeaveDate falls inside ordinary leave -> 409
        request("POST", "/week-off-exchanges", emp2Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Conflicts with ordinary leave"
        ), 409);

        // Exchange whose proposedWorkDate falls inside ordinary leave -> 409
        request("POST", "/week-off-exchanges", emp2Token, Map.of(
                "proposedWorkDate", "2026-06-20",
                "requestedLeaveDate", "2026-06-26",
                "reason", "Work date conflicts with ordinary leave"
        ), 409);
    }

    @Test
    void allowsOnlyOneWinnerOnConcurrentDecisions() throws Exception {
        String id = call("POST", "/week-off-exchanges", emp1Token, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Concurrent review test"
        )).get("id").asText();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<Integer> approveFuture = pool.submit(() -> {
                ready.countDown();
                go.await();
                var req = MockMvcRequestBuilders.post("/api/week-off-exchanges/" + id + "/approve")
                        .header("Authorization", "Bearer " + hrToken)
                        .contentType("application/json")
                        .content("{\"decisionNote\":\"HR approves\"}");
                return mvc.perform(req).andReturn().getResponse().getStatus();
            });
            Future<Integer> rejectFuture = pool.submit(() -> {
                ready.countDown();
                go.await();
                var req = MockMvcRequestBuilders.post("/api/week-off-exchanges/" + id + "/reject")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType("application/json")
                        .content("{\"decisionNote\":\"Admin rejects\"}");
                return mvc.perform(req).andReturn().getResponse().getStatus();
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();

            List<Integer> statuses = new ArrayList<>(List.of(
                    approveFuture.get(10, TimeUnit.SECONDS),
                    rejectFuture.get(10, TimeUnit.SECONDS)));
            Collections.sort(statuses);
            assertEquals(List.of(200, 409), statuses, "Exactly one concurrent decision must succeed and the other must get 409");

            assertEquals(1, db.queryForObject(
                    "select count(*) from hr_approval where entity_type='week_off_exchange' and entity_id=?",
                    Integer.class, UUID.fromString(id)));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void allowsOnlyOneWinnerOnConcurrentOverlappingSubmissions() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Callable<Integer> submitter = () -> {
                ready.countDown();
                go.await();
                var req = MockMvcRequestBuilders.post("/api/week-off-exchanges")
                        .header("Authorization", "Bearer " + emp1Token)
                        .contentType("application/json")
                        .content("{\"proposedWorkDate\":\"2026-06-27\",\"requestedLeaveDate\":\"2026-07-03\",\"reason\":\"Concurrent overlapping submission\"}");
                return mvc.perform(req).andReturn().getResponse().getStatus();
            };
            Future<Integer> f1 = pool.submit(submitter);
            Future<Integer> f2 = pool.submit(submitter);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();

            List<Integer> statuses = new ArrayList<>(List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS)));
            Collections.sort(statuses);
            assertEquals(List.of(200, 409), statuses, "Employee row lock must prevent duplicate concurrent week-off exchange submissions");
            assertEquals(1, db.queryForObject(
                    "select count(*) from hr_week_off_exchange where employee_id=? and proposed_work_date=date '2026-06-27'",
                    Integer.class, emp1Id));
        } finally {
            pool.shutdownNow();
        }
    }
}
