package com.dbbackup.storage;

import com.dbbackup.config.StorageConfig;

/**
 * Factory creating the appropriate StorageProvider for a StorageConfig.
 */
public final class StorageFactory {
    private StorageFactory() {}

    public static StorageProvider create(StorageConfig config) {
        return switch (config.getStorageType()) {
            case LOCAL -> new LocalStorageProvider(config.getLocalDirectory());
            case S3 -> new S3StorageProvider(config);
            case GCS -> new GcsStorageProvider(config);
            case AZURE -> new AzureBlobStorageProvider(config);
        };
    }
}
