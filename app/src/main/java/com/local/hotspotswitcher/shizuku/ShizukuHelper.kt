package com.local.hotspotswitcher.shizuku

import android.content.Context
import android.content.pm.PackageManager
import com.local.hotspotswitcher.hotspot.ShizukuStatus
import rikka.shizuku.Shizuku
import java.io.InputStream

object ShizukuHelper {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val REQUEST_CODE_SHIZUKU = 1001

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    } catch (_: Throwable) {
        false
    }

    fun getStatus(context: Context): ShizukuStatus {
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            return if (isInstalled(context)) {
                ShizukuStatus.NOT_RUNNING
            } else {
                ShizukuStatus.NOT_INSTALLED
            }
        }
        if (Shizuku.isPreV11()) {
            return ShizukuStatus.NOT_RUNNING
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (granted) ShizukuStatus.READY else ShizukuStatus.NO_PERMISSION
    }

    fun requestPermission(): Boolean = try {
        if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
            true
        } else {
            false
        }
    } catch (_: Throwable) {
        false
    }

    fun callerPackage(): String {
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(2000)
        return if (uid == 0) "android" else "com.android.shell"
    }

    fun shizukuUid(): Int = runCatching { Shizuku.getUid() }.getOrDefault(-1)

    data class ShellResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String
    )

    /**
     * Shizuku 13.x keeps newProcess private; call it reflectively only for diagnostics.
     */
    fun runShell(command: String): ShellResult {
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val process = method.invoke(
                null,
                arrayOf("sh", "-c", command),
                null,
                null
            ) as Process

            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val outThread = Thread { outBuf.append(readStream(process.inputStream)) }
            val errThread = Thread { errBuf.append(readStream(process.errorStream)) }
            outThread.start()
            errThread.start()
            val code = process.waitFor()
            outThread.join(3000)
            errThread.join(3000)
            ShellResult(code, outBuf.toString().trim(), errBuf.toString().trim())
        } catch (t: Throwable) {
            ShellResult(-1, "", "执行失败: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun readStream(stream: InputStream): String =
        stream.bufferedReader().use { it.readText() }
}
