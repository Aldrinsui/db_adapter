package com.dbbackup.exception;

/**
 * Thrown when CLI arguments or configuration files are invalid.
 */
public class ConfigurationException extends DbBackupException {
    public ConfigurationException(String message) {
        super(message, 6);
    }

    public ConfigurationException(String message, Throwable cause) {
        super(message, cause, 6);
    }
}
