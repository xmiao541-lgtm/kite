package com.kite.proxy.core

import kitecore.Kitecore
import kitecore.SocketProtector

/**
 * gomobile 生成类的薄封装。
 * 所有方法都是阻塞调用，必须在 IO 线程执行（Service 里已放在 Dispatchers.IO 协程）。
 */
object MihomoEngine {
    // gomobile 生成的 go.Seq <clinit> 会自动 System.loadLibrary("gojni") 并执行原生
    // init()（Java_go_Seq_init）完成 JNI 胶水缓存初始化；合并绑定后全 app 只有一个
    // .so，无需手动加载。

    /** 业务侧只需给 lambda，不直接依赖 gomobile 生成的接口类型。 */
    fun interface Protector {
        fun protect(fd: Int): Boolean
    }

    fun start(homeDir: String, configPath: String, protector: Protector) {
        Kitecore.start(homeDir, configPath, object : SocketProtector {
            override fun protect(fd: Int): Boolean = protector.protect(fd)
        })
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

    fun protectStats(): String = try {
        Kitecore.protectStats()
    } catch (_: Throwable) {
        "protect stats unavailable"
    }
}
