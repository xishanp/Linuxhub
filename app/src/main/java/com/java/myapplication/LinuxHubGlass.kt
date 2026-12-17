package com.java.myapplication

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.lotus.liquidglass.LiquidGlassSurface

/**
 * 全应用唯一一处液态玻璃参数。
 *
 * 之前每个页面各写一套 `strength / rimAlpha / elevation`（0.54～0.70、0.50～0.82、4～8dp，
 * 一共十来个版本），同样的材质在不同页面手感完全不同。现在只有这里定义：
 * 任何地方要玻璃，就 `GlassPane { }`，不要再直接调 LiquidGlassSurface。
 */
internal object GlassStyle {
    /** 表面强度：越高越"磨砂"，越低越透。 */
    const val strength = 0.62f

    /** 边缘高光的亮度。 */
    const val rimAlpha = 0.70f

    /** 投影高度。 */
    val elevation = 8.dp

    /**
     * 面板本身的底色。默认**透明** —— 这是"液态玻璃"和"白卡片"的唯一区别：
     * 之前没传这个参数，库给的是白色，所以不管怎么调强度，看着都是一张白卡。
     */
    val surfaceTint = Color.Transparent

    /** 常规卡片圆角。 */
    val cardShape: Shape = RoundedCornerShape(26.dp)

    /** 弹层（在选择项之上再悬浮一层，用同一个材质，不另立一套）。 */
    val scrim = Color(0x1F000000)
}

@Composable
internal fun GlassPane(
    modifier: Modifier = Modifier,
    shape: Shape = GlassStyle.cardShape,
    strength: Float = GlassStyle.strength,
    surfaceTint: Color = GlassStyle.surfaceTint,
    /**
     * 0.dp = 不投影。
     *
     * Compose 的 `shadow(clip = false)` 阴影会从**透明表面内部**透出来，实测把按钮内部
     * 压暗约 4/255（255 → 251），在纯白背景上看起来就是"按钮自带一层灰底"。
     * 液态玻璃不该有底色，所以玻璃按钮一律 elevation = 0。
     */
    elevation: Dp = GlassStyle.elevation,
    blurRadius: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    if (blurRadius > 0.dp) {
        Box(
            modifier = modifier.glassPanel(
                shape = shape,
                strength = strength,
                tint = surfaceTint.takeIf { it != Color.Transparent },
                elevation = elevation,
                rimAlpha = GlassStyle.rimAlpha,
                veil = 1f,
                blurRadius = blurRadius,
            ),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    } else {
        LiquidGlassSurface(
            modifier = modifier,
            shape = shape,
            strength = strength,
            rimAlpha = GlassStyle.rimAlpha,
            elevation = elevation,
            surfaceTint = surfaceTint,
        ) {
            content()
        }
    }
}

/**
 * 玻璃弹层。
 *
 * 关键：**必须画在 LiquidGlassScene 的 overlay 层里**。
 *
 * 这个库的玻璃不是"实时模糊背后的像素"，而是拿 `LiquidGlassScene` 录下来的图层当底片：
 * - page 层的玻璃，底片只有 background（那张白渐变）→ 所以放在 page 里的弹窗永远是白卡，
 *   而且会把底下的列表整块盖住。之前就是这样。
 * - overlay 层的玻璃，底片是 background + page 合成 → 才是真的"透出下面的内容"。
 *
 * 所以这里不直接就地渲染，而是把卡片注册到 [ModalHost]，由 MainActivity 的
 * overlay 层统一画出来。`Dialog` / `Popup` 也不行——独立窗口采不到底片。
 */
internal class ModalEntry(val render: @Composable () -> Unit)

internal object ModalHost {
    val stack = mutableStateListOf<ModalEntry>()
}

@Composable
internal fun GlassDialog(
    onDismiss: () -> Unit,
    strength: Float = GlassStyle.strength,
    blurRadius: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dismissState = rememberUpdatedState(onDismiss)
    val strengthState = rememberUpdatedState(strength)
    val blurState = rememberUpdatedState(blurRadius)
    val contentState = rememberUpdatedState(content)
    DisposableEffect(Unit) {
        val entry = ModalEntry {
            GlassDialogBody(
                onDismiss = { dismissState.value() },
                strength = strengthState.value,
                blurRadius = blurState.value,
            ) {
                contentState.value.invoke(this)
            }
        }
        ModalHost.stack.add(entry)
        onDispose { ModalHost.stack.remove(entry) }
    }
}

@Composable
internal fun GlassDialogHost() {
    ModalHost.stack.lastOrNull()?.render()
}

@Composable
private fun GlassDialogBody(
    onDismiss: () -> Unit,
    strength: Float,
    blurRadius: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val noRipple = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GlassStyle.scrim)
            .clickable(interactionSource = noRipple, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = 26.dp)
                .widthIn(max = 380.dp)
                .clickable(interactionSource = noRipple, indication = null) {},
        ) {
            GlassPane(
                modifier = Modifier.fillMaxWidth(),
                strength = strength,
                blurRadius = blurRadius,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * 浮空控件槽位 —— 和弹层同一个道理，必须画在 overlay 层。
 *
 * page 层的玻璃采样的是 background 那层的底片，页内自己的卡片它看不见，
 * 所以放在 page 里的按钮永远是一张"白卡"（用户原话：不透、下面还有一层底）。
 * 注册到 overlay 之后，底片是 background + page 的合成，按钮才真的透出下面的内容。
 */
internal class FloatingEntry(val render: @Composable () -> Unit)

internal object FloatingHost {
    val stack = mutableStateListOf<FloatingEntry>()
}

@Composable
internal fun FloatingHostRender() {
    FloatingHost.stack.lastOrNull()?.render()
}

@Composable
internal fun FloatingSlot(content: @Composable () -> Unit) {
    val state = rememberUpdatedState(content)
    DisposableEffect(Unit) {
        val entry = FloatingEntry { state.value() }
        FloatingHost.stack.add(entry)
        onDispose { FloatingHost.stack.remove(entry) }
    }
}
