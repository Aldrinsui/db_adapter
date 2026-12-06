package com.dbbackup;

import com.dbbackup.cli.CliApplication;
import com.dbbackup.compression.CompressionUtil;
import com.dbbackup.config.BackupConfig;
import com.dbbackup.config.BackupType;
import com.dbbackup.config.CompressionType;
import com.dbbackup.config.ConnectionConfig;
import com.dbbackup.config.DatabaseType;
import com.dbbackup.config.NotificationConfig;
import com.dbbackup.config.RestoreConfig;
import com.dbbackup.config.StorageConfig;
import com.dbbackup.config.StorageType;
import com.dbbackup.core.BackupService;
import com.dbbackup.core.CommandExecutor;
import com.dbbackup.core.RestoreService;
import com.dbbackup.core.SqlSelectiveFilter;
import com.dbbackup.core.VerificationService;
import com.dbbackup.db.SqliteAdapter;
import com.dbbackup.delta.BackupManifest;
import com.dbbackup.delta.DeltaEngine;
import com.dbbackup.delta.ManifestStore;
import com.dbbackup.exception.DatabaseConnectionException;
import com.dbbackup.logging.ActivityLogger;
import com.dbbackup.logging.ActivityRecord;
import com.dbbackup.notify.SlackNotifier;
import com.dbbackup.schedule.CronExpression;
import com.dbbackup.storage.AzureBlobStorageProvider;
import com.dbbackup.storage.GcsStorageProvider;
import com.dbbackup.storage.S3StorageProvider;
import com.dbbackup.storage.StoredObject;
import com.dbbackup.util.DurationParser;
import com.dbbackup.util.HashUtil;
import com.dbbackup.util.SimpleJson;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Self-contained unit & integration test suite for the Database Backup Utility.
 */
public final class AllTests {

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        run("SimpleJson round-trip & parsing", AllTests::testSimpleJson);
        run("DurationParser & CronExpression", AllTests::testCronAndDuration);
        run("CompressionUtil GZIP & ZIP", AllTests::testCompression);
        run("DeltaEngine FastCDC incremental & differential", AllTests::testDeltaEngine);
        run("SqlSelectiveFilter MySQL & Postgres COPY", AllTests::testSqlSelectiveFilter);
        run("SQLite end-to-end backup, delta chain, verify & selective restore", AllTests::testSqliteEndToEnd);
        run("S3StorageProvider SigV4 mock server", AllTests::testS3Storage);
        run("GcsStorageProvider JWT & Bearer mock server", AllTests::testGcsStorage);
        run("AzureBlobStorageProvider SharedKey & SAS mock server", AllTests::testAzureStorage);
        run("SlackNotifier webhook & policies", AllTests::testSlackNotifier);
        run("CLI commands, JSON config, logs, list & verify", AllTests::testCliEndToEnd);

        System.out.println("\nALL TESTS PASSED (" + passed + " suites)");
    }

    @FunctionalInterface
    interface TestCase {
        void run() throws Exception;
    }

    private static void run(String name, TestCase tc) throws Exception {
        System.out.print("Running: " + name + " ... ");
        tc.run();
        passed++;
        System.out.println("PASS");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("Assertion failed: " + msg);
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " | expected=" + expected + ", actual=" + actual);
        }
    }

    private static void testSimpleJson() {
        Map<String, Object> input = Map.of(
                "name", "db\"test\nline",
                "count", 42,
                "active", true,
                "tags", List.of("a", "b"));
        String json = SimpleJson.prettyPrint(input);
        Map<String, Object> parsed = SimpleJson.parseObject(json);
        assertEquals("db\"test\nline", parsed.get("name"), "string escape");
        assertEquals(42, SimpleJson.getInt(parsed, "count", -1), "int");
        assertEquals(true, SimpleJson.getBoolean(parsed, "active", false), "boolean");
        assertEquals(2, ((List<?>) parsed.get("tags")).size(), "array");
    }

    private static void testCronAndDuration() {
        assertEquals(Duration.ofMinutes(15), DurationParser.parse("15m"), "15m");
        assertEquals(Duration.ofHours(6), DurationParser.parse("6h"), "6h");
        assertEquals(Duration.ofDays(2), DurationParser.parse("2d"), "2d");

        CronExpression daily = CronExpression.parse("30 2 * * *");
        ZonedDateTime start = ZonedDateTime.of(2026, 5, 10, 1, 0, 0, 0, ZoneOffset.UTC);
        ZonedDateTime next = daily.nextExecutionAfter(start);
        assertEquals(ZonedDateTime.of(2026, 5, 10, 2, 30, 0, 0, ZoneOffset.UTC), next, "same day 02:30");

        ZonedDateTime afterTwoThirty = ZonedDateTime.of(2026, 5, 10, 2, 30, 0, 0, ZoneOffset.UTC);
        assertEquals(ZonedDateTime.of(2026, 5, 11, 2, 30, 0, 0, ZoneOffset.UTC),
                daily.nextExecutionAfter(afterTwoThirty), "next day 02:30");

        CronExpression step = CronExpression.parse("*/15 * * * *");
        assertTrue(step.matches(ZonedDateTime.of(2026, 5, 10, 10, 45, 0, 0, ZoneOffset.UTC)), "cron */15 match");
        assertTrue(!step.matches(ZonedDateTime.of(2026, 5, 10, 10, 10, 0, 0, ZoneOffset.UTC)), "cron */15 non-match");
    }

    private static void testCompression() throws IOException {
        Path tmp = Files.createTempDirectory("comp-test-");
        try {
            Path src = tmp.resolve("data.txt");
            String payload = "Hello DB Backup!\n".repeat(5000);
            Files.writeString(src, payload);

            for (CompressionType type : List.of(CompressionType.GZIP, CompressionType.ZIP, CompressionType.NONE)) {
                Path comp = tmp.resolve("out" + type.getFileExtension());
                Path dec = tmp.resolve("dec-" + type.name() + ".txt");
                CompressionUtil.compress(src, comp, type, "data.txt");
                CompressionUtil.decompress(comp, dec, type);
                assertEquals(HashUtil.sha256Hex(src), HashUtil.sha256Hex(dec), "checksum for " + type);
            }
        } finally {
            deleteDir(tmp);
        }
    }

    private static void testDeltaEngine() throws IOException {
        Path tmp = Files.createTempDirectory("delta-test-");
        try {
            StringBuilder baseBuilder = new StringBuilder();
            for (int i = 0; i < 4000; i++) {
                baseBuilder.append("INSERT INTO items VALUES (").append(i).append(", 'item-").append(i).append("');\n");
            }
            Path v0 = tmp.resolve("v0.sql");
            Files.writeString(v0, baseBuilder.toString());

            // v1: insert a block in the middle + append at the end (tests content-defined chunking resilience)
            String v1Text = baseBuilder.substring(0, baseBuilder.length() / 2)
                    + "INSERT INTO items VALUES (99999, 'middle-insert');\n"
                    + baseBuilder.substring(baseBuilder.length() / 2)
                    + "INSERT INTO items VALUES (100000, 'tail-insert');\n";
            Path v1 = tmp.resolve("v1.sql");
            Files.writeString(v1, v1Text);

            // v2: append another row
            Path v2 = tmp.resolve("v2.sql");
            Files.writeString(v2, v1Text + "INSERT INTO items VALUES (100001, 'v2-insert');\n");

            DeltaEngine engine = new DeltaEngine();
            Path idx0 = tmp.resolve("v0.chunks");
            Path idx1 = tmp.resolve("v1.chunks");
            Path idx2 = tmp.resolve("v2.chunks");
            Path d1 = tmp.resolve("d1.dbdelta");
            Path d2 = tmp.resolve("d2.dbdelta");
            Path diff = tmp.resolve("diff.dbdelta");

            engine.indexFullBackup(v0, idx0);
            DeltaEngine.DeltaStats s1 = engine.createDeltaArchive(v1, idx0, d1, idx1);
            DeltaEngine.DeltaStats s2 = engine.createDeltaArchive(v2, idx1, d2, idx2);
            DeltaEngine.DeltaStats sDiff = engine.createDeltaArchive(v2, idx0, diff, tmp.resolve("v2diff.chunks"));

            assertTrue(s1.changedChunks() < s1.totalChunks(), "CDC delta v1 should reuse unchanged chunks");
            assertTrue(s2.changedChunks() < s2.totalChunks(), "CDC delta v2 should reuse v1 chunks");
            assertTrue(sDiff.changedChunks() < sDiff.totalChunks(), "CDC diff should reuse v0 chunks");

            Path recV1 = tmp.resolve("rec-v1.sql");
            engine.reconstructFromChain(v0, List.of(d1), recV1);
            assertEquals(HashUtil.sha256Hex(v1), HashUtil.sha256Hex(recV1), "reconstructed v1 exact");

            Path recV2 = tmp.resolve("rec-v2.sql");
            engine.reconstructFromChain(v0, List.of(d1, d2), recV2);
            assertEquals(HashUtil.sha256Hex(v2), HashUtil.sha256Hex(recV2), "reconstructed v2 incremental chain exact");

            Path recDiff = tmp.resolve("rec-diff.sql");
            engine.reconstructFromChain(v0, List.of(diff), recDiff);
            assertEquals(HashUtil.sha256Hex(v2), HashUtil.sha256Hex(recDiff), "reconstructed v2 differential exact");
        } finally {
            deleteDir(tmp);
        }
    }

    private static void testSqlSelectiveFilter() throws IOException {
        Path tmp = Files.createTempDirectory("sqlfilter-test-");
        try {
            String dump = """
                    SET client_encoding = 'UTF8';
                    CREATE TABLE public.users (id int, name text);
                    COPY public.users (id, name) FROM stdin;
                    1\tAlice
                    2\tBob
                    \\.
                    CREATE TABLE public.secrets (id int, token text);
                    COPY public.secrets (id, token) FROM stdin;
                    1\txyz
                    \\.
                    INSERT INTO `users` VALUES (3, 'Charlie');
                    INSERT INTO `secrets` VALUES (2, 'abc');
                    """;
            Path src = tmp.resolve("dump.sql");
            Path out = tmp.resolve("filtered.sql");
            Files.writeString(src, dump);

            SqlSelectiveFilter.filterSqlFile(src, out, List.of("users"), true);
            String filtered = Files.readString(out);
            assertTrue(filtered.contains("DROP TABLE IF EXISTS users;"), "drop header");
            assertTrue(filtered.contains("CREATE TABLE public.users"), "users DDL kept");
            assertTrue(filtered.contains("1\tAlice"), "users COPY kept");
            assertTrue(filtered.contains("Charlie"), "users INSERT kept");
            assertTrue(!filtered.contains("secrets"), "secrets excluded");
            assertTrue(!filtered.contains("xyz"), "secrets COPY data excluded");
        } finally {
            deleteDir(tmp);
        }
    }

    private static void testSqliteEndToEnd() throws IOException {
        Path tmp = Files.createTempDirectory("sqlite-e2e-");
        try {
            Path dbPath = tmp.resolve("app.db");
            Path backupDir = tmp.resolve("backups");
            Path logFile = tmp.resolve("logs/test.log");

            // Test missing DB connection failure
            SqliteAdapter adapter = new SqliteAdapter();
            boolean threw = false;
            try {
                adapter.testConnection(ConnectionConfig.builder(DatabaseType.SQLITE).database(dbPath.toString()).build());
            } catch (DatabaseConnectionException expected) {
                threw = true;
            }
            assertTrue(threw, "missing SQLite file should throw DatabaseConnectionException");

            // Initialize SQLite database
            execSqlite(dbPath, """
                    CREATE TABLE users (id INTEGER PRIMARY KEY, name TEXT);
                    CREATE TABLE orders (id INTEGER PRIMARY KEY, user_id INTEGER, total REAL);
                    CREATE TABLE settings (k TEXT PRIMARY KEY, v TEXT);
                    INSERT INTO users VALUES (1, 'Alice'), (2, 'Bob');
                    INSERT INTO orders VALUES (10, 1, 99.50);
                    INSERT INTO settings VALUES ('theme', 'dark');
                    """);

            ConnectionConfig conn = ConnectionConfig.builder(DatabaseType.SQLITE).database(dbPath.toString()).build();
            StorageConfig storage = StorageConfig.builder().storageType(StorageType.LOCAL).localDirectory(backupDir).build();
            NotificationConfig noNotify = new NotificationConfig(null, NotificationConfig.NotifyPolicy.ALWAYS);
            ActivityLogger logger = new ActivityLogger(logFile, false);
            BackupService backupSvc = new BackupService();

            // 1. FULL backup
            BackupConfig fullCfg = new BackupConfig(conn, BackupType.FULL, CompressionType.GZIP,
                    storage, noNotify, logFile, backupDir, null, List.of(), true, 0);
            BackupManifest fullM = backupSvc.execute(fullCfg, logger).manifest();
            assertEquals(BackupType.FULL, fullM.getBackupType(), "full type");

            // 2. Modify DB -> INCREMENTAL #1 (ZIP)
            execSqlite(dbPath, "INSERT INTO orders VALUES (11, 2, 42.00);");
            BackupConfig inc1Cfg = new BackupConfig(conn, BackupType.INCREMENTAL, CompressionType.ZIP,
                    storage, noNotify, logFile, backupDir, null, List.of(), true, 0);
            BackupManifest inc1M = backupSvc.execute(inc1Cfg, logger).manifest();
            assertEquals(BackupType.INCREMENTAL, inc1M.getBackupType(), "inc1 type");
            assertEquals(fullM.getBackupId(), inc1M.getParentBackupId(), "inc1 parent");

            // 3. Modify DB -> INCREMENTAL #2 (GZIP)
            execSqlite(dbPath, "INSERT INTO users VALUES (3, 'Charlie');");
            BackupConfig inc2Cfg = new BackupConfig(conn, BackupType.INCREMENTAL, CompressionType.GZIP,
                    storage, noNotify, logFile, backupDir, null, List.of(), true, 0);
            BackupManifest inc2M = backupSvc.execute(inc2Cfg, logger).manifest();
            assertEquals(inc1M.getBackupId(), inc2M.getParentBackupId(), "inc2 parent");

            // 4. Modify DB -> DIFFERENTIAL (GZIP)
            execSqlite(dbPath, "UPDATE users SET name='Alice-Updated' WHERE id=1;");
            BackupConfig diffCfg = new BackupConfig(conn, BackupType.DIFFERENTIAL, CompressionType.GZIP,
                    storage, noNotify, logFile, backupDir, null, List.of(), true, 0);
            BackupManifest diffM = backupSvc.execute(diffCfg, logger).manifest();
            assertEquals(fullM.getBackupId(), diffM.getParentBackupId(), "diff parent is FULL");

            // Verify chains
            VerificationService verifySvc = new VerificationService();
            VerificationService.VerificationReport rInc2 = verifySvc.verifyBackupChain(inc2M.getBackupId(), storage, backupDir);
            assertEquals(3, rInc2.chainLength(), "inc2 chain length");
            assertTrue(rInc2.valid(), "inc2 verify");

            VerificationService.VerificationReport rDiff = verifySvc.verifyBackupChain(diffM.getBackupId(), storage, backupDir);
            assertEquals(2, rDiff.chainLength(), "diff chain length");
            assertTrue(rDiff.valid(), "diff verify");

            // Full restore of INCREMENTAL #2 to a new DB file
            Path restoredInc2Db = tmp.resolve("restored-inc2.db");
            RestoreService restoreSvc = new RestoreService();
            RestoreConfig restoreInc2 = new RestoreConfig(
                    ConnectionConfig.builder(DatabaseType.SQLITE).database(restoredInc2Db.toString()).build(),
                    inc2M.getBackupId(), storage, noNotify, logFile, backupDir, List.of(), false, true);
            restoreSvc.execute(restoreInc2, logger);
            String usersOut = querySqlite(restoredInc2Db, "SELECT id || ':' || name FROM users ORDER BY id;");
            assertTrue(usersOut.contains("1:Alice") && usersOut.contains("3:Charlie") && !usersOut.contains("Alice-Updated"),
                    "inc2 users state");
            String ordersOut = querySqlite(restoredInc2Db, "SELECT count(*) FROM orders;");
            assertEquals("2", ordersOut.trim(), "inc2 orders count");

            // Selective table restore from DIFFERENTIAL into a DB that already has customized 'settings'
            Path selectiveTargetDb = tmp.resolve("selective.db");
            execSqlite(selectiveTargetDb, """
                    CREATE TABLE users (id INTEGER PRIMARY KEY, name TEXT);
                    INSERT INTO users VALUES (99, 'StaleUser');
                    CREATE TABLE settings (k TEXT PRIMARY KEY, v TEXT);
                    INSERT INTO settings VALUES ('theme', 'keep-me-untouched');
                    """);
            RestoreConfig selectiveCfg = new RestoreConfig(
                    ConnectionConfig.builder(DatabaseType.SQLITE).database(selectiveTargetDb.toString()).build(),
                    diffM.getBackupId(), storage, noNotify, logFile, backupDir, List.of("users"), true, false);
            restoreSvc.execute(selectiveCfg, logger);

            String selUsers = querySqlite(selectiveTargetDb, "SELECT name FROM users WHERE id=1;");
            assertEquals("Alice-Updated", selUsers.trim(), "selective restored user");
            String staleCount = querySqlite(selectiveTargetDb, "SELECT count(*) FROM users WHERE id=99;");
            assertEquals("0", staleCount.trim(), "stale user replaced");
            String keptSetting = querySqlite(selectiveTargetDb, "SELECT v FROM settings WHERE k='theme';");
            assertEquals("keep-me-untouched", keptSetting.trim(), "unselected settings table untouched");
        } finally {
            deleteDir(tmp);
        }
    }

    private static void testS3Storage() throws Exception {
        Map<String, byte[]> store = new ConcurrentHashMap<>();
        AtomicReference<String> lastAuth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String query = ex.getRequestURI().getQuery();
            if ("PUT".equals(method)) {
                byte[] body = ex.getRequestBody().readAllBytes();
                store.put(path, body);
                ex.sendResponseHeaders(200, -1);
            } else if ("GET".equals(method) && query != null && query.contains("list-type=2")) {
                StringBuilder xml = new StringBuilder("<ListBucketResult>");
                for (Map.Entry<String, byte[]> e : store.entrySet()) {
                    String key = e.getKey().replaceFirst("^/mybucket/", "");
                    xml.append("<Contents><Key>").append(key).append("</Key><Size>")
                            .append(e.getValue().length).append("</Size><LastModified>2026-12-03T10:00:00Z</LastModified></Contents>");
                }
                xml.append("</ListBucketResult>");
                byte[] bytes = xml.toString().getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
            } else if ("GET".equals(method)) {
                byte[] data = store.get(path);
                if (data == null) { ex.sendResponseHeaders(404, -1); }
                else {
                    ex.sendResponseHeaders(200, data.length);
                    try (OutputStream os = ex.getResponseBody()) { os.write(data); }
                }
            } else if ("HEAD".equals(method)) {
                ex.sendResponseHeaders(store.containsKey(path) ? 200 : 404, -1);
            } else if ("DELETE".equals(method)) {
                store.remove(path);
                ex.sendResponseHeaders(204, -1);
            }
            ex.close();
        });
        server.start();
        Path tmp = Files.createTempDirectory("s3-test-");
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
            StorageConfig cfg = StorageConfig.builder()
                    .storageType(StorageType.S3)
                    .s3Bucket("mybucket")
                    .s3Region("us-east-1")
                    .s3Prefix("db")
                    .s3Endpoint(endpoint)
                    .awsAccessKey("AKIAIOSFODNN7EXAMPLE")
                    .awsSecretKey("wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY")
                    .build();
            S3StorageProvider s3 = new S3StorageProvider(cfg);

            Path src = tmp.resolve("backup.gz");
            Files.writeString(src, "s3-payload-content");
            String loc = s3.upload(src, "backup.gz");
            assertEquals("s3://mybucket/db/backup.gz", loc, "s3 URI");
            assertTrue(lastAuth.get().startsWith("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/"), "SigV4 header");
            assertTrue(s3.exists(loc), "exists in s3");

            List<StoredObject> listed = s3.list(null);
            assertEquals(1, listed.size(), "list count");
            assertEquals("db/backup.gz", listed.get(0).key(), "listed key");

            Path dl = tmp.resolve("downloaded.gz");
            s3.download(loc, dl);
            assertEquals("s3-payload-content", Files.readString(dl), "downloaded content");

            s3.delete(loc);
            assertTrue(!s3.exists(loc), "deleted from s3");
        } finally {
            server.stop(0);
            deleteDir(tmp);
        }
    }

    private static void testGcsStorage() throws Exception {
        Map<String, byte[]> store = new ConcurrentHashMap<>();
        AtomicReference<String> lastAuth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", ex -> {
            byte[] resp = "{\"access_token\":\"mock-oauth-token\",\"expires_in\":3600}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, resp.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
            ex.close();
        });
        server.createContext("/", ex -> {
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String query = ex.getRequestURI().getQuery();
            if ("POST".equals(method) && path.startsWith("/upload/storage/v1/b/gcs-bkt/o")) {
                String name = query.replaceAll(".*name=([^&]+).*", "$1");
                store.put(name, ex.getRequestBody().readAllBytes());
                byte[] resp = ("{\"name\":\"" + name + "\"}").getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, resp.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
            } else if ("GET".equals(method) && path.equals("/storage/v1/b/gcs-bkt/o")) {
                String json = "{\"items\":[{\"name\":\"daily/a.gz\",\"size\":\"11\",\"updated\":\"2026-12-03T10:00:00Z\"}]}";
                byte[] resp = json.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, resp.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
            } else if ("GET".equals(method) && path.startsWith("/storage/v1/b/gcs-bkt/o/")) {
                String name = path.substring("/storage/v1/b/gcs-bkt/o/".length());
                byte[] data = store.get(name);
                if (data == null) ex.sendResponseHeaders(404, -1);
                else {
                    ex.sendResponseHeaders(200, data.length);
                    try (OutputStream os = ex.getResponseBody()) { os.write(data); }
                }
            } else if ("DELETE".equals(method)) {
                String name = path.substring("/storage/v1/b/gcs-bkt/o/".length());
                store.remove(name);
                ex.sendResponseHeaders(204, -1);
            }
            ex.close();
        });
        server.start();
        Path tmp = Files.createTempDirectory("gcs-test-");
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
            // Generate ephemeral RSA service-account JSON to test JWT signing & OAuth2 exchange
            KeyPair kp = KeyPairGenerator.getInstance("RSA").generateKeyPair();
            String pkPem = "-----BEGIN PRIVATE KEY-----\n"
                    + Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded())
                    + "\n-----END PRIVATE KEY-----";
            Path saFile = tmp.resolve("sa.json");
            Files.writeString(saFile, SimpleJson.stringify(Map.of(
                    "client_email", "backup@test-proj.iam.gserviceaccount.com",
                    "private_key", pkPem,
                    "token_uri", endpoint + "/token")));

            StorageConfig cfg = StorageConfig.builder()
                    .storageType(StorageType.GCS)
                    .gcsBucket("gcs-bkt")
                    .gcsPrefix("daily")
                    .gcsEndpoint(endpoint)
                    .gcsCredentialsFile(saFile.toString())
                    .build();
            GcsStorageProvider gcs = new GcsStorageProvider(cfg);

            Path src = tmp.resolve("a.gz");
            Files.writeString(src, "gcs-content");
            String loc = gcs.upload(src, "a.gz");
            assertEquals("gs://gcs-bkt/daily/a.gz", loc, "gcs URI");
            assertEquals("Bearer mock-oauth-token", lastAuth.get(), "Bearer OAuth token from JWT");

            Path dl = tmp.resolve("dl.gz");
            gcs.download(loc, dl);
            assertEquals("gcs-content", Files.readString(dl), "gcs download");
            assertEquals(1, gcs.list(null).size(), "gcs list");
            gcs.delete(loc);
            assertTrue(!gcs.exists(loc), "gcs deleted");
        } finally {
            server.stop(0);
            deleteDir(tmp);
        }
    }

    private static void testAzureStorage() throws Exception {
        Map<String, byte[]> store = new ConcurrentHashMap<>();
        AtomicReference<String> lastAuth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();
            String query = ex.getRequestURI().getQuery();
            if ("PUT".equals(method)) {
                store.put(path, ex.getRequestBody().readAllBytes());
                ex.sendResponseHeaders(201, -1);
            } else if ("GET".equals(method) && query != null && query.contains("comp=list")) {
                String xml = "<EnumerationResults><Blobs><Blob><Name>az/b.gz</Name><Properties>"
                        + "<Content-Length>13</Content-Length>"
                        + "<Last-Modified>Thu, 03 Dec 2026 10:00:00 GMT</Last-Modified>"
                        + "</Properties></Blob></Blobs></EnumerationResults>";
                byte[] resp = xml.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, resp.length);
                try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
            } else if ("GET".equals(method)) {
                byte[] data = store.get(path);
                if (data == null) ex.sendResponseHeaders(404, -1);
                else {
                    ex.sendResponseHeaders(200, data.length);
                    try (OutputStream os = ex.getResponseBody()) { os.write(data); }
                }
            } else if ("HEAD".equals(method)) {
                ex.sendResponseHeaders(store.containsKey(path) ? 200 : 404, -1);
            } else if ("DELETE".equals(method)) {
                store.remove(path);
                ex.sendResponseHeaders(202, -1);
            }
            ex.close();
        });
        server.start();
        Path tmp = Files.createTempDirectory("azure-test-");
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
            String fakeKey = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
            StorageConfig cfg = StorageConfig.builder()
                    .storageType(StorageType.AZURE)
                    .azureContainer("mycontainer")
                    .azureAccount("myaccount")
                    .azureKey(fakeKey)
                    .azurePrefix("az")
                    .azureEndpoint(endpoint)
                    .build();
            AzureBlobStorageProvider azure = new AzureBlobStorageProvider(cfg);

            Path src = tmp.resolve("b.gz");
            Files.writeString(src, "azure-content");
            String loc = azure.upload(src, "b.gz");
            assertEquals("az://mycontainer/az/b.gz", loc, "azure URI");
            assertTrue(lastAuth.get().startsWith("SharedKey myaccount:"), "SharedKey auth header");

            Path dl = tmp.resolve("dl.gz");
            azure.download(loc, dl);
            assertEquals("azure-content", Files.readString(dl), "azure download");
            assertEquals(1, azure.list(null).size(), "azure list");
            azure.delete(loc);
            assertTrue(!azure.exists(loc), "azure deleted");
        } finally {
            server.stop(0);
            deleteDir(tmp);
        }
    }

    private static void testSlackNotifier() throws Exception {
        AtomicInteger hits = new AtomicInteger(0);
        AtomicReference<String> lastBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", ex -> {
            hits.incrementAndGet();
            lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] ok = "ok".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(ok); }
            ex.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";
            SlackNotifier notifier = new SlackNotifier();
            ActivityRecord successRec = new ActivityRecord(
                    "op-1", "BACKUP", "sqlite", "app.db", "full", "local", "/tmp/b.gz",
                    Instant.now().minusSeconds(2), Instant.now(), 2000, "SUCCESS", 4096, null, "ok");
            ActivityRecord failRec = new ActivityRecord(
                    "op-2", "BACKUP", "mysql", "prod", "full", "s3", null,
                    Instant.now().minusSeconds(1), Instant.now(), 1000, "FAILED", 0, "Access denied", null);

            assertTrue(notifier.notifyIfConfigured(
                    new NotificationConfig(url, NotificationConfig.NotifyPolicy.ALWAYS), successRec, null), "slack always");
            assertEquals(1, hits.get(), "1 hit");
            assertTrue(lastBody.get().contains("SUCCESS"), "payload contains SUCCESS");

            assertTrue(!notifier.notifyIfConfigured(
                    new NotificationConfig(url, NotificationConfig.NotifyPolicy.FAILURE), successRec, null), "skip success on failure policy");
            assertEquals(1, hits.get(), "still 1 hit");

            assertTrue(notifier.notifyIfConfigured(
                    new NotificationConfig(url, NotificationConfig.NotifyPolicy.FAILURE), failRec, null), "notify on failure");
            assertEquals(2, hits.get(), "2 hits");
            assertTrue(lastBody.get().contains("Access denied"), "payload contains error");
        } finally {
            server.stop(0);
        }
    }

    private static void testCliEndToEnd() throws Exception {
        Path tmp = Files.createTempDirectory("cli-e2e-");
        try {
            Path dbPath = tmp.resolve("cli.db");
            execSqlite(dbPath, "CREATE TABLE t (id INT); INSERT INTO t VALUES (1);");

            Path backupDir = tmp.resolve("backups");
            Path logFile = tmp.resolve("logs/db-backup.log");
            Path cfgFile = tmp.resolve("cfg.json");
            Files.writeString(cfgFile, SimpleJson.prettyPrint(Map.of(
                    "db-type", "sqlite",
                    "database", dbPath.toString(),
                    "output-dir", backupDir.toString(),
                    "log-file", logFile.toString(),
                    "compression", "gzip")));

            CliApplication cli = new CliApplication();
            assertEquals(0, cli.run(new String[]{"test-connection", "-c", cfgFile.toString()}), "cli test-connection");
            assertEquals(0, cli.run(new String[]{"backup", "-c", cfgFile.toString(), "--verify"}), "cli backup");
            assertEquals(0, cli.run(new String[]{"list", "-o", backupDir.toString()}), "cli list");
            assertEquals(0, cli.run(new String[]{"logs", "--log-file", logFile.toString()}), "cli logs");

            ManifestStore store = new ManifestStore(backupDir);
            List<BackupManifest> all = store.loadAll();
            assertEquals(1, all.size(), "one manifest");
            assertEquals(0, cli.run(new String[]{"verify", "-b", all.get(0).getBackupId(), "-o", backupDir.toString()}), "cli verify");

            ActivityLogger logger = new ActivityLogger(logFile, false);
            assertEquals(2, logger.readRecentRecords(10).size(), "2 logged activity records (test + backup)");
        } finally {
            deleteDir(tmp);
        }
    }

    private static void execSqlite(Path dbPath, String sql) throws IOException {
        Path sqlFile = Files.createTempFile("sqlite-exec-", ".sql");
        try {
            Files.writeString(sqlFile, sql, StandardCharsets.UTF_8);
            CommandExecutor.CommandResult res = CommandExecutor.execute(
                    List.of("sqlite3", dbPath.toAbsolutePath().toString()),
                    Map.of(), sqlFile, null, 30);
            if (res.exitCode() != 0) {
                throw new IOException("sqlite3 failed: " + res.stderr());
            }
        } finally {
            Files.deleteIfExists(sqlFile);
        }
    }

    private static String querySqlite(Path dbPath, String sql) {
        CommandExecutor.CommandResult res = CommandExecutor.execute(
                List.of("sqlite3", dbPath.toAbsolutePath().toString(), sql),
                Map.of(), null, null, 30);
        if (res.exitCode() != 0) {
            throw new AssertionError("sqlite3 query failed: " + res.stderr());
        }
        return res.stdout();
    }

    private static void deleteDir(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (var s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }
}
