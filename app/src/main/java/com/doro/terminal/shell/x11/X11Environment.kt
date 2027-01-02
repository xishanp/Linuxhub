package com.doro.terminal.shell.x11

import android.content.Context
import android.os.Build
import android.os.Process
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import com.doro.terminal.shell.desktop.DesktopDiagnostics
import com.doro.terminal.shell.linux.TarGzExtractor
import java.io.File

/** Android-side prerequisites that must exist before Lorie starts. */
internal object X11Environment {
    private const val XKB_ASSET = "x11/xkb-data.tar"
    private val REQUIRED_XKB_FILES = listOf(
        "rules/evdev",
        "keycodes/evdev",
        "symbols/us",
        "compat/complete",
    )

    data class Prepared(
        val tmpDir: File,
        val xkbDir: File,
        val nativeLibraryDir: File,
    )

    fun prepare(context: Context): Prepared {
        // The X socket has to be where the *guest* looks for it. The server is an
        // Android process and the guest reaches /tmp through our own path shim,
        // so one of the two has to move: the rootfs' tmp is the path both sides
        // can name (`/tmp/.X11-unix/X0`), and HuskRuntime creates it before any
        // session starts. Keeping the socket in the app's private tmp instead
        // left every guest client with "Unable to open display ':0'" while Lorie
        // sat happily on 0.0 FPS (evidence 147 §4).
        val tmpDir = guestTmpDir(context).apply { mkdirs() }
        val socketDir = File(tmpDir, ".X11-unix").apply { mkdirs() }
        check(socketDir.isDirectory && socketDir.canRead() && socketDir.canWrite()) {
            tr(R.string.input_x11_socket_dir_unavailable, socketDir.path)
        }

        val xkbDir = File(
            context.filesDir,
            "linux/distributions/ubuntu-24.04/rootfs/usr/share/X11/xkb",
        )
        ensureXkb(context, xkbDir)

        val nativeLibraryDir = File(context.applicationInfo.nativeLibraryDir)
        DesktopDiagnostics.append(
            context,
            "x11-env",
            "pid=${Process.myPid()} sdk=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.joinToString()} " +
                "native=${nativeLibraryDir.path} tmp=${tmpDir.path} xkb=${xkbDir.path}",
        )
        return Prepared(tmpDir, xkbDir, nativeLibraryDir)
    }

    private fun guestTmpDir(context: Context): File =
        File(File(context.filesDir, "linux/distributions/ubuntu-24.04/rootfs"), "tmp")

    private fun ensureXkb(context: Context, xkbDir: File) {
        val missing = REQUIRED_XKB_FILES.filterNot { File(xkbDir, it).isFile }
        if (missing.isEmpty()) {
            DesktopDiagnostics.append(
                context,
                "x11-env",
                tr(R.string.input_xkb_complete, REQUIRED_XKB_FILES.joinToString()),
            )
            return
        }

        DesktopDiagnostics.append(
            context,
            "x11-env",
            tr(R.string.input_xkb_missing_repair, missing.joinToString()),
        )
        val x11Share = xkbDir.parentFile ?: error(tr(R.string.input_x11_share_dir_missing))
        x11Share.mkdirs()
        context.assets.open(XKB_ASSET).use { input ->
            TarGzExtractor.extract(input, x11Share)
        }
        val stillMissing = REQUIRED_XKB_FILES.filterNot { File(xkbDir, it).isFile }
        check(stillMissing.isEmpty()) {
            tr(R.string.input_xkb_repair_failed, stillMissing.joinToString())
        }
        DesktopDiagnostics.append(context, "x11-env", tr(R.string.input_xkb_repair_complete))
    }
}
