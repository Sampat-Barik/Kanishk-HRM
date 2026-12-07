package com.kanishk.hrm.analytics.utils;

import com.kanishk.hrm.analytics.model.AggregationInterval;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class PeriodBucketingUtils {

    private PeriodBucketingUtils() {}

    public static String bucketKey(LocalDate date, AggregationInterval interval) {
        if (interval == null || interval == AggregationInterval.MONTH) {
            return bucketKey(date, "month");
        }
        switch (interval) {
            case DAY:
                return date.toString();
            case WEEK:
                int weekYear = date.get(IsoFields.WEEK_BASED_YEAR);
                int week = date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
                return String.format("%04d-W%02d", weekYear, week);
            case QUARTER:
            case YEAR:
            default:
                return bucketKey(date, interval.getWireValue());
        }
    }

    public static String bucketLabel(String key, AggregationInterval interval) {
        if (interval == AggregationInterval.MONTH || interval == null) {
            return bucketLabel(key, "month");
        }
        return key;
    }

    public static List<String> generateBucketKeys(LocalDate start, LocalDate end, AggregationInterval interval) {
        if (interval == null || interval == AggregationInterval.MONTH
                || interval == AggregationInterval.QUARTER || interval == AggregationInterval.YEAR) {
            return generateBucketKeys(start, end, interval == null ? "month" : interval.getWireValue());
        }
        if (interval == AggregationInterval.DAY) {
            List<String> keys = new ArrayList<>();
            LocalDate cur = start;
            while (!cur.isAfter(end)) {
                keys.add(cur.toString());
                cur = cur.plusDays(1);
            }
            return keys;
        }
        Set<String> weeks = new LinkedHashSet<>();
        LocalDate cur = start;
        while (!cur.isAfter(end)) {
            weeks.add(bucketKey(cur, AggregationInterval.WEEK));
            cur = cur.plusDays(1);
        }
        return new ArrayList<>(weeks);
    }

    public static String bucketKey(LocalDate date, String groupBy) {
        if ("year".equals(groupBy)) {
            return String.valueOf(date.getYear());
        }
        if ("quarter".equals(groupBy)) {
            int q = ((date.getMonthValue() - 1) / 3) + 1;
            return date.getYear() + "-Q" + q;
        }
        return String.format("%04d-%02d", date.getYear(), date.getMonthValue());
    }

    public static String bucketLabel(String key, String groupBy) {
        if ("year".equals(groupBy) || "quarter".equals(groupBy)) {
            return key;
        }
        YearMonth ym = YearMonth.parse(key);
        return ym.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + ym.getYear();
    }

    public static List<String> generateBucketKeys(LocalDate start, LocalDate end, String groupBy) {
        List<String> keys = new ArrayList<>();
        if ("year".equals(groupBy)) {
            for (int y = start.getYear(); y <= end.getYear(); y++) {
                keys.add(String.valueOf(y));
            }
            return keys;
        }
        if ("quarter".equals(groupBy)) {
            int y = start.getYear();
            int q = ((start.getMonthValue() - 1) / 3) + 1;
            int endY = end.getYear();
            int endQ = ((end.getMonthValue() - 1) / 3) + 1;
            while (y < endY || (y == endY && q <= endQ)) {
                keys.add(y + "-Q" + q);
                q++;
                if (q > 4) {
                    q = 1;
                    y++;
                }
            }
            return keys;
        }
        YearMonth cur = YearMonth.from(start);
        YearMonth last = YearMonth.from(end);
        while (!cur.isAfter(last)) {
            keys.add(String.format("%04d-%02d", cur.getYear(), cur.getMonthValue()));
            cur = cur.plusMonths(1);
        }
        return keys;
    }

    public static Map<String, Integer> countWorkingDaysByBucket(
            LocalDate start,
            LocalDate end,
            AggregationInterval interval,
            Set<Integer> closedWeekdays,
            Set<LocalDate> holidays) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String key : generateBucketKeys(start, end, interval)) {
            counts.put(key, 0);
        }
        LocalDate cur = start;
        while (!cur.isAfter(end)) {
            int weekday = cur.getDayOfWeek().getValue();
            boolean isClosed = closedWeekdays.isEmpty()
                    ? (cur.getDayOfWeek() == DayOfWeek.SATURDAY || cur.getDayOfWeek() == DayOfWeek.SUNDAY)
                    : closedWeekdays.contains(weekday);
            if (!isClosed && !holidays.contains(cur)) {
                String k = bucketKey(cur, interval);
                counts.put(k, counts.getOrDefault(k, 0) + 1);
            }
            cur = cur.plusDays(1);
        }
        return counts;
    }

    public static Map<String, Integer> countWorkingDaysByBucket(
            LocalDate start,
            LocalDate end,
            String groupBy,
            Set<Integer> closedWeekdays,
            Set<LocalDate> holidays) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String key : generateBucketKeys(start, end, groupBy)) {
            counts.put(key, 0);
        }
        LocalDate cur = start;
        while (!cur.isAfter(end)) {
            int weekday = cur.getDayOfWeek().getValue(); // 1=Mon .. 7=Sun
            boolean isClosed = closedWeekdays.isEmpty()
                    ? (cur.getDayOfWeek() == DayOfWeek.SATURDAY || cur.getDayOfWeek() == DayOfWeek.SUNDAY)
                    : closedWeekdays.contains(weekday);
            if (!isClosed && !holidays.contains(cur)) {
                String k = bucketKey(cur, groupBy);
                counts.put(k, counts.getOrDefault(k, 0) + 1);
            }
            cur = cur.plusDays(1);
        }
        return counts;
    }

    public static double round2(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return 0.0;
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    public static double minorToMajor(long minorUnits) {
        return BigDecimal.valueOf(minorUnits).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP).doubleValue();
    }
}
