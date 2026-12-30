package com.kite.proxy.util

import java.util.Locale

/** 字节 / 速率 / 时长 / 延迟格式化（§4 util/Formatters.kt） */
object Formatters {
    fun bytes(n: Long): String {
        if (n <= 0) return "0 B"
        val v = n.toDouble()
        return when {
            v >= 1024.0 * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", v / (1024.0 * 1024 * 1024))
            v >= 1024.0 * 1024 -> String.format(Locale.US, "%.1f MB", v / (1024.0 * 1024))
            v >= 1024 -> String.format(Locale.US, "%.1f KB", v / 1024.0)
            else -> "$n B"
        }
    }

    fun rate(bytesPerSec: Double): String = bytes(bytesPerSec.toLong()) + "/s"

    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%02d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    fun delay(ms: Int): String = if (ms > 0) "${ms} ms" else "—"
}
