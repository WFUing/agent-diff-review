# Agent Diff Review for VS Code

在 VS Code 中审阅 Codex、Claude Code、Aider 或其他外部工具写入的代码改动，并逐 hunk、逐文件或全部选择 **Accept** / **Reject**。不需要 Hooks、MCP server 或任何 Agent 专用协议。

## 功能

- **总开关**：设置 `agentDiffReview.enabled`（默认开启），或使用命令 **Agent Diff Review: Enable / Disable Plugin (Master Switch)**。关闭时释放文件监听与审阅服务，移除编辑器高亮、CodeLens、侧栏文件、状态栏并隐藏通知；重新开启时重建服务并从保留的 baseline 重新同步。
- **外部改动监听**：通过 VS Code `FileSystemWatcher` 监听工作区文件；打开文件时记录 baseline，也可从 Git HEAD 建立首次 baseline。
- **编辑器内审阅**：
  - 新增/修改行使用编辑器主题的绿色背景高亮；
  - 被删除/替换的旧行以红色行尾预览展示，悬停可看完整旧行；
  - 主编辑器第 1 行上方提供 **确认保存此文件 / 取消此文件更改**；每个连续变更块上方有带类型的 CodeLens（`Agent 新增 +N` / `Agent 删除 -M` / `Agent 修改 +N -M`）、**确认保存**、**取消**；中文界面显示中文按钮，其他语言自动显示英文。
  - 编辑器标题栏（右上角）在当前文件有待确认改动时显示确认保存与取消两个快捷图标；命令完成后状态栏给出简短反馈。
- **编辑后确认/回退**：在主编辑器直接输入或修改代码（即使尚未保存）会立即成为待确认改动；`确认保存` 会保存当前编辑内容并推进 baseline，`取消` 会恢复 baseline。
- **精确回滚**：
  - `Accept` 只推进本地 baseline，不重写工作区文件。
  - `Reject` 只还原该 hunk；打开中的文档通过 `WorkspaceEdit` 写回，可继续保留 VS Code 的撤销记录。
  - 新文件的所有内容被拒绝后删除该文件；被删除的文件可恢复；重命名按删除旧文件 + 新增新文件处理。
- **侧边栏 `Agent Diff Review`**：标题为“待确认改动 · Review Queue”，只展示文件级待确认列表（文件状态、改动块数量与 `+N -M`），不展开 hunk/行明细；文件级可确认或取消，逐块操作在编辑器 CodeLens 中完成。
- **状态栏**：显示 `Agent Diff: N files (+X -Y)`，点击打开审阅视图。
- **Git 集成**：`Sync Git Changes` 载入所有未提交改动（包括 staged、unstaged、untracked、删除和重命名），baseline 为 Git HEAD。
- **Set Checkpoint**：把已知文件和待审文件此刻内容设为新的干净 baseline。
- **原生并排 diff**：`Open Side-by-Side Diff` 使用 `vscode.diff` 展示 baseline 与当前快照。
- **Git 自动同步**：插件定时比较 Git HEAD 与当前 baseline；已提交/合并的部分自动确认并从队列移除，未提交部分仍按变更块保留待确认，支持部分提交。仅通过一条短暂信息通知（toast）列出已合并的文件、变更块行号范围与剩余待确认数，不在侧边栏保留常驻节点。
- **本地持久化**：baseline 保存在 VS Code 的 `globalStorageUri/workspaces/<workspace-hash>/baselines.json`，不上传源码、无网络代码。

## 安装

在仓库根目录执行 `npm --prefix vscode-extension run package`，或在交付目录使用现成的 `.vsix`：

```bash
code --install-extension agent-diff-review-0.6.7.vsix
```

也可以使用交付目录中的 `Install-Agent-Diff-Review-VSCode.command`。安装后在 VS Code 扩展页确认 **Agent Diff Review** 已启用，重新加载窗口。

最低支持的 VS Code 版本为 `1.95.0`；已在 VS Code `1.141.0`、macOS arm64 上验证。

## 使用

1. 打开一个项目文件夹。
2. 对 Git 仓库可点击侧边栏顶部的 **Sync Git Changes**；或直接打开文件（首次见到受 Git 跟踪的文件时用 HEAD 作 baseline；未跟踪文件用当前内容）。
3. 在终端或任意工具运行 Codex / Claude Code。外部写盘后，改动会出现在侧边栏、状态栏和编辑器 CodeLens 中。
4. 在编辑器中点击变更块的 `Accept` / `Reject` CodeLens，或在侧边栏对文件确认/取消；也可以使用以下命令与快捷键：

| 命令 | macOS | Windows/Linux |
| --- | --- | --- |
| Accept Current Hunk | `⌘⌥Y` | `Ctrl+Alt+Y` |
| Reject Current Hunk | `⌘⌥N` | `Ctrl+Alt+N` |
| Previous Hunk | `⌘⌥↑` | `Ctrl+Alt+↑` |
| Next Hunk | `⌘⌥↓` | `Ctrl+Alt+↓` |

前提是光标位于某个 hunk 内；不在 hunk 内时快捷键不会修改代码。

## 设置

- `agentDiffReview.enabled`：总开关，默认 `true`；关闭后暂停整个插件并释放监听与审阅服务；
- `agentDiffReview.inlineOverlayEnabled`：显示/隐藏编辑器装饰与 CodeLens；
- `agentDiffReview.watchExternalChanges`：是否监听外部文件变化；
- `agentDiffReview.useGitBaselineFallback`：首次见到受 Git 跟踪文件时是否用 Git HEAD 作 baseline。

命令面板中的 **Agent Diff Review: Toggle Inline Overlay** 可以快速切换覆盖层；**Agent Diff Review: Enable / Disable Plugin (Master Switch)** 可切换整个插件。

## 与 IntelliJ 版的差异

- VS Code 编辑器 API 不提供任意可点击的内联按钮，因此用 **CodeLens + 行装饰 + 原生 diff** 实现同等的逐块审阅；删除的旧行显示为红色行尾预览而不是 IntelliJ 的 block inlay。
- 当前原型只对第一个工作区文件夹建立服务；多根工作区（multi-root）尚未支持。
- 文件以 UTF-8 读取；二进制文件、大于 2,000,000 字符的文件会被跳过，超过 1,000,000 字符的 baseline 不持久化。
- 文件监听范围受 VS Code `files.watcherExclude` 设置影响，默认排除的大型目录可能不会触发外部变更事件。
- 只跟踪已经有 baseline 的文件；从未打开、未同步 Git、未 checkpoint 的未跟踪文件第一次被看到时会以当前内容作为 baseline。
- 不能把改动归因于某个具体 Agent；人工编辑、格式化工具同样会被跟踪。
- 不会阻止 Agent 的下一轮写入；新写入会相对 baseline 重新计算。
- 尚未发布到 Visual Studio Marketplace，当前通过 `.vsix` 本地安装。

## 开发与验证

```bash
cd vscode-extension
npm install
npm test          # TypeScript 编译 + 18 个核心单测
npm run compile   # 生成 dist/extension.js
npm run package   # 生成 agent-diff-review-0.6.7.vsix
```

此外，本次交付在真实 VS Code `1.141.0` 扩展宿主中运行过集成测试：扩展激活、命令注册、`FileSystemWatcher` 检测外部写入、CodeLens 提供器返回 Accept/Reject、单 hunk Accept 不改文件、Reject 只写回剩余 hunk，均通过。

开发依赖：TypeScript 5.9、esbuild 0.25、`@vscode/vsce` 4.1。扩展运行时代码打包为单个 `dist/extension.js`，无第三方运行时依赖。

## 许可

本项目采用 [MIT License](../LICENSE)。VS Code 扩展包 `package.json` 的许可证字段为 `MIT`。
