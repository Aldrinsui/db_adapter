package com.dbbackup.core;

import com.dbbackup.compression.CompressionUtil;
import com.dbbackup.config.BackupConfig;
import com.dbbackup.config.BackupType;
import com.dbbackup.config.CompressionType;
import com.dbbackup.config.StorageType;
import com.dbbackup.db.DatabaseAdapter;
import com.dbbackup.db.DatabaseAdapterFactory;
import com.dbbackup.delta.BackupManifest;
import com.dbbackup.delta.DeltaEngine;
import com.dbbackup.delta.ManifestStore;
import com.dbbackup.exception.BackupException;
import com.dbbackup.exception.DbBackupException;
import com.dbbackup.logging.ActivityLogger;
import com.dbbackup.logging.ActivityRecord;
import com.dbbackup.notify.SlackNotifier;
import com.dbbackup.storage.LocalStorageProvider;
import com.dbbackup.storage.StorageFactory;
import com.dbbackup.storage.StorageProvider;
import com.dbbackup.util.DurationParser;
import com.dbbackup.util.HashUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Orchestrates end-to-end database backup: connection test, snapshot extraction,
 * optional CDC incremental/differential delta encoding, compression, storage upload,
 * manifest persistence, activity logging, and Slack notification.
 */
public final class BackupService {
    private static final DateTimeFormatter ID_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private final DeltaEngine deltaEngine = new DeltaEngine();
    private final SlackNotifier slackNotifier = new SlackNotifier();

    public record BackupResult(BackupManifest manifest, ActivityRecord activity) {}

    public BackupResult execute(BackupConfig config, ActivityLogger logger) {
        Instant start = Instant.now();
        String backupId = ID_TS.format(start) + "-" + UUID.randomUUID().toString().substring(0, 6);
        String dbName = config.getConnection().getEffectiveDatabaseName();

        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("dbbackup-work-");
            DatabaseAdapter adapter = DatabaseAdapterFactory.getAdapter(config.getConnection().getDbType());

            logger.info("Testing database connection for " + config.getConnection().getDisplayTarget());
            adapter.testConnection(config.getConnection());

            ManifestStore manifestStore = new ManifestStore(config.getManifestDir());
            BackupType effectiveType = config.getBackupType();
            BackupManifest referenceManifest = null;
            BackupManifest baseFullManifest = null;

            if (effectiveType == BackupType.INCREMENTAL) {
                Optional<BackupManifest> latest = manifestStore.findLatest(
                        config.getConnection().getDbType(), dbName);
                if (latest.isPresent() && Files.exists(manifestStore.getChunkIndexFile(latest.get().getBackupId()))) {
                    referenceManifest = latest.get();
                    baseFullManifest = findBaseFull(manifestStore, referenceManifest);
                } else {
                    logger.warn("No prior backup found for incremental chain; performing FULL backup instead.");
                    effectiveType = BackupType.FULL;
                }
            } else if (effectiveType == BackupType.DIFFERENTIAL) {
                Optional<BackupManifest> latestFull = manifestStore.findLatestFull(
                        config.getConnection().getDbType(), dbName);
                if (latestFull.isPresent() && Files.exists(manifestStore.getChunkIndexFile(latestFull.get().getBackupId()))) {
                    referenceManifest = latestFull.get();
                    baseFullManifest = latestFull.get();
                } else {
                    logger.warn("No prior FULL backup found for differential backup; performing FULL backup instead.");
                    effectiveType = BackupType.FULL;
                }
            }

            logger.info("Starting " + effectiveType.getCliName().toUpperCase() + " snapshot for " + dbName);
            DatabaseAdapter.SnapshotArtifact snapshot =
                    adapter.createFullSnapshot(config.getConnection(), workDir, config.getTables());
            Path rawFile = snapshot.file();
            long rawBytes = Files.size(rawFile);
            String rawSha256 = HashUtil.sha256Hex(rawFile);

            Path chunkIndexFile = manifestStore.getChunkIndexFile(backupId);
            Path payloadToCompress;
            DeltaEngine.DeltaStats stats;
            String baseName = (config.getCustomName() != null && !config.getCustomName().isBlank())
                    ? config.getCustomName().trim() + "-" + backupId
                    : dbName + "-" + backupId + "-" + effectiveType.getCliName();

            if (effectiveType == BackupType.FULL) {
                stats = deltaEngine.indexFullBackup(rawFile, chunkIndexFile);
                payloadToCompress = rawFile;
            } else {
                Path refIndex = manifestStore.getChunkIndexFile(referenceManifest.getBackupId());
                Path deltaFile = workDir.resolve(baseName + ".dbdelta");
                stats = deltaEngine.createDeltaArchive(rawFile, refIndex, deltaFile, chunkIndexFile);
                payloadToCompress = deltaFile;
            }

            String uncompressedExt = effectiveType == BackupType.FULL
                    ? "." + extractExtension(rawFile.getFileName().toString(), config.getConnection().getDbType().getDefaultExtension())
                    : ".dbdelta";
            String archiveFileName = baseName + uncompressedExt + config.getCompression().getFileExtension();
            Path archiveFile = workDir.resolve(archiveFileName);
            CompressionUtil.compress(payloadToCompress, archiveFile, config.getCompression(), baseName + uncompressedExt);

            long archiveBytes = Files.size(archiveFile);
            String archiveSha256 = HashUtil.sha256Hex(archiveFile);

            StorageProvider storage = StorageFactory.create(config.getStorage());
            String storedLocation = storage.upload(archiveFile, archiveFileName);
            if (config.getStorage().getStorageType() != StorageType.LOCAL && config.getStorage().isKeepLocalCopy()) {
                new LocalStorageProvider(config.getStorage().getLocalDirectory()).upload(archiveFile, archiveFileName);
            }

            String baseFullId = effectiveType == BackupType.FULL
                    ? backupId
                    : (baseFullManifest != null ? baseFullManifest.getBackupId() : referenceManifest.getBackupId());
            String parentId = effectiveType == BackupType.FULL ? null : referenceManifest.getBackupId();

            BackupManifest manifest = new BackupManifest(
                    backupId,
                    config.getConnection().getDbType(),
                    dbName,
                    effectiveType,
                    config.getCompression(),
                    config.getStorage().getStorageType(),
                    storedLocation,
                    archiveFileName,
                    snapshot.format(),
                    baseFullId,
                    parentId,
                    start,
                    rawBytes,
                    archiveBytes,
                    stats.totalChunks(),
                    stats.changedChunks(),
                    rawSha256,
                    archiveSha256);
            manifestStore.addManifest(manifest);

            if (config.isVerifyAfterBackup()) {
                new VerificationService().verifyLocalArchive(archiveFile, manifest);
            }

            if (config.getRetainCount() > 0) {
                pruneOldBackups(manifestStore, storage, config.getConnection().getDbType(), dbName, config.getRetainCount(), logger);
            }

            Instant end = Instant.now();
            long durationMs = end.toEpochMilli() - start.toEpochMilli();
            String details = String.format("raw=%s compressed=%s chunks=%d/%d",
                    DurationParser.formatBytes(rawBytes),
                    DurationParser.formatBytes(archiveBytes),
                    stats.changedChunks(),
                    stats.totalChunks());

            ActivityRecord record = new ActivityRecord(
                    backupId,
                    "BACKUP",
                    config.getConnection().getDbType().getCanonicalName(),
                    dbName,
                    effectiveType.getCliName(),
                    config.getStorage().getStorageType().getCliName(),
                    storedLocation,
                    start,
                    end,
                    durationMs,
                    "SUCCESS",
                    archiveBytes,
                    null,
                    details);
            logger.recordActivity(record);
            slackNotifier.notifyIfConfigured(config.getNotifications(), record, logger);
            return new BackupResult(manifest, record);

        } catch (DbBackupException e) {
            recordFailure(backupId, config, dbName, start, e, logger);
            throw e;
        } catch (Exception e) {
            BackupException wrapped = new BackupException("Backup failed: " + e.getMessage(), e);
            recordFailure(backupId, config, dbName, start, wrapped, logger);
            throw wrapped;
        } finally {
            deleteDirectoryQuietly(workDir);
        }
    }

    private void recordFailure(
            String opId,
            BackupConfig config,
            String dbName,
            Instant start,
            Throwable error,
            ActivityLogger logger) {
        Instant end = Instant.now();
        long durationMs = end.toEpochMilli() - start.toEpochMilli();
        ActivityRecord record = new ActivityRecord(
                opId,
                "BACKUP",
                config.getConnection().getDbType().getCanonicalName(),
                dbName,
                config.getBackupType().getCliName(),
                config.getStorage().getStorageType().getCliName(),
                null,
                start,
                end,
                durationMs,
                "FAILED",
                0L,
                error.getMessage(),
                null);
        logger.recordActivity(record);
        logger.error("Backup failed", error);
        slackNotifier.notifyIfConfigured(config.getNotifications(), record, logger);
    }

    private static BackupManifest findBaseFull(ManifestStore store, BackupManifest current) throws IOException {
        List<BackupManifest> chain = store.resolveChain(current);
        return chain.get(0);
    }

    private static void pruneOldBackups(
            ManifestStore store,
            StorageProvider storage,
            com.dbbackup.config.DatabaseType dbType,
            String dbName,
            int retainCount,
            ActivityLogger logger) {
        try {
            List<BackupManifest> all = store.loadAll();
            List<BackupManifest> matching = new ArrayList<>();
            for (BackupManifest m : all) {
                if (m.getDbType() == dbType && m.getDatabase().equals(dbName)) {
                    matching.add(m);
                }
            }
            if (matching.size() <= retainCount) {
                return;
            }
            matching.sort(Comparator.comparing(BackupManifest::getCreatedAt));
            int toConsider = matching.size() - retainCount;

            // Keep any backup that is referenced as an ancestor by a retained backup
            Set<String> protectedIds = new HashSet<>();
            for (int i = toConsider; i < matching.size(); i++) {
                List<BackupManifest> chain = store.resolveChain(matching.get(i));
                for (BackupManifest link : chain) {
                    protectedIds.add(link.getBackupId());
                }
            }

            List<String> deletedIds = new ArrayList<>();
            for (int i = 0; i < toConsider; i++) {
                BackupManifest candidate = matching.get(i);
                if (!protectedIds.contains(candidate.getBackupId())) {
                    storage.delete(candidate.getStorageLocation());
                    deletedIds.add(candidate.getBackupId());
                    logger.info("Pruned expired backup: " + candidate.getBackupId());
                }
            }
            if (!deletedIds.isEmpty()) {
                store.removeManifests(deletedIds);
            }
        } catch (Exception e) {
            logger.warn("Retention pruning encountered an error: " + e.getMessage());
        }
    }

    private static String extractExtension(String filename, String fallback) {
        int dot = filename.lastIndexOf('.');
        if (dot > 0 && dot < filename.length() - 1) {
            return filename.substring(dot + 1);
        }
        return fallback;
    }

    static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
