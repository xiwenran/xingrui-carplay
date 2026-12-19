# 星瑞 CarPlay（xingrui-carplay）项目规范

2025 款吉利星瑞东方曜昆仑版（E02 芯片 / `IHU623G` / Flyme Auto / Android 9）自维护轻量无线 CarPlay 客户端，复刻自上游 `shilapi/xcertplay`。

## 项目坐标

- **定位与仓库映射**：`~/xingrui-carplay/` ↔ GitHub `xiwenran/xingrui-carplay`（上游 `shilapi/xcertplay`）
- **唯一进度真源与总体方案**：`docs/roadmap.md`（进度与里程碑）、`docs/master-plan.md`（完整产品架构与 E02 芯片性能优化规范）
- **Obsidian 常青操作指南**：`~/Obsidian/PersonalWiki/操作/25款吉利星瑞昆仑版无盒子CarPlay安装与工具指南.md`
- **本机配套制盘与实车诊断档案**：`~/乱七八糟/xingrui-carplay-tool/`（实车 VHAL 与硬件真值见 `probes/`）
- **项目使用说明**：`README_XINGRUI.md`

## 项目专属安全红线（违反即阻断）

1. **燃油车 12V 电瓶零待机消耗红线**：
   - 严禁新增或持有阻止车机休眠的 `PARTIAL_WAKE_LOCK` / 屏幕常亮锁（投屏活动期仅跟随前台窗口生命周期）。
   - 严禁注册锁车熄火后继续驻留的后台录像、轮询、守护进程或定时唤醒任务。
   - 所有传感器、VHAL `CarPropertyManager`、相机预览（AVM/EVS）订阅必须在界面可见且处于前台时按需绑定，收到 `onStop` / 息屏 / 断开事件时立即注销释放，确保熄火待机电流增量为 0。

2. **车机系统分区与质保 OTA 红线**：
   - 严禁修改、重打包或写入车机 `/system`、`/vendor`、`/oem`、`/boot` 分区，严禁物理删除或卸载任何原车预装应用。
   - 严禁调用写系统全局网络转发或持久底层系统属性的危险开关（如改写 `Settings.Global.tether_offload_disabled` 或刷写 MCU/TBOX）。

3. **车控写操作（VHAL / AdaptAPI）闸门**：
   - 传感器与车身状态（车速、转向灯、大灯、档位、车门、油温、雷达等）一律只读访问，禁止向动力、转向、制动或 ADAS 域发送任何写指令。
   - 空调与座椅通风/加热等舒适域写操作，必须仅由用户手指显式点击或已绑定的单次快捷动作触发，强制配备 ≥300ms 防抖与物理安全上下限硬限幅（如温度 `16.0°C–32.0°C`、风量与座椅档位合法区间），禁止后台循环刷写 CAN/VHAL 总线。
   - E02 车机芯片算力有限，禁止在车机 CPU/GPU 上对 360 环视视频流运行实时 AI 视觉检测；盲区或车轮辅助画面仅允许零算力 OpenGL 纹理区域裁剪，且收起小窗时立即关闭相机句柄。

4. **密钥证书隔离与薄层架构引导**：
   - 严禁将任何 MFi 证书（`certificate.p7b`、`identity.pk8`）、签名密钥（`*.jks`、`*.p12`、`*.pk8`、`*.pem`）提交入库。
   - 保持上游 `shared/` 协议与媒体核心目录零业务侵入，星瑞专属预设、车控、UI 与升级逻辑统一收敛在 `common/src/main/java/com/shilapi/xcertplay/xingrui/` 薄层内，保障后续合并 `upstream/master` 顺畅。
   - `automotive` 模块固定使用 AOSP `platform` 共签与 `android.uid.system`（专供吉利公签车机无线连接），`mobile` 模块保持无 `sharedUserId` 的普通 UID 兼容包。

5. **E02 车机芯片极致性能与闪存防磨损红线**：
   - 视频与 360 相机流一律走硬件零拷贝（`MediaCodec` 直出 `SurfaceView` / `Presentation`，`CAMERA_ID_AVM` 仅走 `GL_TEXTURE_EXTERNAL_OES` 顶点 UV 裁剪，严禁 `Bitmap` / `glReadPixels` CPU 像素拷贝）。
   - Android 9 界面严禁使用实时动态高斯模糊（改用预烘焙多层半透明纹理与局部 `drawWithCache` 绘制隔离）；VHAL 与传感器严禁定时轮询（一律 `ON_CHANGE` 或 `≤10Hz` 事件回调加死区过滤）；音频 C++ DSP 渲染线程严禁运行期 Java GC 分配。
   - 保护车机内置 eMMC 闪存寿命，日常运行日志与传感器高频流仅驻留内存环形缓冲区（`≤512 KB`），仅在行程驻车结账或用户手动导出诊断时原子落盘。
