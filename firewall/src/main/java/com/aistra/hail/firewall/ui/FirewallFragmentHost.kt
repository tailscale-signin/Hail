package com.aistra.hail.firewall.ui

import android.content.Intent
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.aistra.hail.firewall.security.AppLock
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** View ownership for the embedded screen; Hail continues to own its activity and navigation. */
abstract class FirewallFragmentHost : Fragment() {
    private val references = mutableListOf<ViewReference<*>>()
    private val pendingCallbacks = mutableListOf<Pair<View, Runnable>>()
    private var lockStarted = false
    private var currentAppearance: FirewallTheme.Appearance? = null
    private var appearanceContext: Context? = null
    private var rebuildingAppearance = false
    protected val firewallContext: Context get() = appearanceContext ?: requireContext()
    private val unlock = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        updateLockedContent()
    }

    protected class ViewReference<T : Any> : ReadWriteProperty<Any?, T> {
        private var value: T? = null
        val isInitialized: Boolean get() = value != null
        override fun getValue(thisRef: Any?, property: KProperty<*>): T =
            checkNotNull(value) { "${property.name} is only available while the Firewall view exists" }
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) { this.value = value }
        fun clear() { value = null }
    }

    protected fun <T : Any> viewReference(): ViewReference<T> = ViewReference<T>().also(references::add)

    protected fun inflateFirewall(inflater: LayoutInflater, layout: Int, container: ViewGroup?): View {
        currentAppearance = FirewallTheme.appearance(requireContext())
        appearanceContext = FirewallTheme.wrap(requireContext())
        rebuildingAppearance = false
        return inflater.cloneInContext(firewallContext).inflate(layout, container, false).apply {
            setBackgroundColor(com.google.android.material.color.MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorSurface))
        }
    }

    @Suppress("UNCHECKED_CAST")
    protected fun <T : View?> findViewById(id: Int): T = requireView().findViewById<View>(id) as T

    protected fun View.postInView(action: () -> Unit) = postDelayedInView(Runnable(action), 0L)

    protected fun View.postDelayedInView(action: Runnable, delayMillis: Long): Boolean {
        val target = this
        lateinit var guarded: Runnable
        guarded = Runnable {
            pendingCallbacks.removeAll { it.second === guarded }
            if (this@FirewallFragmentHost.view != null && isAdded) action.run()
        }
        pendingCallbacks.add(target to guarded)
        return target.postDelayed(guarded, delayMillis)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        updateLockedContent()
    }

    override fun onStart() {
        super.onStart()
        AppLock.onActivityStarted()
        lockStarted = true
        updateLockedContent()
        if (AppLock.requiresUnlock(requireContext())) {
            unlock.launch(Intent(requireContext(), AppLockActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        updateLockedContent()
        if (currentAppearance != null && currentAppearance != FirewallTheme.appearance(requireContext()) &&
            !rebuildingAppearance) {
            rebuildingAppearance = true
            view?.postInView {
                if (parentFragmentManager.isStateSaved) {
                    rebuildingAppearance = false
                    return@postInView
                }
                val replacement = parentFragmentManager.fragmentFactory.instantiate(requireContext().classLoader, javaClass.name)
                replacement.arguments = arguments
                replacement.setInitialSavedState(parentFragmentManager.saveFragmentInstanceState(this))
                parentFragmentManager.beginTransaction().replace(id, replacement, tag).commit()
            }
        }
    }

    private fun updateLockedContent() {
        val context = context ?: return
        view?.visibility = if (AppLock.isContentLocked(context)) View.INVISIBLE else View.VISIBLE
    }

    override fun onStop() {
        if (lockStarted) {
            AppLock.onActivityStopped(activity?.isChangingConfigurations == true)
            lockStarted = false
        }
        super.onStop()
    }

    override fun onDestroyView() {
        pendingCallbacks.forEach { (target, callback) -> target.removeCallbacks(callback) }
        pendingCallbacks.clear()
        references.forEach { it.clear() }
        appearanceContext = null
        currentAppearance = null
        super.onDestroyView()
    }
}
