package com.dbbackup.config;

import com.dbbackup.exception.ConfigurationException;

import java.util.Locale;

/**
 * Supported backup storage backends.
 */
public enum StorageType {
    LOCAL("local"),
    S3("s3"),
    GCS("gcs"),
    AZURE("azure");

    private final String cliName;

    StorageType(String cliName) {
        this.cliName = cliName;
    }

    public String getCliName() {
        return cliName;
    }

    public static StorageType fromString(String value) {
        if (value == null || value.isBlank()) {
            return LOCAL;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "local", "fs", "file" -> LOCAL;
            case "s3", "aws", "aws-s3" -> S3;
            case "gcs", "google", "gcp" -> GCS;
            case "azure", "blob", "azure-blob" -> AZURE;
            default -> throw new ConfigurationException(
                    "Unsupported storage type: '" + value + "'. Supported: local, s3, gcs, azure");
        };
    }
}
