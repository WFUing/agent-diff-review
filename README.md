# Agent Diff Review

一个**不绑定具体 AI 编程工具**、同时支持 **IntelliJ IDEA 与 VS Code** 的改动审阅插件：当 Codex、Claude Code、Aider 等外部工具修改了项目文件后，在编辑器里直接显示新增/删除/修改，并对**单个改动块（hunk）**、单个文件或全部文件选择 Accept（保留）或 Reject（还原）。

> 当前 IntelliJ 插件与 VS Code 扩展版本均为 `0.6.8`；IntelliJ 插件兼容 build **231–251**（含 IntelliJ IDEA CE 2023.1.7 `IC-231.9423.9`）；VS Code 扩展兼容 1.95+（启动即自动显示主编辑器变更块级行内确认，工具窗口采用 Git 风格文件树/平铺列表并宽窄自适应），已在 macOS 的 IntelliJ IDEA CE 2025.1.1.1 与 VS Code 1.141.0 上完成自动化验证；231 兼容性通过源码 API 核对，未下载旧 IDE 做运行时测试。公开 Marketplace 发布仍需账号操作，见 GitHub Releases。

插件内部 ID 保持 `io.github.wfuing.ai-diff-review` 不变，以便已安装 0.1.0 的本机版本直接覆盖升级；用户可见的名称、工具窗口、设置页、通知、状态栏、内联标签和构建产物均已使用 `Agent Diff Review` / `agent-diff-review`。

## 它解决什么问题

外部 Coding Agent 通常直接写磁盘。IDE 只会在文件树里标记“已修改”，你仍然需要打开 Git diff 才能知道改了什么，也很难只保留其中一部分。

Agent Diff Review 的做法：

- **零接入**：不要求 Agent 支持 MCP、Hooks 或特定协议，只看 IDE 文件系统事件。
- **总开关**：IntelliJ 工具窗口标题栏直接提供“启用”复选框（无需进入设置），同一开关也在 **Settings → Tools → Agent Diff Review** 中；VS Code 提供 `agentDiffReview.enabled` 与命令面板开关。关闭后立即暂停文件监听、baseline 记录、Git 同步、编辑器高亮/按钮、通知、状态栏与工具窗口列表；重新开启后恢复并从保留的 baseline 重新同步。
- **主编辑区直接操作**：IntelliJ 在主编辑器中按连续变更块判断“新增 / 删除 / 修改”，每个连续变更块在最后一行的行尾直接显示一对“确认 / 撤回”内联按钮，块上方显示变更类型（新增 / 删除 / 修改）与红色旧行预览；启动时自动挂载编辑器装饰，无需先点“刷新”；VS Code 每个变更块显示带“新增 / 删除 / 修改”类型的 CodeLens，并在编辑器顶部提供文件级确认/取消。
- **可编辑、可确认、可回退**：主编辑器中的普通未保存编辑也会实时进入待确认状态；点击“确认保存”会将编辑内容写入磁盘并推进 baseline，点击“取消/回退”会恢复 baseline。
- **真正选择性保留**：Accept 只推进该块的 baseline、不改工作区；Reject 只把该块还原到 baseline。其余未处理的改动继续保留为待审阅状态。
- **多入口**：IntelliJ 的右侧“Agent 审阅工作台” / VS Code 的 Activity Bar 待确认审阅队列、底部状态栏、编辑器内操作和快捷键。IntelliJ 工具窗口与 VS Code 侧栏只做**文件级**待确认列表，不展示行/变更块明细；逐块确认/撤回只在主编辑器内进行。工具窗口采用原生树状文件列表（可切换平铺），行高随字体自适应，不使用固定高度卡片；窄窗口文件行只显示纯文件名；拉宽后改为“文件名在前、浅灰色父目录在后”，再补充状态、改动块数量与 +N -M（树状与平铺一致）。
- **Git 自动同步**：比较 Git HEAD 与当前 baseline：已提交/合并部分自动从待确认中消除，未提交部分仍按变更块留在待确认状态，支持部分提交。仅弹出一条短暂 toast，列出已合并文件、变更块行号范围及剩余待确认数，不在工具窗口或侧边栏常驻占用。
- **本地处理**：没有网络请求、遥测或上传；源码快照只保存在本机 IDE 缓存中。

完整调研（JetBrains Marketplace 上已有的同类插件、CatPaw 的改动审阅交互）见 [docs/competitor-analysis.md](docs/competitor-analysis.md)。

## 安装

构建产物（运行 `./gradlew buildPlugin` 后生成）：

```text
dist/agent-diff-review-0.6.8.zip
```

在 IntelliJ IDEA 中打开 **Settings / Preferences → Plugins → ⚙ → Install Plugin from Disk…**，选择上面的 ZIP 并重启 IDE。

版本范围：`since-build 251`，`until-build 251.*`（IntelliJ IDEA 2025.1.x）。更高版本尚未验证，因此没有放开安装范围。

### VS Code

VS Code 扩展位于同仓库的 `vscode-extension/` 目录，不单独建项目。构建产物：

```text
vscode-extension/agent-diff-review-0.6.8.vsix
```

在终端安装到本机 VS Code：

```bash
code --install-extension vscode-extension/agent-diff-review-0.6.8.vsix
```

也可以使用交付目录中的 `Install-Agent-Diff-Review-VSCode.command`。安装后重新加载 VS Code 窗口，在扩展页确认 **AGENT DIFF REVIEW / wfuing** 已启用。

VS Code 扩展支持编辑器顶部的“确认保存此文件 / 取消此文件更改”、每个变更块的“新增 / 删除 / 修改”CodeLens、编辑器标题栏图标、红色删除预览、侧边栏文件级待确认列表、状态栏、Git 自动同步、checkpoint、原生 `vscode.diff` 和本地 baseline。中文界面显示中文按钮，其他语言显示英文按钮。完整说明见 [vscode-extension/README.md](vscode-extension/README.md)。

## IntelliJ IDEA 使用方式

### 1. 建立 baseline（审阅基准）

插件需要知道“改动前是什么”。有三种方式，可按项目选择：

1. **打开文件时自动记录**：第一次打开文件时，先尝试用 Git `HEAD` 作为 baseline；没有 HEAD 的文件使用当前内容。因此，对已提交的 Git 文件，即使之前没打开过，首次打开也能看到未提交改动。
2. **Sync Git Changes**：把当前所有未提交的 VCS 改动载入待审阅列表（baseline 为 VCS before-revision）。
3. **Set Checkpoint**：把当前已知文件（已跟踪 baseline、待审阅文件、队列中的文件）此刻的磁盘内容标记为新的干净 baseline。它不会递归扫描整个项目里从未被见过的文件。

想让未跟踪文件、非 Git 项目中的文件也能被可靠检测：在运行 Agent 前先打开这些文件一次，或先将它们加入 Git 并执行上面的同步/检查点操作。

### 2. 让 Codex / Claude Code 修改代码

在终端、桌面应用或任何地方运行 Agent，不需要给 Agent 安装任何东西。IDE 文件系统监听到外部写入后，约 350 ms 防抖计算 diff，随即将文件加入 `Agent Diff Review`。右侧工具窗口未打开时，可以点击底部状态栏的 `Agent Diff …` 汇总，或使用 **Tools → Agent Diff Review**。

### 3. 审阅与决策

在编辑器中：

- **绿色背景**：当前文件中新增或修改的行。
- **红色删除块**：被删除/被替换掉的 baseline 旧行，显示在改动位置上方。
- **`Accept`**：保留工作区现状，只把这一块改动吸收进 baseline。文件内容不会被重写。
- **`Reject`**：把这一块恢复成 baseline 的内容。通过 IntelliJ 可撤销写命令写回真实文件，不会动其他已接受的块。

边界行为：

- 新文件逐块 Reject 到内容为空时，会删除该新文件，不留下空壳。
- Reject 整个被删除的文件会重新创建它并恢复 baseline 内容。
- 重命名按“旧路径删除 + 新路径新增”处理；分别 Reject 后可以回到旧文件名与原内容。
- Ctrl/Cmd+Z 可以撤销由 Reject 写回造成的文档修改（由 IntelliJ 写命令提供）。

在 `Agent Diff Review` 工具窗口中：

- 工具窗口使用 IntelliJ 原生树状文件列表，模拟自带 Git Changes：单链目录自动压缩为一行（如 `src/demo/`），分支目录保持正常层级；点击目录行或箭头即可折叠/展开。工具栏提供“折叠 / 展开”按钮，折叠状态在列表刷新、切换平铺/树状后仍保留。只列文件，不展开行或变更块；行高随 IDE 字体自适应，不使用固定高度卡片。
- 点击工具栏“平铺 / 树状”可在平铺文件列表与目录树之间切换。窄窗口（< 540px）文件行只显示纯文件名。达到 540px 后，树状和平铺视图都按 Git 插件风格显示为：**文件名（突出显示）→ 浅灰色父目录 → 状态（新文件/已修改/已删除）→ `+N -M` → 改动块数量**。父目录始终在文件名后面，不会把完整路径放在文件名之前。
- 单击选中文件后，顶部“确认此文件 / 取消此文件”只作用于该文件；双击或按 Enter 打开文件，右键菜单提供打开、并排对比、确认此文件、取消此文件。顶部还提供“确认保存全部 / 取消全部 / 设为基线 / 同步 Git / 刷新”。
- 逐块“确认 / 撤回”在主编辑器中完成：每个连续变更块标为新增、删除或修改，按钮紧跟块内最后一行，只作用于整个块；启动与文件变化时自动刷新，不依赖手动点“刷新”。
- 空状态提供扫描 Git 与设为当前基线的引导。

### 快捷键

| 操作 | macOS | 其他平台 |
| --- | --- | --- |
| Accept 光标所在 hunk | `⌘⇧Y` | `Alt+Shift+Y` |
| Reject 光标所在 hunk | `⌘⇧N` | `Alt+Shift+N` |
| 下一个 hunk | `⌘⌥↓` | `Alt+Shift+↓` |
| 上一个 hunk | `⌘⌥↑` | `Alt+Shift+↑` |

`Accept/Reject Current Hunk` 只有光标确实位于某个 hunk 内时才可用，不会在光标位于无关位置时误接受最后一个 hunk。

### 设置

**Settings → Tools → Agent Diff Review**：

- **总开关**：直接勾选/取消工具窗口标题栏的“启用”复选框即可开启/关闭整个插件，无需进入设置；关闭时工具窗口显示“已关闭”，可重新勾选顶部“启用”或点击“启用插件”；
- 开启/关闭编辑器内联高亮与按钮；
- 开启/关闭外部文件监听；
- 首次见到受 Git 跟踪的文件时，是否用 Git HEAD 作为 baseline。

## 已验证的行为

本仓库包含 53 个自动化测试（IntelliJ 35 + VS Code 核心 18），全部通过；VS Code 扩展还通过了真实扩展宿主集成测试（含总开关关闭/重新启用）：

| 层次 | 覆盖内容 |
| --- | --- |
| `LineDiffEngineTest` | 空文件、新增/删除/替换、多 hunk、CRLF、无末尾换行、逐行 token 精确还原 |
| `HunkApplierTest` | 单块 Accept/Reject、逐块接受全部/拒绝全部后的等价性、新文件往返、换行变更 |
| `ReviewSessionServiceTest` | 真实 IntelliJ VFS 文件、外部写入检测、按块接受+拒绝、整文件操作、新文件删除、被删文件恢复、重命名恢复、忽略构建目录、Git HEAD 回退、模拟重启后从本地 baseline 恢复待审改动 |
| `EditorOverlayIntegrationTest` | 真实 IntelliJ `Editor` + `InlayModel` + `MarkupModel`：每块一个 block inlay、绿色行高亮与红色删除条、执行实际绘制代码、触发 Accept 后只移除该块、再触发 Reject 后真实文件精确回滚 |
| `ReviewToolWindowPanelTest` | 在真实 IntelliJ 项目中构建审阅工作台：原生变量行高文件树、单链目录压缩为一行、折叠/展开与折叠状态保留、窄/宽行渲染、平铺切换、选中文件确认/取消只作用于该文件 |
| VS Code `diff.test.ts` / `reviewSession.test.ts` | 15 项核心测试：空文件/CRLF/多 hunk、逐块接受拒绝、新文件删除、被删文件恢复、Git HEAD 首基线、持久 baseline 重启恢复、Git 同步（修改/删除/未跟踪/重命名）、checkpoint、忽略构建目录 |
| VS Code 扩展宿主 `integration.ts` | 在 VS Code 1.141.0 中真实激活扩展：命令注册、`FileSystemWatcher` 检测外部写入、CodeLens 提供器返回 Accept/Reject、Accept 不改工作区、Reject 只回滚剩余 hunk |

校验结果：

- `./gradlew test`：35/35 通过。
- `./gradlew verifyPlugin`：针对 `IC-251.25410.129` 兼容，无 API/配置问题。
- `./gradlew runIde` 隔离沙箱：插件成功加载，示例项目成功打开，无插件异常。未在真实桌面会话进行完整鼠标点选截图（自动化测试已覆盖编辑器 UI 操作路径）。
- `npm --prefix vscode-extension test`：18/18 通过。
- VS Code 扩展宿主测试：退出码 0，输出 `AGENT_DIFF_REVIEW_INTEGRATION_OK`。
- `@vscode/vsce` 打包为 `agent-diff-review-0.6.8.vsix`；用 `code --install-extension` 安装到隔离扩展目录后可由 `--list-extensions` 识别为 `wfuing.agent-diff-review@0.6.8`。

开发环境说明：当前构建脚本优先使用 macOS 上的 `/Applications/IntelliJ IDEA CE.app/Contents`；如果不存在本地 IDE，会从 JetBrains 仓库下载 `IC 2025.1`。构建链为 Gradle 9.0.0 + IntelliJ Platform Gradle Plugin 2.20.1，需要 JDK 17+（推荐使用 IDEA 自带的 JBR 21）。

```bash
export JAVA_HOME="/Applications/IntelliJ IDEA CE.app/Contents/jbr/Contents/Home"
./gradlew test
./gradlew buildPlugin
./gradlew verifyPlugin

# 在隔离的 IDE 沙箱里加载插件，并打开任意示例项目
./gradlew runIde --args="/path/to/demo-project"
```

或直接运行：

```bash
./scripts/build-and-verify.sh
```

在 Linux / Windows 上请把 `localIdeaPath` 指向本机 IntelliJ 安装目录，或删除该条件让 Gradle 下载对应平台 IDE：

```bash
./gradlew -PlocalIdeaPath="/path/to/idea" test buildPlugin
```

VS Code 扩展：

```bash
cd vscode-extension
npm install
npm test
npm run package
```

## 实现结构

```text
src/main/java/io/github/wfuing/aidiffreview/
├── action/       Tools 菜单动作、快捷键与启用条件
├── diff/         行级 diff（LCS）与仅针对单个 hunk 的 Accept/Reject 纯函数
├── editor/       编辑器内联 Inlay 渲染与范围高亮
├── model/        DiffHunk / FileReviewState / ChangeKind
├── service/      VFS 监听、baseline、调度扫描、Git 同步、线程安全写回
├── settings/     项目级配置与本地 baseline 持久化
└── ui/           工具窗口、状态栏组件、原生并排 diff

vscode-extension/
├── package.json / src/extension.ts   扩展清单、命令、CodeLens、装饰、TreeView、状态栏
├── src/core/                         diff、baseline、Git、ReviewSessionService（不依赖 VS Code API）
├── src/test/                         Node 单测与真实扩展宿主集成测试入口
├── media/                            Activity Bar 图标
└── dist/                             打包后的扩展入口（构建生成）
```

数据流：

```text
外部 Agent 写盘
      ↓
IntelliJ VFS 事件 ──(350ms 防抖)──> ReviewSessionService
                                         ├─ 读取磁盘内容
                                         ├─ 与 baseline 做逐行 diff
                                         ├─ 生成 FileReviewState + DiffHunk[]
                                         └─ 通知监听者（切回 EDT）
                                               ├─ EditorDiffDecorationManager（高亮 + inlay 按钮）
                                               ├─ ReviewToolWindowPanel
                                               └─ ReviewStatusBarWidget

Accept(hunk)  → 只更新 baseline（不写文件）
Reject(hunk)  → EDT 上的 WriteCommandAction 写回旧内容 → 重新计算 diff
```

设计要点：

- **精确行模型**：每个行 token 自带换行符，空文件是 0 行；避免把新文件误算成“替换了一个空行”，也保证 CRLF、末尾换行差异可逆。
- **线程边界**：diff 和文件读取可在线程池执行；所有 Swing 更新回到 EDT；所有文件写回都在 EDT 的 undoable write command 内。写失败时保留审阅状态并通过气泡报错。
- **不吞并新改动**：`Accept File`/`Accept All` 只接受已经计算并展示给用户的 snapshot；如果 Agent 又写入了新内容，下一次扫描仍会把它作为新的待审改动，而不会静默吸收。
- **本地持久化**：baseline 存在 IDEA 的项目缓存（`StoragePathMacros.CACHE_FILE`），不写入 VCS 可见的 `.idea/*.xml`。快照按路径保存为字符串，单条上限 1,000,000 字符；每个项目缓存中可能包含源码内容。
- **线程安全**：Review 状态由服务锁保护；Settings 读写同步并返回副本，避免 VCS/缓存保存线程与 VFS 监听线程并发修改 Map。
- **零网络**：代码不包含 HTTP 客户端、Socket 服务或遥测；唯一外部进程调用是本地 `git show HEAD:<path>` 作为 VCS API 的回退。

## 已知限制与边界

这是原型，不是 CatPaw / Review Hub 的完整替代品：

1. **不能识别“是谁改的”**：插件只比较 baseline 与当前文件内容。人工修改、格式化工具或 Agent 的修改都会被跟踪；它不解析 Codex/Claude Code 会话。
2. **只跟踪已经有 baseline 的文件**：自动监听不会递归扫描从未打开、从未同步过 Git、也从未做过 baseline 的未跟踪文件。对于第一次见到且没有 Git 历史的文件，会用当前内容作为 baseline。
3. **不会阻止 Agent 的下一轮写入**：我们不是 Agent host，没有 CatPaw 那种“有未决改动时阻止新对话”的控制力。Agent 再次写入时，diff 会相对 baseline 重新计算；审阅中的中间状态不保证作为独立补丁保存。
4. **容量与忽略规则**：只处理非二进制文件，单文件读取上限 2,000,000 字符；忽略 `.git/`、`.idea/`、`.gradle/`、`node_modules/`、`build/`、`target/`、`out/`、`dist/`、`__pycache__/`、`.kotlin/` 等目录。由于按路径包含关系匹配，项目里名为 `build`/`out` 的源码目录也会被忽略。
5. **持久化上限**：超过 1,000,000 字符的 baseline 只在当前会话内存中保留，重启后不会恢复该文件的待审状态。
6. **Git 首次基线会包含已有未提交工作**：对受 Git 跟踪的文件，首次打开时以 HEAD 为 baseline 是刻意设计；这些改动不一定全部来自 AI。
7. **IDE 版本**：只在 macOS + IntelliJ IDEA CE 2025.1.1.1 实测；未在 Windows/Linux、其他 JetBrains IDE 或 2025.2+ 上验证。
8. **尚未实现的能力**：多文件并排统一 diff、项目树角标、checkpoint 时间线/多级回滚、Agent MCP 反馈、树视图按文件展开 hunk、国际化。
9. **VS Code 扩展的额外边界**：目前只服务第一个工作区文件夹，多根工作区未支持；编辑器内使用 CodeLens/行尾删除预览而非 IntelliJ block inlay；文件监听受 VS Code `files.watcherExclude` 影响；尚未发布到 Visual Studio Marketplace。

## 改过的默认骨架

本目录最初已有一份能编译但未验证的骨架；这次补齐并修正了：

- 命名空间全部从旧个人标识迁移为 `io.github.wfuing.aidiffreview` / `io.github.wfuing.ai-diff-review`；
- diff token 化，修复空文件多算一行、CRLF 与无末尾换行；
- 新文件逐块拒绝到空时删除文件、已删除文件整文件恢复、重命名按删+增正确回滚；
- 重写写回逻辑：所有文件操作在 EDT 的写命令中同步完成，失败不丢状态并给出提示；
- 首次打开使用 Git HEAD、启动时重扫持久 baseline、恢复重命名/删除/新增；
- 修复 Git CLI 回退中 `redirectInput(DISCARD)` 抛异常导致 HEAD 读取永远失败的问题；
- 工具栏状态同步、`NEW/DELETED` 标记、禁用对已删除文件的 Open File、更准确的文案；
- 项目服务状态线程安全、baseline 移出 VCS 可见配置；
- 升级到 Gradle 9 / IntelliJ Platform Gradle Plugin 2.20.1，修复 2025.1 运行沙箱缺失 `nio-fs` 启动参数的问题；
- 新增 25 个自动化测试、Plugin Verifier 校验与完整文档。
- 新增同仓库的 VS Code 扩展（TypeScript），实现外部文件监听、逐 hunk Accept/Reject CodeLens、红色删除预览、侧边栏、状态栏、Git 同步与持久 baseline；15 项核心单测与真实 VS Code 扩展宿主集成测试通过。

## 许可

本项目采用 [MIT License](LICENSE)。IntelliJ 插件与 VS Code 扩展均以 MIT 许可证发布。
