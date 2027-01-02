package com.java.myapplication

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** 一次检查更新的结果。 */
internal sealed interface UpdateCheckResult {
    data class Available(val info: UpdateInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object Failed : UpdateCheckResult
}

/** 拉取最新 Release 的结果：要和网络失败分开，不能把「没挂 update.json」也当成断网。 */
internal sealed interface UpdateFetchResult {
    data class Found(val info: UpdateInfo) : UpdateFetchResult
    data object NoManifest : UpdateFetchResult
    data object Failed : UpdateFetchResult
}

/** 只有拿到明确响应（有 manifest 或无 manifest）才刷新自动检查节流；网络失败不占 24 小时重试窗口。 */
internal val UpdateFetchResult.completesSuccessfully: Boolean
    get() = this !is UpdateFetchResult.Failed

/** 远端 `update.json` 解析出来的可用更新。 */
internal data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    /** 点「前往下载」时打开的地址：优先 APK 直链，缺省回落 release 页面。 */
    val downloadUrl: String,
    /** release 里写的一两句更新说明，可为空。 */
    val notes: String,
)

/**
 * 自动检查更新（走 GitHub Releases）。
 *
 * 发布端每次 Release 额外挂一个 `update.json`：
 * `{"versionCode":210,"versionName":"Myth-XXXX","apk":"LinuxHub-Myth-XXXX.apk","notes":"…"}`
 * app 读最新 release 的资产、拿 `update.json` 比较 versionCode（不比版本名字符串）。
 * 自动检查每天最多一次；断网/超时/接口报错全部静默，不影响启动。
 */
internal object UpdateCenter {
    private const val PREFS = "linuxhub-update"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_LAST_CHECK_CODE = "last_check_version_code"
    private const val KEY_MUTED_CODE = "muted_version_code"
    internal const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val TIMEOUT_MS = 5_000
    private const val MAX_BODY_BYTES = 256 * 1024
    private const val RELEASES_LATEST =
        "https://api.github.com/repos/xishanp/Linuxhub/releases/latest"
    internal const val UPDATE_ASSET = "update.json"
    private const val USER_AGENT = "LinuxHub-UpdateCheck"

    /** 进程内共享：本次运行里弹窗关掉后，切回主页不再重复弹。 */
    var available: UpdateInfo? by mutableStateOf(null)

    /**
     * 自动检查跑在自己的进程级作用域里：主页切到别的页面时组合的
     * LaunchedEffect 会被取消，之前会把进行中的请求一起掐掉，这次检查
     * 既没结果也没写节流时间，看起来就是「进主页没弹」。
     */
    private val autoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val autoCheckRunning = AtomicBoolean(false)

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun currentVersionCode(context: Context): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    }.getOrDefault(0)

    fun mutedVersionCode(context: Context): Int = prefs(context).getInt(KEY_MUTED_CODE, -1)

    /** 「不再提醒」只对这一个 versionCode 生效；更晚的版本照常弹。 */
    fun mute(context: Context, versionCode: Int) {
        prefs(context).edit().putInt(KEY_MUTED_CODE, versionCode).apply()
    }

    /**
     * 自动检查节流：同一版本身份下距上次检查超过 24 小时（或从没检查过）。
     * 装了另一版 APK（升级 / 降级 / 重装）后 last_check 的 versionCode 对不上，
     * 立即重新检查——否则刚在别的版本上查过一次，装回旧版测更新会被 24 小时
     * 节流静默吃掉（手动「版本检查」不看节流，所以看起来像「点进版本才会弹」）。
     */
    internal fun autoCheckDue(
        lastCheckMs: Long,
        lastCheckCode: Int,
        currentCode: Int,
        nowMs: Long,
    ): Boolean = lastCheckCode != currentCode ||
        lastCheckMs <= 0L ||
        nowMs - lastCheckMs >= CHECK_INTERVAL_MS

    fun shouldAutoCheck(context: Context): Boolean {
        val store = prefs(context)
        return autoCheckDue(
            lastCheckMs = store.getLong(KEY_LAST_CHECK, 0L),
            lastCheckCode = store.getInt(KEY_LAST_CHECK_CODE, -1),
            currentCode = currentVersionCode(context),
            nowMs = System.currentTimeMillis(),
        )
    }

    private fun recordCheck(context: Context) {
        prefs(context).edit()
            .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
            .putInt(KEY_LAST_CHECK_CODE, currentVersionCode(context))
            .apply()
    }

    /**
     * 主页一进来就调用：在进程级作用域里发起自动检查，结果写进 [available]。
     * 主页组合被销毁（切页、进「关于」等）不会取消请求；有新版时 [available]
     * 变化会驱动主页 Compose 重绘出更新弹窗。
     */
    fun requestAutoCheck(context: Context) {
        val app = context.applicationContext
        if (!shouldAutoCheck(app)) return
        if (!autoCheckRunning.compareAndSet(false, true)) return
        autoScope.launch {
            try {
                val result = check(app, respectMute = true)
                if (result is UpdateCheckResult.Available) available = result.info
            } finally {
                autoCheckRunning.set(false)
            }
        }
    }

    fun shouldPrompt(remoteCode: Int, currentCode: Int, mutedCode: Int): Boolean =
        remoteCode > currentCode && remoteCode != mutedCode

    /** 解析 `update.json`；纯函数，方便单测。 */
    internal fun parseManifest(
        manifestJson: String,
        assetUrls: Map<String, String>,
        releasePageUrl: String,
    ): UpdateInfo? {
        val manifest = runCatching { JSONObject(manifestJson) }.getOrNull() ?: return null
        val code = manifest.optInt("versionCode", 0)
        if (code <= 0) return null
        val apk = manifest.optString("apk").trim()
        val downloadUrl = manifest.optString("apkUrl").trim().takeIf { it.startsWith("http") }
            ?: assetUrls[apk]
            ?: releasePageUrl.takeIf { it.isNotBlank() }
            ?: return null
        val name = manifest.optString("versionName").trim().ifBlank { "versionCode $code" }
        return UpdateInfo(
            versionCode = code,
            versionName = name,
            downloadUrl = downloadUrl,
            notes = manifest.optString("notes").trim(),
        )
    }

    /** 把一次拉取结果和本地版本状态合成最终结果；纯函数，方便单测。 */
    internal fun resolveCheck(
        fetch: UpdateFetchResult,
        currentCode: Int,
        mutedCode: Int,
        respectMute: Boolean,
    ): UpdateCheckResult = when (fetch) {
        UpdateFetchResult.Failed -> UpdateCheckResult.Failed
        UpdateFetchResult.NoManifest -> UpdateCheckResult.UpToDate
        is UpdateFetchResult.Found -> {
            val muted = if (respectMute) mutedCode else -1
            if (shouldPrompt(fetch.info.versionCode, currentCode, muted)) {
                UpdateCheckResult.Available(fetch.info)
            } else {
                UpdateCheckResult.UpToDate
            }
        }
    }

    /**
     * 查一次更新。
     * 最新 Release 没挂 update.json 视为「已是最新」，不再冒充网络失败；
     * 只有请求 / 解析真的失败才返回 Failed。手动调用成功后也会刷新自动检查节流。
     * [respectMute] = false 用于关于页的手动检查：用户主动点的，被「不再提醒」的版本也给结果。
     */
    suspend fun check(context: Context, respectMute: Boolean = true): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            val fetch = try {
                fetchLatest()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                UpdateFetchResult.Failed
            }
            if (fetch.completesSuccessfully) {
                recordCheck(context)
            }
            resolveCheck(
                fetch = fetch,
                currentCode = currentVersionCode(context),
                mutedCode = mutedVersionCode(context),
                respectMute = respectMute,
            )
        }

    private fun fetchLatest(): UpdateFetchResult {
        val release = getJson(RELEASES_LATEST) ?: return UpdateFetchResult.Failed
        val assets = release.optJSONArray("assets") ?: return UpdateFetchResult.Failed
        val urls = LinkedHashMap<String, String>()
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name").trim()
            val url = asset.optString("browser_download_url").trim()
            if (name.isNotEmpty() && url.isNotEmpty()) urls[name] = url
        }
        val manifestUrl = urls[UPDATE_ASSET] ?: return UpdateFetchResult.NoManifest
        val manifestJson = getText(manifestUrl) ?: return UpdateFetchResult.Failed
        val info = parseManifest(manifestJson, urls, release.optString("html_url").trim())
            ?: return UpdateFetchResult.Failed
        return UpdateFetchResult.Found(info)
    }

    private fun getJson(url: String): JSONObject? =
        getText(url)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun getText(url: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input ->
                val buffer = ByteArray(8 * 1024)
                val out = java.io.ByteArrayOutputStream()
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    if (out.size() >= MAX_BODY_BYTES) break
                }
                out.toString("UTF-8")
            }
        } catch (_: Throwable) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** 打开下载地址；失败时静默（例如设备上没有浏览器）。 */
    fun openDownload(context: Context, info: UpdateInfo) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

/**
 * 主页「发现新版本」小弹窗：和文件传输页那套弹层同一个材质
 * （`GlassStyle.elevatedBlurRadius` 模糊玻璃），左「不再提醒」右「前往下载」。
 */
@Composable
internal fun LinuxHubUpdateDialog(
    info: UpdateInfo,
    onDismiss: () -> Unit,
    onDownload: (UpdateInfo) -> Unit,
    onMute: (UpdateInfo) -> Unit,
) {
    GlassDialog(
        onDismiss = onDismiss,
        strength = GlassStyle.strength,
        blurRadius = GlassStyle.elevatedBlurRadius,
    ) {
        Text(
            text = "发现新版本",
            color = AppleInk,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = info.versionName,
            color = AppleSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (info.notes.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            // 更新说明只占最多 4 行：发布页/说明再长也不会把玻璃弹窗撑爆。
            Text(
                text = info.notes,
                color = AppleSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UpdateGlassAction("不再提醒", Modifier.weight(1f)) { onMute(info) }
            UpdateGlassAction("前往下载", Modifier.weight(1f)) { onDownload(info) }
        }
    }
}

@Composable
private fun UpdateGlassAction(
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
