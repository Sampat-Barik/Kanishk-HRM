package com.kanishk.hrm.payroll;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kanishk.hrm.Store;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class PayslipService {

    private final Store store;
    private final ObjectMapper json;
    private final PayslipPdfRenderer pdfRenderer;

    public PayslipService(Store store, ObjectMapper json, PayslipPdfRenderer pdfRenderer) {
        this.store = store;
        this.json = json;
        this.pdfRenderer = pdfRenderer;
    }

    public Map<String, Object> publishItem(UUID itemId) {
        if (!store.isHrOrAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "HR or Admin permission required");
        }
        // Lock the run item row alone (PostgreSQL forbids FOR UPDATE on the nullable side of an outer join)
        store.one("select id from hr_payroll_run_item where id=? for update", itemId);
        Map<String, Object> item = store.one(
                "select i.*, p.period_code, p.period_label, r.company_legal_name,"
                        + " e.employee_code, e.full_name as employee_name, e.hire_date, e.position as designation,"
                        + " d.name as department_name,"
                        + " pr.work_location, pr.pan_number, pr.pf_number, pr.uan_number, pr.bank_name, pr.ifsc_code, pr.account_number"
                        + " from hr_payroll_run_item i"
                        + " join hr_payroll_period p on p.id = i.period_id"
                        + " join hr_payroll_rule r on r.id = i.rule_id"
                        + " join hr_employee e on e.id = i.employee_id"
                        + " join hr_department d on d.id = e.department_id"
                        + " left join hr_employee_payroll_profile pr on pr.employee_id = e.id"
                        + " where i.id = ?",
                itemId);

        if (!Boolean.TRUE.equals(item.get("activeRevision"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Superseded revision cannot be published");
        }
        String st = String.valueOf(item.get("status"));
        if ("PUBLISHED".equals(st)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payroll record is already published");
        }
        if (!"APPROVED".equals(st)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Approve the payroll record before publishing");
        }

        int updated = store.db.update(
                "update hr_payroll_run_item set status='PUBLISHED', published_by=?, published_at=CURRENT_TIMESTAMP,"
                        + " updated_at=CURRENT_TIMESTAMP where id=? and status='APPROVED'",
                store.user(), itemId);
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Concurrent publication conflict");
        }

        List<Map<String, Object>> lines = store.rows(
                "select category, code, label, amount_paise, display_value, sort_order"
                        + " from hr_payroll_line_item where run_item_id=? order by sort_order",
                itemId);

        long netTransfer = ((Number) item.get("netTransferPaise")).longValue();
        String words = IndianCurrencyFormatter.toIndianWords(netTransfer);
        int rev = ((Number) item.get("revisionNumber")).intValue();
        String empCode = String.valueOf(item.get("employeeCode"));
        String periodCode = String.valueOf(item.get("periodCode"));
        String cleanCode = empCode.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "-");
        String slipNo = "KSPL-" + periodCode.replace("-", "") + "-" + cleanCode + "-R" + rev;

        UUID periodId = (UUID) item.get("periodId");
        UUID employeeId = (UUID) item.get("employeeId");

        // Mark any earlier revision snapshots for this employee+period as non-latest (only is_latest changes)
        store.db.update(
                "update hr_payslip_snapshot set is_latest=false where period_id=? and employee_id=? and is_latest=true",
                periodId, employeeId);

        String maskedAcct = PayrollMasking.maskBankAccount((String) item.get("accountNumber"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("lineItems", lines);
        payload.put("ruleVersion", item.get("ruleVersion"));

        UUID snapId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        store.db.update(
                "insert into hr_payslip_snapshot (id, run_item_id, period_id, employee_id, period_code, period_label,"
                        + " revision_number, is_latest, payslip_number, company_legal_name, employee_code, employee_name,"
                        + " hire_date, department_name, designation, work_location, pan_number, pf_number, uan_number,"
                        + " bank_name, ifsc_code, account_number, paid_days, standard_days, overtime_hours,"
                        + " gross_earnings_paise, total_deductions_paise, employer_pf_paise, net_pay_paise,"
                        + " reimbursement_paise, net_transfer_paise, currency, amount_in_words, rule_version,"
                        + " snapshot_payload_json, published_by, published_at)"
                        + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                snapId,
                itemId,
                periodId,
                employeeId,
                periodCode,
                item.get("periodLabel"),
                rev,
                true,
                slipNo,
                item.get("companyLegalName"),
                empCode,
                item.get("employeeName"),
                toLocalDate(item.get("hireDate")),
                item.get("departmentName"),
                item.get("designation"),
                PayrollMasking.displayOrNa((String) item.get("workLocation")),
                PayrollMasking.displayOrNa((String) item.get("panNumber")),
                PayrollMasking.displayOrNa((String) item.get("pfNumber")),
                PayrollMasking.displayOrNa((String) item.get("uanNumber")),
                PayrollMasking.displayOrNa((String) item.get("bankName")),
                PayrollMasking.displayOrNa((String) item.get("ifscCode")),
                maskedAcct,
                item.get("paidDays"),
                item.get("standardDays"),
                item.get("overtimeHours"),
                item.get("grossEarningsPaise"),
                item.get("totalDeductionsPaise"),
                item.get("employerPfPaise"),
                item.get("netPayPaise"),
                item.get("reimbursementPaise"),
                netTransfer,
                item.get("currency"),
                words,
                item.get("ruleVersion"),
                writeJson(payload),
                store.user(),
                now);

        store.insert("approval", "entity_type,entity_id,status,reviewer_id,actioned_at",
                "payroll_item", itemId, "PUBLISHED", store.user(), now);
        store.audit("payslip", snapId, "PUBLISHED");
        return getAuthorizedPayslip(snapId);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listMyPublishedPayslips() {
        UUID me = store.employee();
        List<Map<String, Object>> rows = store.rows(
                "select id, run_item_id, period_id, employee_id, period_code, period_label, revision_number,"
                        + " payslip_number, company_legal_name, employee_code, employee_name, department_name, designation,"
                        + " paid_days, standard_days, gross_earnings_paise, total_deductions_paise, net_pay_paise,"
                        + " reimbursement_paise, net_transfer_paise, currency, amount_in_words, published_at"
                        + " from hr_payslip_snapshot"
                        + " where employee_id=? and is_latest=true"
                        + " order by period_code desc, revision_number desc",
                me);
        return rows;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getAuthorizedPayslip(UUID idOrRunItemId) {
        Map<String, Object> snap = loadAuthorizedSnapshot(idOrRunItemId);
        String payloadJson = (String) snap.remove("snapshotPayloadJson");
        snap.put("accountNumberMasked", PayrollMasking.maskBankAccount((String) snap.remove("accountNumber")));
        snap.put("lineItems", extractLineItemsFromPayload(payloadJson));
        return snap;
    }

    @Transactional(readOnly = true)
    public PdfPayload downloadAuthorizedPdf(UUID idOrRunItemId) {
        Map<String, Object> snap = loadAuthorizedSnapshot(idOrRunItemId);
        List<Map<String, Object>> rawLines = extractLineItemsFromPayload((String) snap.get("snapshotPayloadJson"));

        List<PayrollCalculator.LineItem> earnings = new ArrayList<>();
        List<PayrollCalculator.LineItem> deductions = new ArrayList<>();
        for (Map<String, Object> m : rawLines) {
            String cat = String.valueOf(m.get("category"));
            PayrollCalculator.LineItem li = new PayrollCalculator.LineItem(
                    cat,
                    String.valueOf(m.get("code")),
                    String.valueOf(m.get("label")),
                    ((Number) m.get("amountPaise")).longValue(),
                    m.get("displayValue") == null ? null : String.valueOf(m.get("displayValue")),
                    m.get("sortOrder") == null ? 0 : ((Number) m.get("sortOrder")).intValue()
            );
            if ("EARNING".equals(cat)) earnings.add(li);
            else if ("DEDUCTION".equals(cat)) deductions.add(li);
        }

        PayslipPdfRenderer.PayslipDocument doc = new PayslipPdfRenderer.PayslipDocument();
        doc.companyLegalName = String.valueOf(snap.get("companyLegalName"));
        doc.periodLabel = String.valueOf(snap.get("periodLabel"));
        doc.payslipNumber = String.valueOf(snap.get("payslipNumber"));
        doc.ruleVersion = ((Number) snap.get("ruleVersion")).intValue();
        doc.employeeCode = String.valueOf(snap.get("employeeCode"));
        doc.employeeName = String.valueOf(snap.get("employeeName"));
        doc.hireDate = toLocalDate(snap.get("hireDate"));
        doc.departmentName = String.valueOf(snap.get("departmentName"));
        doc.designation = (String) snap.get("designation");
        doc.workLocation = (String) snap.get("workLocation");
        doc.panNumber = (String) snap.get("panNumber");
        doc.pfNumber = (String) snap.get("pfNumber");
        doc.uanNumber = (String) snap.get("uanNumber");
        doc.bankName = (String) snap.get("bankName");
        doc.ifscCode = (String) snap.get("ifscCode");
        doc.accountNumberMasked = PayrollMasking.maskBankAccount((String) snap.get("accountNumber"));
        doc.paidDaysDisplay = formatPaidDays(snap.get("paidDays"));
        doc.earnings = earnings;
        doc.deductions = deductions;
        doc.grossEarningsPaise = ((Number) snap.get("grossEarningsPaise")).longValue();
        doc.totalDeductionsPaise = ((Number) snap.get("totalDeductionsPaise")).longValue();
        doc.employerPfPaise = ((Number) snap.get("employerPfPaise")).longValue();
        doc.netPayPaise = ((Number) snap.get("netPayPaise")).longValue();
        doc.reimbursementPaise = ((Number) snap.get("reimbursementPaise")).longValue();
        doc.netTransferPaise = ((Number) snap.get("netTransferPaise")).longValue();
        doc.currency = String.valueOf(snap.get("currency"));
        doc.amountInWords = String.valueOf(snap.get("amountInWords"));

        byte[] pdfBytes = pdfRenderer.render(doc);
        String safeCode = doc.employeeCode.replaceAll("[^A-Za-z0-9_-]", "_");
        String fileName = "Payslip_" + safeCode + "_" + snap.get("periodCode") + ".pdf";
        return new PdfPayload(fileName, pdfBytes);
    }

    private Map<String, Object> loadAuthorizedSnapshot(UUID idOrRunItemId) {
        List<Map<String, Object>> snaps = store.rows(
                "select * from hr_payslip_snapshot where id=? or run_item_id=? order by revision_number desc",
                idOrRunItemId, idOrRunItemId);
        if (snaps.isEmpty()) {
            // Check if an unpublished run item exists with this ID so we return 403/404 appropriately
            List<Map<String, Object>> items = store.rows(
                    "select employee_id, status from hr_payroll_run_item where id=?", idOrRunItemId);
            if (!items.isEmpty()) {
                if (!store.isHrOrAdmin()) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Payslip is not published or access is denied");
                }
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Payslip has not been published yet");
            }
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payslip not found");
        }
        Map<String, Object> snap = snaps.get(0);
        UUID ownerEmpId = (UUID) snap.get("employeeId");
        if (!store.isHrOrAdmin()) {
            UUID callerEmpId = store.employee();
            if (!callerEmpId.equals(ownerEmpId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access to another employee's payslip is denied");
            }
        }
        return snap;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractLineItemsFromPayload(String payloadJson) {
        try {
            Map<String, Object> map = json.readValue(payloadJson, new TypeReference<Map<String, Object>>() {});
            Object lines = map.get("lineItems");
            return lines instanceof List ? (List<Map<String, Object>>) lines : List.of();
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize payslip snapshot", ex);
        }
    }

    private static String formatPaidDays(Object raw) {
        if (raw == null) return "0";
        BigDecimal bd = new BigDecimal(String.valueOf(raw)).stripTrailingZeros();
        return bd.scale() <= 0 ? bd.toPlainString() : bd.toPlainString();
    }

    private static LocalDate toLocalDate(Object d) {
        if (d == null) return null;
        if (d instanceof LocalDate) return (LocalDate) d;
        if (d instanceof Date) return ((Date) d).toLocalDate();
        return LocalDate.parse(String.valueOf(d));
    }

    public static final class PdfPayload {
        public final String fileName;
        public final byte[] bytes;

        public PdfPayload(String fileName, byte[] bytes) {
            this.fileName = fileName;
            this.bytes = bytes;
        }
    }
}
