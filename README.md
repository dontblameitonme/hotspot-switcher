# Hotspot Switcher

Switches Android mobile hotspot modes via Shizuku on ColorOS 15: off, 2.4 GHz without Wi-Fi 6, and 5 GHz with Wi-Fi 6. Existing system SSID, passphrase, and security settings are preserved.

Targets Android 12+ (tested on OnePlus PLC110 / ColorOS 15.0.2). Requires Shizuku running and authorized, with **Disable permission monitoring** enabled in ColorOS Developer Options.

Updates both `SoftApConfiguration` and `Settings.Global["soft_ap_wifi6_state"]` to keep Wi-Fi 6 hotspot state in sync with ColorOS.

Prebuilt APKs are available on [Releases](https://github.com/dontblameitonme/hotspot-switcher/releases). Build locally with:

```sh
gradle assembleRelease
```
