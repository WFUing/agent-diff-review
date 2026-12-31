import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import * as path from 'node:path';
import test from 'node:test';
import { ReviewSessionService } from '../core/reviewSession';

function tempProject(): { base: string; root: string; storage: string } {
  const base = mkdtempSync(path.join(tmpdir(), 'agent-diff-review-test-'));
  const root = path.join(base, 'project');
  const storage = path.join(base, 'storage');
  mkdirSync(root, { recursive: true });
  return { base, root, storage };
}

function git(root: string, ...args: string[]): string {
  return execFileSync('git', ['-C', root, ...args], { encoding: 'utf8' });
}

function initGit(root: string, files: Record<string, string>): void {
  git(root, 'init', '-q');
  git(root, 'config', 'user.email', 'agent-diff-review-test@example.invalid');
  git(root, 'config', 'user.name', 'Agent Diff Review Test');
  for (const [name, content] of Object.entries(files)) {
    mkdirSync(path.dirname(path.join(root, name)), { recursive: true });
    writeFileSync(path.join(root, name), content, 'utf8');
  }
  git(root, 'add', '.');
  git(root, 'commit', '-qm', 'initial');
}

test('external modification: accept first hunk, reject second, only second is written back', async () => {
  const { base, root, storage } = tempProject();
  try {
    const filePath = path.join(root, 'demo.txt');
    const original = 'line-1\nline-2\nline-3\nline-4\nline-5\n';
    const modified = 'line-1\nCHANGED-2\nline-3\nCHANGED-4\nline-5\n';
    writeFileSync(filePath, original);
    const service = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    service.captureBaselineForContent(filePath, original);
    writeFileSync(filePath, modified);
    service.markFileChanged(filePath);
    await service.flushPendingChanges();

    let state = service.getStateForPath(filePath);
    assert.ok(state);
    assert.equal(state.changeKind, 'modified');
    assert.equal(state.hunks.length, 2);
    assert.equal(service.acceptHunk(filePath, state.hunks[0].index), true);

    state = service.getStateForPath(filePath);
    assert.ok(state);
    assert.equal(state.baselineContent, 'line-1\nCHANGED-2\nline-3\nline-4\nline-5\n');
    assert.equal(readFileSync(filePath, 'utf8'), modified);
    assert.equal(state.hunks.length, 1);

    assert.equal(await service.rejectHunk(filePath, state.hunks[0].index), true);
    assert.equal(service.getStateForPath(filePath), undefined);
    assert.equal(readFileSync(filePath, 'utf8'), 'line-1\nCHANGED-2\nline-3\nline-4\nline-5\n');
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('rejecting the last hunk of a new file deletes the new file', async () => {
  const { base, root, storage } = tempProject();
  try {
    const filePath = path.join(root, 'NewFile.ts');
    writeFileSync(filePath, 'export const value = 42;\n');
    const service = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    service.captureBaselineForContent(filePath, '');
    service.markFileCreated(filePath);
    await service.flushPendingChanges();

    const state = service.getStateForPath(filePath);
    assert.ok(state);
    assert.equal(state.changeKind, 'added');
    assert.equal(state.hunks[0].deletedLines.length, 0);
    assert.equal(await service.rejectHunk(filePath, state.hunks[0].index), true);
    assert.equal(service.getStateForPath(filePath), undefined);
    assert.equal(existsSync(filePath), false);
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('rejecting a deleted file restores its baseline content', async () => {
  const { base, root, storage } = tempProject();
  try {
    const filePath = path.join(root, 'Restore.java');
    writeFileSync(filePath, 'class Restore {}\n');
    const service = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    service.captureBaselineForContent(filePath, 'class Restore {}\n');
    rmSync(filePath);
    service.markFileDeleted(filePath);
    await service.flushPendingChanges();
    assert.equal(service.getStateForPath(filePath)?.changeKind, 'deleted');
    assert.equal(await service.rejectFile(filePath), true);
    assert.equal(service.getStateForPath(filePath), undefined);
    assert.equal(readFileSync(filePath, 'utf8'), 'class Restore {}\n');
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('first baseline uses Git HEAD for a tracked file with existing local changes', async () => {
  const { base, root, storage } = tempProject();
  try {
    const original = 'class Tracked { int value = 1; }\n';
    initGit(root, { 'Tracked.java': original });
    const filePath = path.join(root, 'Tracked.java');
    const modified = 'class Tracked { int value = 2; }\n';
    writeFileSync(filePath, modified);
    const service = new ReviewSessionService({
      rootPath: root,
      storageDir: storage,
      useGitBaselineFallback: true,
      debounceMs: 5
    });
    await service.captureBaselineIfAbsent(filePath);
    await service.flushPendingChanges();
    const state = service.getStateForPath(filePath);
    assert.ok(state);
    assert.equal(state.baselineContent, original);
    assert.equal(state.currentContent, modified);
    assert.equal(state.changeKind, 'modified');
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('persisted baseline is loaded by a restarted service and finds offline changes', async () => {
  const { base, root, storage } = tempProject();
  try {
    const filePath = path.join(root, 'Startup.java');
    const original = 'class Startup { int value = 1; }\n';
    writeFileSync(filePath, original);
    const first = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    first.captureBaselineForContent(filePath, original);
    writeFileSync(filePath, 'class Startup { int value = 42; }\n');
    first.dispose();

    const second = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    assert.equal(second.getBaseline(filePath), original);
    second.refreshTrackedFiles();
    await second.flushPendingChanges();
    const state = second.getStateForPath(filePath);
    assert.ok(state);
    assert.equal(state.baselineContent, original);
    assert.equal(state.currentContent, 'class Startup { int value = 42; }\n');
    second.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('syncFromGit loads modified, deleted, and untracked files with HEAD as baseline', async () => {
  const { base, root, storage } = tempProject();
  try {
    initGit(root, {
      'Modified.java': 'class Modified { int value = 1; }\n',
      'Deleted.java': 'class Deleted {}\n',
      'OldName.java': 'class OldName {}\n'
    });
    const modifiedPath = path.join(root, 'Modified.java');
    const deletedPath = path.join(root, 'Deleted.java');
    const addedPath = path.join(root, 'Added.java');
    writeFileSync(modifiedPath, 'class Modified { int value = 2; }\n');
    rmSync(deletedPath);
    git(root, 'mv', 'OldName.java', 'NewName.java');
    writeFileSync(addedPath, 'class Added {}\n');
    const service = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    await service.syncFromGit();
    const states = new Map(service.getReviewStates().map((state) => [state.relativePath, state]));

    assert.equal(states.get('Modified.java')?.changeKind, 'modified');
    assert.equal(states.get('Modified.java')?.baselineContent, 'class Modified { int value = 1; }\n');
    assert.equal(states.get('Deleted.java')?.changeKind, 'deleted');
    assert.equal(states.get('Added.java')?.changeKind, 'added');
    assert.equal(states.get('Added.java')?.baselineContent, '');
    assert.equal(states.get('OldName.java')?.changeKind, 'deleted');
    assert.equal(states.get('NewName.java')?.changeKind, 'added');
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('checkpoint accepts current workspace state as the next clean baseline', async () => {
  const { base, root, storage } = tempProject();
  try {
    const filePath = path.join(root, 'Checkpoint.txt');
    writeFileSync(filePath, 'one\ntwo\n');
    const service = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    service.captureBaselineForContent(filePath, 'one\nold\n');
    service.markFileChanged(filePath);
    await service.flushPendingChanges();
    assert.equal(service.hasPendingChanges(), true);
    assert.equal(await service.captureCheckpoint(), true);
    assert.equal(service.hasPendingChanges(), false);
    assert.equal(service.getBaseline(filePath), 'one\ntwo\n');
    service.markFileChanged(filePath);
    await service.flushPendingChanges();
    assert.equal(service.hasPendingChanges(), false);
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('build output and paths outside the workspace are ignored', async () => {
  const { base, root, storage } = tempProject();
  try {
    const filePath = path.join(root, 'build', 'Generated.java');
    mkdirSync(path.dirname(filePath), { recursive: true });
    writeFileSync(filePath, 'changed\n');
    const service = new ReviewSessionService({
      rootPath: root,
      storageDir: storage,
      useGitBaselineFallback: false,
      debounceMs: 5
    });
    service.captureBaselineForContent(filePath, 'generated\n');
    service.markFileChanged(filePath);
    service.markFileChanged(path.join(base, 'outside.txt'));
    await service.flushPendingChanges();
    assert.equal(service.hasPendingChanges(), false);
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('committed or merged agent changes auto-resolve and report their file names', async () => {
  const { base, root, storage } = tempProject();
  try {
    initGit(root, {
      'Modified.java': 'class Modified { int value = 1; }\n',
      'Deleted.java': 'class Deleted {}\n'
    });
    const modifiedPath = path.join(root, 'Modified.java');
    const deletedPath = path.join(root, 'Deleted.java');
    const addedPath = path.join(root, 'Added.java');
    writeFileSync(modifiedPath, 'class Modified { int value = 2; }\n');
    rmSync(deletedPath);
    writeFileSync(addedPath, 'class Added {}\n');
    const service = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    service.captureBaselineForContent(modifiedPath, 'class Modified { int value = 1; }\n');
    service.captureBaselineForContent(deletedPath, 'class Deleted {}\n');
    service.captureBaselineForContent(addedPath, '');
    service.markFileChanged(modifiedPath);
    service.markFileDeleted(deletedPath);
    service.markFileCreated(addedPath);
    await service.flushPendingChanges();
    assert.equal(service.getReviewStates().length, 3);

    git(root, 'add', '-A');
    git(root, 'commit', '-qm', 'agent changes merged');
    const resolved = await service.reconcileWithGit();

    assert.deepEqual(resolved, ['Added.java', 'Deleted.java', 'Modified.java']);
    assert.equal(service.hasPendingChanges(), false);
    assert.deepEqual(service.getLastGitResolution()?.files, resolved);
    const details = service.getLastGitResolution()?.resolved ?? [];
    assert.deepEqual(details.map((item) => item.relativePath), resolved);
    assert.deepEqual(details.find((item) => item.relativePath === 'Modified.java')?.lineRanges, ['L1']);
    assert.equal(details.find((item) => item.relativePath === 'Modified.java')?.remainingHunks, 0);
    assert.equal(service.getBaseline(modifiedPath), 'class Modified { int value = 2; }\n');
    assert.equal(service.getBaseline(deletedPath), '');
    assert.equal(service.getBaseline(addedPath), 'class Added {}\n');
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('partial commit resolves only merged lines and keeps uncommitted lines pending', async () => {
  const { base, root, storage } = tempProject();
  try {
    const original = 'line-1\nline-2\nline-3\nline-4\nline-5\n';
    const firstChangeCommitted = 'line-1\nCHANGED-2\nline-3\nline-4\nline-5\n';
    const allChanges = 'line-1\nCHANGED-2\nline-3\nCHANGED-4\nline-5\n';
    const filePath = path.join(root, 'Partial.java');
    initGit(root, { 'Partial.java': original });
    const service = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    service.captureBaselineForContent(filePath, original);

    // First changed line is committed; second changed line is still only in the working tree.
    writeFileSync(filePath, firstChangeCommitted);
    git(root, 'add', 'Partial.java');
    git(root, 'commit', '-qm', 'partial agent change');
    writeFileSync(filePath, allChanges);
    service.markFileChanged(filePath);
    await service.flushPendingChanges();
    assert.equal(service.getStateForPath(filePath)?.hunks.length, 2);

    const resolved = await service.reconcileWithGit();
    assert.deepEqual(resolved, ['Partial.java']);
    const notice = service.getLastGitResolution();
    assert.ok(notice);
    assert.deepEqual(notice.resolved[0].lineRanges, ['L2']);
    assert.equal(notice.resolved[0].addedLines, 1);
    assert.equal(notice.resolved[0].deletedLines, 1);
    assert.equal(notice.resolved[0].remainingHunks, 1);

    const remaining = service.getStateForPath(filePath);
    assert.ok(remaining);
    assert.equal(remaining.baselineContent, firstChangeCommitted);
    assert.equal(remaining.hunks.length, 1);
    assert.equal(remaining.hunks[0].currentStartLine, 3);
    assert.deepEqual(remaining.hunks[0].deletedLines, ['line-4\n']);
    assert.deepEqual(remaining.hunks[0].addedLines, ['CHANGED-4\n']);
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('unsaved draft edits can be confirmed or reverted from the editor', async () => {
  const { base, root, storage } = tempProject();
  try {
    const filePath = path.join(root, 'Draft.java');
    const original = 'class Draft { int value = 1; }\n';
    const edited = 'class Draft { int value = 2; }\n';
    const secondEdit = 'class Draft { int value = 3; }\n';
    writeFileSync(filePath, original);
    const service = new ReviewSessionService({ rootPath: root, storageDir: storage, debounceMs: 5 });
    service.captureBaselineForContent(filePath, original);

    assert.equal(service.updateDraftContent(filePath, edited), true);
    const state = service.getStateForPath(filePath);
    assert.ok(state);
    assert.equal(state.currentContent, edited);
    assert.equal(readFileSync(filePath, 'utf8'), original, 'live draft must not write to disk by itself');

    // Confirm & Save advances the baseline to the edited text. The extension persists the open doc.
    assert.equal(service.acceptFile(filePath), true);
    assert.equal(service.getStateForPath(filePath), undefined);
    assert.equal(service.getBaseline(filePath), edited);

    // A second unsaved edit becomes pending and Cancel/Revert restores the accepted baseline.
    assert.equal(service.updateDraftContent(filePath, secondEdit), true);
    assert.ok(service.getStateForPath(filePath));
    assert.equal(await service.rejectFile(filePath), true);
    assert.equal(service.getStateForPath(filePath), undefined);
    assert.equal(readFileSync(filePath, 'utf8'), edited);
    service.dispose();
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});
