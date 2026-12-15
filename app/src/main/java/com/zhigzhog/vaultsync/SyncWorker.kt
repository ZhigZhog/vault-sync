package com.zhigzhog.vaultsync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class SyncWorker(ctx: Context, params: WorkerParameters) :
    CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val pat = Secrets.pat(applicationContext)
        val tag = android.os.Build.MODEL ?: "android"
        var anyFail = false
        running++

        try {
        for (v in VaultStore.all(applicationContext).filter { it.enabled }) {
            Logger.log(applicationContext, "[${v.name}] syncing…")
            try {
                val r = GitSync.sync(v, pat, tag) { m ->
                    Logger.log(applicationContext, "[${v.name}] $m")
                }
                VaultStore.updateStatus(applicationContext, v.id, "ok — ${r.summary}")
                Logger.log(applicationContext, "[${v.name}] ${r.summary}")
                if (r.conflicts.isNotEmpty()) {
                    notify(
                        "${v.name}: ${r.conflicts.size} conflict(s)",
                        r.conflicts.joinToString(", ") + " — local copies parked as (conflict …)",
                    )
                }
            } catch (e: Exception) {
                anyFail = true
                // JGit wraps root causes 2-3 deep — dig them out for the log
                val chain = generateSequence<Throwable>(e) { it.cause }
                    .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
                    .let { if (it.contains("not authorized", true))
                        "$it (check PAT — invalid, expired, or missing repo access)" else it }
                android.util.Log.e("vaultsync", "sync failed", e)
                VaultStore.updateStatus(applicationContext, v.id, "error: $chain")
                Logger.log(applicationContext, "[${v.name}] ERROR: $chain")
                notify("${v.name} sync failed", chain.take(200))
            }
        }
        } finally { running-- }
        if (anyFail) Result.retry() else Result.success()
    }

    private fun notify(title: String, text: String) {
        val nm = applicationContext
            .getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Vault sync", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        if (Build.VERSION.SDK_INT < 33 ||
            applicationContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            nm.notify(
                (System.currentTimeMillis() % 100000).toInt(),
                NotificationCompat.Builder(applicationContext, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_popup_sync)
                    .setContentTitle(title).setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setAutoCancel(true).build(),
            )
        }
    }

    companion object {
        private const val CHANNEL = "sync"
        private const val WORK = "vault-sync"

        @Volatile var running = 0; private set

        // Never fire without connectivity — a run during airplane mode or
        // a dead resolver just burns a retry and logs a bogus DNS error.
        private val NET = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(ctx: Context, intervalMin: Int) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(
                intervalMin.toLong().coerceAtLeast(15), TimeUnit.MINUTES,
            ).setConstraints(NET).build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun syncNow(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "$WORK-now", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(NET).build(),
            )
        }
    }
}
