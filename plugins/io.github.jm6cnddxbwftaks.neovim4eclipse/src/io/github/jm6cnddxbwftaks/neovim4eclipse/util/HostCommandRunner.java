// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.List;
import java.util.function.Consumer;

/**
 * Decides what a host {@code :} command does in the IDE: which files to save or close, in which order,
 * and whether a failed save stops the close. {@link HostCommand} says <em>which</em> command Neovim
 * parsed; this class turns it into calls on the small {@link Ide} interface. The editor's
 * {@code HostCommands} implements {@link Ide} with Eclipse's save, close, open and tab switching,
 * so the decisions here are tested without a workbench ({@code HostCommandRunnerTest}).
 *
 * <p>Examples, as Vim does them:
 * <ul>
 *   <li>{@code :wqa}: save every file; close them all only if every save worked.</li>
 *   <li>{@code :q!}: close and throw the changes away.</li>
 *   <li>{@code :tabn 3}: go three tabs to the right.</li>
 * </ul>
 */
public final class HostCommandRunner {

    /** What a host command can ask of the IDE, for the editor it was typed in. */
    public interface Ide {
        /**
         * Saves every modified editor; {@code false} if one could not be saved.
         *
         * @param force {@code :wa!}, {@code :wqa!}: a new file that is a symbolic link to a missing
         *              file is written through it, as {@code :w!} writes one (without {@code !}
         *              that editor is left unsaved, with the refusal shown)
         */
        boolean saveAll(boolean force);

        /** Closes the current editor; {@code force} discards its changes instead of asking. */
        void close(boolean force);

        /** Closes every editor; {@code force} discards changes instead of asking. */
        void closeAll(boolean force);

        /**
         * {@code :bd 3 other.txt}: closes the editors of the buffers with these numbers (Neovim has
         * made each name one, {@link BufferRefs}); {@code force} discards their changes instead of
         * asking. A buffer with no editor gets Vim's error message.
         */
        void closeBuffers(List<String> buffers, boolean force);

        /**
         * {@code :e [file]}: opens {@code file} (relative to the current one), or reloads the current
         * file when {@code file} is empty. Without {@code force}, refuses when there are changes (E37).
         */
        void edit(String file, boolean force);

        /**
         * {@code :file name}: renames the editor's file to {@code file} (a full path), or moves it to
         * another folder of its project, or says why not; see {@code editor/FileRenames}.
         */
        void rename(String file);

        /**
         * {@code :enew}: opens a new untitled editor, which works in the current editor's folder (as a
         * Vim window keeps its folder), so {@code :w notes.txt} there writes next to the project's
         * other files.
         */
        void newUntitled();

        /** Switches editor tabs; {@code count} is the {@code :tabn N} number, 0 when none. */
        void goToTab(TabNavigation.Action action, int count);

        /** Carries out a Vim window command on the editors ({@code :split}, {@code Ctrl-W l}). */
        void window(WindowCommand command);

        /**
         * {@code :terminal}: opens Eclipse's Terminal view with a shell in the current file's folder,
         * or says that this Eclipse has none ({@link EclipseTerminal}).
         *
         * @param command what was typed after {@code :terminal} ({@code make}), not run: the message
         *                names it; "" when only a shell was asked for
         */
        void openTerminal(String command);

        /** {@code :restart}, {@code ZR}: <i>Neovim &gt; Restart Neovim...</i>, which asks first. */
        void restartNeovim();
    }

    private final Ide ide;
    /** Runs the IDE work on the UI thread (at once when already there). */
    private final Consumer<Runnable> onUi;

    /**
     * @param onUi runs work on the UI thread; tests pass {@code Runnable::run}
     */
    public HostCommandRunner(Ide ide, Consumer<Runnable> onUi) {
        this.ide = ide;
        this.onUi = onUi;
    }

    /**
     * Runs {@code cmd} in the IDE. Any thread: the work goes through {@code onUi}, and this does not
     * wait for it.
     */
    public void run(HostCommand cmd) {
        boolean force = cmd.force();
        switch (cmd.kind()) {
            case WRITE_ALL -> onUi.accept(() -> ide.saveAll(force));
            case QUIT -> onUi.accept(() -> ide.close(force));
            case QUIT_ALL -> onUi.accept(() -> ide.closeAll(force));
            case BUFFER_DELETE -> onUi.accept(() -> ide.closeBuffers(cmd.args(), force));
            // An editor's :wq, :x and :exit are Neovim's write, then :q (LuaScripts.HOST_COMMANDS,
            // write_quit); one for a buffer no editor shows comes as WRITE_QUIT, and HostCommands
            // refuses it before it gets here.
            case WRITE_QUIT -> throw new IllegalArgumentException("Neovim writes and quits itself: " + cmd);
            case WRITE_QUIT_ALL -> onUi.accept(() -> {
                // As Vim's :wqa!: "If there are buffers ... which cannot be written for another
                // reason, Vim will not quit" (:help :wqall); the ! only lets more writes through.
                if (ide.saveAll(force)) {
                    ide.closeAll(true);
                }
            });
            case EDIT -> onUi.accept(() -> ide.edit(cmd.file(), force));
            case RENAME -> onUi.accept(() -> ide.rename(cmd.file()));
            case NEW_UNTITLED -> onUi.accept(ide::newUntitled);
            case TAB_NEXT -> onUi.accept(() -> ide.goToTab(TabNavigation.Action.NEXT, cmd.count()));
            case TAB_PREVIOUS -> onUi.accept(() -> ide.goToTab(TabNavigation.Action.PREVIOUS, cmd.count()));
            case TAB_FIRST -> onUi.accept(() -> ide.goToTab(TabNavigation.Action.FIRST, 0));
            case TAB_LAST -> onUi.accept(() -> ide.goToTab(TabNavigation.Action.LAST, 0));
            case WINDOW -> onUi.accept(() -> ide.window(cmd.window()));
            case TERMINAL -> onUi.accept(() -> ide.openTerminal(EclipseTerminal.command(cmd.args())));
            case RESTART -> onUi.accept(ide::restartNeovim);
        }
    }
}
