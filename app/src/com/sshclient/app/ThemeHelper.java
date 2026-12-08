package com.sshclient.app;

import android.app.UiModeManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;

/**
 * 亮色 / 暗色主题偏好的读写与应用。
 * 应用内偏好优先；未设置时跟随系统。
 */
public final class ThemeHelper {

    private static final String PREFS = "ssh_theme";
    private static final String KEY_MODE = "mode";

    private ThemeHelper() {
    }

    /** 返回 system / light / dark。 */
    public static String getMode(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return prefs.getString(KEY_MODE, "system");
    }

    public static boolean isLight(Context context) {
        String mode = getMode(context);
        if ("light".equals(mode)) {
            return true;
        }
        if ("dark".equals(mode)) {
            return false;
        }
        // 跟随系统时，按当前系统夜间模式判断
        return (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
    }

    public static void setMode(Context context, String mode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MODE, mode)
                .apply();
    }

    /**
     * 让系统把本应用整体切到亮 / 暗模式（Android 12 及以上）。
     * 低版本没有应用级夜间模式接口，只能继续跟随系统。
     */
    public static void apply(Context context) {
        if (Build.VERSION.SDK_INT < 31) {
            return;
        }
        try {
            UiModeManager manager = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
            if (manager == null) {
                return;
            }
            // 只有明确选了亮 / 暗才覆盖系统；system 时保持系统默认，避免额外的自动切换
            String mode = getMode(context);
            if ("light".equals(mode)) {
                manager.setApplicationNightMode(UiModeManager.MODE_NIGHT_NO);
            } else if ("dark".equals(mode)) {
                manager.setApplicationNightMode(UiModeManager.MODE_NIGHT_YES);
            }
        } catch (Throwable ignored) {
            // 个别 ROM 不支持该接口时保持系统默认
        }
    }
}
