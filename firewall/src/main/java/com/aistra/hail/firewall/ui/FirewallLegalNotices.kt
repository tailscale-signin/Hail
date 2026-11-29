package com.aistra.hail.firewall.ui

import android.content.Context
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Bundled notices are readable offline from Firewall settings. */
object FirewallLegalNotices {
    private val notices = listOf(
        "ShizuWall attribution and source" to "UPSTREAM.txt",
        "GNU General Public License v3" to "GPL-3.0.txt",
        "Exodus Privacy tracker database" to "TRACKER-DATA.txt",
        "Ndot font — SIL Open Font License" to "FONT-OFL-1.1.txt"
    )

    fun show(context: Context) {
        MaterialAlertDialogBuilder(context)
            .setTitle("Firewall licenses")
            .setItems(notices.map { it.first }.toTypedArray()) { _, which ->
                val (title, asset) = notices[which]
                showNotice(context, title, asset)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showNotice(context: Context, title: String, asset: String) {
        val notice = context.assets.open("hail_firewall_licenses/$asset").bufferedReader().use { it.readText() }
        val content = TextView(context).apply {
            text = notice
            textSize = 14f
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
            setTextIsSelectable(true)
            Linkify.addLinks(this, Linkify.WEB_URLS)
            movementMethod = LinkMovementMethod.getInstance()
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(ScrollView(context).apply { addView(content) })
            .setPositiveButton("Close", null)
            .show()
    }
}
