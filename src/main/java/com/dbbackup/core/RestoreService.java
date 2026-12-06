package com.dbbackup.core;

import com.dbbackup.compression.CompressionUtil;
import com.dbbackup.config.CompressionType;
import com.dbbackup.config.DatabaseType;
import com.dbbackup.config.RestoreConfig;
import com.dbbackup.db.DatabaseAdapter;
import com.dbbackup.db.DatabaseAdapterFactory;
import com.dbbackup.delta.BackupManifest;
import com.dbbackup.delta.ManifestStore;
import com.dbbackup.exception.DbBackupException;
import com.dbbackup.exception.RestoreException;
import com.dbbackup.logging.ActivityLogger;
import com.dbbackup.logging.ActivityRecord;
import com.dbbackup.notify.SlackNotifier;
import com.dbbackup.storage.StorageFactory;
import com.dbbackup.storage.StorageProvider;
import com.dbbackup.util.HashUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates database restoration from local or cloud backups,
 * resolving full/incremental/differential chains and selective table/collection filters.
 */
public final class RestoreService {
    private final VerificationService verificationService = new VerificationService();
    private final SlackNotifier slackNotifier = new SlackNotifier();

    public record RestoreResult(String operationId, String targetDatabase, int chainLength, long restoredBytes, ActivityRecord activity) {}

    public RestoreResult execute(RestoreConfig config, ActivityLogger logger) {
        Instant start = Instant.now();
        String opId = "restore-" + UUID.randomUUID().toString().substring(0, 8);
        String dbName = config.getConnection().getEffectiveDatabaseName();

        Path workDir = null;
        try {
            if (config.getBackupTarget() == null || config.getBackupTarget().isBlank()) {
                throw new RestoreException("Backup target (--backup / -b) is required for restore");
            }
            workDir = Files.createTempDirectory("dbrestore-work-");
            DatabaseAdapter adapter = DatabaseAdapterFactory.getAdapter(config.getConnection().getDbType());
            ManifestStore manifestStore = new ManifestStore(config.getManifestDir());
            StorageProvider storage = StorageFactory.create(config.getStorage());

            Optional<BackupManifest> manifestOpt = manifestStore.findByIdOrLocation(config.getBackupTarget());
            Path rawSnapshot;
            String format;
            int chainLength = 1;

            if (manifestOpt.isPresent()) {
                BackupManifest targetManifest = manifestOpt.get();
                List<BackupManifest> chain = manifestStore.resolveChain(targetManifest);
                chainLength = chain.size();
                logger.info("Resolved backup chain of length " + chainLength + " for " + targetManifest.getBackupId());

                rawSnapshot = verificationService.reconstructRawSnapshot(chain, storage, workDir);
                String actualHash = HashUtil.sha256Hex(rawSnapshot);
                if (targetManifest.getRawSha256() != null && !targetManifest.getRawSha256().isBlank()
                        && !targetManifest.getRawSha256().equalsIgnoreCase(actualHash)) {
                    throw new RestoreException(
                            "Integrity check failed for " + targetManifest.getBackupId()
                                    + ": SHA-256 mismatch before restore");
                }
                format = targetManifest.getFormat();
            } else {
                // Direct standalone backup file (local path or cloud object key)
                logger.info("Restoring directly from standalone backup target: " + config.getBackupTarget());
                Path localArchive = workDir.resolve("direct-archive");
                Path candidateLocal = Path.of(config.getBackupTarget());
                String fileNameHint = candidateLocal.getFileName().toString();
                if (Files.exists(candidateLocal) && Files.isRegularFile(candidateLocal)) {
                    localArchive = candidateLocal;
                } else {
                    localArchive = workDir.resolve(fileNameHint);
                    storage.download(config.getBackupTarget(), localArchive);
                }

                CompressionType comp = CompressionUtil.detectFromFilename(fileNameHint);
                String strippedName = stripCompressionExtension(fileNameHint, comp);
                rawSnapshot = workDir.resolve(strippedName);
                CompressionUtil.decompress(localArchive, rawSnapshot, comp);
                format = inferFormatFromFilename(config.getConnection().getDbType(), strippedName);
            }

            if (!config.isCreateDatabaseIfMissing() && config.getConnection().getDbType() != DatabaseType.SQLITE) {
                adapter.testConnection(config.getConnection());
            }

            long rawBytes = Files.size(rawSnapshot);
            logger.info("Applying snapshot (" + format + ") to " + config.getConnection().getDisplayTarget());
            adapter.restoreSnapshot(
                    config.getConnection(),
                    rawSnapshot,
                    format,
                    config.getSelectiveTablesOrCollections(),
                    config.isDropExisting(),
                    config.isCreateDatabaseIfMissing());

            Instant end = Instant.now();
            long durationMs = end.toEpochMilli() - start.toEpochMilli();
            String selectiveInfo = config.getSelectiveTablesOrCollections().isEmpty()
                    ? "full-restore"
                    : "selective=" + String.join(",", config.getSelectiveTablesOrCollections());

            ActivityRecord record = new ActivityRecord(
                    opId,
                    "RESTORE",
                    config.getConnection().getDbType().getCanonicalName(),
                    dbName,
                    chainLength > 1 ? "chain(" + chainLength + ")" : "full",
                    config.getStorage().getStorageType().getCliName(),
                    config.getBackupTarget(),
                    start,
                    end,
                    durationMs,
                    "SUCCESS",
                    rawBytes,
                    null,
                    selectiveInfo);
            logger.recordActivity(record);
            slackNotifier.notifyIfConfigured(config.getNotifications(), record, logger);
            return new RestoreResult(opId, dbName, chainLength, rawBytes, record);

        } catch (DbBackupException e) {
            recordFailure(opId, config, dbName, start, e, logger);
            throw e;
        } catch (Exception e) {
            RestoreException wrapped = new RestoreException("Restore failed: " + e.getMessage(), e);
            recordFailure(opId, config, dbName, start, wrapped, logger);
            throw wrapped;
        } finally {
            BackupService.deleteDirectoryQuietly(workDir);
        }
    }

    private void recordFailure(
            String opId,
            RestoreConfig config,
            String dbName,
            Instant start,
            Throwable error,
            ActivityLogger logger) {
        Instant end = Instant.now();
        long durationMs = end.toEpochMilli() - start.toEpochMilli();
        ActivityRecord record = new ActivityRecord(
                opId,
                "RESTORE",
                config.getConnection().getDbType().getCanonicalName(),
                dbName,
                "restore",
                config.getStorage().getStorageType().getCliName(),
                config.getBackupTarget(),
                start,
                end,
                durationMs,
                "FAILED",
                0L,
                error.getMessage(),
                null);
        logger.recordActivity(record);
        logger.error("Restore failed", error);
        slackNotifier.notifyIfConfigured(config.getNotifications(), record, logger);
    }

    private static String stripCompressionExtension(String name, CompressionType comp) {
        String lower = name.toLowerCase();
        if (comp == CompressionType.GZIP && lower.endsWith(".gz")) {
            return name.substring(0, name.length() - 3);
        }
        if (comp == CompressionType.ZIP && lower.endsWith(".zip")) {
            return name.substring(0, name.length() - 4);
        }
        return name;
    }

    private static String inferFormatFromFilename(DatabaseType dbType, String name) {
        String lower = name.toLowerCase();
        return switch (dbType) {
            case SQLITE -> lower.endsWith(".sql") ? "sqlite-sql" : "sqlite-backup";
            case POSTGRESQL -> lower.endsWith(".sql") ? "pg-sql" : "pg-custom";
            case MYSQL -> "mysql-sql";
            case MONGODB -> "mongo-archive";
        };
    }
}
