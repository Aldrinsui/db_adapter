package com.dbbackup.delta;

import com.dbbackup.config.BackupType;
import com.dbbackup.config.CompressionType;
import com.dbbackup.config.DatabaseType;
import com.dbbackup.config.StorageType;
import com.dbbackup.util.SimpleJson;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Metadata describing a completed backup and its position in a full/incremental/differential chain.
 */
public final class BackupManifest {
    private final String backupId;
    private final DatabaseType dbType;
    private final String database;
    private final BackupType backupType;
    private final CompressionType compression;
    private final StorageType storageType;
    private final String storageLocation;
    private final String fileName;
    private final String format;
    private final String baseFullBackupId;
    private final String parentBackupId;
    private final Instant createdAt;
    private final long rawBytes;
    private final long archiveBytes;
    private final long totalChunks;
    private final long changedChunks;
    private final String rawSha256;
    private final String archiveSha256;

    public BackupManifest(
            String backupId,
            DatabaseType dbType,
            String database,
            BackupType backupType,
            CompressionType compression,
            StorageType storageType,
            String storageLocation,
            String fileName,
            String format,
            String baseFullBackupId,
            String parentBackupId,
            Instant createdAt,
            long rawBytes,
            long archiveBytes,
            long totalChunks,
            long changedChunks,
            String rawSha256,
            String archiveSha256) {
        this.backupId = backupId;
        this.dbType = dbType;
        this.database = database;
        this.backupType = backupType;
        this.compression = compression;
        this.storageType = storageType;
        this.storageLocation = storageLocation;
        this.fileName = fileName;
        this.format = format;
        this.baseFullBackupId = baseFullBackupId;
        this.parentBackupId = parentBackupId;
        this.createdAt = createdAt;
        this.rawBytes = rawBytes;
        this.archiveBytes = archiveBytes;
        this.totalChunks = totalChunks;
        this.changedChunks = changedChunks;
        this.rawSha256 = rawSha256;
        this.archiveSha256 = archiveSha256;
    }

    public String getBackupId() { return backupId; }
    public DatabaseType getDbType() { return dbType; }
    public String getDatabase() { return database; }
    public BackupType getBackupType() { return backupType; }
    public CompressionType getCompression() { return compression; }
    public StorageType getStorageType() { return storageType; }
    public String getStorageLocation() { return storageLocation; }
    public String getFileName() { return fileName; }
    public String getFormat() { return format; }
    public String getBaseFullBackupId() { return baseFullBackupId; }
    public String getParentBackupId() { return parentBackupId; }
    public Instant getCreatedAt() { return createdAt; }
    public long getRawBytes() { return rawBytes; }
    public long getArchiveBytes() { return archiveBytes; }
    public long getTotalChunks() { return totalChunks; }
    public long getChangedChunks() { return changedChunks; }
    public String getRawSha256() { return rawSha256; }
    public String getArchiveSha256() { return archiveSha256; }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("backupId", backupId);
        map.put("dbType", dbType.getCanonicalName());
        map.put("database", database);
        map.put("backupType", backupType.getCliName());
        map.put("compression", compression.getCliName());
        map.put("storageType", storageType.getCliName());
        map.put("storageLocation", storageLocation);
        map.put("fileName", fileName);
        map.put("format", format);
        map.put("baseFullBackupId", baseFullBackupId);
        map.put("parentBackupId", parentBackupId);
        map.put("createdAt", createdAt != null ? createdAt.toString() : null);
        map.put("rawBytes", rawBytes);
        map.put("archiveBytes", archiveBytes);
        map.put("totalChunks", totalChunks);
        map.put("changedChunks", changedChunks);
        map.put("rawSha256", rawSha256);
        map.put("archiveSha256", archiveSha256);
        return map;
    }

    public static BackupManifest fromMap(Map<String, Object> map) {
        String createdStr = SimpleJson.getString(map, "createdAt", null);
        return new BackupManifest(
                SimpleJson.getString(map, "backupId", ""),
                DatabaseType.fromString(SimpleJson.getString(map, "dbType", "sqlite")),
                SimpleJson.getString(map, "database", ""),
                BackupType.fromString(SimpleJson.getString(map, "backupType", "full")),
                CompressionType.fromString(SimpleJson.getString(map, "compression", "gzip")),
                StorageType.fromString(SimpleJson.getString(map, "storageType", "local")),
                SimpleJson.getString(map, "storageLocation", ""),
                SimpleJson.getString(map, "fileName", ""),
                SimpleJson.getString(map, "format", ""),
                SimpleJson.getString(map, "baseFullBackupId", null),
                SimpleJson.getString(map, "parentBackupId", null),
                createdStr != null ? Instant.parse(createdStr) : Instant.EPOCH,
                SimpleJson.getLong(map, "rawBytes", 0L),
                SimpleJson.getLong(map, "archiveBytes", 0L),
                SimpleJson.getLong(map, "totalChunks", 0L),
                SimpleJson.getLong(map, "changedChunks", 0L),
                SimpleJson.getString(map, "rawSha256", ""),
                SimpleJson.getString(map, "archiveSha256", "")
        );
    }
}
