package com.doro.terminal.shell.linux

import androidx.annotation.StringRes
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

data class TerminalLaunchSpec(
    val shellPath: String,
    val workingDirectory: String,
    val arguments: Array<String>,
    val environment: Array<String>
)

data class CommandExecutionResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean,
    val truncated: Boolean,
    val durationMs: Long
)

/**
 * A profile is the user's selected vendor route. AUTO is resolved once during
 * initialization; the resolved profile is persisted so an APK update does not
 * silently change an already validated GPU path.
 */
enum class GpuProfile(val id: String, @StringRes val labelRes: Int) {
    AUTO("auto", R.string.models_gpu_profile_auto),
    QUALCOMM("qualcomm", R.string.models_gpu_profile_qualcomm),
    MEDIATEK("mediatek", R.string.models_gpu_profile_mediatek),
    SOFTWARE("software", R.string.models_gpu_profile_software);

    val label: String get() = tr(labelRes)

    companion object {
        fun fromId(value: String?): GpuProfile =
            entries.firstOrNull { it.id == value?.trim()?.lowercase() } ?: AUTO
    }
}

data class ContainerConfig(
    val distribution: String = "ubuntu",
    val version: String = "24.04",
    val username: String,
    val gpuProfile: GpuProfile = GpuProfile.AUTO,
    val initialized: Boolean = true
)

enum class InitializationStep(val progress: Int) {
    EXTRACT_SYSTEM(10),
    // 解包占整轮 12→78，后面这一步从 80 起，进度模型和真实耗时一致
    CREATE_CONTAINER(80),
    CREATE_USER(90),
    /// 内置编程 Agent 安装步骤。枚举名保留 INSTALL_CLAUDE_CLI 以兼容旧
    /// initialization.properties，现在实际安装的是 CodeBuddy Code CLI。
    INSTALL_CLAUDE_CLI(92),
    CONFIGURE_SUDO(93),
    INITIALIZE_ENVIRONMENT(96),
    SAVE_CONFIGURATION(99)
}

data class InitializationProgress(
    val step: InitializationStep,
    val message: String,
    val percent: Int = step.progress,
    val fraction: Float? = null,
    val tasks: List<InstallationTaskProgress> = emptyList(),
)

enum class InstallationTaskStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED,
    TIMEOUT,
}

data class InstallationTaskProgress(
    val key: String,
    val label: String,
    val status: InstallationTaskStatus = InstallationTaskStatus.PENDING,
    val detail: String = "",
    val updatedAtMs: Long = 0L,
    val idleTimeoutSeconds: Int = 180,
)

data class InitializationState(
    val username: String,
    val components: Set<InstallComponent>,
    val gpuProfile: GpuProfile = GpuProfile.AUTO,
    val completedStep: InitializationStep? = null,
    val failedMessage: String? = null
)

enum class InstallComponent(
    @StringRes val labelRes: Int,
    @StringRes val categoryRes: Int,
    val required: Boolean = false,
    val defaultSelected: Boolean = false,
    val supported: Boolean = true,
    val packages: List<String> = emptyList()
) {
    UBUNTU(R.string.models_component_ubuntu, R.string.models_category_base, required = true, defaultSelected = true),
    SUDO(R.string.models_component_sudo, R.string.models_category_base, required = true, defaultSelected = true, packages = listOf("sudo")),
    APT(R.string.models_component_apt, R.string.models_category_base, required = true, defaultSelected = true),
    GIT(R.string.models_component_git, R.string.models_category_base, packages = listOf("git")),
    PYTHON(R.string.models_component_python, R.string.models_category_base, packages = listOf("python3", "python3-pip", "python3-venv")),
    CHINESE(R.string.models_component_chinese, R.string.models_category_base, defaultSelected = true, packages = listOf("locales", "language-pack-zh-hans", "language-pack-gnome-zh-hans", "fonts-noto-cjk")),
    RUSSIAN(R.string.models_component_russian, R.string.models_category_base, defaultSelected = true, packages = listOf("locales", "language-pack-ru", "language-pack-gnome-ru", "hunspell-ru")),

    DESKTOP(R.string.models_component_desktop, R.string.models_category_desktop, defaultSelected = true),
    GNOME(R.string.models_component_gnome, R.string.models_category_builtin, packages = listOf("gnome-shell", "mutter", "libmutter-14-0", "gnome-session", "gnome-settings-daemon", "gnome-control-center")),
    X11(R.string.models_component_x11, R.string.models_category_builtin, packages = listOf("dbus-x11", "x11-xserver-utils", "xterm")),
    PULSEAUDIO(R.string.models_component_pulseaudio, R.string.models_category_builtin, packages = listOf("pulseaudio")),
    FILE_MANAGER(R.string.models_component_file_manager, R.string.models_category_builtin, packages = listOf("nautilus", "gnome-text-editor")),
    CHROME(R.string.models_component_chrome, R.string.models_category_builtin_apps),

    OLLAMA(R.string.models_component_ollama, R.string.models_category_ai, supported = false),
    LLAMA_CPP(R.string.models_component_llama_cpp, R.string.models_category_ai, supported = false),
    PYTHON_AI(R.string.models_component_python_ai, R.string.models_category_ai, packages = listOf("python3-numpy", "python3-scipy", "python3-pandas", "python3-sklearn")),
    GPU(R.string.models_component_gpu, R.string.models_category_ai, supported = false),
    JUPYTER(R.string.models_component_jupyter, R.string.models_category_ai, packages = listOf("jupyter-notebook")),

    WPS(R.string.models_component_wps, R.string.models_category_office, supported = false),
    WECHAT(R.string.models_component_wechat, R.string.models_category_office, supported = false),
    VSCODE(R.string.models_component_vscode, R.string.models_category_office, supported = false),

    NODE(R.string.models_component_node, R.string.models_category_dev, packages = listOf("nodejs", "npm")),
    JAVA(R.string.models_component_java, R.string.models_category_dev, packages = listOf("default-jdk")),
    GCC(R.string.models_component_gcc, R.string.models_category_dev, packages = listOf("build-essential")),
    CMAKE(R.string.models_component_cmake, R.string.models_category_dev, packages = listOf("cmake")),
    RUST(R.string.models_component_rust, R.string.models_category_dev, packages = listOf("rustc", "cargo")),
    GO(R.string.models_component_go, R.string.models_category_dev, packages = listOf("golang-go"));

    val label: String get() = tr(labelRes)
    val category: String get() = tr(categoryRes)
}
