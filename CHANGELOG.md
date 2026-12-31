# Changelog

## 0.5.0 — 2026-12-31

- **行级审阅单元**：diff 引擎把每个变更块拆分为单行审阅单元；修改行一对一行配对，多出的旧行/新行各自成为删除/插入单元。每一行可独立确认或撤回，成功后该行立即消失。
- **IntelliJ 工具窗口改为行级清单**：每行显示 `文件路径 : L行号` 与旧内容→新内容/新增/删除摘要，右侧“确认 / 撤回”只作用于该行；底部汇总剩余行数与 `+N -M`。
- **VS Code Review Queue 改为扁平行级队列**：每项显示 `文件路径:L行号` 与行改动摘要，行内按钮确认/撤回该行；末尾汇总节点显示共多少行变动与 `+N -M`。
- **Git 提交/合并按行同步**：比较旧 baseline 与 Git HEAD，只自动确认已经进入 HEAD 的行；部分提交时剩余未提交行继续待确认。toast 展示已合并文件、行号范围、增删行数及剩余待确认行数，不常驻占用界面。
- IntelliJ 插件与 VS Code 扩展版本统一升级为 `0.5.0`；测试更新为 47 项（IntelliJ 29 + VS Code 18）。

## 0.4.1 — 2026-12-31

- **Git 已合并提示改为短暂 toast**：检测到提交/合并并自动确认文件后，只弹出一次包含已合并文件名的即时通知，随后自动消失。
- 移除 IntelliJ 工具窗口顶部常驻的“Git 已合并”提示条。
- 移除 VS Code Review Queue 中常驻的“已与 Git 同步”节点及文件子项。
- 待确认文件仍会自动从队列移除；未提交改动的文件不受影响。两端版本升级为 `0.4.1`。

## 0.4.0 — 2026-12-31

- **主编辑器内编辑即审阅**：IntelliJ `DocumentListener` 与 VS Code `onDidChangeTextDocument` 将未保存的普通编辑实时计算为待确认 hunk，不需要先保存或外部写盘。
- **确认保存真正落盘**：IntelliJ 在确认 hunk/文件/全部时通过 `FileDocumentManager.saveDocument` 保存当前编辑器草稿；VS Code 通过 `TextDocument.save()` 保存脏文档，然后把 baseline 推进到编辑后的内容。
- **取消/回退恢复已有 baseline**：对该文件再次点击取消或回退时，IntelliJ / VS Code 会丢弃手动草稿并把文件恢复为已确认的 baseline。
- IntelliJ 插件与 VS Code 扩展版本统一升级为 `0.4.0`；测试更新为 45 项（IntelliJ 28 + VS Code 17）。

## 0.3.0 — 2026-12-31

- **与 Git 提交/合并自动同步**：IntelliJ 与 VS Code 后台定时检查 Git HEAD。待确认文件一旦已提交或合并进 Git、工作区没有剩余未提交差异，就自动推进 baseline 并从待确认列表移除；仍有未提交改动的文件继续保留。
- **明确列出已合并文件名**：IntelliJ 工具窗口显示“Git 已合并”提示条并列出文件，同时发送包含文件名的通知；VS Code Review Queue 新增“已与 Git 同步”节点及文件子项，并通过通知列出文件名。
- 仅依据 Git 与工作区实际状态判断，不依赖特定 Agent 或 Git GUI；删除文件、新增文件、普通提交与合并均可处理。
- IntelliJ 插件与 VS Code 扩展版本统一升级为 `0.3.0`；测试更新为 43 项（IntelliJ 27 + VS Code 16）。

## 0.2.0 — 2026-12-31

- **IntelliJ 主编辑区**：编辑器顶部新增文件级审阅通知条，可直接点击“确认保存此文件”“取消此文件更改”“查看差异”；每个 hunk 的内联按钮改为更明确的“确认保存 / 取消”（中文界面）或“Confirm & Save / Cancel”（英文界面），并扩大最小 inlay 宽度避免按钮与摘要重叠。
- **VS Code 主编辑区**：编辑器第 1 行新增“确认保存此文件 / 取消此文件更改”CodeLens；每个 hunk 的 CodeLens 改为“确认保存 / 取消”；编辑器标题栏在当前文件有待确认改动时显示确认/取消图标。
- **操作反馈**：确认、取消、整文件确认/取消及全部操作完成后在状态栏显示简短反馈；中文 VS Code 界面自动使用中文按钮，其他语言使用英文。
- **工具窗口重构为 Agent 审阅工作台**：顶部展示待确认文件数、改动块数和增删行统计，提供“确认保存全部 / 取消全部”主操作；每个文件以紧凑卡片展示文件状态、改动数量与增删行，并提供文件级“确认此文件 / 取消此文件”、打开文件和并排对比；空状态给出使用引导。逐 hunk 的“确认保存 / 取消”不重复放入工具窗口，只保留在主编辑器的内联按钮中。
- **VS Code 侧边栏**：标题与空状态改为待确认审阅队列，文件与 hunk 使用 Agent 提示图标、中文状态和 `原内容 / 新增` 摘要，不再像普通 Git 文件列表。
- IntelliJ 插件与 VS Code 扩展版本统一升级为 `0.2.0`；现有 41 项测试（IntelliJ 26 + VS Code 15）与真实扩展宿主/IDE 验证通过。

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
