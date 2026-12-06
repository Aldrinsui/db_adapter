package com.dbbackup.delta;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * Streaming Content-Defined Chunking (FastCDC using a deterministic Gear rolling hash).
 * Produces reproducible content-based chunks in O(maxChunkSize) memory so insertions
 * or updates in one part of a database dump do not invalidate subsequent chunks.
 */
public final class FastCdcChunker {

    public static final int DEFAULT_MIN_SIZE = 4 * 1024;
    public static final int DEFAULT_AVG_SIZE = 16 * 1024;
    public static final int DEFAULT_MAX_SIZE = 64 * 1024;

    private static final long[] GEAR_TABLE = new long[256];
    // Masks calibrated for avg 16KB (14 bits) with normalized chunking
    private static final long MASK_S = 0x0003590703530000L; // harder mask before avg
    private static final long MASK_L = 0x0000D90003530000L; // easier mask after avg

    static {
        long z = 0x9E3779B97F4A7C15L;
        for (int i = 0; i < 256; i++) {
            z += 0x9E3779B97F4A7C15L;
            long x = z;
            x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
            x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
            GEAR_TABLE[i] = x ^ (x >>> 31);
        }
    }

    private final int minSize;
    private final int avgSize;
    private final int maxSize;

    public FastCdcChunker() {
        this(DEFAULT_MIN_SIZE, DEFAULT_AVG_SIZE, DEFAULT_MAX_SIZE);
    }

    public FastCdcChunker(int minSize, int avgSize, int maxSize) {
        if (minSize <= 0 || avgSize < minSize || maxSize < avgSize) {
            throw new IllegalArgumentException("Invalid chunk sizes");
        }
        this.minSize = minSize;
        this.avgSize = avgSize;
        this.maxSize = maxSize;
    }

    @FunctionalInterface
    public interface ChunkConsumer {
        void accept(byte[] sha256, byte[] data, int length) throws IOException;
    }

    public void chunkStream(InputStream in, ChunkConsumer consumer) throws IOException {
        byte[] buffer = new byte[maxSize * 2];
        int filled = 0;
        boolean eof = false;
        MessageDigest digest = newDigest();

        while (true) {
            while (!eof && filled < maxSize) {
                int read = in.read(buffer, filled, buffer.length - filled);
                if (read == -1) {
                    eof = true;
                } else {
                    filled += read;
                }
            }
            if (filled == 0) {
                break;
            }

            int cut = findCutPoint(buffer, filled);
            digest.reset();
            digest.update(buffer, 0, cut);
            byte[] hash = digest.digest();
            byte[] chunkCopy = Arrays.copyOf(buffer, cut);
            consumer.accept(hash, chunkCopy, cut);

            int remaining = filled - cut;
            if (remaining > 0) {
                System.arraycopy(buffer, cut, buffer, 0, remaining);
            }
            filled = remaining;
        }
    }

    private int findCutPoint(byte[] buf, int available) {
        if (available <= minSize) {
            return available;
        }
        int limit = Math.min(available, maxSize);
        long fp = 0L;
        int i = minSize;
        int normalPoint = Math.min(avgSize, limit);

        for (; i < normalPoint; i++) {
            fp = (fp << 1) + GEAR_TABLE[buf[i] & 0xFF];
            if ((fp & MASK_S) == 0L) {
                return i;
            }
        }
        for (; i < limit; i++) {
            fp = (fp << 1) + GEAR_TABLE[buf[i] & 0xFF];
            if ((fp & MASK_L) == 0L) {
                return i;
            }
        }
        return limit;
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
