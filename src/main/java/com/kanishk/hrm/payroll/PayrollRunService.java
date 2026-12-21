package com.kanishk.hrm.payroll;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kanishk.hrm.Fields;
import com.kanishk.hrm.Store;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.Month;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.format.TextStyle;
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
public class PayrollRunService {

    private final Store store;
    private final PayrollConfigService configService;
    private final ObjectMapper json;
    private final PayrollCalculator calculator = new PayrollCalculator();

    public PayrollRunService(Store store, PayrollConfigService configService, ObjectMapper json) {
        this.store = store;
        this.configService = configService;
        this.json = json;
    }

    public List<Map<String, Object>> listPeriods() {
        if (!store.isHrOrAdmin() && !store.isManager()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
        }
        return store.rows(
                "select p.*, r.rule_version, r.rule_name,"
                        + " (select count(*) from hr_payroll_run_item i where i.period_id=p.id and i.active_revision=true) as total_items,"
                        + " (select count(*) from hr_payroll_run_item i where i.period_id=p.id and i.active_revision=true and i.status='PUBLISHED') as published_items"
                        + " from hr_payroll_period p"
                        + " join hr_payroll_rule r on r.id = p.rule_id"
                        + " order by p.pay_year desc, p.pay_month desc");
    }

    public Map<String, Object> createPeriod(Fields f) {
        requireHrOrAdmin();
        int year = (int) f.number("payYear", 2000, 2100);
        int month = (int) f.number("payMonth", 1, 12);
        YearMonth ym = YearMonth.of(year, month);
        String code = String.format(Locale.ROOT, "%04d-%02d", year, month);

        if (!store.rows("select id from hr_payroll_period where pay_year=? and pay_month=?", year, month).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payroll period " + code + " already exists");
        }

        UUID ruleId = f.optionalId("ruleId");
        Map<String, Object> ruleRow = ruleId != null
                ? store.one("select * from hr_payroll_rule where id=?", ruleId)
                : configService.ensureActiveDefaultRule();

        BigDecimal defaultStdDays = new BigDecimal(String.valueOf(ruleRow.get("standardMonthDays")));
        BigDecimal stdDays = f.optionalDecimal("standardDays", new BigDecimal("1"), new BigDecimal("31"), defaultStdDays);
        String label = f.optional("periodLabel") != null
                ? f.optional("periodLabel")
                : Month.of(month).getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + year;

        UUID id = UUID.randomUUID();
        store.db.update(
                "insert into hr_payroll_period (id, pay_year, pay_month, period_code, period_label, start_date, end_date,"
                        + " standard_days, rule_id, status, created_by)"
                        + " values (?,?,?,?,?,?,?,?,?,?,?)",
                id, year, month, code, label, ym.atDay(1), ym.atEndOfMonth(), stdDays, ruleRow.get("id"), "OPEN", store.user());
        store.audit("payroll_period", id, "CREATED_" + code);
        return store.one("select * from hr_payroll_period where id=?", id);
    }

    public Map<String, Object> calculateOrSaveItem(Fields f) {
        requireHrOrAdmin();
        UUID periodId = f.id("periodId");
        UUID employeeId = f.id("employeeId");
        boolean dryRun = f.optionalBool("dryRun", false);
        boolean updateDraft = f.optionalBool("updateExistingDraft", false);

        Map<String, Object> period = store.one("select * from hr_payroll_period where id=? for update", periodId);
        if (!"OPEN".equals(period.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payroll period is closed");
        }
        store.one("select id from hr_employee where id=? for update", employeeId);

        Map<String, Object> ruleRow = store.one("select * from hr_payroll_rule where id=?", period.get("ruleId"));
        PayrollCalculator.RuleConfig rule = configService.toRuleConfig(ruleRow);

        LocalDate periodEnd = toLocalDate(period.get("endDate"));
        Map<String, Object> struct = configService.findApplicableStructure(employeeId, periodEnd);

        long annualCtc;
        if (f.containsKey("annualCtcPaise") && f.get("annualCtcPaise") != null) {
            annualCtc = f.number("annualCtcPaise", 0L, 100_000_000_000L);
        } else if (struct != null) {
            annualCtc = ((Number) struct.get("annualCtcPaise")).longValue();
        } else {
            throw new IllegalArgumentException("annualCtcPaise is required when employee has no active salary structure");
        }

        PayrollCalculator.CalculationInput calcIn = buildCalculationInput(f, period, struct, annualCtc);
        PayrollCalculator.CalculationResult calc = calculator.calculate(rule, calcIn);

        if (dryRun) {
            return formatPreviewMap(periodId, employeeId, calc);
        }
        UUID structId = struct == null ? null : (UUID) struct.get("id");
        return persistCalculatedItem(periodId, employeeId, structId, (UUID) ruleRow.get("id"), calc, updateDraft);
    }

    public Map<String, Object> batchCalculatePeriod(UUID periodId) {
        requireHrOrAdmin();
        Map<String, Object> period = store.one("select * from hr_payroll_period where id=? for update", periodId);
        if (!"OPEN".equals(period.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payroll period is closed");
        }
        Map<String, Object> ruleRow = store.one("select * from hr_payroll_rule where id=?", period.get("ruleId"));
        PayrollCalculator.RuleConfig rule = configService.toRuleConfig(ruleRow);
        LocalDate periodEnd = toLocalDate(period.get("endDate"));
        BigDecimal stdDays = new BigDecimal(String.valueOf(period.get("standardDays")));

        List<Map<String, Object>> activeEmployees = store.rows(
                "select id, employee_code, full_name from hr_employee where employment_status='ACTIVE' order by full_name");

        List<Map<String, Object>> created = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();

        for (Map<String, Object> emp : activeEmployees) {
            UUID empId = (UUID) emp.get("id");
            if (!store.rows("select id from hr_payroll_run_item where period_id=? and employee_id=? and active_revision=true",
                    periodId, empId).isEmpty()) {
                skipped.add(Map.of("employeeId", empId, "employeeCode", emp.get("employeeCode"), "reason", "ALREADY_CALCULATED"));
                continue;
            }
            Map<String, Object> struct = configService.findApplicableStructure(empId, periodEnd);
            if (struct == null) {
                skipped.add(Map.of("employeeId", empId, "employeeCode", emp.get("employeeCode"), "reason", "NO_SALARY_STRUCTURE"));
                continue;
            }
            PayrollCalculator.CalculationInput in = new PayrollCalculator.CalculationInput(
                    ((Number) struct.get("annualCtcPaise")).longValue(),
                    struct.get("monthlyBasicOverridePaise") == null ? null : ((Number) struct.get("monthlyBasicOverridePaise")).longValue(),
                    stdDays,
                    stdDays,
                    BigDecimal.ZERO,
                    ((Number) struct.get("stipendPaise")).longValue(),
                    ((Number) struct.get("medicalAllowancePaise")).longValue(),
                    0L,
                    List.of(),
                    Boolean.TRUE.equals(struct.get("pfEligible")),
                    null,
                    null,
                    Boolean.TRUE.equals(struct.get("ptApplicable")),
                    null,
                    ((Number) struct.get("defaultTdsPaise")).longValue(),
                    List.of(),
                    0L,
                    List.of(),
                    String.valueOf(struct.get("currency"))
            );
            PayrollCalculator.CalculationResult calc = calculator.calculate(rule, in);
            created.add(persistCalculatedItem(periodId, empId, (UUID) struct.get("id"), (UUID) ruleRow.get("id"), calc, false));
        }

        store.audit("payroll_period", periodId, "BATCH_CALCULATED_" + created.size());
        return Map.of("periodId", periodId, "createdCount", created.size(), "skippedCount", skipped.size(),
                "created", created, "skipped", skipped);
    }

    public Map<String, Object> persistCalculatedItem(
            UUID periodId, UUID employeeId, UUID structId, UUID ruleId,
            PayrollCalculator.CalculationResult calc, boolean updateExistingDraft) {

        List<Map<String, Object>> activeRows = store.rows(
                "select id, status, revision_number from hr_payroll_run_item"
                        + " where period_id=? and employee_id=? and active_revision=true for update",
                periodId, employeeId);

        String inputsJson = toJson(calc.auditInputs);
        String activeKey = periodId + ":" + employeeId;

        if (!activeRows.isEmpty()) {
            if (!updateExistingDraft) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "An active payroll record already exists for this employee in this payroll period");
            }
            Map<String, Object> cur = activeRows.get(0);
            String curStatus = String.valueOf(cur.get("status"));
            if (!"DRAFT".equals(curStatus) && !"PENDING_REVIEW".equals(curStatus)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Approved or published payroll cannot be overwritten directly; create a controlled revision");
            }
            UUID existingId = (UUID) cur.get("id");
            store.db.update("delete from hr_payroll_line_item where run_item_id=?", existingId);
            store.db.update(
                    "update hr_payroll_run_item set salary_structure_id=?, rule_id=?, rule_version=?,"
                            + " annual_ctc_paise=?, monthly_basic_paise=?, standard_days=?, paid_days=?, overtime_hours=?,"
                            + " prorated_basic_paise=?, hra_paise=?, ta_paise=?, da_paise=?, overtime_allowance_paise=?,"
                            + " stipend_paise=?, medical_allowance_paise=?, bonus_paise=?, additional_earnings_paise=?,"
                            + " gross_earnings_paise=?, pf_applicable=?, employer_pf_paise=?, employee_pf_paise=?,"
                            + " professional_tax_paise=?, tds_paise=?, other_deductions_paise=?, total_deductions_paise=?,"
                            + " net_pay_paise=?, reimbursement_paise=?, net_transfer_paise=?, currency=?, inputs_json=?,"
                            + " manager_reviewed_by=null, manager_reviewed_at=null, manager_review_note=null,"
                            + " status='DRAFT', updated_at=CURRENT_TIMESTAMP where id=?",
                    structId, ruleId, calc.ruleVersion, calc.annualCtcPaise, calc.monthlyBasicPaise,
                    calc.standardDays, calc.paidDays, calc.overtimeHours, calc.proratedBasicPaise,
                    calc.hraPaise, calc.taPaise, calc.daPaise, calc.overtimeAllowancePaise,
                    calc.stipendPaise, calc.medicalAllowancePaise, calc.bonusPaise, calc.additionalEarningsPaise,
                    calc.grossEarningsPaise, calc.pfApplicable, calc.employerPfPaise, calc.employeePfPaise,
                    calc.professionalTaxPaise, calc.tdsPaise, calc.otherDeductionsPaise, calc.totalDeductionsPaise,
                    calc.netPayPaise, calc.reimbursementPaise, calc.netTransferPaise, calc.currency, inputsJson,
                    existingId);
            insertLineItems(existingId, calc.lineItems);
            store.audit("payroll_item", existingId, "RECALCULATED");
            return getAuthorizedItemDetail(existingId);
        }

        Integer maxRev = store.db.queryForObject(
                "select coalesce(max(revision_number), 0) from hr_payroll_run_item where period_id=? and employee_id=?",
                Integer.class, periodId, employeeId);
        int rev = (maxRev == null ? 0 : maxRev) + 1;

        UUID id = insertRunItemRow(periodId, employeeId, structId, ruleId, rev, activeKey, null, null, calc, inputsJson);
        insertLineItems(id, calc.lineItems);
        store.audit("payroll_item", id, "CALCULATED_R" + rev);
        return getAuthorizedItemDetail(id);
    }

    public Map<String, Object> listAuthorizedItems(UUID periodId, UUID departmentId, String status, String search) {
        boolean hr = store.isHrOrAdmin();
        boolean mgr = !hr && store.isManager();
        if (!hr && !mgr) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Employees can only access published payslips via /api/payroll/my-payslips");
        }

        StringBuilder sql = new StringBuilder(
                "select i.*, p.period_code, p.period_label, p.pay_year, p.pay_month,"
                        + " e.employee_code, e.full_name as employee_name, e.position as designation, e.hire_date,"
                        + " d.id as department_id, d.name as department_name,"
                        + " pr.work_location, pr.pan_number, pr.uan_number, pr.pf_number, pr.bank_name, pr.ifsc_code, pr.account_number,"
                        + " s.id as snapshot_id, s.payslip_number"
                        + " from hr_payroll_run_item i"
                        + " join hr_payroll_period p on p.id = i.period_id"
                        + " join hr_employee e on e.id = i.employee_id"
                        + " join hr_department d on d.id = e.department_id"
                        + " left join hr_employee_payroll_profile pr on pr.employee_id = e.id"
                        + " left join hr_payslip_snapshot s on s.run_item_id = i.id"
                        + " where i.active_revision = true");
        List<Object> args = new ArrayList<>();

        if (mgr) {
            sql.append(" and exists (select 1 from hr_manager_assignment ma"
                    + " where ma.manager_employee_id=? and ma.employee_id=i.employee_id and ma.active=true)");
            args.add(store.employee());
        }
        if (periodId != null) {
            sql.append(" and i.period_id=?");
            args.add(periodId);
        }
        if (departmentId != null) {
            sql.append(" and e.department_id=?");
            args.add(departmentId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" and i.status=?");
            args.add(status.trim().toUpperCase(Locale.ROOT));
        }
        if (search != null && !search.isBlank()) {
            String pat = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
            sql.append(" and (lower(e.full_name) like ? or lower(e.employee_code) like ? or lower(d.name) like ?)");
            args.add(pat);
            args.add(pat);
            args.add(pat);
        }
        sql.append(" order by p.pay_year desc, p.pay_month desc, e.full_name asc");

        List<Map<String, Object>> rows = store.rows(sql.toString(), args.toArray());
        long grossTotal = 0L, dedTotal = 0L, netTotal = 0L, reimbTotal = 0L, transferTotal = 0L, erPfTotal = 0L;
        int pendingReviews = 0, publishedCount = 0;

        for (Map<String, Object> row : rows) {
            sanitizeRunItemRow(row, hr);
            grossTotal += ((Number) row.get("grossEarningsPaise")).longValue();
            dedTotal += ((Number) row.get("totalDeductionsPaise")).longValue();
            netTotal += ((Number) row.get("netPayPaise")).longValue();
            reimbTotal += ((Number) row.get("reimbursementPaise")).longValue();
            transferTotal += ((Number) row.get("netTransferPaise")).longValue();
            if (hr && row.get("employerPfPaise") != null) {
                erPfTotal += ((Number) row.get("employerPfPaise")).longValue();
            }
            String st = String.valueOf(row.get("status"));
            if ("DRAFT".equals(st) || "PENDING_REVIEW".equals(st)) pendingReviews++;
            if ("PUBLISHED".equals(st)) publishedCount++;
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("employeeCount", rows.size());
        summary.put("grossPayrollPaise", grossTotal);
        summary.put("totalDeductionsPaise", dedTotal);
        summary.put("netPayrollPaise", netTotal);
        summary.put("reimbursementsPaise", reimbTotal);
        summary.put("netTransferPaise", transferTotal);
        if (hr) {
            summary.put("employerPfTotalPaise", erPfTotal);
        }
        summary.put("pendingReviews", pendingReviews);
        summary.put("publishedCount", publishedCount);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("items", rows);
        return out;
    }

    public Map<String, Object> getAuthorizedItemDetail(UUID itemId) {
        boolean hr = store.isHrOrAdmin();
        boolean mgr = !hr && store.isManager();
        if (!hr && !mgr) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
        }
        Map<String, Object> row = store.one(
                "select i.*, p.period_code, p.period_label, p.pay_year, p.pay_month,"
                        + " r.company_legal_name,"
                        + " e.employee_code, e.full_name as employee_name, e.position as designation, e.hire_date,"
                        + " d.id as department_id, d.name as department_name,"
                        + " pr.work_location, pr.pan_number, pr.uan_number, pr.pf_number, pr.bank_name, pr.ifsc_code, pr.account_number,"
                        + " s.id as snapshot_id, s.payslip_number"
                        + " from hr_payroll_run_item i"
                        + " join hr_payroll_period p on p.id = i.period_id"
                        + " join hr_payroll_rule r on r.id = i.rule_id"
                        + " join hr_employee e on e.id = i.employee_id"
                        + " join hr_department d on d.id = e.department_id"
                        + " left join hr_employee_payroll_profile pr on pr.employee_id = e.id"
                        + " left join hr_payslip_snapshot s on s.run_item_id = i.id"
                        + " where i.id=?",
                itemId);

        UUID targetEmpId = (UUID) row.get("employeeId");
        if (mgr && !configService.isManagerAssignedToEmployee(store.employee(), targetEmpId, false)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Employee is outside manager reporting scope");
        }
        sanitizeRunItemRow(row, hr);

        List<Map<String, Object>> lines = store.rows(
                "select category, code, label, amount_paise, display_value, sort_order"
                        + " from hr_payroll_line_item where run_item_id=? order by sort_order",
                itemId);
        if (mgr) {
            lines.removeIf(l -> "EMPLOYER_CONTRIBUTION".equals(l.get("category")));
        }
        row.put("lineItems", lines);
        row.put("amountInWords", IndianCurrencyFormatter.toIndianWords(((Number) row.get("netTransferPaise")).longValue()));
        return row;
    }

    public Map<String, Object> submitForReview(UUID itemId) {
        requireHrOrAdmin();
        Map<String, Object> row = store.one("select id, status from hr_payroll_run_item where id=? for update", itemId);
        if (!"DRAFT".equals(row.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only DRAFT payroll items can be submitted for review");
        }
        store.db.update("update hr_payroll_run_item set status='PENDING_REVIEW', updated_at=CURRENT_TIMESTAMP where id=?", itemId);
        store.audit("payroll_item", itemId, "SUBMITTED_FOR_REVIEW");
        return getAuthorizedItemDetail(itemId);
    }

    public Map<String, Object> managerReview(UUID itemId, Fields f) {
        boolean hr = store.isHrOrAdmin();
        boolean mgr = !hr && store.isManager();
        if (!hr && !mgr) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Manager or HR permission required");
        }
        Map<String, Object> row = store.one(
                "select id, employee_id, status, active_revision from hr_payroll_run_item where id=? for update", itemId);
        if (!Boolean.TRUE.equals(row.get("activeRevision"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Superseded payroll revision cannot be reviewed");
        }
        UUID targetEmpId = (UUID) row.get("employeeId");
        if (mgr && !configService.isManagerAssignedToEmployee(store.employee(), targetEmpId, true)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not authorized to review payroll for this employee");
        }
        String st = String.valueOf(row.get("status"));
        if (!"DRAFT".equals(st) && !"PENDING_REVIEW".equals(st)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payroll item is already " + st);
        }
        String note = f == null ? null : f.optional("note");
        store.db.update(
                "update hr_payroll_run_item set status='PENDING_REVIEW', manager_reviewed_by=?,"
                        + " manager_reviewed_at=CURRENT_TIMESTAMP, manager_review_note=?, updated_at=CURRENT_TIMESTAMP where id=?",
                store.user(), note, itemId);
        store.insert("approval", "entity_type,entity_id,status,reviewer_id,actioned_at",
                "payroll_item", itemId, "MANAGER_REVIEWED", store.user(), OffsetDateTime.now());
        store.audit("payroll_item", itemId, "MANAGER_REVIEWED");
        return getAuthorizedItemDetail(itemId);
    }

    public Map<String, Object> approveItem(UUID itemId, Fields f) {
        requireHrOrAdmin();
        Map<String, Object> row = store.one(
                "select id, status, active_revision from hr_payroll_run_item where id=? for update", itemId);
        if (!Boolean.TRUE.equals(row.get("activeRevision"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Superseded payroll revision cannot be approved");
        }
        String st = String.valueOf(row.get("status"));
        if (!"DRAFT".equals(st) && !"PENDING_REVIEW".equals(st)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only DRAFT or PENDING_REVIEW payroll items can be approved");
        }
        String note = f == null ? null : f.optional("note");
        int updated = store.db.update(
                "update hr_payroll_run_item set status='APPROVED', approved_by=?, approved_at=CURRENT_TIMESTAMP,"
                        + " approval_note=?, updated_at=CURRENT_TIMESTAMP where id=? and status in ('DRAFT','PENDING_REVIEW')",
                store.user(), note, itemId);
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Concurrent status conflict during payroll approval");
        }
        store.insert("approval", "entity_type,entity_id,status,reviewer_id,actioned_at",
                "payroll_item", itemId, "APPROVED", store.user(), OffsetDateTime.now());
        store.audit("payroll_item", itemId, "APPROVED");
        return getAuthorizedItemDetail(itemId);
    }

    public Map<String, Object> createControlledRevision(UUID itemId, Fields f) {
        requireHrOrAdmin();
        String reason = f.text("revisionReason");
        Map<String, Object> current = store.one("select * from hr_payroll_run_item where id=? for update", itemId);
        if (!Boolean.TRUE.equals(current.get("activeRevision"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only the active payroll revision can be superseded");
        }
        String st = String.valueOf(current.get("status"));
        if (!"APPROVED".equals(st) && !"PUBLISHED".equals(st)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Use recalculate/update for DRAFT or PENDING_REVIEW items; controlled revisions are for APPROVED or PUBLISHED records");
        }

        UUID periodId = (UUID) current.get("periodId");
        UUID employeeId = (UUID) current.get("employeeId");
        Map<String, Object> period = store.one("select * from hr_payroll_period where id=? for update", periodId);
        Map<String, Object> ruleRow = store.one("select * from hr_payroll_rule where id=?", period.get("ruleId"));
        PayrollCalculator.RuleConfig rule = configService.toRuleConfig(ruleRow);

        LocalDate periodEnd = toLocalDate(period.get("endDate"));
        Map<String, Object> struct = configService.findApplicableStructure(employeeId, periodEnd);
        long annualCtc = f.containsKey("annualCtcPaise") && f.get("annualCtcPaise") != null
                ? f.number("annualCtcPaise", 0L, 100_000_000_000L)
                : ((Number) current.get("annualCtcPaise")).longValue();

        PayrollCalculator.CalculationInput calcIn = buildCalculationInput(f, period, struct, annualCtc);
        PayrollCalculator.CalculationResult calc = calculator.calculate(rule, calcIn);

        // Atomically supersede prior item (releasing active_key) and insert new controlled revision
        store.db.update(
                "update hr_payroll_run_item set active_revision=false, active_key=null, status='SUPERSEDED', updated_at=CURRENT_TIMESTAMP where id=?",
                itemId);
        store.audit("payroll_item", itemId, "SUPERSEDED");

        int nextRev = ((Number) current.get("revisionNumber")).intValue() + 1;
        String activeKey = periodId + ":" + employeeId;
        UUID structId = struct == null ? (UUID) current.get("salaryStructureId") : (UUID) struct.get("id");
        UUID newId = insertRunItemRow(periodId, employeeId, structId, (UUID) ruleRow.get("id"),
                nextRev, activeKey, itemId, reason, calc, toJson(calc.auditInputs));
        insertLineItems(newId, calc.lineItems);
        store.audit("payroll_item", newId, "REVISION_CREATED_R" + nextRev);
        return getAuthorizedItemDetail(newId);
    }

    private UUID insertRunItemRow(
            UUID periodId, UUID employeeId, UUID structId, UUID ruleId, int rev,
            String activeKey, UUID supersedesId, String revisionReason,
            PayrollCalculator.CalculationResult calc, String inputsJson) {
        UUID id = UUID.randomUUID();
        store.db.update(
                "insert into hr_payroll_run_item (id, period_id, employee_id, salary_structure_id, rule_id, rule_version,"
                        + " revision_number, active_revision, active_key, supersedes_item_id, revision_reason, status,"
                        + " annual_ctc_paise, monthly_basic_paise, standard_days, paid_days, overtime_hours,"
                        + " prorated_basic_paise, hra_paise, ta_paise, da_paise, overtime_allowance_paise,"
                        + " stipend_paise, medical_allowance_paise, bonus_paise, additional_earnings_paise,"
                        + " gross_earnings_paise, pf_applicable, employer_pf_paise, employee_pf_paise,"
                        + " professional_tax_paise, tds_paise, other_deductions_paise, total_deductions_paise,"
                        + " net_pay_paise, reimbursement_paise, net_transfer_paise, currency, inputs_json, created_by)"
                        + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, periodId, employeeId, structId, ruleId, calc.ruleVersion, rev, true, activeKey, supersedesId,
                revisionReason, "DRAFT", calc.annualCtcPaise, calc.monthlyBasicPaise, calc.standardDays,
                calc.paidDays, calc.overtimeHours, calc.proratedBasicPaise, calc.hraPaise, calc.taPaise,
                calc.daPaise, calc.overtimeAllowancePaise, calc.stipendPaise, calc.medicalAllowancePaise,
                calc.bonusPaise, calc.additionalEarningsPaise, calc.grossEarningsPaise, calc.pfApplicable,
                calc.employerPfPaise, calc.employeePfPaise, calc.professionalTaxPaise, calc.tdsPaise,
                calc.otherDeductionsPaise, calc.totalDeductionsPaise, calc.netPayPaise, calc.reimbursementPaise,
                calc.netTransferPaise, calc.currency, inputsJson, store.user());
        return id;
    }

    private void insertLineItems(UUID runItemId, List<PayrollCalculator.LineItem> items) {
        for (PayrollCalculator.LineItem li : items) {
            store.db.update(
                    "insert into hr_payroll_line_item (id, run_item_id, category, code, label, amount_paise, display_value, sort_order)"
                            + " values (?,?,?,?,?,?,?,?)",
                    UUID.randomUUID(), runItemId, li.category, li.code, li.label, li.amountPaise, li.displayValue, li.sortOrder);
        }
    }

    @SuppressWarnings("unchecked")
    private PayrollCalculator.CalculationInput buildCalculationInput(
            Fields f, Map<String, Object> period, Map<String, Object> struct, long annualCtcPaise) {
        BigDecimal periodStd = new BigDecimal(String.valueOf(period.get("standardDays")));
        BigDecimal paidDays = f.optionalDecimal("paidDays", BigDecimal.ZERO, periodStd, periodStd);
        BigDecimal otHours = f.optionalDecimal("overtimeHours", BigDecimal.ZERO, new BigDecimal("744"), BigDecimal.ZERO);

        Long basicOverride = f.containsKey("monthlyBasicOverridePaise")
                ? f.optionalNumber("monthlyBasicOverridePaise", 0L, 10_000_000_000L)
                : (struct != null && struct.get("monthlyBasicOverridePaise") != null
                        ? ((Number) struct.get("monthlyBasicOverridePaise")).longValue() : null);

        long stipend = f.optionalNumber("stipendPaise", 0L, 10_000_000_000L) != null
                ? f.optionalNumber("stipendPaise", 0L, 10_000_000_000L)
                : (struct != null ? ((Number) struct.get("stipendPaise")).longValue() : 0L);

        long medical = f.optionalNumber("medicalAllowancePaise", 0L, 10_000_000_000L) != null
                ? f.optionalNumber("medicalAllowancePaise", 0L, 10_000_000_000L)
                : (struct != null ? ((Number) struct.get("medicalAllowancePaise")).longValue() : 0L);

        long bonus = f.optionalNumber("bonusPaise", 0L, 10_000_000_000L) != null
                ? f.optionalNumber("bonusPaise", 0L, 10_000_000_000L) : 0L;

        boolean defaultPf = struct == null || Boolean.TRUE.equals(struct.get("pfEligible"));
        boolean pfEligible = f.optionalBool("pfEligible", defaultPf);
        Long empPfOverride = f.optionalNumber("employeePfOverridePaise", 0L, 10_000_000_000L);
        Long erPfOverride = f.optionalNumber("employerPfOverridePaise", 0L, 10_000_000_000L);

        boolean defaultPt = struct == null || Boolean.TRUE.equals(struct.get("ptApplicable"));
        boolean ptApplicable = f.optionalBool("ptApplicable", defaultPt);
        Long ptOverride = f.optionalNumber("professionalTaxOverridePaise", 0L, 10_000_000_000L);

        long tds = f.optionalNumber("tdsPaise", 0L, 10_000_000_000L) != null
                ? f.optionalNumber("tdsPaise", 0L, 10_000_000_000L)
                : (struct != null ? ((Number) struct.get("defaultTdsPaise")).longValue() : 0L);

        Long reimbursement = f.optionalNumber("reimbursementPaise", 0L, 10_000_000_000L);
        String currency = f.optional("currency") != null
                ? f.optional("currency")
                : (struct != null ? String.valueOf(struct.get("currency")) : "INR");

        List<PayrollCalculator.CustomComponent> extraEarn = parseCustomComponents(f.get("additionalEarnings"));
        List<PayrollCalculator.CustomComponent> extraDed = parseCustomComponents(f.get("otherDeductions"));
        List<PayrollCalculator.CustomComponent> reimbItems = parseCustomComponents(f.get("reimbursementItems"));

        return new PayrollCalculator.CalculationInput(
                annualCtcPaise, basicOverride, periodStd, paidDays, otHours,
                stipend, medical, bonus, extraEarn, pfEligible, empPfOverride, erPfOverride,
                ptApplicable, ptOverride, tds, extraDed, reimbursement, reimbItems, currency);
    }

    @SuppressWarnings("unchecked")
    private static List<PayrollCalculator.CustomComponent> parseCustomComponents(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List)) throw new IllegalArgumentException("Custom components must be an array");
        List<PayrollCalculator.CustomComponent> out = new ArrayList<>();
        for (Object item : (List<Object>) raw) {
            if (!(item instanceof Map)) throw new IllegalArgumentException("Custom component must be an object");
            Map<String, Object> m = (Map<String, Object>) item;
            String code = m.get("code") != null ? String.valueOf(m.get("code")) : String.valueOf(m.getOrDefault("label", ""));
            String label = String.valueOf(m.getOrDefault("label", ""));
            long amt = new BigDecimal(String.valueOf(m.get("amountPaise"))).longValueExact();
            out.add(new PayrollCalculator.CustomComponent(code, label, amt));
        }
        return out;
    }

    private void sanitizeRunItemRow(Map<String, Object> row, boolean isHr) {
        String pan = (String) row.remove("panNumber");
        String uan = (String) row.remove("uanNumber");
        String pf = (String) row.remove("pfNumber");
        String bank = (String) row.remove("bankName");
        String ifsc = (String) row.remove("ifscCode");
        String acct = (String) row.remove("accountNumber");
        row.remove("inputsJson");

        if (isHr) {
            row.put("panNumberMasked", PayrollMasking.maskPan(pan));
            row.put("uanNumberMasked", PayrollMasking.maskUan(uan));
            row.put("pfNumber", PayrollMasking.displayOrNa(pf));
            row.put("bankName", PayrollMasking.displayOrNa(bank));
            row.put("ifscCode", PayrollMasking.displayOrNa(ifsc));
            row.put("accountNumberMasked", PayrollMasking.maskBankAccount(acct));
        } else {
            // MANAGER scope: strictly strip sensitive statutory/bank fields and internal CTC/employer PF
            row.remove("annualCtcPaise");
            row.remove("employerPfPaise");
        }
    }

    private static Map<String, Object> formatPreviewMap(UUID periodId, UUID employeeId, PayrollCalculator.CalculationResult c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dryRun", true);
        m.put("periodId", periodId);
        m.put("employeeId", employeeId);
        m.put("ruleVersion", c.ruleVersion);
        m.put("annualCtcPaise", c.annualCtcPaise);
        m.put("monthlyBasicPaise", c.monthlyBasicPaise);
        m.put("standardDays", c.standardDays);
        m.put("paidDays", c.paidDays);
        m.put("overtimeHours", c.overtimeHours);
        m.put("proratedBasicPaise", c.proratedBasicPaise);
        m.put("hraPaise", c.hraPaise);
        m.put("taPaise", c.taPaise);
        m.put("daPaise", c.daPaise);
        m.put("overtimeAllowancePaise", c.overtimeAllowancePaise);
        m.put("bonusPaise", c.bonusPaise);
        m.put("grossEarningsPaise", c.grossEarningsPaise);
        m.put("employerPfPaise", c.employerPfPaise);
        m.put("employeePfPaise", c.employeePfPaise);
        m.put("professionalTaxPaise", c.professionalTaxPaise);
        m.put("tdsPaise", c.tdsPaise);
        m.put("totalDeductionsPaise", c.totalDeductionsPaise);
        m.put("netPayPaise", c.netPayPaise);
        m.put("reimbursementPaise", c.reimbursementPaise);
        m.put("netTransferPaise", c.netTransferPaise);
        m.put("currency", c.currency);
        m.put("amountInWords", c.amountInWords);
        m.put("lineItems", c.lineItems);
        return m;
    }

    private String toJson(Object obj) {
        try {
            return json.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize payroll JSON", ex);
        }
    }

    private static LocalDate toLocalDate(Object d) {
        if (d instanceof LocalDate) return (LocalDate) d;
        if (d instanceof Date) return ((Date) d).toLocalDate();
        return LocalDate.parse(String.valueOf(d));
    }

    private void requireHrOrAdmin() {
        if (!store.isHrOrAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "HR or Admin permission required");
        }
    }
}
