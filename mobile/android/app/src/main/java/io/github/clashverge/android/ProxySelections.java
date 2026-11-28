package io.github.clashverge.android;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

final class ProxySelections {
    private ProxySelections() {}

    static String sourceHash(String source) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    static JSONObject fromProxies(JSONObject response) throws Exception {
        JSONObject result = new JSONObject();
        JSONObject proxies = response.getJSONObject("proxies");
        for (Iterator<String> names = proxies.keys(); names.hasNext();) {
            String name = names.next();
            JSONObject proxy = proxies.getJSONObject(name);
            if (!"Selector".equals(proxy.optString("type"))) continue;
            String selected = proxy.optString("now", "");
            JSONArray options = proxy.optJSONArray("all");
            if (options == null || selected.isEmpty()) continue;
            for (int i = 0; i < options.length(); i++) {
                if (selected.equals(options.optString(i))) {
                    result.put(name, selected);
                    break;
                }
            }
        }
        return result;
    }

    static JSONObject restore(String stored, String sourceHash) throws Exception {
        if (stored == null) return new JSONObject();
        JSONObject saved = new JSONObject(stored);
        if (!sourceHash.equals(saved.getString("sourceHash"))) return new JSONObject();
        JSONObject selections = saved.getJSONObject("selections");
        toMap(selections);
        return selections;
    }

    static Map<String, String> toMap(JSONObject selections) throws Exception {
        Map<String, String> result = new TreeMap<>();
        for (Iterator<String> names = selections.keys(); names.hasNext();) {
            String name = names.next();
            Object selected = selections.get(name);
            if (!(selected instanceof String value) || value.isEmpty()) {
                throw new IllegalArgumentException("Saved proxy selection must be a nonempty name");
            }
            result.put(name, value);
        }
        return result;
    }
}
