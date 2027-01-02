package com.kite.proxy.util

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.kite.proxy.ui.KiteStore

/**
 * 前后台桥：统计处于 started 状态的 Activity 数量，驱动 KiteStore 前后台降频（§电量优化）。
 * 在 MainActivity.onCreate 里 attach 一次即可（重复 attach 幂等）。
 */
object MainActivityLifecycleBridge {
    private var attached = false

    fun attach(activity: Activity) {
        if (attached) return
        attached = true
        activity.application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = if ((activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(
                    androidx.lifecycle.Lifecycle.State.STARTED
                ) == true
            ) 1 else 0

            init {
                if (started == 1) KiteStore.setForeground(true)
            }
            override fun onActivityStarted(a: Activity) {
                started++
                if (started == 1) com.kite.proxy.ui.KiteStore.setForeground(true)
            }

            override fun onActivityStopped(a: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) com.kite.proxy.ui.KiteStore.setForeground(false)
            }

            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }
}
