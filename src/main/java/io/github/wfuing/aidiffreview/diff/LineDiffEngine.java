package io.github.wfuing.aidiffreview.diff;

import io.github.wfuing.aidiffreview.model.DiffHunk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java line-based diff engine using common prefix/suffix trimming + LCS dynamic programming.
 * Produces contiguous {@link DiffHunk}s suitable for inline accept/reject operations.
 *
 * <p>Lines are represented as <em>tokens including their terminating newline</em>. This keeps
 * accept/reject byte-exact (including CRLF and a missing final newline) and makes an empty file
 * contain zero lines instead of one artificial empty line.</p>
 */
public final class LineDiffEngine {
    private static final long MAX_DP_CELLS = 4_000_000L;

    private LineDiffEngine() {
    }

    /**
     * Splits content into line tokens. Every token contains its original line terminator
     * ({@code "\n"} or {@code "\r\n"}); only the last token may omit one.
     * Empty content is represented by an empty array.
     */
    public static String[] splitLines(String text) {
        if (text == null || text.isEmpty()) {
            return new String[0];
        }
        List<String> tokens = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                tokens.add(text.substring(start, i + 1));
                start = i + 1;
            }
        }
        if (start < text.length()) {
            tokens.add(text.substring(start));
        }
        return tokens.toArray(new String[0]);
    }

    /**
     * Concatenates line tokens back into the original text without adding or dropping newlines.
     */
    public static String joinLines(List<String> lines) {
        return String.join("", lines);
    }

    public static List<DiffHunk> computeHunks(String baselineContent, String currentContent) {
        String base = baselineContent == null ? "" : baselineContent;
        String curr = currentContent == null ? "" : currentContent;
        if (base.equals(curr)) {
            return Collections.emptyList();
        }

        String[] a = splitLines(base);
        String[] b = splitLines(curr);

        int prefix = 0;
        int maxPrefix = Math.min(a.length, b.length);
        while (prefix < maxPrefix && a[prefix].equals(b[prefix])) {
            prefix++;
        }

        int suffix = 0;
        while (suffix < a.length - prefix
                && suffix < b.length - prefix
                && a[a.length - 1 - suffix].equals(b[b.length - 1 - suffix])) {
            suffix++;
        }

        int aMidStart = prefix;
        int aMidEnd = a.length - suffix;
        int bMidStart = prefix;
        int bMidEnd = b.length - suffix;

        List<int[]> matches = new ArrayList<>();
        for (int i = 0; i < prefix; i++) {
            matches.add(new int[]{i, i});
        }
        matches.addAll(computeMiddleMatches(a, b, aMidStart, aMidEnd, bMidStart, bMidEnd));
        for (int k = 0; k < suffix; k++) {
            matches.add(new int[]{a.length - suffix + k, b.length - suffix + k});
        }

        List<DiffHunk> hunks = new ArrayList<>();
        int hunkIndex = 0;
        int aCursor = 0;
        int bCursor = 0;

        for (int[] match : matches) {
            int ma = match[0];
            int mb = match[1];
            if (ma > aCursor || mb > bCursor) {
                hunks.add(createHunk(hunkIndex++, a, b, aCursor, ma, bCursor, mb));
            }
            aCursor = ma + 1;
            bCursor = mb + 1;
        }

        if (aCursor < a.length || bCursor < b.length) {
            hunks.add(createHunk(hunkIndex, a, b, aCursor, a.length, bCursor, b.length));
        }
        return splitIntoLineHunks(hunks);
    }

    /**
     * Splits each contiguous change block into single-line review units so Confirm/Cancel can be
     * performed on every changed line. Modified lines are paired one-to-one; surplus old or new
     * lines become individual deletions or insertions.
     */
    private static List<DiffHunk> splitIntoLineHunks(List<DiffHunk> blocks) {
        List<DiffHunk> lineHunks = new ArrayList<>();
        int index = 0;
        for (DiffHunk block : blocks) {
            List<String> deleted = block.getDeletedLines();
            List<String> added = block.getAddedLines();
            int paired = Math.min(deleted.size(), added.size());
            for (int i = 0; i < paired; i++) {
                lineHunks.add(new DiffHunk(
                        index++,
                        block.getBaseStartLine() + i,
                        block.getBaseStartLine() + i + 1,
                        block.getCurrentStartLine() + i,
                        block.getCurrentStartLine() + i + 1,
                        Collections.singletonList(deleted.get(i)),
                        Collections.singletonList(added.get(i))
                ));
            }
            for (int i = paired; i < deleted.size(); i++) {
                lineHunks.add(new DiffHunk(
                        index++,
                        block.getBaseStartLine() + i,
                        block.getBaseStartLine() + i + 1,
                        block.getCurrentStartLine() + paired,
                        block.getCurrentStartLine() + paired,
                        Collections.singletonList(deleted.get(i)),
                        Collections.emptyList()
                ));
            }
            for (int i = paired; i < added.size(); i++) {
                lineHunks.add(new DiffHunk(
                        index++,
                        block.getBaseStartLine() + paired,
                        block.getBaseStartLine() + paired,
                        block.getCurrentStartLine() + i,
                        block.getCurrentStartLine() + i + 1,
                        Collections.emptyList(),
                        Collections.singletonList(added.get(i))
                ));
            }
        }
        return lineHunks;
    }

    private static DiffHunk createHunk(int index, String[] a, String[] b, int aStart, int aEnd, int bStart, int bEnd) {
        List<String> deleted = new ArrayList<>(Math.max(0, aEnd - aStart));
        for (int i = aStart; i < aEnd; i++) {
            deleted.add(a[i]);
        }
        List<String> added = new ArrayList<>(Math.max(0, bEnd - bStart));
        for (int i = bStart; i < bEnd; i++) {
            added.add(b[i]);
        }
        return new DiffHunk(index, aStart, aEnd, bStart, bEnd, deleted, added);
    }

    private static List<int[]> computeMiddleMatches(String[] a, String[] b, int aStart, int aEnd, int bStart, int bEnd) {
        int n = aEnd - aStart;
        int m = bEnd - bStart;
        List<int[]> pairs = new ArrayList<>();

        if (n == 0 || m == 0) {
            return pairs;
        }

        long cells = (long) (n + 1) * (long) (m + 1);
        if (cells > MAX_DP_CELLS) {
            // Fallback for huge rewrite blocks: treat middle as a single replacement hunk.
            return pairs;
        }

        int[][] dp = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            String lineA = a[aStart + i];
            for (int j = m - 1; j >= 0; j--) {
                if (lineA.equals(b[bStart + j])) {
                    dp[i][j] = dp[i + 1][j + 1] + 1;
                } else {
                    dp[i][j] = Math.max(dp[i + 1][j], dp[i][j + 1]);
                }
            }
        }

        int i = 0;
        int j = 0;
        while (i < n && j < m) {
            if (a[aStart + i].equals(b[bStart + j])) {
                pairs.add(new int[]{aStart + i, bStart + j});
                i++;
                j++;
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                i++;
            } else {
                j++;
            }
        }
        return pairs;
    }
}
