package com.shilapi.xcertplay.media

/**
 * 零分配音频 PCM 原地处理钩子，用于在 AudioTrack 写入前挂载原生 Boom DSP 引擎（libxingrui_dsp.so）。
 * 未注册处理器时仅执行单次 volatile 空判断直通，热路径零对象分配。
 */
object AudioDspHook {
    fun interface Processor {
        fun processPcm16InPlace(
            data: ByteArray,
            offset: Int,
            byteCount: Int,
            sampleRate: Int,
            channels: Int,
            audioType: String,
        )
    }

    @Volatile
    private var activeProcessor: Processor? = null

    fun register(processor: Processor?) {
        activeProcessor = processor
    }

    fun unregister(processor: Processor) {
        if (activeProcessor === processor) {
            activeProcessor = null
        }
    }

    fun current(): Processor? = activeProcessor

    fun processInPlace(
        data: ByteArray,
        offset: Int,
        byteCount: Int,
        sampleRate: Int,
        channels: Int,
        audioType: String,
    ) {
        val processor = activeProcessor ?: return
        if (byteCount <= 0 || offset < 0 || offset > data.size || byteCount > data.size - offset) return
        try {
            processor.processPcm16InPlace(data, offset, byteCount, sampleRate, channels, audioType)
        } catch (_: Throwable) {
            // Never disrupt audio playback pipeline on a DSP hook failure.
        }
    }
}
