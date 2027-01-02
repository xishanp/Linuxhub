package com.doro.terminal.shell.linux

import android.os.Build
import android.util.Log

import android.system.Os
import android.system.OsConstants
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import java.io.File
import java.security.MessageDigest

/** Guest-visible host identity; keep the lowercase h to match the repository name. */
internal const val LINUXHUB_HOSTNAME = "Linuxhub"

/** `Adreno825` / `Adreno (TM) 825` / `adreno-825` 都归到 `adreno825`。 */
internal fun huskNormalizeGpuModel(model: String): String =
    model.lowercase().filter { it.isLetterOrDigit() }.replace("tm", "")

/**
 * 按芯片 GPU 补丁表 —— 与 Husk `runtime/crates/gpu-env` 的 `CHIP_PATCHES` 保持一致。
 * 只有命中型号（以及最低 Android SDK）才追加，不按应用写特判。
 *
 * [androidSdk] 是 `Build.VERSION.SDK_INT`；guest 内读不到 Build，因此由 App 侧判定，
 * 并把 Android SDK 与 GPU 型号落盘给 Rust/loader 使用。
 */
internal fun huskChipPatchLines(gpuModel: String, androidSdk: Int): List<String> {
    val model = huskNormalizeGpuModel(gpuModel)
    if (model.isBlank()) return emptyList()
    val out = mutableListOf<String>()
    // H67：825 的 gmem/sysmem 参数上游与 mesa-tu8 都没在实机验过，横屏 2362x1080
    // 下最左 ~65px 会出现整屏高的半透明脏柱 + 圆角黑块，把 dock 整列挡住；
    // 关掉 GMEM 平铺（sysmem）后症状完全消失。代价是失去 GMEM 加速，故只对 825 生效。
    if (model.contains("adreno825")) out += "!TU_DEBUG=sysmem"
    // 骁龙 8 Gen 2（Adreno 740）：Android 15（API 35）及以上的新固件系统驱动会设置
    // TPL1_DBG_ECO_CNTL1.TP_UBWC_FLAG_HINT，而 Turnip 对 a740 默认关闭该 hint
    // （对齐旧 v6xx 系统驱动）。两边不一致时，系统小窗/状态栏等 GPU 合成场景会闪屏。
    // 开启后与系统驱动对齐。
    if (model.contains("adreno740") && androidSdk >= 35) {
        out += "!FD_DEV_FEATURES=enable_tp_ubwc_flag_hint=1"
    }
    return out
}

/**
 * The Husk runtime: our own loader + path shim (see the Husk repository) used in
 * place of `libproot.so`.
 *
 * How the guest contract differs from a proot container, in one place:
 *
 *  - `-r <rootfs>` becomes `NR_ROOTFS`; `PROOT_LOADER` becomes `NR_LD`. Both must
 *    be re-stated after every environment reset (`env -i`, `su`, `login`),
 *    because the shim finds the guest root *only* through `NR_ROOTFS`. Missing
 *    either one looks like "the shim stopped working": the parent resolves guest
 *    paths, the child falls back to the host.
 *  - `-0` + `su - <user>` becomes `NR_FAKE_UID`/`NR_FAKE_GID`: the shim reports
 *    the guest identity, so a login shell as a normal user needs no `su` at all
 *    (and `su` is in fact broken here: libpam returns PAM_SYSTEM_ERR, see the
 *    Husk repo's evidence 129).
 *  - `-b /dev -b /proc -b /sys` and the compat-file binds are gone: the shim
 *    synthesises those itself.
 *  - `--link2symlink` is gone: the shim's link() falls back to a copy.
 *  - guest-only share directories (`/run/doro-audio`, `/run/doro-desktop`,
 *    `/tmp/.X11-unix`) are made real *inside the rootfs* instead of being
 *    bound from the app's private dir. Both sides then agree on one path.
 *
 * The loader takes the program name as a *relative* path (`usr/bin/env`), so the
 * process has to start with the rootfs as its working directory.
 */
class HuskRuntime(
    private val rootfsDir: File,
    private val baseDir: File,
    /**
     * 一个纯文本文件，内容就是 `NR_PERF_CACHE` 的值（位掩码：1=cwd、2=fd->路径、
     * 4=父目录、7=全开、0=全关）。放在应用外部目录，`adb push` 就能改，
     * 用来在**同一台机、同一个容器**上逐层定位新容器首帧的 139，不用重打包。
     */
    private val cacheFlagsFile: File? = null,
) {

    companion object {
        private const val TAG = "HuskRuntime"
        const val LOADER_ASSET = "husk/arm64-v8a/libld.so"
        const val USERMGR_ASSET = "husk/arm64-v8a/husk-usermgr"
        const val LIBC_ASSET = "husk/arm64-v8a/libc.so.6"
        const val LDCONFIG_ASSET = "husk/arm64-v8a/husk-ldconfig"
        const val SU_ASSET = "husk/arm64-v8a/husk-su"
        const val HUSK_INIT_ASSET = "husk/arm64-v8a/husk-init"
        const val HUSK_SESSION_INIT_ASSET = "husk/arm64-v8a/husk-session-init.sh"
        const val SERVICES_CONF_TEMPLATE_ASSET = "husk/arm64-v8a/services.conf.example"
        const val GST_PIPEWIRE_ASSET = "husk/arm64-v8a/libgstpipewire.so"
        const val V4L2_BRIDGE_ASSET = "husk/arm64-v8a/libhusk_v4l2.so"
        /** 预热完成标记：存在 = 这个容器已经成功起过一次桌面，可以放开缓存。 */
        const val CACHE_WARM_MARKER = "cache-warm.marker"
        /** 预热刚完成、但当前这个桌面还是关缓存跑的，提示用户重开一次。 */
        const val CACHE_RESTART_HINT = "cache-restart-hint.marker"
        const val VERSION = "0.0.65"
        private const val ASSET_REVISION = "husk-runtime-$VERSION-20270102-r241"

        /** 预热标记里写的"这批资产"的标识。loader 换代后必须重走一次关缓存的首启。 */
        fun cacheWarmStamp(): String = ASSET_REVISION

        /**
         * 预热标记是否对**这一批资产**有效。
         *
         * 旧标记写的是 `"1"`，只要文件在就算"已热"。换代之后（比如 loader 从
         * 6ca596b0 换到 c70886c6）沿用旧标记，会让新 loader 第一次启动就三层全开，
         * 而"全新容器首启 + 全开 = 139"是实测过的。所以标记里要带这次换代的标识：
         * 对不上就当没预热，首启关缓存跑一次，跑完再落新标记。
         */
        fun cacheWarmValid(baseDir: File): Boolean {
            val f = File(baseDir, CACHE_WARM_MARKER)
            if (!f.isFile) return false
            val stamp = runCatching { f.readText().trim() }.getOrNull() ?: return false
            return stamp == ASSET_REVISION
        }

        const val LOADER_SHA256 = "22f0645da7c67b1a84d33608a96b9ef1aa121e1557ee75da95efce396cd86695"
        private const val LIBC_BASE_SHA256 = "fe5966a43e068ad7cb389c3affa069f4ee6f296e07d7ccc0398a23cfde4f0b7e"
        const val LIBC_PATCHED_SHA256 = "cf5c65f0823b33a62d332830f410df62b6574c4f052211a6af4e5b8e33509b4e"
        const val USERMGR_SHA256 = "24df40b9a2170e7b53ef1d7c48b474c17ca6a2a41d884ca386b20406643ef34e"
        const val LDCONFIG_SHA256 = "be694d3b85bb59596ced1da8ca96a67cc5bd72cd6b02bc486a0579baa4da437e"
        const val SU_SHA256 = "b5e69d409dfc6143ddc664fa68a3de5911683cb4c92994c23307eb7d93b199aa"
        const val HUSK_INIT_SHA256 = "3649566c0325987043a2b73a952449612abfbfcca17903aa38f582546e6265f8"
        const val HUSK_SESSION_INIT_SHA256 = "1009c1e3d77f1900d751871cd5bf4df771ab43ac757924b524650c0d7fbbf9b4"
        const val SERVICES_CONF_TEMPLATE_SHA256 = "49076dba4d50f8974387977387f452e6fc00ea2a5ce0812701ce2c83e69f42b2"
        const val GST_PIPEWIRE_SHA256 = "5baacf01e9a98f74a0d3fef88f8da16e9d6e54245b82e871a2b6844665ba7f01"
        const val V4L2_BRIDGE_SHA256 = "568b9f901fe4e4d672de2a55bb849cc996451020c5eb37c558ca8c211906e7a3"
        // 系统集成兼容壳（app/src/main/assets/husk/compat/，全部是用户态 shell 脚本）。
        // 见 installCompatWrappers：pkexec→husk-su、systemctl 兼容壳、policy-rc.d、who/loginctl。
        const val COMPAT_ASSET_DIR = "husk/compat"
        const val COMPAT_PKEXEC_SHA256 = "44dc78c22849eed164fb1c13e88f8b8396774c3b7b57de439fda47dd447fbecb"
        const val COMPAT_SYSTEMCTL_SHA256 = "84c9907c40845e98ebc5fe90aaf135e5445d755dbe7c1ed6549483820f7401c4"
        const val COMPAT_LOGINCTL_SHA256 = "1a138dd19cd735da9edec57edd678bda03b8a8b0994fbec4d53b6be670bc50ef"
        const val COMPAT_DETECT_VIRT_SHA256 = "fc2117dba2ae3e218e04e5b4575e338d73978c052a82db584ca854b4e94374f6"
        const val COMPAT_WHO_SHA256 = "ccc42e9c46e6e861230f4a37958ca1d12ef316326de678eaa68fa39894ffe7e2"
        const val COMPAT_POLICY_RC_D_SHA256 = "8123f07382ad9053aca9f2b1481066b2d270b3df7d1c069f85ebb457abd4917c"
        // 安装链缺了就会失败的 Ubuntu 发行版工具（源码同上，来自 noble arm64 官方包）：
        // aria2 1.37.0+debian-1build3（含 libaria2-0 与 libssh2-1t64 1.11.0）、libnotify-bin 0.8.3。
        // spark-store 的 aptss / ss-apt-fast 少了 aria2c 连 --dry-run 都直接退出。
        const val COMPAT_ARIA2C_SHA256 = "10f51aa30bbb9774f51de94164c3cad636c49c1124c73e46e0b7b5a45fef4492"
        const val COMPAT_LIBARIA2_SHA256 = "c00164560897060f615a85e912bbce60440286acffcc9630b1e027854adfacc5"
        const val COMPAT_LIBSSH2_SHA256 = "c4ec059d2d54c50cacf1a618a821625918bc1eeae26d82c2790b6bb2e2382485"
        const val COMPAT_NOTIFY_SEND_SHA256 = "21491085324f2859a9c5e6d60279b9f26185611cba7fe36b775ccdb88cbfd91b"
        // 第三方 .deb 的旧发行版 / Deepin 包名兼容垫片（dpkg 虚拟包，见
        // LinuxContainerManager.ensureDeepinCompatPackage）。星火商店里很多包按 Deepin 或旧
        // Ubuntu 打包，声明了 Ubuntu 24.04 已改名或不存在的依赖。这个小包只做 ABI 兼容的
        // 包名映射：Provides 旧名，并 Depends 真正提供同一能力/ABI 的 Ubuntu 包。
        //   libqt5qml-graphicaleffects -> qml-module-qtgraphicaleffects
        //   qtbase-abi-5-15-8          -> libqt5core5t64 (qtbase-abi-5-15-13)
        //   libsane                    -> libsane1
        //   libturbojpeg0              -> libturbojpeg
        // 不伪造真正缺失的库或服务，不改星火仓库、也不改第三方 .deb 本身。
        const val COMPAT_DEEPIN_DEB = "linuxhub-compat-deepin_2.0.0_all.deb"
        const val COMPAT_DEEPIN_PACKAGE = "linuxhub-compat-deepin"
        const val COMPAT_DEEPIN_DEB_SHA256 = "f8509b969d2de9202a96fd0b34d5e354e7b8209d2fd9e9cd989a0b299c783d24"
        /**
         * 我们自己构建的 mutter 46.2（带 WD/Anland 后端）产物。
         *
         * 为什么必须随 assets 一起发：离线包里只有 Ubuntu 的 mutter **deb**，
         * 初始化装完就是原版 46.2 —— 没有 WD 后端，`gnome-shell --wayland` 连不上
         * display.sock，桌面根本起不来。上次的教训就是「改动只在设备上」，
         * 初始化一跑就回退。这里把它变成 init 的一部分。
         *
         * 注意：私有库只能落在 mutter-14/ 子目录（Ubuntu 包清单就是这么写的）。
         * 早先构建脚本顺手也拷到了 /usr/lib/aarch64-linux-gnu/，同一 soname 两份，
         * gjs 经 typelib dlopen 时加载到第二份 → "cannot register existing type
         * 'ClutterActor'" → Shell 退出码 1。
         */
        private val mutterWdLibs = listOf(
            Triple("libmutter-14.so.0.0.0", "usr/lib/aarch64-linux-gnu",
                "a4dd349904d3e3d9510d286f2192a968ae122b7552f673d39f3c2ead14abf851"),
            Triple("libmutter-clutter-14.so.0.0.0", "usr/lib/aarch64-linux-gnu/mutter-14",
                "a3a7b24139b718b60d3426796631853535ec34d4e5b5f48abd020fb79c710ed7"),
            Triple("libmutter-cogl-14.so.0.0.0", "usr/lib/aarch64-linux-gnu/mutter-14",
                "1ce2fae22387c22c0fc6bd3519d572426f296f6ef1609b14653d1fe97a436439"),
            Triple("libmutter-cogl-pango-14.so.0.0.0", "usr/lib/aarch64-linux-gnu/mutter-14",
                "74ec910cb39e804bad179f6d75561537a3ef31c9ccc0df9877500edd1e38b6d9"),
            Triple("libmutter-mtk-14.so.0.0.0", "usr/lib/aarch64-linux-gnu/mutter-14",
                "f9a08912e3c5dda222643bb2ee6b5a67fea137b5387311b4a18ad2c340626c02"),
        )

        /**
         * 天玑（Mali / PanVK）的 Vulkan 驱动与 ICD。
         *
         * 为什么必须随 assets 发：这两份文件是设备内原生 aarch64 编出来的，
         * 只存在于当时那台机器的 rootfs 里。不随包走，换一台天玑机或重新初始化
         * 就会掉回 llvmpipe（软件渲染），桌面照样起来但帧率与观感全崩。
         * 高通侧同理：mesa 离线包里只带 freedreno，不带 panfrost，两边互不干扰。
         */
        private val maliVkFiles = listOf(
            Triple("libvulkan_panfrost_husk.so", "usr/lib/aarch64-linux-gnu",
                "1e4bce8849f6a78528273645bada7e6ca69364fc170e6bf5ac4896ba6fcca4b8"),
            Triple("husk_panvk_guest.json", "usr/share/vulkan/icd.d",
                "25f6ccd9662ada7072b43d87aaa45dcf9413519918a30d55679b60042afd0eae"),
        )

        /**
         * 新一代 Mali universal PanVK：一颗覆盖 v6–v14，arch v10 起默认使用。
         *
         * 旧驱动是"单档"实现（只对 G77/v9 调通）：型号表没有 G925（v13 会误报 G725）、
         * `case 11`（G715/G615，天玑9200/8300 系）落 default 直接硬拒。
         * 这一颗来自 zenithblue-oss/panvk-kbase-android `panvk-kbase-v26.3.1`，
         * glibc aarch64，带 xcb/xlib/wayland WSI；它的 DT_NEEDED 还需要 rootfs
         * 提供 libSPIRV-Tools.so 等运行库。SPIRV-Tools 单独随资产安装，详见
         * docs/vendor-panvk-newgen.md。
         *
         * 装它不动默认行为：gpu-env 仍指旧 ICD，只有会话启动脚本按 arch 切换
         * (GpuRuntimeEnvironment)。探针失败/认不出一律回旧路径。
         */
        private val newgenVkFiles = listOf(
            Triple("libvulkan_panfrost_newgen.so", "usr/lib/aarch64-linux-gnu",
                "063bcf0cacd6605458f01530e7fc4f4de43cda7d7a995d9518e1a6e38f5d0db6"),
            // 上游 glibc ICD 动态链接 libSPIRV-Tools.so；缺它会 dlopen 失败。
            // 由 Ubuntu 24.04 arm64 spirv-tools 2023.6~rc1-2 的静态库重建为
            // shared object，16K/64K 页对齐，见 docs/vendor-panvk-newgen.md。
            Triple("libSPIRV-Tools.so", "usr/lib/aarch64-linux-gnu",
                "079f334481513a281b73d982e019a98bf33cf733748acc10babe7ecc5230216c"),
            // 上游 ICD 是按 Wayland 1.24 / libxcb 1.17 编译的；Ubuntu 24.04
            // 原 rootfs 的 1.22/1.15 虽然有同名 SONAME，但缺
            // wl_fixes_interface、wl_display_create_queue_with_name、
            // xcb_dri3_import_syncobj_checked 等符号，dlopen 会直接失败。
            // 因此把这三份 ABI 兼容的较新运行库随驱动一起钉死安装。
            Triple("libwayland-client.so.0", "usr/lib/aarch64-linux-gnu",
                "71579a32aec5488db877ac97cef27b5e2abe5839c8aaba7747ea843d1bcdec11"),
            Triple("libxcb-dri3.so.0", "usr/lib/aarch64-linux-gnu",
                "4570e7ca83e089c71372812b736b4af3a11dfe1921ed9e0226a2bc520dc953b9"),
            Triple("libxcb-present.so.0", "usr/lib/aarch64-linux-gnu",
                "b0f5da60c75def9f56d66fbc471e6da0416679d3fb137774001c30d4f4b0c706"),
            Triple("husk_panvk_newgen.json", "usr/share/vulkan/icd.d",
                "a1d9852720bee373aa8f301cfb9f8deaafaf3c596844edccf7ce97019c5acc3e"),
            // 探针：优先读 kbase RAW_GPU_ID 得到 arch；arch>=10 时再用 --vk 实测候选 ICD 能否枚举设备。
            Triple("husk-gpu-probe", "usr/local/bin",
                "0958212591e69982d76b0a2ad55ae05afb69f9b1383fb8f766dd4526dd4086c9"),
        )

        /**
         * VA（视频硬解）资产。
         *
         * 四份都是设备内原生编译/适配出来的：离线包里没有 Ubuntu 的
         * gstreamer1.0-vaapi，husk 的 VA 驱动更是自己的产物。不随 assets 走，
         * 重新初始化就只剩软解，H61/H62 那套白做。
         *
         * 注意：**这一版只装文件，不改默认解码路线**。VA 解码链在 1080p
         * High profile 上还没验过，`vainfo` 目前仍会 segfault（H61 仍 OPEN），
         * 所以默认仍是软解；这里做的是 H62「资产入库」。
         */
        private val vaFiles = listOf(
            Triple("husk_drv_video.so", "usr/lib/aarch64-linux-gnu/dri",
                "5f4b0b673d1d328d981a786928963a0a5387a835ca71ff02fa76827ea4d1d82e"),
            Triple("libgstvaapi.so", "usr/lib/aarch64-linux-gnu/gstreamer-1.0",
                "1a62d20f205cbf02b6c5499639a0f22f9b04f42c0ea34b47607663df006cdbcb"),
            Triple("libva_node_shim.so", "usr/lib/aarch64-linux-gnu",
                "356941936418239a8b41bc5d54ef8b6b44e8f01cc14967aa0032abab83dc16f0"),
            Triple("vainfo", "usr/bin",
                "db14307a3723b8b1a86e173a649688cddd9ffc0035f241da1d9878b6198103b3"),
        )

        private val shadowTools =
            listOf("useradd", "groupadd", "usermod", "userdel", "groupdel", "chpasswd", "passwd", "chfn", "chsh")
        private val shadowToolDirs = listOf("usr/sbin", "usr/bin")
    }

    /** Extracted from the APK on first use. Absent file = no usable runtime. */
    val loader = File(baseDir, "husk/libld.so")

    /** Patched glibc used by the guest; shipped beside the loader. */
    val libc = File(rootfsDir, "usr/lib/aarch64-linux-gnu/libc.so.6")

    /** Kernel seccomp traps are recorded here by the embedded shim. */
    val sigsysLog = File(rootfsDir, "tmp/nr-sigsys.log")

    /** Guest-side directories a 2.0 session expects to exist. */
    // `/dev/shm` is POSIX shared memory: Android has no such directory, and the
    // shim maps the name into the guest root on purpose (see path-shim's
    // passthrough rules). proot used to bind the app's own tmp/shm there, so the
    // directory has to exist now that the bind is gone - without it every
    // shm_open() in the guest is ENOENT (evidence 146 §3).
    private val guestDirs = listOf("run", "run/doro-audio", "run/doro-desktop", "tmp", "tmp/.X11-unix", "dev/shm")

    /** The two directories Ubuntus's own loader searches by default. */
    private val libraryDirs = listOf(
        "lib/aarch64-linux-gnu",
        "usr/lib/aarch64-linux-gnu",
    )

    /**
     * Private library directories, used only when the guest has not told us its
     * own list yet.
     *
     * These four were added one at a time while chasing GNOME failures under
     * proot; they are exactly what `DT_RUNPATH` is supposed to provide, except
     * that glibc resolves RUNPATH inside the loader where nothing can interpose
     * (Husk evidence 139 §3.1). `husk-ldconfig --library-path-file` now reads
     * every RUNPATH the guest declares and writes it to [huskLibraryPathFile];
     * this list stays as a fallback for a rootfs where that has not run yet.
     */
    private val fallbackPrivateLibraryDirs = listOf(
        "usr/lib/aarch64-linux-gnu/systemd",
        "usr/lib/aarch64-linux-gnu/mutter-14",
        "usr/lib/gnome-shell",
        "usr/lib/aarch64-linux-gnu/gvfs",
    )

    /** Written by `husk-ldconfig --library-path-file`: guest-absolute dirs, one per line. */
    val huskLibraryPathFile = File(rootfsDir, "etc/ld.so.husk-path")

    val isPresent: Boolean
        get() = loader.isFile && loader.canExecute() && rootfsDir.isDirectory

    /**
     * Put the runtime where the session can execute it, and give the guest its
     * own account tools. Ubuntu's shadow tools cannot work in this SELinux
     * domain (`lckpwdf()` needs `link(2)`, which is refused; measured in the
     * Husk repo, evidence 111), so `useradd`-family names point at husk-usermgr.
     */
    fun ensureInstalled(
        copyAsset: (String, File) -> Unit,
        refreshGpuEnv: Boolean = true,
        refreshRuntimeAssets: Boolean = false,
    ) {
        synchronized(this) {
            val marker = File(baseDir, "husk/assets.version")
            val refresh = refreshRuntimeAssets || !marker.isFile ||
                marker.readText().trim() != ASSET_REVISION
            val loaderHash = sha256(loader)
            if (refresh || loaderHash != LOADER_SHA256) {
                loader.parentFile?.mkdirs()
                copyAsset(LOADER_ASSET, loader)
                loader.setExecutable(true, false)
                val installed = sha256(loader)
                check(installed == LOADER_SHA256) {
                    "Husk loader install failed: ${installed?.take(12)} != ${LOADER_SHA256.take(12)}"
                }
            }
            val sbin = File(rootfsDir, "usr/sbin")
            if (!sbin.isDirectory) return
            val bin = File(rootfsDir, "usr/bin").apply { mkdirs() }
            fun installVerifiedTool(
                asset: String,
                destination: File,
                expectedSha256: String,
                executable: Boolean = true,
            ) {
                val current = if (destination.isFile) sha256(destination) else null
                if (refresh || current != expectedSha256) {
                    destination.parentFile?.mkdirs()
                    copyAsset(asset, destination)
                    destination.setReadable(true, false)
                    if (executable) destination.setExecutable(true, false)
                    val installed = sha256(destination)
                    check(installed == expectedSha256) {
                        "Husk runtime asset mismatch: ${destination.name} " +
                            "${installed?.take(12)} != ${expectedSha256.take(12)}"
                    }
                }
            }
            // The installer keeps /usr/sbin and /usr/bin byte-identical. Older
            // APK versions refreshed only /usr/sbin, leaving stale absolute
            // /usr/bin/husk-* copies behind after an overwrite install.
            listOf(sbin, bin).forEach { dir ->
                installVerifiedTool(USERMGR_ASSET, File(dir, "husk-usermgr"), USERMGR_SHA256)
                installVerifiedTool(LDCONFIG_ASSET, File(dir, "husk-ldconfig"), LDCONFIG_SHA256)
                installVerifiedTool(SU_ASSET, File(dir, "husk-su"), SU_SHA256)
            }
            installVerifiedTool(HUSK_INIT_ASSET, File(bin, "husk-init"), HUSK_INIT_SHA256)
            installVerifiedTool(
                HUSK_SESSION_INIT_ASSET,
                File(baseDir, "husk/husk-session-init.sh"),
                HUSK_SESSION_INIT_SHA256,
            )
            val servicesExample = File(rootfsDir, "etc/husk/services.conf.example")
            installVerifiedTool(
                SERVICES_CONF_TEMPLATE_ASSET,
                servicesExample,
                SERVICES_CONF_TEMPLATE_SHA256,
                executable = false,
            )
            val servicesConf = File(rootfsDir, "etc/husk/services.conf")
            if (!servicesConf.isFile) {
                copyAsset(SERVICES_CONF_TEMPLATE_ASSET, servicesConf)
                servicesConf.setReadable(true, false)
                val installed = sha256(servicesConf)
                check(installed == SERVICES_CONF_TEMPLATE_SHA256) {
                    "Husk services.conf install failed: ${installed?.take(12)} != " +
                        SERVICES_CONF_TEMPLATE_SHA256.take(12)
                }
            }
            // The guest libc must be *ours*, never the distro's.
            //
            // The stock Ubuntu glibc issues two syscalls this device's
            // untrusted_app seccomp policy answers with SIGSYS:
            // set_robust_list(99) and clone3(435). The shim turns such a trap
            // into ENOSYS, glibc's fork() then returns it, and every fork in
            // the guest dies - the desktop never starts and the only symptom is
            // "/bin/sh: 1: Cannot fork" (measured 2026-11-28 on PLE110). Our
            // build drops both call sites, which is why the tree must carry it.
            //
            // So: compare against the shipped copy and install it whenever the
            // tree differs. The old code only acted when the tree hash was one
            // of two hardcoded values and otherwise kept the stock libc
            // silently, which is exactly how a freshly unpacked Ubuntu base
            // ended up with a runtime that could not fork.
            val libcHash = sha256(libc)
            Log.i(TAG, "ensureInstalled refresh=$refresh tree=${libcHash?.take(12)} " +
                "want=${LIBC_PATCHED_SHA256.take(12)} release=${glibcRelease(libc)}")
            if (libcHash != LIBC_PATCHED_SHA256) {
                // Our patch is built against glibc 2.39. Applying it to another
                // libc produces a guest that segfaults (install-husk.sh: "a tree
                // with the new libc and the old loader segfaults (exit 139)"),
                // so refuse loudly instead of guessing.
                val release = glibcRelease(libc)
                check(libcHash == null || release == "2.39") {
                    "guest libc is not glibc 2.39 (release=$release, sha=${libcHash?.take(12)}); " +
                        "refusing to install the Husk libc over an unknown libc"
                }
                libc.parentFile?.mkdirs()
                copyAsset(LIBC_ASSET, libc)
                libc.setExecutable(true, false)
                val installed = sha256(libc)
                check(installed == LIBC_PATCHED_SHA256) {
                    "Husk libc install failed: ${installed?.take(12)} != ${LIBC_PATCHED_SHA256.take(12)}"
                }
                Log.i(TAG, "ensureInstalled libc installed=${installed?.take(12)}")
            }
            // Keep the copy that install-husk.sh expects next to the loader.
            val libcBesideLoader = File(baseDir, "husk/libc.so.6")
            if (sha256(libcBesideLoader) != LIBC_PATCHED_SHA256) {
                libcBesideLoader.parentFile?.mkdirs()
                copyAsset(LIBC_ASSET, libcBesideLoader)
                libcBesideLoader.setReadable(true, false)
            }
            // Everything the loader injects into every guest process, GPU
            // included, is derived from etc/husk/gpu-env. It was previously
            // written only by install-husk.sh, which the app never runs, so a
            // UI-initialised tree had no gpu-env at all and the whole session
            // fell back to software rendering.
            // 驱动文件必须先落盘：writeGpuEnv 会按 ICD 清单决定家族，
            // 清单缺失时它直接抛，后面的安装步骤就全都跑不到（实测 17:50）。
            installMaliVk(copyAsset)
            if (refreshGpuEnv) {
                Log.i(TAG, "ensureInstalled gpu-env family=${writeGpuEnv()}")
            }
            installMutterWd(copyAsset, refresh)
            installVa(copyAsset)
            // /usr/sbin/ldconfig must never reach the distro's ldconfig.real:
            // it is *static*, so no GOT interposition can reach it, and this
            // device's untrusted_app seccomp policy answers its startup syscalls
            // with SIGSYS. Measured: the 2.0 initialisation, run from the UI on a
            // freshly unpacked Ubuntu base, died with "Bad system call" in the
            // very first guest command it issued (Husk evidence 137).
            // `su` must be ours as well. util-linux' su is dynamically linked,
            // so it does reach the shim, but it cannot change identity here: its
            // identity change runs `initgroups()` inside libc, whose setgroups()
            // never passes the GOT (measured: "runuser: cannot set groups:
            // Operation not permitted"), and its PAM stack answers
            // "su: System error". LinuxHub calls `su - <user> -c ...` in three
            // places while initialising, so this is on the init path.
            installSuWrappers()
            installCompatWrappers(copyAsset)
            installCompatTools(copyAsset)
            installLdconfigWrapper()
            installShadowTools()
            // Keep the V4L2 facade and GStreamer PipeWire plugin at the exact
            // pinned digests. The plugin is only replaced when the rootfs
            // already carries the distro plugin (mirrors install-husk.sh).
            val v4l2Bridge = File(rootfsDir, "usr/lib/aarch64-linux-gnu/libhusk_v4l2.so")
            installVerifiedTool(V4L2_BRIDGE_ASSET, v4l2Bridge, V4L2_BRIDGE_SHA256)
            val pipewirePlugin = File(
                rootfsDir,
                "usr/lib/aarch64-linux-gnu/gstreamer-1.0/libgstpipewire.so",
            )
            if (pipewirePlugin.isFile || refresh) {
                installVerifiedTool(GST_PIPEWIRE_ASSET, pipewirePlugin, GST_PIPEWIRE_SHA256)
            }
            if (refresh) {
                pruneStaleBackups()
                marker.parentFile?.mkdirs()
                marker.writeText("$ASSET_REVISION\n")
            }
            writeRuntimeIdentity()
        }
    }

    /** Machine-readable proof of the runtime actually installed by this APK. */
    private fun writeRuntimeIdentity() {
        runCatching {
            val identity = File(rootfsDir, "etc/husk/runtime-identity")
            identity.parentFile?.mkdirs()
            val content = buildString {
                appendLine("# husk runtime identity")
                appendLine("version=$VERSION")
                appendLine("assets=$ASSET_REVISION")
                appendLine("loader_sha256=$LOADER_SHA256")
                appendLine("libc_sha256=$LIBC_PATCHED_SHA256")
                appendLine("usermgr_sha256=$USERMGR_SHA256")
                appendLine("ldconfig_sha256=$LDCONFIG_SHA256")
                appendLine("su_sha256=$SU_SHA256")
                appendLine("husk_init_sha256=$HUSK_INIT_SHA256")
                appendLine("pipewire_plugin_sha256=$GST_PIPEWIRE_SHA256")
                appendLine("v4l2_bridge_sha256=$V4L2_BRIDGE_SHA256")
            }
            if (!identity.isFile || identity.readText() != content) identity.writeText(content)
        }.onFailure { Log.w(TAG, "runtime identity write failed: ${it.message}") }
    }

    /**
     * `release version 2.39` from the libc banner, or null when the file is
     * absent or is not a glibc. The banner is plain ASCII inside `.rodata`; one
     * full read is cheaper than parsing ELF section headers, and this only runs
     * when the tree's libc is not already the one we ship.
     */
    private fun glibcRelease(file: File): String? {
        if (!file.isFile) return null
        val text = runCatching { String(file.readBytes(), Charsets.ISO_8859_1) }.getOrNull() ?: return null
        val at = text.indexOf("release version ")
        if (at < 0) return null
        // The banner reads "release version 2.39." - the sentence's own full
        // stop is not part of the version.
        val release = text.substring(at + "release version ".length)
            .takeWhile { it.isDigit() || it == '.' }
            .trimEnd('.')
        return release.ifBlank { null }
    }

    /**
     * Write `etc/husk/gpu-env`: the file the loader turns into environment
     * variables for *every* guest process — login shells, `env -i`, forked
     * children, GNOME Shell itself.
     *
     * It mirrors the GPU half of Husk's `install-husk.sh` (2b-3) because the app
     * is the only installer a UI-initialised tree ever sees: that script is not
     * run on the App path, so a freshly initialised tree had no `gpu-env` at all
     * and every session silently fell back to llvmpipe (measured 2026-11-28:
     * `stage=exec-shell ... gpu=software`).
     *
     * The first line records the GPU family. The loader only injects an ICD that
     * matches the family, so a rootfs moved to another GPU does not get a
     * foreign driver.
     */
    fun writeGpuEnv(): String {
        val gpuModel = readGpuModel()
        // Android API level 落盘：guest 里没有 Build，Rust 的 gpu-env 表按这个文件
        // 判定「Android 15+」条件（与 huskChipPatchLines 保持一致）。
        runCatching {
            File(rootfsDir, "etc/husk/android-sdk").apply { parentFile?.mkdirs() }
                .writeText("${Build.VERSION.SDK_INT}\n")
        }
        val icdDir = File(rootfsDir, "usr/share/vulkan/icd.d")
        val libDir = File(rootfsDir, "usr/lib/aarch64-linux-gnu")
        fun icd(name: String) = File(icdDir, name).takeIf { it.isFile }?.let { "/usr/share/vulkan/icd.d/$name" }

        val panfrost = listOf(
            "libvulkan_panfrost_husk.so",
            "libvulkan_panfrost.so",
            "libvulkan_panfrost_newgen.so",
        ).firstOrNull { File(libDir, it).isFile }
        val panvkIcd = listOf(
            "libvulkan_panfrost_husk.so" to "husk_panvk_guest.json",
            "libvulkan_panfrost_newgen.so" to "husk_panvk_newgen.json",
            "libvulkan_panfrost.so" to "panfrost_icd.json",
        ).firstNotNullOfOrNull { (library, manifest) ->
            if (File(libDir, library).isFile) icd(manifest) else null
        }
        // The Turnip we build for kgsl lands as libvulkan_freedreno.so; the
        // distro's own freedreno driver enumerates no device on kgsl, so its
        // manifest is only a last resort before giving up.
        val freedreno = listOf("libvulkan_freedreno_husk.so", "libvulkan_freedreno.so")
            .firstOrNull { File(libDir, it).isFile }

        /* 两条链共用同一份 rootfs，两个 Vulkan 驱动可能同时存在（高通装 freedreno、
         * 天玑装 panfrost）。只看「文件在不在」会把高通误判成 Mali：全 APK 一套资产，
         * 谁的库先落到盘上就选谁。所以先用设备身份定家族，节点其次，文件存在性垫底。 */
        val identity = DeviceGpuProbe.hardwareIdentity()
        val identityMali = identity.contains("mali", true) ||
            identity.contains("mediatek", true) || identity.contains("mtk", true)
        val identityQcom = identity.contains("adreno", true) ||
            identity.contains("qualcomm", true) || identity.contains("qti", true)
        val maliNode = File("/dev/mali0").exists()
        val kgslNode = File("/dev/kgsl-3d0").exists()
        val preferMali = when {
            identityMali -> true
            identityQcom -> false
            maliNode && !kgslNode -> true
            kgslNode && !maliNode -> false
            else -> panfrost != null
        }

        val family: String
        val lines = mutableListOf<String>()
        when {
            preferMali && panfrost != null -> {
                family = "mali-kbase"
                val selected = panvkIcd
                check(selected != null) {
                    "$panfrost is present but no Husk PanVK ICD manifest is in usr/share/vulkan/icd.d; " +
                        "the session would silently fall back to llvmpipe"
                }
                lines += "VK_ICD_FILENAMES=$selected"
                lines += "VK_DRIVER_FILES=$selected"
                // Shared hardware route: Zink -> PanVK -> kbase. Never rewrite
                // this to swrast/llvmpipe when a probe is inconclusive.
                lines += "!MESA_LOADER_DRIVER_OVERRIDE=zink"
                lines += "!GALLIUM_DRIVER=zink"
                lines += "-LIBGL_ALWAYS_SOFTWARE"
                lines += "MESA_GLES_VERSION_OVERRIDE=3.2"
                lines += "PANVK_DXVK_COMPAT=0"
                lines += "GSK_RENDERER=cairo"
                // Oldgen (Mali arch <= 9) uses the shared legacy PanVK ICD.
                // PanVK refuses vkCreateInstance without this opt-in; keep it
                // in the one shared result so every session inherits the same
                // driver decision instead of re-selecting it.
                if (selected == icd("husk_panvk_guest.json")) {
                    lines += "PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1"
                    lines += "MESA_VK_IGNORE_CONFORMANCE_WARNING=1"
                }
            }
            !preferMali && freedreno != null -> {
                family = "adreno-kgsl"
                val selected = listOf("husk_turnip_guest.json", "freedreno_icd.aarch64.json", "freedreno_icd.json")
                    .firstNotNullOfOrNull { icd(it) }
                check(selected != null) {
                    "$freedreno is present but no freedreno/turnip ICD manifest exists in usr/share/vulkan/icd.d; " +
                        "the session would silently fall back to llvmpipe"
                }
                lines += "VK_ICD_FILENAMES=$selected"
                lines += "VK_DRIVER_FILES=$selected"
                lines += "TURNIP_KMD=kgsl"
                lines += "FD_FORCE_KGSL=1"
                lines += "MESA_VK_WSI_PRESENT_MODE=mailbox"
                lines += "vblank_mode=0"
                lines += "-LIBGL_ALWAYS_SOFTWARE"
                // Native freedreno paints blocky wallpaper on Adreno 825
                // (evidence 370/371); zink -> Turnip is the supported path and
                // native stays a fallback only when we ship no Turnip at all.
                lines += "!MESA_LOADER_DRIVER_OVERRIDE=zink"
                lines += "!GALLIUM_DRIVER=zink"
                lines += "GSK_RENDERER=cairo"
                // Adreno/zink 下 Cogl 的纹理图集会把「1px 高的平铺条」按 64px 补齐，
                // REPEAT 平铺时把补齐区也铺出来 —— 表现为程序坞/顶栏背景隔一条空白
                // （真机实测：关掉图集后该条带消失）。窗口背景、阴影都走这条路，
                // 关掉图集只是多占显存，不改变正确性。
                lines += "COGL_DEBUG=disable-atlas"
            }
            panfrost != null -> {
                family = "mali-kbase"
                val selected = panvkIcd
                check(selected != null) { "PanVK library present without ICD manifest" }
                lines += "VK_ICD_FILENAMES=$selected"
                lines += "VK_DRIVER_FILES=$selected"
                lines += "!MESA_LOADER_DRIVER_OVERRIDE=zink"
                lines += "!GALLIUM_DRIVER=zink"
                lines += "-LIBGL_ALWAYS_SOFTWARE"
                lines += "MESA_GLES_VERSION_OVERRIDE=3.2"
                lines += "PANVK_DXVK_COMPAT=0"
                lines += "GSK_RENDERER=cairo"
            }
            freedreno != null -> {
                family = "adreno-kgsl"
                val selected = listOf("husk_turnip_guest.json", "freedreno_icd.aarch64.json", "freedreno_icd.json")
                    .firstNotNullOfOrNull { icd(it) }
                check(selected != null) { "freedreno present without ICD manifest" }
                lines += "VK_ICD_FILENAMES=$selected"
                lines += "VK_DRIVER_FILES=$selected"
                lines += "TURNIP_KMD=kgsl"
                lines += "FD_FORCE_KGSL=1"
                lines += "MESA_VK_WSI_PRESENT_MODE=mailbox"
                lines += "vblank_mode=0"
                lines += "-LIBGL_ALWAYS_SOFTWARE"
                lines += "!MESA_LOADER_DRIVER_OVERRIDE=zink"
                lines += "!GALLIUM_DRIVER=zink"
                lines += "GSK_RENDERER=cairo"
                lines += "COGL_DEBUG=disable-atlas"
            }
            else -> {
                // No supported hardware driver was found. Do not silently write
                // a software profile: fail visibly and let the caller decide.
                family = "unavailable"
                lines += "-LIBGL_ALWAYS_SOFTWARE"
                lines += "!MESA_LOADER_DRIVER_OVERRIDE=zink"
                lines += "!GALLIUM_DRIVER=zink"
                lines += "GSK_RENDERER=cairo"
            }
        }

        /* 实验舱：etc/husk/gpu-env.extra 里每行原样追加，用于不改 APK 就能 A/B
         * 渲染开关（COGL_DEBUG / CLUTTER_PAINT / MESA_* 等）。空行与 # 注释忽略。 */
        val extraEnv = File(rootfsDir, "etc/husk/gpu-env.extra")
            .takeIf { it.isFile }
            ?.readLines()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !it.startsWith("#") }
            ?: emptyList()

        // 每芯片补丁：只有命中型号才追加；人工 A/B 的 gpu-env.extra 放在最后，仍可覆盖。
        val chipLines = chipPatchLines(gpuModel)
        // 同名只留最后一条：`!K=V` 覆盖、后写的赢，和 loader 的取用顺序一致。
        // 不去重会出现两行 `!TU_DEBUG=sysmem`（chip 补丁 + 手工 extra 各一条）。
        fun envName(line: String): String =
            line.trim().trimStart('!', '-').substringBefore('=')
        val allLines = buildList {
            add("@GPU_FAMILY=$family")
            addAll(lines)
            // Firefox 161 使用 memfd 共享内存；部分 Android 内核对
            // F_ADD_SEALS 返回 EPERM，内容进程会直接崩。上游兼容开关只关闭
            // seal 加固，不影响正常共享内存。放进统一的 gpu-env，由 Husk
            // 加载器注入所有 guest 进程，dock / 终端 / xdg-open / 自建启动项
            // 全部一致，不依赖桌面启动壳。
            add("!MOZ_SHM_NO_SEALS=1")
            addAll(chipLines)
            addAll(extraEnv)
        }
        val text = allLines.asReversed().distinctBy(::envName).asReversed()
            .joinToString(separator = "\n", postfix = "\n")
        val target = File(rootfsDir, "etc/husk/gpu-env")
        target.parentFile?.mkdirs()
        val current = runCatching { if (target.isFile) target.readText() else null }.getOrNull()
        if (current != text) {
            target.writeText(text)
            target.setReadable(true, false)
            target.setWritable(true, false)
        }
        return family
    }

    /**
     * 当前设备的 GPU 型号。Android 侧 `/sys/class/kgsl/kgsl-3d0/gpu_model`
     * 在真机上形如 `Adreno825`（guest/proot 里看不到 /sys，所以必须在这边读并落盘）。
     */
    private fun readGpuModel(): String =
        runCatching { File("/sys/class/kgsl/kgsl-3d0/gpu_model").readText().trim() }
            .getOrDefault("")
            .ifBlank {
                runCatching { File(rootfsDir, "etc/husk/gpu-model").readText().trim() }.getOrDefault("")
            }

    /**
     * 每芯片补丁表入口（实际表在 [huskChipPatchLines]，与 Husk `CHIP_PATCHES` 一致）。
     * 同时落盘 GPU 型号，方便 guest 侧脚本/诊断查（runtime 的 gpu-env crate 也读这个文件）。
     */
    private fun chipPatchLines(gpuModel: String): List<String> {
        if (huskNormalizeGpuModel(gpuModel).isNotBlank()) {
            runCatching {
                File(rootfsDir, "etc/husk/gpu-model").apply { parentFile?.mkdirs() }
                    .writeText(gpuModel.trim() + "\n")
            }
        }
        return huskChipPatchLines(gpuModel, Build.VERSION.SDK_INT)
    }

    /**
     * Point every `ldconfig` the guest can reach at our Rust writer.
     *
     * Ubuntu ships `/usr/sbin/ldconfig` as a shell wrapper around
     * `/sbin/ldconfig.real`, a statically linked glibc binary; static code never
     * passes through the shim, so in this domain it either writes the *host*
     * /etc (EROFS) or dies on a trapped syscall. The distro copy is kept as
     * `ldconfig.ubuntu` for reference and never executed.
     */
    private fun installLdconfigWrapper() {
        val wrapper = "#!/bin/sh\nexec /usr/sbin/husk-ldconfig \"\$@\"\n"
        val dirs = listOf("usr/sbin", "sbin")
            .map { File(rootfsDir, it) }
            .filter { it.isDirectory }
            // merged-/usr makes /sbin and /usr/sbin the same directory
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }
        dirs.forEach { dir ->
            val link = File(dir, "ldconfig")
            if (!link.exists() && !isSymlink(link)) return@forEach
            val stock = File(dir, "ldconfig.ubuntu")
            if (!isSymlink(link) && !stock.exists() && !isHuskLdconfigWrapper(link)) {
                link.renameTo(stock)
            }
            if (link.exists() || isSymlink(link)) link.delete()
            runCatching {
                link.writeText(wrapper)
                link.setExecutable(true, false)
            }
        }
    }

    /**
     * 清掉调试期攒下来的副本。
     *
     * loader 每次调试都留一份 `libld.so.bak-*`/`.pre-*`/`.old-*`，设备上已经
     * 10 MB；`dri/husk_drv_video.so.bak-v1`、`tmp/` 里的构建目录和 tar、apt 的
     * deb 缓存也都是同一类残留（1.4 GB）。这些都不属于运行时，只会在每次
     * 「改动只在设备上」之后继续长，所以放进 refresh 分支里幂等清一次。
     */
    private fun pruneStaleBackups() {
        File(baseDir, "husk").listFiles()?.forEach { file ->
            if (file.name.startsWith("libld.so.") && file.name != "libld.so") {
                runCatching { file.delete() }
            }
        }
        File(rootfsDir, "usr/lib/aarch64-linux-gnu/dri").listFiles()?.forEach { file ->
            if (file.name.startsWith("husk_drv_video.so.bak")) runCatching { file.delete() }
        }
        File(rootfsDir, "tmp").listFiles()?.forEach { file ->
            val name = file.name
            if (name == "build" || name.endsWith(".tar") || name.endsWith(".tar.xz") ||
                name.endsWith(".tar.gz") || name.endsWith(".deb")
            ) {
                runCatching { file.deleteRecursively() }
            }
        }
        File(rootfsDir, "var/cache/apt/archives").listFiles()?.forEach { file ->
            if (file.name.endsWith(".deb")) runCatching { file.delete() }
        }
        // 调试期留下的整块目录：sudo 试装、WD 暂存、媒体会话的旧副本。
        listOf("opt/sudotest", "opt/wd-dev-stage").forEach { path ->
            runCatching { File(rootfsDir, path).deleteRecursively() }
        }
        File(rootfsDir, "usr/local/bin").listFiles()?.forEach { file ->
            val name = file.name
            if (name.startsWith("husk-media-session.hostcopy-") || name.startsWith("husk-media-session.pre-")) {
                runCatching { file.delete() }
            }
        }
        // rootfs 根目录下临时脚本（调试时 tmux 里手写的 probe）。
        rootfsDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith("tmp-") && file.name.endsWith(".sh")) {
                runCatching { file.delete() }
            }
        }
        // root 的 home 只有调试产物；真正的配置全在点开头的文件里。
        File(rootfsDir, "root").listFiles()?.forEach { file ->
            if (!file.name.startsWith(".")) runCatching { file.deleteRecursively() }
        }
        // 已被 removeLegacyChrome 删掉的浏览器，profile 还留在用户目录里。
        listOf(".config/google-chrome", ".config/chrome-dbg", ".config/chrome-bili").forEach { path ->
            runCatching { File(File(rootfsDir, "home/husk"), path).deleteRecursively() }
        }
    }

    /**
     * Point `su` and `runuser` at husk-su.
     *
     * Inside the container the identity is a fiction the shim maintains
     * (`NR_FAKE_UID`/`NR_FAKE_GID`); husk-su picks the target account, sets
     * those contract variables and execs the shell, which needs no privilege at
     * all. The distro originals are kept as `su.util-linux` / `runuser.util-linux`
     * so the diversion is visible and reversible.
     */
    internal fun installSuWrappers() {
        listOf("usr/bin/su", "sbin/su", "usr/sbin/runuser", "sbin/runuser")
            .map { File(rootfsDir, it) }
            .filter { it.exists() || isSymlink(it) }
            // merged-/usr makes /bin and /usr/bin the same directory
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }
            .forEach { link ->
                if (!isSymlink(link) && !isHuskSuWrapper(link)) {
                    val stock = File(link.parentFile, link.name + ".util-linux")
                    if (!stock.exists()) link.renameTo(stock)
                }
                if (link.exists() || isSymlink(link)) link.delete()
                runCatching {
                    link.writeText("#!/bin/sh\nexec /usr/sbin/husk-su \"\$@\"\n")
                    link.setExecutable(true, false)
                }
            }
        // sudo 的发行版本体在这棵树里结构性不可用：它靠 setuid 位把 euid 抬到文件属主，
        // 而整棵树在 Android 侧只是一个 app uid，"root" 是 shim 报出来的身份，setuid
        // 给不出任何新权限；PAM 全换成 pam_permit 之后它自己改口报
        // `effective uid is not 0, is /usr/bin/sudo on a file system with the 'nosuid' option set`。
        // 桌面里"要管理员"的按钮、apt 前端、第三方安装脚本全都硬编码 sudo，所以让 sudo
        // 变成 husk-su 的另一种拼写：HUSK_SUDO=1 让二进制走 sudo 的参数表
        // （crates/su 的 parse_sudo，见 Husk 仓库 ed01c74）。原文件留成 sudo.shadow。
        listOf("usr/bin/sudo", "bin/sudo")
            .map { File(rootfsDir, it) }
            .filter { it.exists() || isSymlink(it) }
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }
            .forEach { link ->
                if (!isSymlink(link) && !isHuskSuWrapper(link)) {
                    val stock = File(link.parentFile, link.name + ".shadow")
                    if (!stock.exists()) link.renameTo(stock)
                }
                if (link.exists() || isSymlink(link)) link.delete()
                runCatching {
                    link.writeText("#!/bin/sh\nHUSK_SUDO=1 exec /usr/sbin/husk-su \"\$@\"\n")
                    link.setExecutable(true, false)
                }
            }
    }

    private fun isHuskSuWrapper(file: File): Boolean =
        runCatching { file.length() < 512 && file.readText().contains("husk-su") }.getOrDefault(false)

    /**
     * 无 root 兼容性的系统集成壳（用户态 shell 脚本，不依赖内核版本）。
     *
     * 这个容器里没有 systemd、没有 polkit 守护进程，也没有 utmp/logind，但
     * 第三方 .deb 的安装链默认它们都在：
     *  - spark-store 的安装/卸载/更新按钮走 `pkexec /usr/local/bin/ssinstall`
     *    （以及 pkexec gdebi / pkexec spark-update-tool）→ pkexec 接 husk-su；
     *  - spark-store 的 postinst/prerm 调 `systemctl daemon-reload/enable/start`
     *    → systemctl 兼容壳让这些动词成功；
     *  - postinst 里常见的 invoke-rc.d / deb-systemd-invoke → policy-rc.d=101
     *    让它们直接跳过启服务并返回成功；
     *  - ssinstall 用 `who | awk '{print $1}'`（兜底 loginctl）找桌面用户
     *    → who / loginctl 报出容器里的普通账号（uid 1000）；
     *  - systemd-detect-virt 报 none，安装脚本走普通主机分支。
     *
     * 原发行版文件留在同目录同名 + 后缀（.polkit / .systemd / .util-linux），
     * 可逆、可对照。每次 ensureInstalled 都核对摘要，dpkg 升级把它们换回原版
     * 也没关系，下次启动会重新套上。
     */
    internal fun installCompatWrappers(copyAsset: (String, File) -> Unit) {
        val wrappers = listOf(
            Triple("pkexec", ".polkit", COMPAT_PKEXEC_SHA256),
            Triple("systemctl", ".systemd", COMPAT_SYSTEMCTL_SHA256),
            Triple("loginctl", ".systemd", COMPAT_LOGINCTL_SHA256),
            Triple("systemd-detect-virt", ".systemd", COMPAT_DETECT_VIRT_SHA256),
            Triple("who", ".util-linux", COMPAT_WHO_SHA256),
        )
        wrappers.forEach { (name, suffix, want) ->
            val dest = File(rootfsDir, "usr/bin/$name")
            if (!dest.exists() && !isSymlink(dest)) return@forEach
            if (!isCompatWrapper(dest)) {
                val stock = File(dest.parentFile, dest.name + suffix)
                if (!stock.exists()) dest.renameTo(stock)
            }
            val current = if (dest.isFile) sha256(dest) else null
            if (current != want || !dest.canExecute()) {
                copyAsset("$COMPAT_ASSET_DIR/$name", dest)
                dest.setReadable(true, false)
                dest.setExecutable(true, false)
                check(sha256(dest) == want) {
                    "compat wrapper mismatch: $name ${sha256(dest)?.take(12)} != ${want.take(12)}"
                }
            }
        }
        // policy-rc.d 没有发行版原件，直接写在我们自己的路径上。
        val policy = File(rootfsDir, "usr/sbin/policy-rc.d")
        if (sha256(policy) != COMPAT_POLICY_RC_D_SHA256) {
            copyAsset("$COMPAT_ASSET_DIR/policy-rc.d", policy)
            policy.setReadable(true, false)
            policy.setExecutable(true, false)
            check(sha256(policy) == COMPAT_POLICY_RC_D_SHA256) { "compat policy-rc.d mismatch" }
        }
    }

    /** 只认我们自己写的壳：短文件头 `#!/bin/sh\n# Husk:`，原版二进制/脚本都不会命中。 */
    private fun isCompatWrapper(file: File): Boolean = runCatching {
        file.length() < 4096 && file.readText().startsWith("#!/bin/sh\n# Husk:")
    }.getOrDefault(false)

    /**
     * 第三方 .deb 安装链缺了就会"安装失败"的发行版工具，随 APK 资产补齐。
     *
     *  - `aria2c` + `libaria2.so.0` + `libssh2.so.1`：spark-store 的 aptss / ss-apt-fast
     *    在找不到 aria2c 时连 `--dry-run` 都直接退出（"Command not found: aria2c"），
     *    ssinstall 于是打印"dry-run测试仍然失败，放弃安装"。aria2 本来是 spark-store
     *    的包依赖，但用 `dpkg -i` 装商店或 apt 没把依赖拉全时它就不在。
     *  - `notify-send`：spark-store 声明依赖 libnotify-bin，安装脚本与桌面通知都会用。
     *
     * 只在镜像里没有这个文件时才补（apt 装过的发行版版本优先，不覆盖、不抢 dpkg 的账）。
     */
    internal fun installCompatTools(copyAsset: (String, File) -> Unit) {
        val tools = listOf(
            Triple("aria2c", "usr/bin/aria2c", COMPAT_ARIA2C_SHA256),
            Triple("libaria2.so.0", "usr/lib/aarch64-linux-gnu/libaria2.so.0", COMPAT_LIBARIA2_SHA256),
            Triple("libssh2.so.1", "usr/lib/aarch64-linux-gnu/libssh2.so.1", COMPAT_LIBSSH2_SHA256),
            Triple("notify-send", "usr/bin/notify-send", COMPAT_NOTIFY_SEND_SHA256),
        )
        tools.forEach { (asset, relativePath, want) ->
            val dest = File(rootfsDir, relativePath)
            if (dest.exists() || isSymlink(dest)) return@forEach
            copyAsset("$COMPAT_ASSET_DIR/$asset", dest)
            dest.setReadable(true, false)
            if (relativePath.startsWith("usr/bin/")) dest.setExecutable(true, false)
            check(sha256(dest) == want) { "compat tool mismatch: $asset" }
        }
    }

    private fun isHuskLdconfigWrapper(file: File): Boolean =
        runCatching { file.length() < 512 && file.readText().contains("husk-ldconfig") }.getOrDefault(false)

    /**
     * The loader resolves a symlink to its target before exec, so argv[0] becomes
     * `husk-usermgr` and the tool cannot tell whether it was called as useradd or
     * groupadd. A tiny wrapper keeps the invocation name explicit. This mirrors
     * tools/guest-config/install-usermgr.sh in the Husk repository.
     */
    private fun installShadowTools() {
        shadowToolDirs.forEach { dir ->
            val directory = File(rootfsDir, dir)
            if (!directory.isDirectory) return@forEach
            shadowTools.forEach { name ->
                val link = File(directory, name)
                if (!link.exists() && !isSymlink(link)) return@forEach
                if (link.exists() && !isSymlink(link) && !isHuskWrapper(link)) {
                    val real = File(directory, "$name.shadow")
                    if (!real.exists() && !link.renameTo(real)) return@forEach
                }
                if (link.exists() || isSymlink(link)) link.delete()
                runCatching {
                    link.writeText("#!/bin/sh\nexec /usr/sbin/husk-usermgr $name \"$@\"\n")
                    link.setExecutable(true, false)
                }
            }
        }
    }

    private fun isHuskWrapper(file: File): Boolean =
        runCatching { file.length() < 512 && file.readText().contains("husk-usermgr") }.getOrDefault(false)

    private fun isSymlink(file: File): Boolean = runCatching {
        (Os.lstat(file.path).st_mode and OsConstants.S_IFMT) == OsConstants.S_IFLNK
    }.getOrDefault(false)

    private fun sha256(file: File): String? = runCatching {
        if (!file.isFile) return@runCatching null
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }.getOrNull()

    /**
     * 部署 WD 版 mutter：每次启动校验 sha256，缺/旧就重装。
     * 这样「重新初始化」也不会把桌面退回到没有 WD 后端的原版 mutter。
     */
    /**
     * 天玑的 PanVK 驱动与 ICD。按 sha256 比对，缺失或被换掉就重装。
     *
     * 必须在 [writeGpuEnv] 之前跑：writeGpuEnv 以「ICD 清单在不在」判定家族，
     * 清单被别人删掉时它会直接 check 失败，后面的步骤一个都执行不到。
     * 失败就抛，不静默退回软件渲染。
     */
    private fun installMaliVk(copyAsset: (String, File) -> Unit) {
        installVkAssets(copyAsset, "husk/mali-vk", maliVkFiles)
        installVkAssets(copyAsset, "husk/mali-vk-newgen", newgenVkFiles)
    }

    private fun installVkAssets(
        copyAsset: (String, File) -> Unit,
        assetPrefix: String,
        files: List<Triple<String, String, String>>,
    ) {
        files.forEach { (name, dir, want) ->
            val dest = File(rootfsDir, "$dir/$name")
            val current = if (dest.isFile) sha256(dest) else null
            if (current != want) {
                dest.parentFile?.mkdirs()
                copyAsset("$assetPrefix/$name", dest)
                dest.setReadable(true, false)
                if (name.endsWith(".so") || name == "husk-gpu-probe") dest.setExecutable(true, false)
                val got = sha256(dest)
                check(got == want) {
                    tr(
                        R.string.install_husk_panvk_install_failed,
                        name,
                        got?.take(12) ?: "null",
                        want.take(12),
                    )
                }
                Log.i(TAG, "ensureInstalled panvk installed=$name")
            }
        }
    }

    /**
     * VA 资产落盘（幂等，按 sha256 比对）。
     *
     * 只保证文件在位、权限对；不写任何默认解码配置，也不动 gpu-env。
     * 走不走硬解由调用方（未来的 VA 路线开关）决定。
     */
    private fun installVa(copyAsset: (String, File) -> Unit) {
        var installed = 0
        vaFiles.forEach { (name, dir, want) ->
            val dest = File(rootfsDir, "$dir/$name")
            val current = if (dest.isFile) sha256(dest) else null
            if (current != want) {
                dest.parentFile?.mkdirs()
                copyAsset("husk/va/$name", dest)
                dest.setReadable(true, false)
                if (name.endsWith(".so") || name == "vainfo") dest.setExecutable(true, false)
                val got = sha256(dest)
                check(got == want) {
                    tr(
                        R.string.install_husk_va_install_failed,
                        name,
                        got?.take(12) ?: "null",
                        want.take(12),
                    )
                }
                installed++
            }
        }
        if (installed > 0) Log.i(TAG, "ensureInstalled va installed=$installed")
    }

    private fun installMutterWd(copyAsset: (String, File) -> Unit, refresh: Boolean) {
        var installed = 0
        mutterWdLibs.forEach { (name, dir, want) ->
            val dest = File(rootfsDir, "$dir/$name")
            val current = if (dest.isFile) sha256(dest) else null
            if (refresh || current != want) {
                dest.parentFile?.mkdirs()
                copyAsset("husk/mutter-wd/$name", dest)
                dest.setReadable(true, false)
                dest.setExecutable(true, false)
                val got = sha256(dest)
                check(got == want) {
                    tr(
                        R.string.install_husk_wd_mutter_install_failed,
                        name,
                        got?.take(12) ?: "null",
                        want.take(12),
                    )
                }
                installed++
            }
        }
        ensureMutterSonameSymlink()
        ensureMutterDefaultPlugin()
        if (installed > 0) Log.i(TAG, "ensureInstalled mutter-wd installed=$installed")

    }

    /**
     * The WD mutter build is copied as the real `.so.0.0.0` payload, but the
     * guest's loader opens the soname `libmutter-14.so.0`.  A fresh image
     * usually carries that symlink from the Ubuntu package; an old or partially
     * repaired tree may have lost it.  Leaving the dangling soname makes
     * gnome-shell exit before it can start (the user sees an exit 1 shell and,
     * in some sessions, a later SIGSEGV during cleanup).  Enforce the relative
     * link every time the runtime is prepared instead of relying on the image.
     */
    private fun ensureMutterSonameSymlink() {
        val dir = File(rootfsDir, "usr/lib/aarch64-linux-gnu")
        val target = File(dir, "libmutter-14.so.0.0.0")
        if (!target.isFile) return
        val link = File(dir, "libmutter-14.so.0")
        val expected = target.name
        val current = runCatching {
            if (!java.nio.file.Files.isSymbolicLink(link.toPath())) null
            else java.nio.file.Files.readSymbolicLink(link.toPath()).toString()
        }.getOrNull()
        if (current == expected) return
        runCatching { java.nio.file.Files.deleteIfExists(link.toPath()) }
        val created = runCatching {
            java.nio.file.Files.createSymbolicLink(link.toPath(), java.nio.file.Paths.get(expected))
        }.isSuccess
        if (!created) {
            // Some Android filesystems expose symlink creation through
            // android.system.Os but not through java.nio; keep the fallback.
            runCatching {
                java.nio.file.Files.deleteIfExists(link.toPath())
                Os.symlink(expected, link.path)
            }
        }
        Log.i(TAG, "mutter soname symlink ensured target=$expected current=${current ?: "missing"}")
    }

    /**
     * 我们的 Mutter 46.2 是按 `--prefix=/usr` 编译的，二进制里写死的默认插件
     * 目录是 `/usr/lib/mutter-14/plugins`；Ubuntu 24.04 的发行版插件实际安装
     * 在 multiarch 路径 `/usr/lib/aarch64-linux-gnu/mutter-14/plugins`。
     *
     * 完整 GNOME Shell 自己注册 shell 插件，不会走默认插件；独立应用模式启动
     * 裸 `mutter --wayland` 时会加载 `libdefault.so`，找不到就在创建
     * `wayland-0` 前退出。这里只补齐编译期路径，不复制或改造驱动/GSettings。
     */
    private fun ensureMutterDefaultPlugin() {
        val source = File(
            rootfsDir,
            "usr/lib/aarch64-linux-gnu/mutter-14/plugins/libdefault.so",
        )
        if (!source.isFile) {
            Log.w(TAG, "mutter default plugin missing in rootfs: ${source.path}")
            return
        }
        val dir = File(rootfsDir, "usr/lib/mutter-14/plugins")
        val dest = File(dir, "libdefault.so")
        val relativeTarget = "../../aarch64-linux-gnu/mutter-14/plugins/libdefault.so"
        val current = runCatching {
            if (!java.nio.file.Files.isSymbolicLink(dest.toPath())) null
            else java.nio.file.Files.readSymbolicLink(dest.toPath()).toString()
        }.getOrNull()
        if (current == relativeTarget && dest.isFile) return

        dir.mkdirs()
        runCatching { java.nio.file.Files.deleteIfExists(dest.toPath()) }
        val linked = runCatching {
            java.nio.file.Files.createSymbolicLink(
                dest.toPath(),
                java.nio.file.Paths.get(relativeTarget),
            )
        }.isSuccess || runCatching {
            Os.symlink(relativeTarget, dest.path)
            true
        }.getOrDefault(false)

        if (linked && dest.isFile) {
            Log.i(TAG, "mutter default plugin link ensured -> $relativeTarget")
            return
        }

        // 极少数 Android 文件系统不允许在应用数据目录创建 symlink；插件只有
        // 67 KiB，回退成同内容副本，仍保持独立应用最小会话可启动。
        runCatching {
            source.copyTo(dest, overwrite = true)
            dest.setReadable(true, false)
            check(dest.isFile && sha256(dest) == sha256(source)) {
                "mutter default plugin copy verification failed"
            }
        }.onFailure {
            Log.e(TAG, "unable to stage mutter default plugin at ${dest.path}", it)
        }
        if (dest.isFile) Log.i(TAG, "mutter default plugin staged at ${dest.path}")
    }

    /**
     * 把「这次调通的东西」固化进 rootfs 本身，而不只是留在我的工作区。
     *
     * 上次的教训：改动只存在于设备上（或只在源码里但我手动改过设备），初始化一跑
     * 就被旧 runtime 覆盖回去。这里做成 **幂等** 的：每次启动都执行，重复执行无副作用。
     */
    private fun freezeRuntimeState() {
        var fixed = 0

        // A stale symlink is as fatal as a stale library: keep the soname
        // pointing at the exact payload installed above on every session.
        ensureMutterSonameSymlink()

        // 1) mutter 的私有库只能待在 mutter-14/ 子目录里。
        //    之前构建脚本把它们顺手也拷进了 /usr/lib/aarch64-linux-gnu/，
        //    同一 soname 出现两份 → gjs 通过 typelib dlopen 时加载到第二份 →
        //    "cannot register existing type 'ClutterActor'" → Shell 退出码 1。
        val globalLib = File(rootfsDir, "usr/lib/aarch64-linux-gnu")
        listOf("libmutter-clutter-14", "libmutter-cogl-14", "libmutter-cogl-pango-14", "libmutter-mtk-14")
            .forEach { base ->
                globalLib.listFiles { f -> f.name.startsWith(base) }?.forEach { stray ->
                    if (runCatching { stray.delete() }.getOrDefault(false)) fixed++
                }
            }

        // 2) x11 那份旧 ICD/驱动残留：只允许 canonical 的 husk 命名，防止
        //    同一驱动被两份 ICD 各加载一次。
        val icdDir = File(rootfsDir, "usr/share/vulkan/icd.d")
        val canonical = File(icdDir, "husk_freedreno_guest.json")
        if (!canonical.isFile) {
            val source = File(icdDir, "freedreno_icd.aarch64.json")
            if (source.isFile) {
                runCatching {
                    source.copyTo(canonical, overwrite = true)
                    fixed++
                }
            }
        }

        // 3) 留一份可自证的冻结清单，出问题先看这个。
        val manifest = File(rootfsDir, "etc/husk/runtime-freeze.txt")
        runCatching {
            manifest.parentFile?.mkdirs()
            manifest.writeText(
                buildString {
                    appendLine("# husk runtime freeze")
                    appendLine("assets=$ASSET_REVISION")
                    appendLine("wp=wd")                     // 桌面传输：Wayland 直连
                    appendLine("ring=1")                    // 单缓冲：两块缓冲交替会把未渲染的黑帧推上屏（闪屏）
                    appendLine("x11_unix_mode=01777")
                    appendLine("mutter_private_libs=mutter-14-only")
                    appendLine("shell_flags=--wayland (xwayland on unless /etc/husk/disable-xwayland)")
                    appendLine("pointer=anland-input-channel")
                    appendLine("input_map=x11-lorie-parity")   // 手势语义照搬 Termux:X11 上游
                    appendLine("input_tap=left")
                    appendLine("input_long_press=right")       // 长按不动 = 右键
                    appendLine("input_two_finger_tap=right")
                    appendLine("input_three_finger_tap=middle")
                    appendLine("input_two_finger_drag=wheel")
                    appendLine("strays_removed_this_run=$fixed")
                }
            )
        }
        // 4) 输入映射也冻结成一份可读清单：手势语义来自 Termux:X11 上游
        //    （lorie/src/main/java/com/termux/x11/input/TouchInputHandler.java），
        //    不是自己编的。设置页改的是 touchMode 与指针速度，语义本身不随设置变。
        //    写盘是为了出问题能自证「设备上跑的是哪套映射」，也是固化的一部分。
        val inputMap = File(rootfsDir, "etc/husk/input-map.txt")
        runCatching {
            inputMap.parentFile?.mkdirs()
            inputMap.writeText(
                buildString {
                    appendLine("# husk input map (X11 upstream semantics)")
                    appendLine("source=termux-x11 lorie/TouchInputHandler.java")
                    appendLine("tap.1=left")
                    appendLine("tap.2=right")
                    appendLine("tap.3=middle")
                    appendLine("long_press.1.release=right")
                    appendLine("long_press.1.move=drag(left held)")
                    appendLine("drag.2=wheel")
                    appendLine("double_tap=second click returns to first point")
                    appendLine("pointer=anland virtual input (no /dev/input in guest)")
                    appendLine("touchpad_speed_key=capturedPointerSpeedFactor")
                    appendLine("scroll_units_per_px=0.5 (10 units = one notch)")
                    appendLine("")
                    appendLine("touch.direct=x11 InputEventSender.sendTouchEvent (per-line aligned)")
                    appendLine("touch.direct.frame=TOUCH_FRAME per MotionEvent (anland batch finalize)")
                    appendLine("touch.direct.up=TouchUpdate(final) then TouchEnd")
                    appendLine("touch.direct.move.stuck_cleanup=TouchEnd(0,0) for vanished ids")
                    appendLine("touch.direct.no_extra_down=1 (MOVE does not synthesize TouchBegin for unseen ids)")
                }
            )
        }

        if (fixed > 0) Log.i(TAG, "freezeRuntimeState cleaned=$fixed")
    }

    fun prepare() {
        guestDirs.forEach { File(rootfsDir, it).mkdirs() }
        // Xwayland 要求 /tmp/.X11-unix 对自己可写（sticky、世界可写）。
        // mkdirs 只建目录不给权限，mutter 就会以
        // `Failed to start X Wayland: Directory "/tmp/.X11-unix" is not writable`
        // 直接退出 139。这里显式放开。
        File(rootfsDir, "tmp").let {
            it.setReadable(true, false); it.setWritable(true, false); it.setExecutable(true, false)
        }
        File(rootfsDir, "tmp/.X11-unix").let {
            it.mkdirs()
            it.setReadable(true, false); it.setWritable(true, false); it.setExecutable(true, false)
        }
        // File.setWritable() 设不了 **sticky 位**，而 Xwayland 明确要求
        // /tmp/.X11-unix 带 sticky（现场报错：missing the sticky bit → 退出 133）。
        // 只能直接 chmod 01777。
        // 01777 = 1023 = 0x3FF（sticky + 0777）
        runCatching { android.system.Os.chmod(File(rootfsDir, "tmp").absolutePath, 1023) }
        runCatching { android.system.Os.chmod(File(rootfsDir, "tmp/.X11-unix").absolutePath, 1023) }
        freezeRuntimeState()
        // One trap log per session, not one per install: the shim appends, so a
        // long-lived rootfs otherwise keeps every session's lines and looks like
        // noise even when a single session only wrote a handful. The on-disk
        // first-sighting markers are swept for the same reason - they exist to
        // bound one session, not to silence every session after it.
        runCatching { if (sigsysLog.isFile) sigsysLog.delete() }
        runCatching { File(rootfsDir, "tmp/.nr-sigsys").deleteRecursively() }
    }

    private fun libraryPath(): String {
        // Keep every known guest library directory in the search path. Missing
        // entries are harmless to the loader; filtering through File.isDirectory
        // here has already hidden a late-unpacked systemd private directory from
        // resumed package configuration.
        val declared = declaredLibraryDirs()
        val known = libraryDirs.map { "${rootfsDir.path}/$it" } +
            fallbackPrivateLibraryDirs.map { "${rootfsDir.path}/$it" }
        // Declared entries are guest-absolute, so they only need the rootfs prefix.
        val fromGuest = declared.map { rootfsDir.path + it }
        return (known + fromGuest).distinct().joinToString(":")
    }

    /** The guest's own RUNPATH directories, as recorded by husk-ldconfig. */
    private fun declaredLibraryDirs(): List<String> = runCatching {
        if (!huskLibraryPathFile.isFile) return@runCatching emptyList()
        huskLibraryPathFile.readLines()
            .map { it.trim() }
            .filter { it.startsWith("/") && it.length > 1 }
            .map { it.trimEnd('/') }
    }.getOrDefault(emptyList())

    /**
     * Environment the loader and its nested execs need. These values must also
     * survive the guest-side `env -i`, so [command] repeats them in its argv.
     *
     * `--library-path` replaces the loader's default search path. The shim
     * gives the same complete value to every exec'd guest ELF; without this,
     * private directories such as `usr/lib/aarch64-linux-gnu/systemd` vanish
     * after the first process and package postinst scripts fail to start.
     */
    /**
     * 缓存分层的当前取值。
     *
     * **预热之前一律关缓存**：全新容器的第一次桌面，三层缓存全开会 SIGSEGV(139)
     * （实测可复现）。预热那一次用 0 起，等一次性
     * 产物（应用目录、缓存目录）落地、看到 [CACHE_WARM_MARKER] 之后才放开。
     *
     * 调试用的 `cacheFlagsFile` 优先级最高，不受预热限制。
     */
    private fun cacheFlags(): String {
        val raw = runCatching { cacheFlagsFile?.takeIf { it.isFile }?.readText() }
            .getOrNull()?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            return if (raw.length <= 2 && raw.all { it.isDigit() }) raw else "7"
        }
        if (!cacheWarmValid(baseDir)) return "0"
        return "7"
    }

    fun bootstrapEnvironment(): Map<String, String> = mapOf(
        // Android pins gethostname() to "localhost" for app processes. Keep the
        // guest-visible identity aligned without changing the host kernel UTS.
        "HOSTNAME" to LINUXHUB_HOSTNAME,
        "NR_ROOTFS" to rootfsDir.path,
        // Written by HuskNetworkConfig and re-read by the shim on every
        // ip/getifaddrs/netlink query, so a long-lived guest follows network
        // changes without restarting.
        "NR_NETWORK_CONFIG" to File(baseDir, "network.conf").path,
        "NR_LD" to loader.path,
        "NR_LIBRARY_PATH" to libraryPath(),
        "NR_SIGSYS" to "table",
        // 性能缓存（父目录 fd / cwd / fd->路径 / 挂载表节流）默认在 shim 里是关的。
        // 这里显式打开：fd 号记账已经收口（close/dup/fcntl/close_range 都清缓存），
        // 139 是否还在就靠这一行验。
        "NR_PERF_CACHE" to cacheFlags(),
        "NR_SIGSYS_LOG" to sigsysLog.path,
        // glibc probes rseq inside the loader before _dl_init. Android's
        // untrusted_app policy traps that optional syscall, so glibc must take
        // its documented disabled-rseq path from the very first process.
        "GLIBC_TUNABLES" to "glibc.pthread.rseq=0",
        // B7：QtWebEngine 自己的沙箱同样依赖 user namespace / setuid sandbox，
        // app 域里建不起来；Chromium/Electron 由 execpolicy 注入 --no-sandbox，
        // QtWebEngine 只认这个环境变量。
        "QTWEBENGINE_DISABLE_SANDBOX" to "1",
        // B9：容器里没有 /dev/fuse，AppImage 默认走 FUSE 挂载必失败；让 AppImage
        // 运行时统一解包执行（APPIMAGE_EXTRACT_AND_RUN 是 AppImage 官方开关）。
        "APPIMAGE_EXTRACT_AND_RUN" to "1",
    )

    /** `uid:gid:home:shell` for a guest user, read from the guest's own /etc/passwd. */
    private fun guestUser(name: String): Array<String>? {
        val passwd = File(rootfsDir, "etc/passwd")
        if (!passwd.isFile) return null
        val line = passwd.useLines { lines ->
            lines.firstOrNull { it.startsWith("$name:") }
        } ?: return null
        val fields = line.split(':')
        if (fields.size < 7) return null
        val home = fields[5].ifBlank { "/root" }
        val shell = fields[6].ifBlank { "/bin/bash" }
        return arrayOf(fields[2], fields[3], home, shell)
    }

    /**
     * A launchable argv. [user] null means the guest's root identity (which is
     * what a 2.0 desktop/session process runs as before it switches).
     */
    fun command(
        user: String?,
        command: List<String>,
        extraEnvironment: Map<String, String> = emptyMap(),
    ): List<String> {
        // There is no proot fallback any more: a missing loader is a broken
        // install, and it must say so instead of failing inside exec().
        check(loader.isFile) {
            tr(R.string.install_husk_runtime_missing, loader.path)
        }
        val identity = user?.let { guestUser(it) }
        val home = identity?.get(2) ?: "/root"
        val shell = identity?.get(3) ?: "/bin/bash"
        val name = user ?: "root"
        return buildList {
            add(loader.path)
            add("--library-path")
            add(libraryPath())
            add("usr/bin/env")
            add("-i")
            add("HOME=$home")
            add("USER=$name")
            add("LOGNAME=$name")
            add("SHELL=$shell")
            add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games")
            // /opt/node22 is our self-contained Node runtime, while Debian's
            // Babel packages install their dependency tree outside npm's
            // prefix. Node 22 does not search /usr/share/nodejs by itself, so
            // both roots have to be explicit after `env -i`.
            add("NODE_PATH=/usr/share/nodejs:/opt/node22/lib/node_modules:/usr/lib/nodejs")
            add("LANG=C.UTF-8")
            add("TERM=xterm-256color")
            add("COLORTERM=truecolor")
            // the two variables the shim cannot work without
            bootstrapEnvironment().forEach { (key, value) -> add("$key=$value") }
            if (identity != null) {
                add("NR_FAKE_UID=${identity[0]}")
                add("NR_FAKE_GID=${identity[1]}")
            }
            // ProcessBuilder.environment() only reaches the loader. Anything a
            // child needs after guest-side `env -i` must be repeated here.
            extraEnvironment.forEach { (key, value) -> add("$key=$value") }
            addAll(command)
        }
    }
}
