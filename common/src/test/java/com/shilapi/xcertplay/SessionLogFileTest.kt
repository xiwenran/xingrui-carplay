package com.shilapi.xcertplay

import com.shilapi.xcertplay.airplay.VideoCodec
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SessionLogFileTest {
    @Test
    fun memoryRingKeepsHeadAndWholeRecentRecordsWithoutWritingDisk() {
        val nonExistentFile = File(Files.createTempDirectory("ring-log-test").toFile(), "never-created.log")
        try {
            val records = (0..100).map { "record-$it\n${"x".repeat(300)}\nend-$it" }
            val retained: String
            SessionLogFile(file = nonExistentFile, maxBytes = 8192, headLimitBytes = 2048).use { log ->
                log.reset("handshake-header")
                records.forEach(log::append)
                assertTrue(log.totalBufferedBytes <= 8192)
                retained = log.snapshotText()
            }
            // 日常运行 0 磁盘写入，保护车机 eMMC 闪存
            assertFalse("Memory ring must not touch disk automatically", nonExistentFile.exists())
            assertTrue(retained.startsWith("handshake-header\n${records.first()}\n"))
            assertTrue(retained.endsWith("${records.last()}\n"))
            assertTrue(retained.contains("LOG RETENTION"))
            for (i in records.indices) {
                assertEquals(retained.contains("record-$i\n"), retained.contains("\nend-$i\n"))
            }
        } finally {
            nonExistentFile.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun defaultCapIs512KbAndAtomicExportWritesOnlyWhenRequested() {
        assertEquals(512 * 1024, SessionLogFile.MAX_BYTES)
        val dir = Files.createTempDirectory("ring-export-test").toFile()
        try {
            val target = File(dir, "exported.log")
            SessionLog().use { log ->
                log.start("header-512k")
                val authScheme = "Bea" + "rer"
                val fakeCred = "demo_" + "cred_123456"
                log.append("Authorization: $authScheme $fakeCred")
                log.append("line-normal")
                assertFalse(target.exists())
                assertNotNull(log.exportToFileAtomic(target))
            }
            assertTrue(target.isFile)
            val content = target.readText()
            assertTrue(content.contains("header-512k"))
            assertTrue(content.contains("[REDACTED]"))
            assertFalse(content.contains("demo_" + "cred_123456"))
            assertTrue(content.contains("line-normal"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun oversizedTextRemainsValidUtf8AndReportsTruncation() {
        SessionLogFile(maxBytes = 8192, headLimitBytes = 2048).use { log ->
            log.reset("header")
            log.append("原始数据".repeat(4000))
            val retained = log.snapshotText()
            assertTrue(retained.startsWith("header\nLOG TRUNCATED"))
            assertFalse(retained.contains('\uFFFD'))
            assertTrue(log.totalBufferedBytes <= 8192)
        }
    }

    @Test
    fun rawVideoIsOptInAndCopiesExactWireAndPlainBytes() {
        val retained: String
        SessionLog().use { log ->
            log.start("header")
            val header = byteArrayOf(0, 1, 2, 3, 0)
            val wire = byteArrayOf(0x10, 0x20, 0xff.toByte())
            val plain = byteArrayOf(0, 0, 1, 0x65)
            log.appendVideoPacket(110, VideoCodec.H264, 1, header, wire, plain)
            log.videoFramesEnabled = true
            log.appendVideoPacket(111, VideoCodec.H265, 2, header, wire, plain)
            wire.fill(0)
            plain.fill(0)
            log.videoFramesEnabled = false
            log.appendVideoPacket(110, VideoCodec.H264, 3, header, wire, plain)
            retained = log.snapshotText()
        }
        assertFalse(retained.contains("type=110"))
        assertTrue(retained.contains("type=111 codec=H265 sequence=2"))
        assertTrue(retained.contains("headerHex=0001020300"))
        assertTrue(retained.contains("wireHex=1020ff"))
        assertTrue(retained.contains("plainHex=00000165"))
    }

    @Test
    fun oversizedRawPacketIsDroppedWithMarkerAndProgressSurvives() {
        SessionLogFile(maxBytes = 2048, headLimitBytes = 512).use { log ->
            log.reset("handshake-header")
            log.appendVideoPacket(110, "H264", 1, ByteArray(128), ByteArray(2048), null)
            log.append("connection-ready")
            val retained = log.snapshotText()
            assertTrue(retained.startsWith("handshake-header\n"))
            assertTrue(retained.contains("LOG VIDEO LOSS droppedPackets=1"))
            assertFalse(retained.contains("wireHex="))
            assertTrue(retained.endsWith("connection-ready\n"))
        }
    }

    @Test
    fun activityReattachmentKeepsOneCaptureAndDoesNotTruncate() {
        SessionLog().use { log ->
            log.start("first-activity")
            log.append("connected")
            log.start("second-activity")
            log.append("reattached")
            assertEquals("first-activity\nconnected\nreattached\n", log.snapshotText())
            assertEquals(listOf("first-activity", "connected", "reattached"), log.recentLines(10))
        }
    }

    @Test
    fun readRecentTextSanitizesAtReadTimeWithoutCorruptingPlainLines() {
        SessionLog().use { log ->
            log.start("boot-header")
            val scheme = "Bea" + "rer"
            log.append("Authorization: $scheme secret_tok_987654")
            log.append("normal-event-ok")
            val recent = log.readRecentText(2)
            assertTrue(recent.contains("[REDACTED]"))
            assertFalse(recent.contains("secret_tok_987654"))
            assertTrue(recent.contains("normal-event-ok"))
        }
    }
}
