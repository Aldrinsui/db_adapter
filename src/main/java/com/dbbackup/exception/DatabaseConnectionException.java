package com.dbbackup.exception;

/**
 * Thrown when connecting to or authenticating against a database fails.
 */
public class DatabaseConnectionException extends DbBackupException {
    public DatabaseConnectionException(String message) {
        super(message, 2);
    }

    public DatabaseConnectionException(String message, Throwable cause) {
        super(message, cause, 2);
    }
}
