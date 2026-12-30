package com.local.tvremote.network

import android.net.Network
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

class AndroidTvClient(
    private val certStore: PairingCertStore,
    private val wifiNetworkProvider: () -> Network? = { null },
    private val isPairedProvider: () -> Boolean = { false },
    private val onPairedSuccess: () -> Unit = {},
    private val onConnected: () -> Unit = {},
    private val onConnectionLost: () -> Unit = {}
) {
    private val _status = MutableStateFlow("Disconnected")
    val status: StateFlow<String> = _status

    private val _awaitingPin = MutableStateFlow(false)
    val awaitingPin: StateFlow<Boolean> = _awaitingPin

    private val remoteExecutor = Executors.newSingleThreadExecutor()
    private val sendExecutor = Executors.newSingleThreadExecutor()
    private val pairingExecutor = Executors.newSingleThreadExecutor()

    private val writeLock = Any()
    private val sessionGen = AtomicInteger(0)
    private val shouldStayConnected = AtomicBoolean(false)

    @Volatile private var remoteSocket: SSLSocket? = null
    @Volatile private var remoteOut: OutputStream? = null
    @Volatile private var connected = false
    @Volatile private var currentHost: String = ""

    @Volatile private var pendingAction: (() -> Unit)? = null
    @Volatile private var pendingActionAt: Long = 0L

    @Volatile private var pairingSocket: SSLSocket? = null
    @Volatile private var pairingServerCert: X509Certificate? = null
    @Volatile private var pairingHost: String = ""

    fun isConnected(): Boolean = connected && remoteSocket?.isClosed == false

    fun connect(ip: String) {
        val host = ip.trim()
        if (host.isEmpty()) {
            disconnect()
            _status.value = "Set TCL IP in Settings"
            return
        }
        currentHost = host
        shouldStayConnected.set(true)
        val gen = sessionGen.incrementAndGet()
        closeRemoteSocketQuietly()

        remoteExecutor.execute {
            runConnectionLoop(host, gen)
        }
    }

    fun pauseReconnect() {
        shouldStayConnected.set(false)
        sessionGen.incrementAndGet()
        closeRemoteSocketQuietly()
        if (!_awaitingPin.value) {
            _status.value = "Disconnected"
        }
    }

    fun disconnect() {
        shouldStayConnected.set(false)
        pendingAction = null
        sessionGen.incrementAndGet()
        closeRemoteSocketQuietly()
        _status.value = "Disconnected"
    }

    private fun runConnectionLoop(host: String, gen: Int) {
        var attempt = 0
        while (shouldStayConnected.get() && sessionGen.get() == gen && !_awaitingPin.value) {
            val wasConnected = tryConnectAndRead(host, gen)
            if (!shouldStayConnected.get() || sessionGen.get() != gen || _awaitingPin.value) break

            if (wasConnected) {
                attempt = 0
                onConnectionLost()
            } else {
                attempt++
            }

            val delayMs = when {
                attempt <= 1 -> 1500L
                attempt == 2 -> 3000L
                else -> 5000L
            }
            if (!sleepInterruptibly(delayMs, gen)) break
        }
    }

    private fun tryConnectAndRead(host: String, gen: Int): Boolean {
        var reachedConnected = false
        try {
            if (sessionGen.get() != gen) return false
            _status.value = if (isPairedProvider()) "Connecting to $host..." else "Connecting to TCL ($host)..."

            val sslSocket = openTlsSocket(host, REMOTE_PORT, 5000)
            if (sessionGen.get() != gen) {
                runCatching { sslSocket.close() }
                return false
            }

            sslSocket.soTimeout = 0
            remoteSocket = sslSocket
            remoteOut = sslSocket.outputStream

            val input = sslSocket.inputStream
            while (shouldStayConnected.get() && sessionGen.get() == gen) {
                val frame = readFrame(input)
                val fields = parseFields(frame)

                if (fields.containsKey(1)) {
                    // remote_configure received -> send our configuration
                    writeRemoteFrame(buildRemoteConfigure())
                }
                if (fields.containsKey(2)) {
                    // remote_set_active received -> confirm active & mark connected
                    writeRemoteFrame(buildRemoteSetActive())
                    if (!connected) {
                        connected = true
                        reachedConnected = true
                        _status.value = "TCL Connected"
                        onPairedSuccess()
                        onConnected()
                        replayPendingActionIfFresh()
                    }
                }
                if (fields.containsKey(8)) {
                    // remote_ping_request -> echo val1 immediately to keep connection alive
                    val pingBytes = fields[8]?.firstOrNull()?.bytes
                    val pingVal = if (pingBytes != null) {
                        parseFields(pingBytes)[1]?.firstOrNull()?.varint ?: 0L
                    } else {
                        0L
                    }
                    writeRemoteFrame(buildRemotePingResponse(pingVal))
                }
            }
        } catch (e: Exception) {
            if (sessionGen.get() != gen || !shouldStayConnected.get()) {
                closeRemoteSocketQuietly()
                return reachedConnected
            }
            _status.value = classifyConnectionError(e, reachedConnected)
        } finally {
            closeRemoteSocketQuietly()
        }
        return reachedConnected
    }

    private fun classifyConnectionError(e: Exception, wasConnected: Boolean): String {
        val msg = e.message.orEmpty().lowercase()
        val certRejected = e is SSLHandshakeException && (
            msg.contains("bad_certificate") ||
                msg.contains("certificate_unknown") ||
                msg.contains("handshake_failure") ||
                msg.contains("alert")
            )
        return when {
            certRejected && !isPairedProvider() ->
                "TCL not paired yet — tap Pair TCL in Settings"
            e is ConnectException ||
                e is SocketTimeoutException ||
                e is NoRouteToHostException ||
                e is UnknownHostException ->
                "TCL in standby / unreachable"
            wasConnected || e is EOFException ->
                "TCL connection lost — reconnecting..."
            isPairedProvider() ->
                "TCL in standby / unreachable"
            else ->
                "TCL unreachable (${e.message ?: "check power/Wi-Fi"})"
        }
    }

    private fun openTlsSocket(host: String, port: Int, timeoutMs: Int): SSLSocket {
        val sslContext = certStore.createSslContext()
        val wifiNet = wifiNetworkProvider()

        if (wifiNet != null) {
            try {
                return createWrappedTlsSocket(sslContext, wifiNet.socketFactory.createSocket(), host, port, timeoutMs)
            } catch (_: Exception) {
                // Fall back to default socket if Wi-Fi binding is rejected by the OS
            }
        }
        return createWrappedTlsSocket(sslContext, Socket(), host, port, timeoutMs)
    }

    private fun createWrappedTlsSocket(
        sslContext: javax.net.ssl.SSLContext,
        plain: Socket,
        host: String,
        port: Int,
        timeoutMs: Int
    ): SSLSocket {
        try {
            plain.keepAlive = true
            plain.tcpNoDelay = true
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            val ssl = sslContext.socketFactory.createSocket(plain, host, port, true) as SSLSocket
            ssl.keepAlive = true
            ssl.tcpNoDelay = true
            ssl.soTimeout = timeoutMs
            ssl.startHandshake()
            return ssl
        } catch (e: Exception) {
            runCatching { plain.close() }
            throw e
        }
    }

    private fun closeRemoteSocketQuietly() {
        connected = false
        val sock = remoteSocket
        remoteSocket = null
        remoteOut = null
        runCatching { sock?.close() }
    }

    private fun sleepInterruptibly(totalMs: Long, gen: Int): Boolean {
        var remaining = totalMs
        while (remaining > 0) {
            if (!shouldStayConnected.get() || sessionGen.get() != gen || _awaitingPin.value) return false
            val step = minOf(200L, remaining)
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                return false
            }
            remaining -= step
        }
        return true
    }

    private fun writeRemoteFrame(payload: ByteArray) {
        val out = remoteOut ?: throw IOException("Not connected")
        synchronized(writeLock) {
            writeFrame(out, payload)
        }
    }

    private fun queueAndTriggerReconnect(action: () -> Unit) {
        pendingAction = action
        pendingActionAt = System.currentTimeMillis()
        val host = currentHost
        if (host.isNotBlank() && !_awaitingPin.value) {
            connect(host)
        }
    }

    private fun replayPendingActionIfFresh() {
        val action = pendingAction ?: return
        val age = System.currentTimeMillis() - pendingActionAt
        pendingAction = null
        if (age <= 6000L) {
            sendExecutor.execute { runCatching { action() } }
        }
    }

    fun sendKey(keyCode: Int) {
        val action = {
            writeRemoteFrame(buildKeyInject(keyCode, DIR_SHORT))
        }
        sendExecutor.execute {
            if (!isConnected()) {
                queueAndTriggerReconnect(action)
                return@execute
            }
            try {
                action()
            } catch (_: Exception) {
                closeRemoteSocketQuietly()
                queueAndTriggerReconnect(action)
            }
        }
    }

    fun sendLongKey(keyCode: Int, holdMs: Long = 2000L) {
        val action = {
            writeRemoteFrame(buildKeyInject(keyCode, DIR_START_LONG))
            Thread.sleep(holdMs)
            writeRemoteFrame(buildKeyInject(keyCode, DIR_END_LONG))
        }
        sendExecutor.execute {
            if (!isConnected()) {
                queueAndTriggerReconnect(action)
                return@execute
            }
            try {
                action()
            } catch (_: Exception) {
                closeRemoteSocketQuietly()
                queueAndTriggerReconnect(action)
            }
        }
    }

    fun launchAppLink(uri: String) {
        val clean = uri.trim()
        if (clean.isEmpty()) return
        val action = {
            writeRemoteFrame(buildAppLinkLaunch(clean))
        }
        sendExecutor.execute {
            if (!isConnected()) {
                queueAndTriggerReconnect(action)
                return@execute
            }
            try {
                action()
            } catch (_: Exception) {
                closeRemoteSocketQuietly()
                queueAndTriggerReconnect(action)
            }
        }
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        val action = {
            for (ch in text) {
                val code = charToAndroidKeyCode(ch)
                if (code != null) {
                    writeRemoteFrame(buildKeyInject(code, DIR_SHORT))
                    Thread.sleep(35)
                }
            }
            writeRemoteFrame(buildKeyInject(KEY_ENTER, DIR_SHORT))
        }
        sendExecutor.execute {
            if (!isConnected()) {
                queueAndTriggerReconnect(action)
                return@execute
            }
            try {
                action()
            } catch (_: Exception) {
                closeRemoteSocketQuietly()
                queueAndTriggerReconnect(action)
            }
        }
    }

    // --- PAIRING (PORT 6467) ---

    fun startPairing(ip: String) {
        val host = ip.trim()
        if (host.isEmpty()) {
            _status.value = "Enter TCL IP first"
            return
        }
        cancelPairing()
        disconnect()
        pairingHost = host

        pairingExecutor.execute {
            try {
                _status.value = "Starting pairing with $host..."
                val sslSocket = openTlsSocket(host, PAIRING_PORT, 10000)
                sslSocket.soTimeout = 30000
                pairingSocket = sslSocket
                pairingServerCert = sslSocket.session.peerCertificates.firstOrNull() as? X509Certificate
                    ?: throw IOException("TV did not present a certificate")

                val out = sslSocket.outputStream
                val input = sslSocket.inputStream

                // 1. Pairing request
                writeFrame(out, buildPairingRequest())
                val reqAck = parseFields(readFrame(input))
                ensurePairingOk(reqAck, 11, "Pairing request rejected")

                // 2. Pairing options
                writeFrame(out, buildPairingOption())
                val optResp = parseFields(readFrame(input))
                ensurePairingOk(optResp, 20, "Pairing options rejected")

                // 3. Pairing configuration
                writeFrame(out, buildPairingConfiguration())
                val cfgAck = parseFields(readFrame(input))
                ensurePairingOk(cfgAck, 31, "Pairing config rejected")

                _awaitingPin.value = true
                _status.value = "Enter 6-character code shown on TCL TV"
            } catch (e: Exception) {
                closePairingSocketQuietly()
                _awaitingPin.value = false
                _status.value = "TCL pairing error: ${e.message ?: "failed"}"
            }
        }
    }

    fun submitPairingPin(rawPin: String) {
        val pin = rawPin.trim().uppercase()
        if (pin.length != 6 || !pin.all { it in '0'..'9' || it in 'A'..'F' }) {
            _status.value = "Code must be 6 hex characters (0-9, A-F)"
            return
        }

        pairingExecutor.execute {
            val sock = pairingSocket
            val serverCert = pairingServerCert
            if (sock == null || sock.isClosed || serverCert == null) {
                _awaitingPin.value = false
                _status.value = "Pairing timed out — tap Pair TCL again"
                return@execute
            }

            try {
                val pinBytes = hexToBytes(pin)
                val clientPub = certStore.clientCertificate.publicKey as RSAPublicKey
                val serverPub = serverCert.publicKey as RSAPublicKey

                val digest = MessageDigest.getInstance("SHA-256").apply {
                    update(unsignedBytes(clientPub.modulus))
                    update(unsignedBytes(clientPub.publicExponent))
                    update(unsignedBytes(serverPub.modulus))
                    update(unsignedBytes(serverPub.publicExponent))
                    update(pinBytes, 1, 2)
                }.digest()

                if (digest[0] != pinBytes[0]) {
                    _status.value = "Code mismatch — check TV screen and try again"
                    return@execute
                }

                writeFrame(sock.outputStream, buildPairingSecret(digest))
                val secretAck = parseFields(readFrame(sock.inputStream))
                ensurePairingOk(secretAck, 41, "TV rejected pairing code")

                closePairingSocketQuietly()
                _awaitingPin.value = false
                onPairedSuccess()
                _status.value = "TCL Paired! Connecting..."
                connect(pairingHost)
            } catch (e: Exception) {
                closePairingSocketQuietly()
                _awaitingPin.value = false
                _status.value = "Pairing failed: ${e.message ?: "try again"}"
            }
        }
    }

    fun cancelPairing() {
        _awaitingPin.value = false
        closePairingSocketQuietly()
    }

    private fun closePairingSocketQuietly() {
        val sock = pairingSocket
        pairingSocket = null
        pairingServerCert = null
        runCatching { sock?.close() }
    }

    private fun ensurePairingOk(fields: Map<Int, List<ProtoField>>, expectedField: Int, errMsg: String) {
        val status = fields[2]?.firstOrNull()?.varint ?: -1L
        if (status != 200L || !fields.containsKey(expectedField)) {
            throw IOException("$errMsg (status$status)")
        }
    }

    // --- PROTOBUF BUILDERS ---

    private fun buildPairingRequest(): ByteArray {
        val inner = ProtoWriter().apply {
            writeString(1, "com.local.tvremote")
            writeString(2, "TV Remote")
        }.toByteArray()
        return ProtoWriter().apply {
            writeVarintField(1, 2)
            writeVarintField(2, 200)
            writeBytesField(10, inner)
        }.toByteArray()
    }

    private fun buildPairingOption(): ByteArray {
        val encoding = ProtoWriter().apply {
            writeVarintField(1, 3) // HEXADECIMAL
            writeVarintField(2, 6) // 6 chars
        }.toByteArray()
        val option = ProtoWriter().apply {
            writeBytesField(1, encoding)
            writeVarintField(3, 1) // ROLE_TYPE_INPUT
        }.toByteArray()
        return ProtoWriter().apply {
            writeVarintField(1, 2)
            writeVarintField(2, 200)
            writeBytesField(20, option)
        }.toByteArray()
    }

    private fun buildPairingConfiguration(): ByteArray {
        val encoding = ProtoWriter().apply {
            writeVarintField(1, 3)
            writeVarintField(2, 6)
        }.toByteArray()
        val cfg = ProtoWriter().apply {
            writeBytesField(1, encoding)
            writeVarintField(2, 1)
        }.toByteArray()
        return ProtoWriter().apply {
            writeVarintField(1, 2)
            writeVarintField(2, 200)
            writeBytesField(30, cfg)
        }.toByteArray()
    }

    private fun buildPairingSecret(digest: ByteArray): ByteArray {
        val secret = ProtoWriter().apply {
            writeBytesField(1, digest)
        }.toByteArray()
        return ProtoWriter().apply {
            writeVarintField(1, 2)
            writeVarintField(2, 200)
            writeBytesField(40, secret)
        }.toByteArray()
    }

    private fun buildRemoteConfigure(): ByteArray {
        val deviceInfo = ProtoWriter().apply {
            writeString(1, "Phone")
            writeString(2, "Local")
            writeVarintField(3, 1)
            writeString(4, "1")
            writeString(5, "com.local.tvremote")
            writeString(6, "1.0")
        }.toByteArray()
        val cfg = ProtoWriter().apply {
            writeVarintField(1, 622)
            writeBytesField(2, deviceInfo)
        }.toByteArray()
        return ProtoWriter().apply {
            writeBytesField(1, cfg)
        }.toByteArray()
    }

    private fun buildRemoteSetActive(): ByteArray {
        val active = ProtoWriter().apply {
            writeVarintField(1, 622)
        }.toByteArray()
        return ProtoWriter().apply {
            writeBytesField(2, active)
        }.toByteArray()
    }

    private fun buildRemotePingResponse(val1: Long): ByteArray {
        val resp = ProtoWriter().apply {
            writeVarintField(1, val1)
        }.toByteArray()
        return ProtoWriter().apply {
            writeBytesField(9, resp)
        }.toByteArray()
    }

    private fun buildKeyInject(keyCode: Int, direction: Int): ByteArray {
        val key = ProtoWriter().apply {
            writeVarintField(1, keyCode.toLong())
            writeVarintField(2, direction.toLong())
        }.toByteArray()
        return ProtoWriter().apply {
            writeBytesField(10, key)
        }.toByteArray()
    }

    private fun buildAppLinkLaunch(uri: String): ByteArray {
        val launch = ProtoWriter().apply {
            writeString(1, uri)
        }.toByteArray()
        return ProtoWriter().apply {
            writeBytesField(90, launch)
        }.toByteArray()
    }

    // --- WIRE FRAMING & PROTO HELPERS ---

    private fun writeFrame(out: OutputStream, payload: ByteArray) {
        val header = ByteArrayOutputStream()
        writeRawVarint(header, payload.size.toLong())
        out.write(header.toByteArray())
        out.write(payload)
        out.flush()
    }

    private fun readFrame(input: InputStream): ByteArray {
        val len = readStreamVarint(input)
        if (len < 0 || len > 1_048_576) {
            throw IOException("Invalid frame length: $len")
        }
        val buf = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val read = input.read(buf, offset, len - offset)
            if (read == -1) throw EOFException("Stream closed mid-frame")
            offset += read
        }
        return buf
    }

    private fun readStreamVarint(input: InputStream): Int {
        var result = 0
        var shift = 0
        while (shift < 32) {
            val b = input.read()
            if (b == -1) throw EOFException("Stream closed")
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw IOException("Malformed varint")
    }

    private fun writeRawVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }

    private data class ProtoField(val varint: Long? = null, val bytes: ByteArray? = null)

    private fun parseFields(data: ByteArray): Map<Int, List<ProtoField>> {
        val result = mutableMapOf<Int, MutableList<ProtoField>>()
        var idx = 0
        while (idx < data.size) {
            val (tag, afterTag) = readBufferVarint(data, idx)
            idx = afterTag
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (wireType) {
                0 -> {
                    val (v, next) = readBufferVarint(data, idx)
                    idx = next
                    result.getOrPut(fieldNum) { mutableListOf() }.add(ProtoField(varint = v))
                }
                1 -> idx += 8
                2 -> {
                    val (len, start) = readBufferVarint(data, idx)
                    val end = (start + len.toInt()).coerceAtMost(data.size)
                    val slice = data.copyOfRange(start, end)
                    idx = end
                    result.getOrPut(fieldNum) { mutableListOf() }.add(ProtoField(bytes = slice))
                }
                5 -> idx += 4
                else -> break
            }
        }
        return result
    }

    private fun readBufferVarint(data: ByteArray, start: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var i = start
        while (i < data.size && shift < 64) {
            val b = data[i].toInt() and 0xFF
            i++
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return Pair(result, i)
            shift += 7
        }
        return Pair(result, i)
    }

    private inner class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarintField(fieldNumber: Int, value: Long) {
            writeRawVarint(out, ((fieldNumber shl 3) or 0).toLong())
            writeRawVarint(out, value)
        }

        fun writeBytesField(fieldNumber: Int, bytes: ByteArray) {
            writeRawVarint(out, ((fieldNumber shl 3) or 2).toLong())
            writeRawVarint(out, bytes.size.toLong())
            out.write(bytes)
        }

        fun writeString(fieldNumber: Int, text: String) {
            writeBytesField(fieldNumber, text.toByteArray(Charsets.UTF_8))
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun unsignedBytes(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun charToAndroidKeyCode(ch: Char): Int? = when (ch.lowercaseChar()) {
        in 'a'..'z' -> 29 + (ch.lowercaseChar() - 'a')
        in '0'..'9' -> 7 + (ch - '0')
        ' ' -> 62
        '.' -> 56
        ',' -> 55
        '-' -> 69
        '/' -> 76
        '@' -> 77
        else -> null
    }

    companion object {
        private const val REMOTE_PORT = 6466
        private const val PAIRING_PORT = 6467

        private const val DIR_START_LONG = 1
        private const val DIR_END_LONG = 2
        private const val DIR_SHORT = 3

        const val KEY_HOME = 3
        const val KEY_BACK = 4
        const val KEY_UP = 19
        const val KEY_DOWN = 20
        const val KEY_LEFT = 21
        const val KEY_RIGHT = 22
        const val KEY_CENTER = 23
        const val KEY_VOL_UP = 24
        const val KEY_VOL_DOWN = 25
        const val KEY_POWER = 26
        const val KEY_ENTER = 66
        const val KEY_FAST_FORWARD = 90
        const val KEY_REWIND = 89
        const val KEY_PLAY = 126
        const val KEY_PAUSE = 127
        const val KEY_MUTE = 164
        const val KEY_CAPTIONS = 175
        const val KEY_INPUT = 178
    }
}
