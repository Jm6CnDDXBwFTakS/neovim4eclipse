// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link ColumnStarts}: columns where the editor's text layout puts them. The macOS numbers are a
 * probe of SWT's {@code TextLayout} and {@code StyledText} with Menlo 12 (Eclipse's default text
 * font there): the layout's advance is 14796 / 2048 = 7.224609375 points, each column at the whole
 * point below {@code c} times it, and {@code StyledText} gives the same x at every column; a run of
 * 100 characters measures 723 points, an advance of 7.23.
 */
class ColumnStartsTest {

    /** Menlo 12 on macOS: where its layout puts each column, as the probe measured. */
    private static int menlo(int col) {
        return (int) Math.floor(col * 14796 / 2048.0);
    }

    private static int[] run(int n, java.util.function.IntUnaryOperator start) {
        int[] starts = new int[n + 1];
        for (int c = 0; c <= n; c++) {
            starts[c] = start.applyAsInt(c);
        }
        return starts;
    }

    private static final ColumnStarts MENLO_12 = ColumnStarts.measured(run(4096, ColumnStartsTest::menlo));

    @Test
    void columnsLieWhereTheTextLaysThemOut() {
        assertEquals(1798, MENLO_12.x(249), "the text's column 249; 7.23 × 249 rounded is 1800");
        assertEquals(1473, MENLO_12.x(204), "7.23 × 204 rounded is 1475");
        assertEquals(577, MENLO_12.x(80));
        assertEquals(0, MENLO_12.x(0));
        assertEquals(14796 / 2048.0, MENLO_12.advance(), 1e-3);
    }

    /** Where the layout gives whole pixels (Linux, Windows at 100 %), measuring changes nothing. */
    @Test
    void aWholeAdvanceMeasuredIsTheArithmetic() {
        ColumnStarts measured = ColumnStarts.measured(run(256, c -> 8 * c));
        ColumnStarts uniform = ColumnStarts.uniform(8);
        assertEquals(8.0, measured.advance());
        for (int c = 0; c < 1000; c++) {
            assertEquals(uniform.x(c), measured.x(c), "column " + c);
            assertEquals(uniform.width(c), measured.width(c), "width " + c);
        }
        for (int px = -20; px < 8000; px++) {
            assertEquals(uniform.columnAt(px), measured.columnAt(px), "pixel " + px);
        }
        for (int scroll : new int[] { 0, 7, 8, 1000, 1003 }) {
            for (int c = 0; c < 100; c++) {
                assertEquals(uniform.scrolledBy(scroll).x(c), measured.scrolledBy(scroll).x(c), scroll + ", " + c);
            }
        }
    }

    /** Past the measured run a column drifts at most one pixel for each run's length of columns. */
    @Test
    void pastTheRunColumnsGoOnAtItsAverage() {
        int n = 64;
        ColumnStarts shortRun = ColumnStarts.measured(run(n, ColumnStartsTest::menlo));
        for (int c = 0; c < 20 * n; c++) {
            int drift = Math.abs(shortRun.x(c) - menlo(c));
            assertTrue(drift <= 1 + (c - n) / n || c <= n && drift == 0, "column " + c + ": " + drift + " px off");
        }
        for (int c = 4096; c < 8192; c++) {
            assertTrue(Math.abs(MENLO_12.x(c) - menlo(c)) <= 1, "column " + c);
        }
    }

    /**
     * The box under the cursor in an editor scrolled sideways (FloatingWindowsEndToEndTest's
     * column 249): each column of the scrolled view lies where the editor shows it, the text's x
     * less the scroll, whether the scroll stands on a column's first pixel or inside it.
     */
    @Test
    void aScrolledViewShowsEachColumnWhereTheEditorDoes() {
        ColumnStarts atColumn = MENLO_12.scrolledBy(1473);
        assertEquals(204, atColumn.first());
        assertEquals(0, atColumn.x(0));
        assertEquals(325, atColumn.x(45), "the text's 249, at 1798 − 1473");
        ColumnStarts insideColumn = MENLO_12.scrolledBy(1475);
        assertEquals(204, insideColumn.first(), "1475 lies in column 204's cell, 1473 to 1479");
        assertEquals(-2, insideColumn.x(0), "column 204 begins before the edge");
        assertEquals(323, insideColumn.x(45), "where StyledText shows column 249: 1798 − 1475");
        for (int scroll : new int[] { 0, 1, 1473, 1475, 14796, 30001 }) {
            ColumnStarts view = MENLO_12.scrolledBy(scroll);
            for (int c = 0; c < 300; c++) {
                assertEquals(MENLO_12.x(view.first() + c) - scroll, view.x(c), scroll + ", column " + c);
                assertEquals(c, view.columnAt(view.x(c)), scroll + ": the column at its first pixel");
                assertEquals(c, view.columnAt(view.x(c + 1) - 1), scroll + ": the column at its last pixel");
            }
            assertTrue(view.x(0) <= 0 && view.x(1) > 0, scroll + ": column 0 holds the edge");
        }
    }

    /**
     * Counted from a given column (Neovim's leftcol, where the editor stopped short of it): column
     * {@code c} is the text's {@code first + c}, still where the editor shows it.
     */
    @Test
    void aViewFromAGivenColumnCountsFromItAtTheEditorsPositions() {
        ColumnStarts view = MENLO_12.scrolledBy(1473, 205);
        assertEquals(205, view.first());
        assertEquals(325, view.x(44), "the text's 249, at 1798 − 1473");
        assertEquals(318, MENLO_12.scrolledBy(1473).x(44), "counted from the editor's 204: the text's 248");
        assertEquals(menlo(215) - menlo(205), view.width(10));
        for (int c = 0; c < 300; c++) {
            assertEquals(c, view.columnAt(view.x(c)), "the column at its first pixel: " + c);
        }
        assertEquals(MENLO_12.scrolledBy(1473).x(7), MENLO_12.scrolledBy(1473, 204).x(7),
                "from the column at the edge: the same as scrolledBy(pixel)");
    }

    @Test
    void aWidthIsTheTextsSpan() {
        assertEquals(577, MENLO_12.width(80));
        ColumnStarts view = MENLO_12.scrolledBy(1475);
        assertEquals(menlo(214) - menlo(204), view.width(10));
    }

    @Test
    void columnAtFindsTheCellHoldingAPixel() {
        for (int c = 0; c < 5000; c++) {
            assertEquals(c, MENLO_12.columnAt(MENLO_12.x(c)), "first pixel of " + c);
            assertEquals(c, MENLO_12.columnAt(MENLO_12.x(c + 1) - 1), "last pixel of " + c);
        }
        assertEquals(-1, MENLO_12.columnAt(-1), "before column 0");
    }

    @Test
    void aRunThatIsNoRunIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> ColumnStarts.measured(new int[] { 0 }));
        assertThrows(IllegalArgumentException.class, () -> ColumnStarts.measured(new int[] { 1, 8, 16 }));
        assertThrows(IllegalArgumentException.class, () -> ColumnStarts.measured(new int[] { 0, 8, 8 }));
        assertThrows(IllegalArgumentException.class, () -> ColumnStarts.measured(null));
        assertThrows(IllegalArgumentException.class, () -> ColumnStarts.uniform(0));
        assertThrows(IllegalArgumentException.class, () -> ColumnStarts.uniform(Double.NaN));
    }

    @Test
    void theMeasuredRunIsCopied() {
        int[] starts = { 0, 7, 14 };
        ColumnStarts columns = ColumnStarts.measured(starts);
        starts[1] = 100;
        assertEquals(7, columns.x(1));
    }
}
