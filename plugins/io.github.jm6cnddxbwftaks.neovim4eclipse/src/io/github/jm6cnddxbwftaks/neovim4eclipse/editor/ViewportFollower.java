// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CellMetrics;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ColumnStarts;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewportSize;

/**
 * Keeps Neovim's window the size of the editor's text area, Neovim's {@code 'wrap'} the same as the
 * editor's word wrap, in both directions, and the editor scrolled to Neovim's top line and leftcol
 * (docs/design/VIEWPORT.md, 3.1, 3.2, 3.5 and D2). One per attached editor.
 *
 * <p><b>Size.</b> The text area is measured in cells: its width over the font's advance, the
 * average of its columns as the text layout puts them ({@link #cellAdvance}, the one measure of a
 * cell, {@code util/CellMetrics}), its height over the
 * line height ({@link #cells}). Example: 720 × 520 pixels of a font
 * 9 pixels wide and 13 high are 80 columns and 40 rows. The size is sent when it changes, which
 * catches a resized window or part, a new font (Ctrl+= zooms it) and word wrap toggled on or off
 * (the horizontal scroll bar comes or goes): both a {@code Resize} and every {@code Paint} measure,
 * which is cheap, since the character width is read once per font. The session adds what Neovim
 * draws besides the window (status line, number column) and resizes Neovim's screen.
 *
 * <p><b>Word wrap.</b> Eclipse's wins on attach ({@link #start}). Alt+Shift+Y in Eclipse (Cmd+Option+Y on macOS) is seen at
 * the next paint ({@code StyledText.getWordWrap()} changed) and sent to Neovim; a {@code :set wrap}
 * in Neovim comes back through {@link #onNeovimWrap}, which sets the editor's word wrap. Neither is
 * echoed: the value last agreed on is kept, and only a difference from it is sent. An editor that
 * cannot wrap ({@code AbstractTextEditor.isWordWrapSupported()} false) keeps its state, and Neovim
 * is told so. Block selection is no obstacle: Eclipse turns it off when word wrap goes on.
 *
 * <p><b>Top line.</b> Neovim decides where its window is scrolled ({@code Ctrl-E}, {@code zz},
 * {@code 'scrolloff'}, a jump), and the editor follows ({@link #onNeovimTopLine}), before the caret
 * moves: the caret then lands on a visible line, and Eclipse's own reveal does not scroll. Example:
 * the editor and Neovim show lines 1 to 20, and {@code 50G} scrolls Neovim's window to line 40; the
 * editor shows 40 to 59, then the caret goes to line 50. Without this, Eclipse would show 31 to 50
 * (its reveal scrolls as little as it can), and {@code H} would go to line 40, off the screen. On
 * attach it is the other way round ({@link #start}): Neovim's window is scrolled to the editor's top
 * line, which Neovim may change to keep its cursor visible; that answer comes back as a top line.
 *
 * <p><b>Scrolling in Eclipse</b> (the scroll bar, the wheel, Eclipse revealing a search hit) is seen
 * at the next paint: a top line other than the one last agreed with Neovim is sent
 * ({@link Neovim#sendScroll}), and Neovim drags its cursor into the new view as {@code Ctrl-E} does.
 * Without this the next key would scroll the editor back to Neovim's old view. Not echoed: a top
 * line from Neovim is the agreed one once applied, and the paint it causes then sends nothing.
 *
 * <p><b>Sideways</b> (only without word wrap; docs/design/VIEWPORT.md, 3.5), the same in cells:
 * Neovim's leftcol (its first text column, {@code winsaveview().leftcol}) comes with each top line,
 * and the editor scrolls to that column's first pixel ({@code CellMetrics.x}, the font's columns as
 * its text layout puts them: {@link TextColumns}), before the caret moves; a
 * sideways scroll of Eclipse's own (the scroll bar) goes to Neovim at the next paint, as the column
 * whose cell holds the editor's first pixel. Example, cells of 8 pixels: {@code 90|} on a long line
 * in an editor of 40 columns makes Neovim's leftcol 69, and the editor scrolls to pixel 552. That is
 * what keeps a float on the cursor ({@code relative = 'cursor'}) on the caret's cell: Neovim counts
 * its column from the leftcol, the editor draws it from its own first column.
 *
 * <p><b>Where Eclipse cannot follow.</b> {@code StyledText} scrolls only until the longest line's
 * end meets the right edge; Neovim scrolls further when it centers its cursor after a long jump
 * ({@code 90|} on a line of 100 in an editor of 40: Neovim 69, Eclipse at most 60). Eclipse's
 * column is then offered to Neovim ({@link Neovim#sendFit}), which takes it if its own check of the
 * cursor's column (with {@code 'sidescrolloff'}) leaves it there, and otherwise changes nothing and
 * reports nothing. A taken offer comes back as Eclipse's column, which ends the exchange; a refused
 * one is not repeated for the same leftcol of Neovim's (a later cursor report still carries it), so
 * the two never trade columns back and forth.
 *
 * <p>Why widget events and not Eclipse's word-wrap command: the widget is the one place every change
 * shows (the key, the menu, the toolbar button, {@code setWordWrap} from code), and the class needs
 * no workbench, so it is tested in {@code tests/swt}.
 *
 * <p>Not measured: lines made taller by code minings (Java editors' reference counts). Neovim then
 * believes in a row or two more than the editor shows there; {@code L} lands a line or two low.
 * UI thread only.
 */
final class ViewportFollower {

    /** What the follower sends to Neovim; the session's {@code ViewportPort} methods in the plug-in. */
    interface Neovim {
        /** The text area's size in cells ({@code ViewportPort.setEditorSizeAsync}). */
        void sendSize(int columns, int rows);

        /** The editor's word wrap ({@code ViewportPort.setWrapAsync}). */
        void sendWrap(boolean wrap);

        /**
         * The editor's top line, 1-based, and leftcol, on attach: Neovim keeps its cursor
         * ({@code ViewportPort.setTopLineAsync}).
         */
        void sendTopLine(int line1, int leftcol);

        /**
         * The user scrolled the editor to {@code line1} and {@code leftcol} ({@code ViewportSize.NO_LEFTCOL}
         * when it did not scroll sideways): Neovim drags its cursor along
         * ({@code ViewportPort.scrollToAsync}). Ignored while Eclipse types (Neovim's lines are
         * behind; Esc sends the view).
         */
        void sendScroll(int line1, int leftcol);

        /**
         * Eclipse stopped at {@code leftcol}, left of Neovim's: Neovim takes it if its cursor still
         * shows there ({@code ViewportPort.fitLeftColAsync}).
         */
        void sendFit(int leftcol);
    }

    /**
     * The editor around the widget. Lines are the document's, 0-based: where code is folded, the
     * widget's own line numbers leave the hidden lines out, so the editor converts
     * ({@code ITextViewer.getTopIndex} and {@code setTopIndex} do).
     */
    interface Editor {
        /** Sets the editor's word wrap ({@code ITextEditorExtension6.setWordWrap}). */
        void setWordWrap(boolean wrap);

        /** The document line at the top of the editor, 0-based. */
        int topLine();

        /** Scrolls the editor so that document line {@code line0} is at its top. */
        void setTopLine(int line0);
    }

    private final StyledText text;
    private final Neovim neovim;
    private final Editor editor;
    private final Listener listener = this::onWidgetEvent;

    /** The font {@link #columns} were measured for; a new font is measured again. */
    private Font measuredFont;
    /** Where the font's columns begin ({@link TextColumns}); {@code null} before the first measure. */
    private ColumnStarts columns;
    private double charWidth;
    /** The cells last sent, {@code {columns, rows}}; {@code null} before the first. */
    private int[] sent;
    /** The word wrap Eclipse and Neovim last agreed on. */
    private boolean wrap;
    private boolean started;
    /** The top line, 1-based, that Neovim and the editor last agreed on (sent or applied). */
    private int agreedTopLine;
    /** The leftcol (cells) Neovim and the editor last agreed on: the editor's, once applied or sent. */
    private int agreedLeftCol;
    /**
     * The leftcol of Neovim's for which Eclipse's column was last offered ({@link Neovim#sendFit});
     * {@code NO_LEFTCOL} for none, or once the two agree again. See the class comment, "Where
     * Eclipse cannot follow".
     */
    private int fittedFor = ViewportSize.NO_LEFTCOL;
    /**
     * Neovim's leftcol while the editor stopped short of it ({@code agreedLeftCol} smaller), else
     * {@code NO_LEFTCOL}: Neovim's window then begins at another text column than the editor's left
     * edge, and a float Neovim places in its window counts from that column ({@link #neovimLeftColAhead}).
     */
    private int neovimAhead = ViewportSize.NO_LEFTCOL;

    ViewportFollower(StyledText text, Neovim neovim, Editor editor) {
        this.text = text;
        this.neovim = neovim;
        this.editor = editor;
    }

    /**
     * Sends the editor's word wrap, size and top line, in that order (the top line Neovim can keep
     * depends on its window's height), then follows them. Call after the document push is queued, so
     * that Neovim's window shows this editor's buffer, with the cursor placed, when they arrive.
     */
    void start() {
        if (started || text.isDisposed()) {
            return;
        }
        started = true;
        wrap = text.getWordWrap();
        neovim.sendWrap(wrap);
        update();
        agreedTopLine = eclipseTopLine();
        agreedLeftCol = eclipseLeftCol();
        neovimAhead = ViewportSize.NO_LEFTCOL; // agreed: nothing kept from before a restart
        neovim.sendTopLine(agreedTopLine, agreedLeftCol);
        text.addListener(SWT.Resize, listener);
        text.addListener(SWT.Paint, listener);
    }

    /**
     * Sends the editor's size now, before the attach's document push is queued: Neovim's screen
     * then has the editor's rows when the push puts its cursor on the caret's line, and the view
     * Neovim makes for that cursor fits the editor. Without it a new Neovim placed the cursor in
     * its first screen ({@code NeovimConnection}'s 120 × 40), its window scrolled for 38 rows, the
     * editor followed, and Eclipse, revealing the caret in its fewer rows, scrolled the editor
     * once more on its own, which was then sent as the user's scroll and undid the attach's top
     * line. Example: a restart with lines 141 to 155 shown and the caret on 151 ended at 137 to
     * 151. {@link #start} sends nothing more when the size is the same. UI thread.
     */
    void sendSizeFirst() {
        if (!started && !text.isDisposed()) {
            update();
        }
    }

    /**
     * Sends the editor's size again, even when it did not change: a page had Neovim's screen
     * ({@code WindowPane}), sized to the page, and the code takes the focus back. UI thread.
     */
    void resendSize() {
        if (started && !text.isDisposed()) {
            sent = null;
            update();
        }
    }

    /**
     * Sends the editor's word wrap again, though it did not change: Neovim was in Ex mode's window
     * when {@link #start} sent it, and took nothing. UI thread.
     */
    void resendWrap() {
        if (started && !text.isDisposed()) {
            neovim.sendWrap(wrap);
        }
    }

    /**
     * Neovim's window has {@code line1} (1-based) at its top now, and {@code leftcol} as its first
     * text column ({@code ViewportSize.NO_LEFTCOL}: not reported): the editor scrolls there, unless
     * it is there already (the same view often comes twice for one key). Call it as a change from
     * Neovim ({@code CaretSync.runAsFromNeovim}). UI thread.
     */
    void onNeovimTopLine(int line1, int leftcol) {
        if (!started || text.isDisposed() || line1 < 1) {
            return;
        }
        if (editor.topLine() != line1 - 1) {
            editor.setTopLine(line1 - 1);
        }
        // What the editor shows now, which may differ from line1 (a fold's caption, the end of the
        // document, which Eclipse cannot scroll past): not to be sent back as a scroll of the user's.
        agreedTopLine = eclipseTopLine();
        if (leftcol >= 0 && !text.getWordWrap() && charWidth > 0) {
            onNeovimLeftCol(leftcol);
        }
    }

    /** The sideways half of {@link #onNeovimTopLine}: see the class comment, "Sideways". */
    private void onNeovimLeftCol(int leftcol) {
        int pixel = cells().x(leftcol);
        if (text.getHorizontalPixel() != pixel) {
            text.setHorizontalPixel(pixel);
        }
        agreedLeftCol = eclipseLeftCol();
        neovimAhead = agreedLeftCol < leftcol ? leftcol : ViewportSize.NO_LEFTCOL;
        if (agreedLeftCol < leftcol) {
            // Eclipse stopped short (the longest line's end is at the right edge): offer its column,
            // but not again for the same column of Neovim's while Neovim keeps refusing it.
            if (fittedFor != leftcol) {
                fittedFor = leftcol;
                neovim.sendFit(agreedLeftCol);
            }
        } else {
            fittedFor = ViewportSize.NO_LEFTCOL; // agreed: the next stop short is a new one
        }
    }

    /**
     * Neovim's leftcol while the editor could not scroll as far ({@code ViewportSize.NO_LEFTCOL}
     * when the two agree, or the user scrolled since): the text column Neovim's window begins at,
     * from which {@code FloatingWindows} counts a float's column. Example: {@code 90|} on a line of
     * 100 in an editor of 40 columns, with {@code 'sidescrolloff'} keeping Neovim at 69 while
     * Eclipse stops at 60: 69, and a box under the cursor at Neovim's window column 20 is drawn
     * over the text's column 89, the caret's, not 80. UI thread.
     */
    int neovimLeftColAhead() {
        return started && !text.getWordWrap() ? neovimAhead : ViewportSize.NO_LEFTCOL;
    }

    /** The editor's height in rows, as last sent to Neovim (1 before the first); for a wheel page. */
    int rows() {
        return sent == null ? 1 : sent[1];
    }

    /**
     * The editor's top line, 1-based: what Neovim's window is scrolled to on attach, and at Esc,
     * after Eclipse scrolled alone while it typed (decision D6). UI thread.
     */
    int eclipseTopLine() {
        return editor.topLine() + 1;
    }

    /**
     * Whether the editor shows its caret: the caret's whole line height inside the text's client
     * area, and its x inside the width. At Esc this decides whether Neovim's cursor may be dragged
     * into the editor's view ({@code NeovimSession.leaveInsertTopLine}): only when it is not shown,
     * after the wheel scrolled the editor away while Eclipse typed (D6). Example: the caret on line
     * 10, the wheel scrolled to line 60: {@code false}. UI thread.
     */
    boolean caretInView() {
        Point at = text.getLocationAtOffset(text.getCaretOffset());
        Rectangle area = text.getClientArea();
        return at.y >= 0 && at.y + text.getLineHeight() <= area.height && at.x >= 0 && at.x <= area.width;
    }

    /**
     * The editor's sideways scroll as a leftcol: the column whose cell holds its first visible pixel
     * ({@code CellMetrics.columnAt}), 0 with word wrap on (nothing scrolls sideways then). Example:
     * the scroll bar dragged to pixel 100, cells of 8: column 12, whose cell is pixels 96 to 103.
     * UI thread.
     */
    int eclipseLeftCol() {
        if (text.getWordWrap() || charWidth <= 0) {
            return 0;
        }
        return Math.max(0, cells().columnAt(text.getHorizontalPixel()));
    }

    /**
     * Where the editor's cells lie: the font's columns as its text layout puts them, the one measure
     * of a cell, so that the scroll to a leftcol lands on that column's first pixel exactly.
     */
    private CellMetrics cells() {
        return new CellMetrics(columns, Math.max(1, text.getLineHeight()));
    }

    /**
     * Neovim's {@code 'wrap'} changed ({@code :set wrap}): the editor's word wrap follows. If the
     * editor cannot wrap now, Neovim gets the editor's state back.
     */
    void onNeovimWrap(boolean neovimWrap) {
        if (!started || text.isDisposed() || neovimWrap == wrap) {
            return;
        }
        // Agreed first: setting the editor's word wrap resizes and repaints the widget at once, and
        // the event listener must not take that for Eclipse's own change and send it back.
        wrap = neovimWrap;
        editor.setWordWrap(neovimWrap);
        wrap = text.getWordWrap();
        if (wrap != neovimWrap) {
            neovim.sendWrap(wrap); // an editor without word wrap
        }
        agreedLeftCol = eclipseLeftCol(); // 0 both ways: wrapped, nothing scrolls sideways
        neovimAhead = ViewportSize.NO_LEFTCOL;
        update(); // the horizontal scroll bar came or went
    }

    void close() {
        if (!text.isDisposed()) {
            text.removeListener(SWT.Resize, listener);
            text.removeListener(SWT.Paint, listener);
        }
        started = false;
    }

    private void onWidgetEvent(Event event) {
        if (text.isDisposed()) {
            return;
        }
        if (text.getWordWrap() != wrap) {
            wrap = text.getWordWrap(); // Alt+Shift+Y (Cmd+Option+Y on macOS), the menu, the toolbar
            neovim.sendWrap(wrap);
            agreedLeftCol = eclipseLeftCol(); // Neovim's 'wrap' scrolls it to 0 as well
            neovimAhead = ViewportSize.NO_LEFTCOL;
        }
        update();
        if (event.type == SWT.Paint) {
            int top = eclipseTopLine();
            int left = eclipseLeftCol();
            if (top != agreedTopLine || left != agreedLeftCol) {
                // The scroll bar, a reveal. The leftcol only when it moved: where Eclipse could not
                // follow Neovim sideways, a scroll down must not drag Neovim's cursor sideways.
                boolean sideways = left != agreedLeftCol;
                if (sideways) {
                    neovimAhead = ViewportSize.NO_LEFTCOL; // the user's scroll: Neovim's next report says
                }
                agreedTopLine = top;
                agreedLeftCol = left;
                neovim.sendScroll(top, sideways ? left : ViewportSize.NO_LEFTCOL);
            }
        }
    }

    /**
     * Measures the text area and sends its size if it changed. Not while the area has no room at all
     * (0 pixels wide or high): an editor that is closing, or whose part is minimized, shows nothing,
     * and Neovim's screen, which every editor shares, keeps its size. Before, such an editor sent
     * 1 × 1 cells, and Neovim, shrunk to that, then refused a tab for the next editor's window (E36,
     * found 2026-10-31 on macOS: closing an editor right before another opened).
     */
    private void update() {
        Rectangle area = text.getClientArea();
        if (area.width <= 0 || area.height <= 0) {
            return;
        }
        Font font = text.getFont();
        if (font != measuredFont) {
            measuredFont = font;
            columns = TextColumns.of(font);
            charWidth = columns.advance();
        }
        int[] cells = cells(text, charWidth);
        if (sent == null || sent[0] != cells[0] || sent[1] != cells[1]) {
            sent = cells;
            neovim.sendSize(cells[0], cells[1]);
        }
    }

    /**
     * The text area of {@code text} in cells, {@code {columns, rows}}: whole characters of
     * {@code charWidth} pixels and whole lines (a partly visible last line does not count, as in Vim),
     * inside the widget's margins. At least 1 × 1. The arithmetic is {@link ViewportSize#editorCells}
     * (tested in tests/unit); this reads the widget's area, margins and line height for it.
     */
    static int[] cells(StyledText text, double charWidth) {
        Rectangle area = text.getClientArea();
        int width = area.width - text.getLeftMargin() - text.getRightMargin();
        int height = area.height - text.getTopMargin() - text.getBottomMargin();
        return ViewportSize.editorCells(width, height, charWidth, text.getLineHeight());
    }

    /**
     * One cell's width for the widget's font: the average advance of its columns as the text layout
     * puts them ({@link TextColumns}, {@code util/CellMetrics}), which the floats and the status row
     * draw with too, so that Neovim's window has exactly the columns the editor shows.
     */
    static double cellAdvance(StyledText text) {
        return TextColumns.of(text.getFont()).advance();
    }
}
