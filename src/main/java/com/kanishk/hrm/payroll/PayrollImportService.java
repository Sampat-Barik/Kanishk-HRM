package com.kanishk.hrm.payroll;

import com.kanishk.hrm.Store;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Controlled historical Excel (.xlsx) import workflow with validation,
 * formula reconciliation warnings, duplicate detection, preview mode (confirm=false),
 * and explicit transactional persistence (confirm=true).
 */
@Service
@Transactional
public class PayrollImportService {

    private final Store store;
    private final PayrollConfigService configService;
    private final PayrollRunService runService;

    public PayrollImportService(Store store, PayrollConfigService configService, PayrollRunService runService) {
        this.store = store;
        this.configService = configService;
        this.runService = runService;
    }

    public Map<String, Object> importWorkbook(UUID periodId, String base64Xlsx, boolean confirm) {
        if (!store.isHrOrAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "HR or Admin permission required");
        }
        if (base64Xlsx == null || base64Xlsx.isBlank()) {
            throw new IllegalArgumentException("fileBase64 is required");
        }
        byte[] bytes;
        try {
            String payload = base64Xlsx.contains(",")
                    ? base64Xlsx.substring(base64Xlsx.indexOf(',') + 1)
                    : base64Xlsx;
            bytes = Base64.getDecoder().decode(payload.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid base64 .xlsx payload", ex);
        }

        Map<String, Object> period = store.one("select * from hr_payroll_period where id=?", periodId);
        if (!"OPEN".equals(period.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payroll period is closed");
        }
        Map<String, Object> ruleRow = store.one("select * from hr_payroll_rule where id=?", period.get("ruleId"));
        PayrollCalculator.RuleConfig rule = configService.toRuleConfig(ruleRow);
        PayrollCalculator calculator = new PayrollCalculator();
        BigDecimal periodStdDays = new BigDecimal(String.valueOf(period.get("standardDays")));

        List<PayrollXlsxParser.ImportedRow> rows = PayrollXlsxParser.parseSalarySlipWorkbook(bytes);

        Map<String, Map<String, Object>> employeesByCode = new HashMap<>();
        for (Map<String, Object> emp : store.rows("select id, employee_code, full_name from hr_employee")) {
            employeesByCode.put(String.valueOf(emp.get("employeeCode")).trim().toUpperCase(Locale.ROOT), emp);
        }

        Set<UUID> existingInPeriod = new HashSet<>();
        for (Map<String, Object> item : store.rows(
                "select employee_id from hr_payroll_run_item where period_id=? and active_revision=true", periodId)) {
            existingInPeriod.add((UUID) item.get("employeeId"));
        }

        Set<String> seenCodesInSheet = new HashSet<>();
        List<Map<String, Object>> validPreview = new ArrayList<>();
        List<Map<String, Object>> skippedOrInvalid = new ArrayList<>();
        List<Map<String, Object>> importedRecords = new ArrayList<>();

        for (PayrollXlsxParser.ImportedRow r : rows) {
            String codeKey = r.employeeCode.trim().toUpperCase(Locale.ROOT);
            if (!seenCodesInSheet.add(codeKey)) {
                skippedOrInvalid.add(issue(r.rowNumber, r.employeeCode, "DUPLICATE_IN_SHEET",
                        "Duplicate employee code inside uploaded worksheet"));
                continue;
            }
            Map<String, Object> emp = employeesByCode.get(codeKey);
            if (emp == null) {
                skippedOrInvalid.add(issue(r.rowNumber, r.employeeCode, "UNMATCHED_EMPLOYEE",
                        "No existing employee matches code " + r.employeeCode));
                continue;
            }
            UUID empId = (UUID) emp.get("id");
            if (existingInPeriod.contains(empId)) {
                skippedOrInvalid.add(issue(r.rowNumber, r.employeeCode, "DUPLICATE_ACTIVE_PAYROLL",
                        "Active payroll record already exists in this period for " + r.employeeCode));
                continue;
            }
            if (r.annualCtcPaise == null || r.annualCtcPaise < 0) {
                skippedOrInvalid.add(issue(r.rowNumber, r.employeeCode, "INVALID_CTC",
                        "Missing or negative annual CTC"));
                continue;
            }

            try {
                boolean pfEligible = r.employeePfPaise != null && r.employeePfPaise > 0;
                PayrollCalculator.CalculationInput calcIn = new PayrollCalculator.CalculationInput(
                        r.annualCtcPaise,
                        null,
                        periodStdDays,
                        r.paidDays,
                        r.overtimeHours,
                        0L,
                        0L,
                        r.bonusPaise == null ? 0L : r.bonusPaise,
                        List.of(),
                        pfEligible,
                        r.employeePfPaise,
                        r.employerPfPaise,
                        r.professionalTaxPaise == null || r.professionalTaxPaise > 0,
                        r.professionalTaxPaise,
                        r.tdsPaise == null ? 0L : r.tdsPaise,
                        List.of(),
                        r.reimbursementPaise == null ? 0L : r.reimbursementPaise,
                        List.of(),
                        "INR"
                );
                PayrollCalculator.CalculationResult calc = calculator.calculate(rule, calcIn);

                List<String> warnings = new ArrayList<>();
                if (r.expectedGrossPaise != null && Math.abs(r.expectedGrossPaise - calc.grossEarningsPaise) > 1L) {
                    warnings.add("Sheet gross (" + r.expectedGrossPaise + ") differs from calculated gross (" + calc.grossEarningsPaise + ")");
                }
                if (r.expectedNetPaise != null && Math.abs(r.expectedNetPaise - calc.netPayPaise) > 1L) {
                    warnings.add("Sheet net (" + r.expectedNetPaise + ") differs from calculated net (" + calc.netPayPaise + ")");
                }

                Map<String, Object> previewItem = new LinkedHashMap<>();
                previewItem.put("rowNumber", r.rowNumber);
                previewItem.put("employeeId", empId);
                previewItem.put("employeeCode", emp.get("employeeCode"));
                previewItem.put("employeeName", emp.get("fullName"));
                previewItem.put("annualCtcPaise", calc.annualCtcPaise);
                previewItem.put("paidDays", calc.paidDays);
                previewItem.put("grossEarningsPaise", calc.grossEarningsPaise);
                previewItem.put("totalDeductionsPaise", calc.totalDeductionsPaise);
                previewItem.put("netPayPaise", calc.netPayPaise);
                previewItem.put("reimbursementPaise", calc.reimbursementPaise);
                previewItem.put("netTransferPaise", calc.netTransferPaise);
                previewItem.put("warnings", warnings);
                validPreview.add(previewItem);

                if (confirm) {
                    Map<String, Object> saved = runService.persistCalculatedItem(
                            periodId, empId, null, (UUID) ruleRow.get("id"), calc, false);
                    importedRecords.add(saved);
                    existingInPeriod.add(empId);
                }
            } catch (IllegalArgumentException ex) {
                skippedOrInvalid.add(issue(r.rowNumber, r.employeeCode, "VALIDATION_ERROR", ex.getMessage()));
            }
        }

        if (confirm && !importedRecords.isEmpty()) {
            store.audit("payroll_period", periodId, "IMPORTED_" + importedRecords.size() + "_ROWS");
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("periodId", periodId);
        response.put("periodCode", period.get("periodCode"));
        response.put("confirmed", confirm);
        response.put("totalParsedRows", rows.size());
        response.put("validRowCount", validPreview.size());
        response.put("skippedRowCount", skippedOrInvalid.size());
        response.put("importedCount", importedRecords.size());
        response.put("validRows", validPreview);
        response.put("skippedRows", skippedOrInvalid);
        return response;
    }

    private static Map<String, Object> issue(int rowNumber, String code, String reasonCode, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rowNumber", rowNumber);
        m.put("employeeCode", code);
        m.put("reasonCode", reasonCode);
        m.put("message", detail);
        return m;
    }
}
