#!/bin/sh
# 文档与产物的一致性检查（不需要 Android SDK，不构建 APK）。
#
# 这件事被外部审计戳过两次：README 写 loader A、包里装 loader B；中文改了英文没改；
# PENDING 说没做、代码早做了。手工维护两套版本号必然漂移，所以把它变成断言：
#   * 版本号 / 版本名只有一个源：app/build.gradle.kts
#   * loader / libc 的 sha256 只有一个源：APK 资产文件本身
#   * 文档里出现的那几个值必须与源一致，不一致就失败，而不是"下次注意"
set -u
cd "$(dirname "$0")/../.." || exit 1

FAIL=0
ok()  { printf '  PASS  %s\n' "$1"; }
bad() { printf '  FAIL  %s\n' "$1"; FAIL=1; }

sha_of() {
    if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1
    else shasum -a 256 "$1" | cut -d' ' -f1; fi
}

GRADLE=app/build.gradle.kts
VC=$(sed -n 's/^ *versionCode = \([0-9][0-9]*\).*/\1/p' "$GRADLE" | head -1)
VN=$(sed -n 's/^ *versionName = "\([^"]*\)".*/\1/p' "$GRADLE" | head -1)
AID=$(sed -n 's/^ *applicationId = "\([^"]*\)".*/\1/p' "$GRADLE" | head -1)
TAG=$(printf '%s' "$VN" | tr 'A-Z' 'a-z')

LOADER_F=app/src/main/assets/husk/arm64-v8a/libld.so
LIBC_F=app/src/main/assets/husk/arm64-v8a/libc.so.6
LOADER=$(sha_of "$LOADER_F")
LIBC=$(sha_of "$LIBC_F")
LOADER12=$(printf '%s' "$LOADER" | cut -c1-12)
LIBC12=$(printf '%s' "$LIBC" | cut -c1-12)

printf '== 源 ==\n'
printf '  applicationId=%s versionCode=%s versionName=%s tag=%s\n' "$AID" "$VC" "$VN" "$TAG"
printf '  loader=%s\n  libc=%s\n' "$LOADER" "$LIBC"

[ -n "$VC" ] && [ -n "$VN" ] && ok "build.gradle.kts 能读出版本" || bad "build.gradle.kts 读不出版本"

# 1) 英文 README 不许落后：版本名、版本号、分发链接、loader 全值
printf '== README_EN.md ==\n'
grep -q "$VN" README_EN.md && ok "版本名 $VN" || bad "README_EN 缺版本名 $VN"
grep -q "versionCode \`$VC\`" README_EN.md && ok "versionCode $VC" || bad "README_EN 缺 versionCode $VC"
grep -q "releases/tag/$TAG" README_EN.md && ok "分发链接 tag/$TAG" || bad "README_EN 分发链接不是 tag/$TAG"
grep -q "$LOADER" README_EN.md && ok "loader sha 全值" || bad "README_EN 的 loader sha 与 $LOADER_F 不一致"
grep -q "$LIBC12" README_EN.md && ok "libc sha 前 12 位" || bad "README_EN 缺 libc $LIBC12"

# 2) 中文 README 同样四项
printf '== README.md ==\n'
grep -q "$VN" README.md && ok "版本名 $VN" || bad "README 缺版本名 $VN"
grep -q "versionCode \`$VC\`" README.md && ok "versionCode $VC" || bad "README 缺 versionCode $VC"
grep -q "releases/tag/$TAG" README.md && ok "分发链接 tag/$TAG" || bad "README 分发链接不是 tag/$TAG"
grep -q "$LOADER" README.md && ok "loader sha 全值" || bad "README 的 loader sha 与 $LOADER_F 不一致"
grep -q "$LIBC12" README.md && ok "libc sha 前 12 位" || bad "README 缺 libc $LIBC12"

# 3) 智能体简报：短哈希 + 版本号
printf '== AGENT_BRIEF.md ==\n'
grep -q "versionCode = $VC" AGENT_BRIEF.md && ok "versionCode = $VC" || bad "AGENT_BRIEF 版本号不是 $VC"
grep -q "$VN" AGENT_BRIEF.md && ok "版本名 $VN" || bad "AGENT_BRIEF 缺版本名 $VN"
grep -q "$LOADER12" AGENT_BRIEF.md && ok "loader 前 12 位 $LOADER12" || bad "AGENT_BRIEF 的 loader 短哈希不是 $LOADER12"

# 4) CHANGELOG 顶节必须是最新版本，且写了这次换的 loader
printf '== CHANGELOG.md ==\n'
head -40 CHANGELOG.md | grep -q "$VN" && ok "顶节是 $VN" || bad "CHANGELOG 顶节不是 $VN"
grep -q "$VN" CHANGELOG.md && grep -q "$LOADER12" CHANGELOG.md && ok "写了 loader $LOADER12" \
    || bad "CHANGELOG 没写本次 loader 短哈希 $LOADER12"

# 5) 现役文档里不许留下旧版本 / 旧运行时 / 旧 loader（漏改变更的典型形态）
printf '== 残留检查 ==\n'
STALE_RE='Myth-Hera|myth-hera|versionCode[ `=]+204|versionCode-204|Husk 0\.0\.4[0-5]|husk-runtime-0\.0\.4[0-5]|0\.0\.43|784dcdd81cfb|5818d8c1|32152529|releases/(tag|download)/myth-hera|LinuxHub-(Myth-Hera|Poseidon)\.apk|claude-code-linux-arm64|Claude Code CLI'
STALE_FILES='README.md README_EN.md AGENTS.md AGENT_BRIEF.md MEMORY.md SECURITY.md AI_INDEX.md llms.txt OFFLINE_ASSETS.md ARCHITECTURE.md CONTRIBUTING.md docs/ai/FAQ.md docs/ai/PROJECT_PROFILE.md docs/ai/TECHNICAL_GLOSSARY.md docs/release-naming.md'
if grep -nE "$STALE_RE" $STALE_FILES 2>/dev/null | head -5 | grep -q .; then
    bad "现役文档仍有旧版本 / 旧运行时 / 旧资产声明"
    grep -nE "$STALE_RE" $STALE_FILES 2>/dev/null | head -8 | sed 's/^/        /'
else
    ok "现役文档无旧版本 / 旧运行时 / 旧资产声明"
fi

# 6) 实际随包的是 CodeBuddy，不是已经不存在的 Claude Code 下载包
printf '== 离线编码代理资产 ==\n'
grep -q 'codebuddy/codebuddy-npm-2\.191\.3\.tgz' OFFLINE_ASSETS.md     && ok "OFFLINE_ASSETS 声明实际 CodeBuddy 包"     || bad "OFFLINE_ASSETS 缺 CodeBuddy 实际资产"
grep -q 'Claude Code CLI' README.md README_EN.md AGENT_BRIEF.md docs/ai/FAQ.md 2>/dev/null     && bad "README / AGENT_BRIEF / FAQ 仍声称初始化 Claude Code CLI"     || ok "初始化文档统一为 CodeBuddy Code CLI"

printf '\n'
if [ "$FAIL" -eq 0 ]; then echo "docs consistency: PASS"; else echo "docs consistency: FAIL"; fi
exit "$FAIL"
