package io.github.wfuing.aidiffreview.model;

import java.util.Collections;
import java.util.List;

/**
 * Tracks a single file's review baseline, current content, and computed hunks.
 */
public final class FileReviewState {
    private final String filePath;
    private final String relativePath;
    private final ChangeKind changeKind;
    private final String baselineContent;
    private final String currentContent;
    private final List<DiffHunk> hunks;
    private final long lastUpdatedAt;
    private final boolean externalChangeDetected;

    public FileReviewState(
            String filePath,
            String relativePath,
            ChangeKind changeKind,
            String baselineContent,
            String currentContent,
            List<DiffHunk> hunks,
            long lastUpdatedAt,
            boolean externalChangeDetected
    ) {
        this.filePath = filePath;
        this.relativePath = relativePath;
        this.changeKind = changeKind;
        this.baselineContent = baselineContent == null ? "" : baselineContent;
        this.currentContent = currentContent == null ? "" : currentContent;
        this.hunks = hunks == null ? Collections.emptyList() : Collections.unmodifiableList(hunks);
        this.lastUpdatedAt = lastUpdatedAt;
        this.externalChangeDetected = externalChangeDetected;
    }

    public String getFilePath() {
        return filePath;
    }

    public String getRelativePath() {
        return relativePath;
    }

    public ChangeKind getChangeKind() {
        return changeKind;
    }

    public String getBaselineContent() {
        return baselineContent;
    }

    public String getCurrentContent() {
        return currentContent;
    }

    public List<DiffHunk> getHunks() {
        return hunks;
    }

    public long getLastUpdatedAt() {
        return lastUpdatedAt;
    }

    public boolean isExternalChangeDetected() {
        return externalChangeDetected;
    }

    public int getTotalAddedLines() {
        int sum = 0;
        for (DiffHunk hunk : hunks) {
            sum += hunk.getAddedCount();
        }
        return sum;
    }

    public int getTotalDeletedLines() {
        int sum = 0;
        for (DiffHunk hunk : hunks) {
            sum += hunk.getDeletedCount();
        }
        return sum;
    }

    public boolean hasPendingChanges() {
        return !hunks.isEmpty()
                || changeKind == ChangeKind.DELETED
                || (changeKind == ChangeKind.ADDED && !currentContent.isEmpty());
    }
}
