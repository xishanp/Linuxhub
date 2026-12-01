package com.doro.terminal.shell.linux

/**
 * 离线包批装的 guest 侧脚本。
 *
 * 三层包（bootstrap / gnome / vendor）共用这一份，所以这里的每条行为都会被三种
 * 安装路径吃掉，改动要保守。
 *
 * 2026-12-01 起的两处变化：
 *  1. 单个包 `--unpack` 失败不再立刻中止整轮：记进 `/tmp/doro-dpkg-failed`，
 *     继续装后面的，最后统一重试 + 审计。dpkg 的失败经常是批次顺序造成的，
 *     一失败就退出会让整轮白跑。
 *  2. 失败时只打印「哪些包失败了 + `dpkg -C` 的审计结论」，不再把几千行
 *     “Preparing to unpack …” 当错误信息丢给界面。
 */
object OfflineInstallScript {
    fun build(packageList: String): String =
        "set -e; " +
            "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a; " +
            "dpkg_opts='--force-confdef --force-confold'; " +
            "manifest=/var/cache/doro-offline/$packageList; " +
            "test -s \"\$manifest\"; " +
            "cd /var/cache/doro-offline/packages; " +
            "batch=/tmp/doro-dpkg-batch; failed=/tmp/doro-dpkg-failed; " +
            ": > \"\$batch\"; : > \"\$failed\"; " +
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
            "dpkg \$dpkg_opts --configure -a || true; " +
            "doro_dpkg_audit=\$(dpkg -C 2>&1 || true); " +
            "doro_failed=\$(grep -c . \"\$failed\" || true); " +
            "if [ \"\${doro_failed:-0}\" != \"0\" ] || [ -n \"\$doro_dpkg_audit\" ]; then " +
            "printf 'HUSK_DPKG_FAILED %s\\n' \"\${doro_failed:-0}\"; " +
            "sed 's/^/HUSK_DPKG_FAILED_PACKAGE /' \"\$failed\"; " +
            "[ -n \"\$doro_dpkg_audit\" ] && printf 'HUSK_DPKG_AUDIT %s\\n' \"\$doro_dpkg_audit\"; " +
            "exit 1; fi; " +
            "printf 'HUSK_DPKG_OK\\n'"
}
