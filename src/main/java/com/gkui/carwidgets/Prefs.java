package com.gkui.carwidgets;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 全部状态持久化在 SharedPreferences，写入用 commit() 保证熄火/硬断电前落盘。
 * App 进程被杀后桌面仍保留最后一帧，因此熄火期间卡片继续显示缓存数据。
 */
final class Prefs {
    private static final String NAME = "carwidgets";

    static final String K_CITY = "city";
    /** 城市名格式版本：升级后强制重新反查，清掉旧版繁体/坐标字符串缓存 */
    static final String K_CITY_SCHEMA = "city_schema";
    static final String K_LAT = "lat";
    static final String K_LON = "lon";
    static final String K_LOC_TIME = "loc_time";
    /** 上次反查城市名时的坐标基准（实际存储键带 _s 后缀）。
     *  必须与 K_LAT/K_LON 分开：后者每次刷新都会被 storeFix 覆盖，
     *  拿它做位移判断会永远算出 0，导致城市名再也不更新。 */
    static final String K_CITY_LAT = "city_lat";
    static final String K_CITY_LON = "city_lon";
    static final String K_TEMP = "temp";
    static final String K_WCODE = "wcode";
    static final String K_WEATHER_TIME = "weather_time";
    /** 本次开机的 elapsedRealtime，用于识别重启并触发单次缓存探测 */
    static final String K_BOOT_TIME = "boot_time";
    /** 本次开机的单次缓存探测是否已执行（无论成败），开机后只做一次 */
    static final String K_BOOT_PROBED = "boot_probed";
    /** 开机后等待多少秒再用缓存坐标刷新一次（给网络/GPS 就绪时间） */
    static final String K_PROBE_WAIT_SEC = "probe_wait_sec";
    static final int DEF_PROBE_WAIT_SEC = 60;
    static final int RANGE_PROBE_WAIT_LO = 0;
    static final int RANGE_PROBE_WAIT_HI = 600;

    /* 刷新规则：minTime 闸门 + 位移阈值 + 最长间隔（三者相加） */
    static final String K_MIN_TIME_MIN = "min_time_min";
    static final String K_MIN_DIST_KM = "min_dist_km";
    static final String K_MAX_REFRESH_MIN = "max_refresh_min";
    /** 上次成功刷新（定位+天气）的时刻，闸门与最长间隔都以此为准 */
    static final String K_LAST_REFRESH = "last_refresh";
    /** 上次成功刷新时的坐标，作为位移判断基准（实际存储键带 _s 后缀） */
    static final String K_REFRESH_LAT = "refresh_lat";
    static final String K_REFRESH_LON = "refresh_lon";

    static final int DEF_MIN_TIME_MIN = 2;
    static final float DEF_MIN_DIST_KM = 2f;
    static final int DEF_MAX_REFRESH_MIN = 15;
    static final int RANGE_MIN_TIME_LO = 1;
    static final int RANGE_MIN_TIME_HI = 30;
    static final float RANGE_MIN_DIST_LO = 0.5f;
    static final float RANGE_MIN_DIST_HI = 5f;
    static final int RANGE_MAX_REFRESH_LO = 15;
    static final int RANGE_MAX_REFRESH_HI = 120;
    /** 天气卡状态：loading / ok / no_location / net_error / stale */
    static final String K_STATUS = "status";
    static final String STATUS_LOADING = "loading";
    static final String STATUS_OK = "ok";
    static final String STATUS_STALE = "stale";
    static final String STATUS_NO_LOCATION = "no_location";
    static final String STATUS_NET_ERROR = "net_error";
    /* 手动指定位置：车机系统定位/坐标反查不可靠时的最终兜底 */
    static final String K_MANUAL_MODE = "manual_mode";
    static final String K_MANUAL_LAT_S = "manual_lat_s";
    static final String K_MANUAL_LON_S = "manual_lon_s";
    static final String K_MANUAL_CITY = "manual_city";

    /* 详细气象数据 */
    static final String K_HUMIDITY = "humidity";
    static final String K_FEELS = "feels";
    static final String K_PRECIP = "precip";
    static final String K_CLOUD = "cloud";
    static final String K_PRESSURE = "pressure";
    static final String K_PRESSURE_SURFACE = "pressure_surface";
    static final String K_WIND_SPEED = "wind_speed";
    static final String K_WIND_DIR = "wind_dir";
    static final String K_WIND_GUST = "wind_gust";
    static final String K_RADIATION = "radiation";
    static final String K_RADIATION_DIRECT = "radiation_direct";
    static final String K_RADIATION_DIFFUSE = "radiation_diffuse";
    static final String K_IS_DAY = "is_day";

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static String getString(Context c, String key, String def) {
        try { return sp(c).getString(key, def); } catch (Exception e) { return def; }
    }

    static long getLong(Context c, String key, long def) {
        try { return sp(c).getLong(key, def); } catch (Exception e) { return def; }
    }

    static float getFloat(Context c, String key, float def) {
        try { return sp(c).getFloat(key, def); } catch (Exception e) { return def; }
    }

    static int getInt(Context c, String key, int def) {
        try { return sp(c).getInt(key, def); } catch (Exception e) { return def; }
    }

    static boolean getBool(Context c, String key, boolean def) {
        try { return sp(c).getBoolean(key, def); } catch (Exception e) { return def; }
    }

    /** 同步提交，确保数据落盘 */
    static void put(Context c, String key, Object value) {
        SharedPreferences.Editor e = sp(c).edit();
        if (value instanceof String) e.putString(key, (String) value);
        else if (value instanceof Long) e.putLong(key, (Long) value);
        else if (value instanceof Integer) e.putInt(key, (Integer) value);
        else if (value instanceof Float) e.putFloat(key, (Float) value);
        else if (value instanceof Boolean) e.putBoolean(key, (Boolean) value);
        e.commit();
    }
}
