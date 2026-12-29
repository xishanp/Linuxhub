package com.doro.terminal.shell.linux

import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

internal data class VendorAppTask(
    val key: String,
    val label: String,
    val packageFiles: List<String>,
)

internal object VendorAppTasks {
    fun parse(text: String): List<VendorAppTask> {
        val tasks = text.lineSequence().mapIndexedNotNull { index, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#')) return@mapIndexedNotNull null
            val columns = line.split('\t', limit = 3)
            require(columns.size == 3) {
                tr(R.string.install_app_tasks_line_malformed, index + 1)
            }
            val key = columns[0].trim()
            val label = columns[1].trim()
            val files = columns[2].trim().split(Regex("\\s+")).filter(String::isNotEmpty)
            require(key.matches(Regex("[a-z0-9][a-z0-9-]*"))) {
                tr(R.string.install_app_tasks_invalid_key, key)
            }
            require(label.isNotBlank() && '\n' !in label && '\r' !in label) {
                tr(R.string.install_app_tasks_invalid_label, label)
            }
            require(files.isNotEmpty()) {
                tr(R.string.install_app_tasks_missing_packages, label)
            }
            files.forEach(::requirePackageFile)
            VendorAppTask(key, label, files)
        }.toList()
        require(tasks.isNotEmpty()) { tr(R.string.install_app_tasks_empty) }
        require(tasks.map(VendorAppTask::key).distinct().size == tasks.size) {
            tr(R.string.install_app_tasks_duplicate_key)
        }
        return tasks
    }

    fun parseDependencies(text: String): List<String> {
        val files = text.lineSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith('#') }
            .onEach(::requirePackageFile)
            .toList()
        require(files.isNotEmpty()) { tr(R.string.install_app_deps_empty) }
        require(files.distinct().size == files.size) {
            tr(R.string.install_app_deps_duplicate)
        }
        return files
    }

    private fun requirePackageFile(value: String) {
        require(
            value.endsWith(".deb") &&
                value.none { it == '/' || it == '\\' || it == '\u0000' || it.isWhitespace() } &&
                value != "." && value != ".."
        ) { tr(R.string.install_app_tasks_invalid_package_name, value) }
    }
}
