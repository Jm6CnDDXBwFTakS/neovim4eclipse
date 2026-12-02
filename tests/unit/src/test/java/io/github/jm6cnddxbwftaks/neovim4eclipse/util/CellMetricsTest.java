// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * {@link CellMetrics}: cells at the font's real advance, the error not added up along the line. The
 * numbers are the macOS session's probe (Menlo 12, Eclipse's default text font there: 7.225 points).
 */
class CellMetricsTest {

    private static final CellMetrics MENLO_12 = new CellMetrics(7.225, 15);

    @Test
    void columnsLieWhereTheTextsDo() {
        assertEquals(578, MENLO_12.x(80), "column 80 of the text; rounded cells (7) put it at 560");
        assertEquals(1156, MENLO_12.x(160));
        assertEquals(0, MENLO_12.x(0));
    }

    @Test
    void eachCellEndsWhereTheNextBegins() {
        int sum = 0;
        for (int col = 0; col < 160; col++) {
            int w = MENLO_12.cellWidth(col);
            assertEquals(true, w == 7 || w == 8, "col " + col + ": " + w);
            sum += w;
        }
        assertEquals(MENLO_12.width(160), sum);
    }

    @Test
    void wholeCellsInAWidth() {
        assertEquals(110, MENLO_12.columnsIn(800), "as the text holds; rounded cells counted 114");
        assertEquals(1, MENLO_12.columnsIn(3), "at least one");
        assertEquals(100, new CellMetrics(8, 17).columnsIn(800), "a whole advance, as on Linux");
    }

    /** {@code N Ctrl-W |}: the fewest pixels in which Neovim counts N columns, no fewer, no more. */
    @Test
    void theFewestPixelsThatHoldNColumns() {
        assertEquals(73, MENLO_12.holding(10), "72.25 up; round's 72 holds 9");
        assertEquals(80, new CellMetrics(8, 17).holding(10), "a whole advance, exactly");
        for (CellMetrics cells : new CellMetrics[] { MENLO_12, new CellMetrics(8, 17), new CellMetrics(7.8, 16) }) {
            for (int n = 1; n < 300; n++) {
                assertEquals(n, cells.columnsIn(cells.holding(n)), cells + ": " + n + " columns");
                assertEquals(true, cells.columnsIn(cells.holding(n) - 1) < n || n == 1, cells + ": one pixel less holds fewer");
            }
        }
    }

    @Test
    void thePixelsColumn() {
        for (int col = 0; col < 200; col++) {
            assertEquals(col, MENLO_12.columnAt(MENLO_12.x(col)), "the first pixel of column " + col);
            assertEquals(col, MENLO_12.columnAt(MENLO_12.x(col + 1) - 1), "its last pixel");
        }
        assertEquals(-1, MENLO_12.columnAt(-1));
    }

    @Test
    void aWholeAdvanceIsPlainArithmetic() {
        CellMetrics linux = new CellMetrics(8, 17);
        assertEquals(640, linux.x(80));
        assertEquals(8, linux.cellWidth(5));
        assertEquals(10, linux.columnAt(87));
    }

    @Test
    void noCellsOfNoWidth() {
        assertThrows(IllegalArgumentException.class, () -> new CellMetrics(0, 15));
        assertThrows(IllegalArgumentException.class, () -> new CellMetrics(7.2, 0));
    }
}
