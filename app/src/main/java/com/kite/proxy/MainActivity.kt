package com.kite.proxy

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kite.proxy.service.KeepAliveHelper
import com.kite.proxy.service.VpnController
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.TabIcon
import com.kite.proxy.ui.home.HomeScreen
import com.kite.proxy.ui.nodes.NodesScreen
import com.kite.proxy.ui.profiles.ProfilesScreen
import com.kite.proxy.ui.settings.SettingsScreen
import com.kite.proxy.ui.theme.KiteTheme
import com.kite.proxy.util.HuaweiCompat

/** 单 Activity + Compose，底部 4 Tab（§7.1） */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KiteStore.start(applicationContext)
        setContent {
            val uiState by KiteStore.ui.collectAsStateWithLifecycle()
            KiteTheme(theme = uiState.theme) {
                KiteAppContent(
                    onConnect = { connectWithPermission() },
                    onDisconnect = { VpnController.stop(this) },
                )
            }
        }
    }

    private fun connectWithPermission() {
        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            vpnPermissionLauncher.launch(prepare)
        } else {
            VpnController.start(this)
        }
    }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            VpnController.start(this)
        } else {
            com.kite.proxy.util.FileLogger.w("ui", "VPN 授权被拒绝")
        }
    }
}

@Composable
private fun KiteAppContent(
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val labels = listOf("首页", "节点", "订阅", "设置")

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    BackHandler(enabled = tab != 0) { tab = 0 }

    val keepAliveHint = remember {
        if (HuaweiCompat.isHuawei()) KeepAliveHelper.hint(context) else null
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
        bottomBar = {
            Column {
                HorizontalDivider()
                NavigationBar(tonalElevation = 0.dp) {
                    labels.forEachIndexed { index, label ->
                        NavigationBarItem(
                            selected = tab == index,
                            onClick = { tab = index },
                            icon = { TabIcon(index, tab == index) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        when (tab) {
            0 -> HomeScreen(
                onConnect = onConnect,
                onDisconnect = onDisconnect,
                onOpenNodes = { tab = 1 },
                onOpenSettings = { tab = 3 },
                keepAliveHint = keepAliveHint,
            )
            1 -> NodesScreen()
            2 -> ProfilesScreen()
            else -> SettingsScreen()
        }
    }
}
