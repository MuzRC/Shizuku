package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import moe.shizuku.manager.shell.ShellBinderRequestHandler
import moe.shizuku.manager.utils.ConnectionLogManager

class BinderRequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "rikka.shizuku.intent.action.REQUEST_BINDER") return
        ConnectionLogManager.logStatus(
            "BINDER_REQ",
            "BINDER_RECEIVER",
            "REQUEST_BINDER ; extras=${ConnectionLogManager.formatIntentExtras(intent)}"
        )
        ShellBinderRequestHandler.handleRequest(context, intent)
    }
}
