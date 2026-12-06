package com.dbbackup.config;

import com.dbbackup.exception.ConfigurationException;

import java.util.Locale;

/**
 * Supported backup strategies.
 */
public enum BackupType {
    FULL("full"),
    INCREMENTAL("incremental"),
    DIFFERENTIAL("differential");

    private final String cliName;

    BackupType(String cliName) {
        this.cliName = cliName;
    }

    public String getCliName() {
        return cliName;
    }

    public static BackupType fromString(String value) {
        if (value == null || value.isBlank()) {
            return FULL;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "full" -> FULL;
            case "inc", "incremental" -> INCREMENTAL;
            case "diff", "differential" -> DIFFERENTIAL;
            default -> throw new ConfigurationException(
                    "Unsupported backup type: '" + value + "'. Supported: full, incremental, differential");
        };
    }
}
