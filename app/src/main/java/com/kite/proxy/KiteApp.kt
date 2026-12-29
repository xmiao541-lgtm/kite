package com.kite.proxy

import android.app.Application
import com.kite.proxy.util.FileLogger
import java.io.File

class KiteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FileLogger.init(File(filesDir, "logs"))
        FileLogger.i("app", "Kite 启动（阶段 0 探针）")
    }
}
