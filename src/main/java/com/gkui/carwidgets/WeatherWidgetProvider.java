package com.gkui.carwidgets;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** 天气卡：onUpdate 直接用系统传入的 manager/ids 渲染，避免二次查询时序问题 */
public class WeatherWidgetProvider extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] appWidgetIds) {
        try {
            RemoteViews rv = WidgetRenderer.buildWeather(context);
            if (appWidgetIds != null) {
                for (int id : appWidgetIds) mgr.updateAppWidget(id, rv);
            } else {
                WidgetRenderer.refresh(context, WeatherWidgetProvider.class);
            }
        } catch (Throwable t) {
            // 渲染异常时退回初始布局，绝不让 Launcher 显示"加载小部件时出现问题"
            try {
                RemoteViews safe = new RemoteViews(context.getPackageName(), R.layout.widget_weather);
                if (appWidgetIds != null) {
                    for (int id : appWidgetIds) mgr.updateAppWidget(id, safe);
                }
            } catch (Throwable ignore) {
            }
        }
        try {
            context.startService(new Intent(context, UpdateService.class).setAction(UpdateService.ACTION_TICK));
        } catch (Throwable ignore) {
        }
    }
}
