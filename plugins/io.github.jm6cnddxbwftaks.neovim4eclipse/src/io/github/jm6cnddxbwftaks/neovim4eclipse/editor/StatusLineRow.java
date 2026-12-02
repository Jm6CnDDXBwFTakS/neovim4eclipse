// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.function.IntSupplier;
import java.util.function.ObjIntConsumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Listener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BottomRows;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;

/**
 * Neovim's status line of the editor's window, drawn in a row under the editor's text, as Neovim
 * lays out its screen: the window's text, then its status line. Example: {@code notes.txt [+]} on
 * the left and {@code 12,5  Top} on the right, in Neovim's {@code StatusLine} colors (lualine's
 * sections, if the user has it), and in {@code StatusLineNC} once another editor has the keyboard.
 *
 * <h2>Where: the text widget's bottom margin</h2>
 * The rows are the {@code StyledText}'s bottom margin: the status line's, with a {@link GridCanvas}
 * over it as the widget's child, and under it the command line's, where ui2 draws Neovim's
 * {@code :} line and its messages. So the editor is laid out as Neovim's screen: text, status
 * line, command line. A margin is not text: Eclipse never draws or scrolls text into it, so no
 * line hides behind the row, and another editor's layout (the rulers, the overview ruler) is left
 * as it is. {@code ViewportFollower} counts the editor's rows without the margin, so Neovim's
 * window gets exactly the rows shown, and its status line is the row below them, as here. The
 * margin the widget had before is kept and restored.
 *
 * <h2>How many rows: Neovim's options, not the lines</h2>
 * How many rows the margin keeps is {@link BottomRows}, one value the session has from Neovim's
 * options ({@code 'laststatus'}, the user's {@code 'cmdheight'}) from its start on, passed in by
 * {@link #rows}: never guessed from whether a line came. So the editor's first size, sent at the
 * attach before any line ({@code ViewportFollower.sendSizeFirst}), already leaves out the rows
 * Neovim has below its window ({@code viewport.lua}'s {@code overhead}), and a line that comes or
 * goes changes no size. Example: before, the editor learned of the status row from the first
 * line, a few milliseconds after its size: an editor of 23 rows gave Neovim 24, then 23, and a
 * picker opened in between (Telescope, at once after the editor opened) laid its list out for 24,
 * so a click taken from the first drawing landed on the next entry.
 *
 * <h2>What the row draws</h2>
 * The lines come from Neovim, evaluated per window ({@code LuaScripts.STATUS_LINE},
 * {@code util/StatusLines}), for every window; this row draws its own window's ({@code window}),
 * and only while the margin has a status row. A line of no rows draws nothing, and the row stays,
 * empty: with {@code 'laststatus'} 3 a background editor's window has no line in Neovim (the one
 * line is the current window's), but its row is kept, so its text does not move when it comes to
 * the front; a window that closed or travelled away, or none yet ({@link StatusRows#NO_WINDOW}),
 * draws nothing either.
 *
 * <p>UI thread only. Tested in {@code tests/swt} ({@code StatusLineRowTest}).
 */
final class StatusLineRow {

    /** Marks the row's canvas among the widget's children, which Neovim's floats are too ({@link #isRow}). */
    private static final String DATA_KEY = StatusLineRow.class.getName();

    /**
     * Whether {@code control} is a status row's canvas, not a float's: both are {@link GridCanvas}
     * children of the editor's widget. Example: a test counting the floats drawn leaves it out.
     */
    static boolean isRow(org.eclipse.swt.widgets.Control control) {
        return Boolean.TRUE.equals(control.getData(DATA_KEY));
    }

    private final StyledText text;
    private final IntSupplier window;
    private final GridCanvas canvas;
    /** Hears this editor's width in columns for its window, so that Neovim fits the line to it. */
    private final ObjIntConsumer<Integer> width;
    /** The window and columns last passed to {@link #width}. */
    private int widthWindow = -1;
    private int widthColumns = -1;
    private final Listener onChange = e -> place();
    /**
     * The rows kept under the text ({@link BottomRows}): Neovim's defaults until {@link #rows}
     * passes the session's. A user's larger {@code 'cmdheight'} still works with one command row:
     * ui2's window then reaches up over the status line, from the editor's bottom edge
     * ({@code util/FloatPlacement}). With a user's {@code 'cmdheight'} 0 no row is kept for the
     * command line, and ui2's line, drawn only while open, lies on the editor's bottom edge, over
     * the status line, as in Neovim with 0. Example: an editor of 30 rows shows 29 of text with 0,
     * 28 with 1.
     */
    private BottomRows rows = BottomRows.DEFAULT;

    /** The margin this row added to the widget's bottom margin, in pixels. */
    private int added;
    /** Whether a line of this window with rows was shown, so that the canvas draws something. */
    private boolean shown;

    /**
     * @param text   the editor's text widget
     * @param window this editor's Neovim window id, asked at each line ({@code EditorWindow::winid})
     * @param width  hears {@code (window, columns)} whenever this editor's width in columns or its
     *               window changes: every tabpage shares Neovim's one screen, sized to the focused
     *               editor, so a background editor's window is not as wide as its editor, and Neovim
     *               is told how wide to fit its line ({@code LuaScripts.STATUS_LINE}'s {@code set_width})
     */
    StatusLineRow(StyledText text, IntSupplier window, ObjIntConsumer<Integer> width) {
        this.text = text;
        this.window = window;
        this.width = width;
        this.canvas = new GridCanvas(text, text, SWT.NO_FOCUS);
        canvas.setData(DATA_KEY, Boolean.TRUE);
        canvas.setVisible(false);
        text.addListener(SWT.Resize, onChange);
        text.addListener(SWT.Paint, onChange); // a new font or zoom changes the line height
        place(); // the rows are there from the start, at Neovim's defaults until rows() passes the session's
    }

    /**
     * Draws {@code line} if it is this editor's window's and has rows; a line of no rows draws
     * nothing. Lines of other windows are ignored. The rows kept stay as they are: a line never
     * changes the margin ({@link #rows} does). Example: a new editor hears a line of no window
     * ({@link StatusRows#NO_WINDOW}) before its window opens; the row stays, empty, until the
     * window's line comes.
     */
    void show(GridSnapshot line) {
        if (text.isDisposed() || line.window() != window.getAsInt()) {
            return;
        }
        shown = line.height() > 0;
        if (shown) {
            canvas.show(line);
        }
        place();
    }

    /**
     * Forgets the width last reported, so that the next layout (a line shown, a paint) reports it
     * again: to a new Neovim (a restart), which knows none. Not reported here: at a restart the
     * editor's window token still reads the old Neovim's window id until the new window opens, so
     * the next layout reports the right one. UI thread.
     */
    void forgetWidth() {
        widthWindow = -1;
        widthColumns = -1;
    }

    /**
     * Keeps {@code rows} under the text ({@link BottomRows}, the session's): the margin changes, and
     * with it the editor's rows, which {@code ViewportFollower} then sends. UI thread.
     */
    void rows(BottomRows rows) {
        if (!rows.equals(this.rows)) {
            this.rows = rows;
            place();
        }
    }

    /** The row's canvas, which Neovim's floats lie over ({@code FloatingWindows.keepUnder}). */
    Control control() {
        return canvas;
    }

    /**
     * The rows this keeps under the text now (the status line's and the command line's), for
     * tests: what the editor reserves, to compare with the rows Neovim has below its window.
     */
    int rowsForTests() {
        int lineHeight = text.getLineHeight();
        return lineHeight <= 0 ? 0 : added / lineHeight;
    }

    /** The row's canvas, for tests. */
    GridCanvas canvasForTests() {
        return canvas;
    }

    /** Sets the margin and the canvas's bounds from the widget's size and line height. */
    private void place() {
        if (text.isDisposed()) {
            return;
        }
        reportWidth();
        int lineHeight = text.getLineHeight();
        int height = rows.total() * lineHeight;
        if (height != added) {
            int base = Math.max(0, text.getBottomMargin() - added);
            added = height;
            text.setBottomMargin(base + added); // redraws the widget; the next paint finds nothing to change
        }
        if (!shown || rows.status() == 0) {
            canvas.setVisible(false);
            return;
        }
        Rectangle area = text.getClientArea();
        Rectangle bounds = new Rectangle(0, Math.max(0, area.height - height), area.width, lineHeight);
        if (!bounds.equals(canvas.getBounds())) {
            canvas.setBounds(bounds);
        }
        canvas.setVisible(true);
    }

    /**
     * Passes this editor's width in columns on when it or the window changed: the client area over
     * the cell width, as the row draws its cells. Example: 720 pixels of 9-pixel cells are 80.
     */
    private void reportWidth() {
        int win = window.getAsInt();
        int cell = canvas.cellWidth();
        if (cell <= 0) {
            return; // the font not measured yet: the next paint reports
        }
        int columns = Math.max(1, text.getClientArea().width / cell);
        if (win >= 0 && (win != widthWindow || columns != widthColumns)) {
            widthWindow = win;
            widthColumns = columns;
            width.accept(win, columns);
        }
    }

    /** Takes the row away and gives the widget its own margin back. */
    void dispose() {
        if (text.isDisposed()) {
            return;
        }
        text.removeListener(SWT.Resize, onChange);
        text.removeListener(SWT.Paint, onChange);
        if (added > 0) {
            text.setBottomMargin(Math.max(0, text.getBottomMargin() - added));
            added = 0;
        }
        canvas.dispose();
    }
}
