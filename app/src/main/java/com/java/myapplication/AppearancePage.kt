package com.java.myapplication

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 设置 → 外观（二级页）。
 *
 * 两个入口合并在这里：背景壁纸、开机动画头像。两项都走
 * 「相册选图 → 裁剪页（拖动/缩放）→ 确认」的统一链路，选完不会直接生效。
 */
@Composable
internal fun AppearancePage(
    onBack: () -> Unit,
    onOpenCrop: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wallpaperBitmap = rememberWallpaperBitmap(AppWallpaper.path, AppWallpaper.revision)
    val avatarPainter = rememberBootAvatarPainter()
    var pendingKind by remember { mutableStateOf<AppearanceCropKind?>(null) }
    var loadingKind by remember { mutableStateOf<AppearanceCropKind?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val kind = pendingKind
        pendingKind = null
        if (uri == null || kind == null) return@rememberLauncherForActivityResult
        loadingKind = kind
        scope.launch {
            val decoded = decodeImageForCrop(context.applicationContext, uri)
            loadingKind = null
            if (decoded == null) {
                Toast.makeText(context, tr(R.string.appearance_wallpaper_read_failed), Toast.LENGTH_SHORT).show()
            } else {
                AppearanceCropSession.begin(kind, decoded)
                onOpenCrop()
            }
        }
    }
    val launchPicker: (AppearanceCropKind) -> Unit = { kind ->
        if (loadingKind == null) {
            pendingKind = kind
            picker.launch("image/*")
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
                .padding(top = linuxHubPageContentTopPadding())
        ) {
            LinuxHubContentTopProbe()

            AppearanceStyleSelector()

            if (isMaterial3Ui) {
                Material3ThemeSettings()
            } else {
            SettingSection(tr(R.string.appearance_section_wallpaper))
            GlassPane(
                modifier = Modifier.fillMaxWidth(),
                shape = continuousRoundedShape(24.dp),
            ) {
                Box(Modifier.fillMaxWidth().padding(10.dp)) {
                    Box(
                        modifier = Modifier.fillMaxWidth().aspectRatio(4f / 5f)
                            .clip(continuousRoundedShape(18.dp)),
                    ) {
                        if (wallpaperBitmap != null) {
                            Image(
                                bitmap = wallpaperBitmap,
                                contentDescription = tr(R.string.appearance_wallpaper_preview),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize().background(
                                    Brush.linearGradient(
                                        listOf(Color.White, AppleCanvas, Color.White),
                                    )
                                ),
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.husk_mark),
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .offset(x = (-16).dp)
                                        .fillMaxSize(0.72f)
                                        .alpha(0.24f),
                                )
                            }
                        }
                        Text(
                            text = if (AppWallpaper.path != null) tr(R.string.appearance_wallpaper_custom_badge) else tr(R.string.appearance_wallpaper_default_badge),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(10.dp)
                                .clip(continuousRoundedShape(50.dp))
                                .background(Color.Black.copy(alpha = 0.30f))
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingGlassGroup {
                ActionSetting(
                    tr(R.string.appearance_change_wallpaper),
                    if (AppWallpaper.path != null) tr(R.string.appearance_status_custom) else tr(R.string.appearance_status_default),
                ) { launchPicker(AppearanceCropKind.WALLPAPER) }
                if (AppWallpaper.path != null) {
                    SettingDivider()
                    ActionSetting(tr(R.string.appearance_restore_wallpaper), tr(R.string.appearance_action_restore)) { AppWallpaper.clear(context) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                tr(R.string.appearance_wallpaper_hint),
                color = AppleSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            }
            SettingSection(tr(R.string.appearance_section_avatar))
            GlassPane(
                modifier = Modifier.fillMaxWidth(),
                shape = continuousRoundedShape(24.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = avatarPainter,
                        contentDescription = tr(R.string.appearance_avatar_preview),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .border(1.5.dp, AppleInk.copy(alpha = 0.14f), CircleShape),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            tr(R.string.appearance_avatar_title),
                            color = AppleInk,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            tr(R.string.appearance_avatar_subtitle),
                            color = AppleSecondary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            SettingGlassGroup {
                ActionSetting(
                    tr(R.string.appearance_change_avatar),
                    if (AppAvatar.path != null) tr(R.string.appearance_status_custom) else tr(R.string.appearance_avatar_default),
                ) { launchPicker(AppearanceCropKind.AVATAR) }
                if (AppAvatar.path != null) {
                    SettingDivider()
                    ActionSetting(tr(R.string.appearance_restore_avatar), tr(R.string.appearance_action_restore)) { AppAvatar.clear(context) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                tr(R.string.appearance_avatar_hint),
                color = AppleSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(26.dp))
        }

        AnimatedVisibility(
            visible = loadingKind != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier.fillMaxSize().background(
                    Color.Black.copy(alpha = if (AppPalette.isDark) 0.52f else 0.26f)
                ),
                contentAlignment = Alignment.Center,
            ) {
                GlassPane(shape = continuousRoundedShape(22.dp)) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = AppleInk,
                            strokeWidth = 2.dp,
                        )
                        Text(
                            if (loadingKind == AppearanceCropKind.AVATAR) tr(R.string.appearance_loading_avatar) else tr(R.string.appearance_loading_wallpaper),
                            color = AppleInk,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 统一裁剪页：壁纸与头像共用一套交互、底部缩放条和确认动画。
 * 手势拖动/双指缩放；裁剪框宽高比就是最终保存的宽高比（壁纸=屏幕比例，头像=1:1）。
 */
@Composable
internal fun AppearanceCropPage(
    kind: AppearanceCropKind,
    bitmap: Bitmap,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val screenAspect = remember(configuration.screenWidthDp, configuration.screenHeightDp) {
        (configuration.screenWidthDp.toFloat() /
            configuration.screenHeightDp.coerceAtLeast(1).toFloat()).coerceIn(0.2f, 5f)
    }
    val cropAspect = if (kind == AppearanceCropKind.AVATAR) 1f else screenAspect
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var centerX by remember(bitmap) { mutableFloatStateOf(bitmap.width / 2f) }
    var centerY by remember(bitmap) { mutableFloatStateOf(bitmap.height / 2f) }
    var saving by remember(bitmap) { mutableStateOf(false) }
    var error by remember(bitmap) { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier.fillMaxSize().background(
            Color.Black.copy(alpha = if (AppPalette.isDark) 0.60f else 0.48f)
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
                .navigationBarsPadding()
                .padding(
                    top = linuxHubPageContentTopPadding(),
                    // 左右留出 34dp，避开 SwipeBack 的左缘 30dp 手势区，
                    // 这样在裁剪框里横向拖图不会被当成返回手势。
                    start = 34.dp,
                    end = 34.dp,
                    bottom = 18.dp,
                ),
        ) {
            val controlsReserve = 138.dp
            val availableW = maxWidth
            val availableH = maxOf(120.dp, maxHeight - controlsReserve)
            val viewportW = minOf(availableW, availableH * cropAspect)
            val viewportH = viewportW / cropAspect
            val viewportWpx = with(density) { viewportW.toPx() }
            val viewportHpx = with(density) { viewportH.toPx() }
            val baseScale = remember(bitmap, viewportWpx, viewportHpx) {
                max(viewportWpx / bitmap.width.coerceAtLeast(1), viewportHpx / bitmap.height.coerceAtLeast(1))
            }
            val shape = if (kind == AppearanceCropKind.AVATAR) CircleShape else continuousRoundedShape(22.dp)

            val applyZoom: (Float) -> Unit = { requested ->
                val next = requested.coerceIn(1f, 5f)
                val scale = baseScale * next
                val halfW = viewportWpx / (2f * scale)
                val halfH = viewportHpx / (2f * scale)
                centerX = clampCropCenter(centerX, halfW, bitmap.width.toFloat())
                centerY = clampCropCenter(centerY, halfH, bitmap.height.toFloat())
                zoom = next
            }
            val resetCrop: () -> Unit = {
                zoom = 1f
                centerX = bitmap.width / 2f
                centerY = bitmap.height / 2f
            }
            val confirmCrop: () -> Unit = {
                if (!saving) {
                    saving = true
                    error = null
                    val scale = baseScale * zoom
                    val halfW = viewportWpx / (2f * scale)
                    val halfH = viewportHpx / (2f * scale)
                    val cx = clampCropCenter(centerX, halfW, bitmap.width.toFloat())
                    val cy = clampCropCenter(centerY, halfH, bitmap.height.toFloat())
                    val cropW = viewportWpx / scale
                    val cropH = viewportHpx / scale
                    val left = cx - cropW / 2f
                    val top = cy - cropH / 2f
                    val (outW, outH) = cropOutputSize(kind, cropW / cropH)
                    scope.launch {
                        val saved = runCatching {
                            val cropped = withContext(Dispatchers.IO) {
                                cropBitmapToOutput(bitmap, left, top, cropW, cropH, outW, outH)
                            }
                            try {
                                if (kind == AppearanceCropKind.WALLPAPER) {
                                    AppWallpaper.saveCropped(context.applicationContext, cropped)
                                } else {
                                    AppAvatar.saveCropped(context.applicationContext, cropped)
                                }
                            } finally {
                                cropped.recycle()
                            }
                        }.getOrDefault(false)
                        saving = false
                        if (saved) {
                            onDone()
                        } else {
                            error = tr(R.string.appearance_save_failed)
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .size(viewportW, viewportH)
                        .clip(shape)
                        .background(Color.Black.copy(alpha = 0.42f))
                        .border(1.dp, Color.White.copy(alpha = 0.38f), shape)
                        .pointerInput(bitmap, viewportWpx, viewportHpx) {
                            detectTransformGestures { centroid, pan, gestureZoom, _ ->
                                if (saving) return@detectTransformGestures
                                val oldScale = baseScale * zoom
                                val nextZoom = (zoom * gestureZoom).coerceIn(1f, 5f)
                                val nextScale = baseScale * nextZoom
                                val focusX = centroid.x - viewportWpx / 2f
                                val focusY = centroid.y - viewportHpx / 2f
                                val nextCenterX = centerX +
                                    focusX * (1f / oldScale - 1f / nextScale) -
                                    pan.x / nextScale
                                val nextCenterY = centerY +
                                    focusY * (1f / oldScale - 1f / nextScale) -
                                    pan.y / nextScale
                                val halfW = viewportWpx / (2f * nextScale)
                                val halfH = viewportHpx / (2f * nextScale)
                                centerX = clampCropCenter(nextCenterX, halfW, bitmap.width.toFloat())
                                centerY = clampCropCenter(nextCenterY, halfH, bitmap.height.toFloat())
                                zoom = nextZoom
                            }
                        },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val scale = baseScale * zoom
                        val halfW = size.width / (2f * scale)
                        val halfH = size.height / (2f * scale)
                        val cx = clampCropCenter(centerX, halfW, bitmap.width.toFloat())
                        val cy = clampCropCenter(centerY, halfH, bitmap.height.toFloat())
                        val left = size.width / 2f - cx * scale
                        val top = size.height / 2f - cy * scale
                        drawImage(
                            image = imageBitmap,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(bitmap.width, bitmap.height),
                            dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                            dstSize = IntSize(
                                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                                (bitmap.height * scale).roundToInt().coerceAtLeast(1),
                            ),
                            filterQuality = FilterQuality.High,
                        )
                        if (kind == AppearanceCropKind.WALLPAPER) {
                            val lineColor = Color.White.copy(alpha = 0.28f)
                            val stroke = 1.dp.toPx()
                            for (i in 1..2) {
                                val x = size.width * i / 3f
                                val y = size.height * i / 3f
                                drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), stroke)
                                drawLine(lineColor, Offset(0f, y), Offset(size.width, y), stroke)
                            }
                        } else {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.28f),
                                radius = size.minDimension / 2f - 1.5.dp.toPx(),
                                style = Stroke(width = 1.dp.toPx()),
                            )
                        }
                    }
                }
                if (kind == AppearanceCropKind.WALLPAPER) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr(R.string.appearance_crop_hint),
                        color = Color.White.copy(alpha = 0.74f),
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.weight(1f))

                error?.let {
                    Text(
                        it,
                        color = AppPalette.statusDanger,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }

                GlassPane(
                    modifier = Modifier.fillMaxWidth(),
                    shape = continuousRoundedShape(22.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tr(R.string.appearance_crop_zoom), color = AppleSecondary, fontSize = 12.sp)
                        Slider(
                            value = zoom,
                            onValueChange = applyZoom,
                            valueRange = 1f..5f,
                            enabled = !saving,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        )
                        Text(
                            "${(zoom * 100).roundToInt()}%",
                            color = AppleInk,
                            fontSize = 12.sp,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(42.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CropActionButton(
                        label = tr(R.string.appearance_crop_cancel),
                        primary = false,
                        enabled = !saving,
                        onClick = onCancel,
                        modifier = Modifier.weight(1f),
                    )
                    CropActionButton(
                        label = tr(R.string.appearance_crop_reset),
                        primary = false,
                        enabled = !saving,
                        onClick = resetCrop,
                        modifier = Modifier.weight(1f),
                    )
                    CropActionButton(
                        label = if (saving) tr(R.string.appearance_crop_saving) else tr(R.string.appearance_crop_done),
                        primary = true,
                        enabled = !saving,
                        onClick = confirmCrop,
                        modifier = Modifier.weight(1.15f),
                    )
                }
            }
        }
    }
}

private fun clampCropCenter(value: Float, halfExtent: Float, imageSize: Float): Float {
    if (imageSize <= halfExtent * 2f) return imageSize / 2f
    return value.coerceIn(halfExtent, imageSize - halfExtent)
}

@Composable
private fun CropActionButton(
    label: String,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = continuousRoundedShape(50f)
    LinuxHubPressable(
        onClick = if (enabled) onClick else ({}),
        modifier = modifier.height(48.dp),
        pressedScale = 0.97f,
    ) {
        if (primary) {
            Box(
                modifier = Modifier.fillMaxSize().background(
                    if (enabled) AppleSelectionFill else AppleSelectionFill.copy(alpha = 0.34f),
                    shape,
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (enabled) AppleSelectionText else AppleSelectionText.copy(alpha = 0.55f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            GlassPane(modifier = Modifier.fillMaxSize(), shape = shape) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        label,
                        color = if (enabled) AppleInk else AppleSecondary.copy(alpha = 0.45f),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
