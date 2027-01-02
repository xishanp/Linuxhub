package com.java.myapplication

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import com.doro.terminal.shell.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 外观颜色板：只在用户设置了自定义壁纸、并且壁纸整体偏暗时切到深色前景。
 *
 * 没设置壁纸时永远保持原来的浅色样式（darkBackdrop=false），不会改坏默认观感。
 * 所有页面现在直接引用 AppleInk / AppleSecondary / AppleSurface 等动态 getter，
 * 壁纸明暗一变，整棵 Compose 树会按读取到的 Snapshot 状态自动重绘。
 */
internal object AppPalette {
    var darkBackdrop by mutableStateOf(false)
        private set

    /** 当前 M3 ColorScheme；null 表示走原有液态玻璃/Apple 调色板。 */
    private var materialScheme by mutableStateOf<ColorScheme?>(null)
    private var materialDark by mutableStateOf(false)

    fun updateDarkBackdrop(value: Boolean) {
        if (darkBackdrop != value) darkBackdrop = value
    }

    fun applyMaterial3(scheme: ColorScheme, dark: Boolean) {
        if (materialScheme != scheme) materialScheme = scheme
        if (materialDark != dark) materialDark = dark
    }

    fun clearMaterial3() {
        if (materialScheme != null) materialScheme = null
        if (materialDark) materialDark = false
    }

    private val m3: ColorScheme? get() = materialScheme

    /** 当前界面是否为深色（M3 主题或液态玻璃暗壁纸）。 */
    val isDark: Boolean get() = m3 != null && materialDark || m3 == null && darkBackdrop

    val canvas: Color
        get() = m3?.background ?: if (darkBackdrop) Color(0xFF111114) else Color(0xFFF5F5F7)

    val surface: Color
        get() = m3?.surfaceContainer ?: if (darkBackdrop) Color(0xFF24242A) else Color(0xFFFFFFFF)

    val ink: Color
        get() = m3?.onSurface ?: if (darkBackdrop) Color(0xFFF5F5F7) else Color(0xFF1D1D1F)

    val secondary: Color
        get() = m3?.onSurfaceVariant ?: if (darkBackdrop) Color(0xFFB6B6BF) else Color(0xFF6E6E73)

    val hairline: Color
        get() = m3?.outlineVariant ?: if (darkBackdrop) Color(0x33FFFFFF) else Color(0xFFD2D2D7)

    val accent: Color
        get() = m3?.primary ?: ink

    /** 选中态的实心按钮底色：浅色下深底，深色下浅底；M3 下走 primary。 */
    val selectionFill: Color
        get() = m3?.primary ?: if (darkBackdrop) Color(0xFFF5F5F7) else Color(0xFF1D1D1F)

    /** 选中态实心按钮上的文字颜色。 */
    val selectionText: Color
        get() = m3?.onPrimary ?: if (darkBackdrop) Color(0xFF17171A) else Color(0xFFFFFFFF)

    val statusGood: Color
        get() = m3?.let { if (materialDark) Color(0xFF7DD99A) else Color(0xFF2E7D32) }
            ?: if (darkBackdrop) Color(0xFF6EE7A0) else Color(0xFF2E9D57)

    val statusWarning: Color
        get() = m3?.let { if (materialDark) Color(0xFFFFB77C) else Color(0xFFB25000) }
            ?: if (darkBackdrop) Color(0xFFFFB86B) else Color(0xFFB25000)

    val statusDanger: Color
        get() = m3?.error
            ?: if (darkBackdrop) Color(0xFFFF7A85) else Color(0xFFD70015)
}

internal val AppleCanvas: Color get() = AppPalette.canvas
internal val AppleSurface: Color get() = AppPalette.surface
internal val AppleInk: Color get() = AppPalette.ink
internal val AppleSecondary: Color get() = AppPalette.secondary
internal val AppleHairline: Color get() = AppPalette.hairline
internal val AppleSelectionFill: Color get() = AppPalette.selectionFill
internal val AppleSelectionText: Color get() = AppPalette.selectionText
internal val AppleTerminal: Color = Color(0xFF111112)

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** 头像只保存裁剪后的正方形图片；显示和开机动画里再用圆形裁切。 */
internal object AppAvatar {
    private const val PREFS = "app_avatar"
    private const val KEY = "path"
    private const val FILE_NAME = "avatar.png"

    var path by mutableStateOf<String?>(null)
        private set

    /** 文件路径不变时也要触发重新解码/重组。 */
    var revision by mutableStateOf(0L)
        private set

    fun load(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)
            ?.takeIf { File(it).isFile }
        if (saved != path) {
            path = saved
            revision++
        }
    }

    suspend fun saveCropped(context: Context, bitmap: Bitmap): Boolean {
        val target = File(context.filesDir, FILE_NAME)
        val temp = File(context.filesDir, "$FILE_NAME.tmp")
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                temp.outputStream().use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                }
                if (target.exists()) check(target.delete())
                check(temp.renameTo(target))
            }.isSuccess && target.length() > 0
        }
        if (!ok) {
            runCatching { temp.delete() }
            return false
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, target.absolutePath).apply()
        path = target.absolutePath
        revision++
        return true
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
        path = null
        revision++
    }
}

@Composable
internal fun rememberAvatarBitmap(): ImageBitmap? {
    val path = AppAvatar.path
    val revision = AppAvatar.revision
    val bitmap by produceState<ImageBitmap?>(initialValue = null, path, revision) {
        value = if (path == null) null else withContext(Dispatchers.IO) {
            runCatching { decodeScaledBitmapFile(path, 512)?.asImageBitmap() }.getOrNull()
        }
    }
    return bitmap
}

/**
 * 开机动画与外观预览共用的头像：用户设置过就显示自定义图，否则用内置蓝色默认头像。
 * 两种情况最终都由调用方裁成圆形，默认图也会按 512px 采样，避免解码 4092px 原图。
 */
@Composable
internal fun rememberBootAvatarPainter(): Painter {
    val custom = rememberAvatarBitmap()
    val fallback = painterResource(R.drawable.boot_ubuntu_avatar)
    return remember(custom, fallback) { custom?.let { BitmapPainter(it) } ?: fallback }
}

internal enum class AppearanceCropKind {
    WALLPAPER,
    AVATAR,
}

internal data class AppearanceCropRequest(
    val kind: AppearanceCropKind,
    val bitmap: Bitmap,
    val id: Long,
)

internal object AppearanceCropSession {
    var current by mutableStateOf<AppearanceCropRequest?>(null)
        private set
    private var nextId = 0L

    fun begin(kind: AppearanceCropKind, bitmap: Bitmap) {
        current = AppearanceCropRequest(kind, bitmap, ++nextId)
    }

    fun clear() {
        current = null
    }
}

/** 按最长边采样解码本地文件，避免把 4K 原图整张塞进内存。 */
internal fun decodeScaledBitmapFile(path: String, maxSide: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    return BitmapFactory.decodeFile(
        path,
        BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        },
    )
}

/** 从相册 Uri 读取图片，自动处理 EXIF 旋转，按需要缩小后交给裁剪页。 */
internal suspend fun decodeImageForCrop(
    context: Context,
    uri: Uri,
    maxSide: Int = 2048,
): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return@runCatching null

        @Suppress("DEPRECATION")
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: android.media.ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)

        applyExifOrientation(raw, orientation)
    }.getOrNull()
}

@Suppress("DEPRECATION")
private fun applyExifOrientation(source: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
            matrix.setRotate(180f)
            matrix.postScale(-1f, 1f)
        }
        android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return source
    }
    val out = runCatching {
        Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }.getOrDefault(source)
    if (out !== source) source.recycle()
    return out
}

/**
 * 按壁纸实际画面计算是否需要浅色前景。
 *
 * 用近似相对亮度（sRGB→线性），阈值 0.20 大约对应黑/白文字对比度相等的位置。
 * 暗壁纸 → true（文字切白）；亮壁纸 → false（文字保持深色）。
 */
internal fun wallpaperIsDark(bitmap: Bitmap): Boolean {
    if (bitmap.width <= 0 || bitmap.height <= 0) return false
    val sampleW = minOf(bitmap.width, 64)
    val sampleH = minOf(bitmap.height, 64)
    val sample = if (sampleW != bitmap.width || sampleH != bitmap.height) {
        Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, true)
    } else {
        bitmap
    }
    val pixels = IntArray(sample.width * sample.height)
    sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
    if (sample !== bitmap) sample.recycle()

    var luminanceSum = 0.0
    for (pixel in pixels) {
        val r = ((pixel shr 16) and 0xFF) / 255.0
        val g = ((pixel shr 8) and 0xFF) / 255.0
        val b = (pixel and 0xFF) / 255.0
        luminanceSum += 0.2126 * linearize(r) + 0.7152 * linearize(g) + 0.0722 * linearize(b)
    }
    val average = luminanceSum / pixels.size.coerceAtLeast(1)
    return average < 0.20
}

private fun linearize(channel: Double): Double =
    if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

/** 按裁剪框从原图取出对应区域，再缩放到最终保存尺寸。 */
internal fun cropBitmapToOutput(
    source: Bitmap,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    outWidth: Int,
    outHeight: Int,
): Bitmap {
    val l = floor(left).toInt().coerceIn(0, source.width - 1)
    val t = floor(top).toInt().coerceIn(0, source.height - 1)
    val r = ceil(left + width).toInt().coerceIn(l + 1, source.width)
    val b = ceil(top + height).toInt().coerceIn(t + 1, source.height)
    val cropped = Bitmap.createBitmap(source, l, t, r - l, b - t)
    val out = if (cropped.width == outWidth && cropped.height == outHeight) {
        cropped
    } else {
        Bitmap.createScaledBitmap(cropped, outWidth, outHeight, true)
    }
    if (out !== cropped) cropped.recycle()
    return out
}

internal fun cropOutputSize(kind: AppearanceCropKind, aspect: Float): Pair<Int, Int> {
    val safeAspect = aspect.coerceIn(0.1f, 10f)
    return when (kind) {
        AppearanceCropKind.AVATAR -> 512 to 512
        AppearanceCropKind.WALLPAPER -> {
            val maxSide = 2048
            if (safeAspect >= 1f) {
                maxSide to (maxSide / safeAspect).roundToInt().coerceAtLeast(1)
            } else {
                (maxSide * safeAspect).roundToInt().coerceAtLeast(1) to maxSide
            }
        }
    }
}
