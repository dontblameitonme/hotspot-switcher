# 热点切换

通过 Shizuku 在 ColorOS 15 上切换个人热点模式：关闭热点、2.4G 非 Wi-Fi 6、5G Wi-Fi 6，保留系统原有的 SSID、密码与加密配置。

适用于 Android 12+（已在 OnePlus PLC110 / ColorOS 15.0.2 测试）。运行前需启动 Shizuku 并授权，ColorOS 需开启开发者选项中的「禁止权限监控」。

切换时会同步更新 `SoftApConfiguration` 与 `Settings.Global["soft_ap_wifi6_state"]`，以兼容 ColorOS 对 Wi-Fi 6 热点的状态控制。

安装包见 [Releases](https://github.com/dontblameitonme/hotspot-switcher/releases)，本地构建执行：

```sh
gradle assembleRelease
```
