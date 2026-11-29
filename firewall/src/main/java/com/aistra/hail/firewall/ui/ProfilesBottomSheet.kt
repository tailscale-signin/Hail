package com.aistra.hail.firewall.ui

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.adapters.ProfileAdapter
import com.aistra.hail.firewall.model.Profile
import com.aistra.hail.firewall.profiles.ProfileTileSlots
import com.aistra.hail.firewall.profiles.ProfilesStore
import com.aistra.hail.firewall.widgets.ProfileWidgetProvider
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import android.widget.PopupMenu
import android.widget.Toast


class ProfilesBottomSheet(
    private val context: Context,
    private val listener: Listener,
    private val owner: androidx.lifecycle.LifecycleOwner? = context as? androidx.lifecycle.LifecycleOwner
) {

    interface Listener {
        fun onActivateProfile(profile: Profile)

        fun onProfilesChanged() {}
    }

    private var sheet: InlineBottomSheet? = null
    private lateinit var adapter: ProfileAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyState: LinearLayout

    fun show() {
        val view = LayoutInflater.from(context).inflate(R.layout.hail_fw_sheet_profiles, null)
        val activity = FirewallTheme.activity(context) ?: return
        val sheet = InlineBottomSheet(activity, view, predictiveBack = true, owner = owner)
        this.sheet = sheet

        recyclerView = view.findViewById(R.id.hail_fw_profilesRecyclerView)
        emptyState = view.findViewById(R.id.hail_fw_profilesEmptyState)
        val saveCurrent = view.findViewById<Button>(R.id.hail_fw_profileSaveCurrentButton)
        val autoEnableSwitch =
            view.findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.hail_fw_profileAutoEnableSwitch)

        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        autoEnableSwitch.isChecked =
            prefs.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_PROFILE_ACTIVATE, false)
        autoEnableSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(MainActivity.KEY_AUTO_ENABLE_ON_PROFILE_ACTIVATE, isChecked).apply()
        }

        val collapseShadeSwitch =
            view.findViewById<androidx.appcompat.widget.SwitchCompat>(R.id.hail_fw_profileCollapseShadeSwitch)
        collapseShadeSwitch.isChecked =
            prefs.getBoolean(MainActivity.KEY_TILE_COLLAPSE_SHADE, true)
        collapseShadeSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(MainActivity.KEY_TILE_COLLAPSE_SHADE, isChecked).apply()
        }

        adapter = ProfileAdapter(
            onProfileClick = { profile -> activate(profile) },
            onMenuClick = { profile, anchor -> showItemMenu(profile, anchor) }
        )
        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = adapter

        saveCurrent.setOnClickListener { promptSaveCurrent() }

        refresh(playLayoutAnim = true)
        sheet.show()
    }

    fun dismiss() {
        sheet?.dismiss()
    }

    fun notifyActivated(profileId: String?) {
        if (::adapter.isInitialized) adapter.setActiveProfileId(profileId, animate = true)
    }

    private fun activate(profile: Profile) {
        if (ProfilesStore.activeProfileId(context) == profile.id) {
            Toast.makeText(context, context.getString(R.string.hail_fw_profile_already_active, profile.name), Toast.LENGTH_SHORT).show()
            return
        }
        adapter.setActiveProfileId(profile.id, animate = true)
        listener.onActivateProfile(profile)
    }

    private fun refresh(playLayoutAnim: Boolean) {
        val profiles = ProfilesStore.getProfiles(context)
        val activeId = ProfilesStore.activeProfileId(context)
        adapter.setActiveProfileId(activeId, animate = false)
        adapter.submitList(profiles)

        ProfileTileSlots.refreshTiles(context)
        ProfileWidgetProvider.refreshAll(context)

        val isEmpty = profiles.isEmpty()
        emptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE

        if (playLayoutAnim && !isEmpty) {
            recyclerView.layoutAnimation =
                AnimationUtils.loadLayoutAnimation(context, R.anim.hail_fw_profile_layout_anim)
            recyclerView.scheduleLayoutAnimation()
        }
    }

    private fun showItemMenu(profile: Profile, anchor: View) {
        val popup = PopupMenu(context, anchor)
        popup.menuInflater.inflate(R.menu.hail_fw_menu_profile_item, popup.menu)
        try {
            popup.setForceShowIcon(true)
        } catch (_: Throwable) {
        }
        val iconTint = MaterialColors.getColor(
            anchor,
            androidx.appcompat.R.attr.colorControlNormal,
            Color.BLACK
        )
        for (i in 0 until popup.menu.size()) {
            val icon = popup.menu.getItem(i).icon ?: continue
            val wrapped = DrawableCompat.wrap(icon.mutate())
            DrawableCompat.setTint(wrapped, iconTint)
            popup.menu.getItem(i).icon = wrapped
        }
        val hasTile = profile.tileSlot >= 0
        popup.menu.findItem(R.id.hail_fw_action_profile_tile)?.isVisible = !hasTile
        popup.menu.findItem(R.id.hail_fw_action_profile_tile_remove)?.isVisible = hasTile
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.hail_fw_action_profile_rename -> { promptRename(profile); true }
                R.id.hail_fw_action_profile_icon -> { promptChangeIcon(profile); true }
                R.id.hail_fw_action_profile_tile -> { addQuickTile(profile); true }
                R.id.hail_fw_action_profile_tile_remove -> { removeQuickTile(profile); true }
                R.id.hail_fw_action_profile_update -> { updateToCurrent(profile); true }
                R.id.hail_fw_action_profile_automation -> { showAutomationDialog(profile); true }
                R.id.hail_fw_action_profile_delete -> { confirmDelete(profile); true }
                else -> false
            }
        }
        popup.show()
    }

    private fun promptSaveCurrent() {
        showNameDialog(
            title = context.getString(R.string.hail_fw_profile_save_current),
            initialName = "",
            positiveText = context.getString(R.string.hail_fw_profile_save)
        ) { name ->
            val current = ProfilesStore.captureCurrent(context)
            val profile = ProfilesStore.create(
                context = context,
                name = name,
                packages = current.packages,
                firewallMode = current.firewallMode,
                appModesJson = current.appModesJson,
                showSystemApps = current.showSystemApps
            )
            ProfilesStore.setActiveProfileId(context, profile.id)
            refresh(playLayoutAnim = true)
            listener.onProfilesChanged()
            Toast.makeText(context, context.getString(R.string.hail_fw_profile_saved, name), Toast.LENGTH_SHORT).show()
        }
    }

    private fun promptRename(profile: Profile) {
        showNameDialog(
            title = context.getString(R.string.hail_fw_profile_rename),
            initialName = profile.name,
            positiveText = context.getString(R.string.hail_fw_profile_save)
        ) { name ->
            ProfilesStore.rename(context, profile.id, name)
            refresh(playLayoutAnim = false)
        }
    }

    private fun promptChangeIcon(profile: Profile) {
        ProfileIconPickerDialog.show(context, profile.icon) { iconKey ->
            ProfilesStore.setIcon(context, profile.id, iconKey)
            refresh(playLayoutAnim = false)
            listener.onProfilesChanged()
        }
    }

    private fun addQuickTile(profile: Profile) {
        val slot = ProfileTileSlots.claimSlot(context, profile)
        if (slot == null) {
            Toast.makeText(context, context.getString(R.string.hail_fw_profile_tile_no_slot, ProfileTileSlots.slotCount), Toast.LENGTH_LONG).show()
            return
        }
        refresh(playLayoutAnim = false)
        val updated = ProfilesStore.getById(context, profile.id) ?: profile
        if (ProfileTileSlots.canRequestAdd()) {
            ProfileTileSlots.requestAddTile(context, slot, updated)
        } else {
            Toast.makeText(context, context.getString(R.string.hail_fw_profile_tile_add_manually, updated.name), Toast.LENGTH_LONG).show()
        }
    }

    private fun removeQuickTile(profile: Profile) {
        ProfileTileSlots.releaseSlot(context, profile)
        refresh(playLayoutAnim = false)
        listener.onProfilesChanged()
        Toast.makeText(
            context,
            context.getString(R.string.hail_fw_profile_tile_removed, profile.name),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateToCurrent(profile: Profile) {
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.hail_fw_profile_update_to_current))
            .setMessage(context.getString(R.string.hail_fw_profile_update_confirm, profile.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.hail_fw_profile_update_action) { _, _ ->
                val current = ProfilesStore.captureCurrent(context)
                ProfilesStore.update(
                    context,
                    profile.copy(
                        packages = current.packages,
                        firewallMode = current.firewallMode,
                        appModesJson = current.appModesJson,
                        showSystemApps = current.showSystemApps
                    )
                )
                ProfilesStore.setActiveProfileId(context, profile.id)
                refresh(playLayoutAnim = false)
                listener.onProfilesChanged()
                Toast.makeText(context, context.getString(R.string.hail_fw_profile_updated, profile.name), Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showAutomationDialog(profile: Profile) {
        val activity = FirewallTheme.activity(context) ?: return
        activity.startActivity(android.content.Intent(activity, FirewallAutomationActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_PROFILE_ID, profile.id)
        })
    }

    private fun confirmDelete(profile: Profile) {
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.hail_fw_profile_delete))
            .setMessage(context.getString(R.string.hail_fw_profile_delete_confirm, profile.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.hail_fw_profile_delete) { _, _ ->
                ProfileTileSlots.releaseSlot(context, profile)
                ProfilesStore.delete(context, profile.id)
                refresh(playLayoutAnim = false)
                listener.onProfilesChanged()
            }
            .show()
    }

    private fun showNameDialog(
        title: String,
        initialName: String,
        positiveText: String,
        onConfirm: (String) -> Unit
    ) {
        val dialogView = LayoutInflater.from(context).inflate(R.layout.hail_fw_dialog_profile_edit, null)
        val inputLayout = dialogView.findViewById<TextInputLayout>(R.id.hail_fw_profileNameInputLayout)
        val input = dialogView.findViewById<TextInputEditText>(R.id.hail_fw_profileNameInput)
        input.setText(initialName)
        input.setSelection(initialName.length)

        val alert = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(dialogView)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(positiveText, null)
            .create()

        alert.setOnShowListener {
            input.requestFocus()
            alert.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    inputLayout.error = context.getString(R.string.hail_fw_profile_name_required)
                    return@setOnClickListener
                }
                onConfirm(name)
                alert.dismiss()
            }
        }
        alert.show()
    }
}
