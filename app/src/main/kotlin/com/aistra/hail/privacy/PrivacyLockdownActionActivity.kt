package com.aistra.hail.privacy

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Private user-initiated tile/widget route, without a confirmation or external command surface. */
class PrivacyLockdownActionActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) { finish(); return }
        lifecycleScope.launch {
            try { PrivacyRuntime.toggleLockdown(applicationContext) }
            finally { finish() }
        }
    }
}
