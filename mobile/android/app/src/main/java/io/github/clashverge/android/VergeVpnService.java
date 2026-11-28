package io.github.clashverge.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Properties;
import java.util.Set;
import java.util.Map;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class VergeVpnService extends VpnService {
    private static final String ACTION_START = "io.github.clashverge.android.START";
    private static final String ACTION_STOP = "io.github.clashverge.android.STOP";
    private static final String ACTION_SWITCH = "io.github.clashverge.android.SWITCH";
    private static final String CHANNEL = "vpn";
    private static final int NOTIFICATION_ID = 1;
    private static volatile String status = "stopped";
    private static volatile String errorMessage = "";
    private static volatile String warningMessage = "";
    private static volatile long startedAt;
    private static volatile CoreClient client;
    private static String runtimeProfileId;
    private static String runtimeSourceHash;
    private static final Object selectionLock = new Object();
    private static final Object settingsLock = new Object();
    private static volatile File logFile;
    private static volatile VergeVpnService activeService;
    private static volatile ProfileSwitch profileSwitch;
    private static final ArrayDeque<JSONObject> messages = new ArrayDeque<>();
    private static final Pattern LOG_TIME = Pattern.compile("(?:^|\\s)time=\"([^\"]+)\"");
    private static final Pattern LOG_LEVEL = Pattern.compile("(?:^|\\s)level=(\\w+)(?:\\s|$)");

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private volatile boolean stopRequested;
    private boolean startScheduled;
    private boolean finalFailure;
    private ParcelFileDescriptor tunnel;
    private int pid;
    private ScheduledFuture<?> healthCheck;

    static boolean isBusy() {
        return !"stopped".equals(status) && !"error".equals(status);
    }

    static boolean isTransitioning() {
        String current = status;
        return "starting".equals(current) || "stopping".equals(current);
    }

    static void deleteProfile(Context context, String id, boolean stopActive) throws Exception {
        AppRepository repository = AppRepository.get(context);
        synchronized (VergeVpnService.class) {
            if (isTransitioning()) throw new IllegalStateException("Wait for the VPN to finish connecting or disconnecting before deleting profiles");
            if (!repository.isActiveProfile(id) || !isBusy()) {
                repository.deleteProfile(id);
                return;
            }
            if (!stopActive) throw new IllegalStateException("Confirm stopping the VPN before deleting its active profile");
            requestStop(context);
        }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            synchronized (VergeVpnService.class) {
                if (!isBusy() && activeService == null) {
                    repository.deleteProfile(id);
                    return;
                }
                if ("running".equals(status) || "starting".equals(status)) {
                    throw new IllegalStateException("VPN state changed while stopping; retry deleting the profile");
                }
            }
            Thread.sleep(50);
        }
        throw new IOException("VPN has not finished stopping; the profile was not deleted");
    }

    static JSONObject proxies(Context context) throws Exception {
        CoreClient current = client;
        if ("running".equals(status) && current != null) {
            return current.proxies().put("offline", false);
        }
        return AppRepository.get(context).previewProxies();
    }

    static synchronized JSONObject snapshot(Context context) throws Exception {
        JSONObject state = new JSONObject().put("status", status);
        if (!errorMessage.isEmpty()) state.put("error", errorMessage);
        if (!warningMessage.isEmpty()) state.put("warning", warningMessage);
        String active = AppRepository.get(context).activeId();
        if (!active.isEmpty()) state.put("activeProfileId", active);
        if (startedAt != 0) state.put("startedAt", startedAt);
        ProfileSwitch pending = profileSwitch;
        if (pending != null) state.put("switchingProfileId", pending.profileId);
        return state;
    }

    static synchronized void activateProfile(Context context, String id) throws Exception {
        AppRepository repository = AppRepository.get(context);
        if (id.equals(repository.activeId())) return;
        if (!isBusy()) {
            repository.activateProfile(id);
            return;
        }
        if (!"running".equals(status) || activeService == null) {
            throw new IllegalStateException("Wait for the VPN to finish connecting or disconnecting before switching profiles");
        }
        repository.validateProfile(id);
        ProfileSwitch change = new ProfileSwitch(id);
        profileSwitch = change;
        status = "starting";
        try {
            context.startService(new Intent(context, VergeVpnService.class).setAction(ACTION_SWITCH));
        } catch (RuntimeException error) {
            profileSwitch = null;
            status = "running";
            throw error;
        }
    }

    static boolean canActivateProfile(ProfileSwitch change) {
        VergeVpnService service = activeService;
        return profileSwitch == change && service != null && service.pid == 0 && service.tunnel == null && client == null;
    }

    private static synchronized void cancelProfileSwitch() {
        ProfileSwitch pending = profileSwitch;
        if (pending != null) pending.cancel();
        profileSwitch = null;
    }

    static synchronized void requestStart(Context context) {
        if (isBusy()) return;
        status = "starting";
        errorMessage = "";
        warningMessage = "";
        startedAt = 0;
        try {
            context.startForegroundService(new Intent(context, VergeVpnService.class).setAction(ACTION_START));
        } catch (RuntimeException error) {
            status = "error";
            errorMessage = "Android could not start the VPN service: " + error.getClass().getSimpleName();
            throw error;
        }
    }

    static synchronized void requestStop(Context context) {
        if (!isBusy()) {
            status = "stopped";
            errorMessage = "";
            return;
        }
        String previousStatus = status;
        status = "stopping";
        try {
            context.startService(new Intent(context, VergeVpnService.class).setAction(ACTION_STOP));
        } catch (RuntimeException error) {
            status = previousStatus;
            throw error;
        }
        cancelProfileSwitch();
        VergeVpnService service = activeService;
        if (service != null) service.stopRequested = true;
    }

    static CoreClient runningClient() {
        CoreClient current = client;
        if (!"running".equals(status) || current == null) throw new IllegalStateException("Connect the VPN first");
        return current;
    }

    static JSONObject selectProxy(Context context, String group, String name) throws Exception {
        synchronized (selectionLock) {
            return selectAndSaveProxy(context, group, name);
        }
    }

    static JSONObject saveSettings(Context context, JSONObject params) throws Exception {
        synchronized (settingsLock) {
            AppRepository repository = AppRepository.get(context);
            JSONObject previous = repository.getSettings();
            JSONObject next = repository.validateSettings(params);
            CoreClient current;
            synchronized (VergeVpnService.class) {
                current = params.has("mode") && isBusy() ? runningClient() : null;
            }
            if (current != null) {
                current.request("PATCH", "/configs", new JSONObject().put("mode", next.getString("mode")));
            }
            try {
                synchronized (VergeVpnService.class) {
                    if (current != null && (current != client || !"running".equals(status))) {
                        throw new IllegalStateException("VPN 状态已变更，请重新设置运行模式");
                    }
                    // Recheck IPv6 and mode after any concurrent start or stop.
                    if (params.has("mode") && current == null && isBusy()) {
                        throw new IllegalStateException("VPN 状态已变更，请重新设置运行模式");
                    }
                    repository.validateSettings(params);
                    return repository.saveSettings(next);
                }
            } catch (Exception error) {
                if (current != null) {
                    try {
                        current.request("PATCH", "/configs", new JSONObject().put("mode", previous.getString("mode")));
                    } catch (Exception rollback) {
                        error.addSuppressed(rollback);
                        throw new IOException("设置保存失败，内核运行模式无法恢复；请重新连接后重试", error);
                    }
                }
                throw error;
            }
        }
    }

    private static JSONObject selectAndSaveProxy(Context context, String group, String name) throws Exception {
        CoreClient current;
        String profileId;
        String sourceHash;
        synchronized (VergeVpnService.class) {
            current = runningClient();
            profileId = runtimeProfileId;
            sourceHash = runtimeSourceHash;
        }
        JSONObject result = current.request("PUT", "/proxies/" + CoreClient.segment(group),
            new JSONObject().put("name", name));
        synchronized (VergeVpnService.class) {
            if (client != current || !"running".equals(status)) {
                throw new IllegalStateException("VPN 状态已变更，请刷新节点后重试");
            }
            try {
                AppRepository.get(context).saveProxySelection(profileId, sourceHash, group, name);
            } catch (Exception error) {
                throw new IOException("节点选择已生效，但离线测速的选择保存失败，请重新选择后重试", error);
            }
        }
        return result;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeService = this;
        NotificationChannel channel = new NotificationChannel(CHANNEL, "VPN connection", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Connection status and disconnect control");
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopRequested = true;
            cancelProfileSwitch();
            status = "stopping";
            worker.execute(() -> finishStop(false));
            return START_NOT_STICKY;
        }
        if (ACTION_SWITCH.equals(intent.getAction())) {
            ProfileSwitch change = profileSwitch;
            if (change != null && !stopRequested && "starting".equals(status)) {
                startForeground(NOTIFICATION_ID, notification("正在切换订阅…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                worker.execute(() -> switchProfile(change));
            }
            return START_NOT_STICKY;
        }
        if (stopRequested || "stopping".equals(status)) return START_NOT_STICKY;
        if (!startScheduled) {
            startScheduled = true;
            stopRequested = false;
            status = "starting";
            errorMessage = "";
            startForeground(NOTIFICATION_ID, notification("正在连接…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            worker.execute(this::startCore);
        }
        return START_NOT_STICKY;
    }

    private void switchProfile(ProfileSwitch change) {
        if (profileSwitch != change || stopRequested) return;
        try {
            boolean started = change.execute(this::cleanup,
                () -> AppRepository.get(this).activateProfileAfterStop(change), this::startCore);
            if (!started) finishStop(false);
        } catch (Exception | LinkageError error) {
            if (change.isCancelled() || stopRequested) finishStop(false);
            else fail("Could not switch profiles: " + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
        }
    }

    private void startCore() {
        try {
            if (stopRequested) {
                finishStop(false);
                return;
            }
            AppRepository repository = AppRepository.get(this);
            String content;
            String profileId;
            JSONObject settings;
            synchronized (repository) {
                content = repository.activeContent();
                profileId = repository.activeId();
                settings = repository.getSettings();
            }
            String sourceHash = ProxySelections.sourceHash(content);
            File executable = new File(getApplicationInfo().nativeLibraryDir, "libmihomo.so");
            if (!executable.isFile() || !executable.canExecute()) {
                throw new IOException("Mihomo is missing for this device architecture; rebuild the APK with the core download script");
            }
            File home = repository.coreDirectory();
            int port;
            try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                port = socket.getLocalPort();
            }
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            String config = RuntimeConfig.build(content, settings.getString("mode"), settings.getBoolean("ipv6"), port, secret);
            Map<?, ?> expectedProviders = RuntimeConfig.parse(config).get("proxy-providers") instanceof Map<?, ?> providers
                ? providers : Map.of();
            File configFile = new File(home, "runtime.yaml");
            AppRepository.write(configFile, config);
            File nextLog = new File(home, "core.log");
            AppRepository.write(nextLog, "");
            logFile = nextLog;
            Properties hashes = new Properties();
            try (InputStream input = getAssets().open("geodata/checksums.properties")) {
                hashes.load(input);
            }
            BundledGeodata geodata = new BundledGeodata(hashes, name -> getAssets().open(name));
            geodata.prepare(home, config);
            appendLog("info", "Bundled geodata is ready");

            Builder builder = new Builder()
                .setSession("Clash Verge")
                .setMtu(1500)
                .addAddress(RuntimeConfig.TUN_ADDRESS, 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(RuntimeConfig.DNS_ADDRESS)
                .addDisallowedApplication(getPackageName())
                .setBlocking(false)
                .setMetered(false)
                .setConfigureIntent(openAppIntent());
            // Android blocks a family when no address, route, DNS or allowFamily enables it.
            if (settings.getBoolean("ipv6")) {
                builder.addAddress(RuntimeConfig.TUN_ADDRESS_V6, 126).addRoute("::", 0);
            }
            if (stopRequested) {
                finishStop(false);
                return;
            }
            tunnel = builder.establish();
            if (tunnel == null) throw new IOException("VPN permission was revoked; grant access again");
            pid = CoreProcess.start(executable.getAbsolutePath(), home.getAbsolutePath(), configFile.getAbsolutePath(), tunnel.getFd(), nextLog.getAbsolutePath());
            CoreClient nextClient = new CoreClient(port, secret);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            boolean ready = false;
            while (!stopRequested && System.nanoTime() < deadline) {
                Set<String> repair = geodata.repairsNeeded(StartupDiagnostics.readTail(nextLog));
                if (!repair.isEmpty()) {
                    // The downloader must exit before replacing files it may still be writing.
                    CoreProcess.stop(pid);
                    pid = 0;
                    if (stopRequested || System.nanoTime() >= deadline) break;
                    geodata.restore(home, repair);
                    appendLog("warning", "Restored invalid geodata from the APK: " + String.join(", ", repair));
                    AppRepository.write(nextLog, "");
                    if (stopRequested || System.nanoTime() >= deadline) break;
                    pid = CoreProcess.start(executable.getAbsolutePath(), home.getAbsolutePath(), configFile.getAbsolutePath(), tunnel.getFd(), nextLog.getAbsolutePath());
                    continue;
                }
                if (!CoreProcess.isAlive(pid)) throw new IOException(StartupDiagnostics.failure(nextLog,
                    "Mihomo exited during startup; check the logs and configuration"));
                try {
                    JSONObject coreConfig = nextClient.request("GET", "/configs", null);
                    JSONObject coreTun = coreConfig.optJSONObject("tun");
                    if (coreTun != null && coreTun.optBoolean("enable", false) && CoreProcess.isReady(configFile.getAbsolutePath())) {
                        ready = true;
                        break;
                    }
                    Thread.sleep(250);
                } catch (Exception ignored) {
                    Thread.sleep(250);
                }
            }
            if (stopRequested) {
                finishStop(false);
                return;
            }
            if (!ready) throw new IOException(StartupDiagnostics.failure(nextLog,
                "Mihomo did not become ready within 60 seconds; check the logs"));
            if (!nextClient.providersReady(expectedProviders)) {
                warningMessage = "部分远程节点源未加载成功，请检查订阅和日志；依赖这些来源的代理组可能没有可用节点并回退直连。";
                appendLog("warning", warningMessage);
            }
            try {
                repository.saveProxySelections(profileId, sourceHash,
                    ProxySelections.fromProxies(nextClient.request("GET", "/proxies", null)));
            } catch (Exception error) {
                appendLog("warning", "无法保存当前代理组选择，离线测速可能无法恢复入口节点；请重新选择节点后重试");
            }
            synchronized (VergeVpnService.class) {
                if (stopRequested) {
                    finishStop(false);
                    return;
                }
                client = nextClient;
                runtimeProfileId = profileId;
                runtimeSourceHash = sourceHash;
                startedAt = System.currentTimeMillis();
                status = "running";
                profileSwitch = null;
            }
            appendLog("info", "VPN connected");
            getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification("VPN 已连接"));
            healthCheck = worker.scheduleWithFixedDelay(this::checkCore, 1, 1, TimeUnit.SECONDS);
        } catch (Exception | LinkageError error) {
            if (stopRequested) finishStop(false);
            else fail(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
        }
    }

    private void checkCore() {
        if (!"running".equals(status) || stopRequested || pid <= 0) return;
        if (!CoreProcess.isAlive(pid)) {
            fail("Mihomo stopped unexpectedly; check the logs and reconnect");
            return;
        }
        File current = logFile;
        if (current != null && current.length() > 4 * 1024 * 1024) {
            synchronized (VergeVpnService.class) {
                try (RandomAccessFile file = new RandomAccessFile(current, "rw")) {
                    file.setLength(0);
                } catch (IOException ignored) {
                    appendLog("warning", "Unable to trim the core log");
                }
            }
        }
    }

    private void fail(String message) {
        synchronized (VergeVpnService.class) {
            stopRequested = true;
            status = "stopping";
            cancelProfileSwitch();
        }
        cleanup();
        errorMessage = redact(message);
        finalFailure = true;
        status = "stopping";
        appendLog("error", errorMessage);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void finishStop(boolean revoked) {
        synchronized (VergeVpnService.class) {
            stopRequested = true;
            status = "stopping";
            cancelProfileSwitch();
        }
        cleanup();
        finalFailure = false;
        status = "stopping";
        errorMessage = revoked ? "VPN access was revoked by Android" : "";
        appendLog("info", revoked ? "VPN permission revoked" : "VPN disconnected");
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void cleanup() {
        if (healthCheck != null) {
            healthCheck.cancel(false);
            healthCheck = null;
        }
        synchronized (VergeVpnService.class) {
            client = null;
            runtimeProfileId = null;
            runtimeSourceHash = null;
            warningMessage = "";
        }
        startedAt = 0;
        if (pid > 0) {
            CoreProcess.stop(pid);
            pid = 0;
        }
        if (tunnel != null) {
            try {
                tunnel.close();
            } catch (IOException ignored) {
                appendLog("warning", "Unable to close the VPN descriptor");
            }
            tunnel = null;
        }
    }

    @Override
    public void onRevoke() {
        stopRequested = true;
        cancelProfileSwitch();
        status = "stopping";
        worker.execute(() -> finishStop(true));
    }

    @Override
    public void onDestroy() {
        stopRequested = true;
        cancelProfileSwitch();
        worker.execute(() -> {
            cleanup();
            activeService = null;
            status = finalFailure ? "error" : "stopped";
        });
        worker.shutdown();
        super.onDestroy();
    }

    private PendingIntent openAppIntent() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification(String text) {
        PendingIntent disconnect = PendingIntent.getService(this, 1,
            new Intent(this, VergeVpnService.class).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_vpn)
            .setContentTitle("Clash Verge")
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(new Notification.Action.Builder(null, "断开连接", disconnect).build())
            .build();
    }

    static synchronized void appendLog(String level, String message) {
        try {
            messages.addLast(new JSONObject().put("time", System.currentTimeMillis()).put("level", level).put("message", redact(message)));
            while (messages.size() > 100) messages.removeFirst();
        } catch (Exception ignored) {
            // JSONObject only contains values created by the application.
        }
    }

    static synchronized JSONArray logs() throws Exception {
        JSONArray result = new JSONArray();
        for (JSONObject message : messages) result.put(message);
        File current = logFile;
        if (current == null || !current.isFile()) return result;
        try (RandomAccessFile file = new RandomAccessFile(current, "r")) {
            long length = file.length();
            long offset = Math.max(0, length - 128 * 1024);
            file.seek(offset);
            byte[] bytes = new byte[(int) (length - offset)];
            file.readFully(bytes);
            String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\n");
            int first = Math.max(offset > 0 ? 1 : 0, lines.length - 200);
            for (int i = first; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.isEmpty()) continue;
                Matcher levelMatch = LOG_LEVEL.matcher(line);
                String level = levelMatch.find() ? levelMatch.group(1) : "info";
                if ("fatal".equals(level) || "panic".equals(level)) level = "error";
                long time = current.lastModified();
                Matcher timestamp = LOG_TIME.matcher(line);
                if (timestamp.find()) {
                    try {
                        time = OffsetDateTime.parse(timestamp.group(1)).toInstant().toEpochMilli();
                    } catch (DateTimeParseException ignored) {
                        // Native stderr lines may not have a core timestamp.
                    }
                }
                result.put(new JSONObject().put("time", time).put("level", level).put("message", redact(line)));
            }
        }
        return result;
    }

    static String redact(String message) {
        return StartupDiagnostics.redact(message);
    }
}
