package com.shilapi.xcertplay.xingrui.update

/**
 * 纯 Kotlin 零依赖标准 QR Code 矩阵生成器（Byte Mode + ECC Level L，自动适配 Version 1..8，
 * 最高支持 192 字节 UTF-8 URL，完全覆盖局域网 IPv4 + 128-bit Token 推送链接）。
 */
object QrCodeMatrix {
    data class Matrix(val size: Int, val modules: BooleanArray) {
        fun get(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val eccPerBlock: Int,
        val blocks: Int,
        val alignCenters: IntArray,
    ) {
        val dataCodewords: Int get() = totalCodewords - eccPerBlock * blocks
        val size: Int get() = version * 4 + 17
    }

    // ISO/IEC 18004 Table 9 (ECC Level L, Version 1..8)
    private val SPECS = listOf(
        VersionSpec(1, 26, 7, 1, intArrayOf()),
        VersionSpec(2, 44, 10, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 15, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 20, 1, intArrayOf(6, 26)),
        VersionSpec(5, 134, 26, 1, intArrayOf(6, 30)),
        VersionSpec(6, 172, 18, 2, intArrayOf(6, 34)),
        VersionSpec(7, 196, 20, 2, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 24, 2, intArrayOf(6, 24, 42)),
    )

    // Version 7 & 8 version info bits (ISO/IEC 18004 Annex D)
    private val VERSION_INFO = mapOf(
        7 to 0x07C94,
        8 to 0x085BC,
    )

    // Precomputed format info strings for ECC-L (01) + mask 0..7 with XOR 0x5412
    private val FORMAT_INFO_L = intArrayOf(
        0x77C4, 0x72F3, 0x7DAA, 0x789D, 0x662F, 0x6318, 0x6C41, 0x6976,
    )

    fun encode(text: String): Matrix {
        val payload = text.toByteArray(Charsets.UTF_8)
        // Byte mode header = 4 bits mode (0100) + 8 bits length (for v1..v9)
        val requiredBits = 4 + 8 + payload.size * 8
        val spec = SPECS.firstOrNull { it.dataCodewords * 8 >= requiredBits }
            ?: throw IllegalArgumentException("QR payload too long (${payload.size} bytes)")

        val dataBytes = buildDataCodewords(payload, spec.dataCodewords)
        val allCodewords = interleaveWithEcc(dataBytes, spec)

        val size = spec.size
        val isFunction = BooleanArray(size * size)
        val baseModules = BooleanArray(size * size)
        drawFunctionPatterns(size, spec, baseModules, isFunction)
        placeCodewords(size, allCodewords, baseModules, isFunction)

        // Pick mask 0..7 with lowest penalty score
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = baseModules
        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(size, mask, candidate, isFunction)
            drawFormatBits(size, mask, candidate)
            if (spec.version >= 7) {
                drawVersionBits(size, spec.version, candidate)
            }
            val score = penaltyScore(size, candidate)
            if (score < bestPenalty) {
                bestPenalty = score
                bestMask = mask
                bestModules = candidate
            }
        }
        // Keep bestMask referenced cleanly
        check(bestMask in 0..7)
        return Matrix(size, bestModules)
    }

    private fun buildDataCodewords(payload: ByteArray, capacity: Int): ByteArray {
        val bits = ArrayList<Boolean>(capacity * 8)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bits.add(((value ushr i) and 1) != 0)
            }
        }
        pushBits(0b0100, 4) // Byte mode
        pushBits(payload.size, 8) // Count for Version 1..9
        payload.forEach { b -> pushBits(b.toInt() and 0xFF, 8) }

        val maxBits = capacity * 8
        val terminator = minOf(4, maxBits - bits.size)
        repeat(terminator) { bits.add(false) }
        while (bits.size % 8 != 0) bits.add(false)

        val out = ByteArray(capacity)
        var byteIdx = 0
        var i = 0
        while (i < bits.size) {
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or if (bits[i + b]) 1 else 0
            }
            out[byteIdx++] = v.toByte()
            i += 8
        }
        val pads = byteArrayOf(0xEC.toByte(), 0x11.toByte())
        var padIdx = 0
        while (byteIdx < capacity) {
            out[byteIdx++] = pads[padIdx++ and 1]
        }
        return out
    }

    private fun interleaveWithEcc(data: ByteArray, spec: VersionSpec): ByteArray {
        val blocks = spec.blocks
        val blockDataLen = spec.dataCodewords / blocks
        val divisor = reedSolomonDivisor(spec.eccPerBlock)
        val dataBlocks = Array(blocks) { idx ->
            data.copyOfRange(idx * blockDataLen, (idx + 1) * blockDataLen)
        }
        val eccBlocks = Array(blocks) { idx ->
            reedSolomonRemainder(dataBlocks[idx], divisor)
        }
        val result = ByteArray(spec.totalCodewords)
        var pos = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until blocks) {
                result[pos++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.eccPerBlock) {
            for (b in 0 until blocks) {
                result[pos++] = eccBlocks[b][i]
            }
        }
        return result
    }

    private fun reedSolomonDivisor(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                result[j] = gfMultiply(result[j], root)
                if (j + 1 < degree) {
                    result[j] = result[j] xor result[j + 1]
                }
            }
            root = gfMultiply(root, 0x02)
        }
        return result
    }

    private fun reedSolomonRemainder(data: ByteArray, divisor: IntArray): ByteArray {
        val result = IntArray(divisor.size)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor result[0]
            System.arraycopy(result, 1, result, 0, result.size - 1)
            result[result.lastIndex] = 0
            for (i in divisor.indices) {
                result[i] = result[i] xor gfMultiply(divisor[i], factor)
            }
        }
        return ByteArray(result.size) { result[it].toByte() }
    }

    private fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            if (((y ushr i) and 1) != 0) {
                z = z xor x
            }
        }
        return z
    }

    private fun drawFunctionPatterns(
        size: Int,
        spec: VersionSpec,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        fun setFn(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                val idx = y * size + x
                modules[idx] = dark
                isFunction[idx] = true
            }
        }

        // Timing patterns
        for (i in 0 until size) {
            setFn(6, i, i % 2 == 0)
            setFn(i, 6, i % 2 == 0)
        }

        // Finder patterns + separators
        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFn(cx + dx, cy + dy, dist != 2 && dist != 4)
                }
            }
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        // Alignment patterns
        val centers = spec.alignCenters
        for (i in centers.indices) {
            for (j in centers.indices) {
                val isCorner = (i == 0 && j == 0) ||
                    (i == 0 && j == centers.lastIndex) ||
                    (i == centers.lastIndex && j == 0)
                if (isCorner) continue
                val cx = centers[i]
                val cy = centers[j]
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                        setFn(cx + dx, cy + dy, dist != 1)
                    }
                }
            }
        }

        // Reserve format info modules + dark module (never overwrite timing pattern at col/row 6)
        for (i in 0..8) {
            if (i == 6) continue
            setFn(8, i, false)
            setFn(i, 8, false)
        }
        for (i in 0..7) {
            setFn(size - 1 - i, 8, false)
            setFn(8, size - 1 - i, false)
        }
        setFn(8, size - 8, true)

        // Reserve version info modules for v7+
        if (spec.version >= 7) {
            for (i in 0 until 6) {
                for (j in 0 until 3) {
                    setFn(size - 11 + j, i, false)
                    setFn(i, size - 11 + j, false)
                }
            }
        }
    }

    private fun placeCodewords(
        size: Int,
        codewords: ByteArray,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right--
            for (vert in 0 until size) {
                val upward = ((right + 1) and 2) == 0
                val y = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    val idx = y * size + x
                    if (!isFunction[idx]) {
                        val dark = if (bitIdx < totalBits) {
                            ((codewords[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[idx] = dark
                        bitIdx++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(size: Int, mask: Int, modules: BooleanArray, isFunction: BooleanArray) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (isFunction[idx]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> ((x / 3) + (y / 2)) % 2 == 0
                    5 -> (x * y) % 2 + (x * y) % 3 == 0
                    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                    7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                    else -> false
                }
                if (invert) modules[idx] = !modules[idx]
            }
        }
    }

    private fun drawFormatBits(size: Int, mask: Int, modules: BooleanArray) {
        val bits = FORMAT_INFO_L[mask]
        fun bit(i: Int) = ((bits ushr i) and 1) != 0
        for (i in 0..5) modules[i * size + 8] = bit(i)
        modules[7 * size + 8] = bit(6)
        modules[8 * size + 8] = bit(7)
        modules[8 * size + 7] = bit(8)
        for (i in 9..14) modules[8 * size + (14 - i)] = bit(i)

        for (i in 0..7) modules[8 * size + (size - 1 - i)] = bit(i)
        for (i in 8..14) modules[(size - 15 + i) * size + 8] = bit(i)
        modules[(size - 8) * size + 8] = true
    }

    private fun drawVersionBits(size: Int, version: Int, modules: BooleanArray) {
        val bits = VERSION_INFO[version] ?: return
        for (i in 0 until 18) {
            val dark = ((bits ushr i) and 1) != 0
            val a = size - 11 + i % 3
            val b = i / 3
            modules[b * size + a] = dark
            modules[a * size + b] = dark
        }
    }

    private fun penaltyScore(size: Int, modules: BooleanArray): Int {
        var penalty = 0
        // Rule 1: runs of 5+ same color in rows and columns
        for (y in 0 until size) {
            var runColor = modules[y * size]
            var runLen = 1
            for (x in 1 until size) {
                val c = modules[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (x in 0 until size) {
            var runColor = modules[x]
            var runLen = 1
            for (y in 1 until size) {
                val c = modules[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        // Rule 2: 2x2 blocks
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    penalty += 3
                }
            }
        }
        return penalty
    }
}
