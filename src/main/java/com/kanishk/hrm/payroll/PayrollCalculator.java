package com.kanishk.hrm.payroll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Centralized, exact-arithmetic payroll calculation engine for Kanishk Services Private Limited.
 *
 * All monetary amounts are represented in integer paise (1 INR = 100 paise).
 * Intermediate fractional ratios use BigDecimal at scale 12 and round explicitly
 * with RoundingMode.HALF_UP to integer paise.
 *
 * Key invariants:
 * - Employer PF is tracked separately and NEVER deducted from employee take-home pay.
 * - Reimbursements are NEVER added to Gross Earnings and NEVER double-counted;
 *   Final Net Transfer = Net Pay + Total Reimbursement.
 * - TDS uses verified HR input (never claiming the workbook's CTC-slab shortcut is statutory tax law).
 */
public final class PayrollCalculator {

    private static final int INTERMEDIATE_SCALE = 12;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);
    private static final BigDecimal MAX_OVERTIME_HOURS = BigDecimal.valueOf(744);

    public static final class RuleConfig {
        public final int ruleVersion;
        public final String ruleName;
        public final String companyLegalName;
        public final BigDecimal standardMonthDays;
        public final BigDecimal standardDailyHours;
        public final BigDecimal basicPctOfMonthlyCtc;
        public final BigDecimal hraPctOfBasic;
        public final BigDecimal taPctOfBasic;
        public final BigDecimal daPctOfBasic;
        public final boolean prorateAllowances;
        public final BigDecimal employeePfPctOfBasic;
        public final BigDecimal employerPfPctOfBasic;
        public final Long pfWageCeilingPaise;
        public final long defaultProfessionalTaxPaise;
        public final BigDecimal overtimeMultiplier;

        public RuleConfig(
                int ruleVersion,
                String ruleName,
                String companyLegalName,
                BigDecimal standardMonthDays,
                BigDecimal standardDailyHours,
                BigDecimal basicPctOfMonthlyCtc,
                BigDecimal hraPctOfBasic,
                BigDecimal taPctOfBasic,
                BigDecimal daPctOfBasic,
                boolean prorateAllowances,
                BigDecimal employeePfPctOfBasic,
                BigDecimal employerPfPctOfBasic,
                Long pfWageCeilingPaise,
                long defaultProfessionalTaxPaise,
                BigDecimal overtimeMultiplier) {
            this.ruleVersion = ruleVersion;
            this.ruleName = ruleName;
            this.companyLegalName = companyLegalName;
            this.standardMonthDays = standardMonthDays;
            this.standardDailyHours = standardDailyHours;
            this.basicPctOfMonthlyCtc = basicPctOfMonthlyCtc;
            this.hraPctOfBasic = hraPctOfBasic;
            this.taPctOfBasic = taPctOfBasic;
            this.daPctOfBasic = daPctOfBasic;
            this.prorateAllowances = prorateAllowances;
            this.employeePfPctOfBasic = employeePfPctOfBasic;
            this.employerPfPctOfBasic = employerPfPctOfBasic;
            this.pfWageCeilingPaise = pfWageCeilingPaise;
            this.defaultProfessionalTaxPaise = defaultProfessionalTaxPaise;
            this.overtimeMultiplier = overtimeMultiplier;
        }

        public static RuleConfig defaultKanishkRule() {
            return new RuleConfig(
                    1,
                    "Kanishk Standard CTC Payroll Rule v1",
                    "Kanishk Services Private Limited",
                    new BigDecimal("30.00"),
                    new BigDecimal("8.00"),
                    new BigDecimal("60.0000"),
                    new BigDecimal("40.0000"),
                    new BigDecimal("10.0000"),
                    new BigDecimal("10.0000"),
                    false, // Workbook: HRA/TA/DA and PF use full monthly basic (HR to confirm)
                    new BigDecimal("12.0000"),
                    new BigDecimal("12.0000"),
                    null,
                    20_000L, // INR 200.00
                    new BigDecimal("1.0000")
            );
        }
    }

    public static final class CustomComponent {
        public final String code;
        public final String label;
        public final long amountPaise;

        public CustomComponent(String code, String label, long amountPaise) {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("Component code is required");
            }
            if (label == null || label.isBlank()) {
                throw new IllegalArgumentException("Component label is required");
            }
            if (amountPaise < 0) {
                throw new IllegalArgumentException("Component amount cannot be negative: " + code);
            }
            this.code = code.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
            this.label = label.trim();
            this.amountPaise = amountPaise;
        }
    }

    public static final class CalculationInput {
        public final long annualCtcPaise;
        public final Long monthlyBasicOverridePaise;
        public final BigDecimal standardDaysOverride;
        public final BigDecimal paidDays;
        public final BigDecimal overtimeHours;
        public final long stipendPaise;
        public final long medicalAllowancePaise;
        public final long bonusPaise;
        public final List<CustomComponent> additionalEarnings;
        public final boolean pfEligible;
        public final Long employeePfOverridePaise;
        public final Long employerPfOverridePaise;
        public final boolean ptApplicable;
        public final Long professionalTaxOverridePaise;
        public final long tdsPaise;
        public final List<CustomComponent> otherDeductions;
        public final Long reimbursementPaise;
        public final List<CustomComponent> reimbursementItems;
        public final String currency;

        public CalculationInput(
                long annualCtcPaise,
                Long monthlyBasicOverridePaise,
                BigDecimal standardDaysOverride,
                BigDecimal paidDays,
                BigDecimal overtimeHours,
                long stipendPaise,
                long medicalAllowancePaise,
                long bonusPaise,
                List<CustomComponent> additionalEarnings,
                boolean pfEligible,
                Long employeePfOverridePaise,
                Long employerPfOverridePaise,
                boolean ptApplicable,
                Long professionalTaxOverridePaise,
                long tdsPaise,
                List<CustomComponent> otherDeductions,
                Long reimbursementPaise,
                List<CustomComponent> reimbursementItems,
                String currency) {
            this.annualCtcPaise = annualCtcPaise;
            this.monthlyBasicOverridePaise = monthlyBasicOverridePaise;
            this.standardDaysOverride = standardDaysOverride;
            this.paidDays = paidDays;
            this.overtimeHours = overtimeHours == null ? BigDecimal.ZERO : overtimeHours;
            this.stipendPaise = stipendPaise;
            this.medicalAllowancePaise = medicalAllowancePaise;
            this.bonusPaise = bonusPaise;
            this.additionalEarnings = additionalEarnings == null ? List.of() : List.copyOf(additionalEarnings);
            this.pfEligible = pfEligible;
            this.employeePfOverridePaise = employeePfOverridePaise;
            this.employerPfOverridePaise = employerPfOverridePaise;
            this.ptApplicable = ptApplicable;
            this.professionalTaxOverridePaise = professionalTaxOverridePaise;
            this.tdsPaise = tdsPaise;
            this.otherDeductions = otherDeductions == null ? List.of() : List.copyOf(otherDeductions);
            this.reimbursementPaise = reimbursementPaise;
            this.reimbursementItems = reimbursementItems == null ? List.of() : List.copyOf(reimbursementItems);
            this.currency = (currency == null || currency.isBlank()) ? "INR" : Currency.getInstance(currency.trim().toUpperCase(Locale.ROOT)).getCurrencyCode();
        }
    }

    public static final class LineItem {
        public final String category;
        public final String code;
        public final String label;
        public final long amountPaise;
        public final String displayValue;
        public final int sortOrder;

        public LineItem(String category, String code, String label, long amountPaise, String displayValue, int sortOrder) {
            this.category = category;
            this.code = code;
            this.label = label;
            this.amountPaise = amountPaise;
            this.displayValue = displayValue;
            this.sortOrder = sortOrder;
        }
    }

    public static final class CalculationResult {
        public final int ruleVersion;
        public final long annualCtcPaise;
        public final long monthlyBasicPaise;
        public final BigDecimal standardDays;
        public final BigDecimal paidDays;
        public final BigDecimal overtimeHours;
        public final long proratedBasicPaise;
        public final long hraPaise;
        public final long taPaise;
        public final long daPaise;
        public final long overtimeAllowancePaise;
        public final long stipendPaise;
        public final long medicalAllowancePaise;
        public final long bonusPaise;
        public final long additionalEarningsPaise;
        public final long grossEarningsPaise;
        public final boolean pfApplicable;
        public final long employerPfPaise;
        public final long employeePfPaise;
        public final long professionalTaxPaise;
        public final long tdsPaise;
        public final long otherDeductionsPaise;
        public final long totalDeductionsPaise;
        public final long netPayPaise;
        public final long reimbursementPaise;
        public final long netTransferPaise;
        public final String currency;
        public final String amountInWords;
        public final List<LineItem> lineItems;
        public final Map<String, Object> auditInputs;

        CalculationResult(
                int ruleVersion,
                long annualCtcPaise,
                long monthlyBasicPaise,
                BigDecimal standardDays,
                BigDecimal paidDays,
                BigDecimal overtimeHours,
                long proratedBasicPaise,
                long hraPaise,
                long taPaise,
                long daPaise,
                long overtimeAllowancePaise,
                long stipendPaise,
                long medicalAllowancePaise,
                long bonusPaise,
                long additionalEarningsPaise,
                long grossEarningsPaise,
                boolean pfApplicable,
                long employerPfPaise,
                long employeePfPaise,
                long professionalTaxPaise,
                long tdsPaise,
                long otherDeductionsPaise,
                long totalDeductionsPaise,
                long netPayPaise,
                long reimbursementPaise,
                long netTransferPaise,
                String currency,
                String amountInWords,
                List<LineItem> lineItems,
                Map<String, Object> auditInputs) {
            this.ruleVersion = ruleVersion;
            this.annualCtcPaise = annualCtcPaise;
            this.monthlyBasicPaise = monthlyBasicPaise;
            this.standardDays = standardDays;
            this.paidDays = paidDays;
            this.overtimeHours = overtimeHours;
            this.proratedBasicPaise = proratedBasicPaise;
            this.hraPaise = hraPaise;
            this.taPaise = taPaise;
            this.daPaise = daPaise;
            this.overtimeAllowancePaise = overtimeAllowancePaise;
            this.stipendPaise = stipendPaise;
            this.medicalAllowancePaise = medicalAllowancePaise;
            this.bonusPaise = bonusPaise;
            this.additionalEarningsPaise = additionalEarningsPaise;
            this.grossEarningsPaise = grossEarningsPaise;
            this.pfApplicable = pfApplicable;
            this.employerPfPaise = employerPfPaise;
            this.employeePfPaise = employeePfPaise;
            this.professionalTaxPaise = professionalTaxPaise;
            this.tdsPaise = tdsPaise;
            this.otherDeductionsPaise = otherDeductionsPaise;
            this.totalDeductionsPaise = totalDeductionsPaise;
            this.netPayPaise = netPayPaise;
            this.reimbursementPaise = reimbursementPaise;
            this.netTransferPaise = netTransferPaise;
            this.currency = currency;
            this.amountInWords = amountInWords;
            this.lineItems = Collections.unmodifiableList(lineItems);
            this.auditInputs = Collections.unmodifiableMap(auditInputs);
        }
    }

    public CalculationResult calculate(RuleConfig rule, CalculationInput in) {
        if (rule == null) {
            throw new IllegalArgumentException("Payroll rule configuration is required");
        }
        if (in == null) {
            throw new IllegalArgumentException("Payroll calculation input is required");
        }
        validateInputs(rule, in);

        BigDecimal standardDays = (in.standardDaysOverride != null ? in.standardDaysOverride : rule.standardMonthDays)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal paidDays = in.paidDays.setScale(2, RoundingMode.HALF_UP);
        BigDecimal overtimeHours = in.overtimeHours.setScale(2, RoundingMode.HALF_UP);

        if (paidDays.compareTo(standardDays) > 0) {
            throw new IllegalArgumentException("Paid days cannot exceed period standard days");
        }

        // 1. Monthly Full Basic = round((annualCtc / 12) * (basicPct / 100)) or explicit override
        long monthlyBasicPaise;
        if (in.monthlyBasicOverridePaise != null) {
            monthlyBasicPaise = in.monthlyBasicOverridePaise;
        } else {
            BigDecimal monthlyCtc = BigDecimal.valueOf(in.annualCtcPaise)
                    .divide(TWELVE, INTERMEDIATE_SCALE, RoundingMode.HALF_UP);
            monthlyBasicPaise = roundPaise(monthlyCtc
                    .multiply(rule.basicPctOfMonthlyCtc)
                    .divide(HUNDRED, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));
        }

        // 2. Prorated Basic = round((monthlyBasic * paidDays) / standardDays)
        long proratedBasicPaise = roundPaise(BigDecimal.valueOf(monthlyBasicPaise)
                .multiply(paidDays)
                .divide(standardDays, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));

        // 3. Allowances (HRA, TA, DA, Stipend, Medical)
        long allowanceBasePaise = rule.prorateAllowances ? proratedBasicPaise : monthlyBasicPaise;
        long hraPaise = percentageOf(allowanceBasePaise, rule.hraPctOfBasic);
        long taPaise = percentageOf(allowanceBasePaise, rule.taPctOfBasic);
        long daPaise = percentageOf(allowanceBasePaise, rule.daPctOfBasic);

        long stipendEarnedPaise = rule.prorateAllowances
                ? roundPaise(BigDecimal.valueOf(in.stipendPaise).multiply(paidDays).divide(standardDays, INTERMEDIATE_SCALE, RoundingMode.HALF_UP))
                : in.stipendPaise;
        long medicalEarnedPaise = rule.prorateAllowances
                ? roundPaise(BigDecimal.valueOf(in.medicalAllowancePaise).multiply(paidDays).divide(standardDays, INTERMEDIATE_SCALE, RoundingMode.HALF_UP))
                : in.medicalAllowancePaise;

        // 4. Overtime Allowance = round((monthlyBasic / standardDays / standardDailyHours) * overtimeHours * multiplier)
        BigDecimal otDenominator = standardDays.multiply(rule.standardDailyHours);
        long overtimeAllowancePaise = overtimeHours.signum() == 0 ? 0L : roundPaise(
                BigDecimal.valueOf(monthlyBasicPaise)
                        .multiply(overtimeHours)
                        .multiply(rule.overtimeMultiplier)
                        .divide(otDenominator, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));

        long bonusPaise = in.bonusPaise;
        long additionalEarningsPaise = 0L;
        for (CustomComponent item : in.additionalEarnings) {
            additionalEarningsPaise = Math.addExact(additionalEarningsPaise, item.amountPaise);
        }

        // 5. Gross Earnings (NEVER includes reimbursements or employer PF)
        long grossEarningsPaise = Math.addExact(proratedBasicPaise,
                Math.addExact(hraPaise,
                        Math.addExact(taPaise,
                                Math.addExact(daPaise,
                                        Math.addExact(overtimeAllowancePaise,
                                                Math.addExact(stipendEarnedPaise,
                                                        Math.addExact(medicalEarnedPaise,
                                                                Math.addExact(bonusPaise, additionalEarningsPaise))))))));

        // 6. Employee PF & Employer PF (calculated separately; Employer PF never deducted from take-home)
        boolean pfApplicable = in.pfEligible;
        long employeePfPaise;
        long employerPfPaise;
        if (!pfApplicable) {
            employeePfPaise = in.employeePfOverridePaise != null ? in.employeePfOverridePaise : 0L;
            employerPfPaise = in.employerPfOverridePaise != null ? in.employerPfOverridePaise : 0L;
            if (employeePfPaise > 0) {
                pfApplicable = true;
            }
        } else {
            long pfBase = rule.prorateAllowances ? proratedBasicPaise : monthlyBasicPaise;
            if (rule.pfWageCeilingPaise != null && rule.pfWageCeilingPaise > 0) {
                pfBase = Math.min(pfBase, rule.pfWageCeilingPaise);
            }
            employeePfPaise = in.employeePfOverridePaise != null
                    ? in.employeePfOverridePaise
                    : percentageOf(pfBase, rule.employeePfPctOfBasic);
            employerPfPaise = in.employerPfOverridePaise != null
                    ? in.employerPfOverridePaise
                    : percentageOf(pfBase, rule.employerPfPctOfBasic);
        }

        // 7. Professional Tax, TDS, and Other Deductions
        long professionalTaxPaise;
        if (in.professionalTaxOverridePaise != null) {
            professionalTaxPaise = in.professionalTaxOverridePaise;
        } else if (!in.ptApplicable || grossEarningsPaise == 0L) {
            professionalTaxPaise = 0L;
        } else {
            professionalTaxPaise = rule.defaultProfessionalTaxPaise;
        }

        long tdsPaise = in.tdsPaise;
        long otherDeductionsPaise = 0L;
        for (CustomComponent item : in.otherDeductions) {
            otherDeductionsPaise = Math.addExact(otherDeductionsPaise, item.amountPaise);
        }

        long totalDeductionsPaise = Math.addExact(employeePfPaise,
                Math.addExact(professionalTaxPaise,
                        Math.addExact(tdsPaise, otherDeductionsPaise)));

        if (totalDeductionsPaise > grossEarningsPaise) {
            throw new IllegalArgumentException("Total employee deductions (" + totalDeductionsPaise
                    + " paise) cannot exceed gross earnings (" + grossEarningsPaise + " paise)");
        }

        // 8. Net Salary & Reimbursements (preventing double-counting)
        long netPayPaise = Math.subtractExact(grossEarningsPaise, totalDeductionsPaise);
        long reimbursementPaise = resolveReimbursementTotal(in);
        long netTransferPaise = Math.addExact(netPayPaise, reimbursementPaise);

        String amountInWords = IndianCurrencyFormatter.toIndianWords(netTransferPaise);

        // 9. Build authoritative ordered line items matching PaySlip.xlsx structure
        List<LineItem> lineItems = new ArrayList<>();
        int order = 1;
        lineItems.add(new LineItem("EARNING", "BASIC_PAY", "Basic Pay", proratedBasicPaise,
                IndianCurrencyFormatter.formatIndianNumber(proratedBasicPaise), order++));
        lineItems.add(new LineItem("EARNING", "HRA", "House Rent Allowance", hraPaise,
                IndianCurrencyFormatter.formatIndianNumber(hraPaise), order++));
        lineItems.add(new LineItem("EARNING", "TRAVEL_ALLOWANCE", "Travel Allowance", taPaise,
                IndianCurrencyFormatter.formatIndianNumber(taPaise), order++));
        lineItems.add(new LineItem("EARNING", "DEARNESS_ALLOWANCE", "Dearness Allowance", daPaise,
                IndianCurrencyFormatter.formatIndianNumber(daPaise), order++));
        lineItems.add(new LineItem("EARNING", "OVERTIME_ALLOWANCE", "Overtime Allowance", overtimeAllowancePaise,
                IndianCurrencyFormatter.formatIndianNumber(overtimeAllowancePaise), order++));
        lineItems.add(new LineItem("EARNING", "STIPEND", "Stipend", stipendEarnedPaise,
                IndianCurrencyFormatter.formatIndianNumber(stipendEarnedPaise), order++));
        lineItems.add(new LineItem("EARNING", "MEDICAL_ALLOWANCE", "Medical Allowance", medicalEarnedPaise,
                IndianCurrencyFormatter.formatIndianNumber(medicalEarnedPaise), order++));
        lineItems.add(new LineItem("EARNING", "BONUS", "Bonus", bonusPaise,
                IndianCurrencyFormatter.formatIndianNumber(bonusPaise), order++));
        for (CustomComponent extra : in.additionalEarnings) {
            lineItems.add(new LineItem("EARNING", extra.code, extra.label, extra.amountPaise,
                    IndianCurrencyFormatter.formatIndianNumber(extra.amountPaise), order++));
        }

        String empPfDisplay = pfApplicable
                ? IndianCurrencyFormatter.formatIndianNumber(employeePfPaise)
                : "NA";
        lineItems.add(new LineItem("DEDUCTION", "EMPLOYEE_PF", "Employee Provident Fund", employeePfPaise, empPfDisplay, order++));
        lineItems.add(new LineItem("DEDUCTION", "PROFESSIONAL_TAX", "Professional Tax", professionalTaxPaise,
                IndianCurrencyFormatter.formatIndianNumber(professionalTaxPaise), order++));
        lineItems.add(new LineItem("DEDUCTION", "TDS", "TDS", tdsPaise,
                IndianCurrencyFormatter.formatIndianNumber(tdsPaise), order++));
        for (CustomComponent extraDed : in.otherDeductions) {
            lineItems.add(new LineItem("DEDUCTION", extraDed.code, extraDed.label, extraDed.amountPaise,
                    IndianCurrencyFormatter.formatIndianNumber(extraDed.amountPaise), order++));
        }

        String erPfDisplay = pfApplicable
                ? IndianCurrencyFormatter.formatIndianNumber(employerPfPaise)
                : "NA";
        lineItems.add(new LineItem("EMPLOYER_CONTRIBUTION", "EMPLOYER_PF", "Employer Provident Fund", employerPfPaise, erPfDisplay, order++));

        if (!in.reimbursementItems.isEmpty()) {
            for (CustomComponent reimb : in.reimbursementItems) {
                lineItems.add(new LineItem("REIMBURSEMENT", reimb.code, reimb.label, reimb.amountPaise,
                        IndianCurrencyFormatter.formatIndianNumber(reimb.amountPaise), order++));
            }
        } else if (reimbursementPaise > 0) {
            lineItems.add(new LineItem("REIMBURSEMENT", "REIMBURSEMENT", "Expense Reimbursement", reimbursementPaise,
                    IndianCurrencyFormatter.formatIndianNumber(reimbursementPaise), order++));
        }

        Map<String, Object> auditInputs = new LinkedHashMap<>();
        auditInputs.put("ruleVersion", rule.ruleVersion);
        auditInputs.put("standardDays", standardDays.toPlainString());
        auditInputs.put("standardDailyHours", rule.standardDailyHours.toPlainString());
        auditInputs.put("basicPctOfMonthlyCtc", rule.basicPctOfMonthlyCtc.toPlainString());
        auditInputs.put("hraPctOfBasic", rule.hraPctOfBasic.toPlainString());
        auditInputs.put("taPctOfBasic", rule.taPctOfBasic.toPlainString());
        auditInputs.put("daPctOfBasic", rule.daPctOfBasic.toPlainString());
        auditInputs.put("prorateAllowances", rule.prorateAllowances);
        auditInputs.put("employeePfPctOfBasic", rule.employeePfPctOfBasic.toPlainString());
        auditInputs.put("employerPfPctOfBasic", rule.employerPfPctOfBasic.toPlainString());
        auditInputs.put("pfWageCeilingPaise", rule.pfWageCeilingPaise);
        auditInputs.put("overtimeMultiplier", rule.overtimeMultiplier.toPlainString());
        auditInputs.put("annualCtcPaise", in.annualCtcPaise);
        auditInputs.put("monthlyBasicOverridePaise", in.monthlyBasicOverridePaise);
        auditInputs.put("paidDays", paidDays.toPlainString());
        auditInputs.put("overtimeHours", overtimeHours.toPlainString());
        auditInputs.put("pfEligible", in.pfEligible);
        auditInputs.put("ptApplicable", in.ptApplicable);
        auditInputs.put("bonusPaise", bonusPaise);
        auditInputs.put("tdsPaise", tdsPaise);
        auditInputs.put("reimbursementPaise", reimbursementPaise);

        return new CalculationResult(
                rule.ruleVersion,
                in.annualCtcPaise,
                monthlyBasicPaise,
                standardDays,
                paidDays,
                overtimeHours,
                proratedBasicPaise,
                hraPaise,
                taPaise,
                daPaise,
                overtimeAllowancePaise,
                stipendEarnedPaise,
                medicalEarnedPaise,
                bonusPaise,
                additionalEarningsPaise,
                grossEarningsPaise,
                pfApplicable,
                employerPfPaise,
                employeePfPaise,
                professionalTaxPaise,
                tdsPaise,
                otherDeductionsPaise,
                totalDeductionsPaise,
                netPayPaise,
                reimbursementPaise,
                netTransferPaise,
                in.currency,
                amountInWords,
                lineItems,
                auditInputs
        );
    }

    private static void validateInputs(RuleConfig rule, CalculationInput in) {
        if (rule.standardMonthDays == null || rule.standardMonthDays.signum() <= 0) {
            throw new IllegalArgumentException("Standard month days must be positive");
        }
        if (rule.standardDailyHours == null || rule.standardDailyHours.signum() <= 0) {
            throw new IllegalArgumentException("Standard daily hours must be positive");
        }
        if (in.standardDaysOverride != null && in.standardDaysOverride.signum() <= 0) {
            throw new IllegalArgumentException("Standard days override must be positive");
        }
        if (in.paidDays == null || in.paidDays.signum() < 0) {
            throw new IllegalArgumentException("Paid days cannot be null or negative");
        }
        if (in.overtimeHours.signum() < 0 || in.overtimeHours.compareTo(MAX_OVERTIME_HOURS) > 0) {
            throw new IllegalArgumentException("Overtime hours out of valid range");
        }
        if (in.annualCtcPaise < 0) {
            throw new IllegalArgumentException("Annual CTC cannot be negative");
        }
        if (in.monthlyBasicOverridePaise != null && in.monthlyBasicOverridePaise < 0) {
            throw new IllegalArgumentException("Monthly basic override cannot be negative");
        }
        if (in.stipendPaise < 0 || in.medicalAllowancePaise < 0 || in.bonusPaise < 0 || in.tdsPaise < 0) {
            throw new IllegalArgumentException("Monetary inputs cannot be negative");
        }
        if (in.employeePfOverridePaise != null && in.employeePfOverridePaise < 0) {
            throw new IllegalArgumentException("Employee PF override cannot be negative");
        }
        if (in.employerPfOverridePaise != null && in.employerPfOverridePaise < 0) {
            throw new IllegalArgumentException("Employer PF override cannot be negative");
        }
        if (in.professionalTaxOverridePaise != null && in.professionalTaxOverridePaise < 0) {
            throw new IllegalArgumentException("Professional tax override cannot be negative");
        }
        if (in.reimbursementPaise != null && in.reimbursementPaise < 0) {
            throw new IllegalArgumentException("Reimbursement cannot be negative");
        }
    }

    private static long resolveReimbursementTotal(CalculationInput in) {
        long itemsSum = 0L;
        for (CustomComponent item : in.reimbursementItems) {
            itemsSum = Math.addExact(itemsSum, item.amountPaise);
        }
        if (!in.reimbursementItems.isEmpty()) {
            if (in.reimbursementPaise != null && in.reimbursementPaise > 0 && in.reimbursementPaise != itemsSum) {
                throw new IllegalArgumentException("Ambiguous reimbursement input: scalar reimbursementPaise does not match reimbursementItems total");
            }
            return itemsSum;
        }
        return in.reimbursementPaise == null ? 0L : in.reimbursementPaise;
    }

    private static long percentageOf(long basePaise, BigDecimal percentage) {
        if (basePaise == 0L || percentage == null || percentage.signum() == 0) {
            return 0L;
        }
        return roundPaise(BigDecimal.valueOf(basePaise)
                .multiply(percentage)
                .divide(HUNDRED, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));
    }

    private static long roundPaise(BigDecimal exactPaise) {
        return exactPaise.setScale(0, RoundingMode.HALF_UP).longValueExact();
    }
}
