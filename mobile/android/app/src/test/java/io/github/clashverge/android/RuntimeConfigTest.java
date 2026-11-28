package io.github.clashverge.android;

import org.junit.Test;
import org.yaml.snakeyaml.Yaml;

import java.util.Map;

import static org.junit.Assert.*;

public class RuntimeConfigTest {
    @Test
    public void keepsYaml12StringCredentialsInsteadOfYaml11BooleansAndTimes() {
        for (String password : java.util.List.of("on", "off", "yes", "NO", "12:34:56", "12:34:56.7")) {
            String source = "proxies: [{name: test, type: trojan, server: example.com, port: 443, password: " + password + "}]";
            Map<?, ?> proxy = (Map<?, ?>) ((java.util.List<?>) RuntimeConfig.parse(source).get("proxies")).get(0);
            assertEquals(password, password, proxy.get("password"));
        }
    }

    @Test
    public void keepsSubRulesReferencedByTheMainRuleList() {
        String source = """
            proxies: []
            rules: ['SUB-RULE,(NETWORK,TCP),web', 'MATCH,DIRECT']
            sub-rules:
              web: ['DOMAIN,example.com,DIRECT', 'MATCH,REJECT']
            """;
        Map<?, ?> output = new Yaml().load(RuntimeConfig.build(source, "rule", false, 12345, "secret"));
        assertEquals(Map.of("web", java.util.List.of("DOMAIN,example.com,DIRECT", "MATCH,REJECT")), output.get("sub-rules"));
    }

    @Test
    public void providerCachesFollowTheirSourceInsteadOfListPosition() {
        String a = "a: {type: http, url: 'https://a.example/sub'}";
        String b = "b: {type: http, url: 'https://b.example/sub'}";
        Map<?, ?> first = (Map<?, ?>) new Yaml().<Map<?, ?>>load(RuntimeConfig.build("proxy-providers: {" + a + ", " + b + "}", "rule", false, 9090, "secret")).get("proxy-providers");
        Map<?, ?> reordered = (Map<?, ?>) new Yaml().<Map<?, ?>>load(RuntimeConfig.build("proxy-providers: {" + b + ", " + a + "}", "rule", false, 9090, "secret")).get("proxy-providers");
        assertEquals(((Map<?, ?>) first.get("a")).get("path"), ((Map<?, ?>) reordered.get("a")).get("path"));
        Map<?, ?> changed = (Map<?, ?>) new Yaml().<Map<?, ?>>load(RuntimeConfig.build("proxy-providers: {a: {type: http, url: 'https://new.example/sub'}}", "rule", false, 9090, "secret")).get("proxy-providers");
        assertNotEquals(((Map<?, ?>) first.get("a")).get("path"), ((Map<?, ?>) changed.get("a")).get("path"));
    }

    @Test
    public void importedConfigurationCannotExposeListenersOrReplaceTunDescriptor() {
        String source = """
            proxies: []
            rules: [MATCH,DIRECT]
            external-controller: 0.0.0.0:9090
            external-controller-tls: 0.0.0.0:9443
            external-ui: /sdcard/untrusted
            listeners: [{name: listener, type: socks, port: 1080}]
            mixed-port: 7890
            allow-lan: true
            secret: attacker
            tun: {file-descriptor: 42, auto-route: true}
            dns: {listen: '0.0.0.0:53', nameserver: ['https://1.1.1.1/dns-query']}
            """;
        Map<String, Object> output = new Yaml().load(RuntimeConfig.build(source, "rule", false, 12345, "new-secret"));
        assertEquals("127.0.0.1:12345", output.get("external-controller"));
        assertEquals("new-secret", output.get("secret"));
        assertEquals(false, output.get("allow-lan"));
        assertEquals(0, output.get("mixed-port"));
        assertFalse(output.containsKey("listeners"));
        assertFalse(output.containsKey("external-ui"));
        assertFalse(output.containsKey("external-controller-tls"));
        Map<?, ?> tun = (Map<?, ?>) output.get("tun");
        assertEquals(3, tun.get("file-descriptor"));
        assertEquals(false, tun.get("auto-route"));
        assertEquals(java.util.List.of(), tun.get("inet6-address"));
        assertFalse(((Map<?, ?>) output.get("dns")).containsKey("listen"));
    }

    @Test
    public void providerDownloadsStayInsidePrivateCoreDirectory() {
        String source = """
            proxy-providers:
              subscription:
                type: http
                url: https://example.com/profile.yaml
                path: ../../profiles/overwrite.yaml
            proxy-groups: [{name: PROXY, type: select, use: [subscription]}]
            rules: ['MATCH,PROXY']
            """;
        Map<?, ?> output = new Yaml().load(RuntimeConfig.build(source, "global", true, 12345, "secret"));
        Map<?, ?> provider = (Map<?, ?>) ((Map<?, ?>) output.get("proxy-providers")).get("subscription");
        assertTrue(((String) provider.get("path")).matches("\\./providers/proxy-providers-[0-9a-f]{64}\\.cache"));
        assertEquals("global", output.get("mode"));
        assertEquals(true, output.get("ipv6"));
        assertEquals(java.util.List.of("fdfe:dcba:9876::1/126"), ((Map<?, ?>) output.get("tun")).get("inet6-address"));
    }

    @Test
    public void rejectsUnsafeOrUnusableConfigurations() {
        for (String source : new String[]{
            "proxies: []\nproxies: []",
            "!!java.net.URL [https://example.com]",
            "hello",
            "port: 7890",
            "proxies: invalid",
            "proxy-providers: {local: {type: file, path: /sdcard/profile.yaml}}",
            "proxy-providers: {remote: {type: http, url: 'http://example.com/profile'}}"
        }) {
            assertThrows(source, RuntimeException.class, () -> RuntimeConfig.build(source, "rule", false, 9090, "secret"));
        }
    }
}
