#!/usr/bin/env bash
# 真机部署 =「覆盖安装 + 键盘(无障碍)一次授权」。
#
# 为什么要有这个脚本：无障碍服务绑定和 WRITE_SECURE_SETTINGS 授权都不是 APK 数据，
# 而是系统状态。系统会在**包被卸载**时把该包从 enabled_accessibility_services 里剔掉，
# pm grant 也跟着丢——所以「全新初始化」那种卸载重装每来一次都得重做。
# 正常升级（install -r）不会丢；跑一次本脚本就永久生效（重启也在）。
#
# 用法：scripts/init-device.sh [apk路径]
set -euo pipefail

PKG="com.linuxhub.myth"
SVC="${PKG}/com.doro.terminal.shell.wd.KeyInterceptor"
APK="${1:-app/build/outputs/apk/release/app-release.apk}"

command -v adb >/dev/null || { echo "找不到 adb" >&2; exit 1; }
[ -f "$APK" ] || { echo "找不到 APK: $APK" >&2; exit 1; }

echo "== 1/3 覆盖安装 $APK"
adb install -r "$APK"

echo "== 2/3 授权 WRITE_SECURE_SETTINGS（App 自己才能写无障碍开关）"
adb shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS || true

echo "== 3/3 幂等开启键盘拦截服务"
cur="$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')"
[ "$cur" = "null" ] && cur=""
case ":${cur}:" in
  *":${SVC}:"*) echo "   已在列表里，跳过" ;;
  *)
    if [ -z "$cur" ]; then next="$SVC"; else next="${cur}:${SVC}"; fi
    adb shell settings put secure enabled_accessibility_services "$next"
    echo "   已加入: $SVC"
    ;;
esac
adb shell settings put secure accessibility_enabled 1

# 关键：**强制重绑**。
# 覆盖安装后系统只会把条目留在 Enabled 列表里，但不一定真的去 bind 这个服务。
# 现象就是「设置里明明是开的，键盘就是不灵，得手动关一下再开」。
# 这里先摘掉我们的条目再放回去，逼系统重走一次绑定（李跳跳等其他服务不受影响）。
echo "== 强制重绑键盘拦截服务"
rest="$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')"
trimmed="$(printf '%s' "$rest" | sed -e 's#:com\.linuxhub\.myth/com\.doro\.terminal\.shell\.wd\.KeyInterceptor##' -e 's#^com\.linuxhub\.myth/com\.doro\.terminal\.shell\.wd\.KeyInterceptor$##')"
if [ -z "$trimmed" ]; then
  # 列表里只有我们一个：用 delete 才能真正清空（put "" 会被当成缺参数）
  adb shell settings delete secure enabled_accessibility_services
else
  adb shell settings put secure enabled_accessibility_services "$trimmed"
fi
sleep 1
adb shell settings put secure enabled_accessibility_services "$rest"
sleep 2

echo "== 结果"
adb shell settings get secure enabled_accessibility_services
adb shell dumpsys accessibility | grep -E "Service\[label=Husk 键盘拦截" | head -2 || true
echo "   绑定日志（应出现 service connected / 键过滤已开启）："
adb logcat -d | grep -E "KeyInterceptor: (service connected|键过滤已开启)" | tail -2 || true
