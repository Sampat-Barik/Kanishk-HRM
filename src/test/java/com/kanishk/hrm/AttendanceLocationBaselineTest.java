package com.kanishk.hrm;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Non-mutating baseline characterization tests documenting current attendance,
 * location-switch, timesheet, and report behavior prior to HR policy confirmation
 * for WFH-to-attendance enforcement.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:attbaseline;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.test",
        "hrm.clerk-secret-key=",
        "hrm.zone=Asia/Kolkata"
})
@AutoConfigureMockMvc
class AttendanceLocationBaselineTest {
    private static final String TEST_ISSUER = "https://clerk.test";
    private static final String TEST_KID = "att-baseline-rs256-key";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;

    private static KeyPair rsaKeys;
    private String empToken;
    private UUID empId;

    @BeforeEach
    void setUp() throws Exception {
        db.update("delete from hr_payroll");
        db.update("delete from hr_session");
        db.update("delete from hr_sheet");
        db.update("delete from hr_employee");
        db.update("delete from hr_user_role");
        db.update("delete from hr_user");

        UUID deptId = db.queryForObject("select id from hr_department limit 1", UUID.class);
        UUID userId = UUID.randomUUID();
        empId = UUID.randomUUID();
        db.update("insert into hr_user (id,email,password_hash,status,clerk_user_id,display_name) values (?,?,?,?,?,?)",
                userId, "att.emp@kanishk.test", "CLERK_MANAGED", "ACTIVE", "clerk_att_emp", "Baseline Employee");
        db.update("insert into hr_user_role select ?,id from hr_role where name=?", userId, "EMPLOYEE");
        db.update("insert into hr_employee (id,user_id,employee_code,full_name,department_id,employment_status,hire_date,location) values (?,?,?,?,?,?,?,?)",
                empId, userId, "EMP-ATT1", "Baseline Employee", deptId, "ACTIVE", LocalDate.of(2025, 1, 1), "ONSITE");

        empToken = mintClerkJwt("clerk_att_emp", "att.emp@kanishk.test", userId);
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

    private JsonNode call(String method, String path, Object data) throws Exception {
        var req = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), "/api" + path)
                .header("Authorization", "Bearer " + empToken);
        if (data != null) req.contentType("application/json").content(json.writeValueAsBytes(data));
        var response = mvc.perform(req).andReturn().getResponse();
        assertEquals(200, response.getStatus(), method + " " + path + " -> " + response.getContentAsString());
        return json.readTree(response.getContentAsString());
    }

    @Test
    void documentsCurrentUnrestrictedRemoteClockInAndActiveSessionOverwrite() throws Exception {
        // 1. Baseline: employee can currently clock in ONSITE
        JsonNode openSession = call("POST", "/time-sessions/clock-in", Map.of("location", "ONSITE"));
        String sessionId = openSession.get("id").asText();
        assertEquals("ONSITE", openSession.get("location").asText());
        assertEquals("OPEN", openSession.get("status").asText());

        // 2. Baseline gap: PATCH /me/location currently overwrites the entire OPEN session's location
        //    without checking for WFH approval or preserving the prior ONSITE segment.
        JsonNode locRes = call("PATCH", "/me/location", Map.of("location", "REMOTE"));
        assertEquals("REMOTE", locRes.get("location").asText());

        JsonNode sessions = call("GET", "/time-sessions", null);
        assertEquals(1, sessions.size());
        assertEquals(sessionId, sessions.get(0).get("id").asText());
        assertEquals("REMOTE", sessions.get(0).get("location").asText());

        // 3. Clock out closes the single overwritten session
        JsonNode closed = call("POST", "/time-sessions/" + sessionId + "/clock-out", null);
        assertEquals("CLOSED", closed.get("status").asText());
        assertEquals("REMOTE", closed.get("location").asText());

        // 4. Baseline gap: direct REMOTE clock-in succeeds with no WFH request record
        JsonNode remoteSession = call("POST", "/time-sessions/clock-in", Map.of("location", "REMOTE"));
        assertEquals("REMOTE", remoteSession.get("location").asText());
        call("POST", "/time-sessions/" + remoteSession.get("id").asText() + "/clock-out", null);

        // 5. Baseline: timesheet & report include all closed sessions identically with no WFH linkage
        String today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();
        JsonNode report = call("GET", "/timesheets/report?from=" + today + "&to=" + today, null);
        assertEquals(2, report.get("records").size());
        assertNull(report.get("records").get(0).get("wfhRequestId"));
    }
}
