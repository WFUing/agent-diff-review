package io.github.wfuing.aidiffreview.action;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.Nullable;

final class ActionUtils {
    private ActionUtils() {
    }

    static @Nullable Project getProject(AnActionEvent e) {
        return e.getProject();
    }

    static @Nullable Editor getEditor(AnActionEvent e) {
        return e.getData(CommonDataKeys.EDITOR);
    }

    static @Nullable VirtualFile getFile(AnActionEvent e) {
        Editor editor = getEditor(e);
        if (editor != null) {
            VirtualFile file = FileDocumentManager.getInstance().getFile(editor.getDocument());
            if (file != null) {
                return file;
            }
        }
        return e.getData(CommonDataKeys.VIRTUAL_FILE);
    }
}
