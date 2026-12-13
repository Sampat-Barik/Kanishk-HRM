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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Non-mutating baseline characterization test documenting the current boundary
 * between approved week-off exchanges, attendance sessions, ordinary leave,
 * timesheets, and payroll prior to HR confirmation of credit/verification rules.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:wocreditbase;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.test",
        "hrm.clerk-secret-key=",
        "hrm.zone=Asia/Kolkata"
})
@AutoConfigureMockMvc
@Import(WeekOffExchangeCreditBaselineTest.FixedClockConfig.class)
class WeekOffExchangeCreditBaselineTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String TEST_ISSUER = "https://clerk.test";
    private static final String TEST_KID = "wocredit-rs256-key";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;

    private static KeyPair rsaKeys;
    private String empToken;
    private String hrToken;
    private String adminToken;
    private UUID empId;

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        @Primary
        Clock fixedBaselineClock() {
            return Clock.fixed(ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, IST).toInstant(), ZoneOffset.UTC);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        db.update("delete from hr_payroll");
        db.update("delete from hr_session");
        db.update("delete from hr_sheet");
        db.update("delete from hr_week_off_exchange");
        db.update("delete from hr_leave");
        db.update("delete from hr_approval");
        db.update("delete from hr_audit");
        db.update("delete from hr_employee");
        db.update("delete from hr_user_role");
        db.update("delete from hr_user");

        UUID deptId = db.queryForObject("select id from hr_department limit 1", UUID.class);
        UUID[] adm = seed("clerk_woc_adm", "woc.adm@kanishk.test", "ADMIN", "ADM-WOC", "Admin User", deptId);
        UUID[] hr = seed("clerk_woc_hr", "woc.hr@kanishk.test", "HR", "HR-WOC", "HR User", deptId);
        UUID[] emp = seed("clerk_woc_emp", "woc.emp@kanishk.test", "EMPLOYEE", "EMP-WOC", "Employee User", deptId);
        empId = emp[1];

        adminToken = mintJwt("clerk_woc_adm", "woc.adm@kanishk.test", adm[0]);
        hrToken = mintJwt("clerk_woc_hr", "woc.hr@kanishk.test", hr[0]);
        empToken = mintJwt("clerk_woc_emp", "woc.emp@kanishk.test", emp[0]);
    }

    private UUID[] seed(String clerkId, String email, String role, String code, String name, UUID deptId) {
        UUID userId = UUID.randomUUID();
        UUID employeeId = UUID.randomUUID();
        db.update("insert into hr_user (id,email,password_hash,status,clerk_user_id,display_name) values (?,?,?,?,?,?)",
                userId, email, "CLERK_MANAGED", "ACTIVE", clerkId, name);
        db.update("insert into hr_user_role select ?,id from hr_role where name=?", userId, role);
        db.update("insert into hr_employee (id,user_id,employee_code,full_name,department_id,employment_status,hire_date) values (?,?,?,?,?,?,?)",
                employeeId, userId, code, name, deptId, "ACTIVE", LocalDate.of(2025, 1, 1));
        return new UUID[]{userId, employeeId};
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

    private JsonNode call(String method, String path, String token, Object data) throws Exception {
        var req = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), "/api" + path)
                .header("Authorization", "Bearer " + token);
        if (data != null) req.contentType("application/json").content(json.writeValueAsBytes(data));
        var res = mvc.perform(req).andReturn().getResponse();
        assertEquals(200, res.getStatus(), method + " " + path + " -> " + res.getContentAsString());
        return json.readTree(res.getContentAsString());
    }

    @Test
    void documentsApprovedExchangeDoesNotAutoVerifyCreditLeaveOrAlterPayroll() throws Exception {
        // 1. Employee submits and HR approves a week-off exchange (work 2026-06-13, leave 2026-06-19)
        String exchangeId = call("POST", "/week-off-exchanges", empToken, Map.of(
                "proposedWorkDate", "2026-06-13",
                "requestedLeaveDate", "2026-06-19",
                "reason", "Saturday release coverage"
        )).get("id").asText();
        JsonNode approved = call("POST", "/week-off-exchanges/" + exchangeId + "/approve", hrToken, Map.of(
                "decisionNote", "Approved"
        ));
        assertEquals("APPROVED", approved.get("status").asText());
        assertFalse(approved.get("workCompletionVerified").asBoolean());

        // 2. Employee works an 8-hour closed session on proposedWorkDate (2026-06-13)
        OffsetDateTime start = ZonedDateTime.of(2026, 6, 13, 9, 0, 0, 0, IST).toOffsetDateTime();
        OffsetDateTime end = ZonedDateTime.of(2026, 6, 13, 17, 0, 0, 0, IST).toOffsetDateTime();
        db.update("insert into hr_session (id,employee_id,clock_in_at,clock_out_at,location,status) values (?,?,?,?,?,?)",
                UUID.randomUUID(), empId, start, end, "ONSITE", "CLOSED");

        // 3. Baseline behavior: exchange remains unverified, no hr_leave entitlement is created,
        //    and timesheet/payroll still treats the 2026-06-13 session purely as 8 regular hours.
        JsonNode mine = call("GET", "/week-off-exchanges", empToken, null);
        assertEquals(1, mine.size());
        assertFalse(mine.get(0).get("workCompletionVerified").asBoolean());
        assertEquals(0, db.queryForObject("select count(*) from hr_leave", Integer.class));

        JsonNode sheet = call("POST", "/timesheets", empToken, Map.of(
                "startPeriod", "2026-06-13",
                "endPeriod", "2026-06-13"
        ));
        assertEquals(0, sheet.get("totalRegularHours").decimalValue().compareTo(new java.math.BigDecimal("8.0000")));
        call("POST", "/timesheets/" + sheet.get("id").asText() + "/approve", hrToken, null);

        JsonNode payroll = call("POST", "/payroll-records", adminToken, Map.of(
                "timesheetId", sheet.get("id").asText(),
                "regularRate", 1000,
                "overtimeRate", 1500,
                "deductions", 0,
                "currency", "INR"
        ));
        assertEquals(8000L, payroll.get("grossPay").asLong());
    }
}
