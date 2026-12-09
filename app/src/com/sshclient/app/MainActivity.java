package com.sshclient.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 服务器列表：点击连接，长按编辑或删除。
 */
public class MainActivity extends Activity {

    private ServerStore store;
    private ListView listView;
    private TextView emptyView;
    private TextView countView;
    private TextView themeButton;
    private ServerAdapter adapter;
    private List<ServerProfile> servers = new ArrayList<ServerProfile>();
    private String appliedThemeMode;
    private final android.os.Handler homeHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.HashSet<String> attempted = new java.util.HashSet<>();
    private final java.util.HashMap<String,SshManager> sampling = new java.util.HashMap<>();
    private final java.util.HashMap<String,SshManager> sampledSource = new java.util.HashMap<>();
    private final java.util.HashMap<String,SshManager> readingSource = new java.util.HashMap<>();
    private final java.util.HashMap<String,Long> sampledAt = new java.util.HashMap<>();
    private final java.util.HashMap<String,HomeMetrics> latest = new java.util.HashMap<>();
    private boolean homeVisible;
    private android.content.SharedPreferences homeCache;
    private TextView refreshIndicator;
    private HomePullGesture refreshGesture;
    private boolean manuallyRefreshing;
    private final java.util.HashSet<String> manualPending = new java.util.HashSet<>();
    private final Runnable refreshTimeout = new Runnable() {
        @Override public void run() { finishHomeRefresh(); }
    };
    private final Runnable homeConnectionChanged = new Runnable() {
        @Override public void run() {
            if (!homeVisible || isFinishing()) return;
            homeHandler.removeCallbacks(homeTick);
            homeHandler.post(homeTick);
        }
    };
    private final Runnable homeTick = new Runnable() {
        @Override public void run() {
            if (!homeVisible || isFinishing()) return;
            long now = android.os.SystemClock.elapsedRealtime();
            for (ServerProfile profile : servers) {
                final String key = TerminalService.keyFor(profile);
                if (TerminalService.isPaused(key)) continue;
                TerminalService.LiveSession live = TerminalService.find(key);
                if (live == null && !attempted.contains(key) && new ServerTrust(MainActivity.this, profile, null).known()) {
                    attempted.add(key);
                    try { live = TerminalService.openForHome(MainActivity.this, key, profile); }
                    catch (IllegalStateException | SecurityException unavailable) { /* Visible on this card; don't retry-loop. */ }
                }
                Long last = sampledAt.get(key);
                final SshManager transport = live == null ? null : live.activeManager();
                boolean firstForTransport = sampledSource.get(key) != transport;
                if (transport != null && sampling.get(key) != transport &&
                        (firstForTransport || last == null || now - last >= 8000)) {
                    sampling.put(key, transport);
                    sampledSource.put(key, transport);
                    sampledAt.put(key, now);
                    final TerminalService.LiveSession measured = live;
                    transport.execMonitor(HomeMetrics.COMMAND, new SshManager.ExecListener() {
                      @Override public void onResult(String output) {
                        final HomeMetrics reading = HomeMetrics.fromOutput(output, System.currentTimeMillis());
                        homeHandler.post(new Runnable() { @Override public void run() {
                            if (sampling.get(key) == transport) sampling.remove(key);
                            if (TerminalService.find(key) == measured && measured.activeManager() == transport) {
                                if (reading != null) {
                                    latest.put(key, reading);
                                    readingSource.put(key, transport);
                                    homeCache.edit().putString(key, reading.encode()).apply();
                                }
                                if (manuallyRefreshing && manualPending.remove(key) && manualPending.isEmpty()) {
                                    finishHomeRefresh();
                                }
                            }
                            if (homeVisible && !isFinishing()) adapter.notifyDataSetChanged();
                        }});
                      }
                    });
                }
            }
            adapter.notifyDataSetChanged();
            homeHandler.postDelayed(this, 2500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        appliedThemeMode = ThemeHelper.getMode(this);
        applySystemBars();
        store = new ServerStore(this);
        homeCache = getSharedPreferences("home_metrics", MODE_PRIVATE);
        listView = (ListView) findViewById(R.id.server_list);
        refreshIndicator = (TextView) findViewById(R.id.home_refresh_indicator);
        refreshGesture = new HomePullGesture(ViewConfiguration.get(this).getScaledTouchSlop(),
                getResources().getDisplayMetrics().density * 76f);
        listView.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        R.id.home_refresh_indicator, "刷新所有服务器监控"));
            }
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == R.id.home_refresh_indicator) {
                    requestHomeRefresh();
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        emptyView = (TextView) findViewById(R.id.empty_view);
        countView = (TextView) findViewById(R.id.server_count);
        themeButton = (TextView) findViewById(R.id.theme_button);
        Button addButton = (Button) findViewById(R.id.add_button);

        updateThemeButton();
        themeButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                String next = ThemeHelper.isLight(MainActivity.this) ? "dark" : "light";
                ThemeHelper.setMode(MainActivity.this, next);
                appliedThemeMode = next;
                updateThemeButton();
                // 只调用系统接口；它会自动重建界面。再手动 recreate 会连闪两次。
                ThemeHelper.apply(MainActivity.this);
            }
        });

        setupEmptyView();

        adapter = new ServerAdapter();
        listView.setAdapter(adapter);

        addButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                startActivity(new Intent(MainActivity.this, EditServerActivity.class));
                overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left);
            }
        });

        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                ServerProfile profile = servers.get(position);
                Intent intent = new Intent(MainActivity.this, TerminalActivity.class);
                intent.putExtra(TerminalActivity.EXTRA_SERVER_ID, profile.id);
                startActivity(intent);
                if (android.os.Build.VERSION.SDK_INT < 33) {
                    overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left);
                }
            }
        });

        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                showItemActions(servers.get(position));
                return true;
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从终端页内切换主题后返回时，让整个应用跟着切换
        String mode = ThemeHelper.getMode(this);
        if (appliedThemeMode != null && !mode.equals(appliedThemeMode)) {
            appliedThemeMode = mode;
            ThemeHelper.apply(this);
            return;
        }
        updateThemeButton();
        refresh();
        homeVisible = true;
        attempted.clear();
        sampledAt.clear();
        TerminalService.addObserver(homeConnectionChanged);
        homeConnectionChanged.run();
    }

    @Override protected void onPause() {
        homeVisible = false;
        if (refreshGesture != null) refreshGesture.reset();
        finishHomeRefresh();
        TerminalService.removeObserver(homeConnectionChanged);
        homeHandler.removeCallbacks(homeTick);
        super.onPause();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (refreshGesture == null || !homeVisible) return super.dispatchTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                android.graphics.Rect area = new android.graphics.Rect();
                boolean startsAtListTop = !manuallyRefreshing && !servers.isEmpty() &&
                        listView.getGlobalVisibleRect(area) &&
                        area.contains((int) event.getRawX(), (int) event.getRawY()) &&
                        !listView.canScrollVertically(-1);
                refreshGesture.begin(startsAtListTop, event.getRawX(), event.getRawY());
                break;
            case MotionEvent.ACTION_MOVE:
                boolean alreadyCaptured = refreshGesture.captured();
                if (refreshGesture.move(event.getRawX(), event.getRawY())) {
                    if (!alreadyCaptured) {
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                    }
                    showRefreshIndicator(refreshGesture.armed() ? "松开刷新监控" : "下拉刷新监控");
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
                boolean consume = refreshGesture.captured();
                boolean refreshNow = refreshGesture.release();
                if (refreshNow) requestHomeRefresh();
                else if (consume && !manuallyRefreshing) refreshIndicator.setVisibility(View.GONE);
                if (consume) return true;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                boolean captured = refreshGesture.captured();
                refreshGesture.reset();
                if (captured && !manuallyRefreshing) refreshIndicator.setVisibility(View.GONE);
                if (captured) return true;
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(event);
    }

    private void showRefreshIndicator(String text) {
        if (refreshIndicator == null) return;
        if (!text.contentEquals(refreshIndicator.getText())) refreshIndicator.setText(text);
        if (refreshIndicator.getVisibility() != View.VISIBLE) refreshIndicator.setVisibility(View.VISIBLE);
    }

    private void requestHomeRefresh() {
        if (manuallyRefreshing || !homeVisible) return;
        manualPending.clear();
        for (ServerProfile profile : servers) {
            String key = TerminalService.keyFor(profile);
            if (TerminalService.isPaused(key)) continue;
            if (TerminalService.find(key) != null || new ServerTrust(this, profile, null).known()) {
                manualPending.add(key);
            }
        }
        if (manualPending.isEmpty()) {
            showRefreshIndicator("没有可刷新的服务器");
            homeHandler.removeCallbacks(refreshTimeout);
            homeHandler.postDelayed(refreshTimeout, 1300);
            return;
        }
        manuallyRefreshing = true;
        // All eligible servers are scheduled in the next tick. If a sample is already running
        // for a connection, reuse it as this refresh's result rather than sending a duplicate.
        for (String key : manualPending) {
            attempted.remove(key);
            sampledAt.remove(key);
        }
        showRefreshIndicator("正在刷新服务器监控…");
        homeHandler.removeCallbacks(refreshTimeout);
        homeHandler.postDelayed(refreshTimeout, 14000);
        homeConnectionChanged.run();
    }

    private void finishHomeRefresh() {
        homeHandler.removeCallbacks(refreshTimeout);
        manuallyRefreshing = false;
        manualPending.clear();
        if (refreshIndicator != null) refreshIndicator.setVisibility(View.GONE);
    }

    private void updateThemeButton() {
        if (themeButton == null) {
            return;
        }
        // 按钮显示「点一下会切到的模式」，避免误解成当前模式
        themeButton.setText(ThemeHelper.isLight(this)
                ? R.string.theme_dark
                : R.string.theme_light);
    }

    /** 让状态栏、导航栏跟随亮暗主题，避免亮色页面顶着一条黑边。 */
    private void applySystemBars() {
        boolean light = ThemeHelper.isLight(this);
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

    private void refresh() {
        servers = store.list();
        adapter.notifyDataSetChanged();
        countView.setText(getString(R.string.server_count_format, servers.size()));
        boolean empty = servers.isEmpty();
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    /** 空状态：单个 TextView 内用 span 区分 emoji、标题与提示的字号。 */
    private void setupEmptyView() {
        SpannableStringBuilder builder = new SpannableStringBuilder();

        int start = builder.length();
        builder.append(getString(R.string.empty_servers_title));
        builder.setSpan(new AbsoluteSizeSpan(16, true), start, builder.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.setSpan(new StyleSpan(Typeface.BOLD), start, builder.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.setSpan(new ForegroundColorSpan(getResources().getColor(
                        R.color.text_primary, getTheme())),
                start, builder.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.append("\n");

        start = builder.length();
        builder.append(getString(R.string.empty_servers_hint));
        builder.setSpan(new AbsoluteSizeSpan(13, true), start, builder.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.setSpan(new ForegroundColorSpan(getResources().getColor(
                        R.color.text_secondary, getTheme())),
                start, builder.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);

        emptyView.setText(builder);
    }

    private void showItemActions(final ServerProfile profile) {
        String[] actions = new String[]{
                getString(R.string.edit),
                getString(R.string.delete),
                "暂停此服务器的自动连接"
        };
        new AlertDialog.Builder(this)
                .setTitle(profile.name)
                .setItems(actions, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            Intent intent = new Intent(MainActivity.this, EditServerActivity.class);
                            intent.putExtra(EditServerActivity.EXTRA_SERVER_ID, profile.id);
                            startActivity(intent);
                            overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left);
                        } else if (which == 1) {
                            confirmDelete(profile);
                        } else {
                            TerminalService.pause(TerminalService.keyFor(profile));
                            adapter.notifyDataSetChanged();
                        }
                    }
                })
                .show();
    }

    private void confirmDelete(final ServerProfile profile) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_title)
                .setMessage(getString(R.string.delete_message, profile.name))
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String key = TerminalService.keyFor(profile);
                        TerminalService.pause(key);
                        latest.remove(key);
                        readingSource.remove(key);
                        sampledSource.remove(key);
                        sampling.remove(key);
                        sampledAt.remove(key);
                        homeCache.edit().remove(key).apply();
                        store.delete(profile.id);
                        refresh();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private class ServerAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return servers.size();
        }

        @Override
        public Object getItem(int position) {
            return servers.get(position);
        }

        @Override
        public long getItemId(int position) {
            return servers.get(position).id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View view = convertView;
            if (view == null) {
                view = getLayoutInflater().inflate(R.layout.item_server, parent, false);
            }
            ServerProfile profile = servers.get(position);
            TextView nameView = (TextView) view.findViewById(R.id.item_name);
            TextView summaryView = (TextView) view.findViewById(R.id.item_summary);
            TextView avatarView = (TextView) view.findViewById(R.id.item_avatar);
            TextView authView = (TextView) view.findViewById(R.id.item_auth);

            String name = profile.name == null ? "" : profile.name.trim();
            nameView.setText(name);
            summaryView.setText(profile.summary());
            bindAvatar(avatarView, name);
            String key = TerminalService.keyFor(profile);
            TerminalService.LiveSession live = TerminalService.find(key);
            HomeMetrics reading = latest.get(key);
            if (reading == null) {
                reading = HomeMetrics.decode(homeCache.getString(key, null));
                if (reading != null) latest.put(key, reading);
            }
            boolean online = live != null && live.isConnected();
            boolean fresh = reading != null && online && readingSource.get(key) == live.activeManager()
                    && readingSource.get(key) != null && reading.fresh(System.currentTimeMillis());
            String state;
            if (TerminalService.isPaused(key)) state = "已暂停";
            else if (fresh) state = "实时";
            else if (online) state = reading == null ? "等待指标" : "上次数据";
            else if (live != null) state = live.isRecovering() ? "重连中" : "连接中";
            else if (!new ServerTrust(MainActivity.this, profile, null).known()) state = "待确认指纹";
            else state = attempted.contains(key) ? "连接未就绪" : "未连接";
            if (!fresh && reading != null && !"上次数据".equals(state)) state += " · 缓存";
            authView.setText(state);
            authView.setTextColor(getColor(fresh ? R.color.accent : R.color.text_secondary));
            ((TextView)view.findViewById(R.id.home_cpu)).setText("CPU  " + HomeMetrics.percent(reading == null ? -1 : reading.cpu));
            ((TextView)view.findViewById(R.id.home_mem)).setText("内存  " + HomeMetrics.percent(reading == null ? -1 : reading.memory));
            ((TextView)view.findViewById(R.id.home_net)).setText("网络  ↓ " + HomeMetrics.speed(reading == null ? -1 : reading.rx)
                    + "  ↑ " + HomeMetrics.speed(reading == null ? -1 : reading.tx));
            view.findViewById(R.id.home_net).setContentDescription("网络下载 " + HomeMetrics.speed(reading == null ? -1 : reading.rx)
                    + "，上传 " + HomeMetrics.speed(reading == null ? -1 : reading.tx));
            return view;
        }
    }

    /** 使用统一的主机首字缩写，不用不同颜色宣示状态。 */
    private void bindAvatar(TextView avatarView, String name) {
        String initial = name.isEmpty()
                ? "?"
                : name.substring(0, 1).toUpperCase(Locale.getDefault());
        avatarView.setText(initial);

        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        float dp = getResources().getDisplayMetrics().density;
        background.setCornerRadius(7 * dp);
        background.setColor(getColor(R.color.background));
        background.setStroke(Math.max(1, Math.round(dp)), getColor(R.color.card_stroke));
        avatarView.setBackground(background);
    }
}
