package com.zoryo.quietledger;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机、以及 App 自身被覆盖安装之后，把守夜人重新拉起来。
 *
 * <p>MY_PACKAGE_REPLACED 这条尤其重要：覆盖安装是「监听绑定丢失」最确定的触发点之一
 * ——安装会杀掉进程、解掉绑定，而系统的设置项还留着，于是变成「已授权但收不到」。
 * 收到这条广播就立刻重启，等于把窗口期压到几秒。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        if (!getPrefsOn(context)) return;
        KeeperService.start(context);
        // 顺带立刻求一次重绑，不去等那 30 秒的巡检
        ListenerGuard.ensureBound(context);
    }

    /** 用户在设置里关掉常驻时，开机也不再自动拉起 */
    private boolean getPrefsOn(Context c) {
        try {
            return c.getSharedPreferences("app", Context.MODE_PRIVATE)
                    .getBoolean("keeper", true);
        } catch (Throwable t) {
            return true;
        }
    }
}