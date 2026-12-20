# 热点切换

ColorOS 15 用 Shizuku 切热点的三个按钮：关、2.4G 非 Wi-Fi 6、5G Wi-Fi 6。不动系统里配好的 SSID 和密码。

在 OnePlus PLC110 (ColorOS 15.0.2) 上测过，Android 12+，需要开着 Shizuku（ColorOS 开发者选项得开「禁止权限监控」）。

除了改 `SoftApConfiguration`，还会顺手改 `Settings.Global` 里的 `soft_ap_wifi6_state`，不然 ColorOS 会把 Wi-Fi 6 压掉。

APK 在 [Releases](https://github.com/dontblameitonme/hotspot-switcher/releases)。自己编译用：

```sh
gradle assembleRelease
```
