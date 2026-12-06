package com.dbbackup.db;

import com.dbbackup.config.DatabaseType;

/**
 * Factory for obtaining DBMS-specific adapters.
 */
public final class DatabaseAdapterFactory {
    private DatabaseAdapterFactory() {}

    public static DatabaseAdapter getAdapter(DatabaseType type) {
        return switch (type) {
            case MYSQL -> new MySqlAdapter();
            case POSTGRESQL -> new PostgresAdapter();
            case MONGODB -> new MongoAdapter();
            case SQLITE -> new SqliteAdapter();
        };
    }
}
