# 来源与校验（WD 协议组件）

本目录是 `husk-wd` 仓库 `src/wdproto/`（上游 SuperTurtleDev/wdproto，分支 legacy，commit c1f3916）的**原样副本**，
唯一用途是应用编译期把它编进 `libhusk_wd.so`。不要在这里改协议/daemon 源码：
改动先进 `husk-wd` 仓库，再同步到此处，并更新下面的 SHA-256。

许可：GPL-3.0（见同目录 LICENSE），应用本体 Apache-2.0，分开标识。

| 文件 | SHA-256 |
|---|---|
| common/protocol.h | 61f98052b14a893192420a4da4c31f6debabfbffee9045290763c64b2f137e39 |
| common/socket_utils.c | b07da33ea04ba1264254532c2698245eebba801ad99b0a61568338f75647d72b |
| common/socket_utils.h | a5413440c2b8160bcb68fa4900d8d73446170d8a184d60f92ef517bf03b1a19b |
| libdisplay_consumer/display_consumer.c | bd2ceae9732f463a2e3f7ad7854bf58b9ea481c46faa468746a0f4497fa6a52c |
| libdisplay_consumer/display_consumer.h | c035e3d59f5feb79b83f4a7131efb7cfb4a1f6aca0b15e825151b7b6f957680e |
| libdisplay_daemon/display_daemon.c | 10d8b6d12564611d51caeab7bf2e604535da89f460bc8f8cd23e83c938823fe9 |
| libdisplay_daemon/display_daemon.h | 7c1cabba1c3619606bc648aa8ebf5ca962bc037bcb23f6eeacbeb9df4448559d |
| memfd_compat.h | 267124d7b0423944c65dc3affa8f206db2fa9b41a0de6595246e7de49fde07ef |
