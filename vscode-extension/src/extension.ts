import * as crypto from 'node:crypto';
import * as path from 'node:path';
import * as vscode from 'vscode';
import { DiffHunk, hunkAnchorLine, stripLineTerminator } from './core/diff';
import {
  FileAdapter,
  FileReviewState,
  GitResolutionNotice,
  ReviewSessionService,
  shortenDeletedPreview,
  totalAddedLines,
  totalDeletedLines
} from './core/reviewSession';

interface FileNode {
  nodeType: 'file';
  state: FileReviewState;
}

interface HunkNode {
  nodeType: 'hunk';
  state: FileReviewState;
  hunk: DiffHunk;
}

type ReviewTreeNode = FileNode | HunkNode;

interface GitNoticeNode {
  nodeType: 'gitNotice';
  notice: GitResolutionNotice;
}

interface GitNoticeFileNode {
  nodeType: 'gitNoticeFile';
  relativePath: string;
  notice: GitResolutionNotice;
}

type ReviewTreeElement = ReviewTreeNode | GitNoticeNode | GitNoticeFileNode;

function isChineseUi(): boolean {
  return vscode.env.language.toLowerCase().startsWith('zh');
}

function t(zh: string, en: string): string {
  return isChineseUi() ? zh : en;
}

class VsCodeFileAdapter implements FileAdapter {
  async writeTextFile(filePath: string, content: string): Promise<boolean> {
    const uri = vscode.Uri.file(filePath);
    const openDocument = vscode.workspace.textDocuments.find(
      (document) => document.uri.scheme === 'file' && document.uri.fsPath === filePath && !document.isClosed
    );
    try {
      if (openDocument) {
        const edit = new vscode.WorkspaceEdit();
        const fullRange = new vscode.Range(
          openDocument.positionAt(0),
          openDocument.positionAt(openDocument.getText().length)
        );
        edit.replace(uri, fullRange, content);
        if (!(await vscode.workspace.applyEdit(edit))) {
          return false;
        }
        return openDocument.isDirty ? await openDocument.save() : true;
      }
      await vscode.workspace.fs.writeFile(uri, Buffer.from(content, 'utf8'));
      return true;
    } catch {
      return false;
    }
  }

  async deleteFile(filePath: string): Promise<boolean> {
    const uri = vscode.Uri.file(filePath);
    try {
      await vscode.workspace.fs.delete(uri, { recursive: false, useTrash: false });
      return true;
    } catch {
      // Deleting an already-missing new file is a successful rejection.
      try {
        await vscode.workspace.fs.stat(uri);
        return false;
      } catch {
        return true;
      }
    }
  }

  async restoreDeletedFile(filePath: string, content: string): Promise<boolean> {
    try {
      const uri = vscode.Uri.file(filePath);
      await vscode.workspace.fs.createDirectory(vscode.Uri.file(path.dirname(filePath)));
      await vscode.workspace.fs.writeFile(uri, Buffer.from(content, 'utf8'));
      return true;
    } catch {
      return false;
    }
  }
}

class HunkCodeLensProvider implements vscode.CodeLensProvider {
  constructor(
    private readonly owner: AgentDiffExtension,
    private readonly emitter: vscode.EventEmitter<void>
  ) {}

  get onDidChangeCodeLenses(): vscode.Event<void> {
    return this.emitter.event;
  }

  provideCodeLenses(document: vscode.TextDocument): vscode.CodeLens[] {
    if (!this.owner.overlayEnabled || document.uri.scheme !== 'file') {
      return [];
    }
    const state = this.owner.getService()?.getStateForPath(document.uri.fsPath);
    if (!state) {
      return [];
    }
    const lenses: vscode.CodeLens[] = [];
    const lineCount = Math.max(1, document.lineCount);
    const top = new vscode.Range(0, 0, 0, 0);
    lenses.push(
      new vscode.CodeLens(top, {
        title: `$(save-all) ${t('确认保存此文件', 'Confirm & Save File')}`,
        command: 'agentDiffReview.acceptFile',
        arguments: [state.filePath],
        tooltip: t('保留此文件的所有改动，并把当前内容确认为新的 baseline', 'Keep this file and advance its baseline')
      }),
      new vscode.CodeLens(top, {
        title: `$(discard) ${t('取消此文件更改', 'Cancel File Changes')}`,
        command: 'agentDiffReview.rejectFile',
        arguments: [state.filePath],
        tooltip: t('把此文件的待确认改动恢复到 baseline', 'Restore this file to its baseline')
      })
    );
    for (const hunk of state.hunks) {
      const line = Math.min(hunkAnchorLine(hunk, lineCount), lineCount - 1);
      const range = new vscode.Range(line, 0, line, 0);
      const added = hunk.addedLines.length;
      const deleted = hunk.deletedLines.length;
      const preview = shortenDeletedPreview(hunk.deletedLines, 70);
      const summary = preview
        ? `$(diff) Agent Change +${added} -${deleted}  $(remove) ${preview}`
        : `$(diff) Agent Change +${added} -${deleted}`;
      lenses.push(
        new vscode.CodeLens(range, {
          title: summary,
          command: 'agentDiffReview.showHunkActions',
          arguments: [state.filePath, hunk.index],
          tooltip: t('打开此改动块的操作菜单', 'Open actions for this agent change')
        }),
        new vscode.CodeLens(range, {
          title: `$(check) ${t('确认保存', 'Confirm & Save')}`,
          command: 'agentDiffReview.acceptHunk',
          arguments: [state.filePath, hunk.index],
          tooltip: t('保留此改动块，并把当前内容确认为新的 baseline', 'Keep this hunk and advance the baseline')
        }),
        new vscode.CodeLens(range, {
          title: `$(close) ${t('取消', 'Cancel')}`,
          command: 'agentDiffReview.rejectHunk',
          arguments: [state.filePath, hunk.index],
          tooltip: t('取消并恢复此改动块', 'Restore this hunk from the baseline')
        })
      );
    }
    return lenses;
  }
}

class ReviewTreeProvider implements vscode.TreeDataProvider<ReviewTreeElement> {
  private readonly emitter = new vscode.EventEmitter<ReviewTreeElement | undefined | void>();
  readonly onDidChangeTreeData = this.emitter.event;

  constructor(private readonly owner: AgentDiffExtension) {}

  refresh(): void {
    this.emitter.fire();
  }

  getTreeItem(element: ReviewTreeElement): vscode.TreeItem {
    if (element.nodeType === 'gitNotice') {
      const item = new vscode.TreeItem(
        t('已与 Git 同步', 'Synced from Git'),
        vscode.TreeItemCollapsibleState.Expanded
      );
      item.description = t(`${element.notice.files.length} 个文件已合并确认`, `${element.notice.files.length} merged & confirmed`);
      item.tooltip = t(
        `检测到 Git 提交/合并，以下改动已自动确认，不再留在待审阅队列：\n${element.notice.files.join('、')}`,
        `Git commit/merge detected. These changes were confirmed automatically:\n${element.notice.files.join(', ')}`
      );
      item.iconPath = new vscode.ThemeIcon('checklist', new vscode.ThemeColor('gitDecoration.addedResourceForeground'));
      item.contextValue = 'gitNotice';
      item.id = `gitNotice:${element.notice.timestamp}`;
      return item;
    }
    if (element.nodeType === 'gitNoticeFile') {
      const item = new vscode.TreeItem(element.relativePath, vscode.TreeItemCollapsibleState.None);
      item.description = t('已提交/合并', 'committed / merged');
      item.tooltip = t(
        `${element.relativePath} 已进入 Git HEAD 并自动确认。`,
        `${element.relativePath} is now part of Git HEAD and was auto-confirmed.`
      );
      item.iconPath = new vscode.ThemeIcon('pass-filled', new vscode.ThemeColor('gitDecoration.addedResourceForeground'));
      item.contextValue = 'gitNoticeFile';
      item.id = `gitNoticeFile:${element.notice.timestamp}:${element.relativePath}`;
      return item;
    }
    if (element.nodeType === 'file') {
      const { state } = element;
      const item = new vscode.TreeItem(
        state.relativePath,
        state.hunks.length > 0 ? vscode.TreeItemCollapsibleState.Expanded : vscode.TreeItemCollapsibleState.None
      );
      const zh = isChineseUi();
      const tag =
        state.changeKind === 'added'
          ? t('新文件 ', 'NEW ')
          : state.changeKind === 'deleted'
            ? t('已删除 ', 'DELETED ')
            : t('待确认 ', '');
      item.description = `${tag}+${totalAddedLines(state)} -${totalDeletedLines(state)}${zh ? ` · ${state.hunks.length} 处` : ''}`;
      item.tooltip = new vscode.MarkdownString(
        t(
          `**${state.relativePath}**\n\n这是一个等待你确认保存或取消的 Agent 文件改动，共 ${state.hunks.length} 处。\n\n展开后可逐个改动块处理，或使用右上角操作。`,
          `**${state.relativePath}**\n\n${state.hunks.length} pending agent change(s). Expand to confirm or cancel each hunk.`
        )
      );
      item.iconPath = new vscode.ThemeIcon(
        state.changeKind === 'added' ? 'diff-added' : state.changeKind === 'deleted' ? 'diff-removed' : 'diff-modified',
        new vscode.ThemeColor(
          state.changeKind === 'added'
            ? 'gitDecoration.addedResourceForeground'
            : state.changeKind === 'deleted'
              ? 'gitDecoration.deletedResourceForeground'
              : 'gitDecoration.modifiedResourceForeground'
        )
      );
      item.contextValue = 'file';
      item.id = `file:${state.filePath}`;
      item.command = {
        command: 'agentDiffReview.openFile',
        title: t('打开文件', 'Open File'),
        arguments: [element]
      };
      return item;
    }
    const { state, hunk } = element;
    const zh = isChineseUi();
    const item = new vscode.TreeItem(
      `${t('改动', 'Hunk')} ${hunk.index + 1}  ·  +${hunk.addedLines.length} -${hunk.deletedLines.length}`,
      vscode.TreeItemCollapsibleState.None
    );
    const preview = shortenDeletedPreview(hunk.deletedLines, 60);
    item.description = preview
      ? t(`原内容: ${preview}`, `was: ${preview}`)
      : t(`新增 ${hunk.addedLines.length} 行`, `${hunk.addedLines.length} added line(s)`);
    const tooltip = new vscode.MarkdownString();
    tooltip.appendMarkdown(`**${state.relativePath} — ${t('改动', 'Hunk')} ${hunk.index + 1}**\n\n`);
    if (hunk.deletedLines.length > 0) {
      tooltip.appendText(zh ? '原内容（取消此改动时会恢复）：\n' : 'Removed (restored when cancelled):\n');
      for (const line of hunk.deletedLines) {
        tooltip.appendText(`- ${stripLineTerminator(line)}\n`);
      }
    }
    if (hunk.addedLines.length > 0) {
      tooltip.appendText(zh ? '\n新增内容（确认保存时会保留）：\n' : '\nAdded (kept when confirmed):\n');
      for (const line of hunk.addedLines) {
        tooltip.appendText(`+ ${stripLineTerminator(line)}\n`);
      }
    }
    item.tooltip = tooltip;
    item.iconPath = new vscode.ThemeIcon('sparkle', new vscode.ThemeColor('textLink.foreground'));
    item.contextValue = 'hunk';
    item.id = `hunk:${state.filePath}:${hunk.index}`;
    item.command = {
      command: 'agentDiffReview.openDiff',
      title: t('打开并排对比', 'Open Side-by-Side Diff'),
      arguments: [element.state.filePath]
    };
    return item;
  }

  getChildren(element?: ReviewTreeElement): ReviewTreeElement[] {
    const service = this.owner.getService();
    if (!service) {
      return [];
    }
    if (!element) {
      const nodes: ReviewTreeElement[] = [];
      const notice = service.getLastGitResolution();
      if (notice && notice.files.length > 0) {
        nodes.push({ nodeType: 'gitNotice', notice });
      }
      nodes.push(...service.getReviewStates().map((state): ReviewTreeElement => ({ nodeType: 'file', state })));
      return nodes;
    }
    if (element.nodeType === 'gitNotice') {
      return element.notice.files.map((relativePath): ReviewTreeElement => ({
        nodeType: 'gitNoticeFile',
        relativePath,
        notice: element.notice
      }));
    }
    if (element.nodeType === 'file') {
      return element.state.hunks.map((hunk) => ({ nodeType: 'hunk', state: element.state, hunk }));
    }
    return [];
  }
}

class AgentDiffExtension implements vscode.Disposable {
  private readonly disposables: vscode.Disposable[] = [];
  private readonly workspaceDisposables: vscode.Disposable[] = [];
  private readonly codeLensEmitter = new vscode.EventEmitter<void>();
  private readonly treeProvider: ReviewTreeProvider;
  private readonly statusBar: vscode.StatusBarItem;
  private readonly addedDecoration: vscode.TextEditorDecorationType;
  private readonly deletedDecoration: vscode.TextEditorDecorationType;
  private service: ReviewSessionService | undefined;
  private workspaceRoot: string | undefined;
  private uiTimer: NodeJS.Timeout | undefined;
  private lastNotifiedGitTimestamp = 0;
  overlayEnabled = true;

  constructor(private readonly context: vscode.ExtensionContext) {
    this.treeProvider = new ReviewTreeProvider(this);
    this.statusBar = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Right, 100);
    this.statusBar.command = 'workbench.view.extension.agentDiffReview';
    this.statusBar.name = 'Agent Diff Review';
    this.addedDecoration = vscode.window.createTextEditorDecorationType({
      isWholeLine: true,
      backgroundColor: new vscode.ThemeColor('diffEditor.insertedTextBackground'),
      overviewRulerColor: new vscode.ThemeColor('editorOverviewRuler.addedForeground'),
      overviewRulerLane: vscode.OverviewRulerLane.Left
    });
    this.deletedDecoration = vscode.window.createTextEditorDecorationType({
      after: {
        color: new vscode.ThemeColor('gitDecoration.deletedResourceForeground'),
        backgroundColor: new vscode.ThemeColor('diffEditor.removedTextBackground'),
        fontStyle: 'italic',
        margin: '0 0 0 1.5em'
      },
      overviewRulerColor: new vscode.ThemeColor('editorOverviewRuler.deletedForeground'),
      overviewRulerLane: vscode.OverviewRulerLane.Right
    });
    this.disposables.push(
      this.addedDecoration,
      this.deletedDecoration,
      this.statusBar,
      this.codeLensEmitter,
      vscode.window.registerTreeDataProvider('agentDiffReview.files', this.treeProvider),
      vscode.languages.registerCodeLensProvider({ scheme: 'file' }, new HunkCodeLensProvider(this, this.codeLensEmitter))
    );
    this.registerCommands();
    this.registerGlobalListeners();
    this.setupWorkspace();
  }

  getService(): ReviewSessionService | undefined {
    return this.service;
  }

  private registerCommand(command: string, handler: (...args: unknown[]) => unknown): void {
    this.disposables.push(vscode.commands.registerCommand(command, handler));
  }

  private registerCommands(): void {
    this.registerCommand('agentDiffReview.acceptHunk', async (arg, hunkIndex) => {
      const target = this.resolveHunkTarget(arg, hunkIndex);
      if (!target || !this.service) {
        void vscode.window.showWarningMessage('Agent Diff Review: no pending hunk at the caret.');
        return;
      }
      const liveDocument = this.findOpenDocument(target.filePath);
      if (liveDocument && this.service.getStateForPath(target.filePath)?.currentContent !== liveDocument.getText()) {
        this.service.updateDraftContent(target.filePath, liveDocument.getText());
        void vscode.window.showWarningMessage(
          t('文件内容已变化，审阅列表已刷新，请重新点击“确认保存”。', 'File content changed. The review list was refreshed; click Confirm & Save again.')
        );
        return;
      }
      if (!(await this.saveOpenDocument(target.filePath))) {
        void vscode.window.showErrorMessage('Agent Diff Review could not save the edited file.');
        return;
      }
      if (!this.service.acceptHunk(target.filePath, target.hunkIndex)) {
        void vscode.window.showWarningMessage('Agent Diff Review: that hunk is no longer pending.');
      } else {
        vscode.window.setStatusBarMessage(t('Agent Diff Review：已确认保存此改动块。', 'Agent Diff Review: hunk saved to baseline.'), 1800);
      }
    });
    this.registerCommand('agentDiffReview.rejectHunk', async (arg, hunkIndex) => {
      const target = this.resolveHunkTarget(arg, hunkIndex);
      if (!target || !this.service) {
        void vscode.window.showWarningMessage('Agent Diff Review: no pending hunk at the caret.');
        return;
      }
      const ok = await this.service.rejectHunk(target.filePath, target.hunkIndex);
      if (!ok) {
        void vscode.window.showErrorMessage('Agent Diff Review could not reject that hunk. The file may be read-only or changed by another process.');
      } else {
        vscode.window.setStatusBarMessage(t('Agent Diff Review：已取消并恢复此改动块。', 'Agent Diff Review: hunk restored from baseline.'), 1800);
      }
    });
    this.registerCommand('agentDiffReview.acceptFile', async (arg) => {
      const filePath = this.resolveFileTarget(arg);
      if (!filePath || !this.service) {
        void vscode.window.showWarningMessage('Agent Diff Review: no pending changes for that file.');
        return;
      }
      if (!(await this.saveOpenDocument(filePath))) {
        void vscode.window.showErrorMessage('Agent Diff Review could not save the edited file.');
        return;
      }
      if (!this.service.acceptFile(filePath)) {
        void vscode.window.showWarningMessage('Agent Diff Review: no pending changes for that file.');
      } else {
        vscode.window.setStatusBarMessage(t('Agent Diff Review：已确认保存此文件。', 'Agent Diff Review: file saved to baseline.'), 1800);
      }
    });
    this.registerCommand('agentDiffReview.rejectFile', async (arg) => {
      const filePath = this.resolveFileTarget(arg);
      if (!filePath || !this.service) {
        void vscode.window.showWarningMessage('Agent Diff Review: no pending changes for that file.');
        return;
      }
      const ok = await this.service.rejectFile(filePath);
      if (!ok) {
        void vscode.window.showErrorMessage('Agent Diff Review could not reject that file.');
      } else {
        vscode.window.setStatusBarMessage(t('Agent Diff Review：已取消并恢复此文件。', 'Agent Diff Review: file restored from baseline.'), 1800);
      }
    });
    this.registerCommand('agentDiffReview.acceptAll', async () => {
      if (!this.service) {
        return;
      }
      if (!(await this.saveReviewedOpenDocuments())) {
        void vscode.window.showErrorMessage('Agent Diff Review could not save all edited files.');
        return;
      }
      if (!this.service.acceptAll()) {
        vscode.window.setStatusBarMessage('Agent Diff Review: no pending changes.', 2500);
      } else {
        vscode.window.setStatusBarMessage(t('Agent Diff Review：已确认保存全部待确认改动。', 'Agent Diff Review: all pending changes saved to baseline.'), 1800);
      }
    });
    this.registerCommand('agentDiffReview.rejectAll', async () => {
      if (!this.service) {
        return;
      }
      const ok = await this.service.rejectAll();
      if (!ok) {
        void vscode.window.showWarningMessage('Agent Diff Review: nothing to reject or a write failed.');
      } else {
        vscode.window.setStatusBarMessage(t('Agent Diff Review：已取消并恢复全部待确认改动。', 'Agent Diff Review: all pending changes restored.'), 1800);
      }
    });
    this.registerCommand('agentDiffReview.syncGit', async () => {
      if (!this.service) {
        void vscode.window.showWarningMessage('Agent Diff Review: open a folder first.');
        return;
      }
      await vscode.window.withProgress(
        {
          location: vscode.ProgressLocation.Notification,
          title: 'Agent Diff Review: reading uncommitted Git changes…'
        },
        async () => this.service?.syncFromGit()
      );
      const count = this.service.getReviewStates().length;
      vscode.window.setStatusBarMessage(
        count > 0
          ? `Agent Diff Review: loaded ${count} pending file(s) from Git.`
          : 'Agent Diff Review: no uncommitted Git changes found.',
        3500
      );
    });
    this.registerCommand('agentDiffReview.checkpoint', async () => {
      if (!this.service) {
        return;
      }
      await this.service.captureCheckpoint();
      await this.service.flushPersistence();
      vscode.window.setStatusBarMessage('Agent Diff Review: checkpoint saved. Known files are now the baseline.', 3500);
    });
    this.registerCommand('agentDiffReview.refresh', async () => {
      if (!this.service) {
        return;
      }
      await this.service.flushPendingChanges();
      this.service.refreshTrackedFiles();
      await this.service.flushPendingChanges();
    });
    this.registerCommand('agentDiffReview.openDiff', async (arg) => {
      const filePath = this.resolveFileTarget(arg);
      if (filePath) {
        await this.openDiff(filePath);
      }
    });
    this.registerCommand('agentDiffReview.openFile', async (arg) => {
      const filePath = this.resolveFileTarget(arg);
      if (filePath) {
        await this.openFile(filePath);
      }
    });
    this.registerCommand('agentDiffReview.toggleOverlay', async () => {
      const next = !this.overlayEnabled;
      const target = vscode.workspace.workspaceFolders ? vscode.ConfigurationTarget.Workspace : vscode.ConfigurationTarget.Global;
      await vscode.workspace.getConfiguration('agentDiffReview').update('inlineOverlayEnabled', next, target);
      this.overlayEnabled = next;
      this.refreshUi();
      vscode.window.setStatusBarMessage(
        next ? 'Agent Diff Review: inline overlay enabled.' : 'Agent Diff Review: inline overlay hidden.',
        2500
      );
    });
    this.registerCommand('agentDiffReview.showHunkActions', async (arg, hunkIndex) => {
      const target = this.resolveHunkTarget(arg, hunkIndex);
      if (!target) {
        return;
      }
      const picked = await vscode.window.showQuickPick(
        [
          { label: '$(check) Accept Hunk', action: 'acceptHunk' },
          { label: '$(close) Reject Hunk', action: 'rejectHunk' },
          { label: '$(diff) Open Side-by-Side Diff', action: 'openDiff' }
        ],
        { placeHolder: 'Agent Diff Review — choose an action for this hunk' }
      );
      if (!picked) {
        return;
      }
      if (picked.action === 'openDiff') {
        await this.openDiff(target.filePath);
      } else {
        await vscode.commands.executeCommand(`agentDiffReview.${picked.action}`, target.filePath, target.hunkIndex);
      }
    });
    this.registerCommand('agentDiffReview.prevHunk', () => this.navigateHunk(-1));
    this.registerCommand('agentDiffReview.nextHunk', () => this.navigateHunk(1));
  }

  private registerGlobalListeners(): void {
    this.disposables.push(
      vscode.workspace.onDidOpenTextDocument((document) => void this.captureOpenedDocument(document)),
      vscode.workspace.onDidChangeTextDocument((event) => {
        if (event.document.uri.scheme === 'file' && event.contentChanges.length > 0) {
          this.service?.updateDraftContent(event.document.uri.fsPath, event.document.getText());
        }
      }),
      vscode.window.onDidChangeVisibleTextEditors(() => this.refreshDecorations()),
      vscode.window.onDidChangeActiveTextEditor(() => this.scheduleUiRefresh()),
      vscode.workspace.onDidChangeConfiguration((event) => {
        if (event.affectsConfiguration('agentDiffReview')) {
          this.applyConfiguration();
        }
      }),
      vscode.workspace.onDidChangeWorkspaceFolders(() => this.setupWorkspace())
    );
  }

  private setupWorkspace(): void {
    for (const disposable of this.workspaceDisposables.splice(0)) {
      disposable.dispose();
    }
    this.service?.dispose();
    this.service = undefined;
    this.workspaceRoot = vscode.workspace.workspaceFolders?.[0]?.uri.fsPath;
    if (!this.workspaceRoot) {
      this.refreshUi();
      return;
    }
    const config = vscode.workspace.getConfiguration('agentDiffReview', vscode.Uri.file(this.workspaceRoot));
    this.overlayEnabled = config.get<boolean>('inlineOverlayEnabled', true);
    const rootHash = crypto.createHash('sha1').update(this.workspaceRoot).digest('hex');
    const storageDir = path.join(this.context.globalStorageUri.fsPath, 'workspaces', rootHash);
    this.service = new ReviewSessionService({
      rootPath: this.workspaceRoot,
      storageDir,
      watchExternalChanges: config.get<boolean>('watchExternalChanges', true),
      useGitBaselineFallback: config.get<boolean>('useGitBaselineFallback', true),
      adapter: new VsCodeFileAdapter(),
      gitPollIntervalMs: 2500
    });
    this.workspaceDisposables.push(
      this.service.onDidChange(() => this.handleServiceChange())
    );
    const watcher = vscode.workspace.createFileSystemWatcher('**/*');
    this.workspaceDisposables.push(
      watcher,
      watcher.onDidChange((uri) => {
        if (uri.scheme === 'file') {
          this.service?.markFileChanged(uri.fsPath);
        }
      }),
      watcher.onDidCreate((uri) => {
        if (uri.scheme === 'file') {
          this.service?.markFileCreated(uri.fsPath);
        }
      }),
      watcher.onDidDelete((uri) => {
        if (uri.scheme === 'file') {
          this.service?.markFileDeleted(uri.fsPath);
        }
      })
    );
    for (const document of vscode.workspace.textDocuments) {
      void this.captureOpenedDocument(document);
    }
    this.service.rescanTrackedFiles();
    this.refreshUi();
  }

  private handleServiceChange(): void {
    const notice = this.service?.getLastGitResolution();
    if (notice && notice.timestamp !== this.lastNotifiedGitTimestamp) {
      this.lastNotifiedGitTimestamp = notice.timestamp;
      const names = notice.files.join(isChineseUi() ? '、' : ', ');
      const summary = names.length > 220 ? `${names.slice(0, 219)}…` : names;
      void vscode.window.showInformationMessage(
        t(
          `已与 Git 同步：${notice.files.length} 个文件已提交/合并并自动确认，不再待审阅。\n${summary}`,
          `Synced with Git: ${notice.files.length} committed/merged file(s) were auto-confirmed and removed from review.\n${summary}`
        )
      );
    }
    this.scheduleUiRefresh();
  }

  private applyConfiguration(): void {
    if (!this.workspaceRoot) {
      return;
    }
    const config = vscode.workspace.getConfiguration('agentDiffReview', vscode.Uri.file(this.workspaceRoot));
    const wasWatching = this.service?.getOptions().watchExternalChanges ?? true;
    this.overlayEnabled = config.get<boolean>('inlineOverlayEnabled', true);
    this.service?.setOptions({
      watchExternalChanges: config.get<boolean>('watchExternalChanges', true),
      useGitBaselineFallback: config.get<boolean>('useGitBaselineFallback', true)
    });
    if (!wasWatching && this.service?.getOptions().watchExternalChanges) {
      this.service.rescanTrackedFiles();
    }
    this.refreshUi();
  }

  private async captureOpenedDocument(document: vscode.TextDocument): Promise<void> {
    if (document.uri.scheme !== 'file' || !this.service) {
      return;
    }
    await this.service.captureBaselineIfAbsent(document.uri.fsPath, document.getText());
  }

  private scheduleUiRefresh(): void {
    if (this.uiTimer) {
      return;
    }
    this.uiTimer = setTimeout(() => {
      this.uiTimer = undefined;
      this.refreshUi();
    }, 25);
    this.uiTimer.unref?.();
  }

  private refreshUi(): void {
    this.codeLensEmitter.fire();
    this.treeProvider.refresh();
    this.refreshDecorations();
    this.updateStatusBar();
    const active = vscode.window.activeTextEditor;
    const hasPendingForActiveFile = Boolean(
      active && this.service?.getStateForPath(active.document.uri.fsPath)
    );
    void vscode.commands.executeCommand('setContext', 'agentDiffReview.hasPendingForActiveFile', hasPendingForActiveFile);
  }

  private updateStatusBar(): void {
    if (!this.service) {
      this.statusBar.text = '$(diff) Agent Diff';
      this.statusBar.tooltip = 'Agent Diff Review: open a folder to start reviewing agent changes.';
      this.statusBar.show();
      return;
    }
    const states = this.service.getReviewStates();
    if (states.length === 0) {
      this.statusBar.text = '$(diff) Agent Diff';
      this.statusBar.tooltip = 'No pending agent changes. Click to open Agent Diff Review.';
    } else {
      const added = states.reduce((sum, state) => sum + totalAddedLines(state), 0);
      const deleted = states.reduce((sum, state) => sum + totalDeletedLines(state), 0);
      this.statusBar.text = `$(diff) Agent Diff: ${states.length} files (+${added} -${deleted})`;
      this.statusBar.tooltip = 'Pending agent changes. Click to open Agent Diff Review.';
    }
    this.statusBar.show();
  }

  private refreshDecorations(): void {
    const service = this.service;
    for (const editor of vscode.window.visibleTextEditors) {
      if (editor.document.uri.scheme !== 'file') {
        continue;
      }
      const state = this.overlayEnabled ? service?.getStateForPath(editor.document.uri.fsPath) : undefined;
      if (!state) {
        editor.setDecorations(this.addedDecoration, []);
        editor.setDecorations(this.deletedDecoration, []);
        continue;
      }
      const document = editor.document;
      const lineCount = Math.max(1, document.lineCount);
      const addedOptions: vscode.DecorationOptions[] = [];
      const deletedOptions: vscode.DecorationOptions[] = [];
      for (const hunk of state.hunks) {
        if (hunk.currentEndLine > hunk.currentStartLine) {
          const startLine = Math.max(0, Math.min(hunk.currentStartLine, lineCount - 1));
          const endLine = Math.max(startLine + 1, Math.min(hunk.currentEndLine, lineCount));
          addedOptions.push({
            range: new vscode.Range(startLine, 0, endLine - 1, document.lineAt(endLine - 1).text.length),
            hoverMessage: new vscode.MarkdownString(
              `**Agent added/modified ${hunk.addedLines.length} line(s)**`
            )
          });
        }
        if (hunk.deletedLines.length > 0) {
          const anchor = Math.min(hunkAnchorLine(hunk, lineCount), lineCount - 1);
          const line = document.lineAt(anchor);
          const preview = shortenDeletedPreview(hunk.deletedLines, 140);
          const hover = new vscode.MarkdownString();
          hover.appendMarkdown('**Agent removed baseline line(s):**\n\n');
          for (const deletedLine of hunk.deletedLines) {
            hover.appendText(`- ${stripLineTerminator(deletedLine)}\n`);
          }
          deletedOptions.push({
            range: new vscode.Range(anchor, 0, anchor, line.text.length),
            hoverMessage: hover,
            renderOptions: {
              after: {
                contentText: `  − ${preview}`,
                color: new vscode.ThemeColor('gitDecoration.deletedResourceForeground'),
                backgroundColor: new vscode.ThemeColor('diffEditor.removedTextBackground'),
                fontStyle: 'italic',
                margin: '0 0 0 1.2em'
              }
            }
          });
        }
      }
      editor.setDecorations(this.addedDecoration, addedOptions);
      editor.setDecorations(this.deletedDecoration, deletedOptions);
    }
  }

  private resolveFileTarget(arg: unknown): string | undefined {
    if (typeof arg === 'string' && arg.length > 0) {
      return arg;
    }
    if (arg && typeof arg === 'object' && 'nodeType' in arg && 'state' in arg) {
      const node = arg as ReviewTreeNode;
      return node.state.filePath;
    }
    return vscode.window.activeTextEditor?.document.uri.fsPath;
  }

  private findOpenDocument(filePath: string): vscode.TextDocument | undefined {
    return vscode.workspace.textDocuments.find(
      (document) => document.uri.scheme === 'file' && document.uri.fsPath === filePath && !document.isClosed
    );
  }

  /**
   * Copies live editor text into the review state (including unsaved manual edits), then saves the
   * document when Confirm & Save is clicked.
   */
  private async saveOpenDocument(filePath: string): Promise<boolean> {
    const document = this.findOpenDocument(filePath);
    if (!document) {
      return true;
    }
    this.service?.updateDraftContent(filePath, document.getText());
    if (!document.isDirty) {
      return true;
    }
    try {
      return await document.save();
    } catch {
      return false;
    }
  }

  private async saveReviewedOpenDocuments(): Promise<boolean> {
    if (!this.service) {
      return false;
    }
    for (const document of [...vscode.workspace.textDocuments]) {
      if (document.uri.scheme !== 'file') {
        continue;
      }
      this.service.updateDraftContent(document.uri.fsPath, document.getText());
      if (this.service.getStateForPath(document.uri.fsPath) && !(await this.saveOpenDocument(document.uri.fsPath))) {
        return false;
      }
    }
    return true;
  }

  private resolveHunkTarget(arg: unknown, hunkIndex: unknown): { filePath: string; hunkIndex: number } | undefined {
    if (typeof arg === 'string' && typeof hunkIndex === 'number') {
      return { filePath: arg, hunkIndex };
    }
    if (arg && typeof arg === 'object' && 'nodeType' in arg && 'state' in arg) {
      const node = arg as ReviewTreeNode;
      if (node.nodeType === 'hunk') {
        return { filePath: node.state.filePath, hunkIndex: node.hunk.index };
      }
      const first = node.state.hunks[0];
      return first ? { filePath: node.state.filePath, hunkIndex: first.index } : undefined;
    }
    const editor = vscode.window.activeTextEditor;
    if (!editor || !this.service || editor.document.uri.scheme !== 'file') {
      return undefined;
    }
    const line = editor.selection.active.line;
    const hunk = this.service.findHunkAtLine(editor.document.uri.fsPath, line);
    return hunk ? { filePath: editor.document.uri.fsPath, hunkIndex: hunk.index } : undefined;
  }

  private async navigateHunk(direction: 1 | -1): Promise<void> {
    const editor = vscode.window.activeTextEditor;
    if (!editor || !this.service || editor.document.uri.scheme !== 'file') {
      return;
    }
    const hunk = this.service.findAdjacentHunk(editor.document.uri.fsPath, editor.selection.active.line, direction);
    if (!hunk) {
      return;
    }
    const line = Math.min(hunk.currentStartLine, Math.max(0, editor.document.lineCount - 1));
    const position = new vscode.Position(line, 0);
    editor.selection = new vscode.Selection(position, position);
    editor.revealRange(new vscode.Range(position, position), vscode.TextEditorRevealType.InCenter);
  }

  private async openDiff(filePath: string): Promise<void> {
    const state = this.service?.getStateForPath(filePath);
    if (!state) {
      void vscode.window.showWarningMessage('Agent Diff Review: no pending diff for that file.');
      return;
    }
    let language = 'plaintext';
    try {
      language = (await vscode.workspace.openTextDocument(vscode.Uri.file(filePath))).languageId;
    } catch {
      // New/deleted files fall back to plain text.
    }
    const [left, right] = await Promise.all([
      vscode.workspace.openTextDocument({ content: state.baselineContent, language }),
      vscode.workspace.openTextDocument({ content: state.currentContent, language })
    ]);
    await vscode.commands.executeCommand(
      'vscode.diff',
      left.uri,
      right.uri,
      `Agent Diff Review: ${state.relativePath}`,
      { preview: true }
    );
  }

  private async openFile(filePath: string): Promise<void> {
    const state = this.service?.getStateForPath(filePath);
    if (!state) {
      await this.openDiff(filePath);
      return;
    }
    if (state.changeKind === 'deleted') {
      await this.openDiff(filePath);
      return;
    }
    try {
      const document = await vscode.workspace.openTextDocument(vscode.Uri.file(filePath));
      const editor = await vscode.window.showTextDocument(document, { preview: false });
      const line = Math.min(state.hunks[0]?.currentStartLine ?? 0, Math.max(0, document.lineCount - 1));
      const position = new vscode.Position(line, 0);
      editor.selection = new vscode.Selection(position, position);
      editor.revealRange(new vscode.Range(position, position), vscode.TextEditorRevealType.InCenter);
    } catch {
      await this.openDiff(filePath);
    }
  }

  dispose(): void {
    if (this.uiTimer) {
      clearTimeout(this.uiTimer);
      this.uiTimer = undefined;
    }
    for (const disposable of this.workspaceDisposables.splice(0)) {
      disposable.dispose();
    }
    this.service?.dispose();
    this.service = undefined;
    for (const disposable of this.disposables.splice(0)) {
      disposable.dispose();
    }
  }
}

let extensionInstance: AgentDiffExtension | undefined;

export interface AgentDiffReviewApi {
  getService(): ReviewSessionService | undefined;
}

export function activate(context: vscode.ExtensionContext): AgentDiffReviewApi {
  extensionInstance = new AgentDiffExtension(context);
  context.subscriptions.push(extensionInstance);
  return {
    getService: () => extensionInstance?.getService()
  };
}

export function deactivate(): void {
  extensionInstance?.dispose();
  extensionInstance = undefined;
}
