package com.aistra.hail.firewall.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ScaleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import com.aistra.hail.firewall.utils.ShizukuPackageResolver
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.shell.RootShellExecutor
import com.aistra.hail.firewall.utils.FirewallUtils
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

class BackendSettingsActivity : BaseActivity() {

    private lateinit var sharedPreferences: SharedPreferences
    private lateinit var rootView: ViewGroup

    private lateinit var radioGroupWorkingMode: RadioGroup
    private lateinit var radioShizukuMode: RadioButton
    private lateinit var radioLadbMode: RadioButton
    private lateinit var radioRootMode: RadioButton
    private lateinit var cardSetLadb: com.google.android.material.card.MaterialCardView
    private lateinit var layoutSetLadb: android.widget.LinearLayout
    private lateinit var switchAutoEnableOnShizukuStart: androidx.appcompat.widget.SwitchCompat
    private lateinit var cardAutoEnableOnShizukuStart: com.google.android.material.card.MaterialCardView
    private lateinit var switchApplyRootRulesAfterReboot: androidx.appcompat.widget.SwitchCompat
    private lateinit var cardApplyRootRulesAfterReboot: com.google.android.material.card.MaterialCardView

    private var autoEnablePreviousState: Boolean = false
    private var rootReapplyPreviousState: Boolean = false
    private var suppressWorkingModeListener = false
    private var connectionState = FirewallShizukuConnection.State()
    private var connectJob: Job? = null
    private var modeChangeJob: Job? = null
    private lateinit var sharedShizukuStatus: TextView
    private lateinit var sharedShizukuConnect: MaterialButton

    private val modeRadios = mapOf(
        WorkingMode.SHIZUKU to R.id.hail_fw_radioShizukuMode,
        WorkingMode.LADB to R.id.hail_fw_radioLadbMode,
        WorkingMode.ROOT to R.id.hail_fw_radioRootMode,
        WorkingMode.VPN to R.id.hail_fw_radioVpnMode
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sharedPreferences = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

        enableEdgeToEdge()
        setContentView(R.layout.hail_fw_activity_settings_backend)

        rootView = findViewById(R.id.hail_fw_backendSettingsRoot)
        val toolbar = findViewById<MaterialToolbar>(R.id.hail_fw_toolbar)
        setupSettingsChrome(R.id.hail_fw_backendSettingsRoot, toolbar)

        radioGroupWorkingMode = findViewById(R.id.hail_fw_radioGroupWorkingMode)
        radioShizukuMode = findViewById(R.id.hail_fw_radioShizukuMode)
        radioLadbMode = findViewById(R.id.hail_fw_radioLadbMode)
        radioRootMode = findViewById(R.id.hail_fw_radioRootMode)
        cardSetLadb = findViewById(R.id.hail_fw_cardSetLadb)
        layoutSetLadb = findViewById(R.id.hail_fw_layoutSetLadb)
        switchAutoEnableOnShizukuStart = findViewById(R.id.hail_fw_switchAutoEnableOnShizukuStart)
        cardAutoEnableOnShizukuStart = findViewById(R.id.hail_fw_cardAutoEnableOnShizukuStart)
        switchApplyRootRulesAfterReboot = findViewById(R.id.hail_fw_switchApplyRootRulesAfterReboot)
        cardApplyRootRulesAfterReboot = findViewById(R.id.hail_fw_cardApplyRootRulesAfterReboot)

        sharedShizukuStatus = findViewById(R.id.hail_fw_sharedShizukuStatus)
        sharedShizukuConnect = findViewById(R.id.hail_fw_sharedShizukuConnect)
        sharedShizukuConnect.setOnClickListener { connectSharedShizuku() }
        loadSettings()
        setupModeIcons()
        setupListeners()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                FirewallShizukuConnection.states().collect { state ->
                    connectionState = state
                    renderSharedShizuku()
                    refreshModeLock()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            connectionState = withContext(Dispatchers.IO) { FirewallShizukuConnection.refresh() }
            renderSharedShizuku()
            refreshModeLock()
        }
    }

    private fun renderSharedShizuku() {
        val usesShizuku = WorkingMode.of(this) == WorkingMode.SHIZUKU
        sharedShizukuStatus.isVisible = usesShizuku
        sharedShizukuStatus.setText(when (connectionState.status) {
            FirewallShizukuConnection.Status.READY -> R.string.hail_fw_shared_shizuku_connected
            FirewallShizukuConnection.Status.STOPPED -> R.string.hail_fw_shared_shizuku_stopped
            FirewallShizukuConnection.Status.UNSUPPORTED -> R.string.hail_fw_shizuku_version_too_old
            FirewallShizukuConnection.Status.DENIED -> R.string.hail_fw_grant_shizuku_permission_settings
            FirewallShizukuConnection.Status.PERMISSION_REQUIRED -> R.string.hail_fw_shared_shizuku_permission
        })
        // Reconnecting the SAME backend must remain available even when
        // switching to a different backend is locked by existing protection.
        sharedShizukuConnect.isVisible = usesShizuku && !connectionState.ready
        sharedShizukuConnect.isEnabled = connectJob?.isActive != true
    }

    private fun connectSharedShizuku() {
        if (connectJob?.isActive == true || WorkingMode.of(this) != WorkingMode.SHIZUKU) return
        connectJob = lifecycleScope.launch {
            sharedShizukuConnect.isEnabled = false
            try {
                val fresh = withContext(Dispatchers.IO) { FirewallShizukuConnection.refresh() }
                when (fresh.status) {
                    FirewallShizukuConnection.Status.READY -> Unit
                    FirewallShizukuConnection.Status.PERMISSION_REQUIRED -> FirewallShizukuConnection.requestPermission()
                    else -> ShizukuPackageResolver.launch(this@BackendSettingsActivity)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(this@BackendSettingsActivity, R.string.hail_fw_shizuku_permission_required, Toast.LENGTH_LONG).show()
            } finally {
                connectJob = null
                connectionState = withContext(Dispatchers.IO) { FirewallShizukuConnection.refresh() }
                renderSharedShizuku()
            }
        }
    }

    private fun refreshModeLock() {
        val locked = FirewallUtils.backendChangeLocked(this, sharedPreferences) || modeChangeJob?.isActive == true
        modeRadios.forEach { (_, id) -> findViewById<RadioButton>(id).isEnabled = !locked }
        radioGroupWorkingMode.alpha = if (locked) 0.5f else 1f
        findViewById<View>(R.id.hail_fw_tvWorkingModeLocked).isVisible = locked
    }

    private fun loadSettings() {
        switchAutoEnableOnShizukuStart.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false)
        switchApplyRootRulesAfterReboot.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, false)

        val workingMode = WorkingMode.of(this)
        checkWorkingModeRadio(workingMode)
        refreshModeLock()
        renderSharedShizuku()
        updateWorkingModeDependentUi(workingMode, restoreAutoEnable = false)
    }

    private fun setupListeners() {
        switchAutoEnableOnShizukuStart.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, isChecked).apply()
            setResult(RESULT_OK)
        }

        switchApplyRootRulesAfterReboot.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, isChecked).apply()
            setResult(RESULT_OK)
        }

        radioGroupWorkingMode.setOnCheckedChangeListener { _, checkedId ->
            if (suppressWorkingModeListener) return@setOnCheckedChangeListener

            val currentMode = WorkingMode.of(this)
            val mode = modeRadios.entries.firstOrNull { it.value == checkedId }?.key ?: return@setOnCheckedChangeListener
            if (mode == currentMode) return@setOnCheckedChangeListener
            if (modeChangeJob?.isActive == true || FirewallUtils.backendChangeLocked(this, sharedPreferences)) {
                checkWorkingModeRadio(currentMode)
                return@setOnCheckedChangeListener
            }

            if (mode == WorkingMode.ROOT && !RootShellExecutor.hasRootAccess()) {
                showRootNotFoundDialog()
                checkWorkingModeRadio(currentMode)
                return@setOnCheckedChangeListener
            }

            modeChangeJob = lifecycleScope.launch {
                try {
                    if (FirewallUtils.changeWorkingMode(this@BackendSettingsActivity, mode)) {
                        commitWorkingMode(mode)
                    } else {
                        Toast.makeText(this@BackendSettingsActivity, R.string.hail_fw_shared_backend_locked, Toast.LENGTH_LONG).show()
                    }
                } finally {
                    modeChangeJob = null
                    checkWorkingModeRadio(WorkingMode.of(this@BackendSettingsActivity))
                    refreshModeLock()
                    renderSharedShizuku()
                }
            }
            refreshModeLock()
        }

        layoutSetLadb.setOnClickListener {
            if (!radioLadbMode.isChecked) {
                Toast.makeText(this, getString(R.string.hail_fw_working_mode_select_ladb_prompt), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            try {
                startActivity(Intent(this, com.aistra.hail.firewall.LadbSetupActivity::class.java))
            } catch (e: Exception) {
                Toast.makeText(this, getString(R.string.hail_fw_open_ladb_setup), Toast.LENGTH_SHORT).show()
            }
        }

        makeCardClickableForSwitch(switchAutoEnableOnShizukuStart)
        makeCardClickableForSwitch(switchApplyRootRulesAfterReboot)
    }

    private fun setupModeIcons() {
        val iconSize = (24 * resources.displayMetrics.density).roundToInt()
        modeRadios.forEach { (mode, id) ->
            val radio = findViewById<RadioButton>(id)
            val radioDrawable = radio.buttonDrawable ?: return@forEach
            val dx = ((radioDrawable.intrinsicWidth - iconSize) / 2).coerceAtLeast(0)
            val dy = ((radioDrawable.intrinsicHeight - iconSize) / 2).coerceAtLeast(0)
            val icon = AppCompatResources.getDrawable(this, mode.icon)!!.mutate()
            val sizedIcon = LayerDrawable(arrayOf(icon)).apply {
                setLayerSize(0, iconSize, iconSize)
                setLayerInset(0, dx, dy, dx, dy)
            }
            val indicator = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), ScaleDrawable(sizedIcon, Gravity.CENTER, 1f, 1f))
                addState(intArrayOf(), radioDrawable)
                setEnterFadeDuration(MORPH_DURATION)
                setExitFadeDuration(MORPH_DURATION)
                level = MAX_LEVEL
            }
            radio.buttonDrawable = indicator
            radio.setOnCheckedChangeListener { _, isChecked ->
                if (!isChecked) return@setOnCheckedChangeListener
                ValueAnimator.ofInt(0, MAX_LEVEL).apply {
                    duration = MORPH_DURATION.toLong()
                    interpolator = OvershootInterpolator()
                    addUpdateListener { indicator.level = it.animatedValue as Int }
                }.start()
            }
        }
    }

    private fun checkWorkingModeRadio(mode: WorkingMode) {
        suppressWorkingModeListener = true
        radioGroupWorkingMode.check(modeRadios.getValue(mode))
        suppressWorkingModeListener = false
    }

    private fun commitWorkingMode(mode: WorkingMode) {
        if (mode != WorkingMode.ROOT) RootShellExecutor.shutdown()
        if (mode == WorkingMode.VPN && !sharedPreferences.getBoolean(MainActivity.KEY_SKIP_VPN_INFO, false)) {
            val view = layoutInflater.inflate(R.layout.hail_fw_dialog_shizuku_prompt, null)
            view.findViewById<TextView>(R.id.hail_fw_shizuku_prompt_message_text).setText(R.string.hail_fw_vpn_mode_info)
            val checkbox = view.findViewById<CheckBox>(R.id.hail_fw_shizuku_prompt_do_not_show)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.hail_fw_working_mode_vpn)
                .setView(view)
                .setPositiveButton(R.string.hail_fw_ok) { _, _ ->
                    if (checkbox.isChecked) sharedPreferences.edit().putBoolean(MainActivity.KEY_SKIP_VPN_INFO, true).apply()
                }
                .show()
        }
        setResult(RESULT_OK)

        TransitionManager.beginDelayedTransition(rootView, AutoTransition())
        updateWorkingModeDependentUi(mode, restoreAutoEnable = true)
    }

    private fun showRootNotFoundDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.hail_fw_working_mode_root)
            .setMessage(R.string.hail_fw_root_not_found_message)
            .setPositiveButton(R.string.hail_fw_ok, null)
            .setCancelable(true)
            .show()
    }

    private fun updateWorkingModeDependentUi(mode: WorkingMode, restoreAutoEnable: Boolean) {
        val isLadb = mode == WorkingMode.LADB
        val isShizuku = mode == WorkingMode.SHIZUKU
        val isRoot = mode == WorkingMode.ROOT

        cardSetLadb.visibility = if (isLadb) View.VISIBLE else View.GONE
        cardAutoEnableOnShizukuStart.visibility = if (isShizuku) View.VISIBLE else View.GONE
        switchAutoEnableOnShizukuStart.isEnabled = isShizuku
        cardApplyRootRulesAfterReboot.visibility = if (isRoot) View.VISIBLE else View.GONE
        switchApplyRootRulesAfterReboot.isEnabled = isRoot

        if (!isShizuku) {
            autoEnablePreviousState = switchAutoEnableOnShizukuStart.isChecked
            if (switchAutoEnableOnShizukuStart.isChecked) {
                switchAutoEnableOnShizukuStart.isChecked = false
                sharedPreferences.edit().putBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false).apply()
            }
        } else if (restoreAutoEnable && autoEnablePreviousState) {
            switchAutoEnableOnShizukuStart.isChecked = true
            sharedPreferences.edit().putBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, true).apply()
        }

        if (!isRoot) {
            rootReapplyPreviousState = switchApplyRootRulesAfterReboot.isChecked
            if (switchApplyRootRulesAfterReboot.isChecked) {
                switchApplyRootRulesAfterReboot.isChecked = false
                sharedPreferences.edit().putBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, false).apply()
            }
        } else if (restoreAutoEnable && rootReapplyPreviousState) {
            switchApplyRootRulesAfterReboot.isChecked = true
            sharedPreferences.edit().putBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, true).apply()
        }
    }

    companion object {
        private const val MORPH_DURATION = 250
        private const val MAX_LEVEL = 10000
    }
}
