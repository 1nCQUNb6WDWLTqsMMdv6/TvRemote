package com.local.tvremote.network

import android.net.Network
import com.local.tvremote.model.InstalledTvApp
import com.local.tvremote.model.LgInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class LgWebOsClient(
    private val onClientKeyReceived: (String) -> Unit,
    private val onInstalledApps: (List<InstalledTvApp>) -> Unit,
    private val onExternalInputs: (List<LgInput>) -> Unit = {}
) {
    private val _status = MutableStateFlow("Disconnected")
    val status: StateFlow<String> = _status

    private val client: OkHttpClient = buildLocalLanClient()
    private var mainSocket: WebSocket? = null
    private var pointerSocket: WebSocket? = null
    private val nextId = AtomicInteger(1)
    private var appsRequestId: String? = null
    private var inputsRequestId: String? = null
    private var pointerRequestId: String? = null
    private var currentKey: String = ""

    @Volatile private var isRegistered = false
    @Volatile private var pointerReady = false
    @Volatile private var pendingMainAction: (() -> Unit)? = null
    @Volatile private var pendingMainActionAt: Long = 0L
    @Volatile private var pendingPointerButton: String? = null
    @Volatile private var pendingPointerButtonAt: Long = 0L

    fun isConnected(): Boolean = isRegistered && mainSocket != null

    fun connect(
        ip: String,
        savedClientKey: String,
        useSecure: Boolean = true,
        @Suppress("UNUSED_PARAMETER") wifiNetwork: Network? = null
    ) {
        disconnect()
        val host = ip.trim()
        if (host.isEmpty()) {
            _status.value = "Set LG IP in Settings"
            return
        }
        currentKey = savedClientKey
        val url = if (useSecure) "wss://$host:3001" else "ws://$host:3000"
        _status.value = "Connecting to $host..."

        val request = Request.Builder().url(url).build()
        mainSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== mainSocket) return
                _status.value = "Approve prompt on LG TV..."
                sendRegister(webSocket, currentKey)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== mainSocket) return
                runCatching { handleMessage(text) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== mainSocket) return
                isRegistered = false
                pointerReady = false
                _status.value = "LG error: ${t.message ?: "connection failed"}"
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== mainSocket) return
                isRegistered = false
                pointerReady = false
                _status.value = "Disconnected"
            }
        })
    }

    fun disconnect() {
        isRegistered = false
        pointerReady = false
        pendingMainAction = null
        pendingPointerButton = null
        pointerSocket?.close(1000, "Closing")
        pointerSocket = null
        val old = mainSocket
        mainSocket = null
        old?.close(1000, "Closing")
    }

    private fun sendRegister(ws: WebSocket, savedKey: String) {
        val permissions = JSONArray(
            listOf(
                "LAUNCH",
                "LAUNCH_WEBAPP",
                "APP_TO_APP",
                "CONTROL_AUDIO",
                "CONTROL_POWER",
                "CONTROL_INPUT_TEXT",
                "CONTROL_INPUT_MEDIA_PLAYBACK",
                "CONTROL_MOUSE_AND_KEYBOARD",
                "READ_INSTALLED_APPS",
                "READ_INPUT_DEVICE_LIST",
                "CONTROL_INPUT_TV"
            )
        )
        val manifest = JSONObject()
            .put("manifestVersion", 1)
            .put("permissions", permissions)

        val payload = JSONObject()
            .put("pairingType", "PROMPT")
            .put("manifest", manifest)
        if (savedKey.isNotBlank()) {
            payload.put("client-key", savedKey)
        }

        val frame = JSONObject()
            .put("type", "register")
            .put("id", "reg_${nextId.getAndIncrement()}")
            .put("payload", payload)
        ws.send(frame.toString())
    }

    private fun sendRequest(uri: String, payload: JSONObject = JSONObject()): String? {
        val ws = mainSocket ?: return null
        val id = "req_${nextId.getAndIncrement()}"
        val msg = JSONObject()
            .put("type", "request")
            .put("id", id)
            .put("uri", uri)
            .put("payload", payload)
        ws.send(msg.toString())
        return id
    }

    private fun sendOrQueueMain(action: () -> Unit) {
        if (isRegistered && mainSocket != null) {
            action()
        } else {
            pendingMainAction = action
            pendingMainActionAt = System.currentTimeMillis()
        }
    }

    private fun handleMessage(text: String) {
        val json = JSONObject(text)
        val type = json.optString("type")
        val id = json.optString("id")
        val payload = json.optJSONObject("payload")

        when (type) {
            "registered" -> {
                val key = payload?.optString("client-key").orEmpty()
                if (key.isNotEmpty() && key != currentKey) {
                    currentKey = key
                    onClientKeyReceived(key)
                }
                isRegistered = true
                _status.value = "LG Connected"

                val queued = pendingMainAction
                val age = System.currentTimeMillis() - pendingMainActionAt
                pendingMainAction = null
                if (queued != null && age <= 6000L) {
                    queued()
                }

                pointerRequestId = sendRequest("ssap://com.webos.service.networkinput/getPointerInputSocket")
            }

            "response" -> {
                if (id == pointerRequestId) {
                    val socketPath = payload?.optString("socketPath").orEmpty()
                    if (socketPath.isNotEmpty()) openPointerSocket(socketPath)
                } else if (id == appsRequestId) {
                    val arr = payload?.optJSONArray("launchPoints") ?: return
                    val apps = buildList {
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val appId = obj.optString("id")
                            val title = obj.optString("title", appId)
                            if (appId.isNotEmpty()) add(InstalledTvApp(title, appId))
                        }
                    }.sortedBy { it.title.lowercase() }
                    onInstalledApps(apps)
                } else if (id == inputsRequestId) {
                    val arr = payload?.optJSONArray("devices")
                    val inputs = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val obj = arr.optJSONObject(i) ?: continue
                                val inputId = obj.optString("id")
                                val rawLabel = obj.optString("label").trim()
                                val label = if (rawLabel.isNotEmpty()) rawLabel else inputId
                                val connected = obj.optBoolean("connected", false)
                                if (inputId.isNotEmpty()) add(LgInput(inputId, label, connected))
                            }
                        }
                    }
                    onExternalInputs(inputs)
                }
            }

            "error" -> {
                val err = json.optString("error", "Unknown LG error")
                _status.value = "LG: $err"
            }
        }
    }

    private fun openPointerSocket(url: String) {
        pointerReady = false
        pointerSocket?.close(1000, "Reconnect")
        val req = Request.Builder().url(url).build()
        pointerSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== pointerSocket) return
                pointerReady = true
                val queuedBtn = pendingPointerButton
                val age = System.currentTimeMillis() - pendingPointerButtonAt
                pendingPointerButton = null
                if (queuedBtn != null && age <= 6000L) {
                    webSocket.send("type:button\nname:$queuedBtn\n\n")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === pointerSocket) pointerReady = false
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === pointerSocket) pointerReady = false
            }
        })
    }

    fun sendButton(name: String) {
        val ps = pointerSocket
        if (pointerReady && ps != null) {
            ps.send("type:button\nname:$name\n\n")
        } else {
            pendingPointerButton = name
            pendingPointerButtonAt = System.currentTimeMillis()
        }
    }

    fun volumeUp() { sendOrQueueMain { sendRequest("ssap://audio/volumeUp") } }
    fun volumeDown() { sendOrQueueMain { sendRequest("ssap://audio/volumeDown") } }
    fun mute() { sendButton("MUTE") }
    fun captions() { sendButton("CC") }
    fun powerOff() { sendOrQueueMain { sendRequest("ssap://system/turnOff") } }

    fun mediaPlay() { sendOrQueueMain { sendRequest("ssap://media.controls/play") } }
    fun mediaPause() { sendOrQueueMain { sendRequest("ssap://media.controls/pause") } }
    fun mediaRewind() { sendOrQueueMain { sendRequest("ssap://media.controls/rewind") } }
    fun mediaFastForward() { sendOrQueueMain { sendRequest("ssap://media.controls/fastForward") } }

    fun launchApp(appId: String) {
        sendOrQueueMain {
            sendRequest("ssap://com.webos.applicationManager/launch", JSONObject().put("id", appId))
        }
    }

    fun insertText(text: String) {
        sendOrQueueMain {
            sendRequest("ssap://com.webos.service.ime/insertText", JSONObject().put("text", text).put("replace", 0))
        }
    }

    fun sendEnterKey() {
        sendOrQueueMain { sendRequest("ssap://com.webos.service.ime/sendEnterKey") }
    }

    fun scanInstalledApps() {
        appsRequestId = sendRequest("ssap://com.webos.applicationManager/listLaunchPoints")
    }

    fun fetchExternalInputs() {
        inputsRequestId = sendRequest("ssap://tv/getExternalInputList")
    }

    fun switchInput(inputId: String) {
        sendRequest("ssap://tv/switchInput", JSONObject().put("inputId", inputId))
    }

    companion object {
        fun sendWakeOnLan(
            macAddress: String,
            targetIp: String = "",
            wifiNetwork: Network? = null
        ): String {
            val clean = macAddress.replace(":", "").replace("-", "").trim()
            if (clean.length != 12 || !clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                return "Invalid MAC address (need 12 hex characters)"
            }
            val macBytes = ByteArray(6) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            val magic = ByteArray(6 + 16 * 6)
            for (i in 0 until 6) magic[i] = 0xFF.toByte()
            for (i in 0 until 16) System.arraycopy(macBytes, 0, magic, 6 + i * 6, 6)

            val targets = buildSet {
                val parts = targetIp.trim().split(".")
                if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
                    add("${parts[0]}.${parts[1]}.${parts[2]}.255")
                }
                add("255.255.255.255")
            }
            val ports = listOf(9, 7)

            return try {
                var sentCount = 0
                var boundToWifi = false
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    if (wifiNetwork != null) {
                        boundToWifi = runCatching { wifiNetwork.bindSocket(socket) }.isSuccess
                    }
                    repeat(3) { attempt ->
                        for (host in targets) {
                            val address = InetAddress.getByName(host)
                            for (port in ports) {
                                val ok = runCatching {
                                    socket.send(DatagramPacket(magic, magic.size, address, port))
                                }.isSuccess
                                if (ok) sentCount++
                            }
                        }
                        if (attempt < 2) Thread.sleep(40)
                    }
                }
                if (sentCount == 0 && boundToWifi) {
                    DatagramSocket().use { socket ->
                        socket.broadcast = true
                        for (host in targets) {
                            val address = InetAddress.getByName(host)
                            for (port in ports) {
                                runCatching {
                                    socket.send(DatagramPacket(magic, magic.size, address, port))
                                    sentCount++
                                }
                            }
                        }
                    }
                }
                val primary = targets.first()
                if (sentCount > 0) "Wake signal sent to $primary"
                else "Wake blocked — check VPN/AdGuard LAN bypass"
            } catch (e: Exception) {
                "Wake failed: ${e.message ?: "network error"}"
            }
        }

        private fun buildLocalLanClient(): OkHttpClient {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            })
            val ssl = SSLContext.getInstance("TLS").apply {
                init(null, trustAll, SecureRandom())
            }
            return OkHttpClient.Builder()
                .sslSocketFactory(ssl.socketFactory, trustAll[0] as X509TrustManager)
                .hostnameVerifier { _, _ -> true }
                .pingInterval(20, TimeUnit.SECONDS)
                .connectTimeout(5, TimeUnit.SECONDS)
                .build()
        }
    }
}
