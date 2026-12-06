package com.dbbackup.db;

import com.dbbackup.config.ConnectionConfig;
import com.dbbackup.config.DatabaseType;
import com.dbbackup.core.CommandExecutor;
import com.dbbackup.core.SqlSelectiveFilter;
import com.dbbackup.exception.BackupException;
import com.dbbackup.exception.DatabaseConnectionException;
import com.dbbackup.exception.RestoreException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * PostgreSQL adapter using psql, pg_dump (-Fc -Z 0 for native selective restore + CDC delta),
 * and pg_restore, with PGPASSWORD environment-variable authentication.
 */
public final class PostgresAdapter implements DatabaseAdapter {

    @Override
    public DatabaseType getType() {
        return DatabaseType.POSTGRESQL;
    }

    @Override
    public void testConnection(ConnectionConfig config) {
        if (!CommandExecutor.isExecutableAvailable("psql")) {
            throw new DatabaseConnectionException("PostgreSQL client ('psql') not found on PATH.");
        }
        List<String> cmd = baseArgs("psql", config);
        cmd.add("-d");
        cmd.add(config.getDatabase() != null && !config.getDatabase().isBlank() ? config.getDatabase() : "postgres");
        cmd.add("-c");
        cmd.add("SELECT 1;");

        CommandExecutor.CommandResult res = CommandExecutor.execute(
                cmd, buildEnv(config), null, null, config.getTimeoutSeconds());
        if (res.exitCode() != 0) {
            throw new DatabaseConnectionException(
                    "PostgreSQL connection failed for " + config.getDisplayTarget() + ": " + res.stderr());
        }
    }

    @Override
    public SnapshotArtifact createFullSnapshot(ConnectionConfig config, Path workDir, List<String> tables) throws IOException {
        if (!CommandExecutor.isExecutableAvailable("pg_dump")) {
            throw new BackupException("PostgreSQL dump utility ('pg_dump') not found on PATH.");
        }
        config.validateForOperation(true);
        Files.createDirectories(workDir);
        Path outFile = workDir.resolve(config.getEffectiveDatabaseName() + ".dump");

        List<String> cmd = baseArgs("pg_dump", config);
        cmd.add("-Fc");            // custom format supports selective pg_restore -t
        cmd.add("-Z");
        cmd.add("0");              // leave uncompressed here so FastCDC + outer compression handle it
        cmd.add("-f");
        cmd.add(outFile.toAbsolutePath().toString());
        if (tables != null) {
            for (String table : tables) {
                if (table != null && !table.isBlank()) {
                    cmd.add("-t");
                    cmd.add(table.trim());
                }
            }
        }
        cmd.add(config.getDatabase());

        CommandExecutor.CommandResult res = CommandExecutor.execute(
                cmd, buildEnv(config), null, null, Math.max(300, config.getTimeoutSeconds()));
        if (res.exitCode() != 0) {
            throw new BackupException("pg_dump failed (exit " + res.exitCode() + "): " + res.stderr());
        }
        return new SnapshotArtifact(outFile, "pg-custom");
    }

    @Override
    public void restoreSnapshot(
            ConnectionConfig config,
            Path rawSnapshotFile,
            String format,
            List<String> selectiveTablesOrCollections,
            boolean dropExisting,
            boolean createDbIfMissing) throws IOException {
        config.validateForOperation(false);

        if (createDbIfMissing) {
            ensureDatabaseExists(config);
        }

        boolean isPlainSql = "pg-sql".equalsIgnoreCase(format)
                || rawSnapshotFile.getFileName().toString().toLowerCase().endsWith(".sql");

        if (isPlainSql) {
            restorePlainSql(config, rawSnapshotFile, selectiveTablesOrCollections, dropExisting);
        } else {
            restoreCustomArchive(config, rawSnapshotFile, selectiveTablesOrCollections, dropExisting);
        }
    }

    private void ensureDatabaseExists(ConnectionConfig config) {
        if (!CommandExecutor.isExecutableAvailable("psql")) {
            throw new RestoreException("PostgreSQL client ('psql') not found on PATH.");
        }
        List<String> checkCmd = baseArgs("psql", config);
        checkCmd.add("-d");
        checkCmd.add("postgres");
        checkCmd.add("-tAc");
        checkCmd.add("SELECT 1 FROM pg_database WHERE datname = '" + config.getDatabase().replace("'", "''") + "';");
        CommandExecutor.CommandResult checkRes = CommandExecutor.execute(
                checkCmd, buildEnv(config), null, null, config.getTimeoutSeconds());
        if (checkRes.exitCode() == 0 && "1".equals(checkRes.stdout().trim())) {
            return;
        }
        List<String> createCmd = baseArgs("psql", config);
        createCmd.add("-d");
        createCmd.add("postgres");
        createCmd.add("-c");
        createCmd.add("CREATE DATABASE \"" + config.getDatabase().replace("\"", "\"\"") + "\";");
        CommandExecutor.CommandResult createRes = CommandExecutor.execute(
                createCmd, buildEnv(config), null, null, config.getTimeoutSeconds());
        if (createRes.exitCode() != 0) {
            throw new RestoreException("Failed to create target PostgreSQL database: " + createRes.stderr());
        }
    }

    private void restoreCustomArchive(
            ConnectionConfig config,
            Path archiveFile,
            List<String> selectiveTables,
            boolean dropExisting) {
        if (!CommandExecutor.isExecutableAvailable("pg_restore")) {
            throw new RestoreException("PostgreSQL restore utility ('pg_restore') not found on PATH.");
        }
        List<String> cmd = baseArgs("pg_restore", config);
        cmd.add("-d");
        cmd.add(config.getDatabase());
        if (dropExisting) {
            cmd.add("--clean");
            cmd.add("--if-exists");
        }
        if (selectiveTables != null) {
            for (String table : selectiveTables) {
                if (table != null && !table.isBlank()) {
                    cmd.add("-t");
                    cmd.add(table.trim());
                }
            }
        }
        cmd.add(archiveFile.toAbsolutePath().toString());

        CommandExecutor.CommandResult res = CommandExecutor.execute(cmd, buildEnv(config), null, null, 3600);
        if (res.exitCode() != 0) {
            throw new RestoreException("pg_restore failed (exit " + res.exitCode() + "): " + res.stderr());
        }
    }

    private void restorePlainSql(
            ConnectionConfig config,
            Path sqlFile,
            List<String> selectiveTables,
            boolean dropExisting) throws IOException {
        if (!CommandExecutor.isExecutableAvailable("psql")) {
            throw new RestoreException("PostgreSQL client ('psql') not found on PATH.");
        }
        Path sqlToRun = sqlFile;
        Path tempFiltered = null;
        try {
            if (selectiveTables != null && !selectiveTables.isEmpty()) {
                tempFiltered = Files.createTempFile("pg-selective-", ".sql");
                SqlSelectiveFilter.filterSqlFile(sqlFile, tempFiltered, selectiveTables, dropExisting);
                sqlToRun = tempFiltered;
            }
            List<String> cmd = baseArgs("psql", config);
            cmd.add("-v");
            cmd.add("ON_ERROR_STOP=1");
            cmd.add("-d");
            cmd.add(config.getDatabase());
            CommandExecutor.CommandResult res = CommandExecutor.execute(cmd, buildEnv(config), sqlToRun, null, 3600);
            if (res.exitCode() != 0) {
                throw new RestoreException("psql restore failed (exit " + res.exitCode() + "): " + res.stderr());
            }
        } finally {
            if (tempFiltered != null) {
                Files.deleteIfExists(tempFiltered);
            }
        }
    }

    private static List<String> baseArgs(String executable, ConnectionConfig config) {
        List<String> cmd = new ArrayList<>();
        cmd.add(executable);
        cmd.add("-h");
        cmd.add(config.getHost());
        cmd.add("-p");
        cmd.add(String.valueOf(config.getPort()));
        if (config.getUsername() != null && !config.getUsername().isBlank()) {
            cmd.add("-U");
            cmd.add(config.getUsername());
        }
        return cmd;
    }

    private static Map<String, String> buildEnv(ConnectionConfig config) {
        Map<String, String> env = new HashMap<>();
        if (config.getPassword() != null) {
            env.put("PGPASSWORD", config.getPassword());
        }
        env.put("PGCONNECT_TIMEOUT", String.valueOf(config.getTimeoutSeconds()));
        if (config.isSsl()) {
            env.put("PGSSLMODE", "require");
        }
        return env;
    }
}
