package com.dbbackup.storage;

import com.dbbackup.config.StorageType;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Abstraction for storing and retrieving backup files locally or in cloud object stores.
 */
public interface StorageProvider {
    StorageType getType();

    /**
     * Uploads or copies a local file into storage under the given relative key/filename.
     * Returns the canonical storage location string (e.g., absolute path or s3://bucket/key).
     */
    String upload(Path localFile, String objectName) throws IOException;

    /**
     * Downloads or copies a stored object to the specified local destination path.
     */
    void download(String locationOrKey, Path destination) throws IOException;

    /**
     * Lists objects stored under the configured directory or prefix.
     */
    List<StoredObject> list(String prefixFilter) throws IOException;

    /**
     * Checks whether the stored object exists.
     */
    boolean exists(String locationOrKey) throws IOException;

    /**
     * Deletes an object from storage (used for retention cleanup).
     */
    void delete(String locationOrKey) throws IOException;
}
