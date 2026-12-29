package com.shilapi.xcertplay.media

import java.io.ByteArrayOutputStream

/**
 * H.264 SPS VUI 零重排低延迟重写器（纯 JVM 可测，无 Android 运行时依赖）：
 *
 * 根因背景：
 * iPhone CarPlay 实时屏幕流（60fps）采用无 B 帧的零重排编码，但部分 iOS 硬件编码器发出的 SPS
 * 未附带 VUI `bitstream_restriction_flag = 1 (max_num_reorder_frames = 0)`。
 * 在联发科 E02（Android 9 `OMX.MTK.VIDEO.DECODER.AVC`）上，缺失该声明会导致硬件解码器按 Level
 * 默认预留 4 帧 DPB POC 重排缓冲池（60fps 下固定产生 `4 * 16.67ms ≈ 67ms` 起滑画面冻结）。
 *
 * 本工具在不改变原有分辨率、帧场标志与色彩空间（BT.709 / Limited Range）任意 bit 的前提下，
 * 精确注入/覆写 `vui_parameters.bitstream_restriction` 中的 `max_num_reorder_frames = 0`，
 * 令 MTK / Qualcomm 硬件解码器解完每一帧后 0 帧等待直出 Surface；任何非标流自动无损回退原始 SPS。
 */
object H264SpsLowLatencyPatcher {

    private val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

    /**
     * 输入不带 Annex-B 起始码的单个 H.264 SPS NAL 单元（首字节 `nal_unit_type == 7`），
     * 返回注入 `max_num_reorder_frames = 0` 后的合法 EBSP SPS NAL 单元；若无需修改或格式异常则原样返回 [rawSpsNal]。
     */
    fun patchZeroReorderFrames(rawSpsNal: ByteArray): ByteArray {
        if (rawSpsNal.size < 4) return rawSpsNal
        val nalHeader = rawSpsNal[0].toInt() and 0xFF
        if ((nalHeader and 0x80) != 0 || (nalHeader and 0x1F) != 7) return rawSpsNal

        return runCatching {
            val rbsp = unescapeEbspToRbsp(rawSpsNal, startOffset = 1, length = rawSpsNal.size - 1)
            if (rbsp.size < 3) return rawSpsNal
            val totalRbspBits = findRbspPayloadBitLength(rbsp)
            if (totalRbspBits < 24) return rawSpsNal

            val reader = BitReader(rbsp, totalRbspBits)
            val profileIdc = reader.readBits(8)
            reader.skipBits(8) // constraint_set_flags + reserved
            reader.skipBits(8) // level_idc
            reader.readUe() // seq_parameter_set_id

            if (profileIdc in HIGH_PROFILES) {
                val chromaFormatIdc = reader.readUe()
                if (chromaFormatIdc == 3) {
                    reader.skipBits(1) // separate_colour_plane_flag
                }
                reader.readUe() // bit_depth_luma_minus8
                reader.readUe() // bit_depth_chroma_minus8
                reader.skipBits(1) // qpprime_y_zero_transform_bypass_flag
                val scalingMatrixPresent = reader.readBit()
                if (scalingMatrixPresent == 1) {
                    val count = if (chromaFormatIdc != 3) 8 else 12
                    for (i in 0 until count) {
                        if (reader.readBit() == 1) {
                            skipScalingList(reader, if (i < 6) 16 else 64)
                        }
                    }
                }
            }

            reader.readUe() // log2_max_frame_num_minus4
            when (reader.readUe()) { // pic_order_cnt_type
                0 -> reader.readUe() // log2_max_pic_order_cnt_lsb_minus4
                1 -> {
                    reader.skipBits(1) // delta_pic_order_always_zero_flag
                    reader.readSe() // offset_for_non_ref_pic
                    reader.readSe() // offset_for_top_to_bottom_field
                    val cycle = reader.readUe()
                    if (cycle > 255) return rawSpsNal
                    repeat(cycle) { reader.readSe() }
                }
                2 -> Unit
                else -> return rawSpsNal
            }

            val maxNumRefFrames = reader.readUe()
            reader.skipBits(1) // gaps_in_frame_num_value_allowed_flag
            reader.readUe() // pic_width_in_mbs_minus1
            reader.readUe() // pic_height_in_map_units_minus1
            val frameMbsOnly = reader.readBit()
            if (frameMbsOnly == 0) {
                reader.skipBits(1) // mb_adaptive_frame_field_flag
            }
            reader.skipBits(1) // direct_8x8_inference_flag
            if (reader.readBit() == 1) { // frame_cropping_flag
                reader.readUe()
                reader.readUe()
                reader.readUe()
                reader.readUe()
            }

            val vuiFlagBitOffset = reader.bitPosition
            val vuiPresent = reader.readBit()
            val maxDecFrameBuffering = maxOf(1, maxNumRefFrames)

            val writer = BitWriter()
            if (vuiPresent == 0) {
                // 原流未携带 VUI：完整拷贝前半段所有 SPS bit，开启极简零重排 VUI
                writer.copyBitsFrom(rbsp, 0, vuiFlagBitOffset)
                writer.writeBit(1) // vui_parameters_present_flag = 1
                writer.writeBits(0, 8) // aspect_ratio..pic_struct 8 个 present_flag 全 0
                writer.writeBit(1) // bitstream_restriction_flag = 1
                writeDefaultBitstreamRestriction(writer, maxDecFrameBuffering)
            } else {
                // 原流已带 VUI：精确跳过并 100% 保留原有色彩/比例/HRD/时序位，定位至 bitstream_restriction_flag
                if (reader.readBit() == 1) { // aspect_ratio_info_present_flag
                    val aspectIdc = reader.readBits(8)
                    if (aspectIdc == 255) {
                        reader.skipBits(32) // sar_width(16) + sar_height(16)
                    }
                }
                if (reader.readBit() == 1) { // overscan_info_present_flag
                    reader.skipBits(1)
                }
                if (reader.readBit() == 1) { // video_signal_type_present_flag
                    reader.skipBits(4) // video_format(3) + video_full_range_flag(1)
                    if (reader.readBit() == 1) { // colour_description_present_flag
                        reader.skipBits(24) // primaries(8) + transfer(8) + matrix(8)
                    }
                }
                if (reader.readBit() == 1) { // chroma_loc_info_present_flag
                    reader.readUe()
                    reader.readUe()
                }
                if (reader.readBit() == 1) { // timing_info_present_flag
                    reader.skipBits(65) // num_units_in_tick(32) + time_scale(32) + fixed_frame_rate_flag(1)
                }
                val nalHrd = reader.readBit()
                if (nalHrd == 1) skipHrdParameters(reader)
                val vclHrd = reader.readBit()
                if (vclHrd == 1) skipHrdParameters(reader)
                if (nalHrd == 1 || vclHrd == 1) {
                    reader.skipBits(1) // low_delay_hrd_flag
                }
                reader.skipBits(1) // pic_struct_present_flag

                val restrictionFlagOffset = reader.bitPosition
                val restrictionPresent = reader.readBit()
                if (restrictionPresent == 0) {
                    writer.copyBitsFrom(rbsp, 0, restrictionFlagOffset)
                    writer.writeBit(1) // bitstream_restriction_flag = 1
                    writeDefaultBitstreamRestriction(writer, maxDecFrameBuffering)
                } else {
                    val mvOverPic = reader.readBit()
                    val maxBytesPerPicDenom = reader.readUe()
                    val maxBitsPerMbDenom = reader.readUe()
                    val log2MaxMvH = reader.readUe()
                    val log2MaxMvV = reader.readUe()
                    val existingReorder = reader.readUe()
                    val existingBuffering = reader.readUe()
                    if (existingReorder == 0) {
                        // 原流已显式声明 0 重排帧，无需改动
                        return rawSpsNal
                    }
                    writer.copyBitsFrom(rbsp, 0, restrictionFlagOffset)
                    writer.writeBit(1)
                    writer.writeBit(mvOverPic)
                    writer.writeUe(maxBytesPerPicDenom)
                    writer.writeUe(maxBitsPerMbDenom)
                    writer.writeUe(log2MaxMvH)
                    writer.writeUe(log2MaxMvV)
                    writer.writeUe(0) // max_num_reorder_frames = 0
                    writer.writeUe(maxOf(1, minOf(existingBuffering.coerceAtLeast(1), maxDecFrameBuffering)))
                }
            }

            // rbsp_trailing_bits(): 1 bit '1' + 0..7 bits '0' 对齐字节
            writer.writeRbspTrailingBits()
            val patchedRbsp = writer.toByteArray()
            escapeRbspToNal(nalHeader.toByte(), patchedRbsp)
        }.getOrDefault(rawSpsNal)
    }

    private fun writeDefaultBitstreamRestriction(writer: BitWriter, maxDecFrameBuffering: Int) {
        writer.writeBit(1) // motion_vectors_over_pic_boundaries_flag = 1
        writer.writeUe(0) // max_bytes_per_pic_denom = 0
        writer.writeUe(0) // max_bits_per_mb_denom = 0
        writer.writeUe(16) // log2_max_mv_length_horizontal = 16
        writer.writeUe(16) // log2_max_mv_length_vertical = 16
        writer.writeUe(0) // max_num_reorder_frames = 0 (核心：消除 4 帧 67ms DPB 缓冲)
        writer.writeUe(maxDecFrameBuffering.coerceAtLeast(1)) // max_dec_frame_buffering
    }

    private fun skipScalingList(reader: BitReader, size: Int) {
        var lastScale = 8
        var nextScale = 8
        for (j in 0 until size) {
            if (nextScale != 0) {
                val deltaScale = reader.readSe()
                nextScale = ((lastScale + deltaScale) % 256 + 256) % 256
            }
            lastScale = if (nextScale == 0) lastScale else nextScale
        }
    }

    private fun skipHrdParameters(reader: BitReader) {
        val cpbCntMinus1 = reader.readUe()
        require(cpbCntMinus1 in 0..31) { "Invalid cpb_cnt_minus1" }
        reader.skipBits(8) // bit_rate_scale(4) + cpb_size_scale(4)
        for (i in 0..cpbCntMinus1) {
            reader.readUe() // bit_rate_value_minus1
            reader.readUe() // cpb_size_value_minus1
            reader.skipBits(1) // cbr_flag
        }
        reader.skipBits(20) // initial_cpb_removal_delay_length_minus1..time_offset_length (4 * 5 bits)
    }

    internal fun unescapeEbspToRbsp(src: ByteArray, startOffset: Int, length: Int): ByteArray {
        val out = ByteArrayOutputStream(length)
        var zeroCount = 0
        val end = startOffset + length
        for (i in startOffset until end) {
            val b = src[i].toInt() and 0xFF
            if (zeroCount == 2 && b == 0x03) {
                zeroCount = 0
                continue
            }
            out.write(b)
            zeroCount = if (b == 0x00) zeroCount + 1 else 0
        }
        return out.toByteArray()
    }

    internal fun escapeRbspToNal(nalHeader: Byte, rbsp: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(rbsp.size + 8)
        out.write(nalHeader.toInt() and 0xFF)
        var zeroCount = 0
        for (raw in rbsp) {
            val b = raw.toInt() and 0xFF
            if (zeroCount == 2 && b <= 0x03) {
                out.write(0x03)
                zeroCount = 0
            }
            out.write(b)
            zeroCount = if (b == 0x00) zeroCount + 1 else 0
        }
        return out.toByteArray()
    }

    private fun findRbspPayloadBitLength(rbsp: ByteArray): Int {
        for (byteIdx in rbsp.indices.reversed()) {
            val v = rbsp[byteIdx].toInt() and 0xFF
            if (v != 0) {
                for (bit in 0..7) {
                    if (((v ushr bit) and 1) == 1) {
                        return byteIdx * 8 + (7 - bit)
                    }
                }
            }
        }
        return 0
    }

    private class BitReader(
        private val data: ByteArray,
        private val limitBits: Int,
    ) {
        var bitPosition: Int = 0
            private set

        fun readBit(): Int {
            check(bitPosition < limitBits) { "SPS BitReader EOF" }
            val byteIdx = bitPosition ushr 3
            val shift = 7 - (bitPosition and 7)
            bitPosition++
            return (data[byteIdx].toInt() ushr shift) and 1
        }

        fun readBits(count: Int): Int {
            require(count in 0..32)
            var result = 0
            repeat(count) {
                result = (result shl 1) or readBit()
            }
            return result
        }

        fun skipBits(count: Int) {
            require(count >= 0 && bitPosition + count <= limitBits) { "SPS skipBits EOF" }
            bitPosition += count
        }

        fun readUe(): Int {
            var leadingZeros = 0
            while (readBit() == 0) {
                leadingZeros++
                check(leadingZeros <= 30) { "Exp-Golomb overflow" }
            }
            if (leadingZeros == 0) return 0
            return ((1 shl leadingZeros) - 1) + readBits(leadingZeros)
        }

        fun readSe(): Int {
            val codeNum = readUe()
            val mag = (codeNum + 1) ushr 1
            return if ((codeNum and 1) == 1) mag else -mag
        }
    }

    private class BitWriter {
        private val bytes = ByteArrayOutputStream(64)
        private var currentByte = 0
        private var bitsInCurrent = 0

        fun writeBit(bit: Int) {
            currentByte = (currentByte shl 1) or (bit and 1)
            bitsInCurrent++
            if (bitsInCurrent == 8) {
                bytes.write(currentByte)
                currentByte = 0
                bitsInCurrent = 0
            }
        }

        fun writeBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                writeBit((value ushr i) and 1)
            }
        }

        fun writeUe(value: Int) {
            require(value >= 0)
            val codeNum = value + 1
            val bitLen = 32 - Integer.numberOfLeadingZeros(codeNum)
            val leadingZeros = bitLen - 1
            repeat(leadingZeros) { writeBit(0) }
            writeBits(codeNum, bitLen)
        }

        fun copyBitsFrom(src: ByteArray, startBit: Int, bitCount: Int) {
            for (i in 0 until bitCount) {
                val pos = startBit + i
                val b = (src[pos ushr 3].toInt() ushr (7 - (pos and 7))) and 1
                writeBit(b)
            }
        }

        fun writeRbspTrailingBits() {
            writeBit(1)
            while (bitsInCurrent != 0) {
                writeBit(0)
            }
        }

        fun toByteArray(): ByteArray = bytes.toByteArray()
    }
}
