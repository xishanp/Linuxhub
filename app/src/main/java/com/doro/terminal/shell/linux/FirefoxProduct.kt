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
    /** firefox-bin 兼容壳的标记。壳被重装（rm -rf /opt/firefox）后会自动重打。 */
    const val SHIM_MARKER_FILE = ".doro-firefox-shim"
    const val SHIM_TAG = "firefox-bin-shim-v1"

    /** 安装脚本与它依赖的小文件，全部随 APK 发布。 */
    val stageFiles = listOf(
        "install.sh",
        "doro-firefox",
        "firefox-bin-shim",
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
     * `firefox-bin` 兼容壳的落地步骤（给已经初始化过的容器补一次）。
     *
     * 为什么要单独一步：install.sh 只在版本标记不一致时跑，而壳是产品修复而不是
     * 资产升级，老容器不会重跑 install.sh。这里按“文件状态 + 标记”判断，幂等：
     * 壳被重装覆盖掉（`rm -rf /opt/firefox`）之后，`.real` 不存在，会自动重打。
     *
     * 脚本本体是 APK 里的 `assets/firefox/firefox-bin-shim`，不在这里再抄一份，
     * 避免两处内容漂移。调用方先把它 copyAsset 到 `/tmp/doro-firefox-shim`。
     */
    fun shimFixScript(): String = """
        set -eu
        stage=/tmp/doro-firefox-shim
        bin=/opt/firefox/firefox-bin
        real=/opt/firefox/firefox-bin.real
        test -f "${'$'}stage"
        test -f /opt/firefox/firefox
        if [ ! -f "${'$'}real" ]; then
            if [ -f "${'$'}bin" ]; then mv -f "${'$'}bin" "${'$'}real"; fi
        fi
        test -f "${'$'}real"
        install -m 0755 "${'$'}stage" "${'$'}bin"
        rm -f "${'$'}stage"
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
