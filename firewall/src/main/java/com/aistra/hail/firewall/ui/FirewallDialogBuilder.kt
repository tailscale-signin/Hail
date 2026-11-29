package com.aistra.hail.firewall.ui

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Firewall dialogs inherit Hail's screenshot protection and never outlive their owning tab. */
class FirewallDialogBuilder(context: Context, private val owner: LifecycleOwner? = context as? LifecycleOwner) :
    MaterialAlertDialogBuilder(context) {
    override fun create(): AlertDialog = super.create().also { dialog ->
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            if (Build.VERSION.SDK_INT >= 31) setHideOverlayWindows(true)
        }
        owner?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                dialog.dismiss()
                owner.lifecycle.removeObserver(this)
            }
        })
    }
}
