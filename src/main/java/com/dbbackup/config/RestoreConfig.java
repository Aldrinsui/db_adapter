package com.dbbackup.config;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * Full configuration for a database restore operation.
 */
public final class RestoreConfig {
    private final ConnectionConfig connection;
    private final String backupTarget; // Backup ID, local file path, or remote object key
    private final StorageConfig storage;
    private final NotificationConfig notifications;
    private final Path logFile;
    private final Path manifestDir;
    private final List<String> selectiveTablesOrCollections;
    private final boolean dropExisting;
    private final boolean createDatabaseIfMissing;

    public RestoreConfig(
            ConnectionConfig connection,
            String backupTarget,
            StorageConfig storage,
            NotificationConfig notifications,
            Path logFile,
            Path manifestDir,
            List<String> selectiveTablesOrCollections,
            boolean dropExisting,
            boolean createDatabaseIfMissing) {
        this.connection = connection;
        this.backupTarget = backupTarget;
        this.storage = storage;
        this.notifications = notifications;
        this.logFile = logFile != null ? logFile : Path.of("logs", "db-backup.log");
        this.manifestDir = manifestDir != null ? manifestDir : storage.getLocalDirectory();
        this.selectiveTablesOrCollections = selectiveTablesOrCollections != null
                ? List.copyOf(selectiveTablesOrCollections) : Collections.emptyList();
        this.dropExisting = dropExisting;
        this.createDatabaseIfMissing = createDatabaseIfMissing;
    }

    public ConnectionConfig getConnection() { return connection; }
    public String getBackupTarget() { return backupTarget; }
    public StorageConfig getStorage() { return storage; }
    public NotificationConfig getNotifications() { return notifications; }
    public Path getLogFile() { return logFile; }
    public Path getManifestDir() { return manifestDir; }
    public List<String> getSelectiveTablesOrCollections() { return selectiveTablesOrCollections; }
    public boolean isDropExisting() { return dropExisting; }
    public boolean isCreateDatabaseIfMissing() { return createDatabaseIfMissing; }
}
