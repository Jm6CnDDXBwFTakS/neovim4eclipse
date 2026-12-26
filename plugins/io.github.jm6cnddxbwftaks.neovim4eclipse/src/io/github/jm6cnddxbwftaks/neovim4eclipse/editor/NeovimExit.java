// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchListener;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.NeovimSession;
import io.github.jm6cnddxbwftaks.neovim4eclipse.dialogs.HeadedMessageDialog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ChangedWithoutEditor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HeadedMessage;

/**
 * Asks before Eclipse closes while Neovim holds changed files no editor shows
 * ({@link ChangedWithoutEditor}): Neovim ends with Eclipse, and their changes with it. Eclipse's own
 * question covers its editors only. <em>Restart Neovim</em> asks in any case, and names them there
 * ({@link RestartNeovimHandler}).
 *
 * <h2>How</h2>
 * An {@link IWorkbenchListener}: Eclipse calls {@link #preShutdown} on the UI thread before it asks about
 * unsaved editors and closes anything, and {@code false} keeps it open. Neovim is asked at that moment,
 * not followed along the way. The answer takes milliseconds and is waited for in the event loop, at most
 * {@link #TIMEOUT}, so a stuck Neovim never keeps Eclipse from closing: the user is told that it could not
 * be checked, and decides.
 *
 * <p><em>File &gt; Restart</em> and a workspace switch come here too, and the question then says
 * <em>Restart</em> ({@link #restarts}).
 *
 * <p>Not asked when Eclipse must close ({@code forced}: nothing can keep it open), nor when no Neovim runs.
 */
public final class NeovimExit implements IWorkbenchListener {

    private static final Logger LOG = Logger.getLogger(NeovimExit.class.getName());

    /** The question's titles (also what a test looks for). */
    static final String TITLE = "Exit Eclipse";
    static final String RESTART_TITLE = "Restart Eclipse";

    /** The longest Neovim is waited for. It answers in milliseconds unless it is busy or waits for a key. */
    static final Duration TIMEOUT = Duration.ofSeconds(2);

    /** The listener Eclipse has, or {@code null}. */
    private static NeovimExit installed;

    /** The running session, or {@code null}: a listener must never start Neovim. */
    private final Supplier<NeovimSession> session;
    /** The question is open: a second <em>Exit</em> from the menu (macOS's stays usable) waits for its answer. */
    private boolean asking;

    NeovimExit(Supplier<NeovimSession> session) {
        this.session = session;
    }

    /** Starts listening, once the workbench is up ({@code EditorAttachManager}); undo with {@link #uninstall}. */
    static synchronized void install(IWorkbench workbench, Supplier<NeovimSession> session) {
        if (installed == null) {
            installed = new NeovimExit(session);
            workbench.addWorkbenchListener(installed);
        }
    }

    /**
     * Stops listening ({@code Activator.stop}).
     *
     * @return whether it did listen
     */
    public static synchronized boolean uninstall() {
        NeovimExit listener = installed;
        installed = null;
        if (listener != null && PlatformUI.isWorkbenchRunning()) {
            PlatformUI.getWorkbench().removeWorkbenchListener(listener);
        }
        return listener != null;
    }

    @Override
    public boolean preShutdown(IWorkbench workbench, boolean forced) {
        if (forced) {
            return true;
        }
        if (asking) {
            return false;
        }
        asking = true;
        try {
            ChangedWithoutEditor changed = changedIn(session.get());
            if (changed.isNone()) {
                return true;
            }
            IWorkbenchWindow window = workbench.getActiveWorkbenchWindow();
            boolean restart = restarts();
            String title = restart ? RESTART_TITLE : TITLE;
            HeadedMessage question = new HeadedMessage(title + ", and end Neovim?", List.of(), "");
            // Cancel is the default button: Enter does not lose the changes.
            return new HeadedMessageDialog(window == null ? null : window.getShell(), title, MessageDialog.WARNING,
                    changed.in(question), 1, restart ? "&Restart" : "&Exit", "Cancel").open() == 0;
        } finally {
            asking = false;
        }
    }

    /**
     * Whether Eclipse closes to start again. It does not tell a listener, and has no method to ask, but it
     * calls the listeners from inside {@link IWorkbench#restart()} (or {@code restart(boolean)}), which
     * <em>File &gt; Restart</em>, a workspace switch and an update all go through; an exit goes through
     * {@code close()}. So the calls this one came through say it. Only words depend on the answer: should a
     * later Eclipse restart another way, the question says <em>Exit</em>.
     */
    private static boolean restarts() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                .walk(calls -> calls.anyMatch(call -> call.getMethodName().equals("restart")
                        && IWorkbench.class.isAssignableFrom(call.getDeclaringClass())));
    }

    @Override
    public void postShutdown(IWorkbench workbench) {
        // The plug-in's stop ends Neovim (Activator.stop).
    }

    /**
     * Asks {@code neovim} for the changed files only it holds. UI thread: waits in the event loop, at most
     * {@link #TIMEOUT}, so Eclipse goes on drawing, and a Neovim that itself waits for the UI thread gets
     * its answer.
     *
     * @param neovim the running session; {@code null} (none runs) holds none
     */
    static ChangedWithoutEditor changedIn(NeovimSession neovim) {
        if (neovim == null || !neovim.isAlive()) {
            return ChangedWithoutEditor.NONE;
        }
        CompletableFuture<List<String>> files = neovim.filesChangedWithoutEditor();
        try {
            PlatformUI.getWorkbench().getProgressService().busyCursorWhile(monitor -> {
                try {
                    files.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                } catch (Exception e) {
                    throw new InvocationTargetException(e);
                }
            });
            return new ChangedWithoutEditor(files.join(), true);
        } catch (InvocationTargetException | InterruptedException | RuntimeException e) {
            // Whatever it is: a listener that throws keeps Eclipse open, at every try.
            LOG.log(Level.WARNING, "Neovim did not say whether it holds changed files no editor shows", e);
            // Ended meanwhile: nothing is left to save, and the user cannot do anything about it.
            return neovim.isAlive() ? ChangedWithoutEditor.NOT_KNOWN : ChangedWithoutEditor.NONE;
        }
    }
}
