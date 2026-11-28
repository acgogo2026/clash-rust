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
    private static volatile long startedAt;
    private static volatile CoreClient client;
    private static volatile File logFile;
    private static volatile VergeVpnService activeService;
    private static volatile ProfileSwitch profileSwitch;
    private static final ArrayDeque<JSONObject> messages = new ArrayDeque<>();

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

    static synchronized JSONObject snapshot(Context context) throws Exception {
        JSONObject state = new JSONObject().put("status", status);
        if (!errorMessage.isEmpty()) state.put("error", errorMessage);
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
        cancelProfileSwitch();
        VergeVpnService service = activeService;
        if (service != null) service.stopRequested = true;
        if (!isBusy()) {
            status = "stopped";
            errorMessage = "";
            return;
        }
        status = "stopping";
        context.startService(new Intent(context, VergeVpnService.class).setAction(ACTION_STOP));
    }

    static CoreClient runningClient() {
        CoreClient current = client;
        if (!"running".equals(status) || current == null) throw new IllegalStateException("Connect the VPN first");
        return current;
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
            String content = repository.activeContent();
            JSONObject settings = repository.getSettings();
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
                    if (coreTun != null && coreTun.optBoolean("enable", false)) {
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
            synchronized (VergeVpnService.class) {
                if (stopRequested) {
                    finishStop(false);
                    return;
                }
                client = nextClient;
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
            try (RandomAccessFile file = new RandomAccessFile(current, "rw")) {
                file.setLength(0);
            } catch (IOException ignored) {
                appendLog("warning", "Unable to trim the core log");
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
        client = null;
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
            long offset = Math.max(0, file.length() - 128 * 1024);
            file.seek(offset);
            byte[] bytes = new byte[(int) (file.length() - offset)];
            file.readFully(bytes);
            String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\n");
            int first = Math.max(offset > 0 ? 1 : 0, lines.length - 200);
            for (int i = first; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.isEmpty()) continue;
                String level = line.contains("level=error") || line.contains("level=fatal") ? "error" : line.contains("level=warning") ? "warning" : "info";
                result.put(new JSONObject().put("time", current.lastModified()).put("level", level).put("message", redact(line)));
            }
        }
        return result;
    }

    static String redact(String message) {
        return StartupDiagnostics.redact(message);
    }
}
