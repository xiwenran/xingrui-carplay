# 星瑞 CarPlay 项目路线图（唯一进度真源）

> 产品体验与交互定义见 [`docs/product-plan.md`](product-plan.md)；Rust/C++ 超轻原生内核、安全硬互锁与 E02 性能优化架构见 [`docs/technical-plan.md`](technical-plan.md)；全套 5 个数据库零遗漏总表见 [`docs/e02-database-catalog.md`](e02-database-catalog.md)。

## 当前主线

- 🚧 **`v0.3.8` 无线秒连提速（砍 6s 蓝牙超时 + 复用 5GHz 热点）、切回 CarPlay 瞬亮与全屏 CarPlay 自动连接动画舞台（全量单测与 Lint 通过，系统共签 APK 待上车验收）**：
  - 🚧 **砍掉 6.0s 蓝牙假死与首帧揭幕等待**：移除 E02 车机端无效的手机侧 `HEADSET`/`A2DP` 串行 3s×2 代理超时，改用即时非阻塞 `isConnected()` 判定；冷启动首次 `Display detected` 去除 `500ms` 防抖，主视频流首帧到达 0ms 立即掀开画面。
  - 🚧 **通电期重连/切手机安全复用 5GHz 热点**：`System5GhzSoftApManager` 新增进程级归属状态机 `SoftApProcessOwnership` 与 `closePreservingHotspot()`，通电重连/切手机保留活跃 5GHz AP 避免踢掉 iPhone Wi-Fi（省 ~7s），同时 `STRMODE` 熄火与一键退出强制调用 `emergencyStopProcessOwnedAp()` 死守 100ms 0mA 待机红线。
  - 🚧 **修复 8 秒内从原车 360 / 桌面退回 CarPlay 慢出图与设置返回卡顿**：`AndroidMediaSink` 重建解码器及 `surfaceCreated` 重绑 Surface 时绕过 2s 冷却立即发 `forceKeyFrame`；设置页「返回 CarPlay」异步落盘与异步刷新蓝牙列表、零文件读取图标指纹。
  - 🚧 **全屏「CarPlay 自动连接中」液态玻璃动画舞台**：进 App 直接展示居中 Apple CarPlay 官方翡翠绿脉冲扩散波纹动画、实时三步进度与中文状态文案，后台自动连接期隐藏误触重连键（点击同目标手机不打断握手，仅缺证书或重试耗尽时显示主按钮），底部精简悬浮 Dock 一键直达座舱空调/记录仪/设置/原车桌面。

- 🚧 **`v0.3.7` 修复「你好吉利」原车语音唤醒失效 ＋ 音频/录音占用只读诊断（2027-01-02 实车探针已证实 `mode=MODE_NORMAL(0)` / `statusBarDisableMask=0x0` / 原车 5 麦语音监听恢复，并入 `v0.3.8` 同包验收）**：
  - 🚧 **移除 `StatusBarManager.disable` 全局屏蔽位**：`FlymeSystemBarController` 永不下发 `DISABLE_SEARCH` 等系统级禁用位（仅保留窗口沉浸与几何防遮挡留白），首帧与退出时幂等清零旧版残留掩码。
  - 🚧 **麦克风礼让原车语音与焦点避让**：`MicrophoneCapturePolicy` 将 `MODE_IN_COMMUNICATION` + `VOICE_COMMUNICATION` + 硬件 `AEC/NS` 严格限定在真实通话（`telephony`），非通话流保持 `MODE_NORMAL` + 普通 `MIC` 且遇原车语音抢麦即礼让释放，修复 `MicrophoneLevelMonitor` `AEC/NS` 泄漏与闲置通话模式复位；`FlymeMediaCenterBridge` 遇原车语音包切焦点时不再 800ms 反抢；探针 `[3]` 增补 `AudioManager.mode` 与 `activeRecordingConfigurations` 只读快照。

- 🚧 **`v0.3.6` 实车 7 项核心体验闭环 ＋ 免 U 盘诊断日志直传 GitHub（已并入 `v0.3.7` 同包验收）**：
  - 🚧 **免 U 盘诊断日志直传 GitHub ＋ 手机扫码快传**：新增 `GitHubProbeUploader`（仅走官方 `https://api.github.com:443` 白名单、强校公网 IP、脱敏后直传 `docs/probes/`，Token 仅存私有配置零明文回显）与 `ProbeLanShareServer`（128-bit 单次 Token＋Host 白名单，手机扫码可一键下载 `.txt`、手机 5G 直传 GitHub、零 Token 跳 Issue 或同步 Token 开启车机直传）。
  - 🚧 **正前方仪表飞屏诊断补盲 ＋ 清理 `0x5001` 刷屏日志**：屏蔽每 0.45s 刷爆环形缓冲的 `iap2 rx=0x5001`，探针 `[5]` 新增 `DimClusterBridge` 连接态、反射方法签名、`isScreenProjection`、`sys.ecarx.navsyncscreen.status` 与实时副屏列表回执。
  - 🚧 **倒车/转弯自动弹出 360 零卡顿优化**：短退后台（原车 360 覆盖）延后 `8s` 再冻结渲染与恢复系统栏（真实 `AVNOFF` / `STRMODE` 仍 `0ms` 即时断锁），移除 CarPlay 主画面多余倒车轨迹叠层，原车 360 活跃期后台录像降帧并顺延分段封尾 IO。
  - 🚧 **三指下拉车控不自动开空调 ＋ 应急四向 360 弹窗**：`ClimateCockpitState` 默认 `hvacPowerOn=false/fanSpeed=0`、`seatPresetLinkTempEnabled` 默认 `false`（含 `v0.3.5` 一次性迁移）、下拉瞬间只读重同步原车空调状态并锁全指抬起防误触、关空调态不自动写内外循环；车控卡新增「四向」应急弹窗（默认四路同屏、点任意单边放大、一键切原车 3D、遇原车 360 自动退让）。
  - 🚧 **急刹自动锁存 5 重车规级重设计**：废除 CAN 单帧微分，升级为 `HardBrakeWindowDetector`（`500–1000ms` 滑动窗口平均减速度 `≥ 0.65g` ＋ 初速 `≥ 25 km/h` ＋ 降速 `≥ 15 km/h`）＋ `45s` 冷却 ＋ `90s` 同批文件去重，`ABS`/`TCS` 仍瞬时锁定。
  - 🚧 **手机端＋车机端记录仪按 4 大类型重构**：手机端 `DvrLanStreamServer` 分桶独立配额（行车循环 / 紧急锁定事件聚合＋触发原因徽章 / 车位留证相册 / 外置 U 盘视频），新增顶部吸顶播放器四向/单边放大切换、倍速与日期筛选；车机 `DvrClipRepository` 升级为浅层递归全盘扫描 `.mp4/.mkv/.mov/.ts`，支持多外置 U 盘卷优先选择。
  - 🚧 **方向盘返回键直回 CarPlay 首页**：在 `AirPlayHid` 媒体 Consumer HID 中补齐 `AC Home (0x0223)` / `AC Back (0x0224)`（不启用旋钮设备、无高德四角标），投屏主画面拦截 `KEYCODE_BACK` 直回 CarPlay 首页而非退回车机桌面。

- ✅ **`v0.3.4` 主屏起滑 0 重排零顿挫、记录仪一键真全屏回放 + 4 处漏录根治与零侵入仪表地图/封面闭环（已上车实测，反馈收口至 `v0.3.5`）**：
  - 🚧 **根治主屏划屏起步 `67ms`（4 帧）缓冲顿挫**：新增 `H264SpsLowLatencyPatcher` 精确向 CarPlay H.264 SPS VUI 注入 `max_num_reorder_frames=0` 并开启 MTK 零 B 帧低延迟硬解与入队当场 `1.6ms` 即时排空；零缓冲触控直通期 `CarPlayTouchMapper` 严格单帧等间隔直发，消除同毫秒双包导致 iOS 测速忽快忽停。
  - 🚧 **记录仪回放一键真全屏 ＋ 根治 4 处漏录与列表截断**：播放器新增右下角全屏键与双击真全屏（零销毁复用同一 GL 表面、无操作 `3.5s` 自动隐去浮层）；补齐 `ACTION_MEDIA_MOUNTED` 外置 U 盘延迟挂载监听与前台 `12s` 自动补探、放行 `0x2140A654/A668` `st=3` 退出状态位、倒车/开原车 360 期间保持 `bdstar` `"dvr"` 并行槽位不断录，并解除回放列表 40 条截断升级为 `180` 段 `LazyColumn` 虚拟列表。
  - 🚧 **100% 零质保风险补齐仪表地图、高清专辑封面与 STR 唤醒自愈**：`ClusterArtworkProvider` 单封面槽位上限放宽至 4MB（强验魔数、零穿越），解锁 `DimClusterBridge`/`FlymeMediaCenterBridge` 封面 `uuid` 差异化刷新并修复 `CarPlayMediaSessionBridge` 切歌复用 `artworkFileTransferId` 缓存陈旧；`DimClusterBridge` 移除启动期误调菜单重置（仅退出归还），补齐 `APP_TYPE_DEFAULT->AMAP` 协商、状态位确认与双关键帧请求；修复 `VehiclePowerManager` STR 休眠 1.5s 后回前台自动唤醒及 `TurnBlindSpotController` 唤醒恢复 EVS 重绑。

- ✅ **`v0.3.3` 纯原厂 360 零冲突减法、主屏 60fps 帧率绝对优先、Apple 官方风图标与车标快切、通话硬件 AEC 回声消除 + 方向盘电话键、无线闪断秒级静默自愈与仪表地图+专辑封面全满血（已发版 `v0.3.3` 实车路测反馈收口至 `v0.3.4`）**：
  - 🚧 **彻底退役自研 360 弹窗与转向盲区小窗 + 保留后台四向 U 盘静默记录与自动锁存**：移除实时屏幕自研 2D 鸟瞰弹窗、转向小窗及快捷车控鸡肋手动锁存键，方向盘 `*` 键与快捷车控「360」全工况一键直调原车 360（解除未知车速/`≥15 km/h` 对原车 Activity 拉起的误拦，退出自动回弹 CarPlay）；保留 `SharedBdstarEvsPipeline` 后台纯静默四向 `1920×800` U 盘循环录制与急刹/ABS 自动锁存，驻车可在「记录仪与视频 → 紧急锁定」四向回放与扫码快传。
  - 🚧 **Apple 官方风桌面图标、SF Symbols 菜单徽章与 3 款 CarPlay 车标一键切换**：新增纯正 Apple CarPlay 翡翠绿自适应桌面图标 `ic_xingrui_carplay`；设置页左侧 5 项一级菜单全面替换为 Apple SF Symbols 矢量图标；内置 `Apple 原厂车标 / 星瑞极简银盾 / CarPlay 翡翠绿` 3 款左侧 Dock 返回车标一键切换。
  - 🚧 **触控全采样零合批直通 + 主屏 60fps 绝对优先调度 + 下线启动驾驶模式设置**：下线启动默认驾驶模式入口与点火自动恢复触发；`TouchCoalescingQueue` 信道畅通期 100% 全采样零合批逐帧直发并保留双帧瞬时滑页初速度 + 第 2 指 `45ms` 预冻防高德误缩放；手指滑动主屏及 `750ms` 惯性动画期自动将后台 U 盘录像降帧让路并顺延 `MediaMuxer` 封尾 IO。
  - 🚧 **通话硬件回声消除（`AcousticEchoCanceler`）+ 麦克风自愈 + 原车蓝牙音乐让位 + 方向盘物理电话键**：麦克风采集切入 `VOICE_COMMUNICATION` 并挂载硬件 `AcousticEchoCanceler` + `NoiseSuppressor`，支持被抢麦后指数退避无感重建；连上 CarPlay 自动请求 `MediaCenter` 在线焦点压停原车蓝牙音乐/伴听；打通方向盘/车机物理接听与挂断电话按键（Telephony HID `Hook Switch` / `Drop` + 亿咖通方控电话广播）。
  - 🚧 **无线闪断秒级静默自愈 + 弱信号防爆音 + 仪表盘主区域地图与高清专辑封面全对齐 `DiPlay-ECARX`**：进出地库闪断开启 `400ms` 秒级重连与 `3.2s` 静默宽限窗（不刺眼闪白跳回主页），音频断流 `>180ms` 重同步执行 `22ms` 立体声对齐微淡入消除「啪」爆音；补齐 `HDMI屏幕` / `FLAG_PRESENTATION` `1920×720` 仪表副屏匹配、`switchNaviMode` 全屏地图模式、高德包名兼容回退及 iAP2 Session-12 高清专辑封面投送正前方仪表盘。
  - 🚧 **任何路径切回直达 CarPlay、消除底栏「回到星瑞安装助手」与 Flyme 底栏零遮挡沉浸**：补齐 `onResume` 视频流在线时自动收起设置页；《星瑞安装助手》拉起主程序后立即 `finishAndRemoveTask()` 自退；`FlymeSystemBarController` 前台系统栏收起尝试 + 实测几何防遮挡兜底。

- ✅ **`v0.3.2` 实车路测 7 项精调、4 档默认驾驶模式官方枚举解锁、仪表飞屏异步连接修复与「左 2D 全车身鸟瞰拼接 ＋ 右去畸变主视角」360 环视**：
  - ✅ **解锁 4 档启动默认驾驶模式（`IDriveMode.DM_FUNC_DRIVE_MODE_SELECT = 570491136`）与内循环人工接管防抢锁**：基于 `20261224_185158` 实车探针锁定亿咖通官方唯一可写枚举（经济 `570491137`、舒适 `570491138`、运动 `570491139`、智能 `570491201`，配 `>=1000ms` 防抖与发动机着车 RPM 触发点火单次恢复，严禁写 `0x2140A595`）；修复原车手动关闭内循环时 `applyVehicleHvacFeedback` 未锁 `userOverrodeRecircInCruise` 导致被 `<20 km/h` 逻辑抢回内循环的问题。
  - ✅ **正前方 10.2" 仪表飞屏异步 Binder 连接修复与单指翻页 `0ms` 零暂扣跟手优化**：修复 `DimClusterBridge` 冷启动同步取 `getNaviInteraction()` 缓存 `null` 导致 AirPlay 漏声明 `type=111` 副屏的缺陷，支持延迟重连补推与 `/info` 先行握手；移除单指 `65ms / 16dp` 暂扣（收紧轻点稳像至 `4dp / 70ms`），实现 CarPlay App 桌面左右翻页 `0ms` 即时跟手。
  - ✅ **「左 2D 全车身俯视鸟瞰拼接 ＋ 右去畸变高清主视角」自研 360、前进/倒车动态引导线、原车 360 一键悬浮切回、设置页三指下拉与默认直达 CarPlay**：基于实车 `1920×800` 四路录像与吉利星瑞东方曜官网冰晶白真车图实现纯 GPU 零拷贝鸟瞰拼接（含 9-Tap 夜间抑眩增透、侧视本车白色车门大圆平行水平直边校准与 `30cm 平行贴边线`、前视前进与后视倒车 `0.5m/1.0m/2.0m` 阿克曼随动轨迹引导线及左栏俯视同步轨迹带），支持点击小车四周/顶栏/右窗横划三重秒切及方向盘 `*` 自定义键一键唤醒；新增切原车 360 后的「◀ 返回 CarPlay 360」系统悬浮胶囊与 `0x2140A654` 退出自动回弹；支持设置页内三指下拉车控与默认直达 CarPlay 投屏。

## 实车采样已核实结论与剩余对账项

- ✅ **已实车确认 · 无线 5GHz 秒连、`oemIcons` 星瑞车标直达与分屏切换**：`System5GhzSoftApManager` 在 `uid 1000` 下复用原车 5GHz `ECARX_AP_5032`（`ap0`, 信道 149 `5745MHz`, `192.168.43.81`）实现 iPhone（`iPhone18,3`）秒级无线连接；CarPlay 左侧 Dock 星瑞盾徽点按直入原生座舱、`updateViewArea` 分屏/全屏地图动态切换均已实车跑通。
- ✅ **已实车确认 · 座椅与外后视镜无位置反馈传感器（硬件物理裁剪）**：`v0.2` 探针实测 25 款 1.5TD 昆仑版 `SEAT_*_POS` 抛 `IllegalArgumentException`、`MIRROR_*_POS` 量程 `0..0`，严格遵守安全硬锁红线不启用电动座椅记忆与倒车后视镜自动下翻。
- ✅ **已实车破案 · 核心 VHAL 与 E02 AdaptAPI 实时信号**：确认真实油量百分比 `0x2140A569`（`st=0`）、真实发动机水温/油温 `0x2140A379`（`raw - 40°C`, `st=3`）、驾驶模式 `0x2140A595` `[RW]`、四轮胎压 `0x17600309`（`~270 kPa`）、四轮胎温 `0x2140A460..463`（`raw - 40°C`, `st=3`）、12V 电瓶电压 `0x21408006`（`raw / 10.0V`, `st=3`）、双区温度 `358614275`、风量 `356517120`、座椅通风 `356517139`、门窗/天窗/遮阳帘 `322964416`、儿童窗锁 `0x13200BC4`、`DimInteraction` 已加载及 360 共享渲染服务 `bdstar.render.engine`（同时证实 `0x11600703`/`0x11600307`/`0x11600304` 为 `st=3` 恒定假桩、`0x214020E0` 运动/智能同值 `3` 不可直驱模式切换）。
- **待实车细化对账 · `bdstar.render.engine` 共享纹理录制与飞屏实车校验**：上车验证 `bdstar` 服务在线时 U 盘四向后台静默录像及主驾仪表中央地图替换稳定性（启动驾驶模式切换经实车多轮测试确认下线）。

## 分阶段排期计划（`v0.2` / `v0.3` 早期阶段明细已归档至 `docs/roadmap/archive-2026-12.md`）

### `v0.4` — `10.2"` 液晶仪表 `DimInteraction` 门控预研、数字车况推送与离线步进寻车卡
- **仪表投屏门控预研（Gated Spike）**：`003355` 探针证实实车 4 块屏幕 `presentation` 均为 `false` 且 `IDrPosClient` 为 `MISSING`；实车导航态下专项核验 `ECARX AdaptAPI DimInteraction` 虚拟 `Surface` 激活或原生 TBT 转向图文卡片推送，非导航态通过 `DimClusterBridge` 同步剩余油量、机油温、12V 电压与当前驾驶模式。
- **无 `IDrPosClient` 轻量化离线步进寻车单文件**：利用轮速＋方向盘阿克曼转角积分记录进库折线，挂 `P` 档提供单次高熵随机 Token 内存路由 `/park/{token}`（全动态字段 HTML 转义＋严格 CSP `connect-src 'none'`），支持手机一键保存留证拼图与离线 `.html` 步进向导至 iPhone『文件』App。

### `v0.5` — C++ Boom 0-GC 无损音效、防抢屏、`<30ms` 预录语音防漏锁与夜猫子真实油耗日报
- 重构 `shared` 音频栈，打通非静音 `MediaTap` 与 C++17 ARM64 NEON 无锁 DSP 管线（`1.0×–2.5×` 安全增益 + 软限幅、Mid/Side 3D 环绕展宽、65Hz 动态低音、星瑞 10 段参量 EQ 4 组预设），音频线程 **0 Java GC**，算法延迟 `< 1.5 ms`。
- 实装 `CAR_AUDIO_BUS` 主驾侧独立音区闪避、「你好星瑞」`VrMusicCtrlAPI` 语音切歌暂停、多台 iPhone 优先级记忆与顶部一键快切、电话/微信语音防原车蓝牙弹窗抢屏 ＋ **通话接通自动将大风量空调降至 1–2 档防风噪（挂断秒恢复）**。
- 内置 `res/raw` 预录高清真人女声词条常驻 `SoundPool` 内存，在**挂 P 档 / 熄火未开主驾门窗口**检测到四门/后备箱/四窗未关严时 **`< 30ms` 瞬时语音播报 ＋「一键升齐四窗」按钮**；上线**长途高速四轮胎温（`TIRE_TEMP`）过热（`≥ 75°C`）预警**、冷车低油温高转护车、油箱盖未关与雨雪防滑警示，收编 Flyme 系统通知转苹果灵动岛胶囊。
- 上线**夜猫子友好「跨 24 点 · 停满 2 小时结账」行程报告**与**双轨自校准真实百公里油耗引擎**（实车未开放原车保养剩余里程/天数字段，已彻底移除本地保养账本）。

### `v0.6` — 三重硬锁座椅/后视镜记忆包与 60fps 局域网记录仪秒看
- 基于 `v0.2` 传感器实测结果，在 **`P 档 && 车速 == 0.0（<500ms 新鲜度） && POS 有效`** 三重硬锁与碰键即停保护下上线：挂 `R` 档右后视镜自动下翻、3 组软座椅记忆、P 档一键午休半躺、主/副驾开门下车礼宾后退。
- 上线**免手按全自动异常锁存（遇急刹/ABS/防滑介入/急打方向，在分段封口后零转码流式拷贝前 30s＋后 15s 原片至独立防覆盖目录）**，以及 Rust/C++ 原生超轻双端 `canonicalPath` 锁死纯媒体白名单（`.mp4/.ts/.jpg`）HTTP Range 服务，支持通电窗口**手机扫码 Safari 60fps 丝滑秒看回放与 1 秒原片存相册**。

## 未排期远期生态池（`v1.0` Backlog）

- **`usb.host` 免驱外接硬件生态**：储物格插 USB 幻彩氛围灯带（音乐律动 + 开门/雷达红区闪橙红光预警，弥补 25 款昆仑版无原厂氛围灯硬件）与桌面级 USB 金属物理大旋钮。
- **按连接 iPhone 自动切换「专属驾驶员档案」**：识别连入手机自动切换对应驾驶人的 Boom EQ、偏爱空调温度、默认驾驶模式、360 布局与座椅记忆档位。

## 已关闭与已完成索引

- ✅ **`v0.3.1` iOS 27 中性透景 Liquid Glass 全屏重塑、仪表飞屏握手修复、鱼眼反畸变 + 同屏 360 与录像秒切** → [`docs/roadmap/archive-2026-12.md`](roadmap/archive-2026-12.md)
- ✅ **`v0.3.0` iOS 液态玻璃 UI、仪表飞屏底座、单消费者四路 360 录像回放与 FineTune 音效**（`dab022c`） → [`docs/roadmap/archive-2026-12.md`](roadmap/archive-2026-12.md)
- ✅ **`v0.2.5` 四通道实时信号抓手安全加固与实车 `v0.2` 探针采集**（`b087bd8`，2026-12-22）：完成 `STRMODE <=100ms` 瞬时中止加固并采集回传 `xingrui_probe_v02_20261222_214356.txt`。
- ✅ **原车免拆公签通道与 Mac 制盘诊断工具箱落地**（2026-12-19）：完成 `DeviceManager` 公签安装、一键制盘脚本与 Obsidian 操作指南沉淀。
- ✅ **`v0.1.0` 首轮实车上车采样与无线根因定位**（`95a87d8`，2026-12-20）：验证 `640dp` 密度适配，导出 79 KB 实车诊断报告，锁定普通 UID `10045` 被吉利 Android 9 `WifiService` 拦截 `CHANGE_WIFI_STATE` 根因。
- ✅ **`v0.2.3` CarPlay 触摸防粘滞、三层极简弹窗架构、门窗提醒 3 次封顶、MiSans 字体与 R8 防逆向加固**（`09efb62`，2026-12-21）：3 轮独立审查闭环，安装包瘦身 81% 至 `9.5 MB`，通过 GitHub Actions `50830315218` 系统共签交付。
- ✅ **`v0.2.2` 实车真实油量/水温接入、全卷 DVR 择优与液态玻璃 UI 重塑**（`c096ebd`，2026-12-21）：实车 `184420` 确认油量 `92%`、水温 `62°C`、电瓶 `14.1V` 与四轮胎压胎温精准跑通。
- ✅ **`v0.1.1` AOSP `platform` 系统共签构建与车载 U 盘交付**（`6bd4da0`，2026-12-20）：切入 `android.uid.system` 系统公签、修复 Android 9 手动热点频段映射与 MFi 私有化异步缓存，单包写入车载 U 盘待早间实车验证。
