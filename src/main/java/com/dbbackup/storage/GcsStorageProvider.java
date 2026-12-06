package com.dbbackup.storage;

import com.dbbackup.config.StorageConfig;
import com.dbbackup.config.StorageType;
import com.dbbackup.exception.StorageException;
import com.dbbackup.util.SimpleJson;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Google Cloud Storage (GCS) provider using the GCS JSON API over HttpClient.
 * Supports OAuth2 access tokens, Service Account JSON (RS256 JWT exchange),
 * and custom GCS-compatible endpoints.
 */
public final class GcsStorageProvider implements StorageProvider {
    private static final String DEFAULT_ENDPOINT = "https://storage.googleapis.com";
    private static final String GCS_SCOPE = "https://www.googleapis.com/auth/devstorage.read_write";

    private final String bucket;
    private final String prefix;
    private final String endpoint;
    private final String credentialsFile;
    private final String staticAccessToken;
    private final HttpClient httpClient;

    private String cachedToken;
    private Instant tokenExpiry = Instant.EPOCH;

    public GcsStorageProvider(StorageConfig config) {
        if (config.getGcsBucket() == null || config.getGcsBucket().isBlank()) {
            throw new StorageException("GCS bucket (--gcs-bucket) is required");
        }
        this.bucket = config.getGcsBucket().trim();
        this.prefix = config.getGcsPrefix();
        String ep = config.getGcsEndpoint();
        if (ep == null || ep.isBlank()) {
            ep = DEFAULT_ENDPOINT;
        }
        this.endpoint = ep.endsWith("/") ? ep.substring(0, ep.length() - 1) : ep;
        this.credentialsFile = firstNonBlank(config.getGcsCredentialsFile(), System.getenv("GOOGLE_APPLICATION_CREDENTIALS"));
        this.staticAccessToken = firstNonBlank(config.getGcsAccessToken(), System.getenv("GCS_ACCESS_TOKEN"));
        if (DEFAULT_ENDPOINT.equals(this.endpoint) && this.credentialsFile == null && this.staticAccessToken == null) {
            throw new StorageException(
                    "GCS credentials missing. Provide --gcs-credentials, --gcs-token, GOOGLE_APPLICATION_CREDENTIALS, or GCS_ACCESS_TOKEN.");
        }
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    @Override
    public StorageType getType() {
        return StorageType.GCS;
    }

    @Override
    public String upload(Path localFile, String objectName) throws IOException {
        String key = buildKey(objectName);
        URI uri = URI.create(endpoint + "/upload/storage/v1/b/" + urlEncode(bucket)
                + "/o?uploadType=media&name=" + urlEncode(key));
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMinutes(30))
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofFile(localFile));
        applyAuth(req);

        HttpResponse<String> resp = send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("GCS upload failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
        return "gs://" + bucket + "/" + key;
    }

    @Override
    public void download(String locationOrKey, Path destination) throws IOException {
        String key = extractKey(locationOrKey);
        URI uri = URI.create(endpoint + "/storage/v1/b/" + urlEncode(bucket)
                + "/o/" + urlEncode(key) + "?alt=media");
        if (destination.getParent() != null) {
            Files.createDirectories(destination.getParent());
        }
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMinutes(30))
                .GET();
        applyAuth(req);

        HttpResponse<Path> resp = send(req.build(), HttpResponse.BodyHandlers.ofFile(destination));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            Files.deleteIfExists(destination);
            throw new StorageException("GCS download failed (HTTP " + resp.statusCode() + ") for object: " + key);
        }
    }

    @Override
    public List<StoredObject> list(String prefixFilter) throws IOException {
        String effectivePrefix = prefix;
        if (prefixFilter != null && !prefixFilter.isBlank()) {
            effectivePrefix = prefix.isEmpty() ? prefixFilter : prefix + "/" + prefixFilter;
        }
        String url = endpoint + "/storage/v1/b/" + urlEncode(bucket) + "/o";
        if (!effectivePrefix.isEmpty()) {
            url += "?prefix=" + urlEncode(effectivePrefix);
        }
        HttpRequest.Builder req = HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofSeconds(30)).GET();
        applyAuth(req);

        HttpResponse<String> resp = send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("GCS list failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }

        Map<String, Object> root = SimpleJson.parseObject(resp.body());
        Object rawItems = root.get("items");
        List<StoredObject> results = new ArrayList<>();
        if (rawItems instanceof List<?> items) {
            for (Object item : items) {
                if (item instanceof Map<?, ?> rawMap) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) rawMap;
                    String name = SimpleJson.getString(m, "name", "");
                    long size = SimpleJson.getLong(m, "size", 0L);
                    String updated = SimpleJson.getString(m, "updated", null);
                    Instant ts = updated != null ? Instant.parse(updated) : Instant.EPOCH;
                    results.add(new StoredObject(name, size, ts));
                }
            }
        }
        results.sort(Comparator.comparing(StoredObject::lastModified).reversed());
        return results;
    }

    @Override
    public boolean exists(String locationOrKey) throws IOException {
        String key = extractKey(locationOrKey);
        URI uri = URI.create(endpoint + "/storage/v1/b/" + urlEncode(bucket) + "/o/" + urlEncode(key));
        HttpRequest.Builder req = HttpRequest.newBuilder().uri(uri).timeout(Duration.ofSeconds(15)).GET();
        applyAuth(req);
        HttpResponse<Void> resp = send(req.build(), HttpResponse.BodyHandlers.discarding());
        return resp.statusCode() >= 200 && resp.statusCode() < 300;
    }

    @Override
    public void delete(String locationOrKey) throws IOException {
        String key = extractKey(locationOrKey);
        URI uri = URI.create(endpoint + "/storage/v1/b/" + urlEncode(bucket) + "/o/" + urlEncode(key));
        HttpRequest.Builder req = HttpRequest.newBuilder().uri(uri).timeout(Duration.ofSeconds(15)).DELETE();
        applyAuth(req);
        HttpResponse<String> resp = send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("GCS delete failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
    }

    private void applyAuth(HttpRequest.Builder req) throws IOException {
        String token = resolveAccessToken();
        if (token != null && !token.isBlank()) {
            req.header("Authorization", "Bearer " + token);
        }
    }

    private synchronized String resolveAccessToken() throws IOException {
        if (staticAccessToken != null && !staticAccessToken.isBlank()) {
            return staticAccessToken;
        }
        if (credentialsFile == null) {
            return null;
        }
        if (cachedToken != null && Instant.now().isBefore(tokenExpiry.minusSeconds(60))) {
            return cachedToken;
        }
        String saJson = Files.readString(Path.of(credentialsFile), StandardCharsets.UTF_8);
        Map<String, Object> sa = SimpleJson.parseObject(saJson);
        String clientEmail = SimpleJson.getString(sa, "client_email", null);
        String privateKeyPem = SimpleJson.getString(sa, "private_key", null);
        String tokenUri = SimpleJson.getString(sa, "token_uri", "https://oauth2.googleapis.com/token");
        if (clientEmail == null || privateKeyPem == null) {
            throw new StorageException("Invalid GCS service account JSON: missing client_email or private_key");
        }

        try {
            long nowSec = Instant.now().getEpochSecond();
            Map<String, Object> header = Map.of("alg", "RS256", "typ", "JWT");
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", clientEmail);
            claims.put("scope", GCS_SCOPE);
            claims.put("aud", tokenUri);
            claims.put("exp", nowSec + 3600);
            claims.put("iat", nowSec);

            Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
            String unsigned = b64.encodeToString(SimpleJson.stringify(header).getBytes(StandardCharsets.UTF_8))
                    + "." + b64.encodeToString(SimpleJson.stringify(claims).getBytes(StandardCharsets.UTF_8));

            PrivateKey pk = parsePkcs8Pem(privateKeyPem);
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(pk);
            sig.update(unsigned.getBytes(StandardCharsets.UTF_8));
            String jwt = unsigned + "." + b64.encodeToString(sig.sign());

            String body = "grant_type=" + urlEncode("urn:ietf:params:oauth:grant-type:jwt-bearer")
                    + "&assertion=" + urlEncode(jwt);
            HttpRequest tokenReq = HttpRequest.newBuilder()
                    .uri(URI.create(tokenUri))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> resp = send(tokenReq, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new StorageException("GCS OAuth2 token exchange failed (HTTP " + resp.statusCode() + "): " + resp.body());
            }
            Map<String, Object> tokenResp = SimpleJson.parseObject(resp.body());
            cachedToken = SimpleJson.getString(tokenResp, "access_token", null);
            long expiresIn = SimpleJson.getLong(tokenResp, "expires_in", 3600);
            tokenExpiry = Instant.now().plusSeconds(expiresIn);
            return cachedToken;
        } catch (StorageException e) {
            throw e;
        } catch (Exception e) {
            throw new StorageException("Failed to authenticate GCS service account", e);
        }
    }

    private static PrivateKey parsePkcs8Pem(String pem) throws Exception {
        String clean = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s+", "");
        byte[] decoded = Base64.getDecoder().decode(clean);
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(decoded));
    }

    private <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) throws IOException {
        try {
            return httpClient.send(req, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("GCS request interrupted", e);
        }
    }

    private String buildKey(String objectName) {
        String clean = objectName.startsWith("/") ? objectName.substring(1) : objectName;
        return prefix.isEmpty() ? clean : prefix + "/" + clean;
    }

    private String extractKey(String locationOrKey) {
        String gsPrefix = "gs://" + bucket + "/";
        if (locationOrKey.startsWith(gsPrefix)) {
            return locationOrKey.substring(gsPrefix.length());
        }
        if (locationOrKey.startsWith("gs://")) {
            int idx = locationOrKey.indexOf('/', 5);
            return idx >= 0 ? locationOrKey.substring(idx + 1) : locationOrKey;
        }
        return prefix.isEmpty() || locationOrKey.startsWith(prefix + "/")
                ? locationOrKey
                : prefix + "/" + locationOrKey;
    }

    private static String urlEncode(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return null;
    }
}
