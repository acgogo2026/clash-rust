package io.github.clashverge.android;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class StartupDiagnosticsTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void explainsTheObservedMmdbDownloadStall() throws Exception {
        File log = log("""
            level=info msg="Start initial configuration in progress"
            level=info msg="Geodata Loader mode: memconservative"
            level=warning msg="MMDB invalid, remove and download"
            """);
        String failure = StartupDiagnostics.failure(log, "Timed out");
        assertTrue(failure.contains("地理数据库下载未完成"));
        assertTrue(failure.contains("geox-url"));
        assertTrue(failure.contains("网络"));
    }

    @Test
    public void reportsTheLatestDirectErrorAndRedactsItsCredentials() throws Exception {
        File log = log("""
            level=warning msg="MMDB invalid, remove and download"
            level=error msg="Old error"
            level=fatal msg="Parse config error: download https://example.com/database?token=private failed; secret=controller-secret"
            """);
        String failure = StartupDiagnostics.failure(log, "Timed out");
        assertTrue(failure.contains("Parse config error"));
        assertFalse(failure.contains("Old error"));
        assertFalse(failure.contains("example.com"));
        assertFalse(failure.contains("controller-secret"));
        assertFalse(failure.contains("private"));
    }

    @Test
    public void ignoresCompletedDownloadsAndPreviousStartupAttempts() throws Exception {
        for (String completion : new String[]{
            "level=info msg=\"Initial configuration complete, total time: 5ms\"",
            "level=info msg=\"Start initial configuration in progress\""
        }) {
            File log = log("level=warning msg=\"MMDB invalid, remove and download\"\n" + completion + "\n");
            assertEquals("Timed out", StartupDiagnostics.failure(log, "Timed out"));
        }
        File log = log("level=info msg=\"Can't find GeoSite.dat, start download\"\n"
            + "level=info msg=\"Download GeoSite.dat finish\"\n");
        assertEquals("Timed out", StartupDiagnostics.failure(log, "Timed out"));
    }

    @Test
    public void redactsPlainJsonAndLogQuotedCredentials() {
        for (String input : new String[]{
            "password=plain-secret token: plain-token uuid=private-uuid secret=controller-secret",
            "{\"password\": \"secret with spaces\", \"token\":\"token-value\"}",
            "password=\\\"secret with spaces\\\" uuid=\\\"private-uuid\\\"",
            "{\\\"secret\\\":\\\"secret with spaces\\\"}",
            "Download HTTPS://example.com/private/subscription?token=secret-value"
        }) {
            String redacted = StartupDiagnostics.redact(input);
            assertFalse(redacted, redacted.contains("plain-secret"));
            assertFalse(redacted, redacted.contains("plain-token"));
            assertFalse(redacted, redacted.contains("private-uuid"));
            assertFalse(redacted, redacted.contains("controller-secret"));
            assertFalse(redacted, redacted.contains("secret with spaces"));
            assertFalse(redacted, redacted.contains("token-value"));
            assertFalse(redacted, redacted.contains("example.com"));
        }
    }

    @Test
    public void boundsTheLogTailAndKeepsTheLatestCompleteLine() throws Exception {
        String latest = "level=fatal msg=\"latest failure\"\n";
        File log = log("level=error msg=\"historical failure\"\n" + "x".repeat(40 * 1024) + "\n" + latest);
        String tail = StartupDiagnostics.readTail(log);
        assertTrue(tail.getBytes(StandardCharsets.UTF_8).length <= 32 * 1024);
        assertTrue(tail.endsWith(latest));
        assertFalse(tail.contains("historical failure"));
        assertEquals("latest failure", StartupDiagnostics.failure(log, "Timed out"));
    }

    @Test
    public void missingOrUnreadableLogsUseTheRedactedFallback() {
        for (File log : new File[]{null, new File(temporary.getRoot(), "missing.log"), temporary.getRoot()}) {
            assertEquals("", StartupDiagnostics.readTail(log));
            assertEquals("Failed: token=[redacted]", StartupDiagnostics.failure(log, "Failed: token=private"));
        }
    }

    private File log(String content) throws Exception {
        File file = temporary.newFile();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }
}
