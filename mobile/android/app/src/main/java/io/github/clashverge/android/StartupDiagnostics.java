package io.github.clashverge.android;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

final class StartupDiagnostics {
    private static final int TAIL_BYTES = 32 * 1024;
    private static final Pattern ERROR_LEVEL = Pattern.compile("(?:^|\\s)level=(?:error|fatal)(?:\\s|$)");
    private static final Pattern URL = Pattern.compile("(?i)[a-z][a-z0-9+.-]*://[^\\s\\\"'<>\\\\]+");
    private static final Pattern CREDENTIAL = Pattern.compile(
        "(?i)(\\b(?:password|secret|token|uuid)(?:\\\\?[\"'])?\\s*[:=]\\s*)"
            + "(?:\\\\\".*?\\\\\"|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|[^\\s,}\\]\"']+)");

    static String failure(File log, String fallback) {
        String latestError = "";
        boolean downloadingGeodata = false;
        for (String line : readTail(log).split("\n")) {
            String message = message(line.trim());
            if (message.contains("Start initial configuration in progress")
                || message.contains("Initial configuration complete")) {
                latestError = "";
                downloadingGeodata = false;
            }
            if (ERROR_LEVEL.matcher(line).find()) latestError = message;
            String lower = message.toLowerCase(Locale.ROOT);
            if (lower.contains("mmdb") || lower.contains("geoip.dat") || lower.contains("geosite.dat")
                || lower.contains("asn invalid")) {
                if (lower.contains("start download") || lower.contains("remove and download")) {
                    downloadingGeodata = true;
                } else if (lower.contains("download") && lower.contains("finish")) {
                    downloadingGeodata = false;
                }
            }
        }
        if (!latestError.isEmpty()) return redact(latestError);
        if (downloadingGeodata) {
            return "地理数据库下载未完成，Mihomo 尚未完成初始化。请检查网络；如订阅设置了自定义 geox-url，请检查数据库下载源是否可用。";
        }
        return redact(fallback);
    }

    static String readTail(File log) {
        if (log == null) return "";
        try (RandomAccessFile file = new RandomAccessFile(log, "r")) {
            long length = file.length();
            long offset = Math.max(0, length - TAIL_BYTES);
            file.seek(offset);
            byte[] bytes = new byte[(int) (length - offset)];
            file.readFully(bytes);
            String tail = new String(bytes, StandardCharsets.UTF_8);
            if (offset > 0) {
                int firstLine = tail.indexOf('\n');
                return firstLine < 0 ? "" : tail.substring(firstLine + 1);
            }
            return tail;
        } catch (IOException | SecurityException ignored) {
            return "";
        }
    }

    static String redact(String message) {
        if (message == null) return "";
        return CREDENTIAL.matcher(URL.matcher(message).replaceAll("[URL]")).replaceAll("$1[redacted]");
    }

    private static String message(String line) {
        int start = line.indexOf("msg=");
        if (start < 0) return line;
        String message = line.substring(start + 4);
        if (message.startsWith("\"")) {
            int end = message.lastIndexOf('"');
            if (end > 0) return message.substring(1, end);
        }
        return message;
    }
}
