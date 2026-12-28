package com.doro.terminal.shell.apps

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper

/**
 * Shizuku 适配层：以 shell（uid 2000）身份运行宿主窗口 helper。
 *
 * 这里只保留状态、授权和可保持长连接的进程入口。自由窗口开关、freeform
 * 启动和旧的自检都随虚拟显示器方案一起删除。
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

    /**
     * 在 Shizuku 里启动一个可持续读写的 shell 进程。
     *
     * `newProcess` 返回的是 Shizuku 的远程文件描述符，不能像一次性
     * [shell] 那样 `readText() + waitFor()`；窗口 helper 需要一直拿着
     * stdout/stdin 做 H.264 和控制命令的双向透传。
     */
    fun openProcess(command: String): Process? = runCatching {
        val binder = runCatching { Shizuku.getBinder() }.getOrNull() ?: return null
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return null
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return null
        val service = IShizukuService.Stub.asInterface(ShizukuBinderWrapper(binder))
        val remote: IRemoteProcess = service.newProcess(
            arrayOf("/system/bin/sh", "-c", command),
            null as Array<String>?,
            null,
        )
        val ctor = Class.forName("rikka.shizuku.ShizukuRemoteProcess")
            .getDeclaredConstructor(IRemoteProcess::class.java)
            .apply { isAccessible = true }
        ctor.newInstance(remote) as Process
    }.onFailure {
        Log.w(TAG, "启动远程进程失败：${it.message}")
    }.getOrNull()

    /**
     * 以 shell（uid 2000）身份把字节写进一个 shell 可读的文件。
     *
     * 字节走 `newProcess` 的 stdin 管道，不经过 /storage/emulated/0 的 FUSE，
     * 因此不受 ROM 对 Android/data 的读取限制影响。命令负责写临时文件并
     * 原子改名；返回 true 仅表示 shell 命令退出码为 0。
     */
    fun writeShellFile(command: String, bytes: ByteArray): Boolean = runCatching {
        val process = openProcess(command) ?: return false
        try {
            process.outputStream.use { it.write(bytes) }
            process.waitFor() == 0
        } finally {
            runCatching { process.destroy() }
        }
    }.getOrDefault(false)

    /** 一次性命令，保留给诊断和清理用；长生命周期窗口不要走这里。 */
    fun shell(command: String): String? = runCatching {
        val process = openProcess(command) ?: return null
        try {
            val output = process.inputStream.bufferedReader().readText().trim()
            val code = process.waitFor()
            if (code != 0) Log.w(TAG, "命令退出码 $code：$command")
            output
        } finally {
            runCatching { process.destroy() }
        }
    }.getOrNull()
}
