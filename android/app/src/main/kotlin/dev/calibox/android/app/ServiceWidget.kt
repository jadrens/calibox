package dev.calibox.android.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.RemoteViews
import dev.calibox.android.Lang
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.Volatile

class ServiceWidget : AppWidgetProvider() {
    internal enum class State(val label: Int, val icon: Int, val action: Int) {
        SETUP(R.string.widget_setup, R.drawable.ic_tune, R.string.home_go_install),
        OFF(R.string.widget_off, R.drawable.ic_play, R.string.home_start),
        STARTING(R.string.status_starting, R.drawable.ic_hourglass, R.string.home_stop),
        ON(R.string.widget_on, R.drawable.ic_stop, R.string.home_stop),
        STOPPING(R.string.status_stopping, R.drawable.ic_hourglass, R.string.status_stopping)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (REFRESH == intent.getAction()) {
            update(context)
        } else {
            super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager?, ids: IntArray?) {
        update(context)
    }

    private fun update(context: Context) {
        val app = context.getApplicationContext()
        val revision: Int = REVISION.incrementAndGet()
        val pending = goAsync()
        Thread(Runnable {
            val state: State = state(app, VpnCore.mode(app))
            MAIN.post(Runnable {
                try {
                    if (REVISION.get() == revision) render(app, state)
                } finally {
                    pending.finish()
                }
            })
        }, "calibox-widget-state").start()
    }

    companion object {
        private const val REFRESH = "dev.calibox.tsu.REFRESH_SERVICE_WIDGET"
        private val MAIN = Handler(Looper.getMainLooper())
        private val REVISION = AtomicInteger()

        @Volatile
        private var rootStopUntil: Long = 0

        internal fun state(context: Context, vpn: Boolean?): State {
            if (vpn == null) return State.SETUP
            if (vpn) {
                if (VpnCore.tunActive(context)) return if (VpnCore.ready(context)) State.ON else State.STARTING
                return if (ProfileStore.ensureSharedProfile(context).isFile() && VpnCore.kernel(context).isFile())
                    State.OFF
                else
                    State.SETUP
            }
            if (SystemClock.elapsedRealtime() < rootStopUntil) return State.STOPPING
            return Deployer.widgetRootState(context)
        }

        /** Called by the app and :service process when their service state changes.  */
        fun refresh(context: Context) {
            if (ids(context).isNotEmpty()) context.sendBroadcast(
                Intent(context, ServiceWidget::class.java).setAction(
                    REFRESH
                )
            )
        }

        fun afterToggle(context: Context, vpn: Boolean, starting: Boolean) {
            // stop.sh's final cleanup can kill a new core until its five-second wait is over.
            if (!vpn && !starting) rootStopUntil = SystemClock.elapsedRealtime() + 5500
            val app = context.getApplicationContext()
            MAIN.postDelayed(Runnable { refresh(app) }, 1000)
            // The root watchdog and stop.sh may still be settling at the first refresh.
            if (!vpn) MAIN.postDelayed(Runnable { refresh(app) }, 6000)
        }

        internal fun show(context: Context, state: State) {
            REVISION.incrementAndGet()
            render(context, state)
        }

        private fun ids(context: Context?): IntArray {
            return AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context!!, ServiceWidget::class.java))
        }

        private fun render(context: Context, state: State) {
            val widgets: IntArray = ids(context)
            if (widgets.size == 0) return
            val localized = Lang.wrap(context)
            val views = RemoteViews(context.getPackageName(), R.layout.service_widget)
            val label: String? = localized.getString(state.label)
            views.setTextViewText(R.id.widget_status, label)
            views.setImageViewResource(R.id.widget_icon, state.icon)
            views.setContentDescription(
                R.id.widget_button, localized.getString(
                    R.string.widget_accessibility,
                    localized.getString(R.string.app_name), label, localized.getString(state.action)
                )
            )
            val toggle = Intent(context, WidgetToggleActivity::class.java)
            val click = PendingIntent.getActivity(context, 0, toggle, PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.widget_button, click)
            AppWidgetManager.getInstance(context).updateAppWidget(widgets, views)
        }
    }
}
