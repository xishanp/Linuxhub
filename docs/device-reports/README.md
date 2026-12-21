# 实机设备登记指南

普通用户不需要写代码、不需要跑六台阶日志，也不需要复制完整报告。跑通后只加一行设备信息就是有效贡献。

## 两步提交

1. 打开 [已确认设备登记](confirmed-devices.md)，点右上角编辑按钮。
2. 在表格末尾加一行，提交 PR。PR 标题写：`test: <设备型号> confirmed`。

直接编辑链接：

<https://github.com/xishanp/Linuxhub/edit/main/docs/device-reports/confirmed-devices.md>

一行格式：

```markdown
| @你的GitHub用户名 | 手机型号 | SoC | GPU | arch（不知道写 UNKNOWN） | Myth-Poseidon 205 | 已进桌面并正常使用 | 可选备注 |
```

## 跑通标准

- 使用官方 APK，完成初始化。
- 进入 GNOME 桌面，不是只停在加载页。
- 能正常打开窗口、操作桌面。

不要求交截图或日志。愿意补日志的，再使用 [完整报告模板](TEMPLATE.md)。

## GitHub 贡献榜

只要 PR 里有真实文件变更并合并进 `main`，提交者就会进入仓库 Contributors；commit 邮箱需要绑定自己的 GitHub 账号。空 PR、空 commit、只改说明但不提交都不算。

不想用 GitHub 的用户可以在 Issue 里回复设备信息，维护者可以代录，但代录不会把贡献算到该用户名。

## 可直接发社交平台的文案

```text
如果你已经在 LinuxHub 上成功进入 GNOME 桌面，来帮你留一个正式设备记录。

不用写代码，也不用跑日志，只加一行：
设备型号｜SoC｜GPU｜架构（不知道就写 UNKNOWN）｜LinuxHub 版本｜是否能正常进入桌面

提交入口：
https://github.com/xishanp/Linuxhub/edit/main/docs/device-reports/confirmed-devices.md

点右上角编辑，追加一行，提交 PR 即可。PR 合并后会进入 GitHub Contributors。
如果你只想反馈、不想用 GitHub，直接把设备信息发在评论区，我来代录。
```
