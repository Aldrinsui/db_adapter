package com.dbbackup.cli;

import com.dbbackup.config.BackupConfig;
import com.dbbackup.config.ConnectionConfig;
import com.dbbackup.config.RestoreConfig;
import com.dbbackup.config.ScheduleConfig;
import com.dbbackup.config.StorageConfig;
import com.dbbackup.core.BackupService;
import com.dbbackup.core.RestoreService;
import com.dbbackup.core.VerificationService;
import com.dbbackup.db.DatabaseAdapter;
import com.dbbackup.db.DatabaseAdapterFactory;
import com.dbbackup.delta.BackupManifest;
import com.dbbackup.delta.ManifestStore;
import com.dbbackup.exception.ConfigurationException;
import com.dbbackup.exception.DbBackupException;
import com.dbbackup.logging.ActivityLogger;
import com.dbbackup.logging.ActivityRecord;
import com.dbbackup.schedule.SchedulerService;
import com.dbbackup.storage.StorageFactory;
import com.dbbackup.storage.StorageProvider;
import com.dbbackup.storage.StoredObject;
import com.dbbackup.util.DurationParser;
import com.dbbackup.util.SimpleJson;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Main CLI command dispatcher.
 */
public final class CliApplication {
    public static final String VERSION = "1.0.0";

    public int run(String[] args) {
        CliParser parser = null;
        try {
            parser = CliParser.parse(args);
            String cmd = parser.getCommand();
            if (parser.hasFlag("help")) {
                if ("help".equals(cmd)) {
                    HelpPrinter.printGeneralHelp();
                } else {
                    HelpPrinter.printCommandHelp(cmd);
                }
                return 0;
            }

            ActivityLogger logger = new ActivityLogger(
                    Path.of(parser.getOrDefault("log-file", "logs/db-backup.log")),
                    parser.hasFlag("verbose"));

            return switch (cmd) {
                case "help" -> {
                    String topic = parser.getPositionals().isEmpty() ? null : parser.getPositionals().get(0);
                    if (topic == null) HelpPrinter.printGeneralHelp();
                    else HelpPrinter.printCommandHelp(topic);
                    yield 0;
                }
                case "version" -> {
                    System.out.println("db-backup version " + VERSION);
                    yield 0;
                }
                case "test-connection" -> handleTestConnection(parser, logger);
                case "backup" -> handleBackup(parser, logger);
                case "restore" -> handleRestore(parser, logger);
                case "schedule" -> handleSchedule(parser, logger);
                case "list" -> handleList(parser);
                case "verify" -> handleVerify(parser);
                case "logs" -> handleLogs(parser, logger);
                default -> throw new ConfigurationException(
                        "Unknown command '" + cmd + "'. Run 'db-backup help' for usage.");
            };
        } catch (DbBackupException e) {
            System.err.println("Error: " + e.getMessage());
            if (parser != null && parser.hasFlag("verbose") && e.getCause() != null) {
                e.getCause().printStackTrace(System.err);
            }
            return e.getExitCode();
        } catch (Exception e) {
            System.err.println("Unexpected error: " + e.getMessage());
            if (parser != null && parser.hasFlag("verbose")) {
                e.printStackTrace(System.err);
            }
            return 1;
        }
    }

    private int handleTestConnection(CliParser parser, ActivityLogger logger) {
        ConnectionConfig conn = parser.toConnectionConfig();
        Instant start = Instant.now();
        String opId = "test-" + UUID.randomUUID().toString().substring(0, 8);
        try {
            DatabaseAdapter adapter = DatabaseAdapterFactory.getAdapter(conn.getDbType());
            adapter.testConnection(conn);
            Instant end = Instant.now();
            long durationMs = end.toEpochMilli() - start.toEpochMilli();
            logger.recordActivity(new ActivityRecord(
                    opId, "TEST_CONNECTION", conn.getDbType().getCanonicalName(),
                    conn.getEffectiveDatabaseName(), "", "", conn.getDisplayTarget(),
                    start, end, durationMs, "SUCCESS", 0L, null, "connection verified"));

            if (parser.hasFlag("json")) {
                System.out.println(SimpleJson.prettyPrint(Map.of(
                        "status", "SUCCESS",
                        "dbType", conn.getDbType().getCanonicalName(),
                        "target", conn.getDisplayTarget(),
                        "durationMs", durationMs)));
            } else {
                System.out.printf("Connection OK (%s -> %s) in %s%n",
                        conn.getDbType().getCanonicalName(),
                        conn.getDisplayTarget(),
                        DurationParser.formatDuration(durationMs));
            }
            return 0;
        } catch (DbBackupException e) {
            Instant end = Instant.now();
            logger.recordActivity(new ActivityRecord(
                    opId, "TEST_CONNECTION", conn.getDbType().getCanonicalName(),
                    conn.getEffectiveDatabaseName(), "", "", conn.getDisplayTarget(),
                    start, end, end.toEpochMilli() - start.toEpochMilli(),
                    "FAILED", 0L, e.getMessage(), null));
            throw e;
        }
    }

    private int handleBackup(CliParser parser, ActivityLogger logger) {
        BackupConfig config = parser.toBackupConfig();
        BackupService.BackupResult result = new BackupService().execute(config, logger);
        BackupManifest m = result.manifest();
        if (parser.hasFlag("json")) {
            System.out.println(SimpleJson.prettyPrint(m.toMap()));
        } else {
            System.out.printf(
                    "Backup SUCCESS%n"
                            + "  Backup ID   : %s%n"
                            + "  Database    : %s (%s)%n"
                            + "  Backup Type : %s%n"
                            + "  Compression : %s%n"
                            + "  Raw Size    : %s%n"
                            + "  Stored Size : %s%n"
                            + "  Chunks      : %d changed / %d total%n"
                            + "  Location    : %s%n"
                            + "  Duration    : %s%n",
                    m.getBackupId(),
                    m.getDatabase(), m.getDbType().getCanonicalName(),
                    m.getBackupType().getCliName(),
                    m.getCompression().getCliName(),
                    DurationParser.formatBytes(m.getRawBytes()),
                    DurationParser.formatBytes(m.getArchiveBytes()),
                    m.getChangedChunks(), m.getTotalChunks(),
                    m.getStorageLocation(),
                    DurationParser.formatDuration(result.activity().getDurationMs()));
        }
        return 0;
    }

    private int handleRestore(CliParser parser, ActivityLogger logger) {
        RestoreConfig config = parser.toRestoreConfig();
        RestoreService.RestoreResult result = new RestoreService().execute(config, logger);
        if (parser.hasFlag("json")) {
            System.out.println(SimpleJson.prettyPrint(result.activity().toMap()));
        } else {
            System.out.printf(
                    "Restore SUCCESS%n"
                            + "  Operation ID : %s%n"
                            + "  Target DB    : %s%n"
                            + "  Chain Steps  : %d%n"
                            + "  Raw Snapshot : %s%n"
                            + "  Duration     : %s%n",
                    result.operationId(),
                    result.targetDatabase(),
                    result.chainLength(),
                    DurationParser.formatBytes(result.restoredBytes()),
                    DurationParser.formatDuration(result.activity().getDurationMs()));
        }
        return 0;
    }

    private int handleSchedule(CliParser parser, ActivityLogger logger) throws InterruptedException {
        ScheduleConfig config = parser.toScheduleConfig();
        new SchedulerService().runScheduler(config, logger);
        return 0;
    }

    private int handleList(CliParser parser) throws Exception {
        StorageConfig storageCfg = parser.toStorageConfig();
        Path manifestDir = Path.of(parser.getOrDefault("manifest-dir", storageCfg.getLocalDirectory().toString()));
        ManifestStore store = new ManifestStore(manifestDir);
        List<BackupManifest> manifests = store.loadAll();

        if (parser.hasFlag("json")) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (BackupManifest m : manifests) out.add(m.toMap());
            System.out.println(SimpleJson.prettyPrint(Map.of("manifests", out)));
            return 0;
        }

        if (manifests.isEmpty()) {
            System.out.println("No tracked backups found in manifest directory: " + manifestDir.toAbsolutePath());
        } else {
            System.out.printf("%-24s %-11s %-14s %-12s %-10s %-10s %s%n",
                    "BACKUP ID", "DBMS", "DATABASE", "TYPE", "SIZE", "STORAGE", "LOCATION");
            System.out.println("-".repeat(105));
            for (int i = manifests.size() - 1; i >= 0; i--) {
                BackupManifest m = manifests.get(i);
                System.out.printf("%-24s %-11s %-14s %-12s %-10s %-10s %s%n",
                        m.getBackupId(),
                        m.getDbType().getCanonicalName(),
                        truncate(m.getDatabase(), 14),
                        m.getBackupType().getCliName(),
                        DurationParser.formatBytes(m.getArchiveBytes()),
                        m.getStorageType().getCliName(),
                        m.getStorageLocation());
            }
        }

        if (parser.get("storage") != null && !"local".equalsIgnoreCase(parser.get("storage"))) {
            StorageProvider provider = StorageFactory.create(storageCfg);
            List<StoredObject> objects = provider.list(null);
            System.out.println("\nRemote objects in " + storageCfg.getStorageType().getCliName() + ":");
            for (StoredObject obj : objects) {
                System.out.printf("  %-50s %10s  %s%n",
                        obj.key(), DurationParser.formatBytes(obj.sizeBytes()), obj.lastModified());
            }
        }
        return 0;
    }

    private int handleVerify(CliParser parser) throws Exception {
        StorageConfig storageCfg = parser.toStorageConfig();
        Path manifestDir = Path.of(parser.getOrDefault("manifest-dir", storageCfg.getLocalDirectory().toString()));
        String target = parser.get("backup");
        if ((target == null || target.isBlank()) && !parser.getPositionals().isEmpty()) {
            target = parser.getPositionals().get(0);
        }
        if (target == null || target.isBlank()) {
            throw new ConfigurationException("Backup ID or target (--backup / -b) is required for verify");
        }
        VerificationService.VerificationReport report =
                new VerificationService().verifyBackupChain(target, storageCfg, manifestDir);
        if (parser.hasFlag("json")) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("backupId", report.backupId());
            map.put("chainLength", report.chainLength());
            map.put("reconstructedBytes", report.reconstructedBytes());
            map.put("sha256", report.sha256());
            map.put("valid", report.valid());
            System.out.println(SimpleJson.prettyPrint(map));
        } else {
            System.out.printf("Verify SUCCESS: backup=%s chainLength=%d reconstructedSize=%s sha256=%s%n",
                    report.backupId(),
                    report.chainLength(),
                    DurationParser.formatBytes(report.reconstructedBytes()),
                    report.sha256());
        }
        return 0;
    }

    private int handleLogs(CliParser parser, ActivityLogger logger) throws Exception {
        int limit = parser.getInt("limit", 20);
        List<ActivityRecord> records = logger.readRecentRecords(limit);
        if (parser.hasFlag("json")) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (ActivityRecord r : records) list.add(r.toMap());
            System.out.println(SimpleJson.prettyPrint(Map.of("logs", list)));
            return 0;
        }
        if (records.isEmpty()) {
            System.out.println("No activity logs found at: " + logger.getHistoryFile().toAbsolutePath());
            return 0;
        }
        System.out.printf("%-24s %-15s %-8s %-11s %-14s %-10s %s%n",
                "START TIME", "OPERATION", "STATUS", "DBMS", "DATABASE", "DURATION", "DETAILS / ERROR");
        System.out.println("-".repeat(110));
        for (ActivityRecord r : records) {
            String note = r.isSuccess()
                    ? (r.getDetails() != null ? r.getDetails() : "")
                    : (r.getErrorMessage() != null ? r.getErrorMessage() : "");
            System.out.printf("%-24s %-15s %-8s %-11s %-14s %-10s %s%n",
                    r.getStartTime() != null ? r.getStartTime().toString() : "",
                    r.getOperation(),
                    r.getStatus(),
                    r.getDbType(),
                    truncate(r.getDatabase(), 14),
                    DurationParser.formatDuration(r.getDurationMs()),
                    truncate(note, 45));
        }
        return 0;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
