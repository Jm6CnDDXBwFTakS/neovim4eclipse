// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.concurrent.FutureTask;

import org.eclipse.swt.widgets.Display;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;

/**
 * Lets the UI tests ask Neovim directly, for checks the editor cannot show: an error message
 * ({@code v:errmsg}), the buffer list. {@link NeovimSession#lua} is package-private; this class is
 * in the same package, and the test fragment shares the plug-in's class loader, so it may call it.
 *
 * <p>Waits until Neovim answers. On the UI thread it keeps the display running meanwhile, as Eclipse's own
 * loop would: Neovim may ask Eclipse something back that needs that thread before it can answer (the text
 * Eclipse typed, as {@code stopinsert} ends an insert), and the session hands Neovim's buffer changes to it, in
 * order, and waits for it ({@code BufferSynchronizer}). So the document may change during the call. The
 * plug-in's own code blocks the UI thread on Neovim only in the two bounded waits AGENTS.md names
 * ("Rules the code depends on"): {@code ProjectFolderExit}, which can meet the same jam and gives
 * up after 1 s (the change then goes in), and {@code BusyStart}, before any buffer is attached.
 */
public final class SessionProbe {

    private SessionProbe() {
    }

    /**
     * {@link #lua} without running the event loop, for a test in which what Neovim sends meanwhile must stay queued for
     * the UI thread. Only for code that makes Neovim ask or change nothing that needs that thread: the answer
     * would wait behind it until the call times out.
     */
    public static Object luaWithEventLoopHeld(NeovimSession session, String code) {
        try {
            return session.lua(code);
        } catch (Exception e) {
            throw new AssertionError("Lua failed: " + code, e);
        }
    }

    /** Runs {@code code} in Neovim and returns its result as Neovim sends it. */
    public static Object lua(NeovimSession session, String code) {
        Display display = Display.getCurrent();
        try {
            if (display == null) {
                return session.lua(code);
            }
            FutureTask<Object> answer = new FutureTask<>(() -> session.lua(code));
            new Thread(() -> {
                answer.run();
                display.wake(); // else the sleep below lasts until something else happens
            }, "SessionProbe").start();
            long deadline = System.currentTimeMillis() + TestWait.millis();
            while (!answer.isDone()) {
                if (System.currentTimeMillis() > deadline) {
                    throw new AssertionError("Neovim did not answer within " + TestWait.millis() + " ms: " + code);
                }
                if (!display.readAndDispatch()) {
                    display.timerExec(25, () -> { }); // so that the sleep ends in time to look at the deadline
                    display.sleep();
                }
            }
            return TestWait.get(answer);
        } catch (AssertionError e) {
            throw e;
        } catch (Exception e) {
            throw new AssertionError("Neovim did not run: " + code, e);
        }
    }

    /** The class that runs the session's queued work and logs what fails, for {@code ExpectedLog.of(...)}. */
    public static Class<?> inputThread() {
        return InputThread.class;
    }

    /**
     * The class that opens and closes documents' buffers, for {@code ExpectedLog.of(...)}: it is
     * package-private, and a test in another package needs it to check what a close logs.
     */
    public static Class<?> documentBuffers() {
        return DocumentBuffers.class;
    }

    /**
     * How long the input thread waits before it asks whether Neovim is busy or a plug-in waits
     * ({@code BusyWait}); returns the value before, to put back.
     */
    public static long checkBusyAfter(NeovimSession session, long ms) {
        return session.busyWait().checkAfter(ms);
    }

    /** Whether the input thread waits for a busy Neovim ({@link BusyWait#isLong}). */
    public static boolean waitsForBusyNeovim(NeovimSession session) {
        return session.busyWait().isLong();
    }

    /**
     * Done once the session's input thread has run what was queued before this call. For a test on
     * the UI thread, which must keep the display running meanwhile ({@code waitUntil(done::isDone)}):
     * a queued key can wait for the UI thread, so blocking here would hold both up.
     */
    public static java.util.concurrent.Future<?> queuedWorkDone(NeovimSession session) {
        return session.queuedWorkDone();
    }

    /**
     * Done once Neovim has answered one request that changes nothing, so what it sent before that
     * answer has arrived. For a test on the UI thread, which keeps the display running meanwhile.
     */
    public static java.util.concurrent.Future<?> roundTrip(NeovimSession session) {
        return session.roundTrip();
    }

    /**
     * Waits until the session's input thread has done the work queued before this call. Example: an
     * editor's close queues its buffer's close ({@code closeBufferAsync}); a test that checks what
     * that close logged waits here first. Any queued request is a barrier, since the input thread
     * runs its work in order; a read of the quickfix list changes nothing.
     */
    public static void afterQueuedWork(NeovimSession session, long timeoutMs) {
        try {
            session.currentQuickfixAsync().get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            throw new AssertionError("The session's queued work did not finish", e);
        }
    }
}
