// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.NeovimConnectionClosedException;

/**
 * {@link Rpc#awaitWhileBusy}: a busy Neovim is waited for, one that waits itself is not. No clock
 * decides here: the limit is a millisecond, and what Neovim answers changes only as it is asked.
 */
class RpcTest {

    private static final long LIMIT_MS = 1;

    private final CompletableFuture<String> call = new CompletableFuture<>();
    private int asked;
    /** How often Neovim was found busy. */
    private int busy;

    /** Neovim is busy and answers nothing, three times over; then the call is over. */
    @Test
    void aBusyNeovimIsWaitedForHoweverLongItTakes() throws Exception {
        assertEquals("done", Rpc.awaitWhileBusy(call, () -> {
            if (++asked == 3) {
                call.complete("done");
            }
            return new CompletableFuture<>();
        }, () -> busy++, LIMIT_MS));
        assertEquals(3, asked);
        assertEquals(3, busy);
    }

    /** Neovim gets free between the limit and the question, and answers both, the call first. */
    @Test
    void aCallAnsweredJustBeforeTheQuestionIsNotLate() throws Exception {
        assertEquals("done", Rpc.awaitWhileBusy(call, () -> {
            call.complete("done");
            return CompletableFuture.completedFuture("mode");
        }, () -> busy++, LIMIT_MS));
    }

    /** Neovim answers the question but not the call: a handler waits, and the caller may go on when it is over. */
    @Test
    void aCallThatWaitsInNeovimIsLate() {
        LateAnswerException late = assertThrows(LateAnswerException.class,
                () -> Rpc.awaitWhileBusy(call, () -> CompletableFuture.completedFuture("mode"), () -> busy++,
                        LIMIT_MS));
        assertEquals(0, busy);
        List<String> ran = new ArrayList<>();
        late.whenAnswered(() -> ran.add("again"));
        assertEquals(List.of(), ran);
        call.complete("done");
        assertEquals(List.of("again"), ran);
    }

    @Test
    void aLateCallThatFailsIsOverToo() {
        List<String> ran = new ArrayList<>();
        new LateAnswerException(call).whenAnswered(() -> ran.add("again"));
        call.completeExceptionally(new IllegalStateException("a handler's error"));
        assertEquals(List.of("again"), ran);
    }

    /** Neovim ended: there is nothing to show the document in. The error may come wrapped, from a derived future. */
    @Test
    void nothingIsDoneAgainOnceNeovimEnded() {
        List<String> ran = new ArrayList<>();
        new LateAnswerException(call).whenAnswered(() -> ran.add("again"));
        new LateAnswerException(call.thenApply(answer -> answer)).whenAnswered(() -> ran.add("again, derived"));
        call.completeExceptionally(new NeovimConnectionClosedException("closed"));
        assertEquals(List.of(), ran);
    }

    /** The connection's end is what stops the wait for a Neovim that hangs for good. */
    @Test
    void theEndOfTheConnectionEndsTheWait() {
        assertThrows(ExecutionException.class, () -> Rpc.awaitWhileBusy(call, () -> {
            call.completeExceptionally(new NeovimConnectionClosedException("closed"));
            return new CompletableFuture<>();
        }, () -> busy++, LIMIT_MS));
    }
}
