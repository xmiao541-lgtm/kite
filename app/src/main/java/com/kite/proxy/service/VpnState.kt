package com.kite.proxy.service

/** VPN 连接状态，UI 只观察它。 */
sealed interface VpnState {
    data object Disconnected : VpnState
    data object Connecting : VpnState
    data class Connected(val version: String, val port: Int, val kernel: String = "mihomo") : VpnState
    data class Error(val message: String) : VpnState
}

/**
 * 以 mihomo 本地控制面为权威校正状态。
 *
 * 进程重启 / 服务被系统复用（START_STICKY）时，内存中的 VpnController 会回到初值 Disconnected，
 * 而 Go 内核与 TUN 仍在前台服务里正常运行，导致「国外网站能访问，但界面显示未连接」。
 * 只要 /version 返回 200，就必须显示已连接；已连接时则容忍单次探测抖动，避免 UI 闪烁。
 */
fun reconciledVpnState(current: VpnState, coreVersion: String?, port: Int, kernel: String = "mihomo"): VpnState =
    when {
        current is VpnState.Connected -> current
        coreVersion != null -> VpnState.Connected(coreVersion, port, kernel)
        else -> current
    }
