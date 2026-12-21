package com.kanishk.hrm.payroll;

import java.util.Locale;

public final class PayrollMasking {

    private PayrollMasking() {
    }

    public static String normalizeNullableIdentifier(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "NA".equalsIgnoreCase(trimmed) || "N/A".equalsIgnoreCase(trimmed)) {
            return null;
        }
        return trimmed;
    }

    public static String displayOrNa(String raw) {
        String norm = normalizeNullableIdentifier(raw);
        return norm == null ? "NA" : norm;
    }

    /**
     * Masks bank account numbers keeping at most the trailing 4 characters visible.
     * Example: "00000000001234" -> "XXXXXXXXXX1234"
     */
    public static String maskBankAccount(String raw) {
        String norm = normalizeNullableIdentifier(raw);
        if (norm == null) {
            return "NA";
        }
        if (norm.length() <= 4) {
            return "XXXX";
        }
        int maskedLen = norm.length() - 4;
        return "X".repeat(maskedLen) + norm.substring(maskedLen);
    }

    /**
     * Masks PAN numbers keeping first 2 and last 2 characters visible for list views.
     * Example: "ABCDE1234F" -> "ABXXXXXX4F"
     */
    public static String maskPan(String raw) {
        String norm = normalizeNullableIdentifier(raw);
        if (norm == null) {
            return "NA";
        }
        String upper = norm.toUpperCase(Locale.ROOT);
        if (upper.length() <= 4) {
            return "XXXX";
        }
        return upper.substring(0, 2)
                + "X".repeat(upper.length() - 4)
                + upper.substring(upper.length() - 2);
    }

    /**
     * Masks UAN numbers keeping trailing 4 digits visible for list views.
     * Example: "100000001234" -> "XXXXXXXX1234"
     */
    public static String maskUan(String raw) {
        String norm = normalizeNullableIdentifier(raw);
        if (norm == null) {
            return "NA";
        }
        if (norm.length() <= 4) {
            return "XXXX";
        }
        int maskedLen = norm.length() - 4;
        return "X".repeat(maskedLen) + norm.substring(maskedLen);
    }
}
