package com.zhigzhog.vaultsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val interval = VaultStore.all(ctx).filter { it.enabled }
            .minOfOrNull { it.intervalMin } ?: return
        SyncWorker.schedule(ctx, interval)
    }
}
