package com.dbbackup.storage;

import com.dbbackup.config.StorageConfig;
import com.dbbackup.config.StorageType;
import com.dbbackup.exception.StorageException;
import com.dbbackup.util.HashUtil;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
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
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Azure Blob Storage provider supporting SAS tokens and SharedKey HMAC-SHA256 authentication.
 */
public final class AzureBlobStorageProvider implements StorageProvider {
    private static final String API_VERSION = "2021-12-02";
    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME;

    private final String container;
    private final String account;
    private final String accountKey;
    private final String sasToken;
    private final String prefix;
    private final String endpoint;
    private final HttpClient httpClient;

    public AzureBlobStorageProvider(StorageConfig config) {
        if (config.getAzureContainer() == null || config.getAzureContainer().isBlank()) {
            throw new StorageException("Azure container (--azure-container) is required");
        }
        this.container = config.getAzureContainer().trim();
        this.account = firstNonBlank(config.getAzureAccount(), System.getenv("AZURE_STORAGE_ACCOUNT"));
        this.accountKey = firstNonBlank(config.getAzureKey(), System.getenv("AZURE_STORAGE_KEY"));
        String sas = firstNonBlank(config.getAzureSasToken(), System.getenv("AZURE_SAS_TOKEN"));
        if (sas != null && sas.startsWith("?")) {
            sas = sas.substring(1);
        }
        this.sasToken = sas;
        this.prefix = config.getAzurePrefix();

        String ep = config.getAzureEndpoint();
        if (ep == null || ep.isBlank()) {
            if (this.account == null) {
                throw new StorageException("Azure storage account (--azure-account or --azure-endpoint) is required");
            }
            ep = "https://" + this.account + ".blob.core.windows.net";
        }
        this.endpoint = ep.endsWith("/") ? ep.substring(0, ep.length() - 1) : ep;

        if (this.sasToken == null && (this.account == null || this.accountKey == null)) {
            throw new StorageException(
                    "Azure credentials missing. Provide --azure-sas-token or --azure-account + --azure-key.");
        }
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    @Override
    public StorageType getType() {
        return StorageType.AZURE;
    }

    @Override
    public String upload(Path localFile, String objectName) throws IOException {
        String blobName = buildKey(objectName);
        long size = Files.size(localFile);
        URI uri = buildUri("/" + container + "/" + encodeBlobPath(blobName), Map.of());

        TreeMap<String, String> headers = new TreeMap<>();
        headers.put("x-ms-blob-type", "BlockBlob");
        headers.put("x-ms-date", RFC_1123.format(ZonedDateTime.now(ZoneOffset.UTC)));
        headers.put("x-ms-version", API_VERSION);

        HttpRequest req = buildRequest(
                "PUT",
                uri,
                Map.of(),
                headers,
                "application/octet-stream",
                size > 0 ? String.valueOf(size) : "0",
                HttpRequest.BodyPublishers.ofFile(localFile));
        HttpResponse<String> resp = send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("Azure Blob upload failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
        return "az://" + container + "/" + blobName;
    }

    @Override
    public void download(String locationOrKey, Path destination) throws IOException {
        String blobName = extractKey(locationOrKey);
        URI uri = buildUri("/" + container + "/" + encodeBlobPath(blobName), Map.of());
        if (destination.getParent() != null) {
            Files.createDirectories(destination.getParent());
        }

        TreeMap<String, String> headers = new TreeMap<>();
        headers.put("x-ms-date", RFC_1123.format(ZonedDateTime.now(ZoneOffset.UTC)));
        headers.put("x-ms-version", API_VERSION);

        HttpRequest req = buildRequest("GET", uri, Map.of(), headers, "", "", HttpRequest.BodyPublishers.noBody());
        HttpResponse<Path> resp = send(req, HttpResponse.BodyHandlers.ofFile(destination));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            Files.deleteIfExists(destination);
            throw new StorageException("Azure Blob download failed (HTTP " + resp.statusCode() + ") for: " + blobName);
        }
    }

    @Override
    public List<StoredObject> list(String prefixFilter) throws IOException {
        String effectivePrefix = prefix;
        if (prefixFilter != null && !prefixFilter.isBlank()) {
            effectivePrefix = prefix.isEmpty() ? prefixFilter : prefix + "/" + prefixFilter;
        }
        Map<String, String> query = new TreeMap<>();
        query.put("restype", "container");
        query.put("comp", "list");
        if (!effectivePrefix.isEmpty()) {
            query.put("prefix", effectivePrefix);
        }
        URI uri = buildUri("/" + container, query);

        TreeMap<String, String> headers = new TreeMap<>();
        headers.put("x-ms-date", RFC_1123.format(ZonedDateTime.now(ZoneOffset.UTC)));
        headers.put("x-ms-version", API_VERSION);

        HttpRequest req = buildRequest("GET", uri, query, headers, "", "", HttpRequest.BodyPublishers.noBody());
        HttpResponse<String> resp = send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("Azure Blob list failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
        return parseListXml(resp.body());
    }

    @Override
    public boolean exists(String locationOrKey) throws IOException {
        String blobName = extractKey(locationOrKey);
        URI uri = buildUri("/" + container + "/" + encodeBlobPath(blobName), Map.of());

        TreeMap<String, String> headers = new TreeMap<>();
        headers.put("x-ms-date", RFC_1123.format(ZonedDateTime.now(ZoneOffset.UTC)));
        headers.put("x-ms-version", API_VERSION);

        HttpRequest req = buildRequest("HEAD", uri, Map.of(), headers, "", "", HttpRequest.BodyPublishers.noBody());
        HttpResponse<Void> resp = send(req, HttpResponse.BodyHandlers.discarding());
        return resp.statusCode() >= 200 && resp.statusCode() < 300;
    }

    @Override
    public void delete(String locationOrKey) throws IOException {
        String blobName = extractKey(locationOrKey);
        URI uri = buildUri("/" + container + "/" + encodeBlobPath(blobName), Map.of());

        TreeMap<String, String> headers = new TreeMap<>();
        headers.put("x-ms-date", RFC_1123.format(ZonedDateTime.now(ZoneOffset.UTC)));
        headers.put("x-ms-version", API_VERSION);

        HttpRequest req = buildRequest("DELETE", uri, Map.of(), headers, "", "", HttpRequest.BodyPublishers.noBody());
        HttpResponse<String> resp = send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new StorageException("Azure Blob delete failed (HTTP " + resp.statusCode() + "): " + resp.body());
        }
    }

    private HttpRequest buildRequest(
            String method,
            URI uri,
            Map<String, String> queryParams,
            TreeMap<String, String> msHeaders,
            String contentType,
            String contentLength,
            HttpRequest.BodyPublisher body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMinutes(30))
                .method(method, body);

        if (contentType != null && !contentType.isEmpty()) {
            builder.header("Content-Type", contentType);
        }
        for (Map.Entry<String, String> e : msHeaders.entrySet()) {
            builder.header(e.getKey(), e.getValue());
        }

        if (sasToken == null) {
            StringBuilder canonHeaders = new StringBuilder();
            for (Map.Entry<String, String> e : msHeaders.entrySet()) {
                canonHeaders.append(e.getKey().toLowerCase(Locale.ROOT))
                        .append(':').append(e.getValue().trim()).append('\n');
            }
            StringBuilder canonResource = new StringBuilder();
            canonResource.append('/').append(account).append(uri.getRawPath());
            TreeMap<String, String> sortedParams = new TreeMap<>(queryParams);
            for (Map.Entry<String, String> p : sortedParams.entrySet()) {
                canonResource.append('\n').append(p.getKey().toLowerCase(Locale.ROOT))
                        .append(':').append(p.getValue());
            }

            String stringToSign = method + "\n"
                    + "\n" // Content-Encoding
                    + "\n" // Content-Language
                    + contentLength + "\n"
                    + "\n" // Content-MD5
                    + contentType + "\n"
                    + "\n" // Date
                    + "\n" // If-Modified-Since
                    + "\n" // If-Match
                    + "\n" // If-None-Match
                    + "\n" // If-Unmodified-Since
                    + "\n" // Range
                    + canonHeaders
                    + canonResource;

            byte[] keyBytes = Base64.getDecoder().decode(accountKey);
            String signature = Base64.getEncoder().encodeToString(HashUtil.hmacSha256(keyBytes, stringToSign));
            builder.header("Authorization", "SharedKey " + account + ":" + signature);
        }
        return builder.build();
    }

    private URI buildUri(String rawPath, Map<String, String> queryParams) {
        StringBuilder sb = new StringBuilder(endpoint).append(rawPath);
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> e : queryParams.entrySet()) {
            parts.add(urlEncode(e.getKey()) + "=" + urlEncode(e.getValue()));
        }
        if (sasToken != null && !sasToken.isBlank()) {
            parts.add(sasToken);
        }
        if (!parts.isEmpty()) {
            sb.append('?').append(String.join("&", parts));
        }
        return URI.create(sb.toString());
    }

    private List<StoredObject> parseListXml(String xml) {
        List<StoredObject> items = new ArrayList<>();
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            NodeList blobs = doc.getElementsByTagName("Blob");
            for (int i = 0; i < blobs.getLength(); i++) {
                Element el = (Element) blobs.item(i);
                String name = textOf(el, "Name", "");
                long size = Long.parseLong(textOf(el, "Content-Length", "0"));
                String modifiedStr = textOf(el, "Last-Modified", null);
                Instant modified = modifiedStr != null
                        ? ZonedDateTime.parse(modifiedStr, RFC_1123).toInstant()
                        : Instant.EPOCH;
                items.add(new StoredObject(name, size, modified));
            }
            items.sort(Comparator.comparing(StoredObject::lastModified).reversed());
            return items;
        } catch (Exception e) {
            throw new StorageException("Failed to parse Azure Blob list XML response", e);
        }
    }

    private <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) throws IOException {
        try {
            return httpClient.send(req, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("Azure Blob request interrupted", e);
        }
    }

    private String buildKey(String objectName) {
        String clean = objectName.startsWith("/") ? objectName.substring(1) : objectName;
        return prefix.isEmpty() ? clean : prefix + "/" + clean;
    }

    private String extractKey(String locationOrKey) {
        String azPrefix = "az://" + container + "/";
        if (locationOrKey.startsWith(azPrefix)) {
            return locationOrKey.substring(azPrefix.length());
        }
        if (locationOrKey.startsWith("az://")) {
            int idx = locationOrKey.indexOf('/', 5);
            return idx >= 0 ? locationOrKey.substring(idx + 1) : locationOrKey;
        }
        return prefix.isEmpty() || locationOrKey.startsWith(prefix + "/")
                ? locationOrKey
                : prefix + "/" + locationOrKey;
    }

    private static String encodeBlobPath(String path) {
        String[] parts = path.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(urlEncode(parts[i]));
        }
        return sb.toString();
    }

    private static String urlEncode(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String textOf(Element parent, String tag, String def) {
        NodeList nodes = parent.getElementsByTagName(tag);
        if (nodes.getLength() == 0) return def;
        return nodes.item(0).getTextContent();
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return null;
    }
}
