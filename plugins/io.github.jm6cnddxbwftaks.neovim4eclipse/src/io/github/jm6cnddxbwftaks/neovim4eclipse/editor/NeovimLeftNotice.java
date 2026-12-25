// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * What the user is told when Neovim ended without Eclipse ending it ({@code Activator.restartAfter},
 * which decides between the two).
 *
 * <p><b>A line in the new Neovim</b> ({@link #sayReplaced}), when a new one was started.
 *
 * <p><b>A dialog</b> ({@link #show}) says why Eclipse started none: the one that ended crashed, or
 * left Eclipse ({@code :restart}, {@code :detach} or {@code :connect} run past the {@code :} line),
 * before it took a key or a click, so nothing the user did caused it, and the next Neovim would
 * end as well. Without this guard Eclipse would start one Neovim after another for as long as it ran.
 *
 * <p>Example: an {@code init.lua} with
 * {@code vim.api.nvim_create_autocmd('FileType', { command = 'detach' })}, which runs at the first
 * editor's attach. (A {@code :detach} at {@code VimEnter} ends Neovim before its start is over: that
 * is a failed start, with its own notice, tried again only at the next attach.) The dialog shows once
 * per such end: no Neovim starts again until <i>Restart Neovim</i> ({@code Activator.held}), so
 * closing it, which activates the window and with it an auto-attach, starts none.
 */
public final class NeovimLeftNotice {

    static final String TITLE = "Neovim left Eclipse";

    /**
     * The dialog's text. It names the commands, since the user looks for them in their config, and
     * says what still works, since the editors stay open without Neovim.
     */
    static final String MESSAGE = "Neovim ended, or closed its connection to Eclipse, before it took a "
            + "key or a click, so Eclipse started no new Neovim: the next would most likely do the same. "
            + "A crash does this, or a :detach, :connect or :restart that your config or a plug-in runs "
            + "without a key (an autocommand, a timer).\n\n"
            + "The editors keep their text and work without Neovim until Neovim > Restart Neovim... "
            + "starts a new one.";

    /**
     * The line the new Neovim shows. It names what is gone, since nothing else shows that this is
     * another Neovim: the editors keep their text and Neovim mode, and only {@code u} does nothing.
     */
    static final String REPLACED = "Neovim ended, and Eclipse started a new one. "
            + "Its undo history and :let variables are gone.";

    private NeovimLeftNotice() {
    }

    /**
     * Shows {@link #REPLACED} in the editor in front, once the new Neovim has attached to it; with
     * no editor in front there is no line to show it on, and only the log tells. UI thread.
     */
    public static void sayReplaced() {
        NeovimEditorController controller = EditorAttachManager.getInstance().getActiveController();
        if (controller != null) {
            HostCommands.showMessage(controller.getEditor(), REPLACED, true);
        }
    }

    /** Shows the dialog. UI thread. */
    public static void show() {
        MessageDialog.openWarning(activeShell(), TITLE, MESSAGE);
    }

    private static Shell activeShell() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return null;
        }
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        return window == null ? null : window.getShell();
    }
}
