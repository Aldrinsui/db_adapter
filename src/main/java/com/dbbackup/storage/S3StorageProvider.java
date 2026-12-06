package com.dbbackup.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.dbbackup.config.StorageConfig;
import com.dbbackup.config.StorageType;
import com.dbbackup.exception.StorageException;
import com.dbbackup.util.HashUtil;

/**
 * AWS S3 (and S3-compatible) storage provider implemented with AWS Signature V4 over HttpClient.
 */
public final class S3StorageProvider implements StorageProvider {
    private static final String EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final DateTimeFormatter AMZ_DATE_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_STAMP_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final String bucket;
    private final String region;
    private final String prefix;
    private final String endpoint;
    private final String accessKey;
    private final String secretKey;
    private final String sessionToken;
    private final HttpClient httpClient;

    public S3StorageProvider(StorageConfig config) {
        this.bucket = requireNonBlank(config.getS3Bucket(), "S3 bucket (--s3-bucket) is required");
        this.region = config.getS3Region();
        this.prefix = config.getS3Prefix();
        String ep = config.getS3Endpoint();
        if (ep == null || ep.isBlank()) {
            ep = "https://s3." + region + ".amazonaws.com";
        }
        this.endpoint = ep.endsWith("/") ? ep.substring(0, ep.length() - 1) : ep;
        this.accessKey = firstNonBlank(config.getAwsAccessKey(), System.getenv("AWS_ACCESS_KEY_ID"));
        this.secretKey = firstNonBlank(config.getAwsSecretKey(), System.getenv("AWS_SECRET_ACCESS_KEY"));
        this.sessionToken = firstNonBlank(config.getAwsSessionToken(), System.getenv("AWS_SESSION_TOKEN"));
        if (this.accessKey == null || this.secretKey == null) {
            throw new StorageException(
                    "AWS credentials missing. Provide --aws-access-key / --aws-secret-key or set AWS_ACCESS_KEY_ID / AWS_SECRET_ACCESS_KEY.");
        }
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    @Override
    public StorageType getType() {
        return StorageType.S3;
    }

    @Override
    public String upload(Path localFile, String objectName) throws IOException {
        String key = buildKey(objectName);
        String payloadHash = HashUtil.sha256Hex(localFile);
        URI uri = buildObjectUri(key);

        HttpRequest req = signedRequest(
                "PUT",
                uri,
                "",
                payloadHash,
                Map.of("content-type", "application/octet-stream"),
                HttpRequest.BodyPublishers.ofFile(localFile));
        HttpResponse<String> resp = send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("S3 upload failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
        return "s3://" + bucket + "/" + key;
    }

    @Override
    public void download(String locationOrKey, Path destination) throws IOException {
        String key = extractKey(locationOrKey);
        URI uri = buildObjectUri(key);
        if (destination.getParent() != null) {
            Files.createDirectories(destination.getParent());
        }

        HttpRequest req = signedRequest("GET", uri, "", EMPTY_SHA256, Map.of(), HttpRequest.BodyPublishers.noBody());
        HttpResponse<Path> resp = send(req, HttpResponse.BodyHandlers.ofFile(destination));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            Files.deleteIfExists(destination);
            throw new StorageException("S3 download failed (HTTP " + resp.statusCode() + ") for key: " + key);
        }
    }

    @Override
    public List<StoredObject> list(String prefixFilter) throws IOException {
        String effectivePrefix = prefix;
        if (prefixFilter != null && !prefixFilter.isBlank()) {
            effectivePrefix = prefix.isEmpty() ? prefixFilter : prefix + "/" + prefixFilter;
        }
        Map<String, String> query = new TreeMap<>();
        query.put("list-type", "2");
        if (!effectivePrefix.isEmpty()) {
            query.put("prefix", effectivePrefix);
        }
        String canonicalQuery = buildCanonicalQuery(query);
        URI uri = URI.create(endpoint + "/" + bucket + "?" + canonicalQuery);

        HttpRequest req = signedRequest("GET", uri, canonicalQuery, EMPTY_SHA256, Map.of(), HttpRequest.BodyPublishers.noBody());
        HttpResponse<String> resp = send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("S3 list failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
        return parseListXml(resp.body());
    }

    @Override
    public boolean exists(String locationOrKey) throws IOException {
        String key = extractKey(locationOrKey);
        URI uri = buildObjectUri(key);
        HttpRequest req = signedRequest("HEAD", uri, "", EMPTY_SHA256, Map.of(), HttpRequest.BodyPublishers.noBody());
        HttpResponse<Void> resp = send(req, HttpResponse.BodyHandlers.discarding());
        return resp.statusCode() >= 200 && resp.statusCode() < 300;
    }

    @Override
    public void delete(String locationOrKey) throws IOException {
        String key = extractKey(locationOrKey);
        URI uri = buildObjectUri(key);
        HttpRequest req = signedRequest("DELETE", uri, "", EMPTY_SHA256, Map.of(), HttpRequest.BodyPublishers.noBody());
        HttpResponse<String> resp = send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("S3 delete failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
    }

    private HttpRequest signedRequest(
            String method,
            URI uri,
            String canonicalQuery,
            String payloadHash,
            Map<String, String> extraHeaders,
            HttpRequest.BodyPublisher body) {
        Instant now = Instant.now();
        String amzDate = AMZ_DATE_FMT.format(now);
        String dateStamp = DATE_STAMP_FMT.format(now);

        TreeMap<String, String> headersToSign = new TreeMap<>();
        headersToSign.put("host", hostHeader(uri));
        headersToSign.put("x-amz-content-sha256", payloadHash);
        headersToSign.put("x-amz-date", amzDate);
        if (sessionToken != null && !sessionToken.isBlank()) {
            headersToSign.put("x-amz-security-token", sessionToken);
        }
        for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
            headersToSign.put(e.getKey().toLowerCase(), e.getValue().trim());
        }

        StringBuilder canonicalHeaders = new StringBuilder();
        StringBuilder signedHeaders = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> e : headersToSign.entrySet()) {
            canonicalHeaders.append(e.getKey()).append(':').append(e.getValue()).append('\n');
            if (!first) signedHeaders.append(';');
            signedHeaders.append(e.getKey());
            first = false;
        }

        String canonicalUri = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        String canonicalRequest = method + "\n"
                + canonicalUri + "\n"
                + canonicalQuery + "\n"
                + canonicalHeaders + "\n"
                + signedHeaders + "\n"
                + payloadHash;

        String scope = dateStamp + "/" + region + "/s3/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n"
                + amzDate + "\n"
                + scope + "\n"
                + HashUtil.sha256Hex(canonicalRequest);

        byte[] kDate = HashUtil.hmacSha256(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), dateStamp);
        byte[] kRegion = HashUtil.hmacSha256(kDate, region);
        byte[] kService = HashUtil.hmacSha256(kRegion, "s3");
        byte[] kSigning = HashUtil.hmacSha256(kService, "aws4_request");
        String signature = HashUtil.toHex(HashUtil.hmacSha256(kSigning, stringToSign));

        String authorization = "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope
                + ", SignedHeaders=" + signedHeaders
                + ", Signature=" + signature;

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMinutes(30))
                .method(method, body)
                .header("Authorization", authorization);

        for (Map.Entry<String, String> e : headersToSign.entrySet()) {
            if (!"host".equals(e.getKey())) {
                builder.header(e.getKey(), e.getValue());
            }
        }
        return builder.build();
    }

    private <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) throws IOException {
        try {
            return httpClient.send(req, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("S3 request interrupted", e);
        }
    }

    private URI buildObjectUri(String key) {
        String[] parts = key.split("/");
        StringBuilder encoded = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) encoded.append('/');
            encoded.append(awsUriEncode(parts[i]));
        }
        return URI.create(endpoint + "/" + awsUriEncode(bucket) + "/" + encoded);
    }

    private String buildKey(String objectName) {
        String clean = objectName.startsWith("/") ? objectName.substring(1) : objectName;
        return prefix.isEmpty() ? clean : prefix + "/" + clean;
    }

    private String extractKey(String locationOrKey) {
        String s3Prefix = "s3://" + bucket + "/";
        if (locationOrKey.startsWith(s3Prefix)) {
            return locationOrKey.substring(s3Prefix.length());
        }
        if (locationOrKey.startsWith("s3://")) {
            int idx = locationOrKey.indexOf('/', 5);
            return idx >= 0 ? locationOrKey.substring(idx + 1) : locationOrKey;
        }
        return prefix.isEmpty() || locationOrKey.startsWith(prefix + "/")
                ? locationOrKey
                : prefix + "/" + locationOrKey;
    }

    private List<StoredObject> parseListXml(String xml) {
        List<StoredObject> items = new ArrayList<>();
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            NodeList contents = doc.getElementsByTagName("Contents");
            for (int i = 0; i < contents.getLength(); i++) {
                Element el = (Element) contents.item(i);
                String key = textOf(el, "Key");
                long size = Long.parseLong(textOf(el, "Size", "0"));
                String modifiedStr = textOf(el, "LastModified", null);
                Instant modified = modifiedStr != null ? Instant.parse(modifiedStr) : Instant.EPOCH;
                items.add(new StoredObject(key, size, modified));
            }
            items.sort(Comparator.comparing(StoredObject::lastModified).reversed());
            return items;
        } catch (Exception e) {
            throw new StorageException("Failed to parse S3 ListObjectsV2 XML response", e);
        }
    }

    private static String textOf(Element parent, String tag) {
        return textOf(parent, tag, "");
    }

    private static String textOf(Element parent, String tag, String def) {
        NodeList nodes = parent.getElementsByTagName(tag);
        if (nodes.getLength() == 0) return def;
        return nodes.item(0).getTextContent();
    }

    private static String hostHeader(URI uri) {
        int port = uri.getPort();
        if (port == -1) return uri.getHost();
        if (("http".equalsIgnoreCase(uri.getScheme()) && port == 80)
                || ("https".equalsIgnoreCase(uri.getScheme()) && port == 443)) {
            return uri.getHost();
        }
        return uri.getHost() + ":" + port;
    }

    private static String buildCanonicalQuery(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (!first) sb.append('&');
            sb.append(awsUriEncode(e.getKey())).append('=').append(awsUriEncode(e.getValue()));
            first = false;
        }
        return sb.toString();
    }

    private static String awsUriEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private static String requireNonBlank(String val, String message) {
        if (val == null || val.isBlank()) {
            throw new StorageException(message);
        }
        return val.trim();
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return null;
    }
}
