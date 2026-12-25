// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

/**
 * Lets the UI tests ask Neovim directly, for checks the editor cannot show: an error message
 * ({@code v:errmsg}), the buffer list. {@link NeovimSession#lua} is package-private; this class is
 * in the same package, and the test fragment shares the plug-in's class loader, so it may call it.
 *
 * <p>Blocks until Neovim answers. Fine on the UI thread for these small reads; not for anything
 * that makes Neovim ask Eclipse something back (such as the clipboard), nor right after a key
 * that changes the text: the session reads Neovim's messages on one thread, which hands a buffer
 * change to the UI thread and waits for it ({@code BufferSynchronizer}), so while this call holds
 * the UI thread, Neovim's answer waits behind that change until the call times out. Example:
 * {@code x} typed on the editor, then at once {@code lua(session, "require('oil').open_float(...)")}.
 * Wait for the change to reach the document first ({@code UiTestSupport.waitUntil}). The
 * plug-in's own code blocks the UI thread on Neovim only in the two bounded waits AGENTS.md names
 * ("Rules the code depends on"): {@code ProjectFolderExit}, which can meet the same jam and gives
 * up after 1 s (the change then goes in), and {@code BusyStart}, before any buffer is attached.
 */
public final class SessionProbe {

    private SessionProbe() {
    }

    /** Runs {@code code} in Neovim and returns its result as Neovim sends it. */
    public static Object lua(NeovimSession session, String code) {
        try {
            return session.lua(code);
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
     * How long an editor's show waits before it asks whether Neovim is busy or a plug-in waits
     * ({@code Rpc.awaitWhileBusy}); returns the value before, to put back.
     */
    public static long checkBusyAfter(NeovimSession session, long ms) {
        return session.buffers().checkBusyAfter(ms);
    }

    /** Whether an editor's show waits for a busy Neovim ({@link DocumentBuffers#isShowHeldUp}). */
    public static boolean showHeldUp(NeovimSession session) {
        return session.buffers().isShowHeldUp();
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
