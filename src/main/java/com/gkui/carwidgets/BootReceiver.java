package com.gkui.carwidgets;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * 开机：重置探测窗口，渲染缓存，并安排第一次主动探测。
 *
 * 车机的 ConnectivityManager.isConnected() 在移动数据建立过程中会误报，
 * CONNECTIVITY_CHANGE 也可能在真正通网前就到达。因此不再依赖网络广播，
 * 改为开机后一小段时间内用真实天气请求主动探测，成功即停。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent intent) {
        Prefs.put(c, Prefs.K_BOOT_TIME, SystemClock.elapsedRealtime());
        Prefs.put(c, Prefs.K_BOOT_SYNCED, false);
        Prefs.put(c, Prefs.K_LAST_ATTEMPT, -1L);
        WidgetRenderer.refreshAll(c);
        UpdateService.startProbe(c);
    }
}
