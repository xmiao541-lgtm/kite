package com.kite.proxy

import android.app.Application
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.data.traffic.DailyTrafficStore
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.util.FileLogger
import com.kite.proxy.work.SubscriptionUpdateWorker
import java.io.File

class KiteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FileLogger.init(File(filesDir, "logs"))
        SettingsStore.init(this)
        DailyTrafficStore.init(this)
        KiteStore.start(this)
        SubscriptionUpdateWorker.schedule(this, SettingsStore.autoUpdate)
        FileLogger.i("app", "Kite ${BuildConfig.VERSION_NAME} 启动，订阅 ${SettingsStore.list().size} 个")
    }
}
