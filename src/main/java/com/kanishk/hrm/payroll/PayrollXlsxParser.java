package com.kanishk.hrm.payroll;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Dependency-free, XXE-hardened OOXML (.xlsx) reader for controlled Payroll SalarySlip imports.
 */
public final class PayrollXlsxParser {

    private static final int MAX_ZIP_ENTRIES = 80;
    private static final int MAX_TOTAL_UNCOMPRESSED_BYTES = 10 * 1024 * 1024; // 10 MB

    private PayrollXlsxParser() {
    }

    public static final class ImportedRow {
        public final int rowNumber;
        public final String employeeCode;
        public final String employeeName;
        public final String department;
        public final String designation;
        public final Long annualCtcPaise;
        public final BigDecimal paidDays;
        public final BigDecimal overtimeHours;
        public final Long bonusPaise;
        public final Long employeePfPaise;
        public final Long employerPfPaise;
        public final Long professionalTaxPaise;
        public final Long tdsPaise;
        public final Long expectedGrossPaise;
        public final Long expectedNetPaise;
        public final Long reimbursementPaise;

        public ImportedRow(
                int rowNumber,
                String employeeCode,
                String employeeName,
                String department,
                String designation,
                Long annualCtcPaise,
                BigDecimal paidDays,
                BigDecimal overtimeHours,
                Long bonusPaise,
                Long employeePfPaise,
                Long employerPfPaise,
                Long professionalTaxPaise,
                Long tdsPaise,
                Long expectedGrossPaise,
                Long expectedNetPaise,
                Long reimbursementPaise) {
            this.rowNumber = rowNumber;
            this.employeeCode = employeeCode;
            this.employeeName = employeeName;
            this.department = department;
            this.designation = designation;
            this.annualCtcPaise = annualCtcPaise;
            this.paidDays = paidDays;
            this.overtimeHours = overtimeHours;
            this.bonusPaise = bonusPaise;
            this.employeePfPaise = employeePfPaise;
            this.employerPfPaise = employerPfPaise;
            this.professionalTaxPaise = professionalTaxPaise;
            this.tdsPaise = tdsPaise;
            this.expectedGrossPaise = expectedGrossPaise;
            this.expectedNetPaise = expectedNetPaise;
            this.reimbursementPaise = reimbursementPaise;
        }
    }

    public static List<ImportedRow> parseSalarySlipWorkbook(byte[] xlsxBytes) {
        if (xlsxBytes == null || xlsxBytes.length == 0) {
            throw new IllegalArgumentException("Empty workbook payload");
        }
        Map<String, byte[]> entries = readZipEntries(xlsxBytes);
        List<String> sharedStrings = parseSharedStrings(entries.get("xl/sharedStrings.xml"));
        String sheetPath = resolveSalarySheetPath(entries);
        byte[] sheetXml = entries.get(sheetPath);
        if (sheetXml == null) {
            throw new IllegalArgumentException("Worksheet XML not found in workbook");
        }
        return parseWorksheet(sheetXml, sharedStrings);
    }

    private static Map<String, byte[]> readZipEntries(byte[] zipBytes) {
        Map<String, byte[]> files = new HashMap<>();
        int totalBytes = 0;
        int count = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            byte[] buf = new byte[4096];
            while ((entry = zis.getNextEntry()) != null) {
                count++;
                if (count > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException("Workbook contains too many archive entries");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("xl/")) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    int read;
                    while ((read = zis.read(buf)) != -1) {
                        totalBytes += read;
                        if (totalBytes > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                            throw new IllegalArgumentException("Workbook exceeds maximum allowed uncompressed size");
                        }
                        bos.write(buf, 0, read);
                    }
                    files.put(name, bos.toByteArray());
                }
            }
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid .xlsx archive", ex);
        }
        if (files.isEmpty()) {
            throw new IllegalArgumentException("Not a valid .xlsx workbook");
        }
        return files;
    }

    private static List<String> parseSharedStrings(byte[] xml) {
        if (xml == null) {
            return List.of();
        }
        Document doc = parseXml(xml);
        NodeList siNodes = doc.getElementsByTagName("si");
        List<String> out = new ArrayList<>(siNodes.getLength());
        for (int i = 0; i < siNodes.getLength(); i++) {
            Element si = (Element) siNodes.item(i);
            NodeList tNodes = si.getElementsByTagName("t");
            StringBuilder text = new StringBuilder();
            for (int j = 0; j < tNodes.getLength(); j++) {
                text.append(tNodes.item(j).getTextContent());
            }
            out.add(text.toString());
        }
        return out;
    }

    private static String resolveSalarySheetPath(Map<String, byte[]> entries) {
        byte[] wbXml = entries.get("xl/workbook.xml");
        byte[] relsXml = entries.get("xl/_rels/workbook.xml.rels");
        if (wbXml != null && relsXml != null) {
            Map<String, String> relTargets = new HashMap<>();
            Document relDoc = parseXml(relsXml);
            NodeList rels = relDoc.getElementsByTagName("Relationship");
            for (int i = 0; i < rels.getLength(); i++) {
                Element rel = (Element) rels.item(i);
                relTargets.put(rel.getAttribute("Id"), rel.getAttribute("Target"));
            }
            Document wbDoc = parseXml(wbXml);
            NodeList sheets = wbDoc.getElementsByTagName("sheet");
            String firstTarget = null;
            for (int i = 0; i < sheets.getLength(); i++) {
                Element sh = (Element) sheets.item(i);
                String name = sh.getAttribute("name");
                String rId = sh.getAttribute("r:id");
                if (rId.isBlank()) {
                    rId = sh.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id");
                }
                String target = relTargets.get(rId);
                if (target != null) {
                    String normalized = target.startsWith("/") ? target.substring(1) : ("xl/" + target.replaceFirst("^\\./", ""));
                    if (firstTarget == null) firstTarget = normalized;
                    if ("SalarySlip".equalsIgnoreCase(name)) {
                        return normalized;
                    }
                }
            }
            if (firstTarget != null && entries.containsKey(firstTarget)) {
                return firstTarget;
            }
        }
        if (entries.containsKey("xl/worksheets/sheet2.xml")) return "xl/worksheets/sheet2.xml";
        return "xl/worksheets/sheet1.xml";
    }

    private static List<ImportedRow> parseWorksheet(byte[] sheetXml, List<String> sharedStrings) {
        Document doc = parseXml(sheetXml);
        NodeList rowNodes = doc.getElementsByTagName("row");
        Map<String, Integer> headerCols = new LinkedHashMap<>();
        int headerRowNum = -1;
        List<ImportedRow> out = new ArrayList<>();

        for (int i = 0; i < rowNodes.getLength(); i++) {
            Element rowEl = (Element) rowNodes.item(i);
            int rowNum = parseRowNum(rowEl.getAttribute("r"), i + 1);
            Map<Integer, String> cells = extractRowCells(rowEl, sharedStrings);
            if (cells.isEmpty()) {
                continue;
            }
            if (headerRowNum < 0) {
                for (Map.Entry<Integer, String> e : cells.entrySet()) {
                    String norm = normalizeHeader(e.getValue());
                    if ("EMPID".equals(norm) || "EMPLOYEECODE".equals(norm) || "EMPLOYEEID".equals(norm)) {
                        headerRowNum = rowNum;
                        break;
                    }
                }
                if (headerRowNum == rowNum) {
                    for (Map.Entry<Integer, String> e : cells.entrySet()) {
                        headerCols.put(normalizeHeader(e.getValue()), e.getKey());
                    }
                }
                continue;
            }

            String empCode = cellByHeader(cells, headerCols, "EMPID", "EMPLOYEECODE", "EMPLOYEEID");
            if (empCode == null || empCode.isBlank()) {
                continue;
            }
            String name = cellByHeader(cells, headerCols, "NAME", "EMPLOYEENAME", "FULLNAME");
            String dept = cellByHeader(cells, headerCols, "DEPARTMENT");
            String desig = cellByHeader(cells, headerCols, "DESIGNATION", "POSITION");
            Long ctcPaise = parseRupeesToPaise(cellByHeader(cells, headerCols, "CTC", "ANNUALCTC"));
            BigDecimal paidDays = parseDecimal(cellByHeader(cells, headerCols, "ATTENDENCE", "ATTENDANCE", "PAIDDAYS"), new BigDecimal("30.00"));
            BigDecimal otHours = parseHours(cellByHeader(cells, headerCols, "OTHOURS", "OVERTIMEHOURS"));
            Long bonusPaise = parseRupeesToPaiseOrZero(cellByHeader(cells, headerCols, "BONUS"));
            Long employerPf = parseRupeesToPaise(cellByHeader(cells, headerCols, "PFEMPLOYER", "EMPLOYERPF"));
            Long employeePf = parseRupeesToPaise(cellByHeader(cells, headerCols, "PFEMPLOYEE", "EMPLOYEEPF"));
            Long ptPaise = parseRupeesToPaise(cellByHeader(cells, headerCols, "PROFESSIONALTAX", "PT"));
            Long tdsPaise = parseRupeesToPaiseOrZero(cellByHeader(cells, headerCols, "TDS"));
            Long grossPaise = parseRupeesToPaise(cellByHeader(cells, headerCols, "GROSSSALARY", "GROSSEARNINGS"));
            Long netPaise = parseRupeesToPaise(cellByHeader(cells, headerCols, "INHANDSALARY", "NETPAY"));
            Long reimbPaise = parseRupeesToPaiseOrZero(cellByHeader(cells, headerCols, "REIMBURSEMENT", "TOTALREIMBURSEMENT"));

            out.add(new ImportedRow(
                    rowNum,
                    empCode.trim(),
                    name == null ? "" : name.trim(),
                    dept == null ? "" : dept.trim(),
                    desig == null ? "" : desig.trim(),
                    ctcPaise,
                    paidDays,
                    otHours,
                    bonusPaise,
                    employeePf,
                    employerPf,
                    ptPaise,
                    tdsPaise,
                    grossPaise,
                    netPaise,
                    reimbPaise
            ));
        }
        if (headerRowNum < 0) {
            throw new IllegalArgumentException("Workbook does not contain a recognizable SalarySlip header row (Emp ID, CTC, ...)");
        }
        return out;
    }

    private static Map<Integer, String> extractRowCells(Element rowEl, List<String> sharedStrings) {
        Map<Integer, String> cells = new HashMap<>();
        NodeList cNodes = rowEl.getElementsByTagName("c");
        for (int j = 0; j < cNodes.getLength(); j++) {
            Element c = (Element) cNodes.item(j);
            int colIdx = columnIndex(c.getAttribute("r"), j);
            String type = c.getAttribute("t");
            String val = null;
            if ("inlineStr".equals(type)) {
                NodeList tNodes = c.getElementsByTagName("t");
                if (tNodes.getLength() > 0) val = tNodes.item(0).getTextContent();
            } else {
                NodeList vNodes = c.getElementsByTagName("v");
                if (vNodes.getLength() > 0) {
                    String rawV = vNodes.item(0).getTextContent();
                    if ("s".equals(type)) {
                        int idx = Integer.parseInt(rawV.trim());
                        if (idx >= 0 && idx < sharedStrings.size()) val = sharedStrings.get(idx);
                    } else {
                        val = rawV;
                    }
                }
            }
            if (val != null && !val.isBlank()) {
                cells.put(colIdx, val.trim());
            }
        }
        return cells;
    }

    private static String cellByHeader(Map<Integer, String> cells, Map<String, Integer> headers, String... candidates) {
        for (String key : candidates) {
            Integer idx = headers.get(key);
            if (idx != null && cells.containsKey(idx)) {
                return cells.get(idx);
            }
        }
        return null;
    }

    private static String normalizeHeader(String raw) {
        return raw == null ? "" : raw.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private static int parseRowNum(String attr, int fallback) {
        try {
            return (attr == null || attr.isBlank()) ? fallback : Integer.parseInt(attr.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int columnIndex(String cellRef, int fallback) {
        if (cellRef == null || cellRef.isBlank()) return fallback;
        int col = 0;
        for (int i = 0; i < cellRef.length(); i++) {
            char ch = Character.toUpperCase(cellRef.charAt(i));
            if (ch >= 'A' && ch <= 'Z') {
                col = (col * 26) + (ch - 'A' + 1);
            } else {
                break;
            }
        }
        return col > 0 ? col - 1 : fallback;
    }

    private static Long parseRupeesToPaise(String raw) {
        if (raw == null || raw.isBlank() || "NA".equalsIgnoreCase(raw.trim()) || "N/A".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        String cleaned = raw.replace(",", "").trim();
        BigDecimal bd = new BigDecimal(cleaned);
        return bd.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static Long parseRupeesToPaiseOrZero(String raw) {
        Long val = parseRupeesToPaise(raw);
        return val == null ? 0L : val;
    }

    private static BigDecimal parseDecimal(String raw, BigDecimal fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        return new BigDecimal(raw.replace(",", "").trim()).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal parseHours(String raw) {
        if (raw == null || raw.isBlank()) return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        String cleaned = raw.toUpperCase(Locale.ROOT).replace("HRS.", "").replace("HRS", "").replace(",", "").trim();
        if (cleaned.isEmpty()) return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        return new BigDecimal(cleaned).setScale(2, RoundingMode.HALF_UP);
    }

    private static Document parseXml(byte[] xmlBytes) {
        try (InputStream is = new ByteArrayInputStream(xmlBytes)) {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setNamespaceAware(true);
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            dbf.setXIncludeAware(false);
            dbf.setExpandEntityReferences(false);
            DocumentBuilder db = dbf.newDocumentBuilder();
            return db.parse(is);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Malformed XML in .xlsx workbook", ex);
        }
    }
}
