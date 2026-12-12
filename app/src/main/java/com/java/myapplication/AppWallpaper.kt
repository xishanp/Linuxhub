package com.java.myapplication

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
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
 * 用户在设置里选的图片会**复制进 filesDir**，不长期持有 content:// 权限 ——
 * 否则重启后（或相册 App 清理授权后）就会变成空白背景。
 * 玻璃卡片采样的就是这一层，所以换壁纸 = 换整块玻璃透出来的东西。
 */
internal object AppWallpaper {
    private const val PREFS = "app_wallpaper"
    private const val KEY = "path"
    private const val FILE_NAME = "wallpaper.img"

    var path by mutableStateOf<String?>(null)
        private set

    fun load(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        path = saved?.takeIf { File(it).isFile }
    }

    suspend fun importFrom(context: Context, uri: Uri): Boolean {
        val target = File(context.filesDir, FILE_NAME)
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val input = context.contentResolver.openInputStream(uri)
                    ?: error("openInputStream returned null")
                input.use { source -> target.outputStream().use { sink -> source.copyTo(sink) } }
            }.isSuccess && target.length() > 0
        }
        if (!ok) {
            runCatching { target.delete() }
            return false
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, target.absolutePath).apply()
        path = target.absolutePath
        return true
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
        path = null
    }
}

/** 按最长边 2048 采样解码，4K 原图直接丢给 Image 会吃掉几百 MB。 */
@Composable
internal fun rememberWallpaperBitmap(path: String?): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = path) {
        value = if (path == null) null else withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                var sample = 1
                val longest = maxOf(bounds.outWidth, bounds.outHeight)
                while (longest / sample > 2048) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
            }.getOrNull()
        }
    }
    return bitmap
}
