package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.utils.ConnectionLogManager

class ManualStartReceiver : AuthenticatedReceiver() {
    override fun onAuthenticated(context: Context, intent: Intent) {
        val applicationId = BuildConfig.APPLICATION_ID
        if (intent.action != "${applicationId}.START") return

        val caller = intent.getStringExtra("source")?.takeIf { it.isNotBlank() } ?: "EXTERNAL_INTENT"
        ConnectionLogManager.recordStartTrigger(caller, "Received ${intent.action} ; extras=${ConnectionLogManager.formatIntentExtras(intent)}")
        ShizukuReceiverStarter.start(context)
    }
}