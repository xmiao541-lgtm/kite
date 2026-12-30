package com.kite.proxy.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** 华为 HarmonyOS 适配（§5.8）：机型判断与启动管理页跳转 */
object HuaweiCompat {
    fun isHuawei(): Boolean =
        Build.MANUFACTURER.contains("HUAWEI", ignoreCase = true) ||
            Build.MANUFACTURER.contains("HONOR", ignoreCase = true) ||
            Build.BRAND.contains("HUAWEI", ignoreCase = true) ||
            Build.MODEL.contains("HUAWEI", ignoreCase = true)

    /** 尝试打开华为「应用启动管理」，失败兜底跳应用详情页 */
    fun openStartupManager(context: Context): Boolean {
        val candidates = listOf(
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupAppListActivity",
        )
        for ((pkg, cls) in candidates) {
            try {
                val i = Intent().setClassName(pkg, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                return true
            } catch (_: Throwable) {
            }
        }
        return try {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openBatteryOptimization(context: Context) {
        runCatching {
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        }
    }
}
