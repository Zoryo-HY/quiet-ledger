package com.zoryo.quietledger;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

/**
 * 所有页面的底座：统一深浅色、状态栏、任务预览遮挡。
 *
 * 没有 AppCompat，所以没有现成的日夜切换。这里用「换配置再换 Context」的老办法：
 * attachBaseContext 时把 uiMode 强行改成需要的值，values-night 里的资源就会按它生效。
 * 固定浅色 / 固定深色 / 跟随系统，都走这一条路。
 */
public abstract class BaseActivity extends Activity {

    public static final int THEME_FOLLOW = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;

    @Override
    protected void attachBaseContext(Context base) {
        int mode = base.getSharedPreferences("app", MODE_PRIVATE).getInt("theme", THEME_FOLLOW);
        if (mode == THEME_FOLLOW) {
            super.attachBaseContext(base);
            return;
        }
        Configuration c = new Configuration(base.getResources().getConfiguration());
        int night = (c.uiMode & Configuration.UI_MODE_NIGHT_MASK);
        int want = mode == THEME_DARK
                ? Configuration.UI_MODE_NIGHT_YES
                : Configuration.UI_MODE_NIGHT_NO;
        if (night != want) {
            c.uiMode = (c.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | want;
        }
        super.attachBaseContext(base.createConfigurationContext(c));
    }

    protected boolean night() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applyBars();
        applySecure();
    }

    /** 从设置页切了外观回来，这里要跟着重建，否则这一页还是旧配色 */
    private int lastMode = -1;

    @Override
    protected void onResume() {
        super.onResume();
        int mode = getSharedPreferences("app", MODE_PRIVATE).getInt("theme", THEME_FOLLOW);
        if (lastMode != -1 && lastMode != mode) {
            recreate();
            return;
        }
        lastMode = mode;
    }

    /** 状态栏和导航栏跟着纸色走，浅色时把图标压暗，深色时点亮 */
    protected void applyBars() {
        int flags = 0;
        if (!night()) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
        getWindow().setStatusBarColor(getColor(R.color.bg));
        getWindow().setNavigationBarColor(getColor(R.color.bg));
    }

    /**
     * 1.6.1 起暂时开放截屏与任务预览，方便截图反馈问题。
     * 改回 false 即恢复原来的「遮挡」行为（会重新读 secure 偏好）。
     */
    private static final boolean ALLOW_SCREENSHOT = true;

    protected void applySecure() {
        if (ALLOW_SCREENSHOT) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
            return;
        }
        SharedPreferences sp = getSharedPreferences("app", MODE_PRIVATE);
        if (sp.getBoolean("secure", true)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    /** 切外观：改偏好后重建界面 */
    protected void setThemeMode(int mode) {
        getSharedPreferences("app", MODE_PRIVATE).edit().putInt("theme", mode).apply();
        recreate();
    }
}