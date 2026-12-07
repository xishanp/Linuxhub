# 给 guest 内 Agent 的 apt/dpkg 故障定位任务（可直接复制粘贴）

> 用途：宿主侧没有 ADB 时，把这段整份贴给跑在 LinuxHub 桌面里的 Agent，由它在 guest 内取证。
> 判据写死了，Agent 不需要猜；只需要照做 + 原样回报。

---

## 你的任务

这是 LinuxHub 2.0：Android 上跑 Ubuntu 24.04 ARM64 用户态，路径由 Husk 的 loader 在进程内接管（不是 PRoot、不是 ptrace）。
现在 `apt` 装任何包都会失败，需要你定位是 **A：`/tmp` 视图不一致** 还是 **B：路径层 stat/errno 语义**。

**现象（宿主侧已知）**
```
dpkg: error: cannot stat pathname '.../rootfs/tmp/apt-dpkg-install-XXXX/00-libmagic-mgc_....deb'
No such file or directory
E: Sub-process /usr/bin/dpkg returned an error code (2)
```
- 换 `aptss`/`apt-fast` 与原生 `apt-get` **都复现** → 不是下载器的问题
- `apt-get check` 通过、没有半装包 → 不是依赖解析、不是 dpkg 数据库损坏
- strace 里能看到 loader 的逐段解析特征：`readlinkat(...,"apt-dpkg-install-…") = -1 EINVAL` + `openat(..., O_PATH|O_DIRECTORY)`

**硬性约束（违反即失败）**
- ❌ 不要 `apt upgrade`、不要 `apt dist-upgrade`、不要 `apt remove` / `autoremove`
- ❌ 不要改 `/etc` 下的任何文件，不要重启桌面会话
- ✅ 只在 `/tmp`、`/var/tmp` 里造临时文件
- ✅ 每条命令都要把**真实输出**贴回来，不要只写"成功/失败"

---

## T0 · 现场快照（只读）

```bash
id; uname -a; cat /etc/os-release | head -3
echo "TMPDIR=[${TMPDIR:-<unset>}]  TMP=[${TMP:-<unset>}]"
mount | grep -E ' /tmp | /var/tmp ' || echo "(/tmp 无独立挂载)"
df -h /tmp /var/tmp / ; df -i /tmp
sudo apt-get check; echo "apt-get check rc=$?"
sudo dpkg -C; echo "dpkg -C rc=$?"
```

## T1 · `/tmp` 是不是同一个视图（低风险）

```bash
sudo mkdir -p /tmp/vprobe && echo hi | sudo tee /tmp/vprobe/f >/dev/null
stat -c 'shell      dev:ino=%d:%i size=%s' /tmp/vprobe/f
sudo -u husk stat -c 'as-husk    dev:ino=%d:%i size=%s' /tmp/vprobe/f
sudo stat -c 'as-root    dev:ino=%d:%i size=%s' /tmp/vprobe/f
```

**判据**：三行 `%d:%i` 必须完全相同。只要有一行不同 → 视图就已经分叉了（A 的强证据）。

## T2 · 绕开 APT，直接让 dpkg 干活

```bash
ls -l /var/cache/apt/archives/*.deb 2>/dev/null | head -5 || echo "(归档目录空)"
sudo dpkg --configure -a; echo "configure -a rc=$?"
# 若上面有 deb：
sudo dpkg -i /var/cache/apt/archives/*.deb 2>&1 | tail -20
```

**判据**：`dpkg -i` 若直接报 `cannot stat pathname` → 与 APT 的临时目录无关，问题在 dpkg 侧。

## T3 · 分水岭：把 TMPDIR 挪到 /var/tmp（关键一步）

```bash
sudo TMPDIR=/var/tmp apt-get install -y --reinstall libmagic1 2>&1 | tail -25
echo "rc=$?"
```

- **能装上** → **A**：问题锁在 `/tmp`（继续 T1/T6）
- **同样报 `cannot stat pathname`** → **B**：问题在路径层（继续 T4/T5/T6）

## T4 · errno 语义（纯 python，只读，不需要 gcc）

```bash
python3 - <<'EOF'
import ctypes
libc = ctypes.CDLL("libc.so.6", use_errno=True)
buf = ctypes.create_string_buffer(512)
for p in ("/usr/bin/python3.12", "/usr/bin/apt", "/tmp", "/etc/passwd"):
    ctypes.set_errno(0)
    r = libc.stat(p.encode(), buf)
    print(f"{p:22} ret={r:<3} errno={ctypes.get_errno()}")
EOF
```

**判据**：出现 `ret=0` 但 `errno=2` 的行 → 就是历史上那个坑（dpkg 用 errno 判「文件不存在」，见 ledger §27），B 成立。

## T5 · 复刻 dpkg 的判断方式（在 /tmp 里造同形状的临时目录）

```bash
python3 - <<'EOF'
import ctypes, pathlib, shutil
d = pathlib.Path("/tmp/apt-dpkg-install-PROBE"); shutil.rmtree(d, ignore_errors=True); d.mkdir()
f = d / "00-probe.deb"; f.write_bytes(b"x" * 4096)
libc = ctypes.CDLL("libc.so.6", use_errno=True); buf = ctypes.create_string_buffer(512)
ctypes.set_errno(0); r = libc.stat(str(f).encode(), buf); e = ctypes.get_errno()
print("dir  stat ret/errno:", (lambda: (ctypes.set_errno(0), libc.stat(str(d).encode(), buf), ctypes.get_errno())[1:])())
print("file stat ret/errno:", r, e, "| pathlib.exists():", f.exists(), "| size:", f.stat().st_size)
EOF
```

**判据**：`pathlib.exists()` 为 True 而 `libc.stat` 给 `ret<0 或 errno=2` → 路径层不一致。

## T6 · 抓失败现场（最决定性）

```bash
command -v strace >/dev/null || sudo apt-get install -y strace
sudo strace -f -y -e trace=%file -s 200 -o /tmp/apt.strace apt-get install -y --reinstall libmagic1 2>&1 | tail -20
echo "----- 与临时目录相关的行 -----"
grep -n "apt-dpkg-install" /tmp/apt.strace | head -40
```

重点看三件事：
1. 目录是**谁建的**（`mkdirat` / `openat(O_DIRECTORY|O_CREAT)`），路径里的 fd 号是多少
2. 写 `.deb` 的 `openat` 落在哪个 fd 上
3. dpkg 之后 `newfstatat` 同一路径时返回什么（ENOENT？），**fd 是不是同一个**、有没有 `(deleted)` 标记

---

## 回报格式（请严格按这个结构，越简洁越好）

```
## 结论
A / B / 未定（一句话说明理由）

## 关键数据
- T1 dev:ino 三行是否一致：一致 / 不一致（贴三行）
- T2 dpkg -i 结果：rc=?，报错原文（若有）
- T3 TMPDIR=/var/tmp 结果：成功 / 失败（rc=?）
- T4 有无 ret=0 & errno=2：有 / 无（贴几行）
- T5 exists vs stat：一致 / 不一致
- T6 strace 关键行：贴 3~10 行（含 apt-dpkg-install 与 newfstatat）

## 其他异常
（顺手看到的任何可疑输出，一句一条；没有就写"无"）
```

**不要**在这台机器上尝试"修复"（不要删缓存、不要改 rootfs、不要重装包）——只取证。
