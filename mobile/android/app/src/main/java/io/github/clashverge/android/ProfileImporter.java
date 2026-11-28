package io.github.clashverge.android;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ProfileImporter {
    private ProfileImporter() {}

    static String normalize(String input) {
        if (input == null || input.getBytes(StandardCharsets.UTF_8).length > RuntimeConfig.MAX_BYTES) {
            throw new IllegalArgumentException("导入内容不能超过 8 MB");
        }
        String content = input.strip();
        if (content.startsWith("\uFEFF")) content = content.substring(1).strip();
        if (content.isEmpty()) throw new IllegalArgumentException("请提供订阅、节点链接或配置文件");
        if (isLinks(content)) return generated(NodeLinks.parse(content));
        String compact = content.replaceAll("\\s", "");
        if (compact.matches("[A-Za-z0-9+/_=-]+")) {
            String decodedContent = "";
            try {
                byte[] decoded = Base64.getDecoder().decode(compact.replace('-', '+').replace('_', '/'));
                decodedContent = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(decoded)).toString().strip();
                if (decodedContent.startsWith("\uFEFF")) decodedContent = decodedContent.substring(1).strip();
            } catch (CharacterCodingException | IllegalArgumentException ignored) {
                // A scalar configuration may look like base64; report the format error below.
            }
            if (isLinks(decodedContent)) return generated(NodeLinks.parse(decodedContent));
        }
        Object document = RuntimeConfig.loadDocument(content);
        if (!(document instanceof Map<?, ?> mapping)) {
            throw new IllegalArgumentException("无法识别导入格式：支持 Clash YAML、节点链接、Base64 订阅和 sing-box/Xray JSON");
        }
        if (mapping.containsKey("outbounds")) return generated(JsonConfigImporter.convert(stringMap(mapping)));
        Map<String, Object> config = RuntimeConfig.parse(content);
        if (!config.containsKey("proxy-groups") && !config.containsKey("rules") && config.get("proxies") instanceof List<?> nodes) {
            Map<String, Object> generated = generatedConfig(proxyMaps(nodes), true);
            config.put("proxies", generated.get("proxies"));
            config.put("proxy-groups", generated.get("proxy-groups"));
            config.put("rules", generated.get("rules"));
        }
        return validated(dump(config));
    }

    static String exportLinks(String content) {
        Map<String, Object> config = RuntimeConfig.parse(content);
        if (config.containsKey("proxy-providers")) {
            throw new IllegalArgumentException("此配置含远程节点提供者，请导出 YAML 以保留完整订阅");
        }
        Object proxies = config.get("proxies");
        if (!(proxies instanceof List<?> nodes) || nodes.isEmpty()) throw new IllegalArgumentException("此配置没有可导出的节点");
        return NodeLinks.export(proxyMaps(nodes));
    }

    private static boolean isLinks(String content) {
        for (String line : content.split("\\R")) {
            String candidate = line.strip();
            if (candidate.isEmpty() || candidate.startsWith("#")) continue;
            return candidate.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
        }
        return false;
    }

    private static String generated(List<Map<String, Object>> nodes) {
        return validated(dump(generatedConfig(nodes, false)));
    }

    private static Map<String, Object> generatedConfig(List<Map<String, Object>> nodes, boolean preserveNames) {
        if (nodes.isEmpty()) throw new IllegalArgumentException("未找到可用的代理节点");
        List<Map<String, Object>> proxies = new ArrayList<>();
        List<String> names = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>(Set.of("DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE", "GLOBAL"));
        if (!preserveNames) used.add("PROXY");
        for (Map<String, Object> node : nodes) {
            Map<String, Object> proxy = new LinkedHashMap<>(node);
            String base = String.valueOf(proxy.getOrDefault("name", "Node"));
            if (preserveNames && (!(proxy.get("name") instanceof String) || base.isBlank() || used.contains(base))) {
                throw new IllegalArgumentException("YAML 节点名称必须非空、唯一且不能使用内核保留名称");
            }
            if (!preserveNames) base = base.strip();
            if (base.isEmpty()) base = "Node";
            String name = base;
            int suffix = 2;
            while (!used.add(name)) name = base + " (" + suffix++ + ")";
            proxy.put("name", name);
            names.add(name);
            proxies.add(proxy);
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("proxies", proxies);
        List<String> choices = new ArrayList<>(names);
        choices.add("DIRECT");
        String group = "PROXY";
        int groupSuffix = 2;
        while (names.contains(group)) group = "PROXY (" + groupSuffix++ + ")";
        config.put("proxy-groups", List.of(Map.of("name", group, "type", "select", "proxies", choices)));
        config.put("rules", List.of("MATCH," + group));
        return config;
    }

    private static List<Map<String, Object>> proxyMaps(List<?> nodes) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object node : nodes) {
            if (!(node instanceof Map<?, ?> mapping)) throw new IllegalArgumentException("节点列表格式不正确");
            result.add(stringMap(mapping));
        }
        return result;
    }

    private static Map<String, Object> stringMap(Map<?, ?> mapping) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : mapping.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("配置字段名必须为字符串");
            result.put(key, entry.getValue());
        }
        return result;
    }

    private static String dump(Map<String, Object> config) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        return new Yaml(options).dump(config);
    }

    private static String validated(String content) {
        if (content.getBytes(StandardCharsets.UTF_8).length > RuntimeConfig.MAX_BYTES) {
            throw new IllegalArgumentException("转换后的配置超过 8 MB，请减少节点数量");
        }
        RuntimeConfig.build(content, "rule", false, 9090, "validation-only");
        return content;
    }
}
