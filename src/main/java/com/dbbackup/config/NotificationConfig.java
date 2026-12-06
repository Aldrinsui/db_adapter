package com.dbbackup.config;

import java.util.Locale;

/**
 * Notification settings (Slack webhooks).
 */
public final class NotificationConfig {
    public enum NotifyPolicy {
        ALWAYS,
        SUCCESS,
        FAILURE;

        public static NotifyPolicy fromString(String value) {
            if (value == null || value.isBlank()) {
                return ALWAYS;
            }
            return switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "always" -> ALWAYS;
                case "success" -> SUCCESS;
                case "failure", "fail", "error" -> FAILURE;
                default -> ALWAYS;
            };
        }
    }

    private final String slackWebhookUrl;
    private final NotifyPolicy notifyPolicy;

    public NotificationConfig(String slackWebhookUrl, NotifyPolicy notifyPolicy) {
        this.slackWebhookUrl = slackWebhookUrl;
        this.notifyPolicy = notifyPolicy != null ? notifyPolicy : NotifyPolicy.ALWAYS;
    }

    public String getSlackWebhookUrl() { return slackWebhookUrl; }
    public NotifyPolicy getNotifyPolicy() { return notifyPolicy; }
    public boolean isSlackEnabled() { return slackWebhookUrl != null && !slackWebhookUrl.isBlank(); }
}
