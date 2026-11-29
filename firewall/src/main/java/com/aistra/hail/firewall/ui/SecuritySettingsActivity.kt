package com.aistra.hail.firewall.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.security.AppLock
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.materialswitch.MaterialSwitch

class SecuritySettingsActivity : BaseActivity() {

    private lateinit var switchAppLock: MaterialSwitch
    private lateinit var switchBiometrics: MaterialSwitch
    private var pendingAfterVerify: (() -> Unit)? = null

    private val verifyLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) pendingAfterVerify?.invoke()
        pendingAfterVerify = null
        refresh()
    }

    private val setupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            Toast.makeText(this, R.string.hail_fw_app_lock_pin_saved, Toast.LENGTH_SHORT).show()
        }
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        setContentView(R.layout.hail_fw_activity_settings_security)

        val toolbar = findViewById<MaterialToolbar>(R.id.hail_fw_toolbar)
        setupSettingsChrome(R.id.hail_fw_securitySettingsRoot, toolbar)
        switchAppLock = findViewById(R.id.hail_fw_switchAppLock)
        switchBiometrics = findViewById(R.id.hail_fw_switchBiometrics)

        switchAppLock.setOnClickListener {
            if (switchAppLock.isChecked) {
                setupLauncher.launch(setupIntent())
            } else {
                requireVerification { AppLock.disable(this) }
            }
        }

        switchBiometrics.setOnClickListener {
            AppLock.setBiometricsEnabled(this, switchBiometrics.isChecked)
        }

        findViewById<LinearLayout>(R.id.hail_fw_rowChangePin).setOnClickListener {
            requireVerification { setupLauncher.launch(setupIntent()) }
        }

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun setupIntent() = Intent(this, AppLockActivity::class.java)
        .putExtra(AppLockActivity.EXTRA_MODE, AppLockActivity.MODE_SETUP)

    private fun requireVerification(action: () -> Unit) {
        if (!AppLock.isEnabled(this)) {
            action()
            refresh()
            return
        }
        pendingAfterVerify = action
        verifyLauncher.launch(
            Intent(this, AppLockActivity::class.java)
                .putExtra(AppLockActivity.EXTRA_MODE, AppLockActivity.MODE_VERIFY)
        )
    }

    private fun refresh() {
        val enabled = AppLock.isEnabled(this)
        switchAppLock.isChecked = enabled
        switchBiometrics.isChecked = enabled && AppLock.biometricsEnabled(this)
        switchBiometrics.isEnabled = enabled && AppLock.biometricsAvailable(this)
        findViewById<View>(R.id.hail_fw_rowChangePin).isEnabled = enabled
        findViewById<View>(R.id.hail_fw_rowChangePin).alpha = if (enabled) 1f else 0.4f
        findViewById<View>(R.id.hail_fw_tvBiometricDesc).alpha = if (switchBiometrics.isEnabled) 1f else 0.4f
    }
}
