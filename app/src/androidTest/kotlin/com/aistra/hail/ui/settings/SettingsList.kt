package com.aistra.hail.ui.settings

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice

/** The section chips and the preferences both expose scrollable nodes. The older
 * release under upgrade test only exposes the preferences. Re-query after each
 * gesture because Compose replaces nodes as lazy rows enter and leave the screen.
 */
internal fun UiDevice.scrollSettingsDown(packageName: String, timeoutMs: Long): Boolean {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    do {
        val bounds = findObjects(By.pkg(packageName).scrollable(true)).mapNotNull { node ->
            try {
                node.visibleBounds.takeUnless { it.isEmpty }
            } catch (_: StaleObjectException) {
                null
            }
        }.maxByOrNull { it.height() }
        if (bounds != null) {
            val scrolled = swipe(bounds.centerX(), bounds.top + bounds.height() * 3 / 4,
                bounds.centerX(), bounds.top + bounds.height() / 4, 30)
            waitForIdle(1_000)
            return scrolled
        }
        SystemClock.sleep(100)
    } while (SystemClock.elapsedRealtime() < deadline)
    return false
}
