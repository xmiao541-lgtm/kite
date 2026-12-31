package com.kite.proxy.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.util.FileLogger

/** 开机恢复（§5.8）：默认不自动连接，仅在用户显式开启「开机自动连接」且上次为连接态时恢复。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        runCatching {
            SettingsStore.init(context.applicationContext)
            if (SettingsStore.autoConnectOnBoot && SettingsStore.lastConnected) {
                FileLogger.i("boot", "开机恢复上次连接状态")
                VpnController.start(context.applicationContext)
            }
        }.onFailure { FileLogger.w("boot", "开机恢复失败：${it.message}") }
    }
}
