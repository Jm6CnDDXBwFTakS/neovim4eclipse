// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The single thread on which a {@link NeovimSession} makes every blocking RPC call.
 *
 * <p>Why one thread: keys must reach Neovim in the order they were typed ({@code ciw} is three
 * keys), and the SWT UI thread must never wait for Neovim, or a stalled call would freeze the IDE.
 * Queuing all work here solves both. Example:
 *
 * <pre>{@code
 * inputThread.submit("input of a key", Level.WARNING, () -> keyInput.input("x"));
 * }</pre>
 *
 * <p>A failing task is logged at the level given with it and does not stop the thread. Work
 * submitted after {@link #shutdown()} is dropped (logged at FINE): the session is closing anyway.
 */
final class InputThread {

    private static final Logger LOG = Logger.getLogger(InputThread.class.getName());

    /** Work that may throw; any exception is logged by {@link InputThread#submit}. */
    @FunctionalInterface
    interface Task {
        void run() throws Exception;
    }

    private final ExecutorService executor;
    private volatile Thread thread;

    /** The editing Neovim's thread, named {@code neovim4eclipse-input}, so that a thread dump tells it apart. */
    InputThread() {
        String threadName = "neovim4eclipse-input";
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, threadName);
            t.setDaemon(true); // never keeps the JVM (Eclipse) from exiting
            thread = t;
            return t;
        });
    }

    /**
     * Queues {@code work} behind everything submitted before.
     *
     * @param what         short description for the log
     * @param failureLevel level at which a failure of {@code work} is logged
     * @return {@code false} if the thread has shut down and {@code work} will never run
     */
    boolean submit(String what, Level failureLevel, Task work) {
        try {
            executor.execute(() -> {
                try {
                    work.run();
                } catch (Exception e) {
                    LOG.log(failureLevel, what + " failed", e);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            LOG.log(Level.FINE, "Input thread shut down; dropped: " + what);
            return false;
        }
    }

    /** Whether the caller runs on this thread: only here may a wait for Neovim have no limit. */
    boolean isCurrent() {
        return Thread.currentThread() == thread;
    }

    /** Interrupts the running task and drops the queued ones. */
    void shutdown() {
        executor.shutdownNow();
    }
}
