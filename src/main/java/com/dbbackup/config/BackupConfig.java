package com.dbbackup.config;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * Full configuration for a backup execution.
 */
public final class BackupConfig {
    private final ConnectionConfig connection;
    private final BackupType backupType;
    private final CompressionType compression;
    private final StorageConfig storage;
    private final NotificationConfig notifications;
    private final Path logFile;
    private final Path manifestDir;
    private final String customName;
    private final List<String> tables;
    private final boolean verifyAfterBackup;
    private final int retainCount;

    public BackupConfig(
            ConnectionConfig connection,
            BackupType backupType,
            CompressionType compression,
            StorageConfig storage,
            NotificationConfig notifications,
            Path logFile,
            Path manifestDir,
            String customName,
            List<String> tables,
            boolean verifyAfterBackup,
            int retainCount) {
        this.connection = connection;
        this.backupType = backupType != null ? backupType : BackupType.FULL;
        this.compression = compression != null ? compression : CompressionType.GZIP;
        this.storage = storage;
        this.notifications = notifications;
        this.logFile = logFile != null ? logFile : Path.of("logs", "db-backup.log");
        this.manifestDir = manifestDir != null ? manifestDir : storage.getLocalDirectory();
        this.customName = customName;
        this.tables = tables != null ? List.copyOf(tables) : Collections.emptyList();
        this.verifyAfterBackup = verifyAfterBackup;
        this.retainCount = retainCount;
    }

    public ConnectionConfig getConnection() { return connection; }
    public BackupType getBackupType() { return backupType; }
    public CompressionType getCompression() { return compression; }
    public StorageConfig getStorage() { return storage; }
    public NotificationConfig getNotifications() { return notifications; }
    public Path getLogFile() { return logFile; }
    public Path getManifestDir() { return manifestDir; }
    public String getCustomName() { return customName; }
    public List<String> getTables() { return tables; }
    public boolean isVerifyAfterBackup() { return verifyAfterBackup; }
    public int getRetainCount() { return retainCount; }
}
