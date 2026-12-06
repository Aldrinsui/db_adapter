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
 * MySQL / MariaDB adapter using mysql and mysqldump with MYSQL_PWD secret passing.
 */
public final class MySqlAdapter implements DatabaseAdapter {

    @Override
    public DatabaseType getType() {
        return DatabaseType.MYSQL;
    }

    @Override
    public void testConnection(ConnectionConfig config) {
        if (!CommandExecutor.isExecutableAvailable("mysql")) {
            throw new DatabaseConnectionException("MySQL client ('mysql') not found on PATH.");
        }
        List<String> cmd = baseClientArgs("mysql", config);
        if (config.getDatabase() != null && !config.getDatabase().isBlank()) {
            cmd.add(config.getDatabase());
        }
        cmd.add("-e");
        cmd.add("SELECT 1;");

        CommandExecutor.CommandResult res = CommandExecutor.execute(
                cmd, buildEnv(config), null, null, config.getTimeoutSeconds());
        if (res.exitCode() != 0) {
            throw new DatabaseConnectionException(
                    "MySQL connection failed for " + config.getDisplayTarget() + ": " + res.stderr());
        }
    }

    @Override
    public SnapshotArtifact createFullSnapshot(ConnectionConfig config, Path workDir, List<String> tables) throws IOException {
        if (!CommandExecutor.isExecutableAvailable("mysqldump")) {
            throw new BackupException("MySQL dump utility ('mysqldump') not found on PATH.");
        }
        config.validateForOperation(true);
        Files.createDirectories(workDir);
        Path outFile = workDir.resolve(config.getEffectiveDatabaseName() + ".sql");

        List<String> cmd = baseClientArgs("mysqldump", config);
        cmd.add("--single-transaction"); // non-blocking consistent snapshot for InnoDB
        cmd.add("--quick");              // stream rows directly without buffering in RAM
        cmd.add("--routines");
        cmd.add("--triggers");
        cmd.add("--events");
        cmd.add("--result-file=" + outFile.toAbsolutePath());
        cmd.add(config.getDatabase());
        if (tables != null && !tables.isEmpty()) {
            cmd.addAll(tables);
        }

        CommandExecutor.CommandResult res = CommandExecutor.execute(
                cmd, buildEnv(config), null, null, Math.max(300, config.getTimeoutSeconds()));
        if (res.exitCode() != 0) {
            throw new BackupException("mysqldump failed (exit " + res.exitCode() + "): " + res.stderr());
        }
        return new SnapshotArtifact(outFile, "mysql-sql");
    }

    @Override
    public void restoreSnapshot(
            ConnectionConfig config,
            Path rawSnapshotFile,
            String format,
            List<String> selectiveTablesOrCollections,
            boolean dropExisting,
            boolean createDbIfMissing) throws IOException {
        if (!CommandExecutor.isExecutableAvailable("mysql")) {
            throw new RestoreException("MySQL client ('mysql') not found on PATH.");
        }
        config.validateForOperation(false);

        if (createDbIfMissing) {
            List<String> createCmd = baseClientArgs("mysql", config);
            createCmd.add("-e");
            createCmd.add("CREATE DATABASE IF NOT EXISTS `" + config.getDatabase().replace("`", "``") + "`;");
            CommandExecutor.CommandResult createRes = CommandExecutor.execute(
                    createCmd, buildEnv(config), null, null, config.getTimeoutSeconds());
            if (createRes.exitCode() != 0) {
                throw new RestoreException("Failed to create target MySQL database: " + createRes.stderr());
            }
        }

        Path sqlToRestore = rawSnapshotFile;
        Path tempFiltered = null;
        try {
            if (selectiveTablesOrCollections != null && !selectiveTablesOrCollections.isEmpty()) {
                tempFiltered = Files.createTempFile("mysql-selective-", ".sql");
                SqlSelectiveFilter.filterSqlFile(rawSnapshotFile, tempFiltered, selectiveTablesOrCollections, dropExisting);
                sqlToRestore = tempFiltered;
            }

            List<String> cmd = baseClientArgs("mysql", config);
            cmd.add(config.getDatabase());
            CommandExecutor.CommandResult res = CommandExecutor.execute(
                    cmd, buildEnv(config), sqlToRestore, null, 3600);
            if (res.exitCode() != 0) {
                throw new RestoreException("MySQL restore failed (exit " + res.exitCode() + "): " + res.stderr());
            }
        } finally {
            if (tempFiltered != null) {
                Files.deleteIfExists(tempFiltered);
            }
        }
    }

    private static List<String> baseClientArgs(String executable, ConnectionConfig config) {
        List<String> cmd = new ArrayList<>();
        cmd.add(executable);
        cmd.add("--host=" + config.getHost());
        cmd.add("--port=" + config.getPort());
        cmd.add("--connect-timeout=" + config.getTimeoutSeconds());
        if (config.getUsername() != null && !config.getUsername().isBlank()) {
            cmd.add("--user=" + config.getUsername());
        }
        if (config.isSsl()) {
            cmd.add("--ssl-mode=REQUIRED");
        }
        return cmd;
    }

    private static Map<String, String> buildEnv(ConnectionConfig config) {
        Map<String, String> env = new HashMap<>();
        if (config.getPassword() != null) {
            env.put("MYSQL_PWD", config.getPassword());
        }
        return env;
    }
}
