# 一页交给 Agent 的须知（环境 / 禁忌 / 常见报错）

> 用法：**整份文件直接复制粘贴给任何 Agent**（Codex / Claude / 自建）。它写的是"这个项目里什么成立、什么一碰就坏、报错原文对应哪一层"，代替口头交接。
> 最后核对：2027-01-03（Myth-Athena 213 发布版；§2.1、§2.6、§3 已同步当前 main）。凡标 **UNVERIFIED** 的，都是没在真机上验过的，不许当结论用；§5 保留 2026-12-06 的历史验证口径。

---

## 0. 先读什么（按顺序，别跳）

1. 本文件（5 分钟）
2. `AGENTS.md` —— 仓库定位、红线、目录地图
3. `docs/research/linuxhub-2.0/00-GOAL_AND_PROGRESS.md` 的**最后一节**（总账，当前 §12）—— 当前版本、真机验证状态、未修项、下一步决策。**注意它在 `.gitignore` 里，只在本地工作区**。
4. `CHANGELOG.md` 最后 3 条

遇到 bug 先查**日常 bug 手册**：`../husk/docs/ENVIRONMENT-FAQ.md`（你会看到什么 → 原因 →
具体改哪个文件/加什么开关 → 怎么确认）。本文 §4 是速查表，那份是动手版本。
运行时侧的证据链在**另一个仓库**：`../husk/LEDGER.md`（§54/§55 是最近的）。

---

## 1. 三个仓库的分工（改错层 = 白改）

| 仓库 | 负责 | 典型问题 |
|---|---|---|
| **LinuxHub**（本仓库） | Android App、初始化编排、整包镜像资产、窗口呈现接入、远程桌面、文件传输、输入法/无障碍 | "初始化卡住""Dock 图标不对""远程卡死" |
| **Husk**（`../husk`） | glibc 用户态加载、路径接管、libc 补丁、缓存、exec 策略注入、GPU 环境 | "Cannot fork""rc=159""某程序找不到 .so" |
| **HuskWD**（`xishanp/HuskWD`） | Wayland 呈现协议、窗口、输入通道、SurfaceFlinger 交接 | "花屏""黑边""鼠标两个/卡死不动" |

铁律：**运行时的问题去 Husk 改，协议/呈现的问题去 HuskWD 改**，不要在本仓库打补丁绕过去。

---

## 2. 环境事实（这些是实测过的，不用再猜）

### 2.1 身份与版本
- `applicationId = com.linuxhub.myth`，`versionCode = 213`，`versionName = Myth-Athena`（当前发布版）
- 运行时 `Husk 0.0.69`：loader `37dff008115b…`（= `HuskRuntime.LOADER_SHA256`），资产修订 `husk-runtime-0.0.69-20270102-r245`
- 可选 SSH（实验室 Beta）：Dropbear 0.2022.83（PTY `chmod` 补丁），端口 2222，仅公钥认证、禁用密码与 root；运行时随整包镜像 / container-assets / APK 资产分发，默认关闭，由 `SshServerService` 前台服务托管。
- guest：Ubuntu 24.04.4 ARM64 用户态 + GNOME 46 / Mutter 46 / Wayland，glibc **2.39**
- 签名 `CN=Lotus AI`，APK Signature Scheme v3

### 2.2 硬约束（违反就直接崩）
- **arm64 only**：loader 的 GOT 改写与 syscall 直通只对 aarch64 成立
- **应用私有目录必须可执行**：`noexec` → 看起来像 loader 损坏
- **glibc 必须是打过补丁的 2.39**：`HuskRuntime.kt` 里是 `check(release == "2.39")`，不是建议。换发行版/升级基底 = 这套补丁作废
- **`LIBC_PATCHED_SHA256`（前 12 位 `cf5c65f0823b`）必须与设备一致**，否则 `ensureInstalled` 会拒绝安装
- **`ensureInstalled()` 只比较"设备文件 hash == LOADER_SHA256 常量"**：只改 assets 不改常量 = 继续跑旧 loader（这是最容易自欺的坑）

### 2.3 运行时机制（别描述错）
- **动态程序不是 ptrace**，是进程内路径接管：libc 符号层 + **20 个裸 syscall 号**（`readlinkat`/`unlinkat`/`mkdirat`/`renameat`/`execveat`…）+ 装载期 GOT 改写；**0.0.65 起静态 ELF（无 `PT_INTERP`）子树在 `execve` 时按需 `PTRACE_TRACEME` 做系统调用级路径翻译**（`NR_STATIC_TRACE=0` 可关），动态程序仍零 ptrace
- 三层路径缓存 `NR_PERF_CACHE` 位掩码 `1|2|4`（`7` 全开，`NR_NOCACHE=1` 强制关）；父目录是**单槽**快路，`AT_SYMLINK_NOFOLLOW` 不能吃
- GPU：Adreno → `Zink` → `Turnip` → `KGSL`；Mali → `Zink` → `PanVK` → `kbase`（**不是 passthrough**）
- 呈现：HuskWD 把**整屏** Wayland 输出交给**一张** SurfaceControl —— 没有 per-window surface，所以 Linux 单窗口进不了 Android 最近任务
- exec 注入：Chromium 系幂等补 `--no-sandbox`（`--type=` 子进程不重复补）；静态 ELF 走真实路径（0.0.65 起交给 `trace.rs` 按需 ptrace 翻译；注意 trace 分支的 `ExecEnv::prepare(orig_envp, false, false, …)` 不带 static 视图/CA 变量）；CA 证书**探到才补**

### 2.3.1 输入层（210 起：硬键盘「外部输入法优先、不收回落 evdev」；软键盘不变）

- **硬键盘（IME 会话活着，默认）**：桌面窗口有焦点时 `WdIme.armForHardwareIme()` 让 1x1 锚点常驻焦点（不弹软键盘），Android 输入法会话保持存活。`WdKeyRouter.shouldIntercept`：系统键（BACK/HOME/APP_SWITCH/音量/媒体）→ false；`WdIme.hardwareImeReady() && WdKeyPolicy.shouldYieldToIme(keyCode, metaState, composing)` → false（让路给 IME：`ImeInputStage` 先交 Gboard/搜狗/讯飞组字上屏，文字走 `WdIme` → `WdBridge.textInput`）；其余 → true，交 `WdKeyInput.send` evdev。Ctrl/Alt/Meta 组合、Ctrl/Alt/Meta 键本身、CapsLock 永不让路。**编辑/导航键（ENTER/NUMPAD_ENTER/DEL/FORWARD_DEL/TAB/ESC/INSERT/方向/Home/End/PageUp/PageDown）在没组字时不让路，直接 evdev**（修蓝牙键盘回车失灵 / 要切安卓再回来）；组字中才让路给输入法确认候选。`WdIme.isComposingNow()` 以锚点 Editable 的真实组字 span 为准。
- **硬键盘（回落/无 IME 会话）**：`KeyInterceptor`（无障碍）`onKeyEvent` → `WdKeyRouter.handleAccessibilityKey`；窗口回调（`MainActivity` 的 Window.Callback / `GuestAppActivity.dispatchKeyEvent`，都在 ImeInputStage 之后）→ `WdKeyRouter.sink` → `WdKeyInput.send`。scanCode 优先转 evdev，`deviceId + scanCode` 记账 `forwardedKeys` 配对按下/抬起；repeat 只在账本里按着时吞；`shouldBlockKeyEvent` 过滤键盘+触控板合体杂散键；让路键 UP 被 IME 吃掉 50ms 补抬（`onKeyYieldedToIme`，对应 `imeBuggyKeys`）；失焦/隐藏 `releaseForwardedKeys()` 逆序补抬；不吞 FLAG_CANCELED、不调 `releaseStuckModifiers`。（原「外接键盘使用系统输入法」开关已移除，硬键盘先给系统输入法是固定默认行为。）
- **软键盘**：`WdIme.Forwarding`（`BaseInputConnection(target, true)` + 1x1 隐藏 `EditText` 作真实 `Editable` 锚点，保留语音/手写回读）。只跟踪**本次组字** `composingTrack` + 已发到远端的尾巴，增量发 `\b`×N + `WdBridge.textInput`；`canSendImeInput()` 闸门（连接 / 输入框焦点 / 窗口焦点）；Enter/退格/方向/Tab/Esc/数字 → evdev（`WdKeyInput.sendEnter` = evdev 28）；Ctrl/Alt/Meta → 原始事件。硬键盘回落时 `WdKeyInput.send()` 仍调 `WdIme.onHardwareKey()` 作废组字跟踪。
- 上游参考：`SuperTurtleDev/anland` v5（`SystemIME` / `KeyInterceptor` / `MainActivity`）+ Termux:X11（`LorieView.dispatchKeyEventPreIme` / `InputEventSender` / `imeBuggyKeys` / `shouldBlockKeyEvent` / `hardwareKbdScancodesWorkaround`）。**别再退回**「`imeVisible && isPrintingKey` 就把键交给 IME」那种旧路由，别给 `WdIme` 挂 `TextWatcher` 全量 diff（「输入 `【】(){}` 后文本重复」就是它），也别在硬键路径调 `releaseStuckModifiers`（蓝牙键盘 metaState 不可靠会误抬）。

### 2.4 工作方式
- 改完必须**真机验证**才算数：`行动 ≠ 结果`，`构建成功 ≠ 能跑`
- 需要动手机前**先说一句**（用户会直接打断）
- 别把 `ptrace` / `seccomp` 当常规实现路径
- 不动 `path-shim` 的模块化重构（用户明确说"先不用管"）

### 2.5 构建与安装
```bash
# APK
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
sh gradlew :app:assembleRelease
# 覆盖安装（保留数据，不重新初始化）
adb install -r app/build/outputs/apk/release/app-release.apk
# Husk loader / dist
cd ../husk && NDK=$ANDROID_HOME/ndk/<ver>/toolchains/llvm/prebuilt/<host>/bin make loader DISTRO=ubuntu-24.04
```
- guest 执行通道（Binder content provider，不是 SSH；可选实验室 SSH 服务是另一条用户启用的 Dropbear 通道，端口 2222、仅公钥认证）：
  `adb -s <serial> shell "content call --uri content://com.linuxhub.myth.diagnostics --method execute --arg <base64>"`
- **`run-as` 不可用**：正式包不是 debuggable，读不到 app 私有目录

### 2.6 发布 / 上传（血泪）

- 当前正式版本：`Myth-Athena` / `versionCode 213`，tag `myth-athena`，运行时 Husk `0.0.69`、HuskWD `1.0.0`。
- GitHub **单资产上限 2 GB**
- 本机走 Clash 代理：单连接**约 631 秒被掐**，两次失败分别在 632 s / 631 s（HTTP 408 / connection reset）
- 当前约 1.89 GB 的 APK 要在 631 s 内传完 → 需要 **≥3.1 MB/s**；实测可用节点：`日本-三网精品优化-10-3倍`（上传 5.37 MB/s，362 s 成功）
- `gh release upload` 只有 ~120 KB/s，大文件一律用：
  `curl -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/octet-stream" --upload-file <apk> "https://uploads.github.com/repos/<owner>/<repo>/releases/<id>/assets?name=<name>"`
- rootfs 资产**不可压**（gzip 1.00×），别想靠压缩绕开限制
- **每次 Release 必须多挂一个 `update.json`**（app 的自动检查更新只认它；缺了就不弹窗、静默失败）：
  `{"versionCode":213,"versionName":"Myth-XXXX","apk":"LinuxHub-Myth-XXXX.apk","notes":"一两句更新说明"}`
  `versionCode` 必须比上一版大；`apk` 与上传的 APK 资产文件名一致时 app 会自己拼下载直链；`notes` 只写 1–2 句（弹窗最多显示 4 行）

---

## 3. 不许动的地方（红线）

- `app/src/main/assets/offline/rootfs-gnome-arm64.bin` —— 约 1.56 GB 整包镜像，**首次初始化只解压，不执行逐包 `dpkg`**；APK 覆盖安装走 `container-assets.manifest` + `container-assets.tar` 差异资产更新（只改新增 / 更新 / 删除项，不重解整包镜像）；Electron 应用不在镜像里，由 `linuxhub-apps` 的 `.lhapp` 增量分发
- 签名配置（`~/.lotusai/signing/`）与 `versionCode 213 / Myth-Athena`
- `HuskRuntime.LOADER_SHA256` / `LIBC_PATCHED_SHA256` / `ASSET_REVISION` —— 三个必须同源，改一个就整套失配
- Husk 0.0.69 的版本号（当前配套 HuskWD 1.0.0）
- PRoot / X11 时代的包袱**不要带回来**：`fake_id0`、路径重写、`ashmem → memfd`、`LD_PRELOAD` 系统调用拦截、X11 Present/VBlank/Damage 补丁、`virgl` 探测、"每个应用自己挑渲染器"的启动包装
- `docs/research/` 下的东西不进仓库（gitignore），但**总账在本地、必须读**

---

## 4. 常见报错对照表（原文 → 含义 → 第一步）

### 4.1 运行时

| 报错原文 | 含义 | 第一步 |
|---|---|---|
| `/bin/sh: 1: Cannot fork` | guest glibc 的 `set_robust_list`/`clone3` 被 Android seccomp 杀；用到了**发行版原版 libc** | 查 `LIBC_PATCHED_SHA256` 是否与设备一致；`ensureInstalled` 日志里 `tree=` 与 `want=` 是否相同 |
| `Bad system call`，退出码 **159** | `env -i` 类"清空环境"的子进程，或缺 seccomp 兜底的静态程序 | 看是不是 `env -i`；见 `husk/LEDGER.md` §55 的 seccomp 黑名单 |
| `gcc -static` 产物直接 159 | **glibc 静态程序必死**（启动必调 `rseq`/`set_robust_list`） | 不是 bug，是边界；走 musl / Rust / bionic 静态 |
| `Exec format error` | 不是 aarch64，或 `noexec` | `uname -m`；`mount | grep noexec` |
| `cannot open shared object file`（私有 `.so`） | loader **不跟随 `.so` 符号链接**；也读不到 rootfs 的 `ld.so.cache` 旧问题 | 拷实体文件进默认库目录，或把目录加进 `etc/ld.so.husk-path` |
| 冷启动首帧 `SIGSEGV` / **139** | 曾经与"缓存全开"强相关 | 先 `NR_NOCACHE=1` 复现对照；再逐组打开 `NR_PERF_CACHE` |
| 花屏 / 竖条纹噪声 | 编码器或呈现链把 vendor buffer 当线性 RGBA 读（布局/stride 不匹配） | 查 `stride / format / modifier`，别先怀疑浏览器 |

### 4.2 桌面 / 应用

| 报错原文 | 含义 | 第一步 |
|---|---|---|
| `mkdir: 无法创建目录 "/sdcard/…": 权限不够`、`can't cd to /sdcard/…` | `/sdcard` 透传树里的 `..` 词法折叠问题（历史坑） | 让 App 在宿主侧建目录，脚本只 `mkdir` 不带 `-p` |
| `FATAL:proc_util.cc(76) Check failed` | Electron/Chromium 在 `/proc` 语义上炸 | `/proc/<pid>/status` 必须 O_RDONLY；`openat(proc_fd,"self/fd/")` 要被放行 |
| Chromium 系起不来 / 一启动就退出 | 没有 user namespace → 必须 `--no-sandbox` | 确认 exec 策略注入是否生效（主进程补、`--type=` 子进程不重复补） |
| WebKitGTK 应用**纯白窗口**（如 CC Switch） | DMABUF renderer + 容器 GPU 合成 | `WEBKIT_DISABLE_DMABUF_RENDERER=1` 包一层启动脚本 |
| 只出一个图标但 Dock 没有 / 图标是 exe | `.desktop` 的 `Exec` 是裸二进制，图标/名称字段没补齐 | 修 `.desktop`（`Name`/`Icon`/`Exec` 全路径） |
| 静态程序 HTTPS 全量失败 | 静态 ELF 拿不到 CA 变量 | 确认"探到证书才补"的注入生效（`SSL_CERT_FILE` 等 5 个） |

### 4.3 输入

| 现象 | 含义 | 第一步 |
|---|---|---|
| 软键盘按 Ctrl+C 没反应，但单键正常 | 部分输入法走 `InputConnection.sendKeyEvent()` 而不是 `commitText()`（微信输入法就是） | `sendKeyEvent` 里不能 `if (isPrintingKey) return false`，要按"有无修饰键"分流 |
| 外接/蓝牙键盘 | 210 起硬键盘**输入法优先、不收回落 evdev**（Termux:X11 模型）：会话活着时普通打字键让路给 Android 外部输入法，Ctrl/Alt/Meta 组合与系统键不经过 IME | 看 `LinuxHubIME` 的 `armAnchor` / 会话状态与 `LinuxHubWD` 的 `a11yKey` / `key evdev=` 日志；中文不生效先查锚点焦点与会话状态；回车/方向无效查 `editingKey code=… composing=… yield=…` 日志与 `shouldYieldToIme`；卡键查 `releaseForwardedKeys()` / `ime-yield guard` |
| 出现两个鼠标 | 宿主指针和 guest 指针同时画 | 只保留 guest 光标（`localCursor=false`），坐标直接驱动 guest 指针 |
| 鼠标移出窗口再回来就卡死 | 指针重定位丢了 | 重新 attach 后按最后位置补投一次绝对坐标（`reassertPointer()`） |
| 无障碍每次都要重新授权 | Android 不允许应用自动开启无障碍 | 准备页引导手动开一次；覆盖安装/重启不应丢（自愈脚本） |

### 4.4 远程桌面

| 现象 | 含义 | 第一步 |
|---|---|---|
| 画面**突然卡死**且再也不恢复 | `Socket.write` 无超时 → writer 线程永久阻塞、页面收不到 `onclose` 不重连 | 已修：4 s 写看门狗；看日志有没有「远程推送卡住 XXXXms」 |
| 用完全程远程后**本地桌面卡** | 最后一个客户端断开后编码器仍攥着远程 Surface | 已修：断开时 `videoEncoder.stop()` + `detachRemoteSurface()` |
| 小窗/比例不对就花屏、全屏正常 | 编码尺寸与窗口尺寸不一致的旧问题 | 查 `/status` 里 `frameReady` 与实际编码尺寸 |
| 浏览器看不到二维码/内容 | 被应用以裸二进制拉起，走了另一条浏览器路径 | 统一走 app 内 WebView/系统浏览器入口 |

### 4.5 发布 / 工具

| 报错原文 | 含义 | 第一步 |
|---|---|---|
| `HTTP 408 upload body timed out` / `connection reset by peer` | 代理上行中途零速，约 631 s 被 GitHub 掐 | 换节点（要 ≥3.1 MB/s）或分卷并行 |
| `HTTP 422 Unprocessable Entity`（上传） | 同名资产已存在且没加 `--clobber`，或超过 2 GB | 先删同名资产 |
| `run-as: package not debuggable` | 正式包不可调试 | 走 content provider 的 execute 通道，别想 `run-as` |
| `error: device 'XXX' not found` | 设备没连 / serial 变了 | `adb devices` 重新取 serial |

---

## 5. 已验证 / 未验证（2026-12-06）

**已验证（真机）**
- 冷启动 18 s 起桌面，无 139 / SIGSEGV
- 三层缓存生效（会话里 `NR_PERF_CACHE=7`）；同机 A/B **1.42×**（24.33 vs 34.50 µs/stat），历史同机 1.76× / 1.45×
- 初始化 6 项：镜像 / GPU(`mali-kbase`) / 账户 `uid=1000` / CodeBuddy Code CLI `2.191.3` / `sudo`+`husk-su` / `husk-usermgr`
- 远程桌面写看门狗修复（用户 USB 压力测试通过）
- Electron（VS Code / Claude Desktop）与 Chromium 系可启动出窗口

**未验证 / 未修**
- `/etc/husk/runtime-identity` 的镜像基线为 `0.0.45`；运行时层由 APK overlay 写入 `0.0.69`，不再按 `0.0.37` 旧残留描述
- 16 KiB / 64 KiB 页设备（只在 QEMU 验证过）
- 5.1×（2026-12-03 的历史数字）**同机未复现**
- guest 里 apt 版 `adb` 连**宿主 adbd** 握手失败（原因未查清）
- 无障碍权限需用户手动授权（不是 bug，是 Android 限制）

---

## 6. 边界（别承诺做不到的事）

- **没有 user namespace** → Chromium 系必须 `--no-sandbox`；**这不是安全沙箱**
- **rootfs 与宿主层没有安全隔离，但不能靠“给 AI 单独环境”来修**：guest 与宿主 App 同 UID、无 userns、`/sdcard` 透传、raw syscall 绕过路径拦截；多 AI/多人共用同一个 rootfs 时互相可见，误伤属于已知限制。不要给 WorkBuddy / CodeBuddy / opencode 改独立 `HOME` / `TMPDIR` / `XDG_*`，也不要让它们走 `husk-agent`——`husk-agent` 保留宿主 UID（`NR_FAKE_ROOT=0`），WorkBuddy / CodeBuddy 的 `uv_os_get_passwd` 会查到 10517，容器 `/etc/passwd` 没有该 UID，直接启动失败（以前踩过）。真隔离只能另立独立 Android 应用/UID 或 VM，除非用户明确要求，不要动。
- **glibc 静态程序不可用**（`rc=159`）
- **USB 直连另一部手机做不到**：`untrusted_app` 打不开 `/dev/bus/usb/*`。可行路径是 Wi-Fi adb（guest 与宿主**共享网络命名空间**，`adb connect` 不需要任何端口映射）；要 USB 就得在 App 内实现 adb server over `UsbDeviceConnection`（1–2 周）
- **Linux 单窗口进 Android 最近任务做不到**（当前是单张 Surface）；中间档：单窗口单独输出（1–3 天）、桌面进分屏（现成）
- 远程端口 bind `0.0.0.0`：HTTP `8080–8089` / HTTPS `8443–8452`；`/stream` 需 `?code=` 6 位配对码，**无失败锁定**，别直接丢公网
