package io.github.clashverge.android;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.Assert.*;

public class ProfileSourceTest {
    private static final String LINK = "trojan://fixture-password@proxy.example:443#Original";

    @Test public void editingRestoresOriginalLinksBase64AndYamlInsteadOfGeneratedYaml() {
        for (String original : List.of(LINK, Base64.getEncoder().encodeToString(LINK.getBytes(StandardCharsets.UTF_8)),
                "# retain my comments\nproxies: []\nrules: ['MATCH,DIRECT']\n")) {
            String normalized = ProfileImporter.normalize(original);
            assertEquals(original, ProfileSource.restore(normalized, ProfileSource.encode(normalized, original)));
        }
    }

    @Test public void legacyOrStaleSourceFallsBackToTheCurrentConfiguration() {
        String first = ProfileImporter.normalize(LINK);
        String next = ProfileImporter.normalize(LINK.replace("Original", "Updated"));
        assertEquals(first, ProfileSource.restore(first, null));
        assertEquals(first, ProfileSource.restore(first, "incomplete"));
        assertEquals(next, ProfileSource.restore(next, ProfileSource.encode(first, LINK)));
    }

}
