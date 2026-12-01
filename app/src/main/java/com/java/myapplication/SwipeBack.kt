package com.java.myapplication

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 从屏幕左缘往右拖，页面跟着手指走；松手时过了四分之一屏（或甩得够快）
 * 就当返回，否则弹回原位。返回后由外面的页面转场接手续航，用户看到的
 * 是「拖到一半松手 → 页面滑走」，不是「点一下突然切页」。
 *
 * 用 layout + translationX 而不是 padding/offset：只挪绘制，不触发子页重组，
 * 桌面预览和长列表拖起来才跟手。
 */
@Composable
internal fun SwipeBack(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val edgePx = with(density) { 30.dp.toPx() }
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var tracking by remember { mutableStateOf(false) }
    var widthPx by remember { mutableStateOf(1f) }

    BoxWithConstraints(modifier.fillMaxSize()) {
        widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        Box(
            Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placeable.place(offset.value.toInt(), 0)
                    }
                }
                .pointerInput(widthPx) {
                    detectHorizontalDragGestures(
                        onDragStart = { start -> tracking = start.x <= edgePx },
                        onHorizontalDrag = { change, dragAmount ->
                            if (!tracking) return@detectHorizontalDragGestures
                            change.consume()
                            scope.launch {
                                offset.snapTo((offset.value + dragAmount).coerceIn(0f, widthPx))
                            }
                        },
                        onDragEnd = {
                            if (tracking) {
                                val far = offset.value > widthPx * 0.25f
                                if (far) {
                                    scope.launch {
                                        offset.animateTo(widthPx, tween(160))
                                        onBack()
                                        offset.snapTo(0f)
                                    }
                                } else {
                                    scope.launch {
                                        offset.animateTo(
                                            0f,
                                            spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                        )
                                    }
                                }
                            }
                            tracking = false
                        },
                        onDragCancel = {
                            tracking = false
                            scope.launch { offset.animateTo(0f, spring()) }
                        },
                    )
                },
        ) {
            content()
        }
    }
}
