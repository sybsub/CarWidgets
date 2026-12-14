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
 * 刷新规则全部由用户设置的 minTime / minDistance / maxRefresh 控制：
 *  1. 闸门：距上次刷新不足 minTime 时，除手动外一律跳过，连位置都不取；
 *  2. 闸门通过后取一次位置做位移判断，小于 minDistance 不刷新，等下个 minTime 再判断；
 *  3. 位移达标 或 距上次刷新已达 minTime + maxRefresh → 立即完整刷新；
 *  4. 手动触发（点卡片 / 设置页）无条件跳过闸门与阈值。
 *
 * 唯一例外：开机后一小段"联网探测窗口"。车机的 isConnected() 在移动数据建立中
 * 会误报、CONNECTIVITY_CHANGE 也可能提前到达，所以窗口内不信任这些信号，
 * 而是每 PROBE_INTERVAL 用真实天气请求探测；一旦成功立即结束窗口，
 * 之后完全回到上面三个条件。窗口超时仍未成功也结束，避免无限探测。
 * 探测失败绝不推进闸门时钟，避免留下"假刷新"把下次机会推迟 minTime。
 * 没有亮屏刷新，也没有日常网络跃迁刷新。
 * 任何一步失败都会写入明确状态并刷新卡片，绝不让卡片停在"获取中"。
 */
public class UpdateService extends IntentService {

    static final String ACTION_TICK = "com.gkui.carwidgets.TICK";
    static final String ACTION_FORCE = "com.gkui.carwidgets.FORCE";

    /** 开机联网探测窗口上限：超过后回归三条件，避免无限轮询 */
    private static final long PROBE_WINDOW_MS = 4 * 60L * 1000L;
    /** 探测间隔 */
    private static final long PROBE_INTERVAL_MS = 15 * 1000L;
    /** 首次开机延迟：给桌面/系统一点稳定时间，不抢开机瞬间 */
    private static final long PROBE_FIRST_DELAY_MS = 3 * 1000L;
    /** 探测期间单次网络/定位/地名超时，避免一轮探测拖过间隔 */
    private static final int PROBE_IO_TIMEOUT_MS = 2500;
    private static final long PROBE_LOC_TIMEOUT_MS = 3000L;

    public UpdateService() {
        super("carwidgets-update");
    }

    /** 开机/重启后安排首次探测 */
    static void startProbe(Context c) {
        scheduleNext(c, PROBE_FIRST_DELAY_MS);
    }

    /**
     * 是否处于开机联网探测窗口。
     * 用 elapsedRealtime 归零惰性识别重启，覆盖 BOOT_COMPLETED 未送达的情形
     * （车机/模拟器上应用处于 stopped 状态时收不到开机广播）。
     */
    private static boolean inProbeWindow(Context c) {
        long boot = Prefs.getLong(c, Prefs.K_BOOT_TIME, -1L);
        long now = SystemClock.elapsedRealtime();
        // boot == -2：本次开机已放弃探测（窗口超时），只等下次开机重置
        if (boot == -2L) return false;
        if (boot < 0L || boot > now) {
            // 从未记录过，或 elapsedRealtime 归零说明重启过：开一个新窗口
            Prefs.put(c, Prefs.K_BOOT_TIME, now);
            Prefs.put(c, Prefs.K_BOOT_SYNCED, false);
            Prefs.put(c, Prefs.K_LAST_ATTEMPT, -1L);
            boot = now;
        }
        if (Prefs.getBool(c, Prefs.K_BOOT_SYNCED, false)) return false;
        if (now - boot < PROBE_WINDOW_MS) return true;

        // 窗口超时仍未成功（只处理一次）：清掉闸门时钟，确保日后 isConnected
        // 恢复 true 时正常逻辑第一次检查就立即刷新，不被探测期的陈旧时间挡住
        Prefs.put(c, Prefs.K_BOOT_TIME, -2L);
        Prefs.put(c, Prefs.K_LAST_REFRESH, -1L);
        return false;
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

        // 开机联网探测窗口：不信任 isConnected，直接用真实天气请求探测。
        // 探测完全自包含（含成功后的闸门/地名/渲染），返回到下次检查的间隔。
        if (!force && inProbeWindow(this)) return probeAttempt();

        // 熄屏不唤醒定位/联网，改为在最长间隔时再检查；亮屏已不再触发刷新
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

        // 闸门：距上次刷新不足 minTime，非手动一律跳过，连位置都不取
        if (!force && elapsed < minMs) return Math.max(1000L, minMs - elapsed);

        // 闸门通过：取一次位置，用于位移判断（若触发刷新则复用它）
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
        boolean weatherOk = false;
        try {
            WeatherClient.Weather w = WeatherClient.fetch(fix.lat, fix.lon);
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
            weatherOk = true;
        } catch (Exception e) {
            // 请求失败：保留上次缓存
        }

        // 定位坐标先落盘，失败也保留，下次可省掉一次定位
        Prefs.put(this, Prefs.K_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_LON + "_s", String.valueOf(fix.lon));
        Prefs.put(this, Prefs.K_LOC_TIME, fix.time);
        Prefs.put(this, Prefs.K_APPROX, fix.approximate);

        if (!weatherOk) {
            setState(hasCache ? Prefs.STATUS_STALE : Prefs.STATUS_NET_ERROR);
            Prefs.put(this, Prefs.K_LAST_REFRESH, now);
            Prefs.put(this, Prefs.K_REFRESH_LAT + "_s", String.valueOf(fix.lat));
            Prefs.put(this, Prefs.K_REFRESH_LON + "_s", String.valueOf(fix.lon));
            WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
            return minMs;
        }

        // IP 兜底位置标记为粗略；设备自身定位为实时
        setState(fix.approximate ? Prefs.STATUS_STALE : Prefs.STATUS_OK);
        // 任何一次真正同步成功（含手动）都结束开机探测窗口，避免多跑一轮探测
        Prefs.put(this, Prefs.K_BOOT_SYNCED, true);

        // 更新闸门时钟与位移基准：拿到位置就算刷新过一次（天气失败亦然，避免反复重试）
        Prefs.put(this, Prefs.K_LAST_REFRESH, now);
        Prefs.put(this, Prefs.K_REFRESH_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_REFRESH_LON + "_s", String.valueOf(fix.lon));

        resolveAndStoreCity(fix, 4500, minKm);

        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
        return minMs;
    }

    /**
     * 开机探测窗口内的一次尝试（完全自包含）。
     * 成功：写缓存 + 闸门 + 地名、结束窗口，返回 minMs 回归正常节奏；
     * 失败：写明确状态、不推进闸门，返回 PROBE_INTERVAL 继续探测。
     */
    private long probeAttempt() {
        // 节流：多次触发（闹钟 + 小组件 onUpdate）至少间隔 PROBE_INTERVAL
        long now = SystemClock.elapsedRealtime();
        long last = Prefs.getLong(this, Prefs.K_LAST_ATTEMPT, -1L);
        if (last >= 0L && now - last < PROBE_INTERVAL_MS - 1000L) {
            return Math.max(1000L, PROBE_INTERVAL_MS - (now - last));
        }
        Prefs.put(this, Prefs.K_LAST_ATTEMPT, now);

        boolean manual = Prefs.getBool(this, Prefs.K_MANUAL_MODE, false);
        Locator.Fix fix = manual ? manualFix() : Locator.current(this, PROBE_LOC_TIMEOUT_MS);
        if (fix == null) {
            setState(Prefs.STATUS_NO_LOCATION);
            WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
            return PROBE_INTERVAL_MS;
        }

        try {
            WeatherClient.Weather w = WeatherClient.fetch(fix.lat, fix.lon,
                    PROBE_IO_TIMEOUT_MS, PROBE_IO_TIMEOUT_MS);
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
        } catch (Exception e) {
            // 真正还没联网：保留缓存，写明确状态，绝不推进闸门时钟
            boolean hasCache = !Float.isNaN(Prefs.getFloat(this, Prefs.K_TEMP, Float.NaN));
            setState(hasCache ? Prefs.STATUS_STALE : Prefs.STATUS_NET_ERROR);
            WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
            return PROBE_INTERVAL_MS;
        }

        // 探测成功：落盘位置，结束窗口，收尾与正常刷新一致
        Prefs.put(this, Prefs.K_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_LON + "_s", String.valueOf(fix.lon));
        Prefs.put(this, Prefs.K_LOC_TIME, fix.time);
        Prefs.put(this, Prefs.K_APPROX, fix.approximate);
        Prefs.put(this, Prefs.K_BOOT_SYNCED, true);
        setState(fix.approximate ? Prefs.STATUS_STALE : Prefs.STATUS_OK);

        Prefs.put(this, Prefs.K_LAST_REFRESH, SystemClock.elapsedRealtime());
        Prefs.put(this, Prefs.K_REFRESH_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_REFRESH_LON + "_s", String.valueOf(fix.lon));
        float minKm = clampFloat(Prefs.getFloat(this, Prefs.K_MIN_DIST_KM, Prefs.DEF_MIN_DIST_KM),
                Prefs.RANGE_MIN_DIST_LO, Prefs.RANGE_MIN_DIST_HI);
        resolveAndStoreCity(fix, PROBE_IO_TIMEOUT_MS, minKm);
        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
        return minTimeMs(this);
    }

    /**
     * 城市名落盘：手动模式用用户指定地名；真实坐标按经纬度反查；仅 IP 兜底才用 IP 地名。
     * 探测期用短超时，正常刷新用默认超时。
     */
    private void resolveAndStoreCity(Locator.Fix fix, int placeTimeoutMs, float minKm) {
        boolean manual = Prefs.getBool(this, Prefs.K_MANUAL_MODE, false);
        double oldLat = doublePref(Prefs.K_LAT, fix.lat);
        double oldLon = doublePref(Prefs.K_LON, fix.lon);
        String city = Prefs.getString(this, Prefs.K_CITY, "");
        final int CITY_SCHEMA = 2;
        int oldSchema = Prefs.getInt(this, Prefs.K_CITY_SCHEMA, 0);
        boolean schemaUpgraded = oldSchema < CITY_SCHEMA;
        boolean needResolve = city.length() == 0
                || distanceKm(oldLat, oldLon, fix.lat, fix.lon) >= minKm
                || schemaUpgraded;
        if (manual) {
            String mc = Prefs.getString(this, Prefs.K_MANUAL_CITY, "");
            if (mc != null && mc.length() > 0) {
                Prefs.put(this, Prefs.K_CITY, mc);
            } else if (needResolve) {
                String resolved = Locator.placeName(fix.lat, fix.lon, placeTimeoutMs);
                if (isEmpty(resolved)) resolved = resolveCity(fix.lat, fix.lon);
                if (!isEmpty(resolved)) Prefs.put(this, Prefs.K_CITY, resolved);
            }
        } else if (fix.approximate) {
            if (!isEmpty(fix.city)) Prefs.put(this, Prefs.K_CITY, Locator.toSimple(fix.city));
            else if (needResolve) {
                String r = Locator.ipLabel();
                if (!isEmpty(r)) Prefs.put(this, Prefs.K_CITY, Locator.toSimple(r));
            }
        } else if (needResolve) {
            String resolved = Locator.placeName(fix.lat, fix.lon, placeTimeoutMs);
            if (isEmpty(resolved)) resolved = resolveCity(fix.lat, fix.lon);
            if (!isEmpty(resolved)) Prefs.put(this, Prefs.K_CITY, resolved);
        }
        Prefs.put(this, Prefs.K_CITY_SCHEMA, CITY_SCHEMA);
    }

    private static boolean isEmpty(String s) {
        return s == null || s.length() == 0;
    }

    /** 从手动设置读取经纬度，构造一个非粗略的 Fix */
    private Locator.Fix manualFix() {
        String la = Prefs.getString(this, Prefs.K_MANUAL_LAT_S, null);
        String lo = Prefs.getString(this, Prefs.K_MANUAL_LON_S, null);
        if (la == null || lo == null) return Locator.current(this);
        try {
            Locator.Fix f = new Locator.Fix();
            f.lat = Double.parseDouble(la);
            f.lon = Double.parseDouble(lo);
            f.time = System.currentTimeMillis();
            f.approximate = false;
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
