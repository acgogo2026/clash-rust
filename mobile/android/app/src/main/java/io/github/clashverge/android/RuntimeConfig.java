package io.github.clashverge.android;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.NodeId;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class RuntimeConfig {
    static final int MAX_BYTES = 8 * 1024 * 1024;
    static final String TUN_ADDRESS = "172.19.0.1";
    static final String DNS_ADDRESS = "172.19.0.2";
    static final String TUN_ADDRESS_V6 = "fdfe:dcba:9876::1";
    private static final Set<String> CONTENT_KEYS = Set.of(
        "proxies", "proxy-groups", "rules", "sub-rules", "hosts", "sniffer", "global-client-fingerprint",
        "global-ua", "geodata-mode", "geodata-loader", "geosite-matcher", "geo-auto-update",
        "geo-update-interval", "geox-url", "tcp-concurrent", "unified-delay"
    );

    private RuntimeConfig() {}

    static Object loadDocument(String content) {
        if (content == null || content.isBlank() || content.length() > MAX_BYTES) {
            throw new IllegalArgumentException("Configuration is empty or exceeds 8 MiB");
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(50);
        options.setNestingDepthLimit(50);
        options.setCodePointLimit(MAX_BYTES);
        Object parsed;
        try {
            DumperOptions dumper = new DumperOptions();
            Resolver resolver = new Resolver() {
                @Override
                public Tag resolve(NodeId kind, String value, boolean implicit) {
                    Tag tag = super.resolve(kind, value, implicit);
                    // Mihomo's yaml.v3 treats YAML 1.1 yes/no/on/off and base-60 numbers as strings.
                    if (Tag.BOOL.equals(tag) && !value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) return Tag.STR;
                    if ((Tag.INT.equals(tag) || Tag.FLOAT.equals(tag)) && value.contains(":")) return Tag.STR;
                    // Configuration credentials must not be reformatted as Java dates.
                    if (Tag.TIMESTAMP.equals(tag)) return Tag.STR;
                    return tag;
                }
            };
            parsed = new Yaml(new SafeConstructor(options), new Representer(dumper), dumper, options, resolver).load(content);
        } catch (YAMLException error) {
            throw new IllegalArgumentException("Invalid YAML: check indentation, duplicate keys and value types");
        }
        return parsed;
    }

    static Map<String, Object> parse(String content) {
        Map<String, Object> config = stringMap(loadDocument(content), "Configuration must be a YAML mapping");
        if (!config.containsKey("proxies") && !config.containsKey("proxy-providers") && !config.containsKey("rules")) {
            throw new IllegalArgumentException("Import a Clash YAML configuration containing proxies, proxy-providers or rules");
        }
        if (config.containsKey("proxies") && !(config.get("proxies") instanceof List<?>)) {
            throw new IllegalArgumentException("proxies must be a list");
        }
        if (config.containsKey("proxy-groups") && !(config.get("proxy-groups") instanceof List<?>)) {
            throw new IllegalArgumentException("proxy-groups must be a list");
        }
        if (config.get("proxy-groups") instanceof List<?> groups) {
            for (Object value : groups) {
                Map<String, Object> group = stringMap(value, "Invalid proxy group");
                if ("relay".equals(group.get("type"))) {
                    throw new IllegalArgumentException("当前内核不支持 relay，请在出口节点使用 dialer-proxy 指向入口节点或入口组");
                }
            }
        }
        return config;
    }

    static String build(String source, String mode, boolean ipv6, int port, String secret) {
        if (!Set.of("rule", "global", "direct").contains(mode)) {
            throw new IllegalArgumentException("Unknown proxy mode");
        }
        Map<String, Object> input = parse(source);
        Map<String, Object> output = new LinkedHashMap<>();
        for (String key : CONTENT_KEYS) {
            if (input.containsKey(key)) output.put(key, input.get(key));
        }
        for (String key : List.of("proxy-providers", "rule-providers")) {
            if (input.containsKey(key)) output.put(key, providers(input.get(key), key));
        }
        output.put("mode", mode);
        output.put("log-level", "info");
        output.put("ipv6", ipv6);
        output.put("allow-lan", false);
        output.put("bind-address", "127.0.0.1");
        output.put("port", 0);
        output.put("socks-port", 0);
        output.put("mixed-port", 0);
        output.put("redir-port", 0);
        output.put("tproxy-port", 0);
        output.put("external-controller", "127.0.0.1:" + port);
        output.put("secret", secret);
        output.put("find-process-mode", "off");
        output.put("profile", Map.of("store-selected", true, "store-fake-ip", false));

        Map<String, Object> tun = new LinkedHashMap<>();
        tun.put("enable", true);
        tun.put("device", "verge-android");
        tun.put("file-descriptor", 3);
        tun.put("inet4-address", List.of(TUN_ADDRESS + "/30"));
        tun.put("inet6-address", ipv6 ? List.of(TUN_ADDRESS_V6 + "/126") : List.of());
        tun.put("stack", "gvisor");
        tun.put("mtu", 1500);
        tun.put("auto-route", false);
        tun.put("auto-detect-interface", false);
        tun.put("auto-redirect", false);
        tun.put("dns-hijack", List.of("any:53", "tcp://any:53"));
        output.put("tun", tun);

        Map<String, Object> dns = new LinkedHashMap<>();
        if (input.get("dns") instanceof Map<?, ?> inputDns) {
            for (String key : List.of("nameserver", "fallback", "fallback-filter", "nameserver-policy",
                    "proxy-server-nameserver", "proxy-server-nameserver-policy", "direct-nameserver", "direct-nameserver-follow-policy",
                    "use-hosts", "use-system-hosts",
                    "fake-ip-filter", "fake-ip-filter-mode", "default-nameserver", "respect-rules")) {
                if (inputDns.containsKey(key)) dns.put(key, inputDns.get(key));
            }
        }
        dns.put("enable", true);
        dns.put("ipv6", ipv6);
        dns.put("enhanced-mode", "fake-ip");
        dns.put("fake-ip-range", "198.18.0.1/16");
        dns.putIfAbsent("use-hosts", true);
        dns.putIfAbsent("default-nameserver", List.of("223.5.5.5", "1.1.1.1"));
        dns.putIfAbsent("nameserver", List.of("https://dns.alidns.com/dns-query", "https://1.1.1.1/dns-query"));
        dns.putIfAbsent("proxy-server-nameserver", List.of("https://dns.alidns.com/dns-query"));
        output.put("dns", dns);

        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        return new Yaml(options).dump(output);
    }

    static String buildTest(String source, boolean ipv6, int port, String secret) {
        return buildTest(source, ipv6, port, secret, Map.of());
    }

    static String buildTest(String source, boolean ipv6, int port, String secret, Map<String, String> selections) {
        Map<String, Object> input = parse(source);
        Map<String, Object> minimal = new LinkedHashMap<>();
        for (String key : List.of("proxies", "proxy-groups", "proxy-providers", "hosts",
                "global-client-fingerprint", "global-ua", "tcp-concurrent", "unified-delay")) {
            if (input.containsKey(key)) minimal.put(key, input.get(key));
        }
        minimal.put("rules", List.of("MATCH,DIRECT"));
        // Route-dependent DNS policies and geodata are unrelated to a direct node probe.
        Map<String, Object> dns = new LinkedHashMap<>();
        if (input.get("dns") instanceof Map<?, ?> originalDns) {
            for (String key : List.of("nameserver", "default-nameserver", "proxy-server-nameserver", "direct-nameserver",
                    "use-hosts", "use-system-hosts")) {
                if (originalDns.containsKey(key)) dns.put(key, originalDns.get(key));
            }
        }
        minimal.put("dns", dns);
        Map<String, Object> output = parse(build(new Yaml().dump(minimal), "rule", ipv6, port, secret));
        output.put("tun", Map.of("enable", false));
        output.put("profile", Map.of("store-selected", false, "store-fake-ip", false));
        output.put("geo-auto-update", false);
        output.put("log-level", "warning");
        Map<String, Object> testDns = stringMap(output.get("dns"), "Invalid test DNS");
        testDns.put("enhanced-mode", "redir-host");
        testDns.remove("fake-ip-range");
        output.put("dns", testDns);
        // dialer-proxy can depend on group routing, health checks and selected entries.
        if (!selections.isEmpty() && output.get("proxy-groups") instanceof List<?> groups) {
            List<Map<String, Object>> testGroups = new java.util.ArrayList<>();
            for (Object value : groups) {
                Map<String, Object> group = stringMap(value, "Invalid proxy group");
                String selected = selections.get(group.get("name"));
                if ("select".equals(group.get("type")) && selected != null) {
                    group.put("default-selected", selected);
                }
                testGroups.add(group);
            }
            output.put("proxy-groups", testGroups);
        }
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        return new Yaml(options).dump(output);
    }

    private static Map<String, Object> providers(Object value, String type) {
        Map<String, Object> providers = stringMap(value, type + " must be a mapping");
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : providers.entrySet()) {
            Map<String, Object> provider = new LinkedHashMap<>(stringMap(entry.getValue(), "Invalid provider"));
            Object providerType = provider.get("type");
            if ("file".equals(providerType)) {
                throw new IllegalArgumentException("Local file providers are not supported; use HTTP or inline providers");
            }
            if (!"http".equals(providerType) && !"inline".equals(providerType)) {
                throw new IllegalArgumentException("Providers must use http or inline type");
            }
            if ("http".equals(providerType)) {
                Object url = provider.get("url");
                if (!(url instanceof String) || !((String) url).startsWith("https://")) {
                    throw new IllegalArgumentException("Provider downloads require an HTTPS URL");
                }
                // Mihomo reads an existing cache before fetching; source changes must never reuse it.
                provider.put("path", providerPath(type, entry.getKey(), provider));
            } else {
                provider.remove("path");
            }
            result.put(entry.getKey(), provider);
        }
        return result;
    }

    private static String providerPath(String type, String name, Map<String, Object> provider) {
        String source = type + "\n" + name + "\n" + provider.get("url") + "\n"
            + provider.getOrDefault("format", "yaml") + "\n" + provider.getOrDefault("header", Map.of());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder();
            for (byte value : digest) key.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            return "./providers/" + type + "-" + key + ".cache";
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private static Map<String, Object> stringMap(Object value, String message) {
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException(message);
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException(message);
            result.put(key, entry.getValue());
        }
        return result;
    }
}
