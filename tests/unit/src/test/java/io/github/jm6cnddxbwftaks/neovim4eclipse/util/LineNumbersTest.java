// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers.Look;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers.Looks;

/** {@link LineNumbers}: what stands beside each line, and what Neovim sends read into it. */
class LineNumbersTest {

    private static LineNumbers options(boolean number, boolean relative) {
        return new LineNumbers(1000, number, relative, 4, false);
    }

    /** The labels of lines 11 to 13 with the cursor on 12, no folds. */
    private static List<String> around12(LineNumbers numbers) {
        return IntStream.rangeClosed(11, 13).mapToObj(line -> numbers.label(line, line - 12)).toList();
    }

    @Test
    void numberRelativeAndBoth() {
        assertEquals(List.of("11", "12", "13"), around12(options(true, false)));
        assertEquals(List.of("1", "0", "1"), around12(options(false, true)));
        assertEquals(List.of("1", "12", "1"), around12(options(true, true)));
    }

    /** Vim puts the cursor's line number at the left only when it stands among distances. */
    @Test
    void onlyTheCursorsLineWithBothStandsAtTheLeft() {
        assertTrue(options(true, true).atLeft(0));
        assertFalse(options(true, true).atLeft(1));
        assertFalse(options(true, false).atLeft(0));
        assertFalse(options(false, true).atLeft(0));
    }

    @Test
    void besideEclipsesNumbersOnlyTheDistancesAreLeft() {
        assertEquals(options(false, true), options(true, true).beside(true));
        assertFalse(options(true, false).beside(true).shown(), "Eclipse shows them already");
        assertEquals(options(true, true), options(true, true).beside(false));
        assertTrue(options(true, false).beside(false).shown());
        assertFalse(options(false, false).beside(false).shown());
    }

    /** 'numberwidth' at least, room for the last line, a space at the right. */
    @Test
    void theWidthHoldsTheLargestNumber() {
        assertEquals(4, options(true, false).cells(999));
        assertEquals(5, options(true, false).cells(1000));
        assertEquals(5, options(false, true).cells(1000), "a distance can be as large, with the caret out of view");
        assertEquals(8, new LineNumbers(1000, true, false, 8, false).cells(10));
        assertEquals(2, new LineNumbers(1000, true, false, 1, false).cells(0));
    }

    @Test
    void theGroupsAreNeovims() {
        Look lineNr = new Look(1, 2, false, false);
        Look above = new Look(3, 4, false, false);
        Look below = new Look(5, 6, false, false);
        Look cursor = new Look(7, 8, true, false);
        Looks looks = new Looks(lineNr, above, below, cursor);
        assertSame(above, options(false, true).look(looks, -1));
        assertSame(below, options(true, true).look(looks, 1));
        assertSame(lineNr, options(true, false).look(looks, 1), "Above and Below only with 'relativenumber'");
        assertSame(lineNr, options(true, true).look(looks, 0), "no 'cursorline'");
        assertSame(cursor, new LineNumbers(1000, true, false, 4, true).look(looks, 0));
        assertTrue(new LineNumbers(1000, true, false, 4, true).standsOut(0));
        assertFalse(new LineNumbers(1000, true, false, 4, true).standsOut(1));
        assertFalse(options(true, true).standsOut(0));
    }

    @Test
    void readsWhatNeovimSends() {
        LineNumbers.State state = LineNumbers.read(List.of(
                List.of(List.of(1000L, true, false, 4L, true), List.of(1001L, false, true, 6L, false)),
                List.of(List.of(0x112233L, -1L, false, true), List.of(1L, 2L, false, false),
                        List.of(3L, 4L, false, false), List.of(5L, 6L, true, false))));
        assertEquals(Map.of(1000, new LineNumbers(1000, true, false, 4, true),
                1001, new LineNumbers(1001, false, true, 6, false)), state.windows());
        assertEquals(new Looks(new Look(0x112233, -1, false, true), new Look(1, 2, false, false),
                new Look(3, 4, false, false), new Look(5, 6, true, false)), state.looks());
    }

    /** Anything else is left out, never an exception: the thread that reads it reads all else too. */
    @Test
    void whatIsNotUnderstoodIsLeftOut() {
        assertEquals(LineNumbers.State.NONE, LineNumbers.read(List.of()));
        assertEquals(LineNumbers.State.NONE, LineNumbers.read(Arrays.asList(null, null)));
        LineNumbers.State state = LineNumbers.read(List.of(
                List.of("x", List.of(1000L), List.of("a", true, true, 4L, true), List.of(1001L, true, "no", 4L, true)),
                List.of(List.of(1L), "y", List.of(3L, 4L, false, false), List.of(5L, 6L, true, false))));
        assertEquals(Map.of(1001, new LineNumbers(1001, true, false, 4, true)), state.windows());
        assertEquals(new Looks(Look.PLAIN, Look.PLAIN, new Look(3, 4, false, false), new Look(5, 6, true, false)),
                state.looks());
    }
}
