package com.local.tvremote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import com.local.tvremote.model.TvSettings
import com.local.tvremote.model.TvTarget
import com.local.tvremote.model.defaultShortcuts
import com.local.tvremote.network.AndroidTvClient
import com.local.tvremote.network.LgWebOsClient
import com.local.tvremote.network.PairingCertStore
import com.local.tvremote.ui.RemoteScreen
import com.local.tvremote.ui.SettingsScreen
import com.local.tvremote.ui.checkWifiGateway
import kotlinx.coroutines.Dispatchers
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
    private var lastAutoConnectAt = 0L
    private var pendingExportJson: String? = null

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
            }
        )
        tclClient = AndroidTvClient(certStore)

        settingsFlow.value = loadSettings()
        targetFlow.value = loadLastTarget()
        refreshGatewayStatus()

        setContent {
            val settings by settingsFlow.collectAsState()
            val target by targetFlow.collectAsState()
            val showSettings by showSettingsFlow.collectAsState()
            val gatewayStatus by gatewayStatusFlow.collectAsState()
            val lgStatus by lgClient.status.collectAsState()
            val tclStatus by tclClient.status.collectAsState()
            val tclAwaitingPin by tclClient.awaitingPin.collectAsState()
            val lgInstalledApps by lgAppsFlow.collectAsState()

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
                                    lgClient.connect(ip, settingsFlow.value.lgClientKey, settingsFlow.value.lgUseSecureSocket)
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
                        onOpenSettings = {
                            refreshGatewayStatus()
                            showSettingsFlow.value = true
                        },
                        onReconnect = {
                            refreshGatewayStatus()
                            connectActiveTv()
                        },
                        onWakeOnLan = { sendWakeForActiveTv() },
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
                        onLaunchApp = { shortcut -> launchAppOnActiveTv(shortcut) }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshGatewayStatus()
        if (!showSettingsFlow.value && !tclClient.awaitingPin.value) {
            val now = System.currentTimeMillis()
            if (now - lastAutoConnectAt > 1500L) {
                connectActiveTv()
            }
        }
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
                lgClient.connect(s.lgIp, s.lgClientKey, s.lgUseSecureSocket)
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
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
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
        gatewayStatusFlow.value = checkWifiGateway(this, settingsFlow.value.getflixGatewayIp)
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
                    tclLaunchUri = saved.optString("tclLaunchUri", def.tclLaunchUri)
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

    private fun prefs() = getSharedPreferences("tv_remote_prefs", Context.MODE_PRIVATE)

    private fun loadSettings(): TvSettings {
        val p = prefs()
        val shortcuts = defaultShortcuts().map { def ->
            def.copy(
                lgAppId = p.getString("app_lg_${def.id}", def.lgAppId) ?: def.lgAppId,
                tclLaunchUri = p.getString("app_tcl_${def.id}", def.tclLaunchUri) ?: def.tclLaunchUri
            )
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
    }
}
