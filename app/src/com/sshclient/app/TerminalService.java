package com.sshclient.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.HashMap;

// Registry operations and reconnect timers run on main; SSH callbacks are attributed to one transport.
public class TerminalService extends Service {
    private static final HashMap<String, LiveSession> sessions = new HashMap<>();
    private static final java.util.HashSet<String> paused = new java.util.HashSet<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final long[] BACKOFF = {3000, 15000, 60000};
    private static final java.util.HashSet<Runnable> observers = new java.util.HashSet<>();
    private static final Runnable dispatch = new Runnable() {
        @Override public void run() {
            for (Runnable watcher : new java.util.ArrayList<Runnable>(observers)) watcher.run();
        }
    };
    static void addObserver(Runnable watcher) { observers.add(watcher); }
    static void removeObserver(Runnable watcher) { observers.remove(watcher); }
    private static void reportStateChange() { main.post(dispatch); }
    private static final String CHANNEL = "ssh_sessions";
    private static TerminalService running;

    static String keyFor(ServerProfile p) { return p.id + "|" + p.user + "|" + p.host + "|" + p.port; }
    static LiveSession find(String key) { return sessions.get(key); }
    static boolean isPaused(String key) { return paused.contains(key); }
    static void resume(String key) { paused.remove(key); }
    static void pause(String key) { paused.add(key); close(key); }

    static final class LiveSession {
        final String key;
        final Context app;
        final ServerProfile profile;
        // Each attempt owns its own transport; operations are never carried to its replacement.
        private SshManager manager;
        private SshManager.Listener view;
        private String status, error;
        private volatile boolean connected, recovering;
        private boolean stopped, everConnected;
        private int retries;
        private long connectedAt;
        private Runnable pending;
        private final StringBuilder history = new StringBuilder();
        private boolean startedForHome;
        LiveSession(Context context, String key, ServerProfile profile) {
            this.app = context.getApplicationContext(); this.key = key; this.profile = profile;
        }
        boolean isConnected() { return connected; }
        boolean isRecovering() { return recovering; }
        synchronized SshManager activeManager() { return connected && !stopped ? manager : null; }

        synchronized void attach(SshManager.Listener next) {
            view = next;
            if (status != null) view.onStatus(status);
            if (connected) view.onConnected();
            if (history.length() > 0) view.onData(history.toString());
            if (error != null) view.onDisconnected(error);
        }
        synchronized void detach(SshManager.Listener old) { if (view == old) view = null; }
        private void setStatus(String value) {
            status = value;
            if (view != null) view.onStatus(value);
        }
        private void append(String data) {
            history.append(data);
            if (history.length() > 131072) history.delete(0, history.length() - 131072);
            if (view != null) view.onData(data);
        }
        synchronized void start(ServerTrust.Confirm confirm) {
            if (stopped) return;
            final SshManager source = new SshManager();
            manager = source;
            source.connect(profile, new SshManager.Listener() {
                public void onStatus(String value) {
                    synchronized (LiveSession.this) { if (manager == source && !stopped) setStatus(value); }
                }
                public void onData(String data) {
                    synchronized (LiveSession.this) { if (manager == source && !stopped) append(data); }
                }
                public void onConnected() {
                    synchronized (LiveSession.this) {
                        if (manager != source || stopped) return;
                        if (everConnected) append("\r\n[SSH 已重新连接，这是新终端；之前的输入不会重发。]\r\n");
                        everConnected = true; recovering = false; connected = true;
                        connectedAt = SystemClock.elapsedRealtime();
                        reportStateChange();
                        if (view != null) view.onConnected();
                    }
                }
                public void onDisconnected(String reason) { ended(source, reason, false); }
                public void onTransportLost(String reason) { ended(source, reason, true); }
            }, new ServerTrust(app, profile, confirm));
        }
        private void ended(SshManager source, String reason, boolean transportLost) {
            synchronized (this) {
                if (manager != source || stopped) return;
                if (connected && SystemClock.elapsedRealtime() - connectedAt >= 120000L) retries = 0;
                manager = null;
                connected = false;
            }
            source.disconnect();  // Never play back queued input/calls on a replacement transport.
            main.post(new Runnable() { @Override public void run() { finishAttempt(reason, transportLost); } });
        }
        private synchronized void finishAttempt(String reason, boolean transportLost) {
            if (stopped || sessions.get(key) != this || isPaused(key)) return;
            if (transportLost && (everConnected || startedForHome) && retries < BACKOFF.length &&
                    new ServerTrust(app, profile, null).known()) {
                long delay = BACKOFF[retries++];
                recovering = true;
                setStatus("连接中断，" + (delay / 1000) + " 秒后重连（" + retries + "/" + BACKOFF.length + "）");
                pending = new Runnable() { @Override public void run() {
                    synchronized (LiveSession.this) {
                        pending = null;
                        if (!stopped && !isPaused(key) && sessions.get(key) == LiveSession.this) start(null);
                    }
                }};
                main.postDelayed(pending, delay);
                reportStateChange();
                return;
            }
            recovering = false;
            error = transportLost && retries >= BACKOFF.length ? "自动重连已停止：" + reason : reason;
            if (view != null) view.onDisconnected(error);
            close(key);
        }
        synchronized void stop() {
            stopped = true; connected = false; recovering = false; view = null;
            if (pending != null) { main.removeCallbacks(pending); pending = null; }
            SshManager old = manager; manager = null;
            if (old != null) old.disconnect();
        }
    }

    static LiveSession openForHome(Context context, String key, ServerProfile profile) {
        return open(context, key, profile, null, true);
    }
    static LiveSession open(Context context, String key, ServerProfile profile, ServerTrust.Confirm confirm) {
        return open(context, key, profile, confirm, false);
    }
    private static LiveSession open(Context context, String key, ServerProfile profile,
                                    ServerTrust.Confirm confirm, boolean forHome) {
        LiveSession existing = sessions.get(key);
        if (existing != null) return existing;
        context.startForegroundService(new Intent(context, TerminalService.class));
        LiveSession session = new LiveSession(context, key, profile);
        session.startedForHome = forHome;
        sessions.put(key, session);
        session.start(confirm);
        return session;
    }
    static void close(String key) {
        LiveSession session = sessions.remove(key);
        if (session != null) {
            session.stop();
            reportStateChange();
        }
        if (sessions.isEmpty() && running != null) running.stopSelf();
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, "SSH 会话", NotificationManager.IMPORTANCE_LOW));
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent open = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE);
        startForeground(1, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("SSH 会话运行中").setContentText("点此查看连接；可在服务器菜单中断开")
                .setContentIntent(open).setOngoing(true).build());
        running = this;
        if (sessions.isEmpty()) stopSelf(id);
        // Credentials/remote shell state cannot be reconstructed after process death.
        return START_NOT_STICKY;
    }
    @Override public void onTaskRemoved(Intent rootIntent) {
        // Explicitly swiping away the app ends sessions and cancels pending retries.
        // Home, screen lock, and brief network loss do not call this path.
        for (LiveSession session : sessions.values()) session.stop();
        sessions.clear();
        paused.clear();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }
    @Override public void onDestroy() {
        if (running == this) {
            running = null;
            for (LiveSession session : sessions.values()) session.stop();
            sessions.clear();
        }
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
