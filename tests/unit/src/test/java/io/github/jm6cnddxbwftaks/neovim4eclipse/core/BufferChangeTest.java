// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.Test;

/** {@link BufferChange#toString}: logged at WARNING when a change cannot be applied. */
class BufferChangeTest {

    /** Given out before the macro ends, a change goes in beside Eclipse's edits, as the macro's whole text does. */
    @Test
    void aChangeOfAMacroNamesItsOwnLines() {
        BufferChange lines = new BufferChange(3, 5, List.of("x"));
        assertEquals(lines, lines.ofMacro().asLines());
        assertEquals(3, lines.ofMacro().firstLine());
        assertSame(BufferChange.ANYWHERE, new BufferChange(0, -1, List.of("x")).ofMacro().asLines());
    }

    @Test
    void theTextIsNeverInItsString() {
        BufferChange range = new BufferChange(3, 5, List.of("password=hunter2", "x"));
        assertEquals("BufferChange[lines 3-5 replaced by 2 lines]", range.toString());
        BufferChange whole = new BufferChange(0, -1, List.of("password=hunter2"));
        assertEquals("BufferChange[whole buffer, 1 line]", whole.toString());
        assertFalse(("" + range + whole).contains("hunter2"));
    }
}
