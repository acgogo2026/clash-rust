package io.github.clashverge.android;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class ProfileImporterTest {
    private static final String LINK = "trojan://example-password@proxy.example:443?security=tls&sni=proxy.example#Node";

    @Test public void acceptsPlainAndBase64LinksAndBuildsASelectableProfile() {
        for (String input : List.of(LINK, "\uFEFF" + LINK, "# imported nodes\n" + LINK,
                Base64.getEncoder().encodeToString(LINK.getBytes(StandardCharsets.UTF_8)),
                Base64.getEncoder().encodeToString(("\uFEFF" + LINK).getBytes(StandardCharsets.UTF_8)),
                Base64.getUrlEncoder().withoutPadding().encodeToString(LINK.getBytes(StandardCharsets.UTF_8)))) {
            Map<String, Object> config = RuntimeConfig.parse(ProfileImporter.normalize(input));
            assertEquals(List.of("MATCH,PROXY"), config.get("rules"));
            Map<?, ?> group = (Map<?, ?>) ((List<?>) config.get("proxy-groups")).get(0);
            assertEquals(List.of("Node", "DIRECT"), group.get("proxies"));
            Map<?, ?> proxy = (Map<?, ?>) ((List<?>) config.get("proxies")).get(0);
            assertEquals("trojan", proxy.get("type"));
            assertEquals("example-password", proxy.get("password"));
        }
    }

    @Test public void deduplicatesNamesAndAvoidsReservedCoreNames() {
        String input = LINK + "\n" + LINK + "\n" + LINK.replace("#Node", "#PROXY");
        Map<?, ?> config = RuntimeConfig.parse(ProfileImporter.normalize(input));
        Map<?, ?> group = (Map<?, ?>) ((List<?>) config.get("proxy-groups")).get(0);
        assertEquals(List.of("Node", "Node (2)", "PROXY (2)", "DIRECT"), group.get("proxies"));
    }

    @Test public void reservesPassRuleForTheCoreInLinksJsonAndBareYaml() {
        String json = "{\"outbounds\":[{\"type\":\"http\",\"tag\":\"PASS-RULE\",\"server\":\"proxy.example\",\"server_port\":8080}]}";
        for (String input : List.of(LINK.replace("#Node", "#PASS-RULE"), json)) {
            Map<?, ?> config = RuntimeConfig.parse(ProfileImporter.normalize(input));
            Map<?, ?> node = (Map<?, ?>) ((List<?>) config.get("proxies")).get(0);
            assertEquals("PASS-RULE (2)", node.get("name"));
        }
        assertThrows(IllegalArgumentException.class, () -> ProfileImporter.normalize(
            "proxies: [{name: PASS-RULE, type: http, server: proxy.example, port: 8080}]"));
    }

    @Test public void keepsCompleteClashRulesAndAddsRoutingToBareNodeCollections() {
        String yaml = "proxies: [{name: original, type: trojan, server: proxy.example, port: 443, password: test}]\n";
        Map<?, ?> bare = RuntimeConfig.parse(ProfileImporter.normalize(yaml));
        assertEquals(List.of("MATCH,PROXY"), bare.get("rules"));
        Map<?, ?> complete = RuntimeConfig.parse(ProfileImporter.normalize(yaml + "rules: ['MATCH,original']\n"));
        assertEquals(List.of("MATCH,original"), complete.get("rules"));
        assertFalse(complete.containsKey("proxy-groups"));
    }

    @Test public void convertsJsonOutboundsAndExportsRoundTrippableLinks() {
        String input = """
            {"outbounds": [{"type":"trojan", "tag":"json-node", "server":"proxy.example",
              "server_port":443, "password":"test", "tls":{"enabled":true, "server_name":"proxy.example"}},
              {"type":"direct", "tag":"direct"}]}
            """;
        String yaml = ProfileImporter.normalize(input);
        String links = ProfileImporter.exportLinks(yaml);
        Map<?, ?> original = RuntimeConfig.parse(yaml);
        Map<?, ?> imported = RuntimeConfig.parse(ProfileImporter.normalize(links));
        Map<?, ?> node = (Map<?, ?>) ((List<?>) original.get("proxies")).get(0);
        Map<?, ?> restored = (Map<?, ?>) ((List<?>) imported.get("proxies")).get(0);
        for (String key : List.of("type", "server", "port", "password", "sni")) {
            assertEquals(key, node.get(key), restored.get(key));
        }
    }

    @Test public void rejectsInvalidInputWithoutEchoingSecrets() {
        for (String input : List.of("", "hello", "<html>sign in</html>",
                "proxies: []\nproxies: []", "unknown://secret-password@proxy.example", "{\"outbounds\":[]}")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> ProfileImporter.normalize(input));
            assertFalse(error.getMessage(), error.getMessage().contains("secret-password"));
        }
    }

    @Test public void refusesIncompleteLinkExportsOfProviderConfigurations() {
        String yaml = "proxy-providers: {remote: {type: http, url: 'https://example.com/sub'}}\n";
        assertThrows(IllegalArgumentException.class, () -> ProfileImporter.exportLinks(yaml));
    }

    @Test public void preservesBareYamlNodeNamesReferencedByOtherNodes() {
        String yaml = """
            proxies:
              - {name: ' hop ', type: trojan, server: proxy.example, port: 443, password: fixture}
              - {name: destination, type: trojan, server: target.example, port: 443, password: fixture, dialer-proxy: ' hop '}
            """;
        Map<?, ?> config = RuntimeConfig.parse(ProfileImporter.normalize(yaml));
        List<?> proxies = (List<?>) config.get("proxies");
        assertEquals(((Map<?, ?>) proxies.get(0)).get("name"), ((Map<?, ?>) proxies.get(1)).get("dialer-proxy"));
        assertEquals(" hop ", ((Map<?, ?>) proxies.get(0)).get("name"));
        String colliding = yaml.replace(" hop ", "PROXY");
        Map<?, ?> collision = RuntimeConfig.parse(ProfileImporter.normalize(colliding));
        assertEquals("PROXY", ((Map<?, ?>) ((List<?>) collision.get("proxies")).get(0)).get("name"));
        assertEquals(List.of("MATCH,PROXY (2)"), collision.get("rules"));
        assertThrows(IllegalArgumentException.class, () -> ProfileImporter.normalize(yaml.replace("name: destination", "name: ' hop '")));
    }
}
