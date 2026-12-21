package com.kanishk.hrm.payroll;

import com.kanishk.hrm.Fields;
import com.kanishk.hrm.Store;
import java.math.BigDecimal;
import java.time.LocalDate;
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
public class PayrollConfigService {

    private final Store store;

    public PayrollConfigService(Store store) {
        this.store = store;
    }

    public Map<String, Object> ensureActiveDefaultRule() {
        List<Map<String, Object>> existing = store.rows(
                "select * from hr_payroll_rule where active=true order by rule_version desc");
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        List<Map<String, Object>> any = store.rows("select * from hr_payroll_rule order by rule_version desc");
        if (!any.isEmpty()) {
            return any.get(0);
        }
        PayrollCalculator.RuleConfig def = PayrollCalculator.RuleConfig.defaultKanishkRule();
        UUID id = UUID.randomUUID();
        store.db.update(
                "insert into hr_payroll_rule (id, rule_version, rule_name, company_legal_name, standard_month_days,"
                        + " standard_daily_hours, basic_pct_of_monthly_ctc, hra_pct_of_basic, ta_pct_of_basic,"
                        + " da_pct_of_basic, prorate_allowances, employee_pf_pct_of_basic, employer_pf_pct_of_basic,"
                        + " pf_wage_ceiling_paise, default_professional_tax_paise, overtime_multiplier, active, notes, created_by)"
                        + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id,
                def.ruleVersion,
                def.ruleName,
                def.companyLegalName,
                def.standardMonthDays,
                def.standardDailyHours,
                def.basicPctOfMonthlyCtc,
                def.hraPctOfBasic,
                def.taPctOfBasic,
                def.daPctOfBasic,
                def.prorateAllowances,
                def.employeePfPctOfBasic,
                def.employerPfPctOfBasic,
                def.pfWageCeilingPaise,
                def.defaultProfessionalTaxPaise,
                def.overtimeMultiplier,
                true,
                "Default rule seeded from Kanishk reference workbook formulas; verify statutory PF/PT/TDS policies with HR.",
                store.user());
        return store.one("select * from hr_payroll_rule where id=?", id);
    }

    public List<Map<String, Object>> listRules() {
        requireHrOrAdmin();
        ensureActiveDefaultRule();
        return store.rows("select * from hr_payroll_rule order by rule_version desc");
    }

    public Map<String, Object> createRule(Fields f) {
        requireHrOrAdmin();
        ensureActiveDefaultRule();
        Integer maxVer = store.db.queryForObject("select coalesce(max(rule_version), 0) from hr_payroll_rule", Integer.class);
        int nextVersion = (maxVer == null ? 0 : maxVer) + 1;

        String ruleName = f.text("ruleName");
        String companyName = f.optional("companyLegalName") != null
                ? f.optional("companyLegalName")
                : "Kanishk Services Private Limited";
        BigDecimal stdDays = f.optionalDecimal("standardMonthDays", new BigDecimal("1"), new BigDecimal("31"), new BigDecimal("30.00"));
        BigDecimal stdHours = f.optionalDecimal("standardDailyHours", new BigDecimal("1"), new BigDecimal("24"), new BigDecimal("8.00"));
        BigDecimal basicPct = f.optionalDecimal("basicPctOfMonthlyCtc", new BigDecimal("1"), new BigDecimal("100"), new BigDecimal("60.0000"));
        BigDecimal hraPct = f.optionalDecimal("hraPctOfBasic", BigDecimal.ZERO, new BigDecimal("200"), new BigDecimal("40.0000"));
        BigDecimal taPct = f.optionalDecimal("taPctOfBasic", BigDecimal.ZERO, new BigDecimal("200"), new BigDecimal("10.0000"));
        BigDecimal daPct = f.optionalDecimal("daPctOfBasic", BigDecimal.ZERO, new BigDecimal("200"), new BigDecimal("10.0000"));
        boolean prorateAllowances = f.optionalBool("prorateAllowances", false);
        BigDecimal empPfPct = f.optionalDecimal("employeePfPctOfBasic", BigDecimal.ZERO, new BigDecimal("100"), new BigDecimal("12.0000"));
        BigDecimal erPfPct = f.optionalDecimal("employerPfPctOfBasic", BigDecimal.ZERO, new BigDecimal("100"), new BigDecimal("12.0000"));
        Long pfCeiling = f.optionalNumber("pfWageCeilingPaise", 1L, 1_000_000_000L);
        Long defaultPt = f.optionalNumber("defaultProfessionalTaxPaise", 0L, 10_000_000L);
        BigDecimal otMult = f.optionalDecimal("overtimeMultiplier", new BigDecimal("0.1"), new BigDecimal("10"), new BigDecimal("1.0000"));
        String notes = f.optional("notes");

        UUID id = UUID.randomUUID();
        store.db.update(
                "insert into hr_payroll_rule (id, rule_version, rule_name, company_legal_name, standard_month_days,"
                        + " standard_daily_hours, basic_pct_of_monthly_ctc, hra_pct_of_basic, ta_pct_of_basic,"
                        + " da_pct_of_basic, prorate_allowances, employee_pf_pct_of_basic, employer_pf_pct_of_basic,"
                        + " pf_wage_ceiling_paise, default_professional_tax_paise, overtime_multiplier, active, notes, created_by)"
                        + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, nextVersion, ruleName, companyName, stdDays, stdHours, basicPct, hraPct, taPct, daPct,
                prorateAllowances, empPfPct, erPfPct, pfCeiling, defaultPt == null ? 20_000L : defaultPt,
                otMult, true, notes, store.user());
        store.audit("payroll_rule", id, "CREATED_V" + nextVersion);
        return store.one("select * from hr_payroll_rule where id=?", id);
    }

    public PayrollCalculator.RuleConfig toRuleConfig(Map<String, Object> row) {
        Object ceilingObj = row.get("pfWageCeilingPaise");
        Long ceiling = ceilingObj == null ? null : ((Number) ceilingObj).longValue();
        return new PayrollCalculator.RuleConfig(
                ((Number) row.get("ruleVersion")).intValue(),
                String.valueOf(row.get("ruleName")),
                String.valueOf(row.get("companyLegalName")),
                toBigDecimal(row.get("standardMonthDays")),
                toBigDecimal(row.get("standardDailyHours")),
                toBigDecimal(row.get("basicPctOfMonthlyCtc")),
                toBigDecimal(row.get("hraPctOfBasic")),
                toBigDecimal(row.get("taPctOfBasic")),
                toBigDecimal(row.get("daPctOfBasic")),
                Boolean.TRUE.equals(row.get("prorateAllowances")),
                toBigDecimal(row.get("employeePfPctOfBasic")),
                toBigDecimal(row.get("employerPfPctOfBasic")),
                ceiling,
                ((Number) row.get("defaultProfessionalTaxPaise")).longValue(),
                toBigDecimal(row.get("overtimeMultiplier"))
        );
    }

    public List<Map<String, Object>> listProfiles() {
        requireHrOrAdmin();
        List<Map<String, Object>> rows = store.rows(
                "select e.id as employee_id, e.employee_code, e.full_name, e.position, e.hire_date, d.name as department_name,"
                        + " p.work_location, p.pan_number, p.uan_number, p.pf_number, p.bank_name, p.ifsc_code, p.account_number, p.updated_at"
                        + " from hr_employee e"
                        + " join hr_department d on d.id = e.department_id"
                        + " left join hr_employee_payroll_profile p on p.employee_id = e.id"
                        + " order by e.full_name");
        rows.forEach(this::applyProfileMasking);
        return rows;
    }

    public Map<String, Object> getProfile(UUID employeeId) {
        requireHrOrAdmin();
        Map<String, Object> row = store.one(
                "select e.id as employee_id, e.employee_code, e.full_name, e.position, e.hire_date, d.name as department_name,"
                        + " p.work_location, p.pan_number, p.uan_number, p.pf_number, p.bank_name, p.ifsc_code, p.account_number, p.updated_at"
                        + " from hr_employee e"
                        + " join hr_department d on d.id = e.department_id"
                        + " left join hr_employee_payroll_profile p on p.employee_id = e.id"
                        + " where e.id = ?",
                employeeId);
        applyProfileMasking(row);
        return row;
    }

    public Map<String, Object> upsertProfile(UUID employeeId, Fields f) {
        requireHrOrAdmin();
        store.one("select id from hr_employee where id=? for update", employeeId);

        List<Map<String, Object>> existingRows = store.rows(
                "select * from hr_employee_payroll_profile where employee_id=?", employeeId);
        Map<String, Object> prev = existingRows.isEmpty() ? Map.of() : existingRows.get(0);

        String location = f.containsKey("workLocation") ? f.optional("workLocation") : (String) prev.get("workLocation");
        String pan = f.containsKey("panNumber")
                ? normalizeUpper(PayrollMasking.normalizeNullableIdentifier(f.optional("panNumber")))
                : (String) prev.get("panNumber");
        String uan = f.containsKey("uanNumber")
                ? PayrollMasking.normalizeNullableIdentifier(f.optional("uanNumber"))
                : (String) prev.get("uanNumber");
        String pf = f.containsKey("pfNumber")
                ? PayrollMasking.normalizeNullableIdentifier(f.optional("pfNumber"))
                : (String) prev.get("pfNumber");
        String bank = f.containsKey("bankName")
                ? PayrollMasking.normalizeNullableIdentifier(f.optional("bankName"))
                : (String) prev.get("bankName");
        String ifsc = f.containsKey("ifscCode")
                ? normalizeUpper(PayrollMasking.normalizeNullableIdentifier(f.optional("ifscCode")))
                : (String) prev.get("ifscCode");
        String acct = f.containsKey("accountNumber")
                ? PayrollMasking.normalizeNullableIdentifier(f.optional("accountNumber"))
                : (String) prev.get("accountNumber");

        if (prev.isEmpty()) {
            store.db.update(
                    "insert into hr_employee_payroll_profile"
                            + " (employee_id, work_location, pan_number, uan_number, pf_number, bank_name, ifsc_code, account_number, updated_by, updated_at)"
                            + " values (?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                    employeeId, location, pan, uan, pf, bank, ifsc, acct, store.user());
        } else {
            store.db.update(
                    "update hr_employee_payroll_profile set work_location=?, pan_number=?, uan_number=?, pf_number=?,"
                            + " bank_name=?, ifsc_code=?, account_number=?, updated_by=?, updated_at=CURRENT_TIMESTAMP"
                            + " where employee_id=?",
                    location, pan, uan, pf, bank, ifsc, acct, store.user(), employeeId);
        }
        store.audit("payroll_profile", employeeId, "UPDATED");
        return getProfile(employeeId);
    }

    public List<Map<String, Object>> listSalaryStructures(UUID employeeId) {
        requireHrOrAdmin();
        String sql = "select s.*, e.employee_code, e.full_name as employee_name, d.name as department_name"
                + " from hr_salary_structure s"
                + " join hr_employee e on e.id = s.employee_id"
                + " join hr_department d on d.id = e.department_id";
        if (employeeId != null) {
            return store.rows(sql + " where s.employee_id=? order by s.effective_from desc", employeeId);
        }
        return store.rows(sql + " order by e.full_name, s.effective_from desc");
    }

    public Map<String, Object> createSalaryStructure(Fields f) {
        requireHrOrAdmin();
        UUID employeeId = f.id("employeeId");
        store.one("select id from hr_employee where id=? for update", employeeId);

        LocalDate effectiveFrom = f.date("effectiveFrom");
        LocalDate effectiveTo = f.optionalDate("effectiveTo");
        if (effectiveTo != null && effectiveTo.isBefore(effectiveFrom)) {
            throw new IllegalArgumentException("effectiveTo cannot be before effectiveFrom");
        }
        long annualCtcPaise = f.number("annualCtcPaise", 0L, 100_000_000_000L);
        Long basicOverride = f.optionalNumber("monthlyBasicOverridePaise", 0L, 10_000_000_000L);
        Long stipend = f.optionalNumber("stipendPaise", 0L, 10_000_000_000L);
        Long medical = f.optionalNumber("medicalAllowancePaise", 0L, 10_000_000_000L);
        boolean pfEligible = f.optionalBool("pfEligible", true);
        boolean ptApplicable = f.optionalBool("ptApplicable", true);
        Long defaultTds = f.optionalNumber("defaultTdsPaise", 0L, 10_000_000_000L);
        String currency = f.optional("currency") != null ? f.optional("currency").toUpperCase(Locale.ROOT) : "INR";
        String notes = f.optional("notes");

        // Automatically close open-ended prior structures starting strictly before effectiveFrom
        store.db.update(
                "update hr_salary_structure set effective_to=? where employee_id=? and effective_to is null and effective_from < ?",
                effectiveFrom.minusDays(1), employeeId, effectiveFrom);

        UUID id = UUID.randomUUID();
        store.db.update(
                "insert into hr_salary_structure (id, employee_id, effective_from, effective_to, annual_ctc_paise,"
                        + " monthly_basic_override_paise, stipend_paise, medical_allowance_paise, pf_eligible,"
                        + " pt_applicable, default_tds_paise, currency, active, notes, created_by)"
                        + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, employeeId, effectiveFrom, effectiveTo, annualCtcPaise, basicOverride,
                stipend == null ? 0L : stipend,
                medical == null ? 0L : medical,
                pfEligible, ptApplicable,
                defaultTds == null ? 0L : defaultTds,
                currency, true, notes, store.user());
        store.audit("salary_structure", id, "CREATED");
        return store.one(
                "select s.*, e.employee_code, e.full_name as employee_name, d.name as department_name"
                        + " from hr_salary_structure s"
                        + " join hr_employee e on e.id = s.employee_id"
                        + " join hr_department d on d.id = e.department_id"
                        + " where s.id=?",
                id);
    }

    public Map<String, Object> findApplicableStructure(UUID employeeId, LocalDate periodEndDate) {
        List<Map<String, Object>> matches = store.rows(
                "select * from hr_salary_structure"
                        + " where employee_id=? and active=true and effective_from<=?"
                        + " and (effective_to is null or effective_to>=?)"
                        + " order by effective_from desc limit 1",
                employeeId, periodEndDate, periodEndDate);
        return matches.isEmpty() ? null : matches.get(0);
    }

    public List<Map<String, Object>> listManagerAssignments() {
        String sql = "select ma.*, m.full_name as manager_name, m.employee_code as manager_code,"
                + " e.full_name as employee_name, e.employee_code, d.name as department_name"
                + " from hr_manager_assignment ma"
                + " join hr_employee m on m.id = ma.manager_employee_id"
                + " join hr_employee e on e.id = ma.employee_id"
                + " join hr_department d on d.id = e.department_id";
        if (store.isHrOrAdmin()) {
            return store.rows(sql + " order by ma.active desc, m.full_name, e.full_name");
        }
        if (store.isManager()) {
            return store.rows(sql + " where ma.manager_employee_id=? and ma.active=true order by e.full_name",
                    store.employee());
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied");
    }

    public Map<String, Object> assignManager(Fields f) {
        requireHrOrAdmin();
        UUID managerEmpId = f.id("managerEmployeeId");
        UUID targetEmpId = f.id("employeeId");
        if (managerEmpId.equals(targetEmpId)) {
            throw new IllegalArgumentException("An employee cannot be assigned as their own manager");
        }
        store.one("select id from hr_employee where id=?", managerEmpId);
        store.one("select id from hr_employee where id=?", targetEmpId);
        boolean canReview = f.optionalBool("canReviewPayroll", true);

        List<Map<String, Object>> existing = store.rows(
                "select id from hr_manager_assignment where manager_employee_id=? and employee_id=? for update",
                managerEmpId, targetEmpId);
        UUID id;
        if (!existing.isEmpty()) {
            id = (UUID) existing.get(0).get("id");
            store.db.update(
                    "update hr_manager_assignment set active=true, can_review_payroll=?, assigned_by=?,"
                            + " assigned_at=CURRENT_TIMESTAMP, revoked_at=null where id=?",
                    canReview, store.user(), id);
        } else {
            id = UUID.randomUUID();
            store.db.update(
                    "insert into hr_manager_assignment (id, manager_employee_id, employee_id, active, can_review_payroll, assigned_by)"
                            + " values (?,?,?,?,?,?)",
                    id, managerEmpId, targetEmpId, true, canReview, store.user());
        }
        store.audit("manager_assignment", id, "ASSIGNED");
        return store.one(
                "select ma.*, m.full_name as manager_name, m.employee_code as manager_code,"
                        + " e.full_name as employee_name, e.employee_code, d.name as department_name"
                        + " from hr_manager_assignment ma"
                        + " join hr_employee m on m.id = ma.manager_employee_id"
                        + " join hr_employee e on e.id = ma.employee_id"
                        + " join hr_department d on d.id = e.department_id where ma.id=?",
                id);
    }

    public Map<String, Object> revokeManagerAssignment(UUID id) {
        requireHrOrAdmin();
        store.one("select id from hr_manager_assignment where id=? for update", id);
        store.db.update("update hr_manager_assignment set active=false, revoked_at=CURRENT_TIMESTAMP where id=?", id);
        store.audit("manager_assignment", id, "REVOKED");
        return Map.of("id", id, "active", false);
    }

    public boolean isManagerAssignedToEmployee(UUID managerEmployeeId, UUID targetEmployeeId, boolean requireReviewPermission) {
        String sql = "select count(*) from hr_manager_assignment where manager_employee_id=? and employee_id=? and active=true"
                + (requireReviewPermission ? " and can_review_payroll=true" : "");
        Long count = store.db.queryForObject(sql, Long.class, managerEmployeeId, targetEmployeeId);
        return count != null && count > 0;
    }

    private void applyProfileMasking(Map<String, Object> row) {
        String pan = (String) row.remove("panNumber");
        String uan = (String) row.remove("uanNumber");
        String acct = (String) row.remove("accountNumber");
        row.put("panNumberMasked", PayrollMasking.maskPan(pan));
        row.put("uanNumberMasked", PayrollMasking.maskUan(uan));
        row.put("accountNumberMasked", PayrollMasking.maskBankAccount(acct));
        row.put("pfNumber", PayrollMasking.displayOrNa((String) row.get("pfNumber")));
        row.put("bankName", PayrollMasking.displayOrNa((String) row.get("bankName")));
        row.put("ifscCode", PayrollMasking.displayOrNa((String) row.get("ifscCode")));
        row.put("workLocation", PayrollMasking.displayOrNa((String) row.get("workLocation")));
        row.put("hasBankDetails", acct != null && !acct.isBlank());
        row.put("hasPan", pan != null && !pan.isBlank());
    }

    private void requireHrOrAdmin() {
        if (!store.isHrOrAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "HR or Admin permission required");
        }
    }

    private static String normalizeUpper(String s) {
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }

    private static BigDecimal toBigDecimal(Object val) {
        if (val instanceof BigDecimal) return (BigDecimal) val;
        return new BigDecimal(String.valueOf(val));
    }
}
