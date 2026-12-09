package com.sshclient.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;

/**
 * 终端页面：WebView 中运行 xterm.js，通过 JavascriptInterface 与 SSH 通道交互。
 */
public class TerminalActivity extends Activity {

    public static final String EXTRA_SERVER_ID = "server_id";

    private static final long FLUSH_INTERVAL_MS = 50;
    /** 系统文件选择器：上传。 */
    private static final int REQUEST_UPLOAD = 2;
    /** 系统“保存到”选择器：下载。 */
    private static final int REQUEST_DOWNLOAD = 3;

    private WebView webView;
    private Handler handler;
    private ServerProfile profile;
    private volatile TerminalService.LiveSession live;
    private SshManager activeManager() {
        TerminalService.LiveSession current = live;
        return current == null ? null : current.activeManager();
    }
    private String sessionKey;
    private boolean resumed;
    private boolean connectionRequested;
    private String lastWorkspaceTab = "monitor";
    private final Object overlayBackCallback = android.os.Build.VERSION.SDK_INT >= 33
            ? PredictiveBack.create(this) : null;
    private boolean overlayBackRegistered;
    private long lastLayoutHaptic;

    /** Only nested content intercepts Back. The platform owns the top-level gesture and preview. */
    private static final class PredictiveBack {
        static Object create(final TerminalActivity owner) {
            return new android.window.OnBackInvokedCallback() {
                @Override public void onBackInvoked() { owner.onBackPressed(); }
            };
        }
        static void change(TerminalActivity owner, Object token, boolean register) {
            android.window.OnBackInvokedDispatcher dispatcher = owner.getOnBackInvokedDispatcher();
            android.window.OnBackInvokedCallback cb = (android.window.OnBackInvokedCallback) token;
            if (register) dispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
            else dispatcher.unregisterOnBackInvokedCallback(cb);
        }
    }

    private void updateOverlayBack(boolean shouldIntercept) {
        if (android.os.Build.VERSION.SDK_INT < 33 || overlayBackRegistered == shouldIntercept) return;
        PredictiveBack.change(this, overlayBackCallback, shouldIntercept);
        overlayBackRegistered = shouldIntercept;
    }

    private void saveLastWorkspaceTab() {
        if (profile != null) {
            getSharedPreferences("ssh_workspace_tab", MODE_PRIVATE).edit()
                    .putString(String.valueOf(profile.id),lastWorkspaceTab).apply();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("sessionKey", sessionKey);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        startConnection();
    }

    @Override protected void onPause() {
        resumed = false;
        if (isFinishing()) saveLastWorkspaceTab();
        super.onPause();
    }

    private final Object bufferLock = new Object();
    private final StringBuilder buffer = new StringBuilder();

    private boolean pageReady = false;
    private boolean started = false;
    private boolean closing = false;
    private boolean exitDialogShown = false;
    /** 等待文件选择结果的上传远程目录（仅主线程读写）。 */
    private String pendingUploadDir;
    /** 等待“保存到”选择结果的远程文件路径（仅主线程读写）。 */
    private String pendingDownloadPath;

    private final Runnable flushRunnable = new Runnable() {
        @Override
        public void run() {
            flushBuffer();
            handler.postDelayed(this, FLUSH_INTERVAL_MS);
        }
    };

    /** 状态栏 / 导航栏跟随当前亮暗主题。 */
    private void applyWindowBars(boolean light) {
        Window window = getWindow();
        int barColor = getResources().getColor(
                light ? R.color.background : R.color.top_bar, getTheme());
        window.setStatusBarColor(barColor);
        window.setNavigationBarColor(barColor);
        View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (light) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(flags);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_terminal);
        applyWindowBars(ThemeHelper.isLight(this));

        handler = new Handler(Looper.getMainLooper());
        webView = (WebView) findViewById(R.id.terminal_webview);

        long id = getIntent().getLongExtra(EXTRA_SERVER_ID, 0);
        profile = new ServerStore(this).get(id);
        if (profile == null) {
            finish();
            return;
        }

        lastWorkspaceTab = getSharedPreferences("ssh_workspace_tab", MODE_PRIVATE)
                .getString(String.valueOf(profile.id), "monitor");
        sessionKey = TerminalService.keyFor(profile);
        TerminalService.resume(sessionKey);

        // 加载完成的页面前后都用当前主题底色，避免亮色模式先闪一下黑屏
        webView.setBackgroundColor(ThemeHelper.isLight(this) ? 0xFFF6F8FA : 0xFF0D1117);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (started) {
                    return;
                }
                started = true;
                pageReady = true;
                handler.postDelayed(flushRunnable, FLUSH_INTERVAL_MS);
                startConnection();
            }
        });

        webView.addJavascriptInterface(new Bridge(), "Android");
        webView.loadUrl("file:///android_asset/terminal.html");
    }

    private void startConnection() {
        if (!resumed || !pageReady || closing || connectionRequested) return;
        connectionRequested = true;
        String message = getString(R.string.connecting_server, profile.host);
        callJs("window.termStatus(" + JSONObject.quote(message) + ");");
        try {
            live = TerminalService.open(this, sessionKey, profile, new ServerTrust.Confirm() {
                @Override public boolean approve(String value) { return confirmServerIdentity(value); }
            });
            live.attach(listener);
        } catch (IllegalStateException | SecurityException e) {
            listener.onDisconnected(e.toString());
        }
    }

    private boolean confirmServerIdentity(String fingerprint) {
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean approved = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<AlertDialog> shown = new java.util.concurrent.atomic.AtomicReference<>();
        handler.post(new Runnable() { @Override public void run() {
            if (!resumed || closing || isFinishing() || isDestroyed()) {
                finished.countDown();
                return;
            }
            AlertDialog dialog = new AlertDialog.Builder(TerminalActivity.this)
                    .setTitle("核对 SSH 主机指纹")
                    .setMessage("请与服务器管理员或可信的主机控制台核对指纹。只有完全一致才允许登录。\n\n" + fingerprint)
                    .setPositiveButton("指纹一致，信任", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) {
                        if (!closing && !isFinishing()) approved.set(true);
                    }})
                    .setNegativeButton("取消连接", null)
                    .create();
            shown.set(dialog);
            dialog.setOnDismissListener(new DialogInterface.OnDismissListener() { @Override public void onDismiss(DialogInterface d) { finished.countDown(); }});
            dialog.show();
        }});
        try {
            if (finished.await(60, java.util.concurrent.TimeUnit.SECONDS)) return approved.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        handler.post(new Runnable() { @Override public void run() { AlertDialog dialog = shown.get(); if (dialog != null) dialog.dismiss(); }});
        return false;
    }

    private void callJs(String script) {
        if (webView == null || !pageReady) {
            return;
        }
        // 页面关闭或 Activity 正在销毁后，不再向 WebView 注入脚本
        if (closing || isFinishing() || isDestroyed()) {
            return;
        }
        webView.evaluateJavascript(script, null);
    }

    /** 切换到主线程执行；handler 为空时用主线程 Looper 兜底，避免回调丢失。 */
    private void postToUi(final Runnable action) {
        Handler current = handler;
        if (current != null) {
            current.post(action);
            return;
        }
        new Handler(Looper.getMainLooper()).post(action);
    }

    /** Activity 尚未进入关闭/销毁流程时返回 true。 */
    private boolean isUiUsable() {
        return !closing && !isFinishing() && !isDestroyed();
    }

    /** 构造 SFTP 失败 JSON，错误信息统一交给 org.json 转义。 */
    private static String sftpErrorJson(String message) {
        try {
            JSONObject json = new JSONObject();
            json.put("ok", false);
            json.put("error", (message == null || message.trim().isEmpty()) ? "未知错误" : message);
            return json.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"未知错误\"}";
        }
    }

    /** 把 SFTP 结果回传网页（主线程）。 */
    private void postSftpResult(final String requestId, final String json) {
        final String safeJson = (json == null) ? sftpErrorJson("未知错误") : json;
        postToUi(new Runnable() {
            @Override
            public void run() {
                if (!isUiUsable()) {
                    return;
                }
                callJs("window.sftpResult(" + JSONObject.quote(requestId) + ","
                        + JSONObject.quote(safeJson) + ");");
            }
        });
    }

    /** 把上传结果回传网页（主线程）。 */
    private void deliverUploadDone(final boolean ok, final String message) {
        postToUi(new Runnable() {
            @Override
            public void run() {
                if (!isUiUsable()) {
                    return;
                }
                callJs("window.uploadDone(" + ok + ","
                        + JSONObject.quote(message == null ? "" : message) + ");");
            }
        });
    }

    /** 把下载结果回传网页（主线程）。 */
    private void deliverDownloadDone(final boolean ok, final String message) {
        postToUi(new Runnable() {
            @Override
            public void run() {
                if (!isUiUsable()) {
                    return;
                }
                callJs("window.downloadDone(" + ok + ","
                        + JSONObject.quote(message == null ? "" : message) + ");");
            }
        });
    }

    /**
     * 统一的 SFTP 请求入口：未连接时直接返回失败 JSON，
     * 同步异常也转换成失败 JSON，保证网页始终能收到一次回调。
     */
    private void startSftpRequest(final String requestId, final SftpAction action) {
        final SshManager manager = activeManager();
        if (manager == null) {
            postSftpResult(requestId, sftpErrorJson("尚未连接"));
            return;
        }
        SshManager.SftpListener listener = new SshManager.SftpListener() {
            @Override
            public void onResult(String json) {
                postSftpResult(requestId, json);
            }
        };
        try {
            action.run(manager, listener);
        } catch (Throwable t) {
            postSftpResult(requestId, sftpErrorJson("请求失败：" + readableMessage(t)));
        }
    }

    /** 让 Bridge 用匿名类调用不同的 SshManager SFTP 方法。 */
    private interface SftpAction {
        void run(SshManager manager, SshManager.SftpListener listener);
    }

    /** 提取可读的错误信息。 */
    private static String readableMessage(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = t.getClass().getSimpleName();
        }
        return message;
    }

    /** 读取文件选择器返回的显示文件名，查询失败时回退为 upload.bin。 */
    private String queryDisplayName(Uri uri) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(
                    uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.trim().isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Exception ignored) {
            // 查询失败时使用默认文件名
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return "upload.bin";
    }

    /** 去掉文件名中夹带的路径分隔符，避免写到远程目录之外。 */
    private static String safeFileName(String name) {
        if (name == null) {
            return "upload.bin";
        }
        String value = name.trim();
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (slash >= 0) {
            value = value.substring(slash + 1);
        }
        if (value.isEmpty() || ".".equals(value) || "..".equals(value)) {
            return "upload.bin";
        }
        return value;
    }

    /** 远程目录去掉末尾的 / 后再拼接文件名。 */
    private static String joinRemotePath(String dir, String name) {
        String base = dir == null ? "" : dir;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.isEmpty()) {
            return "/" + name;
        }
        return base + "/" + name;
    }

    /** 从远程路径提取文件名，用作“保存到”对话框的默认标题。 */
    private static String remoteFileName(String path) {
        String value = path == null ? "" : path.trim();
        while (value.endsWith("/") && value.length() > 1) {
            value = value.substring(0, value.length() - 1);
        }
        int slash = value.lastIndexOf('/');
        String name = slash >= 0 ? value.substring(slash + 1) : value;
        if (name.isEmpty()) {
            return "download.bin";
        }
        return name;
    }

    /** 异常路径下自行关闭输入流；正常路径由 SshManager 负责关闭。 */
    private static void closeQuietly(InputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 异常路径下自行关闭输出流；正常路径由 SshManager 负责关闭。 */
    private static void closeQuietly(OutputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 解析 SshManager 返回的 {"ok":...} JSON。 */
    private static boolean isOk(String json) {
        try {
            return json != null && new JSONObject(json).optBoolean("ok", false);
        } catch (Exception e) {
            return false;
        }
    }

    /** 从失败 JSON 中取出 error 字段。 */
    private static String errorFrom(String json, String fallback) {
        try {
            JSONObject object = new JSONObject(json == null ? "{}" : json);
            if (!object.isNull("error")) {
                String error = object.optString("error", "");
                if (error != null && !error.trim().isEmpty()) {
                    return error;
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private final SshManager.Listener listener = new SshManager.Listener() {
        @Override
        public void onConnected() {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (closing || isFinishing() || isDestroyed()) {
                        return;
                    }
                    callJs("window.termStatus(" + JSONObject.quote(getString(R.string.connected)) + ");");
                    // 连接建立后按实际窗口尺寸重新 fit 一次，保证 PTY 行列与屏幕一致
                    callJs("if (window.termFit) { window.termFit(); }");
                }
            });
        }

        @Override
        public void onData(String data) {
            synchronized (bufferLock) {
                buffer.append(data);
            }
        }

        @Override
        public void onStatus(final String status) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (closing || isFinishing() || isDestroyed()) {
                        return;
                    }
                    callJs("window.termStatus(" + JSONObject.quote(status) + ");");
                }
            });
        }

        @Override
        public void onDisconnected(final String reason) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (closing || isFinishing() || isDestroyed()) {
                        return;
                    }
                    // Only the service may close this attempt. A prior callback must not close a new session.
                    String shown = (reason == null || reason.trim().isEmpty())
                            ? getString(R.string.disconnected_unknown)
                            : reason;
                    callJs("window.termExit(" + JSONObject.quote(shown) + ");");
                    showDisconnectDialog(shown);
                }
            });
        }
    };

    private void flushBuffer() {
        if (!pageReady) {
            return;
        }
        String text;
        synchronized (bufferLock) {
            if (buffer.length() == 0) {
                return;
            }
            text = buffer.toString();
            buffer.setLength(0);
        }
        callJs("window.termWrite(" + JSONObject.quote(text) + ");");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_UPLOAD) {
            handleUploadResult(resultCode, data);
            return;
        }
        if (requestCode == REQUEST_DOWNLOAD) {
            handleDownloadResult(resultCode, data);
        }
    }

    /** 处理系统文件选择器返回的结果，并在主线程发起上传。 */
    private void handleUploadResult(int resultCode, Intent data) {
        final String remoteDir = pendingUploadDir;
        pendingUploadDir = null;
        if (!isUiUsable()) {
            return;
        }
        if (resultCode != RESULT_OK) {
            deliverUploadDone(false, "已取消上传");
            return;
        }
        Uri uri = (data == null) ? null : data.getData();
        if (uri == null) {
            deliverUploadDone(false, "未获取到所选文件");
            return;
        }
        if (remoteDir == null || remoteDir.trim().isEmpty()) {
            deliverUploadDone(false, "远程目录为空");
            return;
        }

        final String fileName = safeFileName(queryDisplayName(uri));
        final String remotePath = joinRemotePath(remoteDir, fileName);

        InputStream input = null;
        try {
            input = getContentResolver().openInputStream(uri);
            if (input == null) {
                deliverUploadDone(false, "无法读取所选文件");
                return;
            }
            final SshManager manager = activeManager();
            if (manager == null) {
                // 连接已断开：流尚未交给 SshManager，需要自行关闭
                closeQuietly(input);
                deliverUploadDone(false, "尚未连接");
                return;
            }
            final InputStream uploadStream = input;
            manager.upload(uploadStream, remotePath, new SshManager.SftpListener() {
                @Override
                public void onResult(String json) {
                    if (isOk(json)) {
                        deliverUploadDone(true, "上传完成：" + fileName);
                    } else {
                        deliverUploadDone(false, errorFrom(json, "上传失败"));
                    }
                }
            });
        } catch (Throwable t) {
            // 调用 SshManager 之前或调用过程中同步抛出异常时，确保流被关闭
            closeQuietly(input);
            deliverUploadDone(false, "上传失败：" + readableMessage(t));
        }
    }

    /** 处理“保存到”选择器返回的结果，并在主线程发起下载。 */
    private void handleDownloadResult(int resultCode, Intent data) {
        final String remotePath = pendingDownloadPath;
        pendingDownloadPath = null;
        if (!isUiUsable()) {
            return;
        }
        if (resultCode != RESULT_OK) {
            deliverDownloadDone(false, "已取消下载");
            return;
        }
        Uri uri = (data == null) ? null : data.getData();
        if (uri == null) {
            deliverDownloadDone(false, "未获取到保存位置");
            return;
        }
        if (remotePath == null || remotePath.trim().isEmpty()) {
            deliverDownloadDone(false, "远程路径为空");
            return;
        }

        final String fileName = remoteFileName(remotePath);
        OutputStream output = null;
        try {
            output = getContentResolver().openOutputStream(uri);
            if (output == null) {
                deliverDownloadDone(false, "无法写入所选文件");
                return;
            }
            final SshManager manager = activeManager();
            if (manager == null) {
                // 连接已断开：流尚未交给 SshManager，需要自行关闭
                closeQuietly(output);
                deliverDownloadDone(false, "尚未连接");
                return;
            }
            final OutputStream downloadStream = output;
            manager.download(remotePath, downloadStream, new SshManager.SftpListener() {
                @Override
                public void onResult(String json) {
                    if (isOk(json)) {
                        deliverDownloadDone(true, "下载完成：" + fileName);
                    } else {
                        deliverDownloadDone(false, errorFrom(json, "下载失败"));
                    }
                }
            });
        } catch (Throwable t) {
            // 调用 SshManager 之前或调用过程中同步抛出异常时，确保流被关闭
            closeQuietly(output);
            deliverDownloadDone(false, "下载失败：" + readableMessage(t));
        }
    }

    private void showDisconnectDialog(String reason) {
        if (exitDialogShown || isFinishing() || isDestroyed()) {
            return;
        }
        exitDialogShown = true;
        new AlertDialog.Builder(this)
                .setTitle(R.string.connection_lost)
                .setMessage(reason)
                .setCancelable(false)
                .setPositiveButton(R.string.back, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        closing = true;
                        finish();
                        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right);
                    }
                })
                .show();
    }

    @Override
    public void onBackPressed() {
        // 先让网页处理：关闭二级页面、文件目录或返回命令中心，再决定是否退出连接页
        if (webView == null || !pageReady) {
            closeSelf();
            return;
        }
        webView.evaluateJavascript(
                "(window.handleAndroidBack && window.handleAndroidBack()) ? 'handled' : "
                        + "(window.workspaceTab ? window.workspaceTab() : 'monitor')",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if ("\"handled\"".equals(value)) return;
                        lastWorkspaceTab = "\"terminal\"".equals(value) ? "terminal" : "monitor";
                        saveLastWorkspaceTab();
                        closeSelf();
                    }
                });
    }

    private void closeSelf() {
        closing = true;
        finish();
        if (android.os.Build.VERSION.SDK_INT < 33) {
            overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right);
        }
    }

    @Override
    protected void onDestroy() {
        closing = true;
        updateOverlayBack(false);
        if (isFinishing()) saveLastWorkspaceTab();
        if (handler != null) {
            handler.removeCallbacks(flushRunnable);
        }
        if (live != null) live.detach(listener);
        live = null;
        // 清空等待文件选择结果的临时状态，避免 Activity 销毁后残留
        pendingUploadDir = null;
        pendingDownloadPath = null;
        super.onDestroy();
    }

    /** 暴露给网页的桥接方法：终端输入、命令执行、SFTP 文件管理与剪贴板。 */
    private class Bridge {

        @JavascriptInterface
        public void sendInput(String data) {
            SshManager manager = activeManager();
            if (manager != null) {
                manager.send(data);
            }
        }

        @JavascriptInterface
        public void resize(int cols, int rows) {
            SshManager manager = activeManager();
            if (manager != null) {
                manager.resize(cols, rows);
            }
        }

        @JavascriptInterface
        public void disconnect() {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    closing = true;
                    TerminalService.pause(sessionKey);
                    finish();
                    overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right);
                }
            });
        }

        /** 在独立 exec 通道执行命令，结果通过 window.execResult 回传。 */
        @JavascriptInterface
        public void exec(final String requestId, final String command) {
            final SshManager manager = activeManager();
            if (manager == null) {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        callJs("window.execResult(" + JSONObject.quote(requestId) + ","
                                + JSONObject.quote("尚未连接") + ");");
                    }
                });
                return;
            }
            manager.exec(command, new SshManager.ExecListener() {
                @Override
                public void onResult(final String output) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            callJs("window.execResult(" + JSONObject.quote(requestId) + ","
                                    + JSONObject.quote(output == null ? "" : output) + ");");
                        }
                    });
                }
            });
        }

        /** 列出远程目录。 */
        @JavascriptInterface
        public void sftpList(String requestId, final String path) {
            startSftpRequest(requestId, new SftpAction() {
                @Override
                public void run(SshManager manager, SshManager.SftpListener listener) {
                    manager.sftpList(path, listener);
                }
            });
        }

        /** 删除远程文件或目录（目录由 SshManager 递归删除）。 */
        @JavascriptInterface
        public void sftpDelete(String requestId, final String path) {
            startSftpRequest(requestId, new SftpAction() {
                @Override
                public void run(SshManager manager, SshManager.SftpListener listener) {
                    manager.sftpDelete(path, listener);
                }
            });
        }

        /** 新建远程目录。 */
        @JavascriptInterface
        public void sftpMkdir(String requestId, final String path) {
            startSftpRequest(requestId, new SftpAction() {
                @Override
                public void run(SshManager manager, SshManager.SftpListener listener) {
                    manager.sftpMkdir(path, listener);
                }
            });
        }

        /** 重命名或移动远程文件/目录。 */
        @JavascriptInterface
        public void sftpRename(String requestId, final String oldPath, final String newPath) {
            startSftpRequest(requestId, new SftpAction() {
                @Override
                public void run(SshManager manager, SshManager.SftpListener listener) {
                    manager.sftpRename(oldPath, newPath, listener);
                }
            });
        }

        /** 读取远程文本文件预览（SshManager 限制 200KB 且拒绝二进制）。 */
        @JavascriptInterface
        public void sftpRead(String requestId, final String path) {
            startSftpRequest(requestId, new SftpAction() {
                @Override
                public void run(SshManager manager, SshManager.SftpListener listener) {
                    manager.sftpReadText(path, listener);
                }
            });
        }

        /** 打开系统文件选择器，把选中文件上传到 remoteDir。 */
        @JavascriptInterface
        public void sftpUpload(final String remoteDir) {
            postToUi(new Runnable() {
                @Override
                public void run() {
                    if (!isUiUsable()) {
                        return;
                    }
                    if (remoteDir == null || remoteDir.trim().isEmpty()) {
                        deliverUploadDone(false, "远程目录为空");
                        return;
                    }
                    pendingUploadDir = remoteDir;
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.setType("*/*");
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    try {
                        startActivityForResult(intent, REQUEST_UPLOAD);
                    } catch (Exception e) {
                        pendingUploadDir = null;
                        deliverUploadDone(false, "无法打开文件选择器：" + readableMessage(e));
                    }
                }
            });
        }

        /** 打开系统“保存到”选择器，把 remotePath 下载到用户选择的位置。 */
        @JavascriptInterface
        public void sftpDownload(final String remotePath) {
            postToUi(new Runnable() {
                @Override
                public void run() {
                    if (!isUiUsable()) {
                        return;
                    }
                    if (remotePath == null || remotePath.trim().isEmpty()) {
                        deliverDownloadDone(false, "远程路径为空");
                        return;
                    }
                    pendingDownloadPath = remotePath;
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/octet-stream");
                    intent.putExtra(Intent.EXTRA_TITLE, remoteFileName(remotePath));
                    try {
                        startActivityForResult(intent, REQUEST_DOWNLOAD);
                    } catch (Exception e) {
                        pendingDownloadPath = null;
                        deliverDownloadDone(false, "无法打开保存对话框：" + readableMessage(e));
                    }
                }
            });
        }

        /** 写入系统剪贴板，不需要回调。 */
        @JavascriptInterface
        public void copyText(final String text) {
            postToUi(new Runnable() {
                @Override
                public void run() {
                    if (!isUiUsable()) {
                        return;
                    }
                    try {
                        ClipboardManager clipboard =
                                (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(ClipData.newPlainText(
                                    "终端文本", text == null ? "" : text));
                        }
                    } catch (Exception ignored) {
                        // 剪贴板不可用时静默失败
                    }
                }
            });
        }

        @JavascriptInterface
        public String getServerName() {
            return profile == null ? "" : profile.name;
        }

        @JavascriptInterface
        public String getServerTarget() {
            return profile == null ? "" : (profile.user + "@" + profile.host + ":" + profile.port);
        }

        /** 返回 system / light / dark，供网页决定初始主题。 */
        @JavascriptInterface
        public void reportWorkspaceBackState(final boolean overlay, final String tab) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (closing || isFinishing() || isDestroyed()) return;
                    lastWorkspaceTab = "terminal".equals(tab) ? "terminal" : "monitor";
                    updateOverlayBack(overlay);
                }
            });
        }

        @JavascriptInterface
        public void layoutHaptic() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (webView == null || !resumed || closing || now - lastLayoutHaptic < 140L) return;
                    lastLayoutHaptic = now;
                    webView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                }
            });
        }

        @JavascriptInterface
        public String getWorkspaceLayoutScope() {
            return profile == null ? "" : String.valueOf(profile.id);
        }

        @JavascriptInterface
        public String getLastWorkspaceTab() {
            if (profile == null) return "monitor";
            String value = getSharedPreferences("ssh_workspace_tab", MODE_PRIVATE)
                    .getString(String.valueOf(profile.id), "monitor");
            return "terminal".equals(value) ? "terminal" : "monitor";
        }

        @JavascriptInterface
        public String getThemeMode() {
            return ThemeHelper.getMode(TerminalActivity.this);
        }

        /** 网页内切换主题：保存偏好，并同步状态栏 / 导航栏，避免出现半亮半暗。 */
        @JavascriptInterface
        public void setThemeMode(final String mode) {
            if ("light".equals(mode) || "dark".equals(mode)) {
                ThemeHelper.setMode(TerminalActivity.this, mode);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        applyWindowBars("light".equals(mode));
                    }
                });
            }
        }
    }
}
