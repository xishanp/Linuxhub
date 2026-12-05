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

# firefox-bin 兼容壳：见 firefox-bin-shim 里的注释。任何入口（dock / xdg-open /
# 第三方应用 / Firefox 自己生成的 userapp-*.desktop）都必须经过它，否则拿不到
# 关沙箱那几个变量，内容进程会被 SIGSYS 打死，窗口开了但全死。
bin=/opt/firefox/firefox-bin
real=/opt/firefox/firefox-bin.real
if [ -f "$bin" ] && [ ! -f "$real" ]; then mv -f "$bin" "$real"; fi
if [ -f "$real" ]; then install -m 0755 "$stage/firefox-bin-shim" "$bin"; fi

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
install -m 0755 "$stage/doro-firefox" /usr/local/bin/doro-firefox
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
