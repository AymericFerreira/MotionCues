package io.github.aymericferreira.motioncues.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.aymericferreira.motioncues.R
import kotlin.math.roundToInt

private val PRESETS = listOf(
    0xFFFFFFFF to R.string.color_white,
    0xFF000000 to R.string.color_black,
    0xFFFF5252 to R.string.color_red,
    0xFFFFD740 to R.string.color_yellow,
    0xFF69F0AE to R.string.color_green,
    0xFF40C4FF to R.string.color_blue,
    0xFF7C4DFF to R.string.color_purple,
    0xFFFF80AB to R.string.color_pink,
).map { (color, name) -> color.toInt() to name }

/**
 * Lightweight in-house color picker: a row of preset swatches plus R/G/B sliders for a custom
 * color. Avoids any third-party dependency so the FOSS tree stays minimal. The color is kept
 * opaque (alpha forced to 0xFF).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorPicker(
    selectedColor: Int,
    onColorChange: (Int) -> Unit,
) {
    val color = Color(selectedColor or 0xFF000000.toInt())
    val emit: (Color) -> Unit = { onColorChange(it.copy(alpha = 1f).toArgb()) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PRESETS.forEach { (preset, nameRes) ->
                val opaque = preset or 0xFF000000.toInt()
                Swatch(
                    color = Color(opaque),
                    name = stringResource(nameRes),
                    selected = opaque == (selectedColor or 0xFF000000.toInt()),
                    onClick = { onColorChange(opaque) },
                )
            }
        }
        ChannelSlider("R", color.red) { emit(color.copy(red = it)) }
        ChannelSlider("G", color.green) { emit(color.copy(green = it)) }
        ChannelSlider("B", color.blue) { emit(color.copy(blue = it)) }
    }
}

@Composable
private fun Swatch(color: Color, name: String, selected: Boolean, onClick: () -> Unit) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(color)
            .border(if (selected) 3.dp else 1.dp, borderColor, CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name },
    )
}

@Composable
private fun ChannelSlider(label: String, value: Float, onChange: (Float) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "$label ${(value * 255).roundToInt()}",
            modifier = Modifier.width(48.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        Slider(value = value, onValueChange = onChange, valueRange = 0f..1f, modifier = Modifier.weight(1f))
    }
}
