# Hotspot Switcher

ColorOS 15 下通过 Shizuku 切换个人热点模式的小工具，只改频段和 802.11ax 开关，不动系统里已设置的 SSID、密码和加密方式。

## 功能

三个按钮：

- **关闭热点**
- **2.4G 非 Wi-Fi 6**：`BAND_2GHZ` + 关闭 `802.11ax`（支持时同时关 `802.11be`）+ `soft_ap_wifi6_state=0`
- **5G Wi-Fi 6**：`BAND_5GHZ` + 开启 `802.11ax` + `soft_ap_wifi6_state=1`

## 要求

- Android 12+（当前在 OnePlus PLC110 / ColorOS 15.0.2 测试，arm64-v8a）
- 已运行 [Shizuku](https://github.com/RikkaApps/Shizuku) 并授权
- ColorOS 需在开发者选项开启「禁止权限监控」

## 安装

在 [Releases](https://github.com/dontblameitonme/hotspot-switcher/releases) 下载 APK 直接安装。

## 原理

通过 `ShizukuBinderWrapper` 调用 `IWifiManager` 与 `ITetheringConnector`：

1. 读取现有 `SoftApConfiguration`，用 `Builder(existing)` 拷贝，仅修改频段与 Wi-Fi 6 标志位；
2. 写入前校验 SSID、密码哈希、加密类型和隐藏状态未被改动；
3. 同步 ColorOS 全局键 `Settings.Global["soft_ap_wifi6_state"]`；
4. 热点处于开启态时先 `stopTethering` 等待关闭，写入新配置后再 `startTethering`。

## 构建

需要 JDK 17+ 和 Android SDK（API 35）。Release 包默认使用 debug 签名并开启 R8 混淆与资源压缩：

```bash
gradle assembleRelease
```

产物位于 `app/build/outputs/apk/release/app-release.apk`。
