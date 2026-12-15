package com.gkui.carwidgets;

import android.app.AlarmManager;
import android.app.IntentService;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.location.Geocoder;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;

import java.util.List;
import java.util.Locale;

/**
 * 短命服务：一次唤醒 = 一次完整刷新（定位 + 天气），无常驻。
 *
 * 开机只做一次"缓存探测"：等待用户设定的秒数（给移动数据/GPS 就绪时间），
 * 到点后直接用已缓存的 GPS 经纬度查一次天气并刷新，无论成功失败都结束探测，
 * 之后完全回到下面三个条件。探测期间不重新定位、不做 IP 兜底，位置不会跳。
 *
 * 后续刷新规则全部由用户设置的 minTime / minDistance / maxRefresh 控制：
 *  1. 闸门：距上次刷新不足 minTime 时，除手动外一律跳过，连位置都不取；
 *  2. 闸门通过后取一次 GPS 定位做位移判断，小于 minDistance 不刷新；
 *  3. 位移达标 或 距上次刷新已达 minTime + maxRefresh → 立即完整刷新；
 *  4. 手动触发（点卡片 / 设置页）无条件跳过闸门与阈值。
 *
 * 开机探测的"只做一次"用 elapsedRealtime 归零惰性识别重启（覆盖 BOOT_COMPLETED
 * 未送达的情形），并用 K_BOOT_PROBED 标记本次开机已探测过，避免重复。
 * 熄屏不唤醒定位/联网；探测失败不推进闸门时钟，避免留下"假刷新"把下次推迟。
 * 任何一步失败都会写入明确状态并刷新卡片，绝不让卡片停在"获取中"。
 */
public class UpdateService extends IntentService {

    static final String ACTION_TICK = "com.gkui.carwidgets.TICK";
    static final String ACTION_FORCE = "com.gkui.carwidgets.FORCE";

    /** 探测期单次定位/天气超时，避免一轮拖太久 */
    private static final int PROBE_IO_TIMEOUT_MS = 2500;
    private static final long PROBE_LOC_TIMEOUT_MS = 3000L;

    public UpdateService() {
        super("carwidgets-update");
    }

    /** 开机/重启后安排首次缓存探测：等待用户设定的秒数 */
    static void startProbe(Context c) {
        scheduleNext(c, probeWaitMs(c));
    }

    /**
     * 是否仍处于本次开机、尚未执行缓存探测。
     * 用 elapsedRealtime 归零惰性识别重启，覆盖 BOOT_COMPLETED 未送达的情形。
     */
    private static boolean needProbe(Context c) {
        long boot = Prefs.getLong(c, Prefs.K_BOOT_TIME, -1L);
        long now = SystemClock.elapsedRealtime();
        if (boot < 0L || boot > now) {
            // 从未记录过，或 elapsedRealtime 归零说明重启过：开一个新标记
            Prefs.put(c, Prefs.K_BOOT_TIME, now);
            Prefs.put(c, Prefs.K_BOOT_PROBED, false);
            boot = now;
        }
        return !Prefs.getBool(c, Prefs.K_BOOT_PROBED, false);
    }

    @Override
    protected void onHandleIntent(Intent intent) {
        try {
            long delay = handle(intent);
            scheduleNext(this, delay);
        } catch (Throwable t) {
            // 任何异常都不能让检查链断掉，按最短间隔重排
            scheduleNext(this, minTimeMs(this));
        }
    }

    /** 返回本次处理之后，距离下一次检查的毫秒数 */
    private long handle(Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        boolean force = ACTION_FORCE.equals(action);

        int minMin = clampInt(Prefs.getInt(this, Prefs.K_MIN_TIME_MIN, Prefs.DEF_MIN_TIME_MIN),
                Prefs.RANGE_MIN_TIME_LO, Prefs.RANGE_MIN_TIME_HI);
        int maxMin = clampInt(Prefs.getInt(this, Prefs.K_MAX_REFRESH_MIN, Prefs.DEF_MAX_REFRESH_MIN),
                Prefs.RANGE_MAX_REFRESH_LO, Prefs.RANGE_MAX_REFRESH_HI);
        float minKm = clampFloat(Prefs.getFloat(this, Prefs.K_MIN_DIST_KM, Prefs.DEF_MIN_DIST_KM),
                Prefs.RANGE_MIN_DIST_LO, Prefs.RANGE_MIN_DIST_HI);
        long minMs = minMin * 60L * 1000L;
        long maxMs = maxMin * 60L * 1000L;

        // 天气卡一律先用缓存渲染，避免等待期空白/获取中
        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);

        // 手动强制刷新视为已完成本次开机探测，避免稍后又跑一轮缓存探测
        if (force) Prefs.put(this, Prefs.K_BOOT_PROBED, true);

        // 开机缓存探测：等待设定秒数 -> 用缓存坐标刷新一次 -> 结束，回到条件逻辑
        if (!force && needProbe(this)) return probeTick();

        // 熄屏不唤醒定位/联网，改为在最长间隔时再检查
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (!force && pm != null && !pm.isScreenOn()) return maxMs;

        if (!isOnline(this)) {
            setState(Prefs.STATUS_STALE);
            WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
            return minMs;
        }

        // 用 elapsedRealtime 计间隔，不受系统校时/RTC 异常影响；重启后重新计时
        long now = SystemClock.elapsedRealtime();
        long last = Prefs.getLong(this, Prefs.K_LAST_REFRESH, -1L);
        long elapsed = (last < 0L || last > now) ? Long.MAX_VALUE : now - last;

        // 闸门：距上次刷新不足 minTime 时，非手动一律跳过，连位置都不取
        if (!force && elapsed < minMs) return Math.max(1000L, minMs - elapsed);

        // 闸门通过：取一次 GPS 定位，用于位移判断（若触发刷新则复用它）
        boolean manual = Prefs.getBool(this, Prefs.K_MANUAL_MODE, false);
        Locator.Fix fix = manual ? manualFix() : Locator.current(this);
        if (fix == null) {
            setState(Prefs.STATUS_NO_LOCATION);
            WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
            return minMs;
        }

        if (!force) {
            // 最长间隔 minTime + maxRefresh 到点：无条件刷新
            boolean timeUp = elapsed >= minMs + maxMs;
            if (!timeUp) {
                double baseLat = doublePref(Prefs.K_REFRESH_LAT, fix.lat);
                double baseLon = doublePref(Prefs.K_REFRESH_LON, fix.lon);
                if (distanceKm(baseLat, baseLon, fix.lat, fix.lon) < minKm) {
                    // 位移不足：不刷新，等下个 minTime 再取位置判断
                    return minMs;
                }
            }
        }

        // 开始更新：短暂显示"获取中"
        setState(Prefs.STATUS_LOADING);
        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);

        boolean hasCache = !Float.isNaN(Prefs.getFloat(this, Prefs.K_TEMP, Float.NaN));
        boolean weatherOk = fetchAndStore(fix, 4500);
        storeFix(fix);

        if (!weatherOk) {
            setState(hasCache ? Prefs.STATUS_STALE : Prefs.STATUS_NET_ERROR);
            Prefs.put(this, Prefs.K_LAST_REFRESH, now);
            Prefs.put(this, Prefs.K_REFRESH_LAT + "_s", String.valueOf(fix.lat));
            Prefs.put(this, Prefs.K_REFRESH_LON + "_s", String.valueOf(fix.lon));
            WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
            return minMs;
        }

        // 只认系统 GPS / 手动坐标，同步成功即实时
        setState(Prefs.STATUS_OK);
        Prefs.put(this, Prefs.K_LAST_REFRESH, now);
        Prefs.put(this, Prefs.K_REFRESH_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_REFRESH_LON + "_s", String.valueOf(fix.lon));

        resolveAndStoreCity(fix, 4500, minKm);
        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
        return minMs;
    }

    /**
     * 开机缓存探测的一次节拍：
     *  - 距开机不足等待秒数：返回剩余时间继续等；
     *  - 到点：用缓存 GPS 坐标查一次天气并刷新，标记本次开机已探测，无论成败都返回 minMs。
     */
    private long probeTick() {
        long waitMs = probeWaitMs(this);
        long boot = Prefs.getLong(this, Prefs.K_BOOT_TIME, SystemClock.elapsedRealtime());
        long waited = SystemClock.elapsedRealtime() - boot;
        if (waited < waitMs) return Math.max(1000L, waitMs - waited);

        // 到点：无条件标记为已探测，保证本次开机只执行一次
        Prefs.put(this, Prefs.K_BOOT_PROBED, true);

        boolean manual = Prefs.getBool(this, Prefs.K_MANUAL_MODE, false);
        Locator.Fix fix = manual ? manualFix() : cachedFix();
        // 缓存坐标缺失（首次安装）才退化为一次 GPS 定位，仍不使用 IP
        if (fix == null) fix = Locator.current(this, PROBE_LOC_TIMEOUT_MS);

        if (fix == null) {
            setState(Prefs.STATUS_NO_LOCATION);
            WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
            Prefs.put(this, Prefs.K_LAST_REFRESH, -1L);
            return minTimeMs(this);
        }

        setState(Prefs.STATUS_LOADING);
        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);

        boolean hasCache = !Float.isNaN(Prefs.getFloat(this, Prefs.K_TEMP, Float.NaN));
        boolean weatherOk = fetchAndStore(fix, PROBE_IO_TIMEOUT_MS);
        storeFix(fix);

        float minKm = clampFloat(Prefs.getFloat(this, Prefs.K_MIN_DIST_KM, Prefs.DEF_MIN_DIST_KM),
                Prefs.RANGE_MIN_DIST_LO, Prefs.RANGE_MIN_DIST_HI);

        if (!weatherOk) {
            setState(hasCache ? Prefs.STATUS_STALE : Prefs.STATUS_NET_ERROR);
            // 不推进闸门时钟，让后续条件逻辑能尽快再试
            Prefs.put(this, Prefs.K_LAST_REFRESH, -1L);
            WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
            return minTimeMs(this);
        }

        setState(Prefs.STATUS_OK);
        Prefs.put(this, Prefs.K_LAST_REFRESH, SystemClock.elapsedRealtime());
        Prefs.put(this, Prefs.K_REFRESH_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_REFRESH_LON + "_s", String.valueOf(fix.lon));
        resolveAndStoreCity(fix, PROBE_IO_TIMEOUT_MS, minKm);
        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
        return minTimeMs(this);
    }

    /** 读取缓存的 GPS 经纬度；无缓存返回 null */
    private Locator.Fix cachedFix() {
        String la = Prefs.getString(this, Prefs.K_LAT + "_s", null);
        String lo = Prefs.getString(this, Prefs.K_LON + "_s", null);
        if (la == null || lo == null || la.length() == 0 || lo.length() == 0) return null;
        try {
            Locator.Fix f = new Locator.Fix();
            f.lat = Double.parseDouble(la);
            f.lon = Double.parseDouble(lo);
            f.time = Prefs.getLong(this, Prefs.K_LOC_TIME, System.currentTimeMillis());
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    /** 统一写入天气缓存，返回是否成功 */
    private boolean fetchAndStore(Locator.Fix fix, int timeoutMs) {
        try {
            WeatherClient.Weather w = WeatherClient.fetch(fix.lat, fix.lon, timeoutMs, timeoutMs);
            Prefs.put(this, Prefs.K_TEMP, w.temp);
            Prefs.put(this, Prefs.K_WCODE, w.code);
            Prefs.put(this, Prefs.K_HUMIDITY, w.humidity);
            Prefs.put(this, Prefs.K_FEELS, w.feelsLike);
            Prefs.put(this, Prefs.K_PRECIP, w.precipitation);
            Prefs.put(this, Prefs.K_CLOUD, w.cloudCover);
            Prefs.put(this, Prefs.K_PRESSURE, w.pressureMsl);
            Prefs.put(this, Prefs.K_PRESSURE_SURFACE, w.pressureSurface);
            Prefs.put(this, Prefs.K_WIND_SPEED, w.windSpeed);
            Prefs.put(this, Prefs.K_WIND_DIR, w.windDir);
            Prefs.put(this, Prefs.K_WIND_GUST, w.windGust);
            Prefs.put(this, Prefs.K_RADIATION, w.radiation);
            Prefs.put(this, Prefs.K_RADIATION_DIRECT, w.radiationDirect);
            Prefs.put(this, Prefs.K_RADIATION_DIFFUSE, w.radiationDiffuse);
            Prefs.put(this, Prefs.K_IS_DAY, w.isDay);
            Prefs.put(this, Prefs.K_WEATHER_TIME, System.currentTimeMillis());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 坐标落盘 */
    private void storeFix(Locator.Fix fix) {
        Prefs.put(this, Prefs.K_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_LON + "_s", String.valueOf(fix.lon));
        Prefs.put(this, Prefs.K_LOC_TIME, fix.time);
    }

    /** 城市名落盘：手动模式用用户指定地名；真实坐标按经纬度反查 */
    private void resolveAndStoreCity(Locator.Fix fix, int placeTimeoutMs, float minKm) {
        boolean manual = Prefs.getBool(this, Prefs.K_MANUAL_MODE, false);
        // 位移基准必须是"上次反查地名时的坐标"，不能用 K_LAT_s —— 它在调用本方法前
        // 已被 storeFix() 覆盖成当前坐标，旧代码据此算位移永远是 0，城市名再也不更新。
        double oldLat = doublePref(Prefs.K_CITY_LAT, Double.NaN);
        double oldLon = doublePref(Prefs.K_CITY_LON, Double.NaN);
        String city = Prefs.getString(this, Prefs.K_CITY, "");
        final int CITY_SCHEMA = 2;
        int oldSchema = Prefs.getInt(this, Prefs.K_CITY_SCHEMA, 0);
        boolean schemaUpgraded = oldSchema < CITY_SCHEMA;
        boolean noBase = Double.isNaN(oldLat) || Double.isNaN(oldLon);
        boolean needResolve = city.length() == 0
                || noBase
                || distanceKm(oldLat, oldLon, fix.lat, fix.lon) >= minKm
                || schemaUpgraded;
        if (!needResolve) return;
        String resolved = null;
        if (manual) {
            String mc = Prefs.getString(this, Prefs.K_MANUAL_CITY, "");
            if (mc != null && mc.length() > 0) resolved = mc;
        }
        if (isEmpty(resolved)) {
            resolved = Locator.placeName(fix.lat, fix.lon, placeTimeoutMs);
            if (isEmpty(resolved)) resolved = resolveCity(fix.lat, fix.lon);
        }
        // 反查成功才更新地名和基准；反查失败保留旧值，下次位移达标可再试
        if (!isEmpty(resolved)) {
            Prefs.put(this, Prefs.K_CITY, resolved);
            Prefs.put(this, Prefs.K_CITY_LAT + "_s", String.valueOf(fix.lat));
            Prefs.put(this, Prefs.K_CITY_LON + "_s", String.valueOf(fix.lon));
        }
        Prefs.put(this, Prefs.K_CITY_SCHEMA, CITY_SCHEMA);
    }

    private static boolean isEmpty(String s) {
        return s == null || s.length() == 0;
    }

    /** 从手动设置读取经纬度，构造一个 Fix */
    private Locator.Fix manualFix() {
        String la = Prefs.getString(this, Prefs.K_MANUAL_LAT_S, null);
        String lo = Prefs.getString(this, Prefs.K_MANUAL_LON_S, null);
        if (la == null || lo == null) return Locator.current(this);
        try {
            Locator.Fix f = new Locator.Fix();
            f.lat = Double.parseDouble(la);
            f.lon = Double.parseDouble(lo);
            f.time = System.currentTimeMillis();
            return f;
        } catch (Exception e) {
            return Locator.current(this);
        }
    }

    private void setState(String status) {
        Prefs.put(this, Prefs.K_STATUS, status);
    }

    private double doublePref(String key, double defVal) {
        String s = Prefs.getString(this, key + "_s", null);
        if (s == null) return defVal;
        try { return Double.parseDouble(s); } catch (Exception e) { return defVal; }
    }

    /** 球面距离，单位公里 */
    private static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float clampFloat(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    static long minTimeMs(Context c) {
        int min = clampInt(Prefs.getInt(c, Prefs.K_MIN_TIME_MIN, Prefs.DEF_MIN_TIME_MIN),
                Prefs.RANGE_MIN_TIME_LO, Prefs.RANGE_MIN_TIME_HI);
        return min * 60L * 1000L;
    }

    /** 开机后等待的毫秒数 */
    static long probeWaitMs(Context c) {
        int sec = clampInt(Prefs.getInt(c, Prefs.K_PROBE_WAIT_SEC, Prefs.DEF_PROBE_WAIT_SEC),
                Prefs.RANGE_PROBE_WAIT_LO, Prefs.RANGE_PROBE_WAIT_HI);
        return sec * 1000L;
    }

    /** 重排下一次检查：一次性精确闹钟，保证闸门/位移判断按 minTime 对齐 */
    static void scheduleNext(Context c, long delayMs) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(c, UpdateService.class).setAction(ACTION_TICK);
        PendingIntent pi = PendingIntent.getService(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
        am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + Math.max(1000L, delayMs), pi);
    }

    /** 反查到区级：优先"市 · 区/县"，单个则只取最高可用的一级 */
    private String resolveCity(double lat, double lon) {
        try {
            Geocoder g = new Geocoder(this, Locale.CHINA);
            List<android.location.Address> list = g.getFromLocation(lat, lon, 1);
            if (list != null && !list.isEmpty()) {
                android.location.Address a = list.get(0);
                String city = a.getLocality();
                if (TextUtils.isEmpty(city)) city = a.getAdminArea();
                String district = a.getSubLocality();
                if (TextUtils.isEmpty(district)) district = firstNonEmpty(a.getAddressLine(0), a.getAddressLine(1));

                if (!TextUtils.isEmpty(city) && !TextUtils.isEmpty(district)
                        && !city.equals(district) && !city.contains(district)) {
                    return city + " · " + district;
                }
                if (!TextUtils.isEmpty(district)) return district;
                if (!TextUtils.isEmpty(city)) return city;
            }
        } catch (Exception e) {
            // 无网络/无地理编码服务时忽略
        }
        return null;
    }

    private String firstNonEmpty(String a, String b) {
        if (!TextUtils.isEmpty(a)) return a;
        if (!TextUtils.isEmpty(b)) return b;
        return null;
    }

    static boolean isOnline(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        NetworkInfo ni = cm.getActiveNetworkInfo();
        return ni != null && ni.isConnected();
    }
}
