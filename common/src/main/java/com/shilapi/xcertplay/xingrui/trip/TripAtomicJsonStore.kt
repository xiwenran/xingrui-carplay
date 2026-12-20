package com.shilapi.xcertplay.xingrui.trip

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 轻量零依赖 JSON 编解码与同目录临时文件 fsync+rename 原子落盘工具：
 * - 纯 Kotlin 实现，不依赖 Android framework org.json（JVM 单测与车机运行态 100% 一致）；
 * - 严格执行双端 canonicalPath 边界校验与 <4KB 快照体积极限，保护 E02 车机 eMMC 闪存。
 */
object TripAtomicJsonStore {
    const val MAX_SNAPSHOT_BYTES = 4096

    /**
     * 同目录临时文件 flush + fd.sync() + 原子 rename 落盘。
     * 强制双端 canonicalPath 校验目标文件位于 baseDir 内部且载荷不超过 maxBytes。
     */
    fun writeAtomicJson(
        baseDir: File,
        fileName: String,
        jsonText: String,
        maxBytes: Int = MAX_SNAPSHOT_BYTES,
    ): File {
        require(fileName.isNotEmpty() && !fileName.startsWith(".") && '/' !in fileName && '\\' !in fileName) {
            "非法的快照文件名"
        }
        val payload = jsonText.toByteArray(Charsets.UTF_8)
        require(payload.size <= maxBytes) {
            "快照体积 ${payload.size}B 超过 ${maxBytes}B 上限"
        }
        if (!baseDir.exists()) {
            check(baseDir.mkdirs() || baseDir.exists()) { "无法创建快照目录" }
        }
        val canonicalBase = baseDir.canonicalFile
        val basePrefix = canonicalBase.path.let { if (it.endsWith(File.separator)) it else "$it${File.separator}" }
        val targetFile = File(canonicalBase, fileName)
        check(targetFile.canonicalPath.startsWith(basePrefix)) { "目标快照路径越界" }

        val tempFile = File(canonicalBase, "$fileName.${System.nanoTime()}.tmp")
        check(tempFile.canonicalPath.startsWith(basePrefix)) { "临时快照路径越界" }

        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(payload)
                fos.flush()
                fos.fd.sync()
            }
            val moved = runCatching {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                true
            }.getOrElse {
                if (targetFile.exists()) targetFile.delete()
                tempFile.renameTo(targetFile)
            }
            check(moved) { "原子替换快照文件失败" }
            return targetFile
        } catch (err: Throwable) {
            runCatching { tempFile.delete() }
            throw err
        }
    }

    fun readJsonIfPresent(baseDir: File, fileName: String, maxBytes: Int = MAX_SNAPSHOT_BYTES): String? {
        if (fileName.isEmpty() || fileName.startsWith(".") || '/' in fileName || '\\' in fileName) return null
        if (!baseDir.exists()) return null
        val canonicalBase = baseDir.canonicalFile
        val basePrefix = canonicalBase.path.let { if (it.endsWith(File.separator)) it else "$it${File.separator}" }
        val targetFile = File(canonicalBase, fileName)
        if (!targetFile.exists() || !targetFile.isFile) return null
        if (!targetFile.canonicalPath.startsWith(basePrefix)) return null
        val len = targetFile.length()
        if (len <= 0L || len > maxBytes) return null
        return targetFile.readText(Charsets.UTF_8)
    }

    fun encode(value: Any?): String = buildString {
        appendJson(this, value)
    }

    private fun appendJson(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Double -> {
                if (value.isNaN() || value.isInfinite()) sb.append("null") else sb.append(value.toString())
            }
            is Float -> {
                if (value.isNaN() || value.isInfinite()) sb.append("null") else sb.append(value.toString())
            }
            is String -> appendEscapedString(sb, value)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (k == null) continue
                    if (!first) sb.append(',')
                    first = false
                    appendEscapedString(sb, k.toString())
                    sb.append(':')
                    appendJson(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    appendJson(sb, item)
                }
                sb.append(']')
            }
            else -> appendEscapedString(sb, value.toString())
        }
    }

    internal fun appendEscapedString(sb: StringBuilder, text: String) {
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    fun parseObject(json: String): Map<String, Any?> {
        val parser = Parser(json)
        val parsed = parser.parseValue()
        parser.skipWhitespace()
        require(parser.isEof()) { "JSON 尾部存在多余内容" }
        @Suppress("UNCHECKED_CAST")
        return parsed as? Map<String, Any?> ?: throw IllegalArgumentException("根节点必须为 JSON Object")
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun isEof(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            require(pos < src.length) { "意外的 JSON 结束" }
            return when (val ch = src[pos]) {
                '{' -> parseObjectInternal()
                '[' -> parseArrayInternal()
                '"' -> parseStringInternal()
                't' -> consumeLiteral("true", true)
                'f' -> consumeLiteral("false", false)
                'n' -> consumeLiteral("null", null)
                '-', in '0'..'9' -> parseNumberInternal()
                else -> throw IllegalArgumentException("非法 JSON 字符 '$ch' at $pos")
            }
        }

        private fun consumeLiteral(lit: String, result: Any?): Any? {
            require(src.startsWith(lit, pos)) { "期望字面量 $lit at $pos" }
            pos += lit.length
            return result
        }

        private fun parseObjectInternal(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                require(pos < src.length && src[pos] == '"') { "期望对象键名 at $pos" }
                val key = parseStringInternal()
                skipWhitespace()
                require(pos < src.length && src[pos] == ':') { "期望 ':' at $pos" }
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                require(pos < src.length) { "对象未闭合" }
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("期望 ',' 或 '}' at $pos")
                }
            }
        }

        private fun parseArrayInternal(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                require(pos < src.length) { "数组未闭合" }
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("期望 ',' 或 ']' at $pos")
                }
            }
        }

        private fun parseStringInternal(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(pos < src.length) { "不完整的转义序列" }
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= src.length) { "不完整的 unicode 转义" }
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("不支持的转义字符 \\$esc")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("字符串未闭合")
        }

        private fun parseNumberInternal(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) {
                token.toDouble()
            } else {
                token.toLongOrNull() ?: token.toDouble()
            }
        }
    }
}
