package com.forgemind.app.accessibility

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * After an APK update: waits for the already-authorized accessibility service without toggling its
 * entry, and restarts the edge buttons if they were on.
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val appCtx = context.applicationContext
        // The update killed the edge buttons too; bring them back if they were on.
        com.forgemind.app.edge.EdgeWorkspaceService.restoreAfterUpdate(appCtx)
        ForgeAccessibilityService.registerAppContext(appCtx)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                ForgeAccessibilityService.ensureConnectedOrSelfHeal(appCtx)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}
