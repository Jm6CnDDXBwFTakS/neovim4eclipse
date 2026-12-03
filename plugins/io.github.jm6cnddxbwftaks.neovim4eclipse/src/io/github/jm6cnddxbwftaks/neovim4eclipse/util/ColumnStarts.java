// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.Arrays;

/**
 * Where each column of a line of text begins, in pixels from the line's start: the positions the
 * editor's own text layout gives, measured once per font, so that a cell of Neovim's and the
 * character Eclipse draws in that column begin on the same pixel at any column.
 *
 * <h2>Why measured</h2>
 * {@code StyledText} draws column {@code c} where its text layout puts it, and that is not always
 * {@code round(c × advance)} for the advance a program can measure. On macOS the layout gives Menlo
 * 12 an advance of 7.2246 points and puts column {@code c} at the whole point below
 * {@code c × 7.2246}, while a run of 100 characters measures 723 points ({@code GC.textExtent}), an
 * advance of 7.23. Column 249 is then at 1798 in the text but at 1800 by arithmetic, and column 204
 * at 1473 but 1475: a box Neovim put under the cursor at column 249, in an editor scrolled sideways
 * to column 204, stood 2 points right of the caret. Measured, the editor's scroll and the box both
 * come from the text's own positions, and agree at every column.
 *
 * <p>The positions are measured on a run of ASCII characters ({@code editor/TextColumns}): every
 * column of a monospace font is as wide, and Neovim's cells are counted in such columns. A
 * double-width character, a tab or a proportional font are outside that, as they were for the
 * arithmetic.
 *
 * <h2>Past the measured run</h2>
 * A column beyond the run (columns 0 to {@link #measured()}) continues from its end at the run's own
 * average advance, {@code starts[n] / n}: {@code starts[n] + round((c - n) × advance)}. That average
 * is within {@code 1 / n} of a pixel of the true advance, so the column drifts at most one pixel for
 * every {@code n} columns past the run's end (at {@code n} = 4096: one pixel by column 8192).
 *
 * <h2>Where whole numbers suffice</h2>
 * Where the layout's advance is a whole number of pixels (Linux, Windows at 100 %), the measured
 * positions are {@code c × advance}, and {@link #uniform} gives the same without measuring: the two
 * agree, and nothing changes there.
 *
 * <h2>Scrolled</h2>
 * {@link #scrolledBy} gives the columns as they lie in an editor scrolled sideways: column
 * {@code c} of the window is the text's column {@code first + c}, where {@code first} is the column
 * holding the scroll's first pixel, at {@code x(first + c) − pixel}: exactly where
 * {@code StyledText} shows it. This is the one place the scroll enters, so a float placed by these
 * columns and the editor scrolled by them read the same positions. Where Neovim's window starts
 * at another column than the editor's left edge (the editor could not scroll as far as Neovim's
 * leftcol), {@link #scrolledBy(int, int)} counts from Neovim's column, still at the editor's
 * positions.
 */
public final class ColumnStarts {

    /** Column starts measured, 0 to n ({@code starts[0]} is 0), or {@code null} for {@link #uniform}. */
    private final int[] starts;

    /** One column's width: the run's average where measured, else the given advance. */
    private final double advance;

    /** The text's column that is this view's column 0 ({@link #scrolledBy}), 0 unscrolled. */
    private final int first;

    /** The pixel of the text shown at the view's left edge ({@link #scrolledBy}), 0 unscrolled. */
    private final int pixel;

    private ColumnStarts(int[] starts, double advance, int first, int pixel) {
        this.starts = starts;
        this.advance = advance;
        this.first = first;
        this.pixel = pixel;
    }

    /**
     * Columns at {@code round(c × advance)}, without a measured run: where a layout gives no
     * increasing positions ({@code editor/TextColumns}' fallback), and for tests. A font whose layout
     * gives whole pixels is measured too, and comes out the same.
     *
     * @param advance one column's width, more than 0
     */
    public static ColumnStarts uniform(double advance) {
        if (!(advance > 0) || Double.isInfinite(advance)) {
            throw new IllegalArgumentException("advance " + advance);
        }
        return new ColumnStarts(null, advance, 0, 0);
    }

    /**
     * Columns at the measured positions {@code starts} (where column {@code c} of a run of
     * characters begins, {@code c} from 0 to {@code starts.length − 1}: the last is where the run
     * ends), and past them at the run's average advance.
     *
     * @param starts at least two positions, from 0, each larger than the one before
     * @throws IllegalArgumentException for fewer than two positions, a first one other than 0, or
     *                                  one not larger than the one before
     */
    public static ColumnStarts measured(int[] starts) {
        if (starts == null || starts.length < 2 || starts[0] != 0) {
            throw new IllegalArgumentException("column starts " + Arrays.toString(starts));
        }
        for (int i = 1; i < starts.length; i++) {
            if (starts[i] <= starts[i - 1]) {
                throw new IllegalArgumentException("column " + i + " starts at " + starts[i] + ", column "
                        + (i - 1) + " at " + starts[i - 1]);
            }
        }
        int n = starts.length - 1;
        return new ColumnStarts(starts.clone(), starts[n] / (double) n, 0, 0);
    }

    /** One column's width: the measured run's average, or the advance given to {@link #uniform}. */
    public double advance() {
        return advance;
    }

    /** The last column measured ({@code n}), 0 for {@link #uniform}. */
    public int measured() {
        return starts == null ? 0 : starts.length - 1;
    }

    /**
     * Where column {@code col} of this view begins, in pixels from its left edge. Unscrolled, from
     * the line's start: 0 for column 0. Scrolled ({@link #scrolledBy}), the text's column
     * {@code first + col} less the scroll, which is at most 0 for column 0 (a column cut by the
     * edge begins before it).
     */
    public int x(int col) {
        return start(first + col) - pixel;
    }

    /**
     * The width of {@code cols} columns from this view's column 0. Example: 578 for 80 columns of
     * Menlo 12 from column 0 on macOS.
     */
    public int width(int cols) {
        return start(first + cols) - start(first);
    }

    /**
     * The view of these columns in an editor scrolled sideways to {@code scrollPixel} (the pixel of
     * the text at its left edge, {@code StyledText.getHorizontalPixel()}): its column 0 is the text's
     * column holding that pixel, and each column lies where the editor shows it. Example: Menlo 12
     * on macOS, scrolled to 1473, where the text's column 204 begins: column 0 is the text's 204, at
     * 0, and column 45, the text's 249 (at 1798), is at 325, where the caret is.
     *
     * @param scrollPixel 0 or more
     */
    public ColumnStarts scrolledBy(int scrollPixel) {
        int col = columnOf(Math.max(0, scrollPixel));
        return new ColumnStarts(starts, advance, Math.max(0, col), Math.max(0, scrollPixel));
    }

    /**
     * The view of these columns in an editor scrolled sideways to {@code scrollPixel}, counted from
     * the text's column {@code firstColumn} rather than from the column at the editor's left edge:
     * column {@code c} is the text's column {@code firstColumn + c}, still where the editor shows
     * it ({@code x(firstColumn + c) − scrollPixel}). For Neovim's window when its first column (its
     * leftcol) is not the editor's: where the longest line's end stops {@code StyledText} short of
     * Neovim's leftcol. Example: Menlo 12 on macOS, scrolled to 1473 (the text's column 204), with
     * Neovim's leftcol 205: Neovim's cursor on the text's column 249 is in its window's column 44,
     * and this view puts column 44 at 325 ({@code 1798 − 1473}), where the caret is.
     * {@link #scrolledBy(int)} would count from the text's column 204 and put column 44 (its 248) at
     * 318: a box under the cursor one column left of the caret. See docs/design/VIEWPORT.md, "Where
     * Eclipse cannot follow".
     *
     * @param scrollPixel 0 or more
     * @param firstColumn 0 or more: the text's column that is the view's column 0
     */
    public ColumnStarts scrolledBy(int scrollPixel, int firstColumn) {
        return new ColumnStarts(starts, advance, Math.max(0, firstColumn), Math.max(0, scrollPixel));
    }

    /** The text's column that is this view's column 0: 0 unscrolled. */
    public int first() {
        return first;
    }

    /**
     * The column of this view whose cell holds the pixel {@code px} (counted as {@link #x}): the one
     * whose start is at or before it and whose next column starts after it. Negative for a pixel
     * before the view's column 0 starts.
     */
    public int columnAt(int px) {
        return columnOf(px + pixel) - first;
    }

    /** The text's column whose cell holds the text's pixel {@code px}; negative before column 0. */
    private int columnOf(int px) {
        int col = (int) Math.floor(px / advance);
        while (start(col) > px) {
            col--;
        }
        while (start(col + 1) <= px) {
            col++;
        }
        return col;
    }

    /** Where the text's column {@code col} begins, from the line's start (negative columns go on back). */
    private int start(int col) {
        if (starts == null) {
            return (int) Math.round(col * advance);
        }
        int n = starts.length - 1;
        if (col >= 0 && col <= n) {
            return starts[col];
        }
        if (col > n) {
            return starts[n] + (int) Math.round((col - n) * advance);
        }
        return (int) Math.round(col * advance); // before the line: only for columnAt's walk
    }

    @Override
    public String toString() {
        return (starts == null ? "uniform " : "measured to " + measured() + ", ") + advance
                + (first == 0 && pixel == 0 ? "" : ", scrolled to column " + first + " at " + pixel);
    }
}
