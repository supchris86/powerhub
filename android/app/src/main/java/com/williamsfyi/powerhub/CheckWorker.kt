package com.williamsfyi.powerhub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Every few hours, listens for the jump starter's advertisement (no connection needed) to keep the
 * battery level fresh, sends battery alerts, and the recharge reminder.
 */
class CheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = Store.get(ctx)
        val starter = store.starter.value ?: return Result.success()
        LinkService.ensure(ctx)
        if (Link.get(ctx).live.value == null) {
            var battery: Int? = null
            Ble.scan(ctx, 12_000, lowPower = true) { f ->
                if (f.address == starter.address && f.battery != null) battery = f.battery
            }
            battery?.let {
                store.recordBattery(it)
                Alerts.battery(ctx, it)
            }
        }
        Alerts.maybeRemind(ctx)
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                "check", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CheckWorker>(4, TimeUnit.HOURS).build(),
            )
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        CheckWorker.schedule(ctx)
        LinkService.ensure(ctx)
    }
}
