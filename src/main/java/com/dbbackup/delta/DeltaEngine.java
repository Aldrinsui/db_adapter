package com.dbbackup.delta;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Streaming Content-Defined Chunking (CDC) delta engine supporting
 * incremental and differential backups with bit-exact reconstruction.
 */
public final class DeltaEngine {
    private static final byte[] MAGIC_INDEX = "DBIDX001".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MAGIC_DELTA = "DBDELTA1".getBytes(StandardCharsets.US_ASCII);
    private static final int IO_BUFFER = 64 * 1024;

    private final FastCdcChunker chunker;

    public DeltaEngine() {
        this.chunker = new FastCdcChunker();
    }

    public record DeltaStats(long totalChunks, long changedChunks, long totalBytes, long changedBytes) {}

    public DeltaStats indexFullBackup(Path rawFile, Path chunkIndexFile) throws IOException {
        Path parent = chunkIndexFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        final long[] totalChunks = {0};
        final long[] totalBytes = {0};

        try (InputStream in = new BufferedInputStream(Files.newInputStream(rawFile), IO_BUFFER);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(chunkIndexFile), IO_BUFFER))) {
            out.write(MAGIC_INDEX);
            chunker.chunkStream(in, (hash, data, length) -> {
                out.write(hash, 0, 32);
                out.writeInt(length);
                totalChunks[0]++;
                totalBytes[0] += length;
            });
        }
        return new DeltaStats(totalChunks[0], totalChunks[0], totalBytes[0], totalBytes[0]);
    }

    public DeltaStats createDeltaArchive(
            Path rawFile,
            Path referenceChunkIndexFile,
            Path deltaOutFile,
            Path newChunkIndexFile) throws IOException {

        Set<ByteKey> referenceHashes = loadChunkHashSet(referenceChunkIndexFile);
        Set<ByteKey> emittedInline = new HashSet<>();

        Path parent = deltaOutFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path idxParent = newChunkIndexFile.getParent();
        if (idxParent != null) {
            Files.createDirectories(idxParent);
        }

        Path tempRecipe = Files.createTempFile("dbdelta-recipe-", ".tmp");
        Path tempInline = Files.createTempFile("dbdelta-inline-", ".tmp");

        final long[] totalChunks = {0};
        final long[] changedChunks = {0};
        final long[] totalBytes = {0};
        final long[] changedBytes = {0};

        try {
            try (InputStream in = new BufferedInputStream(Files.newInputStream(rawFile), IO_BUFFER);
                 DataOutputStream recipeOut = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tempRecipe), IO_BUFFER));
                 DataOutputStream inlineOut = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tempInline), IO_BUFFER));
                 DataOutputStream indexOut = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(newChunkIndexFile), IO_BUFFER))) {

                indexOut.write(MAGIC_INDEX);
                chunker.chunkStream(in, (hash, data, length) -> {
                    recipeOut.write(hash, 0, 32);
                    recipeOut.writeInt(length);

                    indexOut.write(hash, 0, 32);
                    indexOut.writeInt(length);

                    totalChunks[0]++;
                    totalBytes[0] += length;

                    ByteKey key = new ByteKey(hash);
                    if (!referenceHashes.contains(key) && emittedInline.add(key)) {
                        inlineOut.write(hash, 0, 32);
                        inlineOut.writeInt(length);
                        inlineOut.write(data, 0, length);
                        changedChunks[0]++;
                        changedBytes[0] += length;
                    }
                });
            }

            try (DataOutputStream finalOut = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(deltaOutFile), IO_BUFFER))) {
                finalOut.write(MAGIC_DELTA);
                finalOut.writeLong(totalChunks[0]);
                finalOut.writeLong(changedChunks[0]);
                copyFileBytes(tempRecipe, finalOut);
                copyFileBytes(tempInline, finalOut);
            }

            return new DeltaStats(totalChunks[0], changedChunks[0], totalBytes[0], changedBytes[0]);
        } finally {
            Files.deleteIfExists(tempRecipe);
            Files.deleteIfExists(tempInline);
        }
    }

    public void reconstructFromChain(
            Path fullRawFile,
            List<Path> orderedDeltaFiles,
            Path reconstructedOutFile) throws IOException {
        if (orderedDeltaFiles == null || orderedDeltaFiles.isEmpty()) {
            Files.copy(fullRawFile, reconstructedOutFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return;
        }

        Path targetDelta = orderedDeltaFiles.get(orderedDeltaFiles.size() - 1);
        Set<ByteKey> neededHashes = readNeededHashesFromDelta(targetDelta);

        Path chunkPoolFile = Files.createTempFile("dbdelta-pool-", ".bin");
        try (RandomAccessFile poolRaf = new RandomAccessFile(chunkPoolFile.toFile(), "rw")) {
            Map<ByteKey, ChunkLocation> chunkIndex = new HashMap<>();

            // 1. Harvest needed chunks from the base FULL backup stream
            try (InputStream fullIn = new BufferedInputStream(Files.newInputStream(fullRawFile), IO_BUFFER)) {
                chunker.chunkStream(fullIn, (hash, data, length) -> {
                    ByteKey key = new ByteKey(hash);
                    if (neededHashes.contains(key) && !chunkIndex.containsKey(key)) {
                        long offset = poolRaf.getFilePointer();
                        poolRaf.write(data, 0, length);
                        chunkIndex.put(key, new ChunkLocation(offset, length));
                    }
                });
            }

            // 2. Harvest needed inline chunks from each delta in chain order
            for (Path deltaFile : orderedDeltaFiles) {
                harvestInlineChunks(deltaFile, neededHashes, poolRaf, chunkIndex);
            }

            // 3. Stream target recipe and reconstruct exact output file
            Path outParent = reconstructedOutFile.getParent();
            if (outParent != null) {
                Files.createDirectories(outParent);
            }
            try (DataInputStream targetIn = new DataInputStream(new BufferedInputStream(Files.newInputStream(targetDelta), IO_BUFFER));
                 OutputStream out = new BufferedOutputStream(Files.newOutputStream(reconstructedOutFile), IO_BUFFER)) {
                verifyMagic(targetIn, MAGIC_DELTA, targetDelta);
                long recipeCount = targetIn.readLong();
                targetIn.readLong(); // inlineCount

                byte[] hashBuf = new byte[32];
                byte[] copyBuf = new byte[FastCdcChunker.DEFAULT_MAX_SIZE];

                for (long i = 0; i < recipeCount; i++) {
                    targetIn.readFully(hashBuf);
                    int expectedLen = targetIn.readInt();
                    ByteKey key = new ByteKey(Arrays.copyOf(hashBuf, 32));
                    ChunkLocation loc = chunkIndex.get(key);
                    if (loc == null) {
                        throw new IOException("Missing chunk in backup chain during reconstruction: " + key);
                    }
                    if (loc.length != expectedLen) {
                        throw new IOException("Chunk length mismatch for " + key + ": expected "
                                + expectedLen + ", got " + loc.length);
                    }
                    if (loc.length > copyBuf.length) {
                        copyBuf = new byte[loc.length];
                    }
                    poolRaf.seek(loc.offset);
                    poolRaf.readFully(copyBuf, 0, loc.length);
                    out.write(copyBuf, 0, loc.length);
                }
            }
        } finally {
            Files.deleteIfExists(chunkPoolFile);
        }
    }

    private static Set<ByteKey> loadChunkHashSet(Path chunkIndexFile) throws IOException {
        Set<ByteKey> hashes = new HashSet<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(chunkIndexFile), IO_BUFFER))) {
            verifyMagic(in, MAGIC_INDEX, chunkIndexFile);
            byte[] hash = new byte[32];
            while (true) {
                try {
                    in.readFully(hash);
                } catch (EOFException eof) {
                    break;
                }
                in.readInt(); // length
                hashes.add(new ByteKey(Arrays.copyOf(hash, 32)));
            }
        }
        return hashes;
    }

    private static Set<ByteKey> readNeededHashesFromDelta(Path deltaFile) throws IOException {
        Set<ByteKey> needed = new HashSet<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(deltaFile), IO_BUFFER))) {
            verifyMagic(in, MAGIC_DELTA, deltaFile);
            long recipeCount = in.readLong();
            in.readLong(); // inlineCount
            byte[] hash = new byte[32];
            for (long i = 0; i < recipeCount; i++) {
                in.readFully(hash);
                in.readInt();
                needed.add(new ByteKey(Arrays.copyOf(hash, 32)));
            }
        }
        return needed;
    }

    private static void harvestInlineChunks(
            Path deltaFile,
            Set<ByteKey> neededHashes,
            RandomAccessFile poolRaf,
            Map<ByteKey, ChunkLocation> chunkIndex) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(deltaFile), IO_BUFFER))) {
            verifyMagic(in, MAGIC_DELTA, deltaFile);
            long recipeCount = in.readLong();
            long inlineCount = in.readLong();

            // Skip recipe entries (36 bytes each)
            long bytesToSkip = recipeCount * 36L;
            skipFully(in, bytesToSkip);

            byte[] hash = new byte[32];
            byte[] chunkBuf = new byte[FastCdcChunker.DEFAULT_MAX_SIZE];

            for (long i = 0; i < inlineCount; i++) {
                in.readFully(hash);
                int len = in.readInt();
                if (len > chunkBuf.length) {
                    chunkBuf = new byte[len];
                }
                in.readFully(chunkBuf, 0, len);
                ByteKey key = new ByteKey(Arrays.copyOf(hash, 32));
                if (neededHashes.contains(key) && !chunkIndex.containsKey(key)) {
                    long offset = poolRaf.getFilePointer();
                    poolRaf.write(chunkBuf, 0, len);
                    chunkIndex.put(key, new ChunkLocation(offset, len));
                }
            }
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        long remaining = n;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() == -1) {
                    throw new EOFException("Unexpected EOF while skipping delta recipe");
                }
                remaining--;
            } else {
                remaining -= skipped;
            }
        }
    }

    private static void verifyMagic(DataInputStream in, byte[] expected, Path path) throws IOException {
        byte[] magic = new byte[expected.length];
        in.readFully(magic);
        if (!Arrays.equals(magic, expected)) {
            throw new IOException("Invalid delta/index file format: " + path);
        }
    }

    private static void copyFileBytes(Path src, OutputStream dst) throws IOException {
        byte[] buf = new byte[IO_BUFFER];
        try (InputStream in = new BufferedInputStream(Files.newInputStream(src), IO_BUFFER)) {
            int read;
            while ((read = in.read(buf)) != -1) {
                dst.write(buf, 0, read);
            }
        }
    }

    private record ChunkLocation(long offset, int length) {}

    private static final class ByteKey {
        private final byte[] bytes;
        private final int hashCode;

        ByteKey(byte[] bytes) {
            this.bytes = bytes;
            this.hashCode = Arrays.hashCode(bytes);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof ByteKey other && Arrays.equals(this.bytes, other.bytes);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < Math.min(8, bytes.length); i++) {
                sb.append(String.format("%02x", bytes[i] & 0xFF));
            }
            return sb.toString();
        }
    }
}
