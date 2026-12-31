# Husk 路径层性能记录

> 记录对象：`husk/runtime/crates/path-shim`（Husk 的用户态 fake-root loader 路径层）
> 最后更新：2026-12-31（Husk 0.0.57）

---

## 一句话结论

**在 RMX3357（天玑 / Android 13）上**，同一台设备、同一份 Ubuntu 24.04 rootfs、同一个脚本，
**Husk 0.0.57** 与 **PRoot / proot-distro** 轮转 3 轮取中位数（2026-12-31 18:26 轮；18:16 复跑一致）：
`stat` × 20,000 是 **104 ms vs 2,831 ms（Husk 快 27.2 倍）**，`find /usr` **221 vs 4,774 ms（21.6×）**，
`tar` 打包 **137 vs 2,557 ms（18.7×）**，`open`+`close` **433 vs 7,625 ms（17.6×）**，
而顺序写 256 MB 是 **1,135 vs 1,185 ms（1.0×）**；fork+exec 循环 Husk 也更快（**210 vs 656 ms，3.1×**）。
差距来自路径层实现，不是整机虚标。

> 口径：只与同轮实测对比。同日 10:46 的 0.0.56 那一轮 PRoot 自身不稳定（同一二进制 `stat` × 20,000
> 三轮 8,134 → 15,431 → 16,423 ms；18:16 / 18:26 两轮与 18:50 抽查都是 ~2.8 s），已作废，
> 不再引用那一轮的 61.7× / 69.6×。

---

## 测试条件（FACT）

| 项 | 值 |
|---|---|
| 设备 | RMX3357（联发科 MT6893 / Mali-G77 MC9 / arm64），Android 13（SDK 33），kernel 4.19.191，4 KiB 页 |
| 用户态 | Ubuntu 24.04.4 LTS，glibc 2.39，测试 rootfs `/data/local/tmp/r2404` |
| 运行器 · Husk | 0.0.57 loader（sha256 `f39c4e848783099f47613871fdfa373414558727157e42638e24bb4ce0bfc76b`，1,529,344 B），`NR_PERF_CACHE=7` |
| 运行器 · PRoot | LinuxHub 2.0 原样发货的 `proot`（sha256 `03ec75690868832ad6317877d3da0f0238c283cdc50aad5911cf54e5315405b6`，装在 `/data/local/tmp/proot/`），参数 `--link2symlink -0 -r <rootfs> -b /dev -b <rootfs>/dev/shm:/dev/shm -b /proc -b /sys` |
| 运行器 · proot-distro | 同一个 PRoot 二进制，换成 proot-distro 调用方式（`--kill-on-exit --link2symlink --sysvipc`，只绑定 `/dev` `/proc` `/sys`） |
| 沙箱 | adb shell（uid 2000），无 root / 无 Shizuku / 无虚拟化；三个运行器读同一个 rootfs 目录 |
| 时间 / 温度 | 2026-12-31 18:26–18:34（CST）；3 轮轮转、块间 15 秒冷却；电量 29–31%，电池温度 36.7–37.6 °C，USB 供电 |
| 背景负载 | 设备上同时跑着 LinuxHub 桌面会话（约 150% CPU），load average ≈ 27（8 核），未停它 |
| 脚本 | 三个运行器同一份 `measure.sh`；loader 级微基准 `bench-path.py`；exec A/B `ab57.sh` |

## 结果

`Husk 相对 proot` = proot ÷ Husk；大于 1 表示 Husk 更快，小于 1 表示 PRoot 更快。

| 工作量 | Husk 0.0.57 | PRoot | proot-distro | Husk 相对 PRoot |
|---|---:|---:|---:|---:|
| **启动** | | | | |
| 冷启动到 `/bin/true`（含 adb） | 65 ms | 89 ms | 82 ms | 1.4× |
| `apt-get update` 热 | 5,720 ms | 6,736 ms | 6,690 ms | 1.2× |
| **进程与 syscall 密度** | | | | |
| fork+exec × 100 | 210 ms | 656 ms | 705 ms | **3.1×** |
| `/bin/true` × 50 | 114 ms | 296 ms | 322 ms | **2.6×** |
| shell 循环 1000 次 | 9 ms | 18 ms | 28 ms | 2.0× |
| `getpid` × 20 000 | 50 ms | 100 ms | 100 ms | 2.0× |
| `stat` × 20 000 | 104 ms | 2,831 ms | 2,907 ms | **27.2×** |
| `open` + `close` × 20 000 | 433 ms | 7,625 ms | 7,746 ms | **17.6×** |
| `make -j4`（200 目标链接） | 3,881 ms | 14,047 ms | 14,762 ms | **3.6×** |
| **文件 I/O** | | | | |
| `find /usr` | 221 ms | 4,774 ms | 4,850 ms | **21.6×** |
| `tar` 打包 `/usr/share/doc` | 137 ms | 2,557 ms | 2,627 ms | **18.7×** |
| `grep -r` 头文件树 | 157 ms | 1,827 ms | 1,815 ms | **11.6×** |
| 顺序写 256 MB | 1,135 ms | 1,185 ms | 1,189 ms | 1.0× |
| 顺序读 256 MB（页缓存） | 59 ms | 173 ms | 214 ms | 2.9× |
| 1,000 小文件建删 | 149 ms | 661 ms | 1,479 ms | 4.4× |
| 本地 `git clone` + `status` | 459 ms | 4,305 ms | 3,684 ms | **9.4×** |
| **包管理与开发工作流** | | | | |
| `dpkg -l`（见下注） | 20 ms | 52 ms | 67 ms | 2.6× |
| `apt-get -s install` 解析 | 1,771 ms | 6,332 ms | 3,099 ms | 3.6× |
| `gcc` 编译 hello | 123 ms | 337 ms | 362 ms | 2.7× |
| `python3` import json | 73 ms | 153 ms | 138 ms | 2.1× |

注：r2404 的 `/var/lib/dpkg/status` 里 `gvfs-backends` 有重复条目，`dpkg -l` 解析到一半会告警退出；
三个运行器同样受影响，这一行只表示读 status 的时间。`python3 import numpy` 未测（r2404 未装 numpy）。
桌面 / GPU / 交互延迟不属于本命令行基准，GPU 独立测量见 Husk 仓库 `docs/BENCHMARKS.md`。

## 单次调用成本（Husk 0.0.57，loader 级）

`bench-path.py`：先 warmup 2,000 次，再 5 轮 × 20,000 次取最小值，3 次重复取中位数。
它直接执行 0.0.57 loader，不经过上表的 shell 计时包装，绝对值与上表不能互相换算：

| 操作 | Husk 0.0.57 |
|---|---:|
| `stat` 绝对路径 | 2.56 µs |
| `stat` 相对路径 | 2.62 µs |
| `lstat` 绝对路径 | 2.46 µs |
| `stat` 目录 | 2.45 µs |
| `stat` 不存在 | 8.48 µs |
| `open` + `close` | 3.79 µs |
| `getpid`（对照，不碰路径） | 0.20 µs |

`getpid` 是对照组：它不走路径解析，用来证明收益来自路径层而不是整机虚标。
0.0.57 改的是 exec / loader 启动路径，路径层单次成本与 0.0.56 持平（差 0.05 µs 量级，噪声内）。
PRoot 在总表 `stat` × 20,000 中是 2,831 ms（≈142 µs/次），与 Husk 的 2.56 µs 相差两个数量级；
两个数来自不同脚本，只说明量级，不写成新的比例。

## 快在哪（FACT，Husk 0.0.57 已包含）

路径层缓存与快路分三轮落地，当前 0.0.57 默认全开（`NR_PERF_CACHE=7`）：

1. **父目录 fd 缓存** —— 不再每次重复 `open` + 查找父目录
2. **cwd 缓存** —— 当前工作目录相关的重复处理被跳过
3. **挂载表节流** —— 按表文件戳刷新，默认每 32 次路径解析检查一次（`NR_MNT_STAMP_EVERY=1` 可恢复每次查）
4. **第二轮快路（0.0.56）** —— `ident_sync()` 无锁快路、`rootfd_ready()` 热路径不 fstat、
   `virt_open()` 前缀短路、`owners_on()` 结果缓存；非创建 `open` 命中父目录 fd 缓存或 dirfd
   单组件时直接 `openat`，失败或软链回落完整解析
5. **第三轮：exec 热路径与加载器启动（0.0.57）** —— 目标 ELF 每次 exec 只打开、探测一次
   （静态 ELF / 解释器 / Bun / Chromium 判定共用）；`openat2(RESOLVE_IN_ROOT)` 打开
   `/etc/husk/gpu-env` 与 `/run/husk/mounts`；`nr_boot` 每个对象只扫一遍 `PT_DYNAMIC`、
   互置名表哈希化、GOT 页 `mprotect` 按页缓存、进程名取 `AT_EXECFN`、环境表 boot 时抄一份、
   `getcwd(2)` 取代 `readlink(/proc/self/cwd)`。同机 A/B：`/usr/bin/true` 单次 exec
   4.36→2.98 ms（−31%，原生 ld.so 2.00 ms）

## 和 PRoot 的关系

**先看机制**：Husk 在装载时改写 GOT，路径虚拟化在进程内完成，之后程序自己的 syscall 直接进内核；
PRoot 在每次路径相关的 syscall 上 `ptrace` 停住、解码、翻译再放行。

2026-12-31 18:26 这轮是**同一台设备、同一份 rootfs、同一份脚本**下的直接对照，可以按上表引用；
不再引用 2026-11-24 的旧数据，也不再把不同轮次、不同脚本的数字拼成比例。

- 路径密集项：`stat` 27.2×、`find /usr` 21.6×、`tar` 18.7×、`open`+`close` 17.6×、
  `grep -r` 11.6×、`git clone`+`status` 9.4×、小文件建删 4.4×、`apt-get -s install` 3.6×。
- 大块 I/O：顺序写 1.0×（持平）；顺序读 2.9×。
- fork/exec 循环：Husk 更快（3.1× / 2.6×）——0.0.57 把每次 exec 的固定开销压了一轮（4.36→2.98 ms/次）。
- 构建与解释器在中间：`make -j4` 3.6×、`gcc` 2.7×、`python3 import json` 2.1×、`apt-get update` 1.2×。

### 位掩码（`NR_PERF_CACHE`）

| 位 | 值 | 缓存 |
|---|---|---|
| 1 | 1 | `cwd` |
| 2 | 2 | `fd → 路径` |
| 4 | 4 | 父目录 fd |
| 全开 | 7 | 三层一起 |

调试用（优先级最高，不受预热限制）：

```bash
printf 7 | adb shell "cat > /sdcard/Android/data/com.linuxhub.myth/files/husk-cache-flags.txt"
```

## 复现命令

设备侧脚本与驱动在 Husk 仓库 `docs/design/evidence/bench-20261231-v57-harness/`
（`run.sh` / `prep.sh` / `measure.sh` / `aptbench.sh` / `bench-path.py` / `drive.py` / `extra.py`）；
原始日志：

- `bench-{husk57,proot,proot-distro}-20261231-1826-il.log`
- `bench-*-20261231-1824-apt.log`、`bench-loader-path-20261231-1824-il.log`
- `bench-20261231-v57-exec-ab.log`、`bench-20261231-v57-vs-v56-ab.log`、`bench-20261231-v57-regression.log`
- 同轮复跑 `bench-*-20261231-1816-il.log`（与 18:26 一致）

完整表格、口径与边界以 Husk 仓库 `docs/BENCHMARKS.md` 为准。
