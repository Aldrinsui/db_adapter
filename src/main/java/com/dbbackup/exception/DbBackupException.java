package com.dbbackup.exception;

/**
 * Base exception for all db-backup utility errors with an associated exit code.
 */
public class DbBackupException extends RuntimeException {
    private final int exitCode;

    public DbBackupException(String message) {
        this(message, 1);
    }

    public DbBackupException(String message, int exitCode) {
        super(message);
        this.exitCode = exitCode;
    }

    public DbBackupException(String message, Throwable cause) {
        this(message, cause, 1);
    }

    public DbBackupException(String message, Throwable cause, int exitCode) {
        super(message, cause);
        this.exitCode = exitCode;
    }

    public int getExitCode() {
        return exitCode;
    }
}
