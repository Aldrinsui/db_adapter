package com.dbbackup.db;

import com.dbbackup.config.ConnectionConfig;
import com.dbbackup.config.DatabaseType;
import com.dbbackup.core.CommandExecutor;
import com.dbbackup.core.SqlSelectiveFilter;
import com.dbbackup.exception.BackupException;
import com.dbbackup.exception.DatabaseConnectionException;
import com.dbbackup.exception.RestoreException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * SQLite adapter using sqlite3 CLI (.backup, .restore, .dump, PRAGMA quick_check)
 * and SQLite file-header verification.
 */
public final class SqliteAdapter implements DatabaseAdapter {
    private static final byte[] SQLITE_MAGIC = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);

    @Override
    public DatabaseType getType() {
        return DatabaseType.SQLITE;
    }

    @Override
    public void testConnection(ConnectionConfig config) {
        config.validateForOperation(true);
        Path dbPath = Path.of(config.getDatabase());
        if (!Files.exists(dbPath) || !Files.isRegularFile(dbPath)) {
            throw new DatabaseConnectionException("SQLite database file does not exist: " + dbPath.toAbsolutePath());
        }
        if (!hasSqliteHeader(dbPath)) {
            throw new DatabaseConnectionException("File is not a valid SQLite 3 database: " + dbPath.toAbsolutePath());
        }
        if (!CommandExecutor.isExecutableAvailable("sqlite3")) {
            throw new DatabaseConnectionException("SQLite CLI ('sqlite3') not found on PATH.");
        }
        CommandExecutor.CommandResult res = CommandExecutor.execute(
                List.of("sqlite3", dbPath.toAbsolutePath().toString(), "PRAGMA quick_check;"),
                Map.of(), null, null, config.getTimeoutSeconds());
        if (res.exitCode() != 0 || !res.stdout().toLowerCase().contains("ok")) {
            throw new DatabaseConnectionException(
                    "SQLite integrity/connection check failed for " + dbPath + ": " + res.stderr() + " " + res.stdout());
        }
    }

    @Override
    public SnapshotArtifact createFullSnapshot(ConnectionConfig config, Path workDir, List<String> tables) throws IOException {
        if (!CommandExecutor.isExecutableAvailable("sqlite3")) {
            throw new BackupException("SQLite CLI ('sqlite3') not found on PATH.");
        }
        config.validateForOperation(true);
        Path sourceDb = Path.of(config.getDatabase()).toAbsolutePath();
        Files.createDirectories(workDir);

        if (tables != null && !tables.isEmpty()) {
            validateTableIdentifiers(tables);
            Path outSql = workDir.resolve(config.getEffectiveDatabaseName() + ".sql");
            String dumpCmd = ".dump " + String.join(" ", tables);
            CommandExecutor.CommandResult res = CommandExecutor.execute(
                    List.of("sqlite3", sourceDb.toString(), dumpCmd),
                    Map.of(), null, outSql, Math.max(300, config.getTimeoutSeconds()));
            if (res.exitCode() != 0) {
                throw new BackupException("sqlite3 .dump failed: " + res.stderr());
            }
            return new SnapshotArtifact(outSql, "sqlite-sql");
        }

        Path outDb = workDir.resolve(config.getEffectiveDatabaseName() + ".db");
        String backupDotCmd = ".backup '" + outDb.toAbsolutePath().toString().replace("'", "''") + "'";
        CommandExecutor.CommandResult res = CommandExecutor.execute(
                List.of("sqlite3", sourceDb.toString(), backupDotCmd),
                Map.of(), null, null, Math.max(300, config.getTimeoutSeconds()));
        if (res.exitCode() != 0) {
            throw new BackupException("sqlite3 .backup failed: " + res.stderr());
        }
        return new SnapshotArtifact(outDb, "sqlite-backup");
    }

    @Override
    public void restoreSnapshot(
            ConnectionConfig config,
            Path rawSnapshotFile,
            String format,
            List<String> selectiveTablesOrCollections,
            boolean dropExisting,
            boolean createDbIfMissing) throws IOException {
        if (!CommandExecutor.isExecutableAvailable("sqlite3")) {
            throw new RestoreException("SQLite CLI ('sqlite3') not found on PATH.");
        }
        config.validateForOperation(false);
        Path targetDb = Path.of(config.getDatabase()).toAbsolutePath();
        if (targetDb.getParent() != null) {
            Files.createDirectories(targetDb.getParent());
        }
        if (!Files.exists(targetDb) && !createDbIfMissing) {
            throw new RestoreException("Target SQLite database does not exist (pass --create-db to create): " + targetDb);
        }

        boolean isSqlDump = "sqlite-sql".equalsIgnoreCase(format)
                || rawSnapshotFile.getFileName().toString().toLowerCase().endsWith(".sql");

        if (isSqlDump) {
            restoreFromSqlDump(targetDb, rawSnapshotFile, selectiveTablesOrCollections, dropExisting);
            return;
        }

        if (selectiveTablesOrCollections == null || selectiveTablesOrCollections.isEmpty()) {
            if (dropExisting && Files.exists(targetDb)) {
                Files.deleteIfExists(targetDb);
            }
            String restoreCmd = ".restore '" + rawSnapshotFile.toAbsolutePath().toString().replace("'", "''") + "'";
            CommandExecutor.CommandResult res = CommandExecutor.execute(
                    List.of("sqlite3", targetDb.toString(), restoreCmd),
                    Map.of(), null, null, 3600);
            if (res.exitCode() != 0) {
                throw new RestoreException("sqlite3 .restore failed: " + res.stderr());
            }
            return;
        }

        // Selective table restoration from binary SQLite backup using sqlite3 .dump <tables>
        validateTableIdentifiers(selectiveTablesOrCollections);
        Path extractedSql = Files.createTempFile("sqlite-selective-", ".sql");
        Path finalSql = Files.createTempFile("sqlite-selective-final-", ".sql");
        try {
            String dumpCmd = ".dump " + String.join(" ", selectiveTablesOrCollections);
            CommandExecutor.CommandResult dumpRes = CommandExecutor.execute(
                    List.of("sqlite3", rawSnapshotFile.toAbsolutePath().toString(), dumpCmd),
                    Map.of(), null, extractedSql, 1800);
            if (dumpRes.exitCode() != 0) {
                throw new RestoreException("Failed to extract selective tables from SQLite backup: " + dumpRes.stderr());
            }

            if (dropExisting) {
                StringBuilder dropHeader = new StringBuilder();
                for (String tbl : selectiveTablesOrCollections) {
                    if (tbl != null && !tbl.isBlank()) {
                        dropHeader.append("DROP TABLE IF EXISTS \"")
                                  .append(tbl.trim().replace("\"", "\"\""))
                                  .append("\";\n");
                    }
                }
                String extractedContent = Files.readString(extractedSql, StandardCharsets.UTF_8);
                Files.writeString(finalSql, dropHeader + extractedContent, StandardCharsets.UTF_8);
            } else {
                Files.copy(extractedSql, finalSql, StandardCopyOption.REPLACE_EXISTING);
            }

            CommandExecutor.CommandResult restoreRes = CommandExecutor.execute(
                    List.of("sqlite3", targetDb.toString()),
                    Map.of(), finalSql, null, 3600);
            if (restoreRes.exitCode() != 0) {
                throw new RestoreException("Selective SQLite restore failed: " + restoreRes.stderr());
            }
        } finally {
            Files.deleteIfExists(extractedSql);
            Files.deleteIfExists(finalSql);
        }
    }

    private void restoreFromSqlDump(
            Path targetDb,
            Path sqlFile,
            List<String> selectiveTables,
            boolean dropExisting) throws IOException {
        Path toApply = sqlFile;
        Path tempFiltered = null;
        try {
            if (selectiveTables != null && !selectiveTables.isEmpty()) {
                tempFiltered = Files.createTempFile("sqlite-sql-selective-", ".sql");
                SqlSelectiveFilter.filterSqlFile(sqlFile, tempFiltered, selectiveTables, dropExisting);
                toApply = tempFiltered;
            } else if (dropExisting && Files.exists(targetDb)) {
                Files.deleteIfExists(targetDb);
            }
            CommandExecutor.CommandResult res = CommandExecutor.execute(
                    List.of("sqlite3", targetDb.toString()),
                    Map.of(), toApply, null, 3600);
            if (res.exitCode() != 0) {
                throw new RestoreException("SQLite SQL restore failed: " + res.stderr());
            }
        } finally {
            if (tempFiltered != null) {
                Files.deleteIfExists(tempFiltered);
            }
        }
    }

    private static void validateTableIdentifiers(List<String> tables) {
        for (String t : tables) {
            if (t == null || t.isBlank() || !t.trim().matches("[a-zA-Z0-9_.$]+")) {
                throw new RestoreException("Invalid SQLite table identifier: '" + t + "'");
            }
        }
    }

    private static boolean hasSqliteHeader(Path dbPath) {
        try (InputStream in = Files.newInputStream(dbPath)) {
            byte[] header = new byte[16];
            int read = in.readNBytes(header, 0, 16);
            return read == 16 && Arrays.equals(header, SQLITE_MAGIC);
        } catch (IOException e) {
            return false;
        }
    }
}
