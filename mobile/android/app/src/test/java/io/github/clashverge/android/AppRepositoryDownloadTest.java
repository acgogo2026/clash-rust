package io.github.clashverge.android;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

import static org.junit.Assert.*;

public class AppRepositoryDownloadTest {
    private static final String URL = "https://example.com/subscribe/path%2Fpart"
        + "?token=private%2Ftoken+part%2Bvalue&flag=meta&filter=one&filter=two";
    private static final MediaType YAML = MediaType.get("application/yaml; charset=utf-8");

    @Test public void downloadPreservesEncodedPathQueryAndUtf8Body() throws Exception {
        String content = "proxies: []\n# 配置内容\n";
        AtomicReference<Request> captured = new AtomicReference<>();
        OkHttpClient client = responding(200, ResponseBody.create(content, YAML), captured);
        assertEquals(content, AppRepository.download(URL, client));
        assertEquals("/subscribe/path%2Fpart", captured.get().url().encodedPath());
        assertEquals("token=private%2Ftoken+part%2Bvalue&flag=meta&filter=one&filter=two",
            captured.get().url().encodedQuery());
        assertEquals(List.of("one", "two"), captured.get().url().queryParameterValues("filter"));
        assertEquals("GET", captured.get().method());
    }

    @Test public void downloadAdvertisesTheBundledMetaCoreVersion() throws Exception {
        AtomicReference<Request> captured = new AtomicReference<>();
        AppRepository.download(URL, responding(200, ResponseBody.create("proxies: []", YAML), captured));
        assertEquals("clash.meta/v1.19.34-android.1", captured.get().header("User-Agent"));
    }

    @Test public void notFoundKeepsStatusWithoutLeakingUrlOrResponseBody() {
        AtomicReference<Request> captured = new AtomicReference<>();
        IOException failure = assertThrows(IOException.class, () -> AppRepository.download(URL,
            responding(404, ResponseBody.create("Error for private-token: " + URL, YAML), captured)));
        assertTrue(failure.getMessage().contains("404"));
        assertFalse(failure.getMessage().contains("private-token"));
        assertFalse(failure.getMessage().contains(URL));
        assertFalse(failure.getMessage().contains("Error for"));
        assertNull(failure.getCause());
    }

    @Test public void downloadAcceptsExactlyEightMiB() throws Exception {
        byte[] bytes = new byte[RuntimeConfig.MAX_BYTES];
        java.util.Arrays.fill(bytes, (byte) 'x');
        String content = AppRepository.download(URL,
            responding(200, ResponseBody.create(bytes, YAML), new AtomicReference<>()));
        assertEquals(RuntimeConfig.MAX_BYTES, content.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test public void malformedUtf8CannotSilentlyChangeSubscriptionCredentials() {
        byte[] invalid = new byte[] {'p', ':', (byte) 0xC3, (byte) 0x28};
        IOException failure = assertThrows(IOException.class, () -> AppRepository.download(URL,
            responding(200, ResponseBody.create(invalid, YAML), new AtomicReference<>())));
        assertEquals("Subscription is not valid UTF-8", failure.getMessage());
    }

    @Test public void oversizedBodiesAreRejectedWithKnownOrUnknownLength() {
        for (long length : new long[] {RuntimeConfig.MAX_BYTES + 1L, -1}) {
            Buffer data = new Buffer().write(new byte[RuntimeConfig.MAX_BYTES + 1]);
            ResponseBody body = ResponseBody.create(data, YAML, length);
            IOException failure = assertThrows(IOException.class, () -> AppRepository.download(URL,
                responding(200, body, new AtomicReference<>())));
            assertEquals("Subscription exceeds 8 MiB", failure.getMessage());
        }
    }

    @Test public void invalidOrUnencryptedUrlsFailBeforeMakingARequest() {
        for (String address : List.of("http://example.com/subscribe?token=private-token",
                "https://user:private-token@example.com/subscribe", "not a URL?token=private-token")) {
            AtomicReference<Request> captured = new AtomicReference<>();
            IOException failure = assertThrows(IOException.class, () -> AppRepository.download(address,
                responding(200, ResponseBody.create("proxies: []", YAML), captured)));
            assertNull(captured.get());
            assertFalse(failure.getMessage().contains("private-token"));
        }
    }

    private static OkHttpClient responding(int status, ResponseBody body, AtomicReference<Request> captured) {
        return new OkHttpClient.Builder().addInterceptor(chain -> {
            captured.set(chain.request());
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message(status == 200 ? "OK" : "Not Found").body(body).build();
        }).build();
    }
}
