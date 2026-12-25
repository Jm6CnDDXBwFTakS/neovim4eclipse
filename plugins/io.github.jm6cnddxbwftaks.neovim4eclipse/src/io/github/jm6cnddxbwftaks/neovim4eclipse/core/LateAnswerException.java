// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.NeovimConnectionClosedException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimExceptionBase;

/**
 * A call has no answer yet, while Neovim answers other calls: one of its event handlers, run by the
 * call, waits in Neovim's own loop ({@link Rpc#awaitWhileBusy}). Example: a plug-in's {@code TabNew}
 * handler with {@code vim.wait(7000)}, or one that asks the user for a key ({@code getchar()}).
 *
 * <p>The input thread cannot wait such a call out, since the handler may be waiting for a key that
 * only this thread sends. The call is not lost either: Neovim carries it out once the handler ends.
 * So the caller gives up for now, and can take the work up again then ({@link #whenAnswered}).
 */
public final class LateAnswerException extends NeovimExceptionBase {

    private static final long serialVersionUID = 1L;

    private final transient CompletableFuture<?> call;

    public LateAnswerException(CompletableFuture<?> call) {
        super("Neovim answers, but not this call yet: a plug-in's event handler waits");
        this.call = call;
    }

    /** Whether {@code other} is the call this one waits for. */
    boolean isFor(CompletableFuture<?> other) {
        return call == other;
    }

    CompletableFuture<?> call() {
        return call;
    }

    /**
     * Runs {@code work} once the call is over, whether it worked or failed; not when Neovim ended
     * meanwhile. On the thread that brings the answer (the RPC reader), so {@code work} must not wait.
     */
    public void whenAnswered(Runnable work) {
        call.whenComplete((answer, error) -> {
            Throwable cause = error instanceof CompletionException ? error.getCause() : error;
            if (!(cause instanceof NeovimConnectionClosedException)) {
                work.run();
            }
        });
    }
}
