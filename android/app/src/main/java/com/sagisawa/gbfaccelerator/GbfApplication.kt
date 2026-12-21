package com.sagisawa.gbfaccelerator

import android.app.Application
import com.github.kr328.clash.common.Global
import com.sagisawa.gbfaccelerator.proxy.SubscriptionUpdateWorker

class GbfApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Global.init(this)
        SubscriptionUpdateWorker.schedule(this)
    }
}
