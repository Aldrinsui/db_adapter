package com.dbbackup.exception;

/**
 * Thrown when a backup operation fails.
 */
public class BackupException extends DbBackupException {
    public BackupException(String message) {
        super(message, 3);
    }

    public BackupException(String message, Throwable cause) {
        super(message, cause, 3);
    }
}
