import { execFile, spawn } from 'node:child_process';
import { promises as fs, existsSync } from 'node:fs';
import * as path from 'node:path';
import { promisify } from 'node:util';

const execFileAsync = promisify(execFile);
const GIT_TIMEOUT_MS = 15_000;
const GIT_MAX_BUFFER = 32 * 1024 * 1024;

export type GitChangeKind = 'added' | 'modified' | 'deleted';

export interface GitChange {
  path: string;
  kind: GitChangeKind;
  before: string;
  after: string;
}

export function findGitRoot(startDir: string): string | null {
  let current = path.resolve(startDir);
  for (let depth = 0; depth < 40; depth++) {
    if (existsSync(path.join(current, '.git'))) {
      return current;
    }
    const parent = path.dirname(current);
    if (parent === current) {
      break;
    }
    current = parent;
  }
  return null;
}

async function gitText(args: string[], cwd: string): Promise<string | null> {
  try {
    const result = await execFileAsync('git', args, {
      cwd,
      encoding: 'utf8',
      timeout: GIT_TIMEOUT_MS,
      maxBuffer: GIT_MAX_BUFFER
    });
    return result.stdout;
  } catch {
    return null;
  }
}

async function gitBuffer(args: string[], cwd: string): Promise<Buffer | null> {
  try {
    const result = await execFileAsync('git', args, {
      cwd,
      encoding: 'buffer',
      timeout: GIT_TIMEOUT_MS,
      maxBuffer: GIT_MAX_BUFFER
    });
    return Buffer.isBuffer(result.stdout) ? result.stdout : Buffer.from(result.stdout as unknown as string);
  } catch {
    return null;
  }
}

export async function readGitHead(filePath: string): Promise<string | null> {
  const root = findGitRoot(path.dirname(filePath));
  if (!root) {
    return null;
  }
  const relative = path.relative(root, filePath).split(path.sep).join('/');
  if (!relative || relative.startsWith('../')) {
    return null;
  }
  const buffer = await gitBuffer(['-C', root, 'show', `HEAD:${relative}`], root);
  return buffer ? buffer.toString('utf8') : null;
}

export async function readGitHeadSha(workspaceRoot: string): Promise<string | null> {
  const root = findGitRoot(workspaceRoot);
  if (!root) {
    return null;
  }
  const output = await gitText(['-C', root, 'rev-parse', 'HEAD'], root);
  return output ? output.trim() : null;
}

export async function isTrackedAtHead(workspaceRoot: string, filePath: string): Promise<boolean> {
  const root = findGitRoot(workspaceRoot);
  if (!root) {
    return false;
  }
  const relative = path.relative(root, filePath).split(path.sep).join('/');
  if (!relative || relative.startsWith('../')) {
    return false;
  }
  const output = await gitText(['-C', root, 'ls-tree', '-z', 'HEAD', '--', relative], root);
  return Boolean(output && output.length > 0);
}

export async function hasUncommittedDiff(workspaceRoot: string, filePath: string): Promise<boolean | null> {
  const root = findGitRoot(workspaceRoot);
  if (!root) {
    return null;
  }
  const relative = path.relative(root, filePath).split(path.sep).join('/');
  if (!relative || relative.startsWith('../')) {
    return null;
  }
  const code = await gitExitCode(['-C', root, 'diff', '--quiet', 'HEAD', '--', relative], root);
  if (code === null) {
    return null;
  }
  return code !== 0;
}

function gitExitCode(args: string[], cwd: string): Promise<number | null> {
  return new Promise((resolve) => {
    const child = spawn('git', args, { cwd, stdio: 'ignore' });
    let settled = false;
    const finish = (code: number | null) => {
      if (!settled) {
        settled = true;
        resolve(code);
      }
    };
    const timer = setTimeout(() => {
      child.kill();
      finish(null);
    }, GIT_TIMEOUT_MS);
    timer.unref?.();
    child.on('error', () => {
      clearTimeout(timer);
      finish(null);
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      finish(code);
    });
  });
}

async function readWorkingFile(root: string, relativePath: string): Promise<string | null> {
  try {
    const buffer = await fs.readFile(path.join(root, relativePath));
    return buffer.toString('utf8');
  } catch {
    return null;
  }
}

/**
 * Lists every tracked change relative to HEAD plus untracked files. Renames are represented as
 * delete-old + add-new so rejecting both sides restores the original path.
 */
export async function collectGitChanges(workspaceRoot: string): Promise<GitChange[]> {
  const root = findGitRoot(workspaceRoot);
  if (!root) {
    return [];
  }
  const changes: GitChange[] = [];
  const handled = new Set<string>();

  const diff = await gitText(
    ['-C', root, 'diff', '--name-status', '-z', '--find-renames', 'HEAD', '--'],
    root
  );
  if (diff !== null) {
    const parts = diff.split('\0');
    let i = 0;
    while (i < parts.length) {
      const status = parts[i++];
      if (!status) {
        continue;
      }
      const code = status[0];
      if (code === 'R' || code === 'C') {
        const oldPath = parts[i++];
        const newPath = parts[i++];
        if (!oldPath || !newPath) {
          continue;
        }
        if (code === 'R') {
          const oldBefore = (await readGitHead(path.join(root, oldPath))) ?? '';
          changes.push({
            path: path.join(root, oldPath),
            kind: 'deleted',
            before: oldBefore,
            after: ''
          });
          handled.add(path.join(root, oldPath));
        }
        const after = (await readWorkingFile(root, newPath)) ?? '';
        changes.push({
          path: path.join(root, newPath),
          kind: 'added',
          before: '',
          after
        });
        handled.add(path.join(root, newPath));
        continue;
      }
      const relativePath = parts[i++];
      if (!relativePath) {
        continue;
      }
      const absolute = path.resolve(root, relativePath);
      if (handled.has(absolute)) {
        continue;
      }
      handled.add(absolute);
      if (code === 'D') {
        const before = (await readGitHead(absolute)) ?? '';
        changes.push({ path: absolute, kind: 'deleted', before, after: '' });
      } else if (code === 'A') {
        const after = (await readWorkingFile(root, relativePath)) ?? '';
        changes.push({ path: absolute, kind: 'added', before: '', after });
      } else {
        const before = (await readGitHead(absolute)) ?? '';
        const after = (await readWorkingFile(root, relativePath)) ?? '';
        changes.push({ path: absolute, kind: 'modified', before, after });
      }
    }
  } else {
    // An unborn branch has no HEAD. Still expose staged adds below via untracked files.
    return collectUntracked(root);
  }

  const untracked = (await gitText(['-C', root, 'ls-files', '--others', '--exclude-standard', '-z', '--'], root)) ?? '';
  for (const relativePath of untracked.split('\0')) {
    if (!relativePath) {
      continue;
    }
    const absolute = path.resolve(root, relativePath);
    if (handled.has(absolute)) {
      continue;
    }
    const after = (await readWorkingFile(root, relativePath)) ?? '';
    changes.push({ path: absolute, kind: 'added', before: '', after });
  }
  return changes;
}

async function collectUntracked(root: string): Promise<GitChange[]> {
  const untracked = (await gitText(['-C', root, 'ls-files', '--others', '--exclude-standard', '-z', '--'], root)) ?? '';
  const changes: GitChange[] = [];
  for (const relativePath of untracked.split('\0')) {
    if (!relativePath) {
      continue;
    }
    const absolute = path.resolve(root, relativePath);
    const after = (await readWorkingFile(root, relativePath)) ?? '';
    changes.push({ path: absolute, kind: 'added', before: '', after });
  }
  return changes;
}
