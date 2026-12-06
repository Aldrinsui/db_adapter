package com.dbbackup.db;

import com.dbbackup.config.ConnectionConfig;
import com.dbbackup.config.DatabaseType;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * DBMS-specific adapter for connection testing, full snapshot creation, and restoration.
 */
public interface DatabaseAdapter {

    record SnapshotArtifact(Path file, String format) {}

    DatabaseType getType();

    /**
     * Tests connectivity and authentication against the target database.
     * Throws DatabaseConnectionException if unreachable, missing tools, or invalid credentials.
     */
    void testConnection(ConnectionConfig config);

    /**
     * Creates a consistent, uncompressed raw snapshot file in workDir.
     */
    SnapshotArtifact createFullSnapshot(ConnectionConfig config, Path workDir, List<String> tables) throws IOException;

    /**
     * Restores a raw snapshot file into the target database, optionally filtering to specific tables/collections.
     */
    void restoreSnapshot(
            ConnectionConfig config,
            Path rawSnapshotFile,
            String format,
            List<String> selectiveTablesOrCollections,
            boolean dropExisting,
            boolean createDbIfMissing) throws IOException;
}
