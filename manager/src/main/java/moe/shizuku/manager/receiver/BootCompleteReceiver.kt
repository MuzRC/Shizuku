package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.ConnectionLogManager

class BootCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        ConnectionLogManager.recordStartTrigger("BOOT", "ACTION_BOOT_COMPLETED received")
        ShizukuReceiverStarter.start(context)
        ShizukuSettings.clearWatchdogPause()
        if(ShizukuSettings.getWatchdog()) WatchdogService.start(context)
    }
}