package com.dbbackup.delta;

import com.dbbackup.config.BackupType;
import com.dbbackup.config.DatabaseType;
import com.dbbackup.util.SimpleJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persists backup manifests in <manifestDir>/.db-backup-manifests.json and
 * provides chain lookup for full, incremental, and differential backups.
 */
public final class ManifestStore {
    private static final String MANIFEST_FILE = ".db-backup-manifests.json";

    private final Path manifestDir;
    private final Path manifestFile;
    private final Path chunksDir;

    public ManifestStore(Path manifestDir) {
        this.manifestDir = manifestDir != null ? manifestDir : Path.of("backups");
        this.manifestFile = this.manifestDir.resolve(MANIFEST_FILE);
        this.chunksDir = this.manifestDir.resolve(".chunks");
    }

    public Path getManifestDir() { return manifestDir; }
    public Path getChunksDir() { return chunksDir; }

    public Path getChunkIndexFile(String backupId) {
        return chunksDir.resolve(backupId + ".chunks");
    }

    public synchronized List<BackupManifest> loadAll() throws IOException {
        if (!Files.exists(manifestFile)) {
            return new ArrayList<>();
        }
        String content = Files.readString(manifestFile, StandardCharsets.UTF_8);
        if (content.isBlank()) {
            return new ArrayList<>();
        }
        Map<String, Object> root = SimpleJson.parseObject(content);
        Object rawList = root.get("backups");
        if (!(rawList instanceof List<?> items)) {
            return new ArrayList<>();
        }
        List<BackupManifest> list = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> rawMap) {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) rawMap;
                list.add(BackupManifest.fromMap(m));
            }
        }
        list.sort(Comparator.comparing(BackupManifest::getCreatedAt));
        return list;
    }

    public synchronized void addManifest(BackupManifest manifest) throws IOException {
        List<BackupManifest> all = loadAll();
        all.removeIf(m -> m.getBackupId().equals(manifest.getBackupId()));
        all.add(manifest);
        saveAll(all);
    }

    public synchronized void removeManifests(List<String> backupIds) throws IOException {
        List<BackupManifest> all = loadAll();
        all.removeIf(m -> backupIds.contains(m.getBackupId()));
        saveAll(all);
        for (String id : backupIds) {
            Files.deleteIfExists(getChunkIndexFile(id));
        }
    }

    public synchronized void saveAll(List<BackupManifest> manifests) throws IOException {
        Files.createDirectories(manifestDir);
        Files.createDirectories(chunksDir);
        List<Map<String, Object>> serialized = new ArrayList<>();
        for (BackupManifest m : manifests) {
            serialized.add(m.toMap());
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1);
        root.put("backups", serialized);

        Path temp = Files.createTempFile(manifestDir, "manifest-", ".tmp");
        Files.writeString(temp, SimpleJson.prettyPrint(root), StandardCharsets.UTF_8);
        Files.move(temp, manifestFile, StandardCopyOption.REPLACE_EXISTING);
    }

    public Optional<BackupManifest> findByIdOrLocation(String target) throws IOException {
        if (target == null || target.isBlank()) {
            return Optional.empty();
        }
        List<BackupManifest> all = loadAll();
        for (int i = all.size() - 1; i >= 0; i--) {
            BackupManifest m = all.get(i);
            if (target.equals(m.getBackupId())
                    || target.equals(m.getFileName())
                    || target.equals(m.getStorageLocation())) {
                return Optional.of(m);
            }
            if (m.getStorageLocation() != null && m.getStorageLocation().endsWith("/" + target)) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }

    public Optional<BackupManifest> findLatest(DatabaseType dbType, String database) throws IOException {
        List<BackupManifest> all = loadAll();
        for (int i = all.size() - 1; i >= 0; i--) {
            BackupManifest m = all.get(i);
            if (m.getDbType() == dbType && m.getDatabase().equals(database)) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }

    public Optional<BackupManifest> findLatestFull(DatabaseType dbType, String database) throws IOException {
        List<BackupManifest> all = loadAll();
        for (int i = all.size() - 1; i >= 0; i--) {
            BackupManifest m = all.get(i);
            if (m.getDbType() == dbType
                    && m.getDatabase().equals(database)
                    && m.getBackupType() == BackupType.FULL) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }

    /**
     * Resolves the ordered restore chain starting from the base FULL backup down to target.
     */
    public List<BackupManifest> resolveChain(BackupManifest target) throws IOException {
        List<BackupManifest> all = loadAll();
        Map<String, BackupManifest> byId = new LinkedHashMap<>();
        for (BackupManifest m : all) {
            byId.put(m.getBackupId(), m);
        }

        List<BackupManifest> reversed = new ArrayList<>();
        BackupManifest cursor = target;
        while (cursor != null) {
            reversed.add(cursor);
            if (cursor.getBackupType() == BackupType.FULL) {
                break;
            }
            String parentId = cursor.getParentBackupId();
            if (parentId == null || parentId.isBlank()) {
                throw new IOException("Broken backup chain: " + cursor.getBackupId() + " has no parentBackupId");
            }
            BackupManifest parent = byId.get(parentId);
            if (parent == null) {
                throw new IOException("Missing parent backup '" + parentId + "' required by '" + cursor.getBackupId() + "'");
            }
            if (reversed.size() > all.size() + 1) {
                throw new IOException("Cycle detected in backup manifest chain");
            }
            cursor = parent;
        }
        List<BackupManifest> chain = new ArrayList<>(reversed.size());
        for (int i = reversed.size() - 1; i >= 0; i--) {
            chain.add(reversed.get(i));
        }
        return chain;
    }
}
