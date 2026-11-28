package io.github.clashverge.android;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class CoreClient {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .proxy(java.net.Proxy.NO_PROXY)
        .build();
    private final int port;
    private final String secret;

    CoreClient(int port, String secret) {
        this.port = port;
        this.secret = secret;
    }

    JSONObject request(String method, String path, JSONObject body) throws Exception {
        RequestBody payload = body == null ? null : RequestBody.create(body.toString(), JSON);
        Request request = new Request.Builder()
            .url("http://127.0.0.1:" + port + path)
            .header("Authorization", "Bearer " + secret)
            .method(method, payload)
            .build();
        try (Response response = HTTP.newCall(request).execute()) {
            if (!response.isSuccessful()) throw new IOException("Core request failed (HTTP " + response.code() + ")");
            ResponseBody responseBody = response.body();
            if (responseBody == null || response.code() == 204) return new JSONObject();
            try (InputStream stream = responseBody.byteStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (output.size() + count > RuntimeConfig.MAX_BYTES) throw new IOException("Core response exceeds 8 MiB");
                    output.write(buffer, 0, count);
                }
                String content = output.toString(StandardCharsets.UTF_8.name());
                return content.isBlank() ? new JSONObject() : new JSONObject(content);
            }
        }
    }

    static String segment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
