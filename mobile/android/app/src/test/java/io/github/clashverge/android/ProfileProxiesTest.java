package io.github.clashverge.android;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class ProfileProxiesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void showsLocalNodesAndGroupsWithoutCredentialsOrLiveSelection() {
        String source = """
            proxies:
              - {name: A, type: trojan, server: secret.example, password: private-password, port: 443}
              - {name: B, type: ss, server: secret.example, password: private-password, port: 443}
            proxy-groups:
              - {name: PROXY, type: select, proxies: [A, DIRECT, missing]}
            rules: ['MATCH,PROXY']
            """;
        Map<String, Object> result = ProfileProxies.preview(source, null);
        Map<?, ?> proxies = (Map<?, ?>) result.get("proxies");
        assertEquals(Map.of("name", "A", "type", "Trojan"), proxies.get("A"));
        assertEquals(List.of("A", "DIRECT"), ((Map<?, ?>) proxies.get("PROXY")).get("all"));
        assertEquals(List.of("DIRECT", "REJECT", "A", "B", "PROXY"), ((Map<?, ?>) proxies.get("GLOBAL")).get("all"));
        assertEquals(List.of("PROXY"), result.get("unavailableGroups"));
        assertEquals(true, result.get("offline"));
        assertFalse(result.toString().contains("private-password"));
        assertFalse(result.toString().contains("secret.example"));
        for (Object proxy : proxies.values()) assertFalse(((Map<?, ?>) proxy).containsKey("now"));
    }

    @Test public void showsNodesWithoutExplicitGroupsAndKeepsADeclaredGlobal() {
        Map<?, ?> result = ProfileProxies.preview("proxies: [{name: A, type: vless}]\nrules: [MATCH,A]", null);
        Map<?, ?> proxies = (Map<?, ?>) result.get("proxies");
        assertEquals(List.of("DIRECT", "REJECT", "A"), ((Map<?, ?>) proxies.get("GLOBAL")).get("all"));
        result = ProfileProxies.preview("proxies: [{name: A, type: vless}]\nproxy-groups: [{name: GLOBAL, type: select, proxies: [A]}]", null);
        proxies = (Map<?, ?>) result.get("proxies");
        assertEquals(List.of("A"), ((Map<?, ?>) proxies.get("GLOBAL")).get("all"));
    }

    @Test public void expandsInlineProvidersAndMarksUnsupportedTransforms() {
        String source = """
            proxy-providers:
              inline:
                type: inline
                payload: [{name: Local, type: trojan, password: secret}]
              filtered:
                type: inline
                filter: region
                payload: [{name: Hidden, type: trojan}]
            proxy-groups:
              - {name: PROXY, type: select, use: [inline, filtered]}
              - {name: Complex, type: select, include-all-providers: true, filter: region}
            """;
        Map<String, Object> result = ProfileProxies.preview(source, null);
        Map<?, ?> proxies = (Map<?, ?>) result.get("proxies");
        assertEquals(List.of("Local"), ((Map<?, ?>) proxies.get("PROXY")).get("all"));
        assertFalse(proxies.containsKey("Hidden"));
        assertEquals(List.of("filtered"), result.get("unavailableProviders"));
        assertEquals(List.of("PROXY", "Complex"), result.get("unavailableGroups"));
        assertEquals(2, result.get("providerCount"));
    }

    @Test public void onlyReadsTheCurrentSourceHashedCacheAndRejectsBrokenCaches() throws Exception {
        File directory = temporary.newFolder();
        String source = "proxy-providers: {remote: {type: http, url: 'https://example.com/sub', path: '../private'}}\n"
            + "proxy-groups: [{name: PROXY, type: select, use: [remote]}]";
        Map<?, ?> runtime = RuntimeConfig.parse(RuntimeConfig.build(source, "rule", false, 9090, "test"));
        Map<?, ?> provider = (Map<?, ?>) ((Map<?, ?>) runtime.get("proxy-providers")).get("remote");
        File cache = new File(directory, (String) provider.get("path"));
        assertTrue(cache.getParentFile().mkdirs());
        Files.write(cache.toPath(), "proxies: [{name: Cached, type: tuic, password: private}]".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> result = ProfileProxies.preview(source, directory);
        Map<?, ?> proxies = (Map<?, ?>) result.get("proxies");
        assertEquals(List.of("Cached"), ((Map<?, ?>) proxies.get("PROXY")).get("all"));
        assertEquals(List.of(), result.get("unavailableProviders"));
        assertFalse(result.toString().contains("private"));
        assertEquals(List.of("remote"), ProfileProxies.preview(source.replace("/sub", "/changed"), directory).get("unavailableProviders"));
        Files.write(cache.toPath(), new byte[] {(byte) 0xc3, 0x28});
        assertEquals(List.of("remote"), ProfileProxies.preview(source, directory).get("unavailableProviders"));
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(cache, "rw")) {
            file.setLength(RuntimeConfig.MAX_BYTES + 1L);
        }
        assertEquals(List.of("remote"), ProfileProxies.preview(source, directory).get("unavailableProviders"));
    }

    @Test public void keepsUnreferencedInlineNodesVisibleAndDoesNotGuessNameCollisions() {
        String source = """
            proxies: [{name: Existing, type: trojan}]
            proxy-providers:
              extra: {type: inline, payload: [{name: Additional, type: vless}]}
              collision: {type: inline, payload: [{name: Existing, type: ss}]}
              renamed: {type: inline, override: {additional-prefix: prefix}, payload: [{name: Raw, type: tuic}]}
            rules: ['MATCH,DIRECT']
            """;
        Map<String, Object> result = ProfileProxies.preview(source, null);
        Map<?, ?> proxies = (Map<?, ?>) result.get("proxies");
        assertTrue(proxies.values().stream().anyMatch(value -> value instanceof Map<?, ?> group
            && "Offline".equals(group.get("type")) && List.of("Additional").equals(group.get("all"))));
        assertEquals("Trojan", ((Map<?, ?>) proxies.get("Existing")).get("type"));
        assertEquals(List.of("collision", "renamed"), result.get("unavailableProviders"));
        assertFalse(proxies.containsKey("Raw"));
    }
}
