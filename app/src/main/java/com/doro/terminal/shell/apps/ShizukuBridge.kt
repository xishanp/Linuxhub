package com.doro.terminal.shell.apps

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper

/**
 * Shizuku 适配层：以 shell（uid 2000）身份做我们自己申请不到的事。
 *
 * 为什么要它：
 *  - `enable_freeform_support` / `force_resizable_activities` 是全局开关，
 *    每次都要求 `WRITE_SECURE_SETTINGS`；我们用 adb grant 过一次，但用户换机、
 *    重装、撤销都会失效，Shizuku 是稳定的后备。
 *  - 自由窗口真正要的是「按我们给的 bounds 起任务」，那需要 `am start-activity
 *    --windowingMode freeform --bounds ...`，只有 shell 身份能跑。
 *
 * 这里只做三件事：查状态、要权限、跑一条 sh 命令。所有失败都返回 null，
 * 绝不抛异常给 UI。
 */
internal object ShizukuBridge {

    private const val TAG = "HuskShizuku"
    private const val PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 0x5A17

    enum class State { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, READY }

    fun state(context: Context): State {
        val installed = runCatching {
            context.packageManager.getPackageInfo(PACKAGE, 0)
        }.isSuccess
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) return if (installed) State.NOT_RUNNING else State.NOT_INSTALLED
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (granted) State.READY else State.NO_PERMISSION
    }

    /** 必须从主线程调用；结果要用户回来后再查一次 state。 */
    fun request(): Boolean = runCatching {
        Shizuku.requestPermission(REQUEST_CODE)
        true
    }.getOrDefault(false)

    /** 跑一条 sh 命令，返回合并后的输出；没权限 / 没运行都返回 null。 */
    fun shell(command: String): String? = runCatching {
        val binder = runCatching { Shizuku.getBinder() }.getOrNull() ?: return null
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return null
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return null
        // 13.x 把 newProcess 从 Shizuku 挪进了 IShizukuService，ShizukuRemoteProcess
        // 的构造器又是包内可见的，所以这里走 binder 包一层 + 反射建进程。
        val service = IShizukuService.Stub.asInterface(ShizukuBinderWrapper(binder))
        val remote: IRemoteProcess = service.newProcess(
            arrayOf("sh", "-c", command),
            null as Array<String>?,
            null,
        )
        val ctor = Class.forName("rikka.shizuku.ShizukuRemoteProcess")
            .getDeclaredConstructor(IRemoteProcess::class.java)
            .apply { isAccessible = true }
        val process = ctor.newInstance(remote) as Process
        val output = process.inputStream.bufferedReader().readText().trim()
        val code = process.waitFor()
        if (code != 0) Log.w(TAG, "命令退出码 $code：$command")
        output
    }.getOrNull()

    // ---- 自由窗口（实验） ----

    fun freeformEnabled(context: Context): Boolean =
        globalFlag(context, "enable_freeform_support")

    fun forceResizableEnabled(context: Context): Boolean =
        globalFlag(context, "force_resizable_activities")

    private fun globalFlag(context: Context, key: String): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, key, 0) == 1
    }.getOrDefault(false)

    /**
     * 写全局开关。先用我们自己的 WRITE_SECURE_SETTINGS；被撤了就改走 Shizuku。
     * @return 是否写成功
     */
    fun setFreeform(context: Context, enabled: Boolean): Boolean {
        val value = if (enabled) 1 else 0
        val direct = runCatching {
            Settings.Global.putInt(context.contentResolver, "enable_freeform_support", value)
            Settings.Global.putInt(context.contentResolver, "force_resizable_activities", value)
            true
        }.getOrDefault(false)
        if (direct) return true
        val out = shell(
            "settings put global enable_freeform_support $value; " +
                "settings put global force_resizable_activities $value; echo husk-ok",
        )
        return out?.contains("husk-ok") == true
    }

    /**
     * 以自由窗口起一个应用（需要 Shizuku + 自由窗口开关已开 + 已重启）。
     *
     * @param bounds left,top,right,bottom —— 系统会把窗口摆在这块矩形里，
     *        之后用户自己拖边、拖右下角缩放，都由系统窗口管理器接管。
     */
    fun launchFreeform(flattened: String, bounds: IntArray): String? {
        val (pkg, cls) = flattened.split('/', limit = 2).let { it.getOrNull(0) to it.getOrNull(1) }
        if (pkg.isNullOrBlank() || cls.isNullOrBlank()) return null
        if (bounds.size != 4) return null
        val rect = "${bounds[0]},${bounds[1]},${bounds[2]},${bounds[3]}"
        return shell(
            // 不要丢 stderr：失败时这条输出就是唯一能区分"ROM 不支持"和"我参数写错"的证据。
            "echo husk-am-start:; am start-activity --windowingMode 3 --bounds $rect " +
                "-n $pkg/$cls 2>&1 | head -6",
        )
    }

    /**
     * 自由窗口自检：一条命令把"这台机器到底认不认"问清楚。
     *
     * 三个判据，缺一不可：
     *  1. 系统有没有声明 freeform 特性（`pm list features`）
     *  2. 两个全局开关是否已写（`settings get global`）
     *  3. 真起一个窗口看系统怎么回应（`am start-activity --windowingMode 3`）
     * 第 3 条是唯一算数的 —— 前两条都对、第 3 条仍然全屏，就是 firmware 接管了。
     */
    fun probeFreeform(context: Context): String {
        val feature = runCatching {
            context.packageManager.hasSystemFeature("android.software.freeform_window_management")
        }.getOrDefault(false)
        val head = "系统声明 freeform 特性：" + if (feature) "有" else "没有"
        val state = state(context)
        if (state != State.READY) {
            return head + "\nShizuku：" + state.name + "（自检需要 Shizuku 已运行并授权）"
        }
        val out = shell(
            "echo \"开关 enable_freeform_support=\$(settings get global enable_freeform_support)\";" +
                "echo \"开关 force_resizable_activities=\$(settings get global force_resizable_activities)\";" +
                "echo \"--- am start 实测 ---\";" +
                "am start-activity --windowingMode 3 --bounds 120,200,900,1400 " +
                "-n com.android.settings/.Settings 2>&1 | head -4; echo \"--- 完 ---\"",
        ) ?: return head + "\nShizuku 命令执行失败（授权是否还在？）"
        return head + "\n" + out
    }

    /** 屏幕可用区域，用来给自由窗口算默认大小。 */
    fun screenSize(context: Context): Pair<Int, Int> = runCatching {
        val metrics = context.resources.displayMetrics
        metrics.widthPixels to metrics.heightPixels
    }.getOrDefault(1080 to 1920)
}
