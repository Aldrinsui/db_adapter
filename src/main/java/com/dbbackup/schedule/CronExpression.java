package com.dbbackup.schedule;

import com.dbbackup.exception.ConfigurationException;

import java.time.DayOfWeek;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.BitSet;
import java.util.Locale;
import java.util.Map;

/**
 * Standard 5-field cron expression parser (minute hour day-of-month month day-of-week).
 */
public final class CronExpression {
    private static final Map<String, Integer> MONTH_NAMES = Map.ofEntries(
            Map.entry("JAN", 1), Map.entry("FEB", 2), Map.entry("MAR", 3), Map.entry("APR", 4),
            Map.entry("MAY", 5), Map.entry("JUN", 6), Map.entry("JUL", 7), Map.entry("AUG", 8),
            Map.entry("SEP", 9), Map.entry("OCT", 10), Map.entry("NOV", 11), Map.entry("DEC", 12));

    private static final Map<String, Integer> DOW_NAMES = Map.of(
            "SUN", 0, "MON", 1, "TUE", 2, "WED", 3, "THU", 4, "FRI", 5, "SAT", 6);

    private final String expression;
    private final BitSet minutes;
    private final BitSet hours;
    private final BitSet daysOfMonth;
    private final BitSet months;
    private final BitSet daysOfWeek;
    private final boolean domWildcard;
    private final boolean dowWildcard;

    private CronExpression(
            String expression,
            BitSet minutes,
            BitSet hours,
            BitSet daysOfMonth,
            BitSet months,
            BitSet daysOfWeek,
            boolean domWildcard,
            boolean dowWildcard) {
        this.expression = expression;
        this.minutes = minutes;
        this.hours = hours;
        this.daysOfMonth = daysOfMonth;
        this.months = months;
        this.daysOfWeek = daysOfWeek;
        this.domWildcard = domWildcard;
        this.dowWildcard = dowWildcard;
    }

    public static CronExpression parse(String expr) {
        if (expr == null || expr.isBlank()) {
            throw new ConfigurationException("Cron expression cannot be empty");
        }
        String normalized = normalizeAlias(expr.trim());
        String[] parts = normalized.split("\\s+");
        if (parts.length != 5) {
            throw new ConfigurationException(
                    "Invalid cron expression '" + expr + "'. Expected 5 fields: <min> <hour> <dom> <month> <dow>");
        }
        BitSet min = parseField(parts[0], 0, 59, Map.of(), false);
        BitSet hr = parseField(parts[1], 0, 23, Map.of(), false);
        BitSet dom = parseField(parts[2], 1, 31, Map.of(), false);
        BitSet mon = parseField(parts[3], 1, 12, MONTH_NAMES, false);
        BitSet dow = parseField(parts[4], 0, 7, DOW_NAMES, true);
        return new CronExpression(
                expr.trim(),
                min,
                hr,
                dom,
                mon,
                dow,
                "*".equals(parts[2]),
                "*".equals(parts[4]));
    }

    public boolean matches(ZonedDateTime dt) {
        if (!minutes.get(dt.getMinute())
                || !hours.get(dt.getHour())
                || !months.get(dt.getMonthValue())) {
            return false;
        }
        boolean domMatch = daysOfMonth.get(dt.getDayOfMonth());
        int dowVal = dt.getDayOfWeek() == DayOfWeek.SUNDAY ? 0 : dt.getDayOfWeek().getValue();
        boolean dowMatch = daysOfWeek.get(dowVal);
        if (!domWildcard && !dowWildcard) {
            return domMatch || dowMatch;
        }
        return domMatch && dowMatch;
    }

    public ZonedDateTime nextExecutionAfter(ZonedDateTime after) {
        ZonedDateTime candidate = after.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
        // Search up to 4 years to handle leap-day schedules cleanly
        ZonedDateTime limit = candidate.plusYears(4);
        while (candidate.isBefore(limit)) {
            if (!months.get(candidate.getMonthValue())) {
                candidate = candidate.plusMonths(1).withDayOfMonth(1).withHour(0).withMinute(0);
                continue;
            }
            if (!dayMatches(candidate)) {
                candidate = candidate.plusDays(1).withHour(0).withMinute(0);
                continue;
            }
            if (!hours.get(candidate.getHour())) {
                candidate = candidate.plusHours(1).withMinute(0);
                continue;
            }
            if (!minutes.get(candidate.getMinute())) {
                candidate = candidate.plusMinutes(1);
                continue;
            }
            return candidate;
        }
        throw new ConfigurationException("No valid execution time found within 4 years for cron: " + expression);
    }

    public String getExpression() {
        return expression;
    }

    private boolean dayMatches(ZonedDateTime dt) {
        boolean domMatch = daysOfMonth.get(dt.getDayOfMonth());
        int dowVal = dt.getDayOfWeek() == DayOfWeek.SUNDAY ? 0 : dt.getDayOfWeek().getValue();
        boolean dowMatch = daysOfWeek.get(dowVal);
        if (!domWildcard && !dowWildcard) {
            return domMatch || dowMatch;
        }
        return domMatch && dowMatch;
    }

    private static String normalizeAlias(String expr) {
        return switch (expr.toLowerCase(Locale.ROOT)) {
            case "@hourly" -> "0 * * * *";
            case "@daily", "@midnight" -> "0 0 * * *";
            case "@weekly" -> "0 0 * * 0";
            case "@monthly" -> "0 0 1 * *";
            case "@yearly", "@annually" -> "0 0 1 1 *";
            default -> expr;
        };
    }

    private static BitSet parseField(
            String field,
            int min,
            int max,
            Map<String, Integer> names,
            boolean isDow) {
        BitSet bits = new BitSet(max + 1);
        for (String token : field.split(",")) {
            if (token.isEmpty()) {
                throw new ConfigurationException("Empty token in cron field: " + field);
            }
            String[] stepParts = token.split("/");
            if (stepParts.length > 2) {
                throw new ConfigurationException("Invalid step syntax in cron token: " + token);
            }
            int step = 1;
            if (stepParts.length == 2) {
                step = Integer.parseInt(stepParts[1]);
                if (step <= 0) {
                    throw new ConfigurationException("Cron step must be > 0: " + token);
                }
            }

            String rangePart = stepParts[0];
            int start;
            int end;
            if ("*".equals(rangePart)) {
                start = min;
                end = isDow ? 6 : max;
            } else if (rangePart.contains("-")) {
                String[] bounds = rangePart.split("-");
                if (bounds.length != 2) {
                    throw new ConfigurationException("Invalid range in cron token: " + token);
                }
                start = parseSingleValue(bounds[0], min, max, names);
                end = parseSingleValue(bounds[1], min, max, names);
                if (start > end) {
                    throw new ConfigurationException("Cron range start > end in token: " + token);
                }
            } else {
                start = parseSingleValue(rangePart, min, max, names);
                end = stepParts.length == 2 ? (isDow ? 6 : max) : start;
            }

            for (int v = start; v <= end; v += step) {
                int normalized = (isDow && v == 7) ? 0 : v;
                bits.set(normalized);
            }
        }
        return bits;
    }

    private static int parseSingleValue(String token, int min, int max, Map<String, Integer> names) {
        String upper = token.trim().toUpperCase(Locale.ROOT);
        Integer mapped = names.get(upper);
        int val = mapped != null ? mapped : Integer.parseInt(upper);
        if (val < min || val > max) {
            throw new ConfigurationException("Cron value " + val + " out of range [" + min + ", " + max + "]");
        }
        return val;
    }
}
