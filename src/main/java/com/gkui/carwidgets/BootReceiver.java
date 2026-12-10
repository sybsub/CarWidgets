package com.gkui.carwidgets;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机：先渲染缓存，起一个按 minTime 的首次检查；不主动联网 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent intent) {
        WidgetRenderer.refreshAll(c);
        // 首次检查按用户设置的 minTime 排；之后每次检查结束由 UpdateService 自排下一次
        UpdateService.scheduleNext(c, UpdateService.minTimeMs(c));
    }
}
