package com.local.hotspotswitcher.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import android.util.SparseIntArray
import com.local.hotspotswitcher.shizuku.ShizukuHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HotspotController(private val context: Context) {
    private val mutex = Mutex()
    private val logLines = ArrayDeque<String>(MAX_LOG_LINES)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private fun log(msg: String) {
        val line = "[${timeFormat.format(Date())}] $msg"
        synchronized(logLines) {
            if (logLines.size >= MAX_LOG_LINES) logLines.removeFirst()
            logLines.addLast(line)
        }
    }

    fun getLogs(): String = synchronized(logLines) {
        logLines.joinToString("\n")
    }

    fun clearLogs() = synchronized(logLines) {
        logLines.clear()
    }

    suspend fun refreshSnapshot(): HotspotSnapshot = withContext(Dispatchers.IO) {
        val wifiSvc = getWifiService()
        readSnapshot(wifiSvc)
    }

    suspend fun perform(action: HotspotAction): OperationResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val status = ShizukuHelper.getStatus(context)
            if (status != ShizukuStatus.READY) {
                return@withContext OperationResult(false, status.label)
            }

            try {
                log("=== 开始执行: ${action.label} (uid=${ShizukuHelper.shizukuUid()}, pkg=${ShizukuHelper.callerPackage()}) ===")
                val wifiSvc = getWifiService()
                val tetheringSvc = getTetheringService()
                val beforeSnapshot = readSnapshot(wifiSvc)
                log("切换前状态: ${beforeSnapshot.apStateLabel}, 频段=${beforeSnapshot.bandLabel}, ax=${beforeSnapshot.is80211axEnabled}, be=${beforeSnapshot.is80211beEnabled}, ssid=${beforeSnapshot.ssid}, sec=${beforeSnapshot.securityLabel}, pwdLen=${beforeSnapshot.passphraseLength}")

                when (action) {
                    HotspotAction.OFF -> {
                        stopTethering(tetheringSvc, wifiSvc)
                        val after = readSnapshot(wifiSvc)
                        val ok = after.apState == SoftApConstants.WIFI_AP_STATE_DISABLED
                        val msg = if (ok) "热点已关闭" else "关闭命令已发送，当前状态: ${after.apStateLabel}"
                        log("结果: $msg")
                        OperationResult(ok, msg, after)
                    }

                    HotspotAction.BAND_2G_NO_WIFI6 -> {
                        switchAndStart(
                            wifiSvc = wifiSvc,
                            tetheringSvc = tetheringSvc,
                            targetBand = SoftApConstants.BAND_2GHZ,
                            enableAx = false,
                            disableBe = true,
                            label = action.label
                        )
                    }

                    HotspotAction.BAND_5G_WIFI6 -> {
                        switchAndStart(
                            wifiSvc = wifiSvc,
                            tetheringSvc = tetheringSvc,
                            targetBand = SoftApConstants.BAND_5GHZ,
                            enableAx = true,
                            disableBe = false,
                            label = action.label
                        )
                    }
                }
            } catch (t: Throwable) {
                val root = unwrapCause(t)
                val errMsg = "${root.javaClass.simpleName}: ${root.message ?: "未知错误"}"
                log("执行异常: $errMsg\n${root.stackTraceToString().take(800)}")
                val hint = if (errMsg.contains("SecurityException", ignoreCase = true) ||
                    errMsg.contains("permission", ignoreCase = true)
                ) {
                    "（ColorOS 请确认开发者选项已开启「禁止权限监控」）"
                } else {
                    ""
                }
                val snap = runCatching { readSnapshot(getWifiService()) }.getOrNull()
                OperationResult(false, "失败: $errMsg $hint".trim(), snap, errMsg)
            }
        }
    }

    private suspend fun switchAndStart(
        wifiSvc: Any,
        tetheringSvc: Any,
        targetBand: Int,
        enableAx: Boolean,
        disableBe: Boolean,
        label: String
    ): OperationResult {
        // 1. Read existing SoftApConfiguration directly from system service
        val currentConfig = invokeGetSoftApConfig(wifiSvc)
            ?: return OperationResult(false, "读取当前热点配置失败（返回 null）")
        val beforeSnap = parseConfigToSnapshot(currentConfig, getApState(wifiSvc))

        // 2. If hotspot is active/enabling, stop first so band/802.11ax changes apply cleanly
        if (beforeSnap.apState != SoftApConstants.WIFI_AP_STATE_DISABLED) {
            log("当前热点未关闭 (${beforeSnap.apStateLabel})，先停止热点...")
            stopTethering(tetheringSvc, wifiSvc)
        }

        // 3. Build updated config from copy constructor (never mutating SSID/passphrase/security)
        val updatedConfig = buildUpdatedConfig(
            currentConfig = currentConfig,
            targetBand = targetBand,
            enableAx = enableAx,
            disableBe = disableBe
        )

        // 4. Hard integrity assertion before writing back
        val candidateSnap = parseConfigToSnapshot(updatedConfig, getApState(wifiSvc))
        if (beforeSnap.ssid != candidateSnap.ssid ||
            beforeSnap.passphraseLength != candidateSnap.passphraseLength ||
            beforeSnap.passphraseHash != candidateSnap.passphraseHash ||
            beforeSnap.securityType != candidateSnap.securityType ||
            beforeSnap.isHiddenSsid != candidateSnap.isHiddenSsid
        ) {
            val msg = "安全校验拦截：检测到 SSID/密码/安全类型意外变化，已中止写入！"
            log(msg)
            return OperationResult(false, msg, beforeSnap)
        }

        // 5. Sync ColorOS global Wi-Fi 6 hotspot switch BEFORE setSoftApConfiguration
        val targetWifi6State = if (enableAx) 1 else 0
        val hasColorOsKey = readColorOsWifi6State() != null
        val colorOsSupport = readColorOsWifi6Support()
        log("ColorOS Wi-Fi 6 状态: support=$colorOsSupport, 当前 soft_ap_wifi6_state=${beforeSnap.colorOsWifi6State}, 目标=$targetWifi6State")
        if (hasColorOsKey || colorOsSupport == "true") {
            writeColorOsWifi6State(targetWifi6State)
            delay(150)
        }

        // 6. Persist updated SoftApConfiguration
        val saved = invokeSetSoftApConfig(wifiSvc, updatedConfig)
        log("setSoftApConfiguration 返回: $saved")

        // 6b. Verify ColorOS didn't revert soft_ap_wifi6_state during setSoftApConfiguration
        if (hasColorOsKey || colorOsSupport == "true") {
            val afterSetKey = readColorOsWifi6State()
            if (afterSetKey != targetWifi6State) {
                log("检测到 setSoftApConfiguration 后 soft_ap_wifi6_state 被改为 $afterSetKey，重新写入 $targetWifi6State")
                writeColorOsWifi6State(targetWifi6State)
                delay(150)
            }
        }

        // 7. Read back immediately to verify persistence
        val verifyConfig = invokeGetSoftApConfig(wifiSvc)
        val verifySnap = if (verifyConfig != null) {
            parseConfigToSnapshot(verifyConfig, getApState(wifiSvc))
        } else {
            candidateSnap
        }
        log("写入后回读: 频段=${verifySnap.bandLabel}(mask=${verifySnap.bandMask}), 信道=${verifySnap.channelsText}, ax=${verifySnap.is80211axEnabled}, globalWifi6=${verifySnap.colorOsWifi6State}, be=${verifySnap.is80211beEnabled}, ssid=${verifySnap.ssid}, pwdMatch=${verifySnap.passphraseHash == beforeSnap.passphraseHash}")

        // 8. Start tethered hotspot
        startTethering(tetheringSvc, wifiSvc)

        // 9. Final state snapshot
        val finalSnap = readSnapshot(wifiSvc)
        val bandMatched = finalSnap.bandMask == targetBand
        val axMatched = if (enableAx) {
            finalSnap.is80211axEnabled == true || finalSnap.colorOsWifi6State == 1
        } else {
            finalSnap.is80211axEnabled != true &&
                finalSnap.colorOsWifi6State != 1 &&
                (!disableBe || finalSnap.is80211beEnabled != true)
        }
        val configMatched = bandMatched && axMatched
        val pwdPreserved = finalSnap.ssid == beforeSnap.ssid &&
            finalSnap.passphraseHash == beforeSnap.passphraseHash &&
            finalSnap.passphraseLength == beforeSnap.passphraseLength

        val message = when {
            finalSnap.isEnabled && configMatched && pwdPreserved ->
                "已开启 $label（ax=${finalSnap.is80211axEnabled}, ColorOS=${finalSnap.colorOsWifi6State}，SSID/密码未变）"
            finalSnap.isEnabled && !configMatched ->
                "热点已开启，但协议/频段未完全匹配（${finalSnap.bandLabel}, ax=${finalSnap.is80211axEnabled}, ColorOS=${finalSnap.colorOsWifi6State}），请查看日志"
            !finalSnap.isEnabled ->
                "热点启动未就绪，当前状态: ${finalSnap.apStateLabel}，请查看诊断日志"
            else ->
                "操作完成: ${finalSnap.apStateLabel} / ${finalSnap.bandLabel} / ax=${finalSnap.is80211axEnabled} / ColorOS=${finalSnap.colorOsWifi6State}"
        }
        log("结果: $message")
        return OperationResult(finalSnap.isEnabled && configMatched && pwdPreserved, message, finalSnap)
    }

    private fun getWifiService(): Any {
        val raw = SystemServiceHelper.getSystemService("wifi")
            ?: error("无法获取系统 wifi 服务 Binder")
        val wrapped = ShizukuBinderWrapper(raw)
        val stubClass = Class.forName("android.net.wifi.IWifiManager\$Stub")
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        return asInterface.invoke(null, wrapped)
            ?: error("IWifiManager.Stub.asInterface 返回 null")
    }

    private fun getTetheringService(): Any {
        val raw = SystemServiceHelper.getSystemService("tethering")
            ?: error("无法获取系统 tethering 服务 Binder")
        val wrapped = ShizukuBinderWrapper(raw)
        val stubClass = Class.forName("android.net.ITetheringConnector\$Stub")
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        return asInterface.invoke(null, wrapped)
            ?: error("ITetheringConnector.Stub.asInterface 返回 null")
    }

    private fun getApState(wifiSvc: Any): Int {
        // Try IWifiManager.getWifiApEnabledState()
        runCatching {
            val m = wifiSvc.javaClass.methods.firstOrNull {
                it.name == "getWifiApEnabledState" && it.parameterCount == 0
            }
            if (m != null) {
                val res = m.invoke(wifiSvc) as? Int
                if (res != null) return res
            }
        }
        // Fallback: IWifiManager.getSoftApState()
        runCatching {
            val m = wifiSvc.javaClass.methods.firstOrNull {
                it.name == "getSoftApState" && it.parameterCount == 0
            }
            if (m != null) {
                val res = m.invoke(wifiSvc) as? Int
                if (res != null) return res
            }
        }
        // Fallback: WifiManager.getWifiApState()
        return runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val m = wm.javaClass.methods.firstOrNull {
                it.name == "getWifiApState" && it.parameterCount == 0
            }
            (m?.invoke(wm) as? Int) ?: -1
        }.getOrDefault(-1)
    }

    private fun invokeGetSoftApConfig(wifiSvc: Any): Any? {
        val pkg = ShizukuHelper.callerPackage()
        val methods = wifiSvc.javaClass.methods.filter { it.name == "getSoftApConfiguration" }
        val noArg = methods.firstOrNull { it.parameterCount == 0 }
        if (noArg != null) return noArg.invoke(wifiSvc)
        val oneArg = methods.firstOrNull {
            it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        }
        if (oneArg != null) return oneArg.invoke(wifiSvc, pkg)
        error("IWifiManager 上未找到 getSoftApConfiguration 方法")
    }

    private fun invokeSetSoftApConfig(wifiSvc: Any, config: Any): Boolean {
        val pkg = ShizukuHelper.callerPackage()
        val methods = wifiSvc.javaClass.methods.filter { it.name == "setSoftApConfiguration" }
        val twoArg = methods.firstOrNull {
            it.parameterCount == 2 && it.parameterTypes[1] == String::class.java
        }
        if (twoArg != null) {
            val res = twoArg.invoke(wifiSvc, config, pkg)
            return if (res is Boolean) res else true
        }
        val oneArg = methods.firstOrNull { it.parameterCount == 1 }
        if (oneArg != null) {
            val res = oneArg.invoke(wifiSvc, config)
            return if (res is Boolean) res else true
        }
        error("IWifiManager 上未找到 setSoftApConfiguration 方法 (候选: ${methods.joinToString()})")
    }

    private fun buildUpdatedConfig(
        currentConfig: Any,
        targetBand: Int,
        enableAx: Boolean,
        disableBe: Boolean
    ): Any {
        val configClass = Class.forName("android.net.wifi.SoftApConfiguration")
        val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
        val copyCtor = builderClass.getConstructor(configClass)
        val builder = copyCtor.newInstance(currentConfig)

        // Set single target band (auto channel)
        val setBand = builderClass.methods.firstOrNull {
            it.name == "setBand" && it.parameterCount == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
        } ?: error("SoftApConfiguration.Builder 上未找到 setBand(int)")
        setBand.invoke(builder, targetBand)

        // Ensure channels map doesn't retain stale multi-band / incompatible channel entries
        val setChannels = builderClass.methods.firstOrNull {
            it.name == "setChannels" && it.parameterCount == 1 && it.parameterTypes[0] == SparseIntArray::class.java
        }
        if (setChannels != null) {
            val channels = SparseIntArray().apply { put(targetBand, 0) }
            runCatching {
                setChannels.invoke(builder, channels)
            }.onFailure {
                log("setChannels 跳过: ${unwrapCause(it).message}")
            }
        }

        // Toggle 802.11ax (Wi-Fi 6)
        val setAx = builderClass.methods.firstOrNull {
            it.name == "setIeee80211axEnabled" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        } ?: error("SoftApConfiguration.Builder 上未找到 setIeee80211axEnabled(boolean)")
        setAx.invoke(builder, enableAx)

        // Optionally disable 802.11be (Wi-Fi 7) when user asks for non-Wi-Fi 6 on 2.4G
        if (disableBe) {
            val setBe = builderClass.methods.firstOrNull {
                it.name == "setIeee80211beEnabled" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            }
            if (setBe != null) {
                runCatching {
                    setBe.invoke(builder, false)
                    log("已同步调用 setIeee80211beEnabled(false)")
                }.onFailure {
                    log("setIeee80211beEnabled(false) 失败: ${unwrapCause(it).message}")
                }
            }
        }

        val buildMethod = builderClass.getMethod("build")
        return buildMethod.invoke(builder)
            ?: error("SoftApConfiguration.Builder.build() 返回 null")
    }

    private suspend fun startTethering(tetheringSvc: Any, wifiSvc: Any) {
        val pkg = ShizukuHelper.callerPackage()
        val requestParcel = buildWifiTetheringRequestParcel()
        val resultDeferred = CompletableDeferred<Int>()
        val listener = createIntResultListener { code ->
            if (!resultDeferred.isCompleted) resultDeferred.complete(code)
        }

        val methods = tetheringSvc.javaClass.methods.filter { it.name == "startTethering" }
        val fourArg = methods.firstOrNull { it.parameterCount == 4 }
        val threeArg = methods.firstOrNull { it.parameterCount == 3 }
        when {
            fourArg != null -> {
                log("调用 ITetheringConnector.startTethering(4参, pkg=$pkg)")
                fourArg.invoke(tetheringSvc, requestParcel, pkg, null, listener)
            }
            threeArg != null -> {
                log("调用 ITetheringConnector.startTethering(3参, pkg=$pkg)")
                threeArg.invoke(tetheringSvc, requestParcel, pkg, listener)
            }
            else -> error("ITetheringConnector 上未找到 startTethering (候选: ${methods.joinToString()})")
        }

        val code = withTimeoutOrNull(8000) { resultDeferred.await() }
        log("startTethering 回调 resultCode=${code ?: "超时"}")
        if (code != null && code != 0) {
            error("startTethering 返回错误码 $code (${describeTetherError(code)})")
        }

        val reached = waitForApState(wifiSvc, SoftApConstants.WIFI_AP_STATE_ENABLED, timeoutMs = 10000)
        log("等待 ENABLED 结果: $reached (当前=${getApState(wifiSvc)})")
    }

    private suspend fun stopTethering(tetheringSvc: Any, wifiSvc: Any) {
        val pkg = ShizukuHelper.callerPackage()
        val resultDeferred = CompletableDeferred<Int>()
        val listener = createIntResultListener { code ->
            if (!resultDeferred.isCompleted) resultDeferred.complete(code)
        }

        val methods = tetheringSvc.javaClass.methods.filter { it.name == "stopTethering" }
        val fourArg = methods.firstOrNull { it.parameterCount == 4 }
        val threeArg = methods.firstOrNull { it.parameterCount == 3 }
        when {
            fourArg != null -> {
                log("调用 ITetheringConnector.stopTethering(4参, pkg=$pkg)")
                fourArg.invoke(tetheringSvc, SoftApConstants.TETHERING_WIFI, pkg, null, listener)
            }
            threeArg != null -> {
                log("调用 ITetheringConnector.stopTethering(3参, pkg=$pkg)")
                threeArg.invoke(tetheringSvc, SoftApConstants.TETHERING_WIFI, pkg, listener)
            }
            else -> error("ITetheringConnector 上未找到 stopTethering (候选: ${methods.joinToString()})")
        }

        val code = withTimeoutOrNull(6000) { resultDeferred.await() }
        log("stopTethering 回调 resultCode=${code ?: "超时"}")
        if (code != null && code != 0) {
            error("stopTethering 返回错误码 $code (${describeTetherError(code)})")
        }

        val reached = waitForApState(wifiSvc, SoftApConstants.WIFI_AP_STATE_DISABLED, timeoutMs = 8000)
        log("等待 DISABLED 结果: $reached (当前=${getApState(wifiSvc)})")
        // Brief settle delay for vendor Wi-Fi HAL teardown before reconfiguring SoftAP
        delay(400)
    }

    private suspend fun waitForApState(wifiSvc: Any, target: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val state = getApState(wifiSvc)
            if (state == target) return true
            if (target == SoftApConstants.WIFI_AP_STATE_ENABLED &&
                state == SoftApConstants.WIFI_AP_STATE_FAILED
            ) {
                return false
            }
            delay(250)
        }
        return getApState(wifiSvc) == target
    }

    private fun buildWifiTetheringRequestParcel(): Any {
        val builderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
        val ctor = builderClass.getConstructor(Int::class.javaPrimitiveType)
        val builder = ctor.newInstance(SoftApConstants.TETHERING_WIFI)

        // Try hiding carrier provisioning UI if supported
        builderClass.methods.firstOrNull {
            it.name == "setShouldShowEntitlementUi" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }?.let { m ->
            runCatching { m.invoke(builder, false) }
        }

        val request = builderClass.getMethod("build").invoke(builder)
            ?: error("TetheringRequest.Builder.build() 返回 null")
        return request.javaClass.getMethod("getParcel").invoke(request)
            ?: error("TetheringRequest.getParcel() 返回 null")
    }

    private fun createIntResultListener(onResult: (Int) -> Unit): Any {
        val descriptor = "android.net.IIntResultListener"
        val listenerInterface = Class.forName(descriptor)
        val binder = object : Binder() {
            init {
                attachInterface(null, descriptor)
            }

            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == FIRST_CALL_TRANSACTION) {
                    data.enforceInterface(descriptor)
                    val resultCode = data.readInt()
                    onResult(resultCode)
                    if ((flags and FLAG_ONEWAY) == 0) {
                        reply?.writeNoException()
                    }
                    return true
                }
                return super.onTransact(code, data, reply, flags)
            }
        }

        return Proxy.newProxyInstance(
            listenerInterface.classLoader,
            arrayOf(listenerInterface)
        ) { proxy, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "onResult" -> {
                    val code = (args?.firstOrNull() as? Int) ?: -1
                    onResult(code)
                    null
                }
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "IntResultListenerProxy"
                else -> null
            }
        }
    }

    private fun readSnapshot(wifiSvc: Any): HotspotSnapshot {
        val state = getApState(wifiSvc)
        val cfg = runCatching { invokeGetSoftApConfig(wifiSvc) }.getOrNull()
            ?: return HotspotSnapshot(
                apState = state,
                ssid = null,
                passphraseLength = 0,
                passphraseHash = 0,
                securityType = -1,
                bandMask = 0,
                channelsText = "无法读取",
                is80211axEnabled = null,
                is80211beEnabled = null,
                isHiddenSsid = false
            )
        return parseConfigToSnapshot(cfg, state)
    }

    private fun parseConfigToSnapshot(cfg: Any, apState: Int): HotspotSnapshot {
        val ssid = runCatching {
            val wifiSsid = invokeZeroArg(cfg, "getWifiSsid")
            if (wifiSsid != null) {
                val raw = wifiSsid.toString()
                if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                    raw.substring(1, raw.length - 1)
                } else {
                    raw
                }
            } else {
                invokeZeroArg(cfg, "getSsid") as? String
            }
        }.getOrNull()

        val passphrase = runCatching { invokeZeroArg(cfg, "getPassphrase") as? String }.getOrNull()
        val securityType = runCatching { invokeZeroArg(cfg, "getSecurityType") as? Int }.getOrNull() ?: -1
        val hidden = runCatching { invokeZeroArg(cfg, "isHiddenSsid") as? Boolean }.getOrNull() ?: false

        val channelsObj = runCatching { invokeZeroArg(cfg, "getChannels") as? SparseIntArray }.getOrNull()
        val channelsText = if (channelsObj != null && channelsObj.size() > 0) {
            buildString {
                for (i in 0 until channelsObj.size()) {
                    if (i > 0) append(", ")
                    append("band=${channelsObj.keyAt(i)}->ch=${channelsObj.valueAt(i)}")
                }
            }
        } else {
            "空"
        }

        val bandMask = runCatching {
            val b = invokeZeroArg(cfg, "getBand") as? Int
            if (b != null && b != 0) {
                b
            } else {
                var mask = 0
                val bands = invokeZeroArg(cfg, "getBands") as? IntArray
                if (bands != null) {
                    for (item in bands) mask = mask or item
                }
                if (mask == 0 && channelsObj != null) {
                    for (i in 0 until channelsObj.size()) mask = mask or channelsObj.keyAt(i)
                }
                mask
            }
        }.getOrNull() ?: 0

        val ax = runCatching { invokeZeroArg(cfg, "isIeee80211axEnabled") as? Boolean }.getOrNull()
        val be = runCatching { invokeZeroArg(cfg, "isIeee80211beEnabled") as? Boolean }.getOrNull()
        val colorOsWifi6 = readColorOsWifi6State()

        return HotspotSnapshot(
            apState = apState,
            ssid = ssid,
            passphraseLength = passphrase?.length ?: 0,
            passphraseHash = passphrase?.hashCode() ?: 0,
            securityType = securityType,
            bandMask = bandMask,
            channelsText = channelsText,
            is80211axEnabled = ax,
            is80211beEnabled = be,
            isHiddenSsid = hidden,
            colorOsWifi6State = colorOsWifi6
        )
    }

    private fun readColorOsWifi6State(): Int? = runCatching {
        val v = Settings.Global.getString(context.contentResolver, COLOROS_WIFI6_STATE_KEY)
        v?.trim()?.toIntOrNull()
    }.getOrNull()

    private fun readColorOsWifi6Support(): String? = runCatching {
        Settings.Global.getString(context.contentResolver, COLOROS_WIFI6_SUPPORT_KEY)?.trim()
    }.getOrNull()

    private fun writeColorOsWifi6State(value: Int) {
        val res = ShizukuHelper.runShell("settings put global $COLOROS_WIFI6_STATE_KEY $value")
        val after = readColorOsWifi6State()
        log("写入 $COLOROS_WIFI6_STATE_KEY=$value (exit=${res.exitCode}, err=${res.stderr.ifBlank { "无" }}, 回读=$after)")
    }

    suspend fun collectDiagnostics(): String = withContext(Dispatchers.IO) {
        buildString {
            appendLine("=== 设备信息 ===")
            appendLine("型号: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Display: ${Build.DISPLAY}")
            appendLine("Shizuku 状态: ${ShizukuHelper.getStatus(context)} (uid=${ShizukuHelper.shizukuUid()}, pkg=${ShizukuHelper.callerPackage()})")

            val colorOsVer = ShizukuHelper.runShell("getprop ro.build.version.oplusrom").stdout
            if (colorOsVer.isNotBlank()) appendLine("ColorOS: $colorOsVer")

            appendLine()
            appendLine("=== 当前热点快照 ===")
            runCatching { readSnapshot(getWifiService()).toSafeSummary() }
                .onSuccess { appendLine(it) }
                .onFailure { appendLine("读取失败: ${unwrapCause(it)}") }

            appendLine()
            appendLine("=== 方法签名检查 ===")
            runCatching {
                val wifiSvc = getWifiService()
                val methods = wifiSvc.javaClass.methods
                    .filter { it.name.contains("SoftAp", true) || it.name.contains("WifiAp", true) }
                    .sortedBy { it.name }
                methods.forEach { appendLine("IWifiManager.${formatMethod(it)}") }
            }.onFailure { appendLine("IWifiManager 检查失败: ${unwrapCause(it)}") }

            runCatching {
                val tetheringSvc = getTetheringService()
                val methods = tetheringSvc.javaClass.methods
                    .filter { it.name.contains("Tethering", true) }
                    .sortedBy { it.name }
                methods.forEach { appendLine("ITetheringConnector.${formatMethod(it)}") }
            }.onFailure { appendLine("ITetheringConnector 检查失败: ${unwrapCause(it)}") }

            runCatching {
                val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
                val methods = builderClass.methods
                    .filter {
                        it.name.contains("80211", true) ||
                            it.name.contains("Band", true) ||
                            it.name.contains("Channel", true)
                    }
                    .sortedBy { it.name }
                methods.forEach { appendLine("SoftApBuilder.${formatMethod(it)}") }
            }.onFailure { appendLine("SoftApBuilder 检查失败: ${unwrapCause(it)}") }

            appendLine()
            appendLine("=== cmd wifi get-softap-supported-features ===")
            val feat = ShizukuHelper.runShell("cmd wifi get-softap-supported-features")
            appendLine(feat.stdout.ifBlank { feat.stderr.ifBlank { "(无输出)" } })

            appendLine()
            appendLine("=== dumpsys wifi (SoftAp 摘要) ===")
            val dump = ShizukuHelper.runShell(
                "dumpsys wifi | grep -iE 'SoftAp|mWifiApState|80211ax|80211be|ieee80211|ap_band|mBand|mChannels|curState=.*Ap' | head -n 40"
            )
            appendLine(dump.stdout.ifBlank { dump.stderr.ifBlank { "(无匹配)" } })

            appendLine()
            appendLine("=== ColorOS/Android settings 相关键值 ===")
            for (ns in listOf("global", "system", "secure")) {
                val s = ShizukuHelper.runShell(
                    "settings list $ns | grep -iE 'softap|hotspot|tether|wifi_?6|80211|ap_band|wlan_ap' | head -n 30"
                )
                appendLine("[$ns]")
                appendLine(s.stdout.ifBlank { "(无匹配)" })
            }

            appendLine()
            appendLine("=== 最近操作日志 ===")
            appendLine(getLogs().ifBlank { "(暂无日志)" })
        }
    }

    private fun invokeZeroArg(target: Any, name: String): Any? {
        val m = target.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == 0 }
            ?: return null
        return m.invoke(target)
    }

    private fun formatMethod(m: Method): String {
        val params = m.parameterTypes.joinToString(", ") { it.simpleName }
        return "${m.name}($params): ${m.returnType.simpleName}"
    }

    private fun describeTetherError(code: Int): String = when (code) {
        0 -> "NO_ERROR"
        1 -> "UNKNOWN_IFACE"
        2 -> "SERVICE_UNAVAIL"
        3 -> "UNSUPPORTED"
        4 -> "UNAVAIL_IFACE"
        5 -> "INTERNAL_ERROR"
        6 -> "TETHER_IFACE_ERROR"
        7 -> "UNTETHER_IFACE_ERROR"
        8 -> "ENABLE_NAT_ERROR"
        9 -> "DISABLE_NAT_ERROR"
        10 -> "IFACE_CFG_ERROR"
        11 -> "PROVISION_FAILED"
        12 -> "DHCPSERVER_ERROR"
        13 -> "ENTITLEMENT_UNKNOWN"
        14 -> "NO_CHANGE_TETHERING_PERMISSION"
        15 -> "NO_ACCESS_TETHERING_PERMISSION"
        else -> "CODE_$code"
    }

    private fun unwrapCause(t: Throwable): Throwable {
        var cur = t
        while (cur.cause != null &&
            (cur is java.lang.reflect.InvocationTargetException || cur is RuntimeException && cur.message == null)
        ) {
            cur = cur.cause!!
        }
        return cur
    }

    companion object {
        private const val MAX_LOG_LINES = 150
        private const val COLOROS_WIFI6_STATE_KEY = "soft_ap_wifi6_state"
        private const val COLOROS_WIFI6_SUPPORT_KEY = "soft_ap_wifi6_support"
    }
}
