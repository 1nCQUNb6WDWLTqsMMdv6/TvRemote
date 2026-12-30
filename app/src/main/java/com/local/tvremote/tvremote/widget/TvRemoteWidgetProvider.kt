package com.local.tvremote.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.local.tvremote.MainActivity
import com.local.tvremote.R

class TvRemoteWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildRemoteViews(context))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_SELECT_LG -> {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString("last_target", "LG")
                    .apply()
                refreshAll(context)
            }
            ACTION_SELECT_TCL -> {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString("last_target", "TCL")
                    .apply()
                refreshAll(context)
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "tv_remote_prefs"
        private const val ACTION_SELECT_LG = "com.local.tvremote.widget.SELECT_LG"
        private const val ACTION_SELECT_TCL = "com.local.tvremote.widget.SELECT_TCL"

        @Volatile
        private var lastStatusText: String = "Idle"

        @Volatile
        private var lastStatusColor: Int = 0xFF71717A.toInt()

        fun refreshAll(
            context: Context,
            statusText: String? = null,
            statusColor: Int? = null
        ) {
            if (statusText != null) lastStatusText = statusText
            if (statusColor != null) lastStatusColor = statusColor

            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, TvRemoteWidgetProvider::class.java))
            if (ids.isEmpty()) return

            val views = buildRemoteViews(context)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildRemoteViews(context: Context): RemoteViews {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val isTcl = prefs.getString("last_target", "LG") == "TCL"

            val views = RemoteViews(context.packageName, R.layout.widget_tv_remote)

            // Active LG / TCL tab styling
            views.setInt(
                R.id.btn_tab_lg,
                "setBackgroundResource",
                if (!isTcl) R.drawable.widget_btn_accent else 0
            )
            views.setTextColor(
                R.id.btn_tab_lg,
                if (!isTcl) 0xFFFFFFFF.toInt() else 0xFF9CA3AF.toInt()
            )
            views.setInt(
                R.id.btn_tab_tcl,
                "setBackgroundResource",
                if (isTcl) R.drawable.widget_btn_accent else 0
            )
            views.setTextColor(
                R.id.btn_tab_tcl,
                if (isTcl) 0xFFFFFFFF.toInt() else 0xFF9CA3AF.toInt()
            )

            // Status label
            views.setTextViewText(R.id.txt_widget_status, lastStatusText)
            views.setTextColor(R.id.txt_widget_status, lastStatusColor)

            // LG / TCL switcher broadcasts (no service wake-up)
            views.setOnClickPendingIntent(
                R.id.btn_tab_lg,
                broadcastIntent(context, ACTION_SELECT_LG, 201)
            )
            views.setOnClickPendingIntent(
                R.id.btn_tab_tcl,
                broadcastIntent(context, ACTION_SELECT_TCL, 202)
            )

            // Open main app
            views.setOnClickPendingIntent(
                R.id.btn_open_app,
                openAppIntent(context, openLgInputs = false, requestCode = 203)
            )

            // D-Pad + Power
            views.setOnClickPendingIntent(R.id.btn_up, commandIntent(context, WidgetRemoteService.CMD_UP, 101))
            views.setOnClickPendingIntent(R.id.btn_down, commandIntent(context, WidgetRemoteService.CMD_DOWN, 102))
            views.setOnClickPendingIntent(R.id.btn_left, commandIntent(context, WidgetRemoteService.CMD_LEFT, 103))
            views.setOnClickPendingIntent(R.id.btn_right, commandIntent(context, WidgetRemoteService.CMD_RIGHT, 104))
            views.setOnClickPendingIntent(R.id.btn_ok, commandIntent(context, WidgetRemoteService.CMD_OK, 105))
            views.setOnClickPendingIntent(R.id.btn_power, commandIntent(context, WidgetRemoteService.CMD_POWER, 112))

            // Navigation row (LG Input opens the live HDMI picker in the app; TCL sends KEY_INPUT directly)
            views.setOnClickPendingIntent(R.id.btn_back, commandIntent(context, WidgetRemoteService.CMD_BACK, 106))
            views.setOnClickPendingIntent(
                R.id.btn_input,
                if (isTcl) commandIntent(context, WidgetRemoteService.CMD_INPUT, 107)
                else openAppIntent(context, openLgInputs = true, requestCode = 204)
            )
            views.setOnClickPendingIntent(R.id.btn_home, commandIntent(context, WidgetRemoteService.CMD_HOME, 108))

            // Volume row
            views.setOnClickPendingIntent(R.id.btn_vol_down, commandIntent(context, WidgetRemoteService.CMD_VOL_DOWN, 109))
            views.setOnClickPendingIntent(R.id.btn_mute, commandIntent(context, WidgetRemoteService.CMD_MUTE, 110))
            views.setOnClickPendingIntent(R.id.btn_vol_up, commandIntent(context, WidgetRemoteService.CMD_VOL_UP, 111))

            return views
        }

        private fun commandIntent(context: Context, command: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, WidgetRemoteService::class.java).apply {
                action = "com.local.tvremote.widget.CMD_$command"
                putExtra(WidgetRemoteService.EXTRA_COMMAND, command)
            }
            return PendingIntent.getForegroundService(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun broadcastIntent(context: Context, actionName: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, TvRemoteWidgetProvider::class.java).apply {
                action = actionName
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun openAppIntent(
            context: Context,
            openLgInputs: Boolean,
            requestCode: Int
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = if (openLgInputs) "com.local.tvremote.OPEN_LG_INPUTS" else Intent.ACTION_MAIN
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (openLgInputs) {
                    putExtra(MainActivity.EXTRA_OPEN_LG_INPUTS, true)
                }
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
