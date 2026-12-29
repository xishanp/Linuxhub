package com.java.myapplication

import com.doro.terminal.shell.tr

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.doro.terminal.shell.R

/**
 * Material 3 全应用外壳。
 *
 * 和液态玻璃壳共用同一份页面内容与业务回调，只替换：
 * - 背景：M3 纯色 tonal surface，不铺壁纸、不铺水印；
 * - 导航：手机用 NavigationBar，平板用左侧 NavigationRail；
 *   均为 首页 / 终端 / 传输 / 设置 四个入口。
 *
 * 页面内部仍复用既有页面、ViewModel/状态和业务动作。
 */
@Composable
internal fun Material3AppScaffold(
    showNavigation: Boolean,
    destination: AppleDockDestination?,
    onHome: () -> Unit,
    onTerminal: () -> Unit,
    onTransfer: () -> Unit,
    onSettings: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val tablet = maxWidth >= 720.dp
            if (tablet && showNavigation) {
                Row(Modifier.fillMaxSize()) {
                    Material3NavigationRail(
                        destination = destination,
                        onHome = onHome,
                        onTerminal = onTerminal,
                        onTransfer = onTransfer,
                        onSettings = onSettings,
                    )
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        content()
                    }
                }
            } else if (showNavigation && destination == AppleDockDestination.TERMINAL) {
                // 终端要和液态玻璃一样铺满整屏：底栏只叠在上面，不能把终端高度压掉。
                Box(Modifier.fillMaxSize()) {
                    content()
                    Material3NavigationBar(
                        destination = destination,
                        onHome = onHome,
                        onTerminal = onTerminal,
                        onTransfer = onTransfer,
                        onSettings = onSettings,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        content()
                    }
                    if (showNavigation) {
                        Material3NavigationBar(
                            destination = destination,
                            onHome = onHome,
                            onTerminal = onTerminal,
                            onTransfer = onTransfer,
                            onSettings = onSettings,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Material3NavigationBar(
    destination: AppleDockDestination?,
    onHome: () -> Unit,
    onTerminal: () -> Unit,
    onTransfer: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationBar(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
    ) {
        NavigationBarItem(
            selected = destination == AppleDockDestination.HOME,
            onClick = onHome,
            icon = {
                Icon(
                    painter = painterResource(
                        if (destination == AppleDockDestination.HOME) R.drawable.ic_msg_home_filled
                        else R.drawable.ic_msg_home
                    ),
                    contentDescription = null,
                )
            },
            label = { Text(tr(R.string.m3_tab_home)) },
        )
        NavigationBarItem(
            selected = destination == AppleDockDestination.TERMINAL,
            onClick = onTerminal,
            icon = {
                Icon(
                    painter = painterResource(
                        if (destination == AppleDockDestination.TERMINAL) R.drawable.ic_msg_terminal_filled
                        else R.drawable.ic_msg_terminal
                    ),
                    contentDescription = null,
                )
            },
            label = { Text(tr(R.string.m3_tab_terminal)) },
        )
        NavigationBarItem(
            selected = destination == AppleDockDestination.TRANSFER,
            onClick = onTransfer,
            icon = {
                Icon(
                    painter = painterResource(R.drawable.ic_msg_transfer),
                    contentDescription = null,
                )
            },
            label = { Text(tr(R.string.m3_tab_transfer)) },
        )
        NavigationBarItem(
            selected = destination == AppleDockDestination.SETTINGS,
            onClick = onSettings,
            icon = {
                Icon(
                    painter = painterResource(
                        if (destination == AppleDockDestination.SETTINGS) R.drawable.ic_msg_settings_filled
                        else R.drawable.ic_msg_settings
                    ),
                    contentDescription = null,
                )
            },
            label = { Text(tr(R.string.m3_tab_settings)) },
        )
    }
}

@Composable
private fun Material3NavigationRail(
    destination: AppleDockDestination?,
    onHome: () -> Unit,
    onTerminal: () -> Unit,
    onTransfer: () -> Unit,
    onSettings: () -> Unit,
) {
    NavigationRail(
        modifier = Modifier.fillMaxHeight(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        header = {
            Image(
                painter = painterResource(R.drawable.husk_mark),
                contentDescription = null,
                modifier = Modifier.padding(vertical = 10.dp).size(34.dp),
            )
        },
    ) {
        NavigationRailItem(
            selected = destination == AppleDockDestination.HOME,
            onClick = onHome,
            icon = {
                Icon(
                    painter = painterResource(
                        if (destination == AppleDockDestination.HOME) R.drawable.ic_msg_home_filled
                        else R.drawable.ic_msg_home
                    ),
                    contentDescription = null,
                )
            },
            label = { Text(tr(R.string.m3_tab_home)) },
        )
        NavigationRailItem(
            selected = destination == AppleDockDestination.TERMINAL,
            onClick = onTerminal,
            icon = {
                Icon(
                    painter = painterResource(
                        if (destination == AppleDockDestination.TERMINAL) R.drawable.ic_msg_terminal_filled
                        else R.drawable.ic_msg_terminal
                    ),
                    contentDescription = null,
                )
            },
            label = { Text(tr(R.string.m3_tab_terminal)) },
        )
        NavigationRailItem(
            selected = destination == AppleDockDestination.TRANSFER,
            onClick = onTransfer,
            icon = {
                Icon(
                    painter = painterResource(R.drawable.ic_msg_transfer),
                    contentDescription = null,
                )
            },
            label = { Text(tr(R.string.m3_tab_transfer)) },
        )
        NavigationRailItem(
            selected = destination == AppleDockDestination.SETTINGS,
            onClick = onSettings,
            icon = {
                Icon(
                    painter = painterResource(
                        if (destination == AppleDockDestination.SETTINGS) R.drawable.ic_msg_settings_filled
                        else R.drawable.ic_msg_settings
                    ),
                    contentDescription = null,
                )
            },
            label = { Text(tr(R.string.m3_tab_settings)) },
        )
    }
}
