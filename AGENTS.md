# 星瑞 CarPlay（xingrui-carplay）项目规范

2025 款吉利星瑞东方曜 1.5TD 昆仑版（亿咖通 E02 芯片 / `IHU623G` / Flyme Auto / Android 9 API 28）独立维护的全栈无线 CarPlay 与原生座舱融合系统（包名 `com.xili.xingrui.carplay`）。本项目起源于 `shilapi/xcertplay`，现已完全解绑上游演进，可直接深度定制包括 `shared/` 音视频协议核在内的全部模块。

## 项目坐标

- **定位与仓库映射**：`~/xingrui-carplay/` ↔ GitHub `xiwenran/xingrui-carplay`（完全独立维护，不再迁就上游目录约束）
- **唯一进度真源与双篇核心方案**：`docs/roadmap.md`（进度与里程碑）、`docs/product-plan.md`（完整产品方案）、`docs/technical-plan.md`（完整技术架构与 E02 性能优化方案）、`docs/e02-database-catalog.md`（全车 5 套数据库零遗漏字典）、`docs/probes/ihu623g_v010_probe.txt`（实车 VHAL 与硬件探测基线）
- **Obsidian 常青指南与方案**：`~/Obsidian/PersonalWiki/方案/工程项目/星瑞CarPlay-产品方案.md`、`~/Obsidian/PersonalWiki/方案/工程项目/星瑞CarPlay-技术架构方案.md`、`~/Obsidian/PersonalWiki/操作/25款吉利星瑞昆仑版无盒子CarPlay安装与工具指南.md`
- **本机配套制盘工具箱**：`~/乱七八糟/xingrui-carplay-tool/`
- **项目使用说明**：`README_XINGRUI.md`

## 项目专属安全红线（违反即阻断）

1. **燃油车 12V 电瓶零待机消耗红线（严格区分「通电后台态」与「熄火休眠态」）**：
   - 必须彻底移除 `shared/` 历史遗留的 `WAKE_LOCK` 权限声明与后台常驻锁，严禁持有阻止车机进入 STR（Suspend-To-RAM）深度休眠的锁或注册 `AlarmManager` 定时唤醒。
   - **通电期退后台 / 手动关屏态**：车机仍处于点火或熄火未开主驾门的通电窗口（`AVNOFF` 仅关背光），仅冻结 UI 渲染帧循环与相机预览，按需保留当前音频播放或局域网记录仪查看服务。
   - **真实熄火断电休眠态（`ecarx.intent.action.power.STRMODE` / 主驾开门下电）**：必须在 **100ms 内**彻底关闭 `LocalOnlyHotspot`、`WifiLock`、`CarPlayMediaSessionService`、全量 VHAL/传感器回调及相机句柄，确保锁车后待机电流增量为 `0 mA`。

2. **车机系统分区与质保 OTA 红线**：
   - 严禁修改、重打包或写入车机 `/system`、`/vendor`、`/oem`、`/boot` 分区，严禁物理删除或卸载任何原车预装应用。
   - 严禁改写系统全局网络转发或持久底层系统属性（如 `Settings.Global.tether_offload_disabled` 或刷写 MCU/TBOX）。

3. **车控写操作（VHAL / AdaptAPI）闸门与硬互锁**：
   - 转向、制动、油门、转向灯、前大灯及 ADAS 域信号一律只读，严禁发送任何写指令。
   - **驾驶模式（经济 / 舒适 / 运动 / 智能）单一枚举白名单例外**：仅在 `v0.2` 实车采样确认原车设置对应的唯一模式属性 ID 与 4 个官方整数枚举值后，允许通过白名单硬锁发送该单一枚举切换指令（支持手动点按及用户在设置中显式开启的「上车自动切默认驾驶模式」，配 `≥1000ms` 防抖），严禁触碰除此之外的任何动力/变速箱参数。
   - **舒适域手动与受控场景联动闸门**：空调、除雾、内外循环、座椅通风/加热、车窗/天窗/儿童锁、外后视镜加热、雾灯、媒体音量写操作，仅允许由「用户显式交互」或「用户在设置中主动开启的状态跃迁单次场景规则」触发；强制配备 `≥300ms` 节流防抖、成对状态复位与基于实车 `CarPropertyConfig` / E02 官方合法区间的动态硬限幅，严禁后台循环重发刷写 CAN 总线。
   - **电动座椅移动与倒车后视镜下翻硬件级硬锁**：任何座椅自动移动（记忆归位 / 午休半躺 / 下车礼宾）必须同时满足 ① `CURRENT_GEAR == GEAR_PARK`、② `PERF_VEHICLE_SPEED == 0.0f`（且数据时间戳新鲜度 `< 500ms`）、③ 位置传感器 `SEAT_*_POS` 实测回读有效（无位置回读则严禁盲定时 `MOVE`），碰实体键或屏幕立即急停；挂 `R` 档外后视镜下翻同样强制要求 `MIRROR_Y/Z_POS` 位置回读有效与安全角度限幅，退出 `R` 档、车速 `> 15 km/h` 或熄火前强制归位。

4. **密钥证书隔离与本地高危接口防越权红线**：
   - 严禁将任何 MFi 证书（`certificate.p7b`、`identity.pk8`）、签名密钥（`*.jks`、`*.p12`、`*.pk8`、`*.pem`）提交入库。
   - `automotive` 模块使用公开 AOSP `platform` 签名（`test-keys` 无防伪能力）与 `android.uid.system`：因此局域网 APK 升级接口必须强制校验 **「车机端单次高熵随机 Token ＋ 车机屏幕弹窗人工点一次确认（展示版本与 SHA-256）」** 后才允许调用 `PackageInstaller`，严禁无令牌无确认盲装；局域网记录仪磁盘文件服务必须执行双端对称 `canonicalPath` 路径锁死与**纯媒体后缀（`.mp4/.ts/.jpg`）只读白名单**（严禁放行磁盘 `.html` 防同源 XSS，寻车交互页仅由应用内存固定路由渲染）；在线更新仅走 GitHub 官方 `https:443` 域名并强制校验 SHA-256。

5. **E02 车机芯片极致性能与闪存防磨损红线**：
   - 实时视频与 360 相机预览渲染管线一律走硬件零拷贝（`MediaCodec` 直出 `SurfaceView`；`CAMERA_ID_AVM` 走 `GL_TEXTURE_EXTERNAL_OES` GPU 顶点 UV 裁剪或鱼眼网格着色器，实时预览期严禁 `Bitmap` / `glReadPixels` CPU 像素拷贝；仅挂 P 档驻车单次防剐蹭留证允许后台异步编码 4 张静态 JPEG）。
   - 严禁在 60fps CarPlay 视频解码主画面上逐帧执行全屏 CPU 像素模糊；原生分屏卡片、车控弹窗与设置页允许使用 GPU/降采样缓存毛玻璃（Backdrop Blur + Vibrancy 混色，静止期缓存复用）、多层柔和悬浮景深阴影与 `Regular / Medium / SemiBold` 原生级字重层次，以还原真实 Apple CarPlay 与 iOS Liquid Glass 质感；清除 `shared/` 内遗留的 200ms 传感器轮询与每包音频 `ByteArray` 分配，统一改为事件回调（`ON_CHANGE` / `≤10Hz` 死区过滤）与 Rust/C++ NEON 0-GC 原生音频管线。
   - 彻底关闭 `common/` 原有 `SessionLogFile` 30MB 持续刷盘会话日志，日常日志仅驻留 `≤512 KB` 内存环形缓冲区，仅在行程驻车结账或用户手动导出诊断时原子落盘，保护车机 eMMC 闪存寿命。
