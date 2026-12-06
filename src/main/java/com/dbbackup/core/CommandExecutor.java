package com.dbbackup.core;

import com.dbbackup.exception.DbBackupException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Cross-platform external command runner with safe environment-based secrets,
 * direct file stream redirection for large databases, and timeout enforcement.
 */
public final class CommandExecutor {

    public record CommandResult(int exitCode, String stdout, String stderr) {}

    private CommandExecutor() {}

    public static CommandResult execute(
            List<String> command,
            Map<String, String> extraEnv,
            Path stdinFile,
            Path stdoutFile,
            int timeoutSeconds) {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (extraEnv != null && !extraEnv.isEmpty()) {
            pb.environment().putAll(extraEnv);
        }
        if (stdinFile != null) {
            pb.redirectInput(stdinFile.toFile());
        }
        if (stdoutFile != null) {
            pb.redirectOutput(stdoutFile.toFile());
        }

        try {
            Process proc = pb.start();
            StreamCollector stdoutCollector = null;
            if (stdoutFile == null) {
                stdoutCollector = new StreamCollector(proc.getInputStream());
                stdoutCollector.start();
            }
            StreamCollector stderrCollector = new StreamCollector(proc.getErrorStream());
            stderrCollector.start();

            boolean finished = proc.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                throw new DbBackupException(
                        "Command timed out after " + timeoutSeconds + "s: " + safeCommandSummary(command));
            }

            if (stdoutCollector != null) {
                stdoutCollector.join(5000);
            }
            stderrCollector.join(5000);

            String stdout = stdoutCollector != null ? stdoutCollector.getText() : "";
            String stderr = stderrCollector.getText();
            return new CommandResult(proc.exitValue(), stdout, stderr);
        } catch (IOException e) {
            throw new DbBackupException(
                    "Failed to launch '" + command.get(0) + "': " + e.getMessage()
                            + ". Ensure the database client tool is installed and on PATH.",
                    e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DbBackupException("Command interrupted: " + safeCommandSummary(command), e);
        }
    }

    public static boolean isExecutableAvailable(String executableName) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return false;
        }
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String[] extensions = isWindows ? new String[]{"", ".exe", ".cmd", ".bat"} : new String[]{""};
        for (String dir : pathEnv.split(File.pathSeparator)) {
            if (dir.isBlank()) continue;
            for (String ext : extensions) {
                Path candidate = Path.of(dir, executableName + ext);
                if (Files.isRegularFile(candidate) && (isWindows || Files.isExecutable(candidate))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String safeCommandSummary(List<String> command) {
        if (command.isEmpty()) return "";
        return command.get(0) + " (" + command.size() + " args)";
    }

    private static final class StreamCollector extends Thread {
        private static final int MAX_CAPTURE_BYTES = 1024 * 1024; // cap captured diagnostics at 1MB
        private final InputStream in;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        StreamCollector(InputStream in) {
            this.in = in;
            setDaemon(true);
        }

        @Override
        public void run() {
            byte[] buf = new byte[8192];
            int total = 0;
            try (in) {
                int read;
                while ((read = in.read(buf)) != -1) {
                    if (total < MAX_CAPTURE_BYTES) {
                        int toWrite = Math.min(read, MAX_CAPTURE_BYTES - total);
                        out.write(buf, 0, toWrite);
                        total += toWrite;
                    }
                }
            } catch (IOException ignored) {
                // Stream closed on process exit
            }
        }

        String getText() {
            return out.toString(StandardCharsets.UTF_8).trim();
        }
    }
}
