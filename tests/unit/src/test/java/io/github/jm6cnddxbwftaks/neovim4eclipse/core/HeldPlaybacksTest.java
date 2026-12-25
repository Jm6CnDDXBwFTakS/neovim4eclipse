// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** {@link HeldPlaybacks}: whose line events are held back, and until when. */
class HeldPlaybacksTest {

    private final HeldPlaybacks playbacks = new HeldPlaybacks();

    @Test
    void aBuffersEventsAreHeldFromTheBeginningToTheAnswer() {
        assertFalse(playbacks.hold(1, 0, 1, List.of("A")), "no macro yet");
        playbacks.begin(1);
        assertTrue(playbacks.hold(1, 0, 1, List.of("A")));
        assertFalse(playbacks.hold(2, 0, 1, List.of("A")), "another buffer's");
        assertEquals(whole(List.of("A", "b"), new BufferChange(0, 1, List.of("A"))), playbacks.end(1, List.of("A", "b")));
        assertFalse(playbacks.hold(1, 0, 1, List.of("A")), "after the answer");
    }

    /**
     * A second macro begins before the first one's answer: that answer has what is held by then, and
     * the rest comes as single events. The second answer finds nothing held.
     */
    @Test
    void aSecondPlaybackBeforeTheFirstAnswerKeepsTheOrder() {
        playbacks.begin(1);
        assertTrue(playbacks.hold(1, 0, 1, List.of("A")));
        playbacks.begin(1);
        assertTrue(playbacks.hold(1, 1, 2, List.of("A")));
        List<String> lines = List.of("A", "B");
        assertEquals(whole(lines, new BufferChange(0, 2, lines)), playbacks.end(1, lines));
        assertFalse(playbacks.hold(1, 0, 1, List.of("A")));
        assertEquals(whole(lines, null), playbacks.end(1, lines));
    }

    /**
     * A {@code :w} in the macro: Eclipse gets what was held so far, in order and once; what comes later is
     * held again, and the answer names only that.
     */
    @Test
    void whatIsHeldCanBeTakenOutWhileTheMacroGoesOn() {
        playbacks.begin(1);
        assertEquals(Map.of(), playbacks.release(), "nothing changed yet");
        assertTrue(playbacks.hold(1, 0, 1, List.of()));
        assertTrue(playbacks.hold(1, 2, 3, List.of("C", "D")));
        assertEquals(Map.of(1, List.of(new BufferChange(0, 1, List.of()), new BufferChange(2, 3, List.of("C", "D")))),
                playbacks.release());
        assertEquals(Map.of(), playbacks.release(), "once");
        assertTrue(playbacks.hold(1, 1, 2, List.of("B")), "the macro still plays");
        List<String> lines = List.of("a", "B", "C", "D");
        assertEquals(whole(lines, new BufferChange(1, 2, List.of("B"))), playbacks.end(1, lines));
    }

    @Test
    void withoutAnAnswerNothingIsHeldAnyMore() {
        playbacks.begin(1);
        playbacks.giveUp(1);
        assertFalse(playbacks.hold(1, 0, 1, List.of("A")));
    }

    private static BufferChange whole(List<String> lines, BufferChange asLines) {
        return new BufferChange(0, -1, lines, null, asLines);
    }
}
