package io.github.clashverge.android;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class AppRepositoryTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void deletingProfileRemovesRuntimeSecretsAndOnlyItsOwnCache() throws Exception {
        File parent = temporary.newFolder("core");
        File profile = new File(parent, "deleted-profile");
        File providers = new File(profile, "providers");
        assertTrue(providers.mkdirs());
        Files.write(new File(profile, "runtime.yaml").toPath(), "secret: private".getBytes());
        Files.write(new File(providers, "nodes.yaml").toPath(), "proxies: []".getBytes());
        File other = new File(parent, "retained-profile");
        assertTrue(other.mkdir());
        AppRepository.deleteCoreDirectory(parent, "deleted-profile");
        assertFalse(profile.exists());
        assertTrue(other.isDirectory());
    }

    @Test
    public void deletionRejectsPathsOutsideTheCoreDirectory() throws Exception {
        File parent = temporary.newFolder("core");
        File other = temporary.newFolder("other");
        assertThrows(IOException.class, () -> AppRepository.deleteCoreDirectory(parent, "../other"));
        assertTrue(other.isDirectory());
    }
}
