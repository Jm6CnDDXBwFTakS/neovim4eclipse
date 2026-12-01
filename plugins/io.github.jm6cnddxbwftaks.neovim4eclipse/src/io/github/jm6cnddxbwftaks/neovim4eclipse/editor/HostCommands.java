// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.action.IStatusLineManager;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommandRunner;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TabNavigation;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WindowCommand;

/**
 * Carries out the {@code :} commands that belong to the IDE (see {@link HostCommand} for the
 * list): files through {@link EclipseFileCommands}, tabs through {@link EditorTabs}, Vim's windows
 * (splits) through {@link EditorSplits}, {@code :terminal} through {@link EclipseTerminals}.
 *
 * <p>What each command does (save before close, a failed save keeps the file open, ...) is decided
 * by {@link HostCommandRunner}, which has no Eclipse code and is unit-tested; this class only
 * connects it to the editor ({@link EditorIde}) and the UI thread.
 *
 * <p>The commands come from Neovim, already parsed: Neovim's command line hands them over as
 * {@code :Eclipse quit} ({@code LuaScripts.HOST_COMMANDS}), whether they were typed in the
 * {@code :} box, run by a mapping or a macro, or repeated with {@code @:}; the editor's controller
 * passes them to {@link #run}.
 */
public final class HostCommands {

    private static final Logger LOG = Logger.getLogger(HostCommands.class.getName());

    /** A command that acts on its file ({@link HostCommand#actsOnItsFile}), which no open editor shows. */
    static final String NO_EDITOR = "Eclipse has no editor open here (yet); nothing was done";

    private HostCommands() {
    }

    /**
     * Carries out {@code command} in Eclipse. Any thread: the work is done on the UI thread.
     *
     * <p>In the editor of the file the command ran in, which may not be the one with the focus: that
     * is decided here, the one place every command passes, as late as the command itself
     * ({@link EditorAttachManager#editorFor}). Example: {@code :e b.txt}, {@code :q!} from a mapping
     * closes b.txt, and leaves a.txt, where the focus still is.
     *
     * @param command what Neovim handed over
     * @param editor  the editor with the focus when it arrived
     */
    public static void run(HostCommand command, ITextEditor editor) {
        if (editor == null) {
            return;
        }
        LOG.fine(() -> "host command " + command);
        runOnUi(() -> {
            ITextEditor target = EditorAttachManager.getInstance().editorFor(command, editor);
            if (target == null) {
                showError(editor, NO_EDITOR);
            } else {
                new HostCommandRunner(new EditorIde(target), Runnable::run).run(command);
            }
        });
    }

    /** {@link HostCommandRunner.Ide} for one editor: Eclipse's save, close, open and tab switching. */
    private record EditorIde(ITextEditor editor) implements HostCommandRunner.Ide {
        @Override
        public boolean save(boolean createFolders, boolean evenIfUnchanged, boolean force) {
            return EclipseFileCommands.save(editor, createFolders, evenIfUnchanged, force);
        }

        @Override
        public boolean writeCopy(String file, boolean force, boolean onlyIfChanged, boolean createFolders) {
            return EclipseFileCommands.writeCopy(editor, file, force, onlyIfChanged, createFolders);
        }

        @Override
        public boolean saveAll(boolean force) {
            return EclipseFileCommands.saveAll(force);
        }

        @Override
        public void close(boolean force) {
            EclipseFileCommands.close(editor, force);
        }

        @Override
        public void closeAll(boolean force) {
            EclipseFileCommands.closeAll(editor, force);
        }

        @Override
        public void closeBuffers(List<String> buffers, boolean force) {
            EditorAttachManager.getInstance().closeBuffers(editor, buffers, force);
        }

        @Override
        public void edit(String file, boolean force) {
            EclipseFileCommands.edit(editor, file, force);
        }

        @Override
        public void rename(String file) {
            FileRenames.rename(editor, file);
        }

        @Override
        public void newUntitled() {
            EclipseFileCommands.newUntitled(editor);
        }

        @Override
        public void goToTab(TabNavigation.Action action, int count) {
            EditorTabs.go(editor, action, count);
        }

        @Override
        public void window(WindowCommand command) {
            EditorSplits.run(editor, command);
        }

        @Override
        public void openTerminal(String command) {
            EclipseTerminals.open(editor, command);
        }
    }

    /**
     * Shows a Vim-style error as Neovim shows its own (ui2, through {@code nvim_echo}): used when a
     * host command cannot be carried out, e.g. {@code :e} with changes.
     * Without Neovim attached to {@code editor}, it goes to the window's status line instead.
     */
    static void showError(ITextEditor editor, String message) {
        showMessage(editor, message, true);
    }

    /**
     * Shows a message as Neovim shows its own (ui2), as an error or as a normal message (such as
     * {@code "new.txt" [New]}). Without Neovim attached to {@code editor}, it goes to the window's
     * status line instead.
     */
    static void showMessage(ITextEditor editor, String message, boolean error) {
        if (editor == null) {
            return;
        }
        NeovimEditorController controller = EditorAttachManager.getInstance().getActiveController();
        if (controller != null && controller.getEditor() == editor && !controller.isClosed()) {
            runOnUi(() -> controller.showMessage(message, error));
            return;
        }
        try {
            IStatusLineManager status = editor.getEditorSite().getActionBars().getStatusLineManager();
            if (error) {
                status.setErrorMessage(message);
            } else {
                status.setMessage(message);
            }
        } catch (Exception e) {
            LOG.log(Level.FINE, "Could not show: " + message, e);
        }
    }

    /** Runs {@code r} on the UI thread: at once when already there, else posted. */
    static void runOnUi(Runnable r) {
        Display display = Display.getDefault();
        if (display == null || display.isDisposed()) {
            return;
        }
        if (display.getThread() == Thread.currentThread()) {
            r.run();
        } else {
            display.asyncExec(r);
        }
    }
}
