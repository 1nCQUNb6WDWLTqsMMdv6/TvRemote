package com.local.tvremote.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

class AndroidTvClient(private val certStore: PairingCertStore) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()

    private val _status = MutableStateFlow("Disconnected")
    val status: StateFlow<String> = _status

    private val _awaitingPin = MutableStateFlow(false)
    val awaitingPin: StateFlow<Boolean> = _awaitingPin

    private var remoteSocket: SSLSocket? = null
    private var remoteOut: OutputStream? = null
    private var remoteJob: Job? = null

    private var pairingSocket: SSLSocket? = null
    private var pairingIn: InputStream? = null
    private var pairingOut: OutputStream? = null
    private var pairingServerCert: X509Certificate? = null
    private var pairingHost: String = ""
    private var pairingJob: Job? = null

    fun connect(ip: String) {
        disconnect()
        val host = ip.trim()
        if (host.isEmpty()) {
            _status.value = "Set TCL IP in Settings"
            return
        }

        _status.value = "Connecting to $host..."
        remoteJob = scope.launch {
            try {
                val sslContext = certStore.createSslContext()
                val socket = sslContext.socketFactory.createSocket() as SSLSocket
                socket.connect(InetSocketAddress(host, 6466), 6000)
                socket.startHandshake()

                remoteSocket = socket
                val input = socket.inputStream
                val output = socket.outputStream
                remoteOut = output

                while (isActive && !socket.isClosed) {
                    val raw = readFramedMessage(input) ?: break
                    val fields = parseFields(raw)

                    when {
                        fields.any { it.number == 1 } -> {
                            sendRemoteMessage(output, buildRemoteConfigure())
                        }
                        fields.any { it.number == 2 } -> {
                            sendRemoteMessage(output, buildRemoteSetActive(622))
                            _status.value = "TCL Connected"
                        }
                        fields.any { it.number == 8 } -> {
                            val pingPayload = fields.first { it.number == 8 }.bytes
                            val val1 = parseFields(pingPayload).firstOrNull { it.number == 1 }?.varint ?: 0L
                            sendRemoteMessage(output, buildRemotePingResponse(val1))
                        }
                        fields.any { it.number == 40 } -> {
                            _status.value = "TCL Connected"
                        }
                    }
                }

                if (_status.value == "TCL Connected" || _status.value.startsWith("Connecting")) {
                    _status.value = "TCL Disconnected"
                }
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                _status.value = if (msg.contains("handshake", ignoreCase = true) ||
                    msg.contains("reset", ignoreCase = true) ||
                    msg.contains("closed", ignoreCase = true)
                ) {
                    "TCL not paired yet — tap Pair TCL in Settings"
                } else {
                    "TCL error: ${msg.ifEmpty { "connection failed" }}"
                }
            } finally {
                closeRemoteOnly()
            }
        }
    }

    fun startPairing(ip: String) {
        disconnect()
        val host = ip.trim()
        if (host.isEmpty()) {
            _status.value = "Enter TCL IP first"
            return
        }
        pairingHost = host
        _awaitingPin.value = false
        _status.value = "Starting pairing with $host..."

        pairingJob = scope.launch {
            try {
                val sslContext = certStore.createSslContext()
                val socket = sslContext.socketFactory.createSocket() as SSLSocket
                socket.connect(InetSocketAddress(host, 6467), 6000)
                socket.startHandshake()

                val peerCert = socket.session.peerCertificates.firstOrNull() as? X509Certificate
                    ?: throw IOException("Could not read TV certificate")

                pairingSocket = socket
                pairingIn = socket.inputStream
                pairingOut = socket.outputStream
                pairingServerCert = peerCert

                val input = socket.inputStream
                val output = socket.outputStream

                // 1. PairingRequest
                writeFramedMessage(output, buildPairingRequest())
                expectPairingAck(input, expectedField = 11)

                // 2. PairingOption
                writeFramedMessage(output, buildPairingOption())
                expectPairingAck(input, expectedField = 20)

                // 3. PairingConfiguration -> triggers 6-char hex code on TV
                writeFramedMessage(output, buildPairingConfiguration())
                expectPairingAck(input, expectedField = 31)

                _awaitingPin.value = true
                _status.value = "Enter the 6-character code shown on TCL TV"
            } catch (e: Exception) {
                closePairingOnly()
                _awaitingPin.value = false
                _status.value = "Pairing failed: ${e.message ?: "check TCL IP and Wi-Fi"}"
            }
        }
    }

    fun submitPairingPin(pin: String) {
        val clean = pin.trim().replace(" ", "").replace("-", "").uppercase()
        if (clean.length != 6 || !clean.all { it in '0'..'9' || it in 'A'..'F' }) {
            _status.value = "Code must be 6 characters (0-9, A-F)"
            return
        }

        scope.launch {
            try {
                val input = pairingIn ?: throw IOException("Pairing session expired — tap Pair TCL again")
                val output = pairingOut ?: throw IOException("Pairing session expired — tap Pair TCL again")
                val serverCert = pairingServerCert ?: throw IOException("Missing TV certificate")

                val codeBytes = hexToBytes(clean)
                val clientPub = certStore.clientCertificate.publicKey as RSAPublicKey
                val serverPub = serverCert.publicKey as RSAPublicKey

                val sha256 = MessageDigest.getInstance("SHA-256").apply {
                    update(stripLeadingZeros(clientPub.modulus.toByteArray()))
                    update(stripLeadingZeros(clientPub.publicExponent.toByteArray()))
                    update(stripLeadingZeros(serverPub.modulus.toByteArray()))
                    update(stripLeadingZeros(serverPub.publicExponent.toByteArray()))
                    update(codeBytes, 1, 2)
                }
                val digest = sha256.digest()

                if (digest[0] != codeBytes[0]) {
                    _status.value = "Code didn't match — double-check the 6 characters on TV"
                    return@launch
                }

                writeFramedMessage(output, buildPairingSecret(digest))
                expectPairingAck(input, expectedField = 41)

                closePairingOnly()
                _awaitingPin.value = false
                _status.value = "TCL Paired! Connecting..."
                connect(pairingHost)
            } catch (e: Exception) {
                closePairingOnly()
                _awaitingPin.value = false
                _status.value = "Pairing error: ${e.message ?: "try Pair TCL again"}"
            }
        }
    }

    fun cancelPairing() {
        closePairingOnly()
        _awaitingPin.value = false
        _status.value = "Pairing cancelled"
    }

    fun disconnect() {
        closeRemoteOnly()
        closePairingOnly()
        _awaitingPin.value = false
    }

    private fun closeRemoteOnly() {
        remoteJob?.cancel()
        remoteJob = null
        runCatching { remoteSocket?.close() }
        remoteSocket = null
        remoteOut = null
    }

    private fun closePairingOnly() {
        pairingJob?.cancel()
        pairingJob = null
        runCatching { pairingSocket?.close() }
        pairingSocket = null
        pairingIn = null
        pairingOut = null
        pairingServerCert = null
    }

    fun sendKey(keyCode: Int) {
        val out = remoteOut ?: return
        scope.launch {
            runCatching { sendRemoteMessage(out, buildKeyInject(keyCode, direction = 3)) }
        }
    }

    fun launchAppLink(appLink: String) {
        val out = remoteOut ?: return
        val clean = appLink.trim()
        if (clean.isEmpty()) return
        scope.launch {
            runCatching { sendRemoteMessage(out, buildAppLinkLaunch(clean)) }
        }
    }

    fun sendText(text: String) {
        val out = remoteOut ?: return
        scope.launch {
            for (ch in text) {
                val keyCode = charToKeyCode(ch) ?: continue
                runCatching { sendRemoteMessage(out, buildKeyInject(keyCode, direction = 3)) }
                delay(35)
            }
        }
    }

    private fun sendRemoteMessage(out: OutputStream, payload: ByteArray) {
        synchronized(writeLock) {
            writeFramedMessage(out, payload)
        }
    }

    // --- Protobuf builders (Android TV Remote v2) ---

    private fun buildPairingRequest(): ByteArray {
        val inner = protoBytes {
            writeString(1, "com.local.tvremote")
            writeString(2, "TV Remote")
        }
        return buildPairingEnvelope(10, inner)
    }

    private fun buildPairingOption(): ByteArray {
        val encoding = protoBytes {
            writeVarintField(1, 3) // ENCODING_TYPE_HEXADECIMAL
            writeVarintField(2, 6) // symbol_length = 6
        }
        val inner = protoBytes {
            writeBytesField(1, encoding)
            writeVarintField(3, 1) // ROLE_TYPE_INPUT
        }
        return buildPairingEnvelope(20, inner)
    }

    private fun buildPairingConfiguration(): ByteArray {
        val encoding = protoBytes {
            writeVarintField(1, 3) // ENCODING_TYPE_HEXADECIMAL
            writeVarintField(2, 6)
        }
        val inner = protoBytes {
            writeBytesField(1, encoding)
            writeVarintField(2, 1) // ROLE_TYPE_INPUT
        }
        return buildPairingEnvelope(30, inner)
    }

    private fun buildPairingSecret(secret: ByteArray): ByteArray {
        val inner = protoBytes {
            writeBytesField(1, secret)
        }
        return buildPairingEnvelope(40, inner)
    }

    private fun buildPairingEnvelope(fieldNumber: Int, inner: ByteArray): ByteArray = protoBytes {
        writeVarintField(1, 2)   // protocol_version = 2
        writeVarintField(2, 200) // STATUS_OK
        writeBytesField(fieldNumber, inner)
    }

    private fun expectPairingAck(input: InputStream, expectedField: Int) {
        val raw = readFramedMessage(input) ?: throw EOFException("TV closed pairing connection")
        val fields = parseFields(raw)
        val status = fields.firstOrNull { it.number == 2 }?.varint ?: 0L
        if (status != 200L) {
            throw IOException("TV rejected pairing step (status $status)")
        }
        if (fields.none { it.number == expectedField }) {
            throw IOException("Unexpected pairing reply from TV")
        }
    }

    private fun buildRemoteConfigure(): ByteArray {
        val deviceInfo = protoBytes {
            writeString(1, "TvRemote")
            writeString(2, "Local")
            writeVarintField(3, 1)
            writeString(4, "1")
            writeString(5, "com.local.tvremote")
            writeString(6, "1.0.0")
        }
        val configure = protoBytes {
            writeVarintField(1, 622)
            writeBytesField(2, deviceInfo)
        }
        return protoBytes { writeBytesField(1, configure) }
    }

    private fun buildRemoteSetActive(active: Int): ByteArray {
        val inner = protoBytes { writeVarintField(1, active.toLong()) }
        return protoBytes { writeBytesField(2, inner) }
    }

    private fun buildRemotePingResponse(val1: Long): ByteArray {
        val inner = protoBytes { writeVarintField(1, val1) }
        return protoBytes { writeBytesField(9, inner) }
    }

    private fun buildKeyInject(keyCode: Int, direction: Int): ByteArray {
        val inner = protoBytes {
            writeVarintField(1, keyCode.toLong())
            writeVarintField(2, direction.toLong())
        }
        return protoBytes { writeBytesField(10, inner) }
    }

    private fun buildAppLinkLaunch(appLink: String): ByteArray {
        val inner = protoBytes { writeString(1, appLink) }
        return protoBytes { writeBytesField(90, inner) }
    }

    // --- Minimal wire-format helpers ---

    private inner class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarintField(fieldNumber: Int, value: Long) {
            writeVarint(out, ((fieldNumber shl 3) or 0).toLong())
            writeVarint(out, value)
        }

        fun writeBytesField(fieldNumber: Int, bytes: ByteArray) {
            writeVarint(out, ((fieldNumber shl 3) or 2).toLong())
            writeVarint(out, bytes.size.toLong())
            out.write(bytes)
        }

        fun writeString(fieldNumber: Int, value: String) {
            writeBytesField(fieldNumber, value.toByteArray(Charsets.UTF_8))
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun protoBytes(block: ProtoWriter.() -> Unit): ByteArray =
        ProtoWriter().apply(block).toByteArray()

    private data class ProtoField(
        val number: Int,
        val wireType: Int,
        val varint: Long = 0L,
        val bytes: ByteArray = ByteArray(0)
    )

    private fun parseFields(data: ByteArray): List<ProtoField> {
        val fields = mutableListOf<ProtoField>()
        var pos = 0
        while (pos < data.size) {
            val (tag, nextPos) = readVarintFromArray(data, pos)
            pos = nextPos
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when (wireType) {
                0 -> {
                    val (v, p) = readVarintFromArray(data, pos)
                    pos = p
                    fields.add(ProtoField(fieldNum, wireType, varint = v))
                }
                1 -> pos += 8
                2 -> {
                    val (len, p) = readVarintFromArray(data, pos)
                    pos = p
                    val end = (pos + len.toInt()).coerceAtMost(data.size)
                    fields.add(ProtoField(fieldNum, wireType, bytes = data.copyOfRange(pos, end)))
                    pos = end
                }
                5 -> pos += 4
                else -> break
            }
        }
        return fields
    }

    private fun readVarintFromArray(data: ByteArray, start: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var pos = start
        while (pos < data.size && shift < 64) {
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to pos
            shift += 7
        }
        return result to pos
    }

    private fun writeVarint(out: OutputStream, value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
    }

    private fun readVarint(input: InputStream): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            val b = input.read()
            if (b == -1) {
                if (shift == 0) return -1L
                throw EOFException("Unexpected EOF in varint")
            }
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw IOException("Malformed varint")
    }

    private fun writeFramedMessage(output: OutputStream, payload: ByteArray) {
        writeVarint(output, payload.size.toLong())
        output.write(payload)
        output.flush()
    }

    private fun readFramedMessage(input: InputStream): ByteArray? {
        val len = readVarint(input)
        if (len < 0) return null
        val size = len.toInt()
        if (size > 1_048_576) throw IOException("Message too large: $size")
        val buf = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val n = input.read(buf, offset, size - offset)
            if (n == -1) throw EOFException("Unexpected EOF reading payload")
            offset += n
        }
        return buf
    }

    private fun stripLeadingZeros(bytes: ByteArray): ByteArray {
        var start = 0
        while (start < bytes.size - 1 && bytes[start] == 0.toByte()) start++
        return bytes.copyOfRange(start, bytes.size)
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private fun charToKeyCode(ch: Char): Int? = when (val c = ch.lowercaseChar()) {
        in 'a'..'z' -> 29 + (c - 'a')
        in '0'..'9' -> 7 + (c - '0')
        ' ' -> 62
        '.' -> 56
        ',' -> 55
        '-' -> 69
        '/' -> 76
        '@' -> 77
        else -> null
    }

    companion object {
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
        const val KEY_DEL = 67
        const val KEY_PLAY_PAUSE = 85
        const val KEY_REWIND = 89
        const val KEY_FAST_FORWARD = 90
        const val KEY_PLAY = 126
        const val KEY_PAUSE = 127
        const val KEY_MUTE = 164
        const val KEY_SETTINGS = 176
        const val KEY_INPUT = 178
    }
}
