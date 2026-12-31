/**
 * Line-token diff engine.
 *
 * A token includes its original line terminator. Empty text therefore has zero lines, and
 * accept/reject operations preserve CRLF and a missing final newline byte-for-byte.
 */
export interface DiffHunk {
  index: number;
  baseStartLine: number;
  baseEndLine: number;
  currentStartLine: number;
  currentEndLine: number;
  deletedLines: string[];
  addedLines: string[];
}

export type HunkType = 'insert' | 'delete' | 'replace';

const MAX_DP_CELLS = 4_000_000;

export function splitLines(text: string): string[] {
  if (!text) {
    return [];
  }
  const tokens: string[] = [];
  let start = 0;
  for (let i = 0; i < text.length; i++) {
    if (text.charCodeAt(i) === 10) {
      tokens.push(text.slice(start, i + 1));
      start = i + 1;
    }
  }
  if (start < text.length) {
    tokens.push(text.slice(start));
  }
  return tokens;
}

export function joinLines(lines: readonly string[]): string {
  return lines.join('');
}

export function hunkType(hunk: DiffHunk): HunkType {
  if (hunk.deletedLines.length === 0) {
    return 'insert';
  }
  if (hunk.addedLines.length === 0) {
    return 'delete';
  }
  return 'replace';
}

export function computeHunks(baselineContent: string, currentContent: string): DiffHunk[] {
  const base = baselineContent ?? '';
  const curr = currentContent ?? '';
  if (base === curr) {
    return [];
  }
  const a = splitLines(base);
  const b = splitLines(curr);

  let prefix = 0;
  const maxPrefix = Math.min(a.length, b.length);
  while (prefix < maxPrefix && a[prefix] === b[prefix]) {
    prefix++;
  }
  let suffix = 0;
  while (
    suffix < a.length - prefix &&
    suffix < b.length - prefix &&
    a[a.length - 1 - suffix] === b[b.length - 1 - suffix]
  ) {
    suffix++;
  }

  const aMidStart = prefix;
  const aMidEnd = a.length - suffix;
  const bMidStart = prefix;
  const bMidEnd = b.length - suffix;

  const matches: Array<[number, number]> = [];
  for (let i = 0; i < prefix; i++) {
    matches.push([i, i]);
  }
  matches.push(...computeMiddleMatches(a, b, aMidStart, aMidEnd, bMidStart, bMidEnd));
  for (let k = 0; k < suffix; k++) {
    matches.push([a.length - suffix + k, b.length - suffix + k]);
  }

  const hunks: DiffHunk[] = [];
  let hunkIndex = 0;
  let aCursor = 0;
  let bCursor = 0;
  for (const [ma, mb] of matches) {
    if (ma > aCursor || mb > bCursor) {
      hunks.push(createHunk(hunkIndex++, a, b, aCursor, ma, bCursor, mb));
    }
    aCursor = ma + 1;
    bCursor = mb + 1;
  }
  if (aCursor < a.length || bCursor < b.length) {
    hunks.push(createHunk(hunkIndex, a, b, aCursor, a.length, bCursor, b.length));
  }
  return splitIntoLineHunks(hunks);
}

/**
 * Splits contiguous change blocks into one changed line per review unit. Modified lines are paired
 * one-to-one; extra old/new lines become individual deletions/insertions.
 */
function splitIntoLineHunks(blocks: DiffHunk[]): DiffHunk[] {
  const lineHunks: DiffHunk[] = [];
  let index = 0;
  for (const block of blocks) {
    const deleted = block.deletedLines;
    const added = block.addedLines;
    const paired = Math.min(deleted.length, added.length);
    for (let i = 0; i < paired; i++) {
      lineHunks.push({
        index: index++,
        baseStartLine: block.baseStartLine + i,
        baseEndLine: block.baseStartLine + i + 1,
        currentStartLine: block.currentStartLine + i,
        currentEndLine: block.currentStartLine + i + 1,
        deletedLines: [deleted[i]],
        addedLines: [added[i]]
      });
    }
    for (let i = paired; i < deleted.length; i++) {
      lineHunks.push({
        index: index++,
        baseStartLine: block.baseStartLine + i,
        baseEndLine: block.baseStartLine + i + 1,
        currentStartLine: block.currentStartLine + paired,
        currentEndLine: block.currentStartLine + paired,
        deletedLines: [deleted[i]],
        addedLines: []
      });
    }
    for (let i = paired; i < added.length; i++) {
      lineHunks.push({
        index: index++,
        baseStartLine: block.baseStartLine + paired,
        baseEndLine: block.baseStartLine + paired,
        currentStartLine: block.currentStartLine + i,
        currentEndLine: block.currentStartLine + i + 1,
        deletedLines: [],
        addedLines: [added[i]]
      });
    }
  }
  return lineHunks;
}

function createHunk(
  index: number,
  a: string[],
  b: string[],
  aStart: number,
  aEnd: number,
  bStart: number,
  bEnd: number
): DiffHunk {
  return {
    index,
    baseStartLine: aStart,
    baseEndLine: aEnd,
    currentStartLine: bStart,
    currentEndLine: bEnd,
    deletedLines: a.slice(aStart, aEnd),
    addedLines: b.slice(bStart, bEnd)
  };
}

function computeMiddleMatches(
  a: string[],
  b: string[],
  aStart: number,
  aEnd: number,
  bStart: number,
  bEnd: number
): Array<[number, number]> {
  const n = aEnd - aStart;
  const m = bEnd - bStart;
  const pairs: Array<[number, number]> = [];
  if (n === 0 || m === 0) {
    return pairs;
  }
  if ((n + 1) * (m + 1) > MAX_DP_CELLS) {
    // Very large rewritten regions become one replacement hunk instead of allocating a giant
    // LCS table. Accept/reject remains correct and the UI can still show a native diff.
    return pairs;
  }
  const width = m + 1;
  const dp = new Int32Array((n + 1) * width);
  for (let i = n - 1; i >= 0; i--) {
    const lineA = a[aStart + i];
    for (let j = m - 1; j >= 0; j--) {
      if (lineA === b[bStart + j]) {
        dp[i * width + j] = dp[(i + 1) * width + j + 1] + 1;
      } else {
        const down = dp[(i + 1) * width + j];
        const right = dp[i * width + j + 1];
        dp[i * width + j] = down >= right ? down : right;
      }
    }
  }
  let i = 0;
  let j = 0;
  while (i < n && j < m) {
    if (a[aStart + i] === b[bStart + j]) {
      pairs.push([aStart + i, bStart + j]);
      i++;
      j++;
    } else if (dp[(i + 1) * width + j] >= dp[i * width + j + 1]) {
      i++;
    } else {
      j++;
    }
  }
  return pairs;
}

export function acceptHunk(baselineContent: string, hunk: DiffHunk): string {
  const base = splitLines(baselineContent ?? '');
  const start = clamp(hunk.baseStartLine, 0, base.length);
  const end = clamp(hunk.baseEndLine, start, base.length);
  const out: string[] = [];
  for (let i = 0; i < start; i++) {
    out.push(base[i]);
  }
  out.push(...hunk.addedLines);
  for (let i = end; i < base.length; i++) {
    out.push(base[i]);
  }
  return joinLines(out);
}

export function rejectHunk(currentContent: string, hunk: DiffHunk): string {
  const current = splitLines(currentContent ?? '');
  const start = clamp(hunk.currentStartLine, 0, current.length);
  const end = clamp(hunk.currentEndLine, start, current.length);
  const out: string[] = [];
  for (let i = 0; i < start; i++) {
    out.push(current[i]);
  }
  out.push(...hunk.deletedLines);
  for (let i = end; i < current.length; i++) {
    out.push(current[i]);
  }
  return joinLines(out);
}

export function hunkContainsCurrentLine(hunk: DiffHunk, line: number): boolean {
  if (hunk.currentEndLine > hunk.currentStartLine) {
    return line >= hunk.currentStartLine && line < hunk.currentEndLine;
  }
  return line === hunk.currentStartLine || (hunk.currentStartLine > 0 && line === hunk.currentStartLine - 1);
}

export function hunkAnchorLine(hunk: DiffHunk, totalCurrentLines: number): number {
  if (totalCurrentLines <= 0) {
    return 0;
  }
  if (hunk.currentStartLine >= totalCurrentLines) {
    return totalCurrentLines - 1;
  }
  return Math.max(0, hunk.currentStartLine);
}

export function stripLineTerminator(line: string): string {
  let end = line.length;
  if (end > 0 && line.charCodeAt(end - 1) === 10) {
    end--;
    if (end > 0 && line.charCodeAt(end - 1) === 13) {
      end--;
    }
  } else if (end > 0 && line.charCodeAt(end - 1) === 13) {
    end--;
  }
  return line.slice(0, end);
}

function clamp(value: number, min: number, max: number): number {
  return value < min ? min : value > max ? max : value;
}
