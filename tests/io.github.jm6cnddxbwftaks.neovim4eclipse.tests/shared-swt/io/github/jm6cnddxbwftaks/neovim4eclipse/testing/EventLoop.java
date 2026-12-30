// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.testing;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.swt.widgets.Display;

/**
 * Runs the SWT event loop on the UI thread until something the test expects holds, at most {@link TestWait#millis()}
 * unless the caller gives a limit of its own. It is the one such loop for tests/swt and the UI tests
 * ({@code BoundedWaitsTest} lets {@code Display.sleep} be called only here and in the UI tests' {@code UiTestSupport}).
 *
 * <p>Why the event loop: what the test waits for comes as an event on this thread (an {@code asyncExec}, a focus
 * change, a timer), and a thread that only sleeps would never let it run. Why the timer before each sleep:
 * {@code Display.sleep} lasts until the next event, and with none the deadline would never be looked at again.
 */
public final class EventLoop {

    /** Ends each sleep soon, so that the condition and the deadline are looked at again. One object, so that it is
     * scheduled once ({@code timerExec} of a runnable already waiting moves it), not once per turn. */
    private static final Runnable WAKE = () -> { };

    private EventLoop() {
    }

    /**
     * Runs the event loop until {@code condition} holds. Example: {@code EventLoop.until("the paste", pasted::isDone)}.
     *
     * @throws AssertionError when the limit passes first, naming {@code what}
     * @throws IllegalStateException off the UI thread
     */
    public static void until(String what, BooleanSupplier condition) {
        until(what, condition, () -> "");
    }

    /** {@link #until(String, BooleanSupplier)}, adding {@code state} (read only then) to the failure's message. */
    public static void until(String what, BooleanSupplier condition, Supplier<String> state) {
        until(what, TestWait.millis(), condition, state);
    }

    /**
     * {@link #until(String, BooleanSupplier, Supplier)} with a limit of the caller's: for a helper that takes one
     * ({@code KeyboardFocus}), whose callers pass {@link TestWait#millis()}.
     */
    public static void until(String what, long timeoutMs, BooleanSupplier condition, Supplier<String> state) {
        Display display = Display.getCurrent();
        if (display == null) {
            throw new IllegalStateException("the event loop runs on the UI thread only");
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("timed out after " + timeoutMs + " ms waiting for " + what + state.get());
            }
            if (!display.readAndDispatch()) {
                display.timerExec(10, WAKE);
                display.sleep();
            }
        }
    }
}
