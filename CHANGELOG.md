# Changelog

## License update — 2026-12-31

- 仓库、IntelliJ 插件与 VS Code 扩展统一采用 MIT License。
- VS Code 扩展包移除 `private` 标记并更新许可证元数据，为 Visual Studio Marketplace 发布做准备。

## VS Code extension 0.1.0 — 2026-12-31

- 同一仓库新增 `vscode-extension/`：不绑定具体 Agent 的外部改动审阅。
- 支持绿色新增/修改行高亮、红色删除预览、逐 hunk `Agent Change +N -M` / `Accept` / `Reject` CodeLens。
- 支持 Activity Bar 中的文件/hunk 树、状态栏统计、逐文件与全部接受/拒绝、原生 `vscode.diff`。
- 支持 Git HEAD 首基线、Sync Git Changes、Set Checkpoint、本地 baseline 持久化、删除文件恢复、新文件逐块拒绝后删除、重命名按删+增回滚。
- 15 项 Node 核心单测与真实 VS Code 1.141.0 扩展宿主集成测试通过；可打包为 `.vsix` 并安装。

## 0.1.1 — 2026-12-31

- 插件显示名称改为 **Agent Diff Review**，避免与 Marketplace 上已有的同名插件混淆。
- 工具窗口、设置页、通知、状态栏、内联标签、并排 diff 标题、文档和安装产物名称同步更新。
- 构建产物改为 `agent-diff-review-0.1.1.zip`；内部插件 ID 保持不变，支持从 0.1.0 直接升级。

## 0.1.0 — 2026-12-31

首个本地原型版本。

- 通过 IntelliJ VFS 监听外部文件修改，支持自动记录、Git HEAD 回退和持久 baseline 启动恢复。
- 编辑器内联审阅：绿色新增/修改行、红色删除块、每个 hunk 的 Accept/Reject 按钮。
- 支持逐 hunk、逐文件、全部文件的接受/拒绝；新文件、被删除文件、重命名可正确回滚。
- 增加 Review 工具窗口、状态栏汇总、原生并排 diff、快捷键、设置页与 Tools 菜单动作。
- 工具窗口与状态栏 350 ms 防抖刷新；写回在 EDT 的可撤销写命令中完成，失败时保留状态并提示。
- 构建链升级为 Gradle 9.0.0 + IntelliJ Platform Gradle Plugin 2.20.1，支持 Gradle wrapper。
- 新增 25 个单元/平台集成测试，Plugin Verifier 对 IC-251.25410.129 兼容。
