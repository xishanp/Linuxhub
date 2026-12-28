package com.java.myapplication

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 应用背景壁纸（主页/设置/终端共用同一张）。
 *
 * 用户在「外观」里选图 → 裁剪确认后才写到这里；文件复制进 filesDir，
 * 不长期持有 content:// 权限。这里同时记录壁纸明暗，供全应用切换黑白前景。
 * 玻璃卡片采样的就是这一层，所以换壁纸 = 换整块玻璃透出来的东西。
 */
internal object AppWallpaper {
    private const val PREFS = "app_wallpaper"
    private const val KEY = "path"
    private const val KEY_DARK = "dark_backdrop"
    private const val FILE_NAME = "wallpaper.img"

    var path by mutableStateOf<String?>(null)
        private set

    /** 同一个文件路径被覆盖写入时，用 revision 通知 Compose 重新解码。 */
    var revision by mutableStateOf(0L)
        private set

    suspend fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY, null)?.takeIf { File(it).isFile }
        if (saved == null) {
            path = null
            AppPalette.updateDarkBackdrop(false)
            revision++
            return
        }
        val dark = if (prefs.contains(KEY_DARK)) {
            prefs.getBoolean(KEY_DARK, false)
        } else {
            // 旧版本保存的壁纸没有明暗标记：首次加载时补算一次并落盘。
            withContext(Dispatchers.IO) {
                val computed = runCatching {
                    decodeScaledBitmapFile(saved, 128)?.let(::wallpaperIsDark) ?: false
                }.getOrDefault(false)
                prefs.edit().putBoolean(KEY_DARK, computed).apply()
                computed
            }
        }
        path = saved
        AppPalette.updateDarkBackdrop(dark)
        revision++
    }

    /** 保存裁剪后的壁纸，并记录它应该使用深色还是浅色前景。 */
    suspend fun saveCropped(context: Context, bitmap: Bitmap): Boolean {
        val target = File(context.filesDir, FILE_NAME)
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                temp.outputStream().use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out))
                }
                if (target.exists()) check(target.delete())
                check(temp.renameTo(target))
            }.isSuccess && target.length() > 0
        }
        if (!ok) {
            runCatching { temp.delete() }
            return false
        }
        val dark = wallpaperIsDark(bitmap)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, target.absolutePath)
            .putBoolean(KEY_DARK, dark)
            .apply()
        path = target.absolutePath
        AppPalette.updateDarkBackdrop(dark)
        revision++
        return true
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY)
            .remove(KEY_DARK)
            .apply()
        path = null
        AppPalette.updateDarkBackdrop(false)
        revision++
    }
}

/** 按最长边 2048 采样解码，4K 原图直接丢给 Image 会吃掉几百 MB。 */
@Composable
internal fun rememberWallpaperBitmap(
    path: String?,
    revision: Long = AppWallpaper.revision,
): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, path, revision) {
        value = if (path == null) null else withContext(Dispatchers.IO) {
            runCatching { decodeScaledBitmapFile(path, 2048)?.asImageBitmap() }.getOrNull()
        }
    }
    return bitmap
}
