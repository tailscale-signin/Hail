package com.aistra.hail.firewall.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.firewall.AsusFirewallBackend
import com.aistra.hail.firewall.firewall.HybridFirewallPolicy
import com.aistra.hail.firewall.firewall.NetworkScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Assisted native configuration and local, firmware-scoped qualification notes. */
class HybridFirewallActivity : BaseActivity() {
    private lateinit var content: LinearLayout
    private var report = ""
    private val tests = listOf(
        "wifi" to R.string.hail_hybrid_wifi, "mobile" to R.string.hail_hybrid_mobile,
        "vpn" to R.string.hail_hybrid_vpn, "ipv4" to R.string.hail_hybrid_ipv4,
        "ipv6" to R.string.hail_hybrid_ipv6, "reboot" to R.string.hail_hybrid_reboot,
        "switch" to R.string.hail_hybrid_switch, "foreground" to R.string.hail_hybrid_foreground
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val toolbar = MaterialToolbar(this).apply {
            setTitle(R.string.hail_hybrid_title)
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setNavigationOnClickListener { finish() }
        }
        root.addView(toolbar, ViewGroup.LayoutParams(-1, -2))
        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun text(value: String, selectable: Boolean = false) {
        content.addView(TextView(this).apply {
            text = value
            textSize = 16f
            setTextIsSelectable(selectable)
            setPadding(0, 8, 0, 8)
        })
    }

    private fun button(label: Int, enabled: Boolean = true, action: () -> Unit) {
        content.addView(MaterialButton(this).apply {
            setText(label)
            isEnabled = enabled
            setOnClickListener { action() }
        })
    }

    private fun textButton(label: String, action: () -> Unit) {
        content.addView(MaterialButton(this).apply {
            text = label
            setOnClickListener { action() }
        })
    }

    private fun render() {
        content.removeAllViews()
        val capability = AsusFirewallBackend.scan(this)
        val network = AsusFirewallBackend.network(this)
        val nativeUi = capability.screens.isNotEmpty() || capability.launcher != null
        val wifiRoute = HybridFirewallPolicy.route(NetworkScope.WIFI, nativeUi)
        val mobileRoute = HybridFirewallPolicy.route(NetworkScope.MOBILE, nativeUi)
        report = buildString {
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Firmware: ${Build.FINGERPRINT}")
            appendLine("Android API: ${Build.VERSION.SDK_INT}")
            appendLine("Mobile Manager installed: ${capability.installed}")
            appendLine("Mobile Manager version: ${capability.version ?: "unknown"}")
            appendLine("Firewall permission: ${capability.permissionName}")
            appendLine("Firewall permission protection: ${capability.permissionProtection ?: "unknown"}")
            appendLine("Permission granted to Hail: ${capability.permissionGranted}")
            appendLine("Accessible candidate screens: ${capability.screens.size}")
            capability.screens.forEach { appendLine(it.component.flattenToShortString()) }
            appendLine("Exported candidate services/providers: ${capability.interfaces.size}")
            capability.interfaces.forEach { appendLine(it) }
            appendLine("Native writes: unverified; exported interfaces do not authorize mutation")
            appendLine("Wi-Fi / cellular route: $wifiRoute / $mobileRoute")
            appendLine("Active transports: ${network.transports.joinToString().ifEmpty { "unknown" }}")
            appendLine("Link addresses IPv4 / IPv6: ${network.ipv4} / ${network.ipv6}")
            append("VPN slot: Hail does not create a VPN")
        }
        intent.getStringExtra(EXTRA_PACKAGE)?.let { packageName ->
            text(getString(R.string.hail_hybrid_selected_app, packageName))
            textButton("Open selected app network settings") {
                if (!AsusFirewallBackend.openAppNetwork(this, packageName))
                    Toast.makeText(this, R.string.hail_hybrid_unavailable, Toast.LENGTH_LONG).show()
            }
        }
        text(getString(R.string.hail_hybrid_help))
        button(R.string.hail_hybrid_open, capability.installed) {
            if (!AsusFirewallBackend.open(this)) Toast.makeText(this,
                R.string.hail_hybrid_unavailable, Toast.LENGTH_LONG).show()
        }
        text(report, selectable = true)
        button(R.string.hail_hybrid_refresh) { render() }
        button(R.string.hail_hybrid_copy) {
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Hail firewall diagnostics", report))
            Toast.makeText(this, R.string.hail_hybrid_copied, Toast.LENGTH_SHORT).show()
        }
        text(getString(R.string.hail_hybrid_tests))
        text(getString(R.string.hail_hybrid_test_help))
        // A firmware or OEM update invalidates all previous manual observations.
        val prefs = getSharedPreferences("hybrid_firewall_notes", Context.MODE_PRIVATE)
        val identity = "${Build.FINGERPRINT}|${capability.version ?: "absent"}"
        if (prefs.getString("identity", null) != identity) {
            prefs.edit().clear().putString("identity", identity).apply()
        }
        tests.forEach { (key, label) ->
            content.addView(MaterialCheckBox(this).apply {
                setText(label)
                isChecked = prefs.getBoolean(key, false)
                setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean(key, checked).apply() }
            })
        }
        text(getString(R.string.hail_hybrid_ownership))
        text(getString(R.string.hail_hybrid_help))
    }

    companion object {
        private const val EXTRA_PACKAGE = "selected_package"
        fun open(context: Context, packageName: String? = null) {
            context.startActivity(android.content.Intent(context, HybridFirewallActivity::class.java)
                .putExtra(EXTRA_PACKAGE, packageName))
        }
    }
}

