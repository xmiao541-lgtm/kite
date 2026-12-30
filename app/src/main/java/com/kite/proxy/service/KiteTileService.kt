package com.kite.proxy.service

import android.annotation.SuppressLint
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.kite.proxy.util.FileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** 下拉快捷开关（§5.9）：点击连接/断开，锁屏时用 unlockAndRun */
class KiteTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var stateJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        stateJob = scope.launch {
            VpnController.state.collect { syncTile() }
        }
    }

    override fun onDestroy() {
        stateJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun syncTile() {
        val tile = qsTile ?: return
        val connected = VpnController.state.value is VpnState.Connected
        tile.state = if (connected) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Kite"
        tile.contentDescription = if (connected) "Kite 已连接，点击断开" else "Kite 未连接，点击连接"
        tile.updateTile()
    }

    @SuppressLint("WrongConstant")
    override fun onClick() {
        super.onClick()
        val action = Runnable {
            try {
                if (VpnController.state.value is VpnState.Connected) {
                    VpnController.stop(this)
                } else if (VpnService.prepare(this) == null) {
                    VpnController.start(this)
                } else {
                    FileLogger.w("tile", "尚未获得 VPN 授权，请先打开 Kite 授权")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startActivityAndCollapse(
                            Intent(this, com.kite.proxy.MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            } catch (t: Throwable) {
                FileLogger.e("tile", "快捷开关操作失败", t)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            unlockAndRun(action)
        } else {
            action.run()
        }
    }
}
