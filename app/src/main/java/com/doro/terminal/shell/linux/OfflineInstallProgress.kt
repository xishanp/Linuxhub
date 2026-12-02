package com.doro.terminal.shell.linux

internal data class OfflineInstallAction(
    val packageName: String,
    val phase: Phase,
    /** 这条包在整层清单里的序号；收尾配置阶段没有序号，为 null。 */
    val index: Int? = null,
    /** 这一层的包总数；只有 BEGIN 行带。 */
    val total: Int? = null,
) {
    enum class Phase { INSTALLING, CONFIGURING, REFRESHING }

    /** dpkg reports the architecture while configuring, but unpacking omits it. */
    val packageKey: String
        get() = packageName.substringBefore(':')

    val countsAsProcessedPackage: Boolean
        get() = phase == Phase.INSTALLING || phase == Phase.CONFIGURING
}

/** Converts dpkg output into a concise status line suitable for the setup screen. */
internal object OfflineInstallProgress {
    private val packageAction = Regex(
        """^\s*(Unpacking|Setting up|Processing triggers for)\s+([^\s(]+).*""",
    )
    private val sequencedBegin = Regex("""^(\d+)/(\d+)\s+(.+)$""")
    private val sequencedConfigure = Regex("""^收尾\s+(.+)$""")

    fun parse(line: String): OfflineInstallAction? {
        if (line.startsWith("HUSK_DPKG_PENDING ")) return null
        // 我们自己打的行：`HUSK_DPKG_BEGIN 12/729 xxx.deb`、`HUSK_DPKG_CONFIGURE 收尾 pkg`。
        // 带上序号，界面才能回答「这是第几个、后面还有几个」。
        if (line.startsWith("HUSK_DPKG_BEGIN ")) {
            val rest = line.removePrefix("HUSK_DPKG_BEGIN ").trim()
            val seq = sequencedBegin.find(rest)
            return if (seq != null) {
                OfflineInstallAction(
                    packageName = seq.groupValues[3].trim(),
                    phase = OfflineInstallAction.Phase.INSTALLING,
                    index = seq.groupValues[1].toIntOrNull(),
                    total = seq.groupValues[2].toIntOrNull(),
                )
            } else {
                OfflineInstallAction(rest, OfflineInstallAction.Phase.INSTALLING)
            }
        }
        if (line.startsWith("HUSK_DPKG_CONFIGURE ")) {
            val rest = line.removePrefix("HUSK_DPKG_CONFIGURE ").trim()
            // 新格式：`12/729 pkg`（收尾逐包配置，界面要能说「第几个」）。
            val seq = sequencedBegin.find(rest)
            if (seq != null && seq.groupValues[3].isNotBlank()) {
                return OfflineInstallAction(
                    packageName = seq.groupValues[3].trim(),
                    phase = OfflineInstallAction.Phase.CONFIGURING,
                    index = seq.groupValues[1].toIntOrNull(),
                    total = seq.groupValues[2].toIntOrNull(),
                )
            }
            val name = sequencedConfigure.find(rest)?.groupValues?.get(1) ?: rest
            return OfflineInstallAction(name.trim(), OfflineInstallAction.Phase.CONFIGURING)
        }
        val match = packageAction.find(line) ?: return null
        val action = match.groupValues[1]
        val packageName = match.groupValues[2]
        val phase = when (action) {
            "Setting up" -> OfflineInstallAction.Phase.CONFIGURING
            "Unpacking" -> OfflineInstallAction.Phase.INSTALLING
            else -> OfflineInstallAction.Phase.REFRESHING
        }
        return OfflineInstallAction(packageName, phase)
    }

    fun totalFrom(line: String): Int? {
        if (!line.startsWith("HUSK_DPKG_TOTAL ")) return null
        return line.removePrefix("HUSK_DPKG_TOTAL ").trim().toIntOrNull()
    }

    fun message(
        action: OfflineInstallAction?,
        totalPackages: Int,
        processedPackages: Int,
    ): String {
        val prefix = when (action?.phase) {
            OfflineInstallAction.Phase.CONFIGURING -> "正在配置"
            OfflineInstallAction.Phase.INSTALLING -> "正在安装"
            OfflineInstallAction.Phase.REFRESHING -> "正在刷新"
            null -> "正在配置桌面和系统组件"
        }
        val packageName = action?.packageName?.let { " $it" }.orEmpty()
        val seq = action?.index?.let { index ->
            val of = action.total ?: totalPackages
            "（第 $index/$of 个）"
        }
        val counter = if (seq == null && totalPackages > 0) {
            "（$processedPackages/$totalPackages）"
        } else {
            seq.orEmpty()
        }
        return "$prefix$packageName$counter"
    }
}
