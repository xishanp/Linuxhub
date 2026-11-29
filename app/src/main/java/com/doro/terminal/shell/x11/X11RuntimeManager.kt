package com.doro.terminal.shell.x11

import android.content.Context
import android.util.Log
import com.doro.terminal.shell.display.DesktopBackend
import com.doro.terminal.shell.display.DesktopTransport
import com.doro.terminal.shell.wd.WdRuntime

/**
 * 全应用唯一的桌面传输层生命周期管理器。
 *
 * 后端由 [DesktopBackend] 决定：默认 WD（Wayland 直连），不可用时回落 X11。
 * 切换终端、桌面页面不会重建传输层。
 */
class X11RuntimeManager private constructor(context: Context) {
    val backend: String = DesktopBackend.resolve(context)

    /** WD 是唯一传输层；X11 已从启动链移除（类保留仅为删除前的兼容编译）。 */
    val runtime: X11Runtime = WdRuntime(context)
        .also { Log.i("LinuxHubTransport", "桌面传输后端=$backend") }

    /** 与具体后端无关的接口，桌面会话/远程桌面只依赖它。 */
    val transport: DesktopTransport = runtime as DesktopTransport

    @Synchronized
    fun ensureStarted(): X11Runtime {
        if (runtime.state == X11State.STOPPED || runtime.state == X11State.FAILED) {
            runtime.start()
        }
        return runtime
    }

    fun shutdown() = runtime.stop()

    companion object {
        @Volatile
        private var instance: X11RuntimeManager? = null

        fun get(context: Context): X11RuntimeManager {
            requireNotNull(context.applicationContext)
            return instance ?: synchronized(this) {
                instance ?: X11RuntimeManager(context.applicationContext).also { instance = it }
            }
        }
    }
}