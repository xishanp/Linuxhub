package com.doro.terminal.shell.linux

import android.content.Context
import android.os.Build
import android.os.BatteryManager
import android.os.Environment
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

class LinuxContainerManager(private val context: Context) {
    private val paths = ContainerPaths(context)
    private val husk = HuskRuntime(paths.rootfsDir, paths.baseDir)
    private val audioBridge = ContainerAudioBridge(paths.audioPipe)
    private val virglServer = VirglServerController(context, paths)
    // Bridge process state is shared in the companion object below.
    /** 这一次初始化的进度回调，长步骤心跳要用。 */
    @Volatile private var progressSink: ((InitializationProgress) -> Unit)? = null
    /** 收尾阶段有多少个包没配上（0=全配好）。失败但系统可用时用它给提示。 */
    @Volatile private var partialPackageIssues: Int = 0
    /** 整个部署阶段的清单：729 个系统包之后的每一步都在这张表里，编号连续。 */
    @Volatile private var initTaskList: List<InstallationTaskProgress> = emptyList()


    fun isInitialized(): Boolean = loadConfig()?.initialized == true

    /**
     * Resolves a container-absolute path to the app-owned rootfs without allowing
     * path traversal outside it. Used by LinuxHub desktop helpers.
     */
    fun resolveContainerFile(path: String, mustExist: Boolean = true): File {
        require(path.startsWith('/')) { "容器路径必须是绝对路径" }
        require(path.none { it == '\u0000' || it == '\r' || it == '\n' }) { "容器路径包含非法字符" }
        val root = paths.rootfsDir.canonicalFile
        val candidate = File(root, path.removePrefix("/")).canonicalFile
        val rootPrefix = root.path + File.separator
        require(candidate.path == root.path || candidate.path.startsWith(rootPrefix)) { "容器路径越界" }
        if (mustExist) require(candidate.exists()) { "容器路径不存在: $path" }
        return candidate
    }

    fun loadConfig(): ContainerConfig? {
        if (!paths.configFile.isFile) return null
        return runCatching {
            val values = Properties().apply { paths.configFile.inputStream().use(::load) }
            ContainerConfig(
                distribution = values.getProperty("distribution", "ubuntu"),
                version = values.getProperty("version", "24.04"),
                username = values.getProperty("username"),
                gpuProfile = GpuProfile.fromId(values.getProperty("gpuProfile")),
                initialized = values.getProperty("initialized").toBoolean()
            )
        }.getOrNull()
    }

    /**
     * 729 个系统包之后真正在跑的东西，一项一项列出来。
     * 这些都不是应用包（应用包另有一张 37 项的清单），所以以前它们在界面上是隐身的。
     */
    private val initTaskSteps: List<Pair<String, String>> = listOf(
        "sys-packages" to "系统组件（729 个包）",
        "sys-locale" to "中文语言环境",
        "sys-check" to "桌面完整性校验",
        "sys-icons" to "图标主题",
        "sys-runtime" to "系统运行库",
        "terminal" to "终端组件",
        "apps" to "桌面应用",
        "libs" to "运行库路径",
        "account" to "登录账户",
        "sudo" to "管理员权限",
        "dirs" to "用户目录",
        "debin" to "deb 安装器",
        "browser" to "浏览器",
        "media" to "视频解码",
        "session" to "桌面会话",
        "gpu" to "GPU 线路",
    )

    private fun seedInitTasks() {
        initTaskList = initTaskSteps.map { (key, label) ->
            InstallationTaskProgress(key = key, label = label)
        }
    }

    private fun snapshotTasks(): List<InstallationTaskProgress> = initTaskList

    /** 把某一项标成进行中，并报「第 i/N 项」。 */
    private fun step(key: String, percent: Int, message: String? = null) {
        val sink = progressSink ?: return
        if (initTaskList.isEmpty()) seedInitTasks()
        val now = System.nanoTime() / 1_000_000L
        initTaskList = initTaskList.map {
            when {
                it.key == key -> it.copy(
                    status = InstallationTaskStatus.RUNNING,
                    updatedAtMs = now,
                )
                it.status == InstallationTaskStatus.RUNNING -> it.copy(
                    status = InstallationTaskStatus.SUCCESS,
                    updatedAtMs = now,
                )
                else -> it
            }
        }
        val index = initTaskList.indexOfFirst { it.key == key }
        val total = initTaskList.size
        val label = initTaskList.getOrNull(index)?.label ?: key
        sink(
            createContainerProgress(
                message ?: "第 ${index + 1}/$total 项：正在处理$label",
                percent.coerceIn(0, 99),
                tasks = initTaskList,
            ),
        )
    }

    private fun finishStep(key: String, detail: String? = null) {
        val now = System.nanoTime() / 1_000_000L
        initTaskList = initTaskList.map {
            if (it.key != key) it
            else it.copy(
                status = InstallationTaskStatus.SUCCESS,
                detail = detail ?: it.detail,
                updatedAtMs = now,
            )
        }
    }

    /** 推进度用：让「十几分钟什么都没有」变成每秒都有字。 */
    private fun noteProgress(message: String, percent: Int) {
        progressSink?.invoke(createContainerProgress(message, percent.coerceIn(0, 99)))
    }

    /**
     * 长步骤看门狗。只在**真的没有任何输出**超过 25 秒时，才把当前这一步的
     * 文案后面挂一句「已等待 N 秒」——不编造百分比、不假装有进展。
     * 正常情况下 dpkg 每个包都会打一条 CONFIGURE，轮不到它说话。
     */
    private fun withHeartbeat(label: String, percent: Int, action: () -> Unit) {
        val sink = progressSink
        if (sink == null) {
            action()
            return
        }
        val stop = AtomicBoolean(false)
        val startedAt = SystemClock.elapsedRealtime()
        val heartbeat = Thread {
            while (!stop.get()) {
                runCatching { Thread.sleep(5_000L) }.getOrElse { return@Thread }
                if (stop.get()) return@Thread
                val seconds = (SystemClock.elapsedRealtime() - startedAt) / 1_000L
                if (seconds < 25L) continue
                if (seconds % 25L != 0L) continue
                sink(createContainerProgress("$label（已等待 $seconds 秒）", percent.coerceIn(0, 99)))
            }
        }
        heartbeat.isDaemon = true
        heartbeat.name = "init-heartbeat"
        heartbeat.start()
        try {
            action()
        } finally {
            stop.set(true)
            runCatching { heartbeat.join(500L) }
        }
    }

    fun initialize(
        username: String,
        password: CharArray,
        components: Set<InstallComponent>,
        gpuProfile: GpuProfile = GpuProfile.AUTO,
        onProgress: (InitializationProgress) -> Unit = {}
    ): ContainerConfig {
        require(LinuxAccount.isValidUsername(username)) { "用户名格式无效" }
        require(password.size >= 6) { "密码至少需要六位" }
        check(Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) { "当前仅支持 ARM64 设备" }
        check(!isInitialized()) { "Ubuntu 已经初始化完成" }
        val requestedComponents = components.filter { it.supported }.toSet()
        var state = loadInitializationState()?.takeIf {
            it.username == username && it.gpuProfile == gpuProfile
        } ?: InitializationState(username, requestedComponents, gpuProfile)
        val selected = state.components
        saveInitializationState(state)
        prepareLog()
        appendLog("BUILD apk-mtime=" + runCatching {
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                .format(java.util.Date(File(context.packageCodePath).lastModified()))
        }.getOrDefault("?"))
        progressSink = onProgress
        // A resumed initialization skips every checkpointed step. Runtime
        // assets live inside EXTRACT_SYSTEM, so an APK update that resumes at
        // CREATE_CONTAINER would otherwise keep the old loader/libc/usermgr
        // until a full reset. Deploy them before the resume gate every time.
        if (paths.rootfsDir.isDirectory) {
            ensureHuskRuntime()
            ensureHuskLibraryPath()
        }

        try {
            fun execute(step: InitializationStep, message: String, action: () -> Unit) {
                if (state.completedStep != null && state.completedStep!!.ordinal >= step.ordinal) return
                onProgress(progress(step, message))
                appendLog("START ${step.name}: $message")
                withHeartbeat(message, step.progress, action)
                state = state.copy(completedStep = step, failedMessage = null)
                saveInitializationState(state)
                appendLog("DONE ${step.name}")
            }

            execute(InitializationStep.EXTRACT_SYSTEM, "正在准备系统文件") {
                if (!paths.rootfsReadyMarker.isFile) {
                    paths.rootfsDir.deleteRecursively()
                    verifyAsset(ROOTFS_ASSET, ROOTFS_SHA256)
                    context.assets.open(ROOTFS_ASSET).use { TarGzExtractor.extract(it, paths.rootfsDir) }
                    File(paths.rootfsDir, "etc/dpkg/dpkg.cfg.d/PaxHeaders").deleteRecursively()
                    File(paths.rootfsDir, "etc/dpkg/dpkg.cfg.d/PaxHeaders.0").deleteRecursively()
                    val x11Share = File(paths.rootfsDir, "usr/share/X11")
                    verifyAsset(XKB_ASSET, XKB_SHA256)
                    context.assets.open(XKB_ASSET).use { TarGzExtractor.extract(it, x11Share) }
                    paths.rootfsReadyMarker.writeText("ubuntu-24.04\n")
                }
                installRuntime()
                if (gpuProfile != GpuProfile.SOFTWARE) {
                    installMesaGpuRuntime()
                }
            }
            execute(InitializationStep.CREATE_CONTAINER, "正在安装桌面和常用应用") {
                writeContainerFiles()
                ensureMergedUsrLayout(onProgress)
                installClientExecutables()
                installSystemProfileAssets()
                if (initTaskList.isEmpty()) seedInitTasks()
                step("sys-packages", InitializationProgressPlan.GNOME_PACKAGES_START,
                    "第 1/${initTaskList.size} 项：正在安装 729 个系统组件")
                installGnomePackages(onProgress)
                finishStep("sys-packages")
                step("sys-runtime", InitializationProgressPlan.GNOME_COMPLETE + 3)
                ensureCommonRuntimePackages()
                step("terminal", InitializationProgressPlan.FASTFETCH,
                    "正在准备终端组件")
                installFastfetch(onProgress)
                finishStep("terminal")
                step("apps", InitializationProgressPlan.VENDOR_ARCHIVE_START,
                    "正在安装桌面应用（37 项）")
                // Every user-facing application is a final offline overlay. It
                // is unpacked only after the hardware/system layer is ready.
                installVendorApps(onProgress)
                finishStep("apps")
                // The package set is complete here; let the guest declare its own
                // library directories before anything is started with the loader.
                step("libs", InitializationProgressPlan.VENDOR_COMPLETE)
                ensureHuskLibraryPath()
                finishStep("libs")
            }
            execute(InitializationStep.CREATE_USER, "正在创建登录账户") {
                step("account", InitializationStep.CREATE_USER.progress, "正在创建登录账户")
                runAsRoot(userCreationScript(username, password), "create-user")
                finishStep("account")
            }
            execute(InitializationStep.CONFIGURE_SUDO, "正在设置管理员权限") {
                step("sudo", InitializationStep.CONFIGURE_SUDO.progress, "正在设置管理员权限")
                ensureSudoInstalled(username)
                finishStep("sudo")
            }
            execute(InitializationStep.INITIALIZE_ENVIRONMENT, "正在完成系统设置") {
                step("dirs", 96, "正在写入系统环境配置")
                runAsRoot(environmentScript(username), "initialize-environment")
                step("dirs", 96, "正在创建用户目录")
                ensureUserDirectories(username)
                step("debin", 97, "正在接入 deb 安装器")
                ensureDebPackageInstaller(username)
                // 浏览器以前只挂在 App 启动/进桌面时的 ensureStartupMaintenance 上，
                // 于是「初始化完成」的树里其实没有浏览器，第一次进桌面还得再等几分钟装。
                // 这几步属于最终 overlay，跟 vendor 应用同一层，收在初始化里。
                step("browser", 97, "正在安装浏览器（Firefox）")
                ensureFirefoxProduct()
                step("media", 98, "正在接入浏览器视频解码")
                ensureFirefoxMediaFix()
                removeLegacyChrome()
                // Fresh installs must contain the same GNOME overlay and Ubuntu
                // defaults as an already-initialized container. startDesktop()
                // still refreshes these APK-owned files before every launch.
                step("session", 98, "正在配置桌面会话与 Dock")
                ensureGnomeSessionAssets(username)
            }
            var selectedProfile = gpuProfile
            execute(InitializationStep.SAVE_CONFIGURATION, "正在保存 GPU 线路") {
                // sudo arrived in CONFIGURE_SUDO, i.e. after the scan that ran when
                // the package set was complete, so its RUNPATH directory
                // (/usr/libexec/sudo) was missing from the declaration until the
                // next app start refreshed it. Measured: `sudo` inside a shell said
                // "libsudo_util.so.0: cannot open shared object file" right after
                // INITIALIZATION COMPLETE, and worked after a restart (evidence 143).
                step("libs", 98, "正在声明运行库搜索路径")
                ensureHuskLibraryPath()
                if (gpuProfile != GpuProfile.SOFTWARE) {
                    step("gpu", 99, "正在接入 Mesa 图形驱动")
                    installMesaGpuRuntime()
                }
                step("gpu", 99, "正在接管 GPU 驱动")
                val mode = prepareGpuRuntime(gpuProfile, enabled = true)
                selectedProfile = mode.toProfile()
                appendLog("GPU ROUTE requested=${gpuProfile.id} resolved=${mode.id}")
            }
            if (selectedProfile == GpuProfile.AUTO) {
                selectedProfile = DeviceGpuProbe.detect(paths.rootfsDir).toProfile()
            }
            return ContainerConfig(username = username, gpuProfile = selectedProfile).also {
                saveConfig(it)
                paths.initializationStateFile.delete()
                appendLog("INITIALIZATION COMPLETE")
            }
        } catch (failure: Throwable) {
            state = state.copy(failedMessage = failure.message)
            saveInitializationState(state)
            appendLog("FAILED: ${failure.stackTraceToString()}")
            // 装在内侧沙箱的日志只有 adb/run-as 能看，用户拿不到；失败时复制一份到
            // 下载目录，谁都能直接打开。
            exportInitializationLog()
            throw IllegalStateException("${failure.message ?: "初始化失败"}\n日志：${paths.initializationLogFile.path}", failure)
        } finally {
            progressSink = null
            password.fill('\u0000')
        }
    }
    /**
     * Runs one-time package and profile repairs away from the Compose main
     * thread. Older containers may be missing sudo, so this also repairs the
     * package and root account before a desktop or terminal is used.
     */
    fun prepareContainerRuntime() {
        val config = loadConfig() ?: return
        if (!config.initialized) return
        // Refresh the APK-owned runtime assets first: everything below assumes
        // the guest tools are the ones this build shipped.
        ensureHuskRuntime()
        // APK-owned installer assets are plain file copies and must not depend
        // on slower package maintenance succeeding first.
        ensureDebPackageInstaller(config.username)
        ensureStartupMaintenance(config.username)
        ensureSudoInstalled(config.username)
        ensureHuskLibraryPath()
    }

    private fun ensureSudoInstalled(username: String) {
        val su = File(paths.rootfsDir, "usr/bin/su")
        val sudo = File(paths.rootfsDir, "usr/bin/sudo")
        val passwd = File(paths.rootfsDir, "usr/bin/passwd")
        val shadow = File(paths.rootfsDir, "etc/shadow")
        fun hasSetuid(file: File): Boolean = runCatching {
            file.isFile && (Os.stat(file.path).st_mode and OsConstants.S_ISUID) != 0
        }.getOrDefault(false)
        fun isHuskSuWrapper(file: File): Boolean = runCatching {
            file.isFile && file.length() < 512 && file.readText().contains("husk-su")
        }.getOrDefault(false)
        // sudo 现在有两种合法形态：装好 setuid 的发行版本体，或者指向 husk-su 的包装
        // （HUSK_SUDO=1，见 HuskRuntime.installSuWrappers）。后者才是这棵树里能用的那个。
        fun sudoReady(): Boolean = hasSetuid(sudo) || isHuskSuWrapper(sudo)
        fun rootIsLocked(): Boolean = runCatching {
            val rootHash = shadow.readLines()
                .firstOrNull { it.startsWith("root:") }
                ?.split(':', limit = 3)
                ?.getOrNull(1)
                .orEmpty()
            rootHash.isEmpty() || rootHash.startsWith("*") || rootHash.startsWith("!")
        }.getOrDefault(true)
        if (
            hasSetuid(su) &&
            sudoReady() &&
            hasSetuid(passwd) &&
            !rootIsLocked() &&
            paths.sudoReadyMarker.isFile
        ) return

        synchronized(sudoInstallLock) {
            if (!(sudo.isFile && sudo.canExecute()) && !isHuskSuWrapper(sudo)) {
                verifyAsset(SUDO_PACKAGE_ASSET, SUDO_PACKAGE_SHA256)
                val packageFile = File(paths.rootfsDir, "tmp/$SUDO_PACKAGE_FILE")
                packageFile.parentFile?.mkdirs()
                copyAsset(SUDO_PACKAGE_ASSET, packageFile)
                try {
                    runAsRoot(
                        "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
                            "dpkg --force-confdef --force-confold -i /tmp/$SUDO_PACKAGE_FILE; " +
                            "dpkg --force-confdef --force-confold --configure -a; " +
                            "test -x /usr/bin/sudo",
                        "sudo-package",
                        timeoutMs = COMMAND_TIMEOUT_MS,
                        idleTimeoutMs = COMMAND_IDLE_TIMEOUT_MS,
                    )
                } finally {
                    packageFile.delete()
                }
            }

            runAsRoot(sudoAccessScript(username), "sudo-access")
            check(!rootIsLocked()) { "root 账户密码修复失败" }
            check(hasSetuid(su)) { "su 提权位修复失败" }
            check(hasSetuid(passwd)) { "passwd 提权位修复失败" }
            // 把 su/sudo 再指回 husk-su：上面的脚本会把 /usr/bin/sudo 当发行版本体处理。
            husk.installSuWrappers()
            check(sudoReady()) { "sudo 通路修复失败" }
            paths.sudoReadyMarker.writeText("$SUDO_PACKAGE_SHA256\n$SUDO_ACCESS_MARKER_VERSION\n")
        }
    }

    private fun ensureStartupMaintenance(username: String) {
        val revision = installedProfileRevision()
        if (startupMaintenanceRevision == revision) return
        synchronized(startupMaintenanceLock) {
            if (startupMaintenanceRevision == revision) return
            ensureTrustedCertificates()
            ensureCommonRuntimePackages()
            ensureInstalledPackages()
            ensureFetchScript()
            installChineseTranslationPolicy()
            removeDeprecatedSparkStore()
            ensureFirefoxProduct()
            ensureFirefoxMediaFix()
            removeLegacyChrome()
            if (!File(paths.rootfsDir, "usr/bin/fastfetch").isFile) {
                val packageFile = File(paths.rootfsDir, "tmp/$FASTFETCH_FILE")
                packageFile.parentFile?.mkdirs()
                verifyAsset(FASTFETCH_ASSET, FASTFETCH_SHA256)
                copyAsset(FASTFETCH_ASSET, packageFile)
                runAsRoot(
                    "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1; dpkg --force-confdef --force-confold -i /tmp/$FASTFETCH_FILE && command -v fastfetch >/dev/null",
                    "startup-fastfetch",
                    timeoutMs = COMMAND_TIMEOUT_MS
                )
                packageFile.delete()
                paths.fastfetchReadyMarker.writeText("fastfetch-2.66.0\n")
            }
            ensureTerminalProfile(username)
            startupMaintenanceRevision = revision
        }
    }

    /**
     * Package assets are versioned by content, not by an install-step name. An APK update
     * can therefore replace a stale rootfs without silently keeping packages from an older
     * bundle. The two installers are idempotent and only touch the container when their
     * content marker is missing or different.
     */
    private fun ensureInstalledPackages() {
        if (!paths.rootfsReadyMarker.isFile) return
        synchronized(startupMaintenanceLock) {
            installGnomePackages {}
            ensureVendorAppsInstalled()
        }
    }

    /**
     * Android package updates preserve the container. A new APK can therefore
     * carry a newer vendor overlay while the old container still has the old
     * marker. A successful overlay installation already runs the full vendor
     * verification before writing this content-addressed marker; repeating that
     * check on every desktop launch only adds PRoot startup latency.
     */
    private fun ensureVendorAppsInstalled() {
        val installed = runCatching {
            paths.vendorAppsReadyMarker.readText().trim()
        }.getOrNull()
        if (VendorAppsUpgradePolicy.requiresInstall(installed, VENDOR_APPS_SHA256)) {
            installVendorApps {}
        } else {
            appendLog("VENDOR_APPS marker-ready")
        }
    }

    private fun ensureVendorRuntimeRepair() {
        if (!paths.rootfsReadyMarker.isFile) return
        val installedMarker = runCatching {
            paths.vendorRuntimeRepairMarker.readText().trim()
        }.getOrNull()
        if (!VendorAppsUpgradePolicy.requiresRuntimeRepair(
                installedMarker,
                VENDOR_APPS_SHA256,
            )
        ) return
        synchronized(vendorRuntimeRepairLock) {
            val current = runCatching {
                paths.vendorRuntimeRepairMarker.readText().trim()
            }.getOrNull()
            if (!VendorAppsUpgradePolicy.requiresRuntimeRepair(current, VENDOR_APPS_SHA256)) {
                return
            }
            runCatching {
                runAsRoot(
                    VendorRuntimeRepair.script(),
                    "vendor-runtime-repair",
                    timeoutMs = COMMAND_TIMEOUT_MS,
                    idleTimeoutMs = COMMAND_IDLE_TIMEOUT_MS,
                )
            }.onSuccess {
                paths.vendorRuntimeRepairMarker.writeText(
                    "${VendorAppsUpgradePolicy.runtimeRepairMarker(VENDOR_APPS_SHA256)}\n",
                )
            }.onFailure {
                appendLog("WARN vendor runtime repair failed: ${it.message}")
            }
        }
    }

    /** Synchronizes LinuxHub-owned helpers without touching GNOME user settings. */
    /** Installs only the desktop X11 helper without rewriting desktop user assets. */
    fun ensureX11ControlAsset() {
        if (!isInitialized()) return
        val destinations = setOf("doro-x11-control", "doro-x11-screenshot", "doro-x11-input")
        val profileAssets = DesktopDefaults.executableAssets.filter {
            it.destination in destinations
        }
        synchronized(desktopProfileLock) {
            profileAssets.forEach { profileAsset ->
                copyProfileAsset(
                    profileAsset,
                    File(paths.rootfsDir, "usr/local/bin/${profileAsset.destination}"),
                )
            }
        }
    }

    fun ensureDesktopRuntimeAssets(gpuAcceleration: Boolean = true) {
        val config = requireNotNull(loadConfig()) { "Ubuntu 尚未初始化" }
        val home = File(paths.rootfsDir, "home/${config.username}")
        if (!home.isDirectory) return
        synchronized(desktopProfileLock) {
            // The Mesa bundle is small and carries both the Qualcomm and the
            // MediaTek guest drivers. Install it once during initialization or
            // on the first launch of an older container; never delete software
            // drivers, because they are the safe fallback.
            val gpuProfile = migrateLegacySoftwareGpuProfile(config, gpuAcceleration)
            if (gpuAcceleration && gpuProfile != GpuProfile.SOFTWARE) {
                installMesaGpuRuntime()
            }
            prepareGpuRuntime(gpuProfile, gpuAcceleration)
            DesktopDefaults.executableAssets.forEach { profileAsset ->
                copyProfileAsset(
                    profileAsset,
                    File(paths.rootfsDir, "usr/local/bin/${profileAsset.destination}"),
                )
            }
        }
    }

    private fun ensureDebPackageInstaller(username: String) {
        synchronized(installerAssetsLock) {
            ensureDebPackageInstallerLocked(username)
        }
    }

    private fun ensureDebPackageInstallerLocked(username: String) {
        val home = File(paths.rootfsDir, "home/$username")
        if (!home.isDirectory) return
        val markerVersion = "$DEB_INSTALLER_ASSETS_VERSION:${installedProfileRevision()}"
        if (paths.desktopInstallerAssetsMarker.isFile &&
            paths.desktopInstallerAssetsMarker.readText().trim() == markerVersion
        ) return

        installClientExecutables()
        installSystemProfileAssets()

        val desktopAsset = DesktopDefaults.applicationAssets.single {
            it.destination == "linuxhub-deb-installer.desktop"
        }
        val applications = File(paths.rootfsDir, "usr/share/applications").apply { mkdirs() }
        copyProfileAsset(desktopAsset, File(applications, desktopAsset.destination))

        val mimeApps = File(home, ".config/mimeapps.list")
        mimeApps.parentFile?.mkdirs()
        val original = if (mimeApps.isFile) mimeApps.readText() else ""
        val repaired = DesktopCompatibility.ensureDebMimeAssociations(original)
        if (repaired != original) mimeApps.writeText(repaired)
        mimeApps.setReadable(true, false)
        mimeApps.setWritable(true, true)

        // Nautilus resolves the desktop handler through mimeinfo.cache. Refresh
        // only that lightweight index; do not rebuild package or icon caches.
        val databaseReady = runCatching {
            runAsRoot(
                "if command -v update-desktop-database >/dev/null 2>&1; then " +
                    "update-desktop-database -q /usr/share/applications " +
                    ">/tmp/linuxhub-deb-installer-db.log 2>&1 || :; fi; exit 0",
                "deb-installer-desktop-database",
                timeoutMs = 30_000L,
                idleTimeoutMs = 10_000L,
            )
        }.onFailure {
            appendLog("WARN deb installer desktop database: ${it.message}")
        }.isSuccess
        if (databaseReady) {
            paths.desktopInstallerAssetsMarker.writeText("$markerVersion\n")
        }
    }

    private fun ensureUserDirectories(username: String) {
        val home = File(paths.rootfsDir, "home/$username")
        if (!home.isDirectory) return
        val config = File(home, ".config").apply { mkdirs() }
        val localShare = File(home, ".local/share").apply { mkdirs() }
        LinuxHubUserDirectories.directories.forEach { File(home, it).mkdirs() }

        File(config, "user-dirs.dirs").writeText(
            LinuxHubUserDirectories.userDirsFile(),
        )
        if (!File(config, "user-dirs.locale").isFile) {
            File(config, "user-dirs.locale").writeText(LinuxHubUserDirectories.locale + "\n")
        }
        val bookmarks = File(home, ".gtk-bookmarks")
        if (!bookmarks.isFile) {
            bookmarks.writeText(LinuxHubUserDirectories.bookmarksFile(username))
        }
        val recentlyUsed = File(localShare, "recently-used.xbel")
        if (!recentlyUsed.isFile) {
            recentlyUsed.writeText(LinuxHubUserDirectories.recentlyUsedFile())
        }

        val requiredDirectories = buildList {
            add(config)
            add(File(home, ".local"))
            addAll(LinuxHubUserDirectories.directories.map { File(home, it) })
        }
        val userDirectoriesRevision = "$USER_DIRECTORIES_VERSION:$username:" +
            LinuxHubUserDirectories.directories.joinToString("|")
        if (requiredDirectories.all(File::isDirectory) &&
            paths.userDirectoriesMarker.isFile &&
            paths.userDirectoriesMarker.readText().trim() == userDirectoriesRevision
        ) return

        val homePath = "/home/$username"
        val ownedPaths = buildList {
            add("$homePath/.config")
            add("$homePath/.local")
            add("$homePath/.gtk-bookmarks")
            addAll(LinuxHubUserDirectories.directories.map { "$homePath/$it" })
        }.joinToString(" ") { shell(it) }
        runAsRoot(
            "chown -R ${shell(username)}:${shell(username)} $ownedPaths; " +
                "chmod 700 ${shell("$homePath/.config")} ${shell("$homePath/.local")}; " +
                "find $ownedPaths -type d -exec chmod 755 {} +",
            "user-directories",
            timeoutMs = 20_000L,
            idleTimeoutMs = 5_000L,
        )
        paths.userDirectoriesMarker.writeText("$userDirectoriesRevision\n")
    }

    private fun ensureGnomeSessionAssets(username: String) {
        val share = File(paths.rootfsDir, "usr/local/share/linuxhub").apply { mkdirs() }
        val overlay = File(share, "gnome-shell-overlay")
        copyAsset(
            "desktop/gnome/overlay/org/gnome/shell/ui/main.js",
            File(overlay, "org/gnome/shell/ui/main.js"),
        )
        copyAsset(
            "desktop/gnome/overlay/org/gnome/shell/ui/layout.js",
            File(overlay, "org/gnome/shell/ui/layout.js"),
        )
        copyAsset(
            "desktop/gnome/overlay/org/gnome/shell/ui/sessionMode.js",
            File(overlay, "org/gnome/shell/ui/sessionMode.js"),
        )
        copyAsset(
            "desktop/gnome/overlay/ding/extension.js",
            File(
                paths.rootfsDir,
                "usr/share/gnome-shell/extensions/ding@rastersoft.com/extension.js",
            ),
        )
        copyAsset(
            "desktop/gnome/linuxhub-ubuntu-min.json",
            File(paths.rootfsDir, "usr/share/gnome-shell/modes/linuxhub-ubuntu-min.json"),
        )
        val defaults = File(share, "apply-ubuntu-defaults.sh")
        copyAsset("desktop/gnome/apply-ubuntu-defaults.sh", defaults)
        copyAsset(
            "desktop/gnome/linuxhub-system-bus.conf",
            File(share, "linuxhub-system-bus.conf"),
        )
        copyAsset(
            "desktop/gnome/linuxhub-session-bus.conf.in",
            File(share, "linuxhub-session-bus.conf.in"),
        )
        copyAsset(
            "desktop/gnome/pulseaudio.pa",
            File(share, "pulseaudio.pa"),
        )
        // Snapshot uses GStreamer -> PipeWire -> WirePlumber, not camera.sock.
        // The distro default config probes /proc/<pid>/root for Flatpak; Husk
        // deliberately does not expose that path, so the probe's ENOENT leaves
        // every client permanently waiting for Flatpak permissions.
        val pipewireConfig = File(paths.rootfsDir, "etc/pipewire/pipewire.conf")
        copyAsset("desktop/gnome/pipewire.conf", pipewireConfig)
        // Android creates asset-backed files as 0600.  Husk presents them as
        // guest root-owned files, so a fake non-root desktop identity cannot
        // read them until the Unix mode is explicitly widened.
        pipewireConfig.setReadable(true, false)
        // Standard desktop clients (Snapshot, GStreamer, browser media) use
        // PipeWire/WirePlumber. Keep the single media entry point in sync on
        // every launch; no Kotlin/sessiond inline daemon fallback remains.
        val wireplumberConfig = File(paths.rootfsDir, "etc/wireplumber/wireplumber.conf")
        copyAsset("desktop/gnome/wireplumber.conf", wireplumberConfig)
        wireplumberConfig.setReadable(true, false)
        val mediaSession = File(paths.rootfsDir, "usr/local/bin/husk-media-session")
        copyAsset("desktop/gnome/husk-media-session.sh", mediaSession)
        mediaSession.setReadable(true, false)
        mediaSession.setExecutable(true, false)
        val v4l2Preload = File(
            paths.rootfsDir,
            "usr/lib/aarch64-linux-gnu/libhusk_v4l2.so",
        )
        copyAsset("husk/arm64-v8a/libhusk_v4l2.so", v4l2Preload)
        v4l2Preload.setReadable(true, false)
        v4l2Preload.setExecutable(true, false)

        val legacyTrayMarker = File(paths.rootfsDir, ".doro-appindicator-no-legacy-tray-v1")
        if (!legacyTrayMarker.isFile) {
            runAsRoot(
                "su - ${shell(username)} -c " +
                    shell(
                        "dbus-run-session -- gsettings set " +
                            "org.gnome.shell.extensions.appindicator legacy-tray-enabled false",
                    ),
                "disable-legacy-tray",
                timeoutMs = 30_000L,
                idleTimeoutMs = 10_000L,
            )
            legacyTrayMarker.writeText("disabled\n")
        }

        val marker = File(paths.rootfsDir, ".doro-ubuntu-session-v2")
        if (marker.isFile) return
        runAsRoot(
            "test -f /usr/share/gnome-shell/theme/Yaru/gnome-shell-theme.gresource; " +
                "chmod 755 ${shell("/usr/local/share/linuxhub/apply-ubuntu-defaults.sh")}; " +
                "su - ${shell(username)} -c " +
                shell("dbus-run-session -- /usr/local/share/linuxhub/apply-ubuntu-defaults.sh"),
            "ubuntu-session-defaults",
            timeoutMs = 30_000L,
            idleTimeoutMs = 10_000L,
        )
        marker.writeText("ubuntu-session-v2\n")

    }

    /**
     * Older APKs resolved AUTO -> SOFTWARE before PanVK existed and persisted
     * that fallback as if it were a deliberate user choice. Upgrade that legacy
     * state once when the current device exposes a complete Mali/PanVK stack.
     * A marker prevents a later explicit SOFTWARE selection from being
     * overridden again.
     */
    private fun migrateLegacySoftwareGpuProfile(
        config: ContainerConfig,
        enabled: Boolean,
    ): GpuProfile {
        val marker = File(paths.rootfsDir, "etc/linuxhub-panvk-auto-migration-v1")
        val target = GpuProfileMigration.resolve(
            requested = config.gpuProfile,
            enabled = enabled,
            markerExists = marker.isFile,
            detected = DeviceGpuProbe.detect(paths.rootfsDir),
        )
        if (target == config.gpuProfile) return target
        val updated = config.copy(gpuProfile = target)
        saveConfig(updated)
        marker.writeText("mediatek\n")
        appendLog("GPU PROFILE legacy-software -> mediatek detected=PANVK")
        return target
    }

    /**
     * Applies the persisted route to the container. A hardware route is only
     * advertised after its host dependency is ready. If the VirGL server cannot
     * start, the route becomes SOFTWARE instead of launching a broken GL app.
     */
    private fun prepareGpuRuntime(
        requestedProfile: GpuProfile,
        enabled: Boolean = true,
    ): GpuRenderMode {
        // 高通这条路线只能靠纸面判断（手上没有高通机），所以把判定依据写进日志：
        // 设备标识、/dev/kgsl-3d0 是否可读写、Turnip/KGSL 驱动是否齐。
        // 一眼就能看出是「没有 kgsl 权限所以退回软件渲染」还是别的原因。
        runCatching {
            val identity = DeviceGpuProbe.hardwareIdentity()
            val kgsl = DeviceGpuProbe.isUsableKgslDevice(java.io.File("/dev/kgsl-3d0"))
            val mali = DeviceGpuProbe.isUsableMaliDevice(java.io.File("/dev/mali0"))
            val drivers = listOf(
                "usr/lib/aarch64-linux-gnu/dri/kgsl_dri.so",
                "usr/lib/aarch64-linux-gnu/libvulkan_freedreno.so",
                "usr/share/vulkan/icd.d/freedreno_icd.aarch64.json",
            ).all { java.io.File(paths.rootfsDir, it).isFile }
            appendLog(
                "GPU PROBE identity=[$identity] kgsl_rw=$kgsl mali_rw=$mali " +
                    "qualcomm_drivers=$drivers requested=${requestedProfile.id}"
            )
        }
        val requestedMode = if (enabled) {
            DeviceGpuProbe.resolve(requestedProfile, paths.rootfsDir)
        } else {
            GpuRenderMode.SOFTWARE
        }
        var resolvedMode = requestedMode
        if (requestedMode == GpuRenderMode.VIRGL) {
            resolvedMode = runCatching {
                virglServer.start()
                appendLog("VIRGL server ready socket=${virglServer.socket.path}")
                requestedMode
            }.getOrElse { failure ->
                appendLog("WARN VirGL unavailable: ${failure.message}; falling back to SOFTWARE")
                GpuRenderMode.SOFTWARE
            }
        }
        File(paths.rootfsDir, "etc/doro-gpu-enabled").writeText(if (enabled) "1\n" else "0\n")
        File(paths.rootfsDir, GpuRuntimeEnvironment.MODE_FILE.removePrefix("/")).apply {
            parentFile?.mkdirs()
            writeText("${resolvedMode.id}\n")
        }
        File(paths.rootfsDir, "etc/doro-gpu-backend").writeText("${resolvedMode.id}\n")
        val profile = File(paths.rootfsDir, "etc/profile.d/doro-gpu.sh")
        profile.parentFile?.mkdirs()
        profile.writeText(GpuRuntimeEnvironment.profileScript())
        return resolvedMode
    }

    fun loginCommand(config: ContainerConfig = requireNotNull(loadConfig())): List<String> {
        // Terminal sessions are a separate entry point from the Compose home
        // screen. Deploy the APT/.deb compatibility files before the shell can
        // run its first package command. This is only a small asset copy; it
        // must never wait on startup maintenance or package locks.
        ensureDebPackageInstaller(config.username)
        installRuntime()
        // Husk reports only the guest's primary group (evidence 129), so the
        // "cannot find name for group ID" repair proot needed is gone with it.
        val script = "exec /bin/bash -l"
        return runtimeCommand(config.username, "/bin/sh", "-c", script)
    }

    fun terminalLaunchSpec(config: ContainerConfig = requireNotNull(loadConfig())): TerminalLaunchSpec {
        val command = loginCommand(config)
        return TerminalLaunchSpec(
            shellPath = command.first(),
            workingDirectory = sessionWorkingDirectory(),
            arguments = command.toTypedArray(),
            environment = loginEnvironment()
                .map { "${it.key}=${it.value}" }
                .toTypedArray()
        )
    }

    fun loginEnvironment(): Map<String, String> =
        husk.bootstrapEnvironment() + ("TERM" to "xterm-256color")

    fun sessionWorkingDirectory(): String = paths.rootfsDir.path

    private fun ensureNetworkConfig() {
        File(paths.rootfsDir, "etc/resolv.conf").writeText(
            "nameserver 223.5.5.5\n" +
                "nameserver 119.29.29.29\n" +
                "nameserver 8.8.8.8\n" +
                "options timeout:2 attempts:3 rotate\n"
        )
        File(paths.rootfsDir, "etc/gai.conf").apply {
            parentFile?.mkdirs()
            writeText("precedence ::ffff:0:0/96  100\n")
        }
        File(paths.rootfsDir, "etc/wgetrc").writeText(
            "prefer-family = IPv4\ntimeout = 20\ntries = 3\n"
        )
        File(paths.rootfsDir, "etc/curlrc").writeText(
            "--ipv4\n--connect-timeout 20\n--retry 3\n--retry-delay 2\n"
        )
        File(paths.rootfsDir, "etc/apt/apt.conf.d/99doro-network").apply {
            parentFile?.mkdirs()
            writeText(
                "Acquire::ForceIPv4 \"true\";\n" +
                    "Acquire::Retries \"3\";\n" +
                    "Acquire::http::Timeout \"20\";\n" +
                    "Acquire::https::Timeout \"20\";\n"
            )
        }
    }

    /**
     * Starts the low-frequency PNG stream used by the browser remote display.
     * This deliberately uses the existing X11 root-window capture helper rather
     * than attaching an ImageReader to Lorie's SurfaceView, whose Surface is
     * owned by the Android compositor.
     */
    fun startRemoteFrameStream(): Process {
        ensureX11ControlAsset()
        return sessionProcess(
            null,
            "/bin/sh",
            "-c",
            "export DISPLAY=:0; exec /usr/local/bin/doro-x11-screenshot --display :0 --stream --fps 3",
        ).apply {
            environment().putAll(loginEnvironment())
            redirectErrorStream(false)
        }.start()
    }

    /**
     * Starts the persistent XTest input bridge. The server writes one JSON
     * object per line and keeps the process alive across browser pointer moves.
     */
    fun startRemoteInputDaemon(): Process {
        ensureX11ControlAsset()
        return sessionProcess(
            null,
            "/bin/sh",
            "-c",
            "export DISPLAY=:0; exec /usr/local/bin/doro-x11-input --display :0 --daemon",
        ).apply {
            environment().putAll(loginEnvironment())
            redirectErrorStream(false)
        }.start()
    }

    /**
     * The minimal Ubuntu rootfs has no CA bundle. Without it DNS and TCP work,
     * while every HTTPS client fails certificate verification. Install the two
     * small packages from the APK so both fresh and upgraded containers are
     * repaired without requiring a reinstall or network access.
     */
    private fun ensureTrustedCertificates() {
        if (!paths.rootfsReadyMarker.isFile) return
        val bundle = File(paths.rootfsDir, "etc/ssl/certs/ca-certificates.crt")
        if (bundle.isFile && bundle.length() > 0L) {
            paths.trustedCertificatesReadyMarker.writeText("$CA_CERTIFICATES_SHA256\n")
            return
        }
        synchronized(trustedCertificatesLock) {
            if (bundle.isFile && bundle.length() > 0L) return
            verifyAsset(OPENSSL_ASSET, OPENSSL_SHA256)
            verifyAsset(CA_CERTIFICATES_ASSET, CA_CERTIFICATES_SHA256)
            val opensslPackage = File(paths.rootfsDir, "tmp/$OPENSSL_FILE")
            val certificatesPackage = File(paths.rootfsDir, "tmp/$CA_CERTIFICATES_FILE")
            try {
                copyAsset(OPENSSL_ASSET, opensslPackage)
                copyAsset(CA_CERTIFICATES_ASSET, certificatesPackage)
                runAsRoot(
                    "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
                        "dpkg --force-confdef --force-confold -i /tmp/$OPENSSL_FILE /tmp/$CA_CERTIFICATES_FILE; " +
                        "dpkg --force-confdef --force-confold --configure -a; " +
                        "command -v update-ca-certificates >/dev/null; " +
                        "update-ca-certificates --fresh; " +
                        "test -s /etc/ssl/certs/ca-certificates.crt",
                    "trusted-certificates",
                    timeoutMs = COMMAND_TIMEOUT_MS,
                    idleTimeoutMs = COMMAND_IDLE_TIMEOUT_MS,
                )
                paths.trustedCertificatesReadyMarker.writeText("$CA_CERTIFICATES_SHA256\n")
            } finally {
                opensslPackage.delete()
                certificatesPackage.delete()
            }
        }
    }

    /**
     * Installs small runtime libraries shared by vendor .deb applications.
     *
     * Some vendor packages declare incomplete dependencies. Keeping this
     * compatibility layer in the base container avoids per-application fixes:
     * every application sees the same system-wide libatomic1.
     */
    private fun ensureCommonRuntimePackages() {
        if (!paths.rootfsReadyMarker.isFile) return
        val library = File(paths.rootfsDir, "usr/lib/aarch64-linux-gnu/libatomic.so.1")
        // Firefox 的产品包是 .tar.xz，guest 里只能靠 xz 解（toybox tar 不认 xz），
        // 而基础 rootfs 和 bootstrap/gnome/vendor 三层都不带 xz-utils：缺了它
        // initialize 走到 install-firefox 就是 "xz: Cannot exec: No such file"。
        // 和 libatomic1 一样属于「系统层之外的最小运行时补丁」，一起补齐。
        val xz = File(paths.rootfsDir, "usr/bin/xz")
        // WD/Anland 版 libmutter-14 直接链接 libdisplay-info.so.1；Ubuntu 的
        // gnome 层没有把它带进来，缺了会在首帧前就退出：
        // "error while loading shared libraries: libdisplay-info.so.1"。
        val displayInfo = File(
            paths.rootfsDir,
            "usr/lib/aarch64-linux-gnu/libdisplay-info.so.1",
        )
        val marker = File(paths.rootfsDir, "var/lib/doro/common-runtime.version")
        fun ready() = library.isFile && xz.isFile && displayInfo.isFile && marker.isFile &&
            marker.readText().trim() == COMMON_RUNTIME_MARKER_VERSION
        if (ready()) return

        synchronized(commonRuntimeLock) {
            if (ready()) return
            verifyAsset(COMMON_LIBATOMIC_ASSET, COMMON_LIBATOMIC_SHA256)
            verifyAsset(COMMON_XZ_ASSET, COMMON_XZ_SHA256)
            verifyAsset(COMMON_DISPLAY_INFO_ASSET, COMMON_DISPLAY_INFO_SHA256)
            val atomicPack = File(paths.rootfsDir, "tmp/$COMMON_LIBATOMIC_FILE")
            val xzPack = File(paths.rootfsDir, "tmp/$COMMON_XZ_FILE")
            val displayInfoPack = File(paths.rootfsDir, "tmp/$COMMON_DISPLAY_INFO_FILE")
            atomicPack.parentFile?.mkdirs()
            copyAsset(COMMON_LIBATOMIC_ASSET, atomicPack)
            copyAsset(COMMON_XZ_ASSET, xzPack)
            copyAsset(COMMON_DISPLAY_INFO_ASSET, displayInfoPack)
            try {
                runAsRoot(
                    "if ! dpkg-query -W -f='\${Status}' libatomic1 2>/dev/null | " +
                        "grep -q 'install ok installed'; then " +
                        "dpkg --force-confdef --force-confold -i /tmp/$COMMON_LIBATOMIC_FILE; fi; " +
                        "if ! command -v xz >/dev/null 2>&1; then " +
                        "dpkg --force-confdef --force-confold -i /tmp/$COMMON_XZ_FILE; fi; " +
                        "if ! dpkg-query -W -f='\${Status}' libdisplay-info1 2>/dev/null | " +
                        "grep -q 'install ok installed'; then " +
                        "dpkg --force-confdef --force-confold -i /tmp/$COMMON_DISPLAY_INFO_FILE; fi; " +
                        "ldconfig; " +
                        "test -e /usr/lib/aarch64-linux-gnu/libatomic.so.1 && " +
                        "test -e /usr/lib/aarch64-linux-gnu/libdisplay-info.so.1 && " +
                        "command -v xz >/dev/null",
                    "common-runtime-packages",
                    timeoutMs = COMMAND_TIMEOUT_MS,
                    idleTimeoutMs = COMMAND_IDLE_TIMEOUT_MS,
                )
                marker.parentFile?.mkdirs()
                marker.writeText("$COMMON_RUNTIME_MARKER_VERSION\n")
            } finally {
                atomicPack.delete()
                xzPack.delete()
                displayInfoPack.delete()
            }
        }
    }

    private fun ensureTunaAptMirror() {
        val aptDir = File(paths.rootfsDir, "etc/apt").apply { mkdirs() }
        File(aptDir, "sources.list").writeText(UbuntuAptSources.sourcesList())
        File(aptDir, "sources.list.d/ubuntu.sources").delete()
    }

    private fun ensureHostnameResolution() {
        File(paths.rootfsDir, "etc/hostname").writeText("localhost\n")
        val hosts = File(paths.rootfsDir, "etc/hosts")
        val retained = if (hosts.isFile) {
            hosts.readLines().filterNot { line ->
                val value = line.trim()
                value.startsWith("127.0.0.1") || value.startsWith("127.0.1.1")
            }
        } else emptyList()
        hosts.writeText(
            buildString {
                append("127.0.0.1 localhost\n")
                append("127.0.1.1 localhost\n")
                retained.forEach { append(it).append('\n') }
            }
        )
    }

    private fun ensureFetchScript() {
        val target = File(paths.rootfsDir, "usr/local/bin/doro-fetch")
        target.parentFile?.mkdirs()
        copyAsset(FETCH_SCRIPT_ASSET, target)
        target.setExecutable(true, false)
    }

    private fun installChineseTranslationPolicy() {
        File(paths.rootfsDir, "etc/dpkg/dpkg.cfg.d/zz-doro-translations").apply {
            parentFile?.mkdirs()
            writeText(
                "# Keep gettext catalogs for LinuxHub's supported UI language.\n" +
                    "path-include=/usr/share/locale/zh_CN/LC_MESSAGES/*.mo\n" +
                    "path-include=/usr/share/locale/zh_Hans/LC_MESSAGES/*.mo\n"
            )
        }
    }

    private fun ensureChineseTranslations() {
        val target = File(paths.rootfsDir, "usr/share")
        val required = listOf(
            "locale/zh_CN/LC_MESSAGES/xfce4-terminal.mo",
            "locale/zh_CN/LC_MESSAGES/thunar.mo",
            "locale/zh_CN/LC_MESSAGES/xfce4-panel.mo",
            "locale/zh_CN/LC_MESSAGES/xfwm4.mo",
            "locale/zh_CN/LC_MESSAGES/xfdesktop.mo",
            "locale/zh_CN/LC_MESSAGES/xfce4-settings.mo",
        ).map { File(target, it) }
        val marker = File(paths.rootfsDir, "var/lib/doro/assets/zh_CN-translations.tar.sha256")
        if (
            required.all(File::isFile) &&
            marker.isFile &&
            marker.readText().trim() == ZH_CN_TRANSLATIONS_SHA256
        ) return
        verifyAsset(ZH_CN_TRANSLATIONS_ASSET, ZH_CN_TRANSLATIONS_SHA256)
        context.assets.open(ZH_CN_TRANSLATIONS_ASSET).use { input ->
            TarGzExtractor.extract(input, target, ZH_CN_TRANSLATIONS_ASSET_SIZE)
        }
        check(required.all(File::isFile)) { "简体中文翻译资源不完整" }
        marker.parentFile?.mkdirs()
        marker.writeText("$ZH_CN_TRANSLATIONS_SHA256\n")
    }

    private fun ensureTerminalProfile(username: String) {
        val bashrc = File(paths.rootfsDir, "home/$username/.bashrc")
        if (!bashrc.isFile) return
        val marker = "# DORO_TERMINAL_PROFILE"
        var content = bashrc.readText()
        if (!content.contains(marker)) {
            bashrc.appendText(
                "\n$marker\n" +
                    "export LANG=zh_CN.UTF-8\n" +
                    "export LC_ALL=zh_CN.UTF-8\n" +
                    "export LANGUAGE=zh_CN:zh\n" +
                    "unset LD_PRELOAD\n" +
                    "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games\n" +
                    "export TERM=xterm-256color\n" +
                    "export COLORTERM=truecolor\n" +
                    "export PS1='\\[\\e[1;32m\\]\\u@localhost\\[\\e[0m\\]:\\[\\e[1;34m\\]\\w\\[\\e[0m\\]\\$ '\n"
            )
        }
        content = bashrc.readText()
        if (!content.contains("export TERM=xterm-256color")) {
            bashrc.appendText("\nexport TERM=xterm-256color\nexport COLORTERM=truecolor\n")
        }
        val bannerMarker = "# DORO_UBUNTU_BANNER_V10"
        val bannerEndMarker = "# DORO_UBUNTU_BANNER_END"
        val current = bashrc.readText()
        val bannerStart = current.indexOf("# DORO_UBUNTU_BANNER_")
        val bannerEnd = current.indexOf(bannerEndMarker, bannerStart.coerceAtLeast(0))
        if (bannerStart >= 0 && bannerEnd >= bannerStart) {
            bashrc.writeText(current.removeRange(bannerStart, bannerEnd + bannerEndMarker.length))
        }
        bashrc.appendText(
            "\n$bannerMarker\n" +
                "if [ \"\$DORO_DESKTOP_TERMINAL\" != \"1\" ] && command -v fastfetch >/dev/null 2>&1; then\n" +
                "  doro-fetch\n" +
                "fi\n" +
                "$bannerEndMarker\n"
        )
    }

    private fun ensureDesktopWallpaper() {
        val xfceBackgrounds = File(paths.rootfsDir, "usr/share/backgrounds/xfce").apply { mkdirs() }
        val wallpaper = File(xfceBackgrounds, "doro-ubuntu.png")
        if (!wallpaper.isFile || wallpaper.length() == 0L) {
            copyAsset(DESKTOP_WALLPAPER_ASSET, wallpaper)
        }
    }

    private fun ensureDesktopProfile(username: String) {
        val home = File(paths.rootfsDir, "home/$username")
        if (!home.isDirectory) return
        synchronized(desktopProfileLock) {
            val profileRevision = installedProfileRevision()
            val currentRevision = runCatching { paths.desktopProfileMarker.readText().trim() }.getOrNull()
            if (currentRevision != profileRevision) {
                // App-owned defaults are synchronized once per installed APK.
                // Starting XFCE must not rewrite the user's profile or rebuild
                // package databases on every launch.
                installDesktopCompatibility()
                File(home, ".config/autostart/doro-sync-new-apps.desktop").delete()
                File(paths.rootfsDir, "usr/local/bin/doro-sync-new-apps").delete()
                removeConflictingNotificationArea(username)
                File(home, ".config/xfce4/panel")
                    .listFiles { file -> file.name.matches(Regex("genmon-.*\\.rc")) }
                    ?.forEach(File::delete)
                installStaticDesktopProfile(home)
                paths.desktopProfileMarker.parentFile?.mkdirs()
                paths.desktopProfileMarker.writeText("$profileRevision\n")
            }
            // Third-party packages can add launchers at any time. Rescanning is
            // idempotent and ensures those apps also receive the GPU wrapper.
            patchApplicationLaunchers(home)
            // LinuxHub-owned executables are shipped inside the APK and must
            // track the installed client even when the desktop profile revision
            // has not changed. They never contain user-edited state.
            DesktopDefaults.executableAssets.forEach { profileAsset ->
                copyProfileAsset(profileAsset, File(paths.rootfsDir, "usr/local/bin/${profileAsset.destination}"))
            }
            val panelProfile = File(
                home,
                ".config/xfce4/xfconf/xfce-perchannel-xml/xfce4-panel.xml",
            )
            if (panelProfile.isFile) {
                val original = panelProfile.readText()
                val repaired = DesktopCompatibility.repairBrokenPanelMaterial(original)
                if (repaired != original) panelProfile.writeText(repaired)
            }
            val windowManagerProfile = File(
                home,
                ".config/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml",
            )
            if (windowManagerProfile.isFile) {
                val original = windowManagerProfile.readText()
                val repaired = DesktopCompatibility.repairOpaqueWindowOpacity(original)
                if (repaired != original) windowManagerProfile.writeText(repaired)
            }
            val desktopProfile = File(
                home,
                ".config/xfce4/xfconf/xfce-perchannel-xml/xfce4-desktop.xml",
            )
            if (desktopProfile.isFile) {
                val original = desktopProfile.readText()
                val repaired = DesktopCompatibility.repairDynamicWallpaper(original)
                if (repaired != original) desktopProfile.writeText(repaired)
            }
            val terminalProfile = File(
                home,
                ".config/xfce4/xfconf/xfce-perchannel-xml/xfce4-terminal.xml",
            )
            if (terminalProfile.isFile) {
                val original = terminalProfile.readText()
                val repaired = DesktopCompatibility.repairBrokenTerminalMaterial(original)
                if (repaired != original) terminalProfile.writeText(repaired)
            }
            val mimeApps = File(home, ".config/mimeapps.list")
            val originalMimeApps = if (mimeApps.isFile) mimeApps.readText() else ""
            val repairedMimeApps = DesktopCompatibility.ensureDebMimeAssociations(originalMimeApps)
            if (repairedMimeApps != originalMimeApps) mimeApps.writeText(repairedMimeApps)
            File(home, "Desktop").mkdirs()
        }
    }

    private fun installedProfileRevision(): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        // lastUpdateTime invalidates APK-owned caches even when two development
        // builds reuse the same versionName/versionCode. Release builds still
        // carry an incremented versionCode.
        return "${info.versionName.orEmpty()}:$versionCode:${info.lastUpdateTime}"
    }

    private fun installClientExecutables() {
        DesktopDefaults.executableAssets.forEach { profileAsset ->
            copyProfileAsset(
                profileAsset,
                File(paths.rootfsDir, "usr/local/bin/${profileAsset.destination}"),
            )
        }
    }

    private fun installSystemProfileAssets() {
        DesktopDefaults.systemProfileAssets.forEach { profileAsset ->
            copyProfileAsset(profileAsset, File(paths.rootfsDir, profileAsset.destination))
        }
        // APT 的 Post-Invoke 钩子已经删掉：它当初是为了把每个新装的 .desktop 改写成
        // doro-gpu-run 包裹，统一接口之后那层包裹是空转（gpu-run 直接 exec），而桌面
        // 项由每次会话启动时刷新即可，留着只是让每次 apt 都全盘扫一遍。
        // 老容器里那份配置要顺手清掉，否则升级后行为会跟仓库不一致。
        File(paths.rootfsDir, "etc/apt/apt.conf.d/99linuxhub-launcher-refresh").delete()
    }

    private fun installStaticDesktopProfile(home: File) {
        DesktopDefaults.homeProfileAssets.forEach { profileAsset ->
            val target = File(home, profileAsset.destination)
            if (!target.isFile || target.length() == 0L) {
                copyProfileAsset(profileAsset, target)
            }
        }
        DesktopDefaults.managedHomeProfileAssets.forEach { profileAsset ->
            copyProfileAsset(profileAsset, File(home, profileAsset.destination))
        }
        val applications = File(paths.rootfsDir, "usr/share/applications").apply { mkdirs() }
        DesktopDefaults.applicationAssets.forEach { profileAsset ->
            copyProfileAsset(profileAsset, File(applications, profileAsset.destination))
        }
        installClientExecutables()
        installSystemProfileAssets()
    }

    private fun copyProfileAsset(profileAsset: DesktopDefaults.ProfileAsset, target: File) {
        target.parentFile?.mkdirs()
        context.assets.open(profileAsset.asset).use { input ->
            target.outputStream().use(input::copyTo)
        }
        target.setReadable(true, false)
        target.setWritable(true, true)
        target.setExecutable(profileAsset.executable, false)
    }

    private fun patchApplicationLaunchers(home: File) {
        val applications = File(paths.rootfsDir, "usr/share/applications")
        val appGridDeleted = File(applications, "doro-app-grid.desktop").delete()
        var launchersChanged = appGridDeleted
        listOf(
            applications,
            File(home, "Desktop"),
            File(home, ".local/share/applications"),
            File(home, ".config/autostart"),
        ).forEach { directory ->
                directory.listFiles { file -> file.isFile && file.extension == "desktop" }
                    ?.forEach sourceLoop@ { source ->
                        val original = runCatching { source.readText() }.getOrNull()
                            ?: return@sourceLoop
                        var desktop = DesktopCompatibility.patchDesktop(original)
                        desktop = when (source.name) {
                            "wechat.desktop" -> DesktopCompatibility.setDesktopEntryExec(
                                desktop,
                                "/usr/local/bin/doro-wechat %U",
                            )
                            else -> DesktopCompatibility.wrapApplicationWithGpu(
                                desktop,
                                source.name,
                            )
                        }
                        if (desktop != original) {
                            source.writeText(desktop)
                            launchersChanged = true
                        }
                    }
            }
        val desktopCache = File(applications, "mimeinfo.cache")
        if (launchersChanged || !desktopCache.isFile) {
            // Optional cache maintenance must never be able to abort XFCE.
            // PRoot can report SIGBUS from indexing helpers; desktop files are
            // still directly launchable without this cache.
            runCatching {
                runAsRoot(
                    "if command -v update-desktop-database >/dev/null 2>&1; then " +
                        "update-desktop-database /usr/share/applications " +
                        ">/tmp/doro-desktop-database.log 2>&1; fi; exit 0",
                    "desktop-database",
                    timeoutMs = 60_000L,
                    idleTimeoutMs = 20_000L,
                )
            }.onFailure {
                appendLog("WARN desktop database refresh skipped: ${it.message}")
            }
        }
    }

    private fun installDesktopThemes() {
        val themes = File(paths.rootfsDir, "usr/share/themes")
        installThemeAsset(
            asset = WHITESUR_GTK_ASSET,
            sha256 = WHITESUR_GTK_SHA256,
            totalBytes = WHITESUR_GTK_ASSET_SIZE,
            requiredPaths = listOf(File(themes, "WhiteSur-Dark/index.theme")),
            cleanPaths = listOf(File(themes, "WhiteSur-Dark")),
        )
        val icons = File(paths.rootfsDir, "usr/share/icons")
        // Tela Circle is the runnable theme with the complete icon set.
        // LinuxHub icons are overlaid into it; never create an incomplete
        // inheritance theme that can leave Plank with no drawable icon.
        val telaInstalled = installThemeAsset(
            asset = TELA_CIRCLE_ASSET,
            sha256 = TELA_CIRCLE_SHA256,
            totalBytes = TELA_CIRCLE_ASSET_SIZE,
            requiredPaths = listOf(
                File(icons, "Tela-circle/index.theme"),
                File(icons, "Tela-circle/scalable/apps/google-chrome.svg"),
                File(icons, "Tela-circle/22/places/folder.svg"),
                File(icons, "Tela-circle/22/panel/start-here.svg"),
            ),
            cleanPaths = listOf(File(icons, "Tela-circle")),
        )
        val linuxHubIconsInstalled = installThemeAsset(
            asset = LINUXHUB_ICONS_ASSET,
            sha256 = LINUXHUB_ICONS_SHA256,
            totalBytes = LINUXHUB_ICONS_ASSET_SIZE,
            requiredPaths = listOf(
                File(icons, "Tela-circle/scalable/apps/start-here.svg"),
                File(icons, "Tela-circle/scalable/places/folder.svg"),
                File(icons, "Tela-circle/scalable/places/user-home.svg"),
                File(icons, "Tela-circle/22/panel/start-here.svg"),
                File(icons, "Tela-circle/22/places/folder.svg"),
            ),
            cleanPaths = listOf(File(icons, "LinuxHub-Pixel"), File(icons, "Mignon-pastel")),
        )
        check(File(icons, "Tela-circle/index.theme").isFile) { "Tela Circle图标主题不完整" }
        val iconCache = File(icons, "Tela-circle/icon-theme.cache")
        if (telaInstalled || linuxHubIconsInstalled || !iconCache.isFile) {
            // Icon caches are optional. A stale/corrupt cache is worse than no cache:
            // GTK can always read the SVG files directly. Never let this maintenance
            // step abort XFCE startup.
            runAsRoot(
                "if command -v gtk-update-icon-cache >/dev/null 2>&1; then " +
                    "gtk-update-icon-cache -f -t /usr/share/icons/Tela-circle " +
                    ">/tmp/doro-icon-cache.log 2>&1 || rm -f /usr/share/icons/Tela-circle/icon-theme.cache; fi; " +
                    "exit 0",
                "linuxhub-icon-cache",
            )
        }
    }

    private fun installThemeAsset(
        asset: String,
        sha256: String,
        totalBytes: Long,
        requiredPaths: List<File> = emptyList(),
        cleanPaths: List<File> = emptyList(),
        force: Boolean = false,
    ): Boolean {
        val marker = File(
            paths.rootfsDir,
            "var/lib/doro/assets/${asset.substringAfterLast('/')}.sha256",
        )
        if (
            !force &&
            requiredPaths.isNotEmpty() &&
            requiredPaths.all(File::isFile) &&
            marker.isFile &&
            marker.readText().trim() == sha256
        ) return false
        verifyAsset(asset, sha256)
        cleanPaths.forEach { it.deleteRecursively() }
        context.assets.open(asset).use { input ->
            TarGzExtractor.extract(input, File(paths.rootfsDir, "usr/share"), totalBytes)
        }
        check(requiredPaths.all(File::isFile)) { "主题资源不完整：$asset" }
        marker.parentFile?.mkdirs()
        marker.writeText("$sha256\n")
        return true
    }

    private fun removeConflictingNotificationArea(username: String) {
        val autostart = File(paths.rootfsDir, "home/$username/.config/autostart").apply { mkdirs() }
        listOf("indicator-application.desktop", "indicator-messages.desktop").forEach { name ->
            val target = File(autostart, name)
            if (!target.isFile) {
                target.writeText(
                    "[Desktop Entry]\nType=Application\nName=Disabled $name\nHidden=true\n"
                )
            }
        }
        val sessions = File(paths.rootfsDir, "home/$username/.cache/sessions")
        sessions.deleteRecursively()
    }

    private fun installDesktopCompatibility() {
        val bin = File(paths.rootfsDir, "usr/local/bin").apply { mkdirs() }
        File(bin, "doro-start-xfce").delete()
        File(bin, "doro-recover-desktop").delete()
        File(bin, "doro-apply-wallpaper").delete()
        File(bin, "doro-apply-desktop-defaults").delete()
        File(bin, "xfce4-about").delete()
        File(bin, "doro-battery-status").apply {
            writeText(
                "#!/bin/sh\n" +
                    "value=\$(cat /run/doro-audio/battery-capacity 2>/dev/null || echo --)\n" +
                    "case \"\$value\" in ''|*[!0-9]*) icon=battery-missing-symbolic;; " +
                    "[0-9]|1[0-9]) icon=battery-empty-symbolic;; 2[0-9]|3[0-9]) icon=battery-caution-symbolic;; " +
                    "4[0-9]|5[0-9]|6[0-9]|7[0-9]) icon=battery-good-symbolic;; *) icon=battery-full-symbolic;; esac\n" +
                    "echo \"<icon>\$icon</icon><txt> \${value}%</txt><tool>电池电量：\${value}%</tool>\"\n"
            )
            setExecutable(true, false)
        }
        File(bin, "doro-wechat").apply {
            writeText(
                "#!/bin/sh\n" +
                    "export PULSE_SERVER=unix:\${XDG_RUNTIME_DIR}/pulse/native\n" +
                    "export QT_QPA_PLATFORM=xcb\n" +
                    "exec /usr/local/bin/doro-gpu-run /opt/wechat/wechat --no-sandbox \"\$@\"\n"
            )
            setExecutable(true, false)
        }
        File(bin, "doro-spark-store").delete()
        File(bin, "doro-libreoffice").delete()
    }

    private fun ensureSvgIconRuntime() {
        val loader = File(
            paths.rootfsDir,
            "usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/2.10.0/loaders/libpixbufloader-svg.so",
        )
        val marker = File(paths.rootfsDir, ".doro-svg-icon-runtime-v1")
        if (loader.isFile && marker.isFile) return

        val packageFile = File(paths.rootfsDir, "tmp/$LIBRSVG_COMMON_FILE")
        packageFile.parentFile?.mkdirs()
        verifyAsset(LIBRSVG_COMMON_ASSET, LIBRSVG_COMMON_SHA256)
        copyAsset(LIBRSVG_COMMON_ASSET, packageFile)
        runAsRoot(
            "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
                "dpkg --force-confdef --force-confold -i /tmp/$LIBRSVG_COMMON_FILE; " +
                "if [ -x /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/gdk-pixbuf-query-loaders ]; then " +
                "/usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/gdk-pixbuf-query-loaders --update-cache; fi; " +
                "test -f /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/2.10.0/loaders/libpixbufloader-svg.so",
            "svg-icon-runtime",
            timeoutMs = COMMAND_TIMEOUT_MS,
        )
        packageFile.delete()
        marker.writeText("$LIBRSVG_COMMON_SHA256\n")
    }

    /**
     * 产品浏览器：Firefox。资产随 APK 发布，解包在 guest 内做（宿主侧的 toybox
     * tar 不支持 .tar.xz）。安装脚本会一并铺图标、桌面项和默认浏览器绑定。
     */
    private fun ensureFirefoxProduct() {
        val marker = File(paths.rootfsDir, FirefoxProduct.MARKER_FILE)
        val binary = File(paths.rootfsDir, FirefoxProduct.BINARY_PATH)
        val installed = runCatching { marker.readText().trim() }.getOrNull()
        if (binary.isFile && installed == FirefoxProduct.VERSION_TAG) return

        verifyAsset(FirefoxProduct.ARCHIVE_ASSET, FirefoxProduct.ARCHIVE_SHA256)
        val stage = File(paths.rootfsDir, FirefoxProduct.STAGE_DIR)
        stage.deleteRecursively()
        stage.mkdirs()
        FirefoxProduct.stageFiles.forEach { name ->
            val target = File(stage, name)
            copyAsset(FirefoxProduct.assetFor(name), target)
            if (name == "install.sh" || name == "doro-firefox") {
                target.setExecutable(true, false)
            }
        }
        val archive = File(stage, FirefoxProduct.STAGED_ARCHIVE)
        copyAsset(FirefoxProduct.ARCHIVE_ASSET, File(stage, FirefoxProduct.STAGED_ARCHIVE))
        try {
            runAsRoot(
                "/bin/sh ${FirefoxProduct.STAGE_DIR}/install.sh",
                "install-firefox",
                timeoutMs = COMMAND_TIMEOUT_MS,
            )
        } finally {
            archive.delete()
        }
        check(binary.isFile) { "Firefox 安装不完整" }
        marker.writeText("${FirefoxProduct.VERSION_TAG}\n")
    }

    /** Firefox 媒体解码的补丁：解码库链接 + 必需 prefs。只跑一次。 */
    private fun ensureFirefoxMediaFix() {
        if (!File(paths.rootfsDir, FirefoxProduct.BINARY_PATH).isFile) return
        val marker = File(paths.rootfsDir, FirefoxProduct.MEDIA_MARKER_FILE)
        if (marker.isFile) return
        runAsRoot(
            FirefoxProduct.mediaFixScript(),
            "firefox-media-fix",
            timeoutMs = COMMAND_TIMEOUT_MS,
        )
        marker.writeText("firefox media fix v1\n")
    }

    /** 老 Chrome 残留清理，跑一次写标记。 */
    private fun removeLegacyChrome() {
        val marker = File(paths.rootfsDir, FirefoxProduct.CHROME_MARKER_FILE)
        if (marker.isFile) return
        runAsRoot(
            FirefoxProduct.removeLegacyChromeScript(),
            "remove-legacy-chrome",
            timeoutMs = COMMAND_TIMEOUT_MS,
        )
        marker.writeText("chrome removed\n")
    }

    private fun removeDeprecatedSparkStore() {
        val marker = File(paths.rootfsDir, ".doro-spark-store-removed-v1")
        if (marker.isFile) return
        runAsRoot(
            "export DEBIAN_FRONTEND=noninteractive; " +
                "dpkg-query -W -f='\${Status}' spark-store 2>/dev/null | grep -q 'install ok installed' && " +
                "dpkg --purge --force-depends spark-store >/dev/null 2>&1 || true; " +
                "rm -rf /opt/spark-store; " +
                "rm -f /usr/share/applications/spark-store.desktop /usr/local/bin/doro-spark-store; " +
                "find /home -path '*/.local/share/applications/spark-store.desktop' -delete 2>/dev/null || true",
            "remove-spark-store",
            timeoutMs = COMMAND_TIMEOUT_MS,
        )
        marker.writeText("spark-store removed\n")
    }

    fun stopDesktopServices() {
        audioBridge.close()
        virglServer.close()
    }

    fun stopDesktopSession() {
        val config = loadConfig() ?: return
        runCatching {
            runAsRoot(
                GnomeDesktopCompatibility.stopScript(config.username),
                "stop-gnome-session",
                timeoutMs = 15_000L,
                idleTimeoutMs = 5_000L,
            )
        }.onFailure { appendLog("WARN GNOME stop failed: ${it.message}") }
    }

    fun startDesktop(
        display: String,
        gpuAcceleration: Boolean = true,
    ): Process {
        appendLog("DESKTOP_STAGE begin backend=wd display=$display gpu=$gpuAcceleration")
        val config = requireNotNull(loadConfig()) { "Ubuntu 尚未初始化" }
        ensureInstalledPackages()
        ensureVendorRuntimeRepair()
        appendLog("DESKTOP_STAGE packages-ready")
        // Keep the client and server in lockstep after an APK update.  The
        // bridge is part of the global application environment, not a
        // per-app launcher workaround.
        installRuntime()
        ensureNetworkConfig()
        ensureTrustedCertificates()
        ensureSudoInstalled(config.username)
        ensureHuskLibraryPath()
        removeLegacyGpuWrappers()
        val gpuProfile = migrateLegacySoftwareGpuProfile(config, gpuAcceleration)
        val gpuCapability = prepareGpuRuntime(gpuProfile, gpuAcceleration)
        appendLog("GPU_CAPABILITY ${gpuCapability.id}")
        appendLog("GPU_RENDER_MODE ${gpuCapability.id}")
        ensureX11ControlAsset()
        ensureDebPackageInstaller(config.username)
        ensureUserDirectories(config.username)
        // The vendor overlay does not run dpkg postinst scripts. Reconcile
        // LinuxHub-owned launchers after every update so clicking an app in
        // GNOME uses the same wrapper that was verified from the terminal.
        installDesktopCompatibility()
        patchApplicationLaunchers(File(paths.rootfsDir, "home/${config.username}"))
        ensureGnomeSessionAssets(config.username)
        // The desktop and its hardware endpoints must share one app-owned
        // helper lifecycle. Starting here also covers resumed sessions where
        // onCreate ran before the rootfs was available.
        HuskBridgeController.ensureStarted(context)
        appendLog("DESKTOP_STAGE runtime-ready")

        // Start the host-side FIFO reader before the guest session starts
        // PulseAudio. This closes the first-open race for module-pipe-sink
        // without making desktop launch depend on a working AudioTrack.
        runCatching { audioBridge.start() }
            .onFailure { appendLog("WARN audio bridge unavailable: ${it.message}") }

        val script = "printf 'stage=session-user\\n' >>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            "export DORO_DESKTOP_TERMINAL=1; " +
            GnomeDesktopCompatibility.sessionScript(
                display,
                config.username,
                gpuCapability,
                busScope = context.packageName.substringAfterLast('.'),
            )
        val startSession = "printf 'stage=outer-root\\n' >>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            GnomeDesktopCompatibility.systemServicesScript() + "; " +
            "printf 'stage=before-su\\n' >>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            script
        appendLog("DESKTOP_STAGE process-create")
        val process = sessionProcess(config.username, "/bin/sh", "-c", startSession)
            .apply { environment().putAll(loginEnvironment()) }
            .redirectErrorStream(true)
            .start()
        appendLog("DESKTOP_STAGE process-started")
        return process
    }

    /** Executes a non-interactive command inside the initialized Ubuntu container. */
    fun executeContainerCommand(
        command: String,
        timeoutMs: Long = 30_000,
        maxOutputChars: Int = 200_000
    ): CommandExecutionResult {
        require(command.isNotBlank()) { "命令不能为空" }
        require(timeoutMs in 1_000..300_000) { "超时时间必须在 1-300 秒之间" }
        require(maxOutputChars in 1_024..1_000_000) { "输出上限必须在 1KB-1MB 之间" }
        val config = requireNotNull(loadConfig()) { "Ubuntu 尚未初始化" }
        // A terminal command may run before the asynchronous startup repair
        // finishes. Install the APT hook and .deb handler synchronously here
        // so the very first apt/dpkg operation already uses the shared path.
        ensureDebPackageInstaller(config.username)
        installRuntime()
        ensureSudoInstalled(config.username)
        ensureStartupMaintenance(config.username)
        val userCommand = "cd \"\$HOME\" 2>/dev/null || true; exec /bin/sh -lc ${shell(command)}"
        val loginScript = userCommand
        val startedAt = System.nanoTime()
        val process = sessionProcess(config.username, "/bin/sh", "-c", loginScript)
            .apply { environment().putAll(loginEnvironment()) }
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder()
        var truncated = false
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        synchronized(output) {
                            if (output.length < maxOutputChars) {
                                val remaining = maxOutputChars - output.length
                                output.append(line.take(remaining)).append('\n')
                                if (line.length + 1 > remaining) truncated = true
                            } else {
                                truncated = true
                            }
                        }
                    }
                }
            }
        }.apply {
            name = "linuxhub-container-command"
            isDaemon = true
            start()
        }
        var timedOut = false
        while (process.isAlive) {
            if ((System.nanoTime() - startedAt) / 1_000_000 > timeoutMs) {
                timedOut = true
                process.destroy()
                Thread.sleep(300)
                if (process.isAlive) process.destroyForcibly()
                break
            }
            Thread.sleep(50)
        }
        reader.join(1_000)
        val exitCode = runCatching { process.exitValue() }.getOrDefault(if (timedOut) 124 else -1)
        return CommandExecutionResult(
            exitCode = exitCode,
            output = synchronized(output) { output.toString().trimEnd() },
            timedOut = timedOut,
            truncated = truncated,
            durationMs = (System.nanoTime() - startedAt) / 1_000_000
        )
    }

    private fun runAsRoot(
        script: String,
        operation: String = "configure",
        timeoutMs: Long = COMMAND_TIMEOUT_MS,
        idleTimeoutMs: Long = COMMAND_IDLE_TIMEOUT_MS,
        onActivity: (String) -> Unit = {}
    ): String {
        appendLog("COMMAND $operation")
        val builder = sessionProcess(null, "/bin/sh", "-c", script)
            .apply { environment().putAll(loginEnvironment()) }
        if (husk.isPresent) {
            val argv = builder.command()
            val libraryPath = argv.indexOf("--library-path")
                .takeIf { it >= 0 }
                ?.let { argv.getOrNull(it + 1) }
                .orEmpty()
            appendLog(
                "EXEC $operation cwd=${builder.directory()?.path.orEmpty()} " +
                    "argv0=${argv.firstOrNull().orEmpty()} " +
                    "library-path=$libraryPath runtime=husk"
            )
        }
        val process = builder.redirectErrorStream(true).start()
        val output = StringBuilder()
        val watchdog = ProcessWatchdog(timeoutMs, idleTimeoutMs)
val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        watchdog.recordActivity()
                        synchronized(output) {
                            output.appendLine(line)
                            val overflow = output.length - MAX_CAPTURED_OUTPUT_CHARS
                            if (overflow > 0) output.delete(0, overflow)
                        }
                        appendLog("[$operation] $line")
                        onActivity(line)
                    }
                }
            }.onFailure { failure ->
                if (process.isAlive) appendLog("[$operation] output reader failed: ${failure.message}")
            }
        }.apply { name = "doro-$operation-output"; isDaemon = true; start() }
        var failure: String? = null
        while (true) {
            val code = runCatching { process.exitValue() }.getOrNull()
            if (code != null) break
            Thread.sleep(WATCHDOG_POLL_MS)
            failure = when {
                watchdog.isTotalTimedOut() -> "${operation}执行超时"
                watchdog.isIdleTimedOut() -> "${operation}长时间无输出"
                else -> null
            }
            if (failure != null) {
                appendLog("WATCHDOG $failure")
                process.destroy()
                Thread.sleep(PROCESS_KILL_GRACE_MS)
                break
            }
        }
        reader.join(PROCESS_KILL_GRACE_MS)
        check(failure == null) { "$failure，已终止进程。日志：${paths.initializationLogFile.path}" }
        val code = process.waitFor()
        val captured = synchronized(output) { output.toString() }
        if (code != 0 && husk.isPresent) {
            val traps = runCatching { husk.sigsysLog.readText().takeLast(4096) }.getOrDefault("")
            if (traps.isNotBlank()) appendLog("[$operation] seccomp traps:\n$traps")
        }
        if (code != 0) {
            // 失败信息必须能读：以前把最多 256 KB 的原始输出整段塞进异常，界面上
            // 就是一屏红字，真正的原因（dpkg 报的那一行）在最末尾、要滑很久才看到。
            // 这里只带尾部，并把步骤名、退出码和完整日志位置写清楚。
            val tail = failureSummary(captured)
            check(false) {
                "${operation}失败（退出码 $code）" +
                    (if (tail.isBlank()) "" else "\n$tail") +
                    "\n—— 完整日志：${paths.initializationLogFile.path}" +
                    "（已复制到 下载/LinuxHub-初始化日志.txt）"
            }
        }
        return captured
    }
    /**
     * 失败信息只留能看的部分。
     *
     * 离线批装脚本会用 `HUSK_DPKG_*` 标记真正的结论（哪几个包没装上、dpkg -C 的
     * 审计行），其余几千行 `Preparing to unpack …` 对用户没有意义。有标记就只
     * 显示标记翻译出来的几行；没有标记的步骤才退回尾部 16 行。
     */
    private fun failureSummary(captured: String): String {
        val lines = captured.trimEnd().lines()
        val failedPackages = lines.filter { it.startsWith("HUSK_DPKG_FAILED_PACKAGE ") }
            .map { it.removePrefix("HUSK_DPKG_FAILED_PACKAGE ") }
        val errorLines = lines.filter { it.startsWith("HUSK_DPKG_ERROR_LINE ") }
            .map { it.removePrefix("HUSK_DPKG_ERROR_LINE ") }
        val auditLines = lines.filter { it.startsWith("HUSK_DPKG_AUDIT_LINE ") }
            .map { it.removePrefix("HUSK_DPKG_AUDIT_LINE ") }
        if (failedPackages.isEmpty() && auditLines.isEmpty() && errorLines.isEmpty()) {
            return lines.takeLast(FAILURE_TAIL_LINES).joinToString("\n")
        }
        // 界面上只放「根因 + 少量样本」，全量内容在导出的日志里。
        val summary = buildList {
            if (errorLines.isNotEmpty()) {
                add("根因 / dpkg 报错：")
                addAll(errorLines.take(12).map { "  $it" })
                if (errorLines.size > 12) add("  …还有 ${errorLines.size - 12} 行，见打包日志")
            }
            if (failedPackages.isNotEmpty()) {
                add("没装上的包（共 ${failedPackages.size} 个）：")
                addAll(failedPackages.take(10).map { "  $it" })
                if (failedPackages.size > 10) add("  …还有 ${failedPackages.size - 10} 个")
            }
            if (auditLines.isNotEmpty()) {
                add("仍未配置的包（共 ${auditLines.size} 行）：")
                addAll(auditLines.take(8).map { "  $it" })
                if (auditLines.size > 8) add("  …还有 ${auditLines.size - 8} 行，见打包日志")
            }
        }
        return summary.joinToString("\n")
    }

    private fun sudoAccessScript(username: String): String =
        "getent group sudo >/dev/null || groupadd sudo; " +
            "usermod -aG sudo ${shell(username)}; " +
            // Older containers were extracted by a tar reader that reduced
            // privileged binaries to 0711 and discarded SUID/SGID. Repair the
            // standard Ubuntu privilege helpers once per marker version.
            "chown 0:0 /usr/bin/su /usr/bin/passwd; " +
            "chmod 4755 /usr/bin/su /usr/bin/passwd; " +
            "test -u /usr/bin/su; test -u /usr/bin/passwd; " +
            // /usr/bin/sudo 一旦是 husk-su 的包装，就不再是 setuid 二进制：加 4755 没意义
            // （脚本的 setuid 位被内核忽略），只在它还是发行版本体时修。
            "if [ -x /usr/bin/sudo ] && ! head -c 160 /usr/bin/sudo 2>/dev/null | grep -q husk-su; " +
            "then chown 0:0 /usr/bin/sudo; chmod 4755 /usr/bin/sudo; test -u /usr/bin/sudo; fi; " +
            "mkdir -p /etc/sudoers.d; " +
            "printf '%s ALL=(ALL:ALL) ALL\\n' ${shell(username)} > /etc/sudoers.d/${shell(username)}; " +
            // Ubuntu 自带的那段 "To run a command as administrator …" 每次开终端都打印一遍，
            // 用户要求去掉；顺手在初始化里幂等清掉（桌面里的终端也读同一个 bash.bashrc）。
            "if [ -f /etc/bash.bashrc ]; then sed -i '/^# sudo hint\$/,/^fi\$/d' /etc/bash.bashrc; fi; " +
            "chmod 440 /etc/sudoers.d/${shell(username)}; " +
            "user_hash=\$(getent shadow ${shell(username)} | cut -d: -f2); " +
            "root_hash=\$(getent shadow root | cut -d: -f2); " +
            "case \"\$root_hash\" in ''|'*'|'!'*) [ -n \"\$user_hash\" ] && printf 'root:%s\\n' \"\$user_hash\" | chpasswd -e || exit 1;; esac; " +
            "test -x /usr/bin/sudo; test -r /etc/sudoers.d/${shell(username)}"

    /** One entry point for every session: the Husk loader, nothing else. */
    private fun runtimeCommand(user: String?, vararg command: String): List<String> {
        husk.prepare()
        return husk.command(user, command.toList())
    }

    /** A process builder that starts in the directory the runtime needs. */
    private fun sessionProcess(user: String?, vararg command: String): ProcessBuilder {
        val builder = ProcessBuilder(runtimeCommand(user, *command))
        // The embedded shim reads these from the loader's own environment at
        // _dl_init. The same values are repeated after env -i for child execs.
        builder.directory(paths.rootfsDir)
        builder.environment().putAll(husk.bootstrapEnvironment())
        return builder
    }

    /**
     * Ask the guest for the library directories its own binaries declare.
     *
     * glibc resolves `DT_RUNPATH` inside the loader, where no GOT interposition
     * exists, so a private directory such as `/usr/libexec/sudo` is searched in
     * the host namespace and missed - `sudo` could not find `libsudo_util.so.0`
     * and gio's proxy module could not find `libpxbackend-1.0.so`, both of which
     * are present in the rootfs (Husk evidence 139 §3.1). `husk-ldconfig
     * --library-path-file` walks the guest, collects every absolute RUNPATH and
     * writes it to `/etc/ld.so.husk-path`; [HuskRuntime.libraryPath] then feeds
     * them to the loader as a search path.
     *
     * Cheap enough to redo whenever the package set may have changed (a few
     * seconds), and doing nothing is safe: the fallback list keeps the desktop's
     * known private directories in place.
     */
    private fun ensureHuskLibraryPath() {
        if (!husk.isPresent) return
        if (!File(paths.rootfsDir, "usr/sbin/husk-ldconfig").isFile) return
        runCatching {
            runAsRoot(
                "test -x /usr/sbin/husk-ldconfig && /usr/sbin/husk-ldconfig --library-path-file /etc/ld.so.husk-path",
                "husk-library-path",
                timeoutMs = 180_000L,
                idleTimeoutMs = 60_000L,
            )
        }.onFailure { appendLog("WARN husk library path: ${it.message}") }
    }

    /** Extract the Husk loader + guest account tools from the APK (idempotent). */
    private fun ensureHuskRuntime() {
        if (!paths.rootfsDir.isDirectory) return
        runCatching { husk.ensureInstalled { asset, dest -> copyAsset(asset, dest) } }
            .onFailure { appendLog("WARN husk runtime unavailable: ${it.message}") }
    }

    /**
     * Put the runtime where a session can execute it.
     *
     * Everything proot needed beside it - its loader, libtalloc/libandroid-shmem,
     * the getifaddrs bridge server and the `LD_PRELOAD` line that installed the
     * client - is gone: the shim synthesises `/proc`, `/dev`, mount points and
     * the interface list itself (evidence 112/116/121), so none of it belongs in
     * a Husk container.
     */
    private fun installRuntime() {
        ensureHuskRuntime()
        writeGuestRuntimeFiles()
    }

    /**
     * Files the guest reads out of `/run` that only the host can produce.
     *
     * Under proot these arrived through `-b`, so they lived in the app's private
     * directory. Husk makes `/run/doro-audio` real *inside* the rootfs, so the
     * battery reading has to be written there instead (the guest applet reads
     * `/run/doro-audio/battery-capacity`).
     */
    private fun writeGuestRuntimeFiles() {
        if (!paths.rootfsDir.isDirectory) return
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val capacity = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        runCatching {
            paths.audioDir.mkdirs()
            File(paths.audioDir, "battery-capacity").writeText("$capacity\n")
        }.onFailure { appendLog("WARN battery status: ${it.message}") }
    }

    private fun copyAsset(asset: String, target: File) {
        target.parentFile?.mkdirs()
        val temporary = File(
            target.parentFile,
            "${target.name}.tmp-${android.os.Process.myPid()}-${Thread.currentThread().id}-${System.nanoTime()}",
        )
        try {
            context.assets.open(asset).use { input -> temporary.outputStream().use(input::copyTo) }
            check(temporary.renameTo(target)) { "运行时资源替换失败：${target.name}" }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun verifyAsset(asset: String, expectedSha256: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        context.assets.open(asset).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        check(actual == expectedSha256) {
            "内置资源校验失败：$asset（期望 $expectedSha256，实际 $actual）"
        }
    }

    private fun installMesaGpuRuntime() {
        if (!MesaGpuRuntime.isReady(paths.rootfsDir, paths.mesaGpuReadyMarker)) {
            appendLog("MESA runtime repair: marker exists but critical files do not match")
            verifyAsset(MESA_GPU_ASSET, MESA_GPU_SHA256)
            context.assets.open(MESA_GPU_ASSET).use { input ->
                TarGzExtractor.extract(input, paths.rootfsDir, MESA_GPU_ASSET_SIZE)
            }
            runAsRoot(
                "rm -rf /root/.cache/mesa_shader_cache /home/*/.cache/mesa_shader_cache; " +
                    "rm -f /.doro-mesa-gpu-26.2-isolated-v2-ready " +
                    "/usr/lib/aarch64-linux-gnu/libgallium-26.2.0-devel.so; " +
                    "ldconfig && " +
                    "test -f /usr/lib/aarch64-linux-gnu/libgallium-27.0.0-devel.so && " +
                    "test -f /usr/lib/aarch64-linux-gnu/libvulkan_freedreno.so && " +
                    "test -f /usr/lib/aarch64-linux-gnu/dri/zink_dri.so && " +
                    "test -f /usr/lib/aarch64-linux-gnu/dri/virtio_gpu_dri.so && " +
                    "test -f /usr/lib/aarch64-linux-gnu/dri/termuxva_drv_video.so && " +
                    "test -f /usr/share/vulkan/icd.d/freedreno_icd.aarch64.json",
                "mesa-gpu-runtime"
            )
            check(MesaGpuRuntime.filesReady(paths.rootfsDir, MesaGpuRuntime.criticalFiles)) {
                "Mesa 27运行时不完整：关键DRI/Gallium文件校验失败"
            }
            paths.mesaGpuReadyMarker.writeText(MesaGpuRuntime.VERSION + "\n")
        }
        removeLegacyGpuWrappers()
    }

    private fun removeLegacyGpuWrappers() {
        val wrapperDir = File(paths.rootfsDir, "usr/local/lib/doro-software-bin").apply { mkdirs() }
        listOf("xfwm4", "xfdesktop", "xfce4-panel", "plank").forEach { command ->
            File(wrapperDir, command).delete()
        }
    }

    /** `HUSK_DPKG_CONFIGURE 轮次 i/n 包名` —— 收尾逐包配置的进度行。 */
    private val configureMarker = Regex("""^HUSK_DPKG_CONFIGURE\s+(\d+)\s+(\d+)/(\d+)\s+(.+)$""")

    private fun installGnomePackages(onProgress: (InitializationProgress) -> Unit) {
        if (reconcileInstalledGnomeProfile()) return

        // 中断重来时不要再把 532MB 的 tar 解一遍：解过一次且资产没变就复用。
        // 只有这样「重试」才是从断点继续，而不是整轮从头再来。
        val extractMarker = File(paths.offlinePackagesDir, ".extracted")
        val reuseExtracted = extractMarker.isFile &&
            runCatching { extractMarker.readText().trim() }.getOrNull() == GNOME_SHA256 &&
            File(paths.offlinePackagesDir, GNOME_PACKAGE_LIST).isFile
        if (!reuseExtracted) {
            paths.offlinePackagesDir.deleteRecursively()
            paths.offlinePackagesDir.mkdirs()
            verifyAsset(GNOME_ASSET, GNOME_SHA256)
            extractAsset(
                GNOME_ASSET,
                paths.offlinePackagesDir,
                InitializationProgressPlan.GNOME_ARCHIVE_START,
                InitializationProgressPlan.GNOME_ARCHIVE_END,
                "正在准备桌面组件",
                onProgress,
            )
            copyAsset(
                GNOME_PACKAGE_LIST_ASSET,
                File(paths.offlinePackagesDir, GNOME_PACKAGE_LIST),
            )
            extractMarker.writeText(GNOME_SHA256)
        } else {
            onProgress(createContainerProgress(
                "桌面组件已就绪，继续上次没装完的包",
                InitializationProgressPlan.GNOME_ARCHIVE_END,
            ))
        }
        // 应用包数量：用户要看的是「系统 729 + 应用 N」，不是只有 729。
        val vendorPackageCount = runCatching {
            context.assets.open(VENDOR_PACKAGE_LIST_ASSET).bufferedReader().useLines { lines ->
                lines.count { it.isNotBlank() }
            }
        }.getOrDefault(0)
        var totalPackages = runCatching {
            File(paths.offlinePackagesDir, GNOME_PACKAGE_LIST)
                .readLines()
                .count(String::isNotBlank)
        }.getOrDefault(0)
        val processedPackageNames = linkedSetOf<String>()
        var pendingPackagesLeft = 0
        // 进入收尾（729 个解包完）之后，dpkg 自己吐的 "Setting up xxx" 一律不再当进度行：
        // 它只带 729/729 和老百分比，会把进度条压回 62，看起来永远卡住。
        var converging = false
        onProgress(createContainerProgress(
            "正在安装桌面、中文环境和常用应用",
            InitializationProgressPlan.GNOME_PACKAGES_START,
        ))
        runAsRoot(
            OfflineInstallScript.build(GNOME_PACKAGE_LIST),
            "gnome-packages",
            timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
            idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
            onActivity = { line ->
                // 收尾有包没配上也不再让整轮失败：记一条，其余照走，系统照样能进。
                if (line.startsWith("HUSK_DPKG_PENDING ") ||
                    line.startsWith("HUSK_DPKG_CONFIGURE ") ||
                    line.startsWith("HUSK_DPKG_PARTIAL ")
                ) {
                    converging = true
                }
                if (line.startsWith("HUSK_DPKG_PARTIAL ")) {
                    val partial = line.removePrefix("HUSK_DPKG_PARTIAL ").trim().toIntOrNull() ?: 0
                    if (partial > 0) {
                        appendLog("DPKG PARTIAL: $partial 个包未完成配置，初始化继续")
                        partialPackageIssues = partial
                    } else {
                        partialPackageIssues = 0
                    }
                    return@runAsRoot
                }
                // 收尾每轮开头：还剩多少个包没配上。
                if (line.startsWith("HUSK_DPKG_PENDING ")) {
                    pendingPackagesLeft = line.removePrefix("HUSK_DPKG_PENDING ").trim()
                        .toIntOrNull() ?: 0
                    if (pendingPackagesLeft > 0) {
                        onProgress(
                            createContainerProgress(
                                "收尾配置：还有 $pendingPackagesLeft 个包没配好，开始逐个配置",
                                InitializationProgressPlan.CONVERGE_START,
                                tasks = snapshotTasks(),
                            ),
                        )
                    }
                    return@runAsRoot
                }
                // 收尾逐包配置：`HUSK_DPKG_CONFIGURE 轮次 i/n 包名`。
                // 这一段必须走 CONVERGE 区间，不能落回 42~62 的安装区间：
                // 729 个包早就全计满了，42 + 20*729/729 恒等于 62，进度条会在
                // 收尾那十几分钟里钉死在 62% —— 上一版看起来「卡住」就是这个原因。
                configureMarker.find(line)?.let { hit ->
                    val round = hit.groupValues[1].toIntOrNull() ?: 1
                    val index = hit.groupValues[2].toIntOrNull() ?: 0
                    val count = hit.groupValues[3].toIntOrNull() ?: 0
                    val packageName = hit.groupValues[4].trim()
                    val head = InitializationProgressPlan.CONVERGE_START
                    val span = (InitializationProgressPlan.CONVERGE_END - head).coerceAtLeast(1)
                    val percent = if (count > 0) head + span * index / count else head
                    val text = if (count > 0) {
                        "收尾配置第 $round 轮：正在配置 $packageName（$index/$count）"
                    } else {
                        "收尾配置第 $round 轮：正在配置 $packageName"
                    }
                    onProgress(createContainerProgress(
                        text,
                        percent.coerceIn(0, 99),
                        tasks = snapshotTasks(),
                    ))
                    return@runAsRoot
                }
                // 收尾阶段的原始 dpkg 输出直接忽略，只认我们自己的 CONFIGURE 行。
                if (converging) return@runAsRoot
                OfflineInstallProgress.totalFrom(line)?.let { declared ->
                    if (declared > 0) totalPackages = declared
                }
                val action = OfflineInstallProgress.parse(line)
                if (action?.countsAsProcessedPackage == true) {
                    processedPackageNames += action.packageKey
                }
                val processedPackages = processedPackageNames.size.coerceAtMost(totalPackages)
                val packageFraction = if (totalPackages > 0) {
                    val from = InitializationProgressPlan.GNOME_PACKAGES_START / 100f
                    val to = InitializationProgressPlan.GNOME_PACKAGES_END / 100f
                    from + ((to - from) * processedPackages / totalPackages)
                } else {
                    InitializationProgressPlan.GNOME_PACKAGES_START / 100f
                }
                onProgress(
                    createContainerProgress(
                        OfflineInstallProgress.message(action, totalPackages, processedPackages),
                        (packageFraction * 100f).toInt(),
                        packageFraction,
                        snapshotTasks(),
                    ),
                )
            },
        )
        onProgress(createContainerProgress(
            "桌面组件已就绪（$totalPackages 个系统包），接下来安装 $vendorPackageCount 个应用包",
            InitializationProgressPlan.GNOME_COMPLETE,
        ))

        ensureTunaAptMirror()
        ensureHostnameResolution()
        step("sys-locale", InitializationProgressPlan.GNOME_COMPLETE,
            "正在生成中文语言环境")
        runAsRoot(
            "sed -i 's/^# *zh_CN.UTF-8 UTF-8/zh_CN.UTF-8 UTF-8/' /etc/locale.gen; " +
                "locale-gen zh_CN.UTF-8; " +
                "update-locale LANG=zh_CN.UTF-8 LANGUAGE=zh_CN:zh LC_ALL=zh_CN.UTF-8; " +
                "locale -a | grep -qi '^zh_CN\\.utf8$'",
            "gnome-locale",
        )
        step("sys-check", InitializationProgressPlan.GNOME_COMPLETE + 1,
            "正在校验桌面组件完整性")
        runAsRoot(GnomeInstallCheckScript.check(), "gnome-packages-check")
        step("sys-icons", InitializationProgressPlan.GNOME_COMPLETE + 2,
            "正在安装图标主题")
        ensureYaruIconTheme()
        // 只有全部配置完成才写「桌面层就绪」标记并清掉离线包。
        // 有包没配上时保留现场：重试能直接续跑，而不是把已经解好的 532MB 再解一遍。
        if (partialPackageIssues > 0) {
            appendLog("GNOME 未全部配置完成（$partialPackageIssues 个包），保留离线包以便续跑")
        } else {
            paths.offlinePackagesDir.deleteRecursively()
            paths.gnomeReadyMarker.writeText("$GNOME_MARKER_VERSION\n")
        }
    }

    /**
     * Desktop assets are versioned independently from the installed package set.
     * A changed APK asset must not reinstall every package in an existing desktop.
     */
    private fun reconcileInstalledGnomeProfile(): Boolean {
        val installedVersion = runCatching {
            paths.gnomeReadyMarker.readText().trim()
        }.getOrNull().orEmpty()
        if (installedVersion == GNOME_MARKER_VERSION) return true
        if (!installedVersion.startsWith(GNOME_MARKER_PREFIX)) return false

        val pendingDpkgJournal = File(paths.rootfsDir, "var/lib/dpkg/updates/tmp.i")
        if (pendingDpkgJournal.isFile) {
            runAsRoot(
                "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
                    "dpkg --force-confdef --force-confold --configure -a",
                "gnome-dpkg-recovery",
                timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
                idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
            )
        }
        ensureYaruIconTheme()
        paths.gnomeReadyMarker.writeText("$GNOME_MARKER_VERSION\n")
        return true
    }

    private fun ensureYaruIconTheme() {
        val ready = runCatching {
            runAsRoot(
                "dpkg-query -W -f='\${Status}' yaru-theme-icon 2>/dev/null | " +
                    "grep -qx 'install ok installed' && " +
                    "test -e /usr/share/icons/Yaru/index.theme",
                "yaru-theme-check",
                timeoutMs = 60_000L,
                idleTimeoutMs = 30_000L,
            )
        }.isSuccess
        if (ready) {
            ensureYaruAppGridIcon()
            return
        }

        val packageFile = File(paths.rootfsDir, "tmp/$YARU_THEME_ICON_PACKAGE_FILE")
        packageFile.parentFile?.mkdirs()
        context.assets.open(GNOME_ASSET).use { input ->
            TarGzExtractor.extractEntry(
                source = input,
                destination = packageFile,
                entryName = "packages/$YARU_THEME_ICON_PACKAGE_FILE",
                totalBytes = GNOME_ASSET_SIZE,
            )
        }
        try {
            runAsRoot(
                "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
                    "dpkg --force-confdef --force-confold -i /tmp/$YARU_THEME_ICON_PACKAGE_FILE; " +
                    "dpkg --force-confdef --force-confold --configure -a; " +
                    "test -z \"\$(dpkg -C 2>&1)\"",
                "yaru-theme-icon",
                timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
                idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
            )
        } finally {
            packageFile.delete()
        }
        ensureYaruAppGridIcon()
    }

    private fun ensureYaruAppGridIcon() {
        runAsRoot(
            "if [ -f /usr/share/icons/Yaru/scalable/actions/view-app-grid-ubiquity-symbolic.svg ]; then " +
                "cp -f /usr/share/icons/Yaru/scalable/actions/view-app-grid-ubiquity-symbolic.svg " +
                "/usr/share/icons/Yaru/scalable/actions/view-app-grid-linuxhub-ubuntu-min-symbolic.svg; " +
                "if command -v gtk-update-icon-cache >/dev/null 2>&1; then " +
                "gtk-update-icon-cache -f -t /usr/share/icons/Yaru " +
                ">/tmp/doro-yaru-icon-cache.log 2>&1 || true; fi; fi",
            "yaru-app-grid-icon",
            timeoutMs = 60_000L,
            idleTimeoutMs = 30_000L,
        )
    }

    /** Legacy 1.x bootstrap installer retained for source-level rollback. */
    private fun installBootstrapPackages(onProgress: (InitializationProgress) -> Unit) {
        val installedVersion = runCatching {
            paths.bootstrapReadyMarker.readText().trim()
        }.getOrNull()
        if (installedVersion == BOOTSTRAP_MARKER_VERSION) return

        paths.offlinePackagesDir.deleteRecursively()
        paths.offlinePackagesDir.mkdirs()
        verifyAsset(BOOTSTRAP_ASSET, BOOTSTRAP_SHA256)
        extractAsset(
            BOOTSTRAP_ASSET,
            paths.offlinePackagesDir,
            35,
            44,
            "正在准备应用组件",
            onProgress
        )
        copyAsset(
            BOOTSTRAP_PACKAGE_LIST_ASSET,
            File(paths.offlinePackagesDir, BOOTSTRAP_PACKAGE_LIST)
        )
        onProgress(createContainerProgress("正在安装桌面和常用应用", 44))
        runAsRoot(
            OfflineInstallScript.build(BOOTSTRAP_PACKAGE_LIST),
            "bootstrap-packages",
            timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
            idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
            onActivity = { line ->
                onProgress(createContainerProgress("正在配置应用组件", 44))
            }
        )

        ensureTunaAptMirror()
        ensureHostnameResolution()
        runAsRoot(
            "sed -i 's/^# *zh_CN.UTF-8 UTF-8/zh_CN.UTF-8 UTF-8/' /etc/locale.gen; " +
                "locale-gen zh_CN.UTF-8; " +
                "update-locale LANG=zh_CN.UTF-8 LANGUAGE=zh_CN:zh LC_ALL=zh_CN.UTF-8; " +
                "locale -a | grep -qi '^zh_CN\\.utf8$'",
            "chinese-locale"
        )
        runAsRoot(
            "command -v sudo curl file less zip unzip bzip2 perl vim top killall ifconfig " +
                "aria2c strace sl dig ping traceroute whois socat nc glxinfo vulkaninfo " +
                "startxfce4 fcitx5 thunar mousepad xfce4-terminal plank bluetoothctl nmcli >/dev/null; " +
                "test -f /usr/share/applications/thunar.desktop; " +
                "test -f /usr/share/applications/xfce4-terminal.desktop; " +
                "test -f /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/2.10.0/loaders/libpixbufloader-svg.so; " +
                "/usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/gdk-pixbuf-query-loaders --update-cache; " +
                "grep -q 'libpixbufloader-svg.so' /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/2.10.0/loaders.cache; " +
                "test -z \"\$(dpkg -C 2>&1)\"",
            "bootstrap-packages-check"
        )
        paths.offlinePackagesDir.deleteRecursively()
        paths.bootstrapReadyMarker.writeText("$BOOTSTRAP_MARKER_VERSION\n")
    }

    private fun verifyGpuRuntime() {
        runAsRoot(
            "command -v glxinfo vulkaninfo >/dev/null && " +
                "test -f /usr/lib/aarch64-linux-gnu/libvulkan_freedreno.so && " +
                "test -f /usr/lib/aarch64-linux-gnu/dri/zink_dri.so && " +
                "test -f /usr/share/vulkan/icd.d/freedreno_icd.aarch64.json",
            "gpu-runtime-check"
        )
    }

    private fun installFastfetch(onProgress: (InitializationProgress) -> Unit) {
        if (paths.fastfetchReadyMarker.isFile && runCatching {
                runAsRoot("command -v fastfetch >/dev/null", "fastfetch-check")
            }.isSuccess) return
        onProgress(createContainerProgress(
            "正在准备终端",
            InitializationProgressPlan.FASTFETCH,
        ))
        val packageFile = File(paths.rootfsDir, "tmp/$FASTFETCH_FILE")
        packageFile.parentFile?.mkdirs()
        verifyAsset(FASTFETCH_ASSET, FASTFETCH_SHA256)
        copyAsset(FASTFETCH_ASSET, packageFile)
        runAsRoot(
            "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1; dpkg --force-confdef --force-confold -i /tmp/$FASTFETCH_FILE; command -v fastfetch >/dev/null",
            "fastfetch",
            timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS
        )
        packageFile.delete()
        paths.fastfetchReadyMarker.writeText("fastfetch-2.66.0\n")
    }

    private fun installVendorApps(onProgress: (InitializationProgress) -> Unit) {
        val installedVersion = runCatching { paths.vendorAppsReadyMarker.readText().trim() }.getOrNull()
        if (!VendorAppsUpgradePolicy.requiresInstall(installedVersion, VENDOR_APPS_SHA256)) return
        appendLog("VENDOR_APPS migration-start previous=${installedVersion ?: "none"}")
        paths.vendorRuntimeRepairMarker.delete()
        paths.offlinePackagesDir.deleteRecursively()
        paths.offlinePackagesDir.mkdirs()
        verifyAsset(VENDOR_APPS_ASSET, VENDOR_APPS_SHA256)
        extractAsset(
            VENDOR_APPS_ASSET,
            paths.offlinePackagesDir,
            InitializationProgressPlan.VENDOR_ARCHIVE_START,
            InitializationProgressPlan.VENDOR_ARCHIVE_END,
            "正在解压桌面应用离线包",
            onProgress,
        )
        copyAsset(
            VENDOR_PACKAGE_LIST_ASSET,
            File(paths.offlinePackagesDir, VENDOR_PACKAGE_LIST),
        )
        val applicationTasks = VendorAppTasks.parse(
            File(paths.offlinePackagesDir, VENDOR_APP_TASKS_FILE).readText(),
        )
        val dependencyFiles = VendorAppTasks.parseDependencies(
            File(paths.offlinePackagesDir, VENDOR_DEPENDENCIES_FILE).readText(),
        )
        var tasks = buildList {
            add(
                InstallationTaskProgress(
                    key = VENDOR_DEPENDENCY_TASK_KEY,
                    label = "应用共享运行库",
                    detail = "${dependencyFiles.size} 个组件",
                    idleTimeoutSeconds = (OFFLINE_INSTALL_IDLE_TIMEOUT_MS / 1_000L).toInt(),
                ),
            )
            addAll(
                applicationTasks.map {
                    InstallationTaskProgress(
                        key = it.key,
                        label = it.label,
                        detail = if (it.packageFiles.size == 1) {
                            it.packageFiles.single()
                        } else {
                            "${it.packageFiles.size} 个安装包"
                        },
                    )
                },
            )
            add(
                InstallationTaskProgress(
                    key = VENDOR_REFRESH_TASK_KEY,
                    label = "刷新应用菜单和系统缓存",
                    detail = "图标、桌面入口、MIME 与字体",
                ),
            )
            add(
                InstallationTaskProgress(
                    key = VENDOR_VERIFY_TASK_KEY,
                    label = "桌面应用完整性校验",
                    detail = "检查可执行文件、运行库和桌面入口",
                ),
            )
        }
        var completedTasks = 0
        var activeTaskKey: String? = null
        val failures = mutableListOf<String>()

        fun publishTasks(message: String? = null) {
            val start = InitializationProgressPlan.VENDOR_TASKS_START / 100f
            val end = InitializationProgressPlan.VENDOR_TASKS_END / 100f
            val fraction = start + ((end - start) * completedTasks / tasks.size.coerceAtLeast(1))
            onProgress(
                createContainerProgress(
                    message ?: "正在部署应用（$completedTasks/${tasks.size}）",
                    (fraction * 100f).toInt(),
                    fraction,
                    tasks,
                ),
            )
        }

        fun updateTask(
            key: String,
            status: InstallationTaskStatus,
            detail: String,
        ) {
            tasks = tasks.map { task ->
                if (task.key == key) {
                    task.copy(
                        status = status,
                        detail = detail,
                        updatedAtMs = System.nanoTime() / 1_000_000L,
                    )
                } else {
                    task
                }
            }
            activeTaskKey = key.takeIf { status == InstallationTaskStatus.RUNNING }
            publishTasks()
        }

        fun installTask(
            task: InstallationTaskProgress,
            script: String,
            timeoutMs: Long,
            idleTimeoutMs: Long,
        ) {
            ensureMergedUsrLayout(onProgress = null)
            updateTask(
                task.key,
                InstallationTaskStatus.RUNNING,
                "${task.detail.ifBlank { "准备执行" }}，看门狗已启动",
            )
            try {
                runAsRoot(
                    script,
                    "vendor-${task.key}",
                    timeoutMs = timeoutMs,
                    idleTimeoutMs = idleTimeoutMs,
                    onActivity = { line ->
                        if (activeTaskKey == task.key && line.isNotBlank()) {
                            updateTask(
                                task.key,
                                InstallationTaskStatus.RUNNING,
                                line.trim().take(72),
                            )
                        }
                    },
                )
                updateTask(task.key, InstallationTaskStatus.SUCCESS, "安装完成")
            } catch (error: Throwable) {
                val message = error.message.orEmpty().ifBlank { "未知安装错误" }
                val timedOut = message.contains("超时") || message.contains("无输出")
                val failureDetail = summarizeInstallFailure(message, timedOut)
                updateTask(
                    task.key,
                    if (timedOut) InstallationTaskStatus.TIMEOUT else InstallationTaskStatus.FAILED,
                    failureDetail,
                )
                failures += "${task.label}：$failureDetail"
            } finally {
                completedTasks++
                publishTasks()
            }
        }

        val systemTaskCount = tasks.size - applicationTasks.size
        publishTasks(
            "准备部署 ${tasks.size} 个任务（${applicationTasks.size} 个应用 + ${systemTaskCount} 个系统步骤）",
        )
        val dependencyTask = tasks.first { it.key == VENDOR_DEPENDENCY_TASK_KEY }
        installTask(
            dependencyTask,
            vendorExtractScript(dependencyFiles),
            timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
            idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
        )
        applicationTasks.forEach { publishedTask ->
            val task = tasks.first { it.key == publishedTask.key }
            installTask(
                task,
                vendorExtractScript(publishedTask.packageFiles),
                timeoutMs = VENDOR_APP_TIMEOUT_MS,
                idleTimeoutMs = VENDOR_APP_IDLE_TIMEOUT_MS,
            )
        }
        ensureMergedUsrLayout(onProgress = null)
        installTask(
            tasks.first { it.key == VENDOR_REFRESH_TASK_KEY },
            vendorRefreshScript(),
            timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
            idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
        )
        installTask(
            tasks.first { it.key == VENDOR_VERIFY_TASK_KEY },
            VendorAppsCheckScript.check(),
            timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
            idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
        )
        if (failures.isNotEmpty()) {
            publishTasks("应用部署失败 ${failures.size} 项")
            throw IllegalStateException(
                "应用部署未完成（${failures.size} 项）：\n${failures.joinToString("\n")}",
            )
        }
        val completedFraction = InitializationProgressPlan.VENDOR_COMPLETE / 100f
        onProgress(createContainerProgress(
            "全部应用部署完成",
            InitializationProgressPlan.VENDOR_COMPLETE,
            completedFraction,
            tasks,
        ))
        paths.offlinePackagesDir.deleteRecursively()
        paths.vendorAppsReadyMarker.writeText(
            "${VendorAppsUpgradePolicy.marker(VENDOR_APPS_SHA256)}\n",
        )
        appendLog("VENDOR_APPS migration-complete")
    }

    private fun vendorExtractScript(files: List<String>): String = buildString {
        append("set -eu; ")
        append("tar --help 2>/dev/null | grep -q -- '--keep-directory-symlink' || ")
        append("{ printf '系统 tar 不支持合并 /usr 安全解包\\n' >&2; exit 1; }; ")
        files.forEach { file ->
            append("printf '展开 %s\\n' ")
            append(shell(file.removeSuffix(".deb")))
            append("; /usr/bin/dpkg-deb --fsys-tarfile ")
            append(shell("$OFFLINE_PACKAGES_PATH/$file"))
            append(" | tar --keep-directory-symlink --same-owner -xpf - -C /; ")
        }
    }

    private fun vendorRefreshScript(): String =
        "set -eu; " +

            "test -x /usr/local/bin/doro-refresh-launchers || " +
            "{ printf '缺少统一桌面入口修补器\n' >&2; exit 1; }; " +
            "/usr/local/bin/doro-refresh-launchers; " +
            "mkdir -p /etc/ca-certificates /etc/ssl/certs; " +
            "find /usr/share/ca-certificates -type f -name '*.crt' | " +
            "sed 's#^/usr/share/ca-certificates/##' | LC_ALL=C sort > /etc/ca-certificates.conf; " +
            "test -s /etc/ca-certificates.conf; " +
            "command -v update-ca-certificates >/dev/null 2>&1 || { printf '缺少 update-ca-certificates\\n' >&2; exit 1; }; " +
            "update-ca-certificates --fresh; " +
            "test -s /etc/ssl/certs/ca-certificates.crt; " +
            "command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database -q /usr/share/applications || :; " +
            "command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || :; " +
            "command -v glib-compile-schemas >/dev/null 2>&1 && glib-compile-schemas /usr/share/glib-2.0/schemas || :; " +
            "command -v update-mime-database >/dev/null 2>&1 && update-mime-database /usr/share/mime || :; " +
            "command -v gdk-pixbuf-query-loaders >/dev/null 2>&1 && gdk-pixbuf-query-loaders > /usr/lib/aarch64-linux-gnu/gdk-pixbuf-2.0/2.10.0/loaders.cache 2>/dev/null || :; " +
            "command -v fc-cache >/dev/null 2>&1 && fc-cache -fs >/dev/null 2>&1 || :; " +
            VendorRuntimeRepair.script()

    private fun extractAsset(
        asset: String,
        destination: File,
        startPercent: Int,
        endPercent: Int,
        message: String,
        onProgress: (InitializationProgress) -> Unit
    ) {
        val assetSize = when (asset) {
            GNOME_ASSET -> GNOME_ASSET_SIZE
            BOOTSTRAP_ASSET -> BOOTSTRAP_ASSET_SIZE
            VENDOR_APPS_ASSET -> VENDOR_APPS_ASSET_SIZE
            else -> 0L
        }
        context.assets.open(asset).use { input ->
            TarGzExtractor.extract(input, destination, assetSize) { archivePercent ->
                val percent = startPercent + ((endPercent - startPercent) * archivePercent / 100)
                onProgress(createContainerProgress("$message $archivePercent%", percent))
            }
        }
    }

    private fun createContainerProgress(
        message: String,
        percent: Int,
        fraction: Float? = null,
        tasks: List<InstallationTaskProgress>? = null,
    ) = InitializationProgress(
        InitializationStep.CREATE_CONTAINER,
        message,
        percent,
        fraction,
        // 默认带上部署清单：任何一条进度更新都不能让 16 项列表在界面上消失。
        tasks ?: snapshotTasks(),
    )

    private fun ensureMergedUsrLayout(
        onProgress: ((InitializationProgress) -> Unit)? = null,
    ) {
        onProgress?.invoke(createContainerProgress(
            "正在检查 Ubuntu 系统加载器",
            InitializationProgressPlan.LOADER_CHECK,
        ))
        val moved = MergedUsrLayout.repair(paths.rootfsDir)
        if (moved > 0) appendLog("MERGED_USR repaired entries=$moved")
        val loader = File(paths.rootfsDir, "lib/ld-linux-aarch64.so.1")
        check(loader.isFile) { "Ubuntu 动态加载器仍不可用：/lib/ld-linux-aarch64.so.1" }
        val dpkgDeb = File(paths.rootfsDir, "usr/bin/dpkg-deb")
        check(dpkgDeb.isFile) { "Ubuntu 离线安装器缺失：/usr/bin/dpkg-deb" }
    }

    private fun writeContainerFiles() {
        ensureNetworkConfig()
        installChineseTranslationPolicy()
        File(paths.rootfsDir, "etc/hostname").writeText("ubuntu\n")
        val hosts = File(paths.rootfsDir, "etc/hosts")
        val hostnameLine = "127.0.1.1 ubuntu"
        if (!hosts.readText().lineSequence().any { it.trim() == hostnameLine }) hosts.appendText("$hostnameLine\n")
    }

    private fun userCreationScript(username: String, password: CharArray): String {
        val credentials = "$username:${password.concatToString()}"
        // `useradd`/`chpasswd` are wrappers around husk-usermgr once the Husk
        // runtime is installed (see HuskRuntime), so the same script serves both.
        return "id -u ${shell(username)} >/dev/null 2>&1 || useradd -m -s /bin/bash ${shell(username)}; " +
            "mkdir -p /home/${shell(username)}; printf '%s\\n' ${shell(credentials)} | chpasswd"
    }

    private fun environmentScript(username: String): String =
        // No LD_PRELOAD line: Husk interposes AF_NETLINK itself (evidence 116/121),
        // so the getifaddrs bridge proot needed is gone (see installRuntime).
        "printf '%s\\n' 'export LANG=zh_CN.UTF-8' 'export LC_ALL=zh_CN.UTF-8' 'export LANGUAGE=zh_CN:zh' 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games'" +
            " > /etc/profile.d/doro.sh && " +
            "ln -snf /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && " +
            "printf '%s\\n' 'Asia/Shanghai' > /etc/timezone && " +
            "touch /home/${shell(username)}/.bashrc && " +
            "grep -qF 'export PS1=\\u@ubuntu:\\w\\$ ' /home/${shell(username)}/.bashrc || " +
            "printf '%s\\n' 'export PS1=\"\\[\\033[01;32m\\]\\u@\\h\\[\\033[00m\\]:\\[\\033[01;34m\\]\\w\\[\\033[00m\\]\\$ \"' >> /home/${shell(username)}/.bashrc; " +
            "chown -R ${shell(username)}:${shell(username)} /home/${shell(username)}"

    fun loadInitializationState(): InitializationState? {
        if (!paths.initializationStateFile.isFile) return null
        return runCatching {
            val values = Properties().apply { paths.initializationStateFile.inputStream().use(::load) }
            InitializationState(
                username = values.getProperty("username"),
                components = values.getProperty("components", "").split(',').filter(String::isNotBlank)
                    .mapNotNull { runCatching { InstallComponent.valueOf(it) }.getOrNull() }.toSet(),
                gpuProfile = GpuProfile.fromId(values.getProperty("gpuProfile")),
                completedStep = values.getProperty("completedStep")?.takeIf(String::isNotBlank)
                    ?.let { InitializationStep.valueOf(it) },
                failedMessage = values.getProperty("failedMessage")?.takeIf(String::isNotBlank)
            )
        }.getOrNull()
    }

    /** 给「未完成初始化」卡片用：失败原因、卡在哪一步、日志尾部。 */
    data class InitializationDiagnostics(
        val failedMessage: String?,
        val completedStep: String?,
        val logPath: String,
        val logTail: List<String>,
    )

    fun initializationDiagnostics(): InitializationDiagnostics {
        val state = loadInitializationState()
        val log = paths.initializationLogFile
        val tail = runCatching {
            if (!log.isFile) emptyList() else log.readLines().takeLast(200)
        }.getOrDefault(emptyList())
        val partial = partialPackageIssues
        val partialNote = if (partial > 0) "有 $partial 个系统包没完成配置（其余已可用）" else null
        return InitializationDiagnostics(
            failedMessage = listOfNotNull(state?.failedMessage, partialNote).joinToString("\n").ifBlank { null },
            completedStep = state?.completedStep?.name,
            logPath = log.path,
            logTail = tail,
        )
    }

    /** 用户点「导出日志」时调用，返回实际写到哪儿了。 */
    fun exportInitializationLogForUser(): File? {
        exportInitializationLog()
        val source = paths.initializationLogFile
        if (!source.isFile) return null
        val target = runCatching {
            val download = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!download.isDirectory) download.mkdirs()
            File(download, "LinuxHub-初始化日志.txt").also { source.copyTo(it, overwrite = true) }
        }.getOrNull()
        if (target != null) return target
        val fallback = context.getExternalFilesDir(null)?.let { dir ->
            File(dir, "LinuxHub-初始化日志.txt").also { runCatching { source.copyTo(it, overwrite = true) } }
        }
        return fallback?.takeIf { it.isFile }
    }

    /** 只要 rootfs 和桌面层都在，就算初始化没走完，也能进系统用。 */
    fun hasUsableSystem(): Boolean =
        paths.rootfsReadyMarker.isFile && paths.gnomeReadyMarker.isFile

    private fun saveInitializationState(state: InitializationState) {
        paths.initializationStateFile.parentFile?.mkdirs()
        val values = Properties().apply {
            setProperty("username", state.username)
            setProperty("components", state.components.joinToString(",") { it.name })
            setProperty("gpuProfile", state.gpuProfile.id)
            setProperty("completedStep", state.completedStep?.name.orEmpty())
            setProperty("failedMessage", state.failedMessage.orEmpty())
        }
        val temporary = File(paths.initializationStateFile.path + ".tmp")
        temporary.outputStream().use { values.store(it, "Doro initialization checkpoint") }
        check(temporary.renameTo(paths.initializationStateFile)) { "初始化检查点保存失败" }
    }

    /** 把初始化日志复制到公共下载目录，失败时可以脱离 adb 直接取。 */
    private fun exportInitializationLog() {
        val source = paths.initializationLogFile
        if (!source.isFile) return
        // 12-01 之后的两次失败都没有把日志写到「下载」，界面上却还说已复制：
        // 公网 Downloads 目录需要存储权限，权限没给或者被厂商策略挡住时
        // copyTo 直接抛，异常只落在 App 私有日志里，等于没有。这里改成
        // 依次尝试三个位置，任何一个成功就够用：
        //   1. 公共下载目录（用户最容易找到）；
        //   2. 本应用的外部私有目录（不需要任何权限，adb pull 就能拿）；
        val targets = buildList {
            runCatching {
                val download = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!download.isDirectory) download.mkdirs()
                add(File(download, "LinuxHub-初始化日志.txt"))
            }.onFailure { appendLog("WARN log export dir: ${it.message}") }
            context.getExternalFilesDir(null)?.let { add(File(it, "LinuxHub-初始化日志.txt")) }
        }
        var exported = false
        val failures = mutableListOf<String>()
        for (target in targets) {
            val ok = runCatching {
                target.parentFile?.mkdirs()
                source.copyTo(target, overwrite = true)
                target.length() == source.length()
            }.getOrElse { error ->
                failures += "${target.path}: ${error.message}"
                false
            }
            if (ok) {
                exported = true
                appendLog("LOG EXPORTED ${target.path}")
                break
            }
        }
        if (!exported) appendLog("WARN log export failed: ${failures.joinToString(" | ")}")
    }

    private fun prepareLog() {
        paths.initializationLogFile.parentFile?.mkdirs()
        if (paths.initializationLogFile.length() > MAX_LOG_BYTES) {
            File(paths.initializationLogFile.path + ".old").also { old ->
                old.delete()
                paths.initializationLogFile.renameTo(old)
            }
        }
    }

    @Synchronized
    private fun appendLog(message: String) {
        prepareLog()
        paths.initializationLogFile.appendText("${System.currentTimeMillis()} $message\n")
    }

    fun initializationLogPath(): String = paths.initializationLogFile.path

    private fun saveConfig(config: ContainerConfig) {
        paths.baseDir.mkdirs()
        val values = Properties().apply {
            setProperty("distribution", config.distribution)
            setProperty("version", config.version)
            setProperty("username", config.username)
            setProperty("gpuProfile", config.gpuProfile.id)
            setProperty("initialized", config.initialized.toString())
        }
        paths.configFile.outputStream().use { values.store(it, "Doro Linux container") }
    }

    private fun progress(step: InitializationStep, message: String) = InitializationProgress(step, message)

    private fun shell(value: String) = "'${value.replace("'", "'\\''")}'"

    companion object {
        private val runtimeInstallLock = Any()
        private val startupMaintenanceLock = Any()
        private val commonRuntimeLock = Any()
        private val installerAssetsLock = Any()
        private val sudoInstallLock = Any()
        private val trustedCertificatesLock = Any()
        private val desktopProfileLock = Any()
        private val vendorRuntimeRepairLock = Any()
        @Volatile private var startupMaintenanceRevision: String? = null
        private const val ROOTFS_ASSET = "rootfs/ubuntu-base-24.04.4-base-arm64.tar"
        private const val XKB_ASSET = "x11/xkb-data.tar"
        private const val ROOTFS_SHA256 = "f92e577b04b0d751aaf44c6e40bd772aa834ce2b7bf7b695799f44fecf943d46"
        private const val XKB_SHA256 = "02dde5c8c2e7b234c6900f7ed645c993cd0f8b78cb63ba500337bd9cc27de257"
        private const val GNOME_ASSET = "offline/gnome-24.04-arm64.tar"
        private const val GNOME_ASSET_SIZE = 532357120L
        private const val GNOME_SHA256 =
            "62c4d9e6a1560faf0e0adaa00c7780cde9bb14ce42909811adfbf1444edd6ba4"
        private const val GNOME_PACKAGE_LIST_ASSET = "offline/gnome-packages.txt"
        private const val GNOME_PACKAGE_LIST = "gnome-packages.txt"
        private const val GNOME_MARKER_PREFIX = "ubuntu-24.04-gnome-46-"
        private const val GNOME_MARKER_VERSION = "${GNOME_MARKER_PREFIX}r3"
        private const val YARU_THEME_ICON_PACKAGE_FILE =
            "yaru-theme-icon_24.04.2-0ubuntu1_all.deb"
        private const val COMMON_LIBATOMIC_FILE =
            "libatomic1_14.2.0-4ubuntu2~24.04.1_arm64.deb"
        private const val COMMON_LIBATOMIC_ASSET = "offline/common/$COMMON_LIBATOMIC_FILE"
        private const val COMMON_LIBATOMIC_SHA256 =
            "fdeab74e7ad8572cf69c7024e8040c7ac851f6e667d35f0d429e7a0352840f73"
        private const val COMMON_XZ_FILE =
            "xz-utils_5.6.1+really5.4.5-1ubuntu0.4_arm64.deb"
        private const val COMMON_XZ_ASSET = "offline/common/$COMMON_XZ_FILE"
        private const val COMMON_XZ_SHA256 =
            "1f7132ef96fa045322084a64693e775e755db3d035cf4681865471020d1004bd"
        private const val COMMON_DISPLAY_INFO_FILE =
            "libdisplay-info1_0.1.1-2build1_arm64.deb"
        private const val COMMON_DISPLAY_INFO_ASSET =
            "offline/common/$COMMON_DISPLAY_INFO_FILE"
        private const val COMMON_DISPLAY_INFO_SHA256 =
            "cb9622f90d68ef13e851e8f95dd4a6bd54ae5d746f7911ffd0110b6ac0781680"
        private const val COMMON_RUNTIME_MARKER_VERSION =
            "libatomic1-14.2.0-4ubuntu2~24.04.1+xz-5.6.1+really5.4.5-1ubuntu0.4+" +
                "libdisplay-info1-0.1.1-2build1"
        private const val SUDO_PACKAGE_FILE = "sudo_1.9.15p5-3ubuntu5.24.04.4_arm64.deb"
        private const val SUDO_PACKAGE_ASSET = "offline/sudo/$SUDO_PACKAGE_FILE"
        private const val SUDO_PACKAGE_SHA256 =
            "e42a9bce73cbe70b287661738f4bcc365cad1243e8d127412ba751471c928d3d"
        private const val SUDO_ACCESS_MARKER_VERSION = "standard-setuid-v1"
        private const val BOOTSTRAP_ASSET = "offline/bootstrap-arm64.tar"
        private const val BOOTSTRAP_ASSET_SIZE = 349450240L
        private const val BOOTSTRAP_SHA256 =
            "7418eba8bd67c1f2062d53b823ab82d6b88766e1e95f76a7b2412f3ceace5152"
        private val BOOTSTRAP_MARKER_VERSION = "bootstrap-$BOOTSTRAP_SHA256"
        private const val BOOTSTRAP_PACKAGE_LIST_ASSET = "offline/bootstrap-packages.txt"
        private const val BOOTSTRAP_PACKAGE_LIST = "bootstrap-packages.txt"
        private const val VENDOR_APPS_ASSET = "offline/vendor-apps-arm64.tar"
        private const val VENDOR_APPS_ASSET_SIZE = 267600509L
        private const val VENDOR_PACKAGE_LIST_ASSET = "offline/vendor-packages.txt"
        private const val VENDOR_PACKAGE_LIST = "vendor-packages.txt"
        private const val VENDOR_APP_TASKS_FILE = "vendor-app-tasks.tsv"
        private const val VENDOR_DEPENDENCIES_FILE = "vendor-dependencies.txt"
        private const val VENDOR_DEPENDENCY_TASK_KEY = "dependencies"
        private const val VENDOR_REFRESH_TASK_KEY = "refresh"
        private const val VENDOR_VERIFY_TASK_KEY = "verify"
        private const val OFFLINE_PACKAGES_PATH = "/var/cache/doro-offline/packages"
        private const val VENDOR_APPS_SHA256 =
            "b50e6e1819d41eee8a43dec5cfdb9853973b73217728b794b888c9cd439b5148"
        private const val DEB_INSTALLER_ASSETS_VERSION = "deb-installer-assets-v2"
        private const val USER_DIRECTORIES_VERSION = "linuxhub-user-directories-v1"
        private const val MESA_GPU_ASSET = "offline/mesa-for-android-container_27.0.0-devel-20261025-r2_ubuntu_noble_arm64.tar"
        private const val MESA_GPU_SHA256 = "6c456733fe9d3ef7a7a2d6c5519a42d55023f634842c16b48a8b9a817927f846"
        private const val MESA_GPU_ASSET_SIZE = 12172063L
        private const val DESKTOP_WALLPAPER_ASSET = "desktop/ubuntu-wallpaper.png"
        private const val WHITESUR_GTK_ASSET = "desktop/whitesur-gtk.tar"
        private const val WHITESUR_GTK_SHA256 = "8ef37e0b7d66b57c6c1e0920bc72d356768c8d17dad661deab214e5fce23102b"
        private const val WHITESUR_GTK_ASSET_SIZE = 402735L
        private const val TELA_CIRCLE_ASSET = "desktop/tela-circle.tar"
        private const val TELA_CIRCLE_SHA256 = "cb34fb564dab6c6e6e4cb2d61f5f7d79b22162da95bdce1adb0af1f6234a50b9"
        private const val TELA_CIRCLE_ASSET_SIZE = 3514547L
        private const val LINUXHUB_ICONS_ASSET = "desktop/linuxhub-icons.bin"
        private const val LINUXHUB_ICONS_SHA256 = "5bb9cae7ebf625eda49647a75759783eba642da725b0065e2daac84b98a9776d"
        private const val LINUXHUB_ICONS_ASSET_SIZE = 205175L
        private const val ZH_CN_TRANSLATIONS_ASSET = "desktop/zh_CN-translations.tar"
        private const val ZH_CN_TRANSLATIONS_SHA256 = "2f537c9e9653331c05148964b08c3d3f16b26de03e96d978da698dd4b80fe119"
        private const val ZH_CN_TRANSLATIONS_ASSET_SIZE = 839680L
        private const val FETCH_SCRIPT_ASSET = "desktop/doro-fetch.sh"
        private const val FASTFETCH_FILE = "fastfetch-linux-aarch64.deb"
        private const val FASTFETCH_ASSET = "offline/fastfetch/$FASTFETCH_FILE"
        private const val FASTFETCH_SHA256 = "e809ecce6f409dec4857a527f9406628d168313d9f6d33a87b0c19c0535d78b0"
        private const val LIBRSVG_COMMON_FILE = "librsvg2-common_2.58.0+dfsg-1ubuntu0.1_arm64.deb"
        private const val LIBRSVG_COMMON_ASSET = "offline/librsvg/$LIBRSVG_COMMON_FILE"
        private const val LIBRSVG_COMMON_SHA256 = "16d24385bb6a1a32f9a44b28ba8b2ce8b0557954d7b9187a8d54391c8ef98cbe"
        private const val OPENSSL_FILE = "openssl_3.0.13-0ubuntu3.16_arm64.deb"
        private const val OPENSSL_ASSET = "offline/certificates/$OPENSSL_FILE"
        private const val OPENSSL_SHA256 = "07fa666e2dfe758e5c4e19ccc695a19e8a56fb512fa55bd7de89219a1e65d372"
        private const val CA_CERTIFICATES_FILE = "ca-certificates_20260601~24.04.1_all.deb"
        private const val CA_CERTIFICATES_ASSET = "offline/certificates/$CA_CERTIFICATES_FILE"
        private const val CA_CERTIFICATES_SHA256 = "6bac2a01979e210d9eac1d4d56747ec709ea60654744d66705dc3c36e7629e50"
        private const val COMMAND_TIMEOUT_MS = 30L * 60L * 1000L
        private const val COMMAND_IDLE_TIMEOUT_MS = 5L * 60L * 1000L
        private const val OFFLINE_INSTALL_TIMEOUT_MS = 90L * 60L * 1000L
        private const val VENDOR_APP_TIMEOUT_MS = 15L * 60L * 1000L
        private const val VENDOR_APP_IDLE_TIMEOUT_MS = 3L * 60L * 1000L
        // Slow phones can legitimately stop producing dpkg output for several
        // minutes while unpacking or configuring. Keep a hard watchdog, but do
        // not abort a healthy install after only two minutes of silence.
        private const val OFFLINE_INSTALL_IDLE_TIMEOUT_MS = 10L * 60L * 1000L
        private const val WATCHDOG_POLL_MS = 1_000L
        private const val PROCESS_KILL_GRACE_MS = 5_000L
        private const val MAX_LOG_BYTES = 5L * 1024L * 1024L
        private const val MAX_CAPTURED_OUTPUT_CHARS = 256 * 1024
        /** 失败信息里带多少行尾部输出；dpkg 的那句错误一定在最末尾几行。 */
        private const val FAILURE_TAIL_LINES = 16

        /**
         * 内置资源 → 期望摘要。单测逐条核对，专门防「资源重打了、常量没跟」这种
         * 只在真机初始化时才炸的错（2026-12-01 实际踩过：vendor tar 补包后
         * VENDOR_APPS_SHA256 还是旧的，初始化走到 vendor 层直接校验失败）。
         */
        internal fun pinnedAssetDigests(): List<Pair<String, String>> = listOf(
            ROOTFS_ASSET to ROOTFS_SHA256,
            XKB_ASSET to XKB_SHA256,
            GNOME_ASSET to GNOME_SHA256,
            BOOTSTRAP_ASSET to BOOTSTRAP_SHA256,
            VENDOR_APPS_ASSET to VENDOR_APPS_SHA256,
            MESA_GPU_ASSET to MESA_GPU_SHA256,
            COMMON_LIBATOMIC_ASSET to COMMON_LIBATOMIC_SHA256,
            COMMON_XZ_ASSET to COMMON_XZ_SHA256,
            COMMON_DISPLAY_INFO_ASSET to COMMON_DISPLAY_INFO_SHA256,
            SUDO_PACKAGE_ASSET to SUDO_PACKAGE_SHA256,
            FASTFETCH_ASSET to FASTFETCH_SHA256,
            LIBRSVG_COMMON_ASSET to LIBRSVG_COMMON_SHA256,
            OPENSSL_ASSET to OPENSSL_SHA256,
            CA_CERTIFICATES_ASSET to CA_CERTIFICATES_SHA256,
            WHITESUR_GTK_ASSET to WHITESUR_GTK_SHA256,
            TELA_CIRCLE_ASSET to TELA_CIRCLE_SHA256,
            LINUXHUB_ICONS_ASSET to LINUXHUB_ICONS_SHA256,
            ZH_CN_TRANSLATIONS_ASSET to ZH_CN_TRANSLATIONS_SHA256,
        )
    }
}
