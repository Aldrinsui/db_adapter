package com.dbbackup.exception;

/**
 * Thrown when local or cloud storage operations fail.
 */
public class StorageException extends DbBackupException {
    public StorageException(String message) {
        super(message, 5);
    }

    public StorageException(String message, Throwable cause) {
        super(message, cause, 5);
    }
}
