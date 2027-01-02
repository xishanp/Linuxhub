package com.java.myapplication

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

internal const val KEY_ESC = "\u001B"
internal const val KEY_TAB = "\t"
internal const val KEY_PG_UP = "\u001B[5~"
internal const val KEY_PG_DOWN = "\u001B[6~"
internal const val KEY_HOME = "\u001B[H"
internal const val KEY_END = "\u001B[F"
internal const val KEY_UP = "\u001B[A"
internal const val KEY_DOWN = "\u001B[B"
internal const val KEY_LEFT = "\u001B[D"
internal const val KEY_RIGHT = "\u001B[C"

internal fun encodeTerminalText(
    text: String,
    ctrl: Boolean,
    alt: Boolean,
): String {
    if (text.isEmpty()) return text

    val withCtrl =
        if (ctrl && text.length == 1) {
            val upper = text[0].uppercaseChar()
            if (upper in 'A'..'Z') {
                (upper.code - 64).toChar().toString()
            } else {
                text
            }
        } else {
            text
        }

    return if (alt) KEY_ESC + withCtrl else withCtrl
}

@Composable
internal fun TerminalShortcutBar(
    ctrlLocked: Boolean,
    altLocked: Boolean,
    onCtrlChanged: (Boolean) -> Unit,
    onAltChanged: (Boolean) -> Unit,
    onSend: (String) -> Unit,
    onShowKeyboard: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = true,
) {
    var showClipboard by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        AnimatedVisibility(visible = showClipboard) {
            GlassSurface(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                shape = continuousRoundedShape(18.dp),
                strength = GlassStyle.strength,
                surfaceColor = GlassStyle.surfaceTint,
            ) {
                Row(
                    modifier = Modifier.padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ShortcutKey("Copy", tr(R.string.ui_terminal_copy_selection), dark = true) {
                        onCopy()
                        showClipboard = false
                    }
                    ShortcutKey("Paste", tr(R.string.ui_terminal_paste), dark = true) {
                        onPaste()
                        showClipboard = false
                    }
                }
            }
        }

        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = continuousRoundedShape(24.dp),
            strength = GlassStyle.strength,
            surfaceColor = GlassStyle.surfaceTint,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                ShortcutRow {
                    ShortcutKey("Esc", tr(R.string.ui_key_send_escape), dark = true) { onSend(KEY_ESC) }
                    ShortcutKey("Tab", tr(R.string.ui_key_send_tab), dark = true) { onSend(KEY_TAB) }
                    ShortcutKey("PgUp", tr(R.string.ui_terminal_pgup_repeat), repeat = true, dark = true) { onSend(KEY_PG_UP) }
                    ShortcutKey("Home", tr(R.string.ui_terminal_home), dark = true) { onSend(KEY_HOME) }
                    ShortcutKey("▲", tr(R.string.ui_terminal_up_repeat), repeat = true, dark = true) { onSend(KEY_UP) }
                    ShortcutKey("End", tr(R.string.ui_terminal_end), dark = true) { onSend(KEY_END) }
                    ShortcutKey(
                        label = "⋮",
                        description = tr(R.string.ui_terminal_toggle_clipboard),
                        selected = showClipboard,
                        dark = true,
                    ) { showClipboard = !showClipboard }
                }

                ShortcutRow {
                    ShortcutKey(
                        label = "Ctrl",
                        description = tr(R.string.ui_key_ctrl_description),
                        selected = ctrlLocked,
                        dark = true,
                    ) { onCtrlChanged(!ctrlLocked) }
                    ShortcutKey(
                        label = "Alt",
                        description = tr(R.string.ui_key_alt_description),
                        selected = altLocked,
                        dark = true,
                    ) { onAltChanged(!altLocked) }
                    ShortcutKey("PgDn", tr(R.string.ui_terminal_pgdn_repeat), repeat = true, dark = true) { onSend(KEY_PG_DOWN) }
                    ShortcutKey("◀", tr(R.string.ui_terminal_left_repeat), repeat = true, dark = true) { onSend(KEY_LEFT) }
                    ShortcutKey("▼", tr(R.string.ui_terminal_down_repeat), repeat = true, dark = true) { onSend(KEY_DOWN) }
                    ShortcutKey("▶", tr(R.string.ui_terminal_right_repeat), repeat = true, dark = true) { onSend(KEY_RIGHT) }
                    ShortcutKey("⌨", tr(R.string.ui_terminal_show_keyboard), dark = true) { onShowKeyboard() }
                }
            }
        }
    }
}

@Composable
internal fun ShortcutRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
internal fun RowScope.ShortcutKey(
    label: String,
    description: String,
    repeat: Boolean = false,
    selected: Boolean = false,
    dark: Boolean = true,
    onClick: () -> Unit,
) {
    if (isMaterial3Ui) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val haptic = LocalHapticFeedback.current
        val currentOnClick by rememberUpdatedState(onClick)
        val shape = RoundedCornerShape(12.dp)
        val container = when {
            selected -> MaterialTheme.colorScheme.primary
            pressed -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHighest
        }
        val contentColor = if (selected) MaterialTheme.colorScheme.onPrimary
        else MaterialTheme.colorScheme.onSurface
        Box(
            modifier = Modifier
                .weight(1f)
                .height(38.dp)
                .clip(shape)
                .background(container, shape)
                .terminalKeyInput(
                    interaction = interaction,
                    repeat = repeat,
                    onPressChanged = {
                        if (it) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                    onClick = { currentOnClick() },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    role = Role.Button
                    this.selected = selected
                    stateDescription = if (selected) tr(R.string.ui_key_locked) else tr(R.string.ui_key_unlocked)
                    onClick(label = description) {
                        currentOnClick()
                        true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = contentColor,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
            )
        }
        return
    }
    val shape = continuousRoundedShape(12.dp)
    val press = rowPress(
        shape = shape,
        scale = 1.045f,
        strength = GlassStyle.strength,
        dark = dark,
    )
    val haptic = LocalHapticFeedback.current
    val currentOnClick by rememberUpdatedState(onClick)

    Box(
        modifier = Modifier
            .weight(1f)
            .height(38.dp)
            .then(press.modifier)
            .clip(shape)
            .terminalKeyInput(
                interaction = press.interaction,
                repeat = repeat,
                onPressChanged = {
                    if (it) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                onClick = { currentOnClick() },
            )
            .semantics(mergeDescendants = true) {
                contentDescription = description
                role = Role.Button
                this.selected = selected
                stateDescription = if (selected) tr(R.string.ui_key_locked) else tr(R.string.ui_key_unlocked)
                onClick(label = description) {
                    currentOnClick()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = when {
                selected -> Color(0xFFFFFFFF)
                dark -> Color(0xFFD7DAE1)
                else -> Color(0xFFB9BDC4)
            },
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

internal fun Modifier.terminalKeyInput(
    interaction: MutableInteractionSource,
    repeat: Boolean,
    onPressChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
): Modifier = pointerInput(interaction, repeat) {
    var repeated = false
    detectTapGestures(
        onPress = {
            repeated = false
            val press = PressInteraction.Press(Offset.Zero)
            interaction.emit(press)
            onPressChanged(true)
            coroutineScope {
                val repeatJob = if (repeat) launch {
                    delay(380)
                    repeated = true
                    while (isActive) {
                        onClick()
                        delay(75)
                    }
                } else {
                    null
                }
                try {
                    tryAwaitRelease()
                } finally {
                    repeatJob?.cancel()
                    interaction.emit(PressInteraction.Release(press))
                    onPressChanged(false)
                }
            }
        },
        onTap = {
            if (!repeat || !repeated) onClick()
        },
    )
}
