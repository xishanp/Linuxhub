package com.doro.terminal.shell.linux

/**
 * Generic Desktop Entry and MIME-association helpers used by the GNOME
 * desktop path. No desktop-environment-specific launcher or session logic
 * belongs here.
 */
internal object DesktopEntrySupport {
    fun setDesktopKey(content: String, key: String, value: String): String {
        val property = Regex("""(?m)^${Regex.escape(key)}=.*$""")
        val replacement = "$key=$value"
        val updated = if (property.containsMatchIn(content)) {
            property.replace(content, replacement)
        } else {
            content.trimEnd() + "\n$replacement\n"
        }
        return if (updated.endsWith('\n')) updated else updated + "\n"
    }

    /**
     * Replaces a key only inside one Desktop Entry section. Chrome exposes
     * extra actions such as "new-window" and "new-private-window"; replacing
     * every Exec= line would erase --incognito and turn every action into a
     * normal launch.
     */
    private fun setDesktopSectionKey(
        content: String,
        sectionName: String,
        key: String,
        value: String,
    ): String {
        val lines = content.lines().toMutableList()
        var currentSection = ""
        var targetStart = -1
        var targetEnd = lines.size
        var replaced = false

        lines.forEachIndexed { index, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                if (currentSection == sectionName && !replaced) targetEnd = index
                currentSection = trimmed.removePrefix("[").removeSuffix("]")
                if (currentSection == sectionName) targetStart = index
                return@forEachIndexed
            }
            if (currentSection == sectionName && line.substringBefore('=').trim() == key) {
                lines[index] = "$key=$value"
                replaced = true
            }
        }

        if (!replaced && targetStart >= 0) {
            lines.add(targetEnd.coerceAtMost(lines.size), "$key=$value")
        } else if (!replaced && sectionName == "Desktop Entry") {
            lines.addAll(0, listOf("[Desktop Entry]", "$key=$value", ""))
        }
        val updated = lines.joinToString("\n")
        return if (updated.endsWith('\n')) updated else updated + "\n"
    }

    fun setDesktopEntryExec(content: String, command: String): String =
        setDesktopSectionKey(content, "Desktop Entry", "Exec", command)

    fun setDesktopActionExec(content: String, action: String, command: String): String =
        setDesktopSectionKey(content, "Desktop Action $action", "Exec", command)

    fun ensureDebMimeAssociations(content: String): String = applyMimeDefaults(
        content,
        linkedMapOf(
            "application/vnd.debian.binary-package" to "linuxhub-deb-installer.desktop;",
            "application/x-deb" to "linuxhub-deb-installer.desktop;",
            "application/x-debian-package" to "linuxhub-deb-installer.desktop;",
        ),
    )

    private fun applyMimeDefaults(
        content: String,
        associations: Map<String, String>,
        overwrite: Boolean = true,
        desktopExists: (String) -> Boolean = { true },
    ): String {
        val lines = content.lines().toMutableList()
        var section = lines.indexOf("[Default Applications]")
        if (section < 0) {
            lines.addAll(0, listOf("[Default Applications]", ""))
            section = 0
        }
        for ((mime, desktop) in associations) {
            val sectionEnd = lines.withIndex()
                .drop(section + 1)
                .firstOrNull { it.value.startsWith("[") && it.value.endsWith("]") }
                ?.index ?: lines.size
            val existing = (section + 1 until sectionEnd).firstOrNull { index ->
                lines[index].substringBefore('=').trim() == mime
            }
            if (existing != null) {
                if (!overwrite) {
                    val current = lines[existing].substringAfter('=', "").trim()
                    val firstHandler = current.split(';').firstOrNull { it.isNotBlank() }?.trim()
                    if (firstHandler != null && desktopExists(firstHandler)) continue
                }
                lines[existing] = "$mime=$desktop"
            } else {
                lines.add(section + 1, "$mime=$desktop")
            }
        }
        return lines.joinToString("\n").trimEnd() + "\n"
    }

    /**
     * Removes obsolete launcher repair artifacts while preserving the command
     * shipped by the package. GPU environment is inherited from the GNOME
     * session, so per-application wrapper prefixes are never added again.
     */
    fun patchDesktop(content: String): String {
        val legacyGpuPrefix = Regex("""^(?:/usr/local/bin/doro-gpu-run\s+)+""")
        return content.lineSequence().joinToString("\n") { originalLine ->
            val trimmed = originalLine.trim()
            val repairedLine = if (
                trimmed.isNotEmpty() &&
                !trimmed.startsWith("#") &&
                !trimmed.startsWith("[") &&
                !trimmed.contains('=')
            ) "Exec=$trimmed" else originalLine
            if (!repairedLine.startsWith("Exec=")) return@joinToString repairedLine
            val command = repairedLine.removePrefix("Exec=")
                .replaceFirst(legacyGpuPrefix, "")
            "Exec=$command"
        }
    }
}
