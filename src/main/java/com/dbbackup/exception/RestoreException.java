package com.dbbackup.exception;

/**
 * Thrown when a restore or verification operation fails.
 */
public class RestoreException extends DbBackupException {
    public RestoreException(String message) {
        super(message, 4);
    }

    public RestoreException(String message, Throwable cause) {
        super(message, cause, 4);
    }
}
