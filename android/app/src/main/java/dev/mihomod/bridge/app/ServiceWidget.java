package dev.mihomod.bridge.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.RemoteViews;

import java.util.concurrent.atomic.AtomicInteger;

import dev.mihomod.bridge.Lang;
import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCore;

public final class ServiceWidget extends AppWidgetProvider {
    private static final String REFRESH = "com.calimoe.calibox.REFRESH_SERVICE_WIDGET";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicInteger REVISION = new AtomicInteger();
    private static volatile long rootStopUntil;

    enum State {
        SETUP(R.string.widget_setup, R.drawable.ic_tune, R.string.home_go_install),
        OFF(R.string.widget_off, R.drawable.ic_play, R.string.home_start),
        STARTING(R.string.status_starting, R.drawable.ic_hourglass, R.string.home_stop),
        ON(R.string.widget_on, R.drawable.ic_stop, R.string.home_stop),
        STOPPING(R.string.status_stopping, R.drawable.ic_hourglass, R.string.status_stopping);

        final int label;
        final int icon;
        final int action;

        State(int label, int icon, int action) {
            this.label = label;
            this.icon = icon;
            this.action = action;
        }
    }

    static State state(Context context, Boolean vpn) {
        if (vpn == null) return State.SETUP;
        if (vpn) {
            if (VpnCore.running()) return VpnCore.ready(context) ? State.ON : State.STARTING;
            return VpnCore.profile(context).isFile() && VpnCore.kernel(context).isFile()
                    ? State.OFF : State.SETUP;
        }
        if (SystemClock.elapsedRealtime() < rootStopUntil) return State.STOPPING;
        return Deployer.widgetRootState(context);
    }

    /** Called by the app and :bridge process when their service state changes. */
    public static void refresh(Context context) {
        if (ids(context).length != 0)
            context.sendBroadcast(new Intent(context, ServiceWidget.class).setAction(REFRESH));
    }

    static void afterToggle(Context context, boolean vpn, boolean starting) {
        // stop.sh's final cleanup can kill a new core until its five-second wait is over.
        if (!vpn && !starting) rootStopUntil = SystemClock.elapsedRealtime() + 5500;
        Context app = context.getApplicationContext();
        MAIN.postDelayed(() -> refresh(app), 1000);
        // The root watchdog and stop.sh may still be settling at the first refresh.
        if (!vpn) MAIN.postDelayed(() -> refresh(app), 6000);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (REFRESH.equals(intent.getAction())) {
            update(context);
        } else {
            super.onReceive(context, intent);
        }
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        update(context);
    }

    private void update(Context context) {
        Context app = context.getApplicationContext();
        int revision = REVISION.incrementAndGet();
        PendingResult pending = goAsync();
        new Thread(() -> {
            State state = state(app, VpnCore.mode(app));
            MAIN.post(() -> {
                try {
                    if (REVISION.get() == revision) render(app, state);
                } finally {
                    pending.finish();
                }
            });
        }, "calibox-widget-state").start();
    }

    static void show(Context context, State state) {
        REVISION.incrementAndGet();
        render(context, state);
    }

    private static int[] ids(Context context) {
        return AppWidgetManager.getInstance(context)
                .getAppWidgetIds(new ComponentName(context, ServiceWidget.class));
    }

    private static void render(Context context, State state) {
        int[] widgets = ids(context);
        if (widgets.length == 0) return;
        Context localized = Lang.wrap(context);
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.service_widget);
        String label = localized.getString(state.label);
        views.setTextViewText(R.id.widget_status, label);
        views.setImageViewResource(R.id.widget_icon, state.icon);
        views.setContentDescription(R.id.widget_button, localized.getString(R.string.widget_accessibility,
                localized.getString(R.string.app_name), label, localized.getString(state.action)));
        Intent toggle = new Intent(context, WidgetToggleActivity.class);
        PendingIntent click = PendingIntent.getActivity(context, 0, toggle, PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_button, click);
        AppWidgetManager.getInstance(context).updateAppWidget(widgets, views);
    }
}
