package com.kite.proxy.service

/** VPN 连接状态，UI 只观察它。 */
sealed interface VpnState {
    data object Disconnected : VpnState
    data object Connecting : VpnState
    data class Connected(val version: String, val port: Int) : VpnState
    data class Error(val message: String) : VpnState
}
