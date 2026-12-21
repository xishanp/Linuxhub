# LinuxHub 台前调度

LinuxHub 台前调度是 GNOME Shell 46 的 Beta 扩展，入口位于桌面右上角控制中心，与暗色模式卡片并列。安卓侧「实验室 → 台前调度」只作说明，不伪造第二套开关。

## 当前能力

- Stage 状态机：窗口分组、舞台切换、后台舞台恢复、空舞台切换、合并与拖出、最小化 / 恢复、最大化、全屏和工作区状态。
- 布局与视觉：侧栏宽度、卡片尺寸与比例、层叠、悬停、透视、缩放、圆角、自适应和数量变化重排。
- 动画：切换、合并、拖拽、最大化、最小化 / 恢复、空舞台和锁屏过渡。
- 输入：点击、长按、拖拽、滚轮、桌面空白点击、键盘快捷键以及触摸 / 鼠标路径。
- 窗口快照：台前调度卡片使用实时窗口快照；假最小化时窗口保持 mapped，只从桌面移开。
- 控制中心卡片：总开关、状态显示、持久化和重启恢复。
- 资源位置：`app/src/main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/`，由 LinuxHub 会话部署到 guest 的 GNOME 扩展目录。

## 验证

- 状态机与布局逻辑：`app/src/test/js/stage-manager-core.test.mjs`。
- 资源与脚本静态检查：`app/src/test/java/com/doro/terminal/shell/linux/StageManagerAssetsTest.kt`。
- 构建：`:app:assembleRelease`；真机体验以桌面控制中心实际操作为准。

## 明确边界

- 不复制 Apple 的二进制、源代码、图标、截图、商标或私有素材。
- 玻璃形状可以随按压变化，但内部背景必须按当前屏幕坐标采样；回弹不能禁用。
- 台前调度仍处于 Beta，窗口分组、快速连续切换和特定应用边界可能继续迭代。
