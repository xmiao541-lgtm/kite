package com.kite.proxy.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kite.proxy.core.ConfigBuilder
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.ui.components.KiteButton
import com.kite.proxy.ui.components.KiteCard
import com.kite.proxy.ui.components.KiteCardDivider
import com.kite.proxy.ui.components.KiteListItem
import com.kite.proxy.ui.components.KiteSubPageHeader
import com.kite.proxy.ui.components.KiteTextField
import com.kite.proxy.ui.components.SegmentedBar
import com.kite.proxy.ui.theme.KiteIcons

/** 网络与 TUN 子页：DNS / TUN 栈 / IPv6 / fake-ip / 测速地址 / 断开活动连接 */
@Composable
fun NetworkSettingsScreen(onBack: () -> Unit) {
    var ipv6 by remember { mutableStateOf(SettingsStore.ipv6) }
    var stack by remember { mutableStateOf(SettingsStore.tunStack) }
    var testUrl by remember { mutableStateOf(SettingsStore.testUrl) }
    var dnsMode by remember { mutableStateOf(SettingsStore.dnsMode) }
    var customDns by remember { mutableStateOf(SettingsStore.customDns) }
    var fakeIp by remember { mutableStateOf(SettingsStore.fakeIp) }
    var status by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        KiteSubPageHeader("网络与 TUN", onBack)
        status?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }

        // DNS 解析
        KiteCard(padding = 0.dp) {
            Column(Modifier.padding(16.dp)) {
                Text("DNS 解析", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    "加密 DoH 可防 DNS 污染；若某网络下 DoH 不通可切本地 UDP 或自定义。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                SegmentedBar(
                    items = listOf("doh" to "加密 DoH", "udp" to "本地 UDP", "custom" to "自定义"),
                    selected = dnsMode,
                    onSelect = {
                        dnsMode = it
                        SettingsStore.dnsMode = it
                        status = "DNS 模式已切换，重新连接后生效"
                    },
                )
                if (dnsMode == "custom") {
                    Spacer(Modifier.height(12.dp))
                    KiteTextField(
                        value = customDns,
                        onValueChange = { customDns = it },
                        placeholder = "每行一个：IP 或 https:// DoH 地址",
                        singleLine = false,
                        minLines = 3,
                        maxLines = 5,
                    )
                    Spacer(Modifier.height(8.dp))
                    val preview = ConfigBuilder.resolveDns("custom", customDns).first
                    Text(
                        "当前生效：${preview.joinToString("、")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    KiteButton(
                        text = "保存自定义 DNS",
                        onClick = {
                            SettingsStore.customDns = customDns
                            status = "自定义 DNS 已保存"
                        },
                        secondary = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            KiteCardDivider(inset = 16.dp)
            KiteListItem(
                title = "fake-ip 模式",
                subtitle = "开启按域名分流（推荐）；关闭后 DNS 返回真实 IP，兼容部分游戏与局域网",
                icon = KiteIcons.Bolt,
                trailing = { Switch(checked = fakeIp, onCheckedChange = null) },
                showChevron = false,
                onClick = {
                    fakeIp = !fakeIp
                    SettingsStore.fakeIp = fakeIp
                    status = "fake-ip 已${if (fakeIp) "开启" else "关闭"}，重新连接后生效"
                },
            )
        }

        // TUN 栈 + IPv6
        KiteCard(padding = 0.dp) {
            Column(Modifier.padding(16.dp)) {
                Text("TUN 栈", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(
                    "mixed 为架构默认；若数据面异常可切 gvisor / system 实测。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                SegmentedBar(
                    items = listOf("mixed" to "mixed", "gvisor" to "gvisor", "system" to "system"),
                    selected = stack,
                    onSelect = {
                        stack = it
                        SettingsStore.tunStack = it
                        status = "已切换 TUN 栈为 $it，重新连接后生效"
                    },
                )
            }
            KiteCardDivider(inset = 16.dp)
            KiteListItem(
                title = "IPv6",
                subtitle = "开启后同时接管 IPv6 路由；部分网络异常时可关闭",
                icon = KiteIcons.Globe,
                trailing = { Switch(checked = ipv6, onCheckedChange = null) },
                showChevron = false,
                onClick = {
                    ipv6 = !ipv6
                    SettingsStore.ipv6 = ipv6
                    status = "已保存，重新连接后生效"
                },
            )
        }

        // 测速地址
        KiteCard(padding = 16.dp) {
            Text("健康检查 / 测速 URL", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                "连接测试与节点延迟测速使用的地址，默认 gstatic generate_204。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            KiteTextField(
                value = testUrl,
                onValueChange = { testUrl = it },
                placeholder = "https://www.gstatic.com/generate_204",
            )
            Spacer(Modifier.height(10.dp))
            KiteButton(
                text = "保存测速地址",
                onClick = {
                    SettingsStore.testUrl = testUrl.ifBlank { "https://www.gstatic.com/generate_204" }
                    testUrl = SettingsStore.testUrl
                    status = "测速地址已保存"
                },
                secondary = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        KiteButton(
            text = "断开全部活动连接",
            icon = KiteIcons.Close,
            onClick = {
                KiteStore.closeConnections()
                status = "已请求断开全部活动连接"
            },
            secondary = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
    }
}
