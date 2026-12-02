// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * Where Neovim's cells lie in an editor: the one measure every part that draws or counts cells uses
 * (the grid canvases of floats, pages and the status row, the editor's size in columns, a mouse
 * click's cell), so that a float's column 80 is the text's column 80.
 *
 * <p>The width of a cell is the editor font's real advance, a {@code double}: the width the editor
 * gives one character in a line of text, which is fractional for most fonts on macOS (Menlo 12, the
 * default there: 7.225 points). Column {@code c} starts at {@code round(c × advance)}, never at
 * {@code c × round(advance)}: rounding each cell first adds the error up along the line. Example: with
 * 7.225 and the cells rounded to 7, column 80 sat at 560 points while the text's column 80 is at 578;
 * here it is at 578. On Linux and on Windows at 100 % the advance is a whole number, and both ways
 * agree.
 *
 * @param advance    one character's width in pixels (points on macOS), more than 0
 * @param lineHeight one line's height in pixels, at least 1
 */
public record CellMetrics(double advance, int lineHeight) {

    public CellMetrics {
        if (!(advance > 0) || lineHeight < 1) {
            throw new IllegalArgumentException("cell metrics " + advance + " × " + lineHeight);
        }
    }

    /** Where column {@code col} begins, in pixels from column 0. Example: 578 for column 80 at 7.225. */
    public int x(int col) {
        return (int) Math.round(col * advance);
    }

    /** The width of {@code cols} cells from column 0. */
    public int width(int cols) {
        return x(cols);
    }

    /** The width of column {@code col} itself: 7 or 8 pixels at 7.225, so that the next begins where it ends. */
    public int cellWidth(int col) {
        return x(col + 1) - x(col);
    }

    /**
     * The fewest whole pixels that hold {@code cols} whole cells, as {@link #columnsIn} counts them:
     * {@code ceil(cols × advance)}. Example: 73 for 10 at 7.225 (72.25), where {@link #width}'s 72
     * holds only 9. For a window's least width, one column ({@code editor/EditorSplits}).
     */
    public int holding(int cols) {
        // Less a hair, so that a product a double puts a little above a whole number (8 × 10 as
        // 80.00000000001) is not taken one pixel up.
        return (int) Math.ceil(cols * advance - 1e-9);
    }

    /**
     * A width that holds {@code cols} whole cells with half a cell to spare on either side: the
     * middle of the widths {@link #columnsIn} counts as {@code cols}, {@code floor((cols + 0.5) ×
     * advance)}. For a size Eclipse's layout makes from it ({@code N Ctrl-W |}), which can come out a
     * pixel off (its sash weights are whole numbers): one pixel either way always still holds
     * {@code cols}, two when the advance is 6 or more (every text font at a readable size; SWT counts
     * in points on HiDPI screens). Example: 75 for 10 at 7.225, where 73 to 79 hold 10; 644 for 80 at
     * 8, where 640 to 647 do. Eclipse then shows up to half a column past the last one Neovim counts,
     * as after a sash dragged by hand.
     */
    public int aimingAt(int cols) {
        return (int) Math.floor((cols + 0.5) * advance);
    }

    /** How many whole cells fit in {@code pixels}, at least 1. Example: 110 in 800 at 7.225. */
    public int columnsIn(int pixels) {
        return Math.max(1, (int) Math.floor(pixels / advance));
    }

    /**
     * The column the pixel {@code px} lies in: the one whose cell ({@link #x} of it up to that of the
     * next) holds it. Negative for a pixel before column 0.
     */
    public int columnAt(int px) {
        int col = (int) Math.floor(px / advance);
        while (x(col) > px) {
            col--;
        }
        while (x(col + 1) <= px) {
            col++;
        }
        return col;
    }
}
