package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.utils.ConnectionLogManager
import moe.shizuku.manager.worker.AdbStartWorker

class NotifAttemptReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ConnectionLogManager.recordStartTrigger("NOTIF_ATTEMPT", "User tapped Attempt Now in notification")
        AdbStartWorker.enqueue(context)
    }
}
