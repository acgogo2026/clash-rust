package io.github.clashverge.android;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class NodeLinks {
    private static final Set<String> RESERVED = Set.of("DIRECT", "REJECT", "REJECT-DROP", "PASS", "PASS-RULE", "COMPATIBLE", "GLOBAL", "PROXY");
    private NodeLinks() {}

    static List<Map<String, Object>> parse(String plainLinks) {
        if (plainLinks == null || plainLinks.length() > 8 * 1024 * 1024) throw invalid("Node list is empty or too large");
        List<Map<String, Object>> nodes = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>(RESERVED);
        String content = plainLinks.strip();
        if (content.startsWith("\uFEFF")) content = content.substring(1);
        String[] lines = content.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            try {
                Map<String, Object> node = parseOne(line);
                String base = text(node.get("name"));
                if (base.isBlank()) base = node.get("type") + " " + node.get("server") + ":" + node.get("port");
                String name = base;
                int suffix = 2;
                while (!names.add(name)) name = base + " (" + suffix++ + ")";
                node.put("name", name);
                nodes.add(node);
                if (nodes.size() > 10000) throw invalid("Too many nodes");
            } catch (IllegalArgumentException error) {
                throw invalid("Node line " + (i + 1) + ": " + error.getMessage());
            } catch (Exception error) {
                throw invalid("Node line " + (i + 1) + ": malformed node link");
            }
        }
        if (nodes.isEmpty()) throw invalid("No supported node links were found");
        return nodes;
    }

    private static Map<String, Object> parseOne(String line) {
        int separator = line.indexOf("://");
        if (separator < 1) throw invalid("Expected a node share link");
        String scheme = line.substring(0, separator).toLowerCase(Locale.ROOT);
        String body = line.substring(separator + 3);
        if (scheme.equals("ssr")) return ssr(body);
        if (scheme.equals("vmess") && !body.contains("@")) return vmessJson(body);
        if (scheme.equals("ss")) return shadowsocks(body);
        if (!Set.of("vmess", "vless", "trojan", "hy2", "hysteria2", "tuic", "anytls").contains(scheme)) {
            throw invalid("Unsupported node protocol; import Clash YAML for this protocol");
        }
        String hoppingPorts = "";
        if (scheme.equals("hy2") || scheme.equals("hysteria2")) {
            int end = body.length();
            for (char delimiter : new char[]{'/', '?', '#'}) {
                int at = body.indexOf(delimiter);
                if (at >= 0) end = Math.min(end, at);
            }
            String authority = body.substring(0, end);
            int colon = authority.lastIndexOf(':');
            if (colon > authority.lastIndexOf('@') && colon > authority.lastIndexOf(']')) {
                String ports = authority.substring(colon + 1);
                if (ports.contains(",") || ports.contains("-")) {
                    hoppingPorts = validatePorts(ports);
                    body = authority.substring(0, colon + 1) + ports.split("[,-]")[0] + body.substring(end);
                }
            }
        }
        URI uri = uri(scheme + "://" + body);
        String type = scheme.equals("hy2") ? "hysteria2" : scheme;
        Map<String, Object> node = base(uri, type, type.equals("hysteria2") ? 443 : -1);
        Map<String, String> query = query(uri.getRawQuery());
        String credentials = required(decode(uri.getRawUserInfo()), "Node credentials are missing");
        switch (type) {
            case "vmess", "vless" -> {
                if (!credentials.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) throw invalid("Invalid UUID");
                node.put("uuid", credentials);
                String encryption = take(query, "encryption");
                if (type.equals("vmess")) {
                    node.put("alterId", 0);
                    node.put("cipher", encryption.isEmpty() ? "auto" : encryption);
                } else {
                    put(node, "encryption", encryption);
                    String flow = take(query, "flow");
                    if (!flow.isEmpty() && !flow.equals("xtls-rprx-vision")) throw invalid("Unsupported VLESS flow");
                    put(node, "flow", flow);
                }
                tls(node, query, false);
                transport(node, query);
                packetEncoding(node, take(query, "packetEncoding"));
            }
            case "trojan" -> {
                node.put("password", credentials);
                tls(node, query, true);
                transport(node, query);
            }
            case "hysteria2" -> {
                node.put("password", credentials);
                tls(node, query, true);
                String obfs = take(query, "obfs");
                if (!obfs.isEmpty() && !Set.of("salamander", "gecko").contains(obfs)) throw invalid("Unsupported Hysteria2 obfuscation");
                put(node, "obfs", obfs);
                String password = take(query, "obfs-password");
                if (!obfs.isEmpty()) required(password, "Obfuscation password is missing");
                if (obfs.isEmpty() && !password.isEmpty()) throw invalid("Obfuscation type is missing");
                put(node, "obfs-password", password);
                put(node, "up", take(query, "up"));
                put(node, "down", take(query, "down"));
                String ports = take(query, "mport", "ports");
                if (!ports.isEmpty() && !hoppingPorts.isEmpty() && !ports.equals(hoppingPorts)) throw invalid("Conflicting Hysteria2 port ranges");
                if (ports.isEmpty()) ports = hoppingPorts;
                if (!ports.isEmpty()) node.put("ports", validatePorts(ports));
            }
            case "tuic" -> {
                String raw = uri.getRawUserInfo();
                int colon = raw.indexOf(':');
                if (colon < 0) node.put("token", credentials);
                else {
                    String uuid = decode(raw.substring(0, colon));
                    if (!uuid.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) throw invalid("Invalid TUIC UUID");
                    node.put("uuid", uuid);
                    node.put("password", required(decode(raw.substring(colon + 1)), "TUIC password is missing"));
                }
                tls(node, query, true);
                put(node, "congestion-controller", take(query, "congestion_control"));
                put(node, "udp-relay-mode", take(query, "udp_relay_mode"));
                bool(node, "disable-sni", take(query, "disable_sni"));
                if (Boolean.TRUE.equals(node.get("disable-sni")) && !Boolean.TRUE.equals(node.get("skip-cert-verify"))) {
                    throw invalid("Disabling TUIC SNI also disables certificate verification; explicit insecure consent is required");
                }
                bool(node, "reduce-rtt", take(query, "reduce_rtt"));
            }
            case "anytls" -> {
                int colon = uri.getRawUserInfo().indexOf(':');
                node.put("password", colon < 0 ? credentials : required(decode(uri.getRawUserInfo().substring(colon + 1)), "Password is missing"));
                tls(node, query, true);
            }
        }
        if (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !uri.getRawPath().equals("/")) throw invalid("Unsupported path in node authority");
        exhausted(query);
        return node;
    }

    private static Map<String, Object> shadowsocks(String body) {
        int end = body.length();
        for (char delimiter : new char[]{'?', '#'}) {
            int position = body.indexOf(delimiter);
            if (position >= 0) end = Math.min(end, position);
        }
        if (!body.substring(0, end).contains("@")) {
            String decoded = decode64(body.substring(0, end));
            int at = decoded.lastIndexOf('@');
            if (at < 1) throw invalid("Invalid legacy Shadowsocks authority");
            // Legacy Base64 contains literal credentials, not percent-escaped URI user information.
            body = encode64(decoded.substring(0, at)) + decoded.substring(at) + body.substring(end);
        }
        URI uri = uri("ss://" + body);
        Map<String, Object> node = base(uri, "ss", -1);
        String user = required(uri.getRawUserInfo(), "Shadowsocks credentials are missing");
        String credentials = user.contains(":") ? decode(user) : decode64(decode(user));
        int colon = credentials.indexOf(':');
        if (colon < 1) throw invalid("Invalid Shadowsocks credentials");
        node.put("cipher", credentials.substring(0, colon));
        node.put("password", required(credentials.substring(colon + 1), "Shadowsocks password is missing"));
        Map<String, String> query = query(uri.getRawQuery());
        String plugin = take(query, "plugin");
        if (!plugin.isEmpty()) {
            String[] pieces = plugin.split(";", -1);
            Map<String, String> options = new LinkedHashMap<>();
            for (int i = 1; i < pieces.length; i++) {
                if (pieces[i].isEmpty()) continue;
                int equals = pieces[i].indexOf('=');
                String key = equals < 0 ? pieces[i] : pieces[i].substring(0, equals);
                if (options.put(key, equals < 0 ? "true" : pieces[i].substring(equals + 1)) != null) throw invalid("Duplicate plugin option");
            }
            Map<String, Object> output = new LinkedHashMap<>();
            if (Set.of("obfs-local", "simple-obfs", "obfs").contains(pieces[0])) {
                node.put("plugin", "obfs");
                String mode = take(options, "obfs");
                if (!Set.of("http", "tls").contains(mode)) throw invalid("Unsupported Shadowsocks obfs mode");
                output.put("mode", mode);
                put(output, "host", take(options, "obfs-host"));
            } else if (pieces[0].equals("v2ray-plugin")) {
                node.put("plugin", "v2ray-plugin");
                String mode = take(options, "mode");
                if (mode.isEmpty()) mode = "websocket";
                if (!mode.equals("websocket")) throw invalid("Unsupported V2Ray plugin mode");
                output.put("mode", mode);
                put(output, "host", take(options, "host"));
                put(output, "path", take(options, "path"));
                bool(output, "tls", take(options, "tls"));
                bool(output, "mux", take(options, "mux"));
            } else throw invalid("Unsupported Shadowsocks plugin");
            exhausted(options);
            node.put("plugin-opts", output);
        }
        bool(node, "udp-over-tcp", take(query, "udp-over-tcp", "uot"));
        exhausted(query);
        if (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !uri.getRawPath().equals("/")) throw invalid("Unsupported Shadowsocks path");
        return node;
    }

    private static Map<String, Object> ssr(String body) {
        String decoded = decode64(body);
        int separator = decoded.indexOf("/?");
        String authority = separator < 0 ? decoded : decoded.substring(0, separator);
        String[] parts = authority.split(":", -1);
        if (parts.length != 6) throw invalid("Invalid SSR authority; IPv6 SSR links are not supported");
        Map<String, String> query = query(separator < 0 ? "" : decoded.substring(separator + 2));
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("type", "ssr");
        node.put("server", required(parts[0], "SSR server is missing"));
        node.put("port", integer(parts[1], 1, 65535));
        node.put("protocol", required(parts[2], "SSR protocol is missing"));
        node.put("cipher", required(parts[3], "SSR cipher is missing"));
        node.put("obfs", required(parts[4], "SSR obfuscation is missing"));
        node.put("password", decode64(parts[5]));
        node.put("udp", true);
        for (String key : List.of("remarks", "obfsparam", "protoparam")) {
            String value = take(query, key);
            if (!value.isEmpty()) node.put(key.equals("remarks") ? "name" : key.equals("obfsparam") ? "obfs-param" : "protocol-param", decode64(value));
        }
        take(query, "group");
        String udpPort = take(query, "udpport");
        if (!udpPort.isEmpty() && !udpPort.equals("0")) throw invalid("SSR separate UDP port is unsupported");
        String uot = take(query, "uot");
        if (!uot.isEmpty() && booleanValue(uot)) throw invalid("SSR UDP-over-TCP is unsupported");
        exhausted(query);
        return node;
    }

    private static Map<String, Object> vmessJson(String body) {
        String json = decode64(body);
        if (!json.stripLeading().startsWith("{")) throw invalid("VMess link must contain a JSON object");
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(20);
        options.setCodePointLimit(256 * 1024);
        Map<String, Object> input;
        try { input = map(new Yaml(new SafeConstructor(options)).load(json)); }
        catch (Exception error) { throw invalid("Invalid VMess JSON"); }
        Set<String> allowed = Set.of("v", "ps", "add", "port", "id", "aid", "scy", "net", "type", "host", "path", "tls", "sni", "alpn", "fp", "allowInsecure");
        if (!allowed.containsAll(input.keySet())) throw invalid("Unsupported VMess JSON field; use Clash YAML to preserve it");
        String version = text(input.get("v"));
        if (!version.isEmpty() && !version.equals("2")) throw invalid("Unsupported VMess share version");
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("type", "vmess");
        put(node, "name", text(input.get("ps")));
        String server = required(text(input.get("add")), "VMess server is missing");
        if (server.contains("/") || server.contains("@") || server.chars().anyMatch(Character::isWhitespace)) throw invalid("Invalid VMess server");
        node.put("server", server);
        node.put("port", integer(text(input.get("port")), 1, 65535));
        String uuid = text(input.get("id"));
        if (!uuid.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) throw invalid("Invalid UUID");
        node.put("uuid", uuid);
        String aid = text(input.get("aid"));
        node.put("alterId", aid.isEmpty() ? 0 : integer(aid, 0, 65535));
        String cipher = text(input.get("scy"));
        node.put("cipher", cipher.isEmpty() ? "auto" : cipher);
        node.put("udp", true);
        Map<String, String> query = new LinkedHashMap<>();
        for (String key : List.of("sni", "alpn", "fp", "allowInsecure")) put(query, key, text(input.get(key)));
        put(query, "security", text(input.get("tls")));
        tls(node, query, false);
        String network = text(input.get("net"));
        if (network.isEmpty()) network = "tcp";
        put(query, "type", network);
        String header = text(input.get("type"));
        if (network.equals("grpc") && header.equals("gun")) query.put("mode", "gun");
        else if (!header.isEmpty() && !header.equals("none")) put(query, "headerType", header);
        if (network.equals("grpc")) put(query, "serviceName", text(input.get("path")));
        else put(query, "path", text(input.get("path")));
        put(query, "host", text(input.get("host")));
        transport(node, query);
        exhausted(query);
        return node;
    }

    private static void tls(Map<String, Object> node, Map<String, String> query, boolean implicit) {
        String security = take(query, "security");
        if (!Set.of("", "none", "tls", "reality").contains(security)) throw invalid("Unsupported TLS security mode");
        if (implicit && !security.isEmpty() && !security.equals("tls")) throw invalid("This protocol requires TLS");
        boolean enabled = implicit || security.equals("tls") || security.equals("reality");
        if (!implicit && enabled) node.put("tls", true);
        String sni = take(query, "sni", "peer");
        String alpn = take(query, "alpn");
        String fingerprint = take(query, "fp");
        String insecure = take(query, "allowInsecure", "insecure", "allow_insecure");
        String pin = take(query, "pcs", "pinSHA256", "hpkp");
        if (!enabled && (!sni.isEmpty() || !alpn.isEmpty() || !fingerprint.isEmpty() || !insecure.isEmpty() || !pin.isEmpty())) throw invalid("TLS options require TLS security");
        String type = text(node.get("type"));
        if (!fingerprint.isEmpty() && Set.of("hysteria2", "tuic").contains(type)) throw invalid("TLS client fingerprint is unsupported for this QUIC protocol");
        put(node, Set.of("vmess", "vless").contains(type) ? "servername" : "sni", sni);
        if (!alpn.isEmpty()) node.put("alpn", csv(alpn));
        put(node, "client-fingerprint", fingerprint);
        bool(node, "skip-cert-verify", insecure);
        put(node, "fingerprint", pin);
        String publicKey = take(query, "pbk");
        String shortId = take(query, "sid");
        if (security.equals("reality")) {
            if (!type.equals("vless")) throw invalid("Reality links are supported for VLESS only");
            Map<String, Object> reality = new LinkedHashMap<>();
            reality.put("public-key", required(publicKey, "Reality public key is missing"));
            reality.put("short-id", shortId);
            node.put("reality-opts", reality);
            node.putIfAbsent("client-fingerprint", "chrome");
        } else if (!publicKey.isEmpty() || !shortId.isEmpty()) throw invalid("Reality keys require Reality security");
    }

    private static void transport(Map<String, Object> node, Map<String, String> query) {
        String network = take(query, "type");
        if (network.isEmpty()) network = "tcp";
        String headerType = take(query, "headerType");
        if (!headerType.isEmpty() && !headerType.equals("none")) {
            if (network.equals("tcp") && headerType.equals("http")) network = "http-obfs";
            else throw invalid("Unsupported transport header");
        }
        if (network.equals("http")) network = "h2";
        if (!Set.of("tcp", "ws", "httpupgrade", "grpc", "h2", "http-obfs").contains(network)) throw invalid("Unsupported node transport; use Clash YAML");
        if (node.get("type").equals("trojan") && !Set.of("tcp", "ws", "httpupgrade", "grpc").contains(network)) throw invalid("Unsupported Trojan transport");
        if (network.equals("tcp")) { node.put("network", "tcp"); return; }
        String path = take(query, "path");
        String host = take(query, "host");
        Map<String, Object> options = new LinkedHashMap<>();
        switch (network) {
            case "ws", "httpupgrade" -> {
                node.put("network", "ws");
                if (path.isEmpty()) path = "/";
                if (network.equals("httpupgrade")) options.put("v2ray-http-upgrade", true);
                boolean earlySpecified = query.containsKey("ed");
                String early = take(query, "ed");
                int question = path.indexOf('?');
                if (question >= 0) {
                    List<String> pathQuery = new ArrayList<>();
                    boolean pathEarly = false;
                    for (String part : path.substring(question + 1).split("&", -1)) {
                        int equals = part.indexOf('=');
                        if (decode(equals < 0 ? part : part.substring(0, equals)).equals("ed")) {
                            if (earlySpecified) throw invalid("Duplicate early-data option");
                            early = equals < 0 ? "" : decode(part.substring(equals + 1));
                            earlySpecified = true;
                            pathEarly = true;
                        } else pathQuery.add(part);
                    }
                    if (pathEarly) {
                        path = path.substring(0, question) + (pathQuery.isEmpty() ? "" : "?" + String.join("&", pathQuery));
                    }
                }
                options.put("path", path);
                if (!host.isEmpty()) options.put("headers", Map.of("Host", host));
                if (!early.isEmpty()) {
                    int size = integer(early, 0, 1048576);
                    if (network.equals("httpupgrade")) options.put("v2ray-http-upgrade-fast-open", size > 0);
                    else {
                        options.put("max-early-data", size);
                        options.put("early-data-header-name", "Sec-WebSocket-Protocol");
                    }
                }
                put(options, "early-data-header-name", take(query, "eh"));
                node.put("ws-opts", options);
            }
            case "grpc" -> {
                if (!path.isEmpty() || !host.isEmpty()) throw invalid("gRPC links must use serviceName");
                options.put("grpc-service-name", take(query, "serviceName"));
                node.put("network", "grpc");
                node.put("grpc-opts", options);
                String mode = take(query, "mode");
                if (!mode.isEmpty() && !mode.equals("gun")) throw invalid("Unsupported gRPC mode");
            }
            case "h2" -> {
                node.put("network", "h2");
                options.put("path", path.isEmpty() ? "/" : path);
                if (!host.isEmpty()) options.put("host", csv(host));
                node.put("h2-opts", options);
            }
            case "http-obfs" -> {
                node.put("network", "http");
                options.put("path", List.of(path.isEmpty() ? "/" : path));
                if (!host.isEmpty()) options.put("headers", Map.of("Host", csv(host)));
                put(options, "method", take(query, "method"));
                node.put("http-opts", options);
            }
        }
    }

    private static void packetEncoding(Map<String, Object> node, String value) {
        switch (value) {
            case "" -> { }
            case "none" -> {
                if ("vless".equals(node.get("type"))) throw invalid("This Mihomo core requires XUDP or packet encoding for VLESS UDP");
                node.put("xudp", false);
                node.put("packet-addr", false);
            }
            case "xudp" -> node.put("xudp", true);
            case "packet" -> node.put("packet-addr", true);
            default -> throw invalid("Unsupported UDP packet encoding");
        }
    }

    private static Map<String, Object> base(URI uri, String type, int defaultPort) {
        String host = uri.getHost();
        if (host == null || host.isBlank()) throw invalid("Invalid node server");
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        int port = uri.getPort() < 0 ? defaultPort : uri.getPort();
        if (port < 1 || port > 65535) throw invalid("Node port must be between 1 and 65535");
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("type", type);
        node.put("server", host);
        node.put("port", port);
        put(node, "name", decode(uri.getRawFragment()));
        node.put("udp", true);
        return node;
    }

    static String export(List<Map<String, Object>> proxies) {
        if (proxies == null || proxies.isEmpty()) throw invalid("No nodes to export");
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < proxies.size(); i++) {
            try { lines.add(exportOne(new LinkedHashMap<>(proxies.get(i)))); }
            catch (Exception error) { throw invalid("Node " + (i + 1) + " cannot be exported as a share link without losing settings; use Clash YAML"); }
        }
        String result = String.join("\n", lines);
        parse(result);
        return result;
    }

    private static String exportOne(Map<String, Object> node) {
        String type = pop(node, "type");
        String name = pop(node, "name");
        String host = required(pop(node, "server"), "Missing server");
        if (host.contains(":")) host = "[" + host + "]";
        String port = String.valueOf(integer(pop(node, "port"), 1, 65535));
        Object udp = node.remove("udp");
        if (!Boolean.TRUE.equals(udp) && !(udp == null && Set.of("hysteria2", "tuic").contains(type))) {
            throw invalid("UDP setting cannot be represented");
        }
        Map<String, String> query = new LinkedHashMap<>();
        String user;
        if (type.equals("ss")) {
            user = encode64(pop(node, "cipher") + ":" + pop(node, "password"));
            String plugin = pop(node, "plugin");
            if (!plugin.isEmpty()) query.put("plugin", exportPlugin(plugin, map(node.remove("plugin-opts"))));
            exportBool(node, query, "udp-over-tcp", "uot");
        } else if (type.equals("ssr")) {
            if (host.contains(":")) throw invalid("IPv6 SSR export unsupported");
            query.put("remarks", encode64(name));
            for (String key : List.of("obfs-param", "protocol-param")) {
                String value = pop(node, key);
                if (!value.isEmpty()) query.put(key.equals("obfs-param") ? "obfsparam" : "protoparam", encode64(value));
            }
            String value = host + ":" + port + ":" + pop(node, "protocol") + ":" + pop(node, "cipher") + ":" + pop(node, "obfs") + ":" + encode64(pop(node, "password")) + "/?" + encodeQuery(query);
            exhausted(node);
            return "ssr://" + encode64(value);
        } else if (type.equals("vmess")) {
            return exportVmess(node, name, host, port);
        } else if (Set.of("vless", "trojan", "hysteria2", "tuic", "anytls").contains(type)) {
            if (type.equals("vmess") || type.equals("vless")) {
                user = encode(pop(node, "uuid"));
                if (type.equals("vless")) {
                    move(node, query, "encryption", "encryption");
                    move(node, query, "flow", "flow");
                } else {
                    String aid = pop(node, "alterId");
                    if (!aid.isEmpty() && !aid.equals("0")) throw invalid("VMess legacy export requires JSON");
                    move(node, query, "cipher", "encryption");
                }
            } else if (type.equals("tuic")) {
                String token = pop(node, "token");
                user = token.isEmpty() ? encode(pop(node, "uuid")) + ":" + encode(pop(node, "password")) : encode(token);
                move(node, query, "congestion-controller", "congestion_control");
                move(node, query, "udp-relay-mode", "udp_relay_mode");
                exportBool(node, query, "disable-sni", "disable_sni");
                exportBool(node, query, "reduce-rtt", "reduce_rtt");
            } else user = encode(pop(node, "password"));
            exportTls(node, query, type);
            if (Set.of("vmess", "vless", "trojan").contains(type)) exportTransport(node, query);
            if (type.equals("hysteria2")) {
                for (String key : List.of("obfs", "obfs-password", "up", "down")) move(node, query, key, key);
                move(node, query, "ports", "mport");
            }
            if (node.containsKey("packet-addr") || node.containsKey("xudp")) {
                Object packet = node.remove("packet-addr"), xudp = node.remove("xudp");
                if (Boolean.TRUE.equals(packet) && Boolean.TRUE.equals(xudp)) throw invalid("Conflicting packet modes");
                query.put("packetEncoding", Boolean.TRUE.equals(packet) ? "packet" : Boolean.TRUE.equals(xudp) ? "xudp" : "none");
            }
        } else throw invalid("Unsupported protocol");
        exhausted(node);
        return type + "://" + user + "@" + host + ":" + port + (query.isEmpty() ? "" : "?" + encodeQuery(query)) + "#" + encode(name);
    }

    private static String exportVmess(Map<String, Object> node, String name, String host, String port) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("v", "2");
        json.put("ps", name);
        json.put("add", host.startsWith("[") ? host.substring(1, host.length() - 1) : host);
        json.put("port", port);
        json.put("id", pop(node, "uuid"));
        String aid = pop(node, "alterId");
        json.put("aid", aid.isEmpty() ? "0" : aid);
        String cipher = pop(node, "cipher");
        json.put("scy", cipher.isEmpty() ? "auto" : cipher);
        Map<String, String> query = new LinkedHashMap<>();
        exportTls(node, query, "vmess");
        json.put("tls", take(query, "security"));
        for (String key : List.of("sni", "alpn", "fp")) put(json, key, take(query, key));
        put(json, "allowInsecure", take(query, "insecure"));
        exhausted(query);
        exportTransport(node, query);
        String transport = take(query, "type");
        json.put("net", transport);
        String header = take(query, "headerType");
        json.put("type", header.isEmpty() ? "none" : header);
        put(json, "host", take(query, "host"));
        String path = take(query, "path");
        if (transport.equals("grpc")) path = take(query, "serviceName");
        String early = take(query, "ed");
        if (!early.isEmpty()) path += (path.contains("?") ? "&" : "?") + "ed=" + encode(early);
        String earlyHeader = take(query, "eh");
        if (!earlyHeader.isEmpty() && !earlyHeader.equals("Sec-WebSocket-Protocol")) throw invalid("VMess early-data header cannot be represented");
        put(json, "path", path);
        exhausted(query);
        exhausted(node);
        return "vmess://" + encode64(json(json));
    }

    private static String json(Map<String, Object> values) {
        List<String> fields = new ArrayList<>();
        values.forEach((key, value) -> fields.add(quote(key) + ":" + quote(text(value))));
        return "{" + String.join(",", fields) + "}";
    }

    private static String quote(String value) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') result.append('\\').append(c);
            else if (c < 32) result.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else result.append(c);
        }
        return result.append('"').toString();
    }

    private static void exportTls(Map<String, Object> node, Map<String, String> query, String type) {
        Object tls = node.remove("tls");
        if (node.containsKey("reality-opts")) {
            if (!Boolean.TRUE.equals(tls)) throw invalid("Reality requires TLS");
            Map<String, Object> reality = map(node.remove("reality-opts"));
            query.put("security", "reality");
            query.put("pbk", required(pop(reality, "public-key"), "Missing Reality key"));
            put(query, "sid", pop(reality, "short-id"));
            exhausted(reality);
        } else if (Boolean.TRUE.equals(tls)) query.put("security", "tls");
        else if (tls != null && !Boolean.FALSE.equals(tls)) throw invalid("Invalid TLS option");
        move(node, query, Set.of("vmess", "vless").contains(type) ? "servername" : "sni", "sni");
        if (node.containsKey("alpn")) query.put("alpn", joinList(node.remove("alpn")));
        move(node, query, "client-fingerprint", "fp");
        move(node, query, "fingerprint", "pcs");
        exportBool(node, query, "skip-cert-verify", "insecure");
    }

    private static void exportTransport(Map<String, Object> node, Map<String, String> query) {
        String network = pop(node, "network");
        if (network.isEmpty()) network = "tcp";
        query.put("type", network);
        Map<String, Object> options;
        switch (network) {
            case "tcp" -> { }
            case "ws" -> {
                options = map(node.remove("ws-opts"));
                Object upgrade = options.remove("v2ray-http-upgrade");
                if (Boolean.TRUE.equals(upgrade)) query.put("type", "httpupgrade");
                else if (upgrade != null && !Boolean.FALSE.equals(upgrade)) throw invalid("Invalid upgrade option");
                move(options, query, "path", "path");
                if (options.containsKey("headers")) {
                    Map<String, Object> headers = map(options.remove("headers"));
                    move(headers, query, "Host", "host");
                    exhausted(headers);
                }
                move(options, query, "max-early-data", "ed");
                move(options, query, "early-data-header-name", "eh");
                Object fastOpen = options.remove("v2ray-http-upgrade-fast-open");
                if (Boolean.TRUE.equals(fastOpen)) {
                    if (!Boolean.TRUE.equals(upgrade)) throw invalid("Fast open requires upgrade");
                    query.put("ed", "1");
                } else if (fastOpen != null && !Boolean.FALSE.equals(fastOpen)) throw invalid("Invalid fast-open option");
                exhausted(options);
            }
            case "grpc" -> {
                options = map(node.remove("grpc-opts"));
                move(options, query, "grpc-service-name", "serviceName");
                exhausted(options);
            }
            case "h2" -> {
                options = map(node.remove("h2-opts"));
                move(options, query, "path", "path");
                if (options.containsKey("host")) query.put("host", joinList(options.remove("host")));
                exhausted(options);
            }
            case "http" -> {
                query.put("type", "tcp");
                query.put("headerType", "http");
                options = map(node.remove("http-opts"));
                if (options.containsKey("path")) {
                    List<?> paths = list(options.remove("path"));
                    if (paths.size() != 1) throw invalid("Multiple HTTP paths cannot be exported");
                    query.put("path", text(paths.get(0)));
                }
                move(options, query, "method", "method");
                if (options.containsKey("headers")) {
                    Map<String, Object> headers = map(options.remove("headers"));
                    if (headers.containsKey("Host")) query.put("host", joinList(headers.remove("Host")));
                    exhausted(headers);
                }
                exhausted(options);
            }
            default -> throw invalid("Unsupported transport");
        }
    }

    private static String exportPlugin(String plugin, Map<String, Object> options) {
        List<String> parts = new ArrayList<>();
        if (plugin.equals("obfs")) {
            parts.add("obfs-local");
            parts.add("obfs=" + pop(options, "mode"));
            String host = pop(options, "host");
            if (!host.isEmpty()) parts.add("obfs-host=" + host);
        } else if (plugin.equals("v2ray-plugin")) {
            parts.add(plugin);
            for (String key : List.of("mode", "host", "path")) {
                String value = pop(options, key);
                if (value.contains(";")) throw invalid("Plugin values contain delimiter");
                if (!value.isEmpty()) parts.add(key + "=" + value);
            }
            for (String key : List.of("tls", "mux")) {
                Object value = options.remove(key);
                if (Boolean.TRUE.equals(value)) parts.add(key);
                else if (Boolean.FALSE.equals(value)) parts.add(key + "=false");
                else if (value != null) throw invalid("Invalid plugin option");
            }
        } else throw invalid("Unsupported plugin");
        exhausted(options);
        return String.join(";", parts);
    }

    private static URI uri(String value) {
        try { return new URI(value); } catch (Exception error) { throw invalid("Malformed node URI"); }
    }
    private static Map<String, String> query(String value) {
        Map<String, String> result = new LinkedHashMap<>();
        if (value == null || value.isEmpty()) return result;
        for (String part : value.split("&")) {
            if (part.isEmpty()) continue;
            int equals = part.indexOf('=');
            String key = decode(equals < 0 ? part : part.substring(0, equals));
            if (result.put(key, equals < 0 ? "" : decode(part.substring(equals + 1))) != null) throw invalid("Duplicate node option");
        }
        return result;
    }
    private static String take(Map<String, String> map, String... keys) {
        String value = "";
        boolean found = false;
        for (String key : keys) if (map.containsKey(key)) {
            String next = map.remove(key);
            if (found && !next.equals(value)) throw invalid("Conflicting node options");
            value = next;
            found = true;
        }
        return value;
    }
    private static String decode(String value) {
        if (value == null) return "";
        try {
            StringBuilder result = new StringBuilder();
            for (int i = 0; i < value.length();) {
                if (value.charAt(i) != '%') {
                    result.append(value.charAt(i++));
                    continue;
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                while (i < value.length() && value.charAt(i) == '%') {
                    if (i + 2 >= value.length()) throw invalid("Malformed percent encoding");
                    int high = Character.digit(value.charAt(i + 1), 16);
                    int low = Character.digit(value.charAt(i + 2), 16);
                    if (high < 0 || low < 0) throw invalid("Malformed percent encoding");
                    bytes.write(high * 16 + low);
                    i += 3;
                }
                result.append(StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())));
            }
            return result.toString();
        } catch (Exception error) { throw invalid("Malformed percent encoding or UTF-8"); }
    }
    private static String decode64(String value) {
        try {
            String compact = value.replaceAll("\\s", "");
            byte[] bytes = Base64.getDecoder().decode(compact.replace('-', '+').replace('_', '/'));
            return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (Exception error) { throw invalid("Invalid Base64 node data"); }
    }
    private static String encode64(String value) { return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8)); }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"); }
    private static String encodeQuery(Map<String, String> query) {
        List<String> parts = new ArrayList<>();
        query.forEach((key, value) -> parts.add(encode(key) + "=" + encode(value)));
        return String.join("&", parts);
    }
    private static int integer(String value, int min, int max) {
        try { int n = Integer.parseInt(value); if (n >= min && n <= max) return n; }
        catch (NumberFormatException ignored) { }
        throw invalid("Numeric node option is out of range");
    }
    private static String validatePorts(String value) {
        if (!value.matches("[0-9]+(?:-[0-9]+)?(?:,[0-9]+(?:-[0-9]+)?)*")) throw invalid("Invalid Hysteria2 port ranges");
        for (String part : value.split(",")) {
            String[] range = part.split("-");
            int start = integer(range[0], 1, 65535);
            if (range.length == 2 && integer(range[1], 1, 65535) < start) throw invalid("Invalid Hysteria2 port range order");
        }
        return value;
    }
    private static boolean booleanValue(String value) {
        if (Set.of("1", "true").contains(value.toLowerCase(Locale.ROOT))) return true;
        if (Set.of("0", "false").contains(value.toLowerCase(Locale.ROOT))) return false;
        throw invalid("Invalid boolean node option");
    }
    private static void bool(Map<String, Object> node, String key, String value) { if (!value.isEmpty()) node.put(key, booleanValue(value)); }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value); }
    private static String required(String value, String reason) { if (value == null || value.isEmpty()) throw invalid(reason); return value; }
    private static <T> void put(Map<String, T> map, String key, T value) { if (value != null && !value.equals("")) map.put(key, value); }
    private static List<String> csv(String value) {
        List<String> values = List.of(value.split(",", -1));
        if (values.stream().anyMatch(String::isBlank)) throw invalid("Empty list option");
        return values;
    }
    private static void exhausted(Map<?, ?> values) { if (!values.isEmpty()) throw invalid("Unsupported node option; use Clash YAML to preserve all settings"); }
    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> input)) throw invalid("Expected node options object");
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : input.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw invalid("Invalid option key");
            result.put(key, entry.getValue());
        }
        return result;
    }
    private static List<?> list(Object value) { if (!(value instanceof List<?> items)) throw invalid("Expected list"); return items; }
    private static String joinList(Object value) {
        List<?> items = list(value);
        if (items.isEmpty() || items.stream().anyMatch(item -> !(item instanceof String) || text(item).contains(","))) throw invalid("Invalid list option");
        return String.join(",", items.stream().map(NodeLinks::text).toList());
    }
    private static String pop(Map<String, Object> map, String key) { return text(map.remove(key)); }
    private static void move(Map<String, Object> node, Map<String, String> query, String source, String target) { put(query, target, pop(node, source)); }
    private static void exportBool(Map<String, Object> node, Map<String, String> query, String source, String target) {
        Object value = node.remove(source);
        if (value != null) {
            if (!(value instanceof Boolean)) throw invalid("Invalid boolean setting");
            query.put(target, Boolean.TRUE.equals(value) ? "1" : "0");
        }
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
