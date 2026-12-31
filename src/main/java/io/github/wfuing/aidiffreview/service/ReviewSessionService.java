package io.github.wfuing.aidiffreview.service;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.Alarm;
import com.intellij.util.concurrency.AppExecutorUtil;
import io.github.wfuing.aidiffreview.diff.HunkApplier;
import io.github.wfuing.aidiffreview.diff.LineDiffEngine;
import io.github.wfuing.aidiffreview.model.ChangeKind;
import io.github.wfuing.aidiffreview.model.DiffHunk;
import io.github.wfuing.aidiffreview.model.FileReviewState;
import io.github.wfuing.aidiffreview.settings.AiDiffReviewSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Core review session service.
 *
 * <p>The service is deliberately agent-agnostic: it keeps a baseline snapshot per file and compares
 * it with the file content on disk. External writes by Codex, Claude Code, or any other process are
 * picked up through IntelliJ VFS events. Accepting a hunk moves the baseline forward; rejecting a
 * hunk (or file) writes the old content back through an undoable IntelliJ command.</p>
 *
 * <p>All mutable review state is guarded by {@link #lock}. VFS work and diffing may run on pooled
 * threads; Swing mutation is always dispatched to the EDT by {@link #notifyListeners()}.</p>
 */
public class ReviewSessionService implements Disposable {
    private static final Logger LOG = Logger.getInstance(ReviewSessionService.class);
    private static final long MAX_TRACKED_FILE_CHARS = 2_000_000L;
    private static final int SCAN_DELAY_MS = 350;
    private static final long GIT_TIMEOUT_SECONDS = 5;

    private final Project project;
    private final Object lock = new Object();

    /** Current review states keyed by absolute file path. */
    private final Map<String, FileReviewState> states = new LinkedHashMap<>();
    /** Baseline snapshots keyed by absolute file path. Mirrored to local project settings. */
    private final Map<String, String> baselines = new HashMap<>();

    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    private final Alarm scanAlarm;
    private final Runnable scanTask = this::runScheduledScan;
    private final Set<String> pendingPaths = ConcurrentHashMap.newKeySet();
    private final Set<String> pendingCreatedPaths = ConcurrentHashMap.newKeySet();
    private final Set<String> pendingDeletedPaths = ConcurrentHashMap.newKeySet();

    private final AtomicBoolean gitReconcileInFlight = new AtomicBoolean(false);
    private final ScheduledFuture<?> gitPollFuture;
    private volatile @Nullable GitResolutionNotice lastGitResolution;

    private volatile boolean disposed;

    public ReviewSessionService(Project project) {
        this.project = project;
        this.scanAlarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, this);

        AiDiffReviewSettings settings = getSettings();
        if (settings != null) {
            synchronized (lock) {
                baselines.putAll(settings.getAllBaselines());
            }
        }
        this.gitPollFuture = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(() -> {
            if (!disposed && !project.isDisposed()) {
                reconcileWithGitNow();
            }
        }, 1500, 2500, TimeUnit.MILLISECONDS);
    }

    /** Files that were auto-confirmed after a Git commit/merge was detected. */
    public static final class GitResolutionNotice {
        private final String commit;
        private final List<String> files;
        private final List<GitResolvedFile> resolved;
        private final long timestamp;

        private GitResolutionNotice(String commit, List<GitResolvedFile> resolved, long timestamp) {
            this.commit = commit;
            List<String> names = new ArrayList<>();
            for (GitResolvedFile file : resolved) {
                names.add(file.getRelativePath());
            }
            this.files = Collections.unmodifiableList(names);
            this.resolved = Collections.unmodifiableList(new ArrayList<>(resolved));
            this.timestamp = timestamp;
        }

        public String getCommit() {
            return commit;
        }

        public List<String> getFiles() {
            return files;
        }

        public List<GitResolvedFile> getResolved() {
            return resolved;
        }

        public long getTimestamp() {
            return timestamp;
        }
    }

    /** Line-level summary of pending changes that are now part of Git HEAD. */
    public static final class GitResolvedFile {
        private final String relativePath;
        private final List<String> lineRanges;
        private final int addedLines;
        private final int deletedLines;
        private final int remainingHunks;

        private GitResolvedFile(
                String relativePath,
                List<String> lineRanges,
                int addedLines,
                int deletedLines,
                int remainingHunks
        ) {
            this.relativePath = relativePath;
            this.lineRanges = Collections.unmodifiableList(new ArrayList<>(lineRanges));
            this.addedLines = addedLines;
            this.deletedLines = deletedLines;
            this.remainingHunks = remainingHunks;
        }

        public String getRelativePath() {
            return relativePath;
        }

        public List<String> getLineRanges() {
            return lineRanges;
        }

        public int getAddedLines() {
            return addedLines;
        }

        public int getDeletedLines() {
            return deletedLines;
        }

        public int getRemainingHunks() {
            return remainingHunks;
        }
    }

    public @Nullable GitResolutionNotice getLastGitResolution() {
        return isPluginEnabled() ? lastGitResolution : null;
    }

    public static ReviewSessionService getInstance(@NotNull Project project) {
        return project.getService(ReviewSessionService.class);
    }

    private @Nullable AiDiffReviewSettings getSettings() {
        return AiDiffReviewSettings.getInstance(project);
    }

    public Project getProject() {
        return project;
    }

    /** Master switch state. Defaults to enabled when settings are not available. */
    public boolean isPluginEnabled() {
        AiDiffReviewSettings settings = getSettings();
        return settings == null || settings.isPluginEnabled();
    }

    /**
     * Applies a master-switch change immediately. Disabling cancels queued scans and hides all
     * pending state; enabling resynchronizes tracked baselines and restores the UI listeners.
     */
    public void onPluginEnabledChanged(boolean enabled) {
        if (disposed) {
            return;
        }
        if (!enabled) {
            scanAlarm.cancelAllRequests();
            pendingPaths.clear();
            pendingCreatedPaths.clear();
            pendingDeletedPaths.clear();
            lastGitResolution = null;
            notifyListeners();
            return;
        }
        notifyListeners();
        rescanTrackedFiles();
    }

    // ---------------------------------------------------------------------
    // Listener management
    // ---------------------------------------------------------------------

    public void addListener(@NotNull Runnable listener) {
        listeners.addIfAbsent(listener);
    }

    public void removeListener(@NotNull Runnable listener) {
        listeners.remove(listener);
    }

    private void notifyListeners() {
        if (disposed) {
            return;
        }
        Runnable dispatcher = () -> {
            if (disposed) {
                return;
            }
            for (Runnable listener : listeners) {
                try {
                    listener.run();
                } catch (Throwable error) {
                    LOG.warn("Agent Diff Review listener failed", error);
                }
            }
        };
        Application application = ApplicationManager.getApplication();
        if (application.isDispatchThread()) {
            dispatcher.run();
        } else {
            application.invokeLater(dispatcher);
        }
    }

    // ---------------------------------------------------------------------
    // External change detection entry points (called from watcher/startup)
    // ---------------------------------------------------------------------

    public void markFileCreated(@NotNull String path) {
        if (disposed || !isWatchingEnabled()) {
            return;
        }
        pendingPaths.add(path);
        pendingCreatedPaths.add(path);
        scheduleAlarm();
    }

    public void markFileDeleted(@NotNull String path) {
        if (disposed || !isWatchingEnabled()) {
            return;
        }
        pendingPaths.add(path);
        pendingDeletedPaths.add(path);
        scheduleAlarm();
    }

    public void markFileChanged(@NotNull String path) {
        if (disposed || !isWatchingEnabled()) {
            return;
        }
        pendingPaths.add(path);
        scheduleAlarm();
    }

    /**
     * A rename is represented as a delete of the old path plus an addition at the new path.
     * That makes Reject restore the original file name and delete the renamed copy instead of
     * silently leaving both paths in a half-reverted state.
     */
    public void markPathRenamed(@NotNull String oldPath, @NotNull String newPath) {
        if (disposed || oldPath.equals(newPath) || !isWatchingEnabled()) {
            return;
        }
        synchronized (lock) {
            states.remove(oldPath);
            states.remove(newPath);
            baselines.remove(newPath);
        }
        AiDiffReviewSettings settings = getSettings();
        if (settings != null) {
            settings.removeBaseline(newPath);
        }
        pendingPaths.add(oldPath);
        pendingPaths.add(newPath);
        pendingDeletedPaths.add(oldPath);
        pendingCreatedPaths.add(newPath);
        scheduleAlarm();
    }

    private boolean isWatchingEnabled() {
        AiDiffReviewSettings settings = getSettings();
        return isPluginEnabled() && (settings == null || settings.isWatchExternalChanges());
    }

    private void scheduleScan(@NotNull String path) {
        if (disposed || !isWatchingEnabled()) {
            return;
        }
        pendingPaths.add(path);
        scheduleAlarm();
    }

    private void scheduleAlarm() {
        if (disposed) {
            return;
        }
        scanAlarm.cancelRequest(scanTask);
        scanAlarm.addRequest(scanTask, SCAN_DELAY_MS);
    }

    private void runScheduledScan() {
        flushPendingChanges();
    }

    /**
     * Processes all queued VFS events immediately. Normally called by the debounced alarm; tests
     * and the Refresh button may call it directly.
     */
    public void flushPendingChanges() {
        if (disposed) {
            return;
        }
        if (!isPluginEnabled()) {
            scanAlarm.cancelAllRequests();
            pendingPaths.clear();
            pendingCreatedPaths.clear();
            pendingDeletedPaths.clear();
            return;
        }
        List<String> paths = new ArrayList<>(pendingPaths);
        List<String> created = new ArrayList<>(pendingCreatedPaths);
        List<String> deleted = new ArrayList<>(pendingDeletedPaths);
        pendingPaths.clear();
        pendingCreatedPaths.clear();
        pendingDeletedPaths.clear();
        if (paths.isEmpty()) {
            return;
        }
        processChangedPaths(paths, created, deleted);
    }

    /**
     * Re-scans files that already have a baseline. Called at startup to restore pending review
     * items that were modified while the IDE was closed.
     */
    public void rescanTrackedFiles() {
        if (!isWatchingEnabled()) {
            return;
        }
        enqueueTrackedFiles();
    }

    /**
     * Explicit user refresh: ignores the watch switch and re-checks every tracked baseline.
     */
    public void refreshTrackedFiles() {
        if (disposed || !isPluginEnabled()) {
            return;
        }
        enqueueTrackedFiles();
    }

    private void enqueueTrackedFiles() {
        if (disposed) {
            return;
        }
        synchronized (lock) {
            pendingPaths.addAll(baselines.keySet());
            pendingPaths.addAll(states.keySet());
        }
        scheduleAlarm();
    }

    /**
     * Captures the pre-change baseline for a file when it is first opened or seen. If a persisted
     * baseline exists it is reused. Otherwise Git HEAD is preferred for tracked files so existing
     * uncommitted work can still be reviewed; untracked files use their current content.
     */
    public void captureBaselineIfAbsent(@NotNull VirtualFile file) {
        if (disposed || !isPluginEnabled() || file.isDirectory() || isIgnoredPath(file.getPath())) {
            return;
        }
        String path = file.getPath();
        boolean known;
        synchronized (lock) {
            known = baselines.containsKey(path);
        }
        if (known) {
            return;
        }
        String content = readFileContent(file);
        if (content == null || content.length() > MAX_TRACKED_FILE_CHARS) {
            return;
        }

        String baseline = content;
        AiDiffReviewSettings settings = getSettings();
        if (settings == null || settings.isUseGitBaselineFallback()) {
            String gitHead = readGitHeadContent(file);
            if (gitHead != null) {
                baseline = gitHead;
            }
        }

        boolean inserted = false;
        synchronized (lock) {
            if (!baselines.containsKey(path)) {
                baselines.put(path, baseline);
                setPersistedBaseline(path, baseline);
                inserted = true;
            }
        }
        if (inserted && !baseline.equals(content)) {
            scheduleScan(path);
        }
    }

    public void captureBaselineForContent(@NotNull String path, @NotNull String content) {
        if (!isPluginEnabled()) {
            return;
        }
        synchronized (lock) {
            if (!baselines.containsKey(path)) {
                baselines.put(path, content);
                setPersistedBaseline(path, content);
            }
        }
    }

    /**
     * Recomputes pending hunks from live editor text without touching the disk. Unsaved manual edits
     * therefore become reviewable: Confirm &amp; Save persists them, Cancel restores the baseline.
     */
    public void updateDraftContent(@NotNull String path, @NotNull String content) {
        if (disposed || !isPluginEnabled() || content.length() > MAX_TRACKED_FILE_CHARS || isIgnoredPath(path)) {
            return;
        }
        String basePath = project.getBasePath();
        if (!isInsideProject(path, basePath)) {
            return;
        }
        String baseline;
        synchronized (lock) {
            baseline = baselines.get(path);
        }
        if (baseline == null) {
            return;
        }
        List<DiffHunk> hunks = LineDiffEngine.computeHunks(baseline, content);
        boolean changed;
        synchronized (lock) {
            if (hunks.isEmpty()) {
                changed = states.remove(path) != null;
            } else {
                FileReviewState old = states.get(path);
                ChangeKind kind = (baseline.isEmpty() && !content.isEmpty())
                        ? ChangeKind.ADDED
                        : (old != null && old.getChangeKind() == ChangeKind.DELETED
                        ? ChangeKind.DELETED
                        : ChangeKind.MODIFIED);
                FileReviewState newState = new FileReviewState(
                        path,
                        relativize(path),
                        kind,
                        baseline,
                        content,
                        hunks,
                        System.currentTimeMillis(),
                        false
                );
                changed = updateStateLocked(path, newState);
            }
        }
        if (changed) {
            notifyListeners();
        }
    }

    private void setPersistedBaseline(String path, String content) {
        AiDiffReviewSettings settings = getSettings();
        if (settings != null) {
            settings.putBaseline(path, content);
        }
    }

    // ---------------------------------------------------------------------
    // VFS scan processing
    // ---------------------------------------------------------------------

    private void processChangedPaths(List<String> paths, List<String> createdPaths, List<String> deletedPaths) {
        String basePath = project.getBasePath();
        boolean changed = false;

        for (String path : paths) {
            if (disposed) {
                return;
            }
            if (isIgnoredPath(path) || !isInsideProject(path, basePath)) {
                continue;
            }
            boolean created = createdPaths.contains(path);
            boolean deleted = deletedPaths.contains(path);

            VirtualFile file = LocalFileSystem.getInstance().findFileByPath(path);
            if (file != null && file.isValid() && (file.isDirectory() || isBinary(file))) {
                continue;
            }
            if (deleted || file == null || !file.isValid()) {
                changed |= processDeletedPath(path);
                continue;
            }
            String currentContent = readFileContent(file);
            if (currentContent == null || currentContent.length() > MAX_TRACKED_FILE_CHARS) {
                continue;
            }
            changed |= processExistingFile(file, path, currentContent, created);
        }
        if (changed) {
            notifyListeners();
        }
    }

    private boolean processDeletedPath(String path) {
        String baseline;
        synchronized (lock) {
            baseline = baselines.get(path);
        }
        if (baseline == null) {
            AiDiffReviewSettings settings = getSettings();
            if (settings == null || settings.isUseGitBaselineFallback()) {
                String gitHead = readGitHeadViaCli(path, StandardCharsets.UTF_8);
                if (gitHead != null) {
                    baseline = gitHead;
                    synchronized (lock) {
                        baselines.put(path, gitHead);
                        setPersistedBaseline(path, gitHead);
                    }
                }
            }
        }
        if (baseline == null || baseline.isEmpty()) {
            synchronized (lock) {
                return states.remove(path) != null;
            }
        }
        List<DiffHunk> hunks = LineDiffEngine.computeHunks(baseline, "");
        FileReviewState newState = new FileReviewState(
                path,
                relativize(path),
                ChangeKind.DELETED,
                baseline,
                "",
                hunks,
                System.currentTimeMillis(),
                true
        );
        synchronized (lock) {
            return updateStateLocked(path, newState);
        }
    }

    private boolean processExistingFile(VirtualFile file, String path, String currentContent, boolean created) {
        String baseline;
        boolean baselineKnown;

        synchronized (lock) {
            if (baselines.containsKey(path)) {
                baseline = baselines.get(path);
                baselineKnown = true;
            } else if (created) {
                baseline = "";
                baselineKnown = true;
                baselines.put(path, baseline);
                setPersistedBaseline(path, baseline);
            } else {
                baseline = null;
                baselineKnown = false;
            }
        }

        if (!baselineKnown) {
            AiDiffReviewSettings settings = getSettings();
            boolean useGit = settings == null || settings.isUseGitBaselineFallback();
            String gitHead = useGit ? readGitHeadContent(file) : null;
            if (gitHead != null) {
                baseline = gitHead;
                synchronized (lock) {
                    baselines.put(path, gitHead);
                    setPersistedBaseline(path, gitHead);
                }
            } else {
                // Unknown origin: adopt current content as baseline so pre-existing files are not
                // reported as pending changes on first sight.
                synchronized (lock) {
                    baselines.put(path, currentContent);
                    setPersistedBaseline(path, currentContent);
                    return states.remove(path) != null;
                }
            }
        }

        List<DiffHunk> hunks = LineDiffEngine.computeHunks(baseline, currentContent);
        ChangeKind kind = (baseline.isEmpty() && !currentContent.isEmpty())
                ? ChangeKind.ADDED
                : ChangeKind.MODIFIED;

        synchronized (lock) {
            if (hunks.isEmpty()) {
                return states.remove(path) != null;
            }
            FileReviewState newState = new FileReviewState(
                    path,
                    relativize(path),
                    kind,
                    baseline,
                    currentContent,
                    hunks,
                    System.currentTimeMillis(),
                    true
            );
            return updateStateLocked(path, newState);
        }
    }

    private boolean updateStateLocked(String path, FileReviewState newState) {
        FileReviewState old = states.get(path);
        if (old != null
                && old.getChangeKind() == newState.getChangeKind()
                && old.getHunks().equals(newState.getHunks())) {
            // Keep the latest snapshot but do not rebuild the UI for an identical diff.
            states.put(path, newState);
            return false;
        }
        states.put(path, newState);
        return true;
    }

    // ---------------------------------------------------------------------
    // Queries
    // ---------------------------------------------------------------------

    public List<FileReviewState> getReviewStates() {
        if (!isPluginEnabled()) {
            return List.of();
        }
        synchronized (lock) {
            List<FileReviewState> list = new ArrayList<>(states.values());
            list.sort(Comparator.comparing(FileReviewState::getRelativePath, String.CASE_INSENSITIVE_ORDER));
            return list;
        }
    }

    public @Nullable FileReviewState getStateForPath(String path) {
        if (path == null || !isPluginEnabled()) {
            return null;
        }
        synchronized (lock) {
            return states.get(path);
        }
    }

    public @Nullable FileReviewState getStateForFile(@Nullable VirtualFile file) {
        if (file == null) {
            return null;
        }
        return getStateForPath(file.getPath());
    }

    public int getPendingFileCount() {
        if (!isPluginEnabled()) {
            return 0;
        }
        synchronized (lock) {
            return states.size();
        }
    }

    public boolean hasPendingChanges() {
        return getPendingFileCount() > 0;
    }

    /**
     * Finds a hunk that contains the given line. Unlike the navigation helper this never selects
     * an unrelated hunk, which prevents keyboard Accept/Reject from changing code the caret is not
     * actually on.
     */
    public @Nullable DiffHunk findHunkAtLine(String path, int line) {
        FileReviewState state = getStateForPath(path);
        if (state == null) {
            return null;
        }
        for (DiffHunk hunk : state.getHunks()) {
            if (hunk.containsCurrentLine(line)) {
                return hunk;
            }
        }
        return null;
    }

    public @Nullable DiffHunk findAdjacentHunk(String path, int currentLine, int direction) {
        FileReviewState state = getStateForPath(path);
        if (state == null || state.getHunks().isEmpty()) {
            return null;
        }
        List<DiffHunk> hunks = state.getHunks();
        if (direction > 0) {
            for (DiffHunk hunk : hunks) {
                if (hunk.getCurrentStartLine() > currentLine) {
                    return hunk;
                }
            }
            return hunks.get(0);
        }
        for (int i = hunks.size() - 1; i >= 0; i--) {
            DiffHunk hunk = hunks.get(i);
            if (hunk.getCurrentStartLine() < currentLine) {
                return hunk;
            }
        }
        return hunks.get(hunks.size() - 1);
    }

    // ---------------------------------------------------------------------
    // Accept / Reject operations
    // ---------------------------------------------------------------------

    /**
     * Accepts one hunk by advancing only that region of the baseline. The working tree is not
     * rewritten and all other hunks remain pending.
     */
    public void acceptHunk(String path, int hunkIndex) {
        FileReviewState state = getStateForPath(path);
        DiffHunk hunk = findHunkByIndex(state, hunkIndex);
        if (state == null || hunk == null) {
            return;
        }
        if (!saveOpenDocument(path)) {
            return;
        }
        String newBaseline = HunkApplier.acceptHunk(state.getBaselineContent(), hunk);
        synchronized (lock) {
            if (states.get(path) != state) {
                return;
            }
            baselines.put(path, newBaseline);
            setPersistedBaseline(path, newBaseline);
        }
        recomputeState(path, state.getCurrentContent(), newBaseline, true);
    }

    /**
     * Rejects one hunk by restoring its baseline lines in the real file. If this removes the last
     * content of a newly-created file, the file itself is deleted.
     */
    public void rejectHunk(String path, int hunkIndex) {
        FileReviewState state = getStateForPath(path);
        DiffHunk hunk = findHunkByIndex(state, hunkIndex);
        if (state == null || hunk == null) {
            return;
        }
        if (state.getChangeKind() == ChangeKind.DELETED) {
            // There is no document anchor to partially edit; a deleted file is an all-or-nothing
            // decision, so rejecting a hunk restores the original file.
            rejectFile(path);
            return;
        }
        String newContent = HunkApplier.rejectHunk(state.getCurrentContent(), hunk);
        boolean removesNewFile = state.getBaselineContent().isEmpty() && newContent.isEmpty();
        if (removesNewFile) {
            if (!deleteFileFromDisk(path)) {
                return;
            }
        } else if (!applyContentToFile(path, state.getCurrentContent(), newContent)) {
            return;
        }
        recomputeState(path, newContent, state.getBaselineContent(), true);
    }

    private void recomputeState(String path, String currentContent, String baselineContent, boolean external) {
        List<DiffHunk> hunks = LineDiffEngine.computeHunks(baselineContent, currentContent);
        boolean changed;
        synchronized (lock) {
            if (hunks.isEmpty()) {
                changed = states.remove(path) != null;
            } else {
                FileReviewState old = states.get(path);
                ChangeKind kind = (baselineContent.isEmpty() && !currentContent.isEmpty())
                        ? ChangeKind.ADDED
                        : (old != null && old.getChangeKind() == ChangeKind.DELETED
                        ? ChangeKind.DELETED
                        : ChangeKind.MODIFIED);
                FileReviewState newState = new FileReviewState(
                        path,
                        relativize(path),
                        kind,
                        baselineContent,
                        currentContent,
                        hunks,
                        System.currentTimeMillis(),
                        external
                );
                changed = updateStateLocked(path, newState);
            }
        }
        if (changed) {
            notifyListeners();
        }
    }

    /**
     * Accepts the reviewed snapshot of one file. Changes written after that snapshot was computed
     * are intentionally left for the next scan instead of being silently accepted.
     */
    public void acceptFile(String path) {
        if (!isPluginEnabled() || getStateForPath(path) == null) {
            return;
        }
        if (!saveOpenDocument(path)) {
            return;
        }
        boolean changed = false;
        synchronized (lock) {
            FileReviewState state = states.get(path);
            if (state == null) {
                return;
            }
            String accepted = state.getChangeKind() == ChangeKind.DELETED ? "" : state.getCurrentContent();
            baselines.put(path, accepted);
            setPersistedBaseline(path, accepted);
            states.remove(path);
            changed = true;
        }
        if (changed) {
            notifyListeners();
        }
    }

    /**
     * Reverts every pending hunk in one file. For a brand-new file this deletes it; for a deleted
     * file it recreates the baseline content; otherwise it writes the baseline back (undoable).
     */
    public void rejectFile(String path) {
        if (!isPluginEnabled()) {
            return;
        }
        FileReviewState state;
        synchronized (lock) {
            state = states.get(path);
        }
        if (state == null) {
            return;
        }

        boolean ok;
        if (state.getChangeKind() == ChangeKind.ADDED && state.getBaselineContent().isEmpty()) {
            ok = deleteFileFromDisk(path);
        } else if (state.getChangeKind() == ChangeKind.DELETED) {
            ok = restoreDeletedFile(path, state.getBaselineContent());
        } else {
            ok = applyContentToFile(path, state.getCurrentContent(), state.getBaselineContent());
        }
        if (!ok) {
            return;
        }
        boolean removed;
        synchronized (lock) {
            removed = states.get(path) == state && states.remove(path) != null;
        }
        if (removed) {
            notifyListeners();
        }
    }

    public void acceptAll() {
        List<FileReviewState> snapshot = getReviewStates();
        if (snapshot.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (FileReviewState state : snapshot) {
            if (!saveOpenDocument(state.getFilePath())) {
                continue;
            }
            synchronized (lock) {
                if (states.get(state.getFilePath()) != state) {
                    continue;
                }
                String accepted = state.getChangeKind() == ChangeKind.DELETED ? "" : state.getCurrentContent();
                baselines.put(state.getFilePath(), accepted);
                setPersistedBaseline(state.getFilePath(), accepted);
                states.remove(state.getFilePath());
                changed = true;
            }
        }
        if (changed) {
            notifyListeners();
        }
    }

    public void rejectAll() {
        for (FileReviewState state : getReviewStates()) {
            if (disposed) {
                return;
            }
            rejectFile(state.getFilePath());
        }
    }

    /**
     * Marks the current on-disk workspace contents (and every known pending state) as the new clean
     * baseline. This snapshots all files that are already tracked; it does not crawl unseen files.
     */
    public void captureCheckpoint() {
        if (!isPluginEnabled()) {
            return;
        }
        Set<String> paths = new LinkedHashSet<>();
        synchronized (lock) {
            paths.addAll(baselines.keySet());
            paths.addAll(states.keySet());
        }
        paths.addAll(pendingPaths);

        Map<String, String> newBaselines = new HashMap<>();
        String basePath = project.getBasePath();
        for (String path : paths) {
            if (disposed) {
                return;
            }
            if (isIgnoredPath(path) || !isInsideProject(path, basePath)) {
                continue;
            }
            String live = readCurrentContent(path);
            FileReviewState state;
            synchronized (lock) {
                state = states.get(path);
            }
            if (live != null) {
                newBaselines.put(path, live);
            } else if (state != null && state.getChangeKind() != ChangeKind.DELETED) {
                newBaselines.put(path, state.getCurrentContent());
            } else {
                newBaselines.put(path, "");
            }
        }

        boolean changed = false;
        synchronized (lock) {
            for (Map.Entry<String, String> entry : newBaselines.entrySet()) {
                baselines.put(entry.getKey(), entry.getValue());
                setPersistedBaseline(entry.getKey(), entry.getValue());
            }
            changed = !states.isEmpty();
            states.clear();
        }
        pendingPaths.clear();
        pendingCreatedPaths.clear();
        pendingDeletedPaths.clear();
        if (changed) {
            notifyListeners();
        }
    }

    /**
     * Loads all uncommitted VCS changes into the review session. VCS "before" content is used as
     * the baseline and the current file on disk is used as the proposed content.
     */
    public void syncFromGit() {
        if (!isPluginEnabled()) {
            return;
        }
        List<Change> changes = new ArrayList<>();
        try {
            ChangeListManager clm = ChangeListManager.getInstance(project);
            ApplicationManager.getApplication().runReadAction(() -> {
                Collection<Change> all = clm.getAllChanges();
                if (all != null) {
                    changes.addAll(all);
                }
            });
        } catch (Throwable error) {
            LOG.warn("Agent Diff Review could not read VCS changes", error);
            changes.clear();
        }

        String basePath = project.getBasePath();
        boolean changed = false;
        for (Change change : changes) {
            if (disposed) {
                return;
            }
            try {
                String path = null;
                ContentRevision beforeRev = change.getBeforeRevision();
                ContentRevision afterRev = change.getAfterRevision();
                if (afterRev != null) {
                    path = afterRev.getFile().getPath();
                } else if (beforeRev != null) {
                    path = beforeRev.getFile().getPath();
                }
                VirtualFile vf = change.getVirtualFile();
                if (path == null && vf != null) {
                    path = vf.getPath();
                }
                if (path == null || isIgnoredPath(path) || !isInsideProject(path, basePath)) {
                    continue;
                }
                if (vf != null && vf.isValid() && (vf.isDirectory() || isBinary(vf))) {
                    continue;
                }

                String before;
                if (beforeRev == null) {
                    before = "";
                } else {
                    before = safeRevisionContent(beforeRev);
                }
                String after;
                if (afterRev == null) {
                    after = "";
                } else if (vf != null && vf.isValid()) {
                    String onDisk = readFileContent(vf);
                    after = onDisk != null ? onDisk : safeRevisionContent(afterRev);
                } else {
                    after = safeRevisionContent(afterRev);
                }
                if (before == null || after == null) {
                    continue;
                }

                ChangeKind kind;
                if (beforeRev == null) {
                    kind = ChangeKind.ADDED;
                } else if (afterRev == null) {
                    kind = ChangeKind.DELETED;
                } else {
                    kind = ChangeKind.MODIFIED;
                }

                List<DiffHunk> hunks = LineDiffEngine.computeHunks(before, after);
                synchronized (lock) {
                    baselines.put(path, before);
                    setPersistedBaseline(path, before);
                    if (hunks.isEmpty()) {
                        changed |= states.remove(path) != null;
                        continue;
                    }
                    FileReviewState newState = new FileReviewState(
                            path,
                            relativize(path),
                            kind,
                            before,
                            after,
                            hunks,
                            System.currentTimeMillis(),
                            false
                    );
                    changed |= updateStateLocked(path, newState);
                }
            } catch (Throwable error) {
                LOG.warn("Agent Diff Review skipped an unreadable VCS change", error);
            }
        }
        if (changed) {
            notifyListeners();
        }
    }

    /**
     * Reconciles pending review items with Git HEAD at changed-line granularity. HEAD content
     * becomes the baseline; only committed lines are resolved, while any remaining uncommitted
     * lines stay pending as a new diff against HEAD.
     */
    public int reconcileWithGitNow() {
        if (disposed || !isPluginEnabled() || project.isDisposed()
                || !gitReconcileInFlight.compareAndSet(false, true)) {
            return 0;
        }
        try {
            List<FileReviewState> snapshot;
            synchronized (lock) {
                if (states.isEmpty()) {
                    return 0;
                }
                snapshot = new ArrayList<>(states.values());
            }
            String basePath = project.getBasePath();
            if (basePath == null) {
                return 0;
            }
            File gitRoot = findGitRoot(new File(basePath));
            if (gitRoot == null) {
                return 0;
            }
            String head = runGitCapture(gitRoot, "rev-parse", "HEAD");
            if (head == null || head.isBlank()) {
                return 0;
            }
            head = head.trim();
            List<GitResolvedFile> resolvedDetails = new ArrayList<>();
            for (FileReviewState state : snapshot) {
                if (disposed) {
                    return 0;
                }
                String filePath = state.getFilePath();
                String relativeToGit = relativeToGitRoot(gitRoot, filePath);
                if (relativeToGit == null) {
                    continue;
                }
                String newBaseline = "";
                if (isTrackedAtGitHead(gitRoot, head, relativeToGit)) {
                    Charset charset = StandardCharsets.UTF_8;
                    VirtualFile vf = LocalFileSystem.getInstance().findFileByPath(filePath);
                    if (vf != null && vf.isValid()) {
                        charset = vf.getCharset();
                    }
                    newBaseline = readGitHeadViaCli(filePath, charset);
                    if (newBaseline == null || newBaseline.length() > MAX_TRACKED_FILE_CHARS) {
                        continue;
                    }
                }
                if (newBaseline.equals(state.getBaselineContent())) {
                    continue;
                }
                List<DiffHunk> committedHunks = LineDiffEngine.computeHunks(state.getBaselineContent(), newBaseline);
                List<DiffHunk> remaining = LineDiffEngine.computeHunks(newBaseline, state.getCurrentContent());
                boolean removed = false;
                synchronized (lock) {
                    if (states.get(filePath) == state) {
                        baselines.put(filePath, newBaseline);
                        setPersistedBaseline(filePath, newBaseline);
                        if (remaining.isEmpty()) {
                            states.remove(filePath);
                            removed = true;
                        } else {
                            ChangeKind kind = newBaseline.isEmpty() && !state.getCurrentContent().isEmpty()
                                    ? ChangeKind.ADDED
                                    : state.getCurrentContent().isEmpty() && !Files.exists(Paths.get(filePath))
                                    ? ChangeKind.DELETED
                                    : ChangeKind.MODIFIED;
                            states.put(filePath, new FileReviewState(
                                    filePath,
                                    relativize(filePath),
                                    kind,
                                    newBaseline,
                                    state.getCurrentContent(),
                                    remaining,
                                    System.currentTimeMillis(),
                                    false
                            ));
                        }
                    }
                }
                if (removed || !remaining.isEmpty()) {
                    int added = 0;
                    int deleted = 0;
                    for (DiffHunk hunk : committedHunks) {
                        added += hunk.getAddedCount();
                        deleted += hunk.getDeletedCount();
                    }
                    resolvedDetails.add(new GitResolvedFile(
                            relativize(filePath),
                            lineRangesForHunks(committedHunks),
                            added,
                            deleted,
                            remaining.size()
                    ));
                }
            }
            if (!resolvedDetails.isEmpty()) {
                resolvedDetails.sort(Comparator.comparing(GitResolvedFile::getRelativePath, String.CASE_INSENSITIVE_ORDER));
                lastGitResolution = new GitResolutionNotice(head, resolvedDetails, System.currentTimeMillis());
                notifyListeners();
                notifyGitResolved(resolvedDetails);
            }
            return resolvedDetails.size();
        } finally {
            gitReconcileInFlight.set(false);
        }
    }

    private static List<String> lineRangesForHunks(List<DiffHunk> hunks) {
        List<String> ranges = new ArrayList<>();
        for (DiffHunk hunk : hunks) {
            int start;
            int end;
            if (!hunk.getAddedLines().isEmpty()) {
                start = hunk.getCurrentStartLine() + 1;
                end = hunk.getCurrentEndLine();
            } else {
                start = hunk.getBaseStartLine() + 1;
                end = hunk.getBaseEndLine();
            }
            if (end < start) {
                end = start;
            }
            ranges.add(start == end ? "L" + start : "L" + start + "-L" + end);
        }
        return ranges;
    }

    private static @Nullable String relativeToGitRoot(File gitRoot, String filePath) {
        try {
            Path rootPath = gitRoot.toPath().toAbsolutePath().normalize();
            Path file = Paths.get(filePath).toAbsolutePath().normalize();
            if (!file.startsWith(rootPath)) {
                return null;
            }
            return rootPath.relativize(file).toString().replace(File.separatorChar, '/');
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isTrackedAtGitHead(File gitRoot, String head, String relativePath) {
        Integer exit = runGitExitCode(gitRoot, "cat-file", "-e", head + ":" + relativePath);
        return exit != null && exit == 0;
    }

    private static @Nullable Integer runGitExitCode(File gitRoot, String... args) {
        try {
            List<String> command = new ArrayList<>();
            command.add("git");
            command.add("-C");
            command.add(gitRoot.getAbsolutePath());
            Collections.addAll(command, args);
            Process process = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return process.exitValue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable String runGitCapture(File gitRoot, String... args) {
        try {
            List<String> command = new ArrayList<>();
            command.add("git");
            command.add("-C");
            command.add(gitRoot.getAbsolutePath());
            Collections.addAll(command, args);
            Process process = new ProcessBuilder(command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            byte[] out = process.getInputStream().readAllBytes();
            if (!process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return process.exitValue() == 0 ? new String(out, StandardCharsets.UTF_8) : null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void notifyGitResolved(List<GitResolvedFile> files) {
        Runnable notifier = () -> {
            if (disposed || project.isDisposed()) {
                return;
            }
            boolean zh = "zh".equalsIgnoreCase(Locale.getDefault().getLanguage());
            StringBuilder rows = new StringBuilder();
            int shownCount = Math.min(files.size(), 6);
            for (int i = 0; i < shownCount; i++) {
                GitResolvedFile file = files.get(i);
                List<String> ranges = file.getLineRanges();
                int rangeCount = Math.min(ranges.size(), 4);
                String shownRanges = String.join(", ", ranges.subList(0, rangeCount))
                        + (ranges.size() > rangeCount ? "…" : "");
                if (i > 0) {
                    rows.append('\n');
                }
                rows.append(file.getRelativePath())
                        .append(": ")
                        .append(shownRanges)
                        .append(" (+").append(file.getAddedLines()).append(" -").append(file.getDeletedLines()).append(")");
                if (file.getRemainingHunks() > 0) {
                    rows.append(zh
                            ? "，剩余 " + file.getRemainingHunks() + " 行待确认"
                            : ", " + file.getRemainingHunks() + " line(s) still pending");
                }
            }
            if (files.size() > shownCount) {
                rows.append(zh ? "\n…共 " + files.size() + " 个文件" : "\n…" + files.size() + " files total");
            }
            String message = zh
                    ? "已合并到 Git：以下行级改动已自动确认。\n" + rows
                    : "Merged into Git: these line-level changes were auto-confirmed.\n" + rows;
            try {
                NotificationGroupManager.getInstance()
                        .getNotificationGroup("Agent Diff Review")
                        .createNotification("Agent Diff Review", message, NotificationType.INFORMATION)
                        .notify(project);
            } catch (Throwable ignored) {
                // Notifications are best-effort.
            }
        };
        if (ApplicationManager.getApplication().isDispatchThread()) {
            notifier.run();
        } else {
            ApplicationManager.getApplication().invokeLater(notifier);
        }
    }

    private @Nullable String safeRevisionContent(ContentRevision revision) {
        try {
            return ReadAction.compute(revision::getContent);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable DiffHunk findHunkByIndex(@Nullable FileReviewState state, int hunkIndex) {
        if (state == null) {
            return null;
        }
        for (DiffHunk hunk : state.getHunks()) {
            if (hunk.getIndex() == hunkIndex) {
                return hunk;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // File writes (always on EDT, inside an undoable write command)
    // ---------------------------------------------------------------------

    private boolean applyContentToFile(String path, String expectedOldContent, String newContent) {
        if (expectedOldContent != null && expectedOldContent.equals(newContent)) {
            return true;
        }
        VirtualFile file = LocalFileSystem.getInstance().findFileByPath(path);
        if (file == null || !file.isValid()) {
            return false;
        }
        return runOnEdtAndWait(() -> {
            if (disposed || project.isDisposed()) {
                return false;
            }
            boolean[] ok = {false};
            try {
                WriteCommandAction.runWriteCommandAction(project, "Agent Diff Review: Reject Changes", null, () -> {
                    if (!file.isValid()) {
                        return;
                    }
                    try {
                        Document cachedDocument = FileDocumentManager.getInstance().getCachedDocument(file);
                        if (cachedDocument != null) {
                            if (!cachedDocument.getText().equals(newContent)) {
                                cachedDocument.setText(newContent);
                            }
                            FileDocumentManager.getInstance().saveDocument(cachedDocument);
                        } else {
                            VfsUtil.saveText(file, newContent);
                        }
                        ok[0] = true;
                    } catch (IOException | RuntimeException error) {
                        reportWriteFailure("write", path, error);
                    }
                });
            } catch (Throwable error) {
                reportWriteFailure("write", path, error);
            }
            return ok[0];
        });
    }

    /** Persists unsaved editor text when the user confirms a pending change. */
    private boolean saveOpenDocument(String path) {
        return runOnEdtAndWait(() -> {
            if (disposed || project.isDisposed()) {
                return false;
            }
            VirtualFile file = LocalFileSystem.getInstance().findFileByPath(path);
            if (file == null || !file.isValid()) {
                return true;
            }
            Document document = FileDocumentManager.getInstance().getCachedDocument(file);
            if (document == null || !FileDocumentManager.getInstance().isDocumentUnsaved(document)) {
                return true;
            }
            try {
                FileDocumentManager.getInstance().saveDocument(document);
                return true;
            } catch (Throwable error) {
                reportWriteFailure("save", path, error);
                return false;
            }
        });
    }

    private boolean deleteFileFromDisk(String path) {
        return runOnEdtAndWait(() -> {
            if (disposed || project.isDisposed()) {
                return false;
            }
            VirtualFile file = LocalFileSystem.getInstance().findFileByPath(path);
            if (file == null || !file.isValid()) {
                return true;
            }
            boolean[] ok = {false};
            try {
                WriteCommandAction.runWriteCommandAction(project, "Agent Diff Review: Reject New File", null, () -> {
                    try {
                        if (!file.isValid()) {
                            ok[0] = true;
                            return;
                        }
                        FileEditorManager.getInstance(project).closeFile(file);
                        if (file.isValid()) {
                            file.delete(this);
                        }
                        ok[0] = true;
                    } catch (IOException | RuntimeException error) {
                        reportWriteFailure("delete", path, error);
                    }
                });
            } catch (Throwable error) {
                reportWriteFailure("delete", path, error);
            }
            return ok[0];
        });
    }

    private boolean restoreDeletedFile(String path, String baselineContent) {
        File target = new File(path);
        File parent = target.getParentFile();
        if (parent == null) {
            return false;
        }
        return runOnEdtAndWait(() -> {
            if (disposed || project.isDisposed()) {
                return false;
            }
            boolean[] ok = {false};
            try {
                WriteCommandAction.runWriteCommandAction(project, "Agent Diff Review: Restore Deleted File", null, () -> {
                    try {
                        VirtualFile parentVf = VfsUtil.createDirectoryIfMissing(parent.getAbsolutePath());
                        if (parentVf == null) {
                            return;
                        }
                        VirtualFile restored = parentVf.findChild(target.getName());
                        if (restored == null) {
                            restored = parentVf.createChildData(this, target.getName());
                        }
                        VfsUtil.saveText(restored, baselineContent);
                        ok[0] = true;
                    } catch (IOException | RuntimeException error) {
                        reportWriteFailure("restore", path, error);
                    }
                });
            } catch (Throwable error) {
                reportWriteFailure("restore", path, error);
            }
            return ok[0];
        });
    }

    private boolean runOnEdtAndWait(@NotNull BooleanSupplier action) {
        Application application = ApplicationManager.getApplication();
        if (application.isDispatchThread()) {
            return action.getAsBoolean();
        }
        boolean[] result = {false};
        try {
            application.invokeAndWait(
                    () -> result[0] = action.getAsBoolean(),
                    ModalityState.defaultModalityState()
            );
        } catch (Throwable error) {
            LOG.warn("Agent Diff Review could not run a file operation on the EDT", error);
            result[0] = false;
        }
        return result[0];
    }

    private void reportWriteFailure(String action, String path, Throwable error) {
        LOG.warn("Agent Diff Review failed to " + action + " " + path, error);
        Runnable notifier = () -> {
            if (disposed || project.isDisposed()) {
                return;
            }
            try {
                NotificationGroupManager.getInstance()
                        .getNotificationGroup("Agent Diff Review")
                        .createNotification(
                                "Agent Diff Review",
                                "Could not " + action + " " + relativize(path)
                                        + ". The file may be read-only or changed by another process. No review state was discarded.",
                                NotificationType.ERROR
                        )
                        .notify(project);
            } catch (Throwable ignored) {
                // A notification is best-effort; the original operation already failed safely.
            }
        };
        if (ApplicationManager.getApplication().isDispatchThread()) {
            notifier.run();
        } else {
            ApplicationManager.getApplication().invokeLater(notifier);
        }
    }

    // ---------------------------------------------------------------------
    // File / Git helpers
    // ---------------------------------------------------------------------

    private @Nullable String readCurrentContent(String path) {
        VirtualFile file = LocalFileSystem.getInstance().findFileByPath(path);
        if (file == null || !file.isValid() || file.isDirectory()) {
            return null;
        }
        return readFileContent(file);
    }

    private @Nullable String readFileContent(VirtualFile file) {
        try {
            return ReadAction.compute(() -> {
                if (!file.isValid() || file.isDirectory()) {
                    return null;
                }
                long length = file.getLength();
                if (length > MAX_TRACKED_FILE_CHARS) {
                    return null;
                }
                return new String(file.contentsToByteArray(), file.getCharset());
            });
        } catch (Throwable error) {
            LOG.debug("Agent Diff Review could not read " + file.getPath(), error);
            return null;
        }
    }

    private boolean isBinary(VirtualFile file) {
        try {
            return file.getFileType().isBinary();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private @Nullable String readGitHeadContent(VirtualFile file) {
        try {
            String changedVfsContent = null;
            ChangeListManager clm = ChangeListManager.getInstance(project);
            Change change = ReadAction.compute(() -> clm.getChange(file));
            if (change != null && change.getBeforeRevision() != null) {
                changedVfsContent = safeRevisionContent(change.getBeforeRevision());
            }
            if (changedVfsContent != null) {
                return changedVfsContent;
            }
        } catch (Throwable ignored) {
            // No VCS integration or not a tracked change; fall back to the Git CLI below.
        }
        return readGitHeadViaCli(file.getPath(), file.getCharset());
    }

    @Nullable String readGitHeadViaCli(String filePath, Charset charset) {
        Process process = null;
        try {
            File root = findGitRoot(new File(filePath).getParentFile());
            if (root == null) {
                return null;
            }
            Path rootPath = root.toPath();
            Path fileNio = Paths.get(filePath);
            if (!fileNio.startsWith(rootPath)) {
                return null;
            }
            String relative = rootPath.relativize(fileNio).toString().replace(File.separatorChar, '/');
            process = new ProcessBuilder("git", "-C", root.getAbsolutePath(), "show", "HEAD:" + relative)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            byte[] out = process.getInputStream().readAllBytes();
            if (!process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            if (process.exitValue() == 0) {
                return new String(out, charset);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
            // Not a Git checkout, git not installed, or the file has no HEAD version.
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
        return null;
    }

    private static @Nullable File findGitRoot(@Nullable File startDir) {
        File current = startDir;
        int depth = 0;
        while (current != null && depth < 40) {
            if (new File(current, ".git").exists()) {
                return current;
            }
            current = current.getParentFile();
            depth++;
        }
        return null;
    }

    private static boolean isInsideProject(String path, @Nullable String basePath) {
        if (basePath == null) {
            return true;
        }
        try {
            return Paths.get(path).normalize().startsWith(Paths.get(basePath).normalize());
        } catch (RuntimeException invalidPath) {
            return false;
        }
    }

    private static boolean isIgnoredPath(String path) {
        String normalized = path.replace('\\', '/');
        return normalized.contains("/.git/")
                || normalized.contains("/.idea/")
                || normalized.contains("/.gradle/")
                || normalized.contains("/node_modules/")
                || normalized.contains("/build/")
                || normalized.contains("/target/")
                || normalized.contains("/out/")
                || normalized.contains("/dist/")
                || normalized.contains("/__pycache__/")
                || normalized.contains("/.kotlin/")
                || normalized.endsWith("/.DS_Store");
    }

    private String relativize(String path) {
        String base = project.getBasePath();
        if (base != null && isInsideProject(path, base)) {
            try {
                String rel = Paths.get(base).normalize().relativize(Paths.get(path).normalize()).toString();
                return rel.replace('\\', '/');
            } catch (RuntimeException ignored) {
                // Fall through to the file name.
            }
        }
        return new File(path).getName();
    }

    public @Nullable String getRelativePath(String path) {
        return path == null ? null : relativize(path);
    }

    @Override
    public void dispose() {
        disposed = true;
        gitPollFuture.cancel(true);
        scanAlarm.dispose();
        listeners.clear();
        synchronized (lock) {
            states.clear();
            baselines.clear();
        }
        pendingPaths.clear();
        pendingCreatedPaths.clear();
        pendingDeletedPaths.clear();
    }
}
