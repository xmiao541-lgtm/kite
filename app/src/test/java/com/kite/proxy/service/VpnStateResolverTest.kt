package com.kite.proxy.service

import org.junit.Assert.assertEquals
import org.junit.Test

class VpnStateResolverTest {

    @Test
    fun controlPlaneAlive_restoresConnectedFromDisconnected() {
        val result = reconciledVpnState(VpnState.Disconnected, "v1.19.32", 9090)
        assertEquals(VpnState.Connected("v1.19.32", 9090), result)
    }

    @Test
    fun controlPlaneAlive_restoresConnectedFromError() {
        val result = reconciledVpnState(VpnState.Error("连接失败"), "v1.19.32", 9090)
        assertEquals(VpnState.Connected("v1.19.32", 9090), result)
    }

    @Test
    fun connected_toleratesTransientProbeFailure() {
        val current = VpnState.Connected("v1.19.32", 9090)
        assertEquals(current, reconciledVpnState(current, null, 9090))
    }

    @Test
    fun controlPlaneDown_remainsDisconnected() {
        assertEquals(VpnState.Disconnected, reconciledVpnState(VpnState.Disconnected, null, 0))
    }
}
