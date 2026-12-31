package com.kite.proxy.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.kite.proxy.data.prefs.SettingsStore
import com.kite.proxy.service.VpnController
import com.kite.proxy.service.VpnState
import com.kite.proxy.ui.KiteStore
import com.kite.proxy.util.FileLogger
import java.util.concurrent.TimeUnit

/** 定时订阅更新（§5.10）：每 6 小时拉取并加密入库，内容变化时重载正在使用的连接。 */
class SubscriptionUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            SettingsStore.init(applicationContext)
            KiteStore.start(applicationContext)
            var changed = false
            var failed = false
            for (meta in SettingsStore.list()) {
                if (!meta.autoUpdate || meta.urlEnc.isBlank()) continue
                val result = KiteStore.refreshProfile(meta.id)
                if (result.error != null) {
                    failed = true
                    FileLogger.w("work", "订阅「${meta.name}」更新失败：${result.error}")
                } else if (result.changed) {
                    changed = true
                }
            }
            if (changed && VpnController.state.value is VpnState.Connected) {
                FileLogger.i("work", "订阅内容已变化，重载当前连接")
                VpnController.reload(applicationContext)
            }
            if (failed) Result.retry() else Result.success()
        } catch (t: Throwable) {
            FileLogger.e("work", "定时更新异常", t)
            Result.retry()
        }
    }

    companion object {
        private const val NAME = "kite_subscription_update"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(NAME)
                return
            }
            val req = PeriodicWorkRequestBuilder<SubscriptionUpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
