# Database Backup Utility (Java CLI)

A cross-platform (Windows, Linux, macOS) command-line utility written in Java 17+ for backing up, verifying, scheduling, and restoring **MySQL / MariaDB**, **PostgreSQL**, **MongoDB**, and **SQLite** databases.

Built with zero external JAR dependencies using the Java standard library (`java.net.http.HttpClient`, `javax.crypto`, `java.util.zip`, `java.util.concurrent`, `ProcessBuilder`) alongside native DBMS client utilities (`mysqldump`/`mysql`, `pg_dump`/`pg_restore`/`psql`, `mongodump`/`mongorestore`/`mongosh`, `sqlite3`).

## Features

- **Multiple DBMS Support**: MySQL/MariaDB, PostgreSQL, MongoDB, and SQLite.
- **Pre-flight Connection Testing**: `test-connection` command and automatic validation before backups/restores, passing passwords via secure environment variables (`MYSQL_PWD`, `PGPASSWORD`, `DB_PASSWORD`, or interactive `--prompt-password`).
- **Full, Incremental & Differential Backups**:
  - **Full** backups produce standard native dumps/snapshots compressed with GZIP or ZIP.
  - **Incremental** and **Differential** backups use a streaming **FastCDC (Content-Defined Chunking)** delta engine (`O(maxChunkSize)` memory) that deduplicates unchanged blocks/pages against the parent or base full backup, tracked in `.db-backup-manifests.json`.
- **Compression**: Streaming `gzip`, `zip`, or `none`.
- **Local & Cloud Storage**:
  - **Local filesystem** (`--storage local`)
  - **AWS S3** & S3-compatible stores (`--storage s3`, full AWS Signature V4 REST client)
  - **Google Cloud Storage** (`--storage gcs`, OAuth2 Bearer token or Service Account JSON RS256 JWT exchange)
  - **Azure Blob Storage** (`--storage azure`, SharedKey HMAC-SHA256 or SAS token)
- **Restore & Selective Restore**:
  - Automatically resolves and verifies full, incremental, and differential chains before applying.
  - Selective table restoration (`--tables t1,t2`) for MySQL, PostgreSQL (`pg_restore -t` or streaming SQL filter), and SQLite, and selective collection restoration (`--collections c1,c2`) for MongoDB (`--nsInclude`).
- **Automatic Scheduling**: Built-in `schedule` daemon supporting 5-field cron expressions (`--cron "0 2 * * *"`, `@daily`, etc.) and fixed intervals (`--every 6h`), overlap protection, periodic full compaction (`--full-every`), and retention pruning (`--retain N`).
- **Activity Logging & Slack Notifications**: Logs start time, end time, status, duration, sizes, and errors to both text logs and `history.jsonl`, with optional Slack Incoming Webhook alerts (`--slack-webhook`).

## Prerequisites

- **Java 17+** (`java`, `javac`, `jar`) — or Maven (`mvn`)
- Client CLI tools for the DBMS you back up/restore:
  - MySQL / MariaDB: `mysql`, `mysqldump`
  - PostgreSQL: `psql`, `pg_dump`, `pg_restore`
  - MongoDB: `mongosh` (or `mongo`), `mongodump`, `mongorestore`
  - SQLite: `sqlite3`

## Build & Run

Using the included build script (works without Maven):

```bash
./build.sh
./db-backup help
```

On Windows:

```bat
db-backup.bat help
```

Or with Maven:

```bash
mvn package
java -jar target/db-backup-utility-1.0.0.jar help
```

## Usage Examples

### 1. Test Database Connection

```bash
./db-backup test-connection -t postgresql -h localhost -P 5432 -u postgres -d appdb
./db-backup test-connection -t sqlite -d ./app.db
```

### 2. Full, Incremental, and Differential Backups

```bash
# Full GZIP backup of MySQL to local directory
./db-backup backup -t mysql -h localhost -u root -d shop \
  --backup-type full --compression gzip -o ./backups

# Incremental SQLite backup uploaded to AWS S3 with Slack alert
./db-backup backup -t sqlite -d ./app.db \
  --backup-type incremental --storage s3 --s3-bucket my-backups --s3-region us-east-1 \
  --slack-webhook https://hooks.slack.com/services/T000/B000/XXXX

# Differential PostgreSQL backup to Google Cloud Storage
./db-backup backup -t postgresql -u postgres -d appdb \
  --backup-type differential --storage gcs --gcs-bucket my-gcs-backups \
  --gcs-credentials ./service-account.json

# Full MongoDB backup to Azure Blob Storage
./db-backup backup -t mongodb --uri "mongodb://localhost:27017" -d analytics \
  --storage azure --azure-container db-backups --azure-account myacct --azure-key "$AZURE_KEY"
```

### 3. Verify, List, and Inspect Logs

```bash
./db-backup list -o ./backups
./db-backup verify -b 20261203T112000Z-a1b2c3 -o ./backups
./db-backup logs --log-file ./logs/db-backup.log --limit 20
```

### 4. Restore (Full & Selective)

```bash
# Full restore from an incremental or differential backup ID
./db-backup restore -t sqlite -d ./restored.db -b 20261203T112500Z-d4e5f6 --create-db

# Selective table restore in PostgreSQL or MySQL
./db-backup restore -t postgresql -u postgres -d appdb -b 20261203T112500Z-d4e5f6 \
  --tables users,orders --drop-existing

# Selective collection restore in MongoDB
./db-backup restore -t mongodb -d analytics -b 20261203T112500Z-d4e5f6 \
  --collections events,sessions --drop-existing
```

### 5. Automated Scheduling

```bash
# Run daily at 02:00 AM using a JSON config profile, forcing a full backup every 7 runs and retaining 14 backups
./db-backup schedule -c ./examples/backup-config.json --cron "0 2 * * *" --full-every 7 --retain 14

# Run every 6 hours with immediate initial backup
./db-backup schedule -t sqlite -d ./app.db --backup-type incremental --every 6h --run-now
```

## Running Tests

```bash
./test.sh
```
# db_adapter
