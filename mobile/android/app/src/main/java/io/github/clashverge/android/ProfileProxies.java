package io.github.clashverge.android;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ProfileProxies {
    private ProfileProxies() {}

    static Map<String, Object> preview(String source, File coreDirectory) {
        Map<String, Object> config = RuntimeConfig.parse(RuntimeConfig.build(source, "rule", false, 9090, "preview"));
        Map<String, Object> proxies = new LinkedHashMap<>();
        for (String name : List.of("DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE")) {
            proxies.put(name, summary(name, name));
        }
        List<String> direct = addNodes(config.getOrDefault("proxies", List.of()), proxies);
        Map<String, Map<?, ?>> groups = new LinkedHashMap<>();
        for (Object value : (List<?>) config.getOrDefault("proxy-groups", List.of())) {
            if (!(value instanceof Map<?, ?> group) || !(group.get("name") instanceof String name) || name.isBlank()) continue;
            if (proxies.containsKey(name)) continue;
            groups.put(name, group);
            proxies.put(name, summary(name, group.get("type")));
        }

        Map<String, List<String>> providerNodes = new LinkedHashMap<>();
        Set<String> unavailableProviders = new LinkedHashSet<>();
        Map<?, ?> providers = config.get("proxy-providers") instanceof Map<?, ?> mapping ? mapping : Map.of();
        for (Map.Entry<?, ?> entry : providers.entrySet()) {
            String name = String.valueOf(entry.getKey());
            try {
                Map<?, ?> provider = (Map<?, ?>) entry.getValue();
                if (hasTransforms(provider) || provider.containsKey("override") || provider.containsKey("age-secret-key")) {
                    throw new IllegalArgumentException("Provider needs the core to resolve its nodes");
                }
                Object nodes = "inline".equals(provider.get("type")) ? provider.get("payload")
                    : cachedNodes(coreDirectory, provider.get("path"));
                providerNodes.put(name, addNodes(nodes, proxies));
            } catch (IOException | IllegalArgumentException error) {
                unavailableProviders.add(name);
            }
        }

        Set<String> unavailableGroups = new LinkedHashSet<>();
        Set<String> displayed = new LinkedHashSet<>();
        for (Map.Entry<String, Map<?, ?>> entry : groups.entrySet()) {
            String name = entry.getKey();
            Map<?, ?> group = entry.getValue();
            Set<String> members = new LinkedHashSet<>();
            if (hasTransforms(group)) {
                unavailableGroups.add(name);
            } else {
                for (String member : names(group.get("proxies"))) {
                    if (proxies.containsKey(member) && !member.equals(name)) members.add(member);
                    else unavailableGroups.add(name);
                }
                if (Boolean.TRUE.equals(group.get("include-all")) || Boolean.TRUE.equals(group.get("include-all-proxies"))) members.addAll(direct);
                List<String> used = Boolean.TRUE.equals(group.get("include-all")) || Boolean.TRUE.equals(group.get("include-all-providers"))
                    ? providers.keySet().stream().map(String::valueOf).toList() : names(group.get("use"));
                for (String provider : used) {
                    List<String> nodes = providerNodes.get(provider);
                    if (nodes == null) unavailableGroups.add(name);
                    else members.addAll(nodes);
                }
            }
            Map<String, Object> summary = summary(name, group.get("type"));
            summary.put("all", new ArrayList<>(members));
            proxies.put(name, summary);
            displayed.addAll(members);
        }
        if (!groups.containsKey("GLOBAL")) {
            List<String> members = new ArrayList<>(List.of("DIRECT", "REJECT"));
            for (String node : direct) {
                Object type = ((Map<?, ?>) proxies.get(node)).get("type");
                if (!"Pass".equals(type) && !"Pass-rule".equals(type)) members.add(node);
            }
            members.addAll(groups.keySet());
            Map<String, Object> global = summary("GLOBAL", "select");
            global.put("all", members);
            proxies.put("GLOBAL", global);
            displayed.addAll(members);
        }
        Set<String> remaining = new LinkedHashSet<>(direct);
        for (List<String> nodes : providerNodes.values()) remaining.addAll(nodes);
        remaining.removeAll(displayed);
        if (!remaining.isEmpty()) {
            String name = "全部节点";
            for (int suffix = 2; proxies.containsKey(name); suffix++) name = "全部节点 (" + suffix + ")";
            Map<String, Object> all = summary(name, "Offline");
            all.put("all", new ArrayList<>(remaining));
            proxies.put(name, all);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("proxies", proxies);
        result.put("offline", true);
        result.put("providerCount", providers.size());
        result.put("unavailableProviders", new ArrayList<>(unavailableProviders));
        result.put("unavailableGroups", new ArrayList<>(unavailableGroups));
        return result;
    }

    private static Object cachedNodes(File directory, Object relativePath) throws IOException {
        if (directory == null || !(relativePath instanceof String path)
                || !path.matches("\\./providers/proxy-providers-[0-9a-f]{64}\\.cache")) throw new IOException("Provider cache unavailable");
        File root = directory.getCanonicalFile();
        File cache = new File(directory, path).getCanonicalFile();
        if (!cache.toPath().startsWith(root.toPath()) || !cache.isFile() || cache.length() > RuntimeConfig.MAX_BYTES) {
            throw new IOException("Provider cache unavailable");
        }
        byte[] bytes;
        try (InputStream stream = Files.newInputStream(cache.toPath())) {
            bytes = stream.readNBytes(RuntimeConfig.MAX_BYTES + 1);
        }
        if (bytes.length > RuntimeConfig.MAX_BYTES) throw new IOException("Provider cache too large");
        String content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        return RuntimeConfig.parse(ProfileImporter.normalize(content)).get("proxies");
    }

    private static List<String> addNodes(Object value, Map<String, Object> proxies) {
        if (!(value instanceof List<?> nodes)) throw new IllegalArgumentException("Proxy list unavailable");
        Map<String, Object> additions = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        for (Object item : nodes) {
            if (!(item instanceof Map<?, ?> node) || !(node.get("name") instanceof String name) || name.isBlank()
                    || !(node.get("type") instanceof String type) || type.isBlank()) {
                throw new IllegalArgumentException("Proxy summary unavailable");
            }
            if (proxies.containsKey(name) || additions.containsKey(name)) {
                throw new IllegalArgumentException("Duplicate proxy names need the core to resolve them");
            }
            additions.put(name, summary(name, type));
            names.add(name);
        }
        proxies.putAll(additions);
        return names;
    }

    private static List<String> names(Object value) {
        if (!(value instanceof List<?> values)) return List.of();
        List<String> result = new ArrayList<>();
        for (Object item : values) if (item instanceof String name) result.add(name);
        return result;
    }

    private static boolean hasTransforms(Map<?, ?> mapping) {
        for (String key : List.of("filter", "exclude-filter", "exclude-type")) {
            if (mapping.containsKey(key) && !"".equals(mapping.get(key))) return true;
        }
        return false;
    }

    private static Map<String, Object> summary(String name, Object typeValue) {
        String type = typeValue instanceof String text ? text : "Proxy";
        type = switch (type.toLowerCase(java.util.Locale.ROOT)) {
            case "select" -> "Selector";
            case "url-test" -> "URLTest";
            case "load-balance" -> "LoadBalance";
            case "ss" -> "Shadowsocks";
            case "ssr" -> "ShadowsocksR";
            case "vmess" -> "Vmess";
            case "vless" -> "Vless";
            case "hysteria2", "hy2" -> "Hysteria2";
            default -> type.isEmpty() ? "Proxy" : type.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + type.substring(1).toLowerCase(java.util.Locale.ROOT);
        };
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name);
        result.put("type", type);
        return result;
    }
}
