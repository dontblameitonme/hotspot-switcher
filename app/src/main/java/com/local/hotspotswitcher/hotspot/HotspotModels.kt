package com.local.hotspotswitcher.hotspot

object SoftApConstants {
    const val BAND_2GHZ = 1 shl 0 // 1
    const val BAND_5GHZ = 1 shl 1 // 2
    const val BAND_6GHZ = 1 shl 2 // 4
    const val BAND_60GHZ = 1 shl 3 // 8

    const val WIFI_AP_STATE_DISABLING = 10
    const val WIFI_AP_STATE_DISABLED = 11
    const val WIFI_AP_STATE_ENABLING = 12
    const val WIFI_AP_STATE_ENABLED = 13
    const val WIFI_AP_STATE_FAILED = 14

    const val TETHERING_WIFI = 0
}

enum class HotspotAction(val label: String) {
    OFF("关闭热点"),
    BAND_2G_NO_WIFI6("2.4G 非 Wi-Fi 6"),
    BAND_5G_WIFI6("5G Wi-Fi 6")
}

enum class ShizukuStatus(val label: String) {
    READY("Shizuku 已就绪"),
    NO_PERMISSION("Shizuku 未授权"),
    NOT_RUNNING("Shizuku 未运行"),
    NOT_INSTALLED("未检测到 Shizuku")
}

data class HotspotSnapshot(
    val apState: Int,
    val ssid: String?,
    val passphraseLength: Int,
    val passphraseHash: Int,
    val securityType: Int,
    val bandMask: Int,
    val channelsText: String,
    val is80211axEnabled: Boolean?,
    val is80211beEnabled: Boolean?,
    val isHiddenSsid: Boolean,
    val colorOsWifi6State: Int? = null
) {
    val isEnabled: Boolean
        get() = apState == SoftApConstants.WIFI_AP_STATE_ENABLED

    val isTransitioning: Boolean
        get() = apState == SoftApConstants.WIFI_AP_STATE_ENABLING ||
            apState == SoftApConstants.WIFI_AP_STATE_DISABLING

    val apStateLabel: String
        get() = when (apState) {
            SoftApConstants.WIFI_AP_STATE_DISABLING -> "正在关闭"
            SoftApConstants.WIFI_AP_STATE_DISABLED -> "已关闭"
            SoftApConstants.WIFI_AP_STATE_ENABLING -> "正在开启"
            SoftApConstants.WIFI_AP_STATE_ENABLED -> "已开启"
            SoftApConstants.WIFI_AP_STATE_FAILED -> "异常失败"
            else -> "未知($apState)"
        }

    val bandLabel: String
        get() {
            val parts = mutableListOf<String>()
            if ((bandMask and SoftApConstants.BAND_2GHZ) != 0) parts += "2.4G"
            if ((bandMask and SoftApConstants.BAND_5GHZ) != 0) parts += "5G"
            if ((bandMask and SoftApConstants.BAND_6GHZ) != 0) parts += "6G"
            if ((bandMask and SoftApConstants.BAND_60GHZ) != 0) parts += "60G"
            return if (parts.isEmpty()) "未知($bandMask)" else parts.joinToString("+")
        }

    val protocolLabel: String
        get() = when {
            is80211beEnabled == true -> "Wi-Fi 7 (802.11be)"
            is80211axEnabled == true || colorOsWifi6State == 1 -> "Wi-Fi 6 (802.11ax)"
            is80211axEnabled == false && colorOsWifi6State != 1 -> "非 Wi-Fi 6"
            else -> "协议未知"
        }

    val securityLabel: String
        get() = when (securityType) {
            0 -> "开放 (Open)"
            1 -> "WPA2-PSK"
            2 -> "WPA2/WPA3 混合"
            3 -> "WPA3-SAE"
            4 -> "WPA3-OWE 混合"
            5 -> "WPA3-OWE"
            else -> "未知($securityType)"
        }

    fun matchesAction(action: HotspotAction): Boolean = when (action) {
        HotspotAction.OFF -> apState == SoftApConstants.WIFI_AP_STATE_DISABLED
        HotspotAction.BAND_2G_NO_WIFI6 -> isEnabled &&
            bandMask == SoftApConstants.BAND_2GHZ &&
            is80211axEnabled != true &&
            colorOsWifi6State != 1 &&
            is80211beEnabled != true
        HotspotAction.BAND_5G_WIFI6 -> isEnabled &&
            bandMask == SoftApConstants.BAND_5GHZ &&
            (is80211axEnabled == true || colorOsWifi6State == 1)
    }

    fun toSafeSummary(): String = buildString {
        appendLine("状态: $apStateLabel ($apState)")
        appendLine("SSID: ${ssid ?: "(null)"}")
        appendLine("密码: 长度=$passphraseLength, hash=$passphraseHash (已脱敏)")
        appendLine("安全类型: $securityLabel ($securityType)")
        appendLine("频段: $bandLabel (mask=$bandMask)")
        appendLine("信道映射: $channelsText")
        appendLine("802.11ax (Wi-Fi 6): ${is80211axEnabled ?: "不可读"}")
        appendLine("ColorOS soft_ap_wifi6_state: ${colorOsWifi6State ?: "不可读"}")
        appendLine("802.11be (Wi-Fi 7): ${is80211beEnabled ?: "不支持/不可读"}")
        appendLine("隐藏 SSID: $isHiddenSsid")
    }.trimEnd()
}

data class OperationResult(
    val success: Boolean,
    val message: String,
    val snapshot: HotspotSnapshot? = null,
    val detail: String = ""
)
