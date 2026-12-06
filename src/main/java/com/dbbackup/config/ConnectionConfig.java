package com.dbbackup.config;

import com.dbbackup.exception.ConfigurationException;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Database connection parameters across supported DBMS engines.
 */
public final class ConnectionConfig {
    private final DatabaseType dbType;
    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String database;
    private final String uri;
    private final String authDatabase;
    private final boolean ssl;
    private final int timeoutSeconds;

    private ConnectionConfig(Builder builder) {
        this.dbType = Objects.requireNonNull(builder.dbType, "dbType is required");
        this.host = builder.host != null && !builder.host.isBlank() ? builder.host : "localhost";
        this.port = builder.port > 0 ? builder.port : dbType.getDefaultPort();
        this.username = builder.username;
        this.password = builder.password;
        this.database = builder.database;
        this.uri = builder.uri;
        this.authDatabase = builder.authDatabase;
        this.ssl = builder.ssl;
        this.timeoutSeconds = builder.timeoutSeconds > 0 ? builder.timeoutSeconds : 15;
    }

    public DatabaseType getDbType() { return dbType; }
    public String getHost() { return host; }
    public int getPort() { return port; }
    public String getUsername() { return username; }
    public String getPassword() { return password; }
    public String getDatabase() { return database; }
    public String getUri() { return uri; }
    public String getAuthDatabase() { return authDatabase; }
    public boolean isSsl() { return ssl; }
    public int getTimeoutSeconds() { return timeoutSeconds; }

    public void validateForOperation(boolean isBackup) {
        if ((database == null || database.isBlank()) && (uri == null || uri.isBlank())) {
            throw new ConfigurationException("Database name or file path (--database / -d) is required for " + dbType.getCanonicalName());
        }
        if (dbType == DatabaseType.SQLITE && database != null) {
            Path p = Path.of(database);
            if (isBackup && p.toString().isBlank()) {
                throw new ConfigurationException("SQLite database path cannot be blank");
            }
        }
    }

    public String getEffectiveDatabaseName() {
        if (database != null && !database.isBlank()) {
            if (dbType == DatabaseType.SQLITE) {
                Path fileName = Path.of(database).getFileName();
                return fileName != null ? fileName.toString().replaceAll("[^a-zA-Z0-9._-]", "_") : "sqlite";
            }
            return database.replaceAll("[^a-zA-Z0-9._-]", "_");
        }
        return dbType.getCanonicalName();
    }

    public String getDisplayTarget() {
        if (dbType == DatabaseType.SQLITE) {
            return database;
        }
        if (uri != null && !uri.isBlank()) {
            return uri.replaceAll("://([^:/@]+):([^/@]+)@", "://$1:****@");
        }
        return host + ":" + port + "/" + (database != null ? database : "");
    }

    public static Builder builder(DatabaseType dbType) {
        return new Builder(dbType);
    }

    public static final class Builder {
        private final DatabaseType dbType;
        private String host = "localhost";
        private int port = -1;
        private String username;
        private String password;
        private String database;
        private String uri;
        private String authDatabase;
        private boolean ssl;
        private int timeoutSeconds = 15;

        public Builder(DatabaseType dbType) {
            this.dbType = dbType;
        }

        public Builder host(String host) { this.host = host; return this; }
        public Builder port(int port) { this.port = port; return this; }
        public Builder username(String username) { this.username = username; return this; }
        public Builder password(String password) { this.password = password; return this; }
        public Builder database(String database) { this.database = database; return this; }
        public Builder uri(String uri) { this.uri = uri; return this; }
        public Builder authDatabase(String authDatabase) { this.authDatabase = authDatabase; return this; }
        public Builder ssl(boolean ssl) { this.ssl = ssl; return this; }
        public Builder timeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; return this; }

        public ConnectionConfig build() {
            return new ConnectionConfig(this);
        }
    }
}
