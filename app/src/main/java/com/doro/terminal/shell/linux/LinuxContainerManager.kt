package com.doro.terminal.shell.linux

import android.content.Context
import com.doro.terminal.shell.apps.AndroidAppsToDesktop
import com.doro.terminal.shell.wd.WdBridge
import android.os.Build
import android.os.BatteryManager
import android.os.Environment
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LinuxContainerManager(private val context: Context) {
    private val paths = ContainerPaths(context)

    init {
        // Calls refresh() from a binder thread whenever the default network or
        // its DNS changes, including Wi-Fi <-> mobile and VPN switches.
        HuskNetworkConfig.register(context)
    }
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
    /** 原生 agent（CodeBuddy / 旧 Claude）的 HOME/TMPDIR/配置目录：宿主侧建好，guest 直接用。 */
    private val agentHostDirs: List<File> =
        listOf("", "home", "config", "claude-config", "claude-code", "codebuddy-config")
            .map { File(hostSharedTmp, it) }
    private val audioBridge = ContainerAudioBridge(
        paths.audioPipe,
        // 音频桥的统计写到容器里，用户可以自己在终端 `cat /tmp/doro-audio-bridge.log`
        // 看到 underrun 和最长读间隔——「每隔几秒响一下」需要这个数才能定位。
        File(paths.rootfsDir, "tmp/doro-audio-bridge.log"),
    )
    /**
     * 麦克风桥：AudioRecord → guest PulseAudio 的 module-pipe-source FIFO。
     * 与 [audioBridge] 配对，桌面会话里所有 PulseAudio / ALSA / PipeWire 应用共用。
     * FIFO 由 PulseAudio 自己创建（见 pulseaudio.pa 的 module-pipe-source），
     * 这里不能预建文件。
     */
    private val audioInputBridge = ContainerAudioInputBridge(
        File(paths.audioDir, "pulse-input.pcm"),
        File(paths.rootfsDir, "tmp/doro-audio-input-bridge.log"),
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
        // image → env → account → codebuddy → sudo → gpu
        "account" to "登录账户",
        "codebuddy" to "CodeBuddy Code",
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
                // 体积从资产本身读，不再写死：镜像从 2.24 GB 瘦到 1.62 GB 之后，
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
                cleanupDeprecatedSystemProfileAssets()
                LegacyDesktopCleanup.removeRuntimeArtifacts(paths.rootfsDir)
                ensureAptSources()
                // 下面几项现在只是核对镜像自带的完成标记、补最小运行库，不跑 dpkg。
                installGnomePackages(onProgress)
                installVendorApps(onProgress)
                ensureCommonRuntimePackages()
                ensureDeepinCompatPackage()
                installFastfetch(onProgress)
                ensureHuskLibraryPath()
                finishStep("env")
            }
            execute(InitializationStep.CREATE_USER, "正在创建登录账户") {
                step("account", InitializationStep.CREATE_USER.progress, "正在创建登录账户")
                runAsRoot(userCreationScript(username, password), "create-user")
                finishStep("account")
            }
            execute(InitializationStep.INSTALL_CLAUDE_CLI, "正在安装 CodeBuddy Code") {
                step("codebuddy", InitializationStep.INSTALL_CLAUDE_CLI.progress, "正在安装 CodeBuddy Code")
                ensureCodeBuddyCli()
                finishStep("codebuddy")
            }
            execute(InitializationStep.CONFIGURE_SUDO, "正在设置管理员权限") {
                step("sudo", InitializationStep.CONFIGURE_SUDO.progress, "正在设置管理员权限")
                ensureSudoInstalled(username)
                finishStep("sudo")
            }
            execute(InitializationStep.INITIALIZE_ENVIRONMENT, "正在完成系统设置") {
                // A fresh rootfs already contains these files, but treating the
                // delta as "already applied" without checking it let a stale
                // image quietly skip APK-owned fixes. Apply it for real; the
                // updater is hash-based and therefore a no-op for matching files.
                applyBundledContainerAssetUpdate(username)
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
                markBundledContainerAssetsApplied()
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
    fun prepareContainerRuntime(
        onContainerAssetsUpdated: (ContainerAssetUpdateResult) -> Unit = {},
    ) {
        val config = loadConfig() ?: return
        if (!config.initialized) return
        // Overwrite installs keep the existing rootfs. Apply the APK's
        // data-driven container delta first, then run the regular maintenance
        // chain. The callback fires even when the delta is already current or
        // fails so the UI can distinguish "no update" from a real update.
        val assetUpdate = runCatching { applyBundledContainerAssetUpdate(config.username) }
            .getOrElse { failure ->
                appendLog("CONTAINER_ASSETS failed: ${failure.stackTraceToString()}")
                ContainerAssetUpdateResult(
                    error = failure.message ?: failure.javaClass.simpleName,
                )
            }

        // Refresh the APK-owned runtime assets first: everything below assumes
        // the guest tools are the ones this build shipped. CodeBuddy is installed
        // before the update callback so the completion page cannot appear while
        // its npm tree is still being unpacked.
        ensureHuskRuntime()
        runCatching { ensureSshServerRuntime() }.onFailure {
            appendLog("WARN ssh server runtime: ${it.message}")
        }
        ensureNetworkConfig()
        // APK-owned installer assets are plain file copies and must not depend
        // on slower package maintenance succeeding first.
        ensureDebPackageInstaller(config.username)
        // 附带工具，随时可补：不进 startupMaintenance 的 revision 缓存，装失败也不会卡住桌面。
        ensureAgentCompatibilityLauncher()
        ensureCodeBuddyCli()
        onContainerAssetsUpdated(assetUpdate)
        ensureStartupMaintenance(config.username)
        ensureSudoInstalled(config.username)
        ensureHuskLibraryPath()
        ensureAppStreamCatalog()
    }

    /**
     * Apply the APK-owned container delta to an existing rootfs.
     *
     * The manifest fingerprint is the revision key: an APK overwrite with a
     * different manifest runs once; a normal app restart with the same
     * manifest returns without touching the 8 MB payload archive.
     */
    private fun applyBundledContainerAssetUpdate(username: String): ContainerAssetUpdateResult {
        synchronized(containerAssetsLock) {
            val manifestBytes = context.assets.open(CONTAINER_ASSETS_MANIFEST_ASSET).use { it.readBytes() }
            val fingerprint = sha256Bytes(manifestBytes)
            val manifest = ContainerAssetUpdater.parseManifest(manifestBytes.toString(Charsets.UTF_8))
            val installedFingerprint = runCatching {
                paths.containerAssetsMarker.readText().lineSequence().firstOrNull()?.trim().orEmpty()
            }.getOrDefault("")
            if (installedFingerprint == fingerprint) {
                return ContainerAssetUpdateResult(
                    revision = manifest.revision,
                    alreadyCurrent = true,
                )
            }

            val staging = File(paths.baseDir, CONTAINER_ASSETS_STAGING_DIR)
            staging.deleteRecursively()
            check(staging.mkdirs() || staging.isDirectory) {
                "无法创建容器资产暂存目录：${staging.path}"
            }
            try {
                context.assets.open(CONTAINER_ASSETS_PACK_ASSET).use { input ->
                    TarGzExtractor.extract(input, staging)
                }
                val result = ContainerAssetUpdater.apply(
                    manifest = manifest,
                    manifestFingerprint = fingerprint,
                    payloadRoot = File(staging, "payload"),
                    rootfs = paths.rootfsDir,
                    username = username,
                    markerFile = paths.containerAssetsMarker,
                    chmod = { file, mode -> Os.chmod(file.path, mode) },
                )
                appendLog(
                    "CONTAINER_ASSETS revision=${manifest.revision} " +
                        "added=${result.added} updated=${result.updated} " +
                        "removed=${result.removed} unchanged=${result.unchanged}",
                )
                return result
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    /**
     * Fresh initialization already unpacked the same rootfs image. Record the
     * current manifest as applied so the first app start does not extract the
     * delta archive or show an update page.
     */
    private fun markBundledContainerAssetsApplied() {
        runCatching {
            val manifestBytes = context.assets.open(CONTAINER_ASSETS_MANIFEST_ASSET).use { it.readBytes() }
            val manifest = ContainerAssetUpdater.parseManifest(manifestBytes.toString(Charsets.UTF_8))
            paths.containerAssetsMarker.parentFile?.mkdirs()
            paths.containerAssetsMarker.writeText("${sha256Bytes(manifestBytes)}\n${manifest.revision}\n")
        }.onFailure {
            appendLog("WARN container assets marker: ${it.message}")
        }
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
        fun isHuskUsermgrWrapper(file: File): Boolean = runCatching {
            file.isFile && file.length() < 512 && file.readText().contains("husk-usermgr")
        }.getOrDefault(false)
        // `passwd` 和 su/sudo 一样会被 installShadowTools() 换成 husk-usermgr 包装脚本，
        // 脚本的 setuid 位内核会忽略；硬要求 setuid 会和启动时的重写并发撞出误报。
        fun passwdReady(): Boolean = hasSetuid(passwd) || isHuskUsermgrWrapper(passwd)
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
            passwdReady() &&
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
            check(passwdReady()) { "passwd 提权位修复失败" }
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
            ensureAptSources()
            ensureAptPackageLists()
            ensureCommonRuntimePackages()
            ensureGnomeSoftwarePackage()
            ensureDeepinCompatPackage()
            ensureGlibSchemaCache()
            ensureCompatPackageHolds()
            ensureDesktopWallpaper()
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
            startupMaintenanceRevision = revision
        }
    }

    /**
     * Native agents such as Bun's CodeBuddy Code issue some absolute-path syscalls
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
        // `stat X/..` = ENOENT。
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

    /** Official npm package launched through the container's Node.js 22 runtime. */
    private fun installCodeBuddyLauncher() {
        if (!paths.rootfsDir.isDirectory) return
        val launcher = File(paths.rootfsDir, CODEBUDDY_LINK_PATH.removePrefix("/"))
        launcher.parentFile?.mkdirs()
        // 不能经过 husk-agent：它保留 Android 宿主 UID 让 Node 的 uv_os_get_passwd
        // 查到 10517，而容器 /etc/passwd 里没有这个 UID，内置 CodeBuddy 就会
        // 报 “uv_os_get_passwd returned ENOENT”。直接走 Husk loader 的普通身份
        // (NR_FAKE_UID=当前桌面用户)，HOME/TMPDIR 仍由调用方环境提供。
        val script = """
            #!/bin/sh
            set -eu
            export DISABLE_AUTOUPDATER=1
            exec /usr/local/bin/node ${shell(CODEBUDDY_ENTRY_PATH)} "${'$'}@"
        """.trimIndent() + "\n"
        runCatching { java.nio.file.Files.deleteIfExists(launcher.toPath()) }
        launcher.writeText(script)
        runCatching { Os.chmod(launcher.path, 493) } // 0755
    }

    private fun codeBuddyMarkerText(): String = "$CODEBUDDY_VERSION\n$CODEBUDDY_SHA256\n"

    private fun isCodeBuddyReady(installDir: File): Boolean {
        val marker = paths.codeBuddyReadyMarker
        if (!marker.isFile || marker.readText() != codeBuddyMarkerText()) return false
        return listOf(
            "package.json",
            "bin/codebuddy",
            "lib/node/index.js",
            "dist/codebuddy.js",
            "dist/codebuddy-headless.js",
        ).all { File(installDir, it).isFile }
    }

    /**
     * 目录必须是 0755、文件 0644/0755。
     *
     * Android 的 umask 是 077，`mkdirs()` 建出来是 0700；npm tarball 没有显式目录项，
     * 不递归归位时桌面用户会被挡在目录外。
     */
    private fun clampCodeBuddyPermissions(dir: File) {
        if (!dir.isDirectory) return
        dir.walkTopDown().forEach { file ->
            runCatching {
                when {
                    file.isDirectory -> Os.chmod(file.path, 493) // 0755
                    file.isFile -> Os.chmod(file.path, if (file.canExecute()) 493 else 420) // 0755 / 0644
                }
            }
        }
    }

    private fun ensureCodeBuddyNodeRuntime() {
        val node = File(paths.rootfsDir, "opt/node22/bin/node")
        val nodeLink = File(paths.rootfsDir, "usr/local/bin/node")
        val linkPresent = nodeLink.isFile || java.nio.file.Files.isSymbolicLink(nodeLink.toPath())
        if (!node.isFile || !linkPresent) ensureNode22Runtime()
        check(node.isFile) { "CodeBuddy 需要容器内的 Node.js 22 运行时" }
    }

    private fun writeCodeBuddyRuntimeStamp() {
        val stamp = File(paths.rootfsDir, CODEBUDDY_RUNTIME_STAMP_PATH.removePrefix("/"))
        stamp.parentFile?.mkdirs()
        if (!stamp.isFile || stamp.readText() != CODEBUDDY_RUNTIME_STAMP_CONTENT) {
            stamp.writeText(CODEBUDDY_RUNTIME_STAMP_CONTENT)
        }
        runCatching { Os.chmod(stamp.path, 420) } // 0644
        stamp.parentFile?.let { runCatching { Os.chmod(it.path, 493) } } // 0755
    }

    /**
     * 内置 CodeBuddy Code CLI（官方 npm 发行版，2.191.3，通过容器 Node.js 22 运行）。
     *
     * 官方 Linux arm64 原生包内置 Bun 1.4.4，在 Android 4.19/Husk 上会进入
     * gettid 循环并栈溢出；官方 npm 包走 Node 22，能正常完成启动并进入登录页。
     * 旧容器里已有的 /opt/claude-code 和 /usr/local/bin/claude 不动，只维护 CodeBuddy。
     */
    private fun ensureCodeBuddyCli() {
        val installDir = File(paths.rootfsDir, "opt/codebuddy-code")
        val marker = paths.codeBuddyReadyMarker
        if (isCodeBuddyReady(installDir)) {
            clampCodeBuddyPermissions(installDir)
            installCodeBuddyLauncher()
            writeCodeBuddyRuntimeStamp()
            return
        }
        synchronized(codeBuddyLock) {
            if (isCodeBuddyReady(installDir)) return
            runCatching {
                ensureCodeBuddyNodeRuntime()
                verifyAsset(CODEBUDDY_ASSET, CODEBUDDY_SHA256)
                val staging = File(paths.rootfsDir, "opt/.codebuddy-staging")
                staging.deleteRecursively()
                check(staging.mkdirs()) { "无法创建 CodeBuddy Code 解包目录" }
                try {
                    // 约 300 MB 解包：按 10% 报进度，别让初始化在 96% 看起来卡死。
                    var reportedPercent = -1
                    context.assets.open(CODEBUDDY_ASSET).use { input ->
                        TarGzExtractor.extract(input, staging, CODEBUDDY_ASSET_SIZE) { archivePercent ->
                            if (archivePercent != reportedPercent && archivePercent % 10 == 0) {
                                reportedPercent = archivePercent
                                noteProgress("正在内置 CodeBuddy Code $archivePercent%", 96)
                            }
                        }
                    }
                    val extracted = File(staging, "package")
                    check(File(extracted, "package.json").isFile) { "CodeBuddy Code 归档缺少 package.json" }
                    check(File(extracted, "bin/codebuddy").isFile) { "CodeBuddy Code 归档缺少入口" }
                    check(File(extracted, "lib/node/index.js").isFile) { "CodeBuddy Code 归档缺少 Node 入口" }
                    check(File(extracted, "dist/codebuddy.js").isFile) { "CodeBuddy Code 归档缺少 CLI 产物" }
                    clampCodeBuddyPermissions(extracted)
                    installDir.deleteRecursively()
                    check(extracted.renameTo(installDir)) { "CodeBuddy Code 落地失败" }
                    clampCodeBuddyPermissions(installDir)
                    installCodeBuddyLauncher()
                    writeCodeBuddyRuntimeStamp()
                    marker.writeText(codeBuddyMarkerText())
                    appendLog("CODEBUDDY_CODE installed $CODEBUDDY_VERSION (npm/Node22) at $CODEBUDDY_INSTALL_DIR")
                } finally {
                    staging.deleteRecursively()
                }
            }.onFailure {
                appendLog("WARN codebuddy install skipped: ${it.message}")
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
            if (gpuAcceleration) installMesaGpuRuntime()
            // 完整桌面是共享 GPU 结果的唯一写入方；独立应用只读同一份
            // /etc/doro-gpu-mode 与 /etc/husk/gpu-env。
            val resolvedMode = prepareGpuRuntime(config.gpuProfile, gpuAcceleration)
            syncGpuProfile(config, resolvedMode, gpuAcceleration)
            GnomeDesktopAssets.executableAssets.forEach { profileAsset ->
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
        cleanupDeprecatedSystemProfileAssets()

        val desktopAsset = GnomeDesktopAssets.applicationAssets.single {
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
        val repaired = DesktopEntrySupport.ensureDebMimeAssociations(original)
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

    /**
     * 生成 zh_CN.UTF-8 locale。独立应用和完整桌面共用，避免系统语言非中文时
     * GTK/Qt 应用界面退回英文。已有 locale 时直接跳过。
     */
    private fun ensureChineseLocale() {
        val localeCtype = File(paths.rootfsDir, "usr/lib/locale/zh_CN.utf8/LC_CTYPE")
        if (localeCtype.isFile) return
        runCatching {
            runAsRoot(
                "localedef -i zh_CN -f UTF-8 zh_CN.UTF-8 && " +
                    "test -f /usr/lib/locale/zh_CN.utf8/LC_CTYPE",
                "zh-cn-locale",
                timeoutMs = 60_000L,
                idleTimeoutMs = 10_000L,
            )
        }.onFailure { appendLog("WARN zh_CN locale unavailable: ${it.message}") }
    }

    /**
     * 独立应用会话只需要 session-bus 模板；不部署任何 GNOME Shell 资源。
     * 与完整桌面的 ensureGnomeSessionAssets() 明确分开。
     */
    private fun ensureGuestSessionBusAssets() {
        val share = File(paths.rootfsDir, "usr/local/share/linuxhub").apply { mkdirs() }
        val sessionTemplate = File(share, "linuxhub-session-bus.conf.in")
        // Always refresh the template: the canonical /run/user/<uid>/bus
        // listener and its placeholders must match the script that renders it.
        copyAsset("desktop/gnome/linuxhub-session-bus.conf.in", sessionTemplate)
        sessionTemplate.setReadable(true, false)
    }

    private fun ensureGnomeSessionAssets(username: String) {
        ensureChineseLocale()
        LegacyDesktopCleanup.removeUserArtifacts(File(paths.rootfsDir, "home/$username"))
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
        copyAssetTree(
            "desktop/gnome/extensions/linuxhub-stage-manager@linuxhub",
            File(
                paths.rootfsDir,
                "usr/share/gnome-shell/extensions/linuxhub-stage-manager@linuxhub",
            ),
        )
        copyAsset(
            "desktop/gnome/linuxhub-ubuntu-min.json",
            File(paths.rootfsDir, "usr/share/gnome-shell/modes/linuxhub-ubuntu-min.json"),
        )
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
        // ALSA-only clients (Wine/old games/SDL) must also reach the same
        // PulseAudio graph; otherwise only Pulse/PipeWire/GLib clients work.
        val asoundConf = File(paths.rootfsDir, "etc/asound.conf")
        copyAsset("desktop/gnome/asound.conf", asoundConf)
        asoundConf.setReadable(true, false)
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

        // 「网络」「蓝牙」两个设置面板要一直隐藏：这个容器没有 NetworkManager /
        // BlueZ，点进去只有「网络不可用」。隐藏靠的是 gnome-control-center 46 的
        // cc-panel-loader：它在 /usr/share/applications 里找 gnome-<panel>-panel.desktop，
        // 再按 Categories 里的 X-GNOME-* / HardwareSettings 分类决定挂到哪一段；
        // 分类一个都认不出来（< 0）就整块跳过，面板不进侧栏也不进搜索。
        // Ubuntu 原版这两个 desktop 文件带 X-GNOME-ConnectivitySettings，所以
        // `apt upgrade` 升级 gnome-control-center-data 时会把它们写回来
        // （2026-12-30 19:00 升到 46.7-0ubuntu0.24.04.7 就是这么放出来的）。
        // 每次起桌面都重铺一遍隐藏版本，apt 再怎么升级也不会再放出来。
        listOf("gnome-network-panel.desktop", "gnome-bluetooth-panel.desktop").forEach { name ->
            val panel = File(paths.rootfsDir, "usr/share/applications/$name")
            copyAsset("desktop/gnome/settings-panels/$name", panel)
            panel.setReadable(true, false)
        }

        // PackageKit / GNOME Software：系统总线按会话用户身份拉起
        // packagekitd，而 polkit 只信任 uid 0 或 action owner 带 details 的
        // CheckAuthorization()，安装/更新会直接 NotAuthorized。用本地
        // servicedir 的覆盖文件把 packagekitd 包装成 fake root 身份启动。
        val packageKitWrapper = File(paths.rootfsDir, "usr/local/libexec/linuxhub-packagekitd")
        copyAsset("desktop/gnome/linuxhub-packagekitd.sh", packageKitWrapper)
        packageKitWrapper.setReadable(true, false)
        packageKitWrapper.setExecutable(true, false)
        val packageKitService = File(
            paths.rootfsDir,
            "usr/local/share/dbus-1/system-services/org.freedesktop.PackageKit.service",
        )
        copyAsset("desktop/gnome/org.freedesktop.PackageKit.service", packageKitService)
        packageKitService.setReadable(true, false)

        // /etc/mtab：libgtop 的 mountlist 就是读它（Ubuntu 正常系统里它是
        // -> ../proc/self/mounts 的符号链接）。这个 rootfs 里没有这一个链接，
        // 于是 gnome-system-monitor 的「文件系统」页永远是空的
        // （glibtop: Could not open /etc/mtab: 没有那个文件或目录）。
        // 指向 /proc/self/mounts，和正常 Ubuntu 一致；内容来自 Husk 的合成挂载表。
        val mtab = File(paths.rootfsDir, "etc/mtab")
        if (!java.nio.file.Files.isSymbolicLink(mtab.toPath()) && !mtab.exists()) {
            runCatching {
                Os.symlink("../proc/self/mounts", mtab.path)
            }.onFailure {
                appendLog("WARN mtab symlink failed: ${it.message}")
            }
        }

        ensureAppImageHandler()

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

    }

    /**
     * B9: AppImage 在 app 域里没有 /dev/fuse，双击/打开必须走解包执行。
     * 这里安装一个通用的 MIME handler（不针对任何单个 AppImage），并在
     * 系统级 mimeapps.list 登记默认值；用户自己的 ~/.config/mimeapps.list
     * 优先级更高，绝不覆盖用户已经选过的关联。
     */
    private fun ensureAppImageHandler() {
        val wrapper = File(paths.rootfsDir, "usr/local/bin/linuxhub-appimage")
        copyAsset("desktop/gnome/linuxhub-appimage.sh", wrapper)
        wrapper.setReadable(true, false)
        wrapper.setExecutable(true, false)
        val desktopFile = File(
            paths.rootfsDir,
            "usr/share/applications/linuxhub-appimage.desktop",
        )
        copyAsset("desktop/gnome/linuxhub-appimage.desktop", desktopFile)
        desktopFile.setReadable(true, false)
        val mimeapps = File(paths.rootfsDir, "etc/xdg/mimeapps.list")
        val wanted = listOf(
            "application/vnd.appimage" to "linuxhub-appimage.desktop",
            "application/x-iso9660-appimage" to "linuxhub-appimage.desktop",
        )
        val current = runCatching { if (mimeapps.isFile) mimeapps.readText() else "" }
            .getOrDefault("")
        val lines = current.lineSequence().toMutableList()
        var changed = false
        for ((mime, handler) in wanted) {
            val exists = lines.any { it.trim().startsWith("$mime=") }
            if (!exists) {
                if (lines.none { it.trim() == "[Default Applications]" }) {
                    if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
                    lines.add("[Default Applications]")
                }
                var insertAt = lines.indexOfFirst { it.trim() == "[Default Applications]" } + 1
                while (insertAt < lines.size && lines[insertAt].isNotBlank() &&
                    !lines[insertAt].trim().startsWith("[")
                ) {
                    insertAt += 1
                }
                lines.add(insertAt, "$mime=$handler")
                changed = true
            }
        }
        if (changed) {
            mimeapps.parentFile?.mkdirs()
            mimeapps.writeText(lines.joinToString("\n", postfix = "\n"))
            mimeapps.setReadable(true, false)
        }
        val marker = File(paths.baseDir, ".doro-appimage-db-updated")
        if (!marker.isFile) {
            runCatching {
                runAsRoot(
                    "if [ -x /usr/bin/update-desktop-database ]; then " +
                        "/usr/bin/update-desktop-database /usr/share/applications >/dev/null 2>&1 || true; fi; " +
                        "if [ -x /usr/bin/update-mime-database ]; then " +
                        "/usr/bin/update-mime-database /usr/share/mime >/dev/null 2>&1 || true; fi",
                    "update-appimage-mime",
                    timeoutMs = 30_000L,
                    idleTimeoutMs = 10_000L,
                )
                marker.writeText("done\n")
            }.onFailure {
                appendLog("WARN appimage mime database update failed: ${it.message}")
            }
        }
    }

    /**
     * Keeps the persisted profile in sync with the actual shared GPU result.
     * Older builds stored the legacy AUTO fallback as SOFTWARE; that stale
     * value must not keep the UI saying "software" after hardware was selected.
     */
    private fun syncGpuProfile(
        config: ContainerConfig,
        resolvedMode: GpuRenderMode,
        enabled: Boolean,
    ) {
        if (!enabled) return
        val resolvedProfile = resolvedMode.toProfile()
        if (config.gpuProfile == resolvedProfile) return
        runCatching {
            saveConfig(config.copy(gpuProfile = resolvedProfile))
            appendLog("GPU PROFILE synced ${config.gpuProfile.id} -> ${resolvedProfile.id} mode=${resolvedMode.id}")
        }.onFailure { appendLog("WARN GPU profile sync failed: ${it.message}") }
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
        val requestedMode = when {
            !enabled -> GpuRenderMode.SOFTWARE
            // AUTO is resolved on every shared write. A persisted SOFTWARE value
            // is the legacy AUTO fallback from older builds; the explicit software
            // switch is `enabled = false`, not a stored GPU profile.
            requestedProfile == GpuProfile.AUTO || requestedProfile == GpuProfile.SOFTWARE ->
                detection.mode
            else -> DeviceGpuProbe.resolve(requestedProfile, detection.mode)
        }
        var resolvedMode = requestedMode
        if (requestedMode == GpuRenderMode.VIRGL) {
            resolvedMode = runCatching {
                virglServer.start()
                appendLog("VIRGL server ready socket=${virglServer.socket.path}")
                requestedMode
            }.getOrElse { failure ->
                appendLog("ERROR VirGL unavailable: ${failure.message}; refusing SOFTWARE fallback")
                throw IllegalStateException("VirGL 硬件渲染不可用：${failure.message}", failure)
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
        // Keep terminal launch to a shell only. APK asset updates, installer
        // checks and runtime verification run in the background startup
        // maintenance path instead of blocking the first terminal frame.
        ensureGuestTmp()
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
        if (paths.rootfsDir.isDirectory) ensureNetworkConfig()
        val user = runCatching { loadConfig()?.username }.getOrNull() ?: "husk"
        return husk.bootstrapEnvironment() + mapOf(
            "TERM" to "xterm-256color",
            "XDG_RUNTIME_DIR" to "/tmp/runtime-$user",
            "TMPDIR" to guestTmp,
        ) + HuskNetworkConfig.proxyEnvironment(context)
    }

    fun sessionWorkingDirectory(): String = paths.rootfsDir.path

    private fun ensureNetworkConfig() {
        if (!paths.rootfsDir.isDirectory) return
        ensureGuestTmp()
        HuskNetworkConfig.refresh(context)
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
     * 旧容器可能没有「软件」应用。新镜像已把 gnome-software 及依赖直接烘焙进去；
     * 对升级上来的旧容器，这里用 APK 自带的离线 .deb 闭包补齐，不依赖网络。
     * 可执行文件已存在时直接返回，避免重复 dpkg 扫描拖慢每次启动。
     */
    private fun ensureGnomeSoftwarePackage() {
        if (!paths.rootfsReadyMarker.isFile) return
        val target = File(paths.rootfsDir, "usr/bin/gnome-software")
        if (target.isFile) return
        synchronized(gnomeSoftwareLock) {
            if (target.isFile) return
            val debs = File(paths.rootfsDir, "tmp/husk-gnome-software-debs")
            try {
                verifyAsset(GNOME_SOFTWARE_DEBS_ASSET, GNOME_SOFTWARE_DEBS_SHA256)
                debs.deleteRecursively()
                check(debs.mkdirs()) { "无法创建 gnome-software 离线包目录" }
                context.assets.open(GNOME_SOFTWARE_DEBS_ASSET).use { input ->
                    TarGzExtractor.extract(input, debs, GNOME_SOFTWARE_DEBS_ASSET_SIZE)
                }
                runAsRoot(
                    // 已安装的发行版包（例如 libssl3t64）不随离线包降级；
                    // 其余 42 个包是一次完整闭包，dpkg 配好后再重编 schema 并验证。
                    "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
                        "dpkg --force-confdef --force-confold -i /tmp/husk-gnome-software-debs/*.deb " +
                        ">/tmp/linuxhub-gnome-software.dpkg.log 2>&1 || true; " +
                        "dpkg --configure -a >>/tmp/linuxhub-gnome-software.dpkg.log 2>&1 || true; " +
                        "test -x /usr/bin/gnome-software && " +
                        "dpkg-query -W -f='${'$'}{Status}' gnome-software 2>/dev/null | " +
                        "grep -q 'install ok installed' && " +
                        "glib-compile-schemas /usr/share/glib-2.0/schemas " +
                        ">/tmp/linuxhub-gnome-software.schemas.log 2>&1 && " +
                        "gsettings list-schemas | grep -qx org.gnome.software",
                    "gnome-software-package",
                    timeoutMs = OFFLINE_INSTALL_TIMEOUT_MS,
                    idleTimeoutMs = OFFLINE_INSTALL_IDLE_TIMEOUT_MS,
                )
                appendLog("gnome-software: installed from bundled offline debs")
                val schemaMarker = File(paths.rootfsDir, "var/lib/doro/glib-schema-cache.version")
                schemaMarker.parentFile?.mkdirs()
                schemaMarker.writeText("$GLIB_SCHEMA_CACHE_VERSION\n")
                // 新装的 gnome-software 带私有库目录 /usr/lib/aarch64-linux-gnu/gnome-software；
                // 立刻重扫 RUNPATH 索引，别等下一次启动。
                ensureHuskLibraryPath(force = true)
            } catch (e: Exception) {
                appendLog("WARN gnome-software offline install: ${e.message}")
            } finally {
                debs.deleteRecursively()
            }
        }
    }

    /**
     * Install/repair the bundled Dropbear runtime for containers created before
     * SSH was added to the shipping image. The same files are also present in
     * the full rootfs image and the container-assets delta; this small APK
     * fallback keeps overwrite installs safe when the delta is already current.
     */
    fun ensureSshServerRuntime() {
        if (!paths.rootfsReadyMarker.isFile) return
        val root = paths.rootfsDir
        val dropbear = File(root, "usr/sbin/dropbear")
        val script = File(root, "usr/local/bin/linuxhub-sshd")
        val libTomCrypt = File(root, "usr/lib/aarch64-linux-gnu/libtomcrypt.so.1")
        val libTomMath = File(root, "usr/lib/aarch64-linux-gnu/libtommath.so.1")
        val sftp = File(root, "usr/lib/sftp-server")
        val marker = File(root, SSH_SERVER_RUNTIME_MARKER)
        fun healthy(): Boolean =
            runCatching { marker.readText().trim() == SSH_SERVER_RUNTIME_VERSION }.getOrDefault(false) &&
                dropbear.isFile && script.isFile && libTomCrypt.isFile && libTomMath.isFile && sftp.isFile &&
                runCatching { sha256File(dropbear) == SSH_DROPBEAR_SHA256 }.getOrDefault(false)
        if (healthy()) {
            ensureSshServerRuntimeModes()
            return
        }
        synchronized(sshServerLock) {
            if (healthy()) {
                ensureSshServerRuntimeModes()
                return
            }
            verifyAsset(SSH_SERVER_RUNTIME_ASSET, SSH_SERVER_RUNTIME_SHA256)
            context.assets.open(SSH_SERVER_RUNTIME_ASSET).use { input ->
                TarGzExtractor.extract(
                    input,
                    root,
                    totalBytes = SSH_SERVER_RUNTIME_ASSET_SIZE,
                )
            }
            ensureSshServerRuntimeModes()
            marker.parentFile?.mkdirs()
            marker.writeText(SSH_SERVER_RUNTIME_VERSION + "\n")
            appendLog("SSH_SERVER_RUNTIME installed version=$SSH_SERVER_RUNTIME_VERSION")
        }
    }

    private fun ensureSshServerRuntimeModes() {
        val root = paths.rootfsDir
        listOf(
            "usr/sbin/dropbear",
            "usr/bin/dropbearkey",
            "usr/bin/dbclient",
            "usr/bin/dropbearconvert",
            "usr/lib/sftp-server",
            "usr/lib/openssh/sftp-server",
            "usr/local/bin/linuxhub-sshd",
        ).forEach { rel ->
            val file = File(root, rel)
            if (file.isFile) runCatching { Os.chmod(file.path, 493) } // 0755
        }
        listOf(
            "usr/lib/aarch64-linux-gnu/libtomcrypt.so.1.0.1",
            "usr/lib/aarch64-linux-gnu/libtomcrypt.so.1",
            "usr/lib/aarch64-linux-gnu/libtommath.so.1.2.1",
            "usr/lib/aarch64-linux-gnu/libtommath.so.1",
        ).forEach { rel ->
            val file = File(root, rel)
            if (file.isFile) runCatching { Os.chmod(file.path, 420) } // 0644
        }
    }

    /**
     * Prepare the active container user's ~/.ssh directory and host key, then
     * return the data shown in the Labs page. Dropbear runs as this user (not
     * fake root); root login and password authentication are disabled.
     */
    fun prepareSshServer(): SshServerRuntimeInfo {
        val config = loadConfig() ?: error("容器尚未初始化")
        val username = config.username.trim()
        check(username.isNotEmpty() && username != "root") { "当前容器用户不支持 SSH 登录" }
        ensureSshServerRuntime()
        val home = File(paths.rootfsDir, "home/$username")
        check(home.isDirectory) { "容器用户家目录不存在：$username" }
        val sshDir = File(home, ".ssh")
        check(sshDir.isDirectory || sshDir.mkdirs()) { "无法创建 ~/.ssh 目录" }
        runCatching { Os.chmod(sshDir.path, 448) } // 0700
        val authorized = File(sshDir, "authorized_keys")
        if (!authorized.exists()) {
            check(authorized.createNewFile()) { "无法创建 ~/.ssh/authorized_keys" }
        }
        runCatching { Os.chmod(authorized.path, 384) } // 0600
        val output = runAsGuestUser(
            username,
            "ssh-prepare",
            "/usr/local/bin/linuxhub-sshd",
            "prepare",
        )
        val fields = output.lineSequence()
            .mapNotNull { line ->
                val index = line.indexOf('=')
                if (index <= 0) null else line.substring(0, index) to line.substring(index + 1)
            }
            .toMap()
        val fingerprint = fields["FINGERPRINT"]?.trim().orEmpty()
        check(fingerprint.startsWith("SHA256:")) {
            "无法读取 SSH 主机密钥指纹：${output.takeLast(512)}"
        }
        val hostKey = File(sshDir, "dropbear_ed25519_host_key")
        check(hostKey.isFile) { "SSH 主机密钥未生成" }
        runCatching { Os.chmod(hostKey.path, 384) } // 0600
        return SshServerRuntimeInfo(
            username = username,
            port = LINUXHUB_SSH_PORT,
            fingerprint = fingerprint,
            authorizedKeys = fields["AUTHORIZED_KEYS"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            hostKeyPath = "/home/$username/.ssh/dropbear_ed25519_host_key",
        )
    }

    /** Start Dropbear in the foreground; the foreground service owns this Process. */
    fun startSshServerProcess(): Process {
        val config = loadConfig() ?: error("容器尚未初始化")
        val username = config.username.trim()
        check(username.isNotEmpty() && username != "root") { "当前容器用户不支持 SSH 登录" }
        ensureSshServerRuntime()
        val builder = sessionProcess(username, "/usr/local/bin/linuxhub-sshd", "serve")
        builder.redirectErrorStream(true)
        return builder.start()
    }

    fun cleanupSshServerPidFile() {
        val username = runCatching { loadConfig()?.username }.getOrNull()?.trim().orEmpty()
        if (username.isNotEmpty()) {
            runCatching {
                File(paths.rootfsDir, "home/$username/.ssh/linuxhub-sshd.pid").delete()
            }
        }
    }

    private fun runAsGuestUser(
        user: String,
        operation: String,
        vararg command: String,
        timeoutMs: Long = 30_000L,
    ): String {
        appendLog("COMMAND $operation user=$user")
        val builder = sessionProcess(user, *command).redirectErrorStream(true)
        val process = builder.start()
        val output = StringBuilder()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        synchronized(output) { output.appendLine(line) }
                    }
                }
            }
        }, "linuxhub-$operation-output").apply {
            isDaemon = true
            start()
        }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
            reader.join(1000)
            error("$operation 超时")
        }
        reader.join(2000)
        val code = process.exitValue()
        val text = synchronized(output) { output.toString() }
        check(code == 0) { "$operation 失败（exit=$code）：${text.takeLast(512)}" }
        return text
    }

    /**
     * 只编译当前容器里真实存在的 schema 集，不把某一台机器的
     * gschemas.compiled 当通用资产覆盖（那样会漏掉用户后来装的包）。
     * 版本戳保证每个 APK 更新周期只重编一次；Gnome Software 安装后也走这里复核。
     */
    private fun ensureGlibSchemaCache() {
        if (!paths.rootfsReadyMarker.isFile) return
        val marker = File(paths.rootfsDir, "var/lib/doro/glib-schema-cache.version")
        val compiled = File(paths.rootfsDir, "usr/share/glib-2.0/schemas/gschemas.compiled")
        if (compiled.isFile && marker.isFile && marker.readText().trim() == GLIB_SCHEMA_CACHE_VERSION) return
        synchronized(glibSchemaLock) {
            if (compiled.isFile && marker.isFile && marker.readText().trim() == GLIB_SCHEMA_CACHE_VERSION) return
            runCatching {
                runAsRoot(
                    "glib-compile-schemas /usr/share/glib-2.0/schemas " +
                        ">/tmp/linuxhub-glib-schemas.log 2>&1 && " +
                        "if [ -x /usr/bin/gnome-software ]; then " +
                        "gsettings list-schemas | grep -qx org.gnome.software; fi",
                    "glib-schema-cache",
                    timeoutMs = 120_000L,
                    idleTimeoutMs = 60_000L,
                )
                marker.parentFile?.mkdirs()
                marker.writeText("$GLIB_SCHEMA_CACHE_VERSION\n")
                appendLog("GLIB_SCHEMA cache rebuilt")
            }.onFailure { appendLog("WARN glib schema cache: ${it.message}") }
        }
    }

    /**
     * 第三方 .deb 的旧发行版 / Deepin 包名兼容垫片。
     *
     * 星火商店里的包按 Deepin 或旧 Ubuntu 打包，声明了一些 Ubuntu 24.04 已改名或
     * 不存在的依赖名（例如 Deepin 的 `libqt5qml-graphicaleffects`、旧 Qt 的
     * `qtbase-abi-5-15-8`、旧包名 `libsane` / `libturbojpeg0`）。apt 会把它们当成
     * 不可满足的依赖并拒绝安装。
     *
     * 这里随 APK 带一个 dpkg 虚拟包 linuxhub-compat-deepin：只 Provides 这些名字，
     * 并 Depends 真正提供同一 ABI/功能的 Ubuntu 24.04 包。它不按应用写特判，也不改
     * 星火仓库或第三方 .deb；真正缺失的共享库 / Deepin 守护进程不做假映射。
     * 安装需要联网拉依赖；离线或镜像源暂时不通时不拦住启动，下次启动再试。
     */
    private fun ensureDeepinCompatPackage() {
        if (!paths.rootfsReadyMarker.isFile) return
        val marker = File(paths.rootfsDir, "var/lib/doro/deepin-compat.version")
        if (marker.isFile && marker.readText().trim() == DEEPIN_COMPAT_MARKER_VERSION) return
        synchronized(deepinCompatLock) {
            if (marker.isFile && marker.readText().trim() == DEEPIN_COMPAT_MARKER_VERSION) return
            verifyAsset(DEEPIN_COMPAT_ASSET, HuskRuntime.COMPAT_DEEPIN_DEB_SHA256)
            val packageFile = File(paths.rootfsDir, "tmp/$DEEPIN_COMPAT_FILE")
            packageFile.parentFile?.mkdirs()
            copyAsset(DEEPIN_COMPAT_ASSET, packageFile)
            try {
                val queryStatus =
                    "dpkg-query -W -f='${'$'}{Status} ${'$'}{Version}' " +
                        "${HuskRuntime.COMPAT_DEEPIN_PACKAGE} 2>/dev/null"
                val wantStatus =
                    "grep -qx 'install ok installed $DEEPIN_COMPAT_PACKAGE_VERSION'"
                runAsRoot(
                    // apt-get 可能因容器里原本就存在的半配置包（如 snapd）在成功
                    // 装好目标包后仍返回非零；所以不把 apt 的退出码当唯一判据，
                    // 最终以 dpkg 状态为准，并在日志里留下 apt 输出便于排查。
                    "if ! $queryStatus | $wantStatus; then " +
                        "DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends " +
                        "/tmp/$DEEPIN_COMPAT_FILE >/tmp/linuxhub-compat-deepin.apt.log 2>&1 || true; " +
                        "fi; " +
                        "$queryStatus | $wantStatus",
                    "compat-deb-package",
                    timeoutMs = COMMAND_TIMEOUT_MS,
                    idleTimeoutMs = COMMAND_IDLE_TIMEOUT_MS,
                )
                marker.parentFile?.mkdirs()
                marker.writeText("$DEEPIN_COMPAT_MARKER_VERSION\n")
                appendLog("compat-deb: linuxhub-compat-deepin $DEEPIN_COMPAT_PACKAGE_VERSION installed")
            } catch (e: Exception) {
                // 离线或镜像源暂时不通：不拦住桌面启动，下次启动再试。
                appendLog("compat-deb: not installed yet (${e.message})")
            } finally {
                packageFile.delete()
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

    private fun ensureAptSources() {
        val aptDir = File(paths.rootfsDir, "etc/apt").apply { mkdirs() }
        val sources = File(aptDir, "sources.list")
        val expected = UbuntuAptSources.sourcesList()
        if (!sources.isFile || sources.readText() != expected) {
            sources.writeText(expected)
            sources.setReadable(true, false)
        }
        File(aptDir, "sources.list.d/ubuntu.sources").delete()
        val prefsDir = File(aptDir, "preferences.d").apply { mkdirs() }
        val snapPrefs = File(prefsDir, "linuxhub-no-snap.pref")
        val expectedSnapPrefs = UbuntuAptSources.snapBlockPreferences()
        if (!snapPrefs.isFile || snapPrefs.readText() != expectedSnapPrefs) {
            snapPrefs.writeText(expectedSnapPrefs)
            snapPrefs.setReadable(true, false)
        }
        val compatPins = File(prefsDir, "90-linuxhub-compat-pins")
        val expectedCompatPins = UbuntuAptSources.compatShimPins()
        if (!compatPins.isFile || compatPins.readText() != expectedCompatPins) {
            compatPins.writeText(expectedCompatPins)
            compatPins.setReadable(true, false)
        }
    }

    /**
     * 把被兼容壳接管的发行版包设为 hold：既有防重装兜底，也让 dpkg 状态与
     * 新镜像一致。幂等；只在每次 APK 更新后的首次维护里跑一次。
     */
    private fun ensureCompatPackageHolds() {
        runCatching {
            runAsRoot(
                "apt-mark hold pkexec systemd coreutils >/tmp/linuxhub-compat-holds.log 2>&1 || true; " +
                    "dpkg-query -W -f='${'$'}{Package} ${'$'}{Status}\n' pkexec systemd coreutils 2>/dev/null",
                "compat-holds",
                timeoutMs = 30_000L,
                idleTimeoutMs = 15_000L,
            )
        }.onFailure { appendLog("WARN compat holds: ${it.message}") }
    }

    /**
     * The shipping image and container-assets delta carry the full arm64
     * Packages indices, so this is a no-op in the normal path. If an old or
     * manually damaged container has no lists, refresh them once online rather
     * than leaving `apt-cache policy` with "Unable to locate package".
     */
    private fun ensureAptPackageLists() {
        val listsDir = File(paths.rootfsDir, "var/lib/apt/lists")
        val missing = UbuntuAptSources.expectedListFiles().filterNot { File(listsDir, it).isFile }
        if (missing.isEmpty()) return
        appendLog("APT_LISTS missing=${missing.size} first=${missing.first()}")
        runCatching {
            runAsRoot(
                "export DEBIAN_FRONTEND=noninteractive; " +
                    "apt-get -o Acquire::Retries=2 -o Acquire::http::Timeout=15 " +
                    "-o Acquire::https::Timeout=15 update",
                "apt-lists-refresh",
                timeoutMs = 90_000L,
                idleTimeoutMs = 30_000L,
            )
        }.onFailure {
            appendLog("WARN apt lists refresh failed: ${it.message}")
        }
    }

    /**
     * AppStream（「软件」/ gnome-software 的数据后端）的原生缓存刷新。
     *
     * 这里不硬塞任何图标或元数据，全部走 Ubuntu 自带的原生链路：
     *   1. `/etc/apt/apt.conf.d/50appstream` 定义 DEP-11 图标下载目标；
     *      `apt-config-icons`（已装）启用 48x48 / 64x64，
     *      `apt-config-icons-hidpi` 启用 64x64@2，`apt-config-icons-large` 启用 128x128；
     *   2. `apt-get update` 把这些 `*_dep11_icons-*.tar.gz` 下到 /var/lib/apt/lists/；
     *   3. root 身份运行 `appstreamcli refresh --source=os`，AppStream 自己把 DEP-11
     *      软链进 /var/lib/swcatalog/yaml，并把图标解到
     *      /var/lib/swcatalog/icons/<origin>/<size>/。
     *
     * 第 3 步只有 root 才会做（libappstream 的 as_pool_scan_apt 仅在 euid==0 时执行），
     * 容器里此前没人跑过，所以「软件」只剩已装应用、没有任何分类和未安装应用的图标。
     * GNOME Software 46 的概览/推荐卡片和详情页会按 128px 要图标（找不到 >=128 的
     * 图标就直接不显示），所以光有 48/64 还不够，必须把 hidpi / large 两个原生配置包
     * 装上，让 apt 把 64x64@2 与 128x128 的图标包也下下来。
     *
     * appstreamcli 自己会比较 APT 缓存时间与缓存年龄，没变化时是空操作；需要时它
     * 还会整目录重建 icons/（该目录完全归 AppStream 管，外部不该往里写文件）。
     */
    private fun ensureAppStreamCatalog() {
        val listsDir = File(paths.rootfsDir, "var/lib/apt/lists")
        if (!listsDir.isDirectory) return
        runCatching {
            runAsRoot(
                "if ! dpkg-query -W -f='${'$'}{Status}' apt-config-icons-hidpi 2>/dev/null | grep -q 'install ok installed' || " +
                    "! dpkg-query -W -f='${'$'}{Status}' apt-config-icons-large 2>/dev/null | grep -q 'install ok installed'; then " +
                    "DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends " +
                    "apt-config-icons-hidpi apt-config-icons-large || echo APT_ICON_PKGS_FAILED; fi; " +
                    "if ! ls /var/lib/apt/lists/*_dep11_icons-128x128.tar.gz >/dev/null 2>&1 || " +
                    "! ls /var/lib/apt/lists/*_dep11_icons-64x64@2.tar.gz >/dev/null 2>&1; then " +
                    "DEBIAN_FRONTEND=noninteractive apt-get -o Acquire::Retries=2 " +
                    "-o Acquire::http::Timeout=15 -o Acquire::https::Timeout=15 update || echo APT_UPDATE_FAILED; fi; " +
                    "appstreamcli refresh --source=os",
                "appstream-refresh",
                timeoutMs = 240_000L,
                idleTimeoutMs = 45_000L,
            )
            val yamlDir = File(paths.rootfsDir, "var/lib/swcatalog/yaml")
            val iconsDir = File(paths.rootfsDir, "var/lib/swcatalog/icons")
            val yamlCount = yamlDir.listFiles()?.count { it.name.endsWith(".yml.gz") } ?: 0
            val originCount = iconsDir.listFiles()?.count { it.isDirectory } ?: 0
            val iconCount = if (iconsDir.isDirectory) iconsDir.walkTopDown().count { it.isFile } else 0
            appendLog("APPSTREAM_CATALOG refreshed yaml=$yamlCount iconOrigins=$originCount iconFiles=$iconCount")
        }.onFailure { appendLog("WARN appstream catalog: ${it.message}") }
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
        verifyAsset(DESKTOP_WALLPAPER_ASSET, DESKTOP_WALLPAPER_SHA256)
        // GNOME's picture-uri points at warty-final-ubuntu.png. Keep that
        // single default file; legacy non-GNOME wallpaper copies are removed
        // by LegacyDesktopCleanup instead of being maintained here.
        val target = File(backgrounds, "warty-final-ubuntu.png")
        val previous = DESKTOP_WALLPAPER_PREVIOUS_SHA256
        val missing = !target.isFile || target.length() == 0L
        val stillOurs = !missing && fileSha256(target) == previous
        if (missing || stillOurs) copyAsset(DESKTOP_WALLPAPER_ASSET, target)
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
        GnomeDesktopAssets.executableAssets.forEach { profileAsset ->
            copyProfileAsset(
                profileAsset,
                File(paths.rootfsDir, "usr/local/bin/${profileAsset.destination}"),
            )
        }
    }

    private fun cleanupDeprecatedSystemProfileAssets() {
        // The old per-launcher APT hook rewrote every Exec line. It is retired;
        // GNOME applications inherit GPU state from the session environment.
        File(paths.rootfsDir, "etc/apt/apt.conf.d/99linuxhub-launcher-refresh").delete()
    }

    private fun copyProfileAsset(profileAsset: GnomeDesktopAssets.ProfileAsset, target: File) {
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
                        val desktop = DesktopEntrySupport.patchDesktop(original)
                        if (desktop != original) {
                            source.writeText(desktop)
                            launchersChanged = true
                        }
                    }
            }
        val desktopCache = File(applications, "mimeinfo.cache")
        if (launchersChanged || !desktopCache.isFile) {
            // Optional cache maintenance must never abort GNOME startup.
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

    private fun installDesktopBridges() {
        LegacyDesktopCleanup.removeRuntimeArtifacts(paths.rootfsDir)
        val bin = File(paths.rootfsDir, "usr/local/bin").apply { mkdirs() }
        // Older containers may still contain wechat.desktop entries rewritten
        // to doro-wechat. Keep this tiny compatibility bridge so those entries
        // resolve to the package's real executable; new launchers are untouched.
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


    private val guestAudioBridges = java.util.concurrent.ConcurrentHashMap<String, ContainerAudioBridge>()
    private val guestAudioInputBridges = java.util.concurrent.ConcurrentHashMap<String, ContainerAudioInputBridge>()

    /** 每个独立应用会话自己的音频 FIFO，避免多个应用抢同一条 PCM 管道。 */
    private fun guestAudioBridge(runtimeDir: String): ContainerAudioBridge {
        val key = runtimeDir.ifBlank { "/tmp/runtime-${loadConfig()?.username ?: "user"}" }
        return guestAudioBridges.computeIfAbsent(key) {
            val dir = File(paths.rootfsDir, key.removePrefix("/"))
            val pipe = File(dir, "pulse-output.pcm")
            val log = File(dir, "doro-audio-bridge.log")
            ContainerAudioBridge(pipe, log)
        }
    }

    /** 独立应用会话的麦克风 FIFO（与 `pulseaudio.pa` 的 module-pipe-source 配对）。 */
    private fun guestAudioInputBridge(runtimeDir: String): ContainerAudioInputBridge {
        val key = runtimeDir.ifBlank { "/tmp/runtime-${loadConfig()?.username ?: "user"}" }
        return guestAudioInputBridges.computeIfAbsent(key) {
            val dir = File(paths.rootfsDir, key.removePrefix("/"))
            val pipe = File(dir, "pulse-input.pcm")
            val log = File(dir, "doro-audio-input-bridge.log")
            ContainerAudioInputBridge(pipe, log)
        }
    }

    internal fun stopGuestAudio(runtimeDir: String) {
        val key = runtimeDir.ifBlank { "/tmp/runtime-${loadConfig()?.username ?: "user"}" }
        guestAudioBridges.remove(key)?.let { runCatching { it.close() } }
        guestAudioInputBridges.remove(key)?.let { runCatching { it.close() } }
    }

    fun stopDesktopServices() {
        // 只关闭完整桌面自己的服务；独立应用会话各自有隔离的音频桥。
        SystemControlBridge.stop()
        audioBridge.close()
        audioInputBridge.close()
        virglServer.close()
    }

    fun stopDesktopSession() {
        val config = loadConfig() ?: return
        killStaleDesktopProcesses()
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

    internal fun killStaleGuestProcesses(onlySessionId: String? = null) {
        val loader = husk.loader.absolutePath
        if (loader.isEmpty()) return
        val self = android.os.Process.myPid()
        var killed = 0
        // 独立会话里 `env -i` 会清掉环境，所以外层 sh 的 marker 只留在 cmdline；
        // 子进程则继承 environ。两处都要认，否则 watchdog 的 sleep 和带标记的
        // dash 永远清不掉（ps 里一直挂着 sleep 0.5 就是这个原因）。
        fun scanAndKill(): Int {
            var count = 0
            runCatching {
                File("/proc").listFiles()?.forEach { dir ->
                    val pid = dir.name.toIntOrNull() ?: return@forEach
                    if (pid == self) return@forEach
                    val cmdline = runCatching {
                        File(dir, "cmdline").readBytes().toString(Charsets.ISO_8859_1)
                    }.getOrNull() ?: return@forEach
                    // 只碰本安装 husk loader 起的进程，不误伤其他安装或原生进程。
                    if (!cmdline.contains(loader)) return@forEach
                    val tokens = cmdline.split('\u0000')
                    val a0 = tokens.indexOfFirst { it == "--argv0" }
                    val prog = if (a0 >= 0 && a0 + 1 < tokens.size) {
                        tokens[a0 + 1]
                    } else {
                        tokens.firstOrNull().orEmpty()
                    }
                    val name = prog.trim().substringAfterLast('/')
                    val environ = runCatching {
                        File(dir, "environ").readBytes().toString(Charsets.ISO_8859_1)
                    }.getOrNull().orEmpty()
                    val envMarker = environ.split('\u0000')
                        .firstOrNull { it.startsWith("LH_GUEST_SESSION_MARKER=linuxhub-guest-session-") }
                    val cmdMarker = tokens.any {
                        it.contains("LH_GUEST_SESSION_MARKER=linuxhub-guest-session-")
                    }
                    // 按会话 id 精确清理时，只杀这个会话自己的进程；其它独立应用
                    // 会话或完整桌面的进程不能连带杀掉。
                    if (onlySessionId != null) {
                        val markerValue = envMarker?.substringAfter("=")
                            ?: tokens.firstOrNull { it.contains("LH_GUEST_SESSION_MARKER=") }
                                ?.substringAfter("LH_GUEST_SESSION_MARKER=")
                        // The guest marker is
                        // `linuxhub-guest-session-<user>-<sessionKey>`.
                        // Match the complete `-<sessionKey>` suffix so
                        // `guest-1` can never match `guest-10`, and never
                        // match the unsuffixed full-desktop marker.
                        val expectedSuffix = "-$onlySessionId"
                        if (markerValue == null || !markerValue.endsWith(expectedSuffix)) return@forEach
                    }
                    val isSessionProc = envMarker != null || cmdMarker ||
                        SESSION_PROC_NAMES.contains(name) ||
                        name.startsWith("gsd-") ||
                        name.startsWith("xdg-desktop-portal")
                    if (!isSessionProc) return@forEach
                    if (runCatching { android.os.Process.sendSignal(pid, 9) }.isSuccess) count++
                }
            }
            return count
        }
        // 杀一轮后可能有子进程被重新 fork，最多扫三轮直到干净。
        repeat(3) {
            val n = scanAndKill()
            killed += n
            if (n == 0) return@repeat
            runCatching { Thread.sleep(120) }
        }
        if (killed > 0) {
            appendLog("DESKTOP_STAGE 清理上一轮残留 guest 进程 $killed 个")
            runCatching { Thread.sleep(150) }
        }
    }

    /** 只清理完整桌面自己的残留；绝不碰带 guest 会话后缀的独立应用进程。 */
    internal fun killStaleDesktopProcesses() {
        val loader = husk.loader.absolutePath
        if (loader.isEmpty()) return
        val self = android.os.Process.myPid()
        var killed = 0
        repeat(3) {
            var count = 0
            runCatching {
                File("/proc").listFiles()?.forEach { dir ->
                    val pid = dir.name.toIntOrNull() ?: return@forEach
                    if (pid == self) return@forEach
                    val cmdline = runCatching {
                        File(dir, "cmdline").readBytes().toString(Charsets.ISO_8859_1)
                    }.getOrNull() ?: return@forEach
                    if (!cmdline.contains(loader)) return@forEach
                    val tokens = cmdline.split('\u0000')
                    val a0 = tokens.indexOfFirst { it == "--argv0" }
                    val prog = if (a0 >= 0 && a0 + 1 < tokens.size) tokens[a0 + 1]
                    else tokens.firstOrNull().orEmpty()
                    val name = prog.trim().substringAfterLast('/')
                    val environ = runCatching {
                        File(dir, "environ").readBytes().toString(Charsets.ISO_8859_1)
                    }.getOrNull().orEmpty()
                    val marker = environ.split('\u0000')
                        .firstOrNull { it.startsWith("LH_GUEST_SESSION_MARKER=linuxhub-guest-session-") }
                    // 完整桌面 marker 不带额外 session 后缀；带后缀的是独立应用会话。
                    if (marker != null) {
                        val value = marker.substringAfter("=")
                        val suffix = value.removePrefix("linuxhub-guest-session-")
                        if (suffix.contains('-')) return@forEach
                    }
                    val isDesktopProc = marker != null || SESSION_PROC_NAMES.contains(name) ||
                        name.startsWith("gsd-") || name.startsWith("xdg-desktop-portal")
                    if (!isDesktopProc) return@forEach
                    if (runCatching { android.os.Process.sendSignal(pid, 9) }.isSuccess) count++
                }
            }
            killed += count
            if (count == 0) return@repeat
            runCatching { Thread.sleep(120) }
        }
        if (killed > 0) appendLog("DESKTOP_STAGE 清理完整桌面残留进程 $killed 个")
    }

    fun startDesktop(
        display: String,
        gpuAcceleration: Boolean = true,
    ): Process {
        appendLog("DESKTOP_STAGE begin backend=wd display=$display gpu=$gpuAcceleration")
        killStaleDesktopProcesses()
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
        LegacyDesktopCleanup.removeLegacyGpuWrappers(paths.rootfsDir)
        val gpuCapability = prepareGpuRuntime(config.gpuProfile, gpuAcceleration)
        syncGpuProfile(config, gpuCapability, gpuAcceleration)
        appendLog("GPU_CAPABILITY ${gpuCapability.id}")
        appendLog("GPU_RENDER_MODE ${gpuCapability.id}")
        ensureDebPackageInstaller(config.username)
        ensureUserDirectories(config.username)
        // The vendor overlay does not run dpkg postinst scripts. Reconcile
        // LinuxHub-owned launchers after every update so GNOME applications
        // keep the command shipped by their Debian package.
        installDesktopBridges()
        patchApplicationLaunchers(File(paths.rootfsDir, "home/${config.username}"))
        ensureGnomeSessionAssets(config.username)
        runCatching { SystemControlBridge.start(context, paths.systemControlDir) }
            .onFailure { appendLog("WARN system control bridge unavailable: ${it.message}") }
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
        runCatching { audioInputBridge.start() }
            .onFailure { appendLog("WARN mic bridge unavailable: ${it.message}") }

        // 会话脚本在 `set -e` 下运行，任何一条铺垫命令（mkdir/chmod/sed 之类）
        // 在 shim 下偶发失败都会把整个会话带走，界面就显示“退出码 1”，而
        // gnome-shell 根本没起来。去掉 `set -e`：关键步骤本来就显式 `exit 1`，
        // 其余非关键命令失败不再致命。同时由宿主（真实 uid）预建运行时目录，
        // 避免 `mkdir -p pulse` 在 shim 下偶发建不出来导致后续 chmod 失败。
        val runtimeDir = File(paths.rootfsDir, "tmp/runtime-${config.username}")
        File(runtimeDir, "pulse").mkdirs()
        File(runtimeDir, "husk-media").mkdirs()
        // Audio is optional for a single app, but starting the host bridge before
        // the guest script runs closes the first-open PulseAudio race.
        runCatching { audioBridge.start() }
        runCatching { audioInputBridge.start() }
        val script = "printf 'stage=session-user\\n' >>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            GnomeDesktopCompatibility.sessionScript(
                display,
                config.username,
                gpuCapability,
                busScope = context.packageName.substringAfterLast('.'),
                agentTmpDir = guestTmp,
            ).replace("set -e; ", "").replace("set -e;", "")
        val startSession = "printf 'stage=outer-root\\n' >>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            GnomeDesktopCompatibility.PACKAGEKIT_SERVICE_REFRESH + "; " +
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
     * 独立应用模式（GuestAppSession）的最小会话。
     *
     * 与 [startDesktop] 的区别只有一条：**不启动 gnome-shell / gnome-session /
     * GNOME 扩展 / Dock / DING**。只起：
     *   system bus（复用） + 私有 session bus + 最小 Wayland 合成器（Anland 版 mutter）
     *   + 目标应用的 .desktop Exec。
     *
     * 显示与输入仍走同一条 HuskWD/Anland 直连链（HUSK_WD_SOCKET 指向宿主
     * WdRuntime 监听的 display.sock），不另造协议。
     */
    internal fun startGuestAppSession(
        display: String,
        targets: List<com.doro.terminal.shell.apps.GuestAppSession.Target>,
        sessionId: String? = null,
        socketPath: String = WdBridge.GUEST_SOCKET,
        runtimeDir: String = "",
    ): Process {
        val clean = targets.distinctBy { it.desktopId }
        require(clean.isNotEmpty()) { "没有要启动的独立应用" }
        // 安卓直通：只有被勾选且总开关打开的应用才在这里接桥；别的会话不受影响。
        val bridgeTargets = clean.map { it.desktopId }
            .filter { com.doro.terminal.shell.apps.AndroidBridgeSettings.activeFor(context, "$it.desktop") }
            .toSet()
        if (bridgeTargets.isNotEmpty()) {
            com.doro.terminal.shell.apps.AndroidBridgeServer.start(context)
            appendLog("ANDROID_BRIDGE enabled targets=$bridgeTargets")
        }
        appendLog("GUEST_APP_STAGE begin targets=${clean.map { it.desktopId }} session=${sessionId ?: "-"}")
        // 只清理本会话自己上一次遗留的进程；不能全局清掉其它独立应用会话。
        killStaleGuestProcesses(onlySessionId = sessionId)
        val config = requireNotNull(loadConfig()) { "Ubuntu 尚未初始化" }
        // 独立应用不拥有 GPU 结果：只装运行库，不写 /etc/husk/gpu-env、
        // 不写 /etc/doro-gpu-mode、不选路、不降级。
        installRuntime(refreshGpuEnv = false)
        ensureHuskLibraryPath()
        val gpuMode = guestGpuMode()
        appendLog("GUEST_APP_STAGE sharedGpu=${gpuMode.id}")
        // 与完整桌面一致：先启动系统 helper，再起 session bus / 合成器。
        // 不调用完整桌面的维护/修复脚本，避免它们在启动窗口前改共享 /run。
        HuskBridgeController.ensureStarted(context)
        // 独立应用不跑完整桌面的“维护/修复”脚本：那些函数会在启动窗口前
        // 运行一串 guest 命令，期间也可能改共享的 /run、/etc、用户目录，
        // 造成 WD 监听已被清理或共享桌面设置被改。完整桌面已经生成的结果
        // 直接继承；这里只准备本任务自己的 runtime 目录和 session bus 模板。
        val effectiveRuntimeDir = runtimeDir.ifBlank { "/tmp/runtime-${config.username}" }
        val runtimeDirFile = File(paths.rootfsDir, effectiveRuntimeDir.removePrefix("/"))
        if (bridgeTargets.isNotEmpty()) {
            // 桥客户端不能放在 XDG_RUNTIME_DIR 里：会话脚本会把该目录 chmod 700，
            // 且主机侧创建的目录在部分设备上按 Android 应用 UID 记账，guest 用户
            // 无法穿越/执行，GNOME Terminal 只能回退到 /bin/bash。放到独立的
            // /tmp/runtime-*-android 并显式放开 0755，不依赖属主映射。
            val bridgeRoot = File(paths.rootfsDir, "$effectiveRuntimeDir-android".removePrefix("/"))
            val bin = File(bridgeRoot, "bin").apply { mkdirs() }
            runCatching { Os.chmod(bridgeRoot.path, 493) }
            runCatching { Os.chmod(bin.path, 493) }
            val client = File(bin, "android-shell")
            if (!client.isFile || client.readText() != ANDROID_SHELL_SCRIPT) {
                client.writeText(ANDROID_SHELL_SCRIPT)
            }
            runCatching { Os.chmod(client.path, 493) }
        }
        File(runtimeDirFile, "pulse").mkdirs()
        File(runtimeDirFile, "husk-media").mkdirs()
        runCatching { guestAudioBridge(effectiveRuntimeDir).start() }
            .onFailure { appendLog("WARN guest audio bridge unavailable: ${it.message}") }
        runCatching { guestAudioInputBridge(effectiveRuntimeDir).start() }
            .onFailure { appendLog("WARN guest mic bridge unavailable: ${it.message}") }
        ensureGuestSessionBusAssets()
        val script = guestAppSessionScript(
            username = config.username,
            targets = clean,
            bridgeTargets = bridgeTargets,
            gpuMode = gpuMode,
            busScope = context.packageName.substringAfterLast('.'),
            sessionId = sessionId,
            socketPath = socketPath,
            runtimeDir = effectiveRuntimeDir,
        )
        val startSession = "printf 'stage=outer-root\\n' >>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            // 纯 Mutter 最小会话不需要 GNOME Shell 的 accounts/colord/RTKit
            // 服务，也不能在启动独立应用时触碰共享的 /run/dbus 状态。
            "printf 'stage=before-su\\n' >>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            script
        appendLog("GUEST_APP_STAGE process-create")
        val process = sessionProcess(config.username, "/bin/sh", "-c", startSession)
            .apply { environment().putAll(loginEnvironment()) }
            .redirectErrorStream(true)
            .start()
        appendLog("GUEST_APP_STAGE process-started")
        startSelfCheckHook(config.username, "wayland-0")
        return process
    }

    /** 独立应用只读取完整桌面写好的共享结果，绝不自行写入或降级。 */
    internal fun guestGpuMode(): GpuRenderMode {
        val root = paths.rootfsDir
        val modeFile = File(root, GpuRuntimeEnvironment.MODE_FILE.removePrefix("/"))
        val enabledFile = File(root, "etc/doro-gpu-enabled")
        val enabled = !enabledFile.isFile || enabledFile.readText().trim() != "0"
        if (!enabled) return GpuRenderMode.SOFTWARE
        return runCatching {
            GpuRenderMode.fromId(modeFile.takeIf { it.isFile }?.readText())
        }.getOrDefault(GpuRenderMode.SOFTWARE)
    }

    /**
     * 向已经运行的最小 Mutter 会话追加一个目标应用。
     *
     * 这是「第二个应用不能顶掉第一个」的唯一追加入口：只起新应用进程，
     * 不重启 mutter，不重启 dbus，也不杀旧目标。启动脚本在 guest 里执行，
     * 与应用使用完全相同的环境与统一 marker。
     */
    internal fun launchGuestAppInSession(
        target: com.doro.terminal.shell.apps.GuestAppSession.Target,
        gpuMode: GpuRenderMode = guestGpuMode(),
        busScope: String? = context.packageName.substringAfterLast('.'),
        sessionId: String? = null,
        socketPath: String = WdBridge.GUEST_SOCKET,
        runtimeDir: String = "",
    ): Process {
        val config = requireNotNull(loadConfig()) { "Ubuntu 尚未初始化" }
        val script = guestAppLaunchScript(
            username = config.username,
            target = target,
            gpuMode = gpuMode,
            busScope = busScope,
            sessionId = sessionId,
            socketPath = socketPath,
            runtimeDir = runtimeDir.ifBlank { "/tmp/runtime-${config.username}" },
        )
        appendLog("GUEST_APP_STAGE append target=${target.desktopId}")
        val process = sessionProcess(config.username, "/bin/sh", "-c", script)
            .apply { environment().putAll(loginEnvironment()) }
            .redirectErrorStream(true)
            .start()
        Thread {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> appendLog("GUEST_APP_APPEND ${target.desktopId}: $line") }
                }
            }
        }.apply {
            name = "linuxhub-guest-append-${target.desktopId}"
            isDaemon = true
            start()
        }
        return process
    }

    /**
     * 独立应用模式的最小会话脚本。
     *
     * 结构完全照 [GnomeDesktopCompatibility.sessionScript] 的前半段（同一套环境、
     * 私有 session bus、GPU 环境、HuskWD socket），只是把最后的
     * `exec gnome-shell` 换成：
     *   1. 起最小合成器 `mutter --wayland --no-x11 --wd --wd-socket=/run/husk/display.sock`
     *      （Anland 版 mutter，不加载任何 GNOME Shell JS / 扩展 / Dock / DING）；
     *   2. 等 wayland-0 socket 就绪；
     *   3. 按 `.desktop` 的 Exec 拉起目标应用（带 WAYLAND_DISPLAY / GDK_BACKEND=wayland）；
     *   4. 应用退出或合成器退出即整个会话结束（不留后台进程）。
     *
     * 不写 `set -e`：关键步骤显式 exit 1，其余铺垫失败不致命（与完整桌面脚本同口径）。
     */
    private fun guestAppSessionScript(
        username: String,
        targets: List<com.doro.terminal.shell.apps.GuestAppSession.Target>,
        bridgeTargets: Set<String> = emptySet(),
        gpuMode: GpuRenderMode,
        busScope: String?,
        sessionId: String? = null,
        socketPath: String = "/run/husk/display.sock",
        runtimeDir: String = "/tmp/runtime-$username",
    ): String {
        val sessionBusAbstract = if (busScope.isNullOrBlank()) {
            "linuxhub-session-bus-$username${if (sessionId.isNullOrBlank()) "" else "-$sessionId"}"
        } else {
            "linuxhub-session-bus-$busScope-$username${if (sessionId.isNullOrBlank()) "" else "-$sessionId"}"
        }
        val q = { v: String -> "'" + v.replace("'", "'\\''") + "'" }
        val marker = if (sessionId.isNullOrBlank()) "linuxhub-guest-session-$username"
            else "linuxhub-guest-session-$username-$sessionId"
        val launchBlock = buildLaunchBlock(targets, q, bridgeTargets, "$runtimeDir-android/bin")
        val gpuShell = GpuRuntimeEnvironment.inheritedGuestSessionShell(gpuMode)
        val shell = """
            export LH_GUEST_SESSION_MARKER=${q(marker)}
            unset DISPLAY WAYLAND_DISPLAY SESSION_MANAGER
            export LANG=zh_CN.UTF-8 LC_ALL=zh_CN.UTF-8 LANGUAGE=zh_CN:zh
            export XDG_RUNTIME_DIR=${q(runtimeDir)}
            mkdir -p "§XDG_RUNTIME_DIR"
            chmod 700 "§XDG_RUNTIME_DIR"
            printf '%s\n' "§§" > "§XDG_RUNTIME_DIR/linuxhub-guest-session.pid"
            export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games
            # Standard per-user runtime bridge. A full desktop owns the
            # canonical /run/user/<uid> bridge; an independent app session may
            # only claim it when no live desktop/other session holds it, and
            # otherwise listens on its own private runtime dir bus path.
            doro_session_uid=§(awk -F: -v u=${q(username)} '§1==u {print §3; exit}' /etc/passwd 2>/dev/null || true)
            case "§doro_session_uid" in ''|*[!0-9]*) doro_session_uid=§(awk -F: '§3>=1000 && §3<65534 {print §3; exit}' /etc/passwd 2>/dev/null || true) ;; esac
            case "§doro_session_uid" in ''|*[!0-9]*) doro_session_uid=1000 ;; esac
            doro_user_run_dir="/run/user/§doro_session_uid"
            doro_canonical_claim=0
            if mkdir -p /run/user "§doro_user_run_dir" 2>/dev/null && chmod 755 /run/user 2>/dev/null && chmod 700 "§doro_user_run_dir" 2>/dev/null; then
              doro_canonical_owner=§(cat "§doro_user_run_dir/.linuxhub-session-owner" 2>/dev/null || true)
              if [ -z "§doro_canonical_owner" ] || [ "§doro_canonical_owner" = "§XDG_RUNTIME_DIR" ]; then
                doro_canonical_claim=1
              elif [ "§doro_canonical_owner" != ${q("/tmp/runtime-$username")} ]; then
                doro_canonical_claim=1
                doro_canonical_pid=§(cat "§doro_canonical_owner/linuxhub-session-bus.pid" 2>/dev/null || true)
                if [ -n "§doro_canonical_pid" ] && kill -0 "§doro_canonical_pid" 2>/dev/null; then
                  doro_canonical_claim=0
                elif [ -S "§doro_canonical_owner/wayland-0" ]; then
                  doro_canonical_claim=0
                fi
              fi
            fi
            if [ "§doro_canonical_claim" -eq 1 ]; then
              doro_session_bus_path="§doro_user_run_dir/bus"
              printf '%s\n' "§XDG_RUNTIME_DIR" > "§doro_user_run_dir/.linuxhub-session-owner" 2>/dev/null || true
              ln -sfn "../../..§XDG_RUNTIME_DIR/wayland-0" "§doro_user_run_dir/wayland-0" 2>/dev/null || true
              ln -sfn "../../..§XDG_RUNTIME_DIR/pulse" "§doro_user_run_dir/pulse" 2>/dev/null || true
            else
              doro_session_bus_path="§XDG_RUNTIME_DIR/bus"
            fi
            printf 'session_bus_path_target=%s canonical_claim=%s uid=%s\n' "§doro_session_bus_path" "§doro_canonical_claim" "§doro_session_uid" >>/tmp/doro-session-dbus.log
            doro_canonical_release() {
              if [ "§doro_canonical_claim" -eq 1 ] && [ "§(cat "§doro_user_run_dir/.linuxhub-session-owner" 2>/dev/null || true)" = "§XDG_RUNTIME_DIR" ]; then
                rm -f "§doro_user_run_dir/bus" "§doro_user_run_dir/wayland-0" "§doro_user_run_dir/pulse" "§doro_user_run_dir/.linuxhub-session-owner"
              fi
            }
            export XDG_CURRENT_DESKTOP=ubuntu:GNOME XDG_SESSION_DESKTOP=ubuntu
            export XDG_SESSION_TYPE=wayland DESKTOP_SESSION=ubuntu
            doro_guest_data_dir="§XDG_RUNTIME_DIR/linuxhub-guest-data"
            mkdir -p "§doro_guest_data_dir/dbus-1/services"
            rm -f "§doro_guest_data_dir/dbus-1/services/"*.service 2>/dev/null || true
            for doro_service in /usr/share/dbus-1/services/*.service; do
              [ -f "§doro_service" ] || continue
              doro_service_base=§{doro_service##*/}
              ln -sf "§doro_service" "§doro_guest_data_dir/dbus-1/services/§doro_service_base" 2>/dev/null || true
            done
            export XDG_DATA_DIRS="§doro_guest_data_dir:/usr/local/share:/usr/share" XDG_CONFIG_DIRS=/etc/xdg
            export GSETTINGS_SCHEMA_DIR=/usr/share/glib-2.0/schemas
            export GI_TYPELIB_PATH=/usr/lib/aarch64-linux-gnu/girepository-1.0:/usr/lib/girepository-1.0
            export LD_LIBRARY_PATH=/usr/lib/aarch64-linux-gnu:/usr/lib
            # WD/Anland 版 mutter 由 HuskRuntime 安装到标准系统库路径；
            # 独立会话不再覆盖一个不存在的 guest-mutter 目录。
            export XCURSOR_THEME=Yaru XCURSOR_SIZE=24
            export DBUS_SYSTEM_BUS_ADDRESS=${q("unix:path=/run/dbus/system_bus_socket")}
            export GDK_BACKEND=wayland CLUTTER_BACKEND=wayland MESA_NO_ERROR=1
            export HUSK_WD_SOCKET=${q(socketPath)} ANLAND_SOCKET=${q(socketPath)}
            $gpuShell
            # 每个独立应用会话使用自己的 PulseAudio socket 和 PCM FIFO。
            mkdir -p "§XDG_RUNTIME_DIR/pulse" "§XDG_RUNTIME_DIR/husk-media"
            chmod 700 "§XDG_RUNTIME_DIR/pulse"
            doro_pulse_config="§XDG_RUNTIME_DIR/pulseaudio.pa"
            doro_audio_pipe="§XDG_RUNTIME_DIR/pulse-output.pcm"
            if [ -f /usr/local/share/linuxhub/pulseaudio.pa ]; then
              sed -e "s|@PULSE_SOCKET@|§XDG_RUNTIME_DIR/pulse/native|g" \
                  -e "s|/run/doro-audio/pulse-output.pcm|§doro_audio_pipe|g" \
                  -e "s|/run/doro-audio/pulse-input.pcm|§XDG_RUNTIME_DIR/pulse-input.pcm|g" \
                  /usr/local/share/linuxhub/pulseaudio.pa > "§doro_pulse_config" 2>/dev/null || true
            fi
            export PULSE_SERVER="unix:§XDG_RUNTIME_DIR/pulse/native"
            export PULSE_RUNTIME_PATH="§XDG_RUNTIME_DIR/pulse"
            # 纯 Mutter 最小会话：只保留合成器所需的 KMS 环境，
            # 不加载 GNOME Shell 模式、overlay、GJS 或扩展。
            export MUTTER_DEBUG_FORCE_KMS_MODE=0
            # 独立应用最小 Mutter 与完整桌面共用同一套 GPU 选择结果，
            # 只继承 /etc/husk/gpu-env 的硬件导出，不再清掉 Zink/PanVK 变量，
            # 也不在 shell 里另写第二套 GPU 策略。
            unset XMODIFIERS GTK_IM_MODULE QT_IM_MODULE
            export MOZ_ENABLE_WAYLAND=1
            export NO_AT_BRIDGE=1 GTK_A11Y=none
            unset DBUS_SESSION_BUS_ADDRESS DBUS_SESSION_BUS_PID
            export DBUS_SESSION_BUS_ADDRESS=${q("unix:abstract=$sessionBusAbstract")}
            doro_session_bus_owned=0
            doro_session_lock="§XDG_RUNTIME_DIR/linuxhub-session-start.lock"
            doro_lock_owned=0
            doro_release_session_lock() {
              if [ "§doro_lock_owned" -eq 1 ]; then
                rm -f "§doro_session_lock/owner"
                rmdir "§doro_session_lock" 2>/dev/null || true
                doro_lock_owned=0
              fi
            }

            doro_kill_marker() {
              doro_sig=§1
              for p in /proc/[0-9]*; do
                [ -r "§p/environ" ] || continue
                [ "§{p#/proc/}" = "§§" ] && continue
                tr '\0' '\n' < "§p/environ" 2>/dev/null | grep -Fxq \
                  "LH_GUEST_SESSION_MARKER=§LH_GUEST_SESSION_MARKER" || continue
                n=§(awk '{print §2}' "§p/stat" 2>/dev/null | tr -d '()')
                case "§n" in
                  dash|sh|env|sleep|awk|grep|tr|sed|cat|pkill|pgrep) ;;
                  *) kill -"§doro_sig" "§{p#/proc/}" 2>/dev/null || true ;;
                esac
              done
            }

            # 先清理本会话上一次残留的进程，再启动 session bus。
            # 这段清理必须在 dbus-daemon 启动之前：它按 marker 匹配，
            # 刚起的 dbus-daemon 也带同一个 marker，放在后面会把刚起的
            # session bus 一起杀掉，随后 gnome-shell 报
            # "Failed to connect to session bus: 连接被拒绝" 直接退出。
            doro_kill_marker TERM
            sleep 0.2
            doro_kill_marker KILL
            rm -f "§XDG_RUNTIME_DIR/wayland-0" "§XDG_RUNTIME_DIR/wayland-0.lock"


            doro_session_bus_reachable() {
              dbus-send --bus="§DBUS_SESSION_BUS_ADDRESS" --dest=org.freedesktop.DBus \
                --type=method_call --print-reply / org.freedesktop.DBus.ListNames >/dev/null 2>&1
            }
            doro_bus_ready() {
              doro_session_bus_reachable || return 1
              doro_bus_pid_file=§(cat "§XDG_RUNTIME_DIR/linuxhub-session-bus.pid" 2>/dev/null || true)
              [ -n "§doro_bus_pid_file" ] && kill -0 "§doro_bus_pid_file" 2>/dev/null
            }
            doro_lock_try=0
            while ! mkdir "§doro_session_lock" 2>/dev/null; do
              doro_lock_try=§((doro_lock_try + 1))
              if [ "§doro_lock_try" -ge 100 ]; then
                doro_lock_owner=§(cat "§doro_session_lock/owner" 2>/dev/null || true)
                if [ -z "§doro_lock_owner" ] || ! kill -0 "§doro_lock_owner" 2>/dev/null; then
                  rm -f "§doro_session_lock/owner"
                  rmdir "§doro_session_lock" 2>/dev/null || true
                  if mkdir "§doro_session_lock" 2>/dev/null; then doro_lock_owned=1; break; fi
                fi
                printf 'session_bus=lock_timeout lock=%s owner=%s\n' \
                  "§doro_session_lock" "§doro_lock_owner" >>/tmp/doro-session-dbus.log
                exit 1
              fi
              sleep 0.1
            done
            if [ "§doro_lock_owned" -eq 0 ]; then
              doro_lock_owned=1
              printf '%s\n' "§§" > "§doro_session_lock/owner"
            fi
            trap 'doro_release_session_lock; doro_canonical_release' EXIT

            if ! doro_bus_ready; then
              if [ -f "§XDG_RUNTIME_DIR/linuxhub-session-bus.pid" ]; then
                doro_old_session_pid=§(cat "§XDG_RUNTIME_DIR/linuxhub-session-bus.pid" 2>/dev/null || true)
                if [ -n "§doro_old_session_pid" ] && kill -0 "§doro_old_session_pid" 2>/dev/null; then
                  kill -TERM "§doro_old_session_pid" 2>/dev/null || true
                  doro_stop_try=0
                  while kill -0 "§doro_old_session_pid" 2>/dev/null && [ "§doro_stop_try" -lt 20 ]; do
                    doro_stop_try=§((doro_stop_try + 1))
                    sleep 0.1
                  done
                  if kill -0 "§doro_old_session_pid" 2>/dev/null; then
                    kill -KILL "§doro_old_session_pid" 2>/dev/null || true
                  fi
                fi
              fi
              rm -f "§XDG_RUNTIME_DIR/linuxhub-session-bus.pid" "§XDG_RUNTIME_DIR/linuxhub-session-bus.conf"
              rm -f "§doro_session_bus_path"
              test -f /usr/local/share/linuxhub/linuxhub-session-bus.conf.in || {
                printf 'session_bus=config_missing\n' >>/tmp/doro-session-dbus.log
                exit 1
              }
              sed -e "s|@SESSION_BUS_ABSTRACT@|$sessionBusAbstract|g" \
                  -e "s|@SESSION_BUS_PATH@|§doro_session_bus_path|g" \
                /usr/local/share/linuxhub/linuxhub-session-bus.conf.in > "§XDG_RUNTIME_DIR/linuxhub-session-bus.conf" || {
                printf 'session_bus=config_render_failed\n' >>/tmp/doro-session-dbus.log
                exit 1
              }
              doro_session_bus_pid=§(dbus-daemon --config-file="§XDG_RUNTIME_DIR/linuxhub-session-bus.conf" \
                --fork --nopidfile --print-pid=1 2>>/tmp/doro-session-dbus.log) || {
                printf 'session_bus=start_failed\n' >>/tmp/doro-session-dbus.log
                exit 1
              }
              printf '%s\n' "§doro_session_bus_pid" > "§XDG_RUNTIME_DIR/linuxhub-session-bus.pid"
              doro_session_bus_owned=1
              doro_bus_try=0
              while [ "§doro_bus_try" -lt 50 ]; do
                if doro_bus_ready; then break; fi
                doro_bus_try=§((doro_bus_try + 1))
                sleep 0.1
              done
              if [ "§doro_bus_try" -ge 50 ]; then
                printf 'session_bus=unreachable attempts=%s address=%s\n' \
                  "§doro_bus_try" "§DBUS_SESSION_BUS_ADDRESS" >>/tmp/doro-session-dbus.log
                exit 1
              fi
            fi
            export DBUS_SESSION_BUS_PID=§(cat "§XDG_RUNTIME_DIR/linuxhub-session-bus.pid" 2>/dev/null || true)
            # mutter 46 的 meta_wayland_init 会 g_bus_get_sync(G_BUS_TYPE_SESSION)，
            # 拿不到 session bus 就 assert(session_bus) 直接 abort（真机 12:48:28
            # 的 meta-wayland.c:621）。启动合成器前再确认一次地址真的可连，
            # 不可连就把真实原因写出来，不要把一个注定 abort 的 mutter 拉起来。
            if ! doro_session_bus_reachable; then
              printf 'session_bus=unreachable_before_mutter pid=%s address=%s\n' \
                "§DBUS_SESSION_BUS_PID" "§DBUS_SESSION_BUS_ADDRESS" >>/tmp/doro-session-dbus.log
              printf 'stage=guest-app-bus-unreachable pid=%s address=%s\n' \
                "§DBUS_SESSION_BUS_PID" "§DBUS_SESSION_BUS_ADDRESS" >&2
              doro_release_session_lock
              doro_canonical_release
              trap - EXIT
              exit 1
            fi
            printf 'session_bus=ready pid=%s address=%s\n' \
              "§DBUS_SESSION_BUS_PID" "§DBUS_SESSION_BUS_ADDRESS" >>/tmp/doro-session-dbus.log
            doro_release_session_lock
            trap - EXIT

            doro_session_payload_alive() {
              doro_sid=§1
              [ -n "§doro_sid" ] || return 1
              for p in /proc/[0-9]*; do
                [ -r "§p/stat" ] || continue
                sid=§(awk '{print §6}' "§p/stat" 2>/dev/null)
                state=§(awk '{print §3}' "§p/stat" 2>/dev/null)
                [ "§state" = "Z" ] && continue
                [ "§sid" = "§doro_sid" ] || continue
                n=§(awk '{print §2}' "§p/stat" 2>/dev/null | tr -d '()')
                case "§n" in
                  mutter|dbus-daemon|dbus-broker|gvfsd*|colord|polkitd|xdg-desktop-por*|at-spi-bus-laun*|gnome-keyring-d*|gsd-*|dconf-service|tracker-*|evolution-*|goa-*|fcitx*|pulseaudio|pipewire|wireplumber) ;;
                  *) return 0 ;;
                esac
              done
              return 1
            }
            doro_marker_payload_alive() {
              for p in /proc/[0-9]*; do
                [ -r "§p/environ" ] || continue
                tr '\0' '\n' < "§p/environ" 2>/dev/null | grep -Fxq \
                  "LH_GUEST_SESSION_MARKER=§LH_GUEST_SESSION_MARKER" || continue
                n=§(awk '{print §2}' "§p/stat" 2>/dev/null | tr -d '()')
                case "§n" in
                  dash|sh|env|sleep|awk|grep|tr|sed|cat|pkill|pgrep|mutter|dbus-daemon|dbus-broker|gvfsd*|colord|polkitd|xdg-desktop-por*|at-spi-bus-laun*|gnome-keyring-d*|gsd-*|dconf-service|tracker-*|evolution-*|goa-*|fcitx*|pulseaudio|pipewire|wireplumber) ;;
                  *) return 0 ;;
                esac
              done
              return 1
            }
            doro_kill_session() {
              doro_sid=§1
              doro_sig=§2
              [ -n "§doro_sid" ] || return 0
              for p in /proc/[0-9]*; do
                [ -r "§p/stat" ] || continue
                sid=§(awk '{print §6}' "§p/stat" 2>/dev/null)
                [ "§sid" = "§doro_sid" ] && kill -"§doro_sig" "§{p#/proc/}" 2>/dev/null || true
              done
            }

            printf 'stage=guest-app-pre-mutter uid=%s runtime=%s marker=%s\n' \
              "§(id -u)" "§XDG_RUNTIME_DIR" "§LH_GUEST_SESSION_MARKER" >&2
            # 独立应用默认铺满：把 Mutter 原生 maximize 动作绑到 <Super>m。
            # 应用首帧后由宿主通过 WD 键盘通道发一次 Super+M，触发 Mutter 的
            # meta_window_maximize，不重编 Mutter、不改 Wayland 客户端。
            gsettings set org.gnome.desktop.wm.keybindings maximize "['<Super>m']" 2>/dev/null || true
            if [ -x /usr/local/bin/husk-media-session ]; then
              XDG_RUNTIME_DIR="§XDG_RUNTIME_DIR" /usr/local/bin/husk-media-session start \
                >>/tmp/doro-media-session.log 2>&1 || true
            fi
            if command -v pulseaudio >/dev/null 2>&1 && ! pactl info >/dev/null 2>&1; then
              pulseaudio --daemonize=yes --exit-idle-time=-1 \
                --log-target=file:/tmp/doro-pulseaudio.log --log-time=yes \
                -nF "§doro_pulse_config" >/dev/null 2>&1 || true
            fi
            printf 'stage=guest-app-compositor-start\n' >&2
            doro_mutter_sid=0
            doro_start_mutter() {
              rm -f "§XDG_RUNTIME_DIR/wayland-0" "§XDG_RUNTIME_DIR/wayland-0.lock"
              if command -v setsid >/dev/null 2>&1; then
                setsid env DBUS_SESSION_BUS_ADDRESS="§DBUS_SESSION_BUS_ADDRESS" \
                  DBUS_SESSION_BUS_PID="§DBUS_SESSION_BUS_PID" \
                  mutter --wayland --no-x11 --wd --wd-socket=${q(socketPath)} \
                  --wayland-display=wayland-0 2>&1 &
                doro_mutter_pid=§!
                doro_mutter_sid=§doro_mutter_pid
              else
                env DBUS_SESSION_BUS_ADDRESS="§DBUS_SESSION_BUS_ADDRESS" \
                  DBUS_SESSION_BUS_PID="§DBUS_SESSION_BUS_PID" \
                  mutter --wayland --no-x11 --wd --wd-socket=${q(socketPath)} \
                  --wayland-display=wayland-0 2>&1 &
                doro_mutter_pid=§!
              fi
              printf 'stage=guest-app-mutter-pid pid=%s sid=%s\n' "§doro_mutter_pid" "§doro_mutter_sid" >&2
              doro_wl_try=0
              while [ "§doro_wl_try" -lt 100 ]; do
                if [ -S "§XDG_RUNTIME_DIR/wayland-0" ]; then return 0; fi
                if ! kill -0 "§doro_mutter_pid" 2>/dev/null; then
                  return 1
                fi
                doro_wl_try=§((doro_wl_try + 1))
                sleep 0.1
              done
              kill -9 "§doro_mutter_pid" 2>/dev/null || true
              return 1
            }
            if ! doro_start_mutter; then
              printf 'stage=guest-app-compositor-retry\n' >&2
              sleep 0.4
              if ! doro_start_mutter; then
                printf 'stage=guest-app-compositor-died\n' >&2
                [ -S "§XDG_RUNTIME_DIR/wayland-0" ] && echo wayland_socket=yes >&2 || echo wayland_socket=no >&2
                [ -S ${q(socketPath)} ] && echo wd_socket=yes >&2 || echo wd_socket=no >&2
                doro_canonical_release
                exit 1
              fi
            fi
            printf 'stage=guest-app-ready wayland=wayland-0\n' >&2
            # Wayland xdg_toplevel 默认按应用自身尺寸打开；独立应用模式只显示
            # 目标应用，因此会话启动后立即让应用自己最大化，不依赖无效的
            # org.gnome.mutter force-fullscreen（该 key 在 46 已不在 gschema）。
            # 独立应用不能改共享的 org.gnome.mutter 配置：dynamic-workspaces
            # 是完整桌面和独立会话共用的用户设置，写 false 会把桌面固定成 4 个
            # 工作区。auto-maximize 也只由 Mutter 默认/目标应用自身决定。

            $launchBlock

            while kill -0 "§doro_mutter_pid" 2>/dev/null; do
              doro_marker_payload_alive || break
              sleep 0.5
            done
            printf 'stage=guest-app-exit\n' >&2

            kill -TERM "§doro_mutter_pid" 2>/dev/null || true
            [ "§doro_mutter_sid" -gt 0 ] && doro_kill_session "§doro_mutter_sid" TERM
            sleep 0.3
            kill -KILL "§doro_mutter_pid" 2>/dev/null || true
            [ "§doro_mutter_sid" -gt 0 ] && doro_kill_session "§doro_mutter_sid" KILL
            doro_kill_marker TERM
            sleep 0.2
            doro_kill_marker KILL
            if [ "§doro_session_bus_owned" -eq 1 ]; then
              doro_bus_pid=§(cat "§XDG_RUNTIME_DIR/linuxhub-session-bus.pid" 2>/dev/null || true)
              [ -n "§doro_bus_pid" ] && kill -TERM "§doro_bus_pid" 2>/dev/null || true
              sleep 0.2
              [ -n "§doro_bus_pid" ] && kill -KILL "§doro_bus_pid" 2>/dev/null || true
              rm -f "§XDG_RUNTIME_DIR/linuxhub-session-bus.pid" "§XDG_RUNTIME_DIR/linuxhub-session-bus.conf"
            fi
            if [ -x /usr/local/bin/husk-media-session ]; then
              XDG_RUNTIME_DIR="§XDG_RUNTIME_DIR" /usr/local/bin/husk-media-session stop >/dev/null 2>&1 || true
            fi
            if [ -f "§XDG_RUNTIME_DIR/pulse/pid" ]; then
              doro_pulse_pid=§(cat "§XDG_RUNTIME_DIR/pulse/pid" 2>/dev/null || true)
              [ -n "§doro_pulse_pid" ] && kill -TERM "§doro_pulse_pid" 2>/dev/null || true
            fi
            doro_canonical_release
            rm -f "§XDG_RUNTIME_DIR/linuxhub-guest-app.pid" "§XDG_RUNTIME_DIR/linuxhub-guest-session.pid"
            exit 0
        """.trimIndent().replace("§", "$")
        return shell
    }

    private fun fullscreenWrappedExec(execLine: String): String =
        "export WAYLAND_DISPLAY=wayland-0; cd \"\$HOME\" 2>/dev/null || true; " +
            "exec $execLine"

    private fun buildLaunchBlock(
        targets: List<com.doro.terminal.shell.apps.GuestAppSession.Target>,
        q: (String) -> String,
        bridgeTargets: Set<String> = emptySet(),
        bridgeBinDir: String = "",
    ): String {
        val blocks = targets.mapIndexed { index, target ->
            val execLine = target.exec
                .replace(Regex("""\s*%[fFuUdDnNickvm]"""), "")
                .trim()
            val launchCommand = fullscreenWrappedExec(execLine)
            // 安卓直通只改这一个窗口里这一个应用的启动环境：SHELL 指向桥客户端，
            // PATH 前置只属于本会话的 bin 目录；其它应用、桌面会话拿不到。
            val envPrefix = if (target.desktopId in bridgeTargets) {
                "SHELL=${q("$bridgeBinDir/android-shell")} PATH=${q(bridgeBinDir)}:\"\u00a7PATH\" LINUXHUB_ANDROID_BRIDGE=1 "
            } else ""
            """
            printf 'stage=guest-app-launch target=%s\n' ${q(target.desktopId)} >&2
            doro_app_pid_$index=0
            if command -v setsid >/dev/null 2>&1; then
              ${envPrefix}setsid /bin/sh -c ${q(launchCommand)} 2>&1 &
              doro_app_pid_$index=§!
            else
              ${envPrefix}/bin/sh -c ${q(launchCommand)} 2>&1 &
              doro_app_pid_$index=§!
            fi
            printf 'stage=guest-app-started target=%s pid=%s\n' ${q(target.desktopId)} "§doro_app_pid_$index" >&2
            """.trimIndent()
        }
        return blocks.joinToString("\n")
    }

    /**
     * 向运行中的最小会话追加一个应用的独立脚本。
     *
     * 与主会话使用同一套 XDG_RUNTIME_DIR、私有 session bus、GPU 环境、
     * HUSK_WD_SOCKET 和统一 marker，但不启动/不清理 Mutter。
     */
    private fun guestAppLaunchScript(
        username: String,
        target: com.doro.terminal.shell.apps.GuestAppSession.Target,
        gpuMode: GpuRenderMode,
        busScope: String?,
        sessionId: String? = null,
        socketPath: String = "/run/husk/display.sock",
        runtimeDir: String = "/tmp/runtime-$username",
    ): String {
        val sessionBusAbstract = if (busScope.isNullOrBlank()) {
            "linuxhub-session-bus-$username${if (sessionId.isNullOrBlank()) "" else "-$sessionId"}"
        } else {
            "linuxhub-session-bus-$busScope-$username${if (sessionId.isNullOrBlank()) "" else "-$sessionId"}"
        }
        val q = { v: String -> "'" + v.replace("'", "'\\''") + "'" }
        val execLine = target.exec
            .replace(Regex("""\s*%[fFuUdDnNickvm]"""), "")
            .trim()
        val launchCommand = fullscreenWrappedExec(execLine)
        val marker = if (sessionId.isNullOrBlank()) "linuxhub-guest-session-$username"
            else "linuxhub-guest-session-$username-$sessionId"
        val gpuShell = GpuRuntimeEnvironment.inheritedGuestSessionShell(gpuMode)
        val shell = """
            export LH_GUEST_SESSION_MARKER=${q(marker)}
            unset DISPLAY WAYLAND_DISPLAY SESSION_MANAGER
            export LANG=zh_CN.UTF-8 LC_ALL=zh_CN.UTF-8 LANGUAGE=zh_CN:zh
            export XDG_RUNTIME_DIR=${q(runtimeDir)}
            export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games
            export XDG_CURRENT_DESKTOP=ubuntu:GNOME XDG_SESSION_DESKTOP=ubuntu
            export XDG_SESSION_TYPE=wayland DESKTOP_SESSION=ubuntu
            doro_guest_data_dir="§XDG_RUNTIME_DIR/linuxhub-guest-data"
            export XDG_DATA_DIRS="§doro_guest_data_dir:/usr/local/share:/usr/share" XDG_CONFIG_DIRS=/etc/xdg
            export GSETTINGS_SCHEMA_DIR=/usr/share/glib-2.0/schemas
            export GI_TYPELIB_PATH=/usr/lib/aarch64-linux-gnu/girepository-1.0:/usr/lib/girepository-1.0
            export LD_LIBRARY_PATH=/usr/lib/aarch64-linux-gnu:/usr/lib
            export XCURSOR_THEME=Yaru XCURSOR_SIZE=24
            export DBUS_SYSTEM_BUS_ADDRESS=${q("unix:path=/run/dbus/system_bus_socket")}
            export GDK_BACKEND=wayland CLUTTER_BACKEND=wayland MESA_NO_ERROR=1
            export HUSK_WD_SOCKET=${q(socketPath)} ANLAND_SOCKET=${q(socketPath)}
            $gpuShell
            mkdir -p "§XDG_RUNTIME_DIR/pulse" "§XDG_RUNTIME_DIR/husk-media"
            export PULSE_SERVER="unix:§XDG_RUNTIME_DIR/pulse/native"
            export PULSE_RUNTIME_PATH="§XDG_RUNTIME_DIR/pulse"
            # 只继承 /etc/husk/gpu-env 的原生硬件选择，不另写一套 GPU 策略，
            # 也不清掉硬件 Zink/PanVK 导出。
            unset XMODIFIERS GTK_IM_MODULE QT_IM_MODULE
            export MOZ_ENABLE_WAYLAND=1
            export NO_AT_BRIDGE=1 GTK_A11Y=none
            export DBUS_SESSION_BUS_ADDRESS=${q("unix:abstract=$sessionBusAbstract")}
            doro_wl_try=0
            while [ "§doro_wl_try" -lt 100 ]; do
              [ -S "§XDG_RUNTIME_DIR/wayland-0" ] && break
              doro_wl_try=§((doro_wl_try + 1))
              sleep 0.1
            done
            if [ ! -S "§XDG_RUNTIME_DIR/wayland-0" ]; then
              printf 'stage=guest-app-append-no-wayland\n' >&2
              exit 1
            fi
            printf 'stage=guest-app-launch target=%s\n' ${q(target.desktopId)} >&2
            if command -v setsid >/dev/null 2>&1; then
              setsid /bin/sh -c ${q(launchCommand)} 2>&1 &
            else
              /bin/sh -c ${q(launchCommand)} 2>&1 &
            fi
            doro_append_pid=§!
            printf 'stage=guest-app-started target=%s pid=%s\n' ${q(target.desktopId)} "§doro_append_pid" >&2
            wait "§doro_append_pid" 2>/dev/null || true
        """.trimIndent().replace("§", "$")
        return shell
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
        installRuntime(refreshGpuEnv = false)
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

    /**
     * Kill a watchdog-timed-out command and every descendant.
     *
     * `Process.destroy()` only signals the direct /bin/sh; the Husk loader's
     * nested exec chain survives and can keep a stale `husk-ldconfig` around.
     * /proc/<pid>/task/<tid>/children is available on this Android kernel and
     * does not require root for our own app processes.
     */
    /** Best-effort lookup of the direct child pid without relying on Process.pid(). */
    private fun processPid(process: Process): Long? {
        val marker = process.toString()
        return runCatching {
            File("/proc").listFiles()?.mapNotNull { dir ->
                val pid = dir.name.toLongOrNull() ?: return@mapNotNull null
                val cmd = File(dir, "cmdline").readBytes().toString(Charsets.ISO_8859_1)
                pid.takeIf { cmd.contains(marker) }
            }?.firstOrNull()
        }.getOrNull()
    }

    private fun killProcessTree(rootPid: Long) {
        val visited = HashSet<Long>()
        fun walk(pid: Long) {
            if (!visited.add(pid)) return
            val children = runCatching {
                File("/proc/$pid/task").listFiles()?.flatMap { task ->
                    File(task, "children").readText().trim().split(' ').mapNotNull { it.toLongOrNull() }
                }.orEmpty()
            }.getOrDefault(emptyList())
            children.forEach(::walk)
            runCatching { android.os.Process.sendSignal(pid.toInt(), 9) }
        }
        walk(rootPid)
        Thread.sleep(120)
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
                // A shell/loader can spawn a child that keeps running after the
                // direct child is destroyed (the husk-ldconfig hang is exactly
                // this shape: /bin/sh -> libld.so -> libld.so). Kill the whole
                // process tree before returning so the next attempt cannot see
                // a stale child still holding the rootfs/ld index.
                val pid = runCatching { processPid(process) }.getOrNull()
                process.destroy()
                Thread.sleep(PROCESS_KILL_GRACE_MS)
                if (process.isAlive) process.destroyForcibly()
                if (pid != null) killProcessTree(pid)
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
            // B6：Chromium/Electron GPU 的 A/B 开关。Husk execpolicy 只在它为
            // 1 时不再自动注入 --disable-gpu；默认 0，保持现有稳定路径。
            put("LINUXHUB_CHROMIUM_GPU", if (chromiumHardwareAccelEnabled()) "1" else "0")
            // B4：把 Android 的 HTTP 代理带进 guest；没有代理时是空 map。
            putAll(HuskNetworkConfig.proxyEnvironment(context))
        }
        return husk.command(user, command.toList(), guestEnvironment)
    }

    private fun chromiumHardwareAccelEnabled(): Boolean = runCatching {
        android.preference.PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean("chromiumHardwareAccel", false)
    }.getOrDefault(false)

    /** A process builder that starts in the directory the runtime needs. */
    private fun sessionProcess(user: String?, vararg command: String): ProcessBuilder {
        val builder = ProcessBuilder(runtimeCommand(user, *command))
        // The embedded shim reads these from the loader's own environment at
        // _dl_init. Guest-visible values are repeated in argv by runtimeCommand,
        // because the guest runs `env -i` before the requested command.
        builder.directory(paths.rootfsDir)
        builder.environment().putAll(husk.bootstrapEnvironment())
        builder.environment().putAll(HuskNetworkConfig.proxyEnvironment(context))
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
    private fun ensureHuskLibraryPath(force: Boolean = false) {
        if (!husk.isPresent) return
        if (!File(paths.rootfsDir, "usr/sbin/husk-ldconfig").isFile) return
        val index = husk.huskLibraryPathFile
        val marker = File(paths.rootfsDir, HUSK_LIBRARY_PATH_MARKER)
        // A previous successful scan already wrote the complete RUNPATH index.
        // Re-running husk-ldconfig on every desktop/guest-app launch is both
        // unnecessary and, on this device, can wedge the whole session in the
        // loader. The marker names the scan generation: a new APK (new marker
        // value) or a package install (force=true) rescans once, so a stale
        // index from an old image/container cannot outlive the package set it
        // was built from. Without this, an old container upgrading to a new
        // image that baked gnome-software kept reusing the old 20-line index
        // forever and `gnome-software` died on libgnomesoftware.so.20.
        val stamp = runCatching { marker.readText().trim() }.getOrNull()
        val existing = runCatching {
            index.isFile && index.length() > 0L && index.readLines().any { it.trim().startsWith("/") }
        }.getOrDefault(false)
        if (!force && existing && stamp == HUSK_LIBRARY_PATH_VERSION) {
            appendLog("HUSK_LIBRARY_PATH reuse ${index.path}")
            return
        }
        runCatching {
            runAsRoot(
                "test -x /usr/sbin/husk-ldconfig && timeout 20 /usr/sbin/husk-ldconfig --library-path-file /etc/ld.so.husk-path",
                "husk-library-path",
                timeoutMs = 25_000L,
                idleTimeoutMs = 15_000L,
            )
            marker.parentFile?.mkdirs()
            marker.writeText("$HUSK_LIBRARY_PATH_VERSION\n")
            appendLog("HUSK_LIBRARY_PATH rebuilt ${index.path} marker=$HUSK_LIBRARY_PATH_VERSION")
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

    private fun ensureHuskRuntime(refreshGpuEnv: Boolean = true) {
        if (!paths.rootfsDir.isDirectory) return
        runCatching {
            val installStamp = File(paths.baseDir, "husk/assets.install-stamp")
            val installedStamp = HuskRuntime.cacheWarmStamp()
            val refreshRuntimeAssets = !installStamp.isFile ||
                runCatching { installStamp.readText().trim() }.getOrNull() != installedStamp
            husk.ensureInstalled(
                copyAsset = { asset, dest -> copyAsset(asset, dest) },
                refreshGpuEnv = refreshGpuEnv,
                refreshRuntimeAssets = refreshRuntimeAssets,
            )
            if (refreshRuntimeAssets) {
                installStamp.parentFile?.mkdirs()
                installStamp.writeText(installedStamp)
            }
        }.onFailure { appendLog("WARN husk runtime unavailable: ${it.message}") }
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
    private fun installRuntime(refreshGpuEnv: Boolean = true) {
        ensureHuskRuntime(refreshGpuEnv)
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

    private fun sha256Bytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes)
        return digest.digest().joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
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

    /**
     * Copies an APK asset directory into the rootfs and widens its Unix modes.
     *
     * Android creates app-owned files as 0600 and directories as 0700. GNOME
     * Shell loads extensions as the desktop identity, so every extension file
     * must be world-readable and every directory traversable by that user.
     */
    private fun copyAssetTree(assetDir: String, targetDir: File) {
        val children = context.assets.list(assetDir).orEmpty()
        if (children.isEmpty()) {
            copyAsset(assetDir, targetDir)
            targetDir.setReadable(true, false)
            return
        }
        targetDir.mkdirs()
        check(targetDir.isDirectory) { "无法创建运行时资源目录：${targetDir.name}" }
        targetDir.setReadable(true, false)
        targetDir.setExecutable(true, false)
        children.forEach { child ->
            copyAssetTree("$assetDir/$child", File(targetDir, child))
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
        LegacyDesktopCleanup.removeLegacyGpuWrappers(paths.rootfsDir)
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
        "mkdir -p ${shell(guestTmp)} && " +
            "ln -snf /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && " +
            "printf '%s\\n' 'Asia/Shanghai' > /etc/timezone"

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
        private val deepinCompatLock = Any()
        private val gnomeSoftwareLock = Any()
        private val glibSchemaLock = Any()
        private val installerAssetsLock = Any()
        private val codeBuddyLock = Any()
        private val sudoInstallLock = Any()
        private val trustedCertificatesLock = Any()
        private val desktopProfileLock = Any()
        private val vendorRuntimeRepairLock = Any()
        private val containerAssetsLock = Any()
        private val sshServerLock = Any()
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
        private const val SYSTEM_IMAGE_SIZE = 1563427523L
        private const val SYSTEM_IMAGE_SHA256 =
            "e5e42215a282df8db2e111d171f52c822e07d98f6168a9b102e6a5362e01b953"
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
        private const val DEEPIN_COMPAT_FILE = "linuxhub-compat-deepin.deb"
        private const val DEEPIN_COMPAT_ASSET =
            "husk/compat/${HuskRuntime.COMPAT_DEEPIN_DEB}"
        private const val DEEPIN_COMPAT_PACKAGE_VERSION = "2.0.0"
        private const val DEEPIN_COMPAT_MARKER_VERSION = "linuxhub-compat-deepin-2.0.0"
        private const val GNOME_SOFTWARE_DEBS_ASSET =
            "offline/gnome-software/gnome-software-debs.tgz"
        private const val GNOME_SOFTWARE_DEBS_SHA256 =
            "112cae7196676a5dbd07c08b062ce0cbd1b5c1d00578a8c4da02dda9796278fa"
        private const val GNOME_SOFTWARE_DEBS_ASSET_SIZE = 5133748L
        private const val SSH_SERVER_RUNTIME_ASSET = "offline/ssh/ssh-server-runtime.tgz"
        private const val SSH_SERVER_RUNTIME_SHA256 =
            "4ab0ad9c13927dc3aaf25dcfe3f1a1e0c17c3ec8dc1c54f8da4def522c8b9f23"
        private const val SSH_SERVER_RUNTIME_ASSET_SIZE = 1281586L
        private const val SSH_DROPBEAR_SHA256 =
            "918110c7f5125deb5ad00270ba745136d24835a2214459b04bdc4063213b2ccc"
        private const val SSH_SERVER_RUNTIME_MARKER = "var/lib/doro/ssh-server-runtime.version"
        private const val SSH_SERVER_RUNTIME_VERSION = "dropbear-2022.83-pty-chmod-v1"
        private const val GLIB_SCHEMA_CACHE_VERSION = "linuxhub-glib-schemas-20270102-r1"
        private const val HUSK_LIBRARY_PATH_MARKER = "var/lib/doro/husk-library-path.version"
        private const val HUSK_LIBRARY_PATH_VERSION = "linuxhub-husk-library-path-20270102-r2"
        private const val SUDO_PACKAGE_FILE = "sudo_1.9.15p5-3ubuntu5.24.04.4_arm64.deb"
        private const val SUDO_PACKAGE_ASSET = "offline/sudo/$SUDO_PACKAGE_FILE"
        private const val SUDO_PACKAGE_SHA256 =
            "e42a9bce73cbe70b287661738f4bcc365cad1243e8d127412ba751471c928d3d"
        private const val SUDO_ACCESS_MARKER_VERSION = "standard-setuid-v1"
        private const val DEB_INSTALLER_ASSETS_VERSION = "deb-installer-assets-v2"
        private const val USER_DIRECTORIES_VERSION = "linuxhub-user-directories-v1"
        private const val MESA_GPU_ASSET = "offline/mesa-for-android-container_27.0.0-devel-20261025-r3_ubuntu_noble_arm64.tar"
        private const val MESA_GPU_SHA256 = "d73e7c5c3d44f1c884fd84e29518fb512d44609b1d3d8bf11dd147b7d941c0ec"
        private const val MESA_GPU_ASSET_SIZE = 10154634L
        private const val DESKTOP_WALLPAPER_ASSET = "desktop/ubuntu-wallpaper.png"
        private const val DESKTOP_WALLPAPER_SHA256 =
            "eccfc7e35f4fd517e101021453d8a044f05ecde550ebe8b13f85c3ced33a0c7a"
        /// 上一版随包发的默认壁纸（Husk 紫冠前那张 Ubuntu 紫）。只用来判断
        /// 「用户是不是没动过壁纸」，不是要留在包里。
        private const val DESKTOP_WALLPAPER_PREVIOUS_SHA256 =
            "75e190117dd5f5fa1dc5f51dd06b4d48624144266fccda945a9634b4165ffdbc"
        private const val DESKTOP_WALLPAPER_VERSION = "husk-default-2026-12-03-b"
        private const val FETCH_SCRIPT_ASSET = "desktop/doro-fetch.sh"
        private const val CONTAINER_ASSETS_MANIFEST_ASSET = "offline/container-assets.manifest"
        private const val CONTAINER_ASSETS_PACK_ASSET = "offline/container-assets.tar"
        private const val CONTAINER_ASSETS_STAGING_DIR = "container-assets-staging"
        private const val FASTFETCH_FILE = "fastfetch-linux-aarch64.deb"
        // 内置 CodeBuddy Code CLI：官方 npm 发行版（2.191.3），通过容器 Node.js 22 运行。
        // 官方 Linux arm64 原生包内置 Bun 1.4.4，在 Android 4.19/Husk 上会栈溢出；
        // npm 包不依赖内置 Bun。本地文件名用 .tgz 保留原归档且避免被自动解压。
        private const val CODEBUDDY_FILE = "codebuddy-npm-2.191.3.tgz"
        private const val CODEBUDDY_ASSET = "offline/codebuddy/$CODEBUDDY_FILE"
        private const val CODEBUDDY_SHA256 =
            "23cb5ba57eb1a99255760ac6d0d94cb5edba422fd123b02bc4e1f24252dd6bb1"
        private const val CODEBUDDY_ASSET_SIZE = 85379708L
        private const val CODEBUDDY_VERSION = "2.191.3"
        private const val CODEBUDDY_INSTALL_DIR = "/opt/codebuddy-code"
        private const val CODEBUDDY_ENTRY_PATH = "$CODEBUDDY_INSTALL_DIR/bin/codebuddy"
        private const val CODEBUDDY_LINK_PATH = "/usr/local/bin/codebuddy"
        private const val CODEBUDDY_RUNTIME_STAMP_PATH = "/usr/local/share/linuxhub/codebuddy-runtime"
        private const val CODEBUDDY_RUNTIME_STAMP_CONTENT =
            "@tencent-ai/codebuddy-code=2.191.3\nruntime=node22\n"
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
            CODEBUDDY_ASSET to CODEBUDDY_SHA256,
            LIBRSVG_COMMON_ASSET to LIBRSVG_COMMON_SHA256,
            OPENSSL_ASSET to OPENSSL_SHA256,
            CA_CERTIFICATES_ASSET to CA_CERTIFICATES_SHA256,
            GNOME_SOFTWARE_DEBS_ASSET to GNOME_SOFTWARE_DEBS_SHA256,
            SSH_SERVER_RUNTIME_ASSET to SSH_SERVER_RUNTIME_SHA256,
        )
    }
}

/** 独立应用窗口里的安卓 shell 客户端：连宿主桥，把字节对拷给 Shizuku 起的 /system/bin/sh。 */
private val ANDROID_SHELL_SCRIPT = """
#!/usr/bin/python3
import codecs, os, select, socket, sys, unicodedata

SOCK = "\0linuxhub-android-bridge"

def main():
    try:
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.connect(SOCK)
    except OSError as e:
        sys.stderr.write("android-shell: %s\n" % e)
        return 1
    s.sendall(b"shell\n")
    stdin_fd = sys.stdin.fileno()
    stdout_fd = sys.stdout.fileno()
    saved = None
    if os.isatty(stdin_fd):
        try:
            import termios
            saved = termios.tcgetattr(stdin_fd)
            attrs = termios.tcgetattr(stdin_fd)
            # 输入按 raw 处理（自己回显），但保留输出处理 OPOST|ONLCR：
            # Android 程序输出的 \n 必须被终端翻译成 CRLF，否则整屏输出会阶梯状斜着走。
            attrs[0] &= ~(termios.IGNBRK | termios.BRKINT | termios.PARMRK |
                          termios.ISTRIP | termios.INLCR | termios.IGNCR |
                          termios.ICRNL | termios.IXON)
            attrs[3] &= ~(termios.ECHO | termios.ECHONL | termios.ICANON |
                          termios.ISIG | termios.IEXTEN)
            attrs[2] &= ~(termios.CSIZE | termios.PARENB)
            attrs[2] |= termios.CS8
            attrs[6][termios.VMIN] = 1
            attrs[6][termios.VTIME] = 0
            termios.tcsetattr(stdin_fd, termios.TCSADRAIN, attrs)
        except Exception:
            saved = None

    def out(data):
        try:
            os.write(stdout_fd, data)
        except OSError:
            pass

    def width_of(bs):
        total = 0
        for ch in codecs.decode(bs, "utf-8", "replace"):
            total += 2 if unicodedata.east_asian_width(ch) in ("W", "F") else 1
        return total

    def erase(bs):
        w = width_of(bs)
        if w > 0:
            out(b"\b \b" * w)

    line = bytearray()
    history = []
    hpos = 0
    esc = 0
    last_cr = False

    def set_line(newline):
        nonlocal line, hpos
        erase(bytes(line))
        line = bytearray(newline)
        out(bytes(line))

    while True:
        try:
            r, _, _ = select.select([stdin_fd, s], [], [])
        except Exception:
            break
        if s in r:
            try:
                data = s.recv(65536)
            except OSError:
                break
            if not data:
                break
            out(data)
        if stdin_fd in r:
            try:
                data = os.read(stdin_fd, 65536)
            except OSError:
                break
            if not data:
                break
            for b in data:
                if esc == 1:
                    if b in (0x5b, 0x4f):
                        esc = 2
                    else:
                        esc = 0
                    continue
                if esc == 2:
                    esc = 0
                    if b == 0x41 and history:
                        hpos = max(0, hpos - 1)
                        set_line(history[hpos])
                    elif b == 0x42:
                        if hpos < len(history) - 1:
                            hpos += 1
                            set_line(history[hpos])
                        elif hpos == len(history) - 1:
                            hpos = len(history)
                            set_line(b"")
                    continue
                if b == 0x1b:
                    esc = 1
                    continue
                if b in (0x0d, 0x0a):
                    if b == 0x0a and last_cr:
                        last_cr = False
                        continue
                    last_cr = b == 0x0d
                    out(b"\r\n")
                    cmd = bytes(line)
                    line = bytearray()
                    if cmd.strip():
                        history.append(cmd)
                    hpos = len(history)
                    try:
                        s.sendall(cmd + b"\n")
                    except OSError:
                        return 0
                    continue
                last_cr = False
                if b in (0x7f, 0x08):
                    if line:
                        j = len(line) - 1
                        while j > 0 and (line[j] & 0xc0) == 0x80:
                            j -= 1
                        tail = bytes(line[j:])
                        del line[j:]
                        erase(tail)
                    continue
                if b == 0x03:
                    out(b"^C\r\n")
                    line = bytearray()
                    hpos = len(history)
                    continue
                if b == 0x15:
                    erase(bytes(line))
                    line = bytearray()
                    hpos = len(history)
                    continue
                if b == 0x04:
                    if not line:
                        break
                    continue
                if b == 0x0c:
                    out(b"\x1b[2J\x1b[H")
                    out(bytes(line))
                    continue
                if b == 0x09:
                    continue
                if b < 0x20:
                    continue
                line.append(b)
                out(bytes((b,)))
    if saved is not None:
        try:
            import termios
            termios.tcsetattr(stdin_fd, termios.TCSADRAIN, saved)
        except Exception:
            pass
    return 0

sys.exit(main())
""".trimIndent() + "\n"
