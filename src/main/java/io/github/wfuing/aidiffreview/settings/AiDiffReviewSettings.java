package io.github.wfuing.aidiffreview.settings;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import com.intellij.util.xmlb.XmlSerializerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * Project-level settings and local baseline snapshots for Agent Diff Review.
 *
 * <p>Baselines can contain source code, so they are kept in IntelliJ's project cache rather than
 * in a VCS-visible project file. Nothing is uploaded anywhere. State is copied on read/write so
 * the IDE's persistence thread never iterates a map while a watcher thread updates it.</p>
 */
@State(name = "AiDiffReviewSettings", storages = @Storage(StoragePathMacros.CACHE_FILE))
public final class AiDiffReviewSettings implements PersistentStateComponent<AiDiffReviewSettings.State> {
    public static final int MAX_PERSISTED_BASELINE_CHARS = 1_000_000;

    public static final class State {
        public boolean pluginEnabled = true;
        public boolean inlineOverlayEnabled = true;
        public boolean watchExternalChanges = true;
        public boolean useGitBaselineFallback = true;
        public Map<String, String> baselineByPath = new HashMap<>();

        public State copy() {
            State copy = new State();
            copy.pluginEnabled = pluginEnabled;
            copy.inlineOverlayEnabled = inlineOverlayEnabled;
            copy.watchExternalChanges = watchExternalChanges;
            copy.useGitBaselineFallback = useGitBaselineFallback;
            copy.baselineByPath = new HashMap<>(baselineByPath);
            return copy;
        }
    }

    private State state = new State();

    public AiDiffReviewSettings() {
    }

    public static AiDiffReviewSettings getInstance(Project project) {
        return project.getService(AiDiffReviewSettings.class);
    }

    @Override
    public synchronized @NotNull State getState() {
        // PersistentStateComponent serializes the returned object on a different thread.
        return state.copy();
    }

    @Override
    public synchronized void loadState(@NotNull State state) {
        XmlSerializerUtil.copyBean(state, this.state);
        if (this.state.baselineByPath == null) {
            this.state.baselineByPath = new HashMap<>();
        }
    }

    public synchronized boolean isInlineOverlayEnabled() {
        return state.inlineOverlayEnabled;
    }

    /** Master switch: when false the plugin suspends every background and UI feature. */
    public synchronized boolean isPluginEnabled() {
        return state.pluginEnabled;
    }

    public synchronized void setPluginEnabled(boolean enabled) {
        state.pluginEnabled = enabled;
    }

    public synchronized void setInlineOverlayEnabled(boolean enabled) {
        state.inlineOverlayEnabled = enabled;
    }

    public synchronized boolean isWatchExternalChanges() {
        return state.watchExternalChanges;
    }

    public synchronized void setWatchExternalChanges(boolean watchExternalChanges) {
        state.watchExternalChanges = watchExternalChanges;
    }

    public synchronized boolean isUseGitBaselineFallback() {
        return state.useGitBaselineFallback;
    }

    public synchronized void setUseGitBaselineFallback(boolean useGitBaselineFallback) {
        state.useGitBaselineFallback = useGitBaselineFallback;
    }

    public synchronized @Nullable String getBaseline(String path) {
        return state.baselineByPath.get(path);
    }

    public synchronized boolean hasBaseline(String path) {
        return state.baselineByPath.containsKey(path);
    }

    public synchronized void putBaseline(String path, String content) {
        if (content == null) {
            return;
        }
        if (content.length() > MAX_PERSISTED_BASELINE_CHARS) {
            return;
        }
        state.baselineByPath.put(path, content);
    }

    public synchronized void removeBaseline(String path) {
        state.baselineByPath.remove(path);
    }

    public synchronized Map<String, String> getAllBaselines() {
        return new HashMap<>(state.baselineByPath);
    }
}
