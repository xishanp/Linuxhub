package com.doro.terminal.shell.linux

/**
 * 离线包批装的 guest 侧脚本。
 *
 * 三层包（bootstrap / gnome / vendor）共用这一份，所以这里的每条行为都会被三种
 * 安装路径吃掉，改动要保守。
 *
 * 历史变化：
 *  1. 单个包失败不再立刻中止整轮：记进 `/tmp/doro-dpkg-failed`，继续装后面的，
 *     最后统一重试 + 审计。
 *  2. 失败时只打印「哪些包没装上 + `dpkg -C` 的审计结论」，不再把几千行
 *     “Preparing to unpack …” 当错误信息丢给界面。
 *  3. 2026-12-02：把「顺序」交回 dpkg。解包统一 `--force-depends --unpack`
 *     （只铺文件、不判 Pre-Depends），依赖顺序由收尾的 `dpkg --configure -a`
 *     按拓扑排序配置；收尾再按 `dpkg -C` 逐包收敛。
 *  4. 2026-12-02：收敛阶段能救「半配置」的包。真机上出现过
 *     `adwaita-icon-theme depends on ubuntu-mono; however: Package ubuntu-mono
 *     is not configured yet` 这种链式卡死：某个包在上一轮中断里留下半配置状态，
 *     单靠 `--configure` 永远配不上，就把它的 .deb 重新铺一遍再配置。
 *     同时每轮打一条 `HUSK_DPKG_PENDING <n>`，界面能显示「还剩几个包」，
 *     进度条不会在 729/729 处一动不动。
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
            "pending=/tmp/doro-dpkg-pending; errors=/tmp/doro-dpkg-errors; " +
            ": > \"\$batch\"; : > \"\$failed\"; : > \"\$errors\"; " +
            // 全量计数：界面要能显示「第几个 / 共几个」，不是只有 729。
            "total=\$(grep -c . \"\$manifest\" || true); " +
            "printf 'HUSK_DPKG_TOTAL %s\\n' \"\$total\"; " +
            "seq_no=0; " +
            "index_of() { grep -n \"^\$1\\$\" \"\$manifest\" 2>/dev/null | head -n 1 | cut -d: -f1; }; " +
            "note_failure() { n=\$(index_of \"\$1\"); printf '%s|%s\\n' \"\${n:-?}\" \"\$1\" >> \"\$failed\"; }; " +
            "recover() { " +
            "doro_deb=\$(ls \"\${1%:*}\"_*.deb 2>/dev/null | head -n 1); " +
            "[ -n \"\$doro_deb\" ] || return 1; " +
            "printf 'HUSK_DPKG_RECOVER %s\\n' \"\$1\"; " +
            "dpkg \$dpkg_opts --force-depends --unpack \"\$doro_deb\" >/dev/null 2>&1; }; " +
            // 上一轮中断/覆盖安装留下的「已解包未配置」包先配置掉。
            "dpkg \$dpkg_opts --configure -a || true; " +
            "install_one() { " +
            "seq_no=\$((seq_no + 1)); " +
            "printf 'HUSK_DPKG_BEGIN %s/%s %s\\n' \"\$seq_no\" \"\$total\" \"\$1\"; " +
            "dpkg \$dpkg_opts --force-depends --unpack \"\$1\" && return 0; " +
            "printf 'HUSK_DPKG_CONFIG_RETRY %s\\n' \"\$1\"; " +
            "dpkg \$dpkg_opts --configure -a || true; " +
            "if doro_err=\$(dpkg \$dpkg_opts --force-depends --unpack \"\$1\" 2>&1); then return 0; fi; " +
            "if recover \"\$1\" && doro_err=\$(dpkg \$dpkg_opts --force-depends --unpack \"\$1\" 2>&1); then return 0; fi; " +
            "printf 'HUSK_DPKG_PACKAGE 第%s个 %s\\n' \"\$(index_of \"\$1\")\" \"\$1\" >> \"\$errors\"; " +
            "printf '%s\\n' \"\$doro_err\" >> \"\$errors\"; " +
            "note_failure \"\$1\"; " +
            "return 0; }; " +
            "install_batch() { " +
            "while IFS= read -r package; do install_one \"\$package\"; done < \"\$1\"; }; " +
            "while IFS= read -r package || [ -n \"\$package\" ]; do " +
            "if [ -z \"\$package\" ]; then " +
            "if [ -s \"\$batch\" ]; then install_batch \"\$batch\"; : > \"\$batch\"; fi; " +
            "else printf '%s\\n' \"\$package\" >> \"\$batch\"; fi; " +
            "done < \"\$manifest\"; " +
            "if [ -s \"\$batch\" ]; then install_batch \"\$batch\"; fi; " +
            "if [ -s \"\$failed\" ]; then " +
            "printf 'HUSK_DPKG_RETRY_PASS\\n'; " +
            "cp \"\$failed\" \"\$failed.1\"; : > \"\$failed\"; " +
            "install_batch \"\$failed.1\"; fi; " +
            // 收敛循环：dpkg -C 里剩下的包逐个处理，最多 6 轮、包数不再减少就停。
            "doro_audit=''; round=1; doro_last=-1; " +
            "while [ \"\$round\" -le 6 ]; do " +
            "dpkg \$dpkg_opts --configure -a || true; " +
            "doro_audit=\$(dpkg -C 2>&1 || true); " +
            "[ -z \"\$doro_audit\" ] && break; " +
            "printf '%s\\n' \"\$doro_audit\" | sed -n 's/^ *\\([a-z0-9][a-z0-9+.-]*\\)[: ].*/\\1/p' | sort -u > \"\$pending\"; " +
            "[ -s \"\$pending\" ] || break; " +
            "doro_now=\$(grep -c . \"\$pending\" || true); " +
            "printf 'HUSK_DPKG_PENDING %s\\n' \"\$doro_now\"; " +
            "[ \"\$doro_now\" = \"\$doro_last\" ] && break; doro_last=\"\$doro_now\"; " +
            "while IFS= read -r package; do " +
            "printf 'HUSK_DPKG_CONFIGURE 收尾 %s\\n' \"\$package\"; " +
            "if doro_err=\$(dpkg \$dpkg_opts --configure \"\$package\" 2>&1); then continue; fi; " +
            // 半配置状态救不回来时，把它的 deb 重新铺一遍再配置一次；
            // 还不行就先 purge 掉（--force-all，只针对这个包）再从 deb 装回来。
            "if recover \"\$package\"; then " +
            "if doro_err=\$(dpkg \$dpkg_opts --configure \"\$package\" 2>&1); then continue; fi; fi; " +
            "printf 'HUSK_DPKG_PURGE %s\\n' \"\$package\"; " +
            "dpkg --purge --force-all \"\$package\" >/dev/null 2>&1 || true; " +
            "if recover \"\$package\" && doro_err=\$(dpkg \$dpkg_opts --configure \"\$package\" 2>&1); then continue; fi; " +
            "printf 'HUSK_DPKG_PACKAGE %s\\n' \"\$package\" >> \"\$errors\"; " +
            "printf '%s\\n' \"\$doro_err\" >> \"\$errors\"; " +
            "done < \"\$pending\"; " +
            "round=\$((round + 1)); " +
            "done; " +
            "dpkg \$dpkg_opts --configure -a || true; " +
            "doro_dpkg_audit=\$(dpkg -C 2>&1 || true); " +
            "doro_failed=\$(grep -c . \"\$failed\" || true); " +
            "if [ \"\${doro_failed:-0}\" != \"0\" ] || [ -n \"\$doro_dpkg_audit\" ]; then " +
            "printf 'HUSK_DPKG_FAILED %s\\n' \"\${doro_failed:-0}\"; " +
            "sed 's/^/HUSK_DPKG_FAILED_PACKAGE /; s/|/ /' \"\$failed\"; " +
            "if [ -s \"\$errors\" ]; then " +
            "printf 'HUSK_DPKG_ERRORS %s\\n' \"\$(grep -c . \"\$errors\" || true)\"; " +
            "head -n 14 \"\$errors\" | sed 's/^/HUSK_DPKG_ERROR_LINE /'; " +
            "printf 'HUSK_DPKG_ERROR_LINE …(中间省略)…\\n'; " +
            "tail -n 8 \"\$errors\" | sed 's/^/HUSK_DPKG_ERROR_LINE /'; fi; " +
            "if [ -s \"\$pending\" ]; then " +
            "while IFS= read -r package; do " +
            "printf 'HUSK_DPKG_ERROR_LINE 未配置 %s：%s\\n' \"\$package\" " +
            "\"\$(dpkg-query -W -f='\${Status}' \"\$package\" 2>&1 | head -1)\"; " +
            "done < \"\$pending\"; fi; " +
            "[ -n \"\$doro_dpkg_audit\" ] && printf '%s\\n' \"\$doro_dpkg_audit\" | sed 's/^/HUSK_DPKG_AUDIT_LINE /'; " +
            "exit 1; fi; " +
            "printf 'HUSK_DPKG_OK\\n'"
}
