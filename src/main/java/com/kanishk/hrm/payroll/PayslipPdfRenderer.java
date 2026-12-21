package com.kanishk.hrm.payroll;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Generates an official A4 PDF 1.4 payslip matching Kanishk Services Private Limited
 * branding and the reference PaySlip.xlsx layout.
 *
 * Uses zero external runtime dependencies, embeds the official Kanishk Services PNG logo
 * with alpha transparency XObject, draws a crisp vector Indian Rupee symbol (₹), formats
 * currency with Indian grouping, and produces exact xref byte offsets.
 */
@Component
public class PayslipPdfRenderer {

    private static final float PAGE_W = 595.0f;
    private static final float PAGE_H = 842.0f;
    private static final float MARGIN = 36.0f;
    private static final float TABLE_W = PAGE_W - (2 * MARGIN); // 523 pt
    private static final DateTimeFormatter DOJ_FMT = DateTimeFormatter.ofPattern("dd MMM, yyyy", Locale.ENGLISH);

    public static final class PayslipDocument {
        public String companyLegalName;
        public String periodLabel;
        public String payslipNumber;
        public int ruleVersion;
        public String employeeCode;
        public String employeeName;
        public LocalDate hireDate;
        public String departmentName;
        public String designation;
        public String workLocation;
        public String panNumber;
        public String pfNumber;
        public String uanNumber;
        public String bankName;
        public String ifscCode;
        public String accountNumberMasked;
        public String paidDaysDisplay;
        public List<PayrollCalculator.LineItem> earnings = List.of();
        public List<PayrollCalculator.LineItem> deductions = List.of();
        public long grossEarningsPaise;
        public long totalDeductionsPaise;
        public long employerPfPaise;
        public long netPayPaise;
        public long reimbursementPaise;
        public long netTransferPaise;
        public String currency = "INR";
        public String amountInWords;
    }

    private static final class EmbeddedPng {
        final int width;
        final int height;
        final byte[] rgbFlate;
        final byte[] alphaFlate;

        EmbeddedPng(int width, int height, byte[] rgbFlate, byte[] alphaFlate) {
            this.width = width;
            this.height = height;
            this.rgbFlate = rgbFlate;
            this.alphaFlate = alphaFlate;
        }
    }

    private volatile EmbeddedPng cachedLogo;

    public byte[] render(PayslipDocument doc) {
        EmbeddedPng logo = loadOfficialLogo();
        String contentStream = buildContentStream(doc, logo != null);
        byte[] contentBytes = contentStream.getBytes(StandardCharsets.ISO_8859_1);

        try {
            ByteArrayOutputStream pdf = new ByteArrayOutputStream(32768);
            List<Integer> offsets = new ArrayList<>();
            offsets.add(0); // Object 0

            writeAscii(pdf, "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n");

            // 1: Catalog
            offsets.add(pdf.size());
            writeAscii(pdf, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

            // 2: Pages
            offsets.add(pdf.size());
            writeAscii(pdf, "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");

            // 3: Page
            offsets.add(pdf.size());
            String xObjRef = logo != null ? " /XObject << /Im1 7 0 R >>" : "";
            writeAscii(pdf, String.format(Locale.ROOT,
                    "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %.0f %.0f] /Resources << /Font << /F1 4 0 R /F2 5 0 R >>%s >> /Contents 6 0 R >>\nendobj\n",
                    PAGE_W, PAGE_H, xObjRef));

            // 4: Helvetica
            offsets.add(pdf.size());
            writeAscii(pdf, "4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n");

            // 5: Helvetica-Bold
            offsets.add(pdf.size());
            writeAscii(pdf, "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>\nendobj\n");

            // 6: Page Content Stream
            offsets.add(pdf.size());
            writeAscii(pdf, "6 0 obj\n<< /Length " + contentBytes.length + " >>\nstream\n");
            pdf.write(contentBytes);
            writeAscii(pdf, "\nendstream\nendobj\n");

            if (logo != null) {
                // 7: Logo RGB Image XObject
                offsets.add(pdf.size());
                writeAscii(pdf, String.format(Locale.ROOT,
                        "7 0 obj\n<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /FlateDecode /SMask 8 0 R /Length %d >>\nstream\n",
                        logo.width, logo.height, logo.rgbFlate.length));
                pdf.write(logo.rgbFlate);
                writeAscii(pdf, "\nendstream\nendobj\n");

                // 8: Logo Alpha Soft-Mask XObject
                offsets.add(pdf.size());
                writeAscii(pdf, String.format(Locale.ROOT,
                        "8 0 obj\n<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode /Length %d >>\nstream\n",
                        logo.width, logo.height, logo.alphaFlate.length));
                pdf.write(logo.alphaFlate);
                writeAscii(pdf, "\nendstream\nendobj\n");
            }

            int xrefOffset = pdf.size();
            int totalObjects = offsets.size();
            writeAscii(pdf, "xref\n0 " + totalObjects + "\n");
            writeAscii(pdf, "0000000000 65535 f \n");
            for (int i = 1; i < totalObjects; i++) {
                writeAscii(pdf, String.format(Locale.ROOT, "%010d 00000 n \n", offsets.get(i)));
            }
            writeAscii(pdf, "trailer\n<< /Size " + totalObjects + " /Root 1 0 R >>\nstartxref\n" + xrefOffset + "\n%%EOF\n");
            return pdf.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to render payslip PDF", ex);
        }
    }

    private String buildContentStream(PayslipDocument doc, boolean hasLogo) {
        StringBuilder s = new StringBuilder(8192);
        float left = MARGIN;
        float right = PAGE_W - MARGIN;
        float mid = left + (TABLE_W / 2.0f);
        float col1Val = left + 108.0f;
        float col2Val = mid + 128.0f;
        float y = PAGE_H - MARGIN;

        // Top gold brand accent rule (#FCB500)
        fillRect(s, left, y - 4.0f, TABLE_W, 4.0f, 0.988f, 0.710f, 0.0f);
        y -= 4.0f;

        // Header Box (height 68 pt)
        float headerH = 68.0f;
        float headerBottom = y - headerH;
        fillRect(s, left, headerBottom, TABLE_W, headerH, 1.0f, 1.0f, 1.0f);
        strokeRect(s, left, headerBottom, TABLE_W, headerH, 0.047f, 0.071f, 0.196f, 1.0f);

        if (hasLogo) {
            // Preserve 1024x330 aspect ratio (3.103:1) -> 124 x 40 pt
            s.append(String.format(Locale.ROOT, "q 124 0 0 40 %.2f %.2f cm /Im1 Do Q\n", left + 12.0f, headerBottom + 14.0f));
        } else {
            drawText(s, "F2", 14.0f, left + 14.0f, y - 28.0f, 0.047f, 0.071f, 0.196f, "Kanishk Services");
        }

        String companyTitle = safeText(doc.companyLegalName, "Kanishk Services Private Limited");
        String slipSubtitle = "Pay Slip for the Month of " + safeText(doc.periodLabel, "");
        drawRightAlignedText(s, "F2", 14.5f, right - 14.0f, y - 26.0f, 0.047f, 0.071f, 0.196f, companyTitle);
        drawRightAlignedText(s, "F2", 11.0f, right - 14.0f, y - 44.0f, 0.200f, 0.255f, 0.333f, slipSubtitle);
        if (doc.payslipNumber != null && !doc.payslipNumber.isBlank()) {
            drawRightAlignedText(s, "F1", 8.0f, right - 14.0f, y - 58.0f, 0.392f, 0.455f, 0.545f,
                    "Slip Ref: " + doc.payslipNumber + "  |  Rule v" + doc.ruleVersion);
        }
        y = headerBottom;

        // Employee Metadata Grid (7 rows matching PaySlip.xlsx)
        String dojStr = doc.hireDate != null ? doc.hireDate.format(DOJ_FMT) : "NA";
        String[][] metaRows = {
                {"EMP ID :", safeText(doc.employeeCode, "NA"), "PAN NUMBER :", PayrollMasking.displayOrNa(doc.panNumber)},
                {"NAME :", safeText(doc.employeeName, "NA"), "PF NUMBER :", PayrollMasking.displayOrNa(doc.pfNumber)},
                {"DOJ :", dojStr, "PAID DAYS CURRENT MONTH :", safeText(doc.paidDaysDisplay, "0")},
                {"DEPARTMENT :", safeText(doc.departmentName, "NA"), "BANK NAME :", PayrollMasking.displayOrNa(doc.bankName)},
                {"DESIGNATION :", PayrollMasking.displayOrNa(doc.designation), "BANK IFSC CODE :", PayrollMasking.displayOrNa(doc.ifscCode)},
                {"LOCATION :", PayrollMasking.displayOrNa(doc.workLocation), "ACCOUNT NUMBER :", PayrollMasking.displayOrNa(doc.accountNumberMasked)},
                {"UAN NUMBER :", PayrollMasking.displayOrNa(doc.uanNumber), "CURRENCY :", safeText(doc.currency, "INR")}
        };

        float metaRowH = 19.0f;
        for (int i = 0; i < metaRows.length; i++) {
            float rowBottom = y - metaRowH;
            if (i % 2 == 1) {
                fillRect(s, left, rowBottom, TABLE_W, metaRowH, 0.973f, 0.980f, 0.988f);
            }
            strokeLine(s, left, rowBottom, right, rowBottom, 0.886f, 0.910f, 0.941f, 0.6f);
            float textY = rowBottom + 5.5f;
            drawText(s, "F2", 8.5f, left + 8.0f, textY, 0.047f, 0.071f, 0.196f, metaRows[i][0]);
            drawText(s, "F1", 8.8f, col1Val, textY, 0.059f, 0.090f, 0.165f, truncate(metaRows[i][1], 28));
            drawText(s, "F2", 8.5f, mid + 8.0f, textY, 0.047f, 0.071f, 0.196f, metaRows[i][2]);
            drawText(s, "F1", 8.8f, col2Val, textY, 0.059f, 0.090f, 0.165f, truncate(metaRows[i][3], 24));
            y = rowBottom;
        }
        strokeRect(s, left, y, TABLE_W, metaRowH * metaRows.length, 0.047f, 0.071f, 0.196f, 0.9f);
        strokeLine(s, mid, y, mid, y + (metaRowH * metaRows.length), 0.796f, 0.835f, 0.882f, 0.7f);

        // Earnings & Deductions Table Header
        float thH = 22.0f;
        float thBottom = y - thH;
        fillRect(s, left, thBottom, TABLE_W, thH, 0.047f, 0.071f, 0.196f); // Navy header #0C1232
        float earnAmtRight = mid - 8.0f;
        float dedAmtRight = right - 8.0f;
        drawText(s, "F2", 9.0f, left + 8.0f, thBottom + 7.0f, 1.0f, 1.0f, 1.0f, "EARNINGS");
        drawRightAlignedText(s, "F2", 9.0f, earnAmtRight, thBottom + 7.0f, 0.988f, 0.710f, 0.0f, "AMOUNT (" + safeText(doc.currency, "INR") + ")");
        drawText(s, "F2", 9.0f, mid + 8.0f, thBottom + 7.0f, 1.0f, 1.0f, 1.0f, "DEDUCTIONS");
        drawRightAlignedText(s, "F2", 9.0f, dedAmtRight, thBottom + 7.0f, 0.988f, 0.710f, 0.0f, "AMOUNT (" + safeText(doc.currency, "INR") + ")");
        y = thBottom;

        // Side-by-side Earnings and Deductions rows
        int maxRows = Math.max(Math.max(doc.earnings.size(), doc.deductions.size()), 8);
        float lineRowH = 19.0f;
        float linesStartY = y;
        for (int i = 0; i < maxRows; i++) {
            float rowBottom = y - lineRowH;
            if (i % 2 == 1) {
                fillRect(s, left, rowBottom, TABLE_W, lineRowH, 0.980f, 0.986f, 0.994f);
            }
            strokeLine(s, left, rowBottom, right, rowBottom, 0.886f, 0.910f, 0.941f, 0.5f);
            float ty = rowBottom + 5.5f;

            if (i < doc.earnings.size()) {
                PayrollCalculator.LineItem earn = doc.earnings.get(i);
                drawText(s, "F1", 8.8f, left + 8.0f, ty, 0.059f, 0.090f, 0.165f,
                        truncate(earn.label.toUpperCase(Locale.ROOT) + " :", 30));
                String val = earn.displayValue != null ? earn.displayValue : IndianCurrencyFormatter.formatIndianNumber(earn.amountPaise);
                drawRightAlignedText(s, "F1", 8.8f, earnAmtRight, ty, 0.059f, 0.090f, 0.165f, val);
            }

            if (i < doc.deductions.size()) {
                PayrollCalculator.LineItem ded = doc.deductions.get(i);
                drawText(s, "F1", 8.8f, mid + 8.0f, ty, 0.059f, 0.090f, 0.165f,
                        truncate(ded.label.toUpperCase(Locale.ROOT) + " :", 30));
                String val = ded.displayValue != null ? ded.displayValue : IndianCurrencyFormatter.formatIndianNumber(ded.amountPaise);
                drawRightAlignedText(s, "F1", 8.8f, dedAmtRight, ty, 0.059f, 0.090f, 0.165f, val);
            }
            y = rowBottom;
        }
        strokeRect(s, left, y, TABLE_W, linesStartY - y, 0.047f, 0.071f, 0.196f, 0.9f);
        strokeLine(s, mid, y, mid, linesStartY, 0.65f, 0.70f, 0.78f, 0.8f);

        // Gross Earnings & Gross Deductions Row
        float grossH = 22.0f;
        float grossBottom = y - grossH;
        fillRect(s, left, grossBottom, TABLE_W, grossH, 0.945f, 0.961f, 0.976f);
        strokeRect(s, left, grossBottom, TABLE_W, grossH, 0.047f, 0.071f, 0.196f, 1.0f);
        strokeLine(s, mid, grossBottom, mid, y, 0.047f, 0.071f, 0.196f, 0.9f);

        String grossEarnStr = IndianCurrencyFormatter.formatIndianNumber(doc.grossEarningsPaise);
        String grossDedStr = IndianCurrencyFormatter.formatIndianNumber(doc.totalDeductionsPaise);
        drawText(s, "F2", 9.2f, left + 8.0f, grossBottom + 6.5f, 0.047f, 0.071f, 0.196f, "GROSS EARNINGS :");
        drawAmountWithRupee(s, "F2", 9.2f, earnAmtRight, grossBottom + 6.5f, 0.047f, 0.071f, 0.196f, grossEarnStr, doc.currency);
        drawText(s, "F2", 9.2f, mid + 8.0f, grossBottom + 6.5f, 0.047f, 0.071f, 0.196f, "GROSS DEDUCTIONS :");
        drawAmountWithRupee(s, "F2", 9.2f, dedAmtRight, grossBottom + 6.5f, 0.047f, 0.071f, 0.196f, grossDedStr, doc.currency);
        y = grossBottom;

        // Summary Rows: NET PAY, TOTAL REIMBURSEMENT, NET TRANSFER
        float sumLabelSplit = left + 165.0f;
        y = drawSummaryRow(s, left, sumLabelSplit, right, y, 21.0f, false,
                "NET PAY :", IndianCurrencyFormatter.formatIndianNumber(doc.netPayPaise), doc.currency);
        y = drawSummaryRow(s, left, sumLabelSplit, right, y, 21.0f, false,
                "TOTAL REIMBURSEMENT :", IndianCurrencyFormatter.formatIndianNumber(doc.reimbursementPaise), doc.currency);
        y = drawSummaryRow(s, left, sumLabelSplit, right, y, 24.0f, true,
                "NET TRANSFER :", IndianCurrencyFormatter.formatIndianNumber(doc.netTransferPaise), doc.currency);

        // IN WORDS Row (supports 1 or 2 wrapped lines cleanly)
        String words = safeText(doc.amountInWords, IndianCurrencyFormatter.toIndianWords(doc.netTransferPaise));
        List<String> wrappedWords = wrapText(words, 66);
        float wordsH = wrappedWords.size() > 1 ? 34.0f : 23.0f;
        float wordsBottom = y - wordsH;
        fillRect(s, left, wordsBottom, TABLE_W, wordsH, 1.0f, 1.0f, 1.0f);
        strokeRect(s, left, wordsBottom, TABLE_W, wordsH, 0.047f, 0.071f, 0.196f, 0.9f);
        strokeLine(s, sumLabelSplit, wordsBottom, sumLabelSplit, y, 0.796f, 0.835f, 0.882f, 0.8f);
        drawText(s, "F2", 8.8f, left + 8.0f, y - 15.0f, 0.047f, 0.071f, 0.196f, "IN WORDS :");
        for (int idx = 0; idx < wrappedWords.size(); idx++) {
            drawText(s, "F2", 8.8f, sumLabelSplit + 10.0f, y - 14.5f - (idx * 12.0f), 0.047f, 0.071f, 0.196f, wrappedWords.get(idx));
        }
        y = wordsBottom;

        // Employer Contribution informational note (when applicable)
        if (doc.employerPfPaise > 0) {
            y -= 16.0f;
            drawText(s, "F1", 8.2f, left + 2.0f, y, 0.278f, 0.333f, 0.412f,
                    "Employer PF Contribution (not deducted from Net Pay): INR " + IndianCurrencyFormatter.formatIndianNumber(doc.employerPfPaise));
        }

        // Computer-generated footer matching PaySlip.xlsx Row 24
        y -= 24.0f;
        String footer = "This is a computer generated document, hence no signature is required.";
        float footerW = estimateTextWidth("F1", 8.8f, footer);
        drawText(s, "F1", 8.8f, left + ((TABLE_W - footerW) / 2.0f), y, 0.278f, 0.333f, 0.412f, footer);

        return s.toString();
    }

    private float drawSummaryRow(StringBuilder s, float left, float splitX, float right, float topY, float h,
                                 boolean highlight, String label, String formattedAmount, String currency) {
        float bottom = topY - h;
        if (highlight) {
            // Kanishk pale-yellow accent (#FFF8E6)
            fillRect(s, left, bottom, right - left, h, 1.0f, 0.973f, 0.902f);
        } else {
            fillRect(s, left, bottom, right - left, h, 1.0f, 1.0f, 1.0f);
        }
        strokeRect(s, left, bottom, right - left, h, 0.047f, 0.071f, 0.196f, highlight ? 1.1f : 0.85f);
        strokeLine(s, splitX, bottom, splitX, topY, 0.796f, 0.835f, 0.882f, 0.8f);

        float fontSize = highlight ? 10.2f : 9.2f;
        float ty = bottom + (highlight ? 7.5f : 6.2f);
        drawText(s, "F2", fontSize, left + 8.0f, ty, 0.047f, 0.071f, 0.196f, label);

        if ("INR".equalsIgnoreCase(currency)) {
            drawVectorRupeeGlyph(s, splitX + 10.0f, ty, fontSize, 0.047f, 0.071f, 0.196f);
            drawText(s, "F2", fontSize, splitX + 10.0f + (fontSize * 0.72f), ty, 0.047f, 0.071f, 0.196f, formattedAmount);
        } else {
            drawText(s, "F2", fontSize, splitX + 10.0f, ty, 0.047f, 0.071f, 0.196f, safeText(currency, "INR") + " " + formattedAmount);
        }
        return bottom;
    }

    private void drawAmountWithRupee(StringBuilder s, String font, float size, float rightX, float y,
                                     float r, float g, float b, String amount, String currency) {
        if ("INR".equalsIgnoreCase(currency)) {
            float amtWidth = estimateTextWidth(font, size, amount);
            drawRightAlignedText(s, font, size, rightX, y, r, g, b, amount);
            drawVectorRupeeGlyph(s, rightX - amtWidth - (size * 0.72f), y, size, r, g, b);
        } else {
            drawRightAlignedText(s, font, size, rightX, y, r, g, b, safeText(currency, "INR") + " " + amount);
        }
    }

    /**
     * Draws a crisp vector Indian Rupee symbol (₹) so it renders accurately in every PDF reader
     * without external font files or WinAnsi encoding limitations.
     */
    private static void drawVectorRupeeGlyph(StringBuilder s, float x, float y, float size, float r, float g, float b) {
        float h = size * 0.72f;
        float w = size * 0.50f;
        float top = y + h;
        float midBar = y + (h * 0.70f);
        float waist = y + (h * 0.42f);
        s.append(String.format(Locale.ROOT,
                "q %.3f %.3f %.3f RG %.2f w 1 J 1 j "
                        + "%.2f %.2f m %.2f %.2f l "
                        + "%.2f %.2f m %.2f %.2f l "
                        + "%.2f %.2f m %.2f %.2f %.2f %.2f %.2f %.2f c "
                        + "%.2f %.2f l %.2f %.2f l S Q\n",
                r, g, b, Math.max(0.85f, size * 0.095f),
                x, top, x + w, top,
                x, midBar, x + w, midBar,
                x + (w * 0.12f), top, x + (w * 0.85f), top, x + (w * 0.85f), waist, x + (w * 0.12f), waist,
                x + (w * 0.05f), waist, x + (w * 0.82f), y));
    }

    private static void fillRect(StringBuilder s, float x, float y, float w, float h, float r, float g, float b) {
        s.append(String.format(Locale.ROOT, "q %.3f %.3f %.3f rg %.2f %.2f %.2f %.2f re f Q\n", r, g, b, x, y, w, h));
    }

    private static void strokeRect(StringBuilder s, float x, float y, float w, float h, float r, float g, float b, float lw) {
        s.append(String.format(Locale.ROOT, "q %.3f %.3f %.3f RG %.2f w %.2f %.2f %.2f %.2f re S Q\n", r, g, b, lw, x, y, w, h));
    }

    private static void strokeLine(StringBuilder s, float x1, float y1, float x2, float y2, float r, float g, float b, float lw) {
        s.append(String.format(Locale.ROOT, "q %.3f %.3f %.3f RG %.2f w %.2f %.2f m %.2f %.2f l S Q\n", r, g, b, lw, x1, y1, x2, y2));
    }

    private static void drawText(StringBuilder s, String font, float size, float x, float y, float r, float g, float b, String text) {
        s.append(String.format(Locale.ROOT, "BT /%s %.2f Tf %.3f %.3f %.3f rg %.2f %.2f Td (%s) Tj ET\n",
                font, size, r, g, b, x, y, escapePdfString(text)));
    }

    private static void drawRightAlignedText(StringBuilder s, String font, float size, float rightX, float y, float r, float g, float b, String text) {
        float w = estimateTextWidth(font, size, text);
        drawText(s, font, size, Math.max(MARGIN, rightX - w), y, r, g, b, text);
    }

    private static float estimateTextWidth(String font, float size, String text) {
        if (text == null || text.isEmpty()) {
            return 0f;
        }
        boolean bold = "F2".equals(font);
        int units = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ') units += 278;
            else if (c == '.' || c == ',' || c == ':' || c == ';' || c == '|') units += 278;
            else if (c == 'I' || c == 'i' || c == 'l' || c == '1') units += bold ? 330 : 290;
            else if (c == 'M' || c == 'W' || c == 'm' || c == 'w') units += bold ? 889 : 833;
            else if (c >= '0' && c <= '9') units += 556;
            else if (Character.isUpperCase(c)) units += bold ? 685 : 650;
            else units += bold ? 560 : 525;
        }
        return (units / 1000.0f) * size;
    }

    private static String escapePdfString(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\\' || ch == '(' || ch == ')') {
                out.append('\\').append(ch);
            } else if (ch >= 32 && ch <= 126) {
                out.append(ch);
            } else {
                out.append(' ');
            }
        }
        return out.toString();
    }

    private static String safeText(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) return "";
        return value.length() <= maxLen ? value : value.substring(0, maxLen - 3) + "...";
    }

    private static List<String> wrapText(String text, int maxCharsPerLine) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isBlank()) {
            lines.add("");
            return lines;
        }
        String[] words = text.trim().split("\\s+");
        StringBuilder current = new StringBuilder();
        for (String w : words) {
            if (current.length() > 0 && current.length() + 1 + w.length() > maxCharsPerLine) {
                lines.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) current.append(' ');
            current.append(w);
        }
        if (current.length() > 0) {
            lines.add(current.toString());
        }
        return lines;
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private EmbeddedPng loadOfficialLogo() {
        if (cachedLogo != null) {
            return cachedLogo;
        }
        synchronized (this) {
            if (cachedLogo != null) {
                return cachedLogo;
            }
            try {
                BufferedImage img = null;
                Path localAsset = Path.of("frontend", "assets", "kanishk-logo.png");
                if (Files.exists(localAsset)) {
                    img = ImageIO.read(localAsset.toFile());
                } else {
                    ClassPathResource res = new ClassPathResource("static/hrm/assets/kanishk-logo.png");
                    if (res.exists()) {
                        try (InputStream is = res.getInputStream()) {
                            img = ImageIO.read(is);
                        }
                    }
                }
                if (img == null) {
                    return null;
                }
                int w = img.getWidth();
                int h = img.getHeight();
                byte[] rgb = new byte[w * h * 3];
                byte[] alpha = new byte[w * h];
                int rgbIdx = 0;
                int aIdx = 0;
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int argb = img.getRGB(x, y);
                        alpha[aIdx++] = (byte) ((argb >>> 24) & 0xFF);
                        rgb[rgbIdx++] = (byte) ((argb >>> 16) & 0xFF);
                        rgb[rgbIdx++] = (byte) ((argb >>> 8) & 0xFF);
                        rgb[rgbIdx++] = (byte) (argb & 0xFF);
                    }
                }
                cachedLogo = new EmbeddedPng(w, h, deflate(rgb), deflate(alpha));
                return cachedLogo;
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private static byte[] deflate(byte[] raw) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try (DeflaterOutputStream dos = new DeflaterOutputStream(bos, deflater)) {
            dos.write(raw);
        } finally {
            deflater.end();
        }
        return bos.toByteArray();
    }
}
