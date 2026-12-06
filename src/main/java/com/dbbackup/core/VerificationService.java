package com.dbbackup.core;

import com.dbbackup.compression.CompressionUtil;
import com.dbbackup.config.BackupType;
import com.dbbackup.config.StorageConfig;
import com.dbbackup.delta.BackupManifest;
import com.dbbackup.delta.DeltaEngine;
import com.dbbackup.delta.ManifestStore;
import com.dbbackup.exception.RestoreException;
import com.dbbackup.storage.StorageFactory;
import com.dbbackup.storage.StorageProvider;
import com.dbbackup.util.HashUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Verifies backup archive checksums, decompression integrity, and incremental/differential chain completeness.
 */
public final class VerificationService {
    private final DeltaEngine deltaEngine = new DeltaEngine();

    public record VerificationReport(
            String backupId,
            int chainLength,
            long reconstructedBytes,
            String sha256,
            boolean valid) {}

    public void verifyLocalArchive(Path archiveFile, BackupManifest manifest) throws IOException {
        if (!Files.exists(archiveFile)) {
            throw new RestoreException("Archive file missing: " + archiveFile);
        }
        String actualArchiveHash = HashUtil.sha256Hex(archiveFile);
        if (manifest.getArchiveSha256() != null && !manifest.getArchiveSha256().isBlank()
                && !manifest.getArchiveSha256().equalsIgnoreCase(actualArchiveHash)) {
            throw new RestoreException(
                    "Archive SHA-256 mismatch for " + manifest.getBackupId()
                            + ": expected " + manifest.getArchiveSha256() + ", got " + actualArchiveHash);
        }
    }

    public VerificationReport verifyBackupChain(String backupTarget, StorageConfig storageConfig, Path manifestDir)
            throws IOException {
        ManifestStore store = new ManifestStore(manifestDir);
        Optional<BackupManifest> opt = store.findByIdOrLocation(backupTarget);
        if (opt.isEmpty()) {
            throw new RestoreException("No manifest entry found for backup target: " + backupTarget);
        }
        BackupManifest target = opt.get();
        List<BackupManifest> chain = store.resolveChain(target);
        StorageProvider storage = StorageFactory.create(storageConfig);

        Path workDir = Files.createTempDirectory("dbbackup-verify-");
        try {
            Path reconstructedRaw = reconstructRawSnapshot(chain, storage, workDir);
            String actualRawHash = HashUtil.sha256Hex(reconstructedRaw);
            if (!target.getRawSha256().equalsIgnoreCase(actualRawHash)) {
                throw new RestoreException(
                        "Reconstructed snapshot SHA-256 mismatch for " + target.getBackupId()
                                + ": expected " + target.getRawSha256() + ", got " + actualRawHash);
            }
            return new VerificationReport(
                    target.getBackupId(),
                    chain.size(),
                    Files.size(reconstructedRaw),
                    actualRawHash,
                    true);
        } finally {
            BackupService.deleteDirectoryQuietly(workDir);
        }
    }

    public Path reconstructRawSnapshot(
            List<BackupManifest> chain,
            StorageProvider storage,
            Path workDir) throws IOException {
        if (chain.isEmpty()) {
            throw new RestoreException("Empty backup chain");
        }
        BackupManifest base = chain.get(0);
        if (base.getBackupType() != BackupType.FULL) {
            throw new RestoreException("Backup chain does not start with a FULL backup: " + base.getBackupId());
        }

        Path fullArchive = workDir.resolve("base-" + base.getFileName());
        storage.download(base.getStorageLocation(), fullArchive);
        verifyLocalArchive(fullArchive, base);

        Path fullRaw = workDir.resolve("base-raw.bin");
        CompressionUtil.decompress(fullArchive, fullRaw, base.getCompression());
        String baseRawHash = HashUtil.sha256Hex(fullRaw);
        if (base.getRawSha256() != null && !base.getRawSha256().isBlank()
                && !base.getRawSha256().equalsIgnoreCase(baseRawHash)) {
            throw new RestoreException("Base FULL backup raw SHA-256 mismatch for " + base.getBackupId());
        }

        if (chain.size() == 1) {
            return fullRaw;
        }

        List<Path> deltaFiles = new ArrayList<>();
        for (int i = 1; i < chain.size(); i++) {
            BackupManifest link = chain.get(i);
            Path deltaArchive = workDir.resolve("delta-" + i + "-" + link.getFileName());
            storage.download(link.getStorageLocation(), deltaArchive);
            verifyLocalArchive(deltaArchive, link);

            Path deltaRaw = workDir.resolve("delta-" + i + ".dbdelta");
            CompressionUtil.decompress(deltaArchive, deltaRaw, link.getCompression());
            deltaFiles.add(deltaRaw);
        }

        Path reconstructed = workDir.resolve("reconstructed-raw.bin");
        deltaEngine.reconstructFromChain(fullRaw, deltaFiles, reconstructed);
        return reconstructed;
    }
}
