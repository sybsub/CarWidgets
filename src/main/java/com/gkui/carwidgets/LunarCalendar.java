package com.gkui.carwidgets;

import com.nlf.calendar.Lunar;
import com.nlf.calendar.Solar;

import java.util.Calendar;
import java.util.List;

/**
 * 农历换算封装：底层使用 6tail/lunar-java（MIT），权威历书数据。
 * 对外保留 Result 接口给 WidgetRenderer 使用。
 */
final class LunarCalendar {

    static final class Result {
        String lunarText;   // 农历月日
        String ganzhi;      // 干支年 + 生肖
        String festival;    // 节气 / 节日
        String yi;          // 宜（全量）
        String ji;          // 忌（全量）
        boolean outOfRange; // 超出农历支持范围
    }

    static Result compute(Calendar cal) {
        Result r = new Result();
        int year = cal.get(Calendar.YEAR);
        int month = cal.get(Calendar.MONTH) + 1;
        int day = cal.get(Calendar.DAY_OF_MONTH);

        // lunar-java 支持 1900-2100；超出则返回占位
        if (year < 1900 || year > 2100) {
            r.outOfRange = true;
            r.lunarText = "农历 --";
            r.ganzhi = "";
            r.festival = "";
            r.yi = "";
            r.ji = "";
            return r;
        }

        Solar solar = Solar.fromYmd(year, month, day);
        Lunar lunar = new Lunar(solar);

        r.lunarText = lunar.getMonthInChinese() + "月" + lunar.getDayInChinese();
        r.ganzhi = lunar.getYearInGanZhi() + "年 " + lunar.getYearShengXiao();

        // 节日优先显示节气，其次公历节日，最后农历节日
        String jieqi = lunar.getJieQi();
        if (jieqi != null && jieqi.length() > 0) {
            r.festival = jieqi;
        } else {
            List<String> solarFestivals = solar.getFestivals();
            if (solarFestivals != null && !solarFestivals.isEmpty()) {
                r.festival = solarFestivals.get(0);
            } else {
                List<String> lunarFestivals = lunar.getFestivals();
                r.festival = (lunarFestivals != null && !lunarFestivals.isEmpty()) ? lunarFestivals.get(0) : "";
            }
        }

        // 宜 / 忌 全量输出，不再截断；换行与字号由布局/渲染层处理
        r.yi = join(lunar.getDayYi());
        r.ji = join(lunar.getDayJi());
        return r;
    }

    private static String join(List<String> list) {
        if (list == null || list.isEmpty()) return "无";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(" ");
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
