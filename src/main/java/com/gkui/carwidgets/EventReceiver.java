package com.gkui.carwidgets;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

/**
 * 亮屏 / 网络跃迁 / 日期时间变化：只发意图或刷新，不做耗时操作。
 * 网络只在"无网→有网"跃迁时触发一次刷新，避免网络抖动反复唤醒。
 */
public class EventReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String a = intent.getAction();

        if (Intent.ACTION_SCREEN_ON.equals(a)) {
            WidgetRenderer.refreshAll(c);
            c.startService(new Intent(c, UpdateService.class).setAction(UpdateService.ACTION_SCREEN));
        } else if (ConnectivityManager.CONNECTIVITY_ACTION.equals(a)) {
            boolean online = UpdateService.isOnline(c);
            boolean prev = Prefs.getBool(c, Prefs.K_NET_OK, false);
            if (online && !prev) {
                // 无网→有网：补更一次
                c.startService(new Intent(c, UpdateService.class).setAction(UpdateService.ACTION_NETWORK));
            }
            if (online != prev) Prefs.put(c, Prefs.K_NET_OK, online);
        } else if (Intent.ACTION_DATE_CHANGED.equals(a)
                || Intent.ACTION_TIME_CHANGED.equals(a)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(a)) {
            // 系统校时/日期变化：日历卡立即重算（公历日期照常显示逻辑在渲染层）
            WidgetRenderer.refresh(c, CalendarWidgetProvider.class);
        }
    }
}
