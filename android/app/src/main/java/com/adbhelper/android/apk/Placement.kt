package com.adbhelper.android.apk

import android.util.Base64
import com.adbhelper.android.adb.AdbDevice
import com.adbhelper.android.adb.AdbException
import org.json.JSONObject
import java.io.File

/** 小鹏安装位置设置（X-Pad=8 / 桌面=0）。用 app_process 运行 placement.dex。 */
object Placement {
    private const val REMOTE_DEX = "/data/local/tmp/adbhelper-placement.dex"
    private const val CLASS_NAME = "PlacementPolicy"

    /** 设置位置：snapshot → apply。返回 JSON 快照供 finish 用。 */
    suspend fun apply(device: AdbDevice, pkg: String, appType: Int): JSONObject {
        stage(device)
        // snapshot 输出裸 JSON
        val snapOut = device.shell(classpathCommand("snapshot", pkg, appType), 30)
        val snap = snapOut.lines().reversed().firstOrNull { it.contains("\"prepared\"") }
            ?: throw AdbException("读取位置快照失败：$snapOut")
        val json = try { JSONObject(snap) } catch (_: Exception) { throw AdbException("位置快照格式无效：$snap") }
        val original = json.optString("original", "")
        val prepared = json.optString("prepared", "")
        val applyOut = device.shell(
            classpathCommand("apply", pkg, appType) + " " + q(original) + " " + q(prepared), 30
        )
        if (!applyOut.contains("PLACEMENT_APPLIED")) {
            throw AdbException("设置安装位置失败：$applyOut")
        }
        return json
    }

    /** 安装后收尾：finish + verify。 */
    suspend fun finish(device: AdbDevice, snapshot: JSONObject, pkg: String, appType: Int): String {
        val original = snapshot.optString("original", "")
        val prepared = snapshot.optString("prepared", "")
        val out = device.shell(
            classpathCommand("finish", pkg, appType) + " " + q(original) + " " + q(prepared), 30
        )
        if (!out.contains("PLACEMENT_RETAINED_INSTALLED") &&
            !out.contains("PLACEMENT_RESTORED") &&
            !out.contains("PLACEMENT_NEUTRALIZED_RECORD_REMAINS")) {
            throw AdbException("位置收尾失败：$out")
        }
        if (out.contains("PLACEMENT_RETAINED_INSTALLED")) {
            val verify = device.shell(classpathCommand("verify", pkg, appType), 30)
            return if (verify.contains("PLACEMENT_VERIFIED")) {
                "已安装到${if (appType == 0) "桌面" else "X-Pad"}"
            } else "安装完成（位置核验：$verify）"
        }
        return "应用未安装到目标空间，位置已恢复"
    }

    private suspend fun stage(device: AdbDevice) {
        val dex = Base64.decode(PlacementDex.PLACEMENT, Base64.DEFAULT)
        val remote = "/data/local/tmp/adbhelper-placement.dex"
        // 通过 shell 写入（pushFile 需要本地临时文件）
        val tmp = File.createTempFile("placement", ".dex")
        tmp.writeBytes(dex)
        try {
            device.pushFile(tmp.absolutePath, remote)
            device.shell("chmod 644 $remote")
        } finally {
            tmp.delete()
        }
    }

    private fun classpathCommand(action: String, pkg: String, appType: Int): String {
        return "CLASSPATH=$REMOTE_DEX /system/bin/app_process /system/bin $CLASS_NAME $action ${q(pkg)} $appType"
    }

    private fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
