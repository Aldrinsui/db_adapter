package com.dbbackup.config;

import java.nio.file.Path;

/**
 * Configuration for local and cloud storage destinations.
 */
public final class StorageConfig {
    private final StorageType storageType;
    private final Path localDirectory;

    // AWS S3
    private final String s3Bucket;
    private final String s3Region;
    private final String s3Prefix;
    private final String s3Endpoint;
    private final String awsAccessKey;
    private final String awsSecretKey;
    private final String awsSessionToken;

    // Google Cloud Storage
    private final String gcsBucket;
    private final String gcsPrefix;
    private final String gcsEndpoint;
    private final String gcsCredentialsFile;
    private final String gcsAccessToken;

    // Azure Blob Storage
    private final String azureContainer;
    private final String azureAccount;
    private final String azureKey;
    private final String azureSasToken;
    private final String azurePrefix;
    private final String azureEndpoint;

    private final boolean keepLocalCopy;

    private StorageConfig(Builder b) {
        this.storageType = b.storageType != null ? b.storageType : StorageType.LOCAL;
        this.localDirectory = b.localDirectory != null ? b.localDirectory : Path.of("backups");
        this.s3Bucket = b.s3Bucket;
        this.s3Region = b.s3Region != null && !b.s3Region.isBlank() ? b.s3Region : "us-east-1";
        this.s3Prefix = normalizePrefix(b.s3Prefix);
        this.s3Endpoint = b.s3Endpoint;
        this.awsAccessKey = b.awsAccessKey;
        this.awsSecretKey = b.awsSecretKey;
        this.awsSessionToken = b.awsSessionToken;
        this.gcsBucket = b.gcsBucket;
        this.gcsPrefix = normalizePrefix(b.gcsPrefix);
        this.gcsEndpoint = b.gcsEndpoint;
        this.gcsCredentialsFile = b.gcsCredentialsFile;
        this.gcsAccessToken = b.gcsAccessToken;
        this.azureContainer = b.azureContainer;
        this.azureAccount = b.azureAccount;
        this.azureKey = b.azureKey;
        this.azureSasToken = b.azureSasToken;
        this.azurePrefix = normalizePrefix(b.azurePrefix);
        this.azureEndpoint = b.azureEndpoint;
        this.keepLocalCopy = b.keepLocalCopy;
    }

    private static String normalizePrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "";
        }
        String p = prefix.trim();
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    public StorageType getStorageType() { return storageType; }
    public Path getLocalDirectory() { return localDirectory; }
    public String getS3Bucket() { return s3Bucket; }
    public String getS3Region() { return s3Region; }
    public String getS3Prefix() { return s3Prefix; }
    public String getS3Endpoint() { return s3Endpoint; }
    public String getAwsAccessKey() { return awsAccessKey; }
    public String getAwsSecretKey() { return awsSecretKey; }
    public String getAwsSessionToken() { return awsSessionToken; }
    public String getGcsBucket() { return gcsBucket; }
    public String getGcsPrefix() { return gcsPrefix; }
    public String getGcsEndpoint() { return gcsEndpoint; }
    public String getGcsCredentialsFile() { return gcsCredentialsFile; }
    public String getGcsAccessToken() { return gcsAccessToken; }
    public String getAzureContainer() { return azureContainer; }
    public String getAzureAccount() { return azureAccount; }
    public String getAzureKey() { return azureKey; }
    public String getAzureSasToken() { return azureSasToken; }
    public String getAzurePrefix() { return azurePrefix; }
    public String getAzureEndpoint() { return azureEndpoint; }
    public boolean isKeepLocalCopy() { return keepLocalCopy; }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private StorageType storageType = StorageType.LOCAL;
        private Path localDirectory = Path.of("backups");
        private String s3Bucket;
        private String s3Region = "us-east-1";
        private String s3Prefix;
        private String s3Endpoint;
        private String awsAccessKey;
        private String awsSecretKey;
        private String awsSessionToken;
        private String gcsBucket;
        private String gcsPrefix;
        private String gcsEndpoint;
        private String gcsCredentialsFile;
        private String gcsAccessToken;
        private String azureContainer;
        private String azureAccount;
        private String azureKey;
        private String azureSasToken;
        private String azurePrefix;
        private String azureEndpoint;
        private boolean keepLocalCopy = false;

        public Builder storageType(StorageType storageType) { this.storageType = storageType; return this; }
        public Builder localDirectory(Path localDirectory) { this.localDirectory = localDirectory; return this; }
        public Builder s3Bucket(String s3Bucket) { this.s3Bucket = s3Bucket; return this; }
        public Builder s3Region(String s3Region) { this.s3Region = s3Region; return this; }
        public Builder s3Prefix(String s3Prefix) { this.s3Prefix = s3Prefix; return this; }
        public Builder s3Endpoint(String s3Endpoint) { this.s3Endpoint = s3Endpoint; return this; }
        public Builder awsAccessKey(String awsAccessKey) { this.awsAccessKey = awsAccessKey; return this; }
        public Builder awsSecretKey(String awsSecretKey) { this.awsSecretKey = awsSecretKey; return this; }
        public Builder awsSessionToken(String awsSessionToken) { this.awsSessionToken = awsSessionToken; return this; }
        public Builder gcsBucket(String gcsBucket) { this.gcsBucket = gcsBucket; return this; }
        public Builder gcsPrefix(String gcsPrefix) { this.gcsPrefix = gcsPrefix; return this; }
        public Builder gcsEndpoint(String gcsEndpoint) { this.gcsEndpoint = gcsEndpoint; return this; }
        public Builder gcsCredentialsFile(String gcsCredentialsFile) { this.gcsCredentialsFile = gcsCredentialsFile; return this; }
        public Builder gcsAccessToken(String gcsAccessToken) { this.gcsAccessToken = gcsAccessToken; return this; }
        public Builder azureContainer(String azureContainer) { this.azureContainer = azureContainer; return this; }
        public Builder azureAccount(String azureAccount) { this.azureAccount = azureAccount; return this; }
        public Builder azureKey(String azureKey) { this.azureKey = azureKey; return this; }
        public Builder azureSasToken(String azureSasToken) { this.azureSasToken = azureSasToken; return this; }
        public Builder azurePrefix(String azurePrefix) { this.azurePrefix = azurePrefix; return this; }
        public Builder azureEndpoint(String azureEndpoint) { this.azureEndpoint = azureEndpoint; return this; }
        public Builder keepLocalCopy(boolean keepLocalCopy) { this.keepLocalCopy = keepLocalCopy; return this; }

        public StorageConfig build() { return new StorageConfig(this); }
    }
}
