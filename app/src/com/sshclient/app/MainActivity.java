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

    /** 头像底色候选，按服务器名称散列取色 */
    private static final int[] AVATAR_COLORS = new int[]{
            R.color.avatar_blue,
            R.color.avatar_purple,
            R.color.avatar_green,
            R.color.avatar_amber,
            R.color.avatar_red,
            R.color.avatar_cyan
    };

    private ServerStore store;
    private ListView listView;
    private TextView emptyView;
    private TextView countView;
    private TextView themeButton;
    private ServerAdapter adapter;
    private List<ServerProfile> servers = new ArrayList<ServerProfile>();
    private String appliedThemeMode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        appliedThemeMode = ThemeHelper.getMode(this);
        applySystemBars();
        store = new ServerStore(this);
        listView = (ListView) findViewById(R.id.server_list);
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
                overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left);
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
        countView.setText(String.valueOf(servers.size()));
        boolean empty = servers.isEmpty();
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    /** 空状态：单个 TextView 内用 span 区分 emoji、标题与提示的字号。 */
    private void setupEmptyView() {
        SpannableStringBuilder builder = new SpannableStringBuilder();

        int start = builder.length();
        builder.append(getString(R.string.empty_servers_icon));
        builder.setSpan(new AbsoluteSizeSpan(64, true), start, builder.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.append("\n\n");

        start = builder.length();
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
                getString(R.string.delete)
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
                        } else {
                            confirmDelete(profile);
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
            authView.setText("key".equals(profile.authType)
                    ? R.string.auth_key_badge
                    : R.string.auth_password_badge);
            return view;
        }
    }

    /** 圆形头像：服务器名称首字符 + 按名称散列得到的柔和底色。 */
    private void bindAvatar(TextView avatarView, String name) {
        String initial = name.isEmpty()
                ? "?"
                : name.substring(0, 1).toUpperCase(Locale.getDefault());
        avatarView.setText(initial);

        int colorRes = AVATAR_COLORS[(name.hashCode() & 0x7fffffff) % AVATAR_COLORS.length];
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(getResources().getColor(colorRes, getTheme()));
        avatarView.setBackground(background);
    }
}
