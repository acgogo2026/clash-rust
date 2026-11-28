package io.github.clashverge.android;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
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

    JSONObject proxies() throws Exception {
        JSONObject result = request("GET", "/proxies", null);
        JSONObject proxies = result.getJSONObject("proxies");
        JSONObject providers = request("GET", "/providers/proxies", null).getJSONObject("providers");
        for (Iterator<String> names = providers.keys(); names.hasNext();) {
            String providerName = names.next();
            JSONObject provider = providers.getJSONObject(providerName);
            // Compatible providers repeat the top-level proxies already returned above.
            if ("Compatible".equals(provider.optString("vehicleType"))) continue;
            JSONArray nodes = provider.optJSONArray("proxies");
            if (nodes == null) continue;
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject node = nodes.getJSONObject(i);
                String name = node.getString("name");
                JSONObject existing = proxies.optJSONObject(name);
                if (existing != null) {
                    existing.put("testable", false);
                    existing.put("testError", "多个节点使用相同名称，请修改订阅中的节点名称后再测速");
                    continue;
                }
                JSONObject summary = new JSONObject();
                for (String key : new String[] {"name", "type", "history", "all", "now"}) {
                    if (node.has(key)) summary.put(key, node.get(key));
                }
                summary.put("provider", providerName);
                proxies.put(name, summary);
            }
        }
        return result;
    }

    JSONObject testProxy(String name) throws Exception {
        JSONObject node = proxies().getJSONObject("proxies").optJSONObject(name);
        if (node == null) throw new IOException("节点不存在，请刷新后重试");
        if (!node.optBoolean("testable", true)) throw new IOException(node.getString("testError"));
        String provider = node.optString("provider");
        String path = provider.isEmpty() ? "/proxies/" + segment(name) + "/delay"
            : "/providers/proxies/" + segment(provider) + "/" + segment(name) + "/healthcheck";
        return request("GET", path + "?timeout=5000&url=" + segment("https://www.gstatic.com/generate_204"), null);
    }

    void restoreSelections(Map<String, String> selections) throws Exception {
        if (selections.isEmpty()) return;
        JSONObject proxies = request("GET", "/proxies", null).getJSONObject("proxies");
        for (Map.Entry<String, String> entry : selections.entrySet()) {
            JSONObject group = proxies.optJSONObject(entry.getKey());
            if (group == null || !"Selector".equals(group.optString("type"))) continue;
            JSONArray options = group.optJSONArray("all");
            if (options == null || entry.getValue().equals(group.optString("now"))) continue;
            for (int i = 0; i < options.length(); i++) {
                if (entry.getValue().equals(options.optString(i))) {
                    request("PUT", "/proxies/" + segment(entry.getKey()), new JSONObject().put("name", entry.getValue()));
                    break;
                }
            }
        }
    }

    boolean providersReady(Map<?, ?> expected) throws Exception {
        if (expected.isEmpty()) return true;
        JSONObject loaded = request("GET", "/providers/proxies", null).optJSONObject("providers");
        if (loaded == null) return false;
        for (Map.Entry<?, ?> entry : expected.entrySet()) {
            JSONObject provider = loaded.optJSONObject(String.valueOf(entry.getKey()));
            if (provider == null) return false;
            if (entry.getValue() instanceof Map<?, ?> configuration && "http".equals(configuration.get("type"))) {
                // Failed downloads can still provide explicitly configured payload fallbacks.
                JSONArray proxies = provider.optJSONArray("proxies");
                if (proxies == null || proxies.length() == 0) return false;
            }
        }
        return true;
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
