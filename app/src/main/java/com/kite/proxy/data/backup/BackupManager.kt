package com.kite.proxy.data.backup

import android.content.Context
import android.net.Uri
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 口令加密备份恢复 .kitebak（§5.6 / §5.10）。
 *
 * 文件格式（二进制）：
 *   "KITEBAK1" (8B) | salt (16B) | IV (12B) | AES-256-GCM(UTF-8 JSON + 16B tag)
 * 密钥派生：PBKDF2-HMAC-SHA256，200000 轮，随机盐，256 bit。
 * 明文 JSON：manifest + profiles（订阅原文、URL、userinfo）+ settings（不含凭据的设置项）。
 * 全部通过 SAF 读写，不经过网络。
 */
object BackupManager {
    private const val MAGIC = "KITEBAK1"
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val ITERATIONS = 200_000
    private const val VERSION = 1

    data class BackupProfile(
        val name: String,
        val url: String,
        val content: String,
        val nodeCount: Int,
        val userInfo: String?,
        val updatedAt: Long,
    )

    data class BackupPayload(
        val version: Int,
        val createdAt: Long,
        val profiles: List<BackupProfile>,
        val settings: String,
    )

    /** 纯 JVM：用口令加密明文，返回完整 .kitebak 字节 */
    fun encrypt(plain: ByteArray, password: String): ByteArray {
        require(password.isNotEmpty()) { "请输入备份口令" }
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(TAG_BITS, iv))
        }
        val body = cipher.doFinal(plain)
        val out = ByteArray(MAGIC.length + SALT_LEN + IV_LEN + body.size)
        System.arraycopy(MAGIC.toByteArray(Charsets.US_ASCII), 0, out, 0, MAGIC.length)
        System.arraycopy(salt, 0, out, MAGIC.length, SALT_LEN)
        System.arraycopy(iv, 0, out, MAGIC.length + SALT_LEN, IV_LEN)
        System.arraycopy(body, 0, out, MAGIC.length + SALT_LEN + IV_LEN, body.size)
        return out
    }

    /** 纯 JVM：解密 .kitebak 字节；口令错误或文件损坏会抛异常 */
    fun decrypt(blob: ByteArray, password: String): ByteArray {
        require(password.isNotEmpty()) { "请输入备份口令" }
        val min = MAGIC.length + SALT_LEN + IV_LEN + 16
        require(blob.size >= min) { "不是有效的 Kite 备份文件（文件过短）" }
        val head = String(blob, 0, MAGIC.length, Charsets.US_ASCII)
        require(head == MAGIC) { "不是有效的 Kite 备份文件（标识不匹配）" }
        val salt = blob.copyOfRange(MAGIC.length, MAGIC.length + SALT_LEN)
        val iv = blob.copyOfRange(MAGIC.length + SALT_LEN, MAGIC.length + SALT_LEN + IV_LEN)
        val body = blob.copyOfRange(MAGIC.length + SALT_LEN + IV_LEN, blob.size)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(TAG_BITS, iv))
            }
            cipher.doFinal(body)
        } catch (t: Throwable) {
            throw IllegalArgumentException("备份口令错误或文件已损坏", t)
        }
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    fun buildPayload(): String {
        val profiles = JSONArray()
        for (meta in SettingsStore.list()) {
            val p = SettingsStore.load(meta.id) ?: continue
            val o = JSONObject()
                .put("name", meta.name)
                .put("url", p.sourceUrl)
                .put("content", p.content)
                .put("nodeCount", meta.nodeCount)
                .put("updatedAt", meta.updatedAt)
            if (!meta.userInfo.isNullOrBlank()) o.put("userInfo", meta.userInfo)
            profiles.put(o)
        }
        return JSONObject()
            .put("version", VERSION)
            .put("createdAt", System.currentTimeMillis())
            .put("profiles", profiles)
            .put("settings", SettingsStore.settingsSnapshot())
            .toString()
    }

    fun parsePayload(json: String): BackupPayload {
        val root = JSONObject(json)
        val version = root.optInt("version", 0)
        require(version in 1..VERSION) { "不支持的备份版本：$version" }
        val arr = root.optJSONArray("profiles") ?: JSONArray()
        val list = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val content = o.optString("content")
            if (content.isBlank()) return@mapNotNull null
            BackupProfile(
                name = o.optString("name"),
                url = o.optString("url"),
                content = content,
                nodeCount = o.optInt("nodeCount"),
                userInfo = o.optString("userInfo").takeIf { it.isNotBlank() },
                updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
            )
        }
        return BackupPayload(version, root.optLong("createdAt"), list, root.optString("settings"))
    }

    /** 导出到 SAF Uri；返回备份的订阅数量 */
    suspend fun export(context: Context, uri: Uri, password: String): Int = withContext(Dispatchers.IO) {
        val json = buildPayload()
        val blob = encrypt(json.toByteArray(Charsets.UTF_8), password)
        context.contentResolver.openOutputStream(uri)?.use { it.write(blob) }
            ?: error("无法写入备份文件")
        FileLogger.i("backup", "备份已导出：${parsePayload(json).profiles.size} 个订阅")
        parsePayload(json).profiles.size
    }

    /** 从 SAF Uri 恢复；replace=true 覆盖（含设置），false 合并（按 URL/内容去重） */
    suspend fun import(context: Context, uri: Uri, password: String, replace: Boolean): Int = withContext(Dispatchers.IO) {
        val blob = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("无法读取备份文件")
        val payload = parsePayload(String(decrypt(blob, password), Charsets.UTF_8))
        if (replace) {
            for (meta in SettingsStore.list()) SettingsStore.delete(meta.id)
            SettingsStore.applySettingsSnapshot(payload.settings)
        }
        val existing = SettingsStore.list().mapNotNull { m ->
            SettingsStore.load(m.id)?.let { m to it }
        }
        var imported = 0
        for (p in payload.profiles) {
            val duplicate = existing.any { (m, profile) ->
                (p.url.isNotBlank() && profile.sourceUrl == p.url) ||
                    (p.url.isBlank() && profile.content == p.content && m.name == p.name)
            }
            if (!replace && duplicate) continue
            SettingsStore.importProfile(p.name, p.url, p.content, p.nodeCount, p.userInfo, p.updatedAt)
            imported++
        }
        val active = SettingsStore.activeId()
        if (active != null) {
            SettingsStore.load(active)?.content?.let { content ->
                File(context.filesDir, "probe-source.yaml").writeText(content)
            }
        }
        FileLogger.i("backup", "备份已恢复：导入 $imported 个订阅（${if (replace) "覆盖" else "合并"}）")
        imported
    }
}
