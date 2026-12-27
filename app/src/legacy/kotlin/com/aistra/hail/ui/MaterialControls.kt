package com.aistra.hail.ui

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HailSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    enabled: Boolean = true
) {
    val modifier = Modifier.semantics { contentDescription = label }
    Slider(value = value, onValueChange = onValueChange, enabled = enabled,
        valueRange = valueRange, steps = steps, modifier = modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberActionSheetState(): SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
