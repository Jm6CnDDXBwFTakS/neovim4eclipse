// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * Where a floating window of Neovim goes in the editor, in pixels.
 *
 * <h2>The rule</h2>
 * One rule for every float but the command-line window's own (below): the row and column Neovim worked out for it, counted from the editor's
 * window ({@link FloatWindow}), placed on Eclipse's cells ({@link CellMetrics}: column {@code c}
 * where the editor's text layout puts it, row {@code r} at {@code r × the line height}). Neovim's
 * window has the editor's rows and columns ({@code LuaScripts.VIEWPORT}), so a cell of Neovim's is a
 * cell of the editor's.
 *
 * <p>Three corrections, because the editor is measured in pixels and its last row and column are
 * seldom whole:
 * <ul>
 *   <li>A float that reaches the window's last row sits on the editor's bottom edge; one that
 *       reaches its last column, on the right edge. Example: a panel of key hints across the
 *       bottom, 5 rows, in an editor 460 pixels high with rows of 19: by rows it would end at
 *       pixel 437 and leave a strip of text showing under it; it ends at 460.</li>
 *   <li>Any other float that would stick out is moved back in, as far as it fits. One larger than
 *       the editor keeps its top left corner in view; the rest is cut off by the editor's
 *       edges.</li>
 *   <li>ui2's windows and the {@code :} line's list ({@link FloatWindow#fromBottom}) are counted
 *       from the bottom edge, as the status line and the command line under the text are
 *       ({@code editor/StatusLineRow}): they lie on those rows or right above them. Example: rows
 *       of 17 pixels in an editor 407 high, the status line on pixels 390 to 406; ui2's message
 *       right above it begins at 373, not at row 21's 357, which leaves a strip of text between.
 *       One from the first row that fits stays at the top; one that does not (the {@code :} line's
 *       list filling every row above the line) ends on the line's top, and its top row is cut,
 *       rather than its bottom row lying over the line.</li>
 *   <li>Before the edge and moved-back-in rules (for a window not counted from the bottom): a
 *       float that begins at the window's first row or column stays there,
 *       whatever its other end does. Example: the same panel is as wide as Neovim's screen, 80 cells of 10 pixels in
 *       an editor 805 pixels wide. Put on the right edge it would begin at pixel 5, and the
 *       editor's text would show in the strip left of it; it begins at 0, and the 5 pixels that
 *       belong to no whole cell stay at the right, where the lines seldom reach.</li>
 * </ul>
 *
 * <p>Columns count from Neovim's window's first shown column, and so do the editor's: the two
 * scroll sideways together (docs/design/VIEWPORT.md, 3.5), so column {@code c} of Neovim's window
 * is the text's column {@code first + c}, where {@code first} is the column at the editor's left
 * edge. The caller passes the cells as the scrolled editor shows them
 * ({@link CellMetrics#scrolledBy}): column {@code c} at the text layout's x of column
 * {@code first + c} less the scroll, exactly where {@code StyledText} draws that character. Example:
 * Menlo 12 on macOS, scrolled to 1473 (where column 204 begins), a box under the cursor at
 * Neovim's column 45 stands at the text's column 249, 1798 − 1473 = 325 points from the text's left
 * edge, under the caret; by {@code round(c × 7.23)}, the advance a run's extent gives, it stood 2
 * points to the right. A float at the window's column 0 keeps the text's left edge (the first-column
 * rule above), also when the edge cuts that column and the column begins a little before it.
 *
 * <h2>The text's margins</h2>
 * Eclipse's text does not begin at the widget's edge: {@code StyledText} keeps margins around it
 * (a left margin of 2 pixels in Eclipse's text editors), and Neovim's window has the columns and
 * rows inside them ({@code ViewportFollower.cells}). So a float is placed in the text area
 * ({@link Margins}): column {@code c} at {@code left + cells.x(c)}, row {@code r} at
 * {@code top + r × the line height}, and the edges of the rules above are the text area's. Example:
 * a completion list under column 4 of 10-pixel cells, with a left margin of 2, begins at pixel 42,
 * under the character, not at 40, 2 pixels to its left. ui2's windows and the {@code :} line's list
 * ({@link FloatWindow#fromBottom}) are the exception: they lie on the status line's and the
 * command line's rows, which are drawn across the whole client area from its left edge
 * ({@code editor/StatusLineRow}), so they keep the client area.
 *
 * <h2>Floats of the command-line window</h2>
 * The editor draws the command-line window ({@code q:}) in a panel that ends on the command line's
 * top ({@code editor/NeovimWindowPanel}), not at Neovim's rows: Neovim counts a status line below
 * it, which the panel does not draw, and the editor has a part of a row Neovim does not count. So
 * the panel lies up to two rows lower than Neovim's window, and a float that hangs on that window
 * ({@link FloatWindow#commandWindow}) is placed by the panel instead ({@link #placeOver}). Example:
 * a list under the window's first line, placed by Neovim's rows, covered the line being typed.
 *
 * <p>Not corrected: a row of Eclipse's that is higher than a line (a code mining above it) or a
 * line Eclipse wraps at another character than Neovim. A float anchored to a text position can
 * then sit a row off.
 */
public final class FloatPlacement {

    /** A rectangle in the editor's client area, in pixels. */
    public record Box(int x, int y, int width, int height) {
    }

    /**
     * The widget's margins around its text, in pixels ({@code StyledText.getLeftMargin()} and its
     * like): the text area is the client area less these. The bottom one is left out on purpose:
     * the status line's row is drawn in it ({@code editor/StatusLineRow}), and a float that reaches
     * the window's last row sits on the client area's bottom edge, as it did before margins counted.
     */
    public record Margins(int left, int top, int right) {
        /** No margins: a host whose cells start at its edge (a page editor's canvas). */
        public static final Margins NONE = new Margins(0, 0, 0);
    }

    private FloatPlacement() {
    }

    /**
     * The rectangle of {@code window} in an area without margins: its cells start at its top left
     * corner.
     *
     * @param cells      where the cells lie ({@link CellMetrics}): column {@code c} begins at
     *                   {@code cells.x(c)}, as the text's column {@code c} does
     * @param areaWidth  the editor's client area
     * @param areaHeight likewise
     */
    public static Box place(FloatWindow window, CellMetrics cells, int areaWidth, int areaHeight) {
        return place(window, cells, areaWidth, areaHeight, Margins.NONE);
    }

    /**
     * The rectangle of {@code window} in a client area whose text lies inside {@code margins}
     * (see "The text's margins" above).
     *
     * @param cells      where the cells lie ({@link CellMetrics}), counted from the text area's
     *                   left edge
     * @param areaWidth  the editor's client area, margins included
     * @param areaHeight likewise
     * @param margins    the widget's margins around its text
     */
    public static Box place(FloatWindow window, CellMetrics cells, int areaWidth, int areaHeight, Margins margins) {
        if (window.fromBottom()) {
            return placeIn(window, cells, areaWidth, areaHeight);
        }
        int textWidth = Math.max(0, areaWidth - margins.left() - margins.right());
        int textHeight = Math.max(0, areaHeight - margins.top());
        Box box = placeIn(window, cells, textWidth, textHeight);
        return new Box(margins.left() + box.x(), margins.top() + box.y(), box.width(), box.height());
    }

    /**
     * The rectangle of {@code window}, which hangs on the command-line window
     * ({@link FloatWindow#commandWindow}), when that window's first cell is drawn at
     * ({@code left}, {@code top}): as many rows and columns from it as in Neovim, and moved back
     * into the client area where it would stick out. Example: lines of 17 pixels, the panel's
     * first cell at (4, 270), a list one row under it: at 287.
     *
     * <p>A list Neovim ends on the window's status line, which the panel does not draw, reaches
     * onto the command line's row; it is not moved up, where it would cover the line being typed.
     *
     * @param cells the panel's cells, which never scroll sideways with the editor
     */
    public static Box placeOver(FloatWindow window, CellMetrics cells, int left, int top, int areaWidth, int areaHeight) {
        int width = cells.width(window.grid().width());
        int height = window.grid().height() * cells.lineHeight();
        int col = window.col() - window.commandWindow().col();
        int x = left + (col < 0 ? -cells.x(-col) : cells.x(col));
        int y = top + (window.row() - window.commandWindow().row()) * cells.lineHeight();
        return new Box(Math.max(0, Math.min(areaWidth - width, x)), Math.max(0, Math.min(areaHeight - height, y)), width, height);
    }

    /** {@link #place} in an area whose cells start at its top left corner. */
    private static Box placeIn(FloatWindow window, CellMetrics cells, int areaWidth, int areaHeight) {
        int columns = window.grid().width();
        int rows = window.grid().height();
        int cellHeight = cells.lineHeight();
        int width = cells.width(columns);
        int height = rows * cellHeight;
        int x = along(window.col(), columns, window.hostCols(), cells.x(Math.max(0, window.col())), width, areaWidth);
        int y;
        if (window.fromBottom() && window.hostRows() > 0) {
            int up = areaHeight - (window.hostRows() - window.row()) * cellHeight;
            // From the first row (or above it: lifted with 'cmdheight' 0), a window as high as
            // every row above the line ends on the line's top, its top row cut if the editor has
            // no whole row for it; one that fits starts at the top as any other does.
            y = window.row() <= 0 ? Math.min(0, up) : Math.max(0, Math.min(areaHeight - height, up));
        } else {
            y = along(window.row(), rows, window.hostRows(), Math.max(0, window.row()) * cellHeight, height, areaHeight);
        }
        return new Box(x, y, width, height);
    }

    /**
     * One axis: {@code start} cells in, unless the float reaches the window's last cell (then at
     * the far edge) or sticks out (then moved back in); never before the near edge, and one that
     * begins at the near edge stays on it.
     */
    private static int along(int start, int cells, int hostCells, int startPixels, int size, int area) {
        if (start <= 0) {
            return 0;
        }
        int at = startPixels;
        boolean reachesEnd = hostCells > 0 && start + cells >= hostCells;
        if (reachesEnd || at + size > area) {
            at = area - size;
        }
        return Math.max(0, at);
    }
}
