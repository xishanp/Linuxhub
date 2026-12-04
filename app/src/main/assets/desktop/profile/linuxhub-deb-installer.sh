#!/bin/sh
set -u

pause_before_close() {
  if [ -t 0 ]; then
    printf '\n按回车关闭...'
    read -r _
  fi
}

fail() {
  printf '\n%s\n' "$1"
  pause_before_close
  exit "${2:-1}"
}

package=${1:-}
case "$package" in
  file://*) package=${package#file://} ;;
esac

if [ -z "$package" ]; then
  fail '没有选择 .deb 软件包。' 2
fi
if [ ! -f "$package" ]; then
  fail "找不到软件包：$package" 2
fi

case "$(printf '%s' "$package" | tr '[:upper:]' '[:lower:]')" in
  *.deb) ;;
  *) fail "只能安装 .deb 软件包：$package" 2 ;;
esac

package=$(readlink -f "$package" 2>/dev/null || printf '%s' "$package")
package_name=$(dpkg-deb -f "$package" Package 2>/dev/null || true)
package_version=$(dpkg-deb -f "$package" Version 2>/dev/null || true)
package_arch=$(dpkg-deb -f "$package" Architecture 2>/dev/null || true)

printf 'LinuxHub 软件包安装器\n'
printf '软件包：%s\n' "${package_name:-未知软件包}"
[ -n "$package_version" ] && printf '版本：%s\n' "$package_version"
[ -n "$package_arch" ] && printf '架构：%s\n' "$package_arch"
printf '文件：%s\n\n' "$package"

if [ -n "$package_arch" ] && [ "$package_arch" != arm64 ] && [ "$package_arch" != all ]; then
  fail "这个软件包是 $package_arch 架构，当前系统只能安装 arm64 或 all。" 1
fi
if ! command -v apt-get >/dev/null 2>&1; then
  fail '系统缺少 apt-get，无法安装软件包。' 1
fi

printf '正在验证管理员权限...\n'
if ! sudo -v; then
  fail '管理员验证失败，安装已取消。' 1
fi

user_home=$(getent passwd "$(id -u)" 2>/dev/null | cut -d: -f6)
[ -n "$user_home" ] || user_home=$HOME

printf '\n正在安装，请勿关闭窗口...\n\n'
sudo apt-get install -y "$package"
rc=$?

printf '\n'
if [ "$rc" -eq 0 ]; then
  # 这里**不再**改写任何 .desktop 的 Exec。
  # 以前装完会跑一个"启动器刷新"脚本，把每个条目的 Exec 换成产品自己的包装命令，
  # 微信还有一段特判，把 deb 自带的命令整个丢掉。桌面只剩 Wayland 一个后端、
  # GPU 环境由会话整棵进程树继承之后，那层包装是空转，副作用却是
  # 「同一个 deb，一键安装器装完跑不起来、apt 装完能跑」。装包就只是装包。
  printf '安装完成。\n'
else
  printf '安装失败，退出码：%s\n请查看上方 apt 输出。\n' "$rc"
fi
pause_before_close
exit "$rc"
