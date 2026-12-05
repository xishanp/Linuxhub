#!/bin/sh
# Firefox 在容器内的安装步骤。由 LinuxContainerManager 复制到 /tmp/doro-firefox 后执行。
# 需要 GNU tar + xz：宿主侧的 toybox tar 不支持 .tar.xz。
set -eu

archive=/tmp/doro-firefox/firefox.tar.xz
stage=/tmp/doro-firefox

test -f "$archive"
test -x /bin/sh

# 子进程（tar 派生的压缩器）不继承宿主给的 PATH，`xz` 会因为 execvp 找不到而报
# "tar (child): xz: Cannot exec: No such file or directory"。这里两件事一起做：
# 1) 显式给一份完整 PATH；2) 用绝对路径交给 tar，彻底不依赖 PATH。
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
XZ=/usr/bin/xz
TAR=/usr/bin/tar
[ -x "$XZ" ] || XZ=/bin/xz
[ -x "$TAR" ] || TAR=/bin/tar
[ -x "$XZ" ] || { printf '缺少 xz：%s\n' "$XZ" >&2; exit 3; }
[ -x "$TAR" ] || { printf '缺少 tar：%s\n' "$TAR" >&2; exit 3; }
mkdir -p /opt
rm -rf /opt/firefox
"$TAR" --use-compress-program="$XZ -d" -xf "$archive" -C /opt
test -x /opt/firefox/firefox || { printf 'Firefox 解包不完整\n' >&2; exit 1; }
chmod 0755 /opt/firefox

# 不再往 firefox-bin 上套 sh 壳。
#
# 关沙箱的变量（MOZ_DISABLE_*_SANDBOX）和统一 profile 现在由**加载器**在 execve
# 里统一补：见 husk/runtime/crates/path-shim/src/{gpuenv,execpolicy}.rs。壳能做到的
# 只是"某个入口经过它"，而 Firefox 自己生成的 userapp-*.desktop 会直指二进制；
# 加载器是唯一必然经过的一层，所以规则放在那里，入口不存在绕过的可能。
#
# 这里只做一件事：如果容器里还留着旧壳（`firefox-bin` 是 sh 文本、真 ELF 被改名
# 成 `firefox-bin.real`），把它恢复回来。幂等。
bin=/opt/firefox/firefox-bin
real=/opt/firefox/firefox-bin.real
if [ -f "$real" ] && [ -f "$bin" ] && [ "$(head -c 2 "$bin" 2>/dev/null)" = "#!" ]; then
    rm -f "$bin"
fi
if [ -f "$real" ] && [ ! -f "$bin" ]; then mv -f "$real" "$bin"; fi
chmod 0755 "$bin"

for size in 16 32 48 64 128; do
    dest="/usr/share/icons/hicolor/${size}x${size}/apps"
    mkdir -p "$dest"
    src="/opt/firefox/browser/chrome/icons/default/default${size}.png"
    if [ -f "$src" ]; then cp -f "$src" "$dest/firefox.png"; fi
done

# Firefox 的媒体解码库。（libmozavcodec/libmozavutil 依赖 libgkcodecs，三个都在
# /opt/firefox，彼此按裸名互相查找。）husk 的加载器只按 LD_LIBRARY_PATH/NR_LIBRARY_PATH
# 搜索，不会替 Firefox 解 $ORIGIN，所以必须在标准库目录里各放一条链接，
# 否则 PDMFactory 拿不到任何解码器，网页里所有视频都会报「格式不支持」。
for lib in libgkcodecs.so libmozavcodec.so libmozavutil.so; do
    if [ -e "/opt/firefox/$lib" ]; then
        ln -sfn "/opt/firefox/$lib" "/usr/lib/aarch64-linux-gnu/$lib"
    fi
done

install -d -m 0755 /usr/local/bin /usr/share/applications
# doro-firefox 已退役：桌面项直接指向 Mozilla 自带的启动器，环境与参数由加载器补。
rm -f /usr/local/bin/doro-firefox
install -m 0644 "$stage/firefox.desktop" /usr/share/applications/firefox.desktop

install -d -m 0755 /opt/firefox/doro-profile/chrome
if [ ! -s /opt/firefox/doro-profile/user.js ]; then
    install -m 0644 "$stage/user.js" /opt/firefox/doro-profile/user.js
fi
if [ ! -s /opt/firefox/doro-profile/chrome/userChrome.css ]; then
    install -m 0644 "$stage/userChrome.css" /opt/firefox/doro-profile/chrome/userChrome.css
fi

command -v update-desktop-database >/dev/null 2>&1 && \
    update-desktop-database -q /usr/share/applications || :
command -v gtk-update-icon-cache >/dev/null 2>&1 && \
    gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || :
exit 0
