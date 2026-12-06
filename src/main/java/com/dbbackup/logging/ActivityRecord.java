package com.dbbackup.logging;

import com.dbbackup.util.SimpleJson;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Structured audit record for backup, restore, verify, and connection-test operations.
 */
public final class ActivityRecord {
    private final String operationId;
    private final String operation;
    private final String dbType;
    private final String database;
    private final String backupType;
    private final String storage;
    private final String location;
    private final Instant startTime;
    private final Instant endTime;
    private final long durationMs;
    private final String status;
    private final long sizeBytes;
    private final String errorMessage;
    private final String details;

    public ActivityRecord(
            String operationId,
            String operation,
            String dbType,
            String database,
            String backupType,
            String storage,
            String location,
            Instant startTime,
            Instant endTime,
            long durationMs,
            String status,
            long sizeBytes,
            String errorMessage,
            String details) {
        this.operationId = operationId;
        this.operation = operation;
        this.dbType = dbType;
        this.database = database;
        this.backupType = backupType;
        this.storage = storage;
        this.location = location;
        this.startTime = startTime;
        this.endTime = endTime;
        this.durationMs = durationMs;
        this.status = status;
        this.sizeBytes = sizeBytes;
        this.errorMessage = errorMessage;
        this.details = details;
    }

    public String getOperationId() { return operationId; }
    public String getOperation() { return operation; }
    public String getDbType() { return dbType; }
    public String getDatabase() { return database; }
    public String getBackupType() { return backupType; }
    public String getStorage() { return storage; }
    public String getLocation() { return location; }
    public Instant getStartTime() { return startTime; }
    public Instant getEndTime() { return endTime; }
    public long getDurationMs() { return durationMs; }
    public String getStatus() { return status; }
    public long getSizeBytes() { return sizeBytes; }
    public String getErrorMessage() { return errorMessage; }
    public String getDetails() { return details; }

    public boolean isSuccess() {
        return "SUCCESS".equalsIgnoreCase(status);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("operationId", operationId);
        map.put("operation", operation);
        map.put("dbType", dbType);
        map.put("database", database);
        map.put("backupType", backupType);
        map.put("storage", storage);
        map.put("location", location);
        map.put("startTime", startTime != null ? startTime.toString() : null);
        map.put("endTime", endTime != null ? endTime.toString() : null);
        map.put("durationMs", durationMs);
        map.put("status", status);
        map.put("sizeBytes", sizeBytes);
        map.put("errorMessage", errorMessage);
        map.put("details", details);
        return map;
    }

    public String toJsonLine() {
        return SimpleJson.stringify(toMap());
    }

    public static ActivityRecord fromJsonLine(String line) {
        Map<String, Object> map = SimpleJson.parseObject(line);
        String startStr = SimpleJson.getString(map, "startTime", null);
        String endStr = SimpleJson.getString(map, "endTime", null);
        return new ActivityRecord(
                SimpleJson.getString(map, "operationId", ""),
                SimpleJson.getString(map, "operation", ""),
                SimpleJson.getString(map, "dbType", ""),
                SimpleJson.getString(map, "database", ""),
                SimpleJson.getString(map, "backupType", ""),
                SimpleJson.getString(map, "storage", ""),
                SimpleJson.getString(map, "location", ""),
                startStr != null ? Instant.parse(startStr) : null,
                endStr != null ? Instant.parse(endStr) : null,
                SimpleJson.getLong(map, "durationMs", 0L),
                SimpleJson.getString(map, "status", "UNKNOWN"),
                SimpleJson.getLong(map, "sizeBytes", 0L),
                SimpleJson.getString(map, "errorMessage", null),
                SimpleJson.getString(map, "details", null)
        );
    }
}
