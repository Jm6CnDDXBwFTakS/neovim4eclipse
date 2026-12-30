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

    /** In {@code q:} and the pages: Tab is not sent here, half a character that comes with its key code is. */
    @Test
    void aCanvasKeyIsTheWholeCharacterAndNoTab() {
        assertNull(halves.canvasKey(KeyMapping.SWT_TAB, 0, '\t'));
        assertNull(halves.canvasKey(KeyMapping.SWT_TAB, 0, '\uD83D'), "macOS: Tab chose the emoji");
        assertNull(halves.canvasKey(KeyMapping.SWT_SHIFT, 0, '\0'), "Shift alone is no key");
        assertEquals("😀", halves.canvasKey(0, 0, '\uDE00'));
        assertEquals("<CR>", halves.canvasKey('\r', 0, '\r'));
        assertNull(halves.canvasKey(0, 0, '\uD83D'));
        assertNull(halves.canvasKey(KeyMapping.SWT_TAB, 0, '\t'), "sent elsewhere, and it ends the wait");
        assertNull(halves.canvasKey(0, 0, '\uDE00'));
    }
}
