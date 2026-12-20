@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ghosticus.vectorlayers.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale

fun Int.toColor() = Color(0xff000000.toInt() or this)
fun Int.hex() = "#" + toString(16).padStart(6, '0').uppercase(Locale.ROOT)

/** Light gray checkerboard that marks transparent areas, in the current draw space. */
fun DrawScope.checkerboard(width: Float, height: Float, cell: Float) {
    clipRect(0f, 0f, width, height) {
        drawRect(Color(0xFFF4F4F4), Offset.Zero, Size(width, height))
        val light = Color(0xFFDCDCDC)
        var y = 0f
        var row = 0
        while (y < height) {
            var x = if (row % 2 == 0) 0f else cell
            while (x < width) {
                drawRect(light, Offset(x, y), Size(cell, cell))
                x += cell * 2
            }
            y += cell
            row++
        }
    }
}

@Composable
fun Swatch(rgb: Int, modifier: Modifier = Modifier, size: Dp = 28.dp, onClick: (() -> Unit)? = null, description: String? = null) {
    val base = modifier
        .size(size)
        .clip(CircleShape)
        .background(rgb.toColor())
        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), CircleShape)
        .semantics { contentDescription = description ?: "Color ${rgb.hex()}" }
    Box(if (onClick != null) base.clickable(onClick = onClick) else base)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 20.dp, bottom = 8.dp))
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 6.dp))
}

@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, enabled: (T) -> Boolean = { true }) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                enabled = enabled(option),
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {},
                label = { Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            )
        }
    }
}

@Composable
fun LabeledSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, display: (Float) -> String,
    onChange: (Float) -> Unit, steps: Int = 0, help: String? = null
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(display(value), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range, steps = steps,
            modifier = Modifier.semantics { contentDescription = label })
        if (help != null) Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val presetColors = listOf(
    0x1c1b19, 0x3d3a35, 0x7b776e, 0xbdb8ae, 0xffffff, 0x5b3a24, 0x8a5a3b, 0xc9a27a,
    0xb3261e, 0xe0602b, 0xf2b544, 0xf6e27a, 0x2e7d32, 0x1f5f58, 0x2f5fd0, 0x7b4bb3
)

/** Hex entry plus RGB sliders and a few swatches, including the project's own colors. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorPickerDialog(title: String, initial: Int, suggestions: List<Int> = emptyList(), onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    var rgb by rememberSaveable { mutableIntStateOf(initial) }
    var text by rememberSaveable { mutableStateOf(initial.hex()) }
    fun set(value: Int) {
        rgb = value
        text = value.hex()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(rgb.toColor())
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)))
                    Spacer(Modifier.width(16.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { value ->
                            text = value.take(7)
                            val clean = value.trim().removePrefix("#")
                            if (clean.length == 6) clean.toIntOrNull(16)?.let { rgb = it }
                        },
                        label = { Text("Hex") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
                    )
                }
                for ((index, name) in listOf("Red", "Green", "Blue").withIndex()) {
                    val shift = 16 - index * 8
                    val channel = rgb shr shift and 255
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name.take(1), modifier = Modifier.width(20.dp), style = MaterialTheme.typography.labelLarge)
                        Slider(value = channel.toFloat(), valueRange = 0f..255f,
                            onValueChange = { set((rgb and (255 shl shift).inv()) or (it.toInt().coerceIn(0, 255) shl shift)) },
                            modifier = Modifier.weight(1f).semantics { contentDescription = name })
                        Text(channel.toString(), modifier = Modifier.width(36.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    (suggestions + presetColors).distinct().take(24).forEach { c -> Swatch(c, size = 32.dp, onClick = { set(c) }) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(rgb) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun TextInputDialog(title: String, initial: String, confirm: String = "Save", onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    // Start focused with the current text selected, so typing replaces it.
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, selection = TextRange(0, initial.length)))
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = value, onValueChange = { value = if (it.text.length <= 80) it else it.copy(text = it.text.take(80)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (value.text.isNotBlank()) onConfirm(value.text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus))
        },
        confirmButton = { TextButton(onClick = { onConfirm(value.text) }, enabled = value.text.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun ConfirmDialog(title: String, body: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun IconLabel(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
}
