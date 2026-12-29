package com.java.myapplication

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import java.io.File
import kotlinx.coroutines.launch

private const val LinuxHubRepoUrl = "https://github.com/xishanp/Linuxhub"
private const val HuskRepoUrl = "https://github.com/xishanp/Husk"
private const val HuskWdRepoUrl = "https://github.com/xishanp/HuskWD"
private const val AuthorUrl = "https://github.com/xishanp"
private const val SupportBilibiliUrl = "https://b23.tv/tZFGwJS"
private const val FeedbackEmail = "g15013815279@outlook.com"
private const val SupportCodeAsset = "about/linuxhub-appreciation-code.png"
private val SupportCodeDisplayName get() = tr(R.string.ui_about_support_code_filename)

// 两棵树各自发版，跟 App 的 versionName 无关，所以单独标出来；升级时同步改这两个常量。
private const val HuskCoreVersion = "0.0.65"
private const val HuskWdVersion = "1.0.0"

@Composable
internal fun LinuxHubAboutPage(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var supportDialogOpen by remember { mutableStateOf(false) }
    val updateScope = rememberCoroutineScope()
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateFound by remember { mutableStateOf<UpdateInfo?>(null) }
    val packageInfo = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0)
    }
    val versionName = packageInfo.versionName.orEmpty().ifBlank { "Myth-Horae" }
    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val saved = saveAppreciationCode(context)
            Toast.makeText(
                context,
                if (saved) tr(R.string.ui_about_saved_toast) else tr(R.string.ui_about_save_failed),
                Toast.LENGTH_SHORT,
            ).show()
            if (saved) supportDialogOpen = false
        } else {
            Toast.makeText(context, tr(R.string.ui_about_save_no_permission), Toast.LENGTH_SHORT).show()
        }
    }
    val saveSupportCode: () -> Unit = {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            val saved = saveAppreciationCode(context)
            Toast.makeText(
                context,
                if (saved) tr(R.string.ui_about_saved_toast) else tr(R.string.ui_about_save_failed),
                Toast.LENGTH_SHORT,
            ).show()
            if (saved) supportDialogOpen = false
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val listState = rememberLinuxHubLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().widthIn(max = 760.dp),
            contentPadding = PaddingValues(
                start = 24.dp,
                end = 24.dp,
                top = linuxHubPageContentTopPadding(),
                bottom = 150.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { LinuxHubContentTopProbe() }
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.home_linuxhub_mark),
                        contentDescription = "LinuxHub",
                        modifier = Modifier.size(148.dp),
                    )
                }
            }
            item {
                AboutGroup {
                    // 版本号这一行点一下就是「检查更新」，不再单独加一行。
                    AboutRow(
                        label = tr(R.string.ui_about_version),
                        value = if (checkingUpdate) tr(R.string.ui_about_checking) else versionName,
                        onClick = {
                            if (!checkingUpdate) {
                                checkingUpdate = true
                                updateScope.launch {
                                    when (val result = UpdateCenter.check(context, respectMute = false)) {
                                        is UpdateCheckResult.Available -> updateFound = result.info
                                        UpdateCheckResult.UpToDate ->
                                            Toast.makeText(context, tr(R.string.ui_about_up_to_date), Toast.LENGTH_SHORT).show()
                                        UpdateCheckResult.Failed ->
                                            Toast.makeText(context, tr(R.string.ui_about_check_failed), Toast.LENGTH_SHORT).show()
                                    }
                                    checkingUpdate = false
                                }
                            }
                        },
                    )
                    AboutDivider()
                    AboutRow(
                        label = "Husk",
                        value = HuskCoreVersion,
                        onClick = { openUri(context, HuskRepoUrl) },
                    )
                    AboutDivider()
                    AboutRow(
                        label = tr(R.string.ui_about_huskwd_version),
                        value = HuskWdVersion,
                        onClick = { openUri(context, HuskWdRepoUrl) },
                    )
                    AboutDivider()
                    AboutRow(
                        label = tr(R.string.ui_about_project_github),
                        value = "xishanp/Linuxhub",
                        onClick = { openUri(context, LinuxHubRepoUrl) },
                    )
                    AboutDivider()
                    AboutRow(
                        label = tr(R.string.ui_about_author),
                        value = "xishanp",
                        onClick = { openUri(context, AuthorUrl) },
                    )
                    AboutDivider()
                    AboutRow(
                        label = tr(R.string.ui_about_feedback),
                        value = FeedbackEmail,
                        onClick = { sendFeedback(context) },
                    )
                }
            }
            item {
                AboutGroup {
                    AboutLinkRow(
                        label = tr(R.string.ui_about_support_author),
                        onClick = { supportDialogOpen = true },
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = tr(R.string.ui_about_open_source_deps),
                color = AppleSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(7.dp))
            Text(
                text = "Kyant0 / AndroidLiquidGlass · Apache 2.0\n" +
                    "chrisbanes / haze · Jetpack Compose",
                color = AppleSecondary.copy(alpha = 0.58f),
                fontSize = 11.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Center,
            )
        }
        val pendingUpdate = updateFound
        if (pendingUpdate != null) {
            LinuxHubUpdateDialog(
                info = pendingUpdate,
                onDismiss = { updateFound = null },
                onDownload = { info ->
                    UpdateCenter.openDownload(context, info)
                    updateFound = null
                },
                onMute = { info ->
                    UpdateCenter.mute(context, info.versionCode)
                    updateFound = null
                },
            )
        }
        if (supportDialogOpen) {
            AboutSupportDialog(
                onDismiss = { supportDialogOpen = false },
                onDonate = saveSupportCode,
                onMoreSupport = {
                    supportDialogOpen = false
                    openUri(context, SupportBilibiliUrl)
                },
            )
        }
    }
}

@Composable
private fun AboutGroup(content: @Composable ColumnScope.() -> Unit) {
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(24.dp),



    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
            content = content,
        )
    }
}

@Composable
private fun AboutRow(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    LinuxHubPressable(onClick = onClick, pressedScale = 0.985f) {
        Row(
            modifier = Modifier.fillMaxWidth().height(55.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                color = AppleSecondary,
                fontSize = 13.sp,
            )
            Text(
                text = value,
                modifier = Modifier.weight(1.35f),
                color = AppleInk,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
            )
            if (onClick != null) {
                Spacer(Modifier.width(7.dp))
                Text("›", color = AppleSecondary.copy(alpha = 0.72f), fontSize = 19.sp)
            }
        }
    }
}

@Composable
private fun AboutDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(AppleHairline.copy(alpha = 0.58f)))
}

@Composable
private fun AboutLinkRow(label: String, onClick: () -> Unit) {
    LinuxHubPressable(onClick = onClick, pressedScale = 0.985f) {
        Row(
            modifier = Modifier.fillMaxWidth().height(55.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                color = AppleInk,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Text("›", color = AppleSecondary.copy(alpha = 0.72f), fontSize = 19.sp)
        }
    }
}

@Composable
private fun AboutSupportDialog(
    onDismiss: () -> Unit,
    onDonate: () -> Unit,
    onMoreSupport: () -> Unit,
) {
    GlassDialog(
        onDismiss = onDismiss,
        strength = GlassStyle.strength,
        blurRadius = GlassStyle.elevatedBlurRadius,
    ) {
        Text(
            text = tr(R.string.ui_about_support_author),
            color = AppleInk,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = tr(R.string.ui_about_support_body),
            color = AppleSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AboutGlassAction(tr(R.string.ui_about_tip), Modifier.weight(1f), onClick = onDonate)
            AboutGlassAction(tr(R.string.ui_about_bilibili), Modifier.weight(1f), onClick = onMoreSupport)
        }
    }
}

@Composable
private fun AboutGlassAction(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    LinuxHubPressable(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        pressedScale = 0.96f,
    ) {
        GlassPane(
            modifier = Modifier.fillMaxSize(),
            shape = continuousRoundedShape(14.dp),
            surfaceTint = Color.Transparent,
            blurRadius = GlassStyle.elevatedBlurRadius,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(label, color = AppleInk, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

private fun saveAppreciationCode(context: Context): Boolean = runCatching {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, SupportCodeDisplayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/LinuxHub")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error(tr(R.string.ui_about_error_gallery_entry))
        try {
            context.assets.open(SupportCodeAsset).use { input ->
                resolver.openOutputStream(uri)?.use { output -> input.copyTo(output) }
                    ?: error(tr(R.string.ui_about_error_gallery_write))
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) > 0) { tr(R.string.ui_about_error_gallery_finish) }
        } catch (failure: Throwable) {
            resolver.delete(uri, null, null)
            throw failure
        }
    } else {
        val directory = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "LinuxHub",
        )
        if (!directory.exists() && !directory.mkdirs()) error(tr(R.string.ui_about_error_gallery_dir))
        val destination = File(directory, SupportCodeDisplayName)
        context.assets.open(SupportCodeAsset).use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        MediaScannerConnection.scanFile(
            context,
            arrayOf(destination.absolutePath),
            arrayOf("image/png"),
            null,
        )
    }
}.isSuccess

private fun openUri(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

private fun sendFeedback(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:$FeedbackEmail")
                putExtra(Intent.EXTRA_SUBJECT, tr(R.string.ui_about_feedback_subject))
            }
        )
    }
}
