package com.sshclient.app;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Vector;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SSH 连接管理：在单线程 Executor 上完成连接、发送与断开，
 * 读线程持续把通道输出以 UTF-8 字符串回调给 Listener。
 */
public class SshManager {

    public interface Listener {
        void onConnected();

        void onData(String data);

        void onStatus(String status);

        void onDisconnected(String reason);

        /** Transport disappeared, not a clean shell exit or a host/authentication rejection. */
        default void onTransportLost(String reason) { onDisconnected(reason); }
    }

    /** 所有网络操作共用的单线程执行器 */
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private static final ExecutorService CONNECTIONS = Executors.newFixedThreadPool(3);
    private static final ExecutorService MONITOR_EXECUTOR = Executors.newFixedThreadPool(4);

    /** 单条命令执行专用的执行器，避免卡住的命令阻塞终端输入 */
    private static final ExecutorService EXEC_EXECUTOR = Executors.newSingleThreadExecutor();

    /** 命令超时看门狗：超时后关闭通道，避免 top 之类的交互命令永远占住执行线程 */
    private static final ScheduledExecutorService EXEC_WATCHDOG =
            Executors.newSingleThreadScheduledExecutor();

    /** 单条命令的最长执行时间（毫秒） */
    private static final long EXEC_TIMEOUT_MS = 12000;

    /** SFTP 文件操作专用的单线程执行器，与终端输入、exec 命令互不阻塞 */
    private static final ExecutorService SFTP_EXECUTOR = Executors.newSingleThreadExecutor();

    /** 单条命令执行回调。 */
    public interface ExecListener {
        void onResult(String output);
    }

    /** SFTP 操作回调，参数为 JSON 字符串。 */
    public interface SftpListener {
        void onResult(String json);
    }

    private volatile boolean closed = false;
    private Session session;
    private ChannelShell channel;
    private ChannelSftp sftpChannel;
    private InputStream input;
    private OutputStream output;

    static {
        try {
            JSch.setConfig("signature.ed25519", "com.jcraft.jsch.bc.SignatureEd25519");
            JSch.setConfig("keypairgen.ed25519", "com.jcraft.jsch.bc.KeyPairGenEd25519");
        } catch (Throwable ignored) {
            // 旧版本 JSch 没有对应实现时忽略
        }
    }

    public void connect(final ServerProfile profile, final Listener listener, final ServerTrust trust) {
        CONNECTIONS.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!closed) open(profile, listener, trust);
                } catch (Throwable t) {
                    cleanupQuietly();
                    if (!closed) {
                        if (isNetworkFailure(t)) listener.onTransportLost(readableMessage(t));
                        else listener.onDisconnected(readableMessage(t));
                    }
                }
            }
        });
    }

    private void open(final ServerProfile profile, final Listener listener, ServerTrust trust) throws Exception {
        listener.onStatus("正在连接 " + profile.host + "…");

        JSch jsch = new JSch();
        jsch.setHostKeyRepository(trust);
        if ("key".equals(profile.authType)) {
            byte[] keyBytes = profile.privateKey.getBytes(StandardCharsets.UTF_8);
            byte[] phrase = (profile.passphrase == null || profile.passphrase.isEmpty())
                    ? null
                    : profile.passphrase.getBytes(StandardCharsets.UTF_8);
            jsch.addIdentity("identity", keyBytes, null, phrase);
        }

        session = jsch.getSession(profile.user, profile.host, profile.port);
        if ("password".equals(profile.authType)) {
            session.setPassword(profile.password);
        }
        session.setConfig("StrictHostKeyChecking", "yes");
        session.setServerAliveInterval(30000);
        session.connect(20000);
        if (closed) {
            cleanupQuietly();
            return;
        }

        listener.onStatus("认证成功，正在打开终端…");
        ChannelShell shell = (ChannelShell) session.openChannel("shell");
        shell.setPtyType("xterm-256color");
        shell.setPtySize(100, 30, 0, 0);
        shell.setInputStream(null);
        shell.connect(15000);
        if (closed) {
            shell.disconnect();
            cleanupQuietly();
            return;
        }

        channel = shell;
        input = shell.getInputStream();
        output = shell.getOutputStream();
        listener.onConnected();
        startReader(listener);
    }

    private void startReader(final Listener listener) {
        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buffer = new byte[8192];
                byte[] pending = new byte[0];
                try {
                    while (!closed) {
                        int count = input.read(buffer);
                        if (count < 0) {
                            break;
                        }
                        if (count == 0) {
                            continue;
                        }
                        byte[] data;
                        if (pending.length == 0) {
                            data = new byte[count];
                            System.arraycopy(buffer, 0, data, 0, count);
                        } else {
                            data = new byte[pending.length + count];
                            System.arraycopy(pending, 0, data, 0, pending.length);
                            System.arraycopy(buffer, 0, data, pending.length, count);
                        }
                        int complete = completeUtf8Length(data, data.length);
                        if (complete > 0) {
                            listener.onData(new String(data, 0, complete, StandardCharsets.UTF_8));
                        }
                        if (complete < data.length) {
                            pending = new byte[data.length - complete];
                            System.arraycopy(data, complete, pending, 0, pending.length);
                        } else {
                            pending = new byte[0];
                        }
                    }
                    if (!closed) {
                        reportReaderEnd(listener, null);
                    }
                } catch (Exception e) {
                    if (!closed) {
                        reportReaderEnd(listener, e);
                    }
                }
            }
        }, "ssh-reader");
        reader.setDaemon(true);
        reader.start();
    }

    private void reportReaderEnd(Listener listener, Exception error) {
        final ChannelShell shell = channel;
        final Session transport = session;
        final String why = error == null ? "连接已关闭" : readableMessage(error);
        if (shell != null && shell.getExitStatus() >= 0) {
            listener.onDisconnected(why);
        } else if (transport == null || !transport.isConnected() || isNetworkFailure(error)) {
            listener.onTransportLost(why);
        } else {
            // JSch 0.2.20 tears down channels (waking this reader) before clearing its session
            // connected bit. Recheck ambiguous EOF off the UI thread; a genuine shell-only EOF
            // on a healthy transport is still a clean exit and must never reopen the shell.
            EXEC_WATCHDOG.schedule(new Runnable() {
                @Override public void run() {
                    if (closed) return;
                    if ((shell == null || shell.getExitStatus() < 0) && !transport.isConnected())
                        listener.onTransportLost(why);
                    else listener.onDisconnected(why);
                }
            }, 300L, TimeUnit.MILLISECONDS);
        }
    }

    // Fail closed on authentication, host-key, crypto/protocol and unknown failures. Only retry
    // specific transport errors, including a wrapped socket failure while opening a new session.
    static boolean isNetworkFailure(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof java.net.SocketException || t instanceof java.net.SocketTimeoutException ||
                    t instanceof java.net.UnknownHostException || t instanceof java.io.EOFException)
                return true;
            if (t.getCause() == t) break;
        }
        return false;
    }

    /** 发送用户输入（UTF-8）。 */
    public void send(final String data) {
        if (data == null || data.isEmpty()) {
            return;
        }
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (output != null) {
                        output.write(data.getBytes(StandardCharsets.UTF_8));
                        output.flush();
                    }
                } catch (Exception ignored) {
                    // 发送失败由读线程的断开回调统一处理
                }
            }
        });
    }

    /**
     * 在独立的 exec 通道上执行一条命令，返回它的全部输出。
     * 不经过交互式 shell，因此不会出现在终端里，适合命令中心的按钮操作。
     */
    public void exec(final String command, final ExecListener listener) {
        exec(command, listener, EXEC_EXECUTOR);
    }

    void execMonitor(final String command, final ExecListener listener) {
        exec(command, listener, MONITOR_EXECUTOR);
    }

    private void exec(final String command, final ExecListener listener, ExecutorService executor) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                String result;
                ChannelExec execChannel = null;
                ScheduledFuture<?> watchdog = null;
                final AtomicBoolean timedOut = new AtomicBoolean(false);
                try {
                    if (session == null || !session.isConnected()) {
                        result = "尚未连接";
                    } else {
                        execChannel = (ChannelExec) session.openChannel("exec");
                        execChannel.setCommand(command);
                        execChannel.setPty(false);
                        InputStream in = execChannel.getInputStream();
                        execChannel.connect(8000);
                        final ChannelExec channelRef = execChannel;
                        watchdog = EXEC_WATCHDOG.schedule(new Runnable() {
                            @Override
                            public void run() {
                                timedOut.set(true);
                                try {
                                    channelRef.disconnect();
                                } catch (Exception ignored) {
                                }
                            }
                        }, EXEC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int count;
                        int total = 0;
                        try {
                            while ((count = in.read(buf)) != -1) {
                                total += count;
                                if (total > 262144) {
                                    out.write(buf, 0, count);
                                    break;
                                }
                                out.write(buf, 0, count);
                            }
                        } catch (Exception ignored) {
                            // 通道被看门狗或远端关闭时，返回已收到的部分输出
                        }
                        result = new String(out.toByteArray(), StandardCharsets.UTF_8);
                        if (timedOut.get()) {
                            result = (result.isEmpty() ? "" : result + "\n")
                                    + "（命令超过 " + (EXEC_TIMEOUT_MS / 1000) + " 秒未结束，已中止）";
                        }
                    }
                } catch (Throwable t) {
                    result = "执行失败：" + readableMessage(t);
                } finally {
                    if (watchdog != null) {
                        watchdog.cancel(false);
                    }
                    if (execChannel != null) {
                        try {
                            execChannel.disconnect();
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (listener != null) {
                    listener.onResult(result);
                }
            }
        });
    }

    // ==================== SFTP 文件管理 ====================

    /**
     * 在 SFTP_EXECUTOR 上执行一个 SFTP 任务，并把结果 JSON 回调给监听器。
     * 所有回调都在 SFTP_EXECUTOR 线程完成，调用方如需更新界面请自行切回主线程。
     */
    private void runSftp(final SftpTask task, final SftpListener listener) {
        SFTP_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                String json;
                try {
                    json = task.run(ensureSftp());
                } catch (Throwable t) {
                    json = errorJson(readableMessage(t));
                }
                if (listener != null) {
                    listener.onResult(json);
                }
            }
        });
    }

    /** SFTP 操作任务。 */
    private interface SftpTask {
        String run(ChannelSftp sftp) throws Exception;
    }

    /** 获取可用的 SFTP 通道；未连接时抛出 IllegalStateException("尚未连接")。 */
    private ChannelSftp ensureSftp() throws Exception {
        if (session == null || !session.isConnected()) {
            throw new IllegalStateException("尚未连接");
        }
        if (sftpChannel == null || !sftpChannel.isConnected()) {
            ChannelSftp sftp = (ChannelSftp) session.openChannel("sftp");
            sftp.connect(8000);
            sftpChannel = sftp;
        }
        return sftpChannel;
    }

    /** 列出远端目录内容；path 为空时列出登录用户的 home 目录。 */
    public void sftpList(String path, SftpListener listener) {
        runSftp(new SftpTask() {
            @Override
            public String run(ChannelSftp sftp) throws Exception {
                String target = (path == null || path.trim().isEmpty())
                        ? sftp.realpath(".")
                        : sftp.realpath(path);
                Vector<ChannelSftp.LsEntry> entries = sftp.ls(target);
                JSONArray array = new JSONArray();
                for (ChannelSftp.LsEntry entry : entries) {
                    String name = entry.getFilename();
                    if (".".equals(name) || "..".equals(name)) {
                        continue;
                    }
                    SftpATTRS attrs = entry.getAttrs();
                    JSONObject item = new JSONObject();
                    item.put("name", name);
                    item.put("dir", attrs.isDir());
                    item.put("link", attrs.isLink());
                    item.put("size", attrs.getSize());
                    item.put("mtime", (long) attrs.getMTime());
                    item.put("perms", attrs.getPermissionsString());
                    array.put(item);
                }
                JSONObject root = new JSONObject();
                root.put("ok", true);
                root.put("path", target);
                root.put("entries", array);
                return root.toString();
            }
        }, listener);
    }

    /** 删除远端文件或目录；目录递归删除，符号链接只删除链接本身。 */
    public void sftpDelete(String path, SftpListener listener) {
        runSftp(new SftpTask() {
            @Override
            public String run(ChannelSftp sftp) throws Exception {
                deleteRecursively(sftp, normalizedDeletePath(path));
                return okJson();
            }
        }, listener);
    }

    /** 创建远端目录。 */
    public void sftpMkdir(String path, SftpListener listener) {
        runSftp(new SftpTask() {
            @Override
            public String run(ChannelSftp sftp) throws Exception {
                sftp.mkdir(requirePath(path, "路径不能为空"));
                return okJson();
            }
        }, listener);
    }

    /** 重命名或移动远端文件/目录。 */
    public void sftpRename(String oldPath, String newPath, SftpListener listener) {
        runSftp(new SftpTask() {
            @Override
            public String run(ChannelSftp sftp) throws Exception {
                sftp.rename(
                        requirePath(oldPath, "原路径不能为空"),
                        requirePath(newPath, "新路径不能为空"));
                return okJson();
            }
        }, listener);
    }

    /** 读取远端文本文件，最多 200KB；二进制文件拒绝预览。 */
    public void sftpReadText(String path, SftpListener listener) {
        runSftp(new SftpTask() {
            @Override
            public String run(ChannelSftp sftp) throws Exception {
                String target = requirePath(path, "路径不能为空");
                // stat 会跟随符号链接，因此“指向目录的符号链接”同样会得到 isDir() == true
                SftpATTRS attrs = sftp.stat(target);
                if (attrs.isDir()) {
                    throw new IllegalArgumentException("这是目录，无法预览");
                }

                int limit = 200 * 1024;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                InputStream in = null;
                boolean truncated = false;
                try {
                    in = sftp.get(target);
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        if (out.size() + count > limit) {
                            int remain = limit - out.size();
                            if (remain > 0) {
                                out.write(buffer, 0, remain);
                            }
                            truncated = true;
                            break;
                        }
                        out.write(buffer, 0, count);
                    }
                } finally {
                    closeQuietly(in);
                }

                byte[] data = out.toByteArray();
                if (isBinary(data)) {
                    throw new IllegalArgumentException("这是二进制文件，无法预览");
                }
                int textLength = truncated ? completeUtf8Length(data, data.length) : data.length;
                JSONObject root = new JSONObject();
                root.put("ok", true);
                root.put("text", new String(data, 0, textLength, StandardCharsets.UTF_8));
                root.put("truncated", truncated);
                return root.toString();
            }
        }, listener);
    }

    /** 把输入流上传为远端文件；结束后关闭输入流。 */
    public void upload(java.io.InputStream source, String remotePath, SftpListener listener) {
        final java.io.InputStream inputStream = source;
        final String target = remotePath;
        final SftpListener resultListener = listener;
        SFTP_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                String json;
                try {
                    if (inputStream == null) {
                        throw new IllegalArgumentException("输入流为空");
                    }
                    ChannelSftp sftp = ensureSftp();
                    sftp.put(inputStream, requirePath(target, "远程路径不能为空"));
                    json = okJson();
                } catch (Throwable t) {
                    json = errorJson(readableMessage(t));
                } finally {
                    closeQuietly(inputStream);
                }
                if (resultListener != null) {
                    resultListener.onResult(json);
                }
            }
        });
    }

    /** 把远端文件下载到输出流；结束后关闭输出流。 */
    public void download(String remotePath, java.io.OutputStream target, SftpListener listener) {
        final String source = remotePath;
        final java.io.OutputStream outputStream = target;
        final SftpListener resultListener = listener;
        SFTP_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                String json;
                try {
                    if (outputStream == null) {
                        throw new IllegalArgumentException("输出流为空");
                    }
                    ChannelSftp sftp = ensureSftp();
                    sftp.get(requirePath(source, "远程路径不能为空"), outputStream);
                    json = okJson();
                } catch (Throwable t) {
                    json = errorJson(readableMessage(t));
                } finally {
                    closeQuietly(outputStream);
                }
                if (resultListener != null) {
                    resultListener.onResult(json);
                }
            }
        });
    }

    /** 递归删除：lstat 判断类型，符号链接直接删除不跟随，目录先删子项再 rmdir。 */
    private static void deleteRecursively(ChannelSftp sftp, String path) throws Exception {
        SftpATTRS attrs = sftp.lstat(path);
        if (attrs.isLink() || !attrs.isDir()) {
            sftp.rm(path);
            return;
        }
        Vector<ChannelSftp.LsEntry> entries = sftp.ls(path);
        for (ChannelSftp.LsEntry entry : entries) {
            String name = entry.getFilename();
            if (".".equals(name) || "..".equals(name)) {
                continue;
            }
            deleteRecursively(sftp, joinRemotePath(path, name));
        }
        sftp.rmdir(path);
    }

    /** 拼接远端路径，避免出现双斜杠。 */
    private static String joinRemotePath(String parent, String child) {
        if (parent == null || parent.isEmpty()) {
            return child;
        }
        return parent.endsWith("/") ? parent + child : parent + "/" + child;
    }

    /** 校验路径非空，并返回原路径。 */
    private static String requirePath(String path, String emptyMessage) {
        if (path == null || path.trim().isEmpty()) {
            throw new IllegalArgumentException(emptyMessage);
        }
        return path;
    }

    /** 规范化删除路径：去掉末尾多余的斜杠，并拒绝根目录与 . / .. 这类危险路径。 */
    private static String normalizedDeletePath(String path) {
        if (path == null || path.trim().isEmpty()) {
            throw new IllegalArgumentException("路径不能为空");
        }
        String result = path;
        while (result.length() > 1 && result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        if ("/".equals(result) || ".".equals(result) || "..".equals(result)
                || result.endsWith("/.") || result.endsWith("/..")) {
            throw new IllegalArgumentException("不能删除根目录或当前/上级目录");
        }
        return result;
    }

    /** 前 4096 字节含 0 字节，或不可打印控制字符比例超过 10% 时视为二进制。 */
    private static boolean isBinary(byte[] data) {
        int length = Math.min(data.length, 4096);
        if (length == 0) {
            return false;
        }
        int control = 0;
        for (int i = 0; i < length; i++) {
            int value = data[i] & 0xFF;
            if (value == 0) {
                return true;
            }
            if (value < 0x20) {
                // 换行、回车、制表符属于正常文本字符
                if (value != '\n' && value != '\r' && value != '\t') {
                    control++;
                }
            } else if (value == 0x7F) {
                control++;
            }
        }
        return control * 100 > length * 10;
    }

    /** 构造成功 JSON：{"ok":true}。 */
    private static String okJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("ok", true);
            return root.toString();
        } catch (Exception e) {
            return "{\"ok\":true}";
        }
    }

    /** 构造失败 JSON：{"ok":false,"error":"..."}，由 org.json 负责转义。 */
    private static String errorJson(String message) {
        try {
            JSONObject root = new JSONObject();
            root.put("ok", false);
            String text = (message == null || message.trim().isEmpty()) ? "未知错误" : message;
            root.put("error", text);
            return root.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"未知错误\"}";
        }
    }

    /** 静默关闭流。 */
    private static void closeQuietly(Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 同步终端行列数到远端 PTY。 */
    public void resize(final int cols, final int rows) {
        if (cols <= 0 || rows <= 0) {
            return;
        }
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (channel != null) {
                        channel.setPtySize(cols, rows, 0, 0);
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    /** 主动断开连接。 */
    public void disconnect() {
        closed = true;
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                cleanupQuietly();
            }
        });
    }

    private void cleanupQuietly() {
        // cleanupQuietly 可能在 EXECUTOR 线程执行，而 SFTP 操作在 SFTP_EXECUTOR 上；
        // JSch 的 Channel.disconnect() 本身线程安全，直接关闭即可
        try {
            if (sftpChannel != null) {
                sftpChannel.disconnect();
            }
        } catch (Exception ignored) {
        }
        sftpChannel = null;
        try {
            if (channel != null) {
                channel.disconnect();
            }
        } catch (Exception ignored) {
        }
        try {
            if (session != null) {
                session.disconnect();
            }
        } catch (Exception ignored) {
        }
        channel = null;
        session = null;
        input = null;
        output = null;
    }

    private static String readableMessage(Throwable t) {
        String message = t.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = t.getClass().getSimpleName();
        }
        return message;
    }

    /**
     * 返回从 0 开始、可以安全按 UTF-8 解码的字节数。
     * 若末尾是一个被截断的多字节字符，则把它的起始位置之前的部分视为完整。
     */
    private static int completeUtf8Length(byte[] data, int length) {
        if (length == 0) {
            return 0;
        }
        int start = length - 1;
        while (start >= 0 && (data[start] & 0xC0) == 0x80) {
            start--;
        }
        if (start < 0) {
            return length;
        }
        int first = data[start] & 0xFF;
        int need;
        if (first < 0x80) {
            need = 1;
        } else if ((first & 0xE0) == 0xC0) {
            need = 2;
        } else if ((first & 0xF0) == 0xE0) {
            need = 3;
        } else if ((first & 0xF8) == 0xF0) {
            need = 4;
        } else {
            need = 1;
        }
        if (length - start < need) {
            return start;
        }
        return length;
    }
}
