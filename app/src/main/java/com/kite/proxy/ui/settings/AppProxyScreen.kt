package com.kite.proxy.ui.settings

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.KiteCardDivider
import com.kite.proxy.ui.components.KiteEmptyState
import com.kite.proxy.ui.components.KiteSubPageHeader
import com.kite.proxy.ui.components.KiteTextField
import com.kite.proxy.ui.components.SegmentedBar
import com.kite.proxy.ui.theme.KiteIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class InstalledApp(val label: String, val pkg: String)

/** 分应用代理子页：代理范围 + 应用勾选列表 */
@Composable
fun AppProxyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(SettingsStore.appProxyMode) }
    var allowSet by remember { mutableStateOf(SettingsStore.allowedApps) }
    var denySet by remember { mutableStateOf(SettingsStore.deniedApps) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (apps.isEmpty()) {
            apps = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    .filter { it.packageName != context.packageName }
                    .filter {
                        it.flags and ApplicationInfo.FLAG_SYSTEM == 0 ||
                            pm.checkPermission(Manifest.permission.INTERNET, it.packageName) == PackageManager.PERMISSION_GRANTED
                    }
                    .map { app ->
                        InstalledApp(
                            label = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(app.packageName),
                            pkg = app.packageName,
                        )
                    }
                    .sortedBy { it.label }
                    .take(300)
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        KiteSubPageHeader("分应用代理", onBack)
        status?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }

        KiteCard(padding = 16.dp) {
            Text("代理范围", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                "选择哪些应用走代理；未选中的应用直接连接。修改后重新连接生效。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            SegmentedBar(
                items = listOf("off" to "全部", "allow" to "白名单", "deny" to "黑名单"),
                selected = mode,
                onSelect = {
                    mode = it
                    SettingsStore.appProxyMode = it
                    status = "分应用模式已保存，重新连接后生效"
                },
            )
        }

        if (mode == "off") {
            Text(
                "当前全部应用都走代理。如需只让部分应用走代理（或排除部分应用），请选择白名单 / 黑名单。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
        if (mode != "off") {
            val selected = if (mode == "allow") allowSet else denySet
            val filtered = apps.filter {
                query.isBlank() || it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
            }
            KiteTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索应用",
                leadingIcon = KiteIcons.Search,
            )
            Text(
                "已选 ${selected.size} 个应用",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            KiteCard(padding = 0.dp) {
                if (filtered.isEmpty()) {
                    KiteEmptyState(
                        title = "没有匹配的应用",
                        icon = KiteIcons.Search,
                        body = "试试其他关键字，或清空搜索框。",
                    )
                } else {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        filtered.forEachIndexed { idx, app ->
                            if (idx > 0) KiteCardDivider(inset = 16.dp)
                            val checked = app.pkg in selected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val next = selected.toMutableSet()
                                        if (checked) next.remove(app.pkg) else next.add(app.pkg)
                                        if (mode == "allow") {
                                            allowSet = next
                                            SettingsStore.allowedApps = next
                                        } else {
                                            denySet = next
                                            SettingsStore.deniedApps = next
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null)
                                Spacer(Modifier.width(6.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        app.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        app.pkg,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}
