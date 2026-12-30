// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.widgets.Display;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ClipboardPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SystemClipboard;

/**
 * The system clipboard through SWT (the SWT implementation of {@link ClipboardPort}): text yanked in
 * Neovim is copied to it, and Neovim's {@code "+p} and {@code "*p} read it. The plug-in reaches it
 * through {@link SystemClipboard} only.
 *
 * <p><b>Threads.</b> SWT's {@link Clipboard} may only be used on the UI thread, but Neovim's
 * copies and pastes arrive on the RPC thread. A copy from there is queued ({@code asyncExec}) and
 * returns at once; one from the UI thread itself (a dialog's <em>Copy</em> button) is made at once. A paste must return the text, so it queues the read and waits for it, at most
 * {@value #PASTE_TIMEOUT_MS} ms. The wait is bounded because Neovim waits for the paste too: if the
 * UI thread were itself waiting for Neovim, neither would ever go on. After the timeout the paste
 * returns nothing, Neovim reports an empty register, and both carry on.
 *
 * <p><b>Two clipboards on Linux.</b> X11 and Wayland also have the <em>primary selection</em>
 * (the text last selected, pasted with the middle mouse button). SWT reaches it as
 * {@link DND#SELECTION_CLIPBOARD}, on GTK only; elsewhere {@code "*} uses the one clipboard, as in Vim.
 *
 * <p><b>Which display.</b> The UI's display is found through {@link LiveDisplay#find}, which never
 * makes one, from the workbench's display handed in: {@code SwtUiExecutor::workbenchDisplay} in the
 * plug-in, the test's own display in {@code tests/swt} (no workbench there). Once Eclipse has
 * disposed its display, a copy does nothing and a paste returns nothing.
 */
public final class ClipboardBridge implements ClipboardPort {

    /** How long a paste waits for the UI thread to read the clipboard. */
    static final long PASTE_TIMEOUT_MS = 2000;

    private static final Logger LOG = Logger.getLogger(ClipboardBridge.class.getName());

    private final long pasteTimeoutMs;
    private final Supplier<Display> workbenchDisplay;

    /**
     * @param workbenchDisplay the workbench's display, disposed or not, or {@code null} when there is
     *                         none: {@code SwtUiExecutor::workbenchDisplay}
     */
    public ClipboardBridge(Supplier<Display> workbenchDisplay) {
        this(PASTE_TIMEOUT_MS, workbenchDisplay);
    }

    /**
     * @param pasteTimeoutMs   see {@link #PASTE_TIMEOUT_MS}; a test passes its own: a short one to
     *                         see the paste give up, its wait limit otherwise
     * @param workbenchDisplay see {@link #ClipboardBridge(Supplier)}; a test passes its own display
     */
    ClipboardBridge(long pasteTimeoutMs, Supplier<Display> workbenchDisplay) {
        this.pasteTimeoutMs = pasteTimeoutMs;
        this.workbenchDisplay = workbenchDisplay;
    }

    /** The UI's display, or {@code null} once it is gone; never a new one. */
    private Display display() {
        return LiveDisplay.find(workbenchDisplay);
    }

    /** Safe from any thread: the SWT work is done on the UI thread, queued to it from another. */
    @Override
    public void copy(Selection selection, String text) {
        if (text == null) {
            return;
        }
        Display display = display();
        if (display == null) {
            return;
        }
        if (LiveDisplay.isUiThread(display)) {
            write(display, selection, text);
            return;
        }
        try {
            display.asyncExec(() -> write(display, selection, text));
        } catch (SWTException e) {
            LOG.log(Level.FINE, "Clipboard copy failed (display disposed)", e);
        }
    }

    /** Safe from any thread; blocks at most {@link #PASTE_TIMEOUT_MS} ms (no wait on the UI thread itself). */
    @Override
    public Optional<String> paste(Selection selection) {
        Display display = display();
        if (display == null) {
            return Optional.empty();
        }
        if (LiveDisplay.isUiThread(display)) {
            return Optional.ofNullable(read(display, selection));
        }
        CompletableFuture<String> text = new CompletableFuture<>();
        try {
            display.asyncExec(() -> {
                try {
                    text.complete(read(display, selection));
                } catch (RuntimeException e) {
                    text.completeExceptionally(e);
                }
            });
            return Optional.ofNullable(text.get(pasteTimeoutMs, TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            LOG.warning(() -> "The UI thread did not read the clipboard within " + pasteTimeoutMs
                    + " ms; Neovim pastes nothing");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | SWTException e) {
            LOG.log(Level.FINE, "Clipboard paste failed", e);
        }
        return Optional.empty();
    }

    /** On the UI thread. */
    private void write(Display display, Selection selection, String text) {
        withClipboard(display, clipboard -> {
            clipboard.setContents(new Object[] { text }, new TextTransfer[] { TextTransfer.getInstance() },
                    clipboardType(selection));
            return null;
        });
    }

    /** On the UI thread: the clipboard's text, or {@code null} if it holds none. */
    private String read(Display display, Selection selection) {
        return withClipboard(display,
                clipboard -> (String) clipboard.getContents(TextTransfer.getInstance(), clipboardType(selection)));
    }

    /** The primary selection exists only on GTK (Linux). */
    @Override
    public Selection onThisSystem(Selection selection) {
        return "gtk".equals(SWT.getPlatform()) ? selection : Selection.CLIPBOARD;
    }

    /** SWT's name for the selection. */
    private int clipboardType(Selection selection) {
        return onThisSystem(selection) == Selection.PRIMARY ? DND.SELECTION_CLIPBOARD : DND.CLIPBOARD;
    }

    /** Runs {@code action} with a fresh {@link Clipboard} and disposes it (each holds OS resources). */
    private static <T> T withClipboard(Display display, Function<Clipboard, T> action) {
        Clipboard clipboard = null;
        try {
            clipboard = new Clipboard(display);
            return action.apply(clipboard);
        } catch (RuntimeException e) {
            LOG.log(Level.FINE, "Clipboard access failed", e);
            return null;
        } finally {
            if (clipboard != null && !clipboard.isDisposed()) {
                clipboard.dispose();
            }
        }
    }
}
