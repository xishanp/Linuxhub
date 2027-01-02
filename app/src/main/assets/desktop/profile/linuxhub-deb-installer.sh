#!/bin/sh
set -u

locale=${LC_ALL:-${LC_MESSAGES:-${LANG:-}}}
case "$locale" in
  ru*) lang=ru ;;
  zh*) lang=zh ;;
  '') lang=zh ;;
  *) lang=en ;;
esac

msg() {
  key=$1
  shift
  case "$lang:$key" in
    zh:pause) printf '按回车关闭...' ;;
    en:pause) printf 'Press Enter to close...' ;;
    ru:pause) printf 'Нажмите Enter, чтобы закрыть...' ;;
    zh:no_package) printf '没有选择 .deb 软件包。' ;;
    en:no_package) printf 'No .deb package selected.' ;;
    ru:no_package) printf 'Пакет .deb не выбран.' ;;
    zh:package_not_found) printf '找不到软件包：%s' "$@" ;;
    en:package_not_found) printf 'Package not found: %s' "$@" ;;
    ru:package_not_found) printf 'Пакет не найден: %s' "$@" ;;
    zh:only_deb) printf '只能安装 .deb 软件包：%s' "$@" ;;
    en:only_deb) printf 'Only .deb packages can be installed: %s' "$@" ;;
    ru:only_deb) printf 'Можно устанавливать только пакеты .deb: %s' "$@" ;;
    zh:title) printf 'LinuxHub 软件包安装器' ;;
    en:title) printf 'LinuxHub Package Installer' ;;
    ru:title) printf 'Установщик пакетов LinuxHub' ;;
    zh:package_line) printf '软件包：%s' "$@" ;;
    en:package_line) printf 'Package: %s' "$@" ;;
    ru:package_line) printf 'Пакет: %s' "$@" ;;
    zh:unknown_package) printf '未知软件包' ;;
    en:unknown_package) printf 'Unknown package' ;;
    ru:unknown_package) printf 'Неизвестный пакет' ;;
    zh:version_line) printf '版本：%s' "$@" ;;
    en:version_line) printf 'Version: %s' "$@" ;;
    ru:version_line) printf 'Версия: %s' "$@" ;;
    zh:arch_line) printf '架构：%s' "$@" ;;
    en:arch_line) printf 'Architecture: %s' "$@" ;;
    ru:arch_line) printf 'Архитектура: %s' "$@" ;;
    zh:file_line) printf '文件：%s' "$@" ;;
    en:file_line) printf 'File: %s' "$@" ;;
    ru:file_line) printf 'Файл: %s' "$@" ;;
    zh:wrong_arch) printf '这个软件包是 %s 架构，当前系统只能安装 arm64 或 all。' "$@" ;;
    en:wrong_arch) printf 'This package is for %s; this system can only install arm64 or all.' "$@" ;;
    ru:wrong_arch) printf 'Пакет собран для архитектуры %s; система может устанавливать только arm64 или all.' "$@" ;;
    zh:no_apt) printf '系统缺少 apt-get，无法安装软件包。' ;;
    en:no_apt) printf 'apt-get is missing; cannot install the package.' ;;
    ru:no_apt) printf 'В системе отсутствует apt-get, установка пакета невозможна.' ;;
    zh:checking_sudo) printf '正在验证管理员权限...' ;;
    en:checking_sudo) printf 'Checking administrator privileges...' ;;
    ru:checking_sudo) printf 'Проверка прав администратора...' ;;
    zh:sudo_failed) printf '管理员验证失败，安装已取消。' ;;
    en:sudo_failed) printf 'Administrator authentication failed; installation cancelled.' ;;
    ru:sudo_failed) printf 'Не удалось подтвердить права администратора; установка отменена.' ;;
    zh:installing) printf '正在安装，请勿关闭窗口...' ;;
    en:installing) printf 'Installing, do not close this window...' ;;
    ru:installing) printf 'Установка, не закрывайте это окно...' ;;
    zh:done) printf '安装完成。' ;;
    en:done) printf 'Installation complete.' ;;
    ru:done) printf 'Установка завершена.' ;;
    zh:failed) printf '安装失败，退出码：%s\n请查看上方 apt 输出。' "$@" ;;
    en:failed) printf 'Installation failed, exit code: %s\nSee the apt output above.' "$@" ;;
    ru:failed) printf 'Установка не удалась, код возврата: %s\nСм. вывод apt выше.' "$@" ;;
    *) printf '%s' "$key" ;;
  esac
}

pause_before_close() {
  if [ -t 0 ]; then
    printf '\n%s' "$(msg pause)"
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
  fail "$(msg no_package)" 2
fi
if [ ! -f "$package" ]; then
  fail "$(msg package_not_found "$package")" 2
fi

case "$(printf '%s' "$package" | tr '[:upper:]' '[:lower:]')" in
  *.deb) ;;
  *) fail "$(msg only_deb "$package")" 2 ;;
esac

package=$(readlink -f "$package" 2>/dev/null || printf '%s' "$package")
package_name=$(dpkg-deb -f "$package" Package 2>/dev/null || true)
package_version=$(dpkg-deb -f "$package" Version 2>/dev/null || true)
package_arch=$(dpkg-deb -f "$package" Architecture 2>/dev/null || true)

printf '%s\n' "$(msg title)"
printf '%s\n' "$(msg package_line "${package_name:-$(msg unknown_package)}")"
[ -n "$package_version" ] && printf '%s\n' "$(msg version_line "$package_version")"
[ -n "$package_arch" ] && printf '%s\n' "$(msg arch_line "$package_arch")"
printf '%s\n\n' "$(msg file_line "$package")"

if [ -n "$package_arch" ] && [ "$package_arch" != arm64 ] && [ "$package_arch" != all ]; then
  fail "$(msg wrong_arch "$package_arch")" 1
fi
if ! command -v apt-get >/dev/null 2>&1; then
  fail "$(msg no_apt)" 1
fi

printf '%s\n' "$(msg checking_sudo)"
if ! sudo -v; then
  fail "$(msg sudo_failed)" 1
fi

user_home=$(getent passwd "$(id -u)" 2>/dev/null | cut -d: -f6)
[ -n "$user_home" ] || user_home=$HOME

printf '\n%s\n\n' "$(msg installing)"
sudo apt-get install -y "$package"
rc=$?

printf '\n'
if [ "$rc" -eq 0 ]; then
  # 这里**不再**改写任何 .desktop 的 Exec。
  # 以前装完会跑一个"启动器刷新"脚本，把每个条目的 Exec 换成产品自己的包装命令，
  # 微信还有一段特判，把 deb 自带的命令整个丢掉。桌面只剩 Wayland 一个后端、
  # GPU 环境由会话整棵进程树继承之后，那层包装是空转，副作用却是
  # 「同一个 deb，一键安装器装完跑不起来、apt 装完能跑」。装包就只是装包。
  printf '%s\n' "$(msg done)"
else
  printf '%s\n' "$(msg failed "$rc")"
fi
pause_before_close
exit "$rc"
