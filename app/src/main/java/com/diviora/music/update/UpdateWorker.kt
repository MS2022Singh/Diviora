package com.diviora.music.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.diviora.music.DivioraApp
import com.diviora.music.scheduler.RoutineNotifications
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Checks for a new app version every few hours. With automatic updates on (the default) it downloads the update and
 * installs it while the app is not in use; otherwise it only notifies the user.
 */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as DivioraApp).container
        if (c.settings.settings.first().autoUpdate) { c.updater.autoUpdate(); return Result.success() }
        val info = c.updater.check() ?: return Result.success()
        RoutineNotifications.showOpenRoute(applicationContext, "DIVIORA Music ${info.versionName} is available", "Tap to update", "update")
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "app-update-check", ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
            )
        }
    }
}
