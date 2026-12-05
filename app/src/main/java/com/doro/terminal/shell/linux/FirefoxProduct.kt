package com.doro.terminal.shell.linux

/**
 * 产品浏览器：Firefox。
 *
 * 为什么不是 Chrome：会话只有一个显示后端 Wayland，这份 Mesa 只导出
 * OpenGL ES 3.2（桌面 GL 4.x 一律 `EGL_BAD_MATCH`）。Chromium 只认 ANGLE，
 * ANGLE-GL 需要桌面 GL，`--use-angle=vulkan` 又要 PanVK 目前没有的 Vulkan
 * 扩展，GPU 进程一启动就 SIGSEGV。Firefox 走原生 EGL/GLES，也就是
 * zink → PanVK → Mali 这条已经真机验证过的链，所以它是当前唯一可用的浏览器。
 *
 * 资产是 Mozilla 官方 `linux-aarch64` 二进制包原样放入，未改一行代码：
 * Vendor=Mozilla / Version=161.0 / BuildID=20261118180411。
 *
 * 安装必须在 guest 内做（需要 GNU tar + xz，宿主只有 toybox tar），因此
 * 这里只负责把资产和脚本铺到 `/tmp/doro-firefox`，再执行 install.sh。
 */
internal object FirefoxProduct {
    private const val ASSET_ROOT = "firefox"

    const val ARCHIVE_FILE = "firefox-161.0-linux-aarch64-zh-CN.tar.xz"
    /** 暂存到 guest /tmp 时用的固定名，install.sh 里写死的就是它。 */
    const val STAGED_ARCHIVE = "firefox.tar.xz"
    const val ARCHIVE_ASSET = "offline/$ASSET_ROOT/$ARCHIVE_FILE"
    const val ARCHIVE_SIZE = 84_556_472L
    const val ARCHIVE_SHA256 =
        "5fe65ed24bf02d0a46a78a814548da8e7f6340eecf410ff4607bbd3f0e4a5096"

    /** 版本 + 资产指纹一起进标记，换包自动重装。 */
    val VERSION_TAG: String = "firefox-161.0-$ARCHIVE_SHA256"

    const val BINARY_PATH = "opt/firefox/firefox"
    const val STAGE_DIR = "tmp/doro-firefox"
    const val MARKER_FILE = ".doro-firefox-version"
    /** 媒体库链接 + 必需 prefs 的修复标记。只对已装好的旧容器补一次。 */
    const val MEDIA_MARKER_FILE = ".doro-firefox-media-v1"
    const val CHROME_MARKER_FILE = ".doro-chrome-removed-v1"
    /**
     * 「去掉 sh 壳」的迁移标记。
     *
     * 0.0.39 之前 `firefox-bin` 是一层 sh 壳（export 关沙箱变量 + unset 悬空
     * DISPLAY + 塞 `-profile`），真 ELF 被改名成 `firefox-bin.real`。这套规则现在
     * 全部由加载器在 execve 里做（gpuenv / execpolicy），壳只剩坏处：它只能保证
     * 「经过它的入口」拿到环境，而 Firefox 自己生成的 `userapp-*.desktop` 直指
     * 二进制，必然绕过。这里按“文件状态 + 标记”把老容器迁回来，幂等。
     */
    const val NOSHELL_MARKER_FILE = ".doro-firefox-noshell"
    const val NOSHELL_TAG = "no-shell-v2"

    /** 安装脚本与它依赖的小文件，全部随 APK 发布。 */
    val stageFiles = listOf(
        "install.sh",
        "firefox.desktop",
        "user.js",
        "userChrome.css",
    )

    fun assetFor(name: String): String = "$ASSET_ROOT/$name"

    /**
     * 媒体解码的落地修复。
     *
     * 起因（真机证据）：网页里所有视频都报「没有找到支持的视频格式」，
     * `MediaFormatReader::OnDemuxerInitDone: No supported decoder for video track`。
     * 解封装是好的，缺的是解码器——`libmozavcodec.so`/`libmozavutil.so` 依赖同目录的
     * `libgkcodecs.so`，三个库按裸名互相查找；husk 的加载器不会替 Firefox 解
     * `$ORIGIN`，于是 PDMFactory 一个解码器都拿不到。补三条链接即可。
     *
     * 第二条：解码若走 Utility 进程，那个进程在本环境里一起就被 SIGSYS 打死
     * （`Couldn't create decoder in Utility Generic process`），所以 prefs 里
     * 关掉 Utility/RDD 通道、允许音频在内容进程内解码，并关闭内核侧 seccomp。
     *
     * 已装好的容器不会重跑 install.sh（版本标记一致），所以单独一步、单独标记。
     */
    fun mediaFixScript(): String = """
        set -eu
        for lib in libgkcodecs.so libmozavcodec.so libmozavutil.so; do
            if [ -e "/opt/firefox/${'$'}lib" ]; then
                ln -sfn "/opt/firefox/${'$'}lib" "/usr/lib/aarch64-linux-gnu/${'$'}lib"
            fi
        done
        prefs=/opt/firefox/doro-profile/user.js
        if [ -f "${'$'}prefs" ]; then
            add() {
                grep -Fq "${'$'}1" "${'$'}prefs" || printf '%s\n' "${'$'}1" >> "${'$'}prefs"
            }
            add 'user_pref("security.sandbox.content.level", 0);'
            add 'user_pref("security.sandbox.rdd.level", 0);'
            add 'user_pref("security.sandbox.socket.level", 0);'
            add 'user_pref("security.sandbox.gpu.level", 0);'
            add 'user_pref("media.rdd-process.enabled", false);'
            add 'user_pref("media.rdd-ffmpeg.enabled", false);'
            add 'user_pref("media.utility-process.enabled", false);'
            add 'user_pref("media.allow-audio-non-utility", true);'
            add 'user_pref("media.cubeb.sandbox", false);'
        fi
        exit 0
    """.trimIndent() + "\n"

    /**
     * 把 sh 壳从容器里撤掉的落地步骤（给 0.0.39 之前初始化过的容器补一次）。
     *
     * 目的：让 `firefox-bin` 回到真正的 ELF，并让桌面项指向 Mozilla 自带启动器。
     * 环境变量与命令行参数不在这里补——那是加载器的事，任何入口都跑不掉。
     * 脚本本身幂等：重复跑不会破坏已迁移的树。
     */
    fun deShellScript(): String = """
        set -eu
        stage=/tmp/doro-firefox.desktop
        bin=/opt/firefox/firefox-bin
        real=/opt/firefox/firefox-bin.real
        if [ ! -f /opt/firefox/firefox ]; then exit 0; fi
        # 还是壳（文本且首行是 #!）就删掉，把真 ELF 换回来。
        if [ -f "${'$'}bin" ] && [ "${'$'}(head -c 2 "${'$'}bin" 2>/dev/null || true)" = "#!" ]; then
            rm -f "${'$'}bin"
        fi
        if [ -f "${'$'}real" ] && [ ! -f "${'$'}bin" ]; then
            mv -f "${'$'}real" "${'$'}bin"
        fi
        if [ -f "${'$'}bin" ]; then chmod 0755 "${'$'}bin"; fi
        rm -f /usr/local/bin/doro-firefox
        # 桌面项统一指向 Mozilla 自带启动器；资产里那份是唯一真源。
        if [ -f "${'$'}stage" ]; then
            install -d -m 0755 /usr/share/applications
            install -m 0644 "${'$'}stage" /usr/share/applications/firefox.desktop
            rm -f "${'$'}stage"
        fi
        exit 0
    """.trimIndent() + "\n"

    /**
     * 老 Chrome 的残留清理。`app/` 那层 Gradle 壳早就删了，但容器里可能还留着
     * 上一版初始化装进去的 `/opt/google/chrome`、`doro-chrome`、桌面项和图标。
     * 幂等，跑一次写标记。
     */
    fun removeLegacyChromeScript(): String = """
        set -eu
        rm -rf /opt/google
        rm -f /usr/local/bin/google-chrome
        rm -f /usr/local/bin/doro-chrome
        rm -f /usr/share/applications/google-chrome.desktop
        rm -f /usr/share/applications/com.google.Chrome.desktop
        for home in /home/*; do
            if [ -d "${'$'}home" ]; then
                rm -f "${'$'}home/.local/share/applications/google-chrome.desktop"
                rm -f "${'$'}home/Desktop/google-chrome.desktop"
            fi
        done
        for icon in /usr/share/icons/hicolor/*/apps/google-chrome.png; do
            if [ -e "${'$'}icon" ]; then rm -f "${'$'}icon"; fi
        done
        for icon in /usr/share/icons/hicolor/*/apps/google-chrome.svg; do
            if [ -e "${'$'}icon" ]; then rm -f "${'$'}icon"; fi
        done
        rm -f /usr/local/lib/libgbm-husk.so
        exit 0
    """.trimIndent() + "\n"
}
