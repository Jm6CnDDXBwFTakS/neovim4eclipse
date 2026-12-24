// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** {@link HeldPlaybacks}: whose line events are held back, and until when. */
class HeldPlaybacksTest {

    private final HeldPlaybacks playbacks = new HeldPlaybacks();

    @Test
    void aBuffersEventsAreHeldFromTheBeginningToTheAnswer() {
        assertFalse(playbacks.hold(1, 0, 1, 1), "no macro yet");
        playbacks.begin(1);
        assertTrue(playbacks.hold(1, 0, 1, 1));
        assertFalse(playbacks.hold(2, 0, 1, 1), "another buffer's");
        assertEquals(whole(List.of("A", "b"), new BufferChange(0, 1, List.of("A"))), playbacks.end(1, List.of("A", "b")));
        assertFalse(playbacks.hold(1, 0, 1, 1), "after the answer");
    }

    /**
     * A second macro begins before the first one's answer: that answer has what is held by then, and
     * the rest comes as single events. The second answer finds nothing held.
     */
    @Test
    void aSecondPlaybackBeforeTheFirstAnswerKeepsTheOrder() {
        playbacks.begin(1);
        assertTrue(playbacks.hold(1, 0, 1, 1));
        playbacks.begin(1);
        assertTrue(playbacks.hold(1, 1, 2, 1));
        List<String> lines = List.of("A", "B");
        assertEquals(whole(lines, new BufferChange(0, 2, lines)), playbacks.end(1, lines));
        assertFalse(playbacks.hold(1, 0, 1, 1));
        assertEquals(whole(lines, null), playbacks.end(1, lines));
    }

    @Test
    void withoutAnAnswerNothingIsHeldAnyMore() {
        playbacks.begin(1);
        playbacks.giveUp(1);
        assertFalse(playbacks.hold(1, 0, 1, 1));
    }

    private static BufferChange whole(List<String> lines, BufferChange asLines) {
        return new BufferChange(0, -1, lines, null, asLines);
    }
}
