package com.dbbackup.db;

import com.dbbackup.config.ConnectionConfig;
import com.dbbackup.config.DatabaseType;
import com.dbbackup.core.CommandExecutor;
import com.dbbackup.exception.BackupException;
import com.dbbackup.exception.DatabaseConnectionException;
import com.dbbackup.exception.RestoreException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * MongoDB adapter using mongosh/mongo, mongodump, and mongorestore.
 */
public final class MongoAdapter implements DatabaseAdapter {

    @Override
    public DatabaseType getType() {
        return DatabaseType.MONGODB;
    }

    @Override
    public void testConnection(ConnectionConfig config) {
        String shell = CommandExecutor.isExecutableAvailable("mongosh")
                ? "mongosh"
                : (CommandExecutor.isExecutableAvailable("mongo") ? "mongo" : null);
        if (shell == null) {
            throw new DatabaseConnectionException("MongoDB shell ('mongosh' or 'mongo') not found on PATH.");
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(shell);
        appendAuthArgs(cmd, config, true);
        cmd.add("--quiet");
        cmd.add("--eval");
        cmd.add("JSON.stringify(db.runCommand({ ping: 1 }))");

        CommandExecutor.CommandResult res = CommandExecutor.execute(cmd, Map.of(), null, null, config.getTimeoutSeconds());
        if (res.exitCode() != 0) {
            throw new DatabaseConnectionException(
                    "MongoDB connection failed for " + config.getDisplayTarget() + ": " + res.stderr());
        }
    }

    @Override
    public SnapshotArtifact createFullSnapshot(ConnectionConfig config, Path workDir, List<String> tables) throws IOException {
        if (!CommandExecutor.isExecutableAvailable("mongodump")) {
            throw new BackupException("MongoDB dump utility ('mongodump') not found on PATH.");
        }
        config.validateForOperation(true);
        Files.createDirectories(workDir);
        Path outFile = workDir.resolve(config.getEffectiveDatabaseName() + ".archive");

        List<String> cmd = new ArrayList<>();
        cmd.add("mongodump");
        appendAuthArgs(cmd, config, false);
        if (config.getDatabase() != null && !config.getDatabase().isBlank()) {
            cmd.add("--db=" + config.getDatabase());
        }
        if (tables != null && tables.size() == 1) {
            cmd.add("--collection=" + tables.get(0));
        }
        cmd.add("--archive=" + outFile.toAbsolutePath());

        CommandExecutor.CommandResult res = CommandExecutor.execute(
                cmd, Map.of(), null, null, Math.max(300, config.getTimeoutSeconds()));
        if (res.exitCode() != 0) {
            throw new BackupException("mongodump failed (exit " + res.exitCode() + "): " + res.stderr());
        }
        return new SnapshotArtifact(outFile, "mongo-archive");
    }

    @Override
    public void restoreSnapshot(
            ConnectionConfig config,
            Path rawSnapshotFile,
            String format,
            List<String> selectiveTablesOrCollections,
            boolean dropExisting,
            boolean createDbIfMissing) {
        if (!CommandExecutor.isExecutableAvailable("mongorestore")) {
            throw new RestoreException("MongoDB restore utility ('mongorestore') not found on PATH.");
        }
        config.validateForOperation(false);

        List<String> cmd = new ArrayList<>();
        cmd.add("mongorestore");
        appendAuthArgs(cmd, config, false);
        cmd.add("--archive=" + rawSnapshotFile.toAbsolutePath());
        if (dropExisting) {
            cmd.add("--drop");
        }
        if (selectiveTablesOrCollections != null && !selectiveTablesOrCollections.isEmpty()) {
            String db = config.getDatabase();
            for (String col : selectiveTablesOrCollections) {
                if (col != null && !col.isBlank()) {
                    String ns = col.contains(".") ? col.trim() : db + "." + col.trim();
                    cmd.add("--nsInclude=" + ns);
                }
            }
        } else if (config.getDatabase() != null && !config.getDatabase().isBlank()) {
            cmd.add("--nsInclude=" + config.getDatabase() + ".*");
        }

        CommandExecutor.CommandResult res = CommandExecutor.execute(cmd, Map.of(), null, null, 3600);
        if (res.exitCode() != 0) {
            throw new RestoreException("mongorestore failed (exit " + res.exitCode() + "): " + res.stderr());
        }
    }

    private static void appendAuthArgs(List<String> cmd, ConnectionConfig config, boolean forShell) {
        if (config.getUri() != null && !config.getUri().isBlank()) {
            if (forShell) {
                cmd.add(config.getUri());
            } else {
                cmd.add("--uri=" + config.getUri());
            }
            return;
        }
        cmd.add("--host=" + config.getHost());
        cmd.add("--port=" + config.getPort());
        if (config.getUsername() != null && !config.getUsername().isBlank()) {
            cmd.add("--username=" + config.getUsername());
        }
        if (config.getPassword() != null && !config.getPassword().isBlank()) {
            cmd.add("--password=" + config.getPassword());
        }
        if (config.getAuthDatabase() != null && !config.getAuthDatabase().isBlank()) {
            cmd.add("--authenticationDatabase=" + config.getAuthDatabase());
        }
        if (config.isSsl()) {
            cmd.add(forShell ? "--tls" : "--ssl");
        }
    }
}
