package com.aistra.hail.shortcut

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import androidx.core.content.IntentCompat
import com.aistra.hail.BuildConfig
import com.aistra.hail.utils.HLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

/** The OS owns this explicit immutable one-shot relay, including the original callback binder. */
class ShortcutPinResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val uri = intent.data ?: return
        val token = uri.authority ?: return
        if (uri.scheme != SCHEME || uri.pathSegments.size != 1 || uri.query != null || uri.fragment != null ||
            runCatching { UUID.fromString(token).toString() }.getOrNull() != token) return
        val completion = goAsync()
        scope.launch {
            try {
                ShortcutPinStaging.accepted(context, token, uri.pathSegments.single())
            } catch (error: Exception) {
                HLog.e(error)
            } finally {
                // Foreground recovery may already have cleaned the journal. Still deliver this
                // request's acknowledgement; the delegated batch callback validates its own ID.
                try {
                    IntentCompat.getParcelableExtra(intent, DELEGATE, IntentSender::class.java)
                        ?.sendIntent(context, 0, null, null, null)
                } catch (error: IntentSender.SendIntentException) {
                    HLog.e(error)
                } finally {
                    completion.finish()
                }
            }
        }
    }

    companion object {
        internal const val ACTION = "${BuildConfig.APPLICATION_ID}.shortcut.ICON_PINNED"
        internal const val SCHEME = "hail-shortcut-icon-result"
        internal const val DELEGATE = "original_callback"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
