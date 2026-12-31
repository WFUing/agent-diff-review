package io.github.wfuing.aidiffreview.diff;

import io.github.wfuing.aidiffreview.model.DiffHunk;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LineDiffEngineTest {
    @Test
    public void identicalContentHasNoHunks() {
        assertTrue(LineDiffEngine.computeHunks("", "").isEmpty());
        assertTrue(LineDiffEngine.computeHunks("a\nb\n", "a\nb\n").isEmpty());
    }

    @Test
    public void emptyFileHasZeroLines() {
        assertEquals(0, LineDiffEngine.splitLines("").length);
        assertEquals("", LineDiffEngine.joinLines(Collections.emptyList()));
    }

    @Test
    public void newFileIsPureInsertionNotReplacementOfAnEmptyLine() {
        List<DiffHunk> hunks = LineDiffEngine.computeHunks("", "class A {}\n");
        assertEquals(1, hunks.size());
        DiffHunk hunk = hunks.get(0);
        assertEquals(DiffHunk.Type.INSERT, hunk.getType());
        assertEquals(0, hunk.getBaseStartLine());
        assertEquals(0, hunk.getBaseEndLine());
        assertEquals(0, hunk.getCurrentStartLine());
        assertEquals(1, hunk.getCurrentEndLine());
        assertEquals(1, hunk.getAddedCount());
        assertEquals(0, hunk.getDeletedCount());
        assertEquals(Collections.singletonList("class A {}\n"), hunk.getAddedLines());
    }

    @Test
    public void clearingFileIsPureDeletion() {
        List<DiffHunk> hunks = LineDiffEngine.computeHunks("a\nb\n", "");
        assertEquals(2, hunks.size());
        DiffHunk hunk = hunks.get(0);
        assertEquals(DiffHunk.Type.DELETE, hunk.getType());
        assertEquals(0, hunk.getAddedCount());
        assertEquals(1, hunk.getDeletedCount());
        assertEquals(Collections.singletonList("a\n"), hunk.getDeletedLines());
        assertEquals(Collections.singletonList("b\n"), hunks.get(1).getDeletedLines());
    }

    @Test
    public void middleInsertionHasExactLineRanges() {
        List<DiffHunk> hunks = LineDiffEngine.computeHunks("a\nb\n", "a\nx\ny\nb\n");
        assertEquals(2, hunks.size());
        DiffHunk hunk = hunks.get(0);
        assertEquals(DiffHunk.Type.INSERT, hunk.getType());
        assertEquals(1, hunk.getBaseStartLine());
        assertEquals(1, hunk.getBaseEndLine());
        assertEquals(1, hunk.getCurrentStartLine());
        assertEquals(2, hunk.getCurrentEndLine());
        assertEquals(Collections.singletonList("x\n"), hunk.getAddedLines());
        assertEquals(Collections.singletonList("y\n"), hunks.get(1).getAddedLines());
        assertEquals(2, hunks.get(1).getCurrentStartLine());
        assertEquals(3, hunks.get(1).getCurrentEndLine());
    }

    @Test
    public void replacementCapturesOldAndNewLines() {
        List<DiffHunk> hunks = LineDiffEngine.computeHunks("a\nb\nc\n", "a\nB\nC\nc\n");
        assertEquals(2, hunks.size());
        DiffHunk hunk = hunks.get(0);
        assertEquals(DiffHunk.Type.REPLACE, hunk.getType());
        assertEquals(Collections.singletonList("b\n"), hunk.getDeletedLines());
        assertEquals(Collections.singletonList("B\n"), hunk.getAddedLines());
        assertEquals(1, hunk.getBaseStartLine());
        assertEquals(2, hunk.getBaseEndLine());
        assertEquals(1, hunk.getCurrentStartLine());
        assertEquals(2, hunk.getCurrentEndLine());
        DiffHunk inserted = hunks.get(1);
        assertEquals(DiffHunk.Type.INSERT, inserted.getType());
        assertEquals(Collections.singletonList("C\n"), inserted.getAddedLines());
        assertEquals(2, inserted.getCurrentStartLine());
        assertEquals(3, inserted.getCurrentEndLine());
    }

    @Test
    public void separateChangesBecomeSeparateHunksWithSequentialIndexes() {
        List<DiffHunk> hunks = LineDiffEngine.computeHunks(
                "a\nb\nc\nd\ne\n",
                "a\nB\nc\nd\ne\nf\n"
        );
        assertEquals(2, hunks.size());
        assertEquals(0, hunks.get(0).getIndex());
        assertEquals(1, hunks.get(0).getCurrentStartLine());
        assertEquals(1, hunks.get(1).getIndex());
        assertEquals(5, hunks.get(1).getCurrentStartLine());
        assertEquals(DiffHunk.Type.INSERT, hunks.get(1).getType());
        assertTrue(hunks.get(1).getAddedLines().contains("f\n"));
    }

    @Test
    public void crlfAndMissingFinalNewlineRemainByteExact() {
        String base = "one\r\ntwo\r\nthree";
        String curr = "one\r\nTWO\r\nthree";
        List<DiffHunk> hunks = LineDiffEngine.computeHunks(base, curr);
        assertEquals(1, hunks.size());
        assertEquals(Collections.singletonList("two\r\n"), hunks.get(0).getDeletedLines());
        assertEquals(Collections.singletonList("TWO\r\n"), hunks.get(0).getAddedLines());

        String withoutFinalNewline = "one\r\ntwo\r\nthree\n";
        List<DiffHunk> newlineHunks = LineDiffEngine.computeHunks(base, withoutFinalNewline);
        assertEquals(1, newlineHunks.size());
        assertEquals(Collections.singletonList("three"), newlineHunks.get(0).getDeletedLines());
        assertEquals(Collections.singletonList("three\n"), newlineHunks.get(0).getAddedLines());
    }

    @Test
    public void changedLineIsOnlyContainedByItsOwnHunk() {
        List<DiffHunk> hunks = LineDiffEngine.computeHunks("a\nb\nc\n", "a\nB\nc\n");
        DiffHunk hunk = hunks.get(0);
        assertTrue(hunk.containsCurrentLine(1));
        assertTrue(!hunk.containsCurrentLine(0));
        assertTrue(!hunk.containsCurrentLine(2));
    }
}
