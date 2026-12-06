package com.dbbackup.config;

/**
 * Configuration for scheduled recurring backups.
 */
public final class ScheduleConfig {
    private final BackupConfig backupConfig;
    private final String cronExpression;
    private final String everyInterval;
    private final boolean runImmediately;
    private final int fullEveryN;

    public ScheduleConfig(
            BackupConfig backupConfig,
            String cronExpression,
            String everyInterval,
            boolean runImmediately,
            int fullEveryN) {
        this.backupConfig = backupConfig;
        this.cronExpression = cronExpression;
        this.everyInterval = everyInterval;
        this.runImmediately = runImmediately;
        this.fullEveryN = fullEveryN;
    }

    public BackupConfig getBackupConfig() { return backupConfig; }
    public String getCronExpression() { return cronExpression; }
    public String getEveryInterval() { return everyInterval; }
    public boolean isRunImmediately() { return runImmediately; }
    public int getFullEveryN() { return fullEveryN; }
}
