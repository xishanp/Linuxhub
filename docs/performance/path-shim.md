# Husk 路径层性能记录

> 记录对象：`husk/runtime/crates/path-shim`（Husk 的用户态 fake-root loader 路径层）
> 最后更新：2027-01-02（Husk 0.0.58 同机实测基线；0.0.59 / 0.0.61 未改路径层热路径；0.0.62 只在 loader 加载共享库时增加 DT_RUNPATH 查找，不改变 syscall 路径翻译热路径）

---

## 一句话结论

**在 RMX3357（天玑 / Android 13）上**，同一台设备、同一份 Ubuntu 24.04 rootfs、同一个脚本，
**Husk 0.0.58** 与 **PRoot / proot-distro** 轮转 3 轮取中位数（2026-12-31 21:13 轮）：
`stat` × 20,000 是 **106 ms vs 3,190 ms（Husk 快 30.1 倍）**，`find /usr` **209 vs 5,529 ms（26.5×）**，
`tar` 打包 **174 vs 2,777 ms（16.0×）**，`open`+`close` **391 vs 8,499 ms（21.7×）**，
而顺序写 256 MB 是 **1,140 vs 1,255 ms（1.1×）**；fork+exec 循环 Husk 也更快（**150 vs 586 ms，3.9×**）。
差距来自路径层实现，不是整机虚标。

> 口径：只与同轮实测对比。0.0.56 / 0.0.57 两轮已作废、不再引用；本轮为单轮轮转（3 次取中位数），
> husk58 第 1 轮有离群尖峰（`find` 943 ms、`grep` 1,442 ms、`git clone` 1,796 ms、`apt-get update`
> 22,985 ms），已取中位数并保留原始日志。

---

## 测试条件（FACT）

| 项 | 值 |
|---|---|
| 设备 | RMX3357（联发科 MT6893 / Mali-G77 MC9 / arm64），Android 13（SDK 33），kernel 4.19.191，4 KiB 页 |
| 用户态 | Ubuntu 24.04.4 LTS，glibc 2.39，测试 rootfs `/data/local/tmp/r2404` |
| 运行器 · Husk | 0.0.58 loader（sha256 `67755371a14ec4cce41346f6b381debf16084a2cf3b5ee2efc2fd49500db8aaa`，1,529,344 B），`NR_PERF_CACHE=7` |
| 运行器 · PRoot | LinuxHub 2.0 原样发货的 `proot`（sha256 `03ec75690868832ad6317877d3da0f0238c283cdc50aad5911cf54e5315405b6`，装在 `/data/local/tmp/proot/`），参数 `--link2symlink -0 -r <rootfs> -b /dev -b <rootfs>/dev/shm:/dev/shm -b /proc -b /sys` |
| 运行器 · proot-distro | 同一个 PRoot 二进制，换成 proot-distro 调用方式（`--kill-on-exit --link2symlink --sysvipc`，只绑定 `/dev` `/proc` `/sys`） |
| 沙箱 | adb shell（uid 2000），无 root / 无 Shizuku / 无虚拟化；三个运行器读同一个 rootfs 目录 |
| 时间 / 温度 | 2026-12-31 21:13–21:21（CST）；3 轮轮转、块间 15 秒冷却；电池温度 33.0–35.0 °C，USB 供电 |
| 背景负载 | 设备上同时跑着 LinuxHub 桌面会话（`com.linuxhub.myth`），未停它 |
| 脚本 | 三个运行器同一份 `measure.sh`；loader 级微基准 `bench-path.py`；exec A/B `bench-20261231-v57-exec-ab.log`（0.0.56→0.0.57） |

## 结果

`Husk 相对 proot` = proot ÷ Husk；大于 1 表示 Husk 更快，小于 1 表示 PRoot 更快。

| 工作量 | Husk 0.0.58 | PRoot | proot-distro | Husk 相对 PRoot |
|---|---:|---:|---:|---:|
| **启动** | | | | |
| 冷启动到 `/bin/true`（含 adb） | 61 ms | 89 ms | 85 ms | 1.5× |
| `apt-get update` 热 | 6,332 ms | 6,527 ms | 6,385 ms | 1.0× |
| **进程与 syscall 密度** | | | | |
| fork+exec × 100 | 150 ms | 586 ms | 600 ms | **3.9×** |
| `/bin/true` × 50 | 98 ms | 305 ms | 261 ms | **3.1×** |
| shell 循环 1000 次 | 13 ms | 22 ms | 41 ms | 1.7× |
| `getpid` × 20 000 | 50 ms | 115 ms | 107 ms | 2.3× |
| `stat` × 20 000 | 106 ms | 3,190 ms | 3,223 ms | **30.1×** |
| `open` + `close` × 20 000 | 391 ms | 8,499 ms | 8,667 ms | **21.7×** |
| `make -j4`（200 目标链接） | 3,829 ms | 14,973 ms | 13,946 ms | **3.9×** |
| **文件 I/O** | | | | |
| `find /usr` | 209 ms | 5,529 ms | 6,529 ms | **26.5×** |
| `tar` 打包 `/usr/share/doc` | 174 ms | 2,777 ms | 2,958 ms | **16.0×** |
| `grep -r` 头文件树 | 153 ms | 1,818 ms | 1,976 ms | **11.9×** |
| 顺序写 256 MB | 1,140 ms | 1,255 ms | 1,213 ms | 1.1× |
| 顺序读 256 MB（页缓存） | 77 ms | 131 ms | 179 ms | 1.7× |
| 1,000 小文件建删 | 167 ms | 632 ms | 701 ms | 3.8× |
| 本地 `git clone` + `status` | 409 ms | 4,134 ms | 3,489 ms | **10.1×** |
| **包管理与开发工作流** | | | | |
| `dpkg -l`（见下注） | 31 ms | 79 ms | 71 ms | 2.5× |
| `apt-get -s install` 解析 | 1,662 ms | 3,100 ms | 3,166 ms | 1.9× |
| `gcc` 编译 hello | 110 ms | 390 ms | 469 ms | 3.5× |
| `python3` import json | 54 ms | 197 ms | 168 ms | 3.6× |

注：r2404 的 `/var/lib/dpkg/status` 里 `gvfs-backends` 有重复条目，`dpkg -l` 解析到一半会告警退出；
三个运行器同样受影响，这一行只表示读 status 的时间。`python3 import numpy` 未测（r2404 未装 numpy）。
桌面 / GPU / 交互延迟不属于本命令行基准，GPU 独立测量见 Husk 仓库 `docs/BENCHMARKS.md`。

## 单次调用成本（Husk 0.0.58，loader 级）

`bench-path.py`：先 warmup 2,000 次，再 5 轮 × 20,000 次取最小值，3 次重复取中位数。
它直接执行 0.0.58 loader，不经过上表的 shell 计时包装，绝对值与上表不能互相换算：

| 操作 | Husk 0.0.58 |
|---|---:|
| `stat` 绝对路径 | 2.51 µs |
| `stat` 相对路径 | 2.60 µs |
| `lstat` 绝对路径 | 2.50 µs |
| `stat` 目录 | 2.45 µs |
| `stat` 不存在 | 8.53 µs |
| `open` + `close` | 3.69 µs |
| `getpid`（对照，不碰路径） | 0.21 µs |

`getpid` 是对照组：它不走路径解析，用来证明收益来自路径层而不是整机虚标。
0.0.58 撤回了 0.0.57 的 `openat2(RESOLVE_IN_ROOT)` 快路，`/etc/husk/gpu-env`、`/run/husk/mounts`
回到 0.0.56 的逐段解析；单次成本与 0.0.57 / 0.0.56 仍持平（差 0.05 µs 量级，噪声内）。
PRoot 在总表 `stat` × 20,000 中是 3,190 ms（≈160 µs/次），与 Husk 的 2.51 µs 相差两个数量级；
两个数来自不同脚本，只说明量级，不写成新的比例。

## 快在哪（FACT，Husk 0.0.58 已包含）

路径层缓存与快路分三轮落地，当前 0.0.58 默认全开（`NR_PERF_CACHE=7`）：

1. **父目录 fd 缓存** —— 不再每次重复 `open` + 查找父目录
2. **cwd 缓存** —— 当前工作目录相关的重复处理被跳过
3. **挂载表节流** —— 按表文件戳刷新，默认每 32 次路径解析检查一次（`NR_MNT_STAMP_EVERY=1` 可恢复每次查）
4. **第二轮快路（0.0.56）** —— `ident_sync()` 无锁快路、`rootfd_ready()` 热路径不 fstat、
   `virt_open()` 前缀短路、`owners_on()` 结果缓存；非创建 `open` 命中父目录 fd 缓存或 dirfd
   单组件时直接 `openat`，失败或软链回落完整解析
5. **第三轮：exec 热路径与加载器启动（0.0.57，0.0.58 保留）** —— 目标 ELF 每次 exec 只打开、探测一次
   （静态 ELF / 解释器 / Bun / Chromium 判定共用）；`nr_boot` 每个对象只扫一遍 `PT_DYNAMIC`、
   互置名表哈希化、GOT 页 `mprotect` 按页缓存、进程名取 `AT_EXECFN`、环境表 boot 时抄一份、
   `getcwd(2)` 取代 `readlink(/proc/self/cwd)`。同机 A/B：`/usr/bin/true` 单次 exec
   4.36→2.98 ms（−31%，原生 ld.so 2.00 ms）
6. **0.0.58 回退** —— 撤回 `/etc/husk/gpu-env`、`/run/husk/mounts` 的 `openat2(RESOLVE_IN_ROOT)` 快路
   （Android app 域 seccomp 把 `openat2(437)` 拦成 `SIGSYS`：屏蔽信号的线程被内核直接杀，退出码 159；
   handler 无条件 `pc+4` 跳过一条指令把 ROOTFD 当挂载表 fd 关掉 → 全盘 `EBADF`、`/bin/sh` 退出码 126）。
   handler 现在只在 `pc` 确实指向 `svc #0` 时才 +4。

## 和 PRoot 的关系

**先看机制**：Husk 在装载时改写 GOT，路径虚拟化在进程内完成，之后程序自己的 syscall 直接进内核；
PRoot 在每次路径相关的 syscall 上 `ptrace` 停住、解码、翻译再放行。

2026-12-31 21:13 这轮是**同一台设备、同一份 rootfs、同一份脚本**下的直接对照，可以按上表引用；
不再引用 2026-11-24 的旧数据，也不再把不同轮次、不同脚本的数字拼成比例。

- 路径密集项：`stat` 30.1×、`find /usr` 26.5×、`open`+`close` 21.7×、`tar` 16.0×、
  `grep -r` 11.9×、`git clone`+`status` 10.1×、小文件建删 3.8×、`apt-get -s install` 1.9×。
- 大块 I/O：顺序写 1.1×（持平）；顺序读 1.7×。
- fork/exec 循环：Husk 更快（3.9× / 3.1×）——0.0.57 把每次 exec 的固定开销压了一轮（4.36→2.98 ms/次），0.0.58 保留。
- 构建与解释器在中间：`make -j4` 3.9×、`gcc` 3.5×、`python3 import json` 3.6×、`apt-get update` 1.0×。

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

设备侧脚本与驱动在 Husk 仓库 `docs/design/evidence/bench-20261231-v58-harness/`
（`run.sh` / `prep.sh` / `measure.sh` / `aptbench.sh` / `bench-path.py` / `drive.py` / `extra.py`）；
原始日志：

- `bench-{husk58,proot,proot-distro}-20261231-2113-il.log`
- `bench-*-20261231-2121-apt.log`、`bench-loader-path-20261231-2121-il.log`
- `bench-20261231-v57-exec-ab.log`、`bench-20261231-v57-vs-v56-ab.log`、`bench-20261231-v57-regression.log`（0.0.57 的 exec A/B 与回归）

完整表格、口径与边界以 Husk 仓库 `docs/BENCHMARKS.md` 为准。
