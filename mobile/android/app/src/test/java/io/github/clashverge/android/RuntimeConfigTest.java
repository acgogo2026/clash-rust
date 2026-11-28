package io.github.clashverge.android;

import org.junit.Test;
import org.yaml.snakeyaml.Yaml;

import java.util.Map;

import static org.junit.Assert.*;

public class RuntimeConfigTest {
    @Test
    public void preservesExplicitDnsHostAndProxyDomainPolicies() {
        String source = """
            proxies: [{name: test, type: http, server: private.example, port: 8080}]
            dns:
              use-hosts: false
              use-system-hosts: false
              proxy-server-nameserver: [223.5.5.5]
              proxy-server-nameserver-policy:
                '+.private.example': [192.0.2.53]
            """;
        Map<?, ?> runtime = new Yaml().load(RuntimeConfig.build(source, "rule", false, 9090, "secret"));
        Map<?, ?> dns = (Map<?, ?>) runtime.get("dns");
        assertEquals(false, dns.get("use-hosts"));
        assertEquals(false, dns.get("use-system-hosts"));
        assertEquals(Map.of("+.private.example", java.util.List.of("192.0.2.53")), dns.get("proxy-server-nameserver-policy"));
        Map<?, ?> test = new Yaml().load(RuntimeConfig.buildTest(source, false, 9090, "secret"));
        assertEquals(false, ((Map<?, ?>) test.get("dns")).get("use-hosts"));
        assertEquals(false, ((Map<?, ?>) test.get("dns")).get("use-system-hosts"));
    }

    @Test
    public void standaloneTestsNeverCreateVpnOrProxyListenersOrLoadRoutingDatabases() {
        String source = """
            proxies: [{name: test, type: trojan, server: example.com, port: 443, password: secret}]
            proxy-groups: [{name: Auto, type: url-test, proxies: [test], interval: 10}]
            rules: ['GEOIP,CN,DIRECT', 'MATCH,Auto']
            rule-providers: {rules: {type: file, path: /sdcard/private}}
            geox-url: {geoip: 'https://example.com/private'}
            geo-auto-update: true
            tun: {enable: true, file-descriptor: 3}
            dns: {listen: '0.0.0.0:53', nameserver-policy: {'geosite:cn': ['system']}}
            listeners: [{name: exposed, type: socks, port: 1080}]
            mixed-port: 7890
            external-controller: 0.0.0.0:9090
            """;
        Map<?, ?> output = new Yaml().load(RuntimeConfig.buildTest(source, false, 12345, "random-secret"));
        assertEquals(Map.of("enable", false), output.get("tun"));
        assertEquals("127.0.0.1:12345", output.get("external-controller"));
        assertEquals("random-secret", output.get("secret"));
        for (String key : java.util.List.of("port", "socks-port", "mixed-port", "redir-port", "tproxy-port")) assertEquals(0, output.get(key));
        assertFalse(output.containsKey("listeners"));
        assertFalse(output.containsKey("rule-providers"));
        assertFalse(output.containsKey("geox-url"));
        assertEquals(false, output.get("geo-auto-update"));
        assertEquals(java.util.List.of("MATCH,DIRECT"), output.get("rules"));
        Map<?, ?> dns = (Map<?, ?>) output.get("dns");
        assertFalse(dns.containsKey("listen"));
        assertFalse(dns.containsKey("nameserver-policy"));
        assertEquals("redir-host", dns.get("enhanced-mode"));
        Map<?, ?> group = (Map<?, ?>) ((java.util.List<?>) output.get("proxy-groups")).get(0);
        assertEquals("url-test", group.get("type"));
        assertEquals(10, group.get("interval"));
    }

    @Test
    public void standaloneTestsKeepNodesAndProviderHealthChecks() {
        String source = """
            proxies: [{name: node, type: trojan, server: example.com, port: 443, password: pass}]
            unified-delay: true
            proxy-providers:
              remote: {type: http, url: 'https://example.com/nodes', path: '../../outside', interval: 60, health-check: {enable: true, interval: 30, url: 'https://example.com/generate_204', lazy: false}}
            proxy-groups: [{name: PROXY, type: select, proxies: [node], use: [remote]}]
            """;
        Map<?, ?> output = new Yaml().load(RuntimeConfig.buildTest(source, true, 12345, "secret"));
        assertEquals(true, output.get("unified-delay"));
        assertEquals(true, output.get("ipv6"));
        Map<?, ?> provider = (Map<?, ?>) ((Map<?, ?>) output.get("proxy-providers")).get("remote");
        assertEquals(60, provider.get("interval"));
        assertEquals(Map.of("enable", true, "interval", 30, "url", "https://example.com/generate_204", "lazy", false), provider.get("health-check"));
        assertTrue(((String) provider.get("path")).matches("\\./providers/proxy-providers-[0-9a-f]{64}\\.cache"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeConfig.buildTest(source.replace("https://", "http://"), false, 12345, "secret"));
    }

    @Test
    public void standaloneTestsPreserveChainDependenciesAndGroupStrategies() {
        String source = """
            proxies:
              - {name: A, type: http, server: entry.example, port: 8080}
              - {name: B, type: http, server: exit.example, port: 8080, dialer-proxy: Entry}
              - {name: C, type: http, server: exit.example, port: 8080, dialer-proxy: A}
            proxy-groups:
              - {name: Entry, type: select, proxies: [REJECT, Auto, Backup, Balanced, A], default-selected: A}
              - {name: Auto, type: url-test, proxies: [A], url: 'https://example.com/check', interval: 60, tolerance: 50, lazy: false}
              - {name: Backup, type: fallback, proxies: [REJECT, A], url: 'https://example.com/check', interval: 30, max-failed-times: 1}
              - {name: Balanced, type: load-balance, proxies: [A], url: 'https://example.com/check', interval: 90, strategy: round-robin}
            """;
        Map<?, ?> input = RuntimeConfig.parse(source);
        Map<?, ?> output = new Yaml().load(RuntimeConfig.buildTest(source, false, 12345, "secret"));
        assertEquals(input.get("proxies"), output.get("proxies"));
        assertEquals(input.get("proxy-groups"), output.get("proxy-groups"));
    }

    @Test
    public void standaloneTestsRestoreSelectedEntriesWithoutChangingAutomaticGroups() {
        String source = """
            proxies:
              - {name: A, type: http, server: entry.example, port: 8080}
              - {name: B, type: http, server: exit.example, port: 8080, dialer-proxy: Entry}
            proxy-providers:
              remote: {type: inline, payload: [{name: P, type: http, server: provider.example, port: 8080}]}
            proxy-groups:
              - {name: Entry, type: select, proxies: [REJECT, A], default-selected: REJECT}
              - {name: Auto, type: url-test, proxies: [A], url: 'https://example.com/check', interval: 60}
              - {name: Remote, type: select, use: [remote]}
            """;
        Map<String, String> selections = Map.of("Entry", "A", "Auto", "A", "Remote", "P");
        Map<?, ?> input = RuntimeConfig.parse(source);
        Map<?, ?> output = new Yaml().load(RuntimeConfig.buildTest(source, false, 12345, "secret", selections));
        java.util.List<?> groups = (java.util.List<?>) output.get("proxy-groups");
        assertEquals("A", ((Map<?, ?>) groups.get(0)).get("default-selected"));
        assertEquals(((java.util.List<?>) input.get("proxy-groups")).get(1), groups.get(1));
        assertEquals("P", ((Map<?, ?>) groups.get(2)).get("default-selected"));
        Map<?, ?> defaults = new Yaml().load(RuntimeConfig.buildTest(source, false, 12345, "secret"));
        assertEquals(input.get("proxy-groups"), defaults.get("proxy-groups"));
    }

    @Test
    public void rejectsRemovedRelayGroupsInsteadOfChangingTheirRouting() {
        String source = """
            proxies:
              - {name: A, type: http, server: entry.example, port: 8080}
              - {name: B, type: http, server: exit.example, port: 8080}
            proxy-groups: [{name: Chain, type: relay, proxies: [A, B]}]
            """;
        String expected = "当前内核不支持 relay，请在出口节点使用 dialer-proxy 指向入口节点或入口组";
        assertEquals(expected, assertThrows(IllegalArgumentException.class, () -> RuntimeConfig.parse(source)).getMessage());
        assertEquals(expected, assertThrows(IllegalArgumentException.class, () -> RuntimeConfig.build(source, "rule", false, 12345, "secret")).getMessage());
        assertEquals(expected, assertThrows(IllegalArgumentException.class, () -> RuntimeConfig.buildTest(source, false, 12345, "secret")).getMessage());
    }

    @Test
    public void keepsYaml12StringCredentialsInsteadOfYaml11BooleansAndTimes() {
        for (String password : java.util.List.of("on", "off", "yes", "NO", "12:34:56", "12:34:56.7")) {
            String source = "proxies: [{name: test, type: trojan, server: example.com, port: 443, password: " + password + "}]";
            Map<?, ?> proxy = (Map<?, ?>) ((java.util.List<?>) RuntimeConfig.parse(source).get("proxies")).get(0);
            assertEquals(password, password, proxy.get("password"));
        }
    }

    @Test
    public void keepsDateLikeCredentialsUnchangedWhenBuildingRuntimeYaml() {
        for (String password : java.util.List.of("2026-11-28", "2026-11-28T12:34:56+08:00")) {
            String source = "proxies: [{name: test, type: trojan, server: example.com, port: 443, password: " + password + "}]";
            Map<?, ?> parsed = (Map<?, ?>) ((java.util.List<?>) RuntimeConfig.parse(source).get("proxies")).get(0);
            assertEquals(password, parsed.get("password"));
            Map<?, ?> output = new Yaml().load(RuntimeConfig.build(source, "rule", false, 12345, "secret"));
            Map<?, ?> proxy = (Map<?, ?>) ((java.util.List<?>) output.get("proxies")).get(0);
            assertEquals(password, proxy.get("password"));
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
