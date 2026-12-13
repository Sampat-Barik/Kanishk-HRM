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
        "spring.datasource.url=jdbc:h2:mem:wfhreq;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.test",
        "hrm.clerk-secret-key=",
        "hrm.zone=Asia/Kolkata"
})
@AutoConfigureMockMvc
@Import(WfhRequestTest.ControlledClockConfig.class)
class WfhRequestTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String TEST_ISSUER = "https://clerk.test";
    private static final String TEST_KID = "wfh-rs256-key";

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
    private UUID hrUserId;
    private UUID adminUserId;

    @TestConfiguration
    static class ControlledClockConfig {
        @Bean
        @Primary
        MutableClock mutableWfhClock() {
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
        db.update("delete from hr_wfh_request");
        db.update("delete from hr_leave");
        db.update("delete from hr_session");
        db.update("delete from hr_sheet");
        db.update("delete from hr_payroll");
        db.update("delete from hr_approval");
        db.update("delete from hr_audit");
        db.update("delete from hr_employee");
        db.update("delete from hr_user_role");
        db.update("delete from hr_user");

        serverClock.setInstant(ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, IST).toInstant());
        UUID deptId = db.queryForObject("select id from hr_department limit 1", UUID.class);

        UUID[] adm = seed("clerk_wfh_adm", "wfh.adm@kanishk.test", "ADMIN", "ADM-WFH", "Admin Reviewer", deptId);
        UUID[] hr = seed("clerk_wfh_hr", "wfh.hr@kanishk.test", "HR", "HR-WFH", "HR Reviewer", deptId);
        UUID[] e1 = seed("clerk_wfh_e1", "wfh.e1@kanishk.test", "EMPLOYEE", "EMP-WFH1", "Priya Verma", deptId);
        UUID[] e2 = seed("clerk_wfh_e2", "wfh.e2@kanishk.test", "EMPLOYEE", "EMP-WFH2", "Rohan Das", deptId);

        adminUserId = adm[0];
        hrUserId = hr[0];

        adminToken = mintJwt("clerk_wfh_adm", "wfh.adm@kanishk.test", adm[0]);
        hrToken = mintJwt("clerk_wfh_hr", "wfh.hr@kanishk.test", hr[0]);
        emp1Token = mintJwt("clerk_wfh_e1", "wfh.e1@kanishk.test", e1[0]);
        emp2Token = mintJwt("clerk_wfh_e2", "wfh.e2@kanishk.test", e2[0]);
    }

    private UUID[] seed(String clerkId, String email, String role, String code, String name, UUID deptId) {
        UUID userId = UUID.randomUUID();
        UUID empId = UUID.randomUUID();
        db.update("insert into hr_user (id,email,password_hash,status,clerk_user_id,display_name) values (?,?,?,?,?,?)",
                userId, email, "CLERK_MANAGED", "ACTIVE", clerkId, name);
        db.update("insert into hr_user_role select ?,id from hr_role where name=?", userId, role);
        db.update("insert into hr_employee (id,user_id,employee_code,full_name,department_id,employment_status,hire_date) values (?,?,?,?,?,?,?)",
                empId, userId, code, name, deptId, "ACTIVE", LocalDate.of(2025, 1, 1));
        return new UUID[]{userId, empId};
    }

    private String mintJwt(String clerkId, String email, UUID externalId) throws Exception {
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
        claims.put("sub", clerkId);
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
        var res = mvc.perform(req).andReturn().getResponse();
        assertEquals(expected, res.getStatus(),
                method + " " + path + " -> body=" + res.getContentAsString() + " err=" + res.getErrorMessage());
        return res.getContentAsString();
    }

    private JsonNode call(String method, String path, String token, Object data) throws Exception {
        return json.readTree(request(method, path, token, data, 200));
    }

    @Test
    void enforcesPartialDay48HourBoundaryAndAllowsFullDayWithoutUnconfirmedDeadline() throws Exception {
        // Requested partial-day start: 2026-06-10 14:00:00 IST -> exact 48h boundary = 2026-06-08 14:00:00 IST
        Instant exactBoundary = ZonedDateTime.of(2026, 6, 8, 14, 0, 0, 0, IST).toInstant();

        // 1) Just under 48h (47h 59m 59s) -> 400
        serverClock.setInstant(exactBoundary.plusSeconds(1));
        request("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-10",
                "startTime", "14:00",
                "endTime", "18:00",
                "reason", "Home broadband installation"
        ), 400);

        // 2) Exactly 48h (48h 00m 00s) -> 200
        serverClock.setInstant(exactBoundary);
        JsonNode atBoundary = call("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-10",
                "startTime", "14:00",
                "endTime", "18:00",
                "reason", "Exact 48h partial-day request"
        ));
        assertEquals("PENDING", atBoundary.get("status").asText());
        assertEquals("PARTIAL_DAY", atBoundary.get("requestType").asText());
        assertEquals("14:00", atBoundary.get("startTime").asText());
        assertEquals("18:00", atBoundary.get("endTime").asText());
        assertEquals("PROVISIONAL_48H_PARTIAL_START", atBoundary.get("advanceNoticePolicy").asText());
        assertFalse(atBoundary.get("attendanceEnforcementActive").asBoolean());

        // 3) Over 48h (48h 00m 01s) -> 200
        serverClock.setInstant(exactBoundary.minusSeconds(1));
        JsonNode overBoundary = call("POST", "/wfh-requests", emp2Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-10",
                "startTime", "14:00",
                "endTime", "17:30",
                "reason", "Over 48h partial-day request"
        ));
        assertEquals("PENDING", overBoundary.get("status").asText());

        // 4) Full-day WFH does NOT enforce an unconfirmed 48h deadline
        serverClock.setInstant(ZonedDateTime.of(2026, 6, 12, 8, 30, 0, 0, IST).toInstant());
        JsonNode fullDay = call("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-12",
                "reason", "Full-day remote sprint focus"
        ));
        assertEquals("PENDING", fullDay.get("status").asText());
        assertEquals("FULL_DAY", fullDay.get("requestType").asText());
        assertTrue(fullDay.get("startTime").isNull());
        assertTrue(fullDay.get("endTime").isNull());
        assertEquals("UNCONFIRMED_FULL_DAY_DEADLINE", fullDay.get("advanceNoticePolicy").asText());
        assertFalse(fullDay.get("attendanceEnforcementActive").asBoolean());
    }

    @Test
    void rejectsInvalidRangesMissingFieldsAndOverlaps() throws Exception {
        // Invalid endTime <= startTime
        request("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-15",
                "startTime", "14:00",
                "endTime", "14:00",
                "reason", "Zero duration"
        ), 400);

        request("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-15",
                "startTime", "16:00",
                "endTime", "13:00",
                "reason", "Reversed range"
        ), 400);

        // Partial-day missing times
        request("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-15",
                "reason", "Missing times"
        ), 400);

        // Full-day supplying times -> 400
        request("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-15",
                "startTime", "09:00",
                "endTime", "17:00",
                "reason", "Unexpected times on full day"
        ), 400);

        // Blank reason -> 400
        request("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-15",
                "reason", "   "
        ), 400);

        // Valid partial-day 10:00 - 13:00
        String p1 = call("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-15",
                "startTime", "10:00",
                "endTime", "13:00",
                "reason", "Morning WFH"
        )).get("id").asText();

        // Overlapping partial-day 12:00 - 15:00 -> 409
        request("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-15",
                "startTime", "12:00",
                "endTime", "15:00",
                "reason", "Overlapping afternoon WFH"
        ), 409);

        // Adjacent non-overlapping partial-day 13:00 - 16:00 -> 200
        call("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-15",
                "startTime", "13:00",
                "endTime", "16:00",
                "reason", "Adjacent afternoon WFH"
        ));

        // Full-day on same date as existing partial-day -> 409
        request("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-15",
                "reason", "Conflicts with partial day"
        ), 409);

        // Cancel p1 and verify resubmission of 10:00 - 13:00 succeeds
        call("POST", "/wfh-requests/" + p1 + "/cancel", emp1Token, null);
        call("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-15",
                "startTime", "10:00",
                "endTime", "13:00",
                "reason", "Resubmitted after cancel"
        ));

        // Full-day duplicate -> 409; partial-day on full-day date -> 409
        call("POST", "/wfh-requests", emp2Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-18",
                "reason", "Full day remote"
        ));
        request("POST", "/wfh-requests", emp2Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-18",
                "reason", "Duplicate full day"
        ), 409);
        request("POST", "/wfh-requests", emp2Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-18",
                "startTime", "10:00",
                "endTime", "12:00",
                "reason", "Partial on full-day WFH"
        ), 409);

        // Conflict with active ordinary leave -> 409
        call("POST", "/leave-requests", emp2Token, Map.of(
                "type", "CASUAL",
                "startDate", "2026-06-22",
                "endDate", "2026-06-24",
                "reason", "Planned casual leave"
        ));
        request("POST", "/wfh-requests", emp2Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-23",
                "reason", "WFH on leave day"
        ), 409);
    }

    @Test
    void enforcesOwnershipHrAdminPermissionsLifecycleAuditAndConcurrentDecisions() throws Exception {
        request("GET", "/wfh-requests", null, null, 401);

        String id1 = call("POST", "/wfh-requests", emp1Token, Map.of(
                "requestType", "PARTIAL_DAY",
                "workDate", "2026-06-16",
                "startTime", "10:00",
                "endTime", "14:00",
                "reason", "Medical appointment nearby"
        )).get("id").asText();

        // Ownership & RBAC
        assertEquals(1, call("GET", "/wfh-requests", emp1Token, null).size());
        assertEquals(0, call("GET", "/wfh-requests", emp2Token, null).size());
        request("GET", "/wfh-requests/all", emp1Token, null, 403);
        request("POST", "/wfh-requests/" + id1 + "/approve", emp1Token, null, 403);
        request("POST", "/wfh-requests/" + id1 + "/reject", emp2Token, null, 403);
        request("POST", "/wfh-requests/" + id1 + "/cancel", emp2Token, null, 403);
        request("POST", "/wfh-requests/" + id1 + "/cancel", hrToken, null, 403);

        // HR/Admin queue includes employee metadata
        JsonNode all = call("GET", "/wfh-requests/all", hrToken, null);
        assertEquals(1, all.size());
        assertEquals("Priya Verma", all.get(0).get("employee").asText());
        assertEquals("EMP-WFH1", all.get(0).get("employeeCode").asText());

        // HR approves with optional decisionNote
        JsonNode approved = call("POST", "/wfh-requests/" + id1 + "/approve", hrToken, Map.of(
                "decisionNote", "Approved for morning window"
        ));
        assertEquals("APPROVED", approved.get("status").asText());
        assertEquals(hrUserId.toString(), approved.get("reviewerId").asText());
        assertEquals("HR Reviewer", approved.get("reviewerName").asText());
        assertEquals("Approved for morning window", approved.get("decisionNote").asText());
        assertFalse(approved.get("decidedAt").isNull());

        // Repeat decisions & cancel on APPROVED -> 409
        request("POST", "/wfh-requests/" + id1 + "/approve", adminToken, null, 409);
        request("POST", "/wfh-requests/" + id1 + "/reject", hrToken, null, 409);
        request("POST", "/wfh-requests/" + id1 + "/cancel", emp1Token, null, 409);

        // Audit + approval + zero side effects on attendance/leave/payroll
        assertEquals(1, db.queryForObject(
                "select count(*) from hr_approval where entity_type='wfh_request' and entity_id=? and status='APPROVED'",
                Integer.class, UUID.fromString(id1)));
        assertEquals(2, db.queryForObject(
                "select count(*) from hr_audit where entity_type='wfh_request' and entity_id=? and action in ('SUBMITTED','APPROVED')",
                Integer.class, UUID.fromString(id1)));
        assertEquals(0, db.queryForObject("select count(*) from hr_session", Integer.class));
        assertEquals(0, db.queryForObject("select count(*) from hr_leave", Integer.class));
        assertEquals(0, db.queryForObject("select count(*) from hr_sheet", Integer.class));
        assertEquals(0, db.queryForObject("select count(*) from hr_payroll", Integer.class));

        // Reject flow (Admin)
        String id2 = call("POST", "/wfh-requests", emp2Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-19",
                "reason", "Full-day remote request"
        )).get("id").asText();
        JsonNode rejected = call("POST", "/wfh-requests/" + id2 + "/reject", adminToken, Map.of(
                "decisionNote", "Onsite workshop scheduled"
        ));
        assertEquals("REJECTED", rejected.get("status").asText());
        assertEquals(adminUserId.toString(), rejected.get("reviewerId").asText());
        request("POST", "/wfh-requests/" + id2 + "/approve", hrToken, null, 409);

        // Concurrent approve + reject on the same PENDING request -> exactly one 200 and one 409
        String id3 = call("POST", "/wfh-requests", emp2Token, Map.of(
                "requestType", "FULL_DAY",
                "workDate", "2026-06-25",
                "reason", "Concurrency test"
        )).get("id").asText();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<Integer> f1 = pool.submit(() -> {
                ready.countDown();
                go.await();
                var req = MockMvcRequestBuilders.post("/api/wfh-requests/" + id3 + "/approve")
                        .header("Authorization", "Bearer " + hrToken)
                        .contentType("application/json")
                        .content("{\"decisionNote\":\"HR approves\"}");
                return mvc.perform(req).andReturn().getResponse().getStatus();
            });
            Future<Integer> f2 = pool.submit(() -> {
                ready.countDown();
                go.await();
                var req = MockMvcRequestBuilders.post("/api/wfh-requests/" + id3 + "/reject")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType("application/json")
                        .content("{\"decisionNote\":\"Admin rejects\"}");
                return mvc.perform(req).andReturn().getResponse().getStatus();
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            List<Integer> statuses = new ArrayList<>(List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS)));
            Collections.sort(statuses);
            assertEquals(List.of(200, 409), statuses);
            assertEquals(1, db.queryForObject(
                    "select count(*) from hr_approval where entity_type='wfh_request' and entity_id=?",
                    Integer.class, UUID.fromString(id3)));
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
            Future<Integer> f1 = pool.submit(() -> {
                ready.countDown();
                go.await();
                var req = MockMvcRequestBuilders.post("/api/wfh-requests")
                        .header("Authorization", "Bearer " + emp1Token)
                        .contentType("application/json")
                        .content("{\"requestType\":\"PARTIAL_DAY\",\"workDate\":\"2026-06-28\",\"startTime\":\"10:00\",\"endTime\":\"14:00\",\"reason\":\"Concurrent WFH 1\"}");
                return mvc.perform(req).andReturn().getResponse().getStatus();
            });
            Future<Integer> f2 = pool.submit(() -> {
                ready.countDown();
                go.await();
                var req = MockMvcRequestBuilders.post("/api/wfh-requests")
                        .header("Authorization", "Bearer " + emp1Token)
                        .contentType("application/json")
                        .content("{\"requestType\":\"PARTIAL_DAY\",\"workDate\":\"2026-06-28\",\"startTime\":\"12:00\",\"endTime\":\"16:00\",\"reason\":\"Concurrent WFH 2\"}");
                return mvc.perform(req).andReturn().getResponse().getStatus();
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();

            List<Integer> statuses = new ArrayList<>(List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS)));
            Collections.sort(statuses);
            assertEquals(List.of(200, 409), statuses, "Employee row lock must prevent overlapping concurrent WFH submissions");
            assertEquals(1, db.queryForObject(
                    "select count(*) from hr_wfh_request where work_date=date '2026-06-28'",
                    Integer.class));
        } finally {
            pool.shutdownNow();
        }
    }
}
