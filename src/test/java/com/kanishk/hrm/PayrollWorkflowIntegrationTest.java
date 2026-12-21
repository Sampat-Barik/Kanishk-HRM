package com.kanishk.hrm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:payroll_int;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=always",
        "hrm.clerk-issuer=https://clerk.test",
        "hrm.clerk-secret-key="
})
@AutoConfigureMockMvc
class PayrollWorkflowIntegrationTest {

    private static final String TEST_ISSUER = "https://clerk.test";
    private static final String TEST_KID = "payroll-rs256-key";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Security.ClerkJwtVerifier jwtVerifier;

    private static KeyPair rsaKeys;
    private String hrAdminToken, managerToken, emp1Token, emp2Token;
    private UUID mgrEmpId, emp1Id, emp2Id;

    @BeforeEach
    void setUp() throws Exception {
        db.update("delete from hr_payslip_snapshot");
        db.update("delete from hr_payroll_line_item");
        db.update("delete from hr_payroll_run_item");
        db.update("delete from hr_payroll_period");
        db.update("delete from hr_salary_structure");
        db.update("delete from hr_employee_payroll_profile");
        db.update("delete from hr_manager_assignment");
        db.update("delete from hr_payroll_rule");
        db.update("delete from hr_approval");
        db.update("delete from hr_audit");
        db.update("delete from hr_employee");
        db.update("delete from hr_user_role");
        db.update("delete from hr_user");

        UUID deptId = db.queryForObject("select id from hr_department limit 1", UUID.class);
        UUID[] adm = seed("clerk_pr_adm", "pr.adm@example.test", "ADMIN", "ADM-PR1", "Admin One", deptId);
        UUID[] mgr = seed("clerk_pr_mgr", "pr.mgr@example.test", "MANAGER", "MGR-PR1", "Manager One", deptId);
        UUID[] e1 = seed("clerk_pr_e1", "pr.e1@example.test", "EMPLOYEE", "EMP-PR1", "Alice Fictional", deptId);
        UUID[] e2 = seed("clerk_pr_e2", "pr.e2@example.test", "EMPLOYEE", "EMP-PR2", "Bob Fictional", deptId);

        mgrEmpId = mgr[1];
        emp1Id = e1[1];
        emp2Id = e2[1];

        hrAdminToken = mintJwt("clerk_pr_adm", "pr.adm@example.test", adm[0]);
        managerToken = mintJwt("clerk_pr_mgr", "pr.mgr@example.test", mgr[0]);
        emp1Token = mintJwt("clerk_pr_e1", "pr.e1@example.test", e1[0]);
        emp2Token = mintJwt("clerk_pr_e2", "pr.e2@example.test", e2[0]);
    }

    private UUID[] seed(String clerkId, String email, String role, String code, String name, UUID deptId) {
        UUID userId = UUID.randomUUID();
        UUID empId = UUID.randomUUID();
        db.update("insert into hr_user (id,email,password_hash,status,clerk_user_id,display_name) values (?,?,?,?,?,?)",
                userId, email, "CLERK_MANAGED", "ACTIVE", clerkId, name);
        db.update("insert into hr_user_role select ?,id from hr_role where name=?", userId, role);
        db.update("insert into hr_employee (id,user_id,employee_code,full_name,department_id,employment_status,hire_date,position) values (?,?,?,?,?,?,?,?)",
                empId, userId, code, name, deptId, "ACTIVE", LocalDate.of(2025, 2, 1), "Engineer");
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

    private MockHttpServletResponse req(String method, String path, String token, Object body, int expected) throws Exception {
        var builder = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), "/api/payroll" + path);
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.contentType("application/json").content(json.writeValueAsBytes(body));
        MockHttpServletResponse res = mvc.perform(builder).andReturn().getResponse();
        assertEquals(expected, res.getStatus(), method + " " + path + " body=" + res.getContentAsString());
        return res;
    }

    private JsonNode jsonCall(String method, String path, String token, Object body) throws Exception {
        return json.readTree(req(method, path, token, body, 200).getContentAsString());
    }

    @Test
    void enforcesWorkflowImmutabilityManagerScopeEmployeeIsolationAndPdfAuth() throws Exception {
        // 1. HR sets fictional masked payroll profile & effective-dated salary structure
        JsonNode prof = jsonCall("PUT", "/profiles/" + emp1Id, hrAdminToken, Map.of(
                "workLocation", "Hyderabad, India",
                "panNumber", "ABCDE1234F",
                "uanNumber", "100000001234",
                "pfNumber", "NA",
                "bankName", "Example Bank",
                "ifscCode", "EXMP0001234",
                "accountNumber", "00000000001234"
        ));
        assertEquals("ABXXXXXX4F", prof.get("panNumberMasked").asText());
        assertEquals("XXXXXXXXXX1234", prof.get("accountNumberMasked").asText());
        assertFalse(prof.has("accountNumber"));

        jsonCall("POST", "/salary-structures", hrAdminToken, Map.of(
                "employeeId", emp1Id.toString(),
                "effectiveFrom", "2026-01-01",
                "annualCtcPaise", 60_000_000L,
                "pfEligible", true,
                "ptApplicable", true,
                "defaultTdsPaise", 100_000L
        ));
        jsonCall("POST", "/salary-structures", hrAdminToken, Map.of(
                "employeeId", emp2Id.toString(),
                "effectiveFrom", "2026-01-01",
                "annualCtcPaise", 48_000_000L,
                "pfEligible", false,
                "ptApplicable", true,
                "defaultTdsPaise", 0L
        ));

        // Assign ONLY emp1 to manager
        jsonCall("POST", "/manager-assignments", hrAdminToken, Map.of(
                "managerEmployeeId", mgrEmpId.toString(),
                "employeeId", emp1Id.toString(),
                "canReviewPayroll", true
        ));

        // 2. Create period & calculate both employees; verify duplicate active record is blocked (409)
        JsonNode period = jsonCall("POST", "/periods", hrAdminToken, Map.of("payYear", 2026, "payMonth", 11, "standardDays", 30));
        String periodId = period.get("id").asText();

        JsonNode item1 = jsonCall("POST", "/items/calculate", hrAdminToken, Map.of(
                "periodId", periodId, "employeeId", emp1Id.toString(),
                "paidDays", 30, "overtimeHours", 0, "bonusPaise", 50_000L, "reimbursementPaise", 100_000L
        ));
        String item1Id = item1.get("id").asText();
        assertEquals("DRAFT", item1.get("status").asText());

        req("POST", "/items/calculate", hrAdminToken, Map.of(
                "periodId", periodId, "employeeId", emp1Id.toString(), "paidDays", 30
        ), 409);

        JsonNode item2 = jsonCall("POST", "/items/calculate", hrAdminToken, Map.of(
                "periodId", periodId, "employeeId", emp2Id.toString(), "paidDays", 30
        ));
        String item2Id = item2.get("id").asText();

        // 3. Manager sees ONLY emp1, NO sensitive identifiers, can review emp1, CANNOT review emp2 / approve / publish
        JsonNode mgrList = jsonCall("GET", "/items?periodId=" + periodId, managerToken, null);
        assertEquals(1, mgrList.get("items").size());
        JsonNode mgrRow = mgrList.get("items").get(0);
        assertEquals(emp1Id.toString(), mgrRow.get("employeeId").asText());
        assertFalse(mgrRow.has("panNumberMasked"));
        assertFalse(mgrRow.has("accountNumberMasked"));
        assertFalse(mgrRow.has("annualCtcPaise"));
        assertFalse(mgrRow.has("employerPfPaise"));

        req("GET", "/items/" + item2Id, managerToken, null, 403);
        req("POST", "/items/" + item2Id + "/manager-review", managerToken, Map.of("note", "Nope"), 403);
        req("POST", "/items/" + item1Id + "/approve", managerToken, null, 403);
        req("POST", "/items/" + item1Id + "/publish", managerToken, null, 403);
        JsonNode reviewed = jsonCall("POST", "/items/" + item1Id + "/manager-review", managerToken, Map.of("note", "Checked"));
        assertEquals("PENDING_REVIEW", reviewed.get("status").asText());

        // 4. Unpublished payslip is strictly denied for employees
        assertEquals(0, jsonCall("GET", "/my-payslips", emp1Token, null).size());
        req("GET", "/payslips/" + item1Id, emp1Token, null, 403);
        req("GET", "/payslips/" + item1Id + "/pdf", emp1Token, null, 403);
        req("GET", "/items", emp1Token, null, 403);
        req("GET", "/rules", emp1Token, null, 403);

        // 5. HR approves & publishes emp1 only
        req("POST", "/items/" + item1Id + "/publish", hrAdminToken, null, 409); // must approve first
        jsonCall("POST", "/items/" + item1Id + "/approve", hrAdminToken, Map.of("note", "Approved"));
        JsonNode snap1 = jsonCall("POST", "/items/" + item1Id + "/publish", hrAdminToken, null);
        String snap1Id = snap1.get("id").asText();
        req("POST", "/items/" + item1Id + "/publish", hrAdminToken, null, 409); // idempotent conflict

        // 6. Employee 1 CAN view and download own published PDF; Employee 2 is DENIED (403)
        assertEquals(1, jsonCall("GET", "/my-payslips", emp1Token, null).size());
        assertEquals(0, jsonCall("GET", "/my-payslips", emp2Token, null).size());
        req("GET", "/payslips/" + snap1Id, emp2Token, null, 403);
        req("GET", "/payslips/" + snap1Id + "/pdf", emp2Token, null, 403);

        MockHttpServletResponse pdfRes = req("GET", "/payslips/" + snap1Id + "/pdf", emp1Token, null, 200);
        assertEquals("application/pdf", pdfRes.getContentType());
        assertTrue(pdfRes.getHeader("Cache-Control").contains("no-store"));
        assertTrue(new String(pdfRes.getContentAsByteArray(), StandardCharsets.ISO_8859_1).startsWith("%PDF-1.4"));

        // 7. Historical snapshot immutability: mutating employee profile does NOT alter published payslip
        db.update("update hr_employee set full_name='Alice Renamed', position='Staff Engineer' where id=?", emp1Id);
        JsonNode fetchedSnap = jsonCall("GET", "/payslips/" + snap1Id, emp1Token, null);
        assertEquals("Alice Fictional", fetchedSnap.get("employeeName").asText());
        assertEquals("Engineer", fetchedSnap.get("designation").asText());

        // 8. Controlled revision supersedes R1 and creates R2 in DRAFT
        JsonNode rev2 = jsonCall("POST", "/items/" + item1Id + "/revise", hrAdminToken, Map.of(
                "revisionReason", "Adjusted bonus", "paidDays", 30, "bonusPaise", 100_000L
        ));
        assertEquals(2, rev2.get("revisionNumber").asInt());
        assertEquals("DRAFT", rev2.get("status").asText());
        assertEquals("SUPERSEDED", db.queryForObject("select status from hr_payroll_run_item where id=?", String.class, UUID.fromString(item1Id)));
    }

    @Test
    void supportsControlledExcelImportPreviewAndConfirm() throws Exception {
        JsonNode period = jsonCall("POST", "/periods", hrAdminToken, Map.of("payYear", 2026, "payMonth", 12, "standardDays", 30));
        String periodId = period.get("id").asText();

        String b64 = Base64.getEncoder().encodeToString(buildImportXlsx("EMP-PR1", "UNKNOWN-99"));

        // Preview does not write any records
        JsonNode preview = jsonCall("POST", "/periods/" + periodId + "/import", hrAdminToken,
                Map.of("fileBase64", b64, "confirm", false));
        assertEquals(1, preview.get("validRowCount").asInt());
        assertEquals(1, preview.get("skippedRowCount").asInt());
        assertEquals(0, preview.get("importedCount").asInt());
        assertEquals(0, jsonCall("GET", "/items?periodId=" + periodId, hrAdminToken, null).get("items").size());

        // Confirm writes valid row as DRAFT; second run detects duplicate
        JsonNode confirmed = jsonCall("POST", "/periods/" + periodId + "/import", hrAdminToken,
                Map.of("fileBase64", b64, "confirm", true));
        assertEquals(1, confirmed.get("importedCount").asInt());
        JsonNode rerun = jsonCall("POST", "/periods/" + periodId + "/import", hrAdminToken,
                Map.of("fileBase64", b64, "confirm", false));
        assertEquals(0, rerun.get("validRowCount").asInt());
        assertEquals(2, rerun.get("skippedRowCount").asInt());
    }

    private static byte[] buildImportXlsx(String validCode, String unknownCode) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            add(zos, "xl/workbook.xml",
                    "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                            + "<sheets><sheet name=\"SalarySlip\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            add(zos, "xl/_rels/workbook.xml.rels",
                    "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                            + "<Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
            add(zos, "xl/worksheets/sheet1.xml",
                    "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>"
                            + "<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>Emp ID</t></is></c>"
                            + "<c r=\"B1\" t=\"inlineStr\"><is><t>CTC</t></is></c>"
                            + "<c r=\"C1\" t=\"inlineStr\"><is><t>Attendance</t></is></c></row>"
                            + "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>" + validCode + "</t></is></c>"
                            + "<c r=\"B2\"><v>480000</v></c><c r=\"C2\"><v>30</v></c></row>"
                            + "<row r=\"3\"><c r=\"A3\" t=\"inlineStr\"><is><t>" + unknownCode + "</t></is></c>"
                            + "<c r=\"B3\"><v>300000</v></c><c r=\"C3\"><v>30</v></c></row>"
                            + "</sheetData></worksheet>");
        }
        return bos.toByteArray();
    }

    private static void add(ZipOutputStream zos, String name, String xml) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(xml.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
