package com.local.tvremote.widget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import com.local.tvremote.model.GatewayStatus
import com.local.tvremote.model.TvTarget
import com.local.tvremote.network.AndroidTvClient
import com.local.tvremote.network.LgWebOsClient
import com.local.tvremote.network.PairingCertStore
import com.local.tvremote.ui.checkWifiGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WidgetRemoteService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var serviceScope: CoroutineScope? = null

    private var activeTarget: TvTarget = TvTarget.LG
    private var activeHost: String = ""
    private var lastRenderedStatus: String = ""

    private val idleShutdownRunnable = Runnable {
        shutdownNow()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureClients(applicationContext)
        startStatusObservers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        isRunning = true

        val cmd = intent?.getStringExtra(EXTRA_COMMAND)
        if (cmd.isNullOrBlank()) {
            shutdownNow()
            return START_NOT_STICKY
        }

        resetIdleTimer()
        dispatchCommand(cmd)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        shutdownNow()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        shutdownNow()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(idleShutdownRunnable)
        serviceScope?.cancel()
        serviceScope = null
        disconnectAllClients()
        isRunning = false
        TvRemoteWidgetProvider.refreshAll(this, "Idle", COLOR_IDLE)
    }

    private fun shutdownNow() {
        mainHandler.removeCallbacks(idleShutdownRunnable)
        disconnectAllClients()
        isRunning = false
        TvRemoteWidgetProvider.refreshAll(this, "Idle", COLOR_IDLE)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun resetIdleTimer() {
        mainHandler.removeCallbacks(idleShutdownRunnable)
        mainHandler.postDelayed(idleShutdownRunnable, IDLE_TIMEOUT_MS)
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Widget Remote Session",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("TV Remote widget active")
            .setContentText("Auto-disconnects after 30s idle")
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startStatusObservers() {
        serviceScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope

        val lg = sharedLgClient ?: return
        val tcl = sharedTclClient ?: return

        scope.launch {
            lg.status.collect { status ->
                if (isRunning && activeTarget == TvTarget.LG) {
                    pushStatusToWidget(status, "LG")
                }
            }
        }
        scope.launch {
            tcl.status.collect { status ->
                if (isRunning && activeTarget == TvTarget.TCL) {
                    pushStatusToWidget(status, "TCL")
                }
            }
        }
    }

    private fun pushStatusToWidget(rawStatus: String, label: String) {
        val (shortText, color) = when {
            rawStatus.contains("Connected", ignoreCase = true) ->
                "$label • Active" to COLOR_CONNECTED
            rawStatus.contains("Connecting", ignoreCase = true) ||
                rawStatus.contains("reconnecting", ignoreCase = true) ->
                "Connecting..." to COLOR_PENDING
            rawStatus.contains("Approve", ignoreCase = true) ->
                "Approve on TV" to COLOR_PENDING
            rawStatus.contains("standby", ignoreCase = true) ||
                rawStatus.contains("unreachable", ignoreCase = true) ->
                "TV Standby" to COLOR_ERROR
            rawStatus.contains("error", ignoreCase = true) ->
                "$label Error" to COLOR_ERROR
            else ->
                "$label • 30s" to COLOR_PENDING
        }

        if (shortText != lastRenderedStatus) {
            lastRenderedStatus = shortText
            TvRemoteWidgetProvider.refreshAll(this, shortText, color)
        }
    }

    private fun dispatchCommand(cmd: String) {
        val p = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val target = if (p.getString("last_target", "LG") == "TCL") TvTarget.TCL else TvTarget.LG
        val lg = sharedLgClient ?: return
        val tcl = sharedTclClient ?: return

        if (target == TvTarget.LG) {
            val lgIp = (p.getString("lg_ip", "") ?: "").trim()
            val lgKey = p.getString("lg_key", "") ?: ""
            val lgSecure = p.getBoolean("lg_secure", true)
            if (lgIp.isEmpty()) {
                Toast.makeText(this, "Set LG IP in TV Remote Settings first", Toast.LENGTH_SHORT).show()
                shutdownNow()
                return
            }

            if (activeTarget != TvTarget.LG) {
                tcl.disconnect()
                activeTarget = TvTarget.LG
                activeHost = ""
                lastRenderedStatus = ""
            }

            if (!lg.isConnected() || activeHost != lgIp) {
                activeHost = lgIp
                pushStatusToWidget("Connecting...", "LG")
                lg.connect(lgIp, lgKey, lgSecure)
            }

            when (cmd) {
                CMD_UP -> lg.sendButton("UP")
                CMD_DOWN -> lg.sendButton("DOWN")
                CMD_LEFT -> lg.sendButton("LEFT")
                CMD_RIGHT -> lg.sendButton("RIGHT")
                CMD_OK -> lg.sendButton("ENTER")
                CMD_BACK -> lg.sendButton("BACK")
                CMD_HOME -> lg.sendButton("HOME")
                CMD_VOL_UP -> lg.volumeUp()
                CMD_VOL_DOWN -> lg.volumeDown()
                CMD_MUTE -> lg.mute()
                CMD_POWER -> lg.powerOff()
            }
        } else {
            val standardIp = (p.getString("tcl_ip", "") ?: "").trim()
            val getflixIp = (p.getString("tcl_getflix_ip", "") ?: "").trim()
            val getflixGw = (p.getString("getflix_gw", "") ?: "").trim()
            val onGetflix = checkWifiGateway(this, getflixGw) is GatewayStatus.Matched
            val tclIp = if (onGetflix && getflixIp.isNotEmpty()) getflixIp else standardIp

            if (tclIp.isEmpty()) {
                Toast.makeText(this, "Set TCL IP in TV Remote Settings first", Toast.LENGTH_SHORT).show()
                shutdownNow()
                return
            }

            if (activeTarget != TvTarget.TCL) {
                lg.disconnect()
                activeTarget = TvTarget.TCL
                activeHost = ""
                lastRenderedStatus = ""
            }

            if (!tcl.isConnected() || activeHost != tclIp) {
                activeHost = tclIp
                pushStatusToWidget("Connecting...", "TCL")
                tcl.connect(tclIp)
            }

            val keyCode = when (cmd) {
                CMD_UP -> AndroidTvClient.KEY_UP
                CMD_DOWN -> AndroidTvClient.KEY_DOWN
                CMD_LEFT -> AndroidTvClient.KEY_LEFT
                CMD_RIGHT -> AndroidTvClient.KEY_RIGHT
                CMD_OK -> AndroidTvClient.KEY_CENTER
                CMD_BACK -> AndroidTvClient.KEY_BACK
                CMD_HOME -> AndroidTvClient.KEY_HOME
                CMD_INPUT -> AndroidTvClient.KEY_INPUT
                CMD_VOL_UP -> AndroidTvClient.KEY_VOL_UP
                CMD_VOL_DOWN -> AndroidTvClient.KEY_VOL_DOWN
                CMD_MUTE -> AndroidTvClient.KEY_MUTE
                CMD_POWER -> AndroidTvClient.KEY_POWER
                else -> return
            }
            tcl.sendKey(keyCode)
        }
    }

    companion object {
        private const val PREFS_NAME = "tv_remote_prefs"
        private const val CHANNEL_ID = "tv_remote_widget_session"
        private const val NOTIFICATION_ID = 4102
        private const val IDLE_TIMEOUT_MS = 30_000L

        private const val COLOR_IDLE = 0xFF71717A.toInt()
        private const val COLOR_CONNECTED = 0xFF4ADE80.toInt()
        private const val COLOR_PENDING = 0xFFFBBF24.toInt()
        private const val COLOR_ERROR = 0xFFF87171.toInt()

        const val EXTRA_COMMAND = "widget_command"

        const val CMD_UP = "UP"
        const val CMD_DOWN = "DOWN"
        const val CMD_LEFT = "LEFT"
        const val CMD_RIGHT = "RIGHT"
        const val CMD_OK = "OK"
        const val CMD_BACK = "BACK"
        const val CMD_HOME = "HOME"
        const val CMD_INPUT = "INPUT"
        const val CMD_VOL_UP = "VOL_UP"
        const val CMD_VOL_DOWN = "VOL_DOWN"
        const val CMD_MUTE = "MUTE"
        const val CMD_POWER = "POWER"

        @Volatile
        var isRunning: Boolean = false
            private set

        private var sharedLgClient: LgWebOsClient? = null
        private var sharedTclClient: AndroidTvClient? = null

        @Synchronized
        private fun ensureClients(appContext: Context) {
            if (sharedLgClient == null) {
                sharedLgClient = LgWebOsClient(
                    onClientKeyReceived = { key ->
                        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putString("lg_key", key)
                            .apply()
                    },
                    onInstalledApps = {}
                )
            }
            if (sharedTclClient == null) {
                val certStore = PairingCertStore(appContext)
                sharedTclClient = AndroidTvClient(
                    certStore = certStore,
                    wifiNetworkProvider = { findWifiNetwork(appContext) },
                    isPairedProvider = {
                        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .getBoolean("tcl_paired", false)
                    },
                    onPairedSuccess = {
                        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putBoolean("tcl_paired", true)
                            .apply()
                    }
                )
            }
        }

        private fun disconnectAllClients() {
            sharedLgClient?.disconnect()
            sharedTclClient?.disconnect()
        }

        @Suppress("DEPRECATION")
        private fun findWifiNetwork(context: Context): Network? {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            return cm.allNetworks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps != null &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
        }

        fun stopIfRunning(context: Context) {
            if (isRunning) {
                context.stopService(Intent(context, WidgetRemoteService::class.java))
            }
        }
    }
}
