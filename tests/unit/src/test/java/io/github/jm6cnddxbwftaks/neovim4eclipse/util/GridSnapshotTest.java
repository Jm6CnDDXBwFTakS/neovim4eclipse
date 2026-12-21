// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** {@link GridSnapshot#runEnd}: which cells of a row {@code editor/GridCanvas} draws as one string. */
class GridSnapshotTest {

    /** A one-row grid of {@code cells}, all in highlight 0 but those {@code hl} names, the cursor at {@code cursorCol}. */
    private static GridSnapshot row(List<String> cells, int[] hl, int cursorCol) {
        return new GridSnapshot(1000, cells.size(), 1, cells, hl, Map.of(),
                new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), cursorCol < 0 ? -1 : 0, cursorCol);
    }

    private static GridSnapshot row(String text, int cursorCol) {
        List<String> cells = text.chars().mapToObj(Character::toString).toList();
        return row(cells, new int[cells.size()], cursorCol);
    }

    /** The row cut into the strings drawn, each cell in exactly one of them. */
    private static List<String> drawn(GridSnapshot grid, int limit) {
        List<String> strings = new ArrayList<>();
        for (int col = 0, end; col < limit; col = end) {
            end = grid.runEnd(0, col, limit);
            strings.add(grid.text(0, col, end));
        }
        return strings;
    }

    @Test
    void aWordIsOneStringAndABlankEndsIt() {
        assertEquals(List.of(":set", " ", "nu!=1", " ", "~"), drawn(row(":set nu!=1 ~", -1), 12));
    }

    @Test
    void aHighlightEndsAWord() {
        assertEquals(List.of("ab", "cd"), drawn(row(List.of("a", "b", "c", "d"), new int[] { 1, 1, 2, 2 }, -1), 4));
    }

    /** The block cursor's cell has its colors swapped, so it is never part of a word. */
    @Test
    void theCursorsCellIsItsOwn() {
        assertEquals(List.of("ab", "c", "de"), drawn(row("abcde", 2), 5));
        assertEquals(List.of("a", "bcde"), drawn(row("abcde", 0), 5));
    }

    /** Characters a font may give another width: a double-width one with its empty right half, an accented one, an icon. */
    @Test
    void whatIsNotPlainIsDrawnByItself() {
        List<String> cells = List.of("a", "b", "\u6f22", "", "\u00e9", "c", "\ue0b0", "e\u0301", "d", "e");
        assertEquals(List.of("ab", "\u6f22", "", "\u00e9", "c", "\ue0b0", "e\u0301", "de"),
                drawn(row(cells, new int[cells.size()], -1), cells.size()));
    }

    /** Only the columns that show are drawn. */
    @Test
    void theLimitEndsAWord() {
        assertEquals(List.of("abc"), drawn(row("abcdef", -1), 3));
    }
}
