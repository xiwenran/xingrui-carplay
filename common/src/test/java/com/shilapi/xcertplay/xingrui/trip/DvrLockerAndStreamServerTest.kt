package com.shilapi.xcertplay.xingrui.trip

import com.shilapi.xcertplay.xingrui.dvr.AutoIncidentLocker
import com.shilapi.xcertplay.xingrui.dvr.DvrLanStreamServer
import fi.iki.elonen.NanoHTTPD
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class DvrLockerAndStreamServerTest {

    @Test
    fun autoIncidentLockerWaitsForSegmentSealAndStreamCopiesPre30sPost15sZeroTranscode() {
        val rootDir = Files.createTempDirectory("dvr-locker-test").toFile()
        val lockedDir = File(rootDir, AutoIncidentLocker.LOCKED_DIR_NAME)
        val locker = AutoIncidentLocker(sourceDir = rootDir, lockedRootDir = lockedDir)
        try {
            // 准备 3 段连续录像（每段 30s）：seg1 [0..30s], seg2 [30..60s], seg3 [60..90s]
            val seg1 = File(rootDir, "clip_01.mp4").apply { writeBytes(ByteArray(4096) { (it % 127).toByte() }) }
            val seg2 = File(rootDir, "clip_02.mp4").apply { writeBytes(ByteArray(8192) { ((it * 3) % 127).toByte() }) }
            val seg3 = File(rootDir, "clip_03.mp4").apply { writeBytes(ByteArray(6144) { ((it * 7) % 127).toByte() }) }
            val baseMs = 1_750_000_000_000L

            locker.registerOrUpdateSegment(AutoIncidentLocker.SegmentEntry(seg1, baseMs, baseMs + 30_000L, sealed = true))
            locker.registerOrUpdateSegment(AutoIncidentLocker.SegmentEntry(seg2, baseMs + 30_000L, baseMs + 60_000L, sealed = false))

            // 事件发生在 t = baseMs + 50s（急刹 0.72g + ABS_ACTIVE）
            // 窗口 = [baseMs + 20s, baseMs + 65s] -> 覆盖 seg1, seg2, seg3
            val pending = locker.onDynamicsSample(
                AutoIncidentLocker.DrivingDynamicsSample(
                    timestampMs = baseMs + 50_000L,
                    decelerationG = 0.72f,
                    absActive = true,
                ),
            )
            assertNotNull(pending)
            assertTrue(AutoIncidentLocker.TriggerReason.HARD_BRAKE in pending!!.reasons)
            assertTrue(AutoIncidentLocker.TriggerReason.ABS_ACTIVE in pending.reasons)

            // seg2 未封口、seg3 未覆盖到 +65s：绝不提前拷贝未封口的损坏分段
            assertTrue(locker.awaitIdle())
            assertEquals(0, locker.completedResults().size)
            assertEquals(1, locker.pendingCount())

            // 封口 seg2，仍缺少 post15s (60..65s) -> 仍等待 seg3
            locker.onSegmentSealed(seg2, baseMs + 60_000L)
            assertTrue(locker.awaitIdle())
            assertEquals(0, locker.completedResults().size)

            // 登记并封口 seg3 [60..90s] -> 后台 IO 线程立即零转码流式拷贝 seg1 + seg2 + seg3
            locker.registerOrUpdateSegment(AutoIncidentLocker.SegmentEntry(seg3, baseMs + 60_000L, baseMs + 90_000L, sealed = false))
            val futures = locker.onSegmentSealed(seg3, baseMs + 90_000L)
            assertEquals(1, futures.size)
            val result = futures.first().get()
            assertNull(result.errorMessage)
            assertEquals(3, result.copiedFiles.size)
            assertEquals(4096L + 8192L + 6144L, result.totalBytesCopied)
            assertTrue(result.outputDir.canonicalPath.startsWith(lockedDir.canonicalPath))

            // 验证零转码字节级 100% 一致
            assertArrayEquals(seg1.readBytes(), File(result.outputDir, "clip_01.mp4").readBytes())
            assertArrayEquals(seg2.readBytes(), File(result.outputDir, "clip_02.mp4").readBytes())
            assertArrayEquals(seg3.readBytes(), File(result.outputDir, "clip_03.mp4").readBytes())
        } finally {
            locker.close()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun dvrLanStreamServerSupportsHttp206RangeBlocksTraversalSymlinkHiddenAndHtmlXss() {
        val outerDir = Files.createTempDirectory("dvr-outer-secret").toFile()
        val dvrRoot = File(outerDir, "dvr_root").apply { mkdirs() }
        val outsideSecretMp4 = File(outerDir, "outside_secret.mp4").apply { writeBytes("SECRET_OUTSIDE".toByteArray()) }

        // 正常 60fps 媒体文件（1000 字节可预测内容用于验证 HTTP 206 Range 精确字节区间）
        val sampleBytes = ByteArray(1000) { (it % 251).toByte() }
        val normalVideo = File(dvrRoot, "drive_60fps.mp4").apply { writeBytes(sampleBytes) }
        val lockedSub = File(dvrRoot, "${AutoIncidentLocker.LOCKED_DIR_NAME}/EVT_001").apply { mkdirs() }
        File(lockedSub, "locked_clip.ts").apply { writeBytes("TS_STREAM_PAYLOAD".toByteArray()) }
        File(dvrRoot, "snap.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())) }

        // 恶意磁盘 .html / .HTML / .svg / .js + 隐藏文件 + 隐藏目录 + 恶意文件名 XSS + 指向库外的 symlink
        File(dvrRoot, "evil.html").writeText("<script>alert('stored-xss')</script>")
        File(dvrRoot, "EVIL.HTML").writeText("<script>alert('upper-xss')</script>")
        File(dvrRoot, "xss.svg").writeText("<svg onload=alert(1)/>")
        File(dvrRoot, ".hidden.mp4").writeBytes(sampleBytes)
        File(dvrRoot, ".git").apply { mkdirs() }
        File(dvrRoot, ".git/leak.mp4").writeBytes(sampleBytes)
        File(dvrRoot, "<img src=x onerror=alert(1)>.mp4").writeBytes("SAFE_ESCAPED_NAME".toByteArray())
        val symlinkEscape = File(dvrRoot, "escape_link.mp4")
        Files.createSymbolicLink(symlinkEscape.toPath(), outsideSecretMp4.toPath())

        // 深层目录（超过 MAX_SCAN_DEPTH = 4）用于验证深度上限
        var deepDir = dvrRoot
        for (d in 1..6) {
            deepDir = File(deepDir, "lvl$d").apply { mkdirs() }
        }
        File(deepDir, "too_deep.mp4").writeBytes(sampleBytes)

        val server = DvrLanStreamServer(
            dvrRootDir = dvrRoot,
            boundHost = "127.0.0.1",
            requestedPort = 0,
        )
        try {
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            val port = server.listeningPort
            val token = server.currentTokenForTest()
            assertEquals(32, token.length)

            // 1) 列表只包含合法纯媒体，且 0 暴露 .html/.svg/.hidden/.git/symlink/too_deep
            val listed = server.listSafeMediaFiles()
            val relPaths = listed.map { it.relativePath }.toSet()
            assertTrue("drive_60fps.mp4" in relPaths)
            assertTrue("${AutoIncidentLocker.LOCKED_DIR_NAME}/EVT_001/locked_clip.ts" in relPaths)
            assertTrue("snap.jpg" in relPaths)
            assertFalse(relPaths.any { it.endsWith(".html", ignoreCase = true) })
            assertFalse(relPaths.any { it.endsWith(".svg", ignoreCase = true) })
            assertFalse(relPaths.any { it.contains(".hidden") || it.contains(".git") })
            assertFalse("escape_link.mp4" in relPaths)
            assertFalse(relPaths.any { it.contains("too_deep.mp4") })

            // 2) HTTP 206 Partial Content Range 精确切片测试（Safari 拖拽与尾字节探测）
            val (code1, hdrs1, body1) = httpGet(
                url = "http://127.0.0.1:$port/dvr/$token/media/${normalVideo.name}",
                headers = mapOf("Range" to "bytes=100-199"),
            )
            assertEquals(206, code1)
            assertEquals("bytes 100-199/1000", hdrs1["content-range"])
            assertEquals("bytes", hdrs1["accept-ranges"])
            assertArrayEquals(sampleBytes.copyOfRange(100, 200), body1)

            // 尾部 suffix Range: bytes=-64
            val (codeSuffix, hdrsSuffix, bodySuffix) = httpGet(
                url = "http://127.0.0.1:$port/dvr/$token/media/${normalVideo.name}",
                headers = mapOf("Range" to "bytes=-64"),
            )
            assertEquals(206, codeSuffix)
            assertEquals("bytes 936-999/1000", hdrsSuffix["content-range"])
            assertArrayEquals(sampleBytes.copyOfRange(936, 1000), bodySuffix)

            // 越界 Range 返回 416
            val (code416, hdrs416, _) = httpGet(
                url = "http://127.0.0.1:$port/dvr/$token/media/${normalVideo.name}",
                headers = mapOf("Range" to "bytes=5000-6000"),
            )
            assertEquals(416, code416)
            assertEquals("bytes */1000", hdrs416["content-range"])

            // 原片下载 ?download=1 返回 Content-Disposition: attachment
            val (codeDl, hdrsDl, bodyDl) = httpGet(
                url = "http://127.0.0.1:$port/dvr/$token/media/${normalVideo.name}?download=1",
            )
            assertEquals(200, codeDl)
            assertTrue(hdrsDl["content-disposition"].orEmpty().startsWith("attachment;"))
            assertArrayEquals(sampleBytes, bodyDl)

            // 3) 拦截磁盘 .html / .HTML / .svg XSS
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/$token/media/evil.html").first)
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/$token/media/EVIL.HTML").first)
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/$token/media/xss.svg").first)

            // 4) 双端 canonicalPath 防穿越（../、%2e%2e%2f、%252e%252e%252f、symlink 逃逸）+ 隐藏项拦截
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/$token/media/%2e%2e%2foutside_secret.mp4").first)
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/$token/media/%252e%252e%252foutside_secret.mp4").first)
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/$token/media/escape_link.mp4").first)
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/$token/media/.hidden.mp4").first)
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/$token/media/.git/leak.mp4").first)

            // 5) 错 Token 拦 403，伪造 Host 拦 403（防 DNS 重绑定）
            assertEquals(403, httpGet("http://127.0.0.1:$port/dvr/00000000000000000000000000000000/media/drive_60fps.mp4").first)
            val badHostResp = rawHttpRequest(
                port = port,
                path = "/dvr/$token",
                hostHeader = "evil-rebind.example:$port",
            )
            assertTrue("expected 403 for forged Host, got $badHostResp", badHostResp.startsWith("HTTP/1.1 403"))

            // 6) 列表页动态文件名必须 HTML 转义，不得出现原始 <img src=x onerror=alert(1)>
            val (pageCode, pageHeaders, pageBytes) = httpGet("http://127.0.0.1:$port/dvr/$token")
            assertEquals(200, pageCode)
            val html = pageBytes.toString(Charsets.UTF_8)
            assertFalse("raw unescaped img tag must not appear", html.contains("<img src=x onerror=alert(1)>"))
            assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;.mp4"))
            assertTrue(pageHeaders["content-security-policy"].orEmpty().contains("default-src 'none'"))
        } finally {
            server.stop()
            outerDir.deleteRecursively()
        }
    }

    private fun httpGet(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): Triple<Int, Map<String, String>, ByteArray> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3_000
            readTimeout = 3_000
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val code = conn.responseCode
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        val lowerHeaders = LinkedHashMap<String, String>()
        conn.headerFields.forEach { (k, v) ->
            if (k != null && !v.isNullOrEmpty()) {
                lowerHeaders[k.lowercase()] = v.first()
            }
        }
        conn.disconnect()
        return Triple(code, lowerHeaders, bytes)
    }

    private fun rawHttpRequest(port: Int, path: String, hostHeader: String): String {
        java.net.Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3_000
            val req = "GET $path HTTP/1.1\r\nHost: $hostHeader\r\nConnection: close\r\n\r\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            sock.getOutputStream().flush()
            return sock.getInputStream().bufferedReader(Charsets.UTF_8).readLine().orEmpty()
        }
    }
}
