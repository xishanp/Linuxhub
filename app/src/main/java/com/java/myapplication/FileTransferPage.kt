package com.java.myapplication

import android.content.Context
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.util.LruCache
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.doro.terminal.shell.linux.ContainerPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Properties

/**
 * 文件传输。
 *
 * 主页「文件传输」→ 这里：三段状态卡片（传输中 / 未传输 / 已传输），最下面一整块玻璃
 * 是「传输资料」，点进去是照 MT 管理器那套用的双栏：左边安卓、右边 Linux，
 * 长按条目选中 → 底部「复制 / 移动」→ 到另一栏「粘贴」。
 *
 * 外观照 `AboutPage`：不自己刷底色，只铺 `LiquidGlassSurface`，行和卡片走
 * `LinuxHubPressable` 的弹簧缩放。不要另立一套样式。
 */

private val FtAccent: Color get() = AppPalette.statusGood
private val FtWarn: Color get() = AppPalette.statusWarning

internal enum class TransferPhase { PENDING, RUNNING, DONE, FAILED }

internal data class TransferItem(
    val id: Long,
    val name: String,
    val source: String,
    val targetDir: String,
    val bytes: Long,
    val toLinux: Boolean,
    val move: Boolean = false,
    val phase: TransferPhase = TransferPhase.PENDING,
    val progress: Float = 0f,
    val error: String? = null,
)

/**
 * 传输队列。前台只读 [items]，拷贝在后台线程串行跑：先排队（未传输），
 * 轮到它才变成传输中，完成后进已传输。
 */
internal object FileTransferStore {

    private val _items = MutableStateFlow<List<TransferItem>>(emptyList())
    val items: StateFlow<List<TransferItem>> = _items

    private val lock = Any()
    private var nextId = 1L
    private var worker: Thread? = null

    fun enqueue(files: List<File>, targetDir: String, toLinux: Boolean, move: Boolean = false) {
        if (files.isEmpty()) return
        val added = mutableListOf<TransferItem>()
        synchronized(lock) {
            for (file in files) {
                added += TransferItem(
                    id = nextId++,
                    name = file.name,
                    source = file.absolutePath,
                    targetDir = targetDir,
                    bytes = sizeOf(file),
                    toLinux = toLinux,
                    move = move,
                )
            }
            _items.value = _items.value + added
        }
        ensureWorker()
    }

    fun clearFinished() {
        synchronized(lock) {
            _items.value = _items.value.filter {
                it.phase == TransferPhase.RUNNING || it.phase == TransferPhase.PENDING
            }
        }
    }

    fun retry(id: Long) {
        synchronized(lock) {
            _items.value = _items.value.map {
                if (it.id == id && it.phase == TransferPhase.FAILED) {
                    it.copy(phase = TransferPhase.PENDING, progress = 0f, error = null)
                } else {
                    it
                }
            }
        }
        ensureWorker()
    }

    private fun ensureWorker() {
        synchronized(lock) {
            if (worker?.isAlive == true) return
            worker = Thread({
                while (true) {
                    val next = synchronized(lock) {
                        val pending = _items.value.firstOrNull { it.phase == TransferPhase.PENDING }
                            ?: return@synchronized null
                        _items.value = _items.value.map {
                            if (it.id == pending.id) it.copy(phase = TransferPhase.RUNNING, progress = 0f) else it
                        }
                        _items.value.first { it.id == pending.id }
                    } ?: break
                    run(next)
                }
            }, "husk-file-transfer").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun run(item: TransferItem) {
        val src = File(item.source)
        val dstDir = File(item.targetDir)
        try {
            if (!dstDir.exists()) dstDir.mkdirs()
            val dst = uniqueTarget(dstDir, src.name)
            copyWithProgress(src, dst) { fraction ->
                synchronized(lock) {
                    _items.value = _items.value.map {
                        if (it.id == item.id) it.copy(progress = fraction) else it
                    }
                }
            }
            if (item.move) {
                // 移动 = 复制成功之后才删源，中途失败不会丢文件。
                runCatching { src.deleteRecursively() }
            }
            synchronized(lock) {
                _items.value = _items.value.map {
                    if (it.id == item.id) it.copy(phase = TransferPhase.DONE, progress = 1f) else it
                }
            }
        } catch (failure: Throwable) {
            synchronized(lock) {
                _items.value = _items.value.map {
                    if (it.id == item.id) {
                        it.copy(
                            phase = TransferPhase.FAILED,
                            error = failure.message ?: failure.javaClass.simpleName,
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    /** 同名不覆盖：`a.jpg` → `a (1).jpg`。 */
    private fun uniqueTarget(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($index)$ext")
            index++
        }
        return candidate
    }

    private fun copyWithProgress(src: File, dst: File, onProgress: (Float) -> Unit) {
        if (src.isDirectory) {
            dst.mkdirs()
            val children = src.listFiles().orEmpty()
            children.forEachIndexed { index, child ->
                copyWithProgress(child, File(dst, child.name)) { inner ->
                    onProgress((index + inner) / children.size.coerceAtLeast(1))
                }
            }
            return
        }
        val total = src.length().coerceAtLeast(1L)
        var copied = 0L
        src.inputStream().use { input ->
            dst.outputStream().use { output ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    copied += read
                    onProgress((copied.toFloat() / total).coerceIn(0f, 1f))
                }
            }
        }
        // 保留时间戳，方便在桌面里按时间排序。
        dst.setLastModified(src.lastModified())
    }

    private fun sizeOf(file: File): Long =
        if (file.isDirectory) {
            file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } else {
            file.length()
        }
}


@Composable
internal fun FileTransferPage(onBack: () -> Unit) {
    val context = LocalContext.current
    if (isMaterial3Ui) {
        // M3 下「传输」直接是双栏工作页：外层「传输中 / 未传输 / 已传输」状态页
        // 和底部“传输”入口不再需要，也不留二级页返回箭头。
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            TransferBrowserScreen(
                context = context,
                onBack = onBack,
                modifier = Modifier.fillMaxSize().widthIn(max = 760.dp),
            )
        }
        return
    }
    var browsing by remember { mutableStateOf(false) }
    val items by FileTransferStore.items.collectAsState()

    BackHandler(enabled = browsing) { browsing = false }

    // 和「关于」页同一个骨架：不刷底色，只铺 LiquidGlassSurface。
    // 只让内容避状态栏；底部由各自的底栏自己处理手势区 inset，免得底部叠出一条白。
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.fillMaxSize().widthIn(max = 760.dp)) {
            // 列表 ⇄ 双栏浏览器要有进/退动画，之前是硬切，返回时像"页面没了"。
            AnimatedContent(
                targetState = browsing,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    if (targetState) {
                        (slideInHorizontally { it / 6 } + fadeIn()) togetherWith fadeOut()
                    } else {
                        (slideInHorizontally { -it / 6 } + fadeIn()) togetherWith
                            (slideOutHorizontally { it / 6 } + fadeOut())
                    }
                },
                label = "file-transfer-pages",
            ) { isBrowsing ->
                if (isBrowsing) {
                    TransferBrowserScreen(
                        context = context,
                        onBack = { browsing = false },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                            TransferStatusList(
                                items,
                                modifier = Modifier.weight(1f).padding(top = linuxHubPageContentTopPadding()),
                            )
                            Spacer(Modifier.height(10.dp))
                            TransferEntryBar(
                                modifier = if (isMaterial3Ui) Modifier.padding(bottom = 12.dp)
                                else Modifier.navigationBarsPadding().padding(bottom = 8.dp),
                                onClick = { browsing = true },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 页面最下面那一整块玻璃。 */
@Composable
private fun TransferEntryBar(modifier: Modifier = Modifier, onClick: () -> Unit) {
    LinuxHubPressable(onClick = onClick, modifier = modifier.fillMaxWidth(), pressedScale = 0.985f) {
        GlassPane(
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = continuousRoundedShape(30.dp),



        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (isMaterial3Ui) tr(R.string.m3_tab_transfer) else tr(R.string.file_transfer_entry),
                    color = AppleInk,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * 三段状态，照第一款参考图：一行标题 + 数量 + 展开箭头，展开才是内容，
 * 整块是一张玻璃卡（和「关于」页的状态卡同形）。
 */
@Composable
private fun TransferStatusList(items: List<TransferItem>, modifier: Modifier = Modifier) {
    val sections = listOf(
        StatusSection(
            key = "running",
            title = tr(R.string.file_section_transferring),
            rows = items.filter { it.phase == TransferPhase.RUNNING || it.phase == TransferPhase.FAILED },
            emptyText = tr(R.string.file_section_transferring_empty),
        ),
        StatusSection(
            key = "pending",
            title = tr(R.string.file_section_pending),
            rows = items.filter { it.phase == TransferPhase.PENDING },
            emptyText = tr(R.string.file_section_pending_empty),
        ),
        StatusSection(
            key = "done",
            title = tr(R.string.file_section_done),
            rows = items.filter { it.phase == TransferPhase.DONE },
            emptyText = tr(R.string.file_section_done_empty),
        ),
    )
    var opened by remember { mutableStateOf(setOf("running", "pending", "done")) }

    val listState = rememberLinuxHubLazyListState()
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 10.dp),
    ) {
        item { LinuxHubContentTopProbe() }
        item {
            GlassPane(
                modifier = Modifier.fillMaxWidth(),
                shape = continuousRoundedShape(24.dp),



            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp)) {
                    sections.forEachIndexed { index, section ->
                        StatusSectionRow(
                            title = section.title,
                            count = section.rows.size,
                            open = section.key in opened,
                            onToggle = {
                                opened = if (section.key in opened) opened - section.key else opened + section.key
                            },
                        )
                        if (section.key in opened) {
                            if (section.rows.isEmpty()) {
                                Text(
                                    text = section.emptyText,
                                    modifier = Modifier.padding(start = 2.dp, top = 2.dp, bottom = 12.dp),
                                    color = AppleSecondary.copy(alpha = 0.85f),
                                    fontSize = 11.sp,
                                )
                            } else {
                                section.rows.forEach { TransferRow(it) }
                            }
                        }
                        if (index != sections.lastIndex) TransferDivider()
                    }
                }
            }
        }
    }
}

private data class StatusSection(
    val key: String,
    val title: String,
    val rows: List<TransferItem>,
    val emptyText: String,
)

@Composable
private fun StatusSectionRow(title: String, count: Int, open: Boolean, onToggle: () -> Unit) {
    LinuxHubPressable(onClick = onToggle, modifier = Modifier.fillMaxWidth(), pressedScale = 0.985f) {
        Row(
            modifier = Modifier.fillMaxWidth().height(50.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, color = AppleInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(6.dp))
            Text("($count)", color = AppleSecondary, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            Text(
                text = if (open) "⌄" else "‹",
                color = AppleSecondary.copy(alpha = 0.8f),
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun TransferRow(item: TransferItem) {
    Row(
        modifier = Modifier.fillMaxWidth().height(46.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (item.toLinux) "→" else "←",
            color = AppleSecondary.copy(alpha = 0.7f),
            fontSize = 13.sp,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.name,
                color = AppleInk,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when (item.phase) {
                    TransferPhase.DONE -> tr(
                        when {
                            item.move && item.toLinux -> R.string.file_row_done_move_linux
                            item.move -> R.string.file_row_done_move_android
                            item.toLinux -> R.string.file_row_done_copy_linux
                            else -> R.string.file_row_done_copy_android
                        },
                        formatBytes(item.bytes),
                    )
                    TransferPhase.RUNNING -> "${formatBytes(item.bytes)} · ${(item.progress * 100).toInt()}%"
                    TransferPhase.PENDING -> tr(R.string.file_row_pending, formatBytes(item.bytes))
                    TransferPhase.FAILED -> item.error ?: tr(R.string.file_row_failed)
                },
                color = if (item.phase == TransferPhase.FAILED) FtWarn else AppleSecondary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = when (item.phase) {
                TransferPhase.DONE -> "✓"
                TransferPhase.RUNNING -> "${(item.progress * 100).toInt()}%"
                TransferPhase.FAILED -> "!"
                else -> "…"
            },
            color = if (item.phase == TransferPhase.FAILED) FtWarn else FtAccent,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private enum class PaneSide { ANDROID, LINUX }

private enum class EditMode { COPY, MOVE }

private data class Carried(val files: List<File>, val from: PaneSide, val mode: EditMode)

/**
 * 传输资料：照 MT 管理器的双栏。顶部是当前目录路径和统计，中间左右两栏，
 * 每行「图标 + 名称 + 修改时间」，底部一排工具图标。长按选中后底栏变成
 * 「复制 / 移动 / 删除」，选完到另一栏按「粘贴」。
 */
@Composable
private fun TransferBrowserScreen(context: Context, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val paths = remember(context) { ContainerPaths(context) }
    val androidRoot = remember { File("/storage/emulated/0") }
    val linuxRoot = remember(paths) { paths.rootfsDir }
    val linuxHome = remember(context, linuxRoot) { resolveLinuxHome(paths) }

    // 每栏一条历史 + 游标：像 MT 一样，‹ › 是当前栏的后退/前进，不是全局的。
    var androidHistory by remember { mutableStateOf(listOf(androidRoot)) }
    var androidCursor by remember { mutableStateOf(0) }
    var linuxHistory by remember { mutableStateOf(listOf(linuxHome)) }
    var linuxCursor by remember { mutableStateOf(0) }

    val androidDir = androidHistory[androidCursor]
    val linuxDir = linuxHistory[linuxCursor]

    var androidEntries by remember { mutableStateOf(emptyList<File>()) }
    var linuxEntries by remember { mutableStateOf(emptyList<File>()) }
    // side 跟着「最后一次操作的那一栏」走：工具栏、顶部路径、选中归属都用它。
    var side by remember { mutableStateOf(PaneSide.ANDROID) }
    var selectionSide by remember { mutableStateOf(PaneSide.ANDROID) }
    var selection by remember { mutableStateOf(setOf<String>()) }
    var carried by remember { mutableStateOf<Carried?>(null) }
    var reloadTick by remember { mutableStateOf(0) }
    var creatingFolder by remember { mutableStateOf(false) }
    // MT 那套：长按 → 勾选 + 操作菜单；属性/重命名各自一个对话框。
    var menuTarget by remember { mutableStateOf<File?>(null) }
    var infoTarget by remember { mutableStateOf<File?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(androidDir, reloadTick) {
        androidEntries = withContext(Dispatchers.IO) { listEntries(androidDir, PaneSide.ANDROID) }
    }
    LaunchedEffect(linuxDir, reloadTick) {
        linuxEntries = withContext(Dispatchers.IO) { listEntries(linuxDir, PaneSide.LINUX) }
    }

    fun dirOf(target: PaneSide) = if (target == PaneSide.ANDROID) androidDir else linuxDir
    fun rootOf(target: PaneSide) = if (target == PaneSide.ANDROID) androidRoot else linuxRoot
    fun entriesOf(target: PaneSide) = if (target == PaneSide.ANDROID) androidEntries else linuxEntries
    fun historyOf(target: PaneSide) = if (target == PaneSide.ANDROID) androidHistory else linuxHistory
    fun cursorOf(target: PaneSide) = if (target == PaneSide.ANDROID) androidCursor else linuxCursor

    fun navigate(target: PaneSide, dir: File) {
        side = target
        selectionSide = target
        selection = emptySet()
        if (target == PaneSide.ANDROID) {
            val cut = androidHistory.take(androidCursor + 1)
            androidHistory = if (cut.last().absolutePath == dir.absolutePath) cut else cut + dir
            androidCursor = androidHistory.lastIndex
        } else {
            val cut = linuxHistory.take(linuxCursor + 1)
            linuxHistory = if (cut.last().absolutePath == dir.absolutePath) cut else cut + dir
            linuxCursor = linuxHistory.lastIndex
        }
    }

    fun step(target: PaneSide, delta: Int) {
        side = target
        selectionSide = target
        selection = emptySet()
        if (target == PaneSide.ANDROID) {
            val next = androidCursor + delta
            if (next in androidHistory.indices) androidCursor = next
        } else {
            val next = linuxCursor + delta
            if (next in linuxHistory.indices) linuxCursor = next
        }
    }

    fun goUp(target: PaneSide) {
        val dir = dirOf(target)
        if (dir.absolutePath == rootOf(target).absolutePath) return
        val parent = dir.parentFile ?: return
        navigate(target, parent)
    }

    // 系统返回键按「当前这一步」倒着退：新文件夹对话框 → 选中/待粘贴 → 上一层目录
    // → 退出浏览回传输列表。这层不接管的话，返回键会一路退到安卓桌面。
    BackHandler {
        when {
            creatingFolder -> creatingFolder = false
            selection.isNotEmpty() || carried != null -> {
                selection = emptySet()
                carried = null
            }
            dirOf(side).absolutePath != rootOf(side).absolutePath -> goUp(side)
            else -> onBack()
        }
    }

    fun toggle(name: String, on: PaneSide) {
        if (carried != null) return
        side = on
        if (selectionSide != on) {
            selectionSide = on
            selection = setOf(name)
        } else {
            selection = if (name in selection) selection - name else selection + name
        }
    }

    fun selectedFiles() = selection.mapNotNull { File(dirOf(side), it).takeIf(File::exists) }

    fun deleteFiles(fallback: File? = null) {
        val files = selectedFiles().ifEmpty { listOfNotNull(fallback) }
        if (files.isEmpty()) return
        files.forEach { runCatching { it.deleteRecursively() } }
        selection = emptySet()
        reloadTick++
    }

    fun carry(mode: EditMode) {
        val files = selectedFiles()
        if (files.isEmpty()) return
        carried = Carried(files, side, mode)
        selection = emptySet()
    }

    fun paste(target: PaneSide) {
        val pending = carried ?: return
        if (pending.from == target) return
        FileTransferStore.enqueue(
            files = pending.files.filter { it.exists() },
            targetDir = dirOf(target).absolutePath,
            toLinux = target == PaneSide.LINUX,
            move = pending.mode == EditMode.MOVE,
        )
        side = target
        carried = null
        reloadTick++
    }

    val otherSide = if (side == PaneSide.ANDROID) PaneSide.LINUX else PaneSide.ANDROID

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(top = linuxHubPageContentTopPadding())) {
        Row(Modifier.fillMaxWidth().weight(1f)) {
            PaneColumn(
                sideLabel = tr(R.string.file_pane_android),
                path = displayPath(androidDir, androidRoot, PaneSide.ANDROID, linuxHome),
                root = androidRoot,
                dir = androidDir,
                entries = androidEntries,
                marked = if (selectionSide == PaneSide.ANDROID) selection else emptySet(),
                active = side == PaneSide.ANDROID,
                modifier = Modifier.weight(1f),
                onOpen = { navigate(PaneSide.ANDROID, it) },
                onTap = { toggle(it, PaneSide.ANDROID) },
                onOpenFile = { openWithSystem(context, it) },
                onRequestMenu = { menuTarget = it },
            )
            Box(Modifier.width(1.dp).fillMaxHeight().background(AppleHairline.copy(alpha = 0.7f)))
            PaneColumn(
                sideLabel = "Linux",
                path = displayPath(linuxDir, linuxRoot, PaneSide.LINUX, linuxHome),
                root = linuxRoot,
                dir = linuxDir,
                entries = linuxEntries,
                marked = if (selectionSide == PaneSide.LINUX) selection else emptySet(),
                active = side == PaneSide.LINUX,
                modifier = Modifier.weight(1f),
                onOpen = { navigate(PaneSide.LINUX, it) },
                onTap = { toggle(it, PaneSide.LINUX) },
                onOpenFile = { infoTarget = it },
                onRequestMenu = { menuTarget = it },
            )
        }
        BrowserToolbar(
            modifier = (if (isMaterial3Ui) Modifier else Modifier.navigationBarsPadding())
                .padding(top = 8.dp, bottom = if (isMaterial3Ui) 12.dp else 8.dp),
            canGoBack = cursorOf(side) > 0,
            canForward = cursorOf(side) < historyOf(side).lastIndex,
            canGoUp = dirOf(side).absolutePath != rootOf(side).absolutePath,
            onBack = { step(side, -1) },
            onForward = { step(side, +1) },
            onUp = { goUp(side) },
            onNewFolder = { creatingFolder = true },
            onRefresh = { reloadTick++ },
        )
        }
    }

    menuTarget?.let { target ->
        FileActionSheet(
            file = target,
            isLinux = selectionSide == PaneSide.LINUX,
            destLabel = (if (otherSide == PaneSide.LINUX) "Linux" else tr(R.string.file_pane_android)) + " " +
                displayPath(dirOf(otherSide), rootOf(otherSide), otherSide),
            onTransfer = { mode ->
                val files = selectedFiles().ifEmpty { listOf(target) }
                FileTransferStore.enqueue(
                    files = files.filter { it.exists() },
                    targetDir = dirOf(otherSide).absolutePath,
                    toLinux = otherSide == PaneSide.LINUX,
                    move = mode == EditMode.MOVE,
                )
                selection = emptySet()
                reloadTick++
            },
            onDismiss = { menuTarget = null },
            onOpen = {
                menuTarget = null
                if (selectionSide == PaneSide.ANDROID) openWithSystem(context, target) else infoTarget = target
            },
            onRename = { menuTarget = null; renameTarget = target },
            onInfo = { menuTarget = null; infoTarget = target },
            onDelete = { menuTarget = null; deleteFiles(target) },
            onShare = { menuTarget = null; shareFile(context, target) },
        )
    }

    infoTarget?.let { target ->
        FileInfoDialog(
            file = target,
            onDismiss = { infoTarget = null },
            onCopyToAndroid = {
                infoTarget = null
                FileTransferStore.enqueue(
                    files = listOf(target),
                    targetDir = File(androidRoot, "Download").absolutePath,
                    toLinux = false,
                )
                reloadTick++
            },
        )
    }

    renameTarget?.let { target ->
        RenameDialog(
            current = target.name,
            onDismiss = { renameTarget = null },
            onConfirm = { name ->
                renameTarget = null
                val dest = File(target.parentFile, name)
                if (name.isNotBlank() && name != target.name && !dest.exists()) {
                    runCatching { target.renameTo(dest) }
                    reloadTick++
                }
            },
        )
    }

    if (creatingFolder) {
        NewFolderDialog(
            onDismiss = { creatingFolder = false },
            onConfirm = { name ->
                creatingFolder = false
                runCatching { File(dirOf(side), name).mkdirs() }
                reloadTick++
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaneColumn(
    sideLabel: String,
    path: String,
    root: File,
    dir: File,
    entries: List<File>,
    marked: Set<String>,
    active: Boolean,
    modifier: Modifier = Modifier,
    onOpen: (File) -> Unit,
    onTap: (String) -> Unit,
    onOpenFile: (File) -> Unit,
    onRequestMenu: (File) -> Unit,
) {
    Column(modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = sideLabel,
                color = if (active) AppleInk else AppleSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = path,
                modifier = Modifier.weight(1f),
                color = AppleSecondary.copy(alpha = 0.8f),
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            val parent = dir.parentFile
            if (parent != null && dir.absolutePath != root.absolutePath) {
                item {
                    FileEntryRow(
                        label = "..",
                        detail = "",
                        file = null,
                        isDir = true,
                        kind = FileKind.OTHER,
                        selected = false,
                        onClick = { onOpen(parent) },
                        onLongClick = {},
                    )
                }
            }
            items(entries.size) { index ->
                val file = entries[index]
                FileEntryRow(
                    label = entryLabel(file, root),
                    detail = entryDetail(file),
                    file = file,
                    isDir = file.isDirectory,
                    kind = if (file.isDirectory) FileKind.OTHER else fileKind(file.name),
                    selected = file.name in marked,
                    // 单击：目录进目录，文件打开；只有已经在选择态里，单击才是勾选。
                    onClick = {
                        when {
                            marked.isNotEmpty() -> onTap(file.name)
                            file.isDirectory -> onOpen(file)
                            else -> onOpenFile(file)
                        }
                    },
                    // 长按：勾上它，并弹出 MT 那套操作菜单
                    onLongClick = {
                        onTap(file.name)
                        onRequestMenu(file)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileEntryRow(
    label: String,
    detail: String,
    file: File?,
    isDir: Boolean,
    kind: FileKind,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    LinuxHubPressable(modifier = Modifier.fillMaxWidth(), pressedScale = 0.97f) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(continuousRoundedShape(10.dp))
                .background(if (selected) FtAccent.copy(alpha = 0.16f) else Color.Transparent)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 6.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 文件夹与文件共用 40dp 的槽，视觉才会齐平（文件夹造型本身不变）
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                if (isDir || file == null) {
                    FileGlyph(
                        isDir = true,
                        kind = kind,
                        name = "",
                        selected = selected,
                        modifier = Modifier.size(30.dp),
                    )
                } else {
                    FileThumb(
                        file = file,
                        kind = kind,
                        selected = selected,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = label,
                    color = AppleInk,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        color = AppleSecondary.copy(alpha = 0.85f),
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private enum class FileKind { IMAGE, VIDEO, AUDIO, ARCHIVE, PACKAGE, CODE, TEXT, PDF, DOC, SHEET, SLIDES, FONT, BINARY, OTHER }

// 下面这几组扩展名不是拍脑袋分的，是照着 MT 管理器 2.26.6 里那张
// 「扩展名 → MIME」表抄的（161 项），分组也照它的 MIME 前缀走。
private val ImageExts = setOf(
    "jpeg", "jpg", "bmp", "gif", "ico", "png", "webp", "heic", "heif",
    "svg", "9.png", "tga",
)
private val VideoExts = setOf(
    "3gp", "3gpp", "asf", "avi", "mp4", "mpe", "mpeg", "mpg", "mpg4", "m4u",
    "m4v", "mov", "rmvb", "wmv", "flv", "ogv", "mkv", "dv", "webm", "ts", "ts-movie",
)
private val AudioExts = setOf(
    "m4a", "m4b", "m4p", "mp2", "mp3", "mpga", "ogg", "wav", "wma", "flac",
    "amr", "mid", "midi", "oga", "aac", "weba", "rpm",
)
private val ArchiveExts = setOf(
    "zip", "aab", "mtz", "hwt", "bds", "7z", "arj", "cab", "chm", "cpio", "iso",
    "lzh", "lzma", "rar", "wim", "xar", "ntfs", "udf", "z", "zl", "zli", "zlib",
    "tar", "gz", "tar.gz", "tgz", "taz", "xz", "tar.xz", "txz", "zst", "zstd",
    "tar.zst", "tar.zstd", "bz2", "tar.bz2", "tbz2", "tbz", "lz4", "tar.lz4", "deb",
)
private val PackageExts = setOf(
    "apk", "apk.1", "apex", "apks", "xapk", "apkm", "jar", "mtp",
    "dex", "arsc", "odex", "oat",
)
private val CodeExts = setOf(
    "htm", "html", "c", "h", "js", "py", "cc", "go", "kt", "bat", "php",
    "cpp", "hpp", "lua", "java", "smali", "rs", "sh", "rc", "zshrc",
    "bashrc", "bash_history", "xml", "kml", "json", "yml", "yaml", "css",
    "plist", "iml", "mtcr",
)
private val TextExts = setOf(
    "txt", "log", "md", "mf", "sf", "mtd", "mtl", "mtsx", "m3u", "csv",
    "cfg", "ini", "conf", "prop", "properties",
)
private val SubtitleExts = setOf("ass", "ssa", "srt", "vtt", "ttml")
private val DocExts = setOf("doc", "docx")
private val SheetExts = setOf("xls", "xlsx")
private val SlideExts = setOf("ppt", "pptx")
private val FontExts = setOf("ttf", "ttc", "otf", "woff")
private val BinaryExts = setOf(
    "class", "bks", "jks", "keystore", "torrent", "img", "om", "so", "bin", "elf",
)

private fun fileKind(name: String): FileKind {
    val dot = name.lastIndexOf('.')
    val ext = if (dot in 0 until name.length - 1) name.substring(dot + 1).lowercase() else ""
    return when {
        ext.isEmpty() -> FileKind.OTHER
        ext in ImageExts -> FileKind.IMAGE
        ext in VideoExts -> FileKind.VIDEO
        ext in AudioExts -> FileKind.AUDIO
        ext in ArchiveExts -> FileKind.ARCHIVE
        ext in PackageExts -> FileKind.PACKAGE
        ext in CodeExts -> FileKind.CODE
        ext == "pdf" -> FileKind.PDF
        ext in DocExts -> FileKind.DOC
        ext in SheetExts -> FileKind.SHEET
        ext in SlideExts -> FileKind.SLIDES
        ext in FontExts -> FileKind.FONT
        ext in BinaryExts -> FileKind.BINARY
        ext in SubtitleExts -> FileKind.TEXT
        ext in TextExts -> FileKind.TEXT
        else -> FileKind.OTHER
    }
}

/** 每种类型一个色，和 MT 一样"不看名字也知道是什么"。 */
private fun kindTint(kind: FileKind): Color = when (kind) {
    FileKind.IMAGE -> Color(0xFF34C759)
    FileKind.VIDEO -> Color(0xFFFF9500)
    FileKind.AUDIO -> Color(0xFF32ADE6)
    FileKind.ARCHIVE -> Color(0xFFA98A5B)
    FileKind.PACKAGE -> Color(0xFF1F9D55)
    FileKind.CODE -> Color(0xFF2F6FED)
    FileKind.TEXT -> Color(0xFF2F6FED)
    FileKind.PDF -> Color(0xFFFF3B30)
    FileKind.DOC -> Color(0xFF007AFF)
    FileKind.SHEET -> Color(0xFF00A699)
    FileKind.SLIDES -> Color(0xFFFFB300)
    FileKind.FONT -> Color(0xFFBF5AF2)
    FileKind.BINARY -> Color(0xFF636366)
    FileKind.OTHER -> Color(0xFF9A9AA0)
}

/**
 * 文件夹保持原样；文件按类型画「折角纸 + 类别记号 + 类别色」。
 * 之前所有非目录都画同一个圆角方块，所以 jpg / zip / apk / sh 长得一模一样。
 */
/**
 * 目录保持原来的文件夹造型；文件统一成「圆角方片 + 类别色 + 类别记号」，
 * 一看形状就知道是什么：图片有山和太阳，视频是播放键，音频是音符，
 * 压缩包是拉链，安卓应用直接画安卓机器人，代码是 `</>`，字体是 A。
 */
/**
 * 文件夹：**原样不动**（原来的顶盖 + 圆角矩形，原来的颜色）。
 * 文件：按后缀取 Material Symbols 开源图标（Apache-2.0），并配该格式的品牌色。
 * 有真图的（图片/视频/APK）仍然优先显示真图。
 */
@Composable
private fun FileGlyph(
    isDir: Boolean,
    kind: FileKind,
    name: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!isDir) {
        val spec = fileIconSpec(name, kind)
        Icon(
            painter = painterResource(spec.res),
            contentDescription = null,
            tint = if (selected) FtAccent else spec.tint,
            modifier = modifier,
        )
        return
    }
    val fill = if (selected) FtAccent.copy(alpha = 0.9f) else AppleSecondary.copy(alpha = 0.62f)
    Canvas(modifier) {
        val r = CornerRadius(size.width * 0.12f, size.width * 0.12f)
        val tabH = size.height * 0.2f
        drawRoundRect(
            color = fill,
            topLeft = Offset(0f, tabH * 0.6f),
            size = Size(size.width * 0.46f, tabH * 1.4f),
            cornerRadius = r,
        )
        drawRoundRect(
            color = fill,
            topLeft = Offset(0f, tabH * 1.2f),
            size = Size(size.width, size.height - tabH * 1.2f),
            cornerRadius = r,
        )
    }
}

private data class FileIconSpec(val res: Int, val tint: Color)

/**
 * 后缀 → 图标 + 颜色。**"html 就该是 html 的图标"**，不再让所有代码文件共用一个。
 */
private fun fileIconSpec(name: String, kind: FileKind): FileIconSpec {
    val dot = name.lastIndexOf('.')
    val ext = if (dot in 0 until name.length - 1) name.substring(dot + 1).lowercase() else ""
    return when (ext) {
        "html", "htm", "xhtml", "shtml" ->
            FileIconSpec(R.drawable.ic_file_html, Color(0xFFE44D26))
        "css", "scss", "sass", "less", "styl" ->
            FileIconSpec(R.drawable.ic_file_css, Color(0xFF2A7DE1))
        "js", "mjs", "cjs", "jsx", "ts", "tsx", "vue", "svelte" ->
            FileIconSpec(R.drawable.ic_file_javascript, Color(0xFFD9B300))
        "json", "json5", "yml", "yaml", "toml", "ini", "conf", "cfg",
        "prop", "properties", "plist", "iml", "mtd", "mtl", "mtsx" ->
            FileIconSpec(R.drawable.ic_file_data, Color(0xFF00A699))
        "md", "markdown", "mdx" ->
            FileIconSpec(R.drawable.ic_file_markdown, Color(0xFF4285F4))
        "sh", "bash", "zsh", "zshrc", "bashrc", "bash_history", "rc", "fish", "ps1" ->
            FileIconSpec(R.drawable.ic_file_terminal, Color(0xFF3FA34D))
        "bat", "cmd" ->
            FileIconSpec(R.drawable.ic_file_terminal, Color(0xFF4C6EF5))
        "py", "pyc", "ipynb" ->
            FileIconSpec(R.drawable.ic_file_code, Color(0xFF3776AB))
        "c", "h", "cpp", "cc", "cxx", "hpp", "m", "mm" ->
            FileIconSpec(R.drawable.ic_file_code, Color(0xFF5C6BC0))
        "rs" -> FileIconSpec(R.drawable.ic_file_code, Color(0xFFB7410E))
        "go" -> FileIconSpec(R.drawable.ic_file_code, Color(0xFF00ACD7))
        "java", "class", "dex", "smali", "kt", "kts", "gradle" ->
            FileIconSpec(R.drawable.ic_file_code, Color(0xFFB07219))
        "php" -> FileIconSpec(R.drawable.ic_file_code, Color(0xFF6C7EB7))
        "rb" -> FileIconSpec(R.drawable.ic_file_code, Color(0xFFCC342D))
        "lua" -> FileIconSpec(R.drawable.ic_file_code, Color(0xFF2C2D72))
        "xml", "xsd", "svg", "kml", "mtcr", "arsc" ->
            FileIconSpec(R.drawable.ic_file_code, Color(0xFF7E57C2))
        "db", "sql", "sqlite", "db3", "realm" ->
            FileIconSpec(R.drawable.ic_file_database, Color(0xFF8E7CC3))
        "pdf" -> FileIconSpec(R.drawable.ic_file_pdf, Color(0xFFFF3B30))
        "doc", "docx", "rtf", "odt" ->
            FileIconSpec(R.drawable.ic_file_doc, Color(0xFF007AFF))
        "xls", "xlsx", "csv", "ods", "numbers" ->
            FileIconSpec(R.drawable.ic_file_sheet, Color(0xFF00A699))
        "ppt", "pptx", "odp", "key" ->
            FileIconSpec(R.drawable.ic_file_slides, Color(0xFFFFB300))
        "ttf", "ttc", "otf", "woff", "woff2" ->
            FileIconSpec(R.drawable.ic_file_font, Color(0xFFBF5AF2))
        "apk", "apks", "xapk", "apkm", "apex", "aab", "jar" ->
            FileIconSpec(R.drawable.ic_file_package, Color(0xFF3DDC84))
        "zip", "rar", "7z", "tar", "gz", "tgz", "xz", "bz2", "zst", "lz4",
        "iso", "cab", "deb", "rpm", "mtz", "hwt", "chm", "lzh", "cpio", "arj", "wim" ->
            FileIconSpec(R.drawable.ic_file_archive, Color(0xFFB08840))
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "ico", "heic", "heif",
        "tif", "tiff", "tga", "raw", "dng", "avif" ->
            FileIconSpec(R.drawable.ic_file_image, Color(0xFF34C759))
        "mp4", "mkv", "mov", "avi", "webm", "flv", "wmv", "m4v", "3gp",
        "mpg", "mpeg", "ts", "rmvb", "ogv", "asf" ->
            FileIconSpec(R.drawable.ic_file_movie, Color(0xFFFF9500))
        "mp3", "flac", "wav", "aac", "m4a", "ogg", "oga", "opus", "wma",
        "amr", "mid", "midi" ->
            FileIconSpec(R.drawable.ic_file_audio, Color(0xFF32ADE6))
        "srt", "ass", "ssa", "vtt", "ttml" ->
            FileIconSpec(R.drawable.ic_file_text, Color(0xFF8E8E93))
        "txt", "log", "out", "mf", "sf", "m3u" ->
            FileIconSpec(R.drawable.ic_file_text, Color(0xFF8E8E93))
        "so", "bin", "elf", "oat", "odex", "img", "torrent", "bks", "jks", "keystore" ->
            FileIconSpec(R.drawable.ic_file_binary, Color(0xFF636366))
        else -> when (kind) {
            FileKind.IMAGE -> FileIconSpec(R.drawable.ic_file_image, Color(0xFF34C759))
            FileKind.VIDEO -> FileIconSpec(R.drawable.ic_file_movie, Color(0xFFFF9500))
            FileKind.AUDIO -> FileIconSpec(R.drawable.ic_file_audio, Color(0xFF32ADE6))
            FileKind.ARCHIVE -> FileIconSpec(R.drawable.ic_file_archive, Color(0xFFB08840))
            FileKind.PACKAGE -> FileIconSpec(R.drawable.ic_file_package, Color(0xFF3DDC84))
            FileKind.CODE -> FileIconSpec(R.drawable.ic_file_code, Color(0xFF7E57C2))
            FileKind.TEXT -> FileIconSpec(R.drawable.ic_file_text, Color(0xFF8E8E93))
            FileKind.PDF -> FileIconSpec(R.drawable.ic_file_pdf, Color(0xFFFF3B30))
            FileKind.DOC -> FileIconSpec(R.drawable.ic_file_doc, Color(0xFF007AFF))
            FileKind.SHEET -> FileIconSpec(R.drawable.ic_file_sheet, Color(0xFF00A699))
            FileKind.SLIDES -> FileIconSpec(R.drawable.ic_file_slides, Color(0xFFFFB300))
            FileKind.FONT -> FileIconSpec(R.drawable.ic_file_font, Color(0xFFBF5AF2))
            FileKind.BINARY -> FileIconSpec(R.drawable.ic_file_binary, Color(0xFF636366))
            FileKind.OTHER -> FileIconSpec(R.drawable.ic_file_other, Color(0xFF9A9AA0))
        }
    }
}

/** 缩略图/应用图标的缓存：按「路径 + 修改时间」当键，换代自动失效。 */
private val ThumbBytes = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
}

private fun thumbKey(file: File): String = "${file.absolutePath}@${file.lastModified()}"

/**
 * 有真图就显示真图：APK 显示应用自己的图标，图片显示缩略图，视频显示首帧。
 * 拿不到才退回按类型画的方块 —— 这就是 MT 的做法（它也有"显示缩略图"的开关）。
 */
@Composable
private fun FileThumb(
    file: File,
    kind: FileKind,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val key = thumbKey(file)
    val cached = ThumbBytes.get(key)
    val bitmap by produceState<Bitmap?>(initialValue = cached, key) {
        if (value != null) return@produceState
        val loaded = withContext(Dispatchers.IO) { loadThumb(context, file, kind) }
        if (loaded != null) ThumbBytes.put(key, loaded)
        value = loaded
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(continuousRoundedShape(6.dp)),
        )
    } else {
        FileGlyph(isDir = false, kind = kind, name = file.name, selected = selected, modifier = modifier)
    }
}

private fun loadThumb(context: Context, file: File, kind: FileKind): Bitmap? = runCatching {
    when (kind) {
        FileKind.IMAGE -> decodeSampled(file, 160)
        FileKind.VIDEO -> videoFrame(file)
        FileKind.PACKAGE -> apkIcon(context, file)
        else -> null
    }
}.getOrNull()

private fun decodeSampled(file: File, target: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) sample *= 2
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeFile(file.absolutePath, opts)
}

private fun videoFrame(file: File): Bitmap? {
    val mmr = MediaMetadataRetriever()
    return try {
        mmr.setDataSource(file.absolutePath)
        mmr.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } catch (t: Throwable) {
        null
    } finally {
        runCatching { mmr.release() }
    }
}

/** APK 用它自己声明的图标（这就是"应用的图标"，不是我们画的通用图标）。 */
private fun apkIcon(context: Context, file: File): Bitmap? {
    val pm = context.packageManager
    val info = pm.getPackageArchiveInfo(file.absolutePath, 0) ?: return null
    val app = info.applicationInfo ?: return null
    app.sourceDir = file.absolutePath
    app.publicSourceDir = file.absolutePath
    val drawable = runCatching { app.loadIcon(pm) }.getOrNull() ?: return null
    return drawableToBitmap(drawable, 128)
}

private fun drawableToBitmap(drawable: Drawable, size: Int): Bitmap {
    val w = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else size
    val h = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else size
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return if (w == size && h == size) bmp else Bitmap.createScaledBitmap(bmp, size, size, true)
}

@Composable
private fun BrowserToolbar(
    modifier: Modifier = Modifier,
    canGoBack: Boolean,
    canForward: Boolean,
    canGoUp: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onUp: () -> Unit,
    onNewFolder: () -> Unit,
    onRefresh: () -> Unit,
) {
    GlassPane(
        modifier = modifier.fillMaxWidth().height(58.dp),
        shape = continuousRoundedShape(29.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            // 底部只负责「导航」，不放任何操作按钮：复制/移动/删除/重命名全部在长按菜单里，
            // 结果也在菜单里给，避免底部突然换一排按钮、让人以为误触。
            ToolIcon(kind = ToolKind.BACK, enabled = canGoBack, onClick = onBack)
            ToolIcon(kind = ToolKind.FORWARD, enabled = canForward, onClick = onForward)
            ToolIcon(kind = ToolKind.ADD, enabled = true, onClick = onNewFolder)
            ToolIcon(kind = ToolKind.REFRESH, enabled = true, onClick = onRefresh)
            ToolIcon(kind = ToolKind.UP, enabled = canGoUp, onClick = onUp)
        }
    }
}

private enum class ToolKind { BACK, FORWARD, ADD, REFRESH, UP }

@Composable
private fun ToolText(text: String, onClick: () -> Unit) {
    LinuxHubPressable(onClick = onClick, modifier = Modifier.height(40.dp), pressedScale = 0.94f) {
        // 注意：这里不能用 fillMaxSize —— Row 里的第一个子项会吃掉整行宽度，后面的按钮全被挤没。
        Box(Modifier.fillMaxHeight().padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
            Text(text, color = AppleInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ToolIcon(kind: ToolKind, enabled: Boolean, onClick: () -> Unit) {
    LinuxHubPressable(
        onClick = if (enabled) onClick else null,
        modifier = Modifier.size(44.dp),
        pressedScale = 0.92f,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(18.dp)) {
                val color = if (enabled) AppleInk.copy(alpha = 0.8f) else AppleSecondary.copy(alpha = 0.28f)
                val w = 1.8.dp.toPx()
                when (kind) {
                    ToolKind.BACK -> {
                        drawLine(color, Offset(size.width * 0.62f, size.height * 0.15f), Offset(size.width * 0.26f, size.height * 0.5f), w, StrokeCap.Round)
                        drawLine(color, Offset(size.width * 0.26f, size.height * 0.5f), Offset(size.width * 0.62f, size.height * 0.85f), w, StrokeCap.Round)
                    }
                    ToolKind.FORWARD -> {
                        drawLine(color, Offset(size.width * 0.38f, size.height * 0.15f), Offset(size.width * 0.74f, size.height * 0.5f), w, StrokeCap.Round)
                        drawLine(color, Offset(size.width * 0.74f, size.height * 0.5f), Offset(size.width * 0.38f, size.height * 0.85f), w, StrokeCap.Round)
                    }
                    ToolKind.ADD -> {
                        drawLine(color, Offset(size.width * 0.2f, size.height * 0.5f), Offset(size.width * 0.8f, size.height * 0.5f), w, StrokeCap.Round)
                        drawLine(color, Offset(size.width * 0.5f, size.height * 0.2f), Offset(size.width * 0.5f, size.height * 0.8f), w, StrokeCap.Round)
                    }
                    ToolKind.REFRESH -> {
                        drawArc(
                            color = color,
                            startAngle = -60f,
                            sweepAngle = 280f,
                            useCenter = false,
                            topLeft = Offset(size.width * 0.16f, size.height * 0.16f),
                            size = Size(size.width * 0.68f, size.height * 0.68f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = w, cap = StrokeCap.Round),
                        )
                        drawLine(color, Offset(size.width * 0.70f, size.height * 0.16f), Offset(size.width * 0.86f, size.height * 0.30f), w, StrokeCap.Round)
                    }
                    ToolKind.UP -> {
                        drawLine(color, Offset(size.width * 0.5f, size.height * 0.85f), Offset(size.width * 0.5f, size.height * 0.18f), w, StrokeCap.Round)
                        drawLine(color, Offset(size.width * 0.28f, size.height * 0.4f), Offset(size.width * 0.5f, size.height * 0.18f), w, StrokeCap.Round)
                        drawLine(color, Offset(size.width * 0.72f, size.height * 0.4f), Offset(size.width * 0.5f, size.height * 0.18f), w, StrokeCap.Round)
                    }
                }
            }
        }
    }
}

@Composable
private fun NewFolderDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(tr(R.string.file_new_folder_title)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Text(
                text = tr(R.string.file_action_create),
                modifier = Modifier.clickable { if (name.isNotBlank()) onConfirm(name.trim()) }.padding(8.dp),
                color = FtAccent,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        dismissButton = {
            Text(
                text = tr(R.string.file_action_cancel),
                modifier = Modifier.clickable(onClick = onDismiss).padding(8.dp),
                color = AppleSecondary,
                fontSize = 14.sp,
            )
        },
        title = { Text(tr(R.string.file_new_folder_title), fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
            )
        },
    )
}

/** 行内第二行：文件是「大小 · 修改时间」，目录只给时间。 */
private fun entryDetail(file: File): String {
    val stamp = formatStamp(file.lastModified())
    if (file.isDirectory) return stamp
    return "${formatBytes(file.length())} · $stamp"
}

/** 安卓侧：交给系统里能打开它的应用（看图 / 看视频 / 装 APK / 看文本）。 */
private fun openWithSystem(context: Context, file: File) {
    if (file.isDirectory) return
    val ext = file.extension.lowercase()
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }.getOrNull()
    if (uri == null) {
        Toast.makeText(context, tr(R.string.file_open_failed, file.name), Toast.LENGTH_SHORT).show()
        return
    }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, tr(R.string.file_open_no_app, file.name), Toast.LENGTH_SHORT).show()
    }
}

private fun shareFile(context: Context, file: File) {
    if (file.isDirectory) return
    val ext = file.extension.lowercase()
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }.getOrNull() ?: return
    val intent = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(Intent.createChooser(intent, file.name)) }
}

/**
 * 弹层也走液态玻璃：不自建一套 Material 对话框，和关于页/首页同一层材质。
 * 点遮罩关闭，点卡片本身不关。
 */
/** 玻璃弹层里的一个动作格子（长按菜单是两列，不是一竖列）。 */
@Composable
private fun GlassAction(
    label: String,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    blurRadius: Dp = GlassStyle.elevatedBlurRadius,
    onClick: () -> Unit,
) {
    val tint = if (danger) AppPalette.statusDanger else AppleInk
    // 弹层里的每个操作也是玻璃：外框有折射、里面却是一块死色块，看着就是两张皮。
    // 这里用同一个 GlassPane（圆角 14dp），危险项只加一层淡红 tint，不改材质。
    LinuxHubPressable(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        pressedScale = 0.96f,
    ) {
        GlassPane(
            modifier = Modifier.fillMaxSize(),
            shape = continuousRoundedShape(14.dp),
            surfaceTint = if (danger) Color(0x1FB91C1C) else Color.Transparent,
            blurRadius = blurRadius,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

/**
 * 长按弹出的操作菜单，照 MT 管理器：打开 / 复制 / 移动 / 重命名 / 属性 / 删除 / 分享。
 *
 * 「复制 / 移动」不再关掉菜单去底部等粘贴 —— 菜单自己进第二页，写清目标目录，
 * 点「复制」当场执行，结果也在这张卡片里，所以不会出现"下面突然冒出一排按钮"的错觉。
 */
@Composable
private fun FileActionSheet(
    file: File,
    isLinux: Boolean,
    destLabel: String,
    onTransfer: (EditMode) -> Unit,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onInfo: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit,
) {
    val isDir = file.isDirectory
    var pending by remember { mutableStateOf<EditMode?>(null) }

    GlassDialog(
        onDismiss = { if (pending != null) pending = null else onDismiss() },
        strength = GlassStyle.strength,
        blurRadius = GlassStyle.elevatedBlurRadius,
    ) {
        val mode = pending
        if (mode != null) {
            val head = if (mode == EditMode.MOVE) tr(R.string.file_action_move) else tr(R.string.file_action_copy)
            Text(
                text = tr(R.string.file_action_transfer_heading, head, file.name),
                color = AppleInk,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = destLabel,
                color = AppleSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassAction(tr(R.string.file_action_cancel), modifier = Modifier.weight(1f), blurRadius = GlassStyle.elevatedBlurRadius, onClick = { pending = null })
                GlassAction(
                    if (mode == EditMode.MOVE) tr(R.string.file_action_move) else tr(R.string.file_action_copy),
                    modifier = Modifier.weight(1f),
                    blurRadius = GlassStyle.elevatedBlurRadius,
                    onClick = {
                        onTransfer(mode)
                        pending = null
                        onDismiss()
                    },
                )
            }
            return@GlassDialog
        }

        Text(
            text = file.name,
            color = AppleSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(12.dp))
        val actions: List<Pair<Int, () -> Unit>> = buildList {
            if (!isDir) {
                if (isLinux) add(R.string.file_action_properties to onInfo) else add(R.string.file_action_open to onOpen)
            }
            // 复制 / 移动：同一个文件就是把自己传过去，多选时传已选的那批
            add(R.string.file_action_copy to { pending = EditMode.COPY })
            add(R.string.file_action_move to { pending = EditMode.MOVE })
            add(R.string.file_action_rename to { onRename(); onDismiss() })
            add(R.string.file_action_properties to { onInfo(); onDismiss() })
            if (!isDir && !isLinux) add(R.string.file_action_share to { onShare(); onDismiss() })
            add(R.string.file_action_delete to { onDelete(); onDismiss() })
        }
        // 两列排，不再是一根竖条
        actions.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { (labelRes, action) ->
                    GlassAction(
                        label = tr(labelRes),
                        danger = labelRes == R.string.file_action_delete,
                        modifier = Modifier.weight(1f),
                        blurRadius = GlassStyle.elevatedBlurRadius,
                        onClick = action,
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun FileInfoDialog(
    file: File,
    onDismiss: () -> Unit,
    onCopyToAndroid: (() -> Unit)? = null,
) {
    val kind = if (file.isDirectory) tr(R.string.file_kind_folder) else fileKind(file.name).label()
    val rows = listOf(
        tr(R.string.file_info_name) to file.name,
        tr(R.string.file_info_type) to kind,
        tr(R.string.file_info_size) to if (file.isDirectory) tr(R.string.file_info_items, file.listFiles()?.size ?: 0) else formatBytes(file.length()),
        tr(R.string.file_info_time) to formatStamp(file.lastModified()),
        tr(R.string.file_info_path) to file.absolutePath,
    )
    GlassDialog(onDismiss = onDismiss, blurRadius = GlassStyle.elevatedBlurRadius) {
        Text(tr(R.string.file_action_properties), color = AppleInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        rows.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(k, color = AppleSecondary, fontSize = 11.sp, modifier = Modifier.width(40.dp))
                Text(
                    v,
                    color = AppleInk,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onCopyToAndroid != null) {
                GlassAction(tr(R.string.file_info_copy_to_android), modifier = Modifier.weight(1f), blurRadius = GlassStyle.elevatedBlurRadius, onClick = onCopyToAndroid)
            }
            GlassAction(tr(R.string.file_action_close), modifier = Modifier.weight(1f), blurRadius = GlassStyle.elevatedBlurRadius, onClick = onDismiss)
        }
    }
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    GlassDialog(onDismiss = onDismiss, blurRadius = GlassStyle.elevatedBlurRadius) {
        Text(tr(R.string.file_action_rename), color = AppleInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassAction(tr(R.string.file_action_cancel), modifier = Modifier.weight(1f), blurRadius = GlassStyle.elevatedBlurRadius, onClick = onDismiss)
            GlassAction(
                tr(R.string.file_action_confirm),
                modifier = Modifier.weight(1f),
                blurRadius = GlassStyle.elevatedBlurRadius,
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
            )
        }
    }
}

private fun FileKind.label(): String = when (this) {
    FileKind.IMAGE -> tr(R.string.file_kind_image)
    FileKind.VIDEO -> tr(R.string.file_kind_video)
    FileKind.AUDIO -> tr(R.string.file_kind_audio)
    FileKind.ARCHIVE -> tr(R.string.file_kind_archive)
    FileKind.PACKAGE -> tr(R.string.file_kind_package)
    FileKind.CODE -> tr(R.string.file_kind_code)
    FileKind.TEXT -> tr(R.string.file_kind_text)
    FileKind.PDF -> "PDF"
    FileKind.DOC -> tr(R.string.file_kind_doc)
    FileKind.SHEET -> tr(R.string.file_kind_sheet)
    FileKind.SLIDES -> tr(R.string.file_kind_slides)
    FileKind.FONT -> tr(R.string.file_kind_font)
    FileKind.BINARY -> tr(R.string.file_kind_binary)
    FileKind.OTHER -> tr(R.string.file_kind_file)
}

/** Linux 侧把 XDG 目录按桌面惯例显示成中文，其余原样。 */
private val LinuxDirLabels = mapOf(
    "Desktop" to R.string.file_dir_desktop,
    "Downloads" to R.string.file_dir_downloads,
    "Music" to R.string.file_dir_music,
    "Pictures" to R.string.file_dir_pictures,
    "Documents" to R.string.file_dir_documents,
    "Videos" to R.string.file_dir_videos,
    "Public" to R.string.file_dir_public,
    "Templates" to R.string.file_dir_templates,
)

private fun entryLabel(file: File, root: File): String =
    LinuxDirLabels[file.name]?.let { tr(it) } ?: file.name

/**
 * FileTransferPage runs in the Android host process, so it must resolve the same
 * home directory the guest session uses. Never hardcode `home/husk`: the rootfs
 * image ships a skeleton `/home/husk`, while the initialized account can be any
 * valid username (for example `/home/qwer`) and that is where GNOME/XDG dirs live.
 */
private fun resolveLinuxHome(paths: ContainerPaths): File {
    val rootfs = paths.rootfsDir
    val username = runCatching {
        if (!paths.configFile.isFile) return@runCatching null
        Properties().apply {
            paths.configFile.inputStream().use(::load)
        }.getProperty("username")?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
    if (username != null) {
        val configured = File(rootfs, "home/$username")
        if (configured.isDirectory) return configured
    }
    val homes = File(rootfs, "home").listFiles()?.filter { it.isDirectory }.orEmpty()
    return when {
        homes.size == 1 -> homes[0]
        else -> homes.firstOrNull { it.name != "husk" } ?: homes.firstOrNull() ?: rootfs
    }
}

private fun displayPath(dir: File, root: File, side: PaneSide, linuxHome: File? = null): String {
    val path = dir.absolutePath
    if (side == PaneSide.ANDROID) return if (path.endsWith("/")) path else "$path/"
    val home = linuxHome?.absolutePath
    if (home != null) {
        if (path == home) return "~"
        if (path.startsWith("$home/")) return "~" + path.removePrefix(home)
    }
    if (path == root.absolutePath) return "/"
    return path.removePrefix(root.absolutePath).ifBlank { "/" }
}

private fun formatStamp(millis: Long): String =
    java.text.SimpleDateFormat("yy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(millis))

@Composable
private fun TransferDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(AppleHairline.copy(alpha = 0.58f)))
}

/**
 * 安卓侧和 MT 一样：隐藏项也列出来，纯按名字排序。
 * Linux 侧是给人用的家目录：先给桌面/下载/音乐这些 XDG 目录，隐藏项不铺出来。
 */
private fun listEntries(dir: File, side: PaneSide): List<File> {
    val all = dir.listFiles()?.toList() ?: return emptyList()
    val visible = if (side == PaneSide.ANDROID) all else all.filterNot { it.name.startsWith(".") }
    // 目录永远在前（MT 的排序），Linux 侧再让 XDG 那几个常用目录排最前。
    val preferred = listOf("Desktop", "Downloads", "Documents", "Pictures", "Music", "Videos", "Public", "Templates")
    return visible.sortedWith(
        compareByDescending<File> { it.isDirectory }
            .thenBy { if (side == PaneSide.LINUX) preferred.indexOf(it.name).let { i -> if (i < 0) 99 else i } else 0 }
            .thenBy { it.name.lowercase() },
    )
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format("%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format("%.1f MB", mb)
    return String.format("%.2f GB", mb / 1024.0)
}
