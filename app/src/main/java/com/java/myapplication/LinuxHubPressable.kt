package com.java.myapplication

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import ai.lotus.liquidglass.LiquidSpringPreset
import ai.lotus.liquidglass.liquidSpring

/**
 * Shared press feedback for dashboard cards.
 *
 * Clickable cards use the normal click semantics. Display-only cards still get the
 * same spring scale without advertising a fake button to accessibility services.
 */
@Composable
internal fun LinuxHubPressable(
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    pressedScale: Float = 0.985f,
    content: @Composable BoxScope.() -> Unit,
) {
    if (isMaterial3Ui) {
        Box(
            modifier = modifier.then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                }
            ),
            content = content,
        )
        return
    }
    val interaction = remember { MutableInteractionSource() }
    val interactionPressed by interaction.collectIsPressedAsState()
    var passivePressed by remember { mutableStateOf(false) }
    val pressed = if (onClick != null) interactionPressed else passivePressed
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = liquidSpring(
            if (pressed) LiquidSpringPreset.Snappy else LiquidSpringPreset.Smooth
        ),
        label = "linuxHubPressScale",
    )
    val glowState = rememberGlassPressGlowState()
    val follow by animateOffsetAsState(
        targetValue = glowState.dragOffset,
        animationSpec = tween(
            durationMillis = if (glowState.pressed) 34 else 260,
            easing = FastOutSlowInEasing,
        ),
        label = "linuxHubFollowOffset",
    )

    val pressModifier = modifier
        .observeGlassPressGlow(glowState)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = follow.x
            translationY = follow.y
        }
        .then(
            if (onClick != null) {
                Modifier.clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
            } else {
                Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        passivePressed = true
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            passivePressed = false
                        }
                    }
                }
            }
        )

    // This Box is the single follow host: its graphics layer moves the glass,
    // text and icon together. Nested glass is told not to translate a second time.
    CompositionLocalProvider(LocalGlassFollowHost provides true) {
        Box(modifier = pressModifier, content = content)
    }
}
