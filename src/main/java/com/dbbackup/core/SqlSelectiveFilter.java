package com.dbbackup.core;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Streaming SQL dump filter for selective table restoration from plain SQL dumps
 * (MySQL, PostgreSQL plain SQL, SQLite .dump).
 */
public final class SqlSelectiveFilter {

    private static final Pattern TABLE_STMT_PATTERN = Pattern.compile(
            "^\\s*(?:DROP\\s+TABLE(?:\\s+IF\\s+EXISTS)?|"
                    + "CREATE\\s+(?:TEMPORARY\\s+)?TABLE(?:\\s+IF\\s+NOT\\s+EXISTS)?|"
                    + "ALTER\\s+TABLE(?:\\s+ONLY)?|"
                    + "LOCK\\s+TABLES|"
                    + "INSERT\\s+(?:OR\\s+\\w+\\s+|IGNORE\\s+)?INTO|"
                    + "REPLACE\\s+INTO|"
                    + "COPY)\\s+"
                    + "([^\\s(;]+)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern INDEX_ON_PATTERN = Pattern.compile(
            "^\\s*CREATE\\s+(?:UNIQUE\\s+)?INDEX(?:\\s+IF\\s+NOT\\s+EXISTS)?\\s+[^\\s]+\\s+ON\\s+([^\\s(;]+)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern MYSQL_TABLE_COMMENT = Pattern.compile(
            "^--\\s+Table structure for table\\s+[`\"']?([^`\"'\\s]+)[`\"']?",
            Pattern.CASE_INSENSITIVE);

    private SqlSelectiveFilter() {}

    public static void filterSqlFile(
            Path sourceSql,
            Path destSql,
            List<String> targetTables,
            boolean dropExisting) throws IOException {
        Set<String> wanted = new HashSet<>();
        for (String t : targetTables) {
            if (t != null && !t.isBlank()) {
                wanted.add(stripQuotesAndSchema(t).toLowerCase(Locale.ROOT));
            }
        }

        Path parent = destSql.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        try (BufferedReader reader = Files.newBufferedReader(sourceSql, StandardCharsets.UTF_8);
             BufferedWriter writer = Files.newBufferedWriter(destSql, StandardCharsets.UTF_8)) {

            if (dropExisting) {
                for (String t : targetTables) {
                    String clean = stripQuotesAndSchema(t);
                    writer.write("DROP TABLE IF EXISTS " + quoteIfSimple(clean) + ";");
                    writer.newLine();
                }
            }

            String line;
            boolean inCopyBlock = false;
            boolean copyWanted = false;
            StringBuilder currentStatement = new StringBuilder();
            boolean inMultiLineTableStmt = false;

            while ((line = reader.readLine()) != null) {
                if (inCopyBlock) {
                    if (copyWanted) {
                        writer.write(line);
                        writer.newLine();
                    }
                    if ("\\.".equals(line)) {
                        inCopyBlock = false;
                        copyWanted = false;
                    }
                    continue;
                }

                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }

                if (trimmed.startsWith("--")) {
                    Matcher commentMatch = MYSQL_TABLE_COMMENT.matcher(trimmed);
                    if (commentMatch.find()) {
                        String tbl = stripQuotesAndSchema(commentMatch.group(1)).toLowerCase(Locale.ROOT);
                        if (wanted.contains(tbl)) {
                            writer.write(line);
                            writer.newLine();
                        }
                    }
                    continue;
                }

                // Preserve session/transaction setup statements
                if (!inMultiLineTableStmt && isSessionOrTransactionLine(trimmed)) {
                    writer.write(line);
                    writer.newLine();
                    continue;
                }

                if (!inMultiLineTableStmt) {
                    currentStatement.setLength(0);
                }
                currentStatement.append(line).append('\n');

                String stmtText = currentStatement.toString();
                if (isCopyStart(stmtText)) {
                    String tbl = extractTableName(stmtText);
                    inCopyBlock = true;
                    copyWanted = tbl != null && wanted.contains(tbl.toLowerCase(Locale.ROOT));
                    if (copyWanted) {
                        writer.write(stmtText);
                    }
                    currentStatement.setLength(0);
                    inMultiLineTableStmt = false;
                    continue;
                }

                if (statementEndsOnLine(trimmed)) {
                    String tbl = extractTableName(stmtText);
                    if (tbl != null && wanted.contains(tbl.toLowerCase(Locale.ROOT))) {
                        writer.write(stmtText);
                    }
                    currentStatement.setLength(0);
                    inMultiLineTableStmt = false;
                } else {
                    inMultiLineTableStmt = true;
                }
            }
        }
    }

    private static boolean isSessionOrTransactionLine(String trimmed) {
        String upper = trimmed.toUpperCase(Locale.ROOT);
        return upper.startsWith("SET ")
                || upper.startsWith("PRAGMA ")
                || upper.equals("BEGIN;")
                || upper.equals("BEGIN TRANSACTION;")
                || upper.equals("COMMIT;")
                || (upper.startsWith("/*!") && upper.contains(" SET "))
                || upper.startsWith("SELECT PG_CATALOG.SET_CONFIG");
    }

    private static boolean isCopyStart(String stmt) {
        String upper = stmt.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("COPY ") && upper.contains("FROM STDIN;");
    }

    private static boolean statementEndsOnLine(String trimmed) {
        return trimmed.endsWith(";");
    }

    static String extractTableName(String statement) {
        Matcher m = TABLE_STMT_PATTERN.matcher(statement);
        if (m.find()) {
            return stripQuotesAndSchema(m.group(1));
        }
        Matcher idx = INDEX_ON_PATTERN.matcher(statement);
        if (idx.find()) {
            return stripQuotesAndSchema(idx.group(1));
        }
        return null;
    }

    private static String stripQuotesAndSchema(String identifier) {
        String s = identifier.trim();
        int dot = s.lastIndexOf('.');
        if (dot >= 0 && dot < s.length() - 1) {
            s = s.substring(dot + 1);
        }
        if ((s.startsWith("`") && s.endsWith("`"))
                || (s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("[") && s.endsWith("]"))) {
            s = s.substring(1, s.length() - 1);
        }
        return s.replace("`", "").replace("\"", "");
    }

    private static String quoteIfSimple(String name) {
        if (name.matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
}
