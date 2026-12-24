// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalInt;

import org.junit.jupiter.api.Test;

/** Neovim's columns on a line to which a linked rename copied its change ({@link LinkedCopies}). */
class LinkedCopiesTest {

    private static final OptionalInt SAME = OptionalInt.empty();

    private final LinkedCopies copies = new LinkedCopies();

    @Test
    void aLineWithoutCopiesReadsTheSame() {
        copies.copied(3, "foo = ;", 0, 3, 0);
        assertEquals(SAME, copies.columnOf(2, 6));
    }

    /** {@code diw} on the second name of "foo = foo;": Eclipse deletes the first one too. */
    @Test
    void aColumnBehindACopyMovesWithIt() {
        copies.copied(0, "foo = ;", 0, 3, 0);
        assertEquals(OptionalInt.of(3), copies.columnOf(0, 6));
        assertEquals(OptionalInt.of(0), copies.columnOf(0, 0), "before the deleted name");
        assertEquals(OptionalInt.of(0), copies.columnOf(0, 2), "inside it");
    }

    @Test
    void aColumnBeforeACopyStays() {
        copies.copied(0, "oo = foo;", 5, 3, 2);
        assertEquals(OptionalInt.of(1), copies.columnOf(0, 1));
        assertEquals(OptionalInt.of(5), copies.columnOf(0, 5), "at its start");
        assertEquals(OptionalInt.of(7), copies.columnOf(0, 8));
    }

    /** The copies are counted in the order they were made: each names a column after the ones before. */
    @Test
    void severalCopiesAddUp() {
        copies.copied(0, "a + a + long", 0, 1, 4); // "long + a + long"
        assertTrue(copies.isCopiedTo(0));
        copies.copied(0, null, 7, 1, 4); // "long + long + long"
        assertEquals(OptionalInt.of(14), copies.columnOf(0, 8));
    }

    /** Neovim counts bytes of its own line; the answer is in characters. */
    @Test
    void neovimsBytesAreCountedOnNeovimsLine() {
        copies.copied(0, "\u00e9t\u00e9 = ;", 0, 3, 0); // "été = ;", 5 bytes for the name
        assertEquals(OptionalInt.of(3), copies.columnOf(0, 8));
    }

    @Test
    void anEditAboveMovesTheLineAndOneOnItForgetsIt() {
        copies.copied(4, "foo = ;", 0, 3, 0);
        copies.edited(1, 1, 2); // two lines put above line 1
        assertEquals(SAME, copies.columnOf(4, 6));
        assertEquals(OptionalInt.of(3), copies.columnOf(6, 6));
        copies.edited(8, 9, 0);
        assertEquals(OptionalInt.of(3), copies.columnOf(6, 6), "an edit below it");
        copies.edited(6, 7, 0);
        assertEquals(SAME, copies.columnOf(6, 6));
    }

    @Test
    void afterAPushEveryLineReadsTheSame() {
        copies.copied(0, "foo = ;", 0, 3, 0);
        copies.clear();
        assertEquals(SAME, copies.columnOf(0, 6));
    }
}
