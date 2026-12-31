# Changelog

## 0.1.0 — 2026-12-31

首个本地原型版本。

- 通过 IntelliJ VFS 监听外部文件修改，支持自动记录、Git HEAD 回退和持久 baseline 启动恢复。
- 编辑器内联审阅：绿色新增/修改行、红色删除块、每个 hunk 的 Accept/Reject 按钮。
- 支持逐 hunk、逐文件、全部文件的接受/拒绝；新文件、被删除文件、重命名可正确回滚。
- 增加 Review 工具窗口、状态栏汇总、原生并排 diff、快捷键、设置页与 Tools 菜单动作。
- 工具窗口与状态栏 350 ms 防抖刷新；写回在 EDT 的可撤销写命令中完成，失败时保留状态并提示。
- 构建链升级为 Gradle 9.0.0 + IntelliJ Platform Gradle Plugin 2.20.1，支持 Gradle wrapper。
- 新增 25 个单元/平台集成测试，Plugin Verifier 对 IC-251.25410.129 兼容。
