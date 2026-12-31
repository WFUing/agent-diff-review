import * as path from 'node:path';

export const MAX_TRACKED_FILE_CHARS = 2_000_000;
export const MAX_PERSISTED_BASELINE_CHARS = 1_000_000;

export function isInsideProject(candidate: string, projectRoot: string): boolean {
  const relative = path.relative(path.resolve(projectRoot), path.resolve(candidate));
  return relative === '' || (!relative.startsWith(`..${path.sep}`) && relative !== '..' && !path.isAbsolute(relative));
}

export function relativize(filePath: string, projectRoot: string): string {
  if (isInsideProject(filePath, projectRoot)) {
    return path.relative(projectRoot, filePath).split(path.sep).join('/');
  }
  return path.basename(filePath);
}

export function isIgnoredPath(filePath: string): boolean {
  const normalized = filePath.split(path.sep).join('/');
  return (
    normalized.includes('/.git/') ||
    normalized.includes('/.idea/') ||
    normalized.includes('/.gradle/') ||
    normalized.includes('/node_modules/') ||
    normalized.includes('/build/') ||
    normalized.includes('/target/') ||
    normalized.includes('/out/') ||
    normalized.includes('/dist/') ||
    normalized.includes('/__pycache__/') ||
    normalized.includes('/.kotlin/') ||
    normalized.endsWith('/.DS_Store')
  );
}

export function isProbablyText(buffer: Buffer): boolean {
  if (buffer.length === 0) {
    return true;
  }
  const probeLength = Math.min(buffer.length, 8192);
  for (let i = 0; i < probeLength; i++) {
    if (buffer[i] === 0) {
      return false;
    }
  }
  return true;
}
