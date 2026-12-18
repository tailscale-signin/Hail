package com.aistra.hail.rog.power

import com.aistra.hail.rog.RogNativeMode

/** Only the tested Dynamic-to-Ultra transition may be automated. */
internal object AsusSelectorPolicy {
    fun mayAcquire(selector: String, mode: RogNativeMode?): Boolean =
        selector == "9" && mode == RogNativeMode.DYNAMIC
}
