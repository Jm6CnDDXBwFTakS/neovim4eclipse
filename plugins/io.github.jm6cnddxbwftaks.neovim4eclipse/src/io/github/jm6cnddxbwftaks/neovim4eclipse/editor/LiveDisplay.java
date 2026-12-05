// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.function.Supplier;

import org.eclipse.swt.widgets.Display;

/**
 * Finds the UI's {@link Display} without ever making one: the one {@link SwtUiExecutor} hands
 * work to.
 *
 * <h2>Why not {@code Display.getDefault()}</h2>
 * {@code Display.getDefault()} returns the default display, and <em>creates</em> one when there
 * is none, which is the case once Eclipse has disposed its own at exit. The plug-in's
 * {@code Activator.stop} runs after that, on a thread of the OSGi framework, and its clean-up asked
 * {@code SwtUiExecutor.isAvailable()}. That call then made a new display on that thread: macOS
 * refuses a display off its main thread, so every exit logged an {@code SWTException} ("Invalid
 * thread access") in the Error Log and the rest of the clean-up was skipped; elsewhere it would
 * leave a stray display behind.
 *
 * <h2>What it does instead</h2>
 * Two lookups, neither of which creates anything:
 * <ol>
 *   <li>{@link Display#getCurrent()}: the calling thread's own display, if it is the workbench's
 *       (or no workbench exists, as in a test): on the UI thread that is the UI's display. SWT
 *       forgets a display when it is disposed, so this is never a disposed one.</li>
 *   <li>Else the workbench's display ({@code PlatformUI.getWorkbench().getDisplay()}, which
 *       {@link SwtUiExecutor} passes in), unless it is disposed, or {@code null}: then there is no
 *       UI to hand work to. The workbench object outlives its display, so at exit this is the
 *       disposed case.</li>
 * </ol>
 * Example: a Neovim event on a session thread while Eclipse runs finds the workbench's display;
 * the same call from {@code Activator.stop} after Eclipse disposed it finds none, and the work is
 * dropped, as {@code UiExecutor.isAvailable} promises.
 *
 * <p>So "is this the UI thread" is {@code find(...) == Display.getCurrent()} with a non-null
 * result ({@link #isUiThread}): no call on a display that may be disposed meanwhile, as
 * {@code Display.getThread()} would be (it throws once the display is disposed).
 *
 * <p>SWT only, no workbench, so {@code tests/swt} tests it with a real display.
 */
final class LiveDisplay {

    private LiveDisplay() {
    }

    /**
     * @param workbenchDisplay the workbench's display, disposed or not, or {@code null} when there
     *                         is no workbench
     * @return the UI's display, not disposed, or {@code null} when there is none; never a new one
     */
    static Display find(Supplier<Display> workbenchDisplay) {
        Display current = Display.getCurrent();
        Display workbench = workbenchDisplay.get();
        if (current != null && (workbench == null || workbench == current)) {
            return current;
        }
        return workbench == null || workbench.isDisposed() ? null : workbench;
    }

    /**
     * Whether the calling thread is the UI thread of {@code found}, a result of {@link #find}: it is
     * when {@code found} is this thread's own display. Never asks {@code found} itself, which may
     * have been disposed since.
     */
    static boolean isUiThread(Display found) {
        return found != null && found == Display.getCurrent();
    }
}
