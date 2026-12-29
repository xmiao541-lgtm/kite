package com.kite.proxy.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 连接状态机 + 服务入口。
 * 阶段 0 只做最小实现：状态由 KiteVpnService 更新，Activity 观察并展示。
 */
object VpnController {
    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    val state: StateFlow<VpnState> = _state.asStateFlow()

    internal fun update(newState: VpnState) {
        _state.value = newState
    }

    fun start(context: Context) {
        val intent = Intent(context, KiteVpnService::class.java).setAction(KiteVpnService.ACTION_START)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
        val intent = Intent(context, KiteVpnService::class.java).setAction(KiteVpnService.ACTION_STOP)
        context.startService(intent)
    }
}
