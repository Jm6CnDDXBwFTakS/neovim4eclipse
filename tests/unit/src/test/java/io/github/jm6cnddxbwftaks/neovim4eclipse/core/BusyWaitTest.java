// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.MsgpackNeovimApi;

/** The {@code <C-c>} that gets past a wait ({@link BusyWait}). {@code RpcTest} tests the wait itself. */
class BusyWaitTest {

    private final CompletableFuture<String> call = new CompletableFuture<>();
    private final List<Object> typed = new ArrayList<>();
    /** The answer to {@code nvim_get_mode}; open: Neovim is busy. */
    private CompletableFuture<Object> mode = new CompletableFuture<>();
    private Runnable whenAskedForTheMode = () -> { };
    /** Neovim: a {@code <C-c>} ends what it does, and with it the call. */
    private final BusyWait busy = new BusyWait(new MsgpackNeovimApi((method, params) -> {
        if (method.equals("nvim_get_mode")) {
            whenAskedForTheMode.run();
            return mode;
        }
        typed.add(params[0]);
        call.complete("interrupted");
        return CompletableFuture.completedFuture(1L);
    }));

    BusyWaitTest() {
        busy.checkAfter(1);
    }

    /** Pressed twice before the wait knew that Neovim is busy: sent once, and not again as their turn comes. */
    @Test
    void aKeyThatWaitsBehindABusyNeovimIsSentPastTheQueue() throws Exception {
        AtomicBoolean first = busy.pressed();
        AtomicBoolean second = busy.pressed();
        assertEquals("interrupted", busy.await(call));
        assertEquals(List.of("<C-c>"), typed);
        assertFalse(busy.takeQueued(first));
        assertFalse(busy.takeQueued(second));
    }

    /** Neovim answers in time: the key keeps its place among the others. */
    @Test
    void aKeyKeepsItsPlaceWhenNeovimIsNotBusy() throws Exception {
        AtomicBoolean key = busy.pressed();
        call.complete("done");
        assertEquals("done", busy.await(call));
        assertTrue(busy.takeQueued(key));
        assertEquals(List.of(), typed);
    }

    /** A key whose turn has come is no longer sent from a later wait. */
    @Test
    void aKeyThatWasSentInItsPlaceIsNotSentAgain() {
        assertTrue(busy.takeQueued(busy.pressed()));
        mode = CompletableFuture.completedFuture(Map.of("mode", "n", "blocking", false));
        assertThrows(LateAnswerException.class, () -> busy.await(call));
        assertEquals(List.of(), typed);
    }

    /** A plug-in's handler waits, for a key perhaps: the {@code <C-c>} reaches it in its place. */
    @Test
    void aKeyKeepsItsPlaceWhenNeovimWaitsItself() {
        mode = CompletableFuture.completedFuture(Map.of("mode", "n", "blocking", false));
        AtomicBoolean key = busy.pressed();
        assertThrows(LateAnswerException.class, () -> busy.await(call));
        assertEquals(List.of(), typed);
        assertTrue(busy.takeQueued(key));
        assertFalse(busy.isLong(), "no wait goes on");
    }

    /** Pressed early, and again once the wait is long: the second goes at once, for both. */
    @Test
    void aSecondKeyIsSentForBoth() throws Exception {
        AtomicBoolean early = busy.pressed();
        List<AtomicBoolean> late = new ArrayList<>();
        whenAskedForTheMode = () -> late.add(busy.pressed()); // the wait has just been found long
        assertEquals("interrupted", busy.await(call));
        assertEquals(List.of("<C-c>"), typed);
        assertTrue(late.get(0).get(), "sent as it was pressed");
        assertFalse(busy.takeQueued(early));
    }
}
