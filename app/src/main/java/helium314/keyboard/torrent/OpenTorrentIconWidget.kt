// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.torrent

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import helium314.keyboard.latin.R

/**
 * Mirrors OpenWavesIcon / OpenReadIcon: pins a badge-free 1x1 Samsung-squircle Open Torrent icon
 * directly onto the Home screen via AppWidgetManager.requestPinAppWidget, AND keeps the real
 * OpenTorrentLauncher icon enabled in the Apps drawer.
 */
object OpenTorrentIcon {
    private const val ALIAS = "helium314.keyboard.torrent.OpenTorrentLauncher"

    fun add(ctx: Context) {
        val app = ctx.applicationContext
        runCatching {
            app.packageManager.setComponentEnabledSetting(
                ComponentName(app.packageName, ALIAS),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
        val awm = AppWidgetManager.getInstance(app)
        val ok = Build.VERSION.SDK_INT >= 26 && runCatching {
            awm.isRequestPinAppWidgetSupported &&
                awm.requestPinAppWidget(ComponentName(app, OpenTorrentIconWidget::class.java), null, null)
        }.getOrDefault(false)
        if (!ok) {
            Toast.makeText(
                app,
                "Open Torrent is in your Apps list — press and hold it there to drag onto your Home screen.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}

/** Badge-free 1x1 Home screen icon for Open Torrent. Auto-rebinds after APK updates & reboots. */
class OpenTorrentIconWidget : AppWidgetProvider() {
    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED || intent.action == Intent.ACTION_BOOT_COMPLETED) {
            refreshAll(ctx)
            val app = ctx.applicationContext
            val pending = goAsync()
            Handler(Looper.getMainLooper()).apply {
                postDelayed({ refreshAll(app) }, 2_000L)
                postDelayed({ refreshAll(app); runCatching { pending.finish() } }, 5_000L)
            }
        }
    }

    override fun onUpdate(ctx: Context, awm: AppWidgetManager, ids: IntArray) {
        val open = PendingIntent.getActivity(
            ctx,
            23,
            Intent(ctx, OpenTorrentActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val views = RemoteViews(ctx.packageName, R.layout.open_torrent_icon_widget)
        views.setOnClickPendingIntent(R.id.ot_icon_root, open)
        views.setOnClickPendingIntent(R.id.ot_icon_img, open)
        awm.updateAppWidget(ids, views)
    }

    companion object {
        @JvmStatic
        fun refreshAll(ctx: Context) {
            runCatching {
                val app = ctx.applicationContext
                val awm = AppWidgetManager.getInstance(app)
                val ids = awm.getAppWidgetIds(ComponentName(app, OpenTorrentIconWidget::class.java))
                if (ids.isNotEmpty()) OpenTorrentIconWidget().onUpdate(app, awm, ids)
            }
        }
    }
}
