# Husk 路径层性能记录

> 记录对象：`husk/runtime/crates/path-shim`（Husk 的用户态 fake-root loader 路径层）
> 最后更新：2026-12-31（Husk 0.0.56）

---

## 一句话结论

**在 RMX3357（天玑 / Android 13）上**，同一台设备、同一份 Ubuntu 24.04 rootfs、同一个脚本，
**Husk 0.0.56** 与 **PRoot / proot-distro** 轮转 3 轮取中位数：
`stat` × 20,000 是 **250 ms vs 15,431 ms（Husk 快 61.7 倍）**，`find /usr` **354 vs 20,617 ms（58.2×）**，
`tar` 打包 **136 vs 9,462 ms（69.6×）**，而顺序写 256 MB 是 **1,209 vs 1,268 ms（1.0×）**，
纯 fork+exec 循环 PRoot 反而更快（0.8×）。差距来自路径层实现，不是整机虚标。

---

## 测试条件（FACT）

| 项 | 值 |
|---|---|
| 设备 | RMX3357（联发科 MT6893 / Mali-G77 MC9 / arm64），Android 13（SDK 33），kernel 4.19.191，4 KiB 页 |
| 用户态 | Ubuntu 24.04.4 LTS，glibc 2.39，测试 rootfs `/data/local/tmp/r2404` |
| 运行器 · Husk | 0.0.56 loader（sha256 `10ae1f44f8aa9b63480d4731ec357b812eded1a495e9127adaea1e380e8873cc`，1,529,344 B），`NR_PERF_CACHE=7` |
| 运行器 · PRoot | LinuxHub 2.0 原样发货的 `proot`（sha256 `03ec75690868832ad6317877d3da0f0238c283cdc50aad5911cf54e5315405b6`），参数 `--link2symlink -0 -r <rootfs> -b /dev -b <rootfs>/dev/shm:/dev/shm -b /proc -b /sys` |
| 运行器 · proot-distro | 同一个 PRoot 二进制，换成 proot-distro 调用方式（`--kill-on-exit --link2symlink --sysvipc`，只绑定 `/dev` `/proc` `/sys`） |
| 沙箱 | adb shell（uid 2000），无 root / 无 Shizuku / 无虚拟化；三个运行器读同一个 rootfs 目录 |
| 时间 / 温度 | 2026-12-31 10:46–11:03（CST）；3 轮轮转、块间 15 秒冷却；电量 60–61%，电池温度 27.5–28.4 °C |
| 脚本 | 三个运行器同一份 `measure.sh`；loader 级微基准 `bench-path.py` |

## 结果

`Husk 相对 proot` = proot ÷ Husk；大于 1 表示 Husk 更快，小于 1 表示 PRoot 更快。

| 工作量 | Husk 0.0.56 | PRoot | proot-distro | Husk 相对 PRoot |
|---|---:|---:|---:|---:|
| **启动** | | | | |
| 冷启动到 `/bin/true`（含 adb） | 91 ms | 100 ms | 108 ms | 1.1× |
| `apt-get update` 热 | 4,719 ms | 8,449 ms | 8,619 ms | 1.8× |
| **进程与 syscall 密度** | | | | |
| fork+exec × 100 | 721 ms | 589 ms | 599 ms | 0.8× |
| `/bin/true` × 50 | 439 ms | 305 ms | 298 ms | 0.7× |
| shell 循环 1000 次 | 27 ms | 33 ms | 33 ms | 1.2× |
| `getpid` × 20 000 | 108 ms | 158 ms | 160 ms | 1.5× |
| `stat` × 20 000 | 250 ms | 15,431 ms | 9,824 ms | **61.7×** |
| `open` + `close` × 20 000 | 682 ms | 14,308 ms | 10,709 ms | **21.0×** |
| `make -j4`（200 目标链接） | 9,005 ms | 12,481 ms | 12,237 ms | 1.4× |
| **文件 I/O** | | | | |
| `find /usr` | 354 ms | 20,617 ms | 14,853 ms | **58.2×** |
| `tar` 打包 `/usr/share/doc` | 136 ms | 9,462 ms | 8,216 ms | **69.6×** |
| `grep -r` 头文件树 | 231 ms | 2,597 ms | 2,631 ms | **11.2×** |
| 顺序写 256 MB | 1,209 ms | 1,268 ms | 1,222 ms | 1.0× |
| 顺序读 256 MB（页缓存） | 87 ms | 229 ms | 255 ms | 2.6× |
| 1,000 小文件建删 | 227 ms | 916 ms | 943 ms | 4.0× |
| 本地 `git clone` + `status` | 849 ms | 6,854 ms | 7,244 ms | **8.1×** |
| **包管理与开发工作流** | | | | |
| `dpkg -l`（见下注） | 62 ms | 119 ms | 130 ms | 1.9× |
| `apt-get -s install` 解析 | 1,801 ms | 7,161 ms | 7,588 ms | 4.0× |
| `gcc` 编译 hello | 193 ms | 553 ms | 848 ms | 2.9× |
| `python3` import json | 134 ms | 151 ms | 169 ms | 1.1× |

注：r2404 的 `/var/lib/dpkg/status` 里 `gvfs-backends` 有重复条目，`dpkg -l` 解析到一半会告警退出；
三个运行器同样受影响，这一行只表示读 status 的时间。`python3 import numpy` 未测（r2404 未装 numpy）。
桌面 / GPU / 交互延迟不属于本命令行基准，GPU 独立测量见 Husk 仓库 `docs/BENCHMARKS.md`。

## 单次调用成本（Husk 0.0.56，loader 级）

`bench-path.py`：先 warmup 2,000 次，再 5 轮 × 20,000 次取最小值，3 次重复取中位数。
它直接执行 0.0.56 loader，不经过上表的 shell 计时包装，绝对值与上表不能互相换算：

| 操作 | Husk 0.0.56 |
|---|---:|
| `stat` 绝对路径 | 2.51 µs |
| `stat` 相对路径 | 2.57 µs |
| `lstat` 绝对路径 | 2.46 µs |
| `stat` 目录 | 2.40 µs |
| `stat` 不存在 | 8.13 µs |
| `open` + `close` | 3.66 µs |
| `getpid`（对照，不碰路径） | 0.21 µs |

`getpid` 是对照组：它不走路径解析，前后一致，说明收益来自路径层而不是整机虚标。
PRoot 在总表 `stat` × 20,000 中是 15,431 ms（≈772 µs/次），与 Husk 的 2.51 µs 相差两个数量级；
两个数来自不同脚本，只说明量级，不写成新的比例。

## 快在哪（FACT，Husk 0.0.56 已包含）

路径层缓存与快路分三轮落地，当前 0.0.56 默认全开（`NR_PERF_CACHE=7`）：

1. **父目录 fd 缓存** —— 不再每次重复 `open` + 查找父目录
2. **cwd 缓存** —— 当前工作目录相关的重复处理被跳过
3. **挂载表节流** —— 按表文件戳刷新，默认每 32 次路径解析检查一次（`NR_MNT_STAMP_EVERY=1` 可恢复每次查）
4. **第二轮快路（0.0.56）** —— `ident_sync()` 无锁快路、`rootfd_ready()` 热路径不 fstat、
   `virt_open()` 前缀短路、`owners_on()` 结果缓存；非创建 `open` 命中父目录 fd 缓存或 dirfd
   单组件时直接 `openat`，失败或软链回落完整解析

## 和 PRoot 的关系

**先看机制**：Husk 在装载时改写 GOT，路径虚拟化在进程内完成，之后程序自己的 syscall 直接进内核；
PRoot 在每次路径相关的 syscall 上 `ptrace` 停住、解码、翻译再放行。

2026-12-31 这轮是**同一台设备、同一份 rootfs、同一份脚本**下的直接对照，可以按上表引用；
不再引用 2026-11-24 的旧数据，也不再把不同轮次、不同脚本的数字拼成比例。

- 路径密集项：`stat` 61.7×、`tar` 69.6×、`find /usr` 58.2×、`open`+`close` 21.0×、
  `grep -r` 11.2×、`git clone`+`status` 8.1×、小文件建删 4.0×、`apt-get -s install` 4.0×。
- 大块 I/O：顺序写 1.0×（持平）；顺序读 2.6×（与上一轮 1.2× 不同，如实用本轮数字）。
- 纯 fork/exec 循环：PRoot 更快（0.8× / 0.7×），照实记录，不挑好看的行。
- 构建与解释器在中间：`make -j4` 1.4×、`gcc` 2.9×、`python3 import json` 1.1×、`apt-get update` 1.8×。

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

设备侧脚本与驱动在 Husk 仓库 `docs/design/evidence/bench-20261231-harness/`
（`run.sh` / `prep.sh` / `measure.sh` / `aptbench.sh` / `bench-path.py` / `drive.py`）；
原始日志：

- `bench-{husk56,proot,proot-distro}-20261231-1046-il.log`
- `bench-{husk56,proot,proot-distro}-20261231-1103-apt.log`
- `bench-loader-path-20261231-1103-il.log`

完整表格、口径与边界以 Husk 仓库 `docs/BENCHMARKS.md` 为准。
