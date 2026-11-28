package io.github.clashverge.android;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class NodeLinksTest {
    private static final String ID = "12345678-1234-4234-8234-123456789abc";
    private static String b64(String text) { return Base64.getEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8)); }
    private static Map<String, Object> first(String text) { return NodeLinks.parse(text).get(0); }

    @Test public void shadowsocksSupportsBothEncodingsAndEscapedCredentials() {
        Map<String, Object> node = first("ss://" + b64("aes-128-gcm:p:a+ss") + "@[2001:db8::1]:443#%E8%8A%82%E7%82%B9");
        assertEquals("p:a+ss", node.get("password"));
        assertEquals("2001:db8::1", node.get("server"));
        assertEquals("节点", node.get("name"));
        assertEquals("p:a+ss", first("ss://" + b64("aes-128-gcm:p:a+ss@example.com:8388") + "#legacy").get("password"));
        assertEquals("p+a:ss", first("ss://aes-128-gcm:p%2Ba%3Ass@example.com:8388").get("password"));
    }

    @Test public void vlessPreservesRealityVisionAndCertificateVerification() {
        Map<String, Object> node = first("vless://" + ID + "@example.com:443?security=reality&flow=xtls-rprx-vision&pbk=public-key&sid=abcd&sni=tls.example.com&fp=chrome&type=tcp#Reality");
        assertEquals(true, node.get("tls"));
        assertEquals("xtls-rprx-vision", node.get("flow"));
        assertEquals(Map.of("public-key", "public-key", "short-id", "abcd"), node.get("reality-opts"));
        assertFalse(Boolean.TRUE.equals(node.get("skip-cert-verify")));
    }

    @Test public void vmessJsonPreservesWebsocketTlsAndNumericFields() {
        String json = "{\"v\":\"2\",\"ps\":\"vm\",\"add\":\"example.com\",\"port\":443,\"id\":\"" + ID + "\",\"aid\":\"0\",\"net\":\"ws\",\"type\":\"none\",\"host\":\"cdn.example.com\",\"path\":\"/ws?ed=2048\",\"tls\":\"tls\",\"sni\":\"tls.example.com\",\"alpn\":\"h2,http/1.1\"}";
        Map<String, Object> node = first("vmess://" + b64(json));
        assertEquals(443, node.get("port"));
        assertEquals(0, node.get("alterId"));
        assertEquals("tls.example.com", node.get("servername"));
        assertEquals(List.of("h2", "http/1.1"), node.get("alpn"));
        Map<?, ?> ws = (Map<?, ?>) node.get("ws-opts");
        assertEquals(Map.of("Host", "cdn.example.com"), ws.get("headers"));
        assertEquals(2048, ws.get("max-early-data"));
        assertEquals("/ws", ws.get("path"));
    }

    @Test public void grpcAndTrojanWebsocketKeepRequiredTransportFields() {
        Map<?, ?> node = first("vless://" + ID + "@example.com:443?security=tls&type=grpc&serviceName=tunnel&sni=tls.example.com");
        assertEquals(Map.of("grpc-service-name", "tunnel"), node.get("grpc-opts"));
        node = first("trojan://p%3A%2Bass@example.com:443?type=ws&host=cdn.example.com&path=%2Fws&sni=tls.example.com");
        assertEquals("p:+ass", node.get("password"));
        assertEquals(Map.of("path", "/ws", "headers", Map.of("Host", "cdn.example.com")), node.get("ws-opts"));
    }

    @Test public void hysteriaTuicAndAnyTlsPreserveAuthenticationAndTls() {
        Map<?, ?> hy = first("hy2://p%3Aa%2Bss@example.com/?sni=tls.example.com&obfs=salamander&obfs-password=obfs&insecure=1");
        assertEquals("p:a+ss", hy.get("password"));
        assertEquals(443, hy.get("port"));
        assertEquals("salamander", hy.get("obfs"));
        assertEquals(true, hy.get("skip-cert-verify"));
        Map<?, ?> tuic = first("tuic://" + ID + ":p%3Aa%2Bss@example.com:443?congestion_control=bbr&udp_relay_mode=native&alpn=h3");
        assertEquals(ID, tuic.get("uuid"));
        assertEquals("p:a+ss", tuic.get("password"));
        assertEquals("bbr", tuic.get("congestion-controller"));
        assertEquals("password", first("anytls://password@example.com:443?sni=tls.example.com").get("password"));
    }

    @Test public void supportsSsrAndShadowsocksPluginsWithoutDroppingOptions() {
        String ssr = "example.com:443:auth_sha1_v4:aes-128-cfb:tls1.2_ticket_auth:" + b64("password")
            + "/?remarks=" + b64("SSR") + "&obfsparam=" + b64("tls.example.com") + "&protoparam=" + b64("user");
        Map<?, ?> node = first("ssr://" + b64(ssr));
        assertEquals("auth_sha1_v4", node.get("protocol"));
        assertEquals("tls.example.com", node.get("obfs-param"));
        node = first("ss://" + b64("aes-128-gcm:password") + "@example.com:443?plugin=v2ray-plugin%3Bmode%3Dwebsocket%3Bhost%3Dcdn.example.com%3Bpath%3D%2Fws%3Btls");
        assertEquals("v2ray-plugin", node.get("plugin"));
        assertEquals(true, ((Map<?, ?>) node.get("plugin-opts")).get("tls"));
    }

    @Test public void unsupportedAndMalformedLinksFailTheWholeImportWithoutSecrets() {
        String good = "trojan://password@example.com:443#good";
        for (String bad : List.of("bad://secret@example.com:443", "vless://" + ID + "@example.com:443?type=xhttp&extra=secret",
            "vless://" + ID + "@example.com:443?security=reality", "trojan://secret@example.com:99999",
            "vmess://not-base64", "ss://not-base64", "trojan://secret@example.com:443?type=ws&unknown=secret")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> NodeLinks.parse(good + "\n" + bad));
            assertTrue(error.getMessage(), error.getMessage().contains("2"));
            assertFalse(error.getMessage(), error.getMessage().contains("secret"));
            assertFalse(error.getMessage(), error.getMessage().contains("example.com"));
        }
    }

    @Test public void generatedNamesAreUniqueAndAvoidBuiltInProxyNames() {
        List<Map<String, Object>> nodes = NodeLinks.parse("trojan://p@example.com:443#DIRECT\ntrojan://p@example.com:443#DIRECT\ntrojan://p@example.com:443#DIRECT-2");
        assertEquals(3, nodes.stream().map(n -> n.get("name")).distinct().count());
        assertFalse(nodes.stream().anyMatch(n -> "DIRECT".equals(n.get("name"))));
    }

    @Test public void nodeLinkExportRoundTripsAllSupportedProtocols() {
        String links = "ss://" + b64("aes-128-gcm:p:a+ss") + "@example.com:443#SS\n"
            + "vless://" + ID + "@example.com:443?security=reality&flow=xtls-rprx-vision&pbk=public-key&sid=abcd&sni=tls.example.com&type=tcp#VL\n"
            + "vmess://" + ID + "@example.com:443?security=tls&type=ws&host=cdn.example.com&path=%2Fws#VM\n"
            + "trojan://p%3A%2Bss@example.com:443?type=grpc&serviceName=tunnel#TR\n"
            + "hy2://password@example.com:443?obfs=salamander&obfs-password=obfs&sni=tls.example.com#HY\n"
            + "tuic://" + ID + ":password@example.com:443?congestion_control=bbr&alpn=h3#TU\n"
            + "anytls://password@example.com:443?sni=tls.example.com#AT";
        List<Map<String, Object>> nodes = NodeLinks.parse(links);
        assertEquals(nodes, NodeLinks.parse(NodeLinks.export(nodes)));
    }

    @Test public void exportRejectsFeaturesNotRepresentableInALink() {
        Map<String, Object> node = first("trojan://password@example.com:443");
        node.put("dialer-proxy", "upstream");
        assertThrows(IllegalArgumentException.class, () -> NodeLinks.export(List.of(node)));
    }

    @Test public void exportsLegacyVmessJsonAndHysteriaPortHopping() {
        String json = "{\"v\":\"2\",\"ps\":\"legacy\",\"add\":\"example.com\",\"port\":443,\"id\":\"" + ID + "\",\"aid\":64,\"net\":\"tcp\",\"type\":\"none\",\"tls\":\"tls\"}";
        List<Map<String, Object>> nodes = NodeLinks.parse("vmess://" + b64(json));
        assertEquals(nodes, NodeLinks.parse(NodeLinks.export(nodes)));
        nodes = NodeLinks.parse("hy2://password@[2001:db8::1]:443,5000-6000?sni=tls.example.com#hopping");
        assertEquals("443,5000-6000", nodes.get(0).get("ports"));
        assertEquals(nodes, NodeLinks.parse(NodeLinks.export(nodes)));
    }

    @Test public void legacyShadowsocksKeepsLiteralCredentialCharacters() {
        for (String password : List.of("literal%41", "hash#slash/?", "space and@colon:plus+")) {
            String link = "ss://" + b64("aes-128-gcm:" + password + "@example.com:8388") + "#name@label";
            Map<String, Object> node = first(link);
            assertEquals(password, node.get("password"));
            assertEquals("name@label", node.get("name"));
            assertEquals("example.com", node.get("server"));
        }
    }

    @Test public void exportKeepsDisabledPluginMultiplexing() {
        String link = "ss://" + b64("aes-128-gcm:fixture")
            + "@example.com:443?plugin=v2ray-plugin%3Bmode%3Dwebsocket%3Btls%3Dfalse%3Bmux%3Dfalse";
        List<Map<String, Object>> nodes = NodeLinks.parse(link);
        assertEquals(nodes, NodeLinks.parse(NodeLinks.export(nodes)));
    }

    @Test public void rejectsVlessUdpModeThatThePinnedCoreCannotImplement() {
        assertThrows(IllegalArgumentException.class, () -> first("vless://" + ID + "@example.com:443?packetEncoding=none"));
    }

    @Test public void exportDoesNotEnableUdpWhenAbsentFromYaml() {
        Map<String, Object> node = first("trojan://fixture@example.com:443");
        node.remove("udp");
        assertThrows(IllegalArgumentException.class, () -> NodeLinks.export(List.of(node)));
    }

    @Test public void malformedUtf8EscapesCannotChangeCredentialsSilently() {
        assertThrows(IllegalArgumentException.class, () -> first("trojan://invalid%C3%28@example.com:443"));
        assertEquals("valid\uFFFD", first("trojan://valid%EF%BF%BD@example.com:443").get("password"));
    }

    @Test public void byteOrderMarkOnlyAtDocumentStartIsRemoved() {
        String password = "before\uFEFFafter";
        assertEquals(password, first("\uFEFFtrojan://" + password + "@example.com:443#Node").get("password"));
        assertEquals(password, first("trojan://before%EF%BB%BFafter@example.com:443#Node").get("password"));
        assertEquals("Node\uFEFFlabel", first("trojan://fixture@example.com:443#Node\uFEFFlabel").get("name"));
    }

    @Test public void websocketPathQueriesKeepRepeatedKeysAndOriginalEncoding() {
        String path = "/ws?tag=a&tag=b&token=a+b&label=%2f";
        for (String suffix : List.of("", "&ed=2048")) {
            String encodedPath = java.net.URLEncoder.encode(path + suffix, StandardCharsets.UTF_8);
            Map<String, Object> node = first("trojan://fixture@example.com:443?type=ws&path=" + encodedPath);
            Map<?, ?> options = (Map<?, ?>) node.get("ws-opts");
            assertEquals(path, options.get("path"));
            assertEquals(suffix.isEmpty() ? null : 2048, options.get("max-early-data"));
            assertEquals(node, first(NodeLinks.export(List.of(node))));
        }
        assertThrows(IllegalArgumentException.class, () -> first(
            "trojan://fixture@example.com:443?type=ws&path=%2Fws%3Fed%3D1%26ed%3D2"));
    }

    @Test public void tuicDisablingSniRequiresExplicitInsecureConsent() {
        String link = "tuic://" + ID + ":fixture@example.com:443?disable_sni=true";
        for (String suffix : List.of("", "&insecure=false")) {
            assertThrows(IllegalArgumentException.class, () -> first(link + suffix));
        }
        Map<String, Object> node = first(link + "&insecure=true");
        assertEquals(true, node.get("disable-sni"));
        assertEquals(true, node.get("skip-cert-verify"));
        assertEquals(node, first(NodeLinks.export(List.of(node))));
    }
}
