import assert from 'node:assert/strict';
import test from 'node:test';
import {
  acceptHunk,
  computeHunks,
  hunkContainsCurrentLine,
  hunkType,
  rejectHunk,
  splitLines
} from '../core/diff';

test('identical content has no hunks and an empty file has zero lines', () => {
  assert.equal(computeHunks('', '').length, 0);
  assert.equal(computeHunks('a\nb\n', 'a\nb\n').length, 0);
  assert.equal(splitLines('').length, 0);
});

test('new file is a pure insertion and clearing a file is a pure deletion', () => {
  const added = computeHunks('', 'class A {}\n');
  assert.equal(added.length, 1);
  assert.equal(hunkType(added[0]), 'insert');
  assert.equal(added[0].deletedLines.length, 0);
  assert.equal(added[0].addedLines.length, 1);
  assert.deepEqual(added[0].addedLines, ['class A {}\n']);

  const deleted = computeHunks('a\nb\n', '');
  assert.equal(deleted.length, 2);
  assert.equal(hunkType(deleted[0]), 'delete');
  assert.equal(deleted[0].deletedLines.length, 1);
  assert.equal(deleted[0].addedLines.length, 0);
  assert.deepEqual(deleted[1].deletedLines, ['b\n']);
});

test('middle insert, replacement and multiple hunks retain exact ranges', () => {
  const insertedHunks = computeHunks('a\nb\n', 'a\nx\ny\nb\n');
  const inserted = insertedHunks[0];
  assert.equal(insertedHunks.length, 2);
  assert.equal(hunkType(inserted), 'insert');
  assert.deepEqual([inserted.currentStartLine, inserted.currentEndLine], [1, 2]);
  assert.deepEqual(inserted.addedLines, ['x\n']);
  assert.deepEqual(insertedHunks[1].addedLines, ['y\n']);
  assert.deepEqual([insertedHunks[1].currentStartLine, insertedHunks[1].currentEndLine], [2, 3]);

  const replacedHunks = computeHunks('a\nb\nc\n', 'a\nB\nC\nc\n');
  const replaced = replacedHunks[0];
  assert.equal(replacedHunks.length, 2);
  assert.equal(hunkType(replaced), 'replace');
  assert.deepEqual(replaced.deletedLines, ['b\n']);
  assert.deepEqual(replaced.addedLines, ['B\n']);
  assert.equal(hunkType(replacedHunks[1]), 'insert');
  assert.deepEqual(replacedHunks[1].addedLines, ['C\n']);

  const multiple = computeHunks('a\nb\nc\nd\ne\n', 'a\nB\nc\nd\ne\nf\n');
  assert.equal(multiple.length, 2);
  assert.equal(multiple[0].index, 0);
  assert.equal(multiple[1].index, 1);
  assert.deepEqual([multiple[1].currentStartLine, multiple[1].addedLines[0]], [5, 'f\n']);
});

test('CRLF and missing final newlines survive accept and reject byte-for-byte', () => {
  const base = 'one\r\ntwo\r\nthree';
  const curr = 'one\r\nTWO\r\nthree';
  const hunk = computeHunks(base, curr)[0];
  assert.deepEqual(hunk.deletedLines, ['two\r\n']);
  assert.deepEqual(hunk.addedLines, ['TWO\r\n']);
  assert.equal(acceptHunk(base, hunk), curr);
  assert.equal(rejectHunk(curr, hunk), base);

  const withFinalNewline = 'one\r\ntwo\r\nthree\n';
  const newlineHunk = computeHunks(base, withFinalNewline)[0];
  assert.equal(hunkType(newlineHunk), 'replace');
  assert.equal(acceptHunk(base, newlineHunk), withFinalNewline);
  assert.equal(rejectHunk(withFinalNewline, newlineHunk), base);
});

test('accepting or rejecting every hunk converges to the expected content', () => {
  const base = 'one\ntwo\nthree\nfour\nfive\n';
  const curr = 'ONE\ntwo\nthree\nFOUR\nfive\nsix\n';
  let baseline = base;
  for (;;) {
    const hunks = computeHunks(baseline, curr);
    if (hunks.length === 0) {
      break;
    }
    baseline = acceptHunk(baseline, hunks[0]);
  }
  assert.equal(baseline, curr);

  let current = curr;
  for (;;) {
    const hunks = computeHunks(base, current);
    if (hunks.length === 0) {
      break;
    }
    current = rejectHunk(current, hunks[0]);
  }
  assert.equal(current, base);
});

test('accepting one hunk advances only that region and leaving the other reversible', () => {
  const base = 'a\nb\nc\nd\n';
  const curr = 'a\nB\nc\nd!\n';
  const first = computeHunks(base, curr)[0];
  const acceptedBaseline = acceptHunk(base, first);
  assert.equal(acceptedBaseline, 'a\nB\nc\nd\n');
  const remaining = computeHunks(acceptedBaseline, curr);
  assert.equal(remaining.length, 1);
  assert.equal(rejectHunk(curr, remaining[0]), 'a\nB\nc\nd\n');
});

test('line containment uses current line ranges', () => {
  const hunk = computeHunks('a\nb\nc\n', 'a\nB\nc\n')[0];
  assert.equal(hunkContainsCurrentLine(hunk, 1), true);
  assert.equal(hunkContainsCurrentLine(hunk, 0), false);
  assert.equal(hunkContainsCurrentLine(hunk, 2), false);
});
