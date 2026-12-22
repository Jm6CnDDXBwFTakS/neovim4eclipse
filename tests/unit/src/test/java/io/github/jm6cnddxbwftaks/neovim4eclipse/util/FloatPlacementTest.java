// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatPlacement.Box;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatPlacement.Margins;

/**
 * Where a floating window goes in the editor: cells of 10x20 pixels in an editor of 805x470, whose
 * Neovim window has 80 columns and 23 rows (the last 5 and 10 pixels belong to no whole cell).
 */
class FloatPlacementTest {

    private static final int CELL_W = 10;
    private static final int CELL_H = 20;
    /** The cells, at a whole advance as on Linux. */
    private static final CellMetrics CELLS = new CellMetrics(CELL_W, CELL_H);
    private static final int AREA_W = 805;
    private static final int AREA_H = 470;

    private static Box place(int columns, int rows, int row, int col) {
        GridSnapshot grid = new GridSnapshot(1002, columns, rows, Collections.nCopies(columns * rows, " "),
                new int[columns * rows], Map.of(), new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), -1, -1);
        return FloatPlacement.place(new FloatWindow(grid, row, col, 23, 80, 50), CELLS, AREA_W, AREA_H);
    }

    @Test
    void aFloatInTheMiddleGoesByItsCells() {
        assertEquals(new Box(40, 120, 140, 40), place(14, 2, 6, 4));
    }

    /**
     * which-key's panel: the screen's full width, the window's last 5 rows. On the bottom edge, and
     * from the left edge on: put on the right edge it would leave a strip of the editor's text
     * showing at its left.
     */
    @Test
    void aFloatThatReachesTheLastRowSitsOnTheBottomEdgeAndOneFromTheFirstColumnStaysLeft() {
        assertEquals(new Box(0, 370, 800, 100), place(80, 5, 18, 0));
    }

    /** A float as high as the window, from its first row: at the top, although it reaches the last row too. */
    @Test
    void aFloatFromTheFirstRowStaysAtTheTop() {
        assertEquals(new Box(645, 0, 160, 460), place(16, 23, 0, 64));
    }

    @Test
    void aFloatThatReachesTheLastColumnSitsOnTheRightEdge() {
        assertEquals(new Box(645, 0, 160, 80), place(16, 4, 0, 64));
    }

    /** Rows 20 and 21 of 23: not the last row, but Eclipse's area ends before row 22 would. */
    @Test
    void aFloatThatWouldStickOutIsMovedBackIn() {
        Box box = FloatPlacement.place(new FloatWindow(place0(14, 2), 20, 4, 0, 0, 50), CELLS, AREA_W, 430);
        assertEquals(new Box(40, 390, 140, 40), box);
    }

    /**
     * ui2's message window, one row right above the status line (rows 21, 22 of 23 are the status
     * line's and the command line's): counted from the bottom edge as those rows are, it ends where
     * the status line begins, 2 rows above the bottom (pixel 430), not at row 21's 440 minus the 10
     * pixels that belong to no whole row. A window not ui2's stays where its rows put it.
     */
    @Test
    void ui2sWindowsAreCountedFromTheBottomEdge() {
        GridSnapshot grid = place0(3, 1);
        assertEquals(new Box(775, 410, 30, 20),
                FloatPlacement.place(new FloatWindow(grid, 20, 77, 23, 80, 50, true), CELLS, AREA_W, AREA_H));
        assertEquals(new Box(775, 400, 30, 20),
                FloatPlacement.place(new FloatWindow(grid, 20, 77, 23, 80, 50, false), CELLS, AREA_W, AREA_H));
        assertEquals(new Box(0, 0, 800, 460), FloatPlacement.place(
                new FloatWindow(place0(80, 23), 0, 0, 23, 80, 50, true), CELLS, AREA_W, AREA_H),
                "ui2's pager from the first row stays at the top");
        // The : line's list with 'cmdheight' 0: lifted (row -1), as high as every row above the
        // line (23 rows of a host of 23 plus the line's). It ends on the line's top, the bottom
        // row's (450), its top row cut by the 10 pixels the editor has no whole row for.
        assertEquals(new Box(0, -10, 200, 460), FloatPlacement.place(
                new FloatWindow(place0(20, 23), -1, 0, 23, 80, 250, true), CELLS, AREA_W, AREA_H));
    }

    @Test
    void aFloatLargerThanTheEditorKeepsItsTopLeftCornerInView() {
        assertEquals(new Box(0, 0, 2000, 1200), place(200, 60, 0, 0));
    }

    @Test
    void aFloatAboveOrLeftOfTheWindowStartsAtTheEdge() {
        assertEquals(new Box(0, 0, 140, 40), place(14, 2, -1, -3));
    }

    /**
     * Inside the text's margins (left 2, top 5, right 3, as {@code StyledText} keeps them): a float
     * in the middle begins under its column of text, 2 pixels in; one that reaches the last column
     * ends at the text's right edge, not over the right margin; one from the first column begins at
     * the text's left edge. ui2's windows keep the client area, as the status line's row does.
     */
    @Test
    void aFloatLiesInsideTheTextsMarginsExceptUi2s() {
        FloatPlacement.Margins margins = new FloatPlacement.Margins(2, 5, 3);
        int width = AREA_W + 5;
        int height = AREA_H + 5;
        assertEquals(new Box(42, 125, 140, 40), FloatPlacement.place(
                new FloatWindow(place0(14, 2), 6, 4, 23, 80, 50), CELLS, width, height, margins));
        assertEquals(new Box(647, 5, 160, 80), FloatPlacement.place(
                new FloatWindow(place0(16, 4), 0, 64, 23, 80, 50), CELLS, width, height, margins));
        assertEquals(new Box(2, 375, 800, 100), FloatPlacement.place(
                new FloatWindow(place0(80, 5), 18, 0, 23, 80, 50), CELLS, width, height, margins));
        assertEquals(new Box(780, 415, 30, 20), FloatPlacement.place(
                new FloatWindow(place0(3, 1), 20, 77, 23, 80, 50, true), CELLS, width, height, margins));
    }

    /**
     * A float that hangs on the command-line window lies as many cells from where the panel draws
     * that window's first cell as from it in Neovim, whatever rows the editor's own floats go by.
     */
    @Test
    void aFloatOfTheCommandLineWindowIsPlacedByThePanel() {
        assertEquals(new Box(4 + 70, 270 + 20, 150, 60), over(15, 3, 15, 7), "a list one row under the first line");
        assertEquals(new Box(4 + 70, 270 + 6 * 20 - 200, 150, 200), over(15, 10, 10, 7), "ten rows above the last line");
        assertEquals(new Box(4 + 70, 470 - 60, 150, 60), over(15, 3, 23, 7), "no lower than the client area's bottom");
        assertEquals(new Box(4 + 70, 0, 150, 400), over(15, 20, -2, 7), "nor higher than its top");
        assertEquals(new Box(805 - 150, 290, 150, 60), over(15, 3, 15, 79), "nor past its right edge");
    }

    /** Placed over a command-line window from Neovim's row 14, its first cell drawn at (4, 270). */
    private static Box over(int columns, int rows, int row, int col) {
        return FloatPlacement.placeOver(new FloatWindow(place0(columns, rows), row, col, 23, 80, 100, false, -1,
                new FloatWindow.Cell(14, 0)), CELLS, 4, 270, AREA_W, AREA_H);
    }

    private static GridSnapshot place0(int columns, int rows) {
        return new GridSnapshot(1002, columns, rows, Collections.nCopies(columns * rows, " "), new int[columns * rows],
                Map.of(), new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), -1, -1);
    }

    /**
     * A font of fractional advance (macOS: Menlo 12, 7.225 points): a float at column 80 begins where
     * the text's column 80 does, 578, not at 80 cells rounded to 7 (560), and is as wide as its cells
     * there.
     */
    @Test
    void aFloatLiesOnTheTextsColumnsWithAFractionalAdvance() {
        CellMetrics menlo = new CellMetrics(7.225, 15);
        Box box = FloatPlacement.place(new FloatWindow(place0(10, 2), 3, 80, 40, 120, 50), menlo, 2000, 600);
        assertEquals(578, box.x());
        assertEquals(menlo.width(10), box.width());
    }

    /**
     * A box under the cursor in an editor scrolled sideways (FloatingWindowsEndToEndTest's column
     * 249, Menlo 12 on macOS, its columns as the text layout puts them: ColumnStartsTest): Neovim's
     * window column 45 is the text's column 249, and the box begins where the editor draws it, the
     * left margin of 2 plus 1798 less the scroll. Scrolled to column 204's first pixel (1473) that
     * is 327; scrolled to 1475, inside column 204's cell, 325, the caret's x either way.
     */
    @Test
    void aBoxUnderTheCursorStandsWhereTheScrolledEditorDrawsItsColumn() {
        int[] starts = new int[4097];
        for (int c = 0; c <= 4096; c++) {
            starts[c] = (int) Math.floor(c * 14796 / 2048.0);
        }
        CellMetrics menlo = new CellMetrics(ColumnStarts.measured(starts), 15);
        FloatWindow under = new FloatWindow(place0(8, 3), 1, 45, 40, 138, 50);
        Margins margins = new Margins(2, 0, 0);
        assertEquals(2 + 1798 - 1473, FloatPlacement.place(under, menlo.scrolledBy(1473), 1004, 600, margins).x());
        assertEquals(2 + 1798 - 1475, FloatPlacement.place(under, menlo.scrolledBy(1475), 1004, 600, margins).x());
        assertEquals(2 + 325, FloatPlacement.place(under, menlo, 1004, 600, margins).x(), "unscrolled: the text's column 45");
    }

}
