package com.dbbackup.cli;

/**
 * Prints clear CLI help, command summaries, flags, and usage examples.
 */
public final class HelpPrinter {
    private HelpPrinter() {}

    public static void printGeneralHelp() {
        System.out.println("""
                db-backup (Java Database Backup & Restore Utility) v1.0.0

                USAGE:
                  db-backup <command> [options]

                COMMANDS:
                  test-connection    Validate DBMS connectivity and credentials
                  backup             Create a full, incremental, or differential database backup
                  restore            Restore a full, incremental, or differential backup (full or selective)
                  schedule           Run automatic recurring backups via cron expression or fixed interval
                  list               List backups from manifest catalog or storage backend
                  verify             Verify backup archive integrity and full delta-chain reconstruction
                  logs               Inspect recent backup & restore activity logs
                  version            Print utility version
                  help               Show this help or help for a specific command

                SUPPORTED DBMS:
                  mysql, postgresql (postgres/pg), mongodb (mongo), sqlite

                COMMON OPTIONS:
                  -t, --db-type <type>        DBMS type: mysql | postgresql | mongodb | sqlite
                  -h, --host <host>           Database host (default: localhost)
                  -P, --port <port>           Database port (defaults: 3306 / 5432 / 27017)
                  -u, --username <user>       Database username
                  -p, --password <pass>       Database password (or env DB_PASSWORD / --prompt-password)
                  -d, --database <name|path>  Database name or SQLite file path
                      --uri <uri>             MongoDB connection URI
                      --ssl                   Enable SSL/TLS connection
                  -c, --config <file>         Load defaults from JSON or .properties config file
                      --log-file <path>       Log file path (default: logs/db-backup.log)
                      --json                  Output machine-readable JSON
                  -v, --verbose               Print detailed progress logs

                EXAMPLES:
                  # 1. Test PostgreSQL connectivity
                  db-backup test-connection -t postgresql -h localhost -u postgres -d appdb

                  # 2. Full compressed MySQL backup to local storage with Slack notification
                  db-backup backup -t mysql -u root -d shop --backup-type full --compression gzip \\
                    -o ./backups --slack-webhook https://hooks.slack.com/services/...

                  # 3. Incremental SQLite backup uploaded to AWS S3
                  db-backup backup -t sqlite -d ./app.db --backup-type incremental \\
                    --storage s3 --s3-bucket my-db-backups --s3-region us-east-1

                  # 4. Selective table restore from an incremental/differential backup
                  db-backup restore -t postgresql -d appdb -b 20261203T112000Z-a1b2c3 \\
                    --tables users,orders --drop-existing

                  # 5. Scheduled daily backup at 02:00 AM via cron
                  db-backup schedule -c ./backup-config.json --cron "0 2 * * *" --retain 14

                Run 'db-backup help <command>' for command-specific options.
                """);
    }

    public static void printCommandHelp(String cmd) {
        switch (cmd == null ? "" : cmd.toLowerCase()) {
            case "backup" -> System.out.println("""
                    USAGE: db-backup backup [options]

                    BACKUP OPTIONS:
                      --backup-type <type>     full | incremental | differential (default: full)
                      --compression <fmt>      gzip | zip | none (default: gzip)
                      --storage <backend>      local | s3 | gcs | azure (default: local)
                      -o, --output-dir <dir>   Local backup directory (default: backups)
                      --manifest-dir <dir>     Local manifest & chunk-index directory (default: output-dir)
                      --name <prefix>          Custom backup filename prefix
                      --tables <t1,t2>         Limit snapshot to specific tables (SQL) or single collection (Mongo)
                      --verify                 Verify archive SHA-256 after creation
                      --retain <N>             Keep latest N backups (protects active incremental/diff base chains)
                      --keep-local             When uploading to cloud storage, also retain a copy locally

                    CLOUD STORAGE OPTIONS:
                      AWS S3:      --s3-bucket, --s3-region, --s3-prefix, --s3-endpoint, --aws-access-key, --aws-secret-key
                      Google GCS:  --gcs-bucket, --gcs-prefix, --gcs-endpoint, --gcs-credentials, --gcs-token
                      Azure Blob:  --azure-container, --azure-account, --azure-key, --azure-sas-token, --azure-prefix, --azure-endpoint

                    NOTIFICATIONS:
                      --slack-webhook <url>    Slack Incoming Webhook URL (or env SLACK_WEBHOOK_URL)
                      --notify-on <policy>     always | success | failure (default: always)
                    """);
            case "restore" -> System.out.println("""
                    USAGE: db-backup restore -b <backup-id-or-file> [options]

                    RESTORE OPTIONS:
                      -b, --backup <target>    Backup ID from manifest, local file path, or cloud object key
                      --tables <t1,t2>         Selective restore of specific SQL tables
                      --collections <c1,c2>    Selective restore of specific MongoDB collections
                      --drop-existing          Drop existing target tables/collections before restoring
                      --create-db              Create target database/file if it does not yet exist
                      --storage <backend>      local | s3 | gcs | azure (default: local)
                      -o, --output-dir <dir>   Local backup directory (default: backups)
                      --manifest-dir <dir>     Manifest directory for incremental/differential chains
                    """);
            case "schedule" -> System.out.println("""
                    USAGE: db-backup schedule (--cron "<expr>" | --every <duration>) [backup options]

                    SCHEDULE OPTIONS:
                      --cron "<expr>"          5-field cron expression (e.g. "0 2 * * *", "*/30 * * * *", "@daily")
                      --every <duration>       Fixed interval (e.g. 30s, 15m, 6h, 1d)
                      --run-now                Execute one backup immediately on startup
                      --full-every <N>         Force a FULL backup every N runs when using incremental/differential
                    """);
            case "test-connection" -> System.out.println("""
                    USAGE: db-backup test-connection -t <db-type> [connection options]

                    Validates client tool availability, network connectivity, credentials, and target database health.
                    """);
            case "list" -> System.out.println("""
                    USAGE: db-backup list [--storage local|s3|gcs|azure] [--output-dir backups] [--json]

                    Lists tracked backups from the manifest store and objects in the selected storage backend.
                    """);
            case "verify" -> System.out.println("""
                    USAGE: db-backup verify -b <backup-id> [--storage ...] [--output-dir backups]

                    Downloads (if remote), verifies archive SHA-256, reconstructs full/incremental/differential
                    chains, and validates reconstructed snapshot SHA-256 against the manifest.
                    """);
            case "logs" -> System.out.println("""
                    USAGE: db-backup logs [--log-file logs/db-backup.log] [--limit 20] [--json]

                    Displays recent backup, restore, verify, and connection-test activity records.
                    """);
            default -> printGeneralHelp();
        }
    }
}
