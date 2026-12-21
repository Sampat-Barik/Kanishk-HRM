package com.kanishk.hrm.payroll;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PayrollCalculatorTest {

    private final PayrollCalculator calculator = new PayrollCalculator();

    @Test
    void reconcilesWorkbookFormulaExampleExactly() {
        // Fictionalized test case matching reference workbook arithmetic formula (annual CTC 1,859,660 INR)
        PayrollCalculator.RuleConfig rule = PayrollCalculator.RuleConfig.defaultKanishkRule();
        PayrollCalculator.CalculationInput in = new PayrollCalculator.CalculationInput(
                185_966_000L, // INR 18,59,660.00
                null,
                new BigDecimal("30"),
                new BigDecimal("30"),
                BigDecimal.ZERO,
                0L,
                0L,
                0L,
                List.of(),
                false,
                null,
                null,
                true,
                20_000L,     // INR 200.00 PT
                1_549_716L,  // INR 15,497.16 TDS (verified HR input)
                List.of(),
                0L,
                List.of(),
                "INR"
        );

        PayrollCalculator.CalculationResult r = calculator.calculate(rule, in);
        assertEquals(9_298_300L, r.monthlyBasicPaise);
        assertEquals(9_298_300L, r.proratedBasicPaise);
        assertEquals(3_719_320L, r.hraPaise);
        assertEquals(929_830L, r.taPaise);
        assertEquals(929_830L, r.daPaise);
        assertEquals(0L, r.overtimeAllowancePaise);
        assertEquals(14_877_280L, r.grossEarningsPaise);
        assertEquals(0L, r.employeePfPaise);
        assertEquals(0L, r.employerPfPaise);
        assertEquals(1_569_716L, r.totalDeductionsPaise);
        assertEquals(13_307_564L, r.netPayPaise);
        assertEquals(13_307_564L, r.netTransferPaise);
        assertEquals("One Lakh Thirty Three Thousand Seventy Five Rupees and Sixty Four Paise Only", r.amountInWords);
    }

    @Test
    void calculatesPartialMonthSalaryAndOvertimeWithRounding() {
        // Annual CTC 6,00,000 INR -> Monthly CTC 50,000 -> Basic (60%) 30,000 (3,000,000 paise)
        PayrollCalculator.RuleConfig rule = new PayrollCalculator.RuleConfig(
                2, "Prorated Rule", "Kanishk Services Private Limited",
                new BigDecimal("30.00"), new BigDecimal("8.00"),
                new BigDecimal("60.0000"), new BigDecimal("40.0000"),
                new BigDecimal("10.0000"), new BigDecimal("10.0000"),
                true, // prorate allowances + PF on prorated basic
                new BigDecimal("12.0000"), new BigDecimal("12.0000"),
                null, 20_000L, new BigDecimal("1.0000")
        );

        PayrollCalculator.CalculationInput in = new PayrollCalculator.CalculationInput(
                60_000_000L, null, new BigDecimal("30"), new BigDecimal("15"),
                new BigDecimal("10"), // OT = (30,000 / 30 / 8) * 10 = 1,250.00
                0L, 0L, 50_000L, // INR 500 bonus
                List.of(),
                true, null, null,
                true, null,
                100_000L, // INR 1,000 TDS
                List.of(),
                250_000L, // INR 2,500 reimbursement
                List.of(),
                "INR"
        );

        PayrollCalculator.CalculationResult r = calculator.calculate(rule, in);
        assertEquals(3_000_000L, r.monthlyBasicPaise);
        assertEquals(1_500_000L, r.proratedBasicPaise); // 15/30
        assertEquals(600_000L, r.hraPaise);
        assertEquals(150_000L, r.taPaise);
        assertEquals(150_000L, r.daPaise);
        assertEquals(125_000L, r.overtimeAllowancePaise); // INR 1,250.00
        assertEquals(2_575_000L, r.grossEarningsPaise); // reimbursement excluded!
        assertEquals(180_000L, r.employeePfPaise); // 12% of 15,000 = 1,800
        assertEquals(180_000L, r.employerPfPaise); // tracked separately!
        assertEquals(300_000L, r.totalDeductionsPaise); // 1,800 PF + 200 PT + 1,000 TDS (NO employer PF!)
        assertEquals(2_275_000L, r.netPayPaise);
        assertEquals(250_000L, r.reimbursementPaise);
        assertEquals(2_525_000L, r.netTransferPaise); // 22,750 + 2,500
    }

    @Test
    void enforcesValidationAndPreventsDoubleCountedReimbursement() {
        PayrollCalculator.RuleConfig rule = PayrollCalculator.RuleConfig.defaultKanishkRule();

        // Deductions > gross
        PayrollCalculator.CalculationInput tooMuchDed = new PayrollCalculator.CalculationInput(
                12_000_000L, null, new BigDecimal("30"), new BigDecimal("30"), BigDecimal.ZERO,
                0L, 0L, 0L, List.of(), true, null, null, true, null, 5_000_000L,
                List.of(), 0L, List.of(), "INR");
        assertThrows(IllegalArgumentException.class, () -> calculator.calculate(rule, tooMuchDed));

        // Paid days > standard days
        PayrollCalculator.CalculationInput badDays = new PayrollCalculator.CalculationInput(
                12_000_000L, null, new BigDecimal("30"), new BigDecimal("31"), BigDecimal.ZERO,
                0L, 0L, 0L, List.of(), false, null, null, false, null, 0L,
                List.of(), 0L, List.of(), "INR");
        assertThrows(IllegalArgumentException.class, () -> calculator.calculate(rule, badDays));

        // Ambiguous reimbursement scalar vs line items
        PayrollCalculator.CalculationInput ambReimb = new PayrollCalculator.CalculationInput(
                12_000_000L, null, new BigDecimal("30"), new BigDecimal("30"), BigDecimal.ZERO,
                0L, 0L, 0L, List.of(), false, null, null, false, null, 0L,
                List.of(), 100_000L, List.of(new PayrollCalculator.CustomComponent("TRAVEL", "Travel", 50_000L)), "INR");
        assertThrows(IllegalArgumentException.class, () -> calculator.calculate(rule, ambReimb));

        // Negative TDS
        PayrollCalculator.CalculationInput negTds = new PayrollCalculator.CalculationInput(
                12_000_000L, null, new BigDecimal("30"), new BigDecimal("30"), BigDecimal.ZERO,
                0L, 0L, 0L, List.of(), false, null, null, false, null, -100L,
                List.of(), 0L, List.of(), "INR");
        assertThrows(IllegalArgumentException.class, () -> calculator.calculate(rule, negTds));
    }

    @Test
    void formatsIndianCurrencyWordsAndMasksSensitiveIdentifiers() {
        assertEquals("1,33,075.64", IndianCurrencyFormatter.formatIndianNumber(13_307_564L));
        assertEquals("10,00,000.00", IndianCurrencyFormatter.formatIndianNumber(100_000_000L));
        assertEquals("Zero Rupees Only", IndianCurrencyFormatter.toIndianWords(0L));
        assertEquals("One Rupee and One Paisa Only", IndianCurrencyFormatter.toIndianWords(101L));
        assertEquals("One Crore Rupees Only", IndianCurrencyFormatter.toIndianWords(1_000_000_000L));

        assertEquals("XXXXXXXXXX1234", PayrollMasking.maskBankAccount("00000000001234"));
        assertEquals("ABXXXXXX4F", PayrollMasking.maskPan("ABCDE1234F"));
        assertEquals("XXXXXXXX1234", PayrollMasking.maskUan("100000001234"));
        assertEquals("NA", PayrollMasking.maskPan("NA"));
    }

    @Test
    void rendersValidA4PdfAndParsesSyntheticXlsx() throws Exception {
        PayslipPdfRenderer renderer = new PayslipPdfRenderer();
        PayslipPdfRenderer.PayslipDocument doc = new PayslipPdfRenderer.PayslipDocument();
        doc.companyLegalName = "Kanishk Services Private Limited";
        doc.periodLabel = "December 2026";
        doc.payslipNumber = "KSPL-202612-EMP-001-R1";
        doc.ruleVersion = 1;
        doc.employeeCode = "EMP-001";
        doc.employeeName = "Test Fictional User";
        doc.hireDate = LocalDate.of(2025, 1, 15);
        doc.departmentName = "Engineering";
        doc.designation = "Software Engineer";
        doc.workLocation = "Hyderabad, India";
        doc.panNumber = "ABCDE1234F";
        doc.pfNumber = "NA";
        doc.uanNumber = "100000001234";
        doc.bankName = "Test Bank";
        doc.ifscCode = "TEST0001234";
        doc.accountNumberMasked = "XXXXXXXXXX1234";
        doc.paidDaysDisplay = "30";
        doc.earnings = List.of(new PayrollCalculator.LineItem("EARNING", "BASIC_PAY", "Basic Pay", 3_000_000L, "30,000.00", 1));
        doc.deductions = List.of(new PayrollCalculator.LineItem("DEDUCTION", "PROFESSIONAL_TAX", "Professional Tax", 20_000L, "200.00", 2));
        doc.grossEarningsPaise = 3_000_000L;
        doc.totalDeductionsPaise = 20_000L;
        doc.employerPfPaise = 0L;
        doc.netPayPaise = 2_980_000L;
        doc.reimbursementPaise = 0L;
        doc.netTransferPaise = 2_980_000L;
        doc.amountInWords = IndianCurrencyFormatter.toIndianWords(2_980_000L);

        byte[] pdfBytes = renderer.render(doc);
        assertTrue(pdfBytes.length > 500);
        String pdfText = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        assertTrue(pdfText.startsWith("%PDF-1.4"));
        assertTrue(pdfText.contains("Kanishk Services Private Limited"));
        assertTrue(pdfText.contains("This is a computer generated document"));
        assertTrue(pdfText.contains("xref"));
        assertTrue(pdfText.contains("%%EOF"));

        // Synthetic in-memory .xlsx with fictional employee row
        byte[] xlsx = buildSyntheticXlsx();
        List<PayrollXlsxParser.ImportedRow> rows = PayrollXlsxParser.parseSalarySlipWorkbook(xlsx);
        assertEquals(1, rows.size());
        assertEquals("EMP-SYN1", rows.get(0).employeeCode);
        assertEquals(60_000_000L, rows.get(0).annualCtcPaise);
        assertEquals(new BigDecimal("30.00"), rows.get(0).paidDays);
    }

    private static byte[] buildSyntheticXlsx() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            addEntry(zos, "xl/workbook.xml",
                    "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                            + "<sheets><sheet name=\"SalarySlip\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            addEntry(zos, "xl/_rels/workbook.xml.rels",
                    "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                            + "<Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
            addEntry(zos, "xl/worksheets/sheet1.xml",
                    "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>"
                            + "<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>Emp ID</t></is></c>"
                            + "<c r=\"B1\" t=\"inlineStr\"><is><t>Name</t></is></c>"
                            + "<c r=\"C1\" t=\"inlineStr\"><is><t>CTC</t></is></c>"
                            + "<c r=\"D1\" t=\"inlineStr\"><is><t>Attendance</t></is></c></row>"
                            + "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>EMP-SYN1</t></is></c>"
                            + "<c r=\"B2\" t=\"inlineStr\"><is><t>Synthetic User</t></is></c>"
                            + "<c r=\"C2\"><v>600000</v></c>"
                            + "<c r=\"D2\"><v>30</v></c></row>"
                            + "</sheetData></worksheet>");
        }
        return bos.toByteArray();
    }

    private static void addEntry(ZipOutputStream zos, String name, String xml) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(xml.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
