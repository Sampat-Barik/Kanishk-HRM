package com.kanishk.hrm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kanishk.hrm.analytics.dto.AnalyticsQueryRequestDto;
import com.kanishk.hrm.analytics.dto.ChartResponseDto;
import com.kanishk.hrm.analytics.dto.GraphEdgeDto;
import com.kanishk.hrm.analytics.dto.GraphNodeDto;
import com.kanishk.hrm.analytics.dto.HierarchyNodeDto;
import com.kanishk.hrm.analytics.dto.ScatterPointDto;
import com.kanishk.hrm.analytics.exception.AnalyticsException;
import com.kanishk.hrm.analytics.mapper.ChartResponseBuilder;
import com.kanishk.hrm.analytics.model.AggregationInterval;
import com.kanishk.hrm.analytics.model.ChartType;
import com.kanishk.hrm.analytics.model.MetricDefinition;
import com.kanishk.hrm.analytics.registry.MetricRegistry;
import com.kanishk.hrm.analytics.service.AnalyticsCatalogService;
import com.kanishk.hrm.analytics.utils.PeriodBucketingUtils;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator;
import com.kanishk.hrm.analytics.validator.AnalyticsRequestValidator.ValidatedAnalyticsQuery;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:analytics_foundation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.foundation.test",
        "hrm.clerk-secret-key="
})
@AutoConfigureMockMvc
class AnalyticsFoundationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;
    @Autowired MetricRegistry metricRegistry;
    @Autowired AnalyticsRequestValidator validator;
    @Autowired AnalyticsCatalogService catalogService;

    private static final String ISSUER = "https://clerk.foundation.test";
    private static final String KID = "foundation-rs256-key";

    private KeyPair rsaKeys;
    private String hrToken;

    @BeforeEach
    void setup() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        rsaKeys = gen.generateKeyPair();
        jwtVerifier.registerKey(KID, rsaKeys.getPublic());

        db.update("delete from hr_user_role");
        db.update("delete from hr_user");

        UUID hrRole = roleId("HR");
        UUID hrUserId = UUID.randomUUID();
        db.update("insert into hr_user (id, email, password_hash, status, clerk_user_id, display_name) values (?, ?, 'CLERK_MANAGED', 'ACTIVE', ?, ?)",
                hrUserId, "hr.foundation@test.com", "user_foundation_hr", "Foundation HR");
        db.update("insert into hr_user_role (user_id, role_id) values (?, ?)", hrUserId, hrRole);

        hrToken = signJwt("user_foundation_hr", "hr.foundation@test.com");
    }

    @Test
    void supportsAllEightChartTypesAndFiveAggregationIntervals() {
        assertEquals(8, ChartType.values().length);
        assertEquals(ChartType.BAR, ChartType.fromWireValue("bar"));
        assertEquals(ChartType.LINE, ChartType.fromWireValue("line"));
        assertEquals(ChartType.PIE, ChartType.fromWireValue("pie"));
        assertEquals(ChartType.DOUGHNUT, ChartType.fromWireValue("doughnut"));
        assertEquals(ChartType.STACKED_BAR, ChartType.fromWireValue("stacked-bar"));
        assertEquals(ChartType.SCATTER, ChartType.fromWireValue("SCATTER"));
        assertEquals(ChartType.HIERARCHY_TREE, ChartType.fromWireValue("hierarchy_tree"));
        assertEquals(ChartType.NODE_EDGE_GRAPH, ChartType.fromWireValue("node_edge_graph"));

        assertTrue(ChartType.HIERARCHY_TREE.isStructuralGraph());
        assertTrue(ChartType.NODE_EDGE_GRAPH.isStructuralGraph());
        assertFalse(ChartType.STACKED_BAR.isStructuralGraph());

        AnalyticsException badChart = assertThrows(AnalyticsException.class, () -> ChartType.fromWireValue("radar_3d"));
        assertEquals("INVALID_CHART_TYPE", badChart.getCode());

        assertEquals(5, AggregationInterval.values().length);
        assertEquals(AggregationInterval.MONTH, AggregationInterval.fromWireValue(null, AggregationInterval.MONTH));
        assertEquals(AggregationInterval.DAY, AggregationInterval.fromWireValue("day", AggregationInterval.MONTH));
        assertEquals(AggregationInterval.WEEK, AggregationInterval.fromWireValue("week", AggregationInterval.MONTH));
        assertEquals(AggregationInterval.QUARTER, AggregationInterval.fromWireValue("quarter", AggregationInterval.MONTH));
        assertEquals(AggregationInterval.YEAR, AggregationInterval.fromWireValue("year", AggregationInterval.MONTH));

        AnalyticsException badInterval = assertThrows(AnalyticsException.class,
                () -> AggregationInterval.fromWireValue("decade", AggregationInterval.MONTH));
        assertEquals("INVALID_INTERVAL", badInterval.getCode());

        List<String> dayBuckets = PeriodBucketingUtils.generateBucketKeys(
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 3), AggregationInterval.DAY);
        assertEquals(List.of("2026-03-01", "2026-03-02", "2026-03-03"), dayBuckets);

        List<String> weekBuckets = PeriodBucketingUtils.generateBucketKeys(
                LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 15), AggregationInterval.WEEK);
        assertEquals(2, weekBuckets.size());
    }

    @Test
    void metricRegistryBlocksArbitraryQueriesAndValidatesCompatibility() {
        assertEquals(25, metricRegistry.listAll().size());
        assertTrue(metricRegistry.isRegistered("monthly_attendance"));
        assertTrue(metricRegistry.isRegistered("attendance_history"));
        assertTrue(metricRegistry.isRegistered("leave_balance"));
        assertTrue(metricRegistry.isRegistered("workforce_growth"));
        assertTrue(metricRegistry.isRegistered("department_attendance"));
        assertTrue(metricRegistry.isRegistered("department_performance"));
        assertTrue(metricRegistry.isRegistered("manager_subordinate_relationships"));
        assertFalse(metricRegistry.requireMetric("leave_balance").isSchemaSupported());
        assertFalse(metricRegistry.requireMetric("manager_subordinate_relationships").isSchemaSupported());
        assertTrue(metricRegistry.requireMetric("monthly_attendance").isSchemaSupported());
        assertTrue(metricRegistry.isRegistered("organization_hierarchy"));
        assertTrue(metricRegistry.isRegistered("employee_relationship_graph"));
        assertFalse(metricRegistry.isRegistered("SELECT * FROM hr_payroll"));

        AnalyticsException injection = assertThrows(AnalyticsException.class,
                () -> metricRegistry.requireMetric("hr_payroll; DROP TABLE hr_user--"));
        assertEquals("UNREGISTERED_METRIC", injection.getCode());

        MetricDefinition hierarchyMetric = metricRegistry.requireMetric("organization_hierarchy");
        assertEquals(ChartType.HIERARCHY_TREE, metricRegistry.resolveAndValidateChartType(hierarchyMetric, null));
        assertEquals(ChartType.NODE_EDGE_GRAPH, metricRegistry.resolveAndValidateChartType(hierarchyMetric, "node_edge_graph"));

        AnalyticsException incompatible = assertThrows(AnalyticsException.class,
                () -> metricRegistry.resolveAndValidateChartType(hierarchyMetric, "pie"));
        assertEquals("INCOMPATIBLE_CHART_TYPE", incompatible.getCode());

        MetricDefinition salaryMetric = metricRegistry.requireMetric("salary_progression");
        AnalyticsException badInterval = assertThrows(AnalyticsException.class,
                () -> metricRegistry.resolveAndValidateInterval(salaryMetric, "day"));
        assertEquals("UNSUPPORTED_INTERVAL", badInterval.getCode());
    }

    @Test
    void chartResponseBuilderConstructsAllEightStandardizedChartContracts() throws Exception {
        LocalDate start = LocalDate.of(2026, 1, 1);
        LocalDate end = LocalDate.of(2026, 3, 31);
        UUID empId = UUID.randomUUID();
        UUID deptId = UUID.randomUUID();

        // 1-4. Bar, Line, Pie, Doughnut
        for (ChartType type : List.of(ChartType.BAR, ChartType.LINE, ChartType.PIE, ChartType.DOUGHNUT)) {
            ChartResponseDto dto = ChartResponseBuilder.of(type)
                    .employeeId(empId)
                    .metric("monthly_attendance")
                    .title("Attendance (" + type.getWireValue() + ")")
                    .unit("days")
                    .labels(List.of("Jan 2026", "Feb 2026"))
                    .addDataset("Days Present", List.of(20, 19))
                    .dateRange(start, end)
                    .interval(AggregationInterval.MONTH)
                    .recordCount(39)
                    .build();
            JsonNode node = json.valueToTree(dto);
            assertTrue(node.get("success").asBoolean());
            assertEquals(type.getWireValue(), node.get("chartType").asText());
            assertEquals("days", node.get("unit").asText());
            assertEquals("2026-01-01", node.get("metadata").get("startDate").asText());
            assertEquals("2026-03-31", node.get("metadata").get("endDate").asText());
            assertEquals("Supabase", node.get("metadata").get("source").asText());
            assertFalse(node.get("metadata").get("generatedAt").asText().isBlank());
        }

        // 5. Stacked Bar
        ChartResponseDto stacked = ChartResponseBuilder.of(ChartType.STACKED_BAR)
                .departmentId(deptId)
                .metric("monthly_attendance")
                .title("Stacked Attendance Breakdown")
                .unit("days")
                .labels(List.of("Jan 2026", "Feb 2026"))
                .addStackedDataset("Present", "attendance", List.of(20, 18))
                .addStackedDataset("Leave", "attendance", List.of(1, 2))
                .dateRange(start, end)
                .interval(AggregationInterval.MONTH)
                .build();
        JsonNode stackedJson = json.valueToTree(stacked);
        assertEquals("stacked_bar", stackedJson.get("chartType").asText());
        assertEquals("attendance", stackedJson.get("datasets").get(0).get("stack").asText());
        assertEquals("days", stackedJson.get("datasets").get(0).get("unit").asText());

        // 6. Scatter Plot
        ChartResponseDto scatter = ChartResponseBuilder.of(ChartType.SCATTER)
                .metric("monthly_working_hours")
                .title("Hours vs Goal Progress")
                .unit("hours")
                .addScatterDataset("Engineering", List.of(
                        new ScatterPointDto(160.5, 92, "Alice", Map.of("role", "Engineer")),
                        new ScatterPointDto(148.0, 85, "Bob")
                ))
                .dateRange(start, end)
                .interval(AggregationInterval.MONTH)
                .build();
        JsonNode scatterJson = json.valueToTree(scatter);
        assertEquals("scatter", scatterJson.get("chartType").asText());
        assertEquals(160.5, scatterJson.get("datasets").get(0).get("points").get(0).get("x").asDouble(), 0.01);
        assertEquals("Alice", scatterJson.get("datasets").get(0).get("points").get(0).get("label").asText());

        // 7. Hierarchy Tree
        HierarchyNodeDto root = new HierarchyNodeDto(
                "org-root", "Kanishk Services", "ORGANIZATION", 25,
                Map.of("active", true),
                List.of(new HierarchyNodeDto("dept-eng", "Engineering", "DEPARTMENT", 12, null, List.of())));
        ChartResponseDto tree = ChartResponseBuilder.forMetric(metricRegistry.requireMetric("organization_hierarchy"))
                .hierarchy(root)
                .dateRange(start, end)
                .interval(AggregationInterval.MONTH)
                .build();
        JsonNode treeJson = json.valueToTree(tree);
        assertEquals("hierarchy_tree", treeJson.get("chartType").asText());
        assertEquals("org-root", treeJson.get("hierarchy").get("id").asText());
        assertEquals("Engineering", treeJson.get("hierarchy").get("children").get(0).get("label").asText());

        // Missing hierarchy root must fail fast
        AnalyticsException missingRoot = assertThrows(AnalyticsException.class, () ->
                ChartResponseBuilder.of(ChartType.HIERARCHY_TREE).title("Broken Tree").build());
        assertEquals("MISSING_HIERARCHY_ROOT", missingRoot.getCode());

        // 8. Node-Edge Relationship Graph
        ChartResponseDto graph = ChartResponseBuilder.forMetric(metricRegistry.requireMetric("employee_relationship_graph"))
                .addNode(new GraphNodeDto("emp-1", "Alice", "EMPLOYEE", "Engineering", Map.of("status", "ACTIVE")))
                .addNode(new GraphNodeDto("dept-1", "Engineering", "DEPARTMENT", "Core", null))
                .addEdge(new GraphEdgeDto("emp-1", "dept-1", "MEMBER_OF", 1, "Assigned"))
                .dateRange(start, end)
                .interval(AggregationInterval.MONTH)
                .build();
        JsonNode graphJson = json.valueToTree(graph);
        assertEquals("node_edge_graph", graphJson.get("chartType").asText());
        assertEquals(2, graphJson.get("nodes").size());
        assertEquals("MEMBER_OF", graphJson.get("edges").get(0).get("relation").asText());
    }

    @Test
    void validatorEnforcesDateRangeRegistryAndPaginationGuardrails() {
        AnalyticsQueryRequestDto validReq = new AnalyticsQueryRequestDto();
        validReq.setMetric("monthly_working_hours");
        validReq.setChartType("scatter");
        validReq.setInterval("week");
        validReq.setStartDate("2026-01-01");
        validReq.setEndDate("2026-03-31");
        validReq.setPage(0);
        validReq.setSize(50);

        ValidatedAnalyticsQuery validated = catalogService.validateQuery(validReq);
        assertEquals("monthly_working_hours", validated.getMetric().getCode());
        assertEquals(ChartType.SCATTER, validated.getChartType());
        assertEquals(AggregationInterval.WEEK, validated.getInterval());
        assertEquals(LocalDate.of(2026, 1, 1), validated.getDateRange().getStartDate());
        assertEquals(50, validated.getSize());

        // Date range > 5 years rejected
        AnalyticsQueryRequestDto tooWide = new AnalyticsQueryRequestDto();
        tooWide.setMetric("monthly_attendance");
        tooWide.setStartDate("2020-01-01");
        tooWide.setEndDate("2026-06-01");
        AnalyticsException wideEx = assertThrows(AnalyticsException.class, () -> catalogService.validateQuery(tooWide));
        assertEquals("DATE_RANGE_TOO_LARGE", wideEx.getCode());

        // Malformed date rejected
        AnalyticsQueryRequestDto badDate = new AnalyticsQueryRequestDto();
        badDate.setMetric("monthly_attendance");
        badDate.setStartDate("01-03-2026");
        AnalyticsException dateEx = assertThrows(AnalyticsException.class, () -> catalogService.validateQuery(badDate));
        assertEquals("INVALID_DATE", dateEx.getCode());

        // Pagination bounds rejected
        AnalyticsQueryRequestDto badSize = new AnalyticsQueryRequestDto();
        badSize.setMetric("monthly_attendance");
        badSize.setSize(1000);
        AnalyticsException sizeEx = assertThrows(AnalyticsException.class, () -> catalogService.validateQuery(badSize));
        assertEquals("INVALID_PAGINATION", sizeEx.getCode());
    }

    @Test
    void discoveryEndpointsEnforceAuthAndExposeValidatedRegistry() throws Exception {
        // Unauthenticated requests must be rejected with 401 by existing Clerk Security filter
        mvc.perform(get("/api/analytics/capabilities"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/analytics/metrics"))
                .andExpect(status().isUnauthorized());

        // Authenticated capabilities endpoint returns all 8 chart types & 5 intervals
        mvc.perform(get("/api/analytics/capabilities")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.metricCount").value(25))
                .andExpect(jsonPath("$.dataSource").value("Supabase"))
                .andExpect(jsonPath("$.chartTypes.length()").value(8))
                .andExpect(jsonPath("$.intervals.length()").value(5))
                .andExpect(jsonPath("$.scopes.length()").value(4));

        // Authenticated metrics list & filters
        mvc.perform(get("/api/analytics/metrics")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.count").value(25));

        mvc.perform(get("/api/analytics/metrics")
                        .param("scope", "organization")
                        .param("chartType", "hierarchy_tree")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(3));

        // Registered metric detail vs unregistered arbitrary metric
        mvc.perform(get("/api/analytics/metrics/monthly_attendance")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metric.code").value("monthly_attendance"))
                .andExpect(jsonPath("$.metric.unit").value("days"))
                .andExpect(jsonPath("$.metric.defaultChartType").value("bar"));

        mvc.perform(get("/api/analytics/metrics/arbitrary_sql_metric")
                        .header("Authorization", "Bearer " + hrToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errorCode").value("UNREGISTERED_METRIC"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    private UUID roleId(String name) {
        var existing = db.query("select id from hr_role where name=?", (rs, i) -> rs.getObject(1, UUID.class), name);
        if (!existing.isEmpty()) return existing.get(0);
        UUID id = UUID.randomUUID();
        db.update("insert into hr_role (id, name) values (?, ?)", id, name);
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
