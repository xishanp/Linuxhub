package com.java.myapplication

import com.doro.terminal.shell.tr

import com.doro.terminal.shell.R

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 外观页顶部的全局风格切换。
 *
 * 两套风格共享所有业务页面和功能，只替换材质与组件：
 * 液态玻璃继续走原有玻璃组件；Material 3 走原生 tonal surface / SegmentedButton。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceStyleSelector() {
    val context = LocalContext.current
    SettingSection(tr(R.string.m3_style_section))
    if (isMaterial3Ui) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            AppUiStyle.entries.forEachIndexed { index, style ->
                SegmentedButton(
                    selected = AppUiPreferences.uiStyle == style,
                    onClick = { AppUiPreferences.setUiStyle(context, style) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = AppUiStyle.entries.size,
                    ),
                ) {
                    Text(style.label)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            tr(R.string.m3_style_hint_m3),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    } else {
        GlassPane(
            modifier = Modifier.fillMaxWidth(),
            shape = continuousRoundedShape(22.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppUiStyle.entries.forEach { style ->
                    val selected = AppUiPreferences.uiStyle == style
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(continuousRoundedShape(16.dp))
                            .background(
                                if (selected) AppPalette.selectionFill else Color.Transparent
                            )
                            .clickable { AppUiPreferences.setUiStyle(context, style) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = style.label,
                            color = if (selected) AppPalette.selectionText else AppPalette.ink,
                            fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            tr(R.string.m3_style_hint_liquid),
            color = AppleSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/**
 * M3 模式下的「主题设置」区域，替换液态玻璃模式的背景壁纸区域。
 * 参照 KernelSU 的 Material 主题页：预览、明暗模式、种子色/动态取色。
 */
@Composable
internal fun Material3ThemeSettings() {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f

    SettingSection(tr(R.string.m3_theme_section))
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = scheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                tr(R.string.m3_theme_preview),
                color = scheme.onSurface,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = scheme.surfaceContainerHighest,
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            modifier = Modifier.size(46.dp),
                            shape = CircleShape,
                            color = scheme.primary,
                            contentColor = scheme.onPrimary,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("M3", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Material 3",
                                color = scheme.onSurface,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                tr(R.string.m3_theme_summary, AppUiPreferences.themeColor.label, if (dark) tr(R.string.m3_dark) else tr(R.string.m3_light)),
                                color = scheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            shape = RoundedCornerShape(100),
                            color = scheme.primary,
                            contentColor = scheme.onPrimary,
                        ) {
                            Text(
                                tr(R.string.m3_button_primary),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(100),
                            color = scheme.secondaryContainer,
                            contentColor = scheme.onSecondaryContainer,
                        ) {
                            Text(
                                tr(R.string.m3_button_secondary),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    SettingSection(tr(R.string.m3_section_mode))
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppThemeMode.entries.forEach { mode ->
                FilterChip(
                    selected = AppUiPreferences.themeMode == mode,
                    onClick = { AppUiPreferences.setThemeMode(context, mode) },
                    label = { Text(mode.label) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    SettingSection(tr(R.string.m3_section_color))
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AppThemeColor.entries.forEach { color ->
                    val selected = AppUiPreferences.themeColor == color
                    val previewBrush = if (color == AppThemeColor.Dynamic) {
                        Brush.sweepGradient(
                            listOf(
                                Color(0xFF6750A4),
                                Color(0xFF0B57D0),
                                Color(0xFF2E7D32),
                                Color(0xFFB26A00),
                                Color(0xFFA83E6B),
                                Color(0xFF6750A4),
                            )
                        )
                    } else {
                        Brush.linearGradient(listOf(Color(color.seedArgb), Color(color.seedArgb)))
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { AppUiPreferences.setThemeColor(context, color) }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(previewBrush)
                                .then(
                                    if (selected) {
                                        Modifier.border(3.dp, scheme.onSurface, CircleShape)
                                    } else {
                                        Modifier
                                    }
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected) {
                                Text(
                                    "✓",
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        Spacer(Modifier.height(5.dp))
                        Text(
                            color.label,
                            color = if (selected) scheme.primary else scheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                tr(R.string.m3_color_hint),
                color = scheme.onSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
        }
    }
}

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
