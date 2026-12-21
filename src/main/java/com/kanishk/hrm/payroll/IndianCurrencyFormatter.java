package com.kanishk.hrm.payroll;

public final class IndianCurrencyFormatter {

    private static final String[] UNITS = {
            "", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine",
            "Ten", "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen",
            "Seventeen", "Eighteen", "Nineteen"
    };

    private static final String[] TENS = {
            "", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety"
    };

    private IndianCurrencyFormatter() {
    }

    /**
     * Formats exact integer paise using Indian comma grouping (#,##,##0.00).
     * Example: 13307564 -> "1,33,075.64"
     */
    public static String formatIndianNumber(long paise) {
        boolean negative = paise < 0;
        long abs = Math.abs(paise);
        long rupees = abs / 100L;
        long remPaise = abs % 100L;
        String grouped = groupIndianInteger(rupees);
        String formatted = String.format("%s.%02d", grouped, remPaise);
        return negative ? "-" + formatted : formatted;
    }

    public static String formatInrCode(long paise, String currency) {
        String code = (currency == null || currency.isBlank()) ? "INR" : currency.trim().toUpperCase();
        if ("INR".equals(code)) {
            return "INR " + formatIndianNumber(paise);
        }
        return code + " " + formatIndianNumber(paise);
    }

    public static String groupIndianInteger(long value) {
        if (value < 0) {
            return "-" + groupIndianInteger(-value);
        }
        if (value < 1000L) {
            return Long.toString(value);
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%03d", value % 1000L));
        long rem = value / 1000L;
        while (rem > 0) {
            sb.insert(0, ',');
            if (rem >= 100L) {
                sb.insert(0, String.format("%02d", rem % 100L));
            } else {
                sb.insert(0, Long.toString(rem));
            }
            rem /= 100L;
        }
        return sb.toString();
    }

    /**
     * Converts non-negative integer paise to Indian numbering words.
     * Example: 13307564 -> "One Lakh Thirty Three Thousand Seventy Five Rupees and Sixty Four Paise Only"
     */
    public static String toIndianWords(long paise) {
        if (paise < 0) {
            throw new IllegalArgumentException("Amount in paise cannot be negative");
        }
        long rupees = paise / 100L;
        int remPaise = (int) (paise % 100L);

        String rupeeWords = rupees == 0L ? "Zero" : convertIndianIntegerToWords(rupees);
        String rupeeUnit = rupees == 1L ? "Rupee" : "Rupees";

        if (remPaise == 0) {
            return rupeeWords + " " + rupeeUnit + " Only";
        }
        String paiseWords = twoDigitWords(remPaise);
        String paiseUnit = remPaise == 1 ? "Paisa" : "Paise";
        return rupeeWords + " " + rupeeUnit + " and " + paiseWords + " " + paiseUnit + " Only";
    }

    private static String convertIndianIntegerToWords(long n) {
        if (n == 0L) {
            return "";
        }
        StringBuilder parts = new StringBuilder();
        if (n >= 10_000_000L) {
            appendPart(parts, convertIndianIntegerToWords(n / 10_000_000L) + " Crore");
            n %= 10_000_000L;
        }
        if (n >= 100_000L) {
            appendPart(parts, twoDigitWords((int) (n / 100_000L)) + " Lakh");
            n %= 100_000L;
        }
        if (n >= 1_000L) {
            appendPart(parts, twoDigitWords((int) (n / 1_000L)) + " Thousand");
            n %= 1_000L;
        }
        if (n >= 100L) {
            appendPart(parts, UNITS[(int) (n / 100L)] + " Hundred");
            n %= 100L;
        }
        if (n > 0L) {
            appendPart(parts, twoDigitWords((int) n));
        }
        return parts.toString();
    }

    private static String twoDigitWords(int n) {
        if (n < 20) {
            return UNITS[n];
        }
        int ten = n / 10;
        int unit = n % 10;
        return unit == 0 ? TENS[ten] : TENS[ten] + " " + UNITS[unit];
    }

    private static void appendPart(StringBuilder sb, String part) {
        if (part == null || part.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(part.trim());
    }
}
