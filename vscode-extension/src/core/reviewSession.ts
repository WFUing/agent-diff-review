import { promises as fs, existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import * as path from 'node:path';
import {
  acceptHunk,
  computeHunks,
  DiffHunk,
  hunkContainsCurrentLine,
  rejectHunk,
  stripLineTerminator
} from './diff';
import { collectGitChanges, isTrackedAtHead, readGitHead, readGitHeadSha } from './git';
import {
  isIgnoredPath,
  isInsideProject,
  isProbablyText,
  MAX_PERSISTED_BASELINE_CHARS,
  MAX_TRACKED_FILE_CHARS,
  relativize
} from './pathUtils';

export type ChangeKind = 'modified' | 'added' | 'deleted';

export interface FileReviewState {
  filePath: string;
  relativePath: string;
  changeKind: ChangeKind;
  baselineContent: string;
  currentContent: string;
  hunks: DiffHunk[];
  lastUpdatedAt: number;
  externalChangeDetected: boolean;
}

export interface GitResolutionNotice {
  commit: string;
  files: string[];
  resolved: GitResolvedFile[];
  timestamp: number;
}

export interface GitResolvedFile {
  relativePath: string;
  lineRanges: string[];
  addedLines: number;
  deletedLines: number;
  remainingHunks: number;
}

export interface FileAdapter {
  writeTextFile(filePath: string, content: string): Promise<boolean>;
  deleteFile(filePath: string): Promise<boolean>;
  restoreDeletedFile(filePath: string, content: string): Promise<boolean>;
}

export class NodeFileAdapter implements FileAdapter {
  async writeTextFile(filePath: string, content: string): Promise<boolean> {
    try {
      await fs.mkdir(path.dirname(filePath), { recursive: true });
      await fs.writeFile(filePath, content, 'utf8');
      return true;
    } catch {
      return false;
    }
  }

  async deleteFile(filePath: string): Promise<boolean> {
    try {
      await fs.rm(filePath, { force: true });
      return true;
    } catch {
      return false;
    }
  }

  async restoreDeletedFile(filePath: string, content: string): Promise<boolean> {
    return this.writeTextFile(filePath, content);
  }
}

export interface ReviewSessionOptions {
  rootPath: string;
  storageDir: string;
  watchExternalChanges?: boolean;
  useGitBaselineFallback?: boolean;
  adapter?: FileAdapter;
  debounceMs?: number;
  /** Enables automatic Git commit/merge reconciliation when greater than zero. */
  gitPollIntervalMs?: number;
}

export interface DisposableListener {
  dispose(): void;
}

export function totalAddedLines(state: FileReviewState): number {
  return state.hunks.reduce((sum, hunk) => sum + hunk.addedLines.length, 0);
}

export function totalDeletedLines(state: FileReviewState): number {
  return state.hunks.reduce((sum, hunk) => sum + hunk.deletedLines.length, 0);
}

export class ReviewSessionService {
  readonly rootPath: string;
  readonly storageDir: string;
  private readonly baselinesFile: string;
  private readonly adapter: FileAdapter;
  private readonly debounceMs: number;
  private readonly baselines = new Map<string, string>();
  private readonly states = new Map<string, FileReviewState>();
  private readonly listeners = new Set<() => void>();
  private readonly pendingPaths = new Set<string>();
  private readonly pendingCreated = new Set<string>();
  private readonly pendingDeleted = new Set<string>();
  private options: Required<Pick<ReviewSessionOptions, 'watchExternalChanges' | 'useGitBaselineFallback'>>;
  private timer: NodeJS.Timeout | undefined;
  private persistTimer: NodeJS.Timeout | undefined;
  private persistDirty = false;
  private disposed = false;
  private operationChain: Promise<void> = Promise.resolve();
  private readonly gitPollIntervalMs: number;
  private gitPollTimer: NodeJS.Timeout | undefined;
  private lastGitResolution: GitResolutionNotice | undefined;

  constructor(options: ReviewSessionOptions) {
    this.rootPath = path.resolve(options.rootPath);
    this.storageDir = path.resolve(options.storageDir);
    this.baselinesFile = path.join(this.storageDir, 'baselines.json');
    this.adapter = options.adapter ?? new NodeFileAdapter();
    this.debounceMs = options.debounceMs ?? 250;
    this.gitPollIntervalMs = options.gitPollIntervalMs ?? 0;
    this.options = {
      watchExternalChanges: options.watchExternalChanges ?? true,
      useGitBaselineFallback: options.useGitBaselineFallback ?? true
    };
    this.loadBaselines();
    if (this.gitPollIntervalMs > 0) {
      this.gitPollTimer = setInterval(() => {
        void this.reconcileWithGit().catch(() => undefined);
      }, this.gitPollIntervalMs);
      this.gitPollTimer.unref?.();
    }
  }

  onDidChange(listener: () => void): DisposableListener {
    this.listeners.add(listener);
    return { dispose: () => this.listeners.delete(listener) };
  }

  private fireChange(): void {
    if (this.disposed) {
      return;
    }
    for (const listener of this.listeners) {
      try {
        listener();
      } catch {
        // UI listeners must not break review state updates.
      }
    }
  }

  setOptions(options: Partial<Pick<ReviewSessionOptions, 'watchExternalChanges' | 'useGitBaselineFallback'>>): void {
    if (options.watchExternalChanges !== undefined) {
      this.options.watchExternalChanges = options.watchExternalChanges;
    }
    if (options.useGitBaselineFallback !== undefined) {
      this.options.useGitBaselineFallback = options.useGitBaselineFallback;
    }
  }

  getOptions(): typeof this.options {
    return { ...this.options };
  }

  // ------------------------------------------------------------------
  // Baseline persistence
  // ------------------------------------------------------------------

  private loadBaselines(): void {
    try {
      if (!existsSync(this.baselinesFile)) {
        return;
      }
      const parsed = JSON.parse(readFileSync(this.baselinesFile, 'utf8')) as unknown;
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        return;
      }
      for (const [filePath, content] of Object.entries(parsed as Record<string, unknown>)) {
        if (typeof content === 'string' && content.length <= MAX_PERSISTED_BASELINE_CHARS) {
          this.baselines.set(filePath, content);
        }
      }
    } catch {
      // A corrupt cache must never prevent the extension from activating.
    }
  }

  private setBaseline(filePath: string, content: string): void {
    this.baselines.set(filePath, content);
    this.persistDirty = true;
    if (this.persistTimer) {
      clearTimeout(this.persistTimer);
    }
    this.persistTimer = setTimeout(() => {
      this.persistTimer = undefined;
      this.persistNow();
    }, 150);
    this.persistTimer.unref?.();
  }

  persistNow(): void {
    if (!this.persistDirty) {
      return;
    }
    try {
      mkdirSync(this.storageDir, { recursive: true });
      const data: Record<string, string> = {};
      for (const [filePath, content] of this.baselines) {
        if (content.length <= MAX_PERSISTED_BASELINE_CHARS) {
          data[filePath] = content;
        }
      }
      const tmp = `${this.baselinesFile}.${process.pid}.tmp`;
      writeFileSync(tmp, JSON.stringify(data), 'utf8');
      renameSync(tmp, this.baselinesFile);
      this.persistDirty = false;
    } catch {
      // Retried on the next baseline update/flush.
    }
  }

  async flushPersistence(): Promise<void> {
    if (this.persistTimer) {
      clearTimeout(this.persistTimer);
      this.persistTimer = undefined;
    }
    this.persistNow();
  }

  getBaseline(filePath: string): string | undefined {
    return this.baselines.get(filePath);
  }

  getLastGitResolution(): GitResolutionNotice | undefined {
    return this.lastGitResolution;
  }

  // ------------------------------------------------------------------
  // External change queue
  // ------------------------------------------------------------------

  private isWatching(): boolean {
    return this.options.watchExternalChanges;
  }

  private scheduleAlarm(): void {
    if (this.disposed) {
      return;
    }
    if (this.timer) {
      clearTimeout(this.timer);
    }
    this.timer = setTimeout(() => {
      this.timer = undefined;
      void this.flushPendingChanges();
    }, this.debounceMs);
    this.timer.unref?.();
  }

  markFileChanged(filePath: string): void {
    if (this.disposed || !this.isWatching() || !this.acceptPath(filePath)) {
      return;
    }
    this.pendingPaths.add(filePath);
    this.scheduleAlarm();
  }

  markFileCreated(filePath: string): void {
    if (this.disposed || !this.isWatching() || !this.acceptPath(filePath)) {
      return;
    }
    this.pendingPaths.add(filePath);
    this.pendingCreated.add(filePath);
    this.scheduleAlarm();
  }

  markFileDeleted(filePath: string): void {
    if (this.disposed || !this.isWatching() || !this.acceptPath(filePath)) {
      return;
    }
    this.pendingPaths.add(filePath);
    this.pendingDeleted.add(filePath);
    this.scheduleAlarm();
  }

  private acceptPath(filePath: string): boolean {
    return isInsideProject(filePath, this.rootPath) && !isIgnoredPath(filePath);
  }

  private enqueue<T>(work: () => Promise<T>): Promise<T> {
    const result = this.operationChain.then(work, work);
    this.operationChain = result.then(
      () => undefined,
      () => undefined
    );
    return result;
  }

  flushPendingChanges(): Promise<void> {
    if (this.disposed) {
      return Promise.resolve();
    }
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = undefined;
    }
    return this.enqueue(async () => {
      if (this.disposed) {
        return;
      }
      const paths = [...this.pendingPaths];
      const created = new Set(this.pendingCreated);
      const deleted = new Set(this.pendingDeleted);
      this.pendingPaths.clear();
      this.pendingCreated.clear();
      this.pendingDeleted.clear();
      if (paths.length === 0) {
        return;
      }
      let changed = false;
      for (const filePath of paths) {
        if (this.disposed) {
          return;
        }
        if (!this.acceptPath(filePath)) {
          continue;
        }
        let stat;
        try {
          stat = await fs.stat(filePath);
        } catch {
          stat = null;
        }
        if (!stat || !stat.isFile()) {
          changed = (await this.processDeletedPath(filePath)) || changed;
          continue;
        }
        const content = await this.readTextFile(filePath);
        if (content === null) {
          continue;
        }
        changed = (await this.processExistingFile(filePath, content, created.has(filePath))) || changed;
      }
      if (changed) {
        this.fireChange();
      }
    });
  }

  private async readTextFile(filePath: string): Promise<string | null> {
    try {
      const stat = await fs.stat(filePath);
      if (!stat.isFile() || stat.size > MAX_TRACKED_FILE_CHARS) {
        return null;
      }
      const buffer = await fs.readFile(filePath);
      if (buffer.length > MAX_TRACKED_FILE_CHARS || !isProbablyText(buffer)) {
        return null;
      }
      return buffer.toString('utf8');
    } catch {
      return null;
    }
  }

  private async processDeletedPath(filePath: string): Promise<boolean> {
    let baseline = this.baselines.get(filePath);
    if (baseline === undefined && this.options.useGitBaselineFallback) {
      const gitHead = await readGitHead(filePath);
      if (gitHead !== null && gitHead.length <= MAX_TRACKED_FILE_CHARS) {
        baseline = gitHead;
        this.setBaseline(filePath, gitHead);
      }
    }
    if (baseline === undefined || baseline === '') {
      return this.states.delete(filePath);
    }
    const hunks = computeHunks(baseline, '');
    const newState: FileReviewState = {
      filePath,
      relativePath: relativize(filePath, this.rootPath),
      changeKind: 'deleted',
      baselineContent: baseline,
      currentContent: '',
      hunks,
      lastUpdatedAt: Date.now(),
      externalChangeDetected: true
    };
    return this.updateState(newState);
  }

  private async processExistingFile(filePath: string, currentContent: string, created: boolean): Promise<boolean> {
    let baseline = this.baselines.get(filePath);
    let known = baseline !== undefined;
    if (!known && created) {
      baseline = '';
      known = true;
      this.setBaseline(filePath, baseline);
    }
    if (!known) {
      let gitHead: string | null = null;
      if (this.options.useGitBaselineFallback) {
        gitHead = await readGitHead(filePath);
      }
      if (gitHead !== null && gitHead.length <= MAX_TRACKED_FILE_CHARS) {
        baseline = gitHead;
        this.setBaseline(filePath, gitHead);
      } else {
        this.setBaseline(filePath, currentContent);
        return this.states.delete(filePath);
      }
    }
    const baselineContent = baseline ?? '';
    const hunks = computeHunks(baselineContent, currentContent);
    if (hunks.length === 0) {
      return this.states.delete(filePath);
    }
    const kind: ChangeKind = baselineContent === '' && currentContent !== '' ? 'added' : 'modified';
    const newState: FileReviewState = {
      filePath,
      relativePath: relativize(filePath, this.rootPath),
      changeKind: kind,
      baselineContent,
      currentContent,
      hunks,
      lastUpdatedAt: Date.now(),
      externalChangeDetected: true
    };
    return this.updateState(newState);
  }

  private updateState(newState: FileReviewState): boolean {
    const old = this.states.get(newState.filePath);
    this.states.set(newState.filePath, newState);
    if (
      old &&
      old.changeKind === newState.changeKind &&
      JSON.stringify(old.hunks) === JSON.stringify(newState.hunks)
    ) {
      return false;
    }
    return true;
  }

  // ------------------------------------------------------------------
  // Baseline capture and Git
  // ------------------------------------------------------------------

  async captureBaselineIfAbsent(filePath: string, contentFromEditor?: string): Promise<void> {
    if (this.disposed || !this.acceptPath(filePath) || this.baselines.has(filePath)) {
      return;
    }
    const content = contentFromEditor ?? (await this.readTextFile(filePath));
    if (content === null || content.length > MAX_TRACKED_FILE_CHARS) {
      return;
    }
    let baseline = content;
    if (this.options.useGitBaselineFallback) {
      const gitHead = await readGitHead(filePath);
      if (gitHead !== null && gitHead.length <= MAX_TRACKED_FILE_CHARS) {
        baseline = gitHead;
      }
    }
    if (this.baselines.has(filePath)) {
      return;
    }
    this.setBaseline(filePath, baseline);
    if (baseline !== content) {
      this.markFileChanged(filePath);
    }
  }

  captureBaselineForContent(filePath: string, content: string): void {
    if (!this.baselines.has(filePath)) {
      this.setBaseline(filePath, content);
    }
  }

  /**
   * Recomputes review state from live editor text without writing the file. This lets ordinary
   * unsaved user edits be reviewed: Confirm & Save persists the draft, Cancel restores baseline.
   */
  updateDraftContent(filePath: string, content: string): boolean {
    if (this.disposed || !this.acceptPath(filePath) || content.length > MAX_TRACKED_FILE_CHARS) {
      return false;
    }
    const baseline = this.baselines.get(filePath);
    if (baseline === undefined) {
      return false;
    }
    const hunks = computeHunks(baseline, content);
    let changed: boolean;
    if (hunks.length === 0) {
      changed = this.states.delete(filePath);
    } else {
      const old = this.states.get(filePath);
      const kind: ChangeKind = baseline === '' && content !== '' ? 'added' : old?.changeKind === 'deleted' ? 'deleted' : 'modified';
      const newState: FileReviewState = {
        filePath,
        relativePath: relativize(filePath, this.rootPath),
        changeKind: kind,
        baselineContent: baseline,
        currentContent: content,
        hunks,
        lastUpdatedAt: Date.now(),
        externalChangeDetected: false
      };
      changed = this.updateState(newState);
    }
    if (changed) {
      this.fireChange();
    }
    return changed;
  }

  rescanTrackedFiles(): void {
    if (this.disposed || !this.isWatching()) {
      return;
    }
    this.enqueueTrackedFiles();
  }

  refreshTrackedFiles(): void {
    if (this.disposed) {
      return;
    }
    this.enqueueTrackedFiles();
  }

  private enqueueTrackedFiles(): void {
    for (const filePath of this.baselines.keys()) {
      if (this.acceptPath(filePath)) {
        this.pendingPaths.add(filePath);
      }
    }
    for (const filePath of this.states.keys()) {
      if (this.acceptPath(filePath)) {
        this.pendingPaths.add(filePath);
      }
    }
    this.scheduleAlarm();
  }

  syncFromGit(): Promise<boolean> {
    return this.enqueue(async () => {
      if (this.disposed) {
        return false;
      }
      const changes = await collectGitChanges(this.rootPath);
      let changed = this.states.size > 0;
      this.states.clear();
      for (const change of changes) {
        if (!this.acceptPath(change.path)) {
          continue;
        }
        if (
          change.before.length > MAX_TRACKED_FILE_CHARS ||
          change.after.length > MAX_TRACKED_FILE_CHARS ||
          change.before.includes('\0') ||
          change.after.includes('\0')
        ) {
          continue;
        }
        this.setBaseline(change.path, change.before);
        const hunks = computeHunks(change.before, change.after);
        if (hunks.length === 0) {
          continue;
        }
        const newState: FileReviewState = {
          filePath: change.path,
          relativePath: relativize(change.path, this.rootPath),
          changeKind: change.kind,
          baselineContent: change.before,
          currentContent: change.after,
          hunks,
          lastUpdatedAt: Date.now(),
          externalChangeDetected: false
        };
        changed = this.updateState(newState) || changed;
      }
      if (changed) {
        this.fireChange();
      }
      return changed;
    });
  }

  /**
   * Automatically advances the baseline to the current Git HEAD blob line-by-line. When only some
   * hunks were committed, only those committed lines are resolved; the remaining working-tree
   * hunks stay pending. Returns resolved relative paths in sorted order.
   */
  reconcileWithGit(): Promise<string[]> {
    return this.enqueue(async () => {
      if (this.disposed || this.states.size === 0) {
        return [];
      }
      const head = await readGitHeadSha(this.rootPath);
      if (!head) {
        return [];
      }
      const snapshot = [...this.states.values()].sort((a, b) =>
        a.relativePath.localeCompare(b.relativePath, undefined, { sensitivity: 'base' })
      );
      const resolved: string[] = [];
      const resolvedDetails: GitResolvedFile[] = [];
      for (const state of snapshot) {
        if (this.states.get(state.filePath) !== state) {
          continue;
        }
        const tracked = await isTrackedAtHead(this.rootPath, state.filePath);
        let newBaseline = '';
        if (tracked) {
          const headContent = await readGitHead(state.filePath);
          if (headContent === null || headContent.length > MAX_TRACKED_FILE_CHARS) {
            continue;
          }
          newBaseline = headContent;
        }
        if (newBaseline === state.baselineContent) {
          continue;
        }
        const committedHunks = computeHunks(state.baselineContent, newBaseline);
        const remainingHunks = computeHunks(newBaseline, state.currentContent);
        this.setBaseline(state.filePath, newBaseline);
        if (remainingHunks.length === 0) {
          this.states.delete(state.filePath);
        } else {
          const kind: ChangeKind =
            newBaseline === '' && state.currentContent !== ''
              ? 'added'
              : state.currentContent === '' && !existsSync(state.filePath)
                ? 'deleted'
                : 'modified';
          this.states.set(state.filePath, {
            filePath: state.filePath,
            relativePath: state.relativePath,
            changeKind: kind,
            baselineContent: newBaseline,
            currentContent: state.currentContent,
            hunks: remainingHunks,
            lastUpdatedAt: Date.now(),
            externalChangeDetected: false
          });
        }
        resolved.push(state.relativePath);
        resolvedDetails.push({
          relativePath: state.relativePath,
          lineRanges: lineRangesForHunks(committedHunks),
          addedLines: committedHunks.reduce((sum, hunk) => sum + hunk.addedLines.length, 0),
          deletedLines: committedHunks.reduce((sum, hunk) => sum + hunk.deletedLines.length, 0),
          remainingHunks: remainingHunks.length
        });
      }
      if (resolved.length > 0) {
        resolvedDetails.sort((a, b) => a.relativePath.localeCompare(b.relativePath, undefined, { sensitivity: 'base' }));
        this.lastGitResolution = { commit: head, files: resolved, resolved: resolvedDetails, timestamp: Date.now() };
        this.fireChange();
      }
      return resolved;
    });
  }

  captureCheckpoint(): Promise<boolean> {
    return this.enqueue(async () => {
      if (this.disposed) {
        return false;
      }
      const paths = new Set<string>([...this.baselines.keys(), ...this.states.keys(), ...this.pendingPaths]);
      for (const filePath of paths) {
        if (!this.acceptPath(filePath)) {
          continue;
        }
        const live = await this.readTextFile(filePath);
        const state = this.states.get(filePath);
        if (live !== null) {
          this.setBaseline(filePath, live);
        } else if (state && state.changeKind !== 'deleted') {
          this.setBaseline(filePath, state.currentContent);
        } else {
          this.setBaseline(filePath, '');
        }
      }
      const changed = this.states.size > 0;
      this.states.clear();
      this.pendingPaths.clear();
      this.pendingCreated.clear();
      this.pendingDeleted.clear();
      if (this.timer) {
        clearTimeout(this.timer);
        this.timer = undefined;
      }
      if (changed) {
        this.fireChange();
      }
      return changed;
    });
  }

  // ------------------------------------------------------------------
  // Queries
  // ------------------------------------------------------------------

  getReviewStates(): FileReviewState[] {
    return [...this.states.values()].sort((a, b) =>
      a.relativePath.localeCompare(b.relativePath, undefined, { sensitivity: 'base' })
    );
  }

  getStateForPath(filePath: string | undefined): FileReviewState | undefined {
    return filePath ? this.states.get(filePath) : undefined;
  }

  hasPendingChanges(): boolean {
    return this.states.size > 0;
  }

  findHunkAtLine(filePath: string, line: number): DiffHunk | undefined {
    const state = this.states.get(filePath);
    return state?.hunks.find((hunk) => hunkContainsCurrentLine(hunk, line));
  }

  findAdjacentHunk(filePath: string, currentLine: number, direction: 1 | -1): DiffHunk | undefined {
    const state = this.states.get(filePath);
    if (!state || state.hunks.length === 0) {
      return undefined;
    }
    if (direction > 0) {
      return state.hunks.find((hunk) => hunk.currentStartLine > currentLine) ?? state.hunks[0];
    }
    for (let i = state.hunks.length - 1; i >= 0; i--) {
      if (state.hunks[i].currentStartLine < currentLine) {
        return state.hunks[i];
      }
    }
    return state.hunks[state.hunks.length - 1];
  }

  // ------------------------------------------------------------------
  // Accept / Reject
  // ------------------------------------------------------------------

  acceptHunk(filePath: string, hunkIndex: number): boolean {
    const state = this.states.get(filePath);
    const hunk = state?.hunks.find((candidate) => candidate.index === hunkIndex);
    if (!state || !hunk) {
      return false;
    }
    const newBaseline = acceptHunk(state.baselineContent, hunk);
    if (this.states.get(filePath) !== state) {
      return false;
    }
    this.setBaseline(filePath, newBaseline);
    this.recomputeState(filePath, state.currentContent, newBaseline, true);
    return true;
  }

  rejectHunk(filePath: string, hunkIndex: number): Promise<boolean> {
    return this.enqueue(async () => {
      const state = this.states.get(filePath);
      const hunk = state?.hunks.find((candidate) => candidate.index === hunkIndex);
      if (!state || !hunk) {
        return false;
      }
      if (state.changeKind === 'deleted') {
        return this.rejectFileInternal(filePath);
      }
      const newContent = rejectHunk(state.currentContent, hunk);
      const removesNewFile = state.baselineContent === '' && newContent === '';
      let ok: boolean;
      if (removesNewFile) {
        ok = await this.adapter.deleteFile(filePath);
      } else {
        ok = await this.adapter.writeTextFile(filePath, newContent);
      }
      if (!ok) {
        return false;
      }
      this.recomputeState(filePath, newContent, state.baselineContent, true);
      return true;
    });
  }

  private recomputeState(filePath: string, currentContent: string, baselineContent: string, external: boolean): void {
    const hunks = computeHunks(baselineContent, currentContent);
    const old = this.states.get(filePath);
    let changed: boolean;
    if (hunks.length === 0) {
      changed = this.states.delete(filePath);
    } else {
      const kind: ChangeKind =
        baselineContent === '' && currentContent !== ''
          ? 'added'
          : old?.changeKind === 'deleted'
            ? 'deleted'
            : 'modified';
      const newState: FileReviewState = {
        filePath,
        relativePath: relativize(filePath, this.rootPath),
        changeKind: kind,
        baselineContent,
        currentContent,
        hunks,
        lastUpdatedAt: Date.now(),
        externalChangeDetected: external
      };
      changed = this.updateState(newState);
    }
    if (changed) {
      this.fireChange();
    }
  }

  acceptFile(filePath: string): boolean {
    const state = this.states.get(filePath);
    if (!state) {
      return false;
    }
    const accepted = state.changeKind === 'deleted' ? '' : state.currentContent;
    this.setBaseline(filePath, accepted);
    this.states.delete(filePath);
    this.fireChange();
    return true;
  }

  rejectFile(filePath: string): Promise<boolean> {
    return this.enqueue(() => this.rejectFileInternal(filePath));
  }

  private async rejectFileInternal(filePath: string): Promise<boolean> {
    const state = this.states.get(filePath);
    if (!state) {
      return false;
    }
    let ok: boolean;
    if (state.changeKind === 'added' && state.baselineContent === '') {
      ok = await this.adapter.deleteFile(filePath);
    } else if (state.changeKind === 'deleted') {
      ok = await this.adapter.restoreDeletedFile(filePath, state.baselineContent);
    } else {
      ok = await this.adapter.writeTextFile(filePath, state.baselineContent);
    }
    if (!ok) {
      return false;
    }
    if (this.states.get(filePath) === state) {
      this.states.delete(filePath);
      this.fireChange();
    }
    return true;
  }

  acceptAll(): boolean {
    if (this.states.size === 0) {
      return false;
    }
    for (const state of this.states.values()) {
      this.setBaseline(state.filePath, state.changeKind === 'deleted' ? '' : state.currentContent);
    }
    this.states.clear();
    this.fireChange();
    return true;
  }

  rejectAll(): Promise<boolean> {
    return this.enqueue(async () => {
      const snapshot = [...this.states.values()];
      let allOk = snapshot.length > 0;
      for (const state of snapshot) {
        if (this.states.get(state.filePath) !== state) {
          continue;
        }
        const ok = await this.rejectFileInternal(state.filePath);
        allOk = allOk && ok;
      }
      return allOk;
    });
  }

  dispose(): void {
    if (this.disposed) {
      return;
    }
    this.disposed = true;
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = undefined;
    }
    if (this.persistTimer) {
      clearTimeout(this.persistTimer);
      this.persistTimer = undefined;
    }
    if (this.gitPollTimer) {
      clearInterval(this.gitPollTimer);
      this.gitPollTimer = undefined;
    }
    this.persistNow();
    this.listeners.clear();
  }
}

function lineRangesForHunks(hunks: DiffHunk[]): string[] {
  const ranges: string[] = [];
  for (const hunk of hunks) {
    let start: number;
    let end: number;
    if (hunk.addedLines.length > 0) {
      start = hunk.currentStartLine + 1;
      end = hunk.currentEndLine;
    } else {
      start = hunk.baseStartLine + 1;
      end = hunk.baseEndLine;
    }
    if (end < start) {
      end = start;
    }
    ranges.push(start === end ? `L${start}` : `L${start}-L${end}`);
  }
  return ranges;
}

export function shortenDeletedPreview(lines: readonly string[], maxLength = 180): string {
  const flattened = lines.map((line) => stripLineTerminator(line)).join(' ↵ ');
  return flattened.length > maxLength ? `${flattened.slice(0, maxLength - 1)}…` : flattened;
}
