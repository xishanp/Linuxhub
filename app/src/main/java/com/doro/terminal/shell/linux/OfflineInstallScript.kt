package com.doro.terminal.shell.linux

/**
 * 离线包批装的 guest 侧脚本。
 *
 * 三层包（bootstrap / gnome / vendor）共用这一份，所以这里的每条行为都会被三种
 * 安装路径吃掉，改动要保守。
 *
 * 历史变化：
 *  1. 单个包 `--unpack` 失败不再立刻中止整轮：记进 `/tmp/doro-dpkg-failed`，
 *     继续装后面的，最后统一重试 + 审计。dpkg 的失败经常是批次顺序造成的，
 *     一失败就退出会让整轮白跑。
 *  2. 失败时只打印「哪些包失败了 + `dpkg -C` 的审计结论」，不再把几千行
 *     “Preparing to unpack …” 当错误信息丢给界面。
 *  3. 2026-12-02：修掉「初始化在 gnome-packages 处失败，界面一屏红字显示
 *     half configured」。真机上 `python3.12-minimal` 只解包、没配置，于是
 *     `python3-minimal`（pre-depends 它）和 `python3` 连续 unpack 失败，最后
 *     审计里剩下 tecla / ubuntu-mono / udisks2 / zenity / xdg-desktop-portal-*
 *     一堆「only half configured」，整轮 exit 1。原因是脚本只在最后跑一次
 *     `--configure -a`：动过一半的 rootfs（覆盖安装、上次中断）本来就带着未配置
 *     的包，靠最后那一次救不回来。现在变成：
 *       · 开工前先 `--configure -a`，把上一轮遗留的未配置包落盘；
 *       · 收尾按 `dpkg -C` 的结论逐个 `--configure <包>`，最多收敛 3 轮；
 *       · 审计输出按行打印，界面不再糊成一整行红字。
 */
object OfflineInstallScript {
    fun build(packageList: String): String =
        "set -e; " +
            "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
            "dpkg_opts='--force-confdef --force-confold'; " +
            "manifest=/var/cache/doro-offline/$packageList; " +
            "test -s \"\$manifest\"; " +
            "cd /var/cache/doro-offline/packages; " +
            "batch=/tmp/doro-dpkg-batch; failed=/tmp/doro-dpkg-failed; pending=/tmp/doro-dpkg-pending; " +
            ": > \"\$batch\"; : > \"\$failed\"; " +
            // 上一轮中断/覆盖安装留下的「已解包未配置」包必须先配置，否则下面
            // 任何 pre-depends 它们的包都会 --unpack 失败并堆成半配置状态。
            "dpkg \$dpkg_opts --configure -a || true; " +
            "install_one() { " +
            "printf 'HUSK_DPKG_BEGIN %s\\n' \"\$1\"; " +
            "if dpkg \$dpkg_opts --unpack \"\$1\"; then return 0; fi; " +
            "printf 'HUSK_DPKG_CONFIG_RETRY %s\\n' \"\$1\"; " +
            "dpkg \$dpkg_opts --configure -a || true; " +
            "if dpkg \$dpkg_opts --unpack \"\$1\"; then return 0; fi; " +
            "printf '%s\\n' \"\$1\" >> \"\$failed\"; " +
            "return 0; }; " +
            "install_batch() { " +
            "while IFS= read -r package; do install_one \"\$package\"; done < \"\$1\"; }; " +
            "while IFS= read -r package || [ -n \"\$package\" ]; do " +
            "if [ -z \"\$package\" ]; then " +
            "if [ -s \"\$batch\" ]; then install_batch \"\$batch\"; : > \"\$batch\"; fi; " +
            "else printf '%s\\n' \"\$package\" >> \"\$batch\"; fi; " +
            "done < \"\$manifest\"; " +
            "if [ -s \"\$batch\" ]; then install_batch \"\$batch\"; fi; " +
            // 失败过一轮的包在这里统一再试一次：此时前面的包都已 unpack 完，
            // 之前被依赖顺序挡住的包通常这一轮就过去了。
            "if [ -s \"\$failed\" ]; then " +
            "printf 'HUSK_DPKG_RETRY_PASS\\n'; " +
            "cp \"\$failed\" \"\$failed.1\"; : > \"\$failed\"; " +
            "install_batch \"\$failed.1\"; fi; " +
            // 收敛循环：dpkg -C 报出来的半配置包逐个 --configure，最多 3 轮。
            // 单个包配置失败常常是「它的依赖这轮才刚配置好」，多跑一轮就好了。
            "doro_audit=''; round=1; " +
            "while [ \"\$round\" -le 3 ]; do " +
            "dpkg \$dpkg_opts --configure -a || true; " +
            "doro_audit=\$(dpkg -C 2>&1 || true); " +
            "[ -z \"\$doro_audit\" ] && break; " +
            "printf '%s\\n' \"\$doro_audit\" | sed -n 's/^ *\\([a-z0-9][a-z0-9+.-]*\\)[: ].*/\\1/p' | sort -u > \"\$pending\"; " +
            "[ -s \"\$pending\" ] || break; " +
            "while IFS= read -r package; do dpkg \$dpkg_opts --configure \"\$package\" || true; done < \"\$pending\"; " +
            "round=\$((round + 1)); " +
            "done; " +
            "doro_dpkg_audit=\$(dpkg -C 2>&1 || true); " +
            "doro_failed=\$(grep -c . \"\$failed\" || true); " +
            "if [ \"\${doro_failed:-0}\" != \"0\" ] || [ -n \"\$doro_dpkg_audit\" ]; then " +
            "printf 'HUSK_DPKG_FAILED %s\\n' \"\${doro_failed:-0}\"; " +
            "sed 's/^/HUSK_DPKG_FAILED_PACKAGE /' \"\$failed\"; " +
            "[ -n \"\$doro_dpkg_audit\" ] && printf '%s\\n' \"\$doro_dpkg_audit\" | sed 's/^/HUSK_DPKG_AUDIT_LINE /'; " +
            "exit 1; fi; " +
            "printf 'HUSK_DPKG_OK\\n'"
}
