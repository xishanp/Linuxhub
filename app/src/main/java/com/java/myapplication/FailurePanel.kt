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
        1 -> "1 · 通用失败（EX_SOFTWARE 级别，具体原因看上面）"
        2 -> "2 · 用法错误"
        69 -> "69 · EX_UNAVAILABLE（运行所需的条件不满足）"
        124 -> "124 · 超时（被看门狗终止）"
        126 -> "126 · 有文件但不可执行"
        127 -> "127 · 找不到命令"
        130 -> "130 · 被 Ctrl-C 中断"
        133 -> "133 · sandbox 未通过（SIGTRAP）"
        134 -> "134 · 断言失败（SIGABRT）"
        137 -> "137 · 被 SIGKILL 强制结束"
        139 -> "139 · 段错误（SIGSEGV）"
        143 -> "143 · 被 SIGTERM 结束"
        159 -> "159 · 撞到 app seccomp（SIGSYS，Bad system call）"
        else -> "$code"
    }

    fun needs(code: Int): String? = when (code) {
        69 -> "这台机器的内核 / 安全策略不满足 Husk 运行时要求"
        133 -> "Chromium 系要有 --no-sandbox；仍失败说明 exec 策略被 NR_EXEC_POLICY_OFF 关了"
        137 -> "多半是内存不够，或者是会话被系统回收"
        139 -> "guest 程序自己崩了，日志里通常有栈"
        159 -> "程序绕过加载器直接跑真 ELF，撞上 app seccomp"
        else -> null
    }
}

private val exitCodeRegex = Regex("""退出码\s*(-?\d+)""")

/**
 * 把编译期就写死的错误文本（"GNOME 已退出，退出码 139"、"初始化失败（退出码 69）…"）
 * 翻成一块面板。认不出退出码也不会瞎猜，只把首行当标题、其余当原因。
 */
internal fun failureReportFrom(
    text: String?,
    fallbackHeadline: String = "出错了",
    logPath: String? = null,
): FailureReport {
    val body = text.orEmpty().trim()
    if (body.isEmpty()) return FailureReport(headline = fallbackHeadline, logPath = logPath)
    val code = exitCodeRegex.find(body)?.groupValues?.getOrNull(1)?.toIntOrNull()
    val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val headline = lines.firstOrNull()
        ?.substringBefore("，退出码")
        ?.substringBefore("（退出码")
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
    needs?.let { appendLine("  需要：" + it) }
    exitCode?.let { appendLine("  退出码 " + ExitCodes.label(it)) }
    logPath?.let { appendLine("  日志：" + it) }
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
                text = "需要：$it",
                color = Color(0xFFB9B9C0),
                fontSize = 11.sp,
                lineHeight = 17.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        report.exitCode?.let {
            Text(
                text = "退出码 " + ExitCodes.label(it),
                color = Color(0x8FFFFFFF),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        report.logPath?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = "日志 $it",
                color = Color(0x8FFFFFFF),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PanelButton("复制诊断") { copyFailure(context, report) }
            onRetry?.let { PanelButton("重试", primary = true, onClick = it) }
            onBack?.let { PanelButton("返回", onClick = it) }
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
    clipboard.setPrimaryClip(ClipData.newPlainText("LinuxHub 错误诊断", report.toPlainText()))
}
