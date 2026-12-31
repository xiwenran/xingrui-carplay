package com.shilapi.xcertplay.xingrui.audio

import android.os.Binder
import android.os.IBinder
import com.shilapi.xcertplay.iap2.message.Iap2MediaRemoteCommand
import com.shilapi.xcertplay.iap2.message.Iap2NowPlayingState
import com.shilapi.xcertplay.iap2.message.Iap2PlaybackStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FlymeMediaCenterBridgeTest {

    private class FakeScheduler : FlymeMediaCenterBridge.TaskScheduler {
        data class Scheduled(val runAtMs: Long, val task: Runnable, var cancelled: Boolean = false)

        var nowMs: Long = 1_000L
        val delayed = mutableListOf<Scheduled>()
        var cancelAllCalls = 0
        var shutdownCalls = 0

        override fun post(task: Runnable) {
            task.run()
        }

        override fun postDelayed(delayMs: Long, task: Runnable): FlymeMediaCenterBridge.Cancelable {
            val item = Scheduled(nowMs + delayMs, task)
            delayed.add(item)
            return object : FlymeMediaCenterBridge.Cancelable {
                override fun cancel() {
                    item.cancelled = true
                }
            }
        }

        fun advanceBy(ms: Long) {
            nowMs += ms
            while (true) {
                val next = delayed
                    .filter { !it.cancelled && it.runAtMs <= nowMs }
                    .minByOrNull { it.runAtMs } ?: break
                delayed.remove(next)
                next.task.run()
            }
        }

        fun activeDelayedCount(): Int = delayed.count { !it.cancelled }

        override fun cancelAll() {
            cancelAllCalls++
            delayed.forEach { it.cancelled = true }
            delayed.clear()
        }

        override fun shutdown() {
            shutdownCalls++
            cancelAll()
        }
    }

    private class FakeProxy : FlymeMediaCenterBridge.MediaCenterServiceProxy {
        val calls = mutableListOf<String>()
        val token: IBinder = Binder()
        var currentFocusClient: String? = "com.flyme.auto.localmusic.bluetooth"
        var declaredCaps: IntArray? = null
        var sourceTypes: IntArray? = null
        var requestPlayCount = 0
        var unregisterCount = 0

        override fun registerInMusic(packageName: String, musicClient: IBinder): IBinder {
            calls.add("registerInMusic:$packageName")
            return token
        }

        override fun unregister(token: IBinder): Boolean {
            unregisterCount++
            calls.add("unregister")
            return true
        }

        override fun requestPlay(token: IBinder): Boolean {
            requestPlayCount++
            calls.add("requestPlay")
            currentFocusClient = "com.xili.xingrui.carplay"
            return true
        }

        override fun updateMusicPlaybackState(token: IBinder, playbackInfo: IBinder): Boolean {
            calls.add("updateMusicPlaybackState")
            return true
        }

        override fun updateMediaSourceTypeList(token: IBinder, sourceTypes: IntArray) {
            this.sourceTypes = sourceTypes.copyOf()
            calls.add("updateMediaSourceTypeList:${sourceTypes.joinToString(",")}")
        }

        override fun updateCurrentSourceType(token: IBinder, sourceType: Int) {
            calls.add("updateCurrentSourceType:$sourceType")
        }

        override fun updateCurrentProgress(token: IBinder, progressMs: Long) {
            calls.add("updateCurrentProgress:$progressMs")
        }

        override fun updateCurrentLyric(token: IBinder, lyric: String) {
            calls.add("updateCurrentLyric:$lyric")
        }

        override fun declareMediaCenterCapability(token: IBinder, capabilities: IntArray) {
            declaredCaps = capabilities.copyOf()
            calls.add("declareMediaCenterCapability:${capabilities.joinToString(",")}")
        }

        override fun queryCurrentFocusClient(token: IBinder): String? {
            calls.add("queryCurrentFocusClient")
            return currentFocusClient
        }
    }

    private class FakeTransport(
        private val proxy: FakeProxy,
    ) : FlymeMediaCenterBridge.MediaCenterTransport {
        var bound = false
        var unbindCount = 0
        private var onConnectedCb: ((FlymeMediaCenterBridge.MediaCenterServiceProxy) -> Unit)? = null

        override fun bind(
            onConnected: (FlymeMediaCenterBridge.MediaCenterServiceProxy) -> Unit,
            onDisconnected: () -> Unit,
        ): Boolean {
            bound = true
            onConnectedCb = onConnected
            onConnected(proxy)
            return true
        }

        override fun unbind() {
            if (bound) {
                bound = false
                unbindCount++
            }
        }
    }

    @Test
    fun handshakeRegistersDeclaresCapabilitiesSetsSourceType6AndRequestsPlayInOrder() {
        val scheduler = FakeScheduler()
        val proxy = FakeProxy()
        val transport = FakeTransport(proxy)
        val receivedCommands = mutableListOf<Iap2MediaRemoteCommand>()

        val bridge = FlymeMediaCenterBridge(
            packageName = "com.xili.xingrui.carplay",
            transportFactory = { transport },
            commandSink = { receivedCommands.add(it); true },
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
            clockNs = { scheduler.nowMs * 1_000_000L },
        )

        assertTrue(bridge.start())
        assertTrue(bridge.isRegistered)
        assertTrue(bridge.hasFocus)
        assertArrayEquals(intArrayOf(0, 2, 3), proxy.declaredCaps)
        assertArrayEquals(intArrayOf(6), proxy.sourceTypes)

        val expectedPrefix = listOf(
            "registerInMusic:com.xili.xingrui.carplay",
            "declareMediaCenterCapability:0,2,3",
            "updateMediaSourceTypeList:6",
            "updateMusicPlaybackState",
            "updateCurrentProgress:0",
            "updateCurrentLyric:",
            "updateCurrentSourceType:6",
            "queryCurrentFocusClient",
            "requestPlay",
        )
        assertEquals(expectedPrefix, proxy.calls.take(expectedPrefix.size))

        // STRMODE / 一键退出：取消所有定时器、unregister(TX=4) 并 unbind
        bridge.closeForStrSleepOrReturn()
        assertFalse(bridge.isStarted)
        assertFalse(bridge.isRegistered)
        assertEquals(0, scheduler.activeDelayedCount())
        assertTrue(scheduler.cancelAllCalls >= 1)
        assertEquals(1, proxy.unregisterCount)
        assertEquals(1, transport.unbindCount)
    }

    @Test
    fun trackChangeCasLockDeduplicatesWithin350ms() {
        var nowNs = 1_000_000_000L
        val bridge = FlymeMediaCenterBridge(
            packageName = "com.xili.xingrui.carplay",
            transportFactory = { FakeTransport(FakeProxy()) },
            commandSink = { true },
            scheduler = FakeScheduler(),
            clockNs = { nowNs },
        )

        assertTrue(bridge.claimTrackChange())
        nowNs += 150_000_000L // +150ms < 350ms -> 去重拦截
        assertFalse(bridge.claimTrackChange())
        nowNs += 199_000_000L // +349ms < 350ms -> 仍拦截
        assertFalse(bridge.claimTrackChange())
        nowNs += 2_000_000L   // +351ms >= 350ms -> 放行
        assertTrue(bridge.claimTrackChange())
    }

    @Test
    fun focusLossReclaimsWith800msBackoffUpToFourAttemptsAndCancelsOnStrSleep() {
        val scheduler = FakeScheduler()
        val proxy = FakeProxy()
        val transport = FakeTransport(proxy)
        val bridge = FlymeMediaCenterBridge(
            packageName = "com.xili.xingrui.carplay",
            transportFactory = { transport },
            commandSink = { true },
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
        )
        bridge.start()
        assertEquals(1, proxy.requestPlayCount)

        // 通过反射调用私有 handleFocusChanged 模拟服务端回调 TX=25
        val focusMethod = FlymeMediaCenterBridge::class.java
            .getDeclaredMethod("handleFocusChanged", String::class.java)
            .apply { isAccessible = true }

        // 连续被抢焦点 5 次，最多仅触发 4 次 800ms 退避重抢
        repeat(5) {
            proxy.currentFocusClient = "com.tencent.qqmusiccar"
            focusMethod.invoke(bridge, "com.tencent.qqmusiccar")
            scheduler.advanceBy(800L)
        }
        assertEquals(1 + FlymeMediaCenterBridge.MAX_RECLAIM_ATTEMPTS, proxy.requestPlayCount)

        // 若稳定持有 >=20s 后再次被抢，计数归零，但 STR 休眠时必须立即取消挂起 Timer
        focusMethod.invoke(bridge, "com.xili.xingrui.carplay")
        scheduler.advanceBy(FlymeMediaCenterBridge.FOCUS_STABLE_RESET_MS + 100L)
        proxy.currentFocusClient = "com.tencent.qqmusiccar"
        focusMethod.invoke(bridge, "com.tencent.qqmusiccar")

        // 800ms 尚未到期时触发 STRMODE 熄火，挂起任务必须立刻取消，推进时间不再重抢
        val beforeSleepCount = proxy.requestPlayCount
        bridge.closeForStrSleepOrReturn()
        scheduler.advanceBy(5_000L)
        assertEquals(beforeSleepCount, proxy.requestPlayCount)
    }

    @Test
    fun focusLossToOemVoiceAssistantYieldsWithoutReclaiming() {
        val scheduler = FakeScheduler()
        val proxy = FakeProxy()
        val transport = FakeTransport(proxy)
        val bridge = FlymeMediaCenterBridge(
            packageName = "com.xili.xingrui.carplay",
            transportFactory = { transport },
            commandSink = { true },
            scheduler = scheduler,
            clockMs = { scheduler.nowMs },
        )
        bridge.start()
        assertEquals(1, proxy.requestPlayCount)

        val focusMethod = FlymeMediaCenterBridge::class.java
            .getDeclaredMethod("handleFocusChanged", String::class.java)
            .apply { isAccessible = true }

        val oemVoiceClients = listOf(
            "com.ecarx.vr",
            "com.flyme.auto.voice",
            "com.iflytek.cutefly.speechclient.hmi",
            "com.aispeech.wakeup",
        )
        for (voicePkg in oemVoiceClients) {
            assertTrue(FlymeMediaCenterBridge.isVoiceAssistantFocusClient(voicePkg))
            proxy.currentFocusClient = voicePkg
            focusMethod.invoke(bridge, voicePkg)
            scheduler.advanceBy(5_000L)
            assertEquals("must yield to OEM voice $voicePkg", 1, proxy.requestPlayCount)
            assertFalse(bridge.hasFocus)
        }
        assertFalse(FlymeMediaCenterBridge.isVoiceAssistantFocusClient("com.tencent.qqmusiccar"))
        assertFalse(FlymeMediaCenterBridge.isVoiceAssistantFocusClient("com.flyme.auto.localmusic.bluetooth"))

        bridge.closeForStrSleepOrReturn()
    }

    @Test
    fun playbackSnapshotMapsIap2NowPlayingAndTransactionConstantsMatchSpec() {
        val snap = FlymeMediaCenterBridge.PlaybackSnapshot.fromNowPlaying(
            state = Iap2NowPlayingState(
                title = "晴天",
                artist = "周杰伦",
                album = "叶惠美",
                durationMillis = 269_000L,
                elapsedMillis = 12_500L,
                status = Iap2PlaybackStatus.PLAYING,
                queueIndex = 3L,
                appName = "QQ音乐",
            ),
            lyric = "故事的小黄花",
        )
        assertEquals("晴天", snap.title)
        assertEquals("周杰伦", snap.artist)
        assertEquals("叶惠美", snap.album)
        assertTrue(snap.isPlaying)
        assertEquals(269_000L, snap.durationMs)
        assertEquals(12_500L, snap.elapsedMs)
        assertEquals("故事的小黄花", snap.lyric)

        // 核对字节级 Binder 交易码与常量规范
        assertEquals(4, FlymeMediaCenterBridge.TX_UNREGISTER)
        assertEquals(5, FlymeMediaCenterBridge.TX_REQUEST_PLAY)
        assertEquals(6, FlymeMediaCenterBridge.TX_UPDATE_MUSIC_PLAYBACK_STATE)
        assertEquals(7, FlymeMediaCenterBridge.TX_UPDATE_MEDIA_SOURCE_TYPE_LIST)
        assertEquals(8, FlymeMediaCenterBridge.TX_UPDATE_CURRENT_SOURCE_TYPE)
        assertEquals(19, FlymeMediaCenterBridge.TX_REGISTER_IN_MUSIC)
        assertEquals(30, FlymeMediaCenterBridge.TX_DECLARE_MEDIA_CENTER_CAPABILITY)
        assertEquals(6, FlymeMediaCenterBridge.SOURCE_TYPE_ONLINE)
        assertEquals(29, FlymeMediaCenterBridge.INFO_TX_IS_SUPPORT_VR_CTRL_PLAY_STATUS)
    }
}
