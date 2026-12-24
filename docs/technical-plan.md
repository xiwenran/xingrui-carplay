# 星瑞 CarPlay（25 款东方曜 1.5TD 昆仑版）技术架构方案

> **硬件与系统基线**：亿咖通 E02 车机芯片 / 设备 `IHU623G` / Flyme Auto / Android 9 (API 28) / AOSP `platform` 系统公签（`android.uid.system`, `uid 1000`）
> **配套文档**：功能与交互定义见 [`docs/product-plan.md`](product-plan.md)；分期里程碑与待采样清单见 [`docs/roadmap.md`](roadmap.md)；全车 5 套数据库原始 ID 字典见 [`docs/e02-database-catalog.md`](e02-database-catalog.md)。

## `v0.3.2` 实盘落地架构基线（2026-12-24 实车路测校准版）

> 本节记录经 `20261224_185158 / 185534` 探针与实车四路录像校准后的真实架构；凡与早期设想或已裁剪伪需求冲突处一律以本节为准。

0. **4 档默认驾驶模式官方枚举解锁、仪表异步重连、单指 `0ms` 跟手与「左 2D 鸟瞰 ＋ 右去畸变」360 合成（`v0.3.2` 新增）**：① 基于实车快照解锁 `IDriveMode.DM_FUNC_DRIVE_MODE_SELECT (570491136)` 四档白名单（经济 `570491137`、舒适 `570491138`、运动 `570491139`、智能 `570491201`，配 `>=1000ms` 防抖与发动机着车 RPM `0x2140A609` 触发点火单次恢复，严禁写 `0x2140A595`）；② `applyVehicleHvacFeedback` 识别原车手动切外循环立即锁定 `userOverrodeRecircInCruise` 防自动抢回内循环；③ `DimClusterBridge` 升级为 `IConnectWatcher` 异步动态解析与连接后自动补推，AirPlay `/info` 先于 `SETUP` 到达时即绑定 `altScreenURLs`；④ `CarPlayTouchStabilizer` 单指改为 `0ms` 零暂扣直通 + `4dp / 70ms` 微颤稳像；⑤ `FisheyeUndistortShader` 单遍 GPU 片元着色器（`<0.4ms` 零拷贝）同时渲染左 `36%` 2D 全车身 IPM 鸟瞰羽化拼接与右 `62.5%` 侧视路沿扶正主视角（支持点击小车四周/顶栏/横划秒切与方向盘 `*` 键唤醒），切原车 360 时挂载 `Oem360ReturnFloatingPill` 一键切回对比。

1. **双屏仪表预声明与 iAP2 路线引导握手（`ClusterMapPresentationController` + `DimClusterBridge` + `Iap2IdentificationClient`）**：实测未点亮投屏前 `DashboardMapDisplay` 尚未挂载，故当 `clusterMapEnabled && (dimBridge.isAvailable || hasDashboardDisplay)` 时在 AirPlay `/info` 固定预声明 `SCREEN_TYPE_ALT=111` (`1920×720@30fps`)；iAP2 `IdentificationInformation` 声明 `RouteGuidanceDisplayComponent`（Group 25）并在 `StartRouteGuidanceUpdates (0x5200)` 中携带组件 ID（若遇 `0x1D03` 拒绝可选组件则自动剥离重试，确保握手零回归）；`onHostTouch` 在送出触控前设三指落屏暂扣微缓冲防误拖地图。
2. **单消费者 `bdstar.render.engine`、唯一鱼眼反畸变着色器与异步秒切回放（`SharedBdstarEvsPipeline` + `FisheyeUndistortShader` + `DvrClipRepository`）**：在唯一 EGL14 OES 管线内注入 `FisheyeUndistortShader` 径向反畸变片元着色器（`< 0.2ms` 纯 GPU 零拷贝，支持实时切换矫正/原广角，同源复用于 `540×340dp` 无顶栏盲区 PiP、同屏 360 实时环视浮层与录像回放）；挂 `P` 档时在单消费者 GL 线程抽单帧移交后台异步编码 1 张四向留证 `.jpg` 存入 `ParkingSnapshots/`，复用 `DvrLanStreamServer` 纯 `.mp4/.ts/.jpg` 白名单扫码快传；回放列表通过 `DvrClipRepository` 消除进页批量 `MediaMetadataRetriever` 扫盘并在后台线程异步切流。
3. **触控点击稳像 + 2 点测速合帧（`CarPlayTouchStabilizer` + `TouchCoalescingQueue`）**：保留 `TouchCoalescingQueue` 既有 2 点滑动测速窗口以保障 SpringBoard 脱手翻页速度计算，前置纯函数 `CarPlayTouchStabilizer` 提供 `8dp / 120ms` 轻点微颤死区稳像，消除点进 App 图标时的微抖迟疑。
4. **iOS 27 中性透景 Liquid Glass 唯一令牌与一屏 Bento 车控架构（`XingruiDesignTokens` + `AirflowMaskSelector`）**：清零右侧常驻分屏卡与安卓原生 `AlertDialog`，全系统共享无冷蓝偏色的 iOS 27 日夜自适应材质令牌；快捷车控采用方案 A 一屏 Bento 零翻页（停手 **4 秒**自动收起），吹风方向通过 `AirflowMaskSelector` 按 `[吹窗=4, 吹面=1, 吹脚=2]` 视觉槽区间位掩码并集支持 `1..7` 全组合；设置页补回默认驾驶模式与 **4 档自由顺序按键快照记录**（同步只读采集 VHAL + `IDriveMode` 全量常量，未标定完 4 枚举前 `0x2140A595` 严守安全拒写锁）；挂 `P` 档且单次里程 `≥ 2 km` 时复用 `NightOwlTripEngine` 与 `0x2140A569`（`1%` 精确油量）弹出 5 秒自动消隐油耗小结胶囊。
5. **自研 `:installer` 与成对 Recovery 整包 OTA 签名架构**：`:installer`（`63.5 KB`, `android.uid.system`）生成无 `NULL` 参数 SHA-1 PKCS#7 尾部签名与 32 字节无换行 `OS/md5.txt`；25 款实车进入 Recovery 蓝条菜单打印 `DONE. Reboot to take effect.` 后长按方向盘 OK 键 10 秒重启即生效。

---

## 一、全栈架构选型：「极薄 Android 系统胶水壳 ＋ Rust / C++ 原生零拷贝核」

横向对比车机扩展的三种工程形态：
1. **多独立 APK 常驻拼盘（旧 CarPlay + 车伴 + 灵视 + 场景助手）**：4 套 JVM 进程常驻吃掉 `420–550 MB` 内存，多路轮询与相机争抢易引发 E02 芯片发热掉帧及 `WAKE_LOCK` 熄火馈电。
2. **挂载修改 `/system` 分区固件接管**：破坏分区哈希校验，影响整车质保与官方 OTA。
3. **本方案（系统公签单进程微内核 ＋ Rust / C++ 原生引擎层）**：彻底解绑早期开源上游 `shared/` 目录束缚，留一层极薄的 Kotlin Android 系统交互壳对接 `SurfaceView`、热点蓝牙与吉利 VHAL/AdaptAPI，将**高吞吐网络音视频拆包、Boom 无损音频 DSP、60fps 记录仪 HTTP Range 流媒体服务、OpenCV 鱼眼标定网格与轨迹油耗计算全部下沉至 Rust / C++ 原生编译层（`.so`）**——实现运行期核心管道 **0 JVM GC 抖动**，常驻总物理内存（PSS）压入 **`90–120 MB`**。

---

## 二、光学标定与实车硬件三级核验契约（合规自研与防虚标）

### 2.1 360 鱼眼出厂标定唯一真源与动态倒车轨迹线三层物理冗余
- **严禁直接照搬外部 APK 内置异车标定文件**：《灵视》包内 `assets/surround/xingjian7/` 存放的是吉利银河星舰 7 SUV 的网格与轨迹库，直接套用既有版权瑕疵，又与星瑞宽体轿车轴距/轮距存在几何偏差。
- **车机出厂标定唯一真源 ＋ 三层物理冗余轨迹线**：
  1. **出厂标定唯一真源派生**：直接只读引用**你这台星瑞车机系统可读出厂标定目录**的一对一镜头内外参真值，校验源文件 `SHA-256` 后结合 **`OpenCV 鱼眼多项式投影 (opencv_fisheye_theta_polynomial)`** 一次性自动派生本地 GPU 3D 鸟瞰顶点缓存（源文件变则自动重算，绝不手工抄写维护多份畸变参数；若固件隐藏标定目录则无损降级为「前后双广角＋左右扶正双轮」四联高清阵列）。
  2. **动态倒车引导线三层物理安全冗余**（基于星瑞 `2800 mm` 轴距与 `1869 mm` 车身净宽的阿克曼转向几何）：
     - **横向外扩包络冗余**：内侧实线绘制 `1869 mm` 车身净宽轨迹，外侧半透明橙色虚线在左右各**额外外扩 `15 cm` 安全余量（总安全通道宽 `217 cm`）**，完整覆盖展开态外后视镜（约 `2100 mm`）与大转角保险杠外摆扫掠区；
     - **纵向制动距离提前量冗余**：红（`50 cm` 立停）、橙（`100 cm` 备刹）、绿（`200 cm` 安全）三条距离横线相对后保险杠物理最外沿**向外多留 `15 cm` 反应缓冲余量**；
     - **转角信号失真熔断冗余**：一旦 `STEERING_ANGLE_DEG` 信号时间戳超时（`> 300 ms`）或超出物理量程（`±540°`），立即收起弯曲预测线并切换为静态最宽安全走廊参考框＋状态灰标，绝不绘制假弯线误导倒车。

### 2.2 唯一信号注册表（`SignalRegistry`）与实车三级交叉对账门禁
- **唯一信号真源防漂移**：针对吉利车机同时存在 Android 标准/厂商 VHAL 十六进制 ID（`0x11xxxxxx–0x2140xxxx`）与亿咖通 `AdaptAPI / E02 OpenAPI` 十进制 `propertyId` 两套编号（原始数据归档于 [`docs/e02-database-catalog.md`](e02-database-catalog.md)），工程内只维护唯一声明式信号真源表 `SignalRegistry`（统一绑定通道类型、属性 ID、`areaId`、数据类型、物理量纲与合法区间），严禁在业务代码中硬编码散落魔数；并在 `v0.2` 探针中对 E02 官方库 ID 与 VHAL ID 做实车双通道交叉读值对账，100% 吻合才解锁写入。
- **第一级（`v0.1.0` 已枚举目录元数据）**：包含 `HVAC_*`、`SEAT_*`、`WINDOW_*`、`PERF_VEHICLE_SPEED`、`CURRENT_GEAR`、`FUEL_LEVEL (0x11600307)`、`INFO_FUEL_CAPACITY (0x11600104)`、`OBD2_LIVE_FRAME (0x11E00D00)` 等标准 VHAL ID。**硬门禁**：`v0.1.0` 仅枚举了目录（含平台纯电占位项，且 VHAL 油量标准单位为 `mL`），一切读写功能必须以 **`v0.2` 探针调用 `getProperty` 读回非空合法实值** 作为激活开关。
- **第二级（E02 官方库与参考包已定位 ID，待 `v0.2` 无截断探针实车复核）**：
  - 官方 E02 `property.json` / `scene-engine-db` 精确 ID：舱内温度 `1051648`、车外温度 `1051392`、座椅重力感应 `356518832` / `759237888`、雨量传感器 `1052160`、后挡除霜与外后视镜电加热 `320865556`、后视镜折叠 `287312709`、车窗/天窗(`area=65536`)/遮阳帘(`area=131072`) `0–100%` 开度 `322964416`、四门状态 `588267520`、中控门锁 `537921792`、空气循环 `269764096`、风向 `356517121`、风量 `356517120`、座椅通风 `356517139`、座椅加热 `356517131`、显示日夜模式 `538247424`。
  - `v0.2` 探针专项锁定项（解除 `VehicleProbeExporter.kt` 中 `take(1000)` 与 `take(500)` 两处截断）：① 原车设置点按 **「驾驶模式（经济/舒适/运动/智能）」** 时唯一跳变的 `0x2140xxxx` 属性 ID 与 4 个官方整数值；② `SEAT_*_POS` 与 `MIRROR_Y/Z_POS` 连续位置回读有效性；③ 8 颗雷达（重点 4 个橙色角）、`TIRE_TEMP` 四轮胎温、`STEERING_ANGLE_DEG`、`ODOMETER_TOTAL_KM`、`CHARGE_VOLTAGE_V` 精确通道，以及 `OBD2_LIVE_FRAME (0x11E00D00)` 实际填充的电压/瞬时燃油 PID 位图；④ `CameraManager`（验证 `CAMERA_ID_AVM` 独占策略与出厂 `avm_calib_res` 标定路径）、`10.2"` 仪表 `DisplayManager` 副屏 ID、亿咖通系统库（`DimInteraction` / `IDrPosClient` / `MediaCenterAPI` / `VrMusicCtrlAPI` / `IDayNightMode`）在 `uid 1000` 非 `/system/priv-app` 下的类加载可达性、方向盘 `KeyEvent` 键码与内置 `DCIM` 读写权限。
- **第三级（物理无硬件或物理断电边界）**：25 款 1.5TD 昆仑版无原厂氛围灯、无座椅按摩气袋、无车内 OMS 摄像头、无电动关尾门撑杆；主驾推门下电后车机进入 `STRMODE` 断电休眠，离车锁车归原车 BCM 与吉利手机 App。

---

## 三、车规安全红线、两态电源管理与执行器硬互锁

### 3.1 两态零耗电电源总闸与「一键彻底退出归还原车」状态机
1. **拔除历史常驻锁**：直接删除 `shared/src/main/AndroidManifest.xml` 的 `WAKE_LOCK` 权限，清理 `CarPlayHostActivity`、`WirelessPerformanceLock` 与 `CarPlayMediaSessionService` 后台保活逻辑，零 `AlarmManager` 定时唤醒。
2. **状态 A · 通电期退后台 / 手动关背光态（`AVNOFF` 仅关屏或切回原车桌面，未熄火或熄火未开主驾门）**：立即挂起 UI 帧循环与 OpenGL 相机渲染省算力，按需保持当前音乐输出或供手机 60fps 扫码秒看记录仪的本地 Wi-Fi HTTP 服务。
3. **状态 B · 真实熄火推门休眠态（收到 `ecarx.intent.action.power.STRMODE` / 整车下电信号）**：**100ms 内**停止后台重连协程，强制销毁 `LocalOnlyHotspotManager`、`WifiLock`、`CarPlayMediaSessionService`、全量 VHAL/传感器回调与相机句柄，确保锁车后待机电流增量为 **`0 mA`**。
4. **状态 C · 用户点击「一键彻底退出并归还原车」**：**500ms 内**按序执行 ① 释放 `DimInteraction` / `Presentation` 归还液晶仪表原厂画面 → ② 注销 `*` 键与 `R` 档倒车接管标志（100% 恢复弹原厂 `cn.carlinx.avm`） → ③ 注销 `MediaCenterAPI` 音源焦点与电话按键拦截 → ④ 关闭本地热点、落盘当前行程增量快照并解绑全部 VHAL 回调 → ⑤ 调用 `finishAndRemoveTask()` 配合进程干净退出（后台残留进程 `0`、内存占用 `0 MB`；若勾选暂停开机自启则同步写入 `BootReceiver` 跳过标志）。

### 3.2 车控写闸门、单枚举驾驶模式白名单与执行器自动复位
1. **转向、制动、油门、转向灯、前大灯、ADAS 域**：100% 只读不写。
2. **默认驾驶模式「单一属性 4 枚举常量白名单」硬锁**：执行器仅接受 `v0.2` 实车捕获的唯一驾驶模式属性 ID 及 `{ECO, COMFORT, SPORT, SMART}` 4 个精确整数常量，配 `≥ 1000ms` 冷却防抖，支持抽屉手动切换与点火单次自动恢复（若网关限制非设置包名写入，自动降级为 `uid 1000` 一键弹窗拉起原车驾驶模式卡片）。
3. **舒适与雨天/通话/倒车联动防抖复位契约**：
   - 所有空调、除雾、循环、座椅冷暖、车窗/天窗、后视镜加热、媒体音量写操作强制 `≥ 300ms` 防抖，并严格按**实车 `CarPropertyConfig.minValue..maxValue` 与 E02 官方合法区间交集**执行动态硬限幅（E02 扩展属性：温度 `15.5°C–28.5°C`、风量 `1–9 档`、座椅通风 `356517139` / 加热 `356517131` 各自 `0–3 档`、车窗/天窗/遮阳帘开度 `0–100%`、系统媒体音量 `0–39`；若走标准 VHAL ID 则按实测硬件上下限校验）。
   - **成对状态快照与必达复位**：① **通话自动降空调风速**（接通时记录原风量 `F_prev`，若 `F_prev ≥ 3` 则降至 `1–2 档`；挂断或蓝牙断开瞬间无条件恢复 `F_prev`）；② **挂 `R` 档移动压低媒体音**（记录原音量 `V_prev`，若 `V_prev > 8` 压至 `8`；离开 `R` 档无条件恢复 `V_prev`）；③ **中大雨自动后视镜加热**（启动 10 分钟单次协程倒计时或熄火前强制发 `false` 关闭）；④ **雨雾护航雾灯**（手动关闭或熄火前强制复位关闭）；⑤ **飘雨自动关窗与一键升四窗**（仅发单次 `0%` 关窗指令，100% 依托原车 BCM 车窗防夹硬件）。
4. **电动座椅与倒车后视镜下翻三重硬件级硬锁**：
   - **座椅自动移位**必须同时满足 ① `CURRENT_GEAR == GEAR_PARK`、② `PERF_VEHICLE_SPEED == 0.0f`（信号时间戳新鲜度 `< 500ms`）、③ `SEAT_*_POS` 连续位置回读实测有效（**若无位置回读传感器则严禁启用盲定时 `MOVE`**）；移动途中一旦车速 `> 0`、离开 P 档、检测到原车座椅实体键动作或触碰屏幕任意处，`50ms` 内发停止指令急停。
   - **挂 `R` 档右后视镜下翻**同样要求 `MIRROR_Y/Z_POS` 位置回读有效并锁定安全角度上下限，退出 `R` 档、车速 `> 15 km/h` 或熄火前强制归位。

### 3.3 本地高危接口防越权与信息安全五标尺（对齐全局本地工具安全规范）
- **标尺 ① 高危写接口验进程级随机 Token ＋ 人工确认**：局域网秒推 APK 升级接口强验进程启动/打开升级页时 `SecureRandom` 生成的单次高熵随机 Token（仅驻留主进程内存，禁写环境变量或透传子进程），叠加 `Host` 局域网绑定 IP 白名单（防浏览器 DNS 重绑定），校验包名与 `SHA-256` 后必须在**车机物理屏幕弹出展示真实版本号、文件名与哈希的人工确认框**，点击「确认升级」才调用 `PackageInstaller`；
- **标尺 ② 外部请求锁死 `https:443` 白名单且逐跳重定向复验**：GitHub 在线更新剔除第三方镜像，仅允许 `https:` 协议与 `443` 端口、禁 URL 内嵌凭据、禁内网/回环字面量与 DNS 重绑定目标 IP，关闭自动重定向并在每次 HTTP 302 跳转时重新跑全套白名单校验，下载后强校 `SHA-256`；
- **标尺 ③ 文件读写双端对称 `canonicalPath` ＋ 小写归一化白名单 ＋ 原子落盘**：记录仪磁盘静态路由同时解析根目录与目标文件 `canonicalPath`（防 `../` 穿越与软链逃逸），路径段与后缀统一转小写归一化、自动跳过所有 `.` 开头隐藏目录与文件，**严格锁定纯媒体后缀（`.mp4/.ts/.jpg`）只读白名单**（严禁放行磁盘 `.html` 防同源 XSS），并对扫描目录深度、节点数与响应体设服务端硬上限；本地状态快照与证书缓存一律用同目录临时文件 `flush + fsync` 后原子 `rename/replace`；
- **标尺 ④ 前端渲染零信任转义 ＋ 禁危险协议 ＋ 严格 CSP 阻断外联**：寻车向导内存路由 `/park/{token}` 对全部动态文本执行 HTML 实体转义，拦截 `javascript:/vbscript:/data:` 危险链接，强制注入 `Content-Security-Policy: default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'none'`（彻底阻断任何外部远程图片或静默外发请求），并提供「倒放路线＋四向留证拼图存相册」与 `Content-Disposition: attachment` 下载自包含 `.html` 单文件至 iPhone『文件』App；
- **标尺 ⑤ 错误与日志统一脱敏**：UI 报错、HTTP 响应与导出诊断档案统一过滤 `Bearer`、`sk-`、Token、蓝牙/序列号敏感段及含中文的本机绝对路径。

---

## 四、E02 芯片 6 大全栈性能优化铁律与硬预算

### 4.1 每次发版实车必测性能预算门禁
- **稳态无线投屏 CPU 总占用**：`< 12%`（主屏 60fps 导航 ＋ Rust/C++ Boom 音乐 DSP）；
- **叠加 360 全景/车轮小窗 ＋ 10.2" 仪表飞屏峰值 CPU**：`< 22%`；
- **应用常驻物理内存（PSS）**：**`< 120 MB`**（峰值 `< 160 MB`）；
- **主屏视频解码渲染延迟**：`< 35 ms`（满帧 `60 fps`）；
- **音频 DSP 算法新增延迟**：**`< 1.5 ms`**，音频渲染线程 **0 Java GC 分配**；
- **冷启动至可连接主界面**：`< 1.2 s`；**熄火 `STRMODE` 待机**：`0.0%` CPU / `0 mA` 电流增量。

### 4.2 解绑 `shared/` 后的六项底层零拷贝手术
1. **双屏视频硬件零拷贝直出**：Rust/C++ 原生网络收包池复用固定 `DirectByteBuffer`（每帧收包 **0 `byte[]` 分配**），H.264 数据直喂硬件 `MediaCodec` 输出至主屏 `SurfaceView`（及实测确认后的仪表副屏 `Presentation` 硬件表面），直走车机 Hardware Composer 硬件合成器。
2. **360 相机纯 GPU 管线 ＋ 雨夜着色器 ＋ 零竞争硬件回调**：
   - `CAMERA_ID_AVM` 四路鱼眼源图绑定 `GLES11Ext.GL_TEXTURE_EXTERNAL_OES` 外部纹理：四轮扶正去铁皮裁剪、本车 `bird.mesh` 3D 鸟瞰展开、以及**雨夜压高光反光＋轮胎暗部伽马提亮色调映射滤镜**全部在单个 OpenGL ES 片段着色器一次 DrawCall 内完成（`< 0.2 ms`，**0 CPU 像素拷贝、0 `Bitmap` 分配**；仅在挂 P 档单次抓拍 4 张周边防剐蹭留证照那一帧在后台异步编码 JPEG）。
   - **相机接管与切回原厂零冲突**：挂 `R` 档或按 `*` 键通过 `uid 1000` `REORDER_TASKS` 置顶接管；车主点击右上角「切原厂 360」时先同步执行 `cameraDevice.close()` 待底层释放回调完成后再拉起 `cn.carlinx.avm`；被动侧监听 `CameraManager.AvailabilityCallback` 与 `onDisconnected` 硬件级回调，被系统抢占时立即销毁渲染表面不死循环重抢。
3. **Rust / C++ ARM64 NEON 无锁 0-GC 音频 DSP 与多音区分流**：重构 `shared/.../AudioStream` 与非静音 `MediaTap`，48kHz 16-bit PCM 直入原生 SPSC 无锁环形队列，由 `URGENT_AUDIO` 实时线程用 ARMv8 NEON SIMD 指令跑响度增益、软削波限幅、Mid/Side 3D 声场展宽、65Hz 动态低音与 10 段参量 EQ；通过 `AudioTrack.setPreferredDevice` 绑定 `CAR_AUDIO_BUS` 对应硬件总线实现主驾独立提示音闪避；未关门窗与胎温报警采用 APK 内置 `res/raw` 真人女声词条常驻 `SoundPool` 内存（**`< 30ms` 零依赖瞬时发声**）。
4. **清除 `shared` 200ms 轮询，全栈 VHAL 事件回调 ＋ 死区过滤**：废除 `CarPropertyVehicleProvider` 轮询器，离散信号（挡位/四门/转向灯/雨量/防滑/ABS）全走 `ON_CHANGE`（不变时 0 唤醒）；连续信号（车速/转速/8 雷达/方向盘转角/胎温）限频 `5Hz–10Hz` 并设死区阈值过滤。
5. **Android 9 界面禁用实时高斯模糊 ＋ 局部重组隔离**：Android 9 无硬件 `RenderEffect` 模糊，苹果液态玻璃质感一律采用**预烘焙多层半透明渐变纹理 ＋ 1px 高光描边**（`< 0.3 ms/帧`）；高频雷达光弧与数字通过 Compose `Modifier.drawWithCache` + lambda state 隔离，外层主容器 **0 重组**；顶底双栏全屏具备 `1920×1080` 沉浸与 `1920×968` 固定底栏零黑边自适应降级契约。
6. **废除 `common` 30MB 刷盘日志 ＋ 免手按零转码流式锁存防覆盖**：关闭 `common/.../SessionLogFile.kt` 的 30MB 持续刷写闪存，日常运行日志与行程积分全部驻留 **`512 KB` 内存环形缓冲区**，仅在 P 档驻车结账（`< 4 KB` 原子落盘 `fsync + rename`）或手动导出 U 盘时写磁盘；记录仪异常事件锁存（急刹 `>0.55g` / `ABS_ACTIVE` / `TRACTION_CONTROL_ACTIVE` / 急转向 / 双闪）针对车载 FAT32/exFAT U 盘与 Android FUSE 不支持硬链接的物理特性，在当前录像分段封口后由后台低优 IO 线程**零转码原始字节流式拷贝（Stream Copy，0 CPU 编码开销）** 前后分段至独立防覆盖目录 `XingruiLockedEvents/`（拦住原厂记录仪循环 `unlink` 覆盖）。

---

## 五、全栈工程模块目录结构

```text
xingrui-carplay/
├── AGENTS.md                          # 项目坐标、两态零耗电红线、单枚举驾驶模式闸门与性能门禁
├── docs/
│   ├── roadmap.md                     # 唯一进度真源（分期里程碑、v0.2 探针清单与已完成索引）
│   ├── product-plan.md                # 完整产品方案（交互规范、八大场景体验与阈值定义）
│   ├── technical-plan.md              # 本文件：完整技术架构方案（Rust/C++ 零拷贝核与安全互锁）
│   └── e02-database-catalog.md        # 全车 5 套数据库与 E02 官方能力/剧本零遗漏归档字典
├── automotive/                        # AOSP platform 共签 + android.uid.system 车机主入口
├── shared/                            # [解绑全栈重构] 协议握手、零拷贝视频硬解、无轮询事件桥、多 iPhone 快切
└── common/
    ├── src/main/cpp_or_rust/          # 原生零拷贝引擎（NEON Boom DSP、收包缓冲池、HTTP Range 秒看、鱼眼网格与轨迹油耗）
    ├── src/main/res/raw/              # <30ms SoundPool 常驻高清真人女声词条（门窗未关/胎温过热/雷达短音）
    └── src/main/java/com/shilapi/xcertplay/xingrui/
        ├── core/                      # AVNOFF 通电后台 vs STRMODE 熄火 100ms 全断 vs 一键彻底退出归还原车状态机
        ├── probe/                     # v0.2 无截断全量实值探针（VHAL 实值/驾驶模式捕获/本车鱼眼标定/副屏与键码）
        ├── update/                    # 单次随机 Token + 车机人工确认 5GHz 局域网秒推升级、GitHub SHA-256 更新
        ├── vhal/                      # 事件回调死区总线、单枚举驾驶模式白名单锁、座椅三重硬互锁、成对状态复位器
        ├── climate/                   # 真全屏微胶囊+0.8s抽屉、双除雾、雨雾护航+后视镜烘干、飘雨关窗、老家内循环锁
        ├── vision/                    # *键与R档接管、2800mm轴距阿克曼动态轨迹线、本车鸟瞰+四轮裁剪、雨夜滤镜、橙色4角雷达
        ├── cluster/                   # 10.2" 仪表飞屏缩放框、数字油量/油温/电压卡、P档四向360留证抓拍+离线带按钮寻车向导
        ├── audio/                     # CAR_AUDIO_BUS 主驾闪避、倒车自动压音、通话降空调风噪、你好星瑞语音切歌、来电防抢屏
        ├── trip/                      # 跨 24 点停满 2 小时结账日报、双轨真实油耗、四轮胎温监测、门窗防漏锁
        └── dvr/                       # 免手按 ABS/急刹自动锁存前后 45s 索引、双端 canonicalPath 60fps 手机秒看服务
```
