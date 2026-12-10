package com.gkui.carwidgets;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Paint;
import android.view.View;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 只做两件事：读缓存 / 读系统时间，组装 RemoteViews。绝不做网络和定位。 */
final class WidgetRenderer {

    private static final String[] WEEK = {"", "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};
    /** APK 编译年份阈值，早于此或晚于 2040 视为系统时间异常 */
    private static final int BUILD_YEAR = 2026;
    private static final int MAX_YEAR = 2040;

    /** 渲染天气卡：完全来自 SharedPreferences 缓存 */
    static RemoteViews buildWeather(Context c) {
        RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget_weather);

        String city = Locator.toSimple(Prefs.getString(c, Prefs.K_CITY, ""));
        boolean approx = Prefs.getBool(c, Prefs.K_APPROX, false);
        String cityText = city.length() > 0 ? city : c.getString(R.string.place_current);
        if (approx) cityText += " · 粗略";
        rv.setTextViewText(R.id.tv_city, cityText);

        float temp = Prefs.getFloat(c, Prefs.K_TEMP, Float.NaN);
        int code = Prefs.getInt(c, Prefs.K_WCODE, -1);
        long wt = Prefs.getLong(c, Prefs.K_WEATHER_TIME, 0L);
        String status = Prefs.getString(c, Prefs.K_STATUS, "");

        boolean hasData = !Float.isNaN(temp);
        if (hasData) {
            rv.setTextViewText(R.id.tv_temp, String.format(Locale.CHINA, "%.0f", temp));
            rv.setTextViewText(R.id.tv_weather, weatherText(c, code));
            rv.setImageViewResource(R.id.iv_weather_icon, weatherIcon(c, code));

            int humidity = Prefs.getInt(c, Prefs.K_HUMIDITY, -1);
            float feels = Prefs.getFloat(c, Prefs.K_FEELS, Float.NaN);
            float precip = Prefs.getFloat(c, Prefs.K_PRECIP, -1);
            int cloud = Prefs.getInt(c, Prefs.K_CLOUD, -1);
            float pressure = Prefs.getFloat(c, Prefs.K_PRESSURE, -1);
            float pressureS = Prefs.getFloat(c, Prefs.K_PRESSURE_SURFACE, -1);
            float wind = Prefs.getFloat(c, Prefs.K_WIND_SPEED, -1);
            int dir = Prefs.getInt(c, Prefs.K_WIND_DIR, -1);
            float gust = Prefs.getFloat(c, Prefs.K_WIND_GUST, -1);
            float rad = Prefs.getFloat(c, Prefs.K_RADIATION, -1);
            float radD = Prefs.getFloat(c, Prefs.K_RADIATION_DIRECT, -1);
            float radF = Prefs.getFloat(c, Prefs.K_RADIATION_DIFFUSE, -1);
            int isDay = Prefs.getInt(c, Prefs.K_IS_DAY, -1);

            rv.setTextViewText(R.id.tv_daynight, isDay == 1 ? "昼" : (isDay == 0 ? "夜" : ""));
            // 去掉冗长单位（km/h、mm、W）以放大字号，字段含义不变
            rv.setTextViewText(R.id.tv_humidity, humidity >= 0 ? "湿度 " + humidity + "%" : "湿度 --");
            rv.setTextViewText(R.id.tv_feels, !Float.isNaN(feels)
                    ? "体感 " + String.format(Locale.CHINA, "%.0f°", feels) : "体感 --");
            rv.setTextViewText(R.id.tv_precip, precip >= 0
                    ? "降水 " + String.format(Locale.CHINA, "%.1f", precip) : "降水 --");
            rv.setTextViewText(R.id.tv_cloud, cloud >= 0 ? "云量 " + cloud + "%" : "云量 --");
            rv.setTextViewText(R.id.tv_pressure, pressure > 0
                    ? "海压 " + String.format(Locale.CHINA, "%.0f", pressure) : "海压 --");
            rv.setTextViewText(R.id.tv_pressure_surface, pressureS > 0
                    ? "地压 " + String.format(Locale.CHINA, "%.0f", pressureS) : "地压 --");
            // 右列：数值在前、标签在后，配合布局右对齐贴右边框，与左列形成镜像对称
            rv.setTextViewText(R.id.tv_wind, wind >= 0
                    ? String.format(Locale.CHINA, "%.0f", wind) + " 风速" : "-- 风速");
            rv.setTextViewText(R.id.tv_dir, dir >= 0 ? windDir(dir) + " 风向" : "-- 风向");
            rv.setTextViewText(R.id.tv_gust, gust >= 0
                    ? String.format(Locale.CHINA, "%.0f", gust) + " 阵风" : "-- 阵风");
            rv.setTextViewText(R.id.tv_radiation, rad >= 0
                    ? String.format(Locale.CHINA, "%.0f", rad) + " 短波" : "-- 短波");
            rv.setTextViewText(R.id.tv_radiation_direct, radD >= 0
                    ? String.format(Locale.CHINA, "%.0f", radD) + " 直射" : "-- 直射");
            rv.setTextViewText(R.id.tv_radiation_diffuse, radF >= 0
                    ? String.format(Locale.CHINA, "%.0f", radF) + " 散射" : "-- 散射");
        } else {
            rv.setTextViewText(R.id.tv_temp, "--");
            rv.setTextViewText(R.id.tv_weather, "");
            rv.setTextViewText(R.id.tv_daynight, "");
            rv.setImageViewResource(R.id.iv_weather_icon, R.drawable.wx_unknown);
            rv.setTextViewText(R.id.tv_humidity, "湿度 --");
            rv.setTextViewText(R.id.tv_feels, "体感 --");
            rv.setTextViewText(R.id.tv_precip, "降水 --");
            rv.setTextViewText(R.id.tv_cloud, "云量 --");
            rv.setTextViewText(R.id.tv_pressure, "海压 --");
            rv.setTextViewText(R.id.tv_pressure_surface, "地压 --");
            rv.setTextViewText(R.id.tv_wind, "-- 风速");
            rv.setTextViewText(R.id.tv_dir, "-- 风向");
            rv.setTextViewText(R.id.tv_gust, "-- 阵风");
            rv.setTextViewText(R.id.tv_radiation, "-- 短波");
            rv.setTextViewText(R.id.tv_radiation_direct, "-- 直射");
            rv.setTextViewText(R.id.tv_radiation_diffuse, "-- 散射");
        }

        // 底部状态行：明确区分"获取中/网络异常/无法定位/更新于"，绝不只显示获取中
        String stateText;
        if (hasData && wt > 0) {
            String t = new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date(wt));
            stateText = String.format(c.getString(R.string.last_update), t);
            if (Prefs.STATUS_STALE.equals(status)) stateText += " · 未联网";
        } else if (Prefs.STATUS_STALE.equals(status)) {
            stateText = c.getString(R.string.state_stale);
        } else if (Prefs.STATUS_NO_LOCATION.equals(status)) {
            stateText = c.getString(R.string.state_no_location);
        } else if (Prefs.STATUS_NET_ERROR.equals(status)) {
            stateText = c.getString(R.string.state_net_error);
        } else if (Prefs.STATUS_LOADING.equals(status)) {
            stateText = c.getString(R.string.state_loading);
        } else {
            stateText = c.getString(R.string.state_idle);
        }
        rv.setTextViewText(R.id.tv_update, stateText);

        // 点击城市行进入手动设置位置；点击卡片其余区域强制刷新
        Intent cfg = new Intent(c, SettingsActivity.class);
        PendingIntent piCfg = PendingIntent.getActivity(c, 8, cfg, PendingIntent.FLAG_UPDATE_CURRENT);
        rv.setOnClickPendingIntent(R.id.tv_city, piCfg);

        Intent i = new Intent(c, UpdateService.class).setAction(UpdateService.ACTION_FORCE);
        PendingIntent pi = PendingIntent.getService(c, 7, i, PendingIntent.FLAG_UPDATE_CURRENT);
        rv.setOnClickPendingIntent(R.id.weather_root, pi);
        return rv;
    }

    /** 渲染日历卡：读系统时间，离线计算农历 */
    static RemoteViews buildCalendar(Context c) {
        RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget_calendar);

        long now = System.currentTimeMillis();
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        int year = cal.get(Calendar.YEAR);
        int month = cal.get(Calendar.MONTH) + 1;
        int day = cal.get(Calendar.DAY_OF_MONTH);
        int week = cal.get(Calendar.DAY_OF_WEEK);

        boolean synced = year >= BUILD_YEAR && year <= MAX_YEAR;
        if (!synced) {
            // 异常时间：公历日期照常显示，农历区域留空，显示未校准提示
            rv.setTextViewText(R.id.tv_ym, year + "年" + month + "月");
            rv.setTextViewText(R.id.tv_day, String.valueOf(day));
            rv.setTextViewText(R.id.tv_week, week >= 1 && week <= 7 ? WEEK[week] : "");
            rv.setTextViewText(R.id.tv_lunar, "农历 --");
            rv.setTextViewText(R.id.tv_ganzhi, "");
            rv.setTextViewText(R.id.tv_festival, "");
            rv.setViewVisibility(R.id.tv_festival, View.GONE);
            rv.setTextViewText(R.id.tv_yi, "");
            rv.setTextViewText(R.id.tv_ji, "");
            rv.setViewVisibility(R.id.yiji_box, View.GONE);
            rv.setViewVisibility(R.id.tv_unsynced, View.VISIBLE);
            return rv;
        }

        rv.setTextViewText(R.id.tv_ym, year + "年" + month + "月");
        rv.setTextViewText(R.id.tv_day, String.valueOf(day));
        rv.setTextViewText(R.id.tv_week, WEEK[week]);
        rv.setViewVisibility(R.id.tv_unsynced, View.GONE);

        LunarCalendar.Result lr = LunarCalendar.compute(cal);
        rv.setTextViewText(R.id.tv_lunar, lr.lunarText);
        rv.setTextViewText(R.id.tv_ganzhi, lr.ganzhi);
        String festival = lr.festival == null ? "" : lr.festival;
        rv.setTextViewText(R.id.tv_festival, festival);
        rv.setViewVisibility(R.id.tv_festival,
                festival.length() == 0 ? View.GONE : View.VISIBLE);

        // 宜/忌各最多两行；按整词排版，放不下的整项丢弃，不拆分、不加省略号
        String yi = lr.yi == null ? "" : lr.yi;
        String ji = lr.ji == null ? "" : lr.ji;
        rv.setTextViewText(R.id.tv_yi, fitTwoLines(yi));
        rv.setTextViewText(R.id.tv_ji, fitTwoLines(ji));
        rv.setViewVisibility(R.id.yiji_box, View.VISIBLE);
        return rv;
    }

    /**
     * 按词装行：字号固定 26px，内容列宽约 268px，最多两行。
     * 某个词（如"伐木"）放不进当前行就换到下一行；下一行也放不下就整词丢弃，
     * 绝不拆成"伐"和"木"，也不输出省略号。
     */
    private static String fitTwoLines(String text) {
        if (text == null || text.length() == 0) return "";
        final float sizePx = 26f;
        final float maxWidthPx = 268f;
        Paint p = new Paint();
        p.setTextSize(sizePx);
        String[] words = text.split(" ");
        List<String> lines = new ArrayList<String>();
        String line = "";
        for (String w : words) {
            if (w.length() == 0) continue;
            if (lines.size() >= 2) break;
            String candidate = line.length() == 0 ? w : line + " " + w;
            if (p.measureText(candidate) <= maxWidthPx) {
                line = candidate;
                continue;
            }
            if (line.length() > 0) {
                lines.add(line);
                line = "";
                if (lines.size() >= 2) break;
            }
            if (p.measureText(w) <= maxWidthPx) line = w;
        }
        if (line.length() > 0 && lines.size() < 2) lines.add(line);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    /** WMO 天气代码 -> 中文文案，保留小/中/大强度差异 */
    private static String weatherText(Context c, int code) {
        switch (code) {
            case 0:  return "晴";
            case 1:  return "晴间多云";
            case 2:  return "多云";
            case 3:  return "阴";
            case 45: return "雾";
            case 48: return "雾凇";
            case 51: return "轻微毛毛雨";
            case 53: return "毛毛雨";
            case 55: return "浓毛毛雨";
            case 56: return "轻微冻毛雨";
            case 57: return "浓冻毛雨";
            case 61: return "小雨";
            case 63: return "中雨";
            case 65: return "大雨";
            case 66: return "轻微冻雨";
            case 67: return "强冻雨";
            case 71: return "小雪";
            case 73: return "中雪";
            case 75: return "大雪";
            case 77: return "雪粒";
            case 80: return "小阵雨";
            case 81: return "中阵雨";
            case 82: return "强阵雨";
            case 85: return "小阵雪";
            case 86: return "大阵雪";
            case 95: return "雷阵雨";
            case 96: return "雷阵雨伴冰雹";
            case 99: return "雷阵雨伴大冰雹";
            default: return "";
        }
    }

    /** 每个 WMO 代码一张独立图标：wx_00 ... wx_99 */
    private static int weatherIcon(Context c, int code) {
        if (code < 0) return R.drawable.wx_unknown;
        String name = "wx_" + (code < 10 ? "0" + code : String.valueOf(code));
        int id = c.getResources().getIdentifier(name, "drawable", c.getPackageName());
        return id != 0 ? id : R.drawable.wx_unknown;
    }

    /** 风向度数转中文方位（8 方位） */
    private static String windDir(int deg) {
        String[] dirs = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};
        int i = (int) Math.floor(((deg % 360) + 22.5) / 45.0) % 8;
        return dirs[i];
    }

    /** 通知某类 widget 全部实例刷新（只重组 RemoteViews） */
    static void refresh(Context c, Class<?> provider) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(c);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(c, provider));
        if (ids == null || ids.length == 0) return;
        RemoteViews rv = provider == WeatherWidgetProvider.class ? buildWeather(c) : buildCalendar(c);
        for (int id : ids) mgr.updateAppWidget(id, rv);
    }

    static void refreshAll(Context c) {
        refresh(c, WeatherWidgetProvider.class);
        refresh(c, CalendarWidgetProvider.class);
    }
}
