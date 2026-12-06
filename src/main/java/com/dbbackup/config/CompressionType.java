package com.dbbackup.config;

import com.dbbackup.exception.ConfigurationException;

import java.util.Locale;

/**
 * Supported archive compression formats.
 */
public enum CompressionType {
    GZIP("gzip", ".gz"),
    ZIP("zip", ".zip"),
    NONE("none", "");

    private final String cliName;
    private final String fileExtension;

    CompressionType(String cliName, String fileExtension) {
        this.cliName = cliName;
        this.fileExtension = fileExtension;
    }

    public String getCliName() {
        return cliName;
    }

    public String getFileExtension() {
        return fileExtension;
    }

    public static CompressionType fromString(String value) {
        if (value == null || value.isBlank()) {
            return GZIP;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "gzip", "gz" -> GZIP;
            case "zip" -> ZIP;
            case "none", "off", "false" -> NONE;
            default -> throw new ConfigurationException(
                    "Unsupported compression type: '" + value + "'. Supported: gzip, zip, none");
        };
    }
}
