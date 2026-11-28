package io.github.clashverge.android;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

final class StandaloneLatency implements AutoCloseable {
    private static final int STARTUP_SECONDS = 15;
    private final File executable;
    private final File cache;
    private final ExecutorService initializer = Executors.newSingleThreadExecutor();
    private final ScheduledThreadPoolExecutor cleanup = new ScheduledThreadPoolExecutor(1);
    private final Semaphore slots = new Semaphore(3, true);
    private Session current;
    private long generation;
    private boolean closed;

    private static final class Session {
        final String key;
        final Map<String, String> selections;
        final CompletableFuture<CoreClient> ready = new CompletableFuture<>();
        volatile boolean cancelled;
        volatile boolean initialized;
        volatile File directory;
        volatile int pid;
        int users;
        ScheduledFuture<?> idle;

        Session(String key, Map<String, String> selections) {
            this.key = key;
            this.selections = selections;
        }
    }

    StandaloneLatency(Context context) {
        executable = new File(context.getApplicationInfo().nativeLibraryDir, "libmihomo.so");
        cache = new File(context.getCacheDir(), "latency");
        cleanup.setRemoveOnCancelPolicy(true);
        cleanup.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    synchronized long generation() { return generation; }

    JSONObject test(String source, String profileId, boolean ipv6, String name, long expectedGeneration) throws Exception {
        return test(source, profileId, ipv6, name, expectedGeneration, Map.of());
    }

    JSONObject test(String source, String profileId, boolean ipv6, String name, long expectedGeneration,
                    Map<String, String> selections) throws Exception {
        return request(source, profileId, ipv6, expectedGeneration, name, selections);
    }

    JSONObject proxies(String source, String profileId, boolean ipv6, long expectedGeneration) throws Exception {
        return proxies(source, profileId, ipv6, expectedGeneration, Map.of());
    }

    JSONObject proxies(String source, String profileId, boolean ipv6, long expectedGeneration,
                       Map<String, String> selections) throws Exception {
        return request(source, profileId, ipv6, expectedGeneration, null, selections).put("offline", true)
            .put("profileId", profileId);
    }

    private JSONObject request(String source, String profileId, boolean ipv6, long expectedGeneration, String name,
                               Map<String, String> selections) throws Exception {
        checkGeneration(expectedGeneration);
        slots.acquire();
        Session session = null;
        try {
            session = acquire(source, profileId, ipv6, expectedGeneration, Map.copyOf(selections));
            CoreClient client;
            try {
                client = session.ready.get(STARTUP_SECONDS + 10, TimeUnit.SECONDS);
            } catch (ExecutionException error) {
                Throwable cause = error.getCause();
                if (cause instanceof Exception exception) throw exception;
                throw new IOException("Unable to start the latency test core", cause);
            }
            checkGeneration(expectedGeneration);
            requireActive(session);
            JSONObject result = name == null ? client.proxies() : client.testProxy(name);
            checkGeneration(expectedGeneration);
            requireActive(session);
            return result;
        } finally {
            if (session != null) release(session);
            slots.release();
        }
    }

    private synchronized Session acquire(String source, String profileId, boolean ipv6, long expectedGeneration,
                                         Map<String, String> selections) throws Exception {
        checkGeneration(expectedGeneration);
        String key = profileId + ":" + ipv6 + ":" + Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        if (current == null || current.cancelled || current.ready.isCompletedExceptionally() || !current.key.equals(key)
                || !current.selections.equals(selections)) {
            if (current != null) retire(current);
            current = new Session(key, selections);
            Session pending = current;
            initializer.execute(() -> initialize(pending, source, ipv6, selections));
        }
        Session session = current;
        if (session.idle != null) session.idle.cancel(false);
        session.users++;
        return session;
    }

    private void initialize(Session session, String source, boolean ipv6, Map<String, String> selections) {
        try {
            requireActive(session);
            if (!executable.isFile() || !executable.canExecute()) throw new IOException("Mihomo is not available for this device architecture");
            if (!cache.isDirectory() && !cache.mkdirs()) throw new IOException("Cannot create latency test directory");
            session.directory = Files.createTempDirectory(cache.toPath(), "session-").toFile();
            int port;
            try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                port = socket.getLocalPort();
            }
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            File config = new File(session.directory, "test.yaml");
            String testConfig = RuntimeConfig.buildTest(source, ipv6, port, secret, selections);
            Map<?, ?> expectedProviders = RuntimeConfig.parse(testConfig).get("proxy-providers") instanceof Map<?, ?> providers
                ? providers : Map.of();
            AppRepository.write(config, testConfig);
            File log = new File(session.directory, "core.log");
            synchronized (session) {
                requireActive(session);
                session.pid = CoreProcess.start(executable.getAbsolutePath(), session.directory.getAbsolutePath(),
                    config.getAbsolutePath(), -1, log.getAbsolutePath());
            }
            CoreClient client = new CoreClient(port, secret);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(STARTUP_SECONDS);
            while (System.nanoTime() < deadline) {
                requireActive(session);
                if (!CoreProcess.isAlive(session.pid)) throw new IOException(StartupDiagnostics.failure(log,
                    "Latency test core exited; check the profile and provider downloads"));
                boolean ready = false;
                try {
                    JSONObject response = client.request("GET", "/proxies", null);
                    if (response.optJSONObject("proxies") != null && response.getJSONObject("proxies").has("GLOBAL")
                            && CoreProcess.isReady(config.getAbsolutePath())) {
                        ready = true;
                    }
                } catch (IOException ignored) {
                    // The loopback controller becomes available after configuration initialization.
                }
                if (ready) {
                    if (!client.providersReady(expectedProviders)) {
                        throw new IOException(StartupDiagnostics.failure(log,
                            "远程节点源未能加载有效节点，请检查订阅地址和网络连接"));
                    }
                    client.restoreSelections(selections);
                    requireActive(session);
                    session.ready.complete(client);
                    return;
                }
                Thread.sleep(100);
            }
            throw new IOException(StartupDiagnostics.failure(log,
                "Latency test core did not become ready; remote node sources may require a working direct network"));
        } catch (Exception | LinkageError error) {
            session.cancelled = true;
            session.ready.completeExceptionally(error);
            dispose(session, true);
        } finally {
            session.initialized = true;
            if (session.cancelled) dispose(session, true);
        }
    }

    private synchronized void release(Session session) {
        session.users--;
        if (!closed && current == session && !session.cancelled && session.users == 0) {
            session.idle = cleanup.schedule(() -> {
                synchronized (StandaloneLatency.this) {
                    if (current != session || session.users != 0) return;
                    current = null;
                    session.cancelled = true;
                }
                dispose(session, session.initialized);
            }, 15, TimeUnit.SECONDS);
        }
    }

    private synchronized void checkGeneration(long expected) throws IOException {
        if (closed || generation != expected) throw new IOException("Latency test was cancelled");
    }

    private static void requireActive(Session session) throws IOException {
        if (session.cancelled || Thread.currentThread().isInterrupted()) throw new IOException("Latency test was cancelled");
    }

    private void retire(Session session) {
        session.cancelled = true;
        session.ready.completeExceptionally(new IOException("Latency test was cancelled"));
        if (session.idle != null) session.idle.cancel(false);
        cleanup.execute(() -> dispose(session, session.initialized));
    }

    synchronized void cancel() {
        generation++;
        if (current != null) {
            retire(current);
            current = null;
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        cancel();
        closed = true;
        initializer.shutdown();
        cleanup.shutdown();
    }

    private static void dispose(Session session, boolean removeFiles) {
        synchronized (session) {
            if (session.pid > 0) {
                CoreProcess.stop(session.pid);
                session.pid = 0;
            }
            if (removeFiles && session.directory != null) {
                try {
                    AppRepository.deleteCoreDirectory(session.directory.getParentFile(), session.directory.getName());
                    session.directory = null;
                } catch (IOException error) {
                    VergeVpnService.appendLog("warning", "Unable to remove temporary latency test files");
                }
            }
        }
    }
}
