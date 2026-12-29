package com.kite.proxy.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 同时写内存（给 UI 实时看）和文件（华为 ROM 上 logcat 不可见，靠文件排查）。
 */
object FileLogger {
    private const val MAX_LINES = 200

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Volatile
    private var logFile: File? = null
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun init(dir: File) {
        synchronized(lock) {
            try {
                if (!dir.exists()) dir.mkdirs()
                logFile = File(dir, "kite.log")
            } catch (_: Throwable) {
                logFile = null
            }
        }
    }

    fun i(tag: String, msg: String) = append("I", tag, msg)

    fun w(tag: String, msg: String) = append("W", tag, msg)

    fun e(tag: String, msg: String, t: Throwable? = null) =
        append("E", tag, msg + (t?.let { "\n${it.stackTraceToString()}" } ?: ""))

    private fun append(level: String, tag: String, msg: String) {
        val ts = synchronized(lock) { timeFormat.format(Date()) }
        val line = "$ts $level/$tag: $msg"
        _lines.update { (it + line).takeLast(MAX_LINES) }
        synchronized(lock) {
            try {
                logFile?.appendText(line + "\n")
            } catch (_: Throwable) {
                // 写文件失败不能影响主流程
            }
        }
    }
}
