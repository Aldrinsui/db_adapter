package com.dbbackup.compression;

import com.dbbackup.config.CompressionType;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Streaming compression and decompression utilities for backup files.
 */
public final class CompressionUtil {
    private static final int BUFFER_SIZE = 64 * 1024;

    private CompressionUtil() {}

    public static Path compress(Path sourceFile, Path destFile, CompressionType type, String entryName) throws IOException {
        if (type == CompressionType.NONE) {
            if (!sourceFile.equals(destFile)) {
                Files.copy(sourceFile, destFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return destFile;
        }
        Path parent = destFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        try (InputStream in = new BufferedInputStream(Files.newInputStream(sourceFile), BUFFER_SIZE);
             OutputStream fileOut = new BufferedOutputStream(Files.newOutputStream(destFile), BUFFER_SIZE)) {
            if (type == CompressionType.GZIP) {
                try (GZIPOutputStream gzOut = new GZIPOutputStream(fileOut, BUFFER_SIZE)) {
                    transfer(in, gzOut);
                }
            } else if (type == CompressionType.ZIP) {
                try (ZipOutputStream zipOut = new ZipOutputStream(fileOut)) {
                    String name = (entryName != null && !entryName.isBlank())
                            ? entryName
                            : sourceFile.getFileName().toString();
                    zipOut.putNextEntry(new ZipEntry(name));
                    transfer(in, zipOut);
                    zipOut.closeEntry();
                }
            }
        }
        return destFile;
    }

    public static Path decompress(Path compressedFile, Path destFile, CompressionType type) throws IOException {
        if (type == CompressionType.NONE) {
            if (!compressedFile.equals(destFile)) {
                Files.copy(compressedFile, destFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return destFile;
        }
        Path parent = destFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        try (InputStream fileIn = new BufferedInputStream(Files.newInputStream(compressedFile), BUFFER_SIZE);
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(destFile), BUFFER_SIZE)) {
            if (type == CompressionType.GZIP) {
                try (GZIPInputStream gzIn = new GZIPInputStream(fileIn, BUFFER_SIZE)) {
                    transfer(gzIn, out);
                }
            } else if (type == CompressionType.ZIP) {
                try (ZipInputStream zipIn = new ZipInputStream(fileIn)) {
                    ZipEntry entry = zipIn.getNextEntry();
                    if (entry == null) {
                        throw new IOException("ZIP archive is empty: " + compressedFile);
                    }
                    transfer(zipIn, out);
                    zipIn.closeEntry();
                }
            }
        }
        return destFile;
    }

    public static CompressionType detectFromFilename(String filename) {
        if (filename == null) {
            return CompressionType.NONE;
        }
        String lower = filename.toLowerCase();
        if (lower.endsWith(".gz") || lower.endsWith(".gzip")) {
            return CompressionType.GZIP;
        }
        if (lower.endsWith(".zip")) {
            return CompressionType.ZIP;
        }
        return CompressionType.NONE;
    }

    private static void transfer(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
    }
}
