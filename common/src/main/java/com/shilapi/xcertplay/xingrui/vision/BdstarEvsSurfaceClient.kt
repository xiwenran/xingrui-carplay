package com.shilapi.xcertplay.xingrui.vision

import android.annotation.SuppressLint
import android.os.IBinder
import android.os.Parcel
import android.view.Surface
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * 25 款吉利星瑞（亿咖通 E02 / IHU623G）`bdstar.render.engine` 字节级零拷贝四路 360 共享流客户端：
 * 1) 从客户端本地 `SurfaceTexture` (`setDefaultBufferSize(1920, 800)`) 构造的 `Surface` 中，
 *    经 `Surface.writeToParcel` 偏移 12（失败按 4 字节步进扫描兜底）提取 `IGraphicBufferProducer` `IBinder`；
 * 2) 向 `ServiceManager.getService("bdstar.render.engine")` 发送 `transact(code = 2, data, reply, 0)`：
 *    `writeInterfaceToken("bdstar.render.engine")` + `writeStrongBinder(producer)` +
 *    4 字节零填充对齐原生 C-String `"dvr\0"` (`0x00727664`) + `"avm\0"` (`0x006D7661`)；
 * 3) 全程由 `GL_TEXTURE_EXTERNAL_OES` 在 Mali GPU 内直出渲染，严格 0 CPU 像素拷贝、0 Bitmap 分配；
 * 4) 提供四路 960x400 田字格 UV 裁剪坐标、水平镜像翻转矫正着色器与断流指数退避恢复状态机。
 */
object BdstarEvsSurfaceClient {
    const val ENGINE_SERVICE = "bdstar.render.engine"
    const val ENGINE_DESCRIPTOR = "bdstar.render.engine"
    const val TRANSACTION_SET_PREVIEW_PARAM = 2
    const val PREVIEW_TYPE_DVR = "dvr"
    const val CAMERA_ID_AVM = "avm"

    const val DVR_WIDTH = 1920
    const val DVR_HEIGHT = 800
    const val SINGLE_TILE_WIDTH = 960
    const val SINGLE_TILE_HEIGHT = 400
    const val SURFACE_PRODUCER_OFFSET = 12

    const val PREVIEW_FRAME_PERIOD_MS = 67L
    const val STALL_TIMEOUT_MS = 6_000L
    const val INITIAL_RETRY_MS = 1_000L
    const val MAX_RETRY_MS = 12_000L

    /**
     * 实时 360 共享流视角模式：
     * - `BEV_FRONT / BEV_REAR / BEV_LEFT / BEV_RIGHT`：左 36% 全车身 2D 鸟瞰俯视拼接 + 右 62.5% 去畸变高清主视角；
     * - `QUAD_ALL`：原始四宫格（后台 U 盘取证录像与四路同看）；
     * - `FRONT / REAR / LEFT / RIGHT`：单路全画布（如 540x340dp 转向盲区画中画）。
     */
    enum class EvsCameraViewMode(
        val label: String,
        val shortLabel: String,
        val bevMainFocusCode: Int = 0,
    ) {
        BEV_FRONT("全景+前视", "前视", bevMainFocusCode = 1),
        BEV_REAR("全景+后视", "后视", bevMainFocusCode = 2),
        BEV_LEFT("全景+左盲区", "左侧", bevMainFocusCode = 3),
        BEV_RIGHT("全景+右盲区", "右侧", bevMainFocusCode = 4),
        QUAD_ALL("四路原图", "四路", bevMainFocusCode = 0),
        FRONT("前视", "前", bevMainFocusCode = 0),
        REAR("后视", "后", bevMainFocusCode = 0),
        LEFT("左视", "左", bevMainFocusCode = 0),
        RIGHT("右视", "右", bevMainFocusCode = 0),
        ;

        val isBevSplitMode: Boolean get() = bevMainFocusCode in 1..4
    }

    /** 乘以 SurfaceTexture uTexMatrix 之前的原始归一化 UV 裁剪矩形 `[0, 1] x [0, 1]`。 */
    data class UvRect(
        val left: Float,
        val bottom: Float,
        val right: Float,
        val top: Float,
    )

    /** 渲染瓦片描述：屏幕归一化区域（左上角原点 `[0,1]x[0,1]`）与源纹理 UV 裁剪矩形。 */
    data class RenderTile(
        val camera: EvsCameraViewMode,
        val screenLeft: Float,
        val screenTop: Float,
        val screenRight: Float,
        val screenBottom: Float,
        val uv: UvRect,
        val quarterTurn: Int = 0,
    )

    data class AttachResult(
        val attached: Boolean,
        val serviceOnline: Boolean,
        val message: String,
    )

    /**
     * `bdstar.render.engine` 输出的 1920x800 2x2 田字格四路精确源 UV（单路 960x400）：
     * - FRONT `[0, 0.5, 0.5, 1.0]`：在片元着色器中对 `coord.x < 0.5 && coord.y > 0.5` 做 `0.5 - coord.x` 水平翻转矫正；
     * - REAR  `[0.5, 0.5, 1.0, 1.0]`：保留后视镜镜像视角，符合驾驶直觉；
     * - LEFT  `[0.5, 0.0, 0.0, 0.5]`：经 UV `left > right` 水平翻转矫正；
     * - RIGHT `[1.0, 0.0, 0.5, 0.5]`：经 UV `left > right` 水平翻转矫正。
     */
    val SOURCE_FRONT = UvRect(left = 0.0f, bottom = 0.5f, right = 0.5f, top = 1.0f)
    val SOURCE_REAR = UvRect(left = 0.5f, bottom = 0.5f, right = 1.0f, top = 1.0f)
    val SOURCE_LEFT = UvRect(left = 0.5f, bottom = 0.0f, right = 0.0f, top = 0.5f)
    val SOURCE_RIGHT = UvRect(left = 1.0f, bottom = 0.0f, right = 0.5f, top = 0.5f)

    /** 四路 360 共享流 OES 顶点着色器（唯一真源指针 -> FisheyeUndistortShader）。 */
    const val EVS_VERTEX_SHADER: String = FisheyeUndistortShader.VERTEX_SHADER

    /** 四路 360 共享流 OES 片元着色器（唯一真源指针 -> FisheyeUndistortShader，含前视镜像与等距鱼眼反畸变）。 */
    const val EVS_FRAGMENT_SHADER: String = FisheyeUndistortShader.FRAGMENT_SHADER

    /** 返回单个相机的精确源 UV 裁剪矩形。 */
    fun sourceRectFor(mode: EvsCameraViewMode): UvRect = when (mode) {
        EvsCameraViewMode.FRONT, EvsCameraViewMode.BEV_FRONT -> SOURCE_FRONT
        EvsCameraViewMode.REAR, EvsCameraViewMode.BEV_REAR -> SOURCE_REAR
        EvsCameraViewMode.LEFT, EvsCameraViewMode.BEV_LEFT -> SOURCE_LEFT
        EvsCameraViewMode.RIGHT, EvsCameraViewMode.BEV_RIGHT -> SOURCE_RIGHT
        EvsCameraViewMode.QUAD_ALL -> UvRect(0.0f, 0.0f, 1.0f, 1.0f)
    }

    /** 按视角模式生成渲染瓦片列表：BEV 双栏合成模式由单张全屏画布交由 GPU 片元着色器一次性完成左鸟瞰+右主视渲染。 */
    fun tilesForMode(mode: EvsCameraViewMode): List<RenderTile> = when (mode) {
        EvsCameraViewMode.BEV_FRONT,
        EvsCameraViewMode.BEV_REAR,
        EvsCameraViewMode.BEV_LEFT,
        EvsCameraViewMode.BEV_RIGHT,
        -> listOf(
            RenderTile(mode, 0.0f, 0.0f, 1.0f, 1.0f, UvRect(0.0f, 0.0f, 1.0f, 1.0f)),
        )
        EvsCameraViewMode.QUAD_ALL -> listOf(
            RenderTile(EvsCameraViewMode.FRONT, 0.0f, 0.0f, 0.5f, 0.5f, SOURCE_FRONT),
            RenderTile(EvsCameraViewMode.REAR, 0.5f, 0.0f, 1.0f, 0.5f, SOURCE_REAR),
            RenderTile(EvsCameraViewMode.LEFT, 0.0f, 0.5f, 0.5f, 1.0f, SOURCE_LEFT),
            RenderTile(EvsCameraViewMode.RIGHT, 0.5f, 0.5f, 1.0f, 1.0f, SOURCE_RIGHT),
        )
        EvsCameraViewMode.FRONT -> listOf(
            RenderTile(EvsCameraViewMode.FRONT, 0.0f, 0.0f, 1.0f, 1.0f, SOURCE_FRONT),
        )
        EvsCameraViewMode.REAR -> listOf(
            RenderTile(EvsCameraViewMode.REAR, 0.0f, 0.0f, 1.0f, 1.0f, SOURCE_REAR),
        )
        EvsCameraViewMode.LEFT -> listOf(
            RenderTile(EvsCameraViewMode.LEFT, 0.0f, 0.0f, 1.0f, 1.0f, SOURCE_LEFT),
        )
        EvsCameraViewMode.RIGHT -> listOf(
            RenderTile(EvsCameraViewMode.RIGHT, 0.0f, 0.0f, 1.0f, 1.0f, SOURCE_RIGHT),
        )
    }

    /**
     * 将归一化屏幕区域和源 UV 转换为 `GL_TRIANGLE_STRIP` 4 顶点 NDC 坐标与 UV 坐标数组（BL, BR, TL, TR）。
     * 支持 `quarterTurn = -1 / 0 / +1` 的 90° UV 旋转（对齐竖向转向补盲布局）。
     */
    fun buildVertexAndUvQuad(tile: RenderTile): Pair<FloatArray, FloatArray> {
        val xLeft = tile.screenLeft * 2.0f - 1.0f
        val xRight = tile.screenRight * 2.0f - 1.0f
        val yTop = 1.0f - tile.screenTop * 2.0f
        val yBottom = 1.0f - tile.screenBottom * 2.0f
        val vertices = floatArrayOf(
            xLeft, yBottom,
            xRight, yBottom,
            xLeft, yTop,
            xRight, yTop,
        )
        val rawUv = floatArrayOf(
            tile.uv.left, tile.uv.bottom,
            tile.uv.right, tile.uv.bottom,
            tile.uv.left, tile.uv.top,
            tile.uv.right, tile.uv.top,
        )
        val finalUv = rotateUv(rawUv, tile.quarterTurn)
        return vertices to finalUv
    }

    /** 对 4 顶点 UV (`[BL, BR, TL, TR]`) 执行 ±90° 旋转重排。 */
    fun rotateUv(uv: FloatArray, quarterTurn: Int): FloatArray {
        require(uv.size == 8) { "uv array must contain 8 floats" }
        return when (quarterTurn) {
            1 -> floatArrayOf(
                uv[4], uv[5],
                uv[0], uv[1],
                uv[6], uv[7],
                uv[2], uv[3],
            )
            -1 -> floatArrayOf(
                uv[2], uv[3],
                uv[6], uv[7],
                uv[0], uv[1],
                uv[4], uv[5],
            )
            else -> uv
        }
    }

    /**
     * 编码 `bdstar.render.engine` 原生 C++ 服务端要求的 4 字节对齐无长度前缀 ASCII C-String：
     * - `"dvr"` -> `[0x64, 0x76, 0x72, 0x00]`（小端 uint32 `0x00727664`）
     * - `"avm"` -> `[0x61, 0x76, 0x6D, 0x00]`（小端 uint32 `0x006D7661`）
     */
    fun encodeCStringBytes(value: String): ByteArray {
        val raw = value.toByteArray(StandardCharsets.US_ASCII)
        val alignedLen = (raw.size + 1 + 3) and 3.inv()
        val padded = ByteArray(alignedLen)
        System.arraycopy(raw, 0, padded, 0, raw.size)
        return padded
    }

    /**
     * 将 4 字节对齐 C-String 追加写入 Android Binder `Parcel`（借用临时 Parcel unmarshall + appendFrom 跳过 Java 长度前缀）。
     */
    fun writeCString(out: Parcel, value: String) {
        val padded = encodeCStringBytes(value)
        val temp = Parcel.obtain()
        try {
            temp.unmarshall(padded, 0, padded.size)
            temp.setDataPosition(0)
            out.appendFrom(temp, 0, padded.size)
        } finally {
            temp.recycle()
        }
    }

    /**
     * 零反射自序列化提取消费端 `Surface` 内部的 `IGraphicBufferProducer` `IBinder`：
     * 快速路径命中 Android 9 (API 28) 偏移 `12`，失败后按 4 字节步进回退扫描整个 Parcel。
     */
    @Throws(IOException::class)
    fun readSurfaceProducer(surface: Surface): IBinder {
        val tmp = Parcel.obtain()
        try {
            surface.writeToParcel(tmp, 0)
            readStrongBinderAt(tmp, SURFACE_PRODUCER_OFFSET)?.let { return it }
            val size = tmp.dataSize()
            var pos = 0
            while (pos < size) {
                readStrongBinderAt(tmp, pos)?.let { return it }
                pos += 4
            }
            throw IOException("surface producer binder not found")
        } finally {
            tmp.recycle()
        }
    }

    private fun readStrongBinderAt(parcel: Parcel, offset: Int): IBinder? {
        if (offset < 0 || offset >= parcel.dataSize()) return null
        return try {
            parcel.setDataPosition(offset)
            parcel.readStrongBinder()
        } catch (_: RuntimeException) {
            null
        }
    }

    /** 安全反射查询 `ServiceManager.getService("bdstar.render.engine")`，非车机环境返回 null。 */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    fun getEngineServiceBinder(serviceName: String = ENGINE_SERVICE): IBinder? = runCatching {
        val smClass = Class.forName("android.os.ServiceManager")
        val getService = smClass.getMethod("getService", String::class.java)
        (getService.invoke(null, serviceName) as? IBinder)?.takeIf {
            runCatching { it.isBinderAlive }.getOrDefault(false)
        }
    }.getOrNull()

    fun isEngineServiceOnline(serviceName: String = ENGINE_SERVICE): Boolean =
        getEngineServiceBinder(serviceName) != null

    /**
     * 向 `bdstar.render.engine` 发送 `TRANSACTION_SET_PREVIEW_PARAM (code = 2)` 绑定消费端 `IGraphicBufferProducer`。
     * 严格遵循字节偏移协议：`writeInterfaceToken` + `writeStrongBinder(producer)` + `"dvr\0"` + `"avm\0"`。
     */
    fun attachProducer(
        engineBinder: IBinder,
        producer: IBinder,
        previewType: String = PREVIEW_TYPE_DVR,
        cameraId: String = CAMERA_ID_AVM,
    ): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ENGINE_DESCRIPTOR)
            data.writeStrongBinder(producer)
            writeCString(data, previewType)
            writeCString(data, cameraId)
            engineBinder.transact(TRANSACTION_SET_PREVIEW_PARAM, data, reply, 0)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /**
     * 完整一步挂载入口：提取 `Surface` 底层 `IGraphicBufferProducer` 并绑定到 `bdstar.render.engine` `"dvr"/"avm"` 共享流。
     */
    fun attachDvrSurface(
        surface: Surface,
        previewType: String = PREVIEW_TYPE_DVR,
        cameraId: String = CAMERA_ID_AVM,
        serviceName: String = ENGINE_SERVICE,
    ): AttachResult {
        val engineBinder = getEngineServiceBinder(serviceName)
            ?: return AttachResult(
                attached = false,
                serviceOnline = false,
                message = "未检测到在线 $serviceName 服务（非车机或服务待命）",
            )
        return runCatching {
            val producer = readSurfaceProducer(surface)
            val ok = attachProducer(
                engineBinder = engineBinder,
                producer = producer,
                previewType = previewType,
                cameraId = cameraId,
            )
            if (ok) {
                AttachResult(
                    attached = true,
                    serviceOnline = true,
                    message = "已零拷贝挂载 $serviceName ($previewType/$cameraId, ${DVR_WIDTH}x${DVR_HEIGHT})",
                )
            } else {
                AttachResult(
                    attached = false,
                    serviceOnline = true,
                    message = "$serviceName 拒绝了本次预览挂载事务",
                )
            }
        }.getOrElse { err ->
            AttachResult(
                attached = false,
                serviceOnline = true,
                message = "共享流挂载异常：${LogSanitizer.sanitize(err.message)}",
            )
        }
    }

    /**
     * 纯 JVM 可测断流检测与指数退避重绑控制器（1s -> 2s -> 4s -> 8s -> 12s 封顶，6s 无新帧判定断流）。
     */
    class InputRecoveryTracker(
        private val stallTimeoutMs: Long = STALL_TIMEOUT_MS,
        private val initialRetryMs: Long = INITIAL_RETRY_MS,
        private val maxRetryMs: Long = MAX_RETRY_MS,
    ) {
        private var lastFrameWallMs: Long = 0L
        private var lastFrameTimestampNs: Long = Long.MIN_VALUE
        private var lastAttachAttemptMs: Long = 0L
        private var retryDelayMs: Long = initialRetryMs
        private var hasReceivedFrame: Boolean = false

        val currentRetryDelayMs: Long get() = retryDelayMs
        val isStreaming: Boolean get() = hasReceivedFrame

        /** 记录一帧到达：仅当时间戳单调前进（或首帧）时接收并清零指数退避。 */
        fun onFrameTimestamp(nowMs: Long, frameTimestampNs: Long): Boolean {
            if (hasReceivedFrame && frameTimestampNs <= lastFrameTimestampNs && frameTimestampNs != 0L) {
                return false
            }
            hasReceivedFrame = true
            lastFrameWallMs = nowMs
            lastFrameTimestampNs = frameTimestampNs
            retryDelayMs = initialRetryMs
            return true
        }

        /** 当前是否处于首帧未到或超过 6s 断流状态。 */
        fun isStalled(nowMs: Long): Boolean {
            if (!hasReceivedFrame) return true
            return (nowMs - lastFrameWallMs) >= stallTimeoutMs
        }

        /** 是否允许发起一次 Binder 重绑（结合原车 360 避让闸门与指数退避窗口）。 */
        fun shouldAttemptAttach(nowMs: Long, mayAttach: Boolean): Boolean {
            if (!mayAttach) return false
            if (!isStalled(nowMs)) return false
            if (lastAttachAttemptMs == 0L) return true
            return (nowMs - lastAttachAttemptMs) >= retryDelayMs
        }

        /** 登记一次挂载尝试并推进指数退避间隔（上限 12s）。 */
        fun markAttachAttempted(nowMs: Long) {
            lastAttachAttemptMs = nowMs
            retryDelayMs = (retryDelayMs * 2L).coerceAtMost(maxRetryMs)
        }

        fun reset() {
            lastFrameWallMs = 0L
            lastFrameTimestampNs = Long.MIN_VALUE
            lastAttachAttemptMs = 0L
            retryDelayMs = initialRetryMs
            hasReceivedFrame = false
        }
    }
}
