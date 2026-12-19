# 星瑞 CarPlay（25 款吉利星瑞东方曜昆仑版专属薄层版）

基于开源上游 [shilapi/xcertplay](https://github.com/shilapi/xcertplay)（GPLv3）构建，面向 **2025 款吉利星瑞东方曜昆仑版（E02 / Flyme Auto / IHU623G）**。

## 架构约定

- **上游底座零侵入**：`shared/` 底层 AirPlay / iAP2 / MFi / 音视频协议保持与上游一致，方便随时 `git fetch upstream && git merge upstream/master` 同步苹果新系统兼容修复。
- **星瑞专属薄层**：全部定制集中在 `common/src/main/java/com/shilapi/xcertplay/xingrui/`：
  - `XingruiPreset.kt`：独立包名 `com.xili.xingrui.carplay`、首次套用星瑞默认预设（保留原车底部空调栏、60fps、细腻比例 350mm）、自动通过 FileProvider 加载 `/sdcard/Download/mfi` 证书。
  - `XingruiHomeScreen.kt` & `XingruiSettingsScreen.kt`：v0.5 日夜双态轻量流体壁纸（预渲染 WebP，E02 零 GPU 模糊开销）+ 苹果圆角分组设置页（保留「完整高级设置」直通原版 8 分类）。
  - `VehicleProbeExporter.kt`：车机设置页「一键导出车机档案到 U 盘」（纯只读采集屏幕安全区、音频设备与 VHAL 可见属性）。
  - `AppUpdater.kt`：接入本仓库 GitHub Releases（支持国内加速开关与回退直连），实现车机内一键下载覆盖升级。

## 云端自动编译与发版

1. 推送代码到 `master`：GitHub Actions 自动运行单测、Lint 并产出已签名调试 APK（Actions Artifacts）。
2. 打标签发版（如 `git tag v0.1.0 && git push origin v0.1.0`）：自动编译签名并上传 Release APK，车机内点击「检查更新」即可原地覆盖升级。
3. 电脑端 WiFi ADB 快捷拉包安装：在 `xingrui-carplay-tool` 目录运行 `./adb_push.sh install-latest <车机IP>:5555`。
