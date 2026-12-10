package com.gkui.carwidgets;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.widget.RemoteViews;

/** 日历卡：完全离线，onUpdate 直接用系统传入的 manager/ids 渲染 */
public class CalendarWidgetProvider extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] appWidgetIds) {
        try {
            RemoteViews rv = WidgetRenderer.buildCalendar(context);
            if (appWidgetIds != null) {
                for (int id : appWidgetIds) mgr.updateAppWidget(id, rv);
            } else {
                WidgetRenderer.refresh(context, CalendarWidgetProvider.class);
            }
        } catch (Throwable t) {
            try {
                RemoteViews safe = new RemoteViews(context.getPackageName(), R.layout.widget_calendar);
                if (appWidgetIds != null) {
                    for (int id : appWidgetIds) mgr.updateAppWidget(id, safe);
                }
            } catch (Throwable ignore) {
            }
        }
    }
}
