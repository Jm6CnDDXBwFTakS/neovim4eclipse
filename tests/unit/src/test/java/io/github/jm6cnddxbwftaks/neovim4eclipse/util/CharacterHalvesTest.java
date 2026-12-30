// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The two key presses of an emoji become one key, and half of one never becomes any. */
class CharacterHalvesTest {

    private final CharacterHalves halves = new CharacterHalves();

    @Test
    void theHalvesOfACharacterAreJoined() {
        assertNull(halves.whole("\uD83D"));
        assertTrue(halves.isHolding());
        assertEquals("😀", halves.whole("\uDE00"));
        assertFalse(halves.isHolding());
        assertNull(halves.whole("<C-x>\uD842"));
        assertEquals("<C-x>𠮷", halves.whole("\uDFB7"), "what goes before it stays before it");
    }

    @Test
    void otherKeysPassAsTheyAre() {
        for (String key : new String[] { "x", "<Esc>", "あ", "😀", "<lt>" }) {
            assertEquals(key, halves.whole(key));
        }
    }

    @Test
    void aHalfWithoutItsOtherOneIsDropped() {
        assertNull(halves.whole("\uDE00"), "a second half alone");
        assertNull(halves.whole("\uD83D"));
        assertEquals("x", halves.whole("x"), "another key drops the first half");
        assertNull(halves.whole("\uDE00"));
        assertNull(halves.whole("\uD83D"));
        halves.forget();
        assertNull(halves.whole("\uDE00"));
    }
}
