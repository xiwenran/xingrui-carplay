package com.shilapi.xcertplay.xingrui.vision

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.os.IBinder
import android.os.SystemClock
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 亿咖通 E02 平台 bdstar 360 环视共享流只读探测桥、雨夜 GLSL 着色器与切原厂 360 零冲突协调器：
 * 1) 安全只读探测系统 Binder 服务 `bdstar.render.engine`，并管理 GL_TEXTURE_EXTERNAL_OES 的 SurfaceTexture 挂载；
 * 2) 提供雨夜防眩光（路灯/车灯高光平滑压制 + 轮胎暗部伽马提亮）单 Pass OpenGL ES 片段着色器常量，
 *    保持 0 CPU 像素拷贝与 0 Bitmap 分配；
 * 3) 点击「切原厂 360」时严格执行两阶段零冲突切换：先同步释放本端渲染/相机句柄，再拉起 OneOSAvmApp / cn.carlinx.avm；
 *    被系统抢占时立即释放句柄且不死循环重抢。
 */
object BdstarAvmBridge {
    const val BDSTAR_RENDER_ENGINE_SERVICE = "bdstar.render.engine"
    const val EAS_SERVICE_AVM = "avm"
    const val EAS_MODULE_AVM_API = "AvmAPI"
    const val EAS_METHOD_OPEN_AVM = "openAvm"
    const val EAS_METHOD_CLOSE_AVM = "closeAvm"
    const val OEM_PARKING_PACKAGE = "com.ecarx.parking"

    const val OEM_FULLSCREEN_360_MAX_SPEED_KMH = 30.0f
    const val OEM_FULLSCREEN_360_VHAL_FALLBACK_MAX_SPEED_KMH = 15.0f
    const val OEM_FULLSCREEN_360_COOLDOWN_MS = 500L

    val OEM_AVM_CANDIDATE_PACKAGES = listOf(
        "cn.carlinx.avm",
        "com.ecarx.oneos.avm",
        "com.bdstar.avm",
        OEM_PARKING_PACKAGE,
    )

    val OEM_AVM_COMPONENT_HINTS = listOf(
        "OneOSAvmApp",
        "cn.carlinx.avm",
        OEM_PARKING_PACKAGE,
    )

    enum class Oem360TriggerChannel {
        EAS_AVM_API,
        PARKING_ACTIVITY,
        VHAL_LOW_SPEED_FALLBACK,
        BLOCKED,
        FAILED,
    }

    data class OemFullscreen360Result(
        val triggered: Boolean,
        val channel: Oem360TriggerChannel,
        val blockedReason: String? = null,
        val message: String,
    )

    /** 抽象亿咖通 EAS `AvmAPI` 与 `com.ecarx.parking` 唤起网关，解耦真机反射与纯 JVM 单元测试。 */
    interface OemAvmGateway {
        fun callEasOpenAvm(): Boolean
        fun callEasCloseAvm(): Boolean
        fun launchParkingActivity(): Boolean
    }

    private val oemAvmLock = Any()
    private val lastOem360RequestMs = AtomicLong(Long.MIN_VALUE)
    private val avmOpenedByAppFlag = AtomicBoolean(false)
    private val avmOpenedChannelRef = AtomicReference<Oem360TriggerChannel?>(null)

    val isOem360OpenedByApp: Boolean
        get() = avmOpenedByAppFlag.get()

    /**
     * 判断 `requestOemFullscreen360` 返回值是否属于 500ms 连点防抖冷却期：
     * 冷却期内静默吞掉重复按键，不重复拉起 Activity 也不弹报错 Toast。
     */
    fun isOem360CooldownThrottled(result: OemFullscreen360Result): Boolean {
        if (result.triggered) return false
        val reason = result.blockedReason.orEmpty()
        return reason.startsWith("cooldown_") || reason.startsWith("actuator_throttled_")
    }

    /**
     * 判断 `requestOemFullscreen360` 未触发时是否继续回退拉起原车 360 Activity（`OneOSAvmApp / cn.carlinx.avm`）：
     * `BLOCKED` 限速/未知车速闸门仅用于拦截底层 CAN/VHAL `0x2140A654` 寄存器盲写；
     * 标准 Android Intent 拉起原车 360 应用不写任何总线信号且由原厂应用自身管控车速门禁，除已触发与防抖冷却外一律放行。
     */
    fun shouldFallbackToOem360Activity(result: OemFullscreen360Result): Boolean {
        if (result.triggered) return false
        return !isOem360CooldownThrottled(result)
    }

    /** 仅用于测试重置防抖与开闭跟踪状态。 */
    internal fun resetOem360TriggerStateForTest() {
        synchronized(oemAvmLock) {
            lastOem360RequestMs.set(Long.MIN_VALUE)
            avmOpenedByAppFlag.set(false)
            avmOpenedChannelRef.set(null)
        }
    }

    /**
     * 官方安全闸一键唤起原车全屏 360（严格遵守车速闸门、>=500ms 防抖与白名单红线）：
     * 1) 强制车速 `< 30 km/h` + `>= 500ms` 防抖；
     * 2) 若传入本地 `sessionCoordinator`，先同步释放本地句柄避免冲突；
     * 3) 优先调用亿咖通 `EAS` `serviceName="avm", moduleName="AvmAPI", method="openAvm"` / `com.ecarx.parking`；
     * 4) 仅当 EAS 与 `com.ecarx.parking` 均不可达且车速 `< 15 km/h`（低速挪车态）时，
     *    经 `XingruiVehicleActuator` 单动作白名单写 `0x2140A654 = 3`。
     */
    fun requestOemFullscreen360(
        context: Context,
        actuator: XingruiVehicleActuator?,
        currentSpeedKmh: Float,
        sessionCoordinator: SessionCoordinator? = null,
        nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
    ): OemFullscreen360Result = requestOemFullscreen360(
        currentSpeedKmh = currentSpeedKmh,
        actuator = actuator,
        gateway = EcarxReflectiveAvmGateway(context.applicationContext),
        sessionCoordinator = sessionCoordinator,
        nowMillis = nowMillis,
    )

    fun requestOemFullscreen360(
        currentSpeedKmh: Float,
        actuator: XingruiVehicleActuator?,
        gateway: OemAvmGateway,
        sessionCoordinator: SessionCoordinator? = null,
        nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
    ): OemFullscreen360Result {
        if (!currentSpeedKmh.isFinite() || currentSpeedKmh < 0f || currentSpeedKmh >= OEM_FULLSCREEN_360_MAX_SPEED_KMH) {
            return OemFullscreen360Result(
                triggered = false,
                channel = Oem360TriggerChannel.BLOCKED,
                blockedReason = "speed_limit_30kmh",
                message = "当前车速超过 30 km/h 安全闸门，已禁止呼出全屏 360",
            )
        }
        val now = nowMillis()
        synchronized(oemAvmLock) {
            val prev = lastOem360RequestMs.get()
            if (prev != Long.MIN_VALUE) {
                val elapsed = now - prev
                if (elapsed in 0L until OEM_FULLSCREEN_360_COOLDOWN_MS) {
                    val rem = OEM_FULLSCREEN_360_COOLDOWN_MS - elapsed
                    return OemFullscreen360Result(
                        triggered = false,
                        channel = Oem360TriggerChannel.BLOCKED,
                        blockedReason = "cooldown_${rem}ms",
                        message = "全屏 360 操作防抖中（剩余 ${rem}ms）",
                    )
                }
            }
            lastOem360RequestMs.set(now)
        }

        // 先释放本端 360 句柄再切原车，确保零冲突
        sessionCoordinator?.releaseHandleSynchronously()

        // 1) 优先亿咖通 EAS AvmAPI.openAvm
        if (runCatching { gateway.callEasOpenAvm() }.getOrDefault(false)) {
            avmOpenedByAppFlag.set(true)
            avmOpenedChannelRef.set(Oem360TriggerChannel.EAS_AVM_API)
            return OemFullscreen360Result(
                triggered = true,
                channel = Oem360TriggerChannel.EAS_AVM_API,
                message = "已通过原车 EAS AvmAPI 安全闸拉起全屏 360",
            )
        }

        // 2) 次选拉起 com.ecarx.parking
        if (runCatching { gateway.launchParkingActivity() }.getOrDefault(false)) {
            avmOpenedByAppFlag.set(true)
            avmOpenedChannelRef.set(Oem360TriggerChannel.PARKING_ACTIVITY)
            return OemFullscreen360Result(
                triggered = true,
                channel = Oem360TriggerChannel.PARKING_ACTIVITY,
                message = "已通过 $OEM_PARKING_PACKAGE 拉起原车全屏 360",
            )
        }

        // 3) 仅当 EAS 不可达且确认车速 < 15 km/h（低速挪车态）时经单动作白名单写 0x2140A654 = 3
        if (currentSpeedKmh >= OEM_FULLSCREEN_360_VHAL_FALLBACK_MAX_SPEED_KMH) {
            return OemFullscreen360Result(
                triggered = false,
                channel = Oem360TriggerChannel.BLOCKED,
                blockedReason = "vhal_fallback_speed_limit_15kmh",
                message = "原车 EAS 不可达且车速 >= 15 km/h，出于安全禁止兜底写 0x2140A654",
            )
        }
        if (actuator == null) {
            return OemFullscreen360Result(
                triggered = false,
                channel = Oem360TriggerChannel.FAILED,
                blockedReason = "actuator_unavailable",
                message = "原车 EAS 不可达且车控执行器未初始化",
            )
        }
        val vhalRes = actuator.setOemAvmDisplaySwitch(
            open = true,
            currentSpeedKmh = currentSpeedKmh,
            urgentReset = false,
        )
        return when (vhalRes) {
            is XingruiVehicleActuator.ActuatorResult.Applied -> {
                avmOpenedByAppFlag.set(true)
                avmOpenedChannelRef.set(Oem360TriggerChannel.VHAL_LOW_SPEED_FALLBACK)
                OemFullscreen360Result(
                    triggered = true,
                    channel = Oem360TriggerChannel.VHAL_LOW_SPEED_FALLBACK,
                    message = "已通过低速安全闸白名单 (0x2140A654=3) 开启原车全屏 360",
                )
            }
            is XingruiVehicleActuator.ActuatorResult.Throttled -> OemFullscreen360Result(
                triggered = false,
                channel = Oem360TriggerChannel.BLOCKED,
                blockedReason = "actuator_throttled_${vhalRes.remainingMs}ms",
                message = "全屏 360 切换防抖中（${vhalRes.remainingMs}ms）",
            )
            is XingruiVehicleActuator.ActuatorResult.Rejected -> OemFullscreen360Result(
                triggered = false,
                channel = Oem360TriggerChannel.BLOCKED,
                blockedReason = vhalRes.reason,
                message = vhalRes.reason,
            )
            else -> OemFullscreen360Result(
                triggered = false,
                channel = Oem360TriggerChannel.FAILED,
                blockedReason = "vhal_write_failed",
                message = "原车 360 兜底通道调用未成功",
            )
        }
    }

    /**
     * 成对复位关闭入口：仅当原车全屏 360 由本应用触发开启（`avmOpenedByApp == true`）时，
     * 单次调用 `closeAvm` 或经白名单写 `0x2140A654 = 4` 复位；适配一键退出与 `STRMODE <= 100ms` 熄火收口。
     */
    fun closeOemFullscreen360IfOpenedByApp(
        context: Context?,
        actuator: XingruiVehicleActuator?,
        urgentReset: Boolean = true,
    ): Boolean = closeOemFullscreen360IfOpenedByApp(
        actuator = actuator,
        gateway = context?.let { EcarxReflectiveAvmGateway(it.applicationContext) },
        urgentReset = urgentReset,
    )

    fun closeOemFullscreen360IfOpenedByApp(
        actuator: XingruiVehicleActuator?,
        gateway: OemAvmGateway?,
        urgentReset: Boolean = true,
    ): Boolean {
        if (!avmOpenedByAppFlag.get()) {
            return false
        }
        val openedBy = avmOpenedChannelRef.get()
        var closed = false
        if (openedBy == Oem360TriggerChannel.EAS_AVM_API || openedBy == Oem360TriggerChannel.PARKING_ACTIVITY) {
            closed = runCatching { gateway?.callEasCloseAvm() ?: false }.getOrDefault(false)
        }
        if (!closed && actuator != null) {
            closed = actuator.setOemAvmDisplaySwitch(
                open = false,
                currentSpeedKmh = 0f,
                urgentReset = urgentReset,
            ).isApplied
        }
        if (closed || urgentReset) {
            avmOpenedByAppFlag.set(false)
            avmOpenedChannelRef.set(null)
        }
        return closed
    }

    /** `STRMODE` 真实熄火 `<= 100ms` 快速收口：释放本地句柄并在本应用曾拉起全屏 360 时单次成对关闭复位。 */
    fun onStrSleepShutdown(
        context: Context?,
        actuator: XingruiVehicleActuator?,
        sessionCoordinator: SessionCoordinator? = null,
    ) {
        sessionCoordinator?.releaseHandleSynchronously()
        closeOemFullscreen360IfOpenedByApp(context = context, actuator = actuator, urgentReset = true)
    }

    private class EcarxReflectiveAvmGateway(
        private val appContext: Context,
    ) : OemAvmGateway {
        override fun callEasOpenAvm(): Boolean = invokeEasAvmMethod(EAS_METHOD_OPEN_AVM)

        override fun callEasCloseAvm(): Boolean = invokeEasAvmMethod(EAS_METHOD_CLOSE_AVM)

        @SuppressLint("QueryPermissionsNeeded")
        override fun launchParkingActivity(): Boolean {
            val pm = appContext.packageManager
            val launch = pm.getLaunchIntentForPackage(OEM_PARKING_PACKAGE) ?: return false
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            return runCatching {
                appContext.startActivity(launch)
                true
            }.getOrDefault(false)
        }

        private fun invokeEasAvmMethod(methodName: String): Boolean {
            // 优先兼容亿咖通 EAS Framework (EASFramework.getInstance().call(service, module, method, ...))
            val easCandidates = listOf(
                "com.ecarx.eas.framework.sdk.EASFramework",
                "com.ecarx.eas.sdk.common.vr.EASFramework",
                "com.ecarx.eas.xsf.EASFramework",
            )
            for (clsName in easCandidates) {
                val ok = runCatching {
                    val cls = Class.forName(clsName)
                    val inst = runCatching { cls.getMethod("getInstance").invoke(null) }.getOrNull()
                        ?: runCatching { cls.getMethod("getInstance", Context::class.java).invoke(null, appContext) }.getOrNull()
                        ?: return@runCatching false
                    val call3 = runCatching {
                        cls.getMethod("call", String::class.java, String::class.java, String::class.java)
                    }.getOrNull()
                    if (call3 != null) {
                        val res = call3.invoke(inst, EAS_SERVICE_AVM, EAS_MODULE_AVM_API, methodName)
                        return@runCatching res != false
                    }
                    val call4 = runCatching {
                        cls.getMethod(
                            "call",
                            String::class.java,
                            String::class.java,
                            String::class.java,
                            ByteArray::class.java,
                        )
                    }.getOrNull()
                    if (call4 != null) {
                        val res = call4.invoke(inst, EAS_SERVICE_AVM, EAS_MODULE_AVM_API, methodName, ByteArray(0))
                        return@runCatching res != false
                    }
                    false
                }.getOrDefault(false)
                if (ok) return true
            }
            return false
        }
    }

    /**
     * GL_TEXTURE_EXTERNAL_OES 标准顶点着色器（支持 SurfaceTexture 4x4 变换矩阵与 UV 区域裁剪）。
     */
    const val VERTEX_SHADER_OES = """
attribute vec4 aPosition;
attribute vec4 aTexCoord;
uniform mat4 uTexMatrix;
uniform vec4 uUvCropRect;
varying vec2 vTexCoord;
void main() {
    gl_Position = aPosition;
    vec2 cropped = mix(uUvCropRect.xy, uUvCropRect.zw, aTexCoord.xy);
    vTexCoord = (uTexMatrix * vec4(cropped, 0.0, 1.0)).xy;
}
"""

    /**
     * 雨夜高清防眩光单 Pass OpenGL ES 片段着色器：
     * - uRainNightStrength: 0.0(关闭) ~ 1.0(全开)
     * - uHighlightRollOff: 路灯/湿滑路面强高光压制系数（建议 0.45）
     * - uShadowGamma: 轮胎与轮眉暗部伽马提亮指数（建议 0.72，<1 提亮暗部）
     * - uShadowLift: 极暗区微提亮偏置（建议 0.04）
     */
    const val FRAGMENT_SHADER_RAIN_NIGHT_OES = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES sTexture;
uniform float uRainNightStrength;
uniform float uHighlightRollOff;
uniform float uShadowGamma;
uniform float uShadowLift;
varying vec2 vTexCoord;

void main() {
    vec4 src = texture2D(sTexture, vTexCoord);
    vec3 rgb = clamp(src.rgb, 0.0, 1.0);
    float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));

    // 1) 雨夜路灯/对向车灯高光平滑压制（Reinhard 膝盖曲线，仅作用于亮部 > 0.65）
    float hiMask = smoothstep(0.60, 0.95, luma);
    float compressedLuma = luma / (1.0 + uHighlightRollOff * hiMask * max(luma - 0.55, 0.0));
    vec3 hiSuppressed = rgb * (compressedLuma / max(luma, 0.0001));

    // 2) 轮胎与马路牙子暗部自适应伽马提亮（仅作用于暗部 < 0.45，避免整体发灰）
    float shadowMask = 1.0 - smoothstep(0.12, 0.48, luma);
    vec3 lifted = pow(max(hiSuppressed + vec3(uShadowLift * shadowMask), vec3(0.0001)), vec3(uShadowGamma));
    vec3 enhanced = mix(hiSuppressed, lifted, shadowMask);

    // 3) 温和饱和度保护与安全截断
    vec3 finalRgb = clamp(mix(rgb, enhanced, clamp(uRainNightStrength, 0.0, 1.0)), 0.0, 1.0);
    gl_FragColor = vec4(finalRgb, src.a);
}
"""

    enum class BridgeState {
        IDLE,
        ATTACHED,
        RELEASING,
        HANDED_OFF_TO_OEM,
    }

    data class ServiceProbeResult(
        val serviceName: String,
        val serviceFound: Boolean,
        val binderAlive: Boolean,
        val interfaceDescriptor: String?,
        val diagnosticMessage: String,
    )

    data class AttachOutcome(
        val attached: Boolean,
        val probe: ServiceProbeResult,
        val state: BridgeState,
        val message: String,
    )

    data class SwitchToOemOutcome(
        val releasedFirst: Boolean,
        val oemLaunched: Boolean,
        val launchedTarget: String?,
        val state: BridgeState,
        val message: String,
    )

    /**
     * 抽象 SurfaceTexture / 相机句柄接口，解耦真机 native 纹理与 JVM 单元测试。
     */
    interface ManagedSurfaceHandle {
        val oesTextureId: Int
        fun releaseSync()
    }

    private class AndroidSurfaceTextureHandle(
        override val oesTextureId: Int,
        private val surfaceTexture: SurfaceTexture,
    ) : ManagedSurfaceHandle {
        override fun releaseSync() {
            runCatching { surfaceTexture.setOnFrameAvailableListener(null) }
            runCatching { surfaceTexture.release() }
        }
    }

    class SessionCoordinator(
        private val serviceProber: (String) -> ServiceProbeResult = { probeBdstarRenderService(it) },
    ) {
        private val lock = Any()
        private val stateRef = AtomicReference(BridgeState.IDLE)
        private var activeHandle: ManagedSurfaceHandle? = null
        private var preemptedByExternal: Boolean = false

        val state: BridgeState
            get() = stateRef.get()

        val isPreempted: Boolean
            get() = synchronized(lock) { preemptedByExternal }

        /**
         * 只读探测 bdstar.render.engine 并挂载外部 OES 纹理句柄。
         * 若服务不存在或当前已处于外部抢占态，安全降级返回诊断信息且不泄漏句柄。
         */
        fun probeAndAttach(
            oesTextureId: Int,
            handleFactory: (Int) -> ManagedSurfaceHandle,
        ): AttachOutcome {
            val probe = serviceProber(BDSTAR_RENDER_ENGINE_SERVICE)
            if (!probe.serviceFound || !probe.binderAlive) {
                return AttachOutcome(
                    attached = false,
                    probe = probe,
                    state = stateRef.get(),
                    message = "未检测到在线共享流服务（${probe.diagnosticMessage}），已保持安全降级",
                )
            }

            synchronized(lock) {
                preemptedByExternal = false
                activeHandle?.let { old ->
                    runCatching { old.releaseSync() }
                    activeHandle = null
                }
                val handle = runCatching { handleFactory(oesTextureId) }.getOrElse { err ->
                    stateRef.set(BridgeState.IDLE)
                    return AttachOutcome(
                        attached = false,
                        probe = probe,
                        state = BridgeState.IDLE,
                        message = "SurfaceTexture 挂载失败：${LogSanitizer.sanitize(err.message)}",
                    )
                }
                activeHandle = handle
                stateRef.set(BridgeState.ATTACHED)
                return AttachOutcome(
                    attached = true,
                    probe = probe,
                    state = BridgeState.ATTACHED,
                    message = "已只读探测 ${probe.serviceName} 并挂载 OES 纹理 #$oesTextureId",
                )
            }
        }

        fun probeAndAttachSurfaceTexture(
            oesTextureId: Int,
            onFrameAvailable: ((SurfaceTexture) -> Unit)? = null,
        ): AttachOutcome = probeAndAttach(oesTextureId) { texId ->
            val st = SurfaceTexture(texId)
            if (onFrameAvailable != null) {
                st.setOnFrameAvailableListener { surface -> onFrameAvailable(surface) }
            }
            AndroidSurfaceTextureHandle(texId, st)
        }

        /**
         * 同步幂等释放当前渲染/相机句柄，确保切换原厂 360 或系统抢占前底层通道完全关闭。
         */
        fun releaseHandleSynchronously(): Boolean {
            synchronized(lock) {
                val handle = activeHandle
                stateRef.set(BridgeState.RELEASING)
                activeHandle = null
                if (handle != null) {
                    runCatching { handle.releaseSync() }
                }
                stateRef.set(BridgeState.IDLE)
                return handle != null
            }
        }

        /**
         * 被动监听到系统/原厂 360 抢占（如 onDisconnected / AvailabilityCallback）时立即销毁表面，绝不死循环重抢。
         */
        fun onExternalCameraPreempted() {
            synchronized(lock) {
                preemptedByExternal = true
                val handle = activeHandle
                activeHandle = null
                stateRef.set(BridgeState.RELEASING)
                if (handle != null) {
                    runCatching { handle.releaseSync() }
                }
                stateRef.set(BridgeState.HANDED_OFF_TO_OEM)
            }
        }

        /**
         * 点击「切原厂 360」两阶段零冲突协调：
         * 阶段 1：严格同步释放本端 SurfaceTexture / 相机句柄；
         * 阶段 2：释放完成后再按优先级拉起 OneOSAvmApp / cn.carlinx.avm。
         */
        fun switchToOemAvm360(
            launchOem: (List<String>) -> String?,
        ): SwitchToOemOutcome {
            val hadHandle: Boolean
            synchronized(lock) {
                val handle = activeHandle
                hadHandle = handle != null
                stateRef.set(BridgeState.RELEASING)
                activeHandle = null
                if (handle != null) {
                    runCatching { handle.releaseSync() }
                }
                stateRef.set(BridgeState.HANDED_OFF_TO_OEM)
            }

            val launchedTarget = runCatching { launchOem(OEM_AVM_CANDIDATE_PACKAGES) }.getOrNull()
            return if (launchedTarget != null) {
                SwitchToOemOutcome(
                    releasedFirst = true,
                    oemLaunched = true,
                    launchedTarget = launchedTarget,
                    state = BridgeState.HANDED_OFF_TO_OEM,
                    message = if (hadHandle) {
                        "已先同步释放本地 360 句柄并切回原厂 $launchedTarget"
                    } else {
                        "本地句柄为空闲，已直接拉起原厂 $launchedTarget"
                    },
                )
            } else {
                stateRef.set(BridgeState.IDLE)
                SwitchToOemOutcome(
                    releasedFirst = true,
                    oemLaunched = false,
                    launchedTarget = null,
                    state = BridgeState.IDLE,
                    message = "已释放本地句柄，但未找到可拉起的原厂 360 应用（OneOSAvmApp / cn.carlinx.avm）",
                )
            }
        }

        fun switchToOemAvm360(context: Context): SwitchToOemOutcome =
            switchToOemAvm360 { candidates -> launchOemAvmActivity(context, candidates) }
    }

    /**
     * 安全只读探测 Android ServiceManager 中的 bdstar.render.engine Binder 服务。
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    fun probeBdstarRenderService(
        serviceName: String = BDSTAR_RENDER_ENGINE_SERVICE,
    ): ServiceProbeResult = runCatching {
        val smClass = Class.forName("android.os.ServiceManager")
        val getService = smClass.getMethod("getService", String::class.java)
        val binder = getService.invoke(null, serviceName) as? IBinder
        if (binder == null) {
            ServiceProbeResult(
                serviceName = serviceName,
                serviceFound = false,
                binderAlive = false,
                interfaceDescriptor = null,
                diagnosticMessage = "ServiceManager 未注册 $serviceName",
            )
        } else {
            val alive = runCatching { binder.isBinderAlive }.getOrDefault(false)
            val descriptor = runCatching { binder.interfaceDescriptor }.getOrNull()
            ServiceProbeResult(
                serviceName = serviceName,
                serviceFound = true,
                binderAlive = alive,
                interfaceDescriptor = descriptor,
                diagnosticMessage = if (alive) {
                    "服务在线（descriptor=${descriptor ?: "unknown"}）"
                } else {
                    "服务 Binder 已离线"
                },
            )
        }
    }.getOrElse { err ->
        ServiceProbeResult(
            serviceName = serviceName,
            serviceFound = false,
            binderAlive = false,
            interfaceDescriptor = null,
            diagnosticMessage = "受限环境无法探测 ServiceManager：${LogSanitizer.sanitize(err.message)}",
        )
    }

    /**
     * 优先按显式包名（cn.carlinx.avm / com.ecarx.oneos.avm / com.bdstar.avm）与 OneOSAvmApp 特征检索并拉起原厂 360。
     */
    @SuppressLint("QueryPermissionsNeeded")
    fun launchOemAvmActivity(
        context: Context,
        candidatePackages: List<String> = OEM_AVM_CANDIDATE_PACKAGES,
    ): String? {
        val pm = context.packageManager
        for (pkg in candidatePackages) {
            val launchIntent = pm.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                val ok = runCatching { context.startActivity(launchIntent) }.isSuccess
                if (ok) return pkg
            }
        }
        // 兜底按已安装主入口匹配含 OneOSAvmApp / avm 特征的原厂组件
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = runCatching { pm.queryIntentActivities(mainIntent, 0) }.getOrDefault(emptyList())
        val matched = resolved.firstOrNull { info ->
            val pkg = info.activityInfo?.packageName.orEmpty()
            val cls = info.activityInfo?.name.orEmpty()
            OEM_AVM_COMPONENT_HINTS.any { hint ->
                pkg.contains(hint, ignoreCase = true) || cls.contains(hint, ignoreCase = true)
            }
        } ?: return null

        val pkg = matched.activityInfo.packageName
        val cls = matched.activityInfo.name
        val explicit = Intent(Intent.ACTION_MAIN).apply {
            setClassName(pkg, cls)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        return if (runCatching { context.startActivity(explicit) }.isSuccess) "$pkg/$cls" else null
    }
}
