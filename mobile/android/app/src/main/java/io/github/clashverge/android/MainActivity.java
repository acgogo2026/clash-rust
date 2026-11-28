package io.github.clashverge.android;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.net.VpnService;
import android.os.Bundle;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String ORIGIN = "appassets.androidplatform.net";
    private static final String PAGE = "https://" + ORIGIN + "/assets/web/index.html";
    private static final int VPN_REQUEST = 41;
    private static final int FILE_REQUEST = 42;
    private static final int EXPORT_REQUEST = 44;
    private final ExecutorService commands = Executors.newSingleThreadExecutor();
    private final ExecutorService reads = Executors.newFixedThreadPool(2);
    private final ExecutorService probes = Executors.newFixedThreadPool(3);
    private final ExecutorService controls = Executors.newSingleThreadExecutor();
    private WebView webView;
    private AppRepository repository;
    private StandaloneLatency standaloneLatency;
    private String permissionRequestId;
    private ValueCallback<Uri[]> fileCallback;
    private boolean restoredFilePicker;
    private String exportRequestId;
    private File exportFile;
    private boolean restoredExport;
    private volatile boolean destroyed;

    @Override
    @SuppressLint("SetJavaScriptEnabled") // Only bundled assets can load; the React interface requires JavaScript.
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        repository = AppRepository.get(this);
        standaloneLatency = new StandaloneLatency(this);
        if (savedInstanceState != null) {
            restoredFilePicker = savedInstanceState.getBoolean("filePickerOpen", false);
            String filename = savedInstanceState.getString("exportFile", "");
            if (filename.matches("verge-export-[0-9a-f-]+\\.tmp")) {
                File pending = new File(getCacheDir(), filename);
                if (pending.isFile()) {
                    exportRequestId = savedInstanceState.getString("exportRequestId");
                    exportFile = pending;
                    restoredExport = true;
                }
            }
        }
        getWindow().setDecorFitsSystemWindows(false);
        webView = new WebView(this);
        setContentView(webView);
        try {
            applyTheme(repository.getSettings().getString("theme"));
        } catch (Exception error) {
            applyTheme("system");
        }
        webView.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            var keyboard = insets.getInsets(WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
            return insets;
        });

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
        WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
            .build();
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (isLocal(uri) && "GET".equals(request.getMethod())) {
                    WebResourceResponse response = loader.shouldInterceptRequest(uri);
                    if (response != null) return response;
                }
                return blocked();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (request.isForMainFrame() && PAGE.equals(uri.toString().split("#", 2)[0])) return false;
                if (request.isForMainFrame() && request.hasGesture() && "https".equals(uri.getScheme()) && !ORIGIN.equals(uri.getHost())) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
                    } catch (Exception ignored) {
                        VergeVpnService.appendLog("warning", "No browser is installed to open this link");
                    }
                }
                return true;
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                restoredFilePicker = false;
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try {
                    startActivityForResult(intent, FILE_REQUEST);
                } catch (Exception error) {
                    fileCallback.onReceiveValue(null);
                    fileCallback = null;
                }
                return true;
            }
        });
        webView.addJavascriptInterface(new Bridge(), "VergeNative");
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,
            () -> webView.evaluateJavascript("window.__vergeBack ? window.__vergeBack() : false", result -> {
                if (!"true".equals(result)) moveTaskToBack(true);
            }));
        webView.loadUrl(PAGE);
        if (exportRequestId != null) expireExport(exportRequestId);
    }

    private static boolean isLocal(Uri uri) {
        return "https".equals(uri.getScheme()) && ORIGIN.equals(uri.getHost()) && uri.getPort() == -1
            && uri.getPath() != null && uri.getPath().startsWith("/assets/web/");
    }

    private static WebResourceResponse blocked() {
        return new WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", java.util.Map.of(),
            new ByteArrayInputStream("Blocked".getBytes(StandardCharsets.UTF_8)));
    }

    private final class Bridge {
        @JavascriptInterface
        public void request(String id, String method, String paramsJson) {
            if (destroyed || id == null || id.length() > 100) return;
            if (method == null || method.length() > 64) {
                reject(id, "Invalid Android command");
                return;
            }
            // JSON escaping can expand a valid 8 MiB document; content limits are enforced after decoding.
            if (paramsJson == null || paramsJson.length() > RuntimeConfig.MAX_BYTES * 6 + 4096) {
                reject(id, "Request exceeds 8 MiB");
                return;
            }
            if ("cancelProxyTests".equals(method)) {
                standaloneLatency.cancel();
                resolve(id, JSONObject.NULL);
                return;
            }
            boolean changesProfile = "importProfile".equals(method) || "updateProfile".equals(method)
                || "refreshProfile".equals(method) || "deleteProfile".equals(method)
                || "activateProfile".equals(method) || "start".equals(method) || "stop".equals(method);
            if (changesProfile) standaloneLatency.cancel();
            long probeGeneration = standaloneLatency.generation();
            ExecutorService executor = "stop".equals(method) ? controls
                : "testProxy".equals(method) || "prepareProxyTests".equals(method) ? probes
                : method.startsWith("get") || "listProfiles".equals(method) ? reads : commands;
            executor.execute(() -> {
                try {
                    JSONObject params = new JSONObject(paramsJson);
                    Object result;
                    switch (method) {
                        case "getState":
                            result = VergeVpnService.snapshot(MainActivity.this);
                            break;
                        case "listProfiles":
                            result = repository.listProfiles();
                            break;
                        case "getProfile":
                            result = repository.getProfile(params.getString("id"));
                            break;
                        case "importProfile":
                            result = repository.importProfile(params);
                            break;
                        case "refreshProfile":
                            result = repository.refreshProfile(params.getString("id"));
                            break;
                        case "updateProfile":
                            result = repository.updateProfile(params);
                            break;
                        case "exportProfile":
                            result = repository.exportProfile(params.getString("id"), params.getString("format"));
                            break;
                        case "saveExport":
                            String exportName = params.getString("name");
                            String exportText = params.getString("content");
                            if (exportText.getBytes(StandardCharsets.UTF_8).length > RuntimeConfig.MAX_BYTES) {
                                throw new IllegalArgumentException("导出内容超过 8 MB");
                            }
                            File pendingExport = new File(getCacheDir(), "verge-export-" + java.util.UUID.randomUUID() + ".tmp");
                            AppRepository.write(pendingExport, exportText);
                            runOnUiThread(() -> saveExport(id, exportName, pendingExport));
                            return;
                        case "activateProfile":
                            VergeVpnService.activateProfile(MainActivity.this, params.getString("id"));
                            result = VergeVpnService.snapshot(MainActivity.this);
                            break;
                        case "deleteProfile":
                            VergeVpnService.deleteProfile(MainActivity.this, params.getString("id"), params.optBoolean("stopActive", false));
                            result = JSONObject.NULL;
                            break;
                        case "getSettings":
                            result = repository.getSettings();
                            break;
                        case "saveSettings":
                            JSONObject saved = VergeVpnService.saveSettings(MainActivity.this, params);
                            result = saved;
                            String theme = saved.getString("theme");
                            runOnUiThread(() -> { if (!destroyed) applyTheme(theme); });
                            break;
                        case "start":
                            repository.activeContent();
                            runOnUiThread(() -> prepareVpn(id));
                            return;
                        case "stop":
                            VergeVpnService.requestStop(MainActivity.this);
                            result = VergeVpnService.snapshot(MainActivity.this);
                            break;
                        case "getProxies":
                            result = VergeVpnService.proxies(MainActivity.this);
                            break;
                        case "selectProxy":
                            result = VergeVpnService.selectProxy(MainActivity.this, params.getString("group"), params.getString("name"));
                            break;
                        case "prepareProxyTests":
                        case "testProxy":
                            if (probeGeneration != standaloneLatency.generation()) throw new IllegalStateException("节点测试已取消");
                            if (VergeVpnService.isTransitioning()) throw new IllegalStateException("请等待 VPN 完成连接或断开后再测试");
                            String expectedProfile = params.optString("profileId", "");
                            String activeProfile = repository.activeId();
                            if (!expectedProfile.isEmpty() && !expectedProfile.equals(activeProfile)) {
                                throw new IllegalStateException("当前订阅已变更，请刷新节点后重试");
                            }
                            if (VergeVpnService.isBusy()) {
                                result = "prepareProxyTests".equals(method)
                                    ? VergeVpnService.proxies(MainActivity.this)
                                    : VergeVpnService.runningClient().testProxy(params.getString("name"));
                            } else {
                                JSONObject snapshot = repository.latencySnapshot();
                                if (!expectedProfile.isEmpty() && !expectedProfile.equals(snapshot.getString("id"))) {
                                    throw new IllegalStateException("当前订阅已变更，请刷新节点后重试");
                                }
                                result = "prepareProxyTests".equals(method)
                                    ? standaloneLatency.proxies(snapshot.getString("content"), snapshot.getString("id"), snapshot.getBoolean("ipv6"),
                                        probeGeneration, ProxySelections.toMap(snapshot.getJSONObject("selections")))
                                    : standaloneLatency.test(snapshot.getString("content"), snapshot.getString("id"),
                                        snapshot.getBoolean("ipv6"), params.getString("name"), probeGeneration,
                                        ProxySelections.toMap(snapshot.getJSONObject("selections")));
                            }
                            if (probeGeneration != standaloneLatency.generation()) throw new IllegalStateException("节点测试已取消");
                            break;
                        case "getConnections":
                            result = VergeVpnService.runningClient().request("GET", "/connections", null);
                            break;
                        case "closeConnection":
                            result = VergeVpnService.runningClient().request("DELETE", "/connections/" + CoreClient.segment(params.getString("id")), null);
                            break;
                        case "getLogs":
                            result = VergeVpnService.logs();
                            break;
                        default:
                            throw new IllegalArgumentException("Unknown Android command");
                    }
                    resolve(id, result);
                } catch (Exception error) {
                    reject(id, error.getMessage() == null ? "Android command failed" : error.getMessage());
                } finally {
                    if (changesProfile) standaloneLatency.cancel();
                }
            });
        }
    }

    private void applyTheme(String theme) {
        boolean systemDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        boolean dark = "dark".equals(theme) || ("system".equals(theme) && systemDark);
        webView.setBackgroundColor(dark ? Color.rgb(17, 24, 32) : Color.rgb(243, 245, 248));
        int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        WindowInsetsController controller = getWindow().getInsetsController();
        if (controller != null) controller.setSystemBarsAppearance(dark ? 0 : lightBars, lightBars);
        getWindow().setNavigationBarContrastEnforced(false);
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        try {
            applyTheme(repository.getSettings().getString("theme"));
        } catch (Exception ignored) {
            applyTheme("system");
        }
        webView.requestApplyInsets();
    }

    private void prepareVpn(String id) {
        if (destroyed) return;
        if (permissionRequestId != null) {
            reject(id, "A VPN permission request is already open");
            return;
        }
        try {
            Intent permission = VpnService.prepare(this);
            if (permission == null) {
                startVpn(id);
            } else {
                permissionRequestId = id;
                startActivityForResult(permission, VPN_REQUEST);
                webView.postDelayed(() -> {
                    if (id.equals(permissionRequestId)) {
                        permissionRequestId = null;
                        reject(id, "VPN permission request expired; try connecting again");
                    }
                }, 170_000);
            }
        } catch (Exception error) {
            permissionRequestId = null;
            reject(id, "Android could not request VPN permission");
        }
    }

    private void startVpn(String id) {
        try {
            standaloneLatency.cancel();
            VergeVpnService.requestStart(this);
            resolve(id, VergeVpnService.snapshot(this));
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 43);
            }
        } catch (Exception error) {
            reject(id, "Android could not start the VPN service");
        }
    }

    private void saveExport(String id, String name, File content) {
        if (destroyed) { content.delete(); return; }
        if (exportRequestId != null) {
            content.delete();
            reject(id, "请先完成或取消当前保存操作");
            return;
        }
        exportRequestId = id;
        exportFile = content;
        restoredExport = false;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, name.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]", "_"));
        try {
            startActivityForResult(intent, EXPORT_REQUEST);
            expireExport(id);
        } catch (Exception error) {
            exportRequestId = null;
            exportFile.delete();
            exportFile = null;
            reject(id, "Android 无法打开文件保存窗口");
        }
    }

    private void expireExport(String id) {
        webView.postDelayed(() -> {
            if (destroyed || !id.equals(exportRequestId)) return;
            exportRequestId = null;
            if (exportFile != null) exportFile.delete();
            exportFile = null;
            reject(id, "保存操作已超时，请重新导出");
        }, 170_000);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("filePickerOpen", fileCallback != null || restoredFilePicker);
        if (exportRequestId != null && exportFile != null) {
            state.putString("exportRequestId", exportRequestId);
            state.putString("exportFile", exportFile.getName());
        }
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == VPN_REQUEST && permissionRequestId != null) {
            String id = permissionRequestId;
            permissionRequestId = null;
            if (resultCode == RESULT_OK) startVpn(id);
            else reject(id, "VPN permission was not granted");
        }
        if (requestCode == FILE_REQUEST && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCallback = null;
        } else if (requestCode == FILE_REQUEST && restoredFilePicker) {
            restoredFilePicker = false;
            if (resultCode == RESULT_OK) showExportResult("应用已被系统重新加载，请在订阅页重新选择文件");
        }
        if (requestCode == EXPORT_REQUEST && exportRequestId != null) {
            String id = exportRequestId;
            File content = exportFile;
            boolean notifyRestored = restoredExport;
            exportRequestId = null;
            exportFile = null;
            restoredExport = false;
            Uri destination = data == null ? null : data.getData();
            if (resultCode != RESULT_OK || destination == null) {
                if (content != null) content.delete();
                reject(id, "已取消保存");
            } else {
                commands.execute(() -> {
                    try (FileInputStream input = new FileInputStream(content);
                         OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                        if (output == null) throw new java.io.IOException("No output stream");
                        byte[] buffer = new byte[8192];
                        int count;
                        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                        output.flush();
                        resolve(id, JSONObject.NULL);
                        if (notifyRestored) showExportResult("文件已保存");
                    } catch (Exception error) {
                        reject(id, "无法写入所选文件，请检查存储位置后重试");
                        if (notifyRestored) showExportResult("文件保存失败，请重新导出");
                    } finally {
                        if (content != null) content.delete();
                    }
                });
            }
        }
    }

    private void showExportResult(String text) {
        runOnUiThread(() -> {
            if (!destroyed) android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show();
        });
    }

    private void resolve(String id, Object value) {
        try {
            reply(id, new JSONObject().put("ok", true).put("data", value));
        } catch (Exception error) {
            reject(id, "Unable to encode Android response");
        }
    }

    private void reject(String id, String message) {
        try {
            reply(id, new JSONObject().put("ok", false).put("error", VergeVpnService.redact(message)));
        } catch (Exception ignored) {
            VergeVpnService.appendLog("error", "Unable to encode Android error");
        }
    }

    private void reply(String id, JSONObject result) {
        runOnUiThread(() -> {
            if (!destroyed) webView.evaluateJavascript("window.__vergeResolve && window.__vergeResolve("
                + JSONObject.quote(id) + "," + JSONObject.quote(result.toString()) + ")", null);
        });
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        standaloneLatency.close();
        commands.shutdown();
        controls.shutdown();
        reads.shutdown();
        probes.shutdownNow();
        if (isFinishing() && exportFile != null) exportFile.delete();
        exportRequestId = null;
        exportFile = null;
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        webView.removeJavascriptInterface("VergeNative");
        webView.destroy();
        super.onDestroy();
    }
}
