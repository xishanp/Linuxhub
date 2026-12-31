package com.java.myapplication

import android.os.Build
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 最近一次返回手势来自哪一侧。由 [SwipeBack] 写入，页面转场据此决定父页
 * 从左边还是右边进来；否则右缘侧滑返回时，提交后会突然反方向滑一下。
 */
internal val LocalLinuxHubBackEdge = compositionLocalOf {
    mutableIntStateOf(BackEventCompat.EDGE_LEFT)
}

/**
 * 页面级返回手势。
 *
 * Android 13+ 走系统 Predictive Back：手指从左右边缘拖动时，系统持续把
 * progress 传进来，页面按进度跟手位移、轻微缩小并变淡；松手提交才真正返回，
 * 取消则弹回原位。旧系统/三键导航由 [PredictiveBackHandler] 的普通返回路径兜底，
 * 不依赖系统动画。
 *
 * Android 12 及以下没有预测性返回进度，保留原来的边缘拖动兜底，并补上右缘。
 */
@Composable
internal fun SwipeBack(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val edgePx = with(density) { 30.dp.toPx() }
    val haptics = LocalHapticFeedback.current
    val currentOnBack by rememberUpdatedState(onBack)
    val backEdgeState = LocalLinuxHubBackEdge.current
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var tracking by remember { mutableStateOf(false) }
    var widthPx by remember { mutableFloatStateOf(1f) }
    var hapticFired by remember { mutableStateOf(false) }

    // Android 14+ 才有系统 OnBackAnimationCallback 的 progress 回调：
    // 进度跟手，提交才导航，取消时平滑回弹。
    // Android 13 及以下没有进度 API，保留普通返回兜底 + 下面的应用内边缘拖动。
    if (Build.VERSION.SDK_INT >= 34) {
        PredictiveBackHandler(enabled = true) { backEvents ->
            var committed = false
            try {
                backEvents.collect { event ->
                    backEdgeState.intValue =
                        if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) {
                            BackEventCompat.EDGE_RIGHT
                        } else {
                            BackEventCompat.EDGE_LEFT
                        }
                    progress.snapTo(event.progress.coerceIn(0f, 1f))
                }
                committed = true
                currentOnBack()
            } finally {
                if (!committed) {
                    if (progress.value > 0f) {
                        withContext(NonCancellable) {
                            progress.animateTo(
                                0f,
                                spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                            )
                        }
                    }
                    backEdgeState.intValue = BackEventCompat.EDGE_LEFT
                }
            }
        }
    } else {
        BackHandler { currentOnBack() }
    }

    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    val direction =
                        if (backEdgeState.intValue == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    translationX = direction * p * size.width * 0.36f
                    val scale = 1f - 0.05f * p
                    scaleX = scale
                    scaleY = scale
                    alpha = 1f - 0.10f * p
                }
                .pointerInput(widthPx) {
                    if (Build.VERSION.SDK_INT >= 34) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { start ->
                            val edge = when {
                                start.x <= edgePx -> BackEventCompat.EDGE_LEFT
                                start.x >= widthPx - edgePx -> BackEventCompat.EDGE_RIGHT
                                else -> -1
                            }
                            tracking = edge != -1
                            if (tracking) {
                                backEdgeState.intValue = edge
                                hapticFired = false
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            if (!tracking) return@detectHorizontalDragGestures
                            change.consume()
                            val direction =
                                if (backEdgeState.intValue == BackEventCompat.EDGE_RIGHT) -1f else 1f
                            val next = (progress.value + direction * dragAmount / widthPx)
                                .coerceIn(0f, 1f)
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                progress.snapTo(next)
                            }
                            if (!hapticFired && next >= 0.22f) {
                                hapticFired = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                        onDragEnd = {
                            if (!tracking) return@detectHorizontalDragGestures
                            tracking = false
                            if (progress.value >= 0.25f) {
                                scope.launch {
                                    progress.animateTo(1f, tween(140))
                                    currentOnBack()
                                }
                            } else {
                                scope.launch {
                                    progress.animateTo(
                                        0f,
                                        spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                    backEdgeState.intValue = BackEventCompat.EDGE_LEFT
                                }
                            }
                        },
                        onDragCancel = {
                            if (tracking) {
                                tracking = false
                                scope.launch {
                                    progress.animateTo(
                                        0f,
                                        spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                    backEdgeState.intValue = BackEventCompat.EDGE_LEFT
                                }
                            }
                        },
                    )
                },
        ) {
            content()
        }
    }
}
