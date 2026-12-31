package com.shilapi.xcertplay.xingrui.audio

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.Parcelable
import android.util.Log
import com.shilapi.xcertplay.iap2.message.Iap2MediaRemoteCommand
import com.shilapi.xcertplay.iap2.message.Iap2NowPlayingState
import com.shilapi.xcertplay.iap2.message.Iap2PlaybackStatus
import com.shilapi.xcertplay.xingrui.core.CarReturnCoordinator
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 25 款吉利星瑞（E02 / IHU623G / Flyme Auto）媒体中心纯手写标准 Binder 桥：
 * - 零闭源 SDK jar 依赖、严禁使用任何第三方私有 OpenAPI AppId/AppKey；
 * - 严格按 Flyme MediaCenterService 标准 Binder 协议握手：
 *   registerInMusic(TX=19) -> declareMediaCenterCapability(TX=30, [0,2,3]) ->
 *   updateMediaSourceTypeList(TX=7, [6]) -> IMusicPlaybackInfo.Stub(isSupportVrCtrlPlayStatus=true) ->
 *   updateMusicPlaybackState(TX=6) -> updateCurrentSourceType(TX=8, 6) -> requestPlay(TX=5)；
 * - 接收方向盘切歌与「你好星瑞」语音播控回调（onPlay/onPause/onNext/onPrevious/onReplay/ctrlPlay/ctrlPause），
 *   内置 350ms CAS 原子去重锁防止多通道双切；
 * - 焦点被抢时最多以 800ms 退避重抢 4 次（稳定持有 20s 后清零重试计数）；
 * - closeForStrSleepOrReturn() 在 <=100ms 内取消全部挂起定时器、unregister(TX=4) 并 unbindService，
 *   绝不断开蓝牙 HFP 通话链路。
 */
class FlymeMediaCenterBridge(
    private val packageName: String,
    private val transportFactory: () -> MediaCenterTransport,
    private val commandSink: (Iap2MediaRemoteCommand) -> Boolean,
    private val launchIntentProvider: () -> PendingIntent? = { null },
    private val scheduler: TaskScheduler? = null,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val clockNs: () -> Long = { System.nanoTime() },
) : Closeable {
    constructor(
        context: Context,
        commandSink: (Iap2MediaRemoteCommand) -> Boolean,
        launchIntentProvider: () -> PendingIntent? = { null },
    ) : this(
        packageName = context.applicationContext.packageName,
        transportFactory = { AndroidBinderMediaCenterTransport(context.applicationContext) },
        commandSink = commandSink,
        launchIntentProvider = launchIntentProvider,
    )

    data class PlaybackSnapshot(
        val title: String = DEFAULT_TITLE,
        val artist: String = "",
        val album: String = "",
        val durationMs: Long = 0L,
        val elapsedMs: Long = 0L,
        val isPlaying: Boolean = false,
        val queueIndex: Int = 0,
        val lyric: String = "",
        val appName: String = DEFAULT_TITLE,
        val artworkUri: Uri? = null,
        val uuid: String = "",
    ) {
        companion object {
            const val DEFAULT_TITLE = "CarPlay"

            fun fromNowPlaying(
                state: Iap2NowPlayingState?,
                lyric: String = "",
                artworkUri: Uri? = null,
            ): PlaybackSnapshot = fromNowPlayingWithArtworkKey(
                state = state,
                lyric = lyric,
                artworkUri = artworkUri,
                artworkUriKey = artworkUri?.toString(),
            )

            internal fun fromNowPlayingWithArtworkKey(
                state: Iap2NowPlayingState?,
                lyric: String = "",
                artworkUri: Uri? = null,
                artworkUriKey: String? = artworkUri?.toString(),
            ): PlaybackSnapshot {
                if (state == null) return PlaybackSnapshot()
                val title = state.title?.takeIf { it.isNotBlank() }
                    ?: state.appName?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_TITLE
                val artist = state.artist.orEmpty()
                val album = state.album.orEmpty()
                val playing = state.status == Iap2PlaybackStatus.PLAYING ||
                    state.status == Iap2PlaybackStatus.SEEKING_FORWARD ||
                    state.status == Iap2PlaybackStatus.SEEKING_BACKWARD
                val queueIndex = (state.queueIndex ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                val transferId = state.artworkFileTransferId ?: -1
                val artworkHash = artworkUriKey?.hashCode() ?: 0
                val uuid = listOf(
                    title,
                    artist,
                    album,
                    queueIndex.toString(),
                    transferId.toString(),
                    artworkHash.toString(),
                ).joinToString("|")
                return PlaybackSnapshot(
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = (state.durationMillis ?: 0L).coerceAtLeast(0L),
                    elapsedMs = state.elapsedMillis.coerceAtLeast(0L),
                    isPlaying = playing,
                    queueIndex = queueIndex,
                    lyric = lyric,
                    appName = state.appName?.takeIf { it.isNotBlank() } ?: DEFAULT_TITLE,
                    artworkUri = artworkUri,
                    uuid = uuid,
                )
            }
        }
    }

    /** 媒体中心底层 Binder 传输抽象（真机走标准 Android IBinder.transact，JVM 单测可注入假实现）。 */
    interface MediaCenterTransport {
        fun bind(
            onConnected: (MediaCenterServiceProxy) -> Unit,
            onDisconnected: () -> Unit,
        ): Boolean

        fun unbind()
    }

    interface MediaCenterServiceProxy {
        fun registerInMusic(packageName: String, musicClient: IBinder): IBinder?
        fun unregister(token: IBinder): Boolean
        fun requestPlay(token: IBinder): Boolean
        fun updateMusicPlaybackState(token: IBinder, playbackInfo: IBinder): Boolean
        fun updateMediaSourceTypeList(token: IBinder, sourceTypes: IntArray)
        fun updateCurrentSourceType(token: IBinder, sourceType: Int)
        fun updateCurrentProgress(token: IBinder, progressMs: Long)
        fun updateCurrentLyric(token: IBinder, lyric: String)
        fun declareMediaCenterCapability(token: IBinder, capabilities: IntArray)
        fun queryCurrentFocusClient(token: IBinder): String?
    }

    /** 延迟调度抽象，确保 STRMODE 熄火或测试时可立即取消全部挂起定时器。 */
    interface TaskScheduler {
        fun post(task: Runnable)
        fun postDelayed(delayMs: Long, task: Runnable): Cancelable
        fun cancelAll()
        fun shutdown()
    }

    interface Cancelable {
        fun cancel()
    }

    private val stateLock = Any()
    private val started = AtomicBoolean(false)
    private val wheelSeen = AtomicBoolean(false)
    private val lastTrackChangeNs = AtomicLong(0L)
    private val playbackRef = AtomicReference(PlaybackSnapshot())

    @Volatile var wheelControlEnabled: Boolean = true
    @Volatile var focusGrabEnabled: Boolean = true
    @Volatile var inCall: Boolean = false

    private var workerScheduler: TaskScheduler? = null
    private var transport: MediaCenterTransport? = null
    private var serviceProxy: MediaCenterServiceProxy? = null
    private var clientToken: IBinder? = null
    private var weHoldFocus: Boolean = false
    private var focusAcquiredAtMs: Long = 0L
    private var reclaimAttempts: Int = 0
    private var bindRetryAttempt: Int = 0
    private var lastProgressPushMs: Long = Long.MIN_VALUE / 4
    private var pendingReclaim: Cancelable? = null
    private var pendingBindRetry: Cancelable? = null
    private var pendingWatchdog: Cancelable? = null

    val isStarted: Boolean get() = started.get()
    val isRegistered: Boolean get() = synchronized(stateLock) { serviceProxy != null && clientToken != null }
    val hasFocus: Boolean get() = synchronized(stateLock) { weHoldFocus }
    val flymeDispatchesMediaKeys: Boolean get() = wheelSeen.get() && isRegistered

    private val playbackInfoStub: Binder = MusicPlaybackInfoStub(
        packageName = packageName,
        snapshotProvider = { playbackRef.get() },
        launchIntentProvider = launchIntentProvider,
    )

    private val musicClientStub: Binder = MusicClientStub(
        playbackInfoBinder = playbackInfoStub,
        snapshotProvider = { playbackRef.get() },
        onMediaCommand = ::handleIncomingClientCommand,
        onFocusChanged = ::handleFocusChanged,
        onOperationType = { op -> logInfo("media center operationType=$op") },
    )

    /** 暴露给单测直接调用的客户端 Binder Stub。 */
    internal val clientBinderForTest: Binder get() = musicClientStub
    internal val playbackInfoBinderForTest: Binder get() = playbackInfoStub

    /** 注册到一键彻底归还原车协调器，保障 <=100ms 注销媒体中心并释放焦点。 */
    fun bindReturnHook(hookId: String = "flyme-media-center-bridge", order: Int = 15) {
        CarReturnCoordinator.registerHook(id = hookId, order = order) {
            closeForStrSleepOrReturn()
        }
    }

    fun start(): Boolean {
        if (!started.compareAndSet(false, true)) return true
        val sched = scheduler ?: HandlerThreadScheduler("carplay-flyme-media")
        val tp = transportFactory()
        synchronized(stateLock) {
            workerScheduler = sched
            transport = tp
            bindRetryAttempt = 0
            reclaimAttempts = 0
            weHoldFocus = false
        }
        sched.post {
            bindOnWorker()
            scheduleWatchdogOnWorker()
        }
        return true
    }

    fun updateNowPlaying(
        state: Iap2NowPlayingState?,
        lyric: String = playbackRef.get().lyric,
        artworkUri: Uri? = playbackRef.get().artworkUri,
    ) {
        updatePlayback(PlaybackSnapshot.fromNowPlaying(state, lyric, artworkUri))
    }

    fun updatePlayback(snapshot: PlaybackSnapshot, force: Boolean = false) {
        val prev = playbackRef.getAndSet(snapshot)
        if (!started.get()) return
        val sched = synchronized(stateLock) { workerScheduler } ?: return
        val stateChanged = force ||
            prev.title != snapshot.title ||
            prev.artist != snapshot.artist ||
            prev.album != snapshot.album ||
            prev.isPlaying != snapshot.isPlaying ||
            prev.durationMs != snapshot.durationMs ||
            prev.queueIndex != snapshot.queueIndex ||
            prev.artworkUri != snapshot.artworkUri ||
            prev.uuid != snapshot.uuid
        val lyricChanged = force || prev.lyric != snapshot.lyric
        sched.post {
            publishOnWorker(
                snapshot = snapshot,
                pushPlaybackState = stateChanged,
                pushLyric = lyricChanged,
                forceProgress = force,
            )
        }
    }

    /**
     * 连上无线 CarPlay 会话瞬间主动向 Flyme MediaCenter 宣示在线音源焦点：
     * 自动让原车后台自启的蓝牙音乐/伴听电台静音让位，同时不触碰原车蓝牙电话 HFP 链路。
     */
    fun requestPlaybackFocusIfNeeded() {
        if (!started.get()) return
        val sched = synchronized(stateLock) { workerScheduler } ?: return
        sched.post {
            val (proxy, tok) = synchronized(stateLock) { serviceProxy to clientToken }
            if (proxy == null || tok == null) return@post
            runCatching { proxy.updateCurrentSourceType(tok, SOURCE_TYPE_ONLINE) }
            runCatching { proxy.requestPlay(tok) }
        }
    }

    /**
     * 350ms CAS 原子切歌去重锁：
     * 供 IMusicClient、MediaSession 与语义按键广播共享，避免一次方向盘按键触发两次切歌。
     */
    fun claimTrackChange(nowNs: Long = clockNs()): Boolean {
        while (true) {
            val prev = lastTrackChangeNs.get()
            if (prev != 0L && (nowNs - prev) < TRACK_CHANGE_DEDUP_NS) {
                return false
            }
            if (lastTrackChangeNs.compareAndSet(prev, nowNs)) {
                return true
            }
        }
    }

    /**
     * STRMODE 熄火休眠（<=100ms 零耗电红线）与一键退出归还路径：
     * - 立即取消全部挂起定时器（重连、看门狗、焦点退避重抢）；
     * - 同步推送暂停态、调用 unregister(TX=4) 并 unbindService；
     * - 绝不断开蓝牙 HFP。
     */
    fun closeForStrSleepOrReturn() {
        started.set(false)
        val sched: TaskScheduler?
        val tp: MediaCenterTransport?
        val svc: MediaCenterServiceProxy?
        val tok: IBinder?
        synchronized(stateLock) {
            pendingReclaim?.cancel()
            pendingReclaim = null
            pendingBindRetry?.cancel()
            pendingBindRetry = null
            pendingWatchdog?.cancel()
            pendingWatchdog = null
            sched = workerScheduler
            workerScheduler = null
            tp = transport
            transport = null
            svc = serviceProxy
            serviceProxy = null
            tok = clientToken
            clientToken = null
            weHoldFocus = false
            reclaimAttempts = 0
        }
        sched?.cancelAll()
        playbackRef.set(PlaybackSnapshot(isPlaying = false))
        if (svc != null && tok != null) {
            runCatching { svc.updateMusicPlaybackState(tok, playbackInfoStub) }
            runCatching { svc.unregister(tok) }
        }
        if (tp != null) {
            runCatching { tp.unbind() }
        }
        sched?.shutdown()
    }

    override fun close() {
        closeForStrSleepOrReturn()
    }

    private fun bindOnWorker() {
        if (!started.get()) return
        val tp = synchronized(stateLock) { transport } ?: return
        val ok = runCatching {
            tp.bind(
                onConnected = { proxy ->
                    val sched = synchronized(stateLock) { workerScheduler } ?: return@bind
                    sched.post { onServiceConnectedOnWorker(proxy) }
                },
                onDisconnected = {
                    val sched = synchronized(stateLock) { workerScheduler } ?: return@bind
                    sched.post { onServiceDisconnectedOnWorker() }
                },
            )
        }.getOrDefault(false)
        if (!ok) {
            scheduleBindRetryOnWorker()
        }
    }

    private fun onServiceConnectedOnWorker(proxy: MediaCenterServiceProxy) {
        if (!started.get()) return
        synchronized(stateLock) {
            pendingBindRetry?.cancel()
            pendingBindRetry = null
            bindRetryAttempt = 0
            serviceProxy = proxy
        }
        restoreRegistrationOnWorker(proxy)
    }

    private fun onServiceDisconnectedOnWorker() {
        synchronized(stateLock) {
            serviceProxy = null
            clientToken = null
            weHoldFocus = false
            pendingReclaim?.cancel()
            pendingReclaim = null
            bindRetryAttempt = 0
        }
        if (started.get()) {
            scheduleBindRetryOnWorker()
        }
    }

    private fun restoreRegistrationOnWorker(proxy: MediaCenterServiceProxy) {
        if (!started.get()) return
        val existingToken = synchronized(stateLock) { clientToken }
        val token = existingToken ?: runCatching {
            proxy.registerInMusic(packageName, musicClientStub)
        }.onFailure { err ->
            logWarn("registerInMusic failed: ${err.message}")
        }.getOrNull()

        if (token == null) {
            scheduleBindRetryOnWorker()
            return
        }
        synchronized(stateLock) {
            clientToken = token
        }

        val capabilities = if (wheelControlEnabled) {
            CAPABILITIES_WITH_WHEEL_CONTROL
        } else {
            CAPABILITIES_INFO_ONLY
        }
        runCatching { proxy.declareMediaCenterCapability(token, capabilities) }
            .onFailure { logWarn("declareMediaCenterCapability failed: ${it.message}") }
        runCatching { proxy.updateMediaSourceTypeList(token, intArrayOf(SOURCE_TYPE_ONLINE)) }
            .onFailure { logWarn("updateMediaSourceTypeList failed: ${it.message}") }

        publishOnWorker(
            snapshot = playbackRef.get(),
            pushPlaybackState = true,
            pushLyric = true,
            forceProgress = true,
        )

        runCatching { proxy.updateCurrentSourceType(token, SOURCE_TYPE_ONLINE) }
            .onFailure { logWarn("updateCurrentSourceType failed: ${it.message}") }

        reclaimFocusOnWorker(proxy, token)
    }

    private fun publishOnWorker(
        snapshot: PlaybackSnapshot,
        pushPlaybackState: Boolean,
        pushLyric: Boolean,
        forceProgress: Boolean,
    ) {
        if (!started.get()) return
        val (proxy, token) = synchronized(stateLock) { serviceProxy to clientToken }
        if (proxy == null || token == null) return

        if (pushPlaybackState) {
            runCatching { proxy.updateMusicPlaybackState(token, playbackInfoStub) }
                .onFailure { logWarn("updateMusicPlaybackState failed: ${it.message}") }
        }
        val nowMs = clockMs()
        if (forceProgress || (nowMs - lastProgressPushMs) >= PROGRESS_THROTTLE_MS) {
            lastProgressPushMs = nowMs
            runCatching { proxy.updateCurrentProgress(token, snapshot.elapsedMs) }
                .onFailure { logWarn("updateCurrentProgress failed: ${it.message}") }
        }
        if (pushLyric) {
            runCatching { proxy.updateCurrentLyric(token, snapshot.lyric) }
                .onFailure { logWarn("updateCurrentLyric failed: ${it.message}") }
        }
    }

    private fun reclaimFocusOnWorker(proxy: MediaCenterServiceProxy, token: IBinder) {
        if (!started.get() || !wheelControlEnabled || !focusGrabEnabled || inCall) return
        val currentFocus = runCatching { proxy.queryCurrentFocusClient(token) }.getOrNull()
        if (currentFocus == packageName) {
            synchronized(stateLock) {
                weHoldFocus = true
                if (focusAcquiredAtMs == 0L) focusAcquiredAtMs = clockMs()
            }
            return
        }
        if (isVoiceAssistantFocusClient(currentFocus)) {
            logInfo("media center focus held by OEM voice assistant ($currentFocus); yielding")
            return
        }
        val granted = runCatching { proxy.requestPlay(token) }.getOrDefault(false)
        if (granted) {
            synchronized(stateLock) {
                weHoldFocus = true
                focusAcquiredAtMs = clockMs()
            }
            runCatching { proxy.updateCurrentSourceType(token, SOURCE_TYPE_ONLINE) }
            publishOnWorker(
                snapshot = playbackRef.get(),
                pushPlaybackState = true,
                pushLyric = true,
                forceProgress = true,
            )
        }
    }

    private fun handleFocusChanged(focusClientPkg: String?) {
        if (!started.get()) return
        val sched = synchronized(stateLock) { workerScheduler } ?: return
        sched.post {
            if (!started.get()) return@post
            if (focusClientPkg == packageName) {
                synchronized(stateLock) {
                    weHoldFocus = true
                    focusAcquiredAtMs = clockMs()
                    pendingReclaim?.cancel()
                    pendingReclaim = null
                }
                return@post
            }
            if (isVoiceAssistantFocusClient(focusClientPkg)) {
                synchronized(stateLock) {
                    weHoldFocus = false
                    pendingReclaim?.cancel()
                    pendingReclaim = null
                }
                logInfo("media center focus switched to OEM voice assistant ($focusClientPkg); skipping reclaim")
                return@post
            }
            val nowMs = clockMs()
            val shouldRetry = synchronized(stateLock) {
                val heldDuration = if (weHoldFocus && focusAcquiredAtMs > 0L) {
                    nowMs - focusAcquiredAtMs
                } else {
                    0L
                }
                if (heldDuration >= FOCUS_STABLE_RESET_MS) {
                    reclaimAttempts = 0
                }
                weHoldFocus = false
                if (!wheelControlEnabled || !focusGrabEnabled || inCall) {
                    false
                } else if (reclaimAttempts < MAX_RECLAIM_ATTEMPTS) {
                    reclaimAttempts++
                    true
                } else {
                    false
                }
            }
            if (shouldRetry) {
                synchronized(stateLock) {
                    pendingReclaim?.cancel()
                    pendingReclaim = sched.postDelayed(RECLAIM_DELAY_MS) {
                        if (!started.get()) return@postDelayed
                        val (proxy, token) = synchronized(stateLock) { serviceProxy to clientToken }
                        if (proxy != null && token != null) {
                            reclaimFocusOnWorker(proxy, token)
                        }
                    }
                }
            }
        }
    }

    private fun handleIncomingClientCommand(command: Iap2MediaRemoteCommand): Boolean {
        if (!started.get()) return false
        wheelSeen.set(true)
        if (command == Iap2MediaRemoteCommand.NEXT || command == Iap2MediaRemoteCommand.PREVIOUS) {
            if (!claimTrackChange()) {
                logInfo("media center track command $command deduplicated within 350ms")
                return true
            }
        }
        return runCatching { commandSink(command) }.getOrDefault(false)
    }

    private fun scheduleBindRetryOnWorker() {
        if (!started.get()) return
        val sched = synchronized(stateLock) { workerScheduler } ?: return
        val delayMs = synchronized(stateLock) {
            val idx = bindRetryAttempt.coerceAtMost(BIND_RETRY_DELAYS_MS.lastIndex)
            bindRetryAttempt++
            BIND_RETRY_DELAYS_MS[idx]
        }
        synchronized(stateLock) {
            pendingBindRetry?.cancel()
            pendingBindRetry = sched.postDelayed(delayMs) {
                if (started.get()) bindOnWorker()
            }
        }
    }

    private fun scheduleWatchdogOnWorker() {
        if (!started.get()) return
        val sched = synchronized(stateLock) { workerScheduler } ?: return
        synchronized(stateLock) {
            pendingWatchdog?.cancel()
            pendingWatchdog = sched.postDelayed(WATCHDOG_INTERVAL_MS) {
                if (!started.get()) return@postDelayed
                val (proxy, token) = synchronized(stateLock) { serviceProxy to clientToken }
                when {
                    proxy == null -> bindOnWorker()
                    token == null -> restoreRegistrationOnWorker(proxy)
                }
                scheduleWatchdogOnWorker()
            }
        }
    }

    private fun logInfo(msg: String) {
        runCatching { Log.i(TAG, LogSanitizer.sanitize(msg)) }
    }

    private fun logWarn(msg: String) {
        runCatching { Log.w(TAG, LogSanitizer.sanitize(msg)) }
    }

    /** 标准 Android HandlerThread 调度器。 */
    private class HandlerThreadScheduler(name: String) : TaskScheduler {
        private val thread = HandlerThread(name).apply { start() }
        private val handler = Handler(thread.looper)

        override fun post(task: Runnable) {
            handler.post(task)
        }

        override fun postDelayed(delayMs: Long, task: Runnable): Cancelable {
            handler.postDelayed(task, delayMs)
            return object : Cancelable {
                override fun cancel() {
                    handler.removeCallbacks(task)
                }
            }
        }

        override fun cancelAll() {
            handler.removeCallbacksAndMessages(null)
        }

        override fun shutdown() {
            handler.removeCallbacksAndMessages(null)
            thread.quit()
        }
    }

    /** 纯手写标准 Android Binder 绑定与 IMediaCenterSvc Proxy（零闭源 SDK jar）。 */
    private class AndroidBinderMediaCenterTransport(
        private val appContext: Context,
    ) : MediaCenterTransport {
        @Volatile private var bound = false
        private var connection: ServiceConnection? = null

        override fun bind(
            onConnected: (MediaCenterServiceProxy) -> Unit,
            onDisconnected: () -> Unit,
        ): Boolean {
            unbind()
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service != null) {
                        onConnected(RawMediaCenterSvcProxy(service))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    onDisconnected()
                }

                override fun onBindingDied(name: ComponentName?) {
                    onDisconnected()
                }
            }
            val intent = Intent(ACTION_MEDIA_CENTER_SERVICE).setComponent(
                ComponentName(MEDIA_CENTER_PACKAGE, MEDIA_CENTER_SERVICE_CLASS),
            )
            val ok = appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            if (ok) {
                connection = conn
                bound = true
            }
            return ok
        }

        override fun unbind() {
            val conn = connection
            connection = null
            if (bound && conn != null) {
                bound = false
                runCatching { appContext.unbindService(conn) }
            }
        }
    }

    /** 严格对齐 ecarx.xsf.mediacenter.IMediaCenterSvc 字节级 Parcel 协议的裸 Binder Proxy。 */
    internal class RawMediaCenterSvcProxy(
        private val remote: IBinder,
    ) : MediaCenterServiceProxy {
        override fun registerInMusic(packageName: String, musicClient: IBinder): IBinder? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeString(packageName)
                data.writeStrongBinder(musicClient)
                remote.transact(TX_REGISTER_IN_MUSIC, data, reply, 0)
                reply.readException()
                reply.readStrongBinder()
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun unregister(token: IBinder): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                remote.transact(TX_UNREGISTER, data, reply, 0)
                reply.readException()
                reply.readInt() != 0
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun requestPlay(token: IBinder): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                remote.transact(TX_REQUEST_PLAY, data, reply, 0)
                reply.readException()
                reply.readInt() != 0
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun updateMusicPlaybackState(token: IBinder, playbackInfo: IBinder): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                data.writeStrongBinder(playbackInfo)
                remote.transact(TX_UPDATE_MUSIC_PLAYBACK_STATE, data, reply, 0)
                reply.readException()
                reply.readInt() != 0
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun updateMediaSourceTypeList(token: IBinder, sourceTypes: IntArray) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                data.writeIntArray(sourceTypes)
                remote.transact(TX_UPDATE_MEDIA_SOURCE_TYPE_LIST, data, reply, 0)
                reply.readException()
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun updateCurrentSourceType(token: IBinder, sourceType: Int) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                data.writeInt(sourceType)
                remote.transact(TX_UPDATE_CURRENT_SOURCE_TYPE, data, reply, 0)
                reply.readException()
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun updateCurrentProgress(token: IBinder, progressMs: Long) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                data.writeLong(progressMs)
                remote.transact(TX_UPDATE_CURRENT_PROGRESS, data, reply, 0)
                reply.readException()
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun updateCurrentLyric(token: IBinder, lyric: String) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                data.writeString(lyric)
                remote.transact(TX_UPDATE_CURRENT_LYRIC, data, reply, 0)
                reply.readException()
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun declareMediaCenterCapability(token: IBinder, capabilities: IntArray) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                data.writeIntArray(capabilities)
                remote.transact(TX_DECLARE_MEDIA_CENTER_CAPABILITY, data, reply, 0)
                reply.readException()
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        override fun queryCurrentFocusClient(token: IBinder): String? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR_MEDIA_CENTER_SVC)
                data.writeStrongBinder(token)
                remote.transact(TX_QUERY_CURRENT_FOCUS_CLIENT, data, reply, 0)
                reply.readException()
                reply.readString()
            } finally {
                reply.recycle()
                data.recycle()
            }
        }
    }

    /** 严格对齐 ecarx.xsf.mediacenter.IMusicClient (TX 1..34) 的客户端 Binder Stub。 */
    internal class MusicClientStub(
        private val playbackInfoBinder: IBinder,
        private val snapshotProvider: () -> PlaybackSnapshot,
        private val onMediaCommand: (Iap2MediaRemoteCommand) -> Boolean,
        private val onFocusChanged: (String?) -> Unit,
        private val onOperationType: (Int) -> Unit = {},
    ) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(DESCRIPTOR_MUSIC_CLIENT)
                return true
            }
            if (code !in 1..34) {
                return super.onTransact(code, data, reply, flags)
            }
            data.enforceInterface(DESCRIPTOR_MUSIC_CLIENT)
            val out = reply ?: return true
            when (code) {
                CLIENT_TX_ON_PLAY -> {
                    val ok = onMediaCommand(Iap2MediaRemoteCommand.PLAY)
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_ON_PAUSE -> {
                    val ok = onMediaCommand(Iap2MediaRemoteCommand.PAUSE)
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_ON_NEXT -> {
                    val ok = onMediaCommand(Iap2MediaRemoteCommand.NEXT)
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_ON_PREVIOUS -> {
                    val ok = onMediaCommand(Iap2MediaRemoteCommand.PREVIOUS)
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_ON_SOURCE_SELECTED -> {
                    val sourceType = data.readInt()
                    val ok = if (sourceType == SOURCE_TYPE_ONLINE) {
                        onMediaCommand(Iap2MediaRemoteCommand.PLAY)
                        true
                    } else {
                        false
                    }
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_GET_MUSIC_PLAYBACK_INFO -> {
                    out.writeNoException()
                    out.writeStrongBinder(playbackInfoBinder)
                }
                CLIENT_TX_GET_MEDIA_SOURCE_TYPE_LIST -> {
                    out.writeNoException()
                    out.writeIntArray(intArrayOf(SOURCE_TYPE_ONLINE))
                }
                CLIENT_TX_GET_CURRENT_SOURCE_TYPE -> {
                    out.writeNoException()
                    out.writeInt(SOURCE_TYPE_ONLINE)
                }
                CLIENT_TX_GET_CURRENT_PROGRESS -> {
                    out.writeNoException()
                    out.writeLong(snapshotProvider().elapsedMs)
                }
                CLIENT_TX_GET_PLAYLIST -> {
                    data.readInt()
                    out.writeNoException()
                    out.writeInt(0) // empty typed list
                }
                CLIENT_TX_ON_SOURCE_CHANGED -> {
                    val sourceType = data.readInt()
                    data.readString()
                    val ok = if (sourceType == SOURCE_TYPE_ONLINE) {
                        onMediaCommand(Iap2MediaRemoteCommand.PLAY)
                        true
                    } else {
                        false
                    }
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_ON_REPLAY -> {
                    val ok = onMediaCommand(Iap2MediaRemoteCommand.PLAY)
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_ON_FOCUS_CHANGED -> {
                    val currentFocus = data.readString()
                    out.writeNoException()
                    onFocusChanged(currentFocus)
                }
                CLIENT_TX_ON_EXIT -> {
                    onMediaCommand(Iap2MediaRemoteCommand.PAUSE)
                    out.writeNoException()
                    out.writeInt(1)
                }
                CLIENT_TX_GET_CONTENT_LIST -> {
                    out.writeNoException()
                    out.writeInt(0) // empty typed list
                }
                CLIENT_TX_GET_MULTI_MEDIA_LIST -> {
                    data.createIntArray()
                    out.writeNoException()
                    out.writeInt(0) // null Parcelable
                }
                CLIENT_TX_CTRL_PLAY_MEDIA_LIST -> {
                    data.readInt()
                    val ok = onMediaCommand(Iap2MediaRemoteCommand.PLAY)
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_CTRL_PAUSE_MEDIA_LIST -> {
                    data.readInt()
                    val ok = onMediaCommand(Iap2MediaRemoteCommand.PAUSE)
                    out.writeNoException()
                    out.writeInt(if (ok) 1 else 0)
                }
                CLIENT_TX_CTRL_COLLECT -> {
                    data.readInt()
                    data.readInt()
                    out.writeNoException()
                    out.writeInt(0)
                }
                CLIENT_TX_OPERATION_TYPE -> {
                    val opType = data.readInt()
                    out.writeNoException()
                    onOperationType(opType)
                }
                CLIENT_TX_CTRL_COLLECT_BY_UUID -> {
                    data.readInt()
                    data.readString()
                    data.readInt()
                    out.writeNoException()
                }
                else -> {
                    out.writeNoException()
                    out.writeInt(0)
                }
            }
            return true
        }
    }

    /** 严格对齐 ecarx.xsf.mediacenter.IMusicPlaybackInfo (TX 1..33) 的客户端 Binder Stub。 */
    internal class MusicPlaybackInfoStub(
        private val packageName: String,
        private val snapshotProvider: () -> PlaybackSnapshot,
        private val launchIntentProvider: () -> PendingIntent?,
    ) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(DESCRIPTOR_MUSIC_PLAYBACK_INFO)
                return true
            }
            if (code !in 1..33) {
                return super.onTransact(code, data, reply, flags)
            }
            data.enforceInterface(DESCRIPTOR_MUSIC_PLAYBACK_INFO)
            val out = reply ?: return true
            val snap = snapshotProvider()
            out.writeNoException()
            when (code) {
                INFO_TX_GET_LAUNCH_INTENT,
                INFO_TX_GET_PLAYER_INTENT,
                -> {
                    val pi = launchIntentProvider()
                    if (pi != null) {
                        out.writeInt(1)
                        pi.writeToParcel(out, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                    } else {
                        out.writeInt(0)
                    }
                }
                INFO_TX_GET_TITLE -> out.writeString(snap.title.ifBlank { PlaybackSnapshot.DEFAULT_TITLE })
                INFO_TX_GET_ARTIST -> out.writeString(snap.artist)
                INFO_TX_GET_ALBUM -> out.writeString(snap.album)
                INFO_TX_GET_RADIO_FREQUENCY,
                INFO_TX_GET_RADIO_STATION_NAME,
                INFO_TX_GET_PLAYING_MEDIA_LIST_ID,
                -> out.writeString("")
                INFO_TX_GET_LYRIC_CONTENT -> out.writeString(snap.lyric)
                INFO_TX_GET_DURATION -> out.writeLong(snap.durationMs.coerceAtLeast(0L))
                INFO_TX_GET_QUEUE_POSITION -> out.writeInt(snap.queueIndex.coerceAtLeast(0))
                INFO_TX_GET_SOURCE_TYPE -> out.writeInt(SOURCE_TYPE_ONLINE)
                INFO_TX_GET_PLAYBACK_STATUS -> out.writeInt(if (snap.isPlaying) 1 else 0)
                INFO_TX_GET_CURRENT_LYRIC_SENTENCE -> out.writeString(snap.lyric)
                INFO_TX_GET_ARTWORK -> {
                    val uri = snap.artworkUri
                    if (uri != null) {
                        out.writeInt(1)
                        uri.writeToParcel(out, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                    } else {
                        out.writeInt(0)
                    }
                }
                INFO_TX_GET_MEDIA_PATH,
                INFO_TX_GET_LYRIC_URI,
                INFO_TX_GET_PREVIOUS_ARTWORK,
                INFO_TX_GET_NEXT_ARTWORK,
                -> out.writeInt(0)
                INFO_TX_GET_UUID -> out.writeString(snap.uuid)
                INFO_TX_GET_APP_NAME -> out.writeString(snap.appName.ifBlank { PlaybackSnapshot.DEFAULT_TITLE })
                INFO_TX_GET_APP_ICON -> out.writeString("android.resource://$packageName/mipmap/ic_xingrui_carplay")
                INFO_TX_GET_PACKAGE_NAME -> out.writeString(packageName)
                INFO_TX_IS_SUPPORT_VR_CTRL_PLAY_STATUS -> out.writeInt(1) // true: 支持原车语音控播
                else -> out.writeInt(0)
            }
            return true
        }
    }

    companion object {
        private const val TAG = "xingrui-flyme-media"

        const val ACTION_MEDIA_CENTER_SERVICE = "ecarx.xsf.MEDIA_CENTER_SERVICE"
        const val MEDIA_CENTER_PACKAGE = "ecarx.xsf.mediacenter"
        const val MEDIA_CENTER_SERVICE_CLASS = "ecarx.xsf.mediacenter.MediaCenterService"

        const val DESCRIPTOR_MEDIA_CENTER_SVC = "ecarx.xsf.mediacenter.IMediaCenterSvc"
        const val DESCRIPTOR_MUSIC_CLIENT = "ecarx.xsf.mediacenter.IMusicClient"
        const val DESCRIPTOR_MUSIC_PLAYBACK_INFO = "ecarx.xsf.mediacenter.IMusicPlaybackInfo"

        const val SOURCE_TYPE_ONLINE = 6
        val CAPABILITIES_WITH_WHEEL_CONTROL = intArrayOf(0, 2, 3)
        val CAPABILITIES_INFO_ONLY = intArrayOf(2, 3)

        // IMediaCenterSvc transaction codes
        const val TX_UNREGISTER = 4
        const val TX_REQUEST_PLAY = 5
        const val TX_UPDATE_MUSIC_PLAYBACK_STATE = 6
        const val TX_UPDATE_MEDIA_SOURCE_TYPE_LIST = 7
        const val TX_UPDATE_CURRENT_SOURCE_TYPE = 8
        const val TX_UPDATE_CURRENT_PROGRESS = 10
        const val TX_UPDATE_CURRENT_LYRIC = 14
        const val TX_REGISTER_IN_MUSIC = 19
        const val TX_DECLARE_MEDIA_CENTER_CAPABILITY = 30
        const val TX_QUERY_CURRENT_FOCUS_CLIENT = 42

        // IMusicClient transaction codes
        const val CLIENT_TX_ON_PLAY = 1
        const val CLIENT_TX_ON_PAUSE = 2
        const val CLIENT_TX_ON_NEXT = 3
        const val CLIENT_TX_ON_PREVIOUS = 4
        const val CLIENT_TX_ON_SOURCE_SELECTED = 8
        const val CLIENT_TX_GET_MUSIC_PLAYBACK_INFO = 10
        const val CLIENT_TX_GET_MEDIA_SOURCE_TYPE_LIST = 11
        const val CLIENT_TX_GET_CURRENT_SOURCE_TYPE = 12
        const val CLIENT_TX_GET_CURRENT_PROGRESS = 13
        const val CLIENT_TX_GET_PLAYLIST = 14
        const val CLIENT_TX_ON_SOURCE_CHANGED = 17
        const val CLIENT_TX_ON_REPLAY = 18
        const val CLIENT_TX_ON_FOCUS_CHANGED = 25
        const val CLIENT_TX_ON_EXIT = 26
        const val CLIENT_TX_GET_CONTENT_LIST = 28
        const val CLIENT_TX_GET_MULTI_MEDIA_LIST = 29
        const val CLIENT_TX_CTRL_PLAY_MEDIA_LIST = 30
        const val CLIENT_TX_CTRL_PAUSE_MEDIA_LIST = 31
        const val CLIENT_TX_CTRL_COLLECT = 32
        const val CLIENT_TX_OPERATION_TYPE = 33
        const val CLIENT_TX_CTRL_COLLECT_BY_UUID = 34

        // IMusicPlaybackInfo transaction codes
        const val INFO_TX_GET_LAUNCH_INTENT = 1
        const val INFO_TX_GET_TITLE = 2
        const val INFO_TX_GET_ARTIST = 3
        const val INFO_TX_GET_ALBUM = 4
        const val INFO_TX_GET_RADIO_FREQUENCY = 5
        const val INFO_TX_GET_RADIO_STATION_NAME = 6
        const val INFO_TX_GET_DURATION = 7
        const val INFO_TX_GET_QUEUE_POSITION = 8
        const val INFO_TX_GET_SOURCE_TYPE = 9
        const val INFO_TX_GET_MEDIA_PATH = 10
        const val INFO_TX_GET_PLAYBACK_STATUS = 11
        const val INFO_TX_GET_LYRIC_CONTENT = 12
        const val INFO_TX_GET_LYRIC_URI = 13
        const val INFO_TX_GET_CURRENT_LYRIC_SENTENCE = 14
        const val INFO_TX_GET_PREVIOUS_ARTWORK = 15
        const val INFO_TX_GET_ARTWORK = 16
        const val INFO_TX_GET_NEXT_ARTWORK = 17
        const val INFO_TX_GET_UUID = 24
        const val INFO_TX_GET_APP_NAME = 25
        const val INFO_TX_GET_APP_ICON = 26
        const val INFO_TX_GET_PACKAGE_NAME = 27
        const val INFO_TX_IS_SUPPORT_VR_CTRL_PLAY_STATUS = 29
        const val INFO_TX_GET_PLAYING_MEDIA_LIST_ID = 30
        const val INFO_TX_GET_PLAYER_INTENT = 33

        const val TRACK_CHANGE_DEDUP_NS = 350_000_000L
        const val RECLAIM_DELAY_MS = 800L
        const val MAX_RECLAIM_ATTEMPTS = 4
        const val FOCUS_STABLE_RESET_MS = 20_000L
        const val PROGRESS_THROTTLE_MS = 1_000L
        const val WATCHDOG_INTERVAL_MS = 15_000L
        val BIND_RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L, 5_000L, 10_000L, 15_000L)

        private val VOICE_ASSISTANT_CLIENT_TOKENS = listOf(
            ".vr",
            "_vr",
            "vrservice",
            "voice",
            "speech",
            "assistant",
            "iflytek",
            "aispeech",
            "wakeup",
            "xiaoqi",
            "aicy",
        )

        /** 识别吉利/亿咖通/Flyme 原车语音助手包名，焦点切给原车语音时绝不 800ms 反抢。 */
        fun isVoiceAssistantFocusClient(clientPackage: String?): Boolean {
            val normalized = clientPackage?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
            return VOICE_ASSISTANT_CLIENT_TOKENS.any { token -> normalized.contains(token) }
        }
    }
}
