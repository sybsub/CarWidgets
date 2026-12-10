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
 * 任何一步失败都会写入明确状态并刷新卡片，绝不让卡片停在"获取中"。
 */
public class UpdateService extends IntentService {

    static final String ACTION_TICK = "com.gkui.carwidgets.TICK";
    static final String ACTION_NETWORK = "com.gkui.carwidgets.NETWORK";
    static final String ACTION_SCREEN = "com.gkui.carwidgets.SCREEN";
    static final String ACTION_FORCE = "com.gkui.carwidgets.FORCE";

    public UpdateService() {
        super("carwidgets-update");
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

        // 亮屏先重算日历；天气卡一律先用缓存渲染，避免等待期空白/获取中
        if (ACTION_SCREEN.equals(action)) {
            WidgetRenderer.refresh(this, CalendarWidgetProvider.class);
        }
        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);

        // 熄屏不唤醒定位/联网，改为在最长间隔时再检查；亮屏会立刻补一次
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

        if (!weatherOk) {
            setState(hasCache ? Prefs.STATUS_STALE : Prefs.STATUS_NET_ERROR);
        } else {
            // IP 兜底位置标记为粗略；设备自身定位为实时
            setState(fix.approximate ? Prefs.STATUS_STALE : Prefs.STATUS_OK);
        }

        double oldLat = doublePref(Prefs.K_LAT, fix.lat);
        double oldLon = doublePref(Prefs.K_LON, fix.lon);
        Prefs.put(this, Prefs.K_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_LON + "_s", String.valueOf(fix.lon));
        Prefs.put(this, Prefs.K_LOC_TIME, fix.time);
        Prefs.put(this, Prefs.K_APPROX, fix.approximate);

        // 更新闸门时钟与位移基准：拿到位置就算刷新过一次（天气失败亦然，避免反复重试）
        Prefs.put(this, Prefs.K_LAST_REFRESH, now);
        Prefs.put(this, Prefs.K_REFRESH_LAT + "_s", String.valueOf(fix.lat));
        Prefs.put(this, Prefs.K_REFRESH_LON + "_s", String.valueOf(fix.lon));

        // 城市名：手动模式用用户指定地名；真实坐标按经纬度反查；只有 IP 兜底才用 IP 地名
        String city = Prefs.getString(this, Prefs.K_CITY, "");
        // 版本号升级后强制重算一次：清掉早期版本遗留的繁体/坐标字符串脏缓存
        final int CITY_SCHEMA = 2;
        int oldSchema = Prefs.getInt(this, Prefs.K_CITY_SCHEMA, 0);
        boolean schemaUpgraded = oldSchema < CITY_SCHEMA;
        boolean needResolve = TextUtils.isEmpty(city)
                || distanceKm(oldLat, oldLon, fix.lat, fix.lon) >= minKm
                || schemaUpgraded;
        if (manual) {
            String mc = Prefs.getString(this, Prefs.K_MANUAL_CITY, "");
            if (!TextUtils.isEmpty(mc)) {
                Prefs.put(this, Prefs.K_CITY, mc);
            } else if (needResolve) {
                // 手动输入的是纯坐标、没有地名：按坐标反查真实区级地名
                String resolved = Locator.placeName(fix.lat, fix.lon);
                if (TextUtils.isEmpty(resolved)) resolved = resolveCity(fix.lat, fix.lon);
                if (!TextUtils.isEmpty(resolved)) Prefs.put(this, Prefs.K_CITY, resolved);
            }
        } else if (fix.approximate) {
            // 仅 IP 兜底时地名才取自 IP（此时本就粗略）
            if (!TextUtils.isEmpty(fix.city)) Prefs.put(this, Prefs.K_CITY, Locator.toSimple(fix.city));
            else if (needResolve) {
                String r = Locator.ipLabel();
                if (!TextUtils.isEmpty(r)) Prefs.put(this, Prefs.K_CITY, Locator.toSimple(r));
            }
        } else if (needResolve) {
            // 真实定位：按坐标反查到区级；反查失败保留上次的真实地名，绝不用 IP 地名覆盖
            String resolved = Locator.placeName(fix.lat, fix.lon);
            if (TextUtils.isEmpty(resolved)) resolved = resolveCity(fix.lat, fix.lon);
            if (!TextUtils.isEmpty(resolved)) Prefs.put(this, Prefs.K_CITY, resolved);
        }
        Prefs.put(this, Prefs.K_CITY_SCHEMA, CITY_SCHEMA);

        WidgetRenderer.refresh(this, WeatherWidgetProvider.class);
        return minMs;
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
