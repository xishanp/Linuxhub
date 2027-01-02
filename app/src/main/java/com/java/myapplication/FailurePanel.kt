package com.java.myapplication

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

/**
 * 全应用统一的报错样式：照 Linux 的 systemd / 紧急模式那套来。
 *
 * 为什么不给一个红叉加一句「出错了」：那样用户只知道坏了，不知道坏在哪、要什么条件、
 * 下一步干嘛。也刻意不做蓝屏那一套 —— 那不是 Linux 的语汇。
 *
 * 结构固定四行：哪坏了 / 为什么 / 需要什么 / 退出码（附标准名）。原始文本可以一键复制。
 */
internal data class FailureReport(
    /** 一句话说清坏了什么，例如「Husk 运行时不满足」。 */
    val headline: String,
    /** 人话原因，一到两行。 */
    val cause: String? = null,
    /** 需要什么条件、或者下一步怎么做。 */
    val needs: String? = null,
    /** 进程退出码（有就写，没有就给 null，不要编）。 */
    val exitCode: Int? = null,
    /** 日志路径，用户能自己去看。 */
    val logPath: String? = null,
    /** 原始文本（堆栈、脚本输出），复制诊断时要带上。 */
    val raw: String? = null,
)

/**
 * 退出码 → 人话。
 *
 * `1` 就是「通用失败」，POSIX 没给它任何具体含义，任何程序失败都可能吐它 —— 所以
 * 「运行时不满足」这类**我们自己的**判定统一用 `69`（EX_UNAVAILABLE），不要再混进 1。
 */
internal object ExitCodes {
    const val RUNTIME_UNAVAILABLE = 69

    fun label(code: Int): String = when (code) {
        1 -> tr(R.string.ui_failure_exit_label_1)
        2 -> tr(R.string.ui_failure_exit_label_2)
        69 -> tr(R.string.ui_failure_exit_label_69)
        124 -> tr(R.string.ui_failure_exit_label_124)
        126 -> tr(R.string.ui_failure_exit_label_126)
        127 -> tr(R.string.ui_failure_exit_label_127)
        130 -> tr(R.string.ui_failure_exit_label_130)
        133 -> tr(R.string.ui_failure_exit_label_133)
        134 -> tr(R.string.ui_failure_exit_label_134)
        137 -> tr(R.string.ui_failure_exit_label_137)
        139 -> tr(R.string.ui_failure_exit_label_139)
        143 -> tr(R.string.ui_failure_exit_label_143)
        159 -> tr(R.string.ui_failure_exit_label_159)
        else -> "$code"
    }

    fun needs(code: Int): String? = when (code) {
        69 -> tr(R.string.ui_failure_needs_69)
        133 -> tr(R.string.ui_failure_needs_133)
        137 -> tr(R.string.ui_failure_needs_137)
        139 -> tr(R.string.ui_failure_needs_139)
        159 -> tr(R.string.ui_failure_needs_159)
        else -> null
    }
}

// Errors can arrive localized from the manager; accept all supported UI languages.
private val exitCodeRegex = Regex(
    "(?i)(?:\u9000\u51fa\u7801\\s*|exit code\\s*|with code\\s*|с кодом\\s*|код выхода\\s*)(-?\\d+)",
)

private fun headlineBeforeExit(text: String): String {
    val delimiters = listOf(
        "\uFF0C\u9000\u51FA\u7801",
        "\uFF08\u9000\u51FA\u7801",
        " (exit code",
        " with code",
        " (\u043A\u043E\u0434 \u0432\u044B\u0445\u043E\u0434\u0430",
        " \u0441 \u043A\u043E\u0434\u043E\u043C",
    )
    var cut = text.length
    delimiters.forEach { delimiter ->
        val index = text.indexOf(delimiter, ignoreCase = true)
        if (index >= 0) cut = minOf(cut, index)
    }
    return text.substring(0, cut)
}

/**
 * 把编译期就写死的错误文本（"GNOME 已退出，退出码 139"、"初始化失败（退出码 69）…"）
 * 翻成一块面板。认不出退出码也不会瞎猜，只把首行当标题、其余当原因。
 */
internal fun failureReportFrom(
    text: String?,
    fallbackHeadline: String = tr(R.string.ui_failure_default_headline),
    logPath: String? = null,
): FailureReport {
    val body = text.orEmpty().trim()
    if (body.isEmpty()) return FailureReport(headline = fallbackHeadline, logPath = logPath)
    val code = exitCodeRegex.find(body)?.groupValues?.getOrNull(1)?.toIntOrNull()
    val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val headline = lines.firstOrNull()
        ?.let(::headlineBeforeExit)
        ?.takeIf { it.isNotBlank() }
        ?: fallbackHeadline
    val cause = lines.drop(1).take(3).joinToString("\n").ifBlank { null }
    return FailureReport(
        headline = headline,
        cause = cause,
        needs = code?.let { ExitCodes.needs(it) },
        exitCode = code,
        logPath = logPath,
        raw = body,
    )
}

/** 把面板内容拼成一段能直接贴给人和 Agent 的纯文本。 */
internal fun FailureReport.toPlainText(): String = buildString {
    appendLine("[FAILED] $headline")
    cause?.let { appendLine("  " + it.replace("\n", "\n  ")) }
    needs?.let { appendLine(tr(R.string.ui_failure_plain_needs, it)) }
    exitCode?.let { appendLine(tr(R.string.ui_failure_plain_exit_code, ExitCodes.label(it))) }
    logPath?.let { appendLine(tr(R.string.ui_failure_plain_log, it)) }
}

@Composable
internal fun FailurePanel(
    report: FailureReport,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF141417), shape)
            .border(1.dp, Color(0x26FFFFFF), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row {
            Text(
                text = "[FAILED]",
                color = Color(0xFFE01B24),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = report.headline,
                color = Color(0xFFF2F2F4),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
        }
        report.cause?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = it,
                color = Color(0xFFB9B9C0),
                fontSize = 11.sp,
                lineHeight = 17.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        report.needs?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = tr(R.string.ui_failure_needs, it),
                color = Color(0xFFB9B9C0),
                fontSize = 11.sp,
                lineHeight = 17.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        report.exitCode?.let {
            Text(
                text = tr(R.string.ui_failure_exit_code, ExitCodes.label(it)),
                color = Color(0x8FFFFFFF),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        report.logPath?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = tr(R.string.ui_failure_log, it),
                color = Color(0x8FFFFFFF),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PanelButton(tr(R.string.ui_failure_copy_diagnostics)) { copyFailure(context, report) }
            onRetry?.let { PanelButton(tr(R.string.ui_failure_retry), primary = true, onClick = it) }
            onBack?.let { PanelButton(tr(R.string.ui_failure_back), onClick = it) }
        }
    }
}

@Composable
private fun PanelButton(text: String, primary: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Text(
        text = text,
        modifier = Modifier
            .background(if (primary) Color(0xFFE01B24) else Color(0x1FFFFFFF), shape)
            .border(1.dp, if (primary) Color.Transparent else Color(0x33FFFFFF), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        color = Color(0xFFF2F2F4),
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
    )
}

internal fun copyFailure(context: Context, report: FailureReport) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(tr(R.string.ui_failure_clip_label), report.toPlainText()))
}
