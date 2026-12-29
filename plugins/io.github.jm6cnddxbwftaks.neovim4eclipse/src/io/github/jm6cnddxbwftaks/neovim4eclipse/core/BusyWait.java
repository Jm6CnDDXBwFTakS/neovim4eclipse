// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.NeovimApi;

/**
 * The input thread's waits for a Neovim that is busy, however long that is ({@link Rpc#awaitWhileBusy}),
 * and the one key that gets past them: the user's {@code <C-c>}.
 *
 * <p><b>What waits here, and why.</b> Work whose place in the order counts, so that giving it up after
 * {@link Rpc#TIMEOUT_SEC} would do harm, since Neovim carries out a request it was sent in any case:
 * <ul>
 *   <li>the read of the mode in front of queued work and of the keys. Example: a {@code :} command formats
 *       the file for twelve seconds while a refactoring changes it in Eclipse. The push of Eclipse's text
 *       has to read the document after Neovim's change has come;
 *   <li>a write of Eclipse's text. Given up, it still arrives, and takes out of Neovim what Neovim added
 *       meanwhile, though the document keeps it: {@code dd} then deletes another line on each side;
 *   <li>the steps that show an editor ({@link DocumentBuffers#show}), or the keys typed in the new editor
 *       would change the previous one's file.
 * </ul>
 *
 * <p><b>The {@code <C-c>}.</b> In a terminal it interrupts what Neovim does. Queued like any key it would
 * wait behind the very work it is to end, and a Neovim in an endless loop would hold the keys for good. So
 * it is sent at once when Neovim is busy already ({@link #isLong}), and one pressed before that is sent as
 * soon as the wait finds that Neovim is busy ({@link #pressed}). <i>Restart Neovim</i> ends every wait, as the
 * connection's end fails the open calls.
 */
final class BusyWait {

    private static final Logger LOG = Logger.getLogger(BusyWait.class.getName());

    private final NeovimApi api;
    /** When the wait that goes on now began ({@code nanoTime}), or 0. */
    private volatile long began;
    /** How long a wait lasts before it asks whether Neovim is busy. */
    private volatile long checkMs = TimeUnit.SECONDS.toMillis(Rpc.TIMEOUT_SEC);
    /** Each {@code <C-c>} in the input queue; {@code true} once it was sent, from here or from the queue. */
    private final Queue<AtomicBoolean> interrupts = new ConcurrentLinkedQueue<>();

    BusyWait(NeovimApi api) {
        this.api = api;
    }

    /**
     * Waits for {@code call}'s answer as long as Neovim is busy. Input thread.
     *
     * @throws LateAnswerException if Neovim is not busy, and the call waits for something else
     */
    <T> T await(CompletableFuture<T> call) throws Exception {
        began = System.nanoTime() | 1; // never 0, "no wait"
        try {
            return Rpc.awaitWhileBusy(call, api::getMode, this::interruptIfAsked, checkMs);
        } finally {
            began = 0;
        }
    }

    /** Whether a wait has gone on so long that Neovim is taken to be busy. Any thread. */
    boolean isLong() {
        long since = began;
        return since != 0 && System.nanoTime() - since > TimeUnit.MILLISECONDS.toNanos(checkMs);
    }

    /**
     * The user pressed {@code <C-c>}. Called before the key is queued behind the other keys, so that no wait
     * between the two misses it. Sent from here if Neovim is busy already. Any thread.
     *
     * @return {@code true} as soon as the key was sent past the queue; for {@link #takeQueued}
     */
    AtomicBoolean pressed() {
        AtomicBoolean sent = new AtomicBoolean();
        interrupts.add(sent);
        if (isLong()) {
            interruptIfAsked();
        }
        return sent;
    }

    /**
     * Whether the queued {@code <C-c>} still has to be sent, now that its turn has come. From here on no
     * wait sends it. Input thread.
     *
     * @param key {@link #pressed}'s answer
     */
    boolean takeQueued(AtomicBoolean key) {
        interrupts.remove(key);
        return key.compareAndSet(false, true);
    }

    /**
     * Neovim is busy: a {@code <C-c>} that waits in the queue goes now, once however often it was pressed.
     * The send is not waited for: Neovim is busy, and this may be the UI thread.
     */
    private void interruptIfAsked() {
        boolean asked = false;
        for (AtomicBoolean key = interrupts.poll(); key != null; key = interrupts.poll()) {
            asked |= key.compareAndSet(false, true);
        }
        if (asked) {
            LOG.fine("Neovim is busy; <C-c> sent past the queue");
            api.input(NeovimSession.CTRL_C);
        }
    }

    /** For tests, which need not wait five seconds; returns the value before. */
    long checkAfter(long ms) {
        long before = checkMs;
        checkMs = ms;
        return before;
    }
}
