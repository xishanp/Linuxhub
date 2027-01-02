# LinuxHub · 智能体入口

> 这个文件是仓库的**索引**，不是说明书。人类读者请看 `README.md`。
> 定位、红线、仓库地图、阅读顺序都在下面。

## 0. 一句话定位

**LinuxHub 在 Android ARM64 手机上原生运行完整 Ubuntu 24.04 + GNOME 46 桌面。
桌面底座是 Husk 原生用户态 —— glibc Linux 用户态直接作为 Android 应用进程跑在 Android 内核上，
不走 PRoot 的全进程 `ptrace` 路径翻译（仅静态 ELF 子树按需 ptrace 翻译路径），不加载第二套内核，不需要 root / Magisk。**

这一句不先记住，后面每一条都会改错方向。

## 1. 30 秒认人（别搞混的三个东西）

| 名字 | 是什么 | 在哪 |
|---|---|---|
| **Husk** | 运行时本体：把 glibc 用户态直接跑在 Android 内核上的 loader + syscall 路径映射 | 仓库 `xishanp/Husk`（**不在本仓库**） |
| **HuskWD** | 呈现与输入：GNOME/Mutter 走 Wayland，合成器把画面直交 SurfaceFlinger | 仓库 `xishanp/HuskWD`（**不在本仓库**） |
| **LinuxHub**（本仓库） | App + 会话编排 + 整包镜像资产 + 远程桌面 | 这里 |

三个边界不能混：**运行时的问题去 Husk 改，呈现/输入协议的问题去 HuskWD 改，别在本仓库打补丁绕过。**

## 2. 5 分钟速读路径（按顺序，别跳）

1. **`AGENT_BRIEF.md`**（5 分钟）——环境事实 / 红线 / **常见报错对照表**；可以整份直接贴给任何 Agent。
2. **本文件**（3 分钟）——定位、红线、地图，看完能判断"这次该动哪一层"。
2. `ARCHITECTURE.md` 的**目录和第一层小标题**（10 分钟浏览，只精读你这次要动的那一层）。
3. `CHANGELOG.md` 最后 3 条 —— 知道现在是什么状态、上一版改了什么。
4. 你要动的目录（见第 4 节地图）。
5. 只有要改镜像时才读 `OFFLINE_ASSETS.md`；只有要发版才读第 5 节。
6. **接手/续做必读**：`docs/research/linuxhub-2.0/00-GOAL_AND_PROGRESS.md` 的**最后一节（总账）**
   —— 当前版本、真机验证状态、未修项、下一步决策都记在那里。它不进仓库（`docs/research/` 被 gitignore），
   但就在本地工作区里。

不需要读的：`REFACTOR_TODO.md`（历史待办）、`docs/research/` 里除总账以外的调研记录、
`app/src/main/assets/husk/**`（二进制运行时资产）。

## 3. 红线（不许动，除非任务本身就是改它）

- `app/src/main/assets/offline/rootfs-gnome-arm64.bin` —— 整包镜像，约 1.55 GB，内部 gzip，解压约 4.3 GB；**不含** VSCode / Claude Desktop / Chromium（Electron 系改由 `linuxhub-apps` 的 `.lhapp` 分发）。
  **首次初始化只解压，不执行逐包 `dpkg`**；APK 覆盖安装走 `container-assets.manifest` + `container-assets.tar` 差异资产更新（只改新增 / 更新 / 删除项，不重解整包镜像）；证书、sudo 等辅助资源仍由各自步骤安装。要改桌面应用就改镜像构建（`tools/offline/`），不要在初始化流程里现场 `apt install`。
- 签名配置（`~/.lotusai/signing/`，证书 `CN=Lotus AI`）与 `versionCode 213 / Myth-Athena`。
- Husk 0.0.69 运行时版本号（当前发布包同时配套 HuskWD 1.0.0）。
- PRoot / X11 时期的包袱不要带回来：`fake_id0`、路径重写、`ashmem → memfd`、
  `LD_PRELOAD` 系统调用拦截、X11 Present/VBlank/Damage 补丁、`virgl` 渲染器探测、
  "每个应用自己挑渲染器"的启动包装。
  GPU 环境由会话一次性写进整棵进程树（`etc/husk/gpu-env`），应用直接继承。
- **Rootfs 与宿主层不是安全沙箱，不要“顺手修”**：guest 与宿主 App 同 UID、没有 userns，`/sdcard`、`/storage` 透传到宿主，raw syscall / 静态 ELF 不受路径拦截。多 AI 或多人同时改动同一个 rootfs 时互相可见、可能误伤，这是已知架构限制；真正隔离只能另立独立 Android 应用/UID 或 VM，除非用户明确要求，不要动。
- **不要给 AI / WorkBuddy / CodeBuddy / opencode 单独造环境**：不要改它们的 `HOME`、`TMPDIR`、`XDG_*` 来隔离，也不要让它们走 `husk-agent`。`husk-agent` 保留 Android 宿主 UID（`NR_FAKE_ROOT=0`），WorkBuddy / CodeBuddy 的 `uv_os_get_passwd` 会查到 10517，而容器 `/etc/passwd` 没有这个 UID，会直接启动失败（以前已经踩过）。它们依赖正常的共享 guest 环境，不能为了隔离破坏兼容性。

## 4. 仓库地图（先定位，再读代码）

| 路径 | 是什么 | 什么时候看 |
|---|---|---|
| `app/src/main/java/com/doro/terminal/shell/linux/` | 容器编排、初始化流程、路径常量、镜像解包 | 改初始化 / 环境 / 用户目录 |
| `.../shell/wd/` | HuskWD 桥：Wayland 呈现、指针/键盘/剪贴板、几何换算 | 改桌面显示、输入、触摸板 |
| `.../shell/desktop/` | 桌面会话、远程桌面服务、H.264 编码、TLS | 改远程/本地呈现、延迟 |
| `.../shell/display/` | 呈现接口（Backend / Transport）抽象 | 加新后端时才看 |
| `.../shell/apps/` | 安卓应用接入（枚举、启动、抽屉写入） | 改"原生 APK 应用"实验室功能 |
| `.../shell/x11/` | X11（Xlorie）兼容路径 | **仅当任务明确要动它**，不是桌面主路径 |
| `app/src/main/assets/offline/` | 镜像与离线资产 | 只读；改它要重新构建资产 |
| `app/src/main/assets/desktop/` | GNOME overlay、会话脚本、GTK/图标主题 | 改桌面外观与会话行为 |
| `app/src/main/assets/remote/` | 浏览器远程桌面页面（WebCodecs） | 改网页端显示/输入 |
| `runtime/gnome-46/` | gnome-shell 源码（供 overlay 对照） | 需要确认上游行为时 |
| `rust/linuxhub-sessiond/` | Rust 会话守护 | 改会话生命周期 |
| `tools/offline/` | 镜像构建脚本 | 加包 / 重打镜像 |
| `docs/design/` | 设计文档与现场证据 | 查"为什么这么定" |

## 5. 构建与验证（真机验证算数，代码推断不算数）

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
sh gradlew :app:assembleRelease          # zsh 下必须 sh gradlew
```

- 产物：`app/build/outputs/apk/release/app-release.apk`，签名证书 `CN=Lotus AI`。
- 装机前确认包名 `com.linuxhub.myth`、`versionCode 213` —— 同签名才能覆盖安装；versionCode 递增也照装。
- 真机：天玑 RMX3357（`adb -s UKHMMB8PYTGECMNV`）。
  高通一线通常没有设备在手，只能做代码路径核对 —— **没跑过就写"未验证"，不要写成已验收**。
- 发布：**换了版本名就开新 tag**（例如 `myth-hades` → 当前 `myth-athena`；Hades 203 是上一代，不是当前版本），只有同一版本名内的补丁才替换该 tag 的资产。
  tag 名用小写版本名，标题用 `LinuxHub 2.0 · Myth-<名字>`。

## 6. 给别的智能体派活

派活时先让它读 `AGENTS.md`（定位、红线、仓库地图、阅读顺序都在里面），
别让它按别的运行时的经验改这个仓库。

## 7. 文档索引

| 文件 | 用途 |
|---|---|
| `README.md` | 面向人类的产品说明与功能清单 |
| `README_EN.md` | 面向英文读者的产品说明 |
| `AI_INDEX.md` | 面向外部 AI 搜索/问答的英文项目索引；编码 Agent 仍先读本文件 |
| `llms.txt` | 仓库根目录的 AI 文档入口索引 |
| `docs/ai/` | 项目档案、关键词映射、FAQ、兼容性和术语表 |
| `ARCHITECTURE.md` | 分层、数据流、各层职责（改代码前必读对应章节） |
| `CHANGELOG.md` | 每版改了什么 |
| `OFFLINE_ASSETS.md` | 镜像 / 离线资产的构成与生成 |
| `docs/design/` | 设计决策与真机证据 |
| `CONTRIBUTING.md` / `SECURITY.md` | 协作与安全口径（当前 Husk / Wayland / HuskWD 架构） |
| `AGENT_BRIEF.md` / `docs/release-naming.md` | 当前版本事实与发布命名规则 |
| `MEMORY.md` | 跨会话状态记录（当前为 Myth-Athena 213） |
