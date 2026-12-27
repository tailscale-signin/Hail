package com.aistra.hail.ui.settings

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aistra.hail.R

internal enum class SettingsArea(val title: Int) {
    ALL(R.string.settings_everything),
    SETUP(R.string.settings_setup),
    BACKUP(R.string.backup_title),
    DIAGNOSTICS(R.string.debug_mode),
    DISPLAY(R.string.title_customize),
    FREEZE(R.string.auto_freeze),
    SHORTCUTS(R.string.title_shortcuts);

    fun shows(section: SettingsArea): Boolean = this == ALL || this == section
}

@Composable
internal fun SettingsSections(content: LazyListScope.(SettingsArea) -> Unit) {
    var area by rememberSaveable { mutableStateOf(SettingsArea.ALL) }
    Column(Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(SettingsArea.entries, key = { it.name }) { item ->
                FilterChip(selected = item == area, onClick = {
                    area = if (area == item) SettingsArea.ALL else item
                }, label = { Text(stringResource(item.title)) })
            }
        }
        Crossfade(area, animationSpec = tween(160), label = "Settings section") { section ->
            LazyColumn(Modifier.fillMaxSize()) { content(section) }
        }
    }
}
