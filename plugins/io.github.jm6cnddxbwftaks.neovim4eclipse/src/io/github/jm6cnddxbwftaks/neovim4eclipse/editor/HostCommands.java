// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.List;
import java.util.function.Consumer;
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

    /** How many commands are being carried out: more than one while a dialog of the first is open. UI thread. */
    private static int running;

    /** The errors of the command Neovim waits for, while it is carried out, else {@code null}. UI thread. */
    private static StringBuilder collecting;
    private static int collectingFor;

    /** The last command Neovim waited for that was carried out, and its error, "" for none. UI thread. */
    private static int lastAnswerTo;
    private static String lastError = "";

    private HostCommands() {
    }

    /** Whether a command is being carried out, as from the event loop of a dialog it opened. UI thread. */
    static boolean isRunning() {
        return running > 0;
    }

    /**
     * How the command Neovim waits for under {@code id} ended, for its answer ({@link CommandAnswers}):
     * its error, "" for none, or {@code null} when it was never carried out (Neovim mode was switched
     * off, the part it ran in has lost the focus). UI thread.
     */
    static String outcome(int id) {
        return id == lastAnswerTo ? lastError : null;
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
        runOnUi(() -> carryOut(command, message -> showError(editor, message), () -> {
            ITextEditor target = EditorAttachManager.getInstance().editorFor(command, editor);
            // An editor's :wq, :x and :exit never come here: Neovim writes, then sends :q
            // (LuaScripts.HOST_COMMANDS, write_quit). One that does is for a buffer no editor
            // shows, which editorFor finds no editor for; refused the same way whatever it found.
            if (target == null || command.kind() == HostCommand.Kind.WRITE_QUIT) {
                showError(editor, NO_EDITOR);
            } else {
                new HostCommandRunner(new EditorIde(target), Runnable::run).run(command);
            }
        }));
    }

    /**
     * Runs {@code work}, which carries {@code command} out, and keeps how it ended for the answer
     * Neovim waits for ({@link #outcome}). Every command is carried out through here, an editor's and a
     * page's ({@link PageCommandsRun}); one a page passes on to the code is one command. UI thread.
     *
     * <p>Work that throws a {@code RuntimeException} is an error of the command like any other
     * ({@link HostCommand#failed}): shown
     * through {@code showError}, the caller's way of showing an error (the editor's or the page's),
     * so that it is the answer of a command Neovim waits for and is shown in the message area
     * otherwise. Its trace goes to the log (a WARNING: the Error Log). Example: a bug in the plug-in
     * that throws a NullPointerException in {@code :tabnext} says so on the command line, where before
     * nothing was shown. Only the first error is kept for an answer: one the work showed before it
     * threw wins, and the failure is then in the log only. An {@code Error} (a stale class's
     * {@code NoSuchMethodError}) is not caught: it is no error of the command.
     *
     * @param showError shows an error of {@code command}, or keeps it for the answer
     */
    static void carryOut(HostCommand command, Consumer<String> showError, Runnable work) {
        if (collecting != null && collectingFor == command.answerTo()) {
            work.run(); // a page's, passed on: the page's own carryOut catches what it throws
            return;
        }
        StringBuilder outer = collecting;
        int outerFor = collectingFor;
        collecting = command.waited() ? new StringBuilder() : null;
        collectingFor = command.answerTo();
        running++;
        try {
            try {
                work.run();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "The host command " + command + " failed", e);
                showError.accept(HostCommand.failed(e));
            }
            if (collecting != null) {
                lastAnswerTo = command.answerTo();
                lastError = collecting.toString();
            }
        } finally {
            running--;
            collecting = outer;
            collectingFor = outerFor;
        }
    }

    /**
     * Keeps {@code message} for the answer when it is the error of a command Neovim waits for.
     *
     * @return whether it was kept, and is not to be shown. UI thread
     */
    static boolean goesWithTheAnswer(String message) {
        if (collecting == null || Display.getCurrent() == null) {
            return false;
        }
        if (collecting.isEmpty()) {
            collecting.append(message); // the waiting command fails with the first
        }
        return true;
    }

    /** A new Neovim numbers its commands from 1 again: the last one's outcome is not for its. UI thread. */
    static void forgetOutcome() {
        lastAnswerTo = 0;
        lastError = "";
    }

    /** {@link HostCommandRunner.Ide} for one editor: Eclipse's save, close, open and tab switching. */
    private record EditorIde(ITextEditor editor) implements HostCommandRunner.Ide {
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

        @Override
        public void restartNeovim() {
            RestartNeovimHandler.askAndRestart(editor.getSite().getShell());
        }
    }

    /**
     * Shows a Vim-style error as Neovim shows its own (ui2, through {@code nvim_echo}): used when a
     * host command cannot be carried out, e.g. {@code :e} with changes.
     * Without Neovim attached to {@code editor}, it goes to the window's status line instead.
     */
    static void showError(ITextEditor editor, String message) {
        if (goesWithTheAnswer(message)) {
            return;
        }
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
        if (SwtUiExecutor.INSTANCE.isUiThread()) {
            r.run();
        } else {
            SwtUiExecutor.INSTANCE.asyncExec(r); // dropped once Eclipse's display is gone
        }
    }
}
