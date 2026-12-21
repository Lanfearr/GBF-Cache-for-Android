package com.sagisawa.gbfaccelerator.proxy

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.sagisawa.gbfaccelerator.core.CoreManager
import java.util.concurrent.TimeUnit

class SubscriptionUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        return try {
            val result = SubscriptionUpdater.updateActiveIfDue(applicationContext)
            if (result != null) {
                CoreManager.logSystem(
                    if (result.success) "[+] 订阅自动更新: ${result.message}"
                    else "[-] 订阅自动更新失败: ${result.message}"
                )
            }
            Result.success()
        } catch (e: Throwable) {
            CoreManager.logSystem("[-] 订阅自动更新异常: ${e.javaClass.simpleName}")
            Result.success()
        }
    }

    companion object {
        private const val WORK_NAME = "gbf_subscription_auto_update"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<SubscriptionUpdateWorker>(
                15, TimeUnit.MINUTES
            ).setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
