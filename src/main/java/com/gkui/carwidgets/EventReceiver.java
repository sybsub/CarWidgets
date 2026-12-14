package com.gkui.carwidgets;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 日期时间变化：日历卡立即重算。
 *
 * 天气刷新不再监听网络变化或亮屏：车机上 isConnected()/CONNECTIVITY_CHANGE
 * 会在移动数据真正建立前误报。开机首次同步改由 UpdateService 的限时主动探测完成。
 */
public class EventReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String a = intent.getAction();
        if (Intent.ACTION_DATE_CHANGED.equals(a)
                || Intent.ACTION_TIME_CHANGED.equals(a)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(a)) {
            WidgetRenderer.refresh(c, CalendarWidgetProvider.class);
        }
    }
}
