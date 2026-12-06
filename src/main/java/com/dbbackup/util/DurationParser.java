package com.dbbackup.util;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses human-readable durations (e.g. 30s, 15m, 6h, 1d) and formats
 * durations and byte sizes cleanly.
 */
public final class DurationParser {

    private static final Pattern DURATION_PATTERN = Pattern.compile("^(\\d+)\\s*(ms|s|m|h|d)$", Pattern.CASE_INSENSITIVE);

    private DurationParser() {}

    public static Duration parse(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("Duration specification cannot be empty");
        }
        Matcher m = DURATION_PATTERN.matcher(spec.trim());
        if (!m.matches()) {
            throw new IllegalArgumentException("Invalid duration '" + spec + "'. Expected format like 30s, 15m, 6h, 1d");
        }
        long amount = Long.parseLong(m.group(1));
        if (amount <= 0) {
            throw new IllegalArgumentException("Duration must be positive: " + spec);
        }
        return switch (m.group(2).toLowerCase(Locale.ROOT)) {
            case "ms" -> Duration.ofMillis(amount);
            case "s" -> Duration.ofSeconds(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            case "d" -> Duration.ofDays(amount);
            default -> throw new IllegalArgumentException("Unsupported duration unit: " + m.group(2));
        };
    }

    public static String formatDuration(long millis) {
        if (millis < 1000) {
            return millis + " ms";
        }
        double seconds = millis / 1000.0;
        if (seconds < 60) {
            return String.format(Locale.ROOT, "%.2f s", seconds);
        }
        long totalSeconds = millis / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long secs = totalSeconds % 60;
        if (hours > 0) {
            return String.format(Locale.ROOT, "%dh %dm %ds", hours, minutes, secs);
        }
        return String.format(Locale.ROOT, "%dm %ds", minutes, secs);
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB"};
        double val = bytes;
        int idx = -1;
        while (val >= 1024 && idx < units.length - 1) {
            val /= 1024.0;
            idx++;
        }
        return String.format(Locale.ROOT, "%.2f %s", val, units[idx]);
    }
}
