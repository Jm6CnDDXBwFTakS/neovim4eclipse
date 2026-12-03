// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * {@link CellMetrics}: cells at the font's advance, the error not added up along the line. Most
 * numbers use a uniform advance of 7.225 points (an early probe's Menlo 12 on macOS); the columns
 * the text layout really gives are {@link ColumnStartsTest}'s, and {@link #measuredColumnsAsScrolled}
 * uses them.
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

    /** A window's least width: the fewest pixels in which Neovim counts N columns, no fewer, no more. */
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

    /**
     * {@code N Ctrl-W |}: Eclipse's layout may give the width it was asked for a pixel or two off
     * (macOS gave 79 columns for 80 at the fewest pixels that hold them); half a cell to spare on
     * either side keeps N.
     */
    @Test
    void aWidthAimedAtTheMiddleKeepsItsColumnsAPixelOrTwoOff() {
        assertEquals(75, MENLO_12.aimingAt(10));
        assertEquals(644, new CellMetrics(8, 17).aimingAt(80));
        for (double advance : new double[] { 3.6, 4.5, 5.4 }) { // narrower than a readable font: one pixel
            CellMetrics small = new CellMetrics(advance, 8);
            for (int n = 1; n < 300; n++) {
                for (int off = -1; off <= 1; off++) {
                    assertEquals(n, small.columnsIn(small.aimingAt(n) + off), small + ": " + n + " columns, " + off + " px");
                }
            }
        }
        for (CellMetrics cells : new CellMetrics[] { MENLO_12, new CellMetrics(8, 17), new CellMetrics(7.8, 16),
                new CellMetrics(6, 12) }) {
            for (int n = 1; n < 300; n++) {
                for (int off = -2; off <= 2; off++) {
                    assertEquals(n, cells.columnsIn(cells.aimingAt(n) + off), cells + ": " + n + " columns, " + off + " px");
                }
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
        assertThrows(IllegalArgumentException.class, () -> new CellMetrics(Double.POSITIVE_INFINITY, 15));
        assertThrows(IllegalArgumentException.class, () -> new CellMetrics((ColumnStarts) null, 15));
    }

    /**
     * The text layout's columns (Menlo 12 on macOS, as {@link ColumnStartsTest} measured them),
     * and the same as an editor scrolled sideways to 1475 shows them: column 45 of the view is the
     * text's 249, at 1798 − 1475 = 323, where the caret is; the line height stays.
     */
    @Test
    void measuredColumnsAsScrolled() {
        int[] starts = new int[4097];
        for (int c = 0; c <= 4096; c++) {
            starts[c] = (int) Math.floor(c * 14796 / 2048.0);
        }
        CellMetrics menlo = new CellMetrics(ColumnStarts.measured(starts), 15);
        assertEquals(1798, menlo.x(249));
        CellMetrics scrolled = menlo.scrolledBy(1475);
        assertEquals(323, scrolled.x(45));
        assertEquals(15, scrolled.lineHeight());
        assertEquals(menlo.advance(), scrolled.advance());
        assertEquals(44, scrolled.columnAt(scrolled.x(44)));
        CellMetrics fromNeovim = menlo.scrolledBy(1473, 205); // Neovim's leftcol past the editor's 204
        assertEquals(325, fromNeovim.x(44), "the text's 249");
        assertEquals(15, fromNeovim.lineHeight());
    }
}
