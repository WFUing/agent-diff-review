# 竞品与 CatPaw 调研

调研日期：2026-12-31。数据来源：JetBrains Marketplace 搜索/插件详情 API（`plugins.jetbrains.com/api/searchPlugins`、`/api/plugins/{id}`），以及本机 CatPaw 桌面应用安装包（`/Applications/CatPaw.app`，version 1.101.0，commit `e3d1663`）的静态检查。下载量是调研时的快照，会持续变化。

> **命名更新（0.1.1）**：发布准备阶段在 Marketplace 搜索到已有同名插件 `AI Diff Review`（id `29112`，插件 ID `com.contenta.ai.analysis`，调研时 311 次下载）。它不是本项目；为避免搜索混淆并结合工具无关的定位，本项目的显示名称已改为 **Agent Diff Review**。GitHub 仓库随后更名为 `WFUing/agent-diff-review`，内部插件 ID 仍为 `io.github.wfuing.ai-diff-review`。

## 1. 结论先行

**“AI 写完代码后展示 diff 并允许接受/拒绝”已经有现成插件，不是空白品类。** 但现有方案大致分为三类，各有取舍：

1. **绑定某个 Agent 的插件**：Claude Code 官方插件、Codex Diff Review、OpenCode UI 等。体验通常更贴合该 Agent（会话、turn、hooks/server），但换一个工具就不适用，或需要额外配置。
2. **通用的“桥接”插件**：Review Hub 最接近本原型，通过内嵌 MCP server 与很多 Agent 对接，功能比本原型更完整，但需要 Agent 侧支持 MCP 并能接入 SSE 端口。
3. **Git 提交前审阅增强**：Inline Unified Diff 把 `HEAD` 与工作区的差异做成编辑器内 ghost diff + 逐块 Keep/Undo。它很接近内联体验，但 baseline 是 Git HEAD，主要解决“提交前看一眼”，不是“Agent 写盘期间/之后、跨多次接受拒绝的审阅台账”。

因此本插件选择的最小差异点是：**不要求 hooks / MCP / 特定 Agent，只依靠 IntelliJ VFS + 本地逐文件 baseline 快照**；适合“Agent 在任意终端/桌面工具里跑，人只在 IDEA 里做最后审阅”的流程。这个差异点真实但不算宽，Review Hub 和 Inline Unified Diff 已经覆盖了相当一部分需求；如果要长期维护并发布，应继续加强零配置体验、baseline 管理可靠性或某个明确垂直场景，而不是声称市场上没有类似产品。

## 2. Marketplace 同类插件对比

| 插件 | 厂商 / 插件 ID | 调研时下载量 | 与需求的匹配 | 与本原型的差异 |
| --- | --- | ---: | --- | --- |
| AI Diff Review | Contenta，`com.contenta.ai.analysis`（id `29112`） | 311 | 名称与本项目旧显示名称相同；Marketplace 中已存在 | **不是本项目**。因为同名会造成搜索混淆，本项目在 0.1.1 改名为 Agent Diff Review |
| Claude Code [Beta] | Anthropic，`com.anthropic.code.plugin` | 6,685,427 | Claude Code 官方 IDE 集成；官方描述包含在 IDE diff viewer 中查看 diff 以审阅和修改 proposed changes | 主要服务 Claude Code 自己的变更提交协议与 IDE 集成；不是通用外部写入监听器，没有宣称逐 hunk 内联 Accept/Reject |
| CC GUI (Claude, Codex and More) | codemossai，`com.github.idea-claude-code-gui` | 1,594,643 | 多引擎 GUI，含代码 DIFF、文件导航、对话回退 | 是一个完整的 Agent 聊天/管理 GUI；审阅功能依附于它自己的会话，不是零接入工具无关的审阅层 |
| OpenCode UI | laizhou，`ai.opencode.ide.jetbrains` | 104,302 | 原生多文件 diff viewer；Accept 会 stage（`git add`），Reject 恢复原内容，自动快照 | 绑定 OpenCode server / IDE 集成；Accept 的语义是 Git stage，而本插件是推进本地 baseline，不改索引 |
| Codex CLI | oleh-khomyk，`com.github.codexjb` | 30,748 | 把 Codex CLI 放进专用终端标签并发送文件/选区引用 | 终端启动器，没有承诺改动审阅/接受拒绝 |
| Codex Diff Review | KeithWu，`codex.batch.inline.review` | 136 | Codex 写盘时高亮变更；结束时逐处审查、标记已审或撤销；按仓库/会话/turn 分批；使用本地快照 | 需要安装 companion scripts 并配置 Codex Hooks；只面向 Codex，强项是按 turn 分组和可解释调用链 |
| Inline Unified Diff | clementsehan，`com.github.clementsehan.inlineunifieddiffjetbrains` | 403 | 在编辑器内显示未提交 Git 改动：删除行为红色 ghost block，修改行为旧行在上/绿色新行；每块 `✓ Keep`、`↩ Undo`，还有低风险标签 | 基于 Git HEAD 的工作区审阅；不是跨 Agent 的 baseline 会话，缺少本原型的 Sync 任意 VCS before-revision / 手动 checkpoint 等多基线语义（其 UI 更成熟） |
| Review Hub | trinh-xuan-hung，`com.reviewhub.jetbrains` | 183 | **整体最接近**：CAS 保存原始 baseline、编辑实时落盘、逐 hunk 接受/拒绝、Block-Inlay 内联审阅、编辑器顶部栏、checkpoint 回滚、Myers diff、状态栏/项目树角标，支持多 Agent | 通过本地内嵌 MCP server（SSE，默认端口 49182）接入，覆盖面与功能深度高于本原型；需要 Agent 支持并配置 MCP。本原型刻意不启端口、不依赖协议，能力也更少 |

### 关键来源

- Marketplace 搜索 API：`https://plugins.jetbrains.com/api/searchPlugins?search=<keyword>&max=...`（检索 `codex`、`claude code`、`catpaw`、`diff accept reject`、`review uncommitted changes` 等）
- 插件详情 API：`https://plugins.jetbrains.com/api/plugins/{id}`（id 对应上表，下载量、描述、厂商均取自该接口）
- Marketplace 页面：
  - https://plugins.jetbrains.com/plugin/27310-claude-code-beta-
  - https://plugins.jetbrains.com/plugin/29342-cc-gui-claude-codex-and-more-
  - https://plugins.jetbrains.com/plugin/31307-codex-cli
  - https://plugins.jetbrains.com/plugin/29744-opencode-ui
  - https://plugins.jetbrains.com/plugin/37191-codex-diff-review
  - https://plugins.jetbrains.com/plugin/31530-inline-unified-diff
  - https://plugins.jetbrains.com/plugin/35679-review-hub

## 3. CatPaw 的改动审阅交互

本机 CatPaw 是基于 Electron 的 IDE（`/Applications/CatPaw.app/Contents/Resources/app/extensions` 内有 `catpaw`、`catpaw.mt-code`、`mt-idekit.mt-idekit-code` 等内建扩展）。它不是 IntelliJ 插件，不能直接复用代码；我们学习的是它的交互模型和状态机。

### 3.1 Agent 对话中的整轮审阅

对 `mt-idekit.mt-idekit-code/out/ui/vscode-chat/js/chat.js` 的静态检查可见这些 UI 文案：

- `Apply all`、`ReApply all`、`Accept all`、`Reject all`、`Cancel`；
- 警告：`存在未 accept / reject 的代码，新建对话将对这些代码取消 apply`；
- 警告弹窗的选项：`取消`、`新建并取消 apply`、`新建并 accept`。

可读出的设计意图：

1. AI 产生改动后，先进入“可应用/待确认”的状态，而不是只给一个普通 Git diff；
2. 用户可以在整轮级别一次性 Accept 或 Reject；
3. 待决策状态与当前对话绑定，用户开启下一轮前必须显式处理或放弃未决改动，避免旧改动被新对话悄悄覆盖。

这提示我们：**“接受/拒绝”不是附属按钮，而是改动生命周期的一部分**。

### 3.2 编辑器内联编辑的逐块审阅

`mt-idekit.mt-idekit-code/package.json` 注册了以下命令和键位：

- `mcopilot.inline.edit.acceptDiff` / `rejectDiff`：整次 inline edit 的接受/拒绝；macOS `Cmd+Enter` / `Cmd+Backspace`，条件为编辑器有焦点且 `mcopilot.inline.edit.diffVisible`；
- `mcopilot.inline.edit.acceptVerticalDiffBlock` / `rejectVerticalDiffBlock`：按垂直 diff block 逐块接受/拒绝；
- `mcopilot.inline.edit.regenerate`：重新生成；
- `mcopilot.inline.edit.streamingDiff` / `clearDiff` 等状态命令。

`out/extension.js` 中能看到这些命令的注册与调用表。其交互特点是：

- **在代码原位看差异**，不强制跳转到独立 diff 面板；
- **粒度分层**：垂直块（block）用于局部取舍，整次 edit 用于快速决策；
- **拒绝是恢复旧内容**，接受是把生成内容确认下来；
- 有清晰的 diff 可见状态，快捷键只在 diff 可见时生效。

### 3.3 CatPaw 与本原型的对应关系

| CatPaw 的做法 | 本原型借鉴 | 本原型做不到 / 主动不同的地方 |
| --- | --- | --- |
| 编辑器中直接标注改动，并提供逐块 Accept/Reject | 每个 `DiffHunk` 一个 block inlay + Accept/Reject 按钮；绿色新增/红色删除块 | 不控制 AI 编辑流，只观察落盘后的文件 |
| 支持整次编辑/整轮接受拒绝 | 工具窗口 `Accept File`/`Reject File`、`Accept All`/`Reject All`，键盘逐块操作 | 不识别“轮次”“会话”，无法把一批改动和某个聊天 turn 绑定 |
| 未决改动会阻止开新对话 | 在工具窗口/状态栏持续显示 pending，未处理不会消失；Accept 推进 baseline | 不能阻止 Codex/Claude 再写下一轮；新写入会相对 baseline 重新计算 |
| 内联 diff 有明确的可见状态与快捷键 | 内联按钮 + 快捷键 + 工具窗口；光标不在 hunk 内时禁用 Accept/Reject 动作 | CatPaw 的 regenerate/streaming/clearDiff 等生成过程控制不在原型范围 |

我们没有复制 CatPaw 的专有代码或资源；只基于公开可见的 UI 文案、命令表和已有的通用 diff 审阅交互做独立实现。

## 4. 为什么还值得做一个新插件

- **零接入是真实需求**：用户可能同时用 Codex、Claude Code、Aider、脚本或人工编辑，不想为每个工具安装一套 IDE bridge / hooks / MCP server。
- **本地 baseline 语义更贴近“逐块决策”**：Accept 仅推进本地 baseline，不要求把文件 stage 到 Git index，也不必等 Agent 自己发接受事件。
- **可控的隐私边界**：不需要端口、Agent 协议或云端账户；本插件无网络代码，只有本地文件和可选的本地 `git show`。
- **可以逐步补齐差距**：当前已经跑通逐块 Accept/Reject、整文件/全部、Git 同步、checkpoint、启动恢复与真实编辑器集成测试。若要和 Review Hub 正面竞争，优先需要补的是：批量建立项目 baseline、项目树标记、checkpoint 历史，以及更强的大文件 diff 性能；如果要专攻 Codex，可考虑增加可选的 Hooks 监听作为增强模式，而不是唯一模式。

## 5. 本原型相对具体竞品的能力边界

- 对比 **Review Hub**：本原型没有 MCP、CAS、Myers diff（当前是 LCS + 大块回退）、多级 checkpoint、项目树角标、统一顶部操作栏与 Agent 反馈回路；功能更少，但安装后无需配置 Agent。
- 对比 **Inline Unified Diff**：本原型不依赖 Git 来展示工作区改动，支持任意 VCS before-revision / 快照 baseline、新文件和删除文件回滚、Git 同步；但 UI 丰富程度（风险提示等）不如对方成熟。
- 对比 **Claude Code / OpenCode UI / Codex Diff Review**：本原型不理解会话/turn，不做 stage，不提供 Agent 启动器；交换条件是工具无关。
- 对比 **CatPaw**：本原型是外部观察者，没有 Agent 运行时控制力；但也不绑定 CatPaw 编辑器。
