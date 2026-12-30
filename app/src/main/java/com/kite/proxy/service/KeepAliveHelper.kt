package com.kite.proxy.service

import android.content.Context
import android.os.PowerManager
import com.kite.proxy.util.HuaweiCompat

/** 保活引导（§5.8）：电池优化与华为启动管理 */
object KeepAliveHelper {
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun hint(context: Context): String? {
        if (!isIgnoringBatteryOptimizations(context)) {
            return "当前未忽略电池优化，后台可能被系统冻结。"
        }
        return null
    }

    fun requestIgnoreBattery(context: Context) = HuaweiCompat.openBatteryOptimization(context)

    fun openStartupManager(context: Context): Boolean = HuaweiCompat.openStartupManager(context)
}
