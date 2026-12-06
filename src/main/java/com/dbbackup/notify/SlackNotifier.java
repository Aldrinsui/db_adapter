package com.dbbackup.notify;

import com.dbbackup.config.NotificationConfig;
import com.dbbackup.logging.ActivityLogger;
import com.dbbackup.logging.ActivityRecord;
import com.dbbackup.util.DurationParser;
import com.dbbackup.util.SimpleJson;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sends Slack Incoming Webhook notifications on backup/restore completion.
 */
public final class SlackNotifier {
    private final HttpClient httpClient;

    public SlackNotifier() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public boolean notifyIfConfigured(
            NotificationConfig config,
            ActivityRecord record,
            ActivityLogger logger) {
        if (config == null || !config.isSlackEnabled()) {
            return false;
        }
        NotificationConfig.NotifyPolicy policy = config.getNotifyPolicy();
        if (policy == NotificationConfig.NotifyPolicy.SUCCESS && !record.isSuccess()) {
            return false;
        }
        if (policy == NotificationConfig.NotifyPolicy.FAILURE && record.isSuccess()) {
            return false;
        }

        try {
            String payload = buildSlackPayload(record);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(config.getSlackWebhookUrl()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                if (logger != null) {
                    logger.warn("Slack notification returned HTTP " + response.statusCode() + ": " + response.body());
                }
                return false;
            }
            return true;
        } catch (Exception e) {
            if (logger != null) {
                logger.warn("Failed to send Slack notification: " + e.getMessage());
            }
            return false;
        }
    }

    public static String buildSlackPayload(ActivityRecord record) {
        String icon = record.isSuccess() ? ":white_check_mark:" : ":x:";
        String title = icon + " DB Utility " + record.getOperation() + " " + record.getStatus();
        String color = record.isSuccess() ? "#2eb886" : "#a30200";

        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(field("Database", record.getDbType() + " (" + record.getDatabase() + ")", true));
        fields.add(field("Status", record.getStatus(), true));
        if (record.getBackupType() != null && !record.getBackupType().isBlank()) {
            fields.add(field("Backup Type", record.getBackupType(), true));
        }
        fields.add(field("Duration", DurationParser.formatDuration(record.getDurationMs()), true));
        if (record.getSizeBytes() > 0) {
            fields.add(field("Size", DurationParser.formatBytes(record.getSizeBytes()), true));
        }
        if (record.getStorage() != null && !record.getStorage().isBlank()) {
            fields.add(field("Storage", record.getStorage(), true));
        }
        if (record.getLocation() != null && !record.getLocation().isBlank()) {
            fields.add(field("Location", "`" + record.getLocation() + "`", false));
        }
        if (record.getDetails() != null && !record.getDetails().isBlank()) {
            fields.add(field("Details", record.getDetails(), false));
        }
        if (record.getErrorMessage() != null && !record.getErrorMessage().isBlank()) {
            fields.add(field("Error", "```" + record.getErrorMessage() + "```", false));
        }

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("color", color);
        attachment.put("title", title);
        attachment.put("fields", fields);
        attachment.put("footer", "db-backup CLI | ID: " + record.getOperationId());
        if (record.getEndTime() != null) {
            attachment.put("ts", record.getEndTime().getEpochSecond());
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("text", title + " - " + record.getDatabase());
        root.put("attachments", List.of(attachment));
        return SimpleJson.stringify(root);
    }

    private static Map<String, Object> field(String title, String value, boolean shortField) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("title", title);
        map.put("value", value);
        map.put("short", shortField);
        return map;
    }
}
