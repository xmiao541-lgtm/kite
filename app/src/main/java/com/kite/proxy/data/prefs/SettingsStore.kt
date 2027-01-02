package com.kite.proxy.data.prefs

import android.content.Context
import com.kite.proxy.data.crypto.KeystoreCipher
import com.kite.proxy.util.FileLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ProfileMeta(
    val id: String,
    val name: String,
    val urlEnc: String,
    val updatedAt: Long,
    val nodeCount: Int,
    /** subscription-userinfo JSON（流量/到期），不含任何凭据 */
    val userInfo: String? = null,
    /** 是否参与 WorkManager 定时更新 */
    val autoUpdate: Boolean = true,
)

data class Profile(
    val meta: ProfileMeta,
    val sourceUrl: String,
    val content: String,
)

/**
 * 订阅与设置存储（§5.6）：
 *  - 订阅原文加密落在 files/profiles/<id>.enc（Keystore AES-256-GCM）
 *  - 订阅 URL 加密存 SharedPreferences 元数据
 *  - 设置项明文存 SharedPreferences（不含凭据）
 */
object SettingsStore {
    private const val PREF = "kite_settings"
    private const val KEY_LIST = "profile_list"
    private const val KEY_ACTIVE = "active_profile"
    private const val KEY_MODE = "mode"
    private const val KEY_IPV6 = "ipv6"
    private const val KEY_STACK = "tun_stack"
    private const val KEY_TEST_URL = "test_url"
    private const val KEY_AUTO_UPDATE = "auto_update"
    private const val KEY_LAST_CONNECTED = "last_connected"
    private const val KEY_APP_PROXY = "app_proxy_mode"
    private const val KEY_ALLOWED_APPS = "allowed_apps"
    private const val KEY_DENIED_APPS = "denied_apps"
    private const val KEY_THEME = "theme"
    private const val KEY_KEEPALIVE_SHOWN = "keepalive_shown"
    private const val KEY_DNS_MODE = "dns_mode"
    private const val KEY_CUSTOM_DNS = "custom_dns"
    private const val KEY_FAKE_IP = "fake_ip"
    private const val KEY_BOOT_AUTO = "boot_auto_connect"
    private const val KEY_KERNEL = "proxy_kernel"

    @Volatile
    private var ctx: Context? = null

    fun init(context: Context) {
        ctx = context.applicationContext
    }

    private fun prefs() = ctx!!.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun profileDir(): File = File(ctx!!.filesDir, "profiles").apply { mkdirs() }

    fun list(): List<ProfileMeta> {
        val arr = runCatching { JSONArray(prefs().getString(KEY_LIST, "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            ProfileMeta(
                id = o.optString("id"),
                name = o.optString("name"),
                urlEnc = o.optString("urlEnc"),
                updatedAt = o.optLong("updatedAt"),
                nodeCount = o.optInt("nodeCount"),
                userInfo = o.optString("userInfo").takeIf { it.isNotBlank() },
                autoUpdate = o.optBoolean("autoUpdate", true),
            )
        }
    }

    private fun writeList(items: List<ProfileMeta>) {
        val arr = JSONArray()
        for (p in items) {
            val o = JSONObject()
                .put("id", p.id)
                .put("name", p.name)
                .put("urlEnc", p.urlEnc)
                .put("updatedAt", p.updatedAt)
                .put("nodeCount", p.nodeCount)
                .put("autoUpdate", p.autoUpdate)
            if (!p.userInfo.isNullOrBlank()) o.put("userInfo", p.userInfo)
            arr.put(o)
        }
        prefs().edit().putString(KEY_LIST, arr.toString()).apply()
    }

    fun save(
        name: String,
        sourceUrl: String,
        content: String,
        nodeCount: Int,
        userInfo: String? = null,
    ): ProfileMeta {
        val id = UUID.randomUUID().toString()
        val enc = KeystoreCipher.encrypt(content)
        File(profileDir(), "$id.enc").writeText(enc)
        val meta = ProfileMeta(
            id = id,
            name = name.ifBlank { "订阅 ${list().size + 1}" },
            urlEnc = if (sourceUrl.isBlank()) "" else KeystoreCipher.encrypt(sourceUrl),
            updatedAt = System.currentTimeMillis(),
            nodeCount = nodeCount,
            userInfo = userInfo,
        )
        val kept = list().filter { it.id != id }.toMutableList()
        // 同一 URL 视为同一订阅，更新内容而不是重复添加
        if (sourceUrl.isNotBlank()) {
            val existing = kept.firstOrNull { m ->
                m.urlEnc.isNotBlank() && runCatching { KeystoreCipher.decrypt(m.urlEnc) }.getOrDefault("") == sourceUrl
            }
            if (existing != null) {
                File(profileDir(), "${existing.id}.enc").writeText(enc)
                val updated = existing.copy(
                    name = meta.name,
                    updatedAt = meta.updatedAt,
                    nodeCount = nodeCount,
                    userInfo = userInfo ?: existing.userInfo,
                )
                writeList(kept.map { if (it.id == existing.id) updated else it })
                setActiveId(updated.id)
                return updated
            }
        }
        kept.add(0, meta)
        writeList(kept)
        setActiveId(id)
        return meta
    }

    fun load(id: String): Profile? {
        val meta = list().firstOrNull { it.id == id } ?: return null
        val f = File(profileDir(), "$id.enc")
        if (!f.exists()) return null
        val content = runCatching { KeystoreCipher.decrypt(f.readText()) }.getOrElse { t ->
            FileLogger.e("store", "订阅解密失败：${meta.name}", t)
            return null
        }
        val url = meta.urlEnc.let { runCatching { KeystoreCipher.decrypt(it) }.getOrElse { "" } }
        return Profile(meta, url, content)
    }

    fun delete(id: String) {
        runCatching { File(profileDir(), "$id.enc").delete() }
        writeList(list().filter { it.id != id })
        if (activeId() == id) setActiveId(null)
    }

    fun activeId(): String? = prefs().getString(KEY_ACTIVE, null)
    fun setActiveId(id: String?) {
        prefs().edit().apply {
            if (id == null) remove(KEY_ACTIVE) else putString(KEY_ACTIVE, id)
        }.apply()
    }

    var mode: String
        get() = prefs().getString(KEY_MODE, "rule") ?: "rule"
        set(v) { prefs().edit().putString(KEY_MODE, v).apply() }

    var ipv6: Boolean
        get() = prefs().getBoolean(KEY_IPV6, false)
        set(v) { prefs().edit().putBoolean(KEY_IPV6, v).apply() }

    var tunStack: String
        get() = prefs().getString(KEY_STACK, "mixed") ?: "mixed"
        set(v) { prefs().edit().putString(KEY_STACK, v).apply() }

    /** 代理内核：auto（按订阅协议自动选）/ mihomo / singbox */
    var kernel: String
        get() = prefs().getString(KEY_KERNEL, "auto") ?: "auto"
        set(v) { prefs().edit().putString(KEY_KERNEL, v).apply() }

    var testUrl: String
        get() = prefs().getString(KEY_TEST_URL, "https://www.gstatic.com/generate_204")
            ?: "https://www.gstatic.com/generate_204"
        set(v) { prefs().edit().putString(KEY_TEST_URL, v).apply() }

    var autoUpdate: Boolean
        get() = prefs().getBoolean(KEY_AUTO_UPDATE, false)
        set(v) { prefs().edit().putBoolean(KEY_AUTO_UPDATE, v).apply() }

    var lastConnected: Boolean
        get() = prefs().getBoolean(KEY_LAST_CONNECTED, false)
        set(v) { prefs().edit().putBoolean(KEY_LAST_CONNECTED, v).apply() }

    /** 开机自动连接：默认关闭，避免误连；开启后仅在上次为连接态时恢复 */
    var autoConnectOnBoot: Boolean
        get() = prefs().getBoolean(KEY_BOOT_AUTO, false)
        set(v) { prefs().edit().putBoolean(KEY_BOOT_AUTO, v).apply() }

    /** 分应用代理模式：off（全部走 VPN）/ allow（白名单）/ deny（黑名单） */
    var appProxyMode: String
        get() = prefs().getString(KEY_APP_PROXY, "off") ?: "off"
        set(v) { prefs().edit().putString(KEY_APP_PROXY, v).apply() }

    var allowedApps: Set<String>
        get() = readApps(KEY_ALLOWED_APPS)
        set(v) { prefs().edit().putString(KEY_ALLOWED_APPS, JSONArray(v.toList()).toString()).apply() }

    var deniedApps: Set<String>
        get() = readApps(KEY_DENIED_APPS)
        set(v) { prefs().edit().putString(KEY_DENIED_APPS, JSONArray(v.toList()).toString()).apply() }

    private fun readApps(key: String): Set<String> {
        val arr = runCatching { JSONArray(prefs().getString(key, "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optString(it) }.toSet()
    }

    /** 主题：system / light / dark */
    var theme: String
        get() = prefs().getString(KEY_THEME, "system") ?: "system"
        set(v) { prefs().edit().putString(KEY_THEME, v).apply() }

    var keepAliveShown: Boolean
        get() = prefs().getBoolean(KEY_KEEPALIVE_SHOWN, false)
        set(v) { prefs().edit().putBoolean(KEY_KEEPALIVE_SHOWN, v).apply() }

    /** DNS 模式：doh（国内加密 DNS，默认）/ udp（本地明文）/ custom（自定义） */
    var dnsMode: String
        get() = prefs().getString(KEY_DNS_MODE, "doh") ?: "doh"
        set(v) { prefs().edit().putString(KEY_DNS_MODE, v).apply() }

    /** 自定义 DNS 服务器列表（每行一个，支持 IP 或 https:// DoH 地址） */
    var customDns: String
        get() = prefs().getString(KEY_CUSTOM_DNS, "") ?: ""
        set(v) { prefs().edit().putString(KEY_CUSTOM_DNS, v).apply() }

    /** fake-ip 开关：关闭后 DNS 返回真实 IP，规则按 IP 匹配（部分游戏/局域网兼容更好） */
    var fakeIp: Boolean
        get() = prefs().getBoolean(KEY_FAKE_IP, true)
        set(v) { prefs().edit().putBoolean(KEY_FAKE_IP, v).apply() }

    /** 更新已有订阅的内容（定时更新 / 手动更新用，不产生新 id）；返回内容是否有变化 */
    fun updateContent(
        id: String,
        content: String,
        nodeCount: Int,
        userInfo: String? = null,
    ): Boolean {
        val meta = list().firstOrNull { it.id == id } ?: return false
        val f = File(profileDir(), "$id.enc")
        val oldContent = runCatching { if (f.exists()) KeystoreCipher.decrypt(f.readText()) else "" }.getOrDefault("")
        val changed = oldContent != content
        if (changed) f.writeText(KeystoreCipher.encrypt(content))
        else if (meta.nodeCount == nodeCount && meta.userInfo == userInfo) return false
        writeList(list().map {
            if (it.id == id) {
                it.copy(
                    updatedAt = if (changed) System.currentTimeMillis() else it.updatedAt,
                    nodeCount = nodeCount,
                    userInfo = userInfo ?: it.userInfo,
                )
            } else it
        })
        return changed
    }

    /** 编辑已有订阅的链接/名称并替换内容，保留 id、autoUpdate 与当前选中状态 */
    fun updateSourceUrl(
        id: String,
        name: String,
        sourceUrl: String,
        content: String,
        nodeCount: Int,
        userInfo: String? = null,
    ): ProfileMeta? {
        val existing = list().firstOrNull { it.id == id } ?: return null
        File(profileDir(), "$id.enc").writeText(KeystoreCipher.encrypt(content))
        val updated = existing.copy(
            name = name.ifBlank { existing.name },
            urlEnc = KeystoreCipher.encrypt(sourceUrl),
            updatedAt = System.currentTimeMillis(),
            nodeCount = nodeCount,
            userInfo = userInfo ?: existing.userInfo,
        )
        writeList(list().map { if (it.id == id) updated else it })
        return updated
    }

    fun setProfileAutoUpdate(id: String, enabled: Boolean) {
        writeList(list().map { if (it.id == id) it.copy(autoUpdate = enabled) else it })
    }

    /** 备份恢复：以明文原文重新加密入库，保留原 id */
    fun importProfile(
        name: String,
        sourceUrl: String,
        content: String,
        nodeCount: Int,
        userInfo: String? = null,
        updatedAt: Long = System.currentTimeMillis(),
    ): ProfileMeta {
        val id = UUID.randomUUID().toString()
        File(profileDir(), "$id.enc").writeText(KeystoreCipher.encrypt(content))
        val meta = ProfileMeta(
            id = id,
            name = name.ifBlank { "导入订阅" },
            urlEnc = if (sourceUrl.isBlank()) "" else KeystoreCipher.encrypt(sourceUrl),
            updatedAt = updatedAt,
            nodeCount = nodeCount,
            userInfo = userInfo,
        )
        writeList(listOf(meta) + list())
        if (activeId() == null) setActiveId(id)
        return meta
    }

    /** 设置快照（明文，不含凭据），用于 .kitebak 备份 */
    fun settingsSnapshot(): String = JSONObject()
        .put("mode", mode)
        .put("ipv6", ipv6)
        .put("tunStack", tunStack)
        .put("testUrl", testUrl)
        .put("autoUpdate", autoUpdate)
        .put("appProxyMode", appProxyMode)
        .put("allowedApps", JSONArray(allowedApps.toList()))
        .put("deniedApps", JSONArray(deniedApps.toList()))
        .put("theme", theme)
        .put("dnsMode", dnsMode)
        .put("customDns", customDns)
        .put("fakeIp", fakeIp)
        .put("autoConnectOnBoot", autoConnectOnBoot)
        .toString()

    fun applySettingsSnapshot(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        if (o.has("mode")) mode = o.optString("mode", mode)
        if (o.has("ipv6")) ipv6 = o.optBoolean("ipv6", ipv6)
        if (o.has("tunStack")) tunStack = o.optString("tunStack", tunStack)
        if (o.has("testUrl")) testUrl = o.optString("testUrl", testUrl)
        if (o.has("autoUpdate")) autoUpdate = o.optBoolean("autoUpdate", autoUpdate)
        if (o.has("appProxyMode")) appProxyMode = o.optString("appProxyMode", appProxyMode)
        if (o.has("allowedApps")) allowedApps = o.optJSONArray("allowedApps")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it) }.toSet()
        } ?: emptySet()
        if (o.has("deniedApps")) deniedApps = o.optJSONArray("deniedApps")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it) }.toSet()
        } ?: emptySet()
        if (o.has("theme")) theme = o.optString("theme", theme)
        if (o.has("dnsMode")) dnsMode = o.optString("dnsMode", dnsMode)
        if (o.has("customDns")) customDns = o.optString("customDns", customDns)
        if (o.has("fakeIp")) fakeIp = o.optBoolean("fakeIp", fakeIp)
        if (o.has("autoConnectOnBoot")) autoConnectOnBoot = o.optBoolean("autoConnectOnBoot", autoConnectOnBoot)
    }

    /** 当前正在使用的订阅原文；没有则回退到阶段 0 的 probe-source.yaml */
    fun activeContent(fallback: () -> String): String {
        val id = activeId()
        if (id != null) load(id)?.content?.let { return it }
        return fallback()
    }
}
