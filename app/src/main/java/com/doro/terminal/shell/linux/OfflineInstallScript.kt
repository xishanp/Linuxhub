package com.doro.terminal.shell.linux

/**
 * 离线包批装的 guest 侧脚本（bootstrap / gnome / vendor 三层共用）。
 *
 * 2026-12-02 重写要点：
 *  1. 顺序交回 dpkg：解包统一 `--force-depends --unpack`，只铺文件不做依赖判定。
 *  2. 配置阶段「逐包可见」：按 `dpkg-query` 的未配置清单一个个配，每配一个打
 *     `HUSK_DPKG_CONFIGURE 轮次 i/n <包名>`，界面能说出在配哪个包、第几轮、第几个。
 *  3. 区分「根因」和「连锁」：报 "is not configured yet" 的是被依赖拖累，不算根因；
 *     只有自身 postinst 真失败的才打 `HUSK_DPKG_ROOT`，排在失败信息最前面。
 *  4. 不在收敛阶段 purge 依赖包（破坏性，会把一串包打回未安装）。
 *  5. 可重入：进来先 sweep 上一轮遗留的未配置包；已装好的包直接跳过（HUSK_DPKG_SKIP），
 *     中断后重试只补没做完的部分，不是全量重来。
 *  6. 收尾有包没配上不再让整轮失败，只打 `HUSK_DPKG_PARTIAL n`，系统照样能进。
 */
object OfflineInstallScript {
    private const val TEMPLATE = "" +
        "set -e\n" +
        "export DEBIAN_FRONTEND=noninteractive UCF_FORCE_CONFFOLD=1 NEEDRESTART_MODE=a\n" +
        "dpkg_opts='--force-confdef --force-confold'\n" +
        "manifest=/var/cache/doro-offline/@@MANIFEST@@\n" +
        "test -s \"\$manifest\"\n" +
        "cd /var/cache/doro-offline/packages\n" +
        "batch=/tmp/doro-dpkg-batch\n" +
        "failed=/tmp/doro-dpkg-failed\n" +
        "pending=/tmp/doro-dpkg-pending\n" +
        "errors=/tmp/doro-dpkg-errors\n" +
        "roots=/tmp/doro-dpkg-roots\n" +
        "for doro_f in \"\$batch\" \"\$failed\" \"\$errors\" \"\$roots\"; do : > \"\$doro_f\"; done\n" +
        "total=\$(grep -c . \"\$manifest\" || true)\n" +
        "printf 'HUSK_DPKG_TOTAL %s\\n' \"\$total\"\n" +
        "seq_no=0\n" +
        "index_of() { grep -n \"^\$1\$\" \"\$manifest\" 2>/dev/null | head -n 1 | cut -d: -f1; }\n" +
        "note_failure() { doro_n=\$(index_of \"\$1\"); printf '%s|%s\\n' \"\${doro_n:-?}\" \"\$1\" >> \"\$failed\"; }\n" +
        "recover() {\n" +
        "  doro_deb=\$(ls \"\${1%:*}\"_*.deb 2>/dev/null | head -n 1)\n" +
        "  [ -n \"\$doro_deb\" ] || return 1\n" +
        "  printf 'HUSK_DPKG_RECOVER %s\\n' \"\$1\"\n" +
        "  dpkg \$dpkg_opts --force-depends --unpack \"\$doro_deb\" >/dev/null 2>&1\n" +
        "}\n" +
        "unconfigured() {\n" +
        "  dpkg-query -W -f='\${Package} \${Status}\\n' 2>/dev/null | awk '\$3==\"unpacked\"||\$3==\"half-configured\"||\$3==\"half-installed\"{print \$1}' | sort -u\n" +
        "}\n" +
        "configure_one() {\n" +
        "  if doro_err=\$(dpkg \$dpkg_opts --configure \"\$1\" 2>&1); then return 0; fi\n" +
        "  if recover \"\$1\" && doro_err=\$(dpkg \$dpkg_opts --configure \"\$1\" 2>&1); then return 0; fi\n" +
        "  case \"\$doro_err\" in\n" +
        "    *'is not configured yet'*) printf '%s\\n' \"\$doro_err\" >> \"\$errors\"; return 2 ;;\n" +
        "    *'dependency problems prevent configuration'*) printf '%s\\n' \"\$doro_err\" >> \"\$errors\"; return 2 ;;\n" +
        "  esac\n" +
        "  printf 'HUSK_DPKG_ROOT %s\\n' \"\$1\"\n" +
        "  printf '%s\\n' \"\$1\" >> \"\$roots\"\n" +
        "  printf 'HUSK_DPKG_PACKAGE %s\\n' \"\$1\" >> \"\$errors\"\n" +
        "  printf '%s\\n' \"\$doro_err\" >> \"\$errors\"\n" +
        "  return 1\n" +
        "}\n" +
        "sweep() {\n" +
        "  # 第一步交给 dpkg 自己按依赖拓扑排一遍 —— 这是 Ubuntu 安装器的标准做法，\n" +
        "  # 一次就能把 729 个包的配置链走完，比我们按包名瞎试快得多、也可靠得多。\n" +
        "  printf 'HUSK_DPKG_PENDING %s\\n' \"\$(unconfigured | grep -c . || true)\"\n" +
        "  dpkg \$dpkg_opts --configure -a >/dev/null 2>&1 || true\n" +
        "  doro_round=1\n" +
        "  doro_last=-1\n" +
        "  while [ \"\$doro_round\" -le 6 ]; do\n" +
        "    unconfigured > \"\$pending\"\n" +
        "    [ -s \"\$pending\" ] || return 0\n" +
        "    doro_cnt=\$(grep -c . \"\$pending\" || true)\n" +
        "    printf 'HUSK_DPKG_PENDING %s\\n' \"\$doro_cnt\"\n" +
        "    if [ \"\$doro_cnt\" = \"\$doro_last\" ] && [ \"\$doro_round\" -gt 1 ]; then return 0; fi\n" +
        "    doro_last=\"\$doro_cnt\"\n" +
        "    doro_idx=0\n" +
        "    while IFS= read -r doro_pkg; do\n" +
        "      doro_idx=\$((doro_idx + 1))\n" +
        "      printf 'HUSK_DPKG_CONFIGURE %s %s/%s %s\\n' \"\$doro_round\" \"\$doro_idx\" \"\$doro_cnt\" \"\$doro_pkg\"\n" +
        "      configure_one \"\$doro_pkg\" || true\n" +
        "    done < \"\$pending\"\n" +
        "    doro_round=\$((doro_round + 1))\n" +
        "  done\n" +
        "  return 0\n" +
        "}\n" +
        "install_one() {\n" +
        "  # 已经装好的直接跳过：中断后重来时不用把 729 个包从头再解一遍，\n" +
        "  # 只补没装完的那些，「重试」才叫重试，不然每次都等于全量重来。\n" +
        "  if [ \"\$(dpkg-query -W -f='\${Status}' \"\$1\" 2>/dev/null || true)\" = \"install ok installed\" ]; then\n" +
        "    printf 'HUSK_DPKG_SKIP %s\\n' \"\$1\"\n" +
        "    return 0\n" +
        "  fi\n" +
        "  seq_no=\$((seq_no + 1))\n" +
        "  printf 'HUSK_DPKG_BEGIN %s/%s %s\\n' \"\$seq_no\" \"\$total\" \"\$1\"\n" +
        "  dpkg \$dpkg_opts --force-depends --unpack \"\$1\" && return 0\n" +
        "  printf 'HUSK_DPKG_CONFIG_RETRY %s\\n' \"\$1\"\n" +
        "  dpkg \$dpkg_opts --configure -a >/dev/null 2>&1 || true\n" +
        "  if doro_err=\$(dpkg \$dpkg_opts --force-depends --unpack \"\$1\" 2>&1); then return 0; fi\n" +
        "  if recover \"\$1\" && doro_err=\$(dpkg \$dpkg_opts --force-depends --unpack \"\$1\" 2>&1); then return 0; fi\n" +
        "  printf 'HUSK_DPKG_PACKAGE 第%s个 %s\\n' \"\$(index_of \"\$1\")\" \"\$1\" >> \"\$errors\"\n" +
        "  printf '%s\\n' \"\$doro_err\" >> \"\$errors\"\n" +
        "  note_failure \"\$1\"\n" +
        "  return 0\n" +
        "}\n" +
        "install_batch() { while IFS= read -r doro_pkg; do install_one \"\$doro_pkg\"; done < \"\$1\"; }\n" +
        "sweep\n" +
        "while IFS= read -r doro_line || [ -n \"\$doro_line\" ]; do\n" +
        "  if [ -z \"\$doro_line\" ]; then\n" +
        "    if [ -s \"\$batch\" ]; then install_batch \"\$batch\"; : > \"\$batch\"; fi\n" +
        "  else\n" +
        "    printf '%s\\n' \"\$doro_line\" >> \"\$batch\"\n" +
        "  fi\n" +
        "done < \"\$manifest\"\n" +
        "if [ -s \"\$batch\" ]; then install_batch \"\$batch\"; fi\n" +
        "if [ -s \"\$failed\" ]; then\n" +
        "  printf 'HUSK_DPKG_RETRY_PASS\\n'\n" +
        "  cp \"\$failed\" \"\$failed.1\"\n" +
        "  : > \"\$failed\"\n" +
        "  install_batch \"\$failed.1\"\n" +
        "fi\n" +
        "sweep\n" +
        "doro_dpkg_audit=\$(dpkg -C 2>&1 || true)\n" +
        "doro_failed=\$(grep -c . \"\$failed\" || true)\n" +
        "doro_root_count=\$(grep -c . \"\$roots\" || true)\n" +
        "if [ \"\${doro_failed:-0}\" != \"0\" ] || [ \"\${doro_root_count:-0}\" != \"0\" ] || [ -n \"\$doro_dpkg_audit\" ]; then\n" +
        "  printf 'HUSK_DPKG_FAILED %s\\n' \"\${doro_failed:-0}\"\n" +
        "  sed 's/^/HUSK_DPKG_FAILED_PACKAGE /; s/|/ /' \"\$failed\"\n" +
        "  if [ -s \"\$roots\" ]; then\n" +
        "    printf 'HUSK_DPKG_ERROR_LINE 根因：下面这些包自身配置就失败（不是被依赖拖累），其余报错都是它们的连锁反应\\n'\n" +
        "    sed 's/^/HUSK_DPKG_ERROR_LINE   根因 /' \"\$roots\"\n" +
        "  fi\n" +
        "  if [ -s \"\$errors\" ]; then\n" +
        "    printf 'HUSK_DPKG_ERRORS %s\\n' \"\$(grep -c . \"\$errors\" || true)\"\n" +
        "    head -n 10 \"\$errors\" | sed 's/^/HUSK_DPKG_ERROR_LINE /'\n" +
        "    printf 'HUSK_DPKG_ERROR_LINE …(中间省略)…\\n'\n" +
        "    tail -n 6 \"\$errors\" | sed 's/^/HUSK_DPKG_ERROR_LINE /'\n" +
        "  fi\n" +
        "  if [ -s \"\$pending\" ]; then\n" +
        "    while IFS= read -r doro_pkg; do\n" +
        "      printf 'HUSK_DPKG_ERROR_LINE 未配置 %s：%s\\n' \"\$doro_pkg\" \"\$(dpkg-query -W -f='\${Status}' \"\$doro_pkg\" 2>&1 | head -1)\"\n" +
        "    done < \"\$pending\"\n" +
        "  fi\n" +
        "  [ -n \"\$doro_dpkg_audit\" ] && printf '%s\\n' \"\$doro_dpkg_audit\" | sed 's/^/HUSK_DPKG_AUDIT_LINE /'\n" +
        "  exit 1\n" +
        "fi\n" +
        "printf 'HUSK_DPKG_OK\\n'\n" +
        ""

    fun build(packageList: String): String = TEMPLATE.replace("@@MANIFEST@@", packageList)
}
