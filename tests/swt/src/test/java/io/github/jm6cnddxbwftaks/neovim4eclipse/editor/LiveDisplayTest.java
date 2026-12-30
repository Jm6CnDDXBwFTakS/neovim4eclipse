// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.eclipse.swt.widgets.Display;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;

/**
 * {@link LiveDisplay}: the UI's display is found, and none is ever made. The case it exists for is
 * Eclipse's display disposed while {@code Activator.stop} runs on another thread: before,
 * {@code Display.getDefault()} made a new display on that thread, which macOS refuses off its main
 * thread. A disposed display cannot be made here (one display per process on GTK and macOS, and the
 * tests share it), so the test for "none is made" is the off-thread one with no workbench; the
 * disposed case is the one {@code isDisposed()} check in {@link LiveDisplay#find}.
 */
class LiveDisplayTest {

    /** The test's own display, as the workbench's would be; this thread is its UI thread. */
    private final Display ui = Display.getDefault();

    @Test
    void onTheUiThreadItIsThatThreadsDisplay() {
        assertSame(ui, LiveDisplay.find(() -> null), "the calling thread's own display, with no workbench");
        assertSame(ui, LiveDisplay.find(() -> ui), "and when it is the workbench's");
        assertTrue(LiveDisplay.isUiThread(ui));
    }

    @Test
    void offTheUiThreadItIsNotTheUiThread() throws Exception {
        assertFalse(offTheUiThread(() -> LiveDisplay.isUiThread(ui)));
        assertFalse(LiveDisplay.isUiThread(null), "no display: no UI thread");
    }

    @Test
    void offTheUiThreadItIsTheWorkbenchsDisplay() throws Exception {
        assertSame(ui, offTheUiThread(() -> LiveDisplay.find(() -> ui)));
    }

    @Test
    void offTheUiThreadWithoutAWorkbenchThereIsNoneAndNoneIsMade() throws Exception {
        Thread[] worker = new Thread[1];
        assertNull(offTheUiThread(() -> {
            worker[0] = Thread.currentThread();
            return LiveDisplay.find(() -> null);
        }), "no UI to hand work to");
        assertNull(Display.findDisplay(worker[0]), "no display was made on that thread");
    }

    /** Runs {@code lookup} on a new thread that has no display, as a session's or OSGi's thread. */
    private static <T> T offTheUiThread(Supplier<T> lookup) throws Exception {
        CompletableFuture<T> found = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                found.complete(lookup.get());
            } catch (Throwable t) {
                found.completeExceptionally(t);
            }
        }, "not the UI thread");
        thread.start();
        T result = found.get(TestWait.millis(), TimeUnit.MILLISECONDS);
        TestWait.join(thread);
        return result;
    }
}
