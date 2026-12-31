package io.github.wfuing.aidiffreview.model;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Represents a contiguous line-level diff hunk between baseline (original) and current (modified) content.
 * Line indices are 0-based, with [start, end) half-open intervals.
 */
public final class DiffHunk {
    public enum Type {
        INSERT,
        DELETE,
        REPLACE
    }

    private final int index;
    private final int baseStartLine;
    private final int baseEndLine;
    private final int currentStartLine;
    private final int currentEndLine;
    private final List<String> deletedLines;
    private final List<String> addedLines;

    public DiffHunk(
            int index,
            int baseStartLine,
            int baseEndLine,
            int currentStartLine,
            int currentEndLine,
            List<String> deletedLines,
            List<String> addedLines
    ) {
        this.index = index;
        this.baseStartLine = baseStartLine;
        this.baseEndLine = baseEndLine;
        this.currentStartLine = currentStartLine;
        this.currentEndLine = currentEndLine;
        this.deletedLines = deletedLines == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(deletedLines);
        this.addedLines = addedLines == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(addedLines);
    }

    public int getIndex() {
        return index;
    }

    public int getBaseStartLine() {
        return baseStartLine;
    }

    public int getBaseEndLine() {
        return baseEndLine;
    }

    public int getCurrentStartLine() {
        return currentStartLine;
    }

    public int getCurrentEndLine() {
        return currentEndLine;
    }

    public List<String> getDeletedLines() {
        return deletedLines;
    }

    public List<String> getAddedLines() {
        return addedLines;
    }

    public int getAddedCount() {
        return addedLines.size();
    }

    public int getDeletedCount() {
        return deletedLines.size();
    }

    public Type getType() {
        if (deletedLines.isEmpty()) {
            return Type.INSERT;
        }
        if (addedLines.isEmpty()) {
            return Type.DELETE;
        }
        return Type.REPLACE;
    }

    /**
     * Anchor line in the current document where overlays/inlays should attach.
     */
    public int getAnchorLine(int totalCurrentLines) {
        if (totalCurrentLines <= 0) {
            return 0;
        }
        if (currentStartLine >= totalCurrentLines) {
            return totalCurrentLines - 1;
        }
        return Math.max(0, currentStartLine);
    }

    public boolean containsCurrentLine(int line) {
        if (currentEndLine > currentStartLine) {
            return line >= currentStartLine && line < currentEndLine;
        }
        return line == currentStartLine || (currentStartLine > 0 && line == currentStartLine - 1);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DiffHunk)) return false;
        DiffHunk that = (DiffHunk) o;
        return index == that.index
                && baseStartLine == that.baseStartLine
                && baseEndLine == that.baseEndLine
                && currentStartLine == that.currentStartLine
                && currentEndLine == that.currentEndLine
                && Objects.equals(deletedLines, that.deletedLines)
                && Objects.equals(addedLines, that.addedLines);
    }

    @Override
    public int hashCode() {
        return Objects.hash(index, baseStartLine, baseEndLine, currentStartLine, currentEndLine, deletedLines, addedLines);
    }

    @Override
    public String toString() {
        return "DiffHunk{" +
                "index=" + index +
                ", type=" + getType() +
                ", base=[" + baseStartLine + "," + baseEndLine + ")" +
                ", current=[" + currentStartLine + "," + currentEndLine + ")" +
                ", +" + addedLines.size() + "/-" + deletedLines.size() +
                '}';
    }
}
