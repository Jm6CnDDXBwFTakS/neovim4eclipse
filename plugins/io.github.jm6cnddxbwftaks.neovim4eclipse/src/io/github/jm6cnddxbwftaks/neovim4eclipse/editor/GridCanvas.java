// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.graphics.TextLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CellMetrics;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridEvent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;

/**
 * Paints one of Neovim's window grids ({@link GridSnapshot}) the way a terminal would: a cell per
 * character, in the editor's font, each cell as wide as the font's average character and as high as
 * the editor's line. Used for the command-line window ({@link NeovimWindowPanel}) and for floating
 * windows ({@link FloatingWindows}).
 *
 * <h2>Colors</h2>
 * A cell's colors come from its highlight ({@link GridSnapshot#colors}): Neovim's colors where its
 * highlight group sets them (syntax, titles, the visual selection), the editor's own text and
 * background colors where it leaves them to the default. Bold and italic use the editor's font in
 * that style; underline and strikethrough are drawn as lines.
 *
 * <h2>Text</h2>
 * Drawn a word at a time ({@link GridSnapshot#runEnd}) where each character then still lies in its
 * column, else a character at a time, each at its column. Two checks decide, since a word drawn at
 * once follows the font's widths, not the cells': every character of the font is as wide as a cell
 * ({@link TextColumns#even}, once per font), and this word is as wide as its cells, measured with the
 * {@code GC} that draws it. The second finds what the first cannot: a monospaced font that draws
 * {@code fi} as one sign a single cell wide (Nimbus Mono PS), and a zoom that changed since the font
 * was measured (an editor moved to another screen on Windows).
 *
 * <p>Why words: on macOS SWT makes a text layout of its own ({@code NSLayoutManager}) for each single
 * character it draws and keeps only 20 per {@code GC}; a longer string uses one the {@code GC} keeps.
 * A row drawn by the character made one for nearly every cell, and making and freeing them took a
 * quarter of the UI thread's time in the UI tests. In a font with ligatures a word's signs can join
 * ({@code !=} in Fira Code).
 *
 * <p>A character the font does not have (an emoji, a Thai letter) comes from another font. macOS would
 * put it on that font's baseline, an emoji 3 to 5 pixels below the letters beside it and cut off at the
 * bottom of the last row, so there it is drawn on the editor font's baseline ({@link BaselineText}).
 * The rows keep the height of the editor's lines, so what reaches higher over the baseline than the
 * font's own letters, such as a Thai letter with two marks above it, goes into the row above, and on the
 * first row its top is cut off; a mark far below a letter can still lose a pixel on the last row.
 *
 * <h2>The cursor</h2>
 * Neovim's cursor, when it is on this grid, is a block (the cell in reversed colors), or a thin bar
 * at the cell's left edge in Insert mode ({@link #setInsertCursor}), as Neovim's own default
 * {@code 'guicursor'} draws it.
 *
 * <p>UI thread only. Paints all of itself ({@code SWT.NO_BACKGROUND}, double-buffered against
 * flicker).
 */
final class GridCanvas extends Canvas {

    /** Width of the Insert-mode cursor bar, in pixels. */
    static final int BAR_WIDTH = 2;

    /**
     * Where the canvas takes its font, colors and line height from. Example: the editor's
     * {@code StyledText} for the command-line window ({@link #of(StyledText)}); a page editor,
     * which has no editor of its own, gives the text font and the editor colors it took last.
     */
    interface Look {
        /** The font cells are drawn in, plain; bold and italic are made from it. */
        Font font();

        /** The default text color, {@code 0xRRGGBB}: a highlight that sets none takes it. */
        int foreground();

        /** The default background, {@code 0xRRGGBB}. */
        int background();

        /** One cell's height in pixels. */
        int lineHeight();
    }

    /** The look of an editor: its font, colors and line height, read at each paint. */
    static Look of(StyledText host) {
        return new Look() {
            @Override
            public Font font() {
                return host.getFont();
            }

            @Override
            public int foreground() {
                return rgbOf(host.getForeground());
            }

            @Override
            public int background() {
                return rgbOf(OverlayFrame.intendedBackground(host));
            }

            @Override
            public int lineHeight() {
                return host.getLineHeight();
            }
        };
    }

    /**
     * The look of whatever {@code host} an overlay is drawn over: a text editor's
     * ({@link #of(StyledText)}), or a page's grid canvas, whose look a float over the page takes.
     */
    static Look lookOf(Canvas host) {
        if (host instanceof GridCanvas grid) {
            return grid.look;
        }
        if (host instanceof StyledText text) {
            return of(text);
        }
        throw new IllegalArgumentException("no look for " + host);
    }

    private final Look look;
    private GridSnapshot grid;
    private boolean insertCursor;
    private Font bold;
    private Font italic;
    private Font boldItalic;
    private Font fontOfStyles; // the host font the styled ones were made from

    GridCanvas(Composite parent, StyledText host) {
        this(parent, host, SWT.NONE);
    }

    /**
     * @param style more SWT style bits for the canvas. Example: {@code SWT.NO_FOCUS} for a floating
     *              window ({@link FloatingWindows}), so a click on it leaves the keyboard focus in
     *              the editor.
     */
    GridCanvas(Composite parent, StyledText host, int style) {
        this(parent, of(host), style);
    }

    /** A canvas with a look of its own, not an editor's ({@link Look}). */
    GridCanvas(Composite parent, Look look, int style) {
        super(parent, SWT.NO_BACKGROUND | SWT.DOUBLE_BUFFERED | style);
        this.look = look;
        addPaintListener(e -> paint(e.gc));
        addDisposeListener(e -> disposeFonts());
    }

    /** Shows {@code snapshot} (a new state of the grid), redrawn at once. */
    void show(GridSnapshot snapshot) {
        grid = snapshot;
        redraw();
    }

    /** Whether the cursor is drawn as Insert mode's bar instead of a block. */
    void setInsertCursor(boolean insert) {
        if (insert != insertCursor) {
            insertCursor = insert;
            redraw();
        }
    }

    GridSnapshot grid() {
        return grid;
    }

    /** Whether the cursor is drawn as a bar ({@link #setInsertCursor}); for tests. */
    boolean isInsertCursor() {
        return insertCursor;
    }

    /**
     * Where the cells lie ({@link CellMetrics}): the editor font's columns as its text layout puts
     * them, measured once per font ({@link TextColumns}), and the editor's line height.
     */
    CellMetrics metrics() {
        return TextColumns.cells(look.font(), cellHeight());
    }

    /** Where column {@code col} begins on the canvas ({@link CellMetrics#x}). */
    int cellX(int col) {
        return metrics().x(col);
    }

    /** Characters measured for {@link #advanceOf}: enough that one pixel of rounding is 0.01 of a cell. */
    private static final int ADVANCE_SAMPLE = 100;

    /**
     * The width {@code font} gives one character, as a {@code double}: the extent of a run of
     * characters over their number. Only where the text layout gives no column positions
     * ({@link TextColumns}, which measures the columns themselves): the extent is a whole number of
     * pixels, so on macOS it comes out a little wide (Menlo 12: 723 points for 100 characters, 7.23,
     * where the layout's advance is 7.2246). Example: 8.0 for DejaVu Sans Mono 10 on Linux at 96 dpi.
     */
    static double advanceOf(GC gc, Font font) {
        gc.setFont(font);
        double measured = gc.textExtent("0".repeat(ADVANCE_SAMPLE)).x / (double) ADVANCE_SAMPLE;
        return measured > 0 ? measured : Math.max(1, gc.getFontMetrics().getAverageCharacterWidth());
    }

    /**
     * The grid cell under point ({@code x}, {@code y}) of the canvas, as {row, column}, kept inside the
     * grid (a drag past its edge stays on the last row or column, as in a terminal), or {@code null}
     * before the grid is drawn.
     */
    int[] cellAt(int x, int y) {
        if (grid == null || grid.width() < 1 || grid.height() < 1) {
            return null;
        }
        int row = Math.clamp(Math.floorDiv(y, cellHeight()), 0, grid.height() - 1);
        int col = Math.clamp(metrics().columnAt(x), 0, grid.width() - 1);
        return new int[] { row, col };
    }

    /** The cell Neovim's cursor is on, in the canvas's coordinates; {@code null} when it is not on this grid. */
    Rectangle cursorCell() {
        if (grid == null || grid.cursorRow() < 0) {
            return null;
        }
        int col = grid.cursorCol();
        return new Rectangle(cellX(col), grid.cursorRow() * cellHeight(), metrics().cellWidth(col), cellHeight());
    }

    /** One cell's height: the editor's line height. */
    int cellHeight() {
        return Math.max(1, look.lineHeight());
    }

    /** The size that shows every cell of the grid; one cell when there is none yet. */
    Point gridSize() {
        int columns = grid == null ? 1 : Math.max(1, grid.width());
        int rows = grid == null ? 1 : Math.max(1, grid.height());
        return new Point(metrics().width(columns), rows * cellHeight());
    }

    /**
     * Paints the grid into {@code gc}: background first, then the text by the word, then the cursor.
     * Package-visible for the pixel tests, which paint into an image.
     */
    void paint(GC gc) {
        BaselineText text = new BaselineText(gc);
        try {
            paint(gc, text);
        } finally {
            text.dispose();
        }
    }

    private void paint(GC gc, BaselineText onBaseline) {
        Point size = getSize();
        int editorFg = look.foreground();
        int editorBg = look.background();
        gc.setBackground(color(editorBg));
        gc.fillRectangle(0, 0, Math.max(size.x, 1), Math.max(size.y, 1));
        if (grid == null) {
            return;
        }
        CellMetrics cells = metrics();
        int h = cellHeight();
        gc.setFont(look.font());
        int ascentShift = Math.max(0, (h - gc.getFontMetrics().getHeight()) / 2); // text centered in the line
        // Only the cells that show: a floating window can be far larger than the editor that cuts it off.
        int rows = Math.min(grid.height(), size.y / h + 1);
        int columns = Math.min(grid.width(), cells.columnAt(size.x) + 1);
        Map<Font, Boolean> even = new HashMap<>(); // of the styles this paint uses
        // Each row in two passes, the backgrounds and then the text: a character can be wider than
        // its cell (a double-width one, whose second cell holds "", or an icon from a fallback font,
        // which Neovim counts as one cell and which-key follows with a blank), and painted cell by
        // cell, the next cell's background would cover the part that reaches into it.
        for (int row = 0; row < rows; row++) {
            int y = row * h;
            for (int col = 0; col < columns; col++) {
                int bg = cellColors(row, col, editorFg, editorBg)[1];
                if (bg != editorBg || isBlockCursor(row, col)) {
                    gc.setBackground(color(bg));
                    gc.fillRectangle(cells.x(col), y, cells.cellWidth(col), h);
                }
            }
            for (int col = 0, end; col < columns; col = end) {
                end = col + 1;
                String text = grid.textAt(row, col);
                if (text.isEmpty() || text.isBlank()) {
                    continue; // blank, or the right half of a double-width character drawn before
                }
                GridEvent.HlAttr attr = grid.attr(grid.hlAt(row, col));
                Font font = fontFor(attr.bold(), attr.italic());
                gc.setFont(font);
                int x = cells.x(col);
                // A word at a time where the font allows it (see the class comment, "Text").
                if (even.computeIfAbsent(font, f -> TextColumns.even(f, look.font()))) {
                    int wordEnd = grid.runEnd(row, col, Math.min(columns, col + TextColumns.EVEN_RUN));
                    String word = grid.text(row, col, wordEnd);
                    if (word.length() == 1 || Math.abs(gc.stringExtent(word).x - (cells.x(wordEnd) - x)) <= 1) {
                        end = wordEnd;
                        text = word;
                    }
                }
                int right = cells.x(end) - 1;
                gc.setForeground(color(cellColors(row, col, editorFg, editorBg)[0]));
                onBaseline.draw(text, x, y + ascentShift);
                if (attr.underline()) {
                    gc.drawLine(x, y + h - 1, right, y + h - 1);
                }
                if (attr.strikethrough()) {
                    gc.drawLine(x, y + h / 2, right, y + h / 2);
                }
            }
        }
        if (insertCursor && grid.cursorRow() >= 0 && grid.cursorRow() < grid.height() && grid.cursorCol() < grid.width()) {
            // (Within the grid: Neovim's cursor can be past it for a moment, a grid shrunk after the
            // cursor was put; hlAt would read another row's cell, or past the end.)
            int[] colors = grid.colors(grid.hlAt(grid.cursorRow(), grid.cursorCol()), editorFg, editorBg);
            gc.setBackground(color(colors[0]));
            gc.fillRectangle(cells.x(grid.cursorCol()), grid.cursorRow() * h, BAR_WIDTH, h);
        }
    }

    /** Whether cell ({@code row}, {@code col}) is under the block cursor (not Insert mode's bar). */
    private boolean isBlockCursor(int row, int col) {
        return row == grid.cursorRow() && col == grid.cursorCol() && !insertCursor;
    }

    /** A cell's {text color, background}: its highlight's, swapped under the block cursor. */
    private int[] cellColors(int row, int col, int editorFg, int editorBg) {
        int[] colors = grid.colors(grid.hlAt(row, col), editorFg, editorBg);
        return isBlockCursor(row, col) ? new int[] { colors[1], colors[0] } : colors;
    }

    private Font fontFor(boolean isBold, boolean isItalic) {
        Font base = look.font();
        if (!isBold && !isItalic) {
            return base;
        }
        if (fontOfStyles != base) {
            disposeFonts();
            fontOfStyles = base;
        }
        if (isBold && isItalic) {
            return boldItalic != null ? boldItalic : (boldItalic = styled(base, SWT.BOLD | SWT.ITALIC));
        }
        if (isBold) {
            return bold != null ? bold : (bold = styled(base, SWT.BOLD));
        }
        return italic != null ? italic : (italic = styled(base, SWT.ITALIC));
    }

    private Font styled(Font base, int style) {
        FontData[] data = base.getFontData();
        for (FontData d : data) {
            d.setStyle(d.getStyle() | style);
        }
        return new Font(getDisplay(), data);
    }

    private void disposeFonts() {
        for (Font f : new Font[] { bold, italic, boldItalic }) {
            if (f != null && !f.isDisposed()) {
                f.dispose();
            }
        }
        bold = null;
        italic = null;
        boldItalic = null;
    }

    /**
     * Draws text so that characters of other fonts stand on the same baseline as the {@link GC}'s own
     * font's: in a {@link TextLayout} whose line has that font's metrics, whatever is in it
     * ({@link TextLayout#setFixedLineMetrics}). Without that, a line that holds only an emoji is as high
     * as the emoji font wants, with its baseline lower down.
     *
     * <p>Only on macOS, where {@code GC.drawString} puts such text at the wrong height, and only for a cell
     * that is not plain ASCII: words are drawn with {@code drawString}, as everywhere else. Each
     * character keeps its layout until the paint ends, since laying text out takes about ten times as
     * long as drawing it, and a window's border repeats a few characters over and over. Use:
     * {@link #draw} for each cell or word, with the font set in the {@code GC}, then {@link #dispose}.
     */
    private static final class BaselineText {

        private static final boolean MAC = "cocoa".equals(SWT.getPlatform());

        private final GC gc;
        private final Map<StyledCell, TextLayout> layouts = new HashMap<>(); // empty in most paints

        /** What a layout is made for: a cell's text in one of the fonts (plain, bold, italic). */
        private record StyledCell(Font font, String text) {
        }

        BaselineText(GC gc) {
            this.gc = gc;
        }

        /** Draws {@code text}, one cell's or a word of plain characters, with its line's top at {@code y}. */
        void draw(String text, int x, int y) {
            if (!MAC || isAscii(text)) {
                gc.drawString(text, x, y, true);
                return;
            }
            layouts.computeIfAbsent(new StyledCell(gc.getFont(), text), this::layout).draw(gc, x, y);
        }

        private TextLayout layout(StyledCell cell) {
            TextLayout layout = new TextLayout(gc.getDevice());
            layout.setFont(cell.font());
            layout.setFixedLineMetrics(gc.getFontMetrics());
            layout.setText(cell.text());
            return layout;
        }

        /** Whether {@code text} has only ASCII characters, which every text font has itself. */
        private static boolean isAscii(String text) {
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) > '~') {
                    return false;
                }
            }
            return true;
        }

        void dispose() {
            layouts.values().forEach(TextLayout::dispose);
        }
    }

    /** SWT 4.17+: a {@link Color} from RGB values holds no system resource and needs no dispose. */
    static Color color(int rgb) {
        return new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
    }

    private static int rgbOf(Color color) {
        return (color.getRed() << 16) | (color.getGreen() << 8) | color.getBlue();
    }
}
