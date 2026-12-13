package com.doro.terminal.shell.linux

import android.app.ActivityManager
import android.content.Context
import android.os.StatFs
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 初始化前的环境检测 —— **只回答一个问题：这台机器能不能把 husk 跑起来。**
 *
 * 不判断 GPU：软件渲染（llvmpipe）一样能进桌面，玄戒 O3 这类没有可识别 GPU 的机器
 * 实测也能用。GPU 只在"快不快"上有差别，不该挡人进门。
 *
 * 判断方式是**真跑一次**，不是读属性：
 * 把 APK 里的 `libld.so`（husk 的 ELF 载入器）解到 cache、给执行位、直接 exec。
 * 这一条同时覆盖了三件靠属性查不出来的事：
 *   1. CPU 架构（arm64 才有这个 ELF）
 *   2. 内核页大小（16K/64K 页内核对 4K 对齐的二进制 exec 会 SIGILL/SIGSEGV）
 *   3. Android 的 W^X / SELinux 是否允许从应用数据目录执行 ELF
 *
 * 只读：除了往自己的 cache 目录写一个临时文件，不改任何状态。
 */
internal object HuskPreflight {

    enum class State { RUNNING, OK, WARN, FAIL }

    /** [blocking] = true 的失败会挡住创建账户。 */
    data class Item(
        val title: String,
        val detail: String,
        val state: State,
        val blocking: Boolean = false,
    )

    const val LOADER_ASSET = "husk/arm64-v8a/libld.so"
    private const val REQUIRED_FREE_BYTES = 6L * 1024 * 1024 * 1024
    private const val MIN_TOTAL_RAM = 4L * 1024 * 1024 * 1024

    /** 三步，顺序执行；UI 每拿到一条就能立刻点亮一行。 */
    fun checks(context: Context): List<() -> Item> = listOf(
        { loaderExec(context) },
        { storage(context) },
        { memory(context) },
    )

    private fun loaderExec(context: Context): Item {
        val dir = File(context.cacheDir, "preflight")
        val exe = File(dir, "libld.so")
        return try {
            dir.mkdirs()
            context.assets.open(LOADER_ASSET).use { input ->
                exe.outputStream().use { out -> input.copyTo(out) }
            }
            exe.setExecutable(true, false)
            val process = ProcessBuilder(exe.absolutePath)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(4, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                Item("husk 载入器", "执行超时（4s 没有返回）", State.FAIL, blocking = true)
            } else {
                val code = process.exitValue()
                when {
                    code in 0..125 -> Item("husk 载入器", "可以执行（退出码 $code）", State.OK)
                    code == 126 || code == 127 ->
                        Item("husk 载入器", "系统拒绝执行 ELF（退出码 $code）：W^X 或 SELinux 拦截", State.FAIL, blocking = true)
                    code == 132 ->
                        Item("husk 载入器", "CPU 或内核页大小不兼容（SIGILL）", State.FAIL, blocking = true)
                    code == 139 ->
                        Item("husk 载入器", "载入器崩溃（SIGSEGV）", State.FAIL, blocking = true)
                    else ->
                        Item("husk 载入器", "异常退出（码 $code）", State.FAIL, blocking = true)
                }
            }
        } catch (t: Throwable) {
            Item(
                "husk 载入器",
                "起不来：${t.javaClass.simpleName} ${t.message ?: ""}".trim(),
                State.FAIL,
                blocking = true,
            )
        }
    }

    private fun storage(context: Context): Item {
        val stat = StatFs(context.filesDir.absolutePath)
        val free = stat.availableBytes
        val gb = free.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return if (free >= REQUIRED_FREE_BYTES) {
            Item("可用空间", "%.1f GB 可用".format(gb), State.OK)
        } else {
            Item(
                "可用空间",
                "只有 %.1f GB，至少需要 6 GB".format(gb),
                State.FAIL,
                blocking = true,
            )
        }
    }

    private fun memory(context: Context): Item {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val gb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return if (info.totalMem >= MIN_TOTAL_RAM) {
            Item("内存", "%.1f GB".format(gb), State.OK)
        } else {
            Item("内存", "只有 %.1f GB，桌面会明显变慢".format(gb), State.WARN)
        }
    }
}
