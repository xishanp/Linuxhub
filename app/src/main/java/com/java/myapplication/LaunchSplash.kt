package com.java.myapplication

import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.doro.terminal.shell.R
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

/** App 启动页：保持原来的黑底大图标 + Ubuntu 字样，1.1 秒后进入主页。 */
@Composable
internal fun LinuxHubLaunchSplash() {
    val ubuntuFont = FontFamily(Font(R.font.ubuntu_variable, weight = FontWeight.Normal))

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.splash_linuxhub_icon),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .aspectRatio(1f),
                contentScale = ContentScale.Fit,
            )
            Text(
                text = "Ubuntu",
                modifier = Modifier.padding(top = 18.dp),
                color = Color.White,
                fontFamily = ubuntuFont,
                fontSize = 38.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = (-0.6).sp,
            )
        }
    }
}

/**
 * 打开桌面 / 独立应用时的加载页：
 * 黑底播一遍开场视频，视频结束后**不换图**，直接让同一个视频画面往上移一点，
 * 然后在下方出现小进度圈和 Ubuntu 标识。一直显示到应用/桌面首帧出来。
 */
@Composable
internal fun DesktopBootSplash(
    modifier: Modifier = Modifier,
    onSequenceComplete: () -> Unit = {},
) {
    val ubuntuFont = FontFamily(Font(R.font.ubuntu_variable, weight = FontWeight.Normal))
    val onSequenceCompleteState by rememberUpdatedState(onSequenceComplete)
    val context = LocalContext.current
    LaunchedEffect(Unit) { AppAvatar.load(context) }
    val avatarPainter = rememberBootAvatarPainter()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val width = maxWidth
        val height = maxHeight

        // 视频 500×500，里面图标包围盒约 0.588；横屏下按高度约束，避免顶满屏幕。
        val videoSquare = minOf(width * 0.40f, height * 0.56f)

        var introFinished by remember { mutableStateOf(false) }
        var showChrome by remember { mutableStateOf(false) }
        var sequenceDone by remember { mutableStateOf(false) }

        LaunchedEffect(introFinished) {
            if (introFinished) {
                // 视频结束时只让同一个画面小幅上移，不切图片、不重建播放器。
                delay(130)
                showChrome = true
                delay(620)
                if (!sequenceDone) {
                    sequenceDone = true
                    onSequenceCompleteState()
                }
            }
        }

        val videoOffsetY by animateDpAsState(
            targetValue = if (introFinished) -height * 0.09f else 0.dp,
            animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
            label = "bootVideoLift",
        )
        val chromeAlpha by animateFloatAsState(
            targetValue = if (showChrome) 1f else 0f,
            animationSpec = tween(durationMillis = 360),
            label = "bootChromeAlpha",
        )

        // 视频、进度圈和标识都在同一个 Box 里；视频结束只改变它的 offset，
        // 播放器与 TextureView 实例保持不动，所以不会换图闪一下。
        IntroVideo(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = videoOffsetY)
                .size(videoSquare),
            onFinished = { introFinished = true },
        )

        if (introFinished) {
            // 标准 Material 不定进度圈，比之前缩小了一半以上。
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = height * 0.60f)
                    .size(16.dp)
                    .zIndex(2f),
                color = Color.White.copy(alpha = chromeAlpha),
                strokeWidth = 1.6.dp,
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = height * 0.78f)
                    .zIndex(2f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                // 沿用原来 Ubuntu 图标的位置和大小，换成圆形最大裁切的头像：
                // ContentScale.Crop 会铺满圆形，只裁掉四个边角。
                Image(
                    painter = avatarPainter,
                    contentDescription = "Ubuntu",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .graphicsLayer { alpha = chromeAlpha },
                )
                Text(
                    text = "Ubuntu",
                    color = Color.White.copy(alpha = chromeAlpha),
                    fontFamily = ubuntuFont,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Normal,
                    letterSpacing = (-0.6).sp,
                )
            }
        }
    }
}

/**
 * 用 TextureView + MediaPlayer 播开场视频。
 *
 * 不用 VideoView：它的 SurfaceView 在横屏/全屏/方向切换时会偶发不出帧，
 * 而 TextureView 直接作为普通 View 合成，必定跟着 Compose 一起显示。
 * 播完后不释放 MediaPlayer，让最后一帧一直保留，供上面的位移动画直接使用。
 */
@Composable
private fun IntroVideo(
    modifier: Modifier = Modifier,
    onFinished: () -> Unit,
) {
    val onFinishedState by rememberUpdatedState(onFinished)
    val playerRef = remember { AtomicReference<MediaPlayer?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            playerRef.getAndSet(null)?.let { player ->
                runCatching { player.stop() }
                runCatching { player.release() }
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        surfaceTexture: android.graphics.SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        playerRef.getAndSet(null)?.let { old ->
                            runCatching { old.release() }
                        }
                        val player = MediaPlayer()
                        playerRef.set(player)
                        runCatching {
                            ctx.resources.openRawResourceFd(R.raw.boot_intro).use { afd ->
                                player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                            }
                            player.setSurface(Surface(surfaceTexture))
                            player.isLooping = false
                            player.setOnPreparedListener { prepared -> prepared.start() }
                            player.setOnCompletionListener {
                                // 只通知结束；不要 release/reset，否则最后一帧会消失。
                                onFinishedState()
                            }
                            player.setOnErrorListener { _, _, _ ->
                                playerRef.compareAndSet(player, null)
                                runCatching { player.release() }
                                onFinishedState()
                                true
                            }
                            player.prepareAsync()
                        }.onFailure {
                            playerRef.compareAndSet(player, null)
                            runCatching { player.release() }
                            onFinishedState()
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(
                        surfaceTexture: android.graphics.SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) = Unit

                    override fun onSurfaceTextureDestroyed(
                        surfaceTexture: android.graphics.SurfaceTexture,
                    ): Boolean {
                        playerRef.getAndSet(null)?.let { player ->
                            runCatching { player.stop() }
                            runCatching { player.release() }
                        }
                        return true
                    }

                    override fun onSurfaceTextureUpdated(
                        surfaceTexture: android.graphics.SurfaceTexture,
                    ) = Unit
                }
            }
        },
    )
}
