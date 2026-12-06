package com.dbbackup.config;

import com.dbbackup.exception.ConfigurationException;

import java.util.Locale;

/**
 * Supported Database Management Systems (DBMS).
 */
public enum DatabaseType {
    MYSQL("mysql", 3306, "sql"),
    POSTGRESQL("postgresql", 5432, "dump"),
    MONGODB("mongodb", 27017, "archive"),
    SQLITE("sqlite", -1, "db");

    private final String canonicalName;
    private final int defaultPort;
    private final String defaultExtension;

    DatabaseType(String canonicalName, int defaultPort, String defaultExtension) {
        this.canonicalName = canonicalName;
        this.defaultPort = defaultPort;
        this.defaultExtension = defaultExtension;
    }

    public String getCanonicalName() {
        return canonicalName;
    }

    public int getDefaultPort() {
        return defaultPort;
    }

    public String getDefaultExtension() {
        return defaultExtension;
    }

    public boolean isFileBased() {
        return this == SQLITE;
    }

    public static DatabaseType fromString(String value) {
        if (value == null || value.isBlank()) {
            throw new ConfigurationException("Database type (--db-type) is required");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "mysql", "mariadb" -> MYSQL;
            case "postgres", "postgresql", "pg" -> POSTGRESQL;
            case "mongo", "mongodb" -> MONGODB;
            case "sqlite", "sqlite3" -> SQLITE;
            default -> throw new ConfigurationException(
                    "Unsupported database type: '" + value + "'. Supported: mysql, postgresql, mongodb, sqlite");
        };
    }
}
