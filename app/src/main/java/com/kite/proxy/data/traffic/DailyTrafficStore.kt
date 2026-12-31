package com.kite.proxy.data.traffic

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 每日流量累计（§5.7）：由 KiteStore 的轮询每秒采样 /traffic 瞬时速率，
 * 按真实经过时间换算成字节并累加到当天；每 10 秒落盘一次，进程被杀最多丢 10 秒。
 * 只存字节数，不含任何订阅或网络内容。
 */
object DailyTrafficStore {
    private const val PREF = "kite_traffic"
    private const val KEY_DAYS = "days"
    private const val KEEP_DAYS = 90
    private const val FLUSH_MS = 10_000L

    @Volatile
    private var ctx: Context? = null
    private var days = LinkedHashMap<String, LongArray>() // date -> [up, down]
    private var lastSampleMs = 0L
    private var lastFlushMs = 0L
    private val lock = Any()

    fun init(context: Context) {
        ctx = context.applicationContext
        synchronized(lock) { load() }
    }

    private fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun load() {
        val c = ctx ?: return
        val raw = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_DAYS, "{}") ?: "{}"
        days = LinkedHashMap()
        runCatching {
            val jo = JSONObject(raw)
            val keys = jo.keys().asSequence().toList().sorted()
            keys.takeLast(KEEP_DAYS).forEach { k ->
                val arr = jo.optJSONArray(k) ?: return@forEach
                days[k] = longArrayOf(arr.optLong(0), arr.optLong(1))
            }
        }
    }

    private fun flush() {
        val c = ctx ?: return
        val jo = JSONObject()
        for ((k, v) in days) jo.put(k, org.json.JSONArray(longArrayOf(v[0], v[1]).toList()))
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_DAYS, jo.toString()).apply()
        lastFlushMs = System.currentTimeMillis()
    }

    /** 采样瞬时速率（字节/秒），返回今日累计 (up, down)。 */
    fun sample(upRate: Long, downRate: Long): Pair<Long, Long> = synchronized(lock) {
        val now = System.currentTimeMillis()
        if (lastSampleMs != 0L) {
            val elapsedSec = ((now - lastSampleMs).coerceIn(0, 10_000)) / 1000.0
            if (elapsedSec > 0 && (upRate > 0 || downRate > 0)) {
                val key = todayKey()
                val cur = days[key] ?: longArrayOf(0, 0)
                cur[0] += (upRate * elapsedSec).toLong()
                cur[1] += (downRate * elapsedSec).toLong()
                days[key] = cur
                if (days.size > KEEP_DAYS) {
                    val oldest = days.keys.firstOrNull()
                    if (oldest != null && oldest != key) days.remove(oldest)
                }
            }
        }
        lastSampleMs = now
        if (now - lastFlushMs >= FLUSH_MS) flush()
        today()
    }

    /** 标记断开：重置采样间隔并立即落盘。 */
    fun flushOnDisconnect() = synchronized(lock) {
        lastSampleMs = 0L
        flush()
    }

    fun today(): Pair<Long, Long> = synchronized(lock) {
        val v = days[todayKey()] ?: longArrayOf(0, 0)
        v[0] to v[1]
    }

    /** 最近 n 天 (date, up, down)，由旧到新。 */
    fun recent(n: Int): List<Triple<String, Long, Long>> = synchronized(lock) {
        days.keys.sorted().takeLast(n).map { k ->
            val v = days[k] ?: longArrayOf(0, 0)
            Triple(k, v[0], v[1])
        }
    }
}
