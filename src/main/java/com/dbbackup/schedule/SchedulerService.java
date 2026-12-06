package com.dbbackup.schedule;

import com.dbbackup.config.BackupConfig;
import com.dbbackup.config.BackupType;
import com.dbbackup.config.ScheduleConfig;
import com.dbbackup.core.BackupService;
import com.dbbackup.exception.ConfigurationException;
import com.dbbackup.logging.ActivityLogger;
import com.dbbackup.util.DurationParser;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs recurring scheduled database backups using either cron expressions or fixed intervals.
 */
public final class SchedulerService {
    private final BackupService backupService = new BackupService();

    public void runScheduler(ScheduleConfig scheduleConfig, ActivityLogger logger) throws InterruptedException {
        boolean hasCron = scheduleConfig.getCronExpression() != null && !scheduleConfig.getCronExpression().isBlank();
        boolean hasEvery = scheduleConfig.getEveryInterval() != null && !scheduleConfig.getEveryInterval().isBlank();
        if (hasCron == hasEvery) {
            throw new ConfigurationException("Specify exactly one of --cron or --every for scheduling");
        }

        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "db-backup-scheduler");
            t.setDaemon(false);
            return t;
        });

        CountDownLatch stopLatch = new CountDownLatch(1);
        AtomicBoolean running = new AtomicBoolean(false);
        AtomicInteger runCounter = new AtomicInteger(0);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            logger.info("Shutdown signal received; stopping backup scheduler gracefully...");
            executor.shutdown();
            stopLatch.countDown();
        }));

        Runnable job = () -> {
            if (!running.compareAndSet(false, true)) {
                logger.warn("Previous backup is still running; skipping overlapping scheduled trigger.");
                return;
            }
            try {
                int count = runCounter.incrementAndGet();
                BackupConfig base = scheduleConfig.getBackupConfig();
                BackupType type = base.getBackupType();
                if (scheduleConfig.getFullEveryN() > 0
                        && type != BackupType.FULL
                        && (count == 1 || (count - 1) % scheduleConfig.getFullEveryN() == 0)) {
                    type = BackupType.FULL;
                }
                BackupConfig effective = new BackupConfig(
                        base.getConnection(),
                        type,
                        base.getCompression(),
                        base.getStorage(),
                        base.getNotifications(),
                        base.getLogFile(),
                        base.getManifestDir(),
                        base.getCustomName(),
                        base.getTables(),
                        base.isVerifyAfterBackup(),
                        base.getRetainCount());

                BackupService.BackupResult res = backupService.execute(effective, logger);
                System.out.printf("[SCHEDULED #%d] SUCCESS id=%s location=%s size=%s%n",
                        count,
                        res.manifest().getBackupId(),
                        res.manifest().getStorageLocation(),
                        DurationParser.formatBytes(res.manifest().getArchiveBytes()));
            } catch (Exception e) {
                System.err.printf("[SCHEDULED] FAILED: %s%n", e.getMessage());
            } finally {
                running.set(false);
            }
        };

        if (scheduleConfig.isRunImmediately()) {
            System.out.println("Running initial backup immediately...");
            job.run();
        }

        if (hasEvery) {
            Duration interval = DurationParser.parse(scheduleConfig.getEveryInterval());
            long delayMs = interval.toMillis();
            System.out.println("Scheduler started (interval=" + scheduleConfig.getEveryInterval() + "). Press Ctrl+C to stop.");
            logger.info("Backup scheduler started with interval " + scheduleConfig.getEveryInterval());
            executor.scheduleAtFixedRate(job, scheduleConfig.isRunImmediately() ? delayMs : 0, delayMs, TimeUnit.MILLISECONDS);
        } else {
            CronExpression cron = CronExpression.parse(scheduleConfig.getCronExpression());
            System.out.println("Scheduler started (cron=\"" + cron.getExpression() + "\"). Press Ctrl+C to stop.");
            logger.info("Backup scheduler started with cron \"" + cron.getExpression() + "\"");
            scheduleNextCron(executor, cron, job, logger);
        }

        stopLatch.await();
    }

    private void scheduleNextCron(
            ScheduledExecutorService executor,
            CronExpression cron,
            Runnable job,
            ActivityLogger logger) {
        if (executor.isShutdown()) {
            return;
        }
        ZonedDateTime now = ZonedDateTime.now();
        ZonedDateTime next = cron.nextExecutionAfter(now);
        long delayMs = Math.max(1000L, Duration.between(now, next).toMillis());
        System.out.println("Next scheduled backup: " + next);
        logger.info("Next scheduled backup at " + next);
        executor.schedule(() -> {
            try {
                job.run();
            } finally {
                scheduleNextCron(executor, cron, job, logger);
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }
}
