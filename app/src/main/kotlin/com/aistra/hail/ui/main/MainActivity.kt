package com.aistra.hail.ui.main

import com.aistra.hail.ui.DeviceUnlock
import com.aistra.hail.ui.protectContent
import android.os.Bundle
import android.content.Intent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.aistra.hail.utils.DiagnosticPrivacy
import com.aistra.hail.utils.DecisionLog
import android.view.Menu
import com.aistra.hail.rog.RogDevice
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuCompat
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.navOptions
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.setupActionBarWithNavController
import androidx.navigation.ui.setupWithNavController
import com.aistra.hail.R
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.home.HomeActionGate
import com.aistra.hail.databinding.ActivityMainBinding
import com.aistra.hail.extensions.*
import com.aistra.hail.utils.HPolicy
import com.aistra.hail.utils.ShizukuConnection
import com.google.android.material.appbar.AppBarLayout
import com.aistra.hail.ui.PrivateDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton

class MainActivity : AppCompatActivity(), NavController.OnDestinationChangedListener {
    lateinit var fab: ExtendedFloatingActionButton
    lateinit var appbar: AppBarLayout
    // Home mutations use this activity's lifecycle, so admission survives page/view replacement.
    internal val homeActions = HomeActionGate()
    internal var homeActionOwner: Any? = null
    // Charging notifications and tiles still navigate directly to the Battery section.
    internal val rogBatteryDestination = kotlinx.coroutines.flow.MutableStateFlow(false)

    private val unlock = DeviceUnlock(this)
    private lateinit var binding: ActivityMainBinding
    private var authenticated = false
    private var authenticating = false
    private var pending: EntryRequest? = null
    internal val liveReading = LiveReading()
    private var readingJob: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        window.protectContent()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = initView()
        binding.root.isVisible = !HailData.biometricLogin
        if (savedInstanceState == null) {
            acceptRequest(intent)
        } else {
            pending = EntryRequest.entries.firstOrNull { it.name == savedInstanceState.getString(PENDING_ENTRY) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(PENDING_ENTRY, pending?.name)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptRequest(intent)
        openPending()
    }

    private fun acceptRequest(intent: Intent) {
        val firewall = com.aistra.hail.firewall.ui.MainActivity.EXTRA_OPEN_FIREWALL
        pending = EntryRequest.resolve(intent.getBooleanExtra(EXTRA_OPEN_ASUS_ROG, false),
            intent.getBooleanExtra(firewall, false), RogDevice.isAsus) ?: pending
        intent.removeExtra(EXTRA_OPEN_ASUS_ROG)
        intent.removeExtra(firewall)
    }

    override fun onStart() {
        super.onStart()
        ShizukuConnection.refreshAsync()
        if (!HailData.biometricLogin || authenticated) {
            binding.root.isVisible = true
        } else if (!authenticating) {
            binding.root.isVisible = false
            authenticating = true
            unlock.request { allowed ->
                authenticating = false
                authenticated = allowed
                if (allowed) {
                    binding.root.isVisible = true
                    openPending()
                } else finishAndRemoveTask()
            }
        }
    }

    override fun onStop() {
        readingJob?.cancel()
        liveReading.discard()
        if (HailData.biometricLogin) {
            binding.root.isVisible = false
            authenticated = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        app.repairShortcutIconsOnce()
    }

    override fun onPostResume() {
        super.onPostResume()
        openPending()
    }

    private fun openPending() {
        val request = pending ?: return
        if (!request.ready(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
                supportFragmentManager.isStateSaved, HailData.biometricLogin && !authenticated)) return
        pending = null
        when (request) {
            EntryRequest.FIREWALL -> openTab(R.id.nav_firewall)
            EntryRequest.BATTERY -> if (RogDevice.isAsus) {
                rogBatteryDestination.value = true
                openTab(R.id.nav_asus_rog)
            }
        }
    }

    /** Share the same saved tab stacks for navigation bar, shortcuts and cross-tab actions. */
    internal fun openTab(destination: Int): Boolean {
        if (supportFragmentManager.isStateSaved) return false
        val host = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        val controller = host.navController
        if (controller.currentDestination?.id == destination) return true
        controller.navigate(destination, null, navOptions {
            launchSingleTop = true
            restoreState = true
            popUpTo(controller.graph.findStartDestination().id) { saveState = true }
            anim {
                enter = R.animator.hail_enter
                exit = R.animator.hail_exit
                popEnter = R.animator.hail_enter
                popExit = R.animator.hail_exit
            }
        })
        return true
    }

    // Expose one content-free, read-only line in the existing Android dump, only in Preview.
    // No exported receiver, deep link, socket or remote action handler is added.
    internal fun previewObservation(): String? {
        if (com.aistra.hail.BuildConfig.APPLICATION_ID != "com.aistra.hail.debug" ||
            !::binding.isInitialized || !binding.root.isShown || !hasWindowFocus() ||
            (HailData.biometricLogin && !authenticated)) return null
        val host = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment ?: return null
        val menu = binding.bottomNav?.menu ?: binding.navRail?.menu ?: return null
        return PreviewObservation.sample(host, menu)
    }

    override fun dump(prefix: String, fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        // The optional power request is intentionally separate from ordinary Android
        // diagnostics. No Binder/selector I/O is performed synchronously by dump().
        val token = args?.lastOrNull()?.takeIf { it.startsWith("hail-power-") }?.removePrefix("hail-power-")
        if (token != null) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!liveReading.allowed(now) || !token.matches(Regex("[a-f0-9]{32}"))) return
            if (DiagnosticPrivacy.enabled(app)) { liveReading.revoke(); return }
            if (runCatching { previewObservation() }.getOrNull()?.contains(" tab=settings graph=7/7 tabs=6/6 bound=true resumed=true ") != true) return
            val evidence = liveReading.take(token, now)
            if (evidence != null) {
                writer.println("HAIL_POWER_V1 $token $evidence")
            } else {
                liveReading.request(token, now)?.let { ticket ->
                    readingJob?.cancel()
                    readingJob = lifecycleScope.launch {
                        try {
                            val header = DecisionLog.previewPowerHeader()
                            if (DiagnosticPrivacy.enabled(app)) liveReading.revoke()
                            else liveReading.publish(ticket, header, android.os.SystemClock.elapsedRealtime())
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            com.aistra.hail.utils.HLog.e(error)
                        }
                    }
                }
                writer.println("HAIL_POWER_WAIT $token")
            }
            return
        }
        try {
            previewObservation()?.let { writer.println(it) }
        } catch (_: RuntimeException) {
            // Between fragment transactions the toolkit must treat this sample as unavailable.
        }
        super.dump(prefix, fd, writer, args)
    }

    private fun initView() = ActivityMainBinding.inflate(layoutInflater).apply {
        setContentView(root)
        setSupportActionBar(appBarMain.toolbar)
        fab = appBarMain.fab
        appbar = appBarMain.appBarLayout

        val navHostFragment = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        val navController = navHostFragment.navController
        navController.addOnDestinationChangedListener(this@MainActivity)
        val destinations = mutableSetOf(R.id.nav_home, R.id.nav_apps, R.id.nav_firewall, R.id.nav_settings, R.id.nav_privacy)
        if (RogDevice.isAsus) {
            destinations += R.id.nav_asus_rog
            listOfNotNull(bottomNav, navRail).forEach { navigation ->
                navigation.menu.add(Menu.NONE, R.id.nav_asus_rog, Menu.NONE, R.string.title_asus_rog)
                    .setIcon(R.drawable.ic_rog_control)
                    .isCheckable = true
            }
            bottomNav?.isItemHorizontalTranslationEnabled = false
            bottomNav?.labelVisibilityMode = com.google.android.material.navigation.NavigationBarView.LABEL_VISIBILITY_SELECTED
        }
        val appBarConfiguration = AppBarConfiguration.Builder(destinations).build()
        setupActionBarWithNavController(navController, appBarConfiguration)
        listOfNotNull(bottomNav, navRail).forEach { navigation ->
            navigation.setupWithNavController(navController)
            navigation.setOnItemSelectedListener { openTab(it.itemId) }
        }

        val isRtl = isRtl
        val isLandscape = isLandscape
        appBarMain.appBarLayout.applyDefaultInsetter {
            paddingRelative(isRtl, start = !isLandscape, end = true, top = true)
        }
        bottomNav?.applyDefaultInsetter { paddingRelative(isRtl, start = true, end = true, bottom = true) }
        navRail?.applyDefaultInsetter { paddingRelative(isRtl, start = true, top = true, bottom = true) }
        fab.applyDefaultInsetter { marginRelative(isRtl, end = true, bottom = isLandscape) }
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menu?.let { MenuCompat.setGroupDividerEnabled(it, true) }
        return super.onCreateOptionsMenu(menu)
    }

    override fun onSupportNavigateUp(): Boolean {
        val host = supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        return host.navController.navigateUp() || super.onSupportNavigateUp()
    }

    fun ownerRemoveDialog() {
        PrivateDialogBuilder(this).setTitle(R.string.title_remove_owner).setMessage(R.string.msg_remove_owner)
            .setPositiveButton(R.string.action_continue) { _, _ ->
                HPolicy.setOrganizationName()
                HPolicy.removeDeviceOwner()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    companion object {
        private const val PENDING_ENTRY = "hail.pending.entry"
        const val EXTRA_OPEN_ASUS_ROG = "com.aistra.hail.OPEN_ASUS_ROG"
    }

    override fun onDestinationChanged(
        controller: NavController, destination: NavDestination, arguments: Bundle?
    ) {
        fab.tag = destination.id == R.id.nav_home
        if (fab.tag == true) fab.show() else fab.hide()
    }
}
