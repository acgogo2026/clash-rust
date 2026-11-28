package io.github.clashverge.android;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Properties;
import java.util.Set;

import static org.junit.Assert.*;

public class BundledGeodataTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final byte[] DATA = "verified-bundled-fixture".getBytes(StandardCharsets.UTF_8);

    private Properties checksums() throws Exception {
        Properties hashes = new Properties();
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(DATA));
        for (String type : Set.of("mmdb", "geoip", "geosite", "asn")) hashes.setProperty(type, hash);
        return hashes;
    }

    private BundledGeodata bundle() throws Exception {
        return new BundledGeodata(checksums(), name -> new ByteArrayInputStream(DATA));
    }

    @Test public void firstStartRepairsOldPartialDownloadAndInstallsMissingFiles() throws Exception {
        File home = temporary.newFolder();
        File stale = new File(home, "Country.mmdb");
        Files.write(stale.toPath(), "partial download".getBytes(StandardCharsets.UTF_8));
        bundle().prepare(home, "proxies: []");
        assertArrayEquals(DATA, Files.readAllBytes(stale.toPath()));
        for (String name : Set.of("GeoIP.dat", "GeoSite.dat", "ASN.mmdb")) {
            assertArrayEquals(DATA, Files.readAllBytes(new File(home, name).toPath()));
        }
        assertFalse(new File(home, "geoip.metadb").exists());
    }

    @Test public void preservesCoreUpdatesButRepairsInvalidCacheOnceBeforeRetry() throws Exception {
        File home = temporary.newFolder();
        bundle().prepare(home, "proxies: []");
        File mmdb = new File(home, "geoip.metadb");
        Files.write(mmdb.toPath(), "core-updated-content".getBytes(StandardCharsets.UTF_8));
        BundledGeodata next = bundle();
        next.prepare(home, "proxies: []");
        assertEquals("core-updated-content", new String(Files.readAllBytes(mmdb.toPath()), StandardCharsets.UTF_8));
        Set<String> repair = next.repairsNeeded("level=warning msg=\"MMDB invalid, remove and download\"");
        assertEquals(Set.of("mmdb"), repair);
        next.restore(home, repair);
        assertArrayEquals(DATA, Files.readAllBytes(mmdb.toPath()));
        assertTrue(next.repairsNeeded("MMDB invalid, remove and download").isEmpty());
    }

    @Test public void customSourcesAreNotReplacedEvenAfterAnInvalidWarning() throws Exception {
        File home = temporary.newFolder();
        File custom = new File(home, "geoip.metadb");
        Files.write(custom.toPath(), "custom-data".getBytes(StandardCharsets.UTF_8));
        BundledGeodata data = bundle();
        data.prepare(home, "proxies: []\ngeox-url: {mmdb: 'https://example.com/custom.mmdb'}");
        assertEquals("custom-data", new String(Files.readAllBytes(custom.toPath()), StandardCharsets.UTF_8));
        assertTrue(data.repairsNeeded("MMDB invalid, remove and download").isEmpty());
        data.prepare(home, "proxies: []");
        assertArrayEquals(DATA, Files.readAllBytes(custom.toPath()));
    }

    @Test public void exactDefaultSourceStillUsesTheBundle() throws Exception {
        File home = temporary.newFolder();
        bundle().prepare(home, "proxies: []\ngeox-url: {mmdb: 'https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.metadb'}");
        assertArrayEquals(DATA, Files.readAllBytes(new File(home, "geoip.metadb").toPath()));
    }

    @Test public void changingACustomSourceInvalidatesOnlyItsPreviousDatabase() throws Exception {
        File home = temporary.newFolder();
        File mmdb = new File(home, "geoip.metadb");
        String first = "proxies: []\ngeox-url: {mmdb: 'https://example.com/first.mmdb'}";
        bundle().prepare(home, first);
        Files.write(mmdb.toPath(), "downloaded-first-source".getBytes(StandardCharsets.UTF_8));
        bundle().prepare(home, first);
        assertTrue(mmdb.exists());
        bundle().prepare(home, "proxies: []\ngeox-url: {mmdb: 'https://example.com/second.mmdb'}");
        assertFalse(mmdb.exists());
        assertTrue(new File(home, "GeoSite.dat").exists());
    }

    @Test public void switchingToACustomSourceRemovesOnlyPreviouslyManagedData() throws Exception {
        File home = temporary.newFolder();
        bundle().prepare(home, "proxies: []");
        File mmdb = new File(home, "geoip.metadb");
        BundledGeodata data = bundle();
        data.prepare(home, "proxies: []\ngeox-url: {mmdb: 'https://example.com/custom.mmdb'}");
        assertFalse(mmdb.exists());
        assertTrue(new File(home, "GeoSite.dat").isFile());
        Files.write(mmdb.toPath(), "downloaded-custom-data".getBytes(StandardCharsets.UTF_8));
        bundle().prepare(home, "proxies: []\ngeox-url: {mmdb: 'https://example.com/custom.mmdb'}");
        assertEquals("downloaded-custom-data", new String(Files.readAllBytes(mmdb.toPath()), StandardCharsets.UTF_8));
    }

    @Test public void badPackagedChecksumNeverOverwritesTheExistingFile() throws Exception {
        File home = temporary.newFolder();
        File original = new File(home, "Country.mmdb");
        Files.write(original.toPath(), "original".getBytes(StandardCharsets.UTF_8));
        BundledGeodata broken = new BundledGeodata(checksums(), name -> new ByteArrayInputStream(new byte[]{1, 2}));
        assertThrows(IOException.class, () -> broken.prepare(home, "proxies: []"));
        assertEquals("original", new String(Files.readAllBytes(original.toPath()), StandardCharsets.UTF_8));
        assertEquals(0, home.listFiles((dir, name) -> name.endsWith(".tmp")).length);
    }

    @Test public void deletedCacheIsRestoredWithoutNeedingAnotherFailedStart() throws Exception {
        File home = temporary.newFolder();
        bundle().prepare(home, "proxies: []");
        File site = new File(home, "GeoSite.dat");
        Files.delete(site.toPath());
        bundle().prepare(home, "proxies: []");
        assertArrayEquals(DATA, Files.readAllBytes(site.toPath()));
    }

    @Test public void newApkDataReplacesOlderBundleAndRetriesAreLimitedPerType() throws Exception {
        File home = temporary.newFolder();
        bundle().prepare(home, "proxies: []");
        byte[] updated = "new-bundled-database".getBytes(StandardCharsets.UTF_8);
        Properties hashes = checksums();
        hashes.setProperty("mmdb", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(updated)));
        BundledGeodata data = new BundledGeodata(hashes, name -> new ByteArrayInputStream(
            name.endsWith("geoip.metadb") ? updated : DATA));
        data.prepare(home, "proxies: []");
        assertArrayEquals(updated, Files.readAllBytes(new File(home, "geoip.metadb").toPath()));
        String warnings = "MMDB invalid, remove and download\nGeoIP.dat invalid, remove and download\n"
            + "GeoSite.dat invalid, remove and download\nASN invalid, remove and download";
        Set<String> repair = data.repairsNeeded(warnings);
        assertEquals(Set.of("mmdb", "geoip", "geosite", "asn"), repair);
        data.restore(home, repair);
        assertTrue(data.repairsNeeded(warnings).isEmpty());
    }
}
