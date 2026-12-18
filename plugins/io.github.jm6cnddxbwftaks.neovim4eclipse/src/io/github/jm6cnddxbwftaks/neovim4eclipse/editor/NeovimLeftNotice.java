// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * Says why Eclipse started no new Neovim: the one that ended left Eclipse ({@code :restart},
 * {@code :detach} or {@code :connect} run past the {@code :} line) before it took a key or a
 * click, so code that runs without one told it to, and the next Neovim would leave as well
 * ({@code Activator.restartAfter}, which decides). Without this guard Eclipse would start one
 * Neovim after another for as long as it ran.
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
    static final String MESSAGE = "Neovim closed its connection to Eclipse before it took a key or a "
            + "click, so Eclipse started no new Neovim: the next would most likely do the same. A "
            + ":detach, :connect or :restart that your config or a plug-in runs without a key (an "
            + "autocommand, a timer) does this.\n\n"
            + "The editors keep their text and work without Neovim until Neovim > Restart Neovim... "
            + "starts a new one.";

    private NeovimLeftNotice() {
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
