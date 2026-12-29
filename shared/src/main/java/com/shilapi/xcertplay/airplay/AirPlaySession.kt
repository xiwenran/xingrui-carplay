package com.shilapi.xcertplay.airplay

import android.os.Looper
import android.util.Log
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class AirPlayDeviceInfo(
    val name: String,
    val deviceId: String,
    val wifiMac: String,
    val model: String,
)

/** Session lifecycle and command callbacks for the driver/UI layer. */
interface AirPlaySessionListener {
    fun onSessionActive(session: AirPlaySession) {}
    fun onSessionEnded(session: AirPlaySession) {}
    fun onTransportError(message: String) {}
    fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) {}
    fun onHostUiRequested(session: AirPlaySession) {}
    fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) {}
    fun onDebugLog(message: String) {}
}

/** Stream transport seam; media decode/render is supplied by a later layer. */
interface AirPlayMediaHandler {
    fun onScreen(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Int? = null
    fun onAudio(session: AirPlaySession, type: Int, stream: Map<String, Any?>): Map<String, Any?>? = null
    fun onDataStream(session: AirPlaySession, stream: Map<String, Any?>): Map<String, Any?>? = null
    fun onFeedback(session: AirPlaySession): Map<String, Any?>? = null
    fun onTeardown(session: AirPlaySession, type: Int) {}
    fun onSessionClosed(session: AirPlaySession) {}
    fun setIapTunnelHandler(handler: ((BlockingDuplexByteStream) -> Boolean)?) {}
    fun onSetupResponseSent(session: AirPlaySession) {}
}

/**
 * One CarPlay AirPlay control connection.
 *
 * It owns the RTSP framing, pairing/auth/info routing, the encrypted event channel used for HID
 * input, stream SETUP/TEARDOWN routing, the NTP timing exchange, and the keep-alive socket.
 */
class AirPlaySession(
    private val socket: Socket,
    private val config: AirPlayConfig,
    private val identity: AirPlayIdentity,
    private val pairings: PairingStore,
    private val mfi: MfiAuthenticator?,
    private val listener: AirPlaySessionListener,
    private val media: AirPlayMediaHandler,
) : Closeable {
    internal val pairSetup = PairSetup(identity, pairings)
    internal val pairVerify = PairVerify(identity, pairings)
    internal var cipher: ControlCipher? = null
    internal var encBuf = ByteArray(0)
    internal var deviceBtMac = ""
    internal val activeStreams = linkedSetOf<Int>()

    private val closed = AtomicBoolean(false)
    private val notified = AtomicBoolean(false)
    private var eventServer: ServerSocket? = null
    private var eventSocket: Socket? = null
    private var eventOutputStream: OutputStream? = null
    private var eventCipher: ControlCipher? = null
    private var eventCseq = 0
    private var pendingNightMode: Boolean? = null
    private val firstTouchSendLogged = AtomicBoolean(false)
    private val touchSendFailureLogged = AtomicBoolean(false)
    private val ntp = NtpClock()
    private var keepAliveSocket: DatagramSocket? = null
    private var keepAliveThread: Thread? = null
    private val eventWriteLock = Any()
    private val eventThreads = CopyOnWriteArrayList<Thread>()
    private val hidExecutor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "airplay-hid").apply { isDaemon = true }
    }
    private val displayControl = AirPlayDisplayControlFactory.create(config, ::sendCommand) { debugLog(it) }
    private val touchBplistBuffer = TOUCH_BPLIST_TEMPLATE.copyOf()
    private val touchPlainBuffers = arrayOfNulls<ByteArray>(MAX_CSEQ_DIGITS + 1)

    val host: String = socket.inetAddress?.hostAddress ?: ""
    val localAddress: InetAddress? = socket.localAddress
    internal val isWireless: Boolean = config.wirelessAudio
    private val peerAddress: InetAddress? = socket.inetAddress
    internal val remoteAddress: InetAddress?
        get() = (socket.remoteSocketAddress as? InetSocketAddress)?.address
    val controllerId: String? get() = pairVerify.verifiedControllerId
    val sharedSecret: ByteArray? get() = pairVerify.shared?.copyOf()

    fun syncedNtp(): BigInteger = ntp.syncedNtp()

    internal fun logDebug(message: String) = debugLog(message)

    internal fun logTrace(message: String) {
        if (verboseTraceEnabled) trace(message)
    }

    fun start() {
        Thread(::runControl, "airplay-control").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        safeClose(socket)
        try {
            media.onSessionClosed(this)
        } catch (error: Exception) {
            Log.w(TAG, "airplay media stream teardown failed", error)
        }
        teardown()
        if (notified.compareAndSet(false, true)) listener.onSessionEnded(this)
    }

    fun sendCommand(command: Map<String, Any?>): Boolean = synchronized(eventWriteLock) {
        sendCommandLocked(command)
    }

    private fun sendCommandLocked(command: Map<String, Any?>): Boolean {
        val body = BplistCodec.encode(command)
        return sendRawPlistCommandLocked(body, command["type"])
    }

    private fun sendRawPlistCommandLocked(body: ByteArray, commandTypeForLog: Any?): Boolean {
        val output = eventOutputStream ?: eventSocket?.getOutputStream() ?: return false
        val cipher = eventCipher ?: return false
        eventCseq++
        val head = "POST /command RTSP/1.0\r\n" +
            "Content-Type: $PLIST_CONTENT_TYPE\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "CSeq: $eventCseq\r\n\r\n"
        traceLazy { "airplay event tx headers=$head bodyHex=${body.toHex()}" }
        return try {
            val headBytes = head.toByteArray(Charsets.US_ASCII)
            val plain = ByteArray(headBytes.size + body.size)
            System.arraycopy(headBytes, 0, plain, 0, headBytes.size)
            System.arraycopy(body, 0, plain, headBytes.size, body.size)
            val bytes = cipher.encrypt(plain)
            output.write(bytes)
            output.flush()
            true
        } catch (error: Exception) {
            Log.w(TAG, "airplay event command failed type=$commandTypeForLog", error)
            close()
            false
        }
    }

    /**
     * 触控与 iAP2/command 协议上复用同一条 eventSocket 及有状态流密码 eventCipher，禁止拆锁以免打乱加密帧流；
     * 在锁内直接复写预编译 HTTP+bplist 模板缓冲，消除字符串拼接与多次临时 ByteArray 拷贝。
     */
    private fun sendTouchReportLocked(report: ByteArray): Boolean {
        if (report.size != TOUCH_SENTINEL.size) {
            val fastPlist = encodeTouchCommandBplistFast(report, touchBplistBuffer)
            return sendRawPlistCommandLocked(fastPlist, "hidSendReport")
        }
        val output = eventOutputStream ?: eventSocket?.getOutputStream() ?: return false
        val cipher = eventCipher ?: return false
        eventCseq++
        val cseqDigits = decimalDigitCount(eventCseq)
        if (cseqDigits > MAX_CSEQ_DIGITS) {
            val fastPlist = encodeTouchCommandBplistFast(report, touchBplistBuffer)
            eventCseq--
            return sendRawPlistCommandLocked(fastPlist, "hidSendReport")
        }
        val prefixLen = TOUCH_COMMAND_HEAD_PREFIX.size
        val headerEndLen = HTTP_HEADER_END.size
        val templateLen = TOUCH_BPLIST_TEMPLATE.size
        val plain = touchPlainBuffers[cseqDigits]
            ?: ByteArray(prefixLen + cseqDigits + headerEndLen + templateLen).also { buf ->
                System.arraycopy(TOUCH_COMMAND_HEAD_PREFIX, 0, buf, 0, prefixLen)
                System.arraycopy(HTTP_HEADER_END, 0, buf, prefixLen + cseqDigits, headerEndLen)
                System.arraycopy(TOUCH_BPLIST_TEMPLATE, 0, buf, prefixLen + cseqDigits + headerEndLen, templateLen)
                touchPlainBuffers[cseqDigits] = buf
            }
        writeAsciiDecimal(plain, prefixLen, cseqDigits, eventCseq)
        val reportOffset = prefixLen + cseqDigits + headerEndLen + TOUCH_BPLIST_REPORT_OFFSET
        System.arraycopy(report, 0, plain, reportOffset, TOUCH_SENTINEL.size)
        if (verboseTraceEnabled) {
            val head = String(plain, 0, prefixLen + cseqDigits + headerEndLen, Charsets.US_ASCII)
            val bodyHex = plain.copyOfRange(prefixLen + cseqDigits + headerEndLen, plain.size).toHex()
            trace("airplay event tx headers=$head bodyHex=$bodyHex")
        }
        return try {
            val bytes = cipher.encrypt(plain)
            output.write(bytes)
            output.flush()
            true
        } catch (error: Exception) {
            Log.w(TAG, "airplay event command failed type=hidSendReport", error)
            close()
            false
        }
    }

    fun acceptsViewAreas(): Boolean = !closed.get() && displayControl.acceptsViewAreas()

    /** Sends updateViewArea through POST /command, serialized by the [sendCommand] write lock. */
    fun showViewArea(index: Int): Boolean = displayControl.showViewArea(index)

    fun sendTouch(contacts: List<AirPlayContact>): Boolean {
        val w = config.main.widthPixels
        val h = config.main.heightPixels
        val report = encodeScaledTouchReport(contacts, w, h)
        val sent = synchronized(eventWriteLock) {
            sendTouchReportLocked(report)
        }
        if (sent && firstTouchSendLogged.compareAndSet(false, true)) {
            val first = contacts.firstOrNull()
            Log.i(
                TAG,
                "airplay touch report sent contacts=${contacts.size} first=" +
                    "(${first?.let { it.x * w }},${first?.let { it.y * h }},down=${first?.down}) " +
                    "report=${report.toHexString()}",
            )
        } else if (!sent && touchSendFailureLogged.compareAndSet(false, true)) {
            Log.w(TAG, "airplay touch dropped: event channel is not ready")
        }
        return sent
    }

    fun sendKnob(state: AirPlayKnobState, momentary: Boolean = true) {
        sendHidReport(AirPlayHid.KNOB_HID_UID, AirPlayHid.knobReport(state))
        if (momentary) sendHidReport(AirPlayHid.KNOB_HID_UID, AirPlayHid.knobReport(AirPlayKnobState()))
    }

    fun sendKnobSelect(down: Boolean) =
        sendHidReport(AirPlayHid.KNOB_HID_UID, AirPlayHid.knobReport(AirPlayKnobState(select = down)))

    fun sendMedia(index: Int): Boolean {
        if (closed.get()) return false
        if (isMainThread()) {
            return try {
                hidExecutor.execute { sendMediaBlocking(index) }
                true
            } catch (_: Exception) {
                false
            }
        }
        return sendMediaBlocking(index)
    }

    private fun sendMediaBlocking(index: Int): Boolean {
        if (closed.get()) return false
        val pressed = sendHidReport(AirPlayHid.MEDIA_HID_UID, AirPlayHid.mediaReport(index))
        if (!pressed) return false
        try {
            Thread.sleep(MEDIA_HID_HOLD_MILLIS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return sendHidReport(AirPlayHid.MEDIA_HID_UID, AirPlayHid.mediaReport(0))
    }

    fun sendTelephony(index: Int): Boolean {
        if (closed.get()) return false
        if (isMainThread()) {
            return try {
                hidExecutor.execute { sendTelephonyBlocking(index) }
                true
            } catch (_: Exception) {
                false
            }
        }
        return sendTelephonyBlocking(index)
    }

    private fun sendTelephonyBlocking(index: Int): Boolean {
        if (closed.get()) return false
        val pressed = sendHidReport(AirPlayHid.TELEPHONY_HID_UID, AirPlayHid.telephonyReport(index))
        if (!pressed) return false
        try {
            Thread.sleep(MEDIA_HID_HOLD_MILLIS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return sendHidReport(AirPlayHid.TELEPHONY_HID_UID, AirPlayHid.telephonyReport(0))
    }

    fun invokeSiri(): Boolean {
        if (closed.get()) return false
        val pressed = sendCommand(linkedMapOf("type" to "requestSiri", "params" to linkedMapOf("siriAction" to 2)))
        val released = sendCommand(linkedMapOf("type" to "requestSiri", "params" to linkedMapOf("siriAction" to 3)))
        return pressed && released
    }

    private fun isMainThread(): Boolean = runCatching {
        val main = Looper.getMainLooper()
        main != null && Looper.myLooper() === main
    }.getOrDefault(false)

    fun sendIapMessage(data: ByteArray, timeoutMillis: Long = 0L): Boolean {
        require(timeoutMillis >= 0) { "timeoutMillis must not be negative" }
        val command = linkedMapOf<String, Any?>(
            "type" to "iAPSendMessage",
            "params" to linkedMapOf("data" to data),
        )
        if (timeoutMillis == 0L) return sendCommand(command)

        val deadlineNanos = System.nanoTime() + timeoutMillis * NANOS_PER_MILLISECOND
        while (true) {
            val sent = synchronized(eventWriteLock) {
                if (eventSocket == null || eventCipher == null) {
                    null
                } else {
                    sendCommandLocked(command)
                }
            }
            if (sent != null) return sent
            if (closed.get()) return false

            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0) return false
            val sleepMillis = minOf(
                EVENT_READY_POLL_MILLIS,
                (remainingNanos + NANOS_PER_MILLISECOND - 1) / NANOS_PER_MILLISECOND,
            ).coerceAtLeast(1)
            try {
                Thread.sleep(sleepMillis)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    fun setNightMode(night: Boolean): Boolean = synchronized(eventWriteLock) {
        pendingNightMode = night
        sendPendingNightModeLocked()
    }

    private fun sendPendingNightModeLocked(): Boolean {
        val night = pendingNightMode ?: return true
        val sent = sendCommandLocked(
            linkedMapOf("type" to "setNightMode", "params" to linkedMapOf("nightMode" to night)),
        )
        if (sent) pendingNightMode = null
        return sent
    }

    private fun sendHidReport(uid: Int, report: ByteArray): Boolean =
        sendCommand(
            linkedMapOf(
                "type" to "hidSendReport",
                "uuid" to uid.toString(16),
                "hidReport" to report,
            ),
        )

    private fun runControl() {
        applyLowLatencySocketOptions(socket)
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())
        var accumulated = ByteArray(0)
        val buffer = ByteArray(READ_CHUNK_BYTES)
        var closeReason = "session closed"
        try {
            while (!closed.get()) {
                val count = input.read(buffer)
                if (count < 0) {
                    closeReason = "peer EOF"
                    break
                }
                var plaintext = buffer.copyOf(count)
                val activeCipher = cipher
                if (activeCipher != null) {
                    encBuf += plaintext
                    val decrypted = try {
                        activeCipher.decrypt(encBuf)
                    } catch (error: Exception) {
                        closeReason = "control decrypt failed: ${error.message ?: error.javaClass.simpleName}"
                        Log.e(TAG, "airplay $closeReason encrypted=${encBuf.size}", error)
                        break
                    }
                    encBuf = decrypted.rest
                    plaintext = decrypted.data
                }
                accumulated += plaintext
                val parsed = RtspMessage.parseMessages(accumulated)
                accumulated = parsed.rest
                if (parsed.messages.isNotEmpty()) displayControl.responseStarted()
                for (request in parsed.messages) {
                    val cseq = request.headers["cseq"] ?: "-"
                    val path = request.path.lowercase()
                    val showInDebugOverlay =
                        !path.endsWith("/feedback") &&
                            !(request.method == "POST" && path.endsWith("/command"))
                    debugLog(
                        "airplay rx ${request.method} ${request.path} cseq=$cseq body=${request.body.size}",
                        showInDebugOverlay,
                    )
                    traceLazy {
                        "airplay control rx headers=${request.headers} " +
                            "bodyHex=${request.body.toHex()}"
                    }
                    val response = try {
                        handle(request)
                    } catch (error: Exception) {
                        Log.e(
                            TAG,
                            "airplay handler failed ${request.method} ${request.path} cseq=$cseq",
                            error,
                        )
                        RtspMessage.Response(status = 500)
                    }
                    debugLog(
                        "airplay tx status=${response.status ?: 200} cseq=$cseq body=${response.body.size}",
                        showInDebugOverlay,
                    )
                    val wire = RtspMessage.buildResponse(request, response)
                    traceLazy { "airplay control tx wireHex=${wire.toHex()}" }
                    output.write(cipher?.encrypt(wire) ?: wire)
                    if (cipher == null && pairVerify.controlKeys != null) {
                        val keys = pairVerify.controlKeys!!
                        cipher = ControlCipher(keys.readKey, keys.writeKey)
                        debugLog("airplay control encryption enabled")
                    }
                }
                output.flush()
                if (parsed.messages.isNotEmpty()) displayControl.responseSent()
                notifySetupResponseSent()
            }
        } catch (error: Exception) {
            closeReason = "control I/O failed: ${error.message ?: error.javaClass.simpleName}"
            if (!closed.get()) Log.e(TAG, "airplay $closeReason", error)
        } finally {
            debugLog("airplay control closing reason=$closeReason activeStreams=$activeStreams")
            close()
        }
    }

    private fun handle(request: RtspMessage.Request): RtspMessage.Response {
        when (request.method) {
            "SETUP" -> return handleSetup(request)
            "RECORD" -> {
                listener.onSessionActive(this)
                return RtspMessage.Response(status = 200)
            }
            "TEARDOWN" -> return handleTeardown(request)
        }

        val path = request.path.lowercase()
        return when {
            path.endsWith("/pair-setup") -> RtspMessage.Response(
                headers = mapOf("Content-Type" to PAIRING_CONTENT_TYPE),
                body = pairSetup.handle(request.body),
            )
            path.endsWith("/pair-verify") -> RtspMessage.Response(
                headers = mapOf("Content-Type" to PAIRING_CONTENT_TYPE),
                body = pairVerify.handle(request.body),
            )
            path.endsWith("/auth-setup") -> {
                val body = mfi?.let { MfiSapAuthSetup.handle(request.body, it) }
                if (body == null) RtspMessage.Response(status = 400)
                else RtspMessage.Response(headers = mapOf("Content-Type" to OCTET_CONTENT_TYPE), body = body)
            }
            path.endsWith("/info") -> {
                val requestInfo = try {
                    if (request.body.isEmpty()) emptyMap() else asMap(BplistCodec.decode(request.body)) ?: emptyMap()
                } catch (_: Exception) {
                    debugLog("airplay /info request decode failed bytes=${request.body.size}")
                    return RtspMessage.Response(status = 400)
                }
                val info = displayControl.info(requestInfo)
                Log.i(
                    TAG,
                    "airplay /info features=${info["features"]} " +
                        "audioFormats=${(info["audioFormats"] as? List<*>)?.size ?: 0} " +
                        "audioLatencies=${(info["audioLatencies"] as? List<*>)?.size ?: 0}",
                )
                debugLog(
                    "airplay /info audio=${if (config.wirelessAudio) "wireless PCM+Opus" else "wired PCM"} " +
                        "microphone=${config.microphone}",
                )
                debugLog("airplay /info displays=${info["displays"]}")
                RtspMessage.Response(
                    headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE),
                    body = BplistCodec.encode(info),
                )
            }
            request.method == "POST" && path.endsWith("/command") -> handleCommand(request)
            request.method == "POST" && path.endsWith("/feedback") -> {
                val body = media.onFeedback(this)
                if (body == null) {
                    RtspMessage.Response(status = 200)
                } else {
                    RtspMessage.Response(
                        headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE),
                        body = BplistCodec.encode(body),
                    )
                }
            }
            else -> RtspMessage.Response(status = 200)
        }
    }

    private fun notifySetupResponseSent() {
        try {
            media.onSetupResponseSent(this)
        } catch (error: Exception) {
            Log.w(TAG, "airplay SETUP response callback failed", error)
        }
    }

    private fun debugLog(message: String, uiVisible: Boolean = true) {
        Log.i(TAG, message)
        if (!uiVisible) return
        try {
            listener.onDebugLog(message)
        } catch (error: Exception) {
            Log.w(TAG, "debug log callback failed", error)
        }
    }

    private inline fun traceLazy(message: () -> String) {
        if (verboseTraceEnabled) {
            trace(message())
        }
    }

    private fun trace(message: String) {
        if (!verboseTraceEnabled) return
        try {
            listener.onDebugLog("TRACE $message")
        } catch (error: Exception) {
            Log.w(TAG, "trace log callback failed", error)
        }
    }

    private fun handleSetup(request: RtspMessage.Request): RtspMessage.Response {
        val dict = try {
            asMap(BplistCodec.decode(request.body)) ?: return RtspMessage.Response(status = 400)
        } catch (error: Exception) {
            Log.e(TAG, "airplay SETUP plist decode failed body=${request.body.size}", error)
            return RtspMessage.Response(status = 400)
        }
        debugLog("airplay SETUP keys=${dict.keys.sorted()}")
        val streams = dict["streams"] as? List<*>
        if (streams != null) {
            val responseStreams = handleStreams(streams)
            debugLog("airplay SETUP response streams=$responseStreams")
            val body = BplistCodec.encode(linkedMapOf("streams" to responseStreams))
            traceLazy { "airplay SETUP response bplistHex=${body.toHex()}" }
            return RtspMessage.Response(headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE), body = body)
        }

        val name = string(dict["name"])
        val deviceId = string(dict["deviceID"])
        val wifiMac = string(dict["macAddress"]).lowercase()
        val model = string(dict["model"])
        if (deviceId.isNotEmpty()) deviceBtMac = deviceId
        if (name.isNotEmpty() || deviceId.isNotEmpty() || wifiMac.isNotEmpty()) {
            listener.onDeviceInfo(this, AirPlayDeviceInfo(name, deviceId, wifiMac, model))
        }

        val peerTimingPort = long(dict["timingPort"])?.toInt() ?: 0
        val eventPort = openEvent()
        val response = linkedMapOf<String, Any?>(
            "timingPort" to openTiming(peerTimingPort),
            "eventPort" to eventPort,
        )
        if (dict["keepAliveLowPower"] == true || dict["keepAliveLowPower"] == 1L) {
            response["keepAlivePort"] = openKeepAlive()
        }
        response["enabledFeatures"] = displayControl.negotiate(dict["features"], eventPort > 0)
        return RtspMessage.Response(
            headers = mapOf("Content-Type" to PLIST_CONTENT_TYPE),
            body = BplistCodec.encode(response),
        )
    }

    private fun handleStreams(streams: List<*>): List<Any?> {
        val result = arrayListOf<Any?>()
        for (entry in streams) {
            val stream = asMap(entry) ?: continue
            val type = long(stream["type"])?.toInt() ?: continue
            debugLog("airplay SETUP stream type=$type payload=$stream")
            when (type) {
                STREAM_TYPE_MAIN_SCREEN, STREAM_TYPE_ALT_SCREEN -> {
                    if (type == STREAM_TYPE_ALT_SCREEN && !displayControl.acceptsAlternateScreen()) {
                        debugLog("airplay screen stream rejected type=111: altScreen/uiContext not negotiated")
                        continue
                    }
                    val port = media.onScreen(this, type, stream)
                    debugLog("airplay screen stream type=$type dataPort=${port ?: "rejected"}")
                    if (port != null) {
                        activeStreams.add(type)
                        displayControl.screenReady(type)
                        result.add(linkedMapOf("type" to type, "dataPort" to port))
                    }
                }
                STREAM_TYPE_MAIN_AUDIO, STREAM_TYPE_ALT_AUDIO, STREAM_TYPE_MAIN_HIGH_AUDIO -> {
                    val streamResponse = media.onAudio(this, type, stream)
                    debugLog(
                        "airplay audio stream type=$type accepted=${streamResponse != null} " +
                            "dataPort=${streamResponse?.get("dataPort") ?: "none"} " +
                            "controlPort=${streamResponse?.get("controlPort") ?: "none"}",
                    )
                    if (streamResponse != null) {
                        activeStreams.add(type)
                        result.add(streamResponse)
                    }
                }
                STREAM_TYPE_DATA -> {
                    val streamResponse = media.onDataStream(this, stream)
                    debugLog(
                        "airplay data stream type=$type accepted=${streamResponse != null} " +
                            "dataPort=${streamResponse?.get("dataPort") ?: "none"}",
                    )
                    if (streamResponse != null) {
                        activeStreams.add(type)
                        result.add(streamResponse)
                    }
                }
                else -> debugLog("airplay unsupported stream type=$type")
            }
        }
        return result
    }

    private fun handleCommand(request: RtspMessage.Request): RtspMessage.Response {
        val body = try {
            asMap(BplistCodec.decode(request.body)) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap<String, Any?>()
        }
        val type = string(body["type"])
        val params = asMap(body["params"]) ?: emptyMap()
        try {
            displayControl.receive(type, params)
        } catch (error: IllegalArgumentException) {
            debugLog("airplay display command rejected type=$type reason=${error.message}")
            return RtspMessage.Response(status = 400)
        }
        debugLog("airplay command type=$type keys=${params.keys.sorted()}")
        if (type == "modesChanged") {
            val resources = (params["resources"] as? List<*>)
                ?.mapNotNull(::asMap)
                ?.sortedBy { long(it["resourceID"]) ?: Long.MAX_VALUE }
                ?.joinToString { resource ->
                    "id=${long(resource["resourceID"])} owner=${long(resource["entity"])} " +
                        "permanent=${long(resource["permanentEntity"])}"
                }
            debugLog("airplay modesChanged resources=${resources ?: "missing"}")
        }
        if (type == "requestUI") listener.onHostUiRequested(this)
        listener.onCommand(this, type, params)
        return RtspMessage.Response(status = 200)
    }

    private fun handleTeardown(request: RtspMessage.Request): RtspMessage.Response {
        var decodedBody: Any? = null
        val types = try {
            val decoded = BplistCodec.decode(request.body)
            decodedBody = decoded
            val dict = asMap(decoded)
            (dict?.get("streams") as? List<*>)
                ?.mapNotNull { entry -> long(asMap(entry)?.get("type"))?.toInt() }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        debugLog(
            "airplay TEARDOWN types=$types activeBefore=$activeStreams " +
                "body=${request.body.size} bytes payload=$decodedBody",
        )
        traceLazy { "airplay TEARDOWN raw${request.body.size}Hex=${request.body.toHex()}" }

        if (types.isEmpty()) {
            activeStreams.toList().forEach { displayControl.screenClosed(it); media.onTeardown(this, it) }
            activeStreams.clear()
        } else {
            types.forEach { type ->
                if (activeStreams.remove(type)) {
                    displayControl.screenClosed(type)
                    media.onTeardown(this, type)
                }
            }
        }
        return RtspMessage.Response(status = 200)
    }

    private fun openTiming(peerPort: Int): Int {
        val port = ntp.listen()
        if (peerPort > 0) peerAddress?.let { ntp.start(it, peerPort) }
        return port
    }

    private fun openKeepAlive(): Int {
        val socket = DatagramSocket(null)
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName("::"), 0))
        keepAliveSocket = socket
        keepAliveThread = Thread({ runKeepAlive(socket) }, "airplay-keepalive").apply {
            isDaemon = true
            start()
        }
        return socket.localPort
    }

    private fun runKeepAlive(socket: DatagramSocket) {
        val buffer = ByteArray(512)
        while (!closed.get()) {
            try {
                socket.receive(DatagramPacket(buffer, buffer.size))
            } catch (_: Exception) {
                if (closed.get()) return
            }
        }
    }

    private fun openEvent(): Int {
        val server = ServerSocket(0, 50, InetAddress.getByName("::"))
        eventServer = server
        spawnEvent("airplay-event-accept") { acceptEvent(server) }
        return server.localPort
    }

    private fun teardown() {
        ntp.close()
        safeClose(keepAliveSocket)
        keepAliveSocket = null
        keepAliveThread?.interrupt()
        keepAliveThread = null
        safeClose(eventServer)
        eventServer = null
        safeClose(eventSocket)
        eventSocket = null
        eventOutputStream = null
        eventCipher = null
        eventThreads.forEach { it.interrupt() }
        eventThreads.clear()
        hidExecutor.shutdownNow()
    }

    private fun acceptEvent(server: ServerSocket) {
        try {
            val socket = server.accept()
            applyLowLatencySocketOptions(socket)
            socket.setSoLinger(true, 0)
            debugLog("airplay event connection accepted from ${socket.remoteSocketAddress}")
            eventSocket = socket
            eventOutputStream = socket.getOutputStream()
            val shared = pairVerify.shared
            if (shared == null) {
                Log.e(TAG, "airplay event rejected: pair-verify shared secret unavailable")
                safeClose(socket)
                close()
                return
            }
            val writeKey = AirPlayCrypto.hkdfSha512(
                shared,
                "Events-Salt".asciiBytes(),
                "Events-Write-Encryption-Key".asciiBytes(),
                32,
            )
            val readKey = AirPlayCrypto.hkdfSha512(
                shared,
                "Events-Salt".asciiBytes(),
                "Events-Read-Encryption-Key".asciiBytes(),
                32,
            )
            eventCipher = ControlCipher(readKey, writeKey)
            synchronized(eventWriteLock) {
                sendPendingNightModeLocked()
            }
            displayControl.flush()
            runEventRead(socket)
        } catch (error: Exception) {
            if (!closed.get()) {
                Log.e(TAG, "airplay event accept failed", error)
                close()
            }
        }
    }

    private fun runEventRead(socket: Socket) {
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            var encrypted = ByteArray(0)
            var plaintext = ByteArray(0)
            val buffer = ByteArray(READ_CHUNK_BYTES)
            while (!closed.get()) {
                val count = input.read(buffer)
                if (count < 0) break
                val cipher = eventCipher ?: break
                encrypted += buffer.copyOf(count)
                val decrypted = try {
                    cipher.decrypt(encrypted)
                } catch (error: Exception) {
                    Log.e(TAG, "airplay event decrypt failed encrypted=${encrypted.size}", error)
                    break
                }
                encrypted = decrypted.rest
                plaintext += decrypted.data
                val parsed = RtspMessage.parseMessages(plaintext)
                plaintext = parsed.rest
                for (message in parsed.messages) {
                    if (message.method.startsWith("RTSP/") || message.method.startsWith("HTTP/")) continue
                    debugLog(
                        "airplay event rx ${message.method} ${message.path} cseq=${message.headers["cseq"] ?: "-"} body=${message.body.size}",
                    )
                    displayControl.responseStarted()
                    val result = if (message.method == "POST" && message.path.lowercase().endsWith("/command")) {
                        handleCommand(message)
                    } else RtspMessage.Response(status = 200)
                    val response = RtspMessage.buildResponse(message, result)
                    traceLazy {
                        "airplay event rx headers=${message.headers} " +
                            "bodyHex=${message.body.toHex()}"
                    }
                    traceLazy { "airplay event tx wireHex=${response.toHex()}" }
                    synchronized(eventWriteLock) {
                        output.write(cipher.encrypt(response))
                        output.flush()
                    }
                    displayControl.responseSent()
                }
            }
        } catch (error: Exception) {
            if (!closed.get()) Log.e(TAG, "airplay event read failed", error)
        } finally {
            debugLog("airplay event connection closed")
            if (eventSocket === socket) {
                eventSocket = null
                eventOutputStream = null
            }
            eventCipher = null
            safeClose(socket)
            if (!closed.get()) close()
        }
    }

    private fun spawnEvent(name: String, body: () -> Unit) {
        val thread = Thread(body, name).apply { isDaemon = true }
        eventThreads.add(thread)
        thread.start()
    }

    companion object {
        @Volatile
        var verboseTraceEnabled: Boolean = false

        private const val TAG = "xcertplay-usb"
        private const val PLIST_CONTENT_TYPE = "application/x-apple-binary-plist"
        private const val PAIRING_CONTENT_TYPE = "application/pairing+tlv8"
        private const val OCTET_CONTENT_TYPE = "application/octet-stream"

        private const val STREAM_TYPE_MAIN_SCREEN = 110
        private const val STREAM_TYPE_ALT_SCREEN = 111
        private const val STREAM_TYPE_MAIN_AUDIO = 100
        private const val STREAM_TYPE_ALT_AUDIO = 101
        private const val STREAM_TYPE_MAIN_HIGH_AUDIO = 102
        private const val STREAM_TYPE_DATA = 130

        private const val READ_CHUNK_BYTES = 16 * 1024
        private const val EVENT_READY_POLL_MILLIS = 25L
        private const val MEDIA_HID_HOLD_MILLIS = 50L
        private const val NANOS_PER_MILLISECOND = 1_000_000L
        /** DSCP EF (0xB8) 映射至 802.11e Wi-Fi WMM AC_VO 最高优先级无线发送队列，避免翻页高码率视频拥塞触控包。 */
        private const val IPTOS_DSCP_EF = 0xB8
        private const val IPTOS_LOWDELAY = 0x10

        private val TOUCH_SENTINEL = byteArrayOf(
            0x13, 0x24, 0x35, 0x46, 0x57, 0x68,
            0x79, 0x8A.toByte(), 0x9B.toByte(), 0xAC.toByte(), 0xBD.toByte(), 0xCE.toByte(),
        )
        private val TOUCH_BPLIST_TEMPLATE: ByteArray = BplistCodec.encode(
            linkedMapOf(
                "type" to "hidSendReport",
                "uuid" to AirPlayHid.TOUCH_HID_UID.toString(16),
                "hidReport" to TOUCH_SENTINEL,
            ),
        )
        private val TOUCH_BPLIST_REPORT_OFFSET: Int = run {
            var found = -1
            outer@ for (i in 0..(TOUCH_BPLIST_TEMPLATE.size - TOUCH_SENTINEL.size)) {
                for (j in TOUCH_SENTINEL.indices) {
                    if (TOUCH_BPLIST_TEMPLATE[i + j] != TOUCH_SENTINEL[j]) continue@outer
                }
                found = i
                break
            }
            check(found >= 0) { "Failed to locate touch hidReport payload in bplist template" }
            found
        }
        private const val MAX_CSEQ_DIGITS = 10
        private const val TOUCH_CONTACTS = 2
        private const val BYTES_PER_FINGER = 6
        private val TOUCH_COMMAND_HEAD_PREFIX = (
            "POST /command RTSP/1.0\r\n" +
                "Content-Type: $PLIST_CONTENT_TYPE\r\n" +
                "Content-Length: ${TOUCH_BPLIST_TEMPLATE.size}\r\n" +
                "CSeq: "
            ).toByteArray(Charsets.US_ASCII)
        private val HTTP_HEADER_END = "\r\n\r\n".toByteArray(Charsets.US_ASCII)

        private fun decimalDigitCount(value: Int): Int {
            var v = value
            var digits = 1
            while (v >= 10) {
                v /= 10
                digits++
            }
            return digits
        }

        private fun writeAsciiDecimal(dest: ByteArray, offset: Int, digits: Int, value: Int) {
            var v = value
            for (i in digits - 1 downTo 0) {
                dest[offset + i] = ('0'.code + (v % 10)).toByte()
                v /= 10
            }
        }

        private fun encodeScaledTouchReport(
            contacts: List<AirPlayContact>,
            width: Int,
            height: Int,
        ): ByteArray {
            val report = ByteArray(BYTES_PER_FINGER * TOUCH_CONTACTS)
            var slot0Idx = -1
            var slot1Idx = -1
            for (i in contacts.indices) {
                when (contacts[i].id) {
                    0 -> if (slot0Idx < 0) slot0Idx = i
                    1 -> if (slot1Idx < 0) slot1Idx = i
                }
            }
            for (i in contacts.indices) {
                val id = contacts[i].id
                if ((id != 0 && id != 1) || (id == 0 && slot0Idx != i) || (id == 1 && slot1Idx != i)) {
                    if (slot0Idx < 0) slot0Idx = i
                    else if (slot1Idx < 0) slot1Idx = i
                }
            }
            for (slot in 0 until TOUCH_CONTACTS) {
                val offset = slot * BYTES_PER_FINGER
                report[offset] = slot.toByte()
                val idx = if (slot == 0) slot0Idx else slot1Idx
                if (idx < 0) continue
                val contact = contacts[idx]
                report[offset + 1] = if (contact.down) 0x01 else 0x00
                val x = Math.round((contact.x * width).coerceAtLeast(0.0)).toInt()
                val y = Math.round((contact.y * height).coerceAtLeast(0.0)).toInt()
                report[offset + 2] = (x and 0xff).toByte()
                report[offset + 3] = ((x ushr 8) and 0xff).toByte()
                report[offset + 4] = (y and 0xff).toByte()
                report[offset + 5] = ((y ushr 8) and 0xff).toByte()
            }
            return report
        }

        private fun applyLowLatencySocketOptions(sock: Socket) {
            runCatching { sock.tcpNoDelay = true }
            if (runCatching { sock.trafficClass = IPTOS_DSCP_EF }.isFailure) {
                runCatching { sock.trafficClass = IPTOS_LOWDELAY }
            }
        }

        internal fun encodeTouchCommandBplistFast(
            report: ByteArray,
            reuseBuffer: ByteArray? = null,
        ): ByteArray {
            if (report.size != TOUCH_SENTINEL.size) {
                return BplistCodec.encode(
                    linkedMapOf(
                        "type" to "hidSendReport",
                        "uuid" to AirPlayHid.TOUCH_HID_UID.toString(16),
                        "hidReport" to report,
                    ),
                )
            }
            val out = if (reuseBuffer != null && reuseBuffer.size == TOUCH_BPLIST_TEMPLATE.size) {
                reuseBuffer
            } else {
                TOUCH_BPLIST_TEMPLATE.copyOf()
            }
            System.arraycopy(report, 0, out, TOUCH_BPLIST_REPORT_OFFSET, TOUCH_SENTINEL.size)
            return out
        }
    }
}

internal fun safeClose(closeable: Closeable?) {
    try {
        closeable?.close()
    } catch (_: Exception) {
        // Best-effort close.
    }
}

private fun ByteArray.toHex(): String = toHexString()

private fun asMap(value: Any?): Map<String, Any?>? {
    val map = value as? Map<*, *> ?: return null
    val result = LinkedHashMap<String, Any?>(map.size)
    for ((key, entry) in map) result[key.toString()] = entry
    return result
}

private fun string(value: Any?): String = value as? String ?: ""

private fun long(value: Any?): Long? = (value as? Number)?.toLong()
