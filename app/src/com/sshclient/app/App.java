package com.sshclient.app;

import android.app.Application;

/**
 * 应用入口：启动时应用用户选择的亮 / 暗主题。
 */
public class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        ThemeHelper.apply(this);
    }
}
