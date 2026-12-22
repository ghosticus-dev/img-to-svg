@file:OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import dev.ghosticus.vectorlayers.desktop.platform.isMac
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

fun Int.toColor() = Color(0xff000000.toInt() or this)
fun Int.hex() = "#" + toString(16).padStart(6, '0').uppercase(Locale.ROOT)

/** Checkerboard behind transparent areas, in the current coordinate space. */
fun DrawScope.checkerboard(left: Float, top: Float, right: Float, bottom: Float, cell: Float) {
    drawRect(Color(0xFFF7F7F7), Offset(left, top), Size(right - left, bottom - top))
    val dark = Color(0xFFE2E2E2)
    var j = kotlin.math.floor(top / cell).toInt()
    while (j * cell < bottom) {
        var i = kotlin.math.floor(left / cell).toInt()
        if ((i + j) % 2 != 0) i++
        while (i * cell < right) {
            val x = maxOf(left, i * cell); val y = maxOf(top, j * cell)
            val x2 = minOf(right, (i + 1) * cell); val y2 = minOf(bottom, (j + 1) * cell)
            if (x2 > x && y2 > y) drawRect(dark, Offset(x, y), Size(x2 - x, y2 - y))
            i += 2
        }
        j++
    }
}

/** An icon button with a hover tooltip that names the action and its shortcut. */
@Composable
fun ToolButton(icon: ImageVector, label: String, shortcut: String? = null, enabled: Boolean = true,
               selected: Boolean = false, tint: Color? = null, onClick: () -> Unit) {
    Tip(if (shortcut != null) "$label  ($shortcut)" else label) {
        IconButton(onClick = onClick, enabled = enabled,
            modifier = Modifier.size(36.dp).then(if (selected) Modifier.clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.primaryContainer) else Modifier)) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp),
                tint = tint ?: if (selected) MaterialTheme.colorScheme.onPrimaryContainer else LocalContentColor.current)
        }
    }
}

/**
 * A click that reports the selection modifiers held with it: Ctrl (Cmd on macOS) to toggle one item
 * and Shift to extend a range. They are read from the pointer event itself.
 */
@Composable
fun Modifier.selectable(onDoubleClick: (() -> Unit)? = null, onClick: (toggle: Boolean, range: Boolean) -> Unit): Modifier {
    val keys = remember { BooleanArray(2) }
    return pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type != PointerEventType.Press) continue
                keys[0] = if (isMac) event.keyboardModifiers.isMetaPressed else event.keyboardModifiers.isCtrlPressed
                keys[1] = event.keyboardModifiers.isShiftPressed
            }
        }
    }.combinedClickable(onDoubleClick = onDoubleClick) {
        onClick(keys[0], keys[1])
        keys.fill(false) // a later keyboard activation has no pointer modifiers
    }
}

@Composable
fun Tip(text: String, content: @Composable () -> Unit) {
    TooltipArea(
        tooltip = {
            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 4.dp) {
                Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            }
        },
        delayMillis = 450,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(8.dp, 16.dp))
    ) { content() }
}

@Composable
fun Swatch(rgb: Int, modifier: Modifier = Modifier, size: Dp = 22.dp, onClick: (() -> Unit)? = null, description: String? = null) {
    val base = modifier.size(size).clip(RoundedCornerShape(5.dp)).background(rgb.toColor())
        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(5.dp))
        .semantics { if (description != null) contentDescription = "$description ${rgb.hex()}" }
    Box(if (onClick != null) base.clickable(onClick = onClick) else base)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(Locale.ROOT), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 16.dp, bottom = 6.dp))
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = 4.dp))
}

@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit,
                  enabled: Boolean = true, modifier: Modifier = Modifier) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(selected = option == selected, onClick = { onSelect(option) }, enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(i, options.size), icon = {},
                label = { Text(label(option), maxLines = 1, softWrap = false,
                    style = if (options.size > 3) MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp) else MaterialTheme.typography.labelMedium) },
                contentPadding = PaddingValues(horizontal = 6.dp))
        }
    }
}

@Composable
fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, format: (Float) -> String,
                  onChange: (Float) -> Unit, help: String? = null, steps: Int = 0, enabled: Boolean = true) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(format(value), style = Mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps, enabled = enabled,
            modifier = Modifier.height(28.dp).semantics { contentDescription = label })
        if (help != null) Hint(help, Modifier.padding(top = 0.dp))
    }
}

private val presetColors = listOf(
    0x1c1b19, 0x3d3a35, 0x7b776e, 0xbdb8ae, 0xffffff, 0x5b3a24, 0x8a5a3b, 0xc9a27a,
    0xb3261e, 0xe0602b, 0xf2b544, 0xf6e27a, 0x2e7d32, 0x1f5f58, 0x2f5fd0, 0x7b4bb3
)

/** Hex entry, RGB sliders and swatches, including the project's own colors. */
@Composable
fun ColorPickerDialog(title: String, initial: Int, suggestions: List<Int> = emptyList(), onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    var rgb by remember { mutableIntStateOf(initial) }
    var text by remember { mutableStateOf(initial.hex()) }
    fun set(value: Int) { rgb = value; text = value.hex() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.widthIn(min = 360.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(rgb.toColor())
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)))
                    Spacer(Modifier.width(16.dp))
                    OutlinedTextField(value = text, singleLine = true, label = { Text("Hex") },
                        onValueChange = { value ->
                            text = value.take(7)
                            val clean = value.trim().removePrefix("#")
                            if (clean.length == 6) clean.toIntOrNull(16)?.let { rgb = it }
                        },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onPick(rgb) }))
                }
                for ((index, name) in listOf("Red", "Green", "Blue").withIndex()) {
                    val shift = 16 - index * 8
                    val channel = rgb shr shift and 255
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name.take(1), modifier = Modifier.width(20.dp), style = MaterialTheme.typography.labelLarge)
                        Slider(value = channel.toFloat(), valueRange = 0f..255f,
                            onValueChange = { set((rgb and (255 shl shift).inv()) or (it.toInt().coerceIn(0, 255) shl shift)) },
                            modifier = Modifier.weight(1f).semantics { contentDescription = name })
                        Text(channel.toString(), modifier = Modifier.width(36.dp), style = Mono)
                    }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    (suggestions + presetColors).distinct().take(32).forEach { c -> Swatch(c, size = 26.dp, onClick = { set(c) }) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(rgb) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun TextInputDialog(title: String, initial: String, confirm: String = "Save", onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = value, onValueChange = { value = it.copy(text = it.text.take(80)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (value.text.isNotBlank()) onConfirm(value.text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus))
            LaunchedEffect(Unit) { focus.requestFocus() }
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
fun IconLabel(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
}
