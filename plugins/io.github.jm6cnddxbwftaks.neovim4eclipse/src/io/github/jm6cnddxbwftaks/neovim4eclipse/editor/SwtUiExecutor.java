// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;

/**
 * {@link UiExecutor} on SWT's {@link Display}: the workbench's one UI thread.
 *
 * <p>The display is looked up on each call ({@link LiveDisplay#find}), never made: once Eclipse has
 * disposed it at exit there is none, {@link #isAvailable()} says so, and work handed over then is
 * dropped rather than failing. Example: {@code Activator.stop} at exit releases the status rows
 * through {@link #isAvailable()}, which is {@code false} by then, so nothing is queued.
 * ({@code Display.getDefault()} would have made a new display on the stopping thread: see
 * {@link LiveDisplay}.)
 */
public final class SwtUiExecutor implements UiExecutor {

    public static final SwtUiExecutor INSTANCE = new SwtUiExecutor();

    private SwtUiExecutor() {
    }

    /**
     * The UI's display, or {@code null} once it is gone (or before a workbench exists): the one
     * lookup for every class of the plug-in that needs the display itself, not only to hand it work
     * (which {@link #INSTANCE} does). Never {@code Display.getDefault()}, which makes a display
     * when there is none ({@link LiveDisplay}), nor the workbench's display asked of the workbench
     * elsewhere, which may be disposed; {@code DisplayLookupTest} checks both. Example:
     * {@code CommandAnswers} keeps the display to look again later with {@code timerExec}.
     */
    public static Display display() {
        return LiveDisplay.find(SwtUiExecutor::workbenchDisplay);
    }

    /**
     * The workbench's display, disposed or not, or {@code null} when there is no workbench: what
     * {@link LiveDisplay#find} takes, and what a class tested without a workbench is handed
     * ({@code ClipboardBridge}), always through {@link LiveDisplay#find}: it may be disposed, so it is
     * never used as it is ({@code DisplayLookupTest} fails on a call of it outside this class; the
     * method reference {@code SwtUiExecutor::workbenchDisplay} is allowed). Not
     * {@code PlatformUI.isWorkbenchRunning()}: that turns
     * {@code false} as the workbench starts closing, while editors still close and their last work
     * still goes to the UI thread.
     */
    public static Display workbenchDisplay() {
        try {
            return PlatformUI.getWorkbench().getDisplay();
        } catch (IllegalStateException noWorkbench) {
            return null;
        }
    }

    @Override
    public boolean isAvailable() {
        return display() != null;
    }

    @Override
    public boolean isUiThread() {
        return LiveDisplay.isUiThread(display());
    }

    @Override
    public void asyncExec(Runnable work) {
        Display display = display();
        if (display != null) {
            whileNotDisposed(() -> display.asyncExec(work));
        }
    }

    /** {@code Display.timerExec} must be called on the UI thread, so it is reached through {@code asyncExec}. */
    @Override
    public void timerExec(int delayMs, Runnable work) {
        Display display = display();
        if (display == null) {
            return;
        }
        if (LiveDisplay.isUiThread(display)) {
            display.timerExec(delayMs, work);
        } else {
            whileNotDisposed(() -> display.asyncExec(() -> {
                if (!display.isDisposed()) {
                    display.timerExec(delayMs, work);
                }
            }));
        }
    }

    @Override
    public void syncExec(Runnable work) {
        Display display = display();
        if (display != null) {
            whileNotDisposed(() -> display.syncExec(work));
        }
    }

    /**
     * Queues {@code work} on {@code display}, a result of {@link #display()}, and says whether it was
     * queued: {@code false} when there is no display ({@code null}) or Eclipse disposed it since the
     * lookup (exiting, on another thread). For a caller that must answer either way: {@code :w}
     * from Neovim waits for the save, so a save that was never queued answers "Eclipse is shutting
     * down" at once instead of after the save's time limit.
     */
    static boolean post(Display display, Runnable work) {
        if (display == null) {
            return false;
        }
        boolean[] queued = { false };
        whileNotDisposed(() -> {
            display.asyncExec(work);
            queued[0] = true;
        });
        return queued[0];
    }

    /**
     * Runs {@code handOver}, dropping it if the display was disposed between the lookup and the
     * call (Eclipse exiting meanwhile, on another thread). Any other {@link SWTException} is
     * thrown on.
     */
    private static void whileNotDisposed(Runnable handOver) {
        try {
            handOver.run();
        } catch (SWTException e) {
            if (e.code != SWT.ERROR_DEVICE_DISPOSED) {
                throw e;
            }
        }
    }
}
