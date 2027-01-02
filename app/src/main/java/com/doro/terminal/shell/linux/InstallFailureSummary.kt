package com.doro.terminal.shell.linux

import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

internal fun summarizeInstallFailure(message: String, timedOut: Boolean): String {
    val lines = message.lineSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .toList()
    val watchdogAborted = tr(R.string.install_failure_watchdog_aborted)
    if (lines.isEmpty()) {
        return if (timedOut) watchdogAborted else tr(R.string.install_failure_generic)
    }

    val errorMarkers = listOf(
        "error",
        "failed",
        "not found",
        "no space",
        "cannot",
        "denied",
        // Matching tokens for guest/dpkg output, not UI copy: keep the original
        // Chinese words so existing logs are still recognised.
        "\u8d85\u65f6",
        "\u65e0\u8f93\u51fa",
        "\u5931\u8d25",
        "\u7f3a\u5c11",
        "\u043e\u0448\u0438\u0431\u043a\u0430",
        "\u043d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c",
        "\u0441\u0431\u043e\u0439",
        "\u043d\u0435 \u043d\u0430\u0439\u0434\u0435\u043d",
        "\u043d\u0435\u0442 \u043c\u0435\u0441\u0442\u0430",
    )
    val important = lines.filter { line ->
        errorMarkers.any { marker -> line.contains(marker, ignoreCase = true) }
    }.ifEmpty { lines.takeLast(3) }
    val summary = important.takeLast(3).joinToString("\n")
    val alreadyAborted = summary.contains("\u8d85\u65f6") ||
        summary.contains("\u770b\u95e8\u72d7") ||
        (watchdogAborted.isNotEmpty() && summary.contains(watchdogAborted))
    return if (timedOut && !alreadyAborted) {
        "$watchdogAborted\n$summary"
    } else {
        summary
    }.take(480)
}
