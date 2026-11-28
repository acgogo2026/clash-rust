package io.github.clashverge.android;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class JsonConfigImporter {
    private static final Set<String> SING_IGNORED = Set.of("direct", "block", "dns", "selector", "urltest");
    private static final Set<String> XRAY_IGNORED = Set.of("freedom", "blackhole", "dns");

    private JsonConfigImporter() {}

    static List<Map<String, Object>> convert(Map<String, Object> config) {
        List<?> outbounds = list(config.get("outbounds"), "JSON 配置缺少 outbounds 数组");
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < outbounds.size(); i++) {
            try {
                Map<String, Object> outbound = map(outbounds.get(i));
                if (outbound.containsKey("type")) {
                    if (!SING_IGNORED.contains(text(outbound, "type", ""))) result.add(singBox(outbound, i + 1));
                } else if (outbound.containsKey("protocol")) {
                    if (!XRAY_IGNORED.contains(text(outbound, "protocol", ""))) result.addAll(xray(outbound, i + 1));
                } else {
                    throw error("缺少 type 或 protocol");
                }
            } catch (IllegalArgumentException failure) {
                throw error("第 " + (i + 1) + " 个出站：" + failure.getMessage());
            }
        }
        if (result.isEmpty()) throw error("JSON 中没有可导入的代理节点；直连、阻断、DNS 和策略组不作为节点导入");
        return result;
    }

    private static Map<String, Object> singBox(Map<String, Object> source, int index) {
        String protocol = text(source, "type", "");
        String type = switch (protocol) {
            case "shadowsocks" -> "ss";
            case "socks" -> "socks5";
            case "vmess", "vless", "trojan", "hysteria2", "tuic", "anytls", "http" -> protocol;
            default -> throw error("暂不支持此 sing-box 协议，请使用 Clash/Mihomo YAML");
        };
        allowed(source, Set.of("type", "tag", "server", "server_port", "uuid", "password", "method", "security",
            "alter_id", "flow", "packet_encoding", "tls", "transport", "network", "multiplex", "detour",
            "plugin", "plugin_opts", "udp_over_tcp", "username", "version", "up_mbps", "down_mbps", "obfs",
            "congestion_control", "udp_relay_mode", "udp_over_stream", "zero_rtt_handshake", "heartbeat",
            "idle_session_check_interval", "idle_session_timeout", "min_idle_session", "tcp_fast_open",
            "global_padding", "authenticated_length"), "sing-box 出站");
        unsupported(source, "detour", "plugin", "plugin_opts");
        disabledOnly(source.get("multiplex"), "multiplex");
        Map<String, Object> proxy = base(type, source, "server", "server_port", "sing-box " + index);
        if (source.containsKey("tcp_fast_open")) proxy.put("tfo", bool(source, "tcp_fast_open", false));
        String network = text(source, "network", "");
        if (!network.isEmpty() && (!network.equals("tcp") || Set.of("tuic", "hysteria2").contains(type))) {
            throw error("暂不支持此 network 限制，请使用 Clash/Mihomo YAML");
        }
        if (!type.equals("http")) proxy.put("udp", !network.equals("tcp"));
        switch (type) {
            case "ss" -> {
                proxy.put("cipher", required(source, "method"));
                proxy.put("password", required(source, "password"));
                udpOverTcp(source.get("udp_over_tcp"), proxy);
                unsupported(source, "tls", "transport");
            }
            case "vmess", "vless" -> {
                proxy.put("uuid", required(source, "uuid"));
                if (type.equals("vmess")) {
                    proxy.put("cipher", text(source, "security", "auto"));
                    proxy.put("alterId", integer(source.getOrDefault("alter_id", 0), "alter_id", 0, 65535));
                    copyBoolean(source, "global_padding", proxy, "global-padding");
                    copyBoolean(source, "authenticated_length", proxy, "authenticated-length");
                } else {
                    copyText(source, "flow", proxy, "flow");
                }
                if (source.containsKey("packet_encoding")) {
                    String encoding = text(source, "packet_encoding", "");
                    if (!Set.of("", "packetaddr", "xudp").contains(encoding) || (type.equals("vless") && encoding.isEmpty())) {
                        throw error("此 packet_encoding 无法可靠转换，请使用 Clash/Mihomo YAML");
                    }
                    proxy.put("packet-encoding", encoding);
                } else if (type.equals("vless")) {
                    proxy.put("packet-encoding", "xudp");
                }
            }
            case "trojan", "anytls", "hysteria2" -> proxy.put("password", required(source, "password"));
            case "tuic" -> {
                proxy.put("uuid", required(source, "uuid"));
                proxy.put("password", text(source, "password", ""));
                proxy.put("congestion-controller", text(source, "congestion_control", "cubic"));
                copyText(source, "udp_relay_mode", proxy, "udp-relay-mode");
                copyBoolean(source, "udp_over_stream", proxy, "udp-over-stream");
                if (bool(source, "udp_over_stream", false)) proxy.put("udp-over-stream-version", 2);
                copyBoolean(source, "zero_rtt_handshake", proxy, "reduce-rtt");
                duration(source, "heartbeat", proxy, "heartbeat-interval", 1000);
            }
            case "socks5", "http" -> {
                if (type.equals("socks5") && !text(source, "version", "5").equals("5")) throw error("只支持 SOCKS5，不支持 SOCKS4");
                copyText(source, "username", proxy, "username");
                copyText(source, "password", proxy, "password");
                if (type.equals("socks5")) unsupported(source, "udp_over_tcp");
            }
        }
        if (type.equals("hysteria2")) {
            for (String rate : List.of("up", "down")) {
                if (source.containsKey(rate + "_mbps")) proxy.put(rate, integer(source.get(rate + "_mbps"), rate + "_mbps", 1, Integer.MAX_VALUE) + " Mbps");
            }
            Map<String, Object> obfs = optionalMap(source, "obfs");
            if (!obfs.isEmpty()) {
                allowed(obfs, Set.of("type", "password"), "Hysteria2 obfs");
                if (!text(obfs, "type", "").equals("salamander")) throw error("只支持 Hysteria2 salamander 混淆");
                proxy.put("obfs", "salamander");
                proxy.put("obfs-password", required(obfs, "password"));
            }
        }
        if (type.equals("anytls")) {
            duration(source, "idle_session_check_interval", proxy, "idle-session-check-interval", 1);
            duration(source, "idle_session_timeout", proxy, "idle-session-timeout", 1);
            if (source.containsKey("min_idle_session")) proxy.put("min-idle-session", integer(source.get("min_idle_session"), "min_idle_session", 0, Integer.MAX_VALUE));
        }
        if (!type.equals("ss")) applyTls(proxy, optionalMap(source, "tls"), Set.of("trojan", "hysteria2", "tuic", "anytls").contains(type));
        singTransport(proxy, optionalMap(source, "transport"));
        return proxy;
    }

    private static List<Map<String, Object>> xray(Map<String, Object> source, int index) {
        String type = switch (text(source, "protocol", "")) {
            case "shadowsocks" -> "ss";
            case "socks" -> "socks5";
            case "vmess", "vless", "trojan", "http" -> text(source, "protocol", "");
            default -> throw error("暂不支持此 Xray 协议，请使用 Clash/Mihomo YAML");
        };
        allowed(source, Set.of("protocol", "tag", "settings", "streamSettings", "mux", "proxySettings", "sendThrough", "targetStrategy"), "Xray 出站");
        unsupported(source, "proxySettings", "sendThrough");
        String target = text(source, "targetStrategy", "AsIs");
        if (!target.equals("AsIs")) throw error("暂不支持 Xray targetStrategy，请使用 Clash/Mihomo YAML");
        disabledOnly(source.get("mux"), "mux");
        Map<String, Object> settings = optionalMap(source, "settings");
        List<Map<String, Object>> endpoints = new ArrayList<>();
        if (settings.containsKey("vnext") || settings.containsKey("servers")) {
            String key = Set.of("vmess", "vless").contains(type) ? "vnext" : "servers";
            allowed(settings, Set.of(key), "Xray settings");
            for (Object entry : list(settings.get(key), "缺少服务器列表")) {
                Map<String, Object> server = map(entry);
                if (server.containsKey("users")) {
                    allowed(server, Set.of("address", "port", "users"), "Xray server");
                    for (Object user : list(server.get("users"), "缺少用户列表")) {
                        Map<String, Object> endpoint = new LinkedHashMap<>(map(user));
                        endpoint.put("address", server.get("address"));
                        endpoint.put("port", server.get("port"));
                        endpoints.add(endpoint);
                    }
                } else endpoints.add(server);
            }
        } else endpoints.add(settings);
        if (endpoints.isEmpty()) throw error("服务器或用户列表为空");
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < endpoints.size(); i++) {
            Map<String, Object> endpoint = endpoints.get(i);
            allowed(endpoint, Set.of("address", "port", "id", "alterId", "security", "encryption", "flow", "password",
                "method", "user", "pass", "level", "email", "packetEncoding", "experiments"), "Xray 用户或服务器");
            unsupported(endpoint, "experiments");
            Map<String, Object> proxy = base(type, endpoint, "address", "port", "Xray " + index);
            String name = text(source, "tag", "Xray " + index);
            proxy.put("name", name + (endpoints.size() > 1 ? " " + (i + 1) : ""));
            if (!type.equals("http")) proxy.put("udp", true);
            switch (type) {
                case "vmess", "vless" -> {
                    proxy.put("uuid", required(endpoint, "id"));
                    if (type.equals("vmess")) {
                        proxy.put("cipher", text(endpoint, "security", "auto"));
                        proxy.put("alterId", integer(endpoint.getOrDefault("alterId", 0), "alterId", 0, 65535));
                    } else {
                        copyText(endpoint, "flow", proxy, "flow");
                        String encryption = text(endpoint, "encryption", "none");
                        if (!encryption.equals("none")) throw error("暂不支持 Xray VLESS Encryption，请使用 Clash/Mihomo YAML");
                    }
                    if (endpoint.containsKey("packetEncoding")) {
                        String encoding = text(endpoint, "packetEncoding", "");
                        if (!Set.of("", "none", "packet", "xudp").contains(encoding)
                                || (type.equals("vless") && (encoding.isEmpty() || encoding.equals("none")))) {
                            throw error("此 packetEncoding 无法可靠转换，请使用 Clash/Mihomo YAML");
                        }
                        proxy.put("packet-encoding", encoding);
                    }
                }
                case "ss" -> {
                    proxy.put("cipher", required(endpoint, "method"));
                    proxy.put("password", required(endpoint, "password"));
                }
                case "trojan" -> proxy.put("password", required(endpoint, "password"));
                case "socks5", "http" -> {
                    copyText(endpoint, "user", proxy, "username");
                    copyText(endpoint, "pass", proxy, "password");
                }
            }
            xrayStream(proxy, optionalMap(source, "streamSettings"));
            result.add(proxy);
        }
        return result;
    }

    private static void xrayStream(Map<String, Object> proxy, Map<String, Object> stream) {
        allowed(stream, Set.of("network", "security", "tlsSettings", "realitySettings", "wsSettings", "grpcSettings", "httpupgradeSettings", "tcpSettings", "rawSettings", "sockopt"), "Xray streamSettings");
        unsupported(stream, "sockopt");
        String security = text(stream, "security", "none");
        Map<String, Object> tls = new LinkedHashMap<>();
        if (security.equals("tls")) {
            Map<String, Object> settings = optionalMap(stream, "tlsSettings");
            allowed(settings, Set.of("serverName", "allowInsecure", "alpn", "fingerprint", "disableSystemRoot"), "Xray TLS");
            unsupported(settings, "disableSystemRoot");
            tls.put("enabled", true);
            copyText(settings, "serverName", tls, "server_name");
            copyBoolean(settings, "allowInsecure", tls, "insecure");
            if (settings.containsKey("alpn")) tls.put("alpn", settings.get("alpn"));
            if (meaningful(settings.get("fingerprint"))) tls.put("utls", Map.of("enabled", true, "fingerprint", required(settings, "fingerprint")));
        } else if (security.equals("reality")) {
            Map<String, Object> settings = optionalMap(stream, "realitySettings");
            allowed(settings, Set.of("serverName", "fingerprint", "publicKey", "password", "shortId", "spiderX", "show"), "Xray Reality");
            unsupported(settings, "spiderX");
            String publicKey = text(settings, "publicKey", text(settings, "password", ""));
            if (publicKey.isEmpty()) throw error("Reality 缺少公钥");
            tls.put("enabled", true);
            copyText(settings, "serverName", tls, "server_name");
            tls.put("utls", Map.of("enabled", true, "fingerprint", text(settings, "fingerprint", "chrome")));
            tls.put("reality", Map.of("enabled", true, "public_key", publicKey, "short_id", text(settings, "shortId", "")));
        } else if (!security.equals("none") && !security.isEmpty()) throw error("暂不支持此 Xray 传输安全层");
        String type = (String) proxy.get("type");
        if (type.equals("ss") && !tls.isEmpty()) throw error("暂不支持 Shadowsocks 额外 TLS 层");
        if (!type.equals("ss")) applyTls(proxy, tls, type.equals("trojan"));
        String network = text(stream, "network", "tcp");
        if (network.equals("tcp") || network.equals("raw")) {
            for (String key : List.of("tcpSettings", "rawSettings")) {
                Map<String, Object> options = optionalMap(stream, key);
                allowed(options, Set.of("header"), "Xray TCP");
                Map<String, Object> header = optionalMap(options, "header");
                allowed(header, Set.of("type"), "Xray TCP header");
                if (!text(header, "type", "none").equals("none")) throw error("暂不支持 TCP HTTP 伪装");
            }
            return;
        }
        Map<String, Object> transport = new LinkedHashMap<>();
        transport.put("type", network);
        if (network.equals("ws") || network.equals("httpupgrade")) {
            Map<String, Object> options = optionalMap(stream, network.equals("ws") ? "wsSettings" : "httpupgradeSettings");
            allowed(options, Set.of("path", "host", "headers"), "Xray WebSocket/HTTPUpgrade");
            transport.putAll(options);
        } else if (network.equals("grpc")) {
            Map<String, Object> options = optionalMap(stream, "grpcSettings");
            allowed(options, Set.of("serviceName", "multiMode", "authority"), "Xray gRPC");
            unsupported(options, "multiMode", "authority");
            copyText(options, "serviceName", transport, "service_name");
        } else throw error("暂不支持此 Xray transport，请使用 Clash/Mihomo YAML");
        singTransport(proxy, transport);
    }

    private static void applyTls(Map<String, Object> proxy, Map<String, Object> tls, boolean required) {
        allowed(tls, Set.of("enabled", "server_name", "insecure", "alpn", "utls", "reality", "disable_sni"), "TLS");
        String type = (String) proxy.get("type");
        boolean enabled = bool(tls, "enabled", false);
        if (!enabled) {
            if (required) throw error("此协议需要启用 TLS；暂不支持无 TLS 版本的转换");
            return;
        }
        if (Set.of("vmess", "vless", "http", "socks5").contains(type)) proxy.put("tls", true);
        if (type.equals("socks5")) unsupported(tls, "server_name", "alpn", "utls", "reality");
        else copyText(tls, "server_name", proxy, Set.of("vmess", "vless").contains(type) ? "servername" : "sni");
        copyBoolean(tls, "insecure", proxy, "skip-cert-verify");
        if (tls.containsKey("alpn")) {
            if (type.equals("http")) throw error("暂不支持 HTTP 代理的自定义 ALPN");
            proxy.put("alpn", stringList(tls.get("alpn"), "alpn"));
        }
        if (bool(tls, "disable_sni", false)) {
            if (!type.equals("tuic")) throw error("此协议暂不支持 disable_sni 转换");
            // Mihomo's TUIC disable-sni also disables certificate verification.
            if (!bool(tls, "insecure", false)) throw error("无法保留关闭 SNI 时的证书验证，请使用 Clash/Mihomo YAML");
            proxy.put("disable-sni", true);
        }
        Map<String, Object> utls = optionalMap(tls, "utls");
        allowed(utls, Set.of("enabled", "fingerprint"), "uTLS");
        if (bool(utls, "enabled", false)) {
            if (!Set.of("vmess", "vless", "trojan", "anytls").contains(type)) throw error("此协议不支持 uTLS 指纹转换");
            proxy.put("client-fingerprint", text(utls, "fingerprint", "chrome"));
        }
        Map<String, Object> reality = optionalMap(tls, "reality");
        allowed(reality, Set.of("enabled", "public_key", "short_id"), "Reality");
        if (bool(reality, "enabled", false)) {
            if (!Set.of("vmess", "vless", "trojan").contains(type)) throw error("此协议不支持 Reality 转换");
            proxy.put("reality-opts", Map.of("public-key", required(reality, "public_key"), "short-id", text(reality, "short_id", "")));
            proxy.putIfAbsent("client-fingerprint", "chrome");
        }
    }

    private static void singTransport(Map<String, Object> proxy, Map<String, Object> transport) {
        if (transport.isEmpty()) return;
        if (!Set.of("vmess", "vless", "trojan").contains(proxy.get("type"))) throw error("此协议暂不支持额外 transport");
        String type = text(transport, "type", "");
        if (type.equals("ws") || type.equals("httpupgrade")) {
            allowed(transport, Set.of("type", "path", "headers", "host", "max_early_data", "early_data_header_name"), "WebSocket/HTTPUpgrade");
            Map<String, Object> options = new LinkedHashMap<>();
            copyText(transport, "path", options, "path");
            Map<String, Object> headers = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : optionalMap(transport, "headers").entrySet()) {
                if (!(entry.getValue() instanceof String)) throw error("WebSocket header 必须是字符串");
                headers.put(entry.getKey(), entry.getValue());
            }
            if (meaningful(transport.get("host"))) headers.put("Host", required(transport, "host"));
            if (!headers.isEmpty()) options.put("headers", headers);
            if (transport.containsKey("max_early_data")) options.put("max-early-data", integer(transport.get("max_early_data"), "max_early_data", 0, Integer.MAX_VALUE));
            copyText(transport, "early_data_header_name", options, "early-data-header-name");
            if (type.equals("httpupgrade")) options.put("v2ray-http-upgrade", true);
            proxy.put("network", "ws");
            proxy.put("ws-opts", options);
        } else if (type.equals("grpc")) {
            allowed(transport, Set.of("type", "service_name"), "gRPC");
            proxy.put("network", "grpc");
            proxy.put("grpc-opts", Map.of("grpc-service-name", text(transport, "service_name", "")));
        } else throw error("暂不支持此 transport，请使用 Clash/Mihomo YAML");
    }

    private static Map<String, Object> base(String type, Map<String, Object> source, String hostKey, String portKey, String fallback) {
        Map<String, Object> proxy = new LinkedHashMap<>();
        proxy.put("name", text(source, "tag", fallback));
        proxy.put("type", type);
        proxy.put("server", required(source, hostKey));
        proxy.put("port", integer(source.get(portKey), portKey, 1, 65535));
        return proxy;
    }

    private static void udpOverTcp(Object value, Map<String, Object> proxy) {
        if (value == null) return;
        Map<String, Object> options = value instanceof Boolean ? Map.of("enabled", value) : map(value);
        allowed(options, Set.of("enabled", "version"), "UDP over TCP");
        if (bool(options, "enabled", false)) {
            proxy.put("udp-over-tcp", true);
            proxy.put("udp-over-tcp-version", integer(options.getOrDefault("version", 2), "version", 1, 2));
        }
    }

    private static void duration(Map<String, Object> source, String key, Map<String, Object> destination, String output, int unitsPerSecond) {
        if (!source.containsKey(key)) return;
        String value = text(source, key, "");
        if (!value.matches("[0-9]+(?:\\.[0-9]+)?(?:ms|s|m)")) throw error(key + " 必须使用 ms、s 或 m 时间单位");
        int suffix = value.endsWith("ms") ? 2 : 1;
        BigDecimal seconds = new BigDecimal(value.substring(0, value.length() - suffix));
        seconds = value.endsWith("ms") ? seconds.movePointLeft(3) : value.endsWith("m") ? seconds.multiply(BigDecimal.valueOf(60)) : seconds;
        try {
            int converted = seconds.multiply(BigDecimal.valueOf(unitsPerSecond)).intValueExact();
            if (converted <= 0) throw new ArithmeticException();
            destination.put(output, converted);
        } catch (ArithmeticException failure) {
            throw error(key + " 无法精确转换为目标时间单位");
        }
    }

    private static void allowed(Map<String, Object> source, Set<String> keys, String context) {
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            if (!keys.contains(entry.getKey()) && meaningful(entry.getValue())) throw error(context + " 含有暂不支持的参数，请使用 Clash/Mihomo YAML");
        }
    }

    private static void unsupported(Map<String, Object> source, String... keys) {
        for (String key : keys) if (meaningful(source.get(key))) throw error("暂不支持 " + key + " 转换，请使用 Clash/Mihomo YAML");
    }

    private static void disabledOnly(Object value, String key) {
        if (value == null) return;
        Map<String, Object> options = map(value);
        if (bool(options, "enabled", false)) throw error("暂不支持启用 " + key + " 的节点转换");
    }

    private static boolean meaningful(Object value) {
        if (value == null || Boolean.FALSE.equals(value) || "".equals(value)) return false;
        if (value instanceof Map<?, ?> map) return !map.isEmpty();
        if (value instanceof List<?> list) return !list.isEmpty();
        return !(value instanceof Number number) || number.doubleValue() != 0;
    }

    private static String required(Map<String, Object> source, String key) {
        String value = text(source, key, "");
        if (value.isEmpty()) throw error("缺少 " + key);
        return value;
    }

    private static String text(Map<String, Object> source, String key, String fallback) {
        Object value = source.get(key);
        if (value == null) return fallback;
        if (!(value instanceof String text)) throw error(key + " 必须是字符串");
        return text;
    }

    private static boolean bool(Map<String, Object> source, String key, boolean fallback) {
        Object value = source.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Boolean bool)) throw error(key + " 必须是布尔值");
        return bool;
    }

    private static int integer(Object value, String key, int minimum, int maximum) {
        if (!(value instanceof Number number)) throw error(key + " 必须是整数");
        double numeric = number.doubleValue();
        if (!Double.isFinite(numeric) || numeric < minimum || numeric > maximum || numeric != Math.floor(numeric)) throw error(key + " 超出有效范围");
        return number.intValue();
    }

    private static void copyText(Map<String, Object> source, String key, Map<String, Object> destination, String output) {
        if (source.containsKey(key)) destination.put(output, text(source, key, ""));
    }

    private static void copyBoolean(Map<String, Object> source, String key, Map<String, Object> destination, String output) {
        if (source.containsKey(key)) destination.put(output, bool(source, key, false));
    }

    private static Map<String, Object> optionalMap(Map<String, Object> source, String key) {
        return source.get(key) == null ? Map.of() : map(source.get(key));
    }

    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> input)) throw error("配置项必须是 JSON 对象");
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : input.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw error("配置字段名称必须是字符串");
            result.put(key, entry.getValue());
        }
        return result;
    }

    private static List<?> list(Object value, String message) {
        if (!(value instanceof List<?> list)) throw error(message);
        return list;
    }

    private static List<String> stringList(Object value, String key) {
        if (value instanceof String text) return List.of(text);
        List<String> result = new ArrayList<>();
        for (Object item : list(value, key + " 必须是字符串或数组")) {
            if (!(item instanceof String text)) throw error(key + " 数组必须仅含字符串");
            result.add(text);
        }
        return result;
    }

    private static IllegalArgumentException error(String message) {
        return new IllegalArgumentException(message);
    }
}
