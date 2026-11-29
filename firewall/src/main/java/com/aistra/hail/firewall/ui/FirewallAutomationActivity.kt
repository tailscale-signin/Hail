package com.aistra.hail.firewall.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.aistra.hail.firewall.automation.FirewallAutomationAccess
import com.aistra.hail.firewall.automation.FirewallAutomationReceiver
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch

class FirewallAutomationActivity : BaseActivity() {
    private var revealed: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < 30) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.VERTICAL
        }
        val toolbar = MaterialToolbar(this).apply {
            title = "Firewall automation"
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setNavigationOnClickListener { finish() }
        }
        root.addView(toolbar)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val gap = (20 * resources.displayMetrics.density).toInt()
            setPadding(gap, gap, gap, gap)
        }
        val scroll = ScrollView(this).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        setupSettingsChrome(root.id, toolbar)
        content.addView(TextView(this).apply {
            text = "Let trusted Tasker, MacroDroid, Automate, or ADB commands control Firewall. Automation is off by default. Each command needs this installation’s private access key. Disabling access stops new commands; replacing the key revokes old commands."
            textSize = 16f
        })
        val enable = MaterialSwitch(this).apply {
            text = "Allow external automation"
            isChecked = FirewallAutomationAccess.isEnabled(this@FirewallAutomationActivity)
        }
        content.addView(enable)
        val reveal = MaterialButton(this).apply {
            text = "Show setup and commands"
            isEnabled = enable.isChecked
            setOnClickListener { showSetup() }
        }
        content.addView(reveal)
        val rotate = MaterialButton(this).apply {
            text = "Replace access key"
            isEnabled = enable.isChecked
            setOnClickListener {
                MaterialAlertDialogBuilder(this@FirewallAutomationActivity)
                    .setTitle("Replace access key?")
                    .setMessage("Existing macros will stop working until you update their key.")
                    .setPositiveButton("Replace") { _, _ ->
                        runCatching { FirewallAutomationAccess.rotate(this@FirewallAutomationActivity) }
                            .onSuccess { Toast.makeText(this@FirewallAutomationActivity, "Access key replaced", Toast.LENGTH_SHORT).show() }
                            .onFailure { showFailure() }
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        content.addView(rotate)
        enable.setOnCheckedChangeListener { button, checked ->
            runCatching { FirewallAutomationAccess.setEnabled(this, checked) }
                .onFailure {
                    button.isChecked = FirewallAutomationAccess.isEnabled(this)
                    showFailure()
                }
            reveal.isEnabled = FirewallAutomationAccess.isEnabled(this)
            rotate.isEnabled = reveal.isEnabled
            revealed?.dismiss()
        }
        content.addView(TextView(this).apply {
            text = "The key is stored privately on this device and is excluded from backups, exports and diagnostics. Setup is only revealed or copied when you request it. Commands can change Firewall while its app lock is active. Android permissions and a working backend are still required. An accepted broadcast means the command was queued; check Firewall for the applied result."
            textSize = 14f
        })
    }

    private fun showFailure() = Toast.makeText(this, "Automation access could not be saved", Toast.LENGTH_LONG).show()

    private fun showSetup() {
        val token = FirewallAutomationAccess.tokenForUserRequest(this) ?: return
        val component = ComponentName(this, FirewallAutomationReceiver::class.java).flattenToString()
        val prefix = "$packageName.firewall."
        val profileId = intent.getStringExtra(MainActivity.EXTRA_PROFILE_ID)
            ?.takeIf { it.isNotBlank() && it.length <= 128 && it.none(Char::isISOControl) }
        // Profiles imported from backups may contain punctuation. Quote for both
        // the host shell and adb's remote shell; never interpolate a profile name.
        fun shellQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"
        val profileExtras = profileId?.let { "--es profile_id ${shellQuote(shellQuote(it))}" }
            ?: "--es profile Work"
        fun command(operation: String, extras: String) =
            "adb shell am broadcast -n $component -a $prefix$operation --es access_key $token $extras"
        val setup = """
            Receiver: $component
            Access key: $token

            Macro apps: send an explicit broadcast to the receiver above. Add access_key as a String extra and use one of these actions:

            ${prefix}CONTROL
            Required Boolean: state
            Optional String: apps (comma-separated package names, or 150:com.example.app for another profile)

            ${prefix}PROFILE
            String: profile_id or profile
            Optional Boolean: force_enable

            ${prefix}APP_INSTALLED
            Required String: apps

            Enable Firewall:
            ${command("CONTROL", "--ez state true")}

            Disable Firewall:
            ${command("CONTROL", "--ez state false")}

            Block an app:
            ${command("CONTROL", "--ez state true --es apps com.example.app")}

            Unblock an app:
            ${command("CONTROL", "--ez state false --es apps com.example.app")}

            Activate a profile:
            ${command("PROFILE", profileExtras)}

            Report an app install in another profile:
            ${command("APP_INSTALLED", "--es apps 150:com.example.app")}

            In Whitelist mode, selection means allowed apps. The existing mode rules still apply.
        """.trimIndent()
        val text = TextView(this).apply {
            this.text = setup
            setTextIsSelectable(true)
            val gap = (16 * resources.displayMetrics.density).toInt()
            setPadding(gap, gap, gap, gap)
            textSize = 13f
        }
        revealed = MaterialAlertDialogBuilder(this)
            .setTitle("Private automation setup")
            .setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton("Copy setup") { _, _ ->
                val clip = ClipData.newPlainText("Firewall automation setup", setup)
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
                }
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
            }
            .setNegativeButton("Close", null).show()
    }

    override fun onPause() {
        revealed?.dismiss()
        revealed = null
        super.onPause()
    }
}
