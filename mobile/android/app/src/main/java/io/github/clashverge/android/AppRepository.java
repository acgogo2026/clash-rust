package io.github.clashverge.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class AppRepository {
    private static final OkHttpClient DOWNLOADS = new OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build();
    private static AppRepository instance;
    private final File root;
    private final File profilesDirectory;
    private final SharedPreferences preferences;

    static synchronized AppRepository get(Context context) {
        if (instance == null) instance = new AppRepository(context.getApplicationContext());
        return instance;
    }

    private AppRepository(Context context) {
        root = new File(context.getFilesDir(), "verge");
        profilesDirectory = new File(root, "profiles");
        if (!profilesDirectory.isDirectory() && !profilesDirectory.mkdirs()) {
            throw new IllegalStateException("Cannot create private configuration directory");
        }
        preferences = context.getSharedPreferences("verge", Context.MODE_PRIVATE);
    }

    synchronized JSONArray listProfiles() throws Exception {
        File file = new File(root, "profiles.json");
        JSONArray profiles = file.isFile() ? new JSONArray(read(file)) : new JSONArray();
        String active = activeId();
        for (int i = 0; i < profiles.length(); i++) {
            JSONObject profile = profiles.getJSONObject(i);
            profile.put("active", profile.getString("id").equals(active));
        }
        return profiles;
    }

    JSONObject importProfile(JSONObject params) throws Exception {
        requireStopped();
        String name = profileName(params.optString("name", ""));
        String url = params.optString("url", "").trim();
        String content;
        if (!url.isEmpty() && !url.regionMatches(true, 0, "https://", 0, 8)
                && !url.regionMatches(true, 0, "http://", 0, 7)) {
            content = ProfileImporter.normalize(url);
            url = "";
        } else {
            content = ProfileImporter.normalize(url.isEmpty() ? params.optString("content", "") : download(url));
        }
        synchronized (this) {
            requireStopped();
            String id = UUID.randomUUID().toString();
            File file = profileFile(id);
            write(file, content);
            JSONObject profile = new JSONObject().put("id", id).put("name", name)
                .put("updatedAt", System.currentTimeMillis()).put("active", false);
            if (!url.isEmpty()) profile.put("source", url);
            JSONArray profiles = listProfiles();
            profiles.put(profile);
            try {
                write(new File(root, "profiles.json"), profiles.toString());
            } catch (Exception error) {
                file.delete();
                throw error;
            }
            if (activeId().isEmpty() && !preferences.edit().putString("activeProfileId", id).commit()) {
                throw new IOException("Profile imported, but the active profile could not be saved");
            }
            return profile.put("active", id.equals(activeId()));
        }
    }

    JSONObject refreshProfile(String id) throws Exception {
        requireStopped();
        String source;
        synchronized (this) {
            source = findProfile(id).optString("source", "");
        }
        if (source.isEmpty()) throw new IllegalArgumentException("Local profiles do not have a subscription URL");
        String content = ProfileImporter.normalize(download(source));
        synchronized (this) {
            requireStopped();
            JSONArray profiles = listProfiles();
            JSONObject updated = null;
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject profile = profiles.getJSONObject(i);
                if (id.equals(profile.getString("id"))) {
                    updated = profile.put("updatedAt", System.currentTimeMillis());
                    break;
                }
            }
            if (updated == null) throw new IllegalArgumentException("Profile was removed during update");
            String previous = read(profileFile(id));
            write(profileFile(id), content);
            try {
                write(new File(root, "profiles.json"), profiles.toString());
            } catch (IOException error) {
                write(profileFile(id), previous);
                throw error;
            }
            return updated;
        }
    }

    synchronized void activateProfile(String id) throws Exception {
        requireStopped();
        validateProfile(id);
        saveActiveProfile(id);
    }

    synchronized void validateProfile(String id) throws Exception {
        findProfile(id);
        JSONObject settings = getSettings();
        RuntimeConfig.build(read(profileFile(id)), settings.getString("mode"), settings.getBoolean("ipv6"), 9090, "validation");
    }

    synchronized void activateProfileAfterStop(ProfileSwitch change) throws Exception {
        if (change.isCancelled()) return;
        if (!VergeVpnService.canActivateProfile(change)) throw new IllegalStateException("The previous VPN must stop before switching profiles");
        findProfile(change.profileId);
        saveActiveProfile(change.profileId);
    }

    private void saveActiveProfile(String id) throws IOException {
        if (!preferences.edit().putString("activeProfileId", id).commit()) throw new IOException("Cannot save active profile");
    }

    JSONObject updateProfile(JSONObject params) throws Exception {
        requireStopped();
        String id = params.getString("id");
        String name = profileName(params.optString("name", ""));
        String oldSource;
        synchronized (this) {
            oldSource = findProfile(id).optString("source", "");
        }
        String source = params.has("url") ? params.getString("url").trim() : oldSource;
        String replacement = !source.isEmpty() && !source.equals(oldSource)
            ? ProfileImporter.normalize(download(source)) : null;
        synchronized (this) {
            requireStopped();
            JSONArray profiles = listProfiles();
            JSONObject updated = null;
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject item = profiles.getJSONObject(i);
                if (id.equals(item.getString("id"))) updated = item;
            }
            if (updated == null) throw new IllegalArgumentException("Profile not found");
            updated.put("name", name);
            if (source.isEmpty()) updated.remove("source");
            else updated.put("source", source);
            String previous = replacement == null ? null : read(profileFile(id));
            if (replacement != null) {
                write(profileFile(id), replacement);
                updated.put("updatedAt", System.currentTimeMillis());
            }
            try {
                write(new File(root, "profiles.json"), profiles.toString());
            } catch (IOException error) {
                if (previous != null) write(profileFile(id), previous);
                throw error;
            }
            return updated;
        }
    }

    synchronized JSONObject exportProfile(String id, String format) throws Exception {
        JSONObject profile = findProfile(id);
        String content = read(profileFile(id));
        String extension;
        if ("links".equals(format)) {
            content = ProfileImporter.exportLinks(content);
            extension = ".txt";
        } else if ("yaml".equals(format)) {
            extension = ".yaml";
        } else {
            throw new IllegalArgumentException("Unsupported export format");
        }
        String name = profile.getString("name").replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]", "_");
        return new JSONObject().put("name", name + extension).put("content", content);
    }

    private static String profileName(String name) {
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 120) throw new IllegalArgumentException("订阅名称需为 1–120 个字符");
        return trimmed;
    }

    synchronized void deleteProfile(String id) throws Exception {
        requireStopped();
        findProfile(id);
        JSONArray profiles = listProfiles();
        JSONArray next = new JSONArray();
        for (int i = 0; i < profiles.length(); i++) {
            JSONObject item = profiles.getJSONObject(i);
            if (!id.equals(item.getString("id"))) next.put(item);
        }
        write(new File(root, "profiles.json"), next.toString());
        if (id.equals(activeId())) {
            String active = next.length() == 0 ? "" : next.getJSONObject(0).getString("id");
            if (!preferences.edit().putString("activeProfileId", active).commit()) {
                throw new IOException("Cannot save active profile after deletion");
            }
        }
        Files.deleteIfExists(profileFile(id).toPath());
        deleteCoreDirectory(new File(root, "core"), id);
    }

    static void deleteCoreDirectory(File parent, String id) throws IOException {
        File directory = new File(parent, id).getCanonicalFile();
        if (!parent.getCanonicalFile().equals(directory.getParentFile())) {
            throw new IOException("Core directory must remain inside private profile storage");
        }
        if (!directory.exists()) return;
        Files.walkFileTree(directory.toPath(), new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path path, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(path);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    synchronized String activeId() {
        return preferences.getString("activeProfileId", "");
    }

    synchronized String activeContent() throws Exception {
        String id = activeId();
        if (id.isEmpty()) throw new IllegalStateException("Import and select a subscription before connecting");
        findProfile(id);
        return read(profileFile(id));
    }

    synchronized JSONObject getSettings() throws Exception {
        return new JSONObject()
            .put("mode", preferences.getString("mode", "rule"))
            .put("theme", preferences.getString("theme", "system"))
            .put("ipv6", preferences.getBoolean("ipv6", false));
    }

    synchronized JSONObject validateSettings(JSONObject params) throws Exception {
        JSONObject settings = getSettings();
        if (params.has("mode")) {
            String mode = params.getString("mode");
            if (!Set.of("rule", "global", "direct").contains(mode)) throw new IllegalArgumentException("Unknown proxy mode");
            settings.put("mode", mode);
        }
        if (params.has("theme")) {
            String theme = params.getString("theme");
            if (!Set.of("system", "light", "dark").contains(theme)) throw new IllegalArgumentException("Unknown theme");
            settings.put("theme", theme);
        }
        if (params.has("ipv6")) {
            boolean ipv6 = params.getBoolean("ipv6");
            if (ipv6 != settings.getBoolean("ipv6")) requireStopped();
            settings.put("ipv6", ipv6);
        }
        return settings;
    }

    synchronized JSONObject saveSettings(JSONObject settings) throws Exception {
        if (!preferences.edit().putString("mode", settings.getString("mode"))
                .putString("theme", settings.getString("theme"))
                .putBoolean("ipv6", settings.getBoolean("ipv6")).commit()) {
            throw new IOException("Cannot save settings");
        }
        return getSettings();
    }

    synchronized File coreDirectory() throws Exception {
        String id = activeId();
        findProfile(id);
        File directory = new File(root, "core/" + id);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create core directory");
        return directory;
    }

    private JSONObject findProfile(String id) throws Exception {
        profileFile(id);
        JSONArray profiles = listProfiles();
        for (int i = 0; i < profiles.length(); i++) {
            JSONObject item = profiles.getJSONObject(i);
            if (id.equals(item.getString("id"))) return item;
        }
        throw new IllegalArgumentException("Profile not found");
    }

    private File profileFile(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Invalid profile ID");
        }
        return new File(profilesDirectory, id + ".yaml");
    }

    static void requireStopped() {
        if (VergeVpnService.isBusy()) throw new IllegalStateException("Disconnect the VPN before changing profiles or IPv6");
    }

    static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    static void write(File file, String content) throws IOException {
        AtomicFile atomic = new AtomicFile(file);
        FileOutputStream stream = null;
        try {
            stream = atomic.startWrite();
            stream.write(content.getBytes(StandardCharsets.UTF_8));
            atomic.finishWrite(stream);
        } catch (IOException error) {
            atomic.failWrite(stream);
            throw error;
        }
    }

    private static String download(String address) throws IOException {
        return download(address, DOWNLOADS);
    }

    static String download(String address, OkHttpClient downloads) throws IOException {
        URI uri;
        try {
            uri = URI.create(address);
        } catch (IllegalArgumentException error) {
            throw new IOException("Invalid subscription URL");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new IOException("Subscription URLs must use HTTPS");
        }
        Request request = new Request.Builder().url(uri.toString()).header("User-Agent", BuildConfig.SUBSCRIPTION_USER_AGENT).build();
        try (Response response = downloads.newCall(request).execute()) {
            if (response.code() != 200) throw new SubscriptionHttpException(response.code());
            ResponseBody body = response.body();
            if (body == null) throw new IOException("Subscription response was empty");
            if (body.contentLength() > RuntimeConfig.MAX_BYTES) throw new IOException("Subscription exceeds 8 MiB");
            try (InputStream input = body.byteStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > RuntimeConfig.MAX_BYTES) throw new IOException("Subscription exceeds 8 MiB");
                    output.write(buffer, 0, count);
                }
                return output.toString(StandardCharsets.UTF_8.name());
            }
        } catch (IOException error) {
            if (error instanceof SubscriptionHttpException) throw error;
            if (error.getMessage() != null && (error.getMessage().startsWith("Subscription "))) throw error;
            throw new IOException("Unable to download subscription within 40 seconds; check the URL and network connection");
        }
    }

    private static final class SubscriptionHttpException extends IOException {
        SubscriptionHttpException(int status) {
            super("订阅服务器返回 HTTP " + status + (status == 404
                ? "：服务器未提供订阅内容。请核对完整地址；若其他客户端可用，还需检查客户端识别和访问网络的差异。"
                : "：下载失败，请检查订阅地址和服务端状态。"));
        }
    }
}
