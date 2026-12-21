package com.kanishk.hrm.payroll;

import com.kanishk.hrm.Fields;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Payroll &amp; Payslip REST API (all endpoints require Clerk authentication).
 * Object-level authorization is enforced inside the services, not only via annotations.
 */
@RestController
@RequestMapping("/api/payroll")
public class PayrollController {

    private final PayrollConfigService config;
    private final PayrollRunService runs;
    private final PayslipService payslips;
    private final PayrollImportService imports;

    public PayrollController(PayrollConfigService config, PayrollRunService runs,
                             PayslipService payslips, PayrollImportService imports) {
        this.config = config;
        this.runs = runs;
        this.payslips = payslips;
        this.imports = imports;
    }

    // ---- Rules ----
    @GetMapping("/rules") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public List<Map<String, Object>> rules() { return config.listRules(); }

    @PostMapping("/rules") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> createRule(@RequestBody Fields f) { return config.createRule(f); }

    // ---- Sensitive payroll profiles (masked on read) ----
    @GetMapping("/profiles") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public List<Map<String, Object>> profiles() { return config.listProfiles(); }

    @GetMapping("/profiles/{employeeId}") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> profile(@PathVariable UUID employeeId) { return config.getProfile(employeeId); }

    @PutMapping("/profiles/{employeeId}") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> upsertProfile(@PathVariable UUID employeeId, @RequestBody Fields f) {
        return config.upsertProfile(employeeId, f);
    }

    // ---- Salary structures ----
    @GetMapping("/salary-structures") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public List<Map<String, Object>> structures(@RequestParam(required = false) UUID employeeId) {
        return config.listSalaryStructures(employeeId);
    }

    @PostMapping("/salary-structures") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> createStructure(@RequestBody Fields f) { return config.createSalaryStructure(f); }

    // ---- Manager assignments ----
    @GetMapping("/manager-assignments") @PreAuthorize("hasAnyRole('ADMIN','HR','MANAGER')")
    public List<Map<String, Object>> assignments() { return config.listManagerAssignments(); }

    @PostMapping("/manager-assignments") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> assign(@RequestBody Fields f) { return config.assignManager(f); }

    @PostMapping("/manager-assignments/{id}/revoke") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> revoke(@PathVariable UUID id) { return config.revokeManagerAssignment(id); }

    // ---- Periods ----
    @GetMapping("/periods") @PreAuthorize("hasAnyRole('ADMIN','HR','MANAGER')")
    public List<Map<String, Object>> periods() { return runs.listPeriods(); }

    @PostMapping("/periods") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> createPeriod(@RequestBody Fields f) { return runs.createPeriod(f); }

    @PostMapping("/periods/{periodId}/calculate-all") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> calculateAll(@PathVariable UUID periodId) { return runs.batchCalculatePeriod(periodId); }

    @PostMapping("/periods/{periodId}/import") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> importWorkbook(@PathVariable UUID periodId, @RequestBody Fields f) {
        return imports.importWorkbook(periodId, f.text("fileBase64"), f.optionalBool("confirm", false));
    }

    // ---- Run items ----
    @PostMapping("/items/calculate") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> calculate(@RequestBody Fields f) { return runs.calculateOrSaveItem(f); }

    @GetMapping("/items") @PreAuthorize("hasAnyRole('ADMIN','HR','MANAGER')")
    public Map<String, Object> items(@RequestParam(required = false) UUID periodId,
                                     @RequestParam(required = false) UUID departmentId,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String search) {
        return runs.listAuthorizedItems(periodId, departmentId, status, search);
    }

    @GetMapping("/items/{id}") @PreAuthorize("hasAnyRole('ADMIN','HR','MANAGER')")
    public Map<String, Object> item(@PathVariable UUID id) { return runs.getAuthorizedItemDetail(id); }

    @PostMapping("/items/{id}/submit") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> submit(@PathVariable UUID id) { return runs.submitForReview(id); }

    @PostMapping("/items/{id}/manager-review") @PreAuthorize("hasAnyRole('ADMIN','HR','MANAGER')")
    public Map<String, Object> managerReview(@PathVariable UUID id, @RequestBody(required = false) Fields f) {
        return runs.managerReview(id, f);
    }

    @PostMapping("/items/{id}/approve") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> approve(@PathVariable UUID id, @RequestBody(required = false) Fields f) {
        return runs.approveItem(id, f);
    }

    @PostMapping("/items/{id}/publish") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> publish(@PathVariable UUID id) { return payslips.publishItem(id); }

    @PostMapping("/items/{id}/revise") @PreAuthorize("hasAnyRole('ADMIN','HR')")
    public Map<String, Object> revise(@PathVariable UUID id, @RequestBody Fields f) {
        return runs.createControlledRevision(id, f);
    }

    // ---- Payslips (employee self-service + HR) ----
    @GetMapping("/my-payslips")
    public List<Map<String, Object>> myPayslips() { return payslips.listMyPublishedPayslips(); }

    @GetMapping("/payslips/{id}")
    public Map<String, Object> payslip(@PathVariable UUID id) { return payslips.getAuthorizedPayslip(id); }

    @GetMapping(value = "/payslips/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        PayslipService.PdfPayload payload = payslips.downloadAuthorizedPdf(id);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(payload.fileName).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(payload.bytes);
    }
}
