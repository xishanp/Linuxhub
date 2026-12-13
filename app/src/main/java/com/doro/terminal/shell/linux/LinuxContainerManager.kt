package com.doro.terminal.shell.linux

import android.content.Context
import com.doro.terminal.shell.apps.AndroidAppsToDesktop
import android.net.ConnectivityManager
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
    private val husk = HuskRuntime(
        paths.rootfsDir,
        paths.baseDir,
        // adb push 一行数字就能切缓存分层，见 HuskRuntime.cacheFlagsFile。
        java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "husk-cache-flags.txt"),
    )
    /** POSIX temporary directory inside the guest root. */
    private val guestTmp = "/tmp"
    /**
     * Compatibility root for native agents that issue absolute-path syscalls
     * directly and therefore bypass the loader's path interposition. HOME,
     * TMPDIR and XDG_CONFIG_HOME stay on this host/guest-identical path for
     * agents launched through `husk-agent`; normal guest sessions stay on /tmp.
     */
    private val agentHostTmp = "/sdcard/Android/data/${context.packageName}/files/tmp"
    private val hostSharedTmp = File(
        context.getExternalFilesDir(null) ?: context.filesDir,
        "tmp",
    )
    /** 原生 agent（Claude Code 等）的 HOME/TMPDIR/配置目录：宿主侧建好，guest 直接用。 */
    private val agentHostDirs: List<File> = listOf("", "home", "config", "claude-config", "claude-code")
        .map { File(hostSharedTmp, it) }
    private val audioBridge = ContainerAudioBridge(
        paths.audioPipe,
        // 音频桥的统计写到容器里，用户可以自己在终端 `cat /tmp/doro-audio-bridge.log`
        // 看到 underrun 和最长读间隔——「每隔几秒响一下」需要这个数才能定位。
        File(paths.rootfsDir, "tmp/doro-audio-bridge.log"),
    )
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
     * 装机现在真正在跑的五件事。
     *
     * 换整包镜像之前这里是 16 项：其中十来项是「解包 → 逐包 dpkg → 校验 → 图标
     * → 运行库」这些已经消失的步骤，留着只会让界面出现一堆「一秒过」的假进度。
     * 现在时间几乎全部花在第一项（解包 1.5 GB），其余四项都是秒级，所以清单就按
     * 真实耗时排，不再为了「看起来做了很多」凑条数。
     */
    private val initTaskSteps: List<Pair<String, String>> = listOf(
        "image" to "系统镜像解包",
        "env" to "桌面环境与桌面应用",
        // 顺序必须和 initialize() 里 execute() 的真实执行顺序一致：
        // image → env → account → claude → sudo → gpu
        "account" to "登录账户",
        "claude" to "Claude Code CLI",
        "sudo" to "管理员权限",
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
    private fun withHeartbeat(
        label: String,
        percent: Int,
        action: () -> Unit,
        quiet: Boolean = false,
    ) {
        val sink = progressSink
        // quiet：这一步自己会持续报进度（整包解包），心跳再插一句
        // 「已等待 N 秒」只会把「已解包 43%」盖掉，看起来像卡住。
        if (sink == null || quiet) {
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
        // 清单要在第一秒就出现：以前它是在 CREATE_CONTAINER 里才 seed，
        // 于是解包的那两分钟界面上是空的，只有一行百分比。
        initTaskList = emptyList()
        seedInitTasks()
        // A resumed initialization skips every checkpointed step. Runtime
        // assets live inside EXTRACT_SYSTEM, so an APK update that resumes at
        // CREATE_CONTAINER would otherwise keep the old loader/libc/usermgr
        // until a full reset. Deploy them before the resume gate every time.
        if (paths.rootfsDir.isDirectory) {
            ensureHuskRuntime()
            ensureHuskLibraryPath()
        }

        try {
            fun execute(
                step: InitializationStep,
                message: String,
                quiet: Boolean = false,
                action: () -> Unit,
            ) {
                if (state.completedStep != null && state.completedStep!!.ordinal >= step.ordinal) return
                onProgress(progress(step, message))
                appendLog("START ${step.name}: $message")
                withHeartbeat(message, step.progress, action, quiet = quiet)
                state = state.copy(completedStep = step, failedMessage = null)
                saveInitializationState(state)
                appendLog("DONE ${step.name}")
            }

            execute(InitializationStep.EXTRACT_SYSTEM, "正在解包系统镜像", quiet = true) {
                // 体积从资产本身读，不再写死：镜像从 2.24 GB 瘦到 1.54 GB 之后，
                // 写死的「2.4 GB」就变成界面上的一句假话，而 openFd 一次就能拿到真实长度。
                val imageBytes = runCatching {
                    context.assets.openFd(SYSTEM_IMAGE_ASSET).length
                }.getOrDefault(-1L)
                val imageSizeLabel = if (imageBytes > 0) {
                    String.format("%.1f GB", imageBytes / 1_000_000_000.0)
                } else {
                    null
                }
                step(
                    "image",
                    12,
                    imageSizeLabel?.let { "正在解包系统镜像（$it）" } ?: "正在解包系统镜像",
                )
                if (!paths.rootfsReadyMarker.isFile) {
                    paths.rootfsDir.deleteRecursively()
                    // 整包镜像：Ubuntu + GNOME + 桌面应用 + 两套 GPU 驱动一次解开，
                    // 装机阶段不再跑任何 dpkg（逐包装 729 个包要 20 分钟，且任何
                    // 一个包配置失败都会把整轮砍断）。
                    verifyAsset(SYSTEM_IMAGE_ASSET, SYSTEM_IMAGE_SHA256)
                    appendLog("SYSTEM_IMAGE start bytes=$imageBytes")
                    val startedAt = System.nanoTime()
                    context.assets.open(SYSTEM_IMAGE_ASSET).use { stream ->
                        TarGzExtractor.extract(
                            stream,
                            paths.rootfsDir,
                            totalBytes = imageBytes,
                        ) { percent ->
                            val usedSeconds = (System.nanoTime() - startedAt) / 1_000_000_000L
                            val elapsed = if (usedSeconds >= 60) {
                                "${usedSeconds / 60} 分 ${usedSeconds % 60} 秒"
                            } else {
                                "$usedSeconds 秒"
                            }
                            val nowMs = System.nanoTime() / 1_000_000L
                            initTaskList = initTaskList.map {
                                if (it.key == "image") {
                                    it.copy(
                                        detail = "已解包 $percent% · 已用 $elapsed",
                                        updatedAtMs = nowMs,
                                    )
                                } else {
                                    it
                                }
                            }
                            onProgress(InitializationProgress(
                                step = InitializationStep.EXTRACT_SYSTEM,
                                message = "正在解包系统镜像 $percent% · 已用 $elapsed",
                                // 12 → 78：解包占整轮的大头，进度条要跟着它走
                                percent = 12 + percent * 66 / 100,
                                tasks = snapshotTasks(),
                            ))
                        }
                    }
                    appendLog("SYSTEM_IMAGE extracted")
                    paths.rootfsReadyMarker.writeText("ubuntu-24.04-gnome\n")
                }
                installRuntime()
                if (gpuProfile != GpuProfile.SOFTWARE) {
                    installMesaGpuRuntime()
                }
                finishStep("image")
            }
            execute(InitializationStep.CREATE_CONTAINER, "正在接入桌面环境") {
                step("env", 80, "正在接入桌面环境与桌面应用")
                writeContainerFiles()
                ensureMergedUsrLayout(onProgress)
                installClientExecutables()
                installSystemProfileAssets()
                // 下面几项现在只是核对镜像自带的完成标记、补最小运行库，不跑 dpkg。
                installGnomePackages(onProgress)
                installVendorApps(onProgress)
                ensureCommonRuntimePackages()
                installFastfetch(onProgress)
                ensureHuskLibraryPath()
                finishStep("env")
            }
            execute(InitializationStep.CREATE_USER, "正在创建登录账户") {
                step("account", InitializationStep.CREATE_USER.progress, "正在创建登录账户")
                runAsRoot(userCreationScript(username, password), "create-user")
                finishStep("account")
            }
            execute(InitializationStep.INSTALL_CLAUDE_CLI, "正在安装 Claude Code CLI") {
                step("claude", InitializationStep.INSTALL_CLAUDE_CLI.progress, "正在安装 Claude Code CLI")
                ensureClaudeCodeCli()
                finishStep("claude")
            }
            execute(InitializationStep.CONFIGURE_SUDO, "正在设置管理员权限") {
                step("sudo", InitializationStep.CONFIGURE_SUDO.progress, "正在设置管理员权限")
                ensureSudoInstalled(username)
                finishStep("sudo")
            }
            execute(InitializationStep.INITIALIZE_ENVIRONMENT, "正在完成系统设置") {
                noteProgress("正在写入系统环境配置", 96)
                runAsRoot(environmentScript(username), "initialize-environment")
                noteProgress("正在创建用户目录", 96)
                ensureUserDirectories(username)
                noteProgress("正在接入 deb 安装器", 96)
                ensureDebPackageInstaller(username)
                // 浏览器以前只挂在 App 启动/进桌面时的 ensureStartupMaintenance 上，
                // 于是「初始化完成」的树里其实没有浏览器，第一次进桌面还得再等几分钟装。
                // 这几步属于最终 overlay，跟 vendor 应用同一层，收在初始化里。
                noteProgress("正在准备浏览器（Firefox）", 97)
                ensureFirefoxProduct()
                noteProgress("正在接入浏览器视频解码", 97)
                ensureFirefoxNoShell()
                ensureFirefoxMediaFix()
                removeLegacyChrome()
                // Fresh installs must contain the same GNOME overlay and Ubuntu
                // defaults as an already-initialized container. startDesktop()
                // still refreshes these APK-owned files before every launch.
                noteProgress("正在配置桌面会话与 Dock", 98)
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
                noteProgress("正在声明运行库搜索路径", 98)
                ensureHuskLibraryPath()
                if (gpuProfile != GpuProfile.SOFTWARE) {
                    noteProgress("正在接入 Mesa 图形驱动", 98)
                    installMesaGpuRuntime()
                }
                step("gpu", 99, "正在接管 GPU 驱动")
                val mode = prepareGpuRuntime(gpuProfile, enabled = true)
                selectedProfile = mode.toProfile()
                appendLog("GPU_ROUTE requested=${gpuProfile.id} resolved=${mode.id}")
                finishStep("gpu", detail = "已启用 ${mode.id}")
            }
            if (selectedProfile == GpuProfile.AUTO) {
                selectedProfile = DeviceGpuProbe.detect(paths.rootfsDir).toProfile()
            }
            return ContainerConfig(username = username, gpuProfile = selectedProfile).also {
                saveConfig(it)
                paths.initializationStateFile.delete()
                // 初始化完就把安卓应用摆进抽屉：用户第一次进桌面之前就已经是齐的，
                // 不用等桌面会话起来才补。失败只记一行，不影响初始化结果。
                if (AndroidAppsToDesktop.isEnabled(context)) {
                    runCatching {
                        val result = AndroidAppsToDesktop.sync(context)
                        appendLog("ANDROID_APPS count=${result.count} changed=${result.changed} ${result.error ?: ""}")
                    }.onFailure { appendLog("ANDROID_APPS failed ${it.message}") }
                }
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
        // 附带工具，随时可补：不进 startupMaintenance 的 revision 缓存，装失败也不会卡住桌面。
        ensureAgentCompatibilityLauncher()
        ensureClaudeCodeCli()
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
        // `su` 的合法形态同样是两种：发行版本体（带 setuid），或指向 husk-su 的包装脚本。
        // 包装是 3 行 sh 脚本 + 0711，**脚本的 setuid 位内核会忽略**，所以「必须带 setuid」
        // 这条在包装形态下永远不成立 —— 而 installSuWrappers() 每次 prepare 都会把
        // /usr/bin/su 重新写成包装（实测 4755 变回 711 的间隔是 0.8 s），于是
        // check 必失败、会话启动必挂在「su 提权位修复失败」。
        fun suReady(): Boolean = hasSetuid(su) || isHuskSuWrapper(su)
        fun rootIsLocked(): Boolean = runCatching {
            val rootHash = shadow.readLines()
                .firstOrNull { it.startsWith("root:") }
                ?.split(':', limit = 3)
                ?.getOrNull(1)
                .orEmpty()
            rootHash.isEmpty() || rootHash.startsWith("*") || rootHash.startsWith("!")
        }.getOrDefault(true)
        if (
            suReady() &&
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
            check(suReady()) { "su 提权位修复失败" }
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
            ensureDesktopWallpaper()
            ensureFetchScript()
            installChineseTranslationPolicy()
            removeDeprecatedSparkStore()
            ensureFirefoxProduct()
            ensureFirefoxNoShell()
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
     * Native agents such as Bun's Claude Code issue some absolute-path syscalls
     * with a direct `svc`, which no libc interposer can rewrite. Give those
     * programs one generic launcher backed by the app-specific shared temp
     * path, where host and guest name the same inode and the kernel UID matches
     * the ownership the program observes.
     */
    private fun ensureAgentCompatibilityLauncher() {
        if (!paths.rootfsDir.isDirectory) return
        // 目录一律在**宿主侧**建好（App 就是这些目录的属主，一定成功）。
        //
        // 不能让 guest 里的脚本去 `mkdir -p`：`/sdcard` 是透传的宿主树，而加载器
        // 对"含 `..` 的透传路径"一律拒绝（防止 `/storage/../system` 逃到宿主根）。
        // `mkdir -p` 恰好要 stat 父目录（`.../tmp/..`），于是拿到 ENOENT；更糟的是
        // 它对单层路径会直接返回 0 却什么都没建 —— 脚本以为建好了，`cd` 立刻失败：
        //   husk-agent: 13: cd: can't cd to /sdcard/.../files/tmp/home
        // 现场实测（PLE110，2026-12-05）：`mkdir X` 成功、`mkdir -p X` 静默失败、
        // `stat X/..` = ENOENT。见 PENDING-2026-12-04.md §「/sdcard 与 mkdir -p」。
        hostSharedTmp.mkdirs()
        agentHostDirs.forEach { dir ->
            if (!dir.isDirectory) dir.mkdirs()
            runCatching { Os.chmod(dir.path, 511) } // 0777：guest 侧看到的是 app uid
        }
        val launcher = File(paths.rootfsDir, "usr/local/bin/husk-agent")
        launcher.parentFile?.mkdirs()
        val script = """
            #!/bin/sh
            set -eu
            host_tmp=${shell(agentHostTmp)}
            host_home="${'$'}host_tmp/home"
            host_config="${'$'}host_tmp/config"
            # 兜底：目录正常情况下由 App 在宿主侧建好；这里只用不带 -p 的 mkdir，
            # 因为 `mkdir -p` 在 /sdcard 透传路径上会"返回 0 但什么也没建"。
            for d in "${'$'}host_tmp" "${'$'}host_home" "${'$'}host_config"; do
                [ -d "${'$'}d" ] || mkdir "${'$'}d" 2>/dev/null || true
            done
            umask 077
            export HOME="${'$'}host_home"
            export TMPDIR="${'$'}host_tmp"
            export XDG_CONFIG_HOME="${'$'}host_config"
            export NODE_PATH=/usr/share/nodejs:/opt/node22/lib/node_modules:/usr/lib/nodejs
            export NR_FAKE_ROOT=0
            cd "${'$'}{host_home}"
            exec "${'$'}@"
        """.trimIndent() + "\n"
        if (!launcher.isFile || launcher.readText() != script) {
            launcher.writeText(script)
        }
        runCatching { Os.chmod(launcher.path, 493) } // 0755
    }

    /**
     * Agent 基线规则：Claude Code 会读「配置目录下的 CLAUDE.md」（用户级记忆）和 cwd 下的
     * AGENTS.md。两份都写，工具换成只认 AGENTS.md 的也不至于裸奔。
     *
     * 实测（PLE110 / claude 2.1.332，strings 统计）：claude.md×409、.claude/settings.json×254、
     * agents.md×37、.claude/agents×29、.claude/commands×12、soul.md×0 —— 没有 soul.md 这东西。
     *
     * 单一来源：husk/docs/ENVIRONMENT-FAQ.md（人读版）。改那边就同步改这里。
     */
    private fun ensureAgentBaseline() {
        if (!paths.rootfsDir.isDirectory) return
        // 只写一份。Claude Code 两份都读（CLAUDE.md 与 AGENTS.md 各自会被扫到），
        // 内容一样的两份等于把同一段规则在上下文里交两遍，白占 token。
        val target = File(agentHostTmp, "claude-config/CLAUDE.md")
        runCatching {
            target.parentFile?.mkdirs()
            if (!target.isFile || target.readText() != AGENT_BASELINE) target.writeText(AGENT_BASELINE)
            Os.chmod(target.path, 384) // 0600：只给 agent 自己看
        }
        // 早先版本在 home 下也放了一份同样的内容；只删"确认是我们写的那份"。
        val stale = File(agentHostTmp, "home/AGENTS.md")
        runCatching { if (stale.isFile && stale.readText() == AGENT_BASELINE) stale.delete() }
    }

    /** Claude uses the generic native-agent launcher, not a private identity hack. */
    private fun installClaudeLauncher() {
        if (!paths.rootfsDir.isDirectory) return
        ensureAgentCompatibilityLauncher()
        ensureAgentBaseline()
        val launcher = File(paths.rootfsDir, CLAUDE_CODE_LINK_PATH.removePrefix("/"))
        launcher.parentFile?.mkdirs()
        val script = """
            #!/bin/sh
            set -eu
            host_root=${shell(agentHostTmp)}
            export CLAUDE_CONFIG_DIR="${'$'}host_root/claude-config"
            export CLAUDE_CODE_TMPDIR="${'$'}host_root/claude-code"
            # 同上：目录由 App 在宿主侧建好，这里只做不带 -p 的兜底。
            for d in "${'$'}CLAUDE_CONFIG_DIR" "${'$'}CLAUDE_CODE_TMPDIR"; do
                [ -d "${'$'}d" ] || mkdir "${'$'}d" 2>/dev/null || true
            done
            exec /usr/local/bin/husk-agent ${shell(CLAUDE_CODE_INSTALL_PATH)} "${'$'}@"
        """.trimIndent() + "\n"
        runCatching { java.nio.file.Files.deleteIfExists(launcher.toPath()) }
        launcher.writeText(script)
        runCatching { Os.chmod(launcher.path, 493) } // 0755
    }

    /**
     * 目录必须是 0755、文件 0644/0755。
     *
     * Android 的 umask 是 077，`mkdirs()` 建出来是 0700 —— 容器里就是 root:root 0700，
     * 桌面用户（uid 1000）连目录都进不去，`claude` 报的是「找不到文件」，很难往权限上想。
     * 这里每次都顺手归位一次，旧容器不用重新初始化也能修好。
     */
    private fun clampClaudePermissions(dir: File, binary: File) {
        if (dir.isDirectory) runCatching { Os.chmod(dir.path, 493) } // 0755
        listOf(binary, File(dir, CLAUDE_CODE_BINARY_NAME)).forEach { file ->
            if (file.isFile) runCatching { Os.chmod(file.path, 493) } // 0755
        }
        listOf("LICENSE.md", "README.md", "package.json").forEach { name ->
            val file = File(dir, name)
            if (file.isFile) runCatching { Os.chmod(file.path, 420) } // 0644
        }
    }

    /**
     * 内置 Claude Code CLI（stable = 2.1.332 的 linux-arm64 原生二进制）。
     *
     * 它不是 npm 上的 JS 包，而是 bun 编好的 aarch64 ELF：解到 /opt/claude-code/
     * 再在 /usr/local/bin 挂一个 claude，直接 exec 就行，不需要 node，也不走
     * npm/apt 那条链（那条链要先过 node-babel7 和 update-alternatives，坏一环
     * 就装不上，2026-12-02 现场正是卡在这里）。
     *
     * 幂等、可覆盖升级：标记和二进制大小都对上就跳过；解包失败只记日志，
     * 绝不因为「附带工具」把初始化或进桌面拖垮。
     */
    private fun ensureClaudeCodeCli() {
        val installDir = File(paths.rootfsDir, "opt/claude-code")
        val binary = File(installDir, "claude")
        val marker = paths.claudeCodeReadyMarker
        val ready = binary.isFile && binary.length() == CLAUDE_CODE_BINARY_SIZE && marker.isFile
        if (ready) {
            // 已经装好也要体检：第一版把目录建成了 0700（Android 的 umask 是 077），
            // 普通用户进不去 /opt/claude-code，claude 直接「目录不存在」。
            clampClaudePermissions(installDir, binary)
            installClaudeLauncher()
            return
        }
        synchronized(claudeCodeLock) {
            if (binary.isFile && binary.length() == CLAUDE_CODE_BINARY_SIZE && marker.isFile) return
            runCatching {
                verifyAsset(CLAUDE_CODE_ASSET, CLAUDE_CODE_SHA256)
                val staging = File(paths.rootfsDir, "opt/.claude-code-staging")
                staging.deleteRecursively()
                check(staging.mkdirs()) { "无法创建 Claude Code 解包目录" }
                try {
                    // 384 MB 解包要十几秒：按 10% 报进度，别让初始化在 96% 看起来卡死。
                    var reportedPercent = -1
                    context.assets.open(CLAUDE_CODE_ASSET).use { input ->
                        TarGzExtractor.extract(input, staging, CLAUDE_CODE_ASSET_SIZE) { archivePercent ->
                            if (archivePercent != reportedPercent && archivePercent % 10 == 0) {
                                reportedPercent = archivePercent
                                noteProgress("正在内置 Claude Code CLI $archivePercent%", 96)
                            }
                        }
                    }
                    val payload = File(staging, "package/claude")
                    check(payload.isFile && payload.length() == CLAUDE_CODE_BINARY_SIZE) {
                        "Claude Code 解包不完整"
                    }
                    installDir.deleteRecursively()
                    check(installDir.mkdirs()) { "无法创建 /opt/claude-code" }
                    val installed = File(installDir, CLAUDE_CODE_BINARY_NAME)
                    check(payload.renameTo(installed)) { "Claude Code 落地失败" }
                    listOf("LICENSE.md", "README.md", "package.json").forEach { name ->
                        val source = File(staging, "package/$name")
                        if (source.isFile) {
                            runCatching { source.copyTo(File(installDir, name), overwrite = true) }
                        }
                    }
                    // 0755：与 rootfs 里其它系统文件一样由容器 root 持有、所有人可读可执行，
                    // 桌面用户 husk 直接跑，不需要任何提权、也不碰 root 账户本身。
                    clampClaudePermissions(installDir, installed)
                    installClaudeLauncher()
                    marker.writeText("$CLAUDE_CODE_VERSION\n$CLAUDE_CODE_SHA256\n")
                    appendLog("CLAUDE_CODE installed $CLAUDE_CODE_VERSION at $CLAUDE_CODE_INSTALL_PATH")
                } finally {
                    staging.deleteRecursively()
                }
            }.onFailure {
                appendLog("WARN claude-code install skipped: ${it.message}")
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

        // 这里只登记「.deb 用我们的安装器打开」这一条 —— 那是产品功能。
        // 浏览器默认值不再碰：任何"自动把它设成默认"的行为都会和用户自己的选择
        // 打架（现场表现为 GIO 说 A、浏览器说 B、抽屉里还多一个同名条目）。
        val mimeApps = File(home, ".config/mimeapps.list")
        mimeApps.parentFile?.mkdirs()
        val original = if (mimeApps.isFile) mimeApps.readText() else ""
        val repaired = DesktopCompatibility.ensureDebMimeAssociations(original)
        if (repaired != original) mimeApps.writeText(repaired)
        // P0 之后归属由 shim 按路径给出（~/.config 归 guest 用户），这里只剩模式
        // 一件事。以前的 setWritable(true, false) 是为了绕开「文件落盘是
        // root:root、guest 写不进」，代价是留下一堆 666 / 777；现在写成常态值。
        runCatching { Os.chmod(mimeApps.path, 420) } // 0644
        mimeApps.parentFile?.let { runCatching { Os.chmod(it.path, 493) } } // 0755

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
            // 归属由 shim 按路径给出（P0），这里不再 chown；只把目录模式归位。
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
        val detection = DeviceGpuProbe.detectDetails(paths.rootfsDir)
        val requestedMode = if (enabled) {
            DeviceGpuProbe.resolve(requestedProfile, detection.mode)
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
        val selectionLog = File(paths.rootfsDir, "tmp/doro-gpu-selection.log")
        selectionLog.parentFile?.mkdirs()
        selectionLog.writeText(
            "mode=${resolvedMode.id} requested=${requestedProfile.id} " +
                "detected=${detection.mode.id} identity=[${detection.identity}] " +
                "kgsl_rw=${detection.kgslDevice} mali_rw=${detection.maliDevice} " +
                "qualcomm_stack=${detection.qualcommStack} " +
                "panvk_stack=${detection.panvkStack} virgl_stack=${detection.virglStack}\n"
        )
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
        ensureGuestTmp()
        ensureDebPackageInstaller(config.username)
        installRuntime()
        // Husk reports only the guest's primary group (evidence 129), so the
        // "cannot find name for group ID" repair proot needed is gone with it.
        //
        // XDG_RUNTIME_DIR 是 POSIX 约定：一个 0700、属于当前用户的运行时目录。
        // 不少程序（PipeWire/dbus/各类 CLI）会优先拿它当私有临时区，缺了才退回共享
        // 的 /tmp，然后卡在「/tmp 里那个名字到底是谁的」上。目录在这里建好、模式
        // 归 0700；归属不再需要 chown —— P0 之后 /tmp/runtime-<user> 由 shim 按路径
        // 报成该用户（真机已核，见 LEDGER §44）。
        val runtimeDir = "/tmp/runtime-${config.username}"
        val script =
            "export XDG_RUNTIME_DIR=${runtimeDir}; " +
                "export TMPDIR=$guestTmp; " +
                "mkdir -p \"${'$'}XDG_RUNTIME_DIR\" \"${'$'}TMPDIR\"; " +
                "chmod 700 \"${'$'}XDG_RUNTIME_DIR\"; " +
                "exec /bin/bash -l"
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

    fun loginEnvironment(): Map<String, String> {
        val user = runCatching { loadConfig()?.username }.getOrNull() ?: "husk"
        return husk.bootstrapEnvironment() + mapOf(
            "TERM" to "xterm-256color",
            "XDG_RUNTIME_DIR" to "/tmp/runtime-$user",
            "TMPDIR" to guestTmp,
        )
    }

    fun sessionWorkingDirectory(): String = paths.rootfsDir.path

    /**
     * DNS 用手机当前网络的系统服务器，取不到才兜底。
     *
     * 以前是硬编码 `223.5.5.5 / 119.29.29.29 / 8.8.8.8` 再加 `rotate`：国内 UDP/53
     * 到 8.8.8.8 基本不通，rotate 又让 glibc 轮流从三个里挑开头，于是每三次解析就有
     * 一次先去撞墙、白等 timeout 秒 —— 现场表现就是「下一会儿停一会儿，不知道卡在哪」。
     *
     * 系统 DNS 优先的理由不止是快：校园网/公司网封 53 出站、运营商劫持、CGNAT 这些
     * 环境下，公网 DNS 直接不通，而手机自己那条路是通的。
     */
    private fun ensureNetworkConfig() {
        ensureGuestTmp()
        writeResolvConfIfOurs()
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
     * 把 `/tmp` 补成 POSIX 的 1777。
     *
     * rootfs 镜像的 tar 列表里**没有 `./tmp` 这一项**（2026-12-03 核过），它一直是
     * 运行时被谁顺手建出来的：谁先建、以什么 umask 建，就决定了后来的模式与归属。
     * 这就是「一会儿能用、一会儿不能用」这类现象的来源。
     *
     * 只补目录本身，不动任何已有内容；rootfs 还没解包时直接跳过。
     */
    private fun ensureGuestTmp() {
        if (!paths.rootfsDir.isDirectory) return
        val tmp = File(paths.rootfsDir, "tmp")
        if (!tmp.isDirectory) runCatching { tmp.mkdirs() }
        runCatching { Os.chmod(tmp.path, 1023) } // 01777
        runCatching { hostSharedTmp.mkdirs() }
    }

    /** 我们自己上次写进去的内容；用来分辨「文件被用户改过」，改过就不动它。 */
    private val resolvWrittenMarker by lazy { File(paths.baseDir, ".doro-resolv-written") }

    private fun writeResolvConfIfOurs() {
        val target = File(paths.rootfsDir, "etc/resolv.conf")
        val desired = buildResolvConf()
        val current = runCatching { target.readText() }.getOrNull()
        // 上一次我们写的内容对不上当前文件 → 用户动过，尊重他，别每次进桌面都覆盖。
        val lastOurs = runCatching { resolvWrittenMarker.readText() }.getOrNull()
        if (current != null && lastOurs != null && current != lastOurs && current != desired) return
        if (current == desired) {
            runCatching { resolvWrittenMarker.parentFile?.mkdirs(); resolvWrittenMarker.writeText(desired) }
            return
        }
        runCatching {
            target.parentFile?.mkdirs()
            target.writeText(desired)
            resolvWrittenMarker.parentFile?.mkdirs()
            resolvWrittenMarker.writeText(desired)
        }
    }

    private fun buildResolvConf(): String {
        val servers = systemDnsServers().take(2).ifEmpty {
            listOf("223.5.5.5", "119.29.29.29")
        }
        return buildString {
            servers.forEach { append("nameserver ").append(it).append('\n') }
            // rotate 在这种「三个里有一个不通」的场合是纯负优化，去掉。
            append("options timeout:3 attempts:2\n")
        }
    }

    /** 当前活动网络的 DNS。guest 没有 IPv6 地址，AAAA 写进去也用不上，只取 IPv4。 */
    private fun systemDnsServers(): List<String> = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val network = cm.activeNetwork ?: return emptyList()
        val props = cm.getLinkProperties(network) ?: return emptyList()
        props.dnsServers
            .mapNotNull { it.hostAddress }
            .filter { !it.contains(':') }
            .distinct()
    }.getOrElse { emptyList() }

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
        val node = File(paths.rootfsDir, "opt/node22/bin/node")
        val npm = File(paths.rootfsDir, "opt/node22/bin/npm")
        val babel = File(paths.rootfsDir, "usr/bin/babeljs-7")
        val marker = File(paths.rootfsDir, "var/lib/doro/common-runtime.version")
        fun ready() = library.isFile && xz.isFile && displayInfo.isFile &&
            node.isFile && npm.isFile && babel.isFile && marker.isFile &&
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
                    "if ! dpkg-query -W -f='${'$'}{Status}' libatomic1 2>/dev/null | " +
                        "grep -q 'install ok installed'; then " +
                        "dpkg --force-confdef --force-confold -i /tmp/$COMMON_LIBATOMIC_FILE; fi; " +
                        "if ! command -v xz >/dev/null 2>&1; then " +
                        "dpkg --force-confdef --force-confold -i /tmp/$COMMON_XZ_FILE; fi; " +
                        "if ! dpkg-query -W -f='${'$'}{Status}' libdisplay-info1 2>/dev/null | " +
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
                ensureNode22Runtime()
                ensureBabelRuntime()
                marker.parentFile?.mkdirs()
                marker.writeText("$COMMON_RUNTIME_MARKER_VERSION\n")
            } finally {
                atomicPack.delete()
                xzPack.delete()
                displayInfoPack.delete()
            }
        }
    }

    /**
     * Node.js 22 is a self-contained tarball, not an APT upgrade. The Ubuntu
     * 24.04 base keeps its distro nodejs/libnode (Babel's postinst expects
     * them), while `/usr/local/bin` points user-facing `node`/`npm`/`npx` at
     * this newer runtime.
     */
    private fun ensureNode22Runtime() {
        val installDir = File(paths.rootfsDir, "opt/node22")
        val expected = File(installDir, "bin/node")
        if (!expected.isFile || expected.length() == 0L) {
            verifyAsset(NODE22_ASSET, NODE22_SHA256)
            val staging = File(paths.rootfsDir, "opt/.node22-staging")
            staging.deleteRecursively()
            check(staging.mkdirs()) { "无法创建 Node.js 22 解包目录" }
            try {
                context.assets.open(NODE22_ASSET).use { input ->
                    TarGzExtractor.extract(input, staging, NODE22_ASSET_SIZE)
                }
                val extracted = File(staging, "node22")
                check(File(extracted, "bin/node").isFile) { "Node.js 22 归档不完整" }
                installDir.deleteRecursively()
                check(extracted.renameTo(installDir)) { "Node.js 22 落地失败" }
            } finally {
                staging.deleteRecursively()
            }
        }
        runAsRoot(
            "ln -sfn /opt/node22/bin/node /usr/local/bin/node; " +
                "ln -sfn /opt/node22/bin/npm /usr/local/bin/npm; " +
                "ln -sfn /opt/node22/bin/npx /usr/local/bin/npx; " +
                "node -v | grep -q '^v22\\.' && npm -v >/dev/null",
            "node22-runtime",
            timeoutMs = COMMAND_TIMEOUT_MS,
            idleTimeoutMs = COMMAND_IDLE_TIMEOUT_MS,
        )
    }

    /**
     * Babel is absent from the shipped rootfs. The archive contains only the
     * package closure that the base image does not already have; core packages
     * such as libc6/libnode stay untouched. Installing the whole closure in one
     * dpkg invocation lets postinst/update-alternatives run in dependency order.
     */
    private fun ensureBabelRuntime() {
        val babel = File(paths.rootfsDir, "usr/bin/babeljs-7")
        if (babel.isFile) return
        verifyAsset(BABEL_OFFLINE_ASSET, BABEL_OFFLINE_SHA256)
        val debs = File(paths.rootfsDir, "tmp/husk-babel-debs")
        debs.deleteRecursively()
        check(debs.mkdirs()) { "无法创建 Babel 离线包目录" }
        try {
            context.assets.open(BABEL_OFFLINE_ASSET).use { input ->
                TarGzExtractor.extract(input, debs, BABEL_OFFLINE_ASSET_SIZE)
            }
            runAsRoot(
                "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
                    "dpkg --force-confdef --force-confold -i /tmp/husk-babel-debs/*.deb; " +
                    "dpkg --configure -a; " +
                    "test -x /usr/bin/babeljs-7 && " +
                    "babeljs-7 --version >/dev/null && " +
                    "dpkg --audit",
                "babel-offline-runtime",
                timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
                idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
            )
        } finally {
            debs.deleteRecursively()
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
        val promptLine = "export PS1='\\[\\e[1;32m\\]\\u@localhost\\[\\e[0m\\]:\\[\\e[1;34m\\]\\w\\[\\e[0m\\]${'$'} '\n"
        var content = bashrc.readText()
        if (!content.contains(marker)) {
            bashrc.appendText(
                "\n$marker\n" +
                    "export LANG=zh_CN.UTF-8\n" +
                    "export LC_ALL=zh_CN.UTF-8\n" +
                    "export LANGUAGE=zh_CN:zh\n" +
                    "unset LD_PRELOAD\n" +
                    "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games\n" +
                    "export NODE_PATH=/usr/share/nodejs:/opt/node22/lib/node_modules:/usr/lib/nodejs\n" +
                    "export TERM=xterm-256color\n" +
                    "export COLORTERM=truecolor\n" +
                    "export TMPDIR=$guestTmp\n" +
                    "mkdir -p \"${'$'}TMPDIR\"\n" +
                    promptLine
            )
        }
        content = bashrc.readText()
        // Repair profiles written by older builds: the shell prompt line was
        // emitted with a literal ${'$'}{'$'} fragment, which bash rejects on every
        // prompt. Replace all PS1 assignments with the one canonical line.
        if (content.lineSequence().none { it == promptLine.trimEnd() }) {
            content = content.lineSequence()
                .filterNot { it.trimStart().startsWith("export PS1=") }
                .joinToString("\n")
                .trimEnd() + "\n" + promptLine
            bashrc.writeText(content)
        }
        val oldTmpExport = "export TMPDIR=$agentHostTmp"
        if (content.contains(oldTmpExport)) {
            content = content.replace(oldTmpExport, "export TMPDIR=$guestTmp")
            bashrc.writeText(content)
        }
        if (!content.contains("export TERM=xterm-256color")) {
            bashrc.appendText("\nexport TERM=xterm-256color\nexport COLORTERM=truecolor\n")
        }
        if (!bashrc.readText().contains("export TMPDIR=$guestTmp")) {
            bashrc.appendText("\nexport TMPDIR=$guestTmp\nmkdir -p \"${'$'}TMPDIR\"\n")
        }
        val profile = File(paths.rootfsDir, "etc/profile.d/doro.sh")
        if (profile.isFile) {
            val old = profile.readText()
            val migrated = old.replace(oldTmpExport, "export TMPDIR=$guestTmp")
            if (migrated != old) profile.writeText(migrated)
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
                "if [ \"${'$'}DORO_DESKTOP_TERMINAL\" != \"1\" ] && command -v fastfetch >/dev/null 2>&1; then\n" +
                "  doro-fetch\n" +
                "fi\n" +
                "$bannerEndMarker\n"
        )
    }

    /**
     * 默认壁纸：只给「默认值」，不锁定。
     *
     * 判定用文件内容，不用「有没有写过」：
     *  - 文件不存在 → 写新的；
     *  - 文件还在、且 sha 等于我们上一版发的那张 → 说明用户没动过，换成新默认；
     *  - 其它情况 → 用户自己换过壁纸，**一个字都不碰**。
     *
     * 这样既能把新图推给所有还没改过壁纸的机器，又不会每次开机把用户的选择盖掉
     * （早先的做法是每次会话强制 gsettings，用户改完重启就回去了）。
     */
    private fun ensureDesktopWallpaper() {
        val marker = File(paths.rootfsDir, "var/lib/doro/wallpaper.version")
        if (marker.isFile && marker.readText().trim() == DESKTOP_WALLPAPER_VERSION) return
        val backgrounds = File(paths.rootfsDir, "usr/share/backgrounds").apply { mkdirs() }
        val xfceDir = File(backgrounds, "xfce").apply { mkdirs() }
        verifyAsset(DESKTOP_WALLPAPER_ASSET, DESKTOP_WALLPAPER_SHA256)
        // 桌面实际用的是 GNOME 的 picture-uri，出厂指向 warty-final-ubuntu.png；
        // XFCE 的 profile 用 xfce/doro-ubuntu.png。两个都写成同一张默认图，
        // 这样不管会话起的是哪套桌面，看到的都是同一张。
        val targets = listOf(
            File(backgrounds, "warty-final-ubuntu.png") to DESKTOP_WALLPAPER_PREVIOUS_SHA256,
            File(xfceDir, "doro-ubuntu.png") to DESKTOP_WALLPAPER_PREVIOUS_SHA256,
        )
        for ((target, previous) in targets) {
            val missing = !target.isFile || target.length() == 0L
            val stillOurs = !missing && fileSha256(target) == previous
            if (missing || stillOurs) copyAsset(DESKTOP_WALLPAPER_ASSET, target)
        }
        marker.parentFile?.mkdirs()
        marker.writeText("$DESKTOP_WALLPAPER_VERSION\n")
    }

    private fun fileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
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
                        // 微信不再单独走 doro-wechat。那个包装写死了两件东西——
                        // `QT_QPA_PLATFORM=xcb`（桌面已经是 Wayland，X 根本不在）和
                        // `/opt/wechat/wechat`（deb 换个安装路径就断）——它正是微信
                        // 「转圈然后没了」的唯一原因。让它和别的应用一样走通用包装。
                        val desktop = DesktopCompatibility.wrapApplicationWithGpu(
                            DesktopCompatibility.patchDesktop(original),
                            source.name,
                        )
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
                    "value=${'$'}(cat /run/doro-audio/battery-capacity 2>/dev/null || echo --)\n" +
                    "case \"${'$'}value\" in ''|*[!0-9]*) icon=battery-missing-symbolic;; " +
                    "[0-9]|1[0-9]) icon=battery-empty-symbolic;; 2[0-9]|3[0-9]) icon=battery-caution-symbolic;; " +
                    "4[0-9]|5[0-9]|6[0-9]|7[0-9]) icon=battery-good-symbolic;; *) icon=battery-full-symbolic;; esac\n" +
                    "echo \"<icon>${'$'}icon</icon><txt> ${'$'}{value}%</txt><tool>电池电量：${'$'}{value}%</tool>\"\n"
            )
            setExecutable(true, false)
        }
        // 微信不再有任何"特殊对待"：不强制 QT_QPA_PLATFORM（桌面是 Wayland，
        // 强制 xcb 等于让它去连一个不存在的 X，就是「转圈然后没了」的来源），
        // 不写死 /opt/wechat/wechat，也不塞 --no-sandbox。
        //
        // 这个文件之所以还留着：老容器里 wechat.desktop 的 Exec 已经被上一版
        // 改写成 `doro-wechat %U`，原始命令丢了，桌面项也回不去；留一个只负责
        // 「找到真正的可执行文件并 exec」的壳，老条目才不会指向一个被删掉的路径。
        // 新容器里它就是一次普通的 exec，和别的应用没有区别。
        // 路径不能写死：4.0 的 deb 装到 /opt/wechat，4.1 走 /usr/bin/wechat，还有
        // /opt/weixin、/opt/wechat-universal 这些分支。写死清单一旦对不上，壳就
        // 静默退出——表现就是「点图标转两圈没了」，和安装方式完全无关。
        // 所以先按命令名解析，再在 /opt 下按名字扫一遍。
        File(bin, "doro-wechat").apply {
            writeText(
                "#!/bin/sh\n" +
                    "for name in wechat weixin wechat-universal; do\n" +
                    "  p=\$(command -v \"\$name\" 2>/dev/null) || continue\n" +
                    "  [ -n \"\$p\" ] && exec \"\$p\" \"\$@\"\n" +
                    "done\n" +
                    "for candidate in \$(ls -d /opt/*/wechat /opt/*/weixin /opt/*/wechat-universal \\\n" +
                    "    /opt/wechat/wechat /opt/weixin/weixin /opt/wechat-universal/wechat-universal \\\n" +
                    "    /usr/bin/wechat 2>/dev/null); do\n" +
                    "  [ -x \"\$candidate\" ] && exec \"\$candidate\" \"\$@\"\n" +
                    "done\n" +
                    "echo \"doro-wechat: 找不到微信可执行文件\" >&2\n" +
                    "exit 127\n"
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
            if (name == "install.sh") {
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

    /**
     * 撤掉 `firefox-bin` 上的 sh 壳，收敛到「加载器统一接口」。
     *
     * 关沙箱变量与 `-profile` 现在由加载器在 execve 里补（见
     * `husk/runtime/crates/path-shim/src/{gpuenv,execpolicy}.rs`），所以壳不再是
     * 必需项，而且壳本身是可以被绕过的（Firefox 生成的 `userapp-*.desktop`
     * 直指二进制）。这一步只负责把老容器的文件状态迁回原样。
     */
    private fun ensureFirefoxNoShell() {
        if (!File(paths.rootfsDir, FirefoxProduct.BINARY_PATH).isFile) return
        val marker = File(paths.rootfsDir, FirefoxProduct.NOSHELL_MARKER_FILE)
        val installed = runCatching { marker.readText().trim() }.getOrNull()
        val real = File(paths.rootfsDir, "opt/firefox/firefox-bin.real")
        // 已迁移且没有残留壳文件：直接返回。
        if (installed == FirefoxProduct.NOSHELL_TAG && !real.isFile) return
        copyAsset(FirefoxProduct.assetFor("firefox.desktop"), File(paths.rootfsDir, "tmp/doro-firefox.desktop"))
        runAsRoot(
            FirefoxProduct.deShellScript(),
            "firefox-no-shell",
            timeoutMs = COMMAND_TIMEOUT_MS,
        )
        marker.writeText("${FirefoxProduct.NOSHELL_TAG}\n")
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
                "dpkg-query -W -f='${'$'}{Status}' spark-store 2>/dev/null | grep -q 'install ok installed' && " +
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
        killStaleGuestProcesses()
        runCatching {
            runAsRoot(
                GnomeDesktopCompatibility.stopScript(config.username),
                "stop-gnome-session",
                timeoutMs = 15_000L,
                idleTimeoutMs = 5_000L,
            )
        }.onFailure { appendLog("WARN GNOME stop failed: ${it.message}") }
    }

    /**
     * 上一次会话被强杀（划掉后台、App 崩、装新包）之后，guest 进程会被 init 收养活下来，
     * 继续占着抽象的 session bus（`linuxhub-session-bus-<scope>-<user>`）。新会话的
     * dbus-daemon 绑不上，GNOME 一启动就以**退出码 1**结束；此后每次进桌面都是同一个错，
     * 只有重启 App 才偶尔躲过。会话脚本里的 `pkill -u <user>` 拦不住它们：guest 的 uid 是
     * shim 假造的，真实进程 uid 是 Android 应用 uid。
     *
     * 这里按「命令行里带本安装的 libld.so」来认，只杀自己这一套容器，不碰别的安装。
     */
    private val SESSION_PROC_NAMES = setOf(
        "gnome-shell", "gnome-session-binary", "gnome-session",
        "Xwayland", "Xorg", "mutter", "dbus-daemon", "dbus-broker",
        "pipewire", "wireplumber", "pulseaudio", "polkitd",
        "husk-media-session",
    )

    private fun killStaleGuestProcesses() {
        val marker = husk.loader.absolutePath
        if (marker.isEmpty()) return
        val self = android.os.Process.myPid()
        var killed = 0
        runCatching {
            File("/proc").listFiles()?.forEach { dir ->
                val pid = dir.name.toIntOrNull() ?: return@forEach
                if (pid == self) return@forEach
                val cmdline = runCatching {
                    File(dir, "cmdline").readBytes().toString(Charsets.ISO_8859_1)
                }.getOrNull() ?: return@forEach
                if (!cmdline.contains(marker)) return@forEach
                // Guest 进程的 argv[0] 永远是 libld.so，真实程序名在 `--argv0 <prog>`
                // 后面。必须解析这一项，否则 dbus-daemon / polkitd / gnome-shell
                // 一律匹配不上（这正是残留会话 bus 让新会话以退出码 1 结束的原因）。
                // 只清理会话类进程——绝不能按 libld.so 一律杀，那会误杀用户开着的终端
                // （它的 --argv0 是 bash / sh / zsh，不在白名单里）。
                val tokens = cmdline.split('\u0000')
                val a0 = tokens.indexOfFirst { it == "--argv0" }
                val prog = if (a0 >= 0 && a0 + 1 < tokens.size) {
                    tokens[a0 + 1]
                } else {
                    tokens.firstOrNull().orEmpty()
                }
                val name = prog.trim().substringAfterLast('/')
                val isSessionProc = SESSION_PROC_NAMES.contains(name) ||
                    name.startsWith("gsd-") ||
                    name.startsWith("xdg-desktop-portal")
                if (!isSessionProc) return@forEach
                if (runCatching { android.os.Process.sendSignal(pid, 9) }.isSuccess) killed++
            }
        }
        if (killed > 0) {
            appendLog("DESKTOP_STAGE 清理上一轮残留 guest 进程 $killed 个")
            Thread.sleep(300)
        }
    }

    fun startDesktop(
        display: String,
        gpuAcceleration: Boolean = true,
    ): Process {
        appendLog("DESKTOP_STAGE begin backend=wd display=$display gpu=$gpuAcceleration")
        killStaleGuestProcesses()
        val config = requireNotNull(loadConfig()) { "Ubuntu 尚未初始化" }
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

        // 会话脚本在 `set -e` 下运行，任何一条铺垫命令（mkdir/chmod/sed 之类）
        // 在 shim 下偶发失败都会把整个会话带走，界面就显示“退出码 1”，而
        // gnome-shell 根本没起来。去掉 `set -e`：关键步骤本来就显式 `exit 1`，
        // 其余非关键命令失败不再致命。同时由宿主（真实 uid）预建运行时目录，
        // 避免 `mkdir -p pulse` 在 shim 下偶发建不出来导致后续 chmod 失败。
        val runtimeDir = File(paths.rootfsDir, "tmp/runtime-husk")
        File(runtimeDir, "pulse").mkdirs()
        File(runtimeDir, "husk-media").mkdirs()
        val script = "printf 'stage=session-user\\n' >>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            "export DORO_DESKTOP_TERMINAL=1; " +
            GnomeDesktopCompatibility.sessionScript(
                display,
                config.username,
                gpuCapability,
                busScope = context.packageName.substringAfterLast('.'),
                agentTmpDir = guestTmp,
            ).replace("set -e; ", "").replace("set -e;", "")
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
        startSelfCheckHook(config.username, display)
        return process
    }

    /**
     * 自检钩子：`/sdcard/linuxhub-selfcheck.sh` 存在就在会话起来之后用它跑一遍，
     * 输出直接进日志（`adb logcat | grep SELFCHECK`）。
     *
     * 存在的意义：guest 里没有 root、正式包不能 run-as，宿主侧拿不到任何 guest
     * 命令通道，过去每查一个应用问题都得让用户开终端粘命令。这个钩子把那条路
     * 变成"我放脚本 → 重启会话 → 自己读日志"，脚本内容随时改，不用重打包。
     * 普通用户不会有这个文件，等于零行为。
     */
    private fun startSelfCheckHook(username: String, display: String) {
        // 输出必须落到文件：logcat 会被视频编码器的日志几秒内冲掉（256K 环形缓冲），
        // 之前就是这么丢掉微信那 14 行 stderr 的。文件放应用自己的外部目录，adb 可读。
        val extDir = context.getExternalFilesDir(null) ?: return
        val script = listOfNotNull(
            File(extDir, "linuxhub-selfcheck.sh"),
            File("/sdcard/linuxhub-selfcheck.sh"),
        ).firstOrNull { it.isFile } ?: return
        val trigger = File(extDir, "linuxhub-selfcheck.run")
        val output = File(extDir, "linuxhub-selfcheck.out")

        fun runOnce(why: String) {
            runCatching {
                val builder = sessionProcess(username, "/bin/sh", script.absolutePath)
                    .apply { environment().putAll(loginEnvironment()) }
                builder.environment()["WAYLAND_DISPLAY"] = display
                builder.redirectErrorStream(true)
                val process = builder.start()
                output.writeText("")
                output.appendText("# 触发=$why\n")
                val deadline = System.nanoTime() + 180_000_000_000L
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        runCatching { output.appendText(line + "\n") }
                        runCatching { android.util.Log.i("SELFCHECK", line) }
                        if (System.nanoTime() > deadline) process.destroy()
                    }
                }
                val rc = runCatching { process.waitFor() }.getOrDefault(-1)
                output.appendText("# 结束 rc=$rc\n")
            }.onFailure {
                runCatching { output.appendText("# 失败 ${it.message}\n") }
            }
        }

        Thread {
            // 等会话把 gnome-shell / wayland socket 建好。
            runCatching { Thread.sleep(25_000L) }.onFailure { return@Thread }
            runOnce("会话启动")
            // 之后常驻：我（或任何人）在外部目录放一个 linuxhub-selfcheck.run 就重跑一次。
            // 这样脚本内容随时改、随时跑，不用重打包，也不用让用户开终端粘命令。
            while (true) {
                runCatching { Thread.sleep(8_000L) }.onFailure { return@Thread }
                if (trigger.isFile) {
                    runCatching { trigger.delete() }
                    runOnce("触发文件")
                }
            }
        }.apply {
            name = "linuxhub-selfcheck"
            isDaemon = true
            start()
        }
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
        val userCommand = "cd \"${'$'}HOME\" 2>/dev/null || true; exec /bin/sh -lc ${shell(command)}"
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
            // 归属同样交给 shim（/usr 在 0:0 白名单里，真机已核）；只修 setuid 位。
            "chmod 4755 /usr/bin/su /usr/bin/passwd; " +
            "test -u /usr/bin/su; test -u /usr/bin/passwd; " +
            // /usr/bin/sudo 一旦是 husk-su 的包装，就不再是 setuid 二进制：加 4755 没意义
            // （脚本的 setuid 位被内核忽略），只在它还是发行版本体时修。
            "if [ -x /usr/bin/sudo ] && ! head -c 160 /usr/bin/sudo 2>/dev/null | grep -q husk-su; " +
            "then chmod 4755 /usr/bin/sudo; test -u /usr/bin/sudo; fi; " +
            "mkdir -p /etc/sudoers.d; " +
            "printf '%s ALL=(ALL:ALL) ALL\\n' ${shell(username)} > /etc/sudoers.d/${shell(username)}; " +
            // Ubuntu 自带的那段 "To run a command as administrator …" 每次开终端都打印一遍，
            // 用户要求去掉；顺手在初始化里幂等清掉（桌面里的终端也读同一个 bash.bashrc）。
            "if [ -f /etc/bash.bashrc ]; then sed -i '/^# sudo hint${'$'}/,/^fi${'$'}/d' /etc/bash.bashrc; fi; " +
            "chmod 440 /etc/sudoers.d/${shell(username)}; " +
            "user_hash=${'$'}(getent shadow ${shell(username)} | cut -d: -f2); " +
            "root_hash=${'$'}(getent shadow root | cut -d: -f2); " +
            "case \"${'$'}root_hash\" in ''|'*'|'!'*) [ -n \"${'$'}user_hash\" ] && printf 'root:%s\\n' \"${'$'}user_hash\" | chpasswd -e || exit 1;; esac; " +
            "test -x /usr/bin/sudo; test -r /etc/sudoers.d/${shell(username)}"

    /** One entry point for every session: the Husk loader, nothing else. */
    private fun runtimeCommand(user: String?, vararg command: String): List<String> {
        husk.prepare()
        hostSharedTmp.mkdirs()
        val guestEnvironment = buildMap {
            put("TMPDIR", guestTmp)
            if (user != null) put("XDG_RUNTIME_DIR", "/tmp/runtime-$user")
        }
        return husk.command(user, command.toList(), guestEnvironment)
    }

    /** A process builder that starts in the directory the runtime needs. */
    private fun sessionProcess(user: String?, vararg command: String): ProcessBuilder {
        val builder = ProcessBuilder(runtimeCommand(user, *command))
        // The embedded shim reads these from the loader's own environment at
        // _dl_init. Guest-visible values are repeated in argv by runtimeCommand,
        // because the guest runs `env -i` before the requested command.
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
    // ---------------------------------------------------------------- 缓存预热
    //
    // 全新容器第一次起桌面时缓存必须关（139）。这里负责"那次跑完之后把缓存打开，
    // 并让用户重开一次"。判据是**一次性产物是否落地**，不是时间，超时兜底 120s。

    fun cacheWarmupPending(): Boolean =
        !HuskRuntime.cacheWarmValid(paths.baseDir)

    fun cacheRestartHint(): Boolean =
        File(paths.baseDir, HuskRuntime.CACHE_RESTART_HINT).isFile

    fun clearCacheRestartHint() {
        runCatching { File(paths.baseDir, HuskRuntime.CACHE_RESTART_HINT).delete() }
    }

    /** 预热是否已经跑够：桌面首次启动会生成应用目录和缓存目录。 */
    fun cacheWarmupArtifactsReady(): Boolean {
        val user = loadConfig()?.username ?: loadInitializationState()?.username ?: return false
        val home = File(paths.rootfsDir, "home/$user")
        return File(home, ".local/share/applications").isDirectory &&
            File(home, ".cache").isDirectory
    }

    /**
     * 预热观察线程：桌面（关缓存）起来之后跑，产物齐了就落标记，
     * 并留一个"请重新打开桌面"的提示。超时也放行——宁可多等，不该永远拿不到加速。
     */
    fun launchCacheWarmupWatch() {
        if (!cacheWarmupPending()) return
        Thread {
            val deadline = System.currentTimeMillis() + 120_000L
            while (System.currentTimeMillis() < deadline) {
                if (cacheWarmupArtifactsReady()) break
                runCatching { Thread.sleep(2_000L) }
            }
            markCacheWarm()
        }.apply {
            name = "husk-cache-warmup"
            isDaemon = true
        }.start()
    }

    /** 预热成功：落"已热"标记，并留一条"请重开一次"的提示。幂等。 */
    fun markCacheWarm() {
        if (!cacheWarmupPending()) return
        runCatching {
            File(paths.baseDir, HuskRuntime.CACHE_WARM_MARKER)
                .writeText(HuskRuntime.cacheWarmStamp())
            File(paths.baseDir, HuskRuntime.CACHE_RESTART_HINT).writeText("1")
        }
    }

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

    /**
     * 0.0.39 起系统层是整包镜像：EXTRACT_SYSTEM 解压一次，系统包、桌面、应用就
     * 已经全在盘上，这里不再跑任何 dpkg。
     *
     * 函数和调用点保留，是因为部署清单里的 sys-packages 需要明确的开始/结束事件；
     * 真正的校验落在镜像自带的完成标记上——标记不在就说明镜像不完整，直接报错，
     * 不回退到逐包安装（那条路正是 12-01 卡在 729/729 二十分钟的原因）。
     */
    private fun installGnomePackages(onProgress: (InitializationProgress) -> Unit) {
        check(paths.gnomeReadyMarker.isFile) {
            "系统镜像不完整：缺少 ${paths.gnomeReadyMarker.name}，请重新初始化"
        }
        appendLog("SYS_PACKAGES in-image marker=${runCatching { paths.gnomeReadyMarker.readText().trim() }.getOrNull() ?: "?"}")
        onProgress(createContainerProgress(
            "系统组件已随镜像就位",
            81,
        ))
    }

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
                "dpkg-query -W -f='${'$'}{Status}' yaru-theme-icon 2>/dev/null | " +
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

        // 图标主题随整包镜像一起装好；这里不再从离线归档里抠 .deb 现场安装。
        check(false) {
            "系统镜像不完整：Yaru 图标主题缺失（$YARU_THEME_ICON_PACKAGE_FILE），请重新初始化"
        }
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
            82,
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

    /**
     * 桌面应用（37 个）随整包镜像提供；VSCode / Claude Desktop / Chromium 这类
     * Electron 应用**不再进镜像**，改由「更多应用」从 linuxhub-apps 按需装。
     *
     * 这里只确认基础系统层完整，不再要求镜像里带可选应用 —— 否则镜像一瘦下来
     * 初始化就直接失败。
     */
    private fun installVendorApps(onProgress: (InitializationProgress) -> Unit) {
        check(paths.rootfsReadyMarker.isFile) {
            "系统镜像不完整：缺少 ${paths.rootfsReadyMarker.name}，请重新初始化"
        }
        check(paths.gnomeReadyMarker.isFile) {
            "系统镜像不完整：缺少 ${paths.gnomeReadyMarker.name}，请重新初始化"
        }
        onProgress(createContainerProgress(
            "基础系统就位，可选应用按需安装",
            83,
        ))
    }

    private fun extractAsset(
        asset: String,
        destination: File,
        startPercent: Int,
        endPercent: Int,
        message: String,
        onProgress: (InitializationProgress) -> Unit
    ) {
        val assetSize = when (asset) {
            SYSTEM_IMAGE_ASSET -> SYSTEM_IMAGE_SIZE
            MESA_GPU_ASSET -> MESA_GPU_ASSET_SIZE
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
            80,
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
        "printf '%s\\n' 'export LANG=zh_CN.UTF-8' 'export LC_ALL=zh_CN.UTF-8' 'export LANGUAGE=zh_CN:zh' 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games' 'export TMPDIR=$guestTmp'" +
            " > /etc/profile.d/doro.sh && mkdir -p ${shell(guestTmp)} && " +
            "ln -snf /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && " +
            "printf '%s\\n' 'Asia/Shanghai' > /etc/timezone && " +
            "touch /home/${shell(username)}/.bashrc && " +
            "grep -qF 'export PS1=\\u@ubuntu:\\w${'$'} ' /home/${shell(username)}/.bashrc || " +
            "printf '%s\\n' 'export PS1=\"\\[\\033[01;32m\\]\\u@\\h\\[\\033[00m\\]:\\[\\033[01;34m\\]\\w\\[\\033[00m\\]${'$'} \"' >> /home/${shell(username)}/.bashrc"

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
        private val claudeCodeLock = Any()
        private val sudoInstallLock = Any()
        private val trustedCertificatesLock = Any()
        private val desktopProfileLock = Any()
        private val vendorRuntimeRepairLock = Any()
        @Volatile private var startupMaintenanceRevision: String? = null
        /**
         * 整包镜像：Ubuntu 24.04 + GNOME 46 桌面 + 37 个桌面应用 +
         * Turnip/PanVK 两套 GPU 驱动，一次解压即完成系统层安装，装机阶段不跑 dpkg。
         *
         * 注意：VSCode / Claude Desktop / Chromium 这类 Electron 应用**不在镜像里**，
         * 它们由 linuxhub-apps 仓库的 .lhapp 包在「更多应用」里按需安装，
         * 所以镜像保持瘦版，APK 体积不随应用增减而变。
         */
        private const val SYSTEM_IMAGE_ASSET = "offline/rootfs-gnome-arm64.bin"
        private const val SYSTEM_IMAGE_SIZE = 1544142248L
        private const val SYSTEM_IMAGE_SHA256 =
            "97f33d31956ec66851016a09e0f70a586bfa02b3044e899ff0c95ef83e5b5758"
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
        private const val NODE22_ASSET = "offline/node/node22-linux-arm64.tgz"
        private const val NODE22_SHA256 =
            "8b2fddbda07e28b81b051c6fddd33d182cfa5dca0560d8304046ce556d7de153"
        private const val NODE22_ASSET_SIZE = 52_972_547L
        private const val BABEL_OFFLINE_ASSET =
            "offline/babel/husk-babel-node-offline.tgz"
        private const val BABEL_OFFLINE_SHA256 =
            "21d0aacb4567716bbfe839e49cf97221e75466f9dab6e847ab50f70c91600ae1"
        private const val BABEL_OFFLINE_ASSET_SIZE = 3_788_531L
        private const val COMMON_RUNTIME_MARKER_VERSION =
            "libatomic1-14.2.0-4ubuntu2~24.04.1+xz-5.6.1+really5.4.5-1ubuntu0.4+" +
                "libdisplay-info1-0.1.1-2build1+node22.11.0+babel7.20.15"
        private const val SUDO_PACKAGE_FILE = "sudo_1.9.15p5-3ubuntu5.24.04.4_arm64.deb"
        private const val SUDO_PACKAGE_ASSET = "offline/sudo/$SUDO_PACKAGE_FILE"
        private const val SUDO_PACKAGE_SHA256 =
            "e42a9bce73cbe70b287661738f4bcc365cad1243e8d127412ba751471c928d3d"
        private const val SUDO_ACCESS_MARKER_VERSION = "standard-setuid-v1"
        private const val DEB_INSTALLER_ASSETS_VERSION = "deb-installer-assets-v2"
        private const val USER_DIRECTORIES_VERSION = "linuxhub-user-directories-v1"
        private const val MESA_GPU_ASSET = "offline/mesa-for-android-container_27.0.0-devel-20261025-r2_ubuntu_noble_arm64.tar"
        private const val MESA_GPU_SHA256 = "6c456733fe9d3ef7a7a2d6c5519a42d55023f634842c16b48a8b9a817927f846"
        private const val MESA_GPU_ASSET_SIZE = 12172063L
        private const val DESKTOP_WALLPAPER_ASSET = "desktop/ubuntu-wallpaper.png"
        private const val DESKTOP_WALLPAPER_SHA256 =
            "eccfc7e35f4fd517e101021453d8a044f05ecde550ebe8b13f85c3ced33a0c7a"
        /// 上一版随包发的默认壁纸（Husk 紫冠前那张 Ubuntu 紫）。只用来判断
        /// 「用户是不是没动过壁纸」，不是要留在包里。
        private const val DESKTOP_WALLPAPER_PREVIOUS_SHA256 =
            "75e190117dd5f5fa1dc5f51dd06b4d48624144266fccda945a9634b4165ffdbc"
        private const val DESKTOP_WALLPAPER_VERSION = "husk-default-2026-12-03-b"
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
        // 内置 Claude Code CLI。这是 npm 上 @anthropic-ai/claude-code-linux-arm64
        // 的 stable（2.1.332）原生二进制，bun 编好的 aarch64 ELF，直接 exec，
        // 不需要 node、也不走 npm/apt 那条链——那条链要先过 node-babel7 和
        // update-alternatives，坏一环就装不上（2026-12-02 现场就卡在这里）。
        private const val CLAUDE_CODE_FILE = "claude-code-linux-arm64-2.1.332.tgz"
        private const val CLAUDE_CODE_ASSET = "offline/claude/$CLAUDE_CODE_FILE"
        private const val CLAUDE_CODE_SHA256 =
            "171a15f1192f411094f606a6602d11617e20d69984733ded2a79e85d9f5cc236"
        private const val CLAUDE_CODE_ASSET_SIZE = 183973219L
        private const val CLAUDE_CODE_BINARY_SIZE = 385475840L
        private const val CLAUDE_CODE_VERSION = "2.1.332"
        private const val CLAUDE_CODE_INSTALL_DIR = "/opt/claude-code"
        private const val CLAUDE_CODE_BINARY_NAME = "claude"
        /** Agent 基线规则正文。人读版在 husk/docs/ENVIRONMENT-FAQ.md。 */
        private val AGENT_BASELINE = """
            # 本机环境：Husk 原生用户态（不是 PRoot）

            这里没有 root、没有 chroot、没有 adb、改不了内核。加载器（libld.so）与 path-shim
            在 libc 符号层做路径翻译，所以**所有程序**共用同一套语义，没有"给某个应用开小灶"这种东西。

            ## 硬规则

            1. 不要写 chown/chmod 补丁，不要给单个应用开特例。要修就修 shim，一处改完全体受益。
            2. 不要用 am force-stop 操作用户进程；不要靠点击界面调试（桌面是触摸板模式，点不准）。
            3. 结论必须有日志或探针输出支撑。不要靠推理宣称"已修复"。
            4. 不要覆盖桌面上的发布包。
            5. 改文件、改配置前先看现状，不要整文件覆盖。

            ## 已知错误签名 → 原因 → 现状

            - "mkdir: 无法创建目录 ...: 权限不够"
              透传路径（/sdcard、/storage）里含 ".." 的词法折叠曾被一律拒绝，导致 mkdir -p 的
              父目录探测 ENOENT。现已在树内折叠后放行，折出界仍拒绝。

            - "husk-agent: 13: cd: can't cd to /sdcard/.../tmp/home"
              同一族：mkdir -p 对单层路径返回 0 却什么都没建。目录现在由 App 在宿主侧建好。

            - "Bad system call"，退出码 159
              env -i 清空环境后子进程丢了加载器变量，绕过加载器直接跑真 ELF，撞 Android app
              seccomp（TRAP 而非 EPERM）被 SIGSYS 打死。现已跨 env -i 传播加载器参数。

            - "Trace/breakpoint trap"，退出码 133，日志见 setuid_sandbox_host.cc
              Chromium 系检查 chrome-sandbox 是否 root:root + 4755，容器没有 setuid 语义，
              永远过不了。exec 层已幂等补 --no-sandbox，主进程与子进程都补。
              开关：NR_EXEC_POLICY_OFF=1。

            - "FATAL:proc_util.cc(76) Check failed ... Permission denied"
              两个原因：/proc/<pid>/status 被返回成 O_RDWR 的 memfd；以及 openat(proc_fd,
              "self/fd/") 被 dirfd 逃逸防护误拒。已分别修：合成文件重开为真 O_RDONLY；
              只放行同进程的 self/fd 与 thread-self/fd。

            - "exec: /usr/bin/oosplash: not found"
              LibreOffice 的 soffice 脚本靠 [ -h ] 自定位。本机 lstat 曾经跟随软链，循环
              一次都不执行，sd_prog 算成 /usr/bin。**已修**：父目录缓存快路会把最后一段
              软链一起跟随（还把这个目录键对应的 fd 写成了链接目标，缓存永久是歪的），
              现在只有 AT_SYMLINK_NOFOLLOW 才走那条快路。

            - "Failed to open display"
              会话是纯 Wayland，gnome-shell 环境里没有 DISPLAY / XAUTHORITY，而 LibreOffice
              24.2 没有 Wayland VCL 后端。绕行：DISPLAY=:0 加 XAUTHORITY。
              根治：会话启动时导出这两个变量（否则所有 X11 应用都受影响）。

            - "claude" 起不来，报 mkdir 或 cd 失败
              是上面 /sdcard 那条的下游；另外 claude 自己会 mkdir /tmp/claude-<uid>，EEXIST
              会直接退出。

            ## 日志

            - 加载器根下 tmp/nr-execpolicy.log：每次 exec 的参数注入决策，inject / skip / off
            - 加载器根下 tmp/nr-sigsys.log：SIGSYS 与 SIGSEGV 记录

            排查顺序：先看有没有 inject 行（策略生效没），再看 skip 行（为什么没生效）。

            ## 本文件来源

            由安装器生成，人读版与上游单一来源：husk/docs/ENVIRONMENT-FAQ.md
        """.trimIndent()

        private const val CLAUDE_CODE_INSTALL_PATH = "$CLAUDE_CODE_INSTALL_DIR/$CLAUDE_CODE_BINARY_NAME"
        private const val CLAUDE_CODE_LINK_PATH = "/usr/local/bin/claude"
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
            SYSTEM_IMAGE_ASSET to SYSTEM_IMAGE_SHA256,
            MESA_GPU_ASSET to MESA_GPU_SHA256,
            COMMON_LIBATOMIC_ASSET to COMMON_LIBATOMIC_SHA256,
            COMMON_XZ_ASSET to COMMON_XZ_SHA256,
            COMMON_DISPLAY_INFO_ASSET to COMMON_DISPLAY_INFO_SHA256,
            NODE22_ASSET to NODE22_SHA256,
            BABEL_OFFLINE_ASSET to BABEL_OFFLINE_SHA256,
            SUDO_PACKAGE_ASSET to SUDO_PACKAGE_SHA256,
            FASTFETCH_ASSET to FASTFETCH_SHA256,
            CLAUDE_CODE_ASSET to CLAUDE_CODE_SHA256,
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
