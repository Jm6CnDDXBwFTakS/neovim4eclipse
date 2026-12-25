// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * The size of Neovim's screen (its UI "grid"), in cells, that makes Neovim's window show as many
 * lines and columns as the attached editor does (docs/design/VIEWPORT.md, 3.1).
 *
 * <p>Why the editor's size is not simply the grid's: Neovim's window is smaller than its screen.
 * The rows below it hold the status line ({@code 'laststatus'}), above it maybe a tab line or a
 * window bar; the columns on its left the line numbers, signs and fold column. The plug-in draws
 * none of these (Eclipse has its own), so the grid is made larger by exactly what they take, which
 * {@code LuaScripts.VIEWPORT} measures in Neovim as an {@link Overhead}. Example: an editor showing
 * 40 lines of 100 columns, with Neovim's default status line (1 row) and {@code set number} (4
 * columns: three digits and a space) needs a grid of 104 × 41; Neovim's window is then 100 × 40,
 * and {@code L} goes to the editor's last line.
 *
 * <p>The user's {@code 'number'}, {@code 'laststatus'} and the rest stay theirs: they are measured,
 * not turned off (VIEWPORT.md, section 1).
 *
 * @param columns the grid's width, at least 1
 * @param rows    the grid's height, at least 1
 */
public record ViewportSize(int columns, int rows) {

    /**
     * A leftcol (how far a window is scrolled sideways, in cells) that is not given: a report
     * without one, or a scroll that leaves the sideways scroll as it is (docs/design/VIEWPORT.md, 3.5).
     */
    public static final int NO_LEFTCOL = -1;

    /**
     * The leftcol of two scrolls in a row, the newer one's unless it gives none. Example: a scroll
     * bar dragged sideways to column 50, then down while Neovim was busy: the second scroll keeps
     * the 50, which Neovim would otherwise never get while the editor shows it.
     */
    public static int newerLeftCol(int older, int newer) {
        return newer >= 0 ? newer : older;
    }

    public ViewportSize {
        if (columns < 1 || rows < 1) {
            throw new IllegalArgumentException("a grid has at least 1 × 1 cells, not " + columns + " × " + rows);
        }
    }

    /**
     * What Neovim's screen has besides the window's text, read in Neovim:
     * {@code rows = &lines - winheight(0)} (status line, tab line, window bar, command line) and
     * {@code columns = getwininfo(win)[1].textoff} (number, sign and fold columns).
     */
    public record Overhead(int rows, int columns) {

        /** Nothing besides the window: the grid is the editor's size (before Neovim has answered). */
        public static final Overhead NONE = new Overhead(0, 0);

        public Overhead {
            if (rows < 0 || columns < 0) {
                throw new IllegalArgumentException("negative overhead: " + rows + " rows, " + columns + " columns");
            }
        }
    }

    /**
     * The fewest text rows Neovim's window is given, whatever the editor's height: two. With one,
     * Neovim shows an error for every editor opened: each editor's window is opened in a tabpage of its own
     * ({@code LuaScripts.WINDOWS}), and {@code nvim_open_tabpage} fails with {@code E36: Not enough
     * room} when the new window would get a single row beside its status line (checked on Neovim
     * 0.12.6; {@code windows_spec.lua}). Example: an editor being closed, or minimized, measures
     * 0 rows, which gave a screen of 2 rows (1 of text, 1 status line); the next editor opened
     * found no room for its window. (The window is there all the same, a little too small, and the
     * plug-in takes it; only the message is left.)
     */
    static final int MIN_TEXT_ROWS = 2;

    /**
     * The grid for an editor of {@code editorColumns} × {@code editorRows} cells. A tiny or
     * collapsed editor (0 rows while its part is minimized, or while it is closed) still gets at
     * least one column and {@link #MIN_TEXT_ROWS} rows of text, so Neovim always has a window to put
     * the cursor in, and room to open the next editor's window.
     */
    public static ViewportSize forEditor(int editorColumns, int editorRows, Overhead overhead) {
        return new ViewportSize(Math.max(1, editorColumns) + overhead.columns(),
                Math.max(MIN_TEXT_ROWS, editorRows) + overhead.rows());
    }

    /**
     * An editor's text area in cells, {@code {columns, rows}}: whole characters of {@code charWidth}
     * pixels across {@code widthPixels}, whole lines of {@code lineHeight} pixels down
     * {@code heightPixels} (a partly visible last line does not count, as in Vim). At least 1 × 1,
     * also before the font is measured (a width or height of 0). The pixels are the area inside the
     * widget's margins ({@code editor/ViewportFollower} subtracts them).
     *
     * <p>Example: 720 × 520 pixels of a font 9 pixels wide and 13 high are 80 columns and 40 rows; at
     * 525 pixels high the 41st line shows only in part and is not counted.
     */
    public static int[] editorCells(int widthPixels, int heightPixels, double charWidth, int lineHeight) {
        int columns = charWidth > 0 ? (int) Math.floor(widthPixels / charWidth) : 1;
        int rows = lineHeight > 0 ? heightPixels / lineHeight : 1;
        return new int[] { Math.max(1, columns), Math.max(1, rows) };
    }

    @Override
    public String toString() {
        return columns + "×" + rows;
    }
}
