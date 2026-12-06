package com.dbbackup.storage;

import java.time.Instant;

/**
 * Represents a stored backup object in local or cloud storage.
 */
public record StoredObject(String key, long sizeBytes, Instant lastModified) {}
