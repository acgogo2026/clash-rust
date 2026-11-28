package io.github.clashverge.android;

import org.junit.Test;
import org.yaml.snakeyaml.Yaml;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class JsonConfigImporterTest {
    private static List<Map<String, Object>> parse(String source) {
        return JsonConfigImporter.convert(new Yaml().load(source));
    }

    @Test public void singBoxRealityAndWebSocketPreserveConnectionParameters() {
        List<Map<String, Object>> proxies = parse("""
            outbounds:
              - type: selector
                tag: select
                outbounds: [node]
              - type: vless
                tag: node
                server: example.com
                server_port: 443
                uuid: 00000000-0000-4000-8000-000000000001
                flow: xtls-rprx-vision
                tls:
                  enabled: true
                  server_name: front.example.com
                  alpn: [h2, http/1.1]
                  utls: {enabled: true, fingerprint: chrome}
                  reality: {enabled: true, public_key: test-public-key, short_id: '0123456789abcdef'}
              - type: vmess
                tag: ws
                server: example.org
                server_port: 8443
                uuid: 00000000-0000-4000-8000-000000000002
                security: chacha20-poly1305
                alter_id: 0
                global_padding: true
                authenticated_length: true
                tls: {enabled: true, server_name: front.example.org, insecure: false}
                transport:
                  type: ws
                  path: /socket
                  headers: {Host: cdn.example.org}
                  max_early_data: 2048
                  early_data_header_name: Sec-WebSocket-Protocol
              - type: direct
            """);
        assertEquals(2, proxies.size());
        Map<String, Object> reality = proxies.get(0);
        assertEquals("vless", reality.get("type"));
        assertEquals("xudp", reality.get("packet-encoding"));
        assertEquals("front.example.com", reality.get("servername"));
        assertEquals(Map.of("public-key", "test-public-key", "short-id", "0123456789abcdef"), reality.get("reality-opts"));
        Map<String, Object> ws = proxies.get(1);
        assertEquals("ws", ws.get("network"));
        assertEquals("chacha20-poly1305", ws.get("cipher"));
        assertEquals(true, ws.get("global-padding"));
        assertEquals(true, ws.get("authenticated-length"));
        assertEquals(Map.of("path", "/socket", "headers", Map.of("Host", "cdn.example.org"),
            "max-early-data", 2048, "early-data-header-name", "Sec-WebSocket-Protocol"), ws.get("ws-opts"));
    }

    @Test public void singBoxQuicAndAnyTlsPreserveObfuscationAndTimingUnits() {
        List<Map<String, Object>> proxies = parse("""
            outbounds:
              - type: hysteria2
                tag: hy
                server: example.com
                server_port: 443
                password: hy-secret
                up_mbps: 50
                down_mbps: 100
                obfs: {type: salamander, password: obfs-secret}
                tls: {enabled: true, server_name: hy.example.com, alpn: [h3]}
              - type: tuic
                server: example.com
                server_port: 443
                uuid: 00000000-0000-4000-8000-000000000001
                password: tuic-secret
                congestion_control: bbr
                udp_relay_mode: native
                zero_rtt_handshake: true
                heartbeat: 1.5s
                tls: {enabled: true, server_name: tuic.example.com, alpn: [h3]}
              - type: anytls
                server: example.com
                server_port: 443
                password: any-secret
                idle_session_check_interval: 30s
                idle_session_timeout: 1m
                min_idle_session: 2
                tls: {enabled: true, server_name: tls.example.com}
            """);
        assertEquals("50 Mbps", proxies.get(0).get("up"));
        assertEquals("salamander", proxies.get(0).get("obfs"));
        assertEquals("obfs-secret", proxies.get(0).get("obfs-password"));
        assertEquals(1500, proxies.get(1).get("heartbeat-interval"));
        assertEquals(true, proxies.get(1).get("reduce-rtt"));
        assertEquals("bbr", proxies.get(1).get("congestion-controller"));
        assertEquals(30, proxies.get(2).get("idle-session-check-interval"));
        assertEquals(60, proxies.get(2).get("idle-session-timeout"));
    }

    @Test public void xrayLegacyVnextExtractsEveryUserAndGrpcTls() {
        List<Map<String, Object>> proxies = parse("""
            outbounds:
              - protocol: vmess
                tag: vmess-users
                settings:
                  vnext:
                    - address: example.com
                      port: 443
                      users:
                        - {id: '00000000-0000-4000-8000-000000000001', alterId: 0, security: auto}
                        - {id: '00000000-0000-4000-8000-000000000002', alterId: 0, security: aes-128-gcm}
                streamSettings:
                  network: grpc
                  security: tls
                  tlsSettings: {serverName: grpc.example.com, alpn: [h2], fingerprint: firefox}
                  grpcSettings: {serviceName: tunnel, multiMode: false}
              - protocol: freedom
                settings: {}
            """);
        assertEquals(2, proxies.size());
        assertEquals("vmess-users 1", proxies.get(0).get("name"));
        assertEquals("vmess-users 2", proxies.get(1).get("name"));
        assertEquals("aes-128-gcm", proxies.get(1).get("cipher"));
        assertEquals("grpc", proxies.get(0).get("network"));
        assertEquals("firefox", proxies.get(0).get("client-fingerprint"));
        assertEquals(Map.of("grpc-service-name", "tunnel"), proxies.get(0).get("grpc-opts"));
    }

    @Test public void singBoxTuicUdpOverStreamKeepsVersionTwo() {
        Map<String, Object> proxy = parse("""
            outbounds:
              - type: tuic
                server: example.com
                server_port: 443
                uuid: 00000000-0000-4000-8000-000000000001
                udp_over_stream: true
                tls: {enabled: true}
            """).get(0);
        assertEquals(true, proxy.get("udp-over-stream"));
        assertEquals(2, proxy.get("udp-over-stream-version"));
    }

    @Test public void tuicDisablingSniNeverDisablesCertificateVerificationImplicitly() {
        String source = """
            outbounds:
              - type: tuic
                server: example.com
                server_port: 443
                uuid: 00000000-0000-4000-8000-000000000001
                tls: {enabled: true, disable_sni: true%s}
            """;
        for (String insecure : List.of("", ", insecure: false")) {
            assertThrows(IllegalArgumentException.class, () -> parse(source.formatted(insecure)));
        }
        Map<String, Object> proxy = parse(source.formatted(", insecure: true")).get(0);
        assertEquals(true, proxy.get("disable-sni"));
        assertEquals(true, proxy.get("skip-cert-verify"));
    }

    @Test public void xrayFlatSettingsAndRealityAreSupported() {
        Map<String, Object> proxy = parse("""
            {"outbounds":[{"protocol":"vless","tag":"flat","settings":{
              "address":"example.com","port":443,"id":"00000000-0000-4000-8000-000000000001",
              "encryption":"none","flow":"xtls-rprx-vision"},
              "streamSettings":{"network":"raw","security":"reality","realitySettings":{
                "serverName":"front.example.com","fingerprint":"chrome","publicKey":"test-key","shortId":"1234"}}}]}
            """).get(0);
        assertEquals("flat", proxy.get("name"));
        assertEquals(true, proxy.get("tls"));
        assertEquals("front.example.com", proxy.get("servername"));
        assertEquals(Map.of("public-key", "test-key", "short-id", "1234"), proxy.get("reality-opts"));
    }

    @Test public void basicSsSocksAndHttpKeepCredentials() {
        List<Map<String, Object>> proxies = parse("""
            outbounds:
              - type: shadowsocks
                server: example.com
                server_port: 8388
                method: aes-128-gcm
                password: ss-secret
                udp_over_tcp: {enabled: true, version: 2}
              - type: socks
                server: 127.0.0.1
                server_port: 1080
                username: sock-user
                password: sock-secret
                version: '5'
              - protocol: http
                tag: http-users
                settings:
                  servers:
                    - address: example.com
                      port: 3128
                      users: [{user: user, pass: http-secret}]
            """);
        assertEquals("ss", proxies.get(0).get("type"));
        assertEquals(true, proxies.get(0).get("udp-over-tcp"));
        assertEquals(2, proxies.get(0).get("udp-over-tcp-version"));
        assertEquals("sock-user", proxies.get(1).get("username"));
        assertEquals("http-secret", proxies.get(2).get("password"));
    }

    @Test public void unsupportedSecurityAndTransportNeverSilentlyDowngrade() {
        for (String extra : List.of(
            "detour: another-node", "multiplex: {enabled: true}", "transport: {type: xhttp}",
            "tls: {enabled: true, certificate_path: '/private/ca.pem'}",
            "tls: {enabled: true, insecure: true, certificate_public_key_sha256: ['private-pin']}",
            "transport: {type: grpc, permit_without_stream: true}", "network: udp", "packet_encoding: ''")) {
            String source = "outbounds:\n  - type: vless\n    server: example.com\n    server_port: 443\n"
                + "    uuid: secret-user-id\n    " + extra + "\n";
            IllegalArgumentException error = assertThrows(extra, IllegalArgumentException.class, () -> parse(source));
            assertTrue(error.getMessage().contains("第 1 个出站"));
            assertFalse(error.getMessage().contains("secret-user-id"));
            assertFalse(error.getMessage().contains("private-pin"));
            assertFalse(error.getMessage().contains("another-node"));
        }
    }

    @Test public void malformedEntriesRejectTheWholeImportAndDoNotRevealCredentials() {
        for (String source : List.of(
            "outbounds: [{type: direct}]",
            "outbounds: [{type: socks, server: example.com, server_port: 1.5}]",
            "outbounds: [{type: socks, server: example.com, server_port: 65536}]",
            "outbounds: [{type: socks, server: example.com, server_port: '443'}]",
            "outbounds: [{type: vless, server: example.com, server_port: 443}]",
            "outbounds: [{type: trojan, server: example.com, server_port: 443, password: private-password}]",
            "outbounds: [{type: socks, server: example.com, server_port: 1080}, {type: invalid, password: private-password}]")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> parse(source));
            assertFalse(error.getMessage().contains("private-password"));
        }
    }

    @Test public void httpUpgradeAndTrojanTlsUseMihomoWebSocketOptions() {
        Map<String, Object> proxy = parse("""
            outbounds:
              - protocol: trojan
                settings: {servers: [{address: example.com, port: 443, password: test-password}]}
                streamSettings:
                  security: tls
                  tlsSettings: {serverName: front.example.com}
                  network: httpupgrade
                  httpupgradeSettings: {host: front.example.com, path: /upgrade}
            """).get(0);
        assertEquals("front.example.com", proxy.get("sni"));
        assertEquals("ws", proxy.get("network"));
        assertEquals(Map.of("path", "/upgrade", "headers", Map.of("Host", "front.example.com"), "v2ray-http-upgrade", true), proxy.get("ws-opts"));
    }

    @Test public void xrayPacketEncodingNeverSilentlyChangesVlessUdpFraming() {
        String source = """
            {"outbounds":[{"protocol":"%s","settings":{
              "address":"example.com","port":443,"id":"00000000-0000-4000-8000-000000000001",
              "packetEncoding":"%s"}}]}
            """;
        for (String encoding : List.of("", "none", "unknown")) {
            assertThrows(IllegalArgumentException.class, () -> parse(source.formatted("vless", encoding)));
        }
        for (String encoding : List.of("packet", "xudp")) {
            assertEquals(encoding, parse(source.formatted("vless", encoding)).get(0).get("packet-encoding"));
        }
        assertEquals("none", parse(source.formatted("vmess", "none")).get(0).get("packet-encoding"));
        assertThrows(IllegalArgumentException.class, () -> parse(source.formatted("vmess", "unknown")));
    }
}
