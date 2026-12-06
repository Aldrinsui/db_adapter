package com.dbbackup.cli;

import com.dbbackup.config.BackupConfig;
import com.dbbackup.config.BackupType;
import com.dbbackup.config.CompressionType;
import com.dbbackup.config.ConnectionConfig;
import com.dbbackup.config.DatabaseType;
import com.dbbackup.config.NotificationConfig;
import com.dbbackup.config.RestoreConfig;
import com.dbbackup.config.ScheduleConfig;
import com.dbbackup.config.StorageConfig;
import com.dbbackup.config.StorageType;
import com.dbbackup.exception.ConfigurationException;
import com.dbbackup.util.SimpleJson;

import java.io.Console;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Parses CLI flags, short options, config files (JSON / .properties),
 * environment fallbacks, and masked password prompts.
 */
public final class CliParser {
    private static final Set<String> BOOLEAN_FLAGS = Set.of(
            "ssl", "verify", "keep-local", "drop-existing", "create-db",
            "run-now", "prompt-password", "verbose", "json", "help");

    private static final Map<String, String> SHORT_MAP = Map.ofEntries(
            Map.entry("-t", "db-type"),
            Map.entry("-h", "host"),
            Map.entry("-P", "port"),
            Map.entry("-u", "username"),
            Map.entry("-p", "password"),
            Map.entry("-d", "database"),
            Map.entry("-o", "output-dir"),
            Map.entry("-b", "backup"),
            Map.entry("-c", "config"),
            Map.entry("-v", "verbose"),
            Map.entry("-?", "help"));

    private final String command;
    private final List<String> positionals;
    private final Map<String, String> options;

    private CliParser(String command, List<String> positionals, Map<String, String> options) {
        this.command = command;
        this.positionals = positionals;
        this.options = options;
    }

    public static CliParser parse(String[] args) {
        if (args == null || args.length == 0) {
            return new CliParser("help", List.of(), Map.of());
        }

        List<String> positionals = new ArrayList<>();
        Map<String, String> cliOpts = new HashMap<>();
        String command = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-?")) {
                cliOpts.put("help", "true");
                continue;
            }
            if (arg.equals("--version") || arg.equals("-V")) {
                if (command == null) command = "version";
                continue;
            }
            if (arg.startsWith("--")) {
                String body = arg.substring(2);
                int eq = body.indexOf('=');
                if (eq > 0) {
                    String key = body.substring(0, eq);
                    String val = body.substring(eq + 1);
                    cliOpts.put(key, val);
                } else if (BOOLEAN_FLAGS.contains(body)) {
                    cliOpts.put(body, "true");
                } else {
                    if (i + 1 >= args.length) {
                        throw new ConfigurationException("Missing value for option --" + body);
                    }
                    cliOpts.put(body, args[++i]);
                }
            } else if (arg.startsWith("-") && arg.length() == 2) {
                String mapped = SHORT_MAP.get(arg);
                if (mapped == null) {
                    throw new ConfigurationException("Unknown option: " + arg);
                }
                if (BOOLEAN_FLAGS.contains(mapped)) {
                    cliOpts.put(mapped, "true");
                } else {
                    if (i + 1 >= args.length) {
                        throw new ConfigurationException("Missing value for option " + arg);
                    }
                    cliOpts.put(mapped, args[++i]);
                }
            } else if (command == null) {
                command = arg.toLowerCase();
            } else {
                positionals.add(arg);
            }
        }

        if (command == null) {
            command = cliOpts.containsKey("help") ? "help" : "help";
        }

        Map<String, String> merged = new HashMap<>();
        String configPath = cliOpts.get("config");
        if (configPath != null && !configPath.isBlank()) {
            merged.putAll(loadConfigFile(Path.of(configPath)));
        }
        merged.putAll(cliOpts);

        return new CliParser(command, positionals, merged);
    }

    public String getCommand() { return command; }
    public List<String> getPositionals() { return positionals; }
    public boolean hasFlag(String key) { return Boolean.parseBoolean(options.getOrDefault(key, "false")); }
    public String get(String key) { return options.get(key); }
    public String getOrDefault(String key, String def) {
        String v = options.get(key);
        return (v != null && !v.isBlank()) ? v : def;
    }

    public int getInt(String key, int def) {
        String v = options.get(key);
        if (v == null || v.isBlank()) return def;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new ConfigurationException("Option --" + key + " expects an integer, got '" + v + "'");
        }
    }

    public ConnectionConfig toConnectionConfig() {
        DatabaseType dbType = DatabaseType.fromString(get("db-type"));
        String password = get("password");
        if (password == null) {
            password = System.getenv("DB_PASSWORD");
        }
        if (password == null && hasFlag("prompt-password")) {
            Console console = System.console();
            if (console != null) {
                char[] chars = console.readPassword("Database password: ");
                password = chars != null ? new String(chars) : null;
            } else {
                throw new ConfigurationException("Interactive password prompt unavailable (no TTY attached)");
            }
        }

        return ConnectionConfig.builder(dbType)
                .host(getOrDefault("host", "localhost"))
                .port(getInt("port", -1))
                .username(get("username"))
                .password(password)
                .database(get("database"))
                .uri(get("uri"))
                .authDatabase(get("auth-db"))
                .ssl(hasFlag("ssl"))
                .timeoutSeconds(getInt("timeout", 15))
                .build();
    }

    public StorageConfig toStorageConfig() {
        StorageType storageType = StorageType.fromString(getOrDefault("storage", "local"));
        Path localDir = Path.of(getOrDefault("output-dir", "backups"));
        return StorageConfig.builder()
                .storageType(storageType)
                .localDirectory(localDir)
                .s3Bucket(get("s3-bucket"))
                .s3Region(getOrDefault("s3-region", "us-east-1"))
                .s3Prefix(get("s3-prefix"))
                .s3Endpoint(get("s3-endpoint"))
                .awsAccessKey(get("aws-access-key"))
                .awsSecretKey(get("aws-secret-key"))
                .awsSessionToken(get("aws-session-token"))
                .gcsBucket(get("gcs-bucket"))
                .gcsPrefix(get("gcs-prefix"))
                .gcsEndpoint(get("gcs-endpoint"))
                .gcsCredentialsFile(get("gcs-credentials"))
                .gcsAccessToken(get("gcs-token"))
                .azureContainer(get("azure-container"))
                .azureAccount(get("azure-account"))
                .azureKey(get("azure-key"))
                .azureSasToken(get("azure-sas-token"))
                .azurePrefix(get("azure-prefix"))
                .azureEndpoint(get("azure-endpoint"))
                .keepLocalCopy(hasFlag("keep-local"))
                .build();
    }

    public NotificationConfig toNotificationConfig() {
        String webhook = get("slack-webhook");
        if (webhook == null || webhook.isBlank()) {
            webhook = System.getenv("SLACK_WEBHOOK_URL");
        }
        NotificationConfig.NotifyPolicy policy =
                NotificationConfig.NotifyPolicy.fromString(getOrDefault("notify-on", "always"));
        return new NotificationConfig(webhook, policy);
    }

    public BackupConfig toBackupConfig() {
        StorageConfig storage = toStorageConfig();
        Path logFile = Path.of(getOrDefault("log-file", "logs/db-backup.log"));
        Path manifestDir = Path.of(getOrDefault("manifest-dir", storage.getLocalDirectory().toString()));
        List<String> tables = parseCommaList(firstNonNull(get("tables"), get("collections")));
        return new BackupConfig(
                toConnectionConfig(),
                BackupType.fromString(getOrDefault("backup-type", "full")),
                CompressionType.fromString(getOrDefault("compression", "gzip")),
                storage,
                toNotificationConfig(),
                logFile,
                manifestDir,
                get("name"),
                tables,
                hasFlag("verify"),
                getInt("retain", 0));
    }

    public RestoreConfig toRestoreConfig() {
        StorageConfig storage = toStorageConfig();
        Path logFile = Path.of(getOrDefault("log-file", "logs/db-backup.log"));
        Path manifestDir = Path.of(getOrDefault("manifest-dir", storage.getLocalDirectory().toString()));
        String target = get("backup");
        if ((target == null || target.isBlank()) && !positionals.isEmpty()) {
            target = positionals.get(0);
        }
        List<String> selective = parseCommaList(firstNonNull(get("tables"), get("collections")));
        return new RestoreConfig(
                toConnectionConfig(),
                target,
                storage,
                toNotificationConfig(),
                logFile,
                manifestDir,
                selective,
                hasFlag("drop-existing"),
                hasFlag("create-db"));
    }

    public ScheduleConfig toScheduleConfig() {
        return new ScheduleConfig(
                toBackupConfig(),
                get("cron"),
                get("every"),
                hasFlag("run-now"),
                getInt("full-every", 0));
    }

    private static List<String> parseCommaList(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String s : Arrays.asList(csv.split(","))) {
            String trimmed = s.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static String firstNonNull(String a, String b) {
        return (a != null && !a.isBlank()) ? a : b;
    }

    private static Map<String, String> loadConfigFile(Path path) {
        if (!Files.exists(path)) {
            throw new ConfigurationException("Config file not found: " + path);
        }
        try {
            String content = Files.readString(path, StandardCharsets.UTF_8);
            Map<String, String> result = new HashMap<>();
            if (path.toString().toLowerCase().endsWith(".json") || content.trim().startsWith("{")) {
                Map<String, Object> obj = SimpleJson.parseObject(content);
                flattenJson("", obj, result);
            } else {
                Properties props = new Properties();
                props.load(new StringReader(content));
                for (String key : props.stringPropertyNames()) {
                    result.put(key.replace('_', '-'), props.getProperty(key));
                }
            }
            return result;
        } catch (IOException e) {
            throw new ConfigurationException("Failed to read config file: " + path, e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void flattenJson(String prefix, Map<String, Object> obj, Map<String, String> out) {
        for (Map.Entry<String, Object> entry : obj.entrySet()) {
            String key = entry.getKey().replace('_', '-');
            String fullKey = prefix.isEmpty() ? key : prefix + "-" + key;
            Object val = entry.getValue();
            if (val instanceof Map<?, ?> nested) {
                flattenJson("", (Map<String, Object>) nested, out);
            } else if (val instanceof List<?> list) {
                List<String> strs = new ArrayList<>();
                for (Object item : list) strs.add(String.valueOf(item));
                out.put(key, String.join(",", strs));
            } else if (val != null) {
                out.put(key, String.valueOf(val));
                if (!prefix.isEmpty()) {
                    out.put(fullKey, String.valueOf(val));
                }
            }
        }
    }
}
