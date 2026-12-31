package io.github.wfuing.aidiffreview.diff;

import io.github.wfuing.aidiffreview.model.DiffHunk;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java helpers that apply "Accept" (update baseline) and "Reject" (revert current content)
 * for a single hunk or an entire file.
 */
public final class HunkApplier {
    private HunkApplier() {
    }

    /**
     * Updates baseline content by applying the given hunk's added lines.
     * Used when the user accepts a hunk: current file content stays untouched,
     * baseline moves forward to include the change so the hunk disappears from diff.
     */
    public static String acceptHunk(String baselineContent, DiffHunk hunk) {
        String[] base = LineDiffEngine.splitLines(baselineContent == null ? "" : baselineContent);
        List<String> out = new ArrayList<>();
        int start = clamp(hunk.getBaseStartLine(), 0, base.length);
        int end = clamp(hunk.getBaseEndLine(), start, base.length);
        for (int i = 0; i < start; i++) {
            out.add(base[i]);
        }
        out.addAll(hunk.getAddedLines());
        for (int i = end; i < base.length; i++) {
            out.add(base[i]);
        }
        return LineDiffEngine.joinLines(out);
    }

    /**
     * Reverts the given hunk in current content back to baseline lines.
     * Used when the user rejects a hunk.
     */
    public static String rejectHunk(String currentContent, DiffHunk hunk) {
        String[] cur = LineDiffEngine.splitLines(currentContent == null ? "" : currentContent);
        List<String> out = new ArrayList<>();
        int start = clamp(hunk.getCurrentStartLine(), 0, cur.length);
        int end = clamp(hunk.getCurrentEndLine(), start, cur.length);
        for (int i = 0; i < start; i++) {
            out.add(cur[i]);
        }
        out.addAll(hunk.getDeletedLines());
        for (int i = end; i < cur.length; i++) {
            out.add(cur[i]);
        }
        return LineDiffEngine.joinLines(out);
    }

    private static int clamp(int value, int min, int max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }
}
