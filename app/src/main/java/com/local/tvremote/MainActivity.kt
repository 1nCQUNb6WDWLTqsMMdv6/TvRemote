package com.local.tvremote

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import com.local.tvremote.model.AppShortcut
import com.local.tvremote.model.GatewayStatus
import com.local.tvremote.model.InstalledTvApp
import com.local.tvremote.model.LgInput
import com.local.tvremote.model.TvSettings
import com.local.tvremote.model.TvTarget
import com.local.tvremote.model.defaultShortcuts
import com.local.tvremote.network.AndroidTvClient
import com.local.tvremote.network.LgWebOsClient
import com.local.tvremote.network.PairingCertStore
import com.local.tvremote.ui.RemoteScreen
import com.local.tvremote.ui.SettingsScreen
import com.local.tvremote.ui.checkWifiGateway
import com.local.tvremote.ui.detectCurrentWifiGateway
import com.local.tvremote.widget.TvRemoteWidgetProvider
import com.local.tvremote.widget.WidgetRemoteService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private lateinit var certStore: PairingCertStore
    private lateinit var lgClient: LgWebOsClient
    private lateinit var tclClient: AndroidTvClient

    private val settingsFlow = MutableStateFlow(TvSettings())
    private val targetFlow = MutableStateFlow(TvTarget.LG)
    private val showSettingsFlow = MutableStateFlow(false)
    private val gatewayStatusFlow = MutableStateFlow<GatewayStatus>(GatewayStatus.Unconfigured)
    private val lgAppsFlow = MutableStateFlow<List<InstalledTvApp>>(emptyList())

    private val lgInputsFlow = MutableStateFlow<List<LgInput>>(emptyList())
    private val lgInputsLoadingFlow = MutableStateFlow(false)
    private val showLgInputDialogFlow = MutableStateFlow(false)

    private val tclNeedsRestartFlow = MutableStateFlow(false)

    private var lastAutoConnectAt = 0L
    private var pendingExportJson: String? = null
    private var pendingOpenLgInputs = false
    private var restartTriggeredAt = 0L
    private var tclDroppedAt = 0L
    private var wifiCallbackRegistered = false

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onWifiChanged()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = onWifiChanged()
        override fun onLost(network: Network) = onWifiChanged()
    }

    private val exportSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val json = pendingExportJson
        pendingExportJson = null
        if (uri == null || json == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            } ?: error("Could not open file for writing")
        }.onSuccess {
            Toast.makeText(this, "Settings exported!", Toast.LENGTH_SHORT).show()
        }.onFailure { e ->
            Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private val importSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            val text = contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                ?: error("Could not read file")
            settingsFromJson(text)
        }.onSuccess { imported ->
            settingsFlow.value = imported
            saveSettings(imported)
            refreshGatewayStatus()
            Toast.makeText(this, "Settings imported! Tap Save & Connect.", Toast.LENGTH_LONG).show()
        }.onFailure { e ->
            Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        certStore = PairingCertStore(this)
        lgClient = LgWebOsClient(
            onClientKeyReceived = { key ->
                val updated = settingsFlow.value.copy(lgClientKey = key)
                settingsFlow.value = updated
                saveSettings(updated)
            },
            onInstalledApps = { apps ->
                lgAppsFlow.value = apps
            },
            onExternalInputs = { inputs ->
                lgInputsLoadingFlow.value = false
                lgInputsFlow.value = inputs
            }
        )
        tclClient = AndroidTvClient(
            certStore = certStore,
            wifiNetworkProvider = { findWifiNetwork() },
            isPairedProvider = { isTclPaired() },
            onPairedSuccess = { setTclPaired(true) },
            onConnected = { handleTclConnected() },
            onConnectionLost = { handleTclDisconnected() }
        )

        settingsFlow.value = loadSettings()
        targetFlow.value = loadLastTarget()
        tclNeedsRestartFlow.value = prefs().getBoolean("tcl_needs_restart", false)
        refreshGatewayStatus()
        handleLaunchIntent(intent)

        lifecycleScope.launch {
            lgClient.status.collect { status ->
                if (status == "LG Connected" && pendingOpenLgInputs) {
                    pendingOpenLgInputs = false
                    lgInputsLoadingFlow.value = true
                    lgClient.fetchExternalInputs()
                }
            }
        }

        setContent {
            val settings by settingsFlow.collectAsState()
            val target by targetFlow.collectAsState()
            val showSettings by showSettingsFlow.collectAsState()
            val gatewayStatus by gatewayStatusFlow.collectAsState()
            val lgStatus by lgClient.status.collectAsState()
            val tclStatus by tclClient.status.collectAsState()
            val tclAwaitingPin by tclClient.awaitingPin.collectAsState()
            val lgInstalledApps by lgAppsFlow.collectAsState()
            val tclNeedsRestart by tclNeedsRestartFlow.collectAsState()
            val showLgInputDialog by showLgInputDialogFlow.collectAsState()
            val lgInputs by lgInputsFlow.collectAsState()
            val lgInputsLoading by lgInputsLoadingFlow.collectAsState()

            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color.Black,
                    surface = Color(0xFF121215)
                )
            ) {
                if (showSettings) {
                    SettingsScreen(
                        settings = settings,
                        lgStatus = lgStatus,
                        tclStatus = tclStatus,
                        tclAwaitingPin = tclAwaitingPin,
                        lgInstalledApps = lgInstalledApps,
                        onSave = { updated ->
                            settingsFlow.value = updated
                            saveSettings(updated)
                            refreshGatewayStatus()
                            showSettingsFlow.value = false
                            connectActiveTv()
                        },
                        onBack = {
                            tclClient.cancelPairing()
                            showSettingsFlow.value = false
                            refreshGatewayStatus()
                        },
                        onScanLgApps = {
                            if (lgClient.status.value != "LG Connected") {
                                val ip = settingsFlow.value.lgIp
                                if (ip.isBlank()) {
                                    Toast.makeText(this, "Enter LG IP, tap Save, and connect first", Toast.LENGTH_SHORT).show()
                                } else {
                                    lgClient.connect(ip, settingsFlow.value.lgClientKey, settingsFlow.value.lgUseSecureSocket, findWifiNetwork())
                                    Toast.makeText(this, "Connecting to LG — tap Scan again once connected", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                lgClient.scanInstalledApps()
                            }
                        },
                        onStartTclPairing = { ip ->
                            tclClient.startPairing(ip)
                        },
                        onSubmitTclPin = { pin ->
                            tclClient.submitPairingPin(pin)
                        },
                        onCancelTclPairing = {
                            tclClient.cancelPairing()
                        },
                        onExportSettings = { current ->
                            settingsFlow.value = current
                            saveSettings(current)
                            pendingExportJson = settingsToJson(current)
                            exportSettingsLauncher.launch("tvremote-settings.json")
                        },
                        onImportSettings = {
                            importSettingsLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        }
                    )
                } else {
                    RemoteScreen(
                        target = target,
                        onSelectTarget = { newTarget ->
                            targetFlow.value = newTarget
                            saveLastTarget(newTarget)
                            refreshGatewayStatus()
                            connectActiveTv()
                        },
                        connectionStatus = if (target == TvTarget.LG) lgStatus else tclStatus,
                        shortcuts = settings.shortcuts,
                        gatewayStatus = gatewayStatus,
                        requireConfirmOnGetflix = settings.requireConfirmOnGetflixApps,
                        tclNeedsRestart = tclNeedsRestart,
                        showLgInputDialog = showLgInputDialog,
                        lgInputs = lgInputs,
                        lgInputsLoading = lgInputsLoading,
                        onOpenSettings = {
                            refreshGatewayStatus()
                            showSettingsFlow.value = true
                        },
                        onReconnect = {
                            refreshGatewayStatus()
                            connectActiveTv()
                        },
                        onWakeOnLan = { sendWakeForActiveTv() },
                        onRestartTcl = { triggerTclRestartMenu() },
                        onConfirmTclRestarted = { clearTclNeedsRestart() },
                        onPower = {
                            if (target == TvTarget.LG) lgClient.powerOff()
                            else tclClient.sendKey(AndroidTvClient.KEY_POWER)
                        },
                        onUp = {
                            if (target == TvTarget.LG) lgClient.sendButton("UP")
                            else tclClient.sendKey(AndroidTvClient.KEY_UP)
                        },
                        onDown = {
                            if (target == TvTarget.LG) lgClient.sendButton("DOWN")
                            else tclClient.sendKey(AndroidTvClient.KEY_DOWN)
                        },
                        onLeft = {
                            if (target == TvTarget.LG) lgClient.sendButton("LEFT")
                            else tclClient.sendKey(AndroidTvClient.KEY_LEFT)
                        },
                        onRight = {
                            if (target == TvTarget.LG) lgClient.sendButton("RIGHT")
                            else tclClient.sendKey(AndroidTvClient.KEY_RIGHT)
                        },
                        onSelect = {
                            if (target == TvTarget.LG) lgClient.sendButton("ENTER")
                            else tclClient.sendKey(AndroidTvClient.KEY_CENTER)
                        },
                        onBack = {
                            if (target == TvTarget.LG) lgClient.sendButton("BACK")
                            else tclClient.sendKey(AndroidTvClient.KEY_BACK)
                        },
                        onInput = { handleInputButton() },
                        onDismissLgInputDialog = {
                            pendingOpenLgInputs = false
                            showLgInputDialogFlow.value = false
                        },
                        onSelectLgInput = { input ->
                            pendingOpenLgInputs = false
                            showLgInputDialogFlow.value = false
                            lgClient.switchInput(input.id)
                            Toast.makeText(this, "Switching LG to ${input.label}", Toast.LENGTH_SHORT).show()
                        },
                        onHome = {
                            if (target == TvTarget.LG) lgClient.sendButton("HOME")
                            else tclClient.sendKey(AndroidTvClient.KEY_HOME)
                        },
                        onVolumeUp = { volumeUpActiveTv() },
                        onVolumeDown = { volumeDownActiveTv() },
                        onMute = {
                            if (target == TvTarget.LG) lgClient.mute()
                            else tclClient.sendKey(AndroidTvClient.KEY_MUTE)
                        },
                        onRewind = {
                            if (target == TvTarget.LG) lgClient.mediaRewind()
                            else tclClient.sendKey(AndroidTvClient.KEY_REWIND)
                        },
                        onPlay = {
                            if (target == TvTarget.LG) lgClient.mediaPlay()
                            else tclClient.sendKey(AndroidTvClient.KEY_PLAY)
                        },
                        onPause = {
                            if (target == TvTarget.LG) lgClient.mediaPause()
                            else tclClient.sendKey(AndroidTvClient.KEY_PAUSE)
                        },
                        onFastForward = {
                            if (target == TvTarget.LG) lgClient.mediaFastForward()
                            else tclClient.sendKey(AndroidTvClient.KEY_FAST_FORWARD)
                        },
                        onSendText = { text ->
                            if (target == TvTarget.LG) {
                                lgClient.insertText(text)
                                lgClient.sendEnterKey()
                            } else {
                                tclClient.sendText(text)
                            }
                        },
                        onLaunchApp = { shortcut -> launchAppOnActiveTv(shortcut) },
                        onCaptions = {
                            if (target == TvTarget.LG) lgClient.captions()
                            else tclClient.sendKey(AndroidTvClient.KEY_CAPTIONS)
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
        if (!showSettingsFlow.value && !lgClient.isConnected()) {
            connectActiveTv()
        }
    }

    override fun onStart() {
        super.onStart()
        registerWifiWatcher()
    }

    override fun onResume() {
        super.onResume()
        WidgetRemoteService.stopIfRunning(this)
        targetFlow.value = loadLastTarget()
        refreshGatewayStatus()
        if (!showSettingsFlow.value && !tclClient.awaitingPin.value) {
            val now = System.currentTimeMillis()
            if (now - lastAutoConnectAt > 1200L) {
                connectActiveTv()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        unregisterWifiWatcher()
        tclClient.pauseReconnect()
    }

    override fun onDestroy() {
        super.onDestroy()
        lgClient.disconnect()
        tclClient.disconnect()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!showSettingsFlow.value) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    volumeUpActiveTv()
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    volumeDownActiveTv()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (!showSettingsFlow.value &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_LG_INPUTS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_LG_INPUTS)
            targetFlow.value = TvTarget.LG
            saveLastTarget(TvTarget.LG)
            showSettingsFlow.value = false
            lgInputsFlow.value = emptyList()
            lgInputsLoadingFlow.value = true
            showLgInputDialogFlow.value = true
            if (lgClient.isConnected()) {
                pendingOpenLgInputs = false
                lgClient.fetchExternalInputs()
            } else {
                pendingOpenLgInputs = true
            }
        }
    }

    private fun registerWifiWatcher() {
        if (wifiCallbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, wifiCallback)
            wifiCallbackRegistered = true
        }
    }

    private fun unregisterWifiWatcher() {
        if (!wifiCallbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        runCatching { cm.unregisterNetworkCallback(wifiCallback) }
        wifiCallbackRegistered = false
    }

    private fun onWifiChanged() {
        runOnUiThread {
            val oldStatus = gatewayStatusFlow.value
            refreshGatewayStatus()
            val newStatus = gatewayStatusFlow.value
            if (oldStatus != newStatus && !showSettingsFlow.value && !tclClient.awaitingPin.value) {
                connectActiveTv()
            }
        }
    }

    private fun handleInputButton() {
        if (targetFlow.value == TvTarget.TCL) {
            tclClient.sendKey(AndroidTvClient.KEY_INPUT)
        } else {
            if (lgClient.status.value != "LG Connected") {
                Toast.makeText(this, "Connecting to LG TV first...", Toast.LENGTH_SHORT).show()
                connectActiveTv()
                return
            }
            lgInputsFlow.value = emptyList()
            lgInputsLoadingFlow.value = true
            showLgInputDialogFlow.value = true
            lgClient.fetchExternalInputs()
        }
    }

    private fun triggerTclRestartMenu() {
        restartTriggeredAt = System.currentTimeMillis()
        tclDroppedAt = 0L
        Toast.makeText(this, "Holding Power on TCL — select Restart on screen", Toast.LENGTH_LONG).show()
        tclClient.sendLongKey(AndroidTvClient.KEY_POWER, 2000L)
    }

    private fun handleTclDisconnected() {
        val now = System.currentTimeMillis()
        if (restartTriggeredAt > 0L && now - restartTriggeredAt < 180_000L && tclDroppedAt == 0L) {
            tclDroppedAt = now
        }
    }

    private fun handleTclConnected() {
        val now = System.currentTimeMillis()
        val sawRealReboot = tclDroppedAt > 0L && (now - tclDroppedAt >= 10_000L)
        if (sawRealReboot && tclNeedsRestartFlow.value && gatewayStatusFlow.value is GatewayStatus.Matched) {
            runOnUiThread {
                clearTclNeedsRestart()
                restartTriggeredAt = 0L
                tclDroppedAt = 0L
                Toast.makeText(this, "TCL restarted — Getflix DNS cleared!", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun setTclNeedsRestart(value: Boolean) {
        tclNeedsRestartFlow.value = value
        prefs().edit().putBoolean("tcl_needs_restart", value).apply()
    }

    private fun clearTclNeedsRestart() {
        setTclNeedsRestart(false)
    }

    private fun activeTclIp(): String {
        val s = settingsFlow.value
        val onGetflix = gatewayStatusFlow.value is GatewayStatus.Matched
        return if (onGetflix && s.tclGetflixIp.isNotBlank()) s.tclGetflixIp else s.tclIp
    }

    private fun volumeUpActiveTv() {
        if (targetFlow.value == TvTarget.LG) lgClient.volumeUp()
        else tclClient.sendKey(AndroidTvClient.KEY_VOL_UP)
    }

    private fun volumeDownActiveTv() {
        if (targetFlow.value == TvTarget.LG) lgClient.volumeDown()
        else tclClient.sendKey(AndroidTvClient.KEY_VOL_DOWN)
    }

    private fun connectActiveTv() {
        lastAutoConnectAt = System.currentTimeMillis()
        val s = settingsFlow.value
        when (targetFlow.value) {
            TvTarget.LG -> {
                tclClient.disconnect()
                lgClient.connect(s.lgIp, s.lgClientKey, s.lgUseSecureSocket, findWifiNetwork())
            }
            TvTarget.TCL -> {
                lgClient.disconnect()
                tclClient.connect(activeTclIp())
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun findWifiNetwork(): Network? {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps != null &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    private fun sendWakeForActiveTv() {
        val s = settingsFlow.value
        val isLg = targetFlow.value == TvTarget.LG
        val mac = if (isLg) s.lgMac else s.tclMac
        val ip = if (isLg) s.lgIp else activeTclIp()
        if (mac.isBlank()) {
            Toast.makeText(this, "Add the TV's MAC address in Settings to use Wake TV", Toast.LENGTH_SHORT).show()
            return
        }
        val wifiNet = findWifiNetwork()
        lifecycleScope.launch(Dispatchers.IO) {
            val result = LgWebOsClient.sendWakeOnLan(mac, ip, wifiNet)
            if (isLg) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
                }
                delay(3500)
                withContext(Dispatchers.Main) {
                    if (targetFlow.value == TvTarget.LG) connectActiveTv()
                }
            } else {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "$result — waking TCL screen...", Toast.LENGTH_SHORT).show()
                }
                delay(4500)
                withContext(Dispatchers.Main) {
                    if (!tclClient.isConnected() && ip.isNotBlank()) {
                        tclClient.connect(ip)
                    }
                }
                var connected = false
                repeat(20) {
                    if (tclClient.isConnected()) {
                        connected = true
                        return@repeat
                    }
                    delay(250)
                }
                if (connected) {
                    tclClient.sendKey(AndroidTvClient.KEY_POWER)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "TCL Power command sent", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "Wake packet sent — TV still in deep standby", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun launchAppOnActiveTv(shortcut: AppShortcut) {
        when (targetFlow.value) {
            TvTarget.LG -> {
                if (shortcut.lgAppId.isNotBlank()) {
                    lgClient.launchApp(shortcut.lgAppId)
                }
            }
            TvTarget.TCL -> {
                if (shortcut.tclLaunchUri.isNotBlank()) {
                    tclClient.launchAppLink(shortcut.tclLaunchUri)
                }
            }
        }
    }

    private fun refreshGatewayStatus() {
        val status = checkWifiGateway(this, settingsFlow.value.getflixGatewayIp)
        gatewayStatusFlow.value = status

        val currentGw = detectCurrentWifiGateway(this)
        if (!currentGw.isNullOrBlank()) {
            val prevGw = prefs().getString("last_seen_gw", "") ?: ""
            if (prevGw.isNotBlank() && prevGw != currentGw) {
                if (status is GatewayStatus.Matched) {
                    setTclNeedsRestart(true)
                } else {
                    setTclNeedsRestart(false)
                }
            }
            if (prevGw != currentGw) {
                prefs().edit().putString("last_seen_gw", currentGw).apply()
            }
        }
    }

    private fun isTclPaired(): Boolean = prefs().getBoolean("tcl_paired", false)

    private fun setTclPaired(paired: Boolean) {
        prefs().edit().putBoolean("tcl_paired", paired).apply()
    }

    private fun settingsToJson(s: TvSettings): String {
        val root = JSONObject()
            .put("version", 1)
            .put("lgIp", s.lgIp)
            .put("lgMac", s.lgMac)
            .put("lgClientKey", s.lgClientKey)
            .put("lgUseSecureSocket", s.lgUseSecureSocket)
            .put("tclIp", s.tclIp)
            .put("tclGetflixIp", s.tclGetflixIp)
            .put("tclMac", s.tclMac)
            .put("getflixGatewayIp", s.getflixGatewayIp)
            .put("requireConfirmOnGetflixApps", s.requireConfirmOnGetflixApps)

        val shortcutsObj = JSONObject()
        s.shortcuts.forEach { sc ->
            shortcutsObj.put(
                sc.id,
                JSONObject()
                    .put("lgAppId", sc.lgAppId)
                    .put("tclLaunchUri", sc.tclLaunchUri)
            )
        }
        root.put("shortcuts", shortcutsObj)
        return root.toString(2)
    }

    private fun settingsFromJson(raw: String): TvSettings {
        val root = JSONObject(raw)
        val shortcutsObj = root.optJSONObject("shortcuts")
        val shortcuts = defaultShortcuts().map { def ->
            val saved = shortcutsObj?.optJSONObject(def.id)
            if (saved != null) {
                def.copy(
                    lgAppId = saved.optString("lgAppId", def.lgAppId),
                    tclLaunchUri = migrateBrokenTclLink(saved.optString("tclLaunchUri", def.tclLaunchUri))
                )
            } else {
                def
            }
        }
        return TvSettings(
            lgIp = root.optString("lgIp", ""),
            lgMac = root.optString("lgMac", ""),
            lgClientKey = root.optString("lgClientKey", ""),
            lgUseSecureSocket = root.optBoolean("lgUseSecureSocket", true),
            tclIp = root.optString("tclIp", ""),
            tclGetflixIp = root.optString("tclGetflixIp", ""),
            tclMac = root.optString("tclMac", ""),
            getflixGatewayIp = root.optString("getflixGatewayIp", ""),
            requireConfirmOnGetflixApps = root.optBoolean("requireConfirmOnGetflixApps", true),
            shortcuts = shortcuts
        )
    }

    private fun migrateBrokenTclLink(uri: String): String = when (uri.trim()) {
        "market://launch?id=bbc.iplayer.android" -> "bbciplayer://"
        "market://launch?id=in.startv.hotstar" -> "hotstar://in/home"
        else -> uri
    }

    private fun prefs() = getSharedPreferences("tv_remote_prefs", Context.MODE_PRIVATE)

    private fun loadSettings(): TvSettings {
        val p = prefs()
        var migrated = false
        val shortcuts = defaultShortcuts().map { def ->
            val rawTcl = p.getString("app_tcl_${def.id}", def.tclLaunchUri) ?: def.tclLaunchUri
            val fixedTcl = migrateBrokenTclLink(rawTcl)
            if (fixedTcl != rawTcl) migrated = true
            def.copy(
                lgAppId = p.getString("app_lg_${def.id}", def.lgAppId) ?: def.lgAppId,
                tclLaunchUri = fixedTcl
            )
        }
        if (migrated) {
            val ed = p.edit()
            shortcuts.forEach { ed.putString("app_tcl_${it.id}", it.tclLaunchUri) }
            ed.apply()
        }
        return TvSettings(
            lgIp = p.getString("lg_ip", "") ?: "",
            lgMac = p.getString("lg_mac", "") ?: "",
            lgClientKey = p.getString("lg_key", "") ?: "",
            lgUseSecureSocket = p.getBoolean("lg_secure", true),
            tclIp = p.getString("tcl_ip", "") ?: "",
            tclGetflixIp = p.getString("tcl_getflix_ip", "") ?: "",
            tclMac = p.getString("tcl_mac", "") ?: "",
            getflixGatewayIp = p.getString("getflix_gw", "") ?: "",
            requireConfirmOnGetflixApps = p.getBoolean("getflix_confirm", true),
            shortcuts = shortcuts
        )
    }

    private fun saveSettings(s: TvSettings) {
        val editor = prefs().edit()
            .putString("lg_ip", s.lgIp)
            .putString("lg_mac", s.lgMac)
            .putString("lg_key", s.lgClientKey)
            .putBoolean("lg_secure", s.lgUseSecureSocket)
            .putString("tcl_ip", s.tclIp)
            .putString("tcl_getflix_ip", s.tclGetflixIp)
            .putString("tcl_mac", s.tclMac)
            .putString("getflix_gw", s.getflixGatewayIp)
            .putBoolean("getflix_confirm", s.requireConfirmOnGetflixApps)

        s.shortcuts.forEach { sc ->
            editor.putString("app_lg_${sc.id}", sc.lgAppId)
            editor.putString("app_tcl_${sc.id}", sc.tclLaunchUri)
        }
        editor.apply()
    }

    private fun loadLastTarget(): TvTarget {
        return if (prefs().getString("last_target", "LG") == "TCL") TvTarget.TCL else TvTarget.LG
    }

    private fun saveLastTarget(target: TvTarget) {
        prefs().edit().putString("last_target", target.name).apply()
        TvRemoteWidgetProvider.refreshAll(this)
    }

    companion object {
        const val EXTRA_OPEN_LG_INPUTS = "open_lg_inputs"
    }
}
