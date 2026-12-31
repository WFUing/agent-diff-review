package io.github.wfuing.aidiffreview.diff;

import io.github.wfuing.aidiffreview.model.DiffHunk;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HunkApplierTest {
    @Test
    public void acceptMovesBaselineOnlyForOneHunk() {
        String baseline = "a\nb\nc\n";
        String current = "a\nB\nc\nd\n";
        DiffHunk first = LineDiffEngine.computeHunks(baseline, current).get(0);

        String accepted = HunkApplier.acceptHunk(baseline, first);

        assertEquals("a\nB\nc\n", accepted);
        List<DiffHunk> remaining = LineDiffEngine.computeHunks(accepted, current);
        assertEquals(1, remaining.size());
        assertEquals(3, remaining.get(0).getCurrentStartLine());
    }

    @Test
    public void rejectRestoresOnlyOneHunkAndLeavesTheOtherAccepted() {
        String baseline = "a\nb\nc\nd\n";
        String current = "a\nB\nc\nd!\n";
        DiffHunk first = LineDiffEngine.computeHunks(baseline, current).get(0);
        String baselineAfterAccept = HunkApplier.acceptHunk(baseline, first);
        List<DiffHunk> remaining = LineDiffEngine.computeHunks(baselineAfterAccept, current);
        assertEquals(1, remaining.size());

        String currentAfterReject = HunkApplier.rejectHunk(current, remaining.get(0));

        assertEquals("a\nB\nc\nd\n", currentAfterReject);
        assertTrue(LineDiffEngine.computeHunks(baselineAfterAccept, currentAfterReject).isEmpty());
    }

    @Test
    public void acceptingEveryHunkMakesBaselineEqualToCurrent() {
        String baseline = "one\ntwo\nthree\nfour\nfive\n";
        String current = "ONE\ntwo\nthree\nFOUR\nfive\nsix\n";
        String workingBaseline = baseline;

        while (true) {
            List<DiffHunk> hunks = LineDiffEngine.computeHunks(workingBaseline, current);
            if (hunks.isEmpty()) {
                break;
            }
            workingBaseline = HunkApplier.acceptHunk(workingBaseline, hunks.get(0));
        }

        assertEquals(current, workingBaseline);
    }

    @Test
    public void rejectingEveryHunkMakesCurrentEqualToBaseline() {
        String baseline = "one\ntwo\nthree\nfour\nfive\n";
        String current = "ONE\ntwo\nthree\nFOUR\nfive\nsix\n";
        String workingCurrent = current;

        while (true) {
            List<DiffHunk> hunks = LineDiffEngine.computeHunks(baseline, workingCurrent);
            if (hunks.isEmpty()) {
                break;
            }
            workingCurrent = HunkApplier.rejectHunk(workingCurrent, hunks.get(0));
        }

        assertEquals(baseline, workingCurrent);
    }

    @Test
    public void newFileAcceptAndRejectRoundTrip() {
        String current = "package demo;\n\nclass Demo {\n}\n";
        List<DiffHunk> hunks = LineDiffEngine.computeHunks("", current);
        assertEquals(4, hunks.size());
        String accepted = "";
        while (!LineDiffEngine.computeHunks(accepted, current).isEmpty()) {
            accepted = HunkApplier.acceptHunk(accepted, LineDiffEngine.computeHunks(accepted, current).get(0));
        }
        assertEquals(current, accepted);
        String rejected = current;
        while (!LineDiffEngine.computeHunks("", rejected).isEmpty()) {
            rejected = HunkApplier.rejectHunk(rejected, LineDiffEngine.computeHunks("", rejected).get(0));
        }
        assertEquals("", rejected);
    }

    @Test
    public void replacementPreservesCrlfAndNoFinalNewline() {
        String baseline = "a\r\nb\r\nc";
        String current = "a\r\nB\r\nc";
        DiffHunk hunk = LineDiffEngine.computeHunks(baseline, current).get(0);

        assertEquals(current, HunkApplier.acceptHunk(baseline, hunk));
        assertEquals(baseline, HunkApplier.rejectHunk(current, hunk));
    }

    @Test
    public void newlineOnlyChangeIsReversible() {
        String baseline = "a\nb";
        String current = "a\nb\n";
        DiffHunk hunk = LineDiffEngine.computeHunks(baseline, current).get(0);
        assertEquals(current, HunkApplier.acceptHunk(baseline, hunk));
        assertEquals(baseline, HunkApplier.rejectHunk(current, hunk));
    }
}
