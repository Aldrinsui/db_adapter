package com.dbbackup.storage;

import com.dbbackup.config.StorageType;
import com.dbbackup.exception.StorageException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Local filesystem storage provider.
 */
public final class LocalStorageProvider implements StorageProvider {
    private final Path baseDirectory;

    public LocalStorageProvider(Path baseDirectory) {
        this.baseDirectory = (baseDirectory != null ? baseDirectory : Path.of("backups"))
                .toAbsolutePath().normalize();
    }

    @Override
    public StorageType getType() {
        return StorageType.LOCAL;
    }

    @Override
    public String upload(Path localFile, String objectName) throws IOException {
        Files.createDirectories(baseDirectory);
        Path target = resolveSafe(objectName);
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        if (!localFile.toAbsolutePath().normalize().equals(target)) {
            Files.copy(localFile, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target.toString();
    }

    @Override
    public void download(String locationOrKey, Path destination) throws IOException {
        Path source = resolveInputPath(locationOrKey);
        if (!Files.exists(source)) {
            throw new StorageException("Local backup file not found: " + source);
        }
        if (destination.getParent() != null) {
            Files.createDirectories(destination.getParent());
        }
        if (!source.toAbsolutePath().normalize().equals(destination.toAbsolutePath().normalize())) {
            Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public List<StoredObject> list(String prefixFilter) throws IOException {
        if (!Files.exists(baseDirectory)) {
            return List.of();
        }
        List<StoredObject> results = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(baseDirectory)) {
            stream.filter(Files::isRegularFile)
                  .filter(p -> !isMetadataFile(p))
                  .forEach(p -> {
                      String rel = baseDirectory.relativize(p).toString().replace('\\', '/');
                      if (prefixFilter == null || prefixFilter.isBlank() || rel.startsWith(prefixFilter)) {
                          try {
                              results.add(new StoredObject(rel, Files.size(p), Files.getLastModifiedTime(p).toInstant()));
                          } catch (IOException ignored) {
                              // Ignore transient files
                          }
                      }
                  });
        }
        results.sort(Comparator.comparing(StoredObject::lastModified).reversed());
        return results;
    }

    @Override
    public boolean exists(String locationOrKey) {
        return Files.exists(resolveInputPath(locationOrKey));
    }

    @Override
    public void delete(String locationOrKey) throws IOException {
        Files.deleteIfExists(resolveInputPath(locationOrKey));
    }

    private Path resolveInputPath(String locationOrKey) {
        Path candidate = Path.of(locationOrKey);
        if (candidate.isAbsolute() || Files.exists(candidate)) {
            return candidate.toAbsolutePath().normalize();
        }
        return resolveSafe(locationOrKey);
    }

    private Path resolveSafe(String relative) {
        Path resolved = baseDirectory.resolve(relative).normalize();
        if (!resolved.startsWith(baseDirectory)) {
            throw new StorageException("Invalid storage path escapes base directory: " + relative);
        }
        return resolved;
    }

    private boolean isMetadataFile(Path p) {
        String name = p.getFileName().toString();
        return name.equals(".db-backup-manifests.json") || p.toString().contains("/.chunks/") || p.toString().contains("\\.chunks\\");
    }
}
