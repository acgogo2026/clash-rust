package io.github.clashverge.android;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

final class BundledGeodata {
    interface AssetSource { InputStream open(String name) throws IOException; }

    private static final List<String> TYPES = List.of("mmdb", "geoip", "geosite", "asn");
    private static final Map<String, String> FILES = Map.of(
        "mmdb", "geoip.metadb", "geoip", "GeoIP.dat", "geosite", "GeoSite.dat", "asn", "ASN.mmdb");
    private static final Map<String, String> REMOTE_FILES = Map.of(
        "mmdb", "geoip.metadb", "geoip", "geoip.dat", "geosite", "geosite.dat", "asn", "GeoLite2-ASN.mmdb");
    private static final String DEFAULT_SOURCE = "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/";
    private final Properties hashes;
    private final AssetSource assets;
    private final Set<String> managed = new LinkedHashSet<>();
    private final Set<String> repaired = new LinkedHashSet<>();

    BundledGeodata(Properties hashes, AssetSource assets) throws IOException {
        this.hashes = new Properties();
        for (String type : TYPES) {
            String hash = hashes.getProperty(type, "");
            if (!hash.matches("[0-9a-f]{64}")) throw new IOException("Bundled geodata manifest is invalid; reinstall the APK");
            this.hashes.setProperty(type, hash);
        }
        this.assets = assets;
    }

    void prepare(File home, String config) throws IOException {
        Object sources = RuntimeConfig.parse(config).get("geox-url");
        Map<?, ?> urls = sources instanceof Map<?, ?> map ? map : Map.of();
        File marker = new File(home, ".bundled-geodata.properties");
        Properties previous = new Properties();
        if (marker.isFile()) {
            try (InputStream input = new FileInputStream(marker)) {
                previous.load(input);
            } catch (IllegalArgumentException ignored) {
                previous.clear();
            }
        }
        Properties current = new Properties();
        managed.clear();
        repaired.clear();
        for (String type : TYPES) {
            Object url = urls.get(type);
            if (url != null && !url.equals(DEFAULT_SOURCE + REMOTE_FILES.get(type))) {
                // A previously bundled file must not hide a newly selected custom source.
                String sourceKey = "source." + type;
                String fingerprint = sourceFingerprint(url.toString());
                if (previous.containsKey(type) || (previous.containsKey(sourceKey)
                        && !fingerprint.equals(previous.getProperty(sourceKey)))) {
                    Files.deleteIfExists(target(home, type).toPath());
                }
                current.setProperty(sourceKey, fingerprint);
                continue;
            }
            managed.add(type);
            String hash = hashes.getProperty(type);
            File target = target(home, type);
            // Preserve core auto-updates after migration. Invalid caches are repaired after stopping the core.
            if (!hash.equals(previous.getProperty(type)) || !target.isFile()) install(home, type);
            current.setProperty(type, hash);
        }
        if (!current.equals(previous)) {
            File pending = File.createTempFile("geodata-marker-", ".tmp", home);
            try {
                try (FileOutputStream output = new FileOutputStream(pending)) {
                    current.store(output, "Bundled geodata installed for default sources");
                    output.getFD().sync();
                }
                replace(pending, marker);
            } finally {
                Files.deleteIfExists(pending.toPath());
            }
        }
    }

    Set<String> repairsNeeded(String log) {
        Set<String> result = new LinkedHashSet<>();
        for (String type : managed) {
            if (repaired.contains(type)) continue;
            String label = switch (type) {
                case "mmdb" -> "MMDB";
                case "geoip" -> "GeoIP.dat";
                case "geosite" -> "GeoSite.dat";
                default -> "ASN";
            };
            String missing = type.equals("asn") ? "ASN.mmdb" : label;
            if (log.contains(label + " invalid, remove and download") || log.contains("Can't find " + missing + ", start download")) {
                result.add(type);
            }
        }
        return result;
    }

    void restore(File home, Set<String> types) throws IOException {
        for (String type : types) {
            if (!managed.contains(type) || repaired.contains(type)) continue;
            install(home, type);
            repaired.add(type);
        }
    }

    private void install(File home, String type) throws IOException {
        File target = target(home, type);
        File pending = File.createTempFile("geodata-", ".tmp", home);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = assets.open("geodata/" + FILES.get(type));
                 FileOutputStream output = new FileOutputStream(pending)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
                output.getFD().sync();
            }
            StringBuilder actual = new StringBuilder();
            for (byte value : digest.digest()) actual.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            if (!hashes.getProperty(type).contentEquals(actual)) {
                throw new IOException("Bundled " + FILES.get(type) + " failed checksum verification; reinstall the APK");
            }
            replace(pending, target);
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable", error);
        } finally {
            Files.deleteIfExists(pending.toPath());
        }
    }

    private static File target(File home, String type) throws IOException {
        File[] files = home.listFiles();
        if (files == null) throw new IOException("Cannot read the private geodata directory");
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File file : files) {
            if (!file.isFile()) continue;
            String name = file.getName();
            if (name.equalsIgnoreCase(FILES.get(type)) || (type.equals("mmdb") &&
                    (name.equalsIgnoreCase("Country.mmdb") || name.equalsIgnoreCase("geoip.db")))) return file;
        }
        return new File(home, FILES.get(type));
    }

    private static void replace(File source, File target) throws IOException {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String sourceFingerprint(String source) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hash = new StringBuilder();
            for (byte value : digest) hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
            return hash.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable", error);
        }
    }
}
