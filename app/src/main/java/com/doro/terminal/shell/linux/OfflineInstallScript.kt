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
 *  3. 2026-12-02：真正把「顺序」问题解决掉。
 *     · 之前用 `dpkg --unpack` 逐个解包，dpkg 会在解包阶段就校验 Pre-Depends，
 *       而离线清单是按包名排序的（`python3-minimal` 排在 `python3.12-minimal`
 *       之后但还没被 configure），于是 predep 不满足 → 整个依赖链塌掉，
 *       最后停在 tecla / bluez / colord / aptdaemon 一堆「half configured」。
 *     · 现在解包阶段统一加 `--force-depends`：只负责把文件铺进去，不在这里
 *       校验依赖；依赖顺序交给收尾的 `dpkg --configure -a`，dpkg 自己会按
 *       依赖拓扑排序配置，这才是正确的先后。
 *     · 收尾按 `dpkg -C` 的结论逐个 `--configure <包>`，最多收敛 3 轮。
 *     · 每个失败包的 dpkg 原始报错写进 `/tmp/doro-dpkg-errors`，失败时按行
 *       输出（`HUSK_DPKG_ERROR_LINE`），界面能看到「为什么没装上」。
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
            // 上一轮中断/覆盖安装留下的「已解包未配置」包先配置掉，否则它们会
            // 一直挡着依赖它们的包。
            "dpkg \$dpkg_opts --configure -a || true; " +
            "install_one() { " +
            "printf 'HUSK_DPKG_BEGIN %s\\n' \"\$1\"; " +
            // 只铺文件，不管依赖顺序：离线清单是按包名排的，在 unpack 阶段校验
            // Pre-Depends 必然误伤；顺序交给最后的 --configure -a。
            "dpkg \$dpkg_opts --force-depends --unpack \"\$1\" && return 0; " +
            "printf 'HUSK_DPKG_CONFIG_RETRY %s\\n' \"\$1\"; " +
            "dpkg \$dpkg_opts --configure -a || true; " +
            "if doro_err=\$(dpkg \$dpkg_opts --force-depends --unpack \"\$1\" 2>&1); then return 0; fi; " +
            "printf 'HUSK_DPKG_PACKAGE %s\\n' \"\$1\" >> \"\$errors\"; " +
            "printf '%s\\n' \"\$doro_err\" >> \"\$errors\"; " +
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
            // 收敛循环：按 dpkg 自己的审计结论挑出还没配置的包逐个配置，
            // 最多 3 轮（一个包的 postinst 常常要等它的依赖这轮才配好）。
            "doro_audit=''; round=1; doro_last=-1; " +
            "while [ \"\$round\" -le 6 ]; do " +
            "dpkg \$dpkg_opts --configure -a || true; " +
            "doro_audit=\$(dpkg -C 2>&1 || true); " +
            "[ -z \"\$doro_audit\" ] && break; " +
            "printf '%s\\n' \"\$doro_audit\" | sed -n 's/^ *\\([a-z0-9][a-z0-9+.-]*\\)[: ].*/\\1/p' | sort -u > \"\$pending\"; " +
            "[ -s \"\$pending\" ] || break; " +
            // 收敛期间界面必须能看出在动，否则「729 个跑完了到底还在干什么」——
            // 每个待配置包都打一条，进度页会显示「正在完成配置 xxx」。
            "doro_now=\$(grep -c . \"\$pending\" || true); " +
            "[ \"\$doro_now\" = \"\$doro_last\" ] && break; doro_last=\"\$doro_now\"; " +
            "while IFS= read -r package; do " +
            "printf 'HUSK_DPKG_CONFIGURE %s\\n' \"\$package\"; " +
            "if doro_err=\$(dpkg \$dpkg_opts --configure \"\$package\" 2>&1); then :; else " +
            "printf 'HUSK_DPKG_PACKAGE %s\\n' \"\$package\" >> \"\$errors\"; " +
            "printf '%s\\n' \"\$doro_err\" >> \"\$errors\"; fi; " +
            "done < \"\$pending\"; " +
            "round=\$((round + 1)); " +
            "done; " +
            "doro_dpkg_audit=\$(dpkg -C 2>&1 || true); " +
            "doro_failed=\$(grep -c . \"\$failed\" || true); " +
            "if [ \"\${doro_failed:-0}\" != \"0\" ] || [ -n \"\$doro_dpkg_audit\" ]; then " +
            "printf 'HUSK_DPKG_FAILED %s\\n' \"\${doro_failed:-0}\"; " +
            "sed 's/^/HUSK_DPKG_FAILED_PACKAGE /' \"\$failed\"; " +
            "if [ -s \"\$errors\" ]; then " +
            "printf 'HUSK_DPKG_ERRORS %s\\n' \"\$(grep -c . \"\$errors\" || true)\"; " +
            // 第一个失败才是根因，其余多是它的下游；头尾各给一段。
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
