// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.NeovimSession;

/**
 * Answers a command Neovim waits for ({@code :e new.txt}, {@code :split}, {@code :tabnext}): once
 * Eclipse has carried it out and Neovim is in the editor in front.
 *
 * <p>Why Neovim waits ({@code LuaScripts.HOST_COMMANDS}, "The wait"): in Vim {@code :e new.txt} is over
 * when the buffer is entered, and what was typed ahead goes into it. Here Eclipse opens the editor, and
 * meanwhile Neovim went on in the old file: {@code :e new.txt}, {@code ihello}, {@code :w} typed
 * quickly wrote "hello" into the old file and saved that.
 *
 * <p>The one rule, for every command: the answer is queued on the input thread when the command has
 * run and the front editor is the attached one; when it is one Neovim does not attach to, the answer
 * says so, and the keys typed ahead are dropped. The attach's own
 * work is queued there before, so it has run when Neovim gets the answer. Read from the workbench each
 * time, never noted along the way, so it holds whatever the command did: opened an editor, switched to
 * one, or was refused and left all as it was.
 *
 * <p>Looked at again every few milliseconds rather than at each workbench event: an editor's opening,
 * activation and attach come from several listeners, and any of them may come last. At most as long as
 * Neovim waits; it then gives up by itself and needs no answer.
 */
final class CommandAnswers {

    private static final int LOOK_AGAIN_MS = 5;

    private CommandAnswers() {
    }

    /**
     * Answers command {@code id} of {@code session} once it is done. Any thread, after the command
     * itself was passed on: this is queued on the UI thread behind it.
     *
     * @param limitMs how long Neovim waits
     */
    static void answerWhenDone(NeovimSession session, int id, int limitMs) {
        Display display = Display.getDefault();
        if (display == null || display.isDisposed()) {
            return;
        }
        long end = System.nanoTime() + limitMs * 1_000_000L;
        display.asyncExec(() -> look(display, session, id, end));
    }

    private static void look(Display display, NeovimSession session, int id, long end) {
        // While a command runs, this can still be called: from the event loop of a dialog it opened.
        Front front = HostCommands.isRunning() ? Front.NOT_YET : front();
        if (front != Front.NOT_YET) {
            String error = HostCommands.outcome(id);
            // Never carried out, or what is in front is not Neovim's: the keys typed ahead are for neither.
            session.answerCommandAsync(id, error == null ? "" : error, error != null && front == Front.NEOVIMS);
        } else if (System.nanoTime() < end) {
            display.timerExec(LOOK_AGAIN_MS, () -> look(display, session, id, end));
        }
    }

    /** What the workbench has in front. */
    private enum Front {
        /** The editor or page Neovim is in. */
        NEOVIMS,
        /** One Neovim drives none of: a form page, an editor of no text, or Neovim mode is off. */
        ANOTHERS,
        /** A text editor Neovim is on the way to. */
        NOT_YET
    }

    private static Front front() {
        EditorAttachManager manager = EditorAttachManager.getInstance();
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        IEditorPart front = page == null ? null : page.getActiveEditor();
        if (front instanceof NeovimPageEditor) {
            return Front.NEOVIMS;
        }
        ITextEditor text = front == null ? null : EditorAttachManager.textEditorOf(front);
        if (text == null || !manager.isAutoAttach()) {
            return Front.ANOTHERS;
        }
        NeovimEditorController controller = manager.getActiveController();
        return controller != null && controller.getEditor() == text && !controller.isClosed() ? Front.NEOVIMS
                : Front.NOT_YET;
    }
}
