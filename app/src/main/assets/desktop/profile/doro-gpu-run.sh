#!/bin/sh
# 会话统一接口之后，显示后端只有 Wayland 一个，GPU 环境由会话一次性写进整棵
# 进程树，见 etc/husk/gpu-env 与 gpu-env 的导出规则。应用直接继承即可，
# 不再自己探测渲染器，也不再按应用挑后端。
#
# 这里只剩一件事：GNOME Shell 的私有 LD_LIBRARY_PATH 不能漏给应用进程，
# 否则 LibreOffice 会从 multiarch 目录找 unorc 而启动失败。
unset LD_LIBRARY_PATH
export DORO_GPU_RUNTIME=1
# LibreOffice 的原生 GTK3 VCL 后端。libreoffice-gnome 只用 Recommends
# 拉 libreoffice-gtk3，离线安装不跟 Recommends；显式选定 GTK3，避免落到
# 需要 X11 display 的 gen 后端。其他程序不会读取这个变量。
export SAL_USE_VCLPLUGIN=gtk3
exec "$@"
