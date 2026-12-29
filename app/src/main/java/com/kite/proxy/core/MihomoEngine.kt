package com.kite.proxy.core

import kitecore.Kitecore

/**
 * gomobile 生成类的薄封装。
 * 如果 AAR 里生成的类名/方法名不同，只改这一个文件。
 * 所有方法都是阻塞调用，必须在 IO 线程执行（Service 里已放在 Dispatchers.IO 协程）。
 */
object MihomoEngine {
    fun start(homeDir: String, configPath: String) {
        Kitecore.start(homeDir, configPath)
    }

    fun stop() {
        try {
            Kitecore.stop()
        } catch (_: Throwable) {
        }
    }

    fun version(): String = try {
        Kitecore.version()
    } catch (_: Throwable) {
        "unknown"
    }
}
