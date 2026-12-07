package com.kanishk.hrm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kanishk.hrm.analytics.cache.AnalyticsResponseCache;
import com.kanishk.hrm.analytics.dto.AnalyticsErrorResponseDto;
import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.exception.AnalyticsExceptionHandler;
import com.kanishk.hrm.analytics.mapper.ChartResponseBuilder;
import com.kanishk.hrm.analytics.model.AnalyticsScope;
import com.kanishk.hrm.analytics.model.ChartType;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.LocalDate;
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
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:security_hardening;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.hardening.test",
        "hrm.clerk-secret-key="
})
@AutoConfigureMockMvc
class AnalyticsSecurityHardeningTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;
    @Autowired AnalyticsExceptionHandler exceptionHandler;

    private static final String ISSUER = "https://clerk.hardening.test";
    private static final String KID = "hardening-rs256-key";

    private KeyPair rsaKeys;
    private String adminToken;
    private String hrToken;
    private String empToken;
    private String disabledToken;

    private UUID deptEng;
    private UUID emp1Id;
    private UUID emp2Id;
    private UUID emp3Id;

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
        db.update("insert into hr_department (id, name) values (?, ?)", deptEng, "Engineering");

        UUID adminUser = createUser("admin.sec@test.com", "clerk_sec_admin", adminRole, "ACTIVE");
        UUID hrUser = createUser("hr.sec@test.com", "clerk_sec_hr", hrRole, "ACTIVE");
        UUID emp1User = createUser("emp1.sec@test.com", "clerk_sec_emp1", empRole, "ACTIVE");
        UUID emp2User = createUser("emp2.sec@test.com", "clerk_sec_emp2", empRole, "ACTIVE");
        UUID emp3User = createUser("emp3.sec@test.com", "clerk_sec_emp3", empRole, "ACTIVE");
        createUser("disabled.sec@test.com", "clerk_sec_disabled", empRole, "DISABLED");

        createEmployee(adminUser, "ADM-S1", "Admin Sec", deptEng);
        createEmployee(hrUser, "HR-S1", "HR Sec", deptEng);
        emp1Id = createEmployee(emp1User, "EMP-S1", "Alice Sec", deptEng);
        emp2Id = createEmployee(emp2User, "EMP-S2", "Bob Sec", deptEng);
        emp3Id = createEmployee(emp3User, "EMP-S3", "Carol Sec", deptEng);

        long now = Instant.now().getEpochSecond();
        adminToken = signJwt("clerk_sec_admin", "admin.sec@test.com", ISSUER, KID, now, now + 3600, null);
        hrToken = signJwt("clerk_sec_hr", "hr.sec@test.com", ISSUER, KID, now, now + 3600, null);
        empToken = signJwt("clerk_sec_emp1", "emp1.sec@test.com", ISSUER, KID, now, now + 3600, null);
        disabledToken = signJwt("clerk_sec_disabled", "disabled.sec@test.com", ISSUER, KID, now, now + 3600, null);
    }

    @Test
    void enforcesStrictClerkTokenValidationExpirationAndDisabledUserRejection() throws Exception {
        long now = Instant.now().getEpochSecond();

        // 1. Expired JWT -> 401
        String expired = signJwt("clerk_sec_emp1", "emp1.sec@test.com", ISSUER, KID, now - 7200, now - 60, null);
        mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized());

        // 2. Not-yet-valid JWT (nbf in future) -> 401
        String futureNbf = signJwt("clerk_sec_emp1", "emp1.sec@test.com", ISSUER, KID, now, now + 3600, now + 600);
        mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + futureNbf))
                .andExpect(status().isUnauthorized());

        // 3. Wrong issuer -> 401
        String wrongIssuer = signJwt("clerk_sec_emp1", "emp1.sec@test.com", "https://evil.clerk.dev", KID, now, now + 3600, null);
        mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + wrongIssuer))
                .andExpect(status().isUnauthorized());

        // 4. alg:none attack -> 401
        String noneHeader = Base64.getUrlEncoder().withoutPadding().encodeToString(
                json.writeValueAsBytes(Map.of("alg", "none", "typ", "JWT")));
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                json.writeValueAsBytes(Map.of("sub", "clerk_sec_admin", "iss", ISSUER, "iat", now, "exp", now + 3600)));
        mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + noneHeader + "." + payload + "."))
                .andExpect(status().isUnauthorized());

        // 5. Tampered signature -> 401
        String tampered = adminToken.substring(0, adminToken.length() - 4) + "AAAA";
        mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + tampered))
                .andExpect(status().isUnauthorized());

        // 6. Blank kid -> 401
        String blankKid = signJwt("clerk_sec_admin", "admin.sec@test.com", ISSUER, "", now, now + 3600, null);
        mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + blankKid))
                .andExpect(status().isUnauthorized());

        // 7. Oversized Bearer token (> 8192 chars) -> 401
        String giantToken = "a".repeat(9000);
        mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + giantToken))
                .andExpect(status().isUnauthorized());

        // 8. Validly signed JWT for DISABLED user -> 401
        mvc.perform(get("/api/analytics/available-metrics")
                        .header("Authorization", "Bearer " + disabledToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void enforcesRoleScopedMetadataAdminOnlyTelemetryAndStructuredErrors() throws Exception {
        // 1. EMPLOYEE calling /metrics only receives employee-scoped definitions (zero org/dept metrics)
        JsonNode empMetrics = json.readTree(mvc.perform(get("/api/analytics/metrics")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(13, empMetrics.get("count").asInt()); // 12 supported + leave_balance
        for (JsonNode m : empMetrics.get("metrics")) {
            assertEquals("employee", m.get("scope").asText());
        }

        // 2. EMPLOYEE requesting org metric definition -> 403 FORBIDDEN_ANALYTICS_SCOPE
        mvc.perform(get("/api/analytics/metrics/department_payroll_expenditure")
                        .header("Authorization", "Bearer " + empToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("FORBIDDEN_ANALYTICS_SCOPE"));

        // 3. HR & EMPLOYEE blocked from Admin-only health/metrics & cache/invalidate with structured 403 JSON
        for (String nonAdmin : List.of(empToken, hrToken)) {
            mvc.perform(get("/api/analytics/health/metrics")
                            .header("Authorization", "Bearer " + nonAdmin))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.status").value(403))
                    .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

            mvc.perform(post("/api/analytics/cache/invalidate")
                            .header("Authorization", "Bearer " + nonAdmin))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        }

        // 4. ADMIN allowed on health/metrics and cache/invalidate
        mvc.perform(get("/api/analytics/health/metrics")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.monitoring.queryTimeoutSeconds").value(10))
                .andExpect(jsonPath("$.monitoring.maxRows").value(50000))
                .andExpect(jsonPath("$.cache.enabled").value(false));

        mvc.perform(post("/api/analytics/cache/invalidate")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        // 5. Unsupported HTTP method -> 405 METHOD_NOT_ALLOWED structured JSON
        mvc.perform(delete("/api/analytics/generate")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void enforcesRequestSizeLimitsInputBoundsGraphPaginationAndPerformanceBudget() throws Exception {
        // 1. Oversized JSON payload (> 16 KB) rejected with 413 PAYLOAD_TOO_LARGE
        String hugePayload = "{\"metric\":\"monthly_attendance\",\"startDate\":\"" + "x".repeat(17_000) + "\"}";
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + adminToken)
                        .content(hugePayload))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.errorCode").value("PAYLOAD_TOO_LARGE"));

        // 2. Metric length > 100 chars rejected
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + adminToken)
                        .content(json.writeValueAsString(Map.of("metric", "m".repeat(120)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_METRIC_LENGTH"));

        // 3. Too many filters (> 10) rejected
        Map<String, String> tooManyFilters = new LinkedHashMap<>();
        for (int i = 0; i < 11; i++) tooManyFilters.put("f" + i, "val");
        mvc.perform(post("/api/analytics/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + adminToken)
                        .content(json.writeValueAsString(Map.of(
                                "employeeId", emp1Id.toString(),
                                "metric", "monthly_attendance",
                                "filters", tooManyFilters))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("TOO_MANY_FILTERS"));

        // 4. Invalid pagination bounds rejected (size > 500 or page < 0)
        mvc.perform(get("/api/analytics/organization/relationship-graph")
                        .param("size", "501")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_PAGINATION"));

        mvc.perform(get("/api/analytics/organization/hierarchy")
                        .param("page", "-1")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_PAGINATION"));

        // 5. Working graph & hierarchy pagination (5 total employees -> page=0 size=2 returns 2 & truncated=true; page=2 returns 1 & truncated=false)
        JsonNode page0 = json.readTree(mvc.perform(get("/api/analytics/organization/relationship-graph")
                        .param("page", "0")
                        .param("size", "2")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(5, page0.get("metadata").get("extra").get("pagination").get("totalEmployees").asInt());
        assertEquals(2, page0.get("metadata").get("extra").get("pagination").get("returnedEmployees").asInt());
        assertTrue(page0.get("metadata").get("extra").get("pagination").get("truncated").asBoolean());

        JsonNode page2 = json.readTree(mvc.perform(get("/api/analytics/organization/relationship-graph")
                        .param("page", "2")
                        .param("size", "2")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(1, page2.get("metadata").get("extra").get("pagination").get("returnedEmployees").asInt());
        assertFalse(page2.get("metadata").get("extra").get("pagination").get("truncated").asBoolean());

        // 6. Batch comparison (3 employees) & performance latency check (10 calls average < 500ms)
        long startMs = System.currentTimeMillis();
        for (int i = 0; i < 10; i++) {
            mvc.perform(post("/api/analytics/generate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("Authorization", "Bearer " + hrToken)
                            .content(json.writeValueAsString(Map.of(
                                    "employeeIds", List.of(emp1Id.toString(), emp2Id.toString(), emp3Id.toString()),
                                    "metric", "working_hours",
                                    "startDate", "2026-03-01",
                                    "endDate", "2026-03-31"))))
                    .andExpect(status().isOk());
        }
        long elapsed = System.currentTimeMillis() - startMs;
        assertTrue(elapsed < 5000L, "10 batched comparison analytics calls should finish well under 5s, took " + elapsed + "ms");
    }

    @Test
    void sanitizesDatabaseFailureResponsesAndIsolatesPermissionScopedCache() {
        // 1. Database outage (503), timeout (504), SQL error (500), and unexpected error (500) NEVER leak SQL/credentials
        ResponseEntity<AnalyticsErrorResponseDto> outage = exceptionHandler.handleDatabaseUnavailable(
                new DataAccessResourceFailureException("FATAL: password authentication failed for jdbc:postgresql://secret-db.supabase.co:5432/postgres"));
        assertEquals(503, outage.getStatusCodeValue());
        assertEquals("DATABASE_UNAVAILABLE", outage.getBody().getErrorCode());
        assertFalse(outage.getBody().getMessage().contains("secret-db"));
        assertFalse(outage.getBody().getMessage().contains("password"));

        ResponseEntity<AnalyticsErrorResponseDto> timeout = exceptionHandler.handleQueryTimeout(
                new QueryTimeoutException("ERROR: canceling statement due to statement timeout on hr_payroll"));
        assertEquals(504, timeout.getStatusCodeValue());
        assertEquals("QUERY_TIMEOUT", timeout.getBody().getErrorCode());
        assertFalse(timeout.getBody().getMessage().contains("hr_payroll"));

        ResponseEntity<AnalyticsErrorResponseDto> sqlErr = exceptionHandler.handleDataAccessError(
                new InvalidDataAccessResourceUsageException("ERROR: column password_hash does not exist in hr_user"));
        assertEquals(500, sqlErr.getStatusCodeValue());
        assertEquals("ANALYTICS_DATA_ERROR", sqlErr.getBody().getErrorCode());
        assertFalse(sqlErr.getBody().getMessage().contains("password_hash"));

        ResponseEntity<AnalyticsErrorResponseDto> generic = exceptionHandler.handleUnexpectedException(
                new RuntimeException("Internal secret pointer 0xDEADBEEF"));
        assertEquals(500, generic.getStatusCodeValue());
        assertEquals("INTERNAL_ANALYTICS_ERROR", generic.getBody().getErrorCode());
        assertFalse(generic.getBody().getMessage().contains("DEADBEEF"));

        // 2. Permission-scoped cache: distinct keys per role & employee principal, LRU bounded, invalidatable
        AnalyticsResponseCache cache = new AnalyticsResponseCache(30, 10);
        assertTrue(cache.isEnabled());

        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        ChartResponseDto respA = ChartResponseBuilder.of(ChartType.BAR).title("Alice").build();
        ChartResponseDto respB = ChartResponseBuilder.of(ChartType.BAR).title("Bob").build();
        ChartResponseDto respHr = ChartResponseBuilder.of(ChartType.BAR).title("HR View").build();

        String keyA = AnalyticsResponseCache.buildKey("EMPLOYEE", userA, AnalyticsScope.EMPLOYEE,
                "monthly_attendance", emp1Id, null, null, "2026-03-01", "2026-03-31", "month", "bar", Map.of(), 0, 250);
        String keyB = AnalyticsResponseCache.buildKey("EMPLOYEE", userB, AnalyticsScope.EMPLOYEE,
                "monthly_attendance", emp1Id, null, null, "2026-03-01", "2026-03-31", "month", "bar", Map.of(), 0, 250);
        String keyHr = AnalyticsResponseCache.buildKey("HR", UUID.randomUUID(), AnalyticsScope.EMPLOYEE,
                "monthly_attendance", emp1Id, null, null, "2026-03-01", "2026-03-31", "month", "bar", Map.of(), 0, 250);

        assertNotEquals(keyA, keyB);
        assertNotEquals(keyA, keyHr);

        cache.put(keyA, AnalyticsScope.EMPLOYEE, userA, respA);
        cache.put(keyB, AnalyticsScope.EMPLOYEE, userB, respB);
        cache.put(keyHr, AnalyticsScope.EMPLOYEE, null, respHr);

        assertEquals("Alice", cache.get(keyA).orElseThrow().getTitle());
        assertEquals("Bob", cache.get(keyB).orElseThrow().getTitle());
        assertEquals("HR View", cache.get(keyHr).orElseThrow().getTitle());

        // Principal-scoped invalidation evicts ONLY userA
        assertEquals(1, cache.invalidatePrincipal(userA));
        assertTrue(cache.get(keyA).isEmpty());
        assertTrue(cache.get(keyB).isPresent());

        // Global invalidation clears all remaining entries
        assertEquals(2, cache.invalidateAll());
        assertEquals(0, cache.stats().get("currentEntries"));
    }

    private UUID roleId(String name) {
        var existing = db.query("select id from hr_role where name=?", (rs, i) -> rs.getObject(1, UUID.class), name);
        if (!existing.isEmpty()) return existing.get(0);
        UUID id = UUID.randomUUID();
        db.update("insert into hr_role (id, name) values (?, ?)", id, name);
        return id;
    }

    private UUID createUser(String email, String clerkId, UUID roleId, String status) {
        UUID id = UUID.randomUUID();
        db.update("insert into hr_user (id, email, password_hash, status, clerk_user_id, display_name) values (?, ?, 'CLERK_MANAGED', ?, ?, ?)",
                id, email, status, clerkId, email);
        db.update("insert into hr_user_role (user_id, role_id) values (?, ?)", id, roleId);
        return id;
    }

    private UUID createEmployee(UUID userId, String code, String name, UUID deptId) {
        UUID id = UUID.randomUUID();
        db.update("insert into hr_employee (id, user_id, employee_code, full_name, department_id, employment_status, hire_date, position, location)"
                + " values (?, ?, ?, ?, ?, 'ACTIVE', ?, 'Engineer', 'REMOTE')",
                id, userId, code, name, deptId, LocalDate.of(2026, 1, 1));
        return id;
    }

    private String signJwt(String sub, String email, String iss, String kid, long iat, long exp, Long nbf) throws Exception {
        String header = Base64.getUrlEncoder().withoutPadding().encodeToString(
                json.writeValueAsBytes(Map.of("alg", "RS256", "typ", "JWT", "kid", kid)));
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", sub);
        claims.put("email", email);
        claims.put("iss", iss);
        claims.put("iat", iat);
        claims.put("exp", exp);
        if (nbf != null) claims.put("nbf", nbf);
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(claims));
        String input = header + "." + payload;
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(rsaKeys.getPrivate());
        sig.update(input.getBytes(StandardCharsets.US_ASCII));
        String encodedSig = Base64.getUrlEncoder().withoutPadding().encodeToString(sig.sign());
        return input + "." + encodedSig;
    }
}
