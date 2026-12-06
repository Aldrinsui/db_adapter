package com.dbbackup.logging;

import com.dbbackup.util.DurationParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thread-safe logger that writes structured activity logs to a text log file
 * and a JSONL audit history file.
 */
public final class ActivityLogger {
    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS z").withZone(ZoneId.systemDefault());

    private final Path logFile;
    private final Path historyFile;
    private final boolean verbose;

    public ActivityLogger(Path logFile, boolean verbose) {
        this.logFile = logFile != null ? logFile : Path.of("logs", "db-backup.log");
        Path parent = this.logFile.getParent();
        this.historyFile = parent != null ? parent.resolve("history.jsonl") : Path.of("history.jsonl");
        this.verbose = verbose;
    }

    public synchronized void info(String message) {
        writeTextLine("INFO", message);
        if (verbose) {
            System.out.println("[INFO] " + message);
        }
    }

    public synchronized void warn(String message) {
        writeTextLine("WARN", message);
        System.err.println("[WARN] " + message);
    }

    public synchronized void error(String message, Throwable error) {
        String full = error != null ? message + " | " + error.getMessage() : message;
        writeTextLine("ERROR", full);
        if (verbose && error != null) {
            error.printStackTrace(System.err);
        }
    }

    public synchronized void recordActivity(ActivityRecord record) {
        StringBuilder sb = new StringBuilder();
        sb.append("op=").append(record.getOperation())
          .append(" id=").append(record.getOperationId())
          .append(" status=").append(record.getStatus())
          .append(" db=").append(record.getDbType()).append(":").append(record.getDatabase());
        if (record.getBackupType() != null && !record.getBackupType().isBlank()) {
            sb.append(" type=").append(record.getBackupType());
        }
        if (record.getStorage() != null && !record.getStorage().isBlank()) {
            sb.append(" storage=").append(record.getStorage());
        }
        if (record.getLocation() != null && !record.getLocation().isBlank()) {
            sb.append(" location=").append(record.getLocation());
        }
        sb.append(" start=").append(record.getStartTime())
          .append(" end=").append(record.getEndTime())
          .append(" duration=").append(DurationParser.formatDuration(record.getDurationMs()))
          .append(" (").append(record.getDurationMs()).append("ms)");
        if (record.getSizeBytes() > 0) {
            sb.append(" size=").append(DurationParser.formatBytes(record.getSizeBytes()));
        }
        if (record.getDetails() != null && !record.getDetails().isBlank()) {
            sb.append(" details=\"").append(record.getDetails()).append("\"");
        }
        if (record.getErrorMessage() != null && !record.getErrorMessage().isBlank()) {
            sb.append(" error=\"").append(record.getErrorMessage()).append("\"");
        }

        writeTextLine(record.isSuccess() ? "AUDIT" : "ERROR", sb.toString());
        appendLine(historyFile, record.toJsonLine());
    }

    public List<ActivityRecord> readRecentRecords(int limit) throws IOException {
        if (!Files.exists(historyFile)) {
            return Collections.emptyList();
        }
        List<String> lines = Files.readAllLines(historyFile, StandardCharsets.UTF_8);
        List<ActivityRecord> records = new ArrayList<>();
        int start = Math.max(0, lines.size() - Math.max(1, limit));
        for (int i = start; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (!line.isEmpty()) {
                try {
                    records.add(ActivityRecord.fromJsonLine(line));
                } catch (RuntimeException ignored) {
                    // Skip malformed audit line rather than failing log inspection
                }
            }
        }
        return records;
    }

    public Path getLogFile() {
        return logFile;
    }

    public Path getHistoryFile() {
        return historyFile;
    }

    private void writeTextLine(String level, String message) {
        String formatted = TS_FMT.format(Instant.now()) + " [" + level + "] " + message;
        appendLine(logFile, formatted);
    }

    private void appendLine(Path target, String line) {
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(
                    target,
                    line + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("[WARN] Failed to write log file " + target + ": " + e.getMessage());
        }
    }
}
