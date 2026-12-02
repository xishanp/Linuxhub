package com.java.myapplication

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.lotus.liquidglass.LiquidGlassSurface
import com.doro.terminal.shell.linux.ContainerPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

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

private val FtAccent = Color(0xFF2E9D57)
private val FtWarn = Color(0xFFB25000)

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
    var browsing by remember { mutableStateOf(false) }
    val items by FileTransferStore.items.collectAsState()

    BackHandler(enabled = browsing) { browsing = false }

    // 和「关于」页同一个骨架：不刷底色，只铺 LiquidGlassSurface。
    // 只让内容避状态栏；底部由各自的底栏自己处理手势区 inset，免得底部叠出一条白。
    Box(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.fillMaxSize().widthIn(max = 760.dp)) {
            if (browsing) {
                TransferBrowserScreen(
                    context = context,
                    onBack = { browsing = false },
                    modifier = Modifier.weight(1f),
                )
            } else {
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    FileTransferHeader(title = "文件传输", onBack = onBack)
                    TransferStatusList(items, modifier = Modifier.weight(1f))
                    Spacer(Modifier.height(10.dp))
                    TransferEntryBar(
                        modifier = Modifier.padding(bottom = 8.dp),
                        onClick = { browsing = true },
                    )
                }
            }
        }
    }
}

@Composable
private fun FileTransferHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(66.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LinuxHubBackButton(onClick = onBack)
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            color = AppleInk,
            fontSize = 27.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
        )
    }
}

/** 页面最下面那一整块玻璃。 */
@Composable
private fun TransferEntryBar(modifier: Modifier = Modifier, onClick: () -> Unit) {
    LinuxHubPressable(onClick = onClick, modifier = modifier.fillMaxWidth(), pressedScale = 0.985f) {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = RoundedCornerShape(30.dp),
            strength = 0.62f,
            rimAlpha = 0.60f,
            elevation = 6.dp,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "传输资料",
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
        StatusSection("传输中", items.filter { it.phase == TransferPhase.RUNNING || it.phase == TransferPhase.FAILED }, "没有正在传输的文件"),
        StatusSection("未传输", items.filter { it.phase == TransferPhase.PENDING }, "队列是空的"),
        StatusSection("已传输", items.filter { it.phase == TransferPhase.DONE }, "还没有传过文件"),
    )
    var opened by remember { mutableStateOf(setOf("传输中", "未传输", "已传输")) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 10.dp),
    ) {
        item {
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                strength = 0.54f,
                rimAlpha = 0.50f,
                elevation = 6.dp,
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp)) {
                    sections.forEachIndexed { index, section ->
                        StatusSectionRow(
                            title = section.title,
                            count = section.rows.size,
                            open = section.title in opened,
                            onToggle = {
                                opened = if (section.title in opened) opened - section.title else opened + section.title
                            },
                        )
                        if (section.title in opened) {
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

private data class StatusSection(val title: String, val rows: List<TransferItem>, val emptyText: String)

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
                    TransferPhase.DONE ->
                        "${formatBytes(item.bytes)} · 已${if (item.move) "移动" else "复制"}到${if (item.toLinux) " Linux" else " 安卓"}"
                    TransferPhase.RUNNING -> "${formatBytes(item.bytes)} · ${(item.progress * 100).toInt()}%"
                    TransferPhase.PENDING -> "${formatBytes(item.bytes)} · 排队中"
                    TransferPhase.FAILED -> item.error ?: "失败"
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
    val linuxHome = remember(linuxRoot) {
        File(linuxRoot, "home/husk").takeIf { it.isDirectory } ?: linuxRoot
    }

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

    fun deleteSelected() {
        if (selection.isEmpty()) return
        selectedFiles().forEach { runCatching { it.deleteRecursively() } }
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
    val stats = remember(side, androidDir, linuxDir, androidEntries, linuxEntries) {
        describeDirectory(dirOf(side), entriesOf(side))
    }

    Column(modifier.fillMaxWidth()) {
        BrowserHeader(
            path = displayPath(dirOf(side), rootOf(side), side),
            stats = stats,
            onBack = onBack,
        )
        Row(Modifier.fillMaxWidth().weight(1f)) {
            PaneColumn(
                sideLabel = "安卓",
                path = displayPath(androidDir, androidRoot, PaneSide.ANDROID),
                root = androidRoot,
                dir = androidDir,
                entries = androidEntries,
                marked = if (selectionSide == PaneSide.ANDROID) selection else emptySet(),
                active = side == PaneSide.ANDROID,
                modifier = Modifier.weight(1f),
                onOpen = { navigate(PaneSide.ANDROID, it) },
                onTap = { toggle(it, PaneSide.ANDROID) },
            )
            Box(Modifier.width(1.dp).fillMaxHeight().background(AppleHairline.copy(alpha = 0.7f)))
            PaneColumn(
                sideLabel = "Linux",
                path = displayPath(linuxDir, linuxRoot, PaneSide.LINUX),
                root = linuxRoot,
                dir = linuxDir,
                entries = linuxEntries,
                marked = if (selectionSide == PaneSide.LINUX) selection else emptySet(),
                active = side == PaneSide.LINUX,
                modifier = Modifier.weight(1f),
                onOpen = { navigate(PaneSide.LINUX, it) },
                onTap = { toggle(it, PaneSide.LINUX) },
            )
        }
        BrowserToolbar(
            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
            carried = carried,
            selectionCount = selection.size,
            canGoBack = cursorOf(side) > 0,
            canForward = cursorOf(side) < historyOf(side).lastIndex,
            canGoUp = dirOf(side).absolutePath != rootOf(side).absolutePath,
            onBack = { step(side, -1) },
            onForward = { step(side, +1) },
            onUp = { goUp(side) },
            onNewFolder = { creatingFolder = true },
            onRefresh = { reloadTick++ },
            onCopy = { carry(EditMode.COPY) },
            onMove = { carry(EditMode.MOVE) },
            onDelete = { deleteSelected() },
            onCancel = { selection = emptySet(); carried = null },
            onPaste = { paste(otherSide) },
            pasteLabel = if (otherSide == PaneSide.LINUX) "粘贴到 Linux" else "粘贴到安卓",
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

@Composable
private fun BrowserHeader(path: String, stats: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(78.dp).padding(start = 20.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LinuxHubBackButton(onClick = onBack)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = path,
                color = AppleInk,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stats,
                color = AppleSecondary.copy(alpha = 0.9f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
                        time = "",
                        isDir = true,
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
                    time = formatStamp(file.lastModified()),
                    isDir = file.isDirectory,
                    selected = file.name in marked,
                    onClick = {
                        if (file.isDirectory && marked.isEmpty()) onOpen(file) else onTap(file.name)
                    },
                    onLongClick = { onTap(file.name) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileEntryRow(
    label: String,
    time: String,
    isDir: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    LinuxHubPressable(modifier = Modifier.fillMaxWidth(), pressedScale = 0.97f) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (selected) FtAccent.copy(alpha = 0.16f) else Color.Transparent)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                FileGlyph(isDir = isDir, selected = selected, modifier = Modifier.size(24.dp))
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
                if (time.isNotEmpty()) {
                    Text(
                        text = time,
                        color = AppleSecondary.copy(alpha = 0.85f),
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun FileGlyph(isDir: Boolean, selected: Boolean, modifier: Modifier = Modifier) {
    val fill = if (selected) FtAccent.copy(alpha = 0.9f) else AppleSecondary.copy(alpha = 0.62f)
    Canvas(modifier) {
        val r = CornerRadius(size.width * 0.12f, size.width * 0.12f)
        if (isDir) {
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
        } else {
            drawRoundRect(
                color = fill,
                topLeft = Offset(size.width * 0.16f, 0f),
                size = Size(size.width * 0.68f, size.height),
                cornerRadius = r,
            )
        }
    }
}

@Composable
private fun BrowserToolbar(
    modifier: Modifier = Modifier,
    carried: Carried?,
    selectionCount: Int,
    canGoBack: Boolean,
    canForward: Boolean,
    canGoUp: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onUp: () -> Unit,
    onNewFolder: () -> Unit,
    onRefresh: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
    onPaste: () -> Unit,
    pasteLabel: String,
) {
    LiquidGlassSurface(
        modifier = modifier.fillMaxWidth().height(58.dp),
        shape = RoundedCornerShape(29.dp),
        strength = 0.58f,
        rimAlpha = 0.56f,
        elevation = 5.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            when {
                carried != null -> {
                    ToolText(text = pasteLabel, onClick = onPaste)
                    ToolText(text = "取消", onClick = onCancel)
                }

                selectionCount > 0 -> {
                    ToolText(text = "复制 $selectionCount", onClick = onCopy)
                    ToolText(text = "移动 $selectionCount", onClick = onMove)
                    ToolText(text = "删除", onClick = onDelete)
                    ToolText(text = "取消", onClick = onCancel)
                }

                else -> {
                    ToolIcon(kind = ToolKind.BACK, enabled = canGoBack, onClick = onBack)
                    ToolIcon(kind = ToolKind.FORWARD, enabled = canForward, onClick = onForward)
                    ToolIcon(kind = ToolKind.ADD, enabled = true, onClick = onNewFolder)
                    ToolIcon(kind = ToolKind.REFRESH, enabled = true, onClick = onRefresh)
                    ToolIcon(kind = ToolKind.UP, enabled = canGoUp, onClick = onUp)
                }
            }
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
    var name by remember { mutableStateOf("新建文件夹") }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Text(
                text = "创建",
                modifier = Modifier.clickable { if (name.isNotBlank()) onConfirm(name.trim()) }.padding(8.dp),
                color = FtAccent,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        dismissButton = {
            Text(
                text = "取消",
                modifier = Modifier.clickable(onClick = onDismiss).padding(8.dp),
                color = AppleSecondary,
                fontSize = 14.sp,
            )
        },
        title = { Text("新建文件夹", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
            )
        },
    )
}

/** Linux 侧把 XDG 目录按桌面惯例显示成中文，其余原样。 */
private val LinuxDirLabels = mapOf(
    "Desktop" to "桌面",
    "Downloads" to "下载",
    "Music" to "音乐",
    "Pictures" to "图片",
    "Documents" to "文档",
    "Videos" to "视频",
    "Public" to "公共",
    "Templates" to "模板",
)

private fun entryLabel(file: File, root: File): String =
    LinuxDirLabels[file.name] ?: file.name

private fun displayPath(dir: File, root: File, side: PaneSide): String {
    val path = dir.absolutePath
    if (side == PaneSide.ANDROID) return if (path.endsWith("/")) path else "$path/"
    val home = "/home/husk"
    if (path == home) return "~"
    if (path.startsWith("$home/")) return "~" + path.removePrefix(home)
    if (path == root.absolutePath) return "/"
    return path.removePrefix(root.absolutePath).ifBlank { "/" }
}

private fun describeDirectory(dir: File, entries: List<File>): String {
    val dirs = entries.count { it.isDirectory }
    val files = entries.size - dirs
    val fs = runCatching { android.os.StatFs(dir.absolutePath) }.getOrNull()
    val total = fs?.let { it.blockCountLong * it.blockSizeLong } ?: 0L
    val avail = fs?.let { it.availableBlocksLong * it.blockSizeLong } ?: 0L
    val storage = if (total > 0) "储存: ${formatBytes(avail)}/${formatBytes(total)}" else ""
    return "文件夹: $dirs 文件: $files" + if (storage.isNotEmpty()) " $storage" else ""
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
    val all = dir.listFiles() ?: return emptyList()
    if (side == PaneSide.ANDROID) return all.sortedBy { it.name }
    val order = listOf("Desktop", "Downloads", "Documents", "Pictures", "Music", "Videos", "Public", "Templates")
    val visible = all.filterNot { it.name.startsWith(".") }
    val head = order.mapNotNull { name -> visible.firstOrNull { it.name == name } }
    val rest = visible.filter { it !in head }.sortedBy { it.name.lowercase() }
    return head + rest
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format("%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format("%.1f MB", mb)
    return String.format("%.2f GB", mb / 1024.0)
}
