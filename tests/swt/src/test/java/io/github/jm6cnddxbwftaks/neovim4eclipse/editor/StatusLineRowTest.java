// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BottomRows;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.StatusLines;

/**
 * {@link StatusLineRow}: Neovim's status line of the editor's window in a row under its text, the
 * {@code StyledText}'s bottom margin made as high as the session's {@link BottomRows}, with the
 * canvas over the status row. The line itself is {@code StatusLinesTest}'s and
 * {@code status_line_spec.lua}'s.
 */
class StatusLineRowTest {

    private static final int WINDOW = 1000;
    /** The command line's rows by default ({@code 'cmdheight'} 1). */
    private static final int COMMAND = BottomRows.DEFAULT.command();

    private Shell shell;
    private StyledText text;
    private StatusLineRow row;

    @BeforeEach
    void open() {
        shell = new Shell(Display.getDefault());
        shell.setLayout(new FillLayout());
        text = new StyledText(shell, SWT.MULTI | SWT.V_SCROLL);
        text.setText("one\ntwo\nthree");
        shell.setSize(400, 300);
        shell.open();
        shell.layout(true, true);
    }

    @AfterEach
    void close() {
        shell.dispose();
    }

    /** A line of {@code window} as {@code LuaScripts.STATUS_LINE} answers it, one highlight. */
    private static GridSnapshot line(int window, String content) {
        List<String> cells = content.codePoints().mapToObj(Character::toString).toList();
        List<Integer> hl = cells.stream().map(c -> 1).toList();
        return StatusLines.of(window, List.of(true, cells, hl, List.of(List.of(0xFFFFFF, 0x333333, false, true, false, false, false))));
    }

    /** Each {@code (window, columns)} the row reported. */
    private final List<int[]> widths = new java.util.ArrayList<>();

    private StatusLineRow row() {
        row = new StatusLineRow(text, () -> WINDOW, (win, columns) -> widths.add(new int[] { win, columns }));
        return row;
    }

    /**
     * The row tells Neovim the editor's width in columns (the client area over the cell width), once
     * per change: a background editor's window is as wide as the focused editor's, not its own.
     */
    @Test
    void theEditorsWidthInColumnsIsReportedOncePerChange() {
        row().show(line(WINDOW, "a.txt"));
        int columns = row.canvasForTests().metrics().columnsIn(text.getClientArea().width);
        assertEquals(1, widths.size(), "once");
        assertEquals(WINDOW, widths.get(0)[0]);
        assertEquals(columns, widths.get(0)[1]);
        row.show(line(WINDOW, "b.txt"));
        assertEquals(1, widths.size(), "the same width is not reported again");
        shell.setSize(300, 300);
        shell.layout(true, true);
        text.notifyListeners(SWT.Resize, new org.eclipse.swt.widgets.Event());
        assertEquals(2, widths.size(), "a narrower editor reports again");
        assertTrue(widths.get(1)[1] < columns);
    }

    /**
     * The rows are there from the start, at Neovim's defaults, before Neovim's first line: the
     * editor's first size, sent at the attach, already leaves out the row Neovim's status line
     * takes. The status row is empty until a line comes; ui2 draws in the other.
     */
    @Test
    void bothRowsAreThereFromTheStart() {
        int before = text.getBottomMargin();
        row();
        assertEquals(before + (1 + COMMAND) * text.getLineHeight(), text.getBottomMargin());
        assertFalse(row.canvasForTests().isVisible(), "no status line drawn yet");
        row.dispose();
        assertEquals(before, text.getBottomMargin());
    }

    /**
     * A line never changes the margin: the first line, or one of no rows, only draws or leaves the
     * row empty, so the editor's rows, and Neovim's screen, stay as sent. Example: before, an
     * editor of 23 rows sent 24 at the attach and 23 once the line came, and a picker opened in
     * between laid itself out a row off.
     */
    @Test
    void aLineChangesNoMargin() {
        row();
        int first = text.getBottomMargin();
        row.show(line(WINDOW, "a.txt  1,1"));
        assertEquals(first, text.getBottomMargin(), "the same rows before and after the first line");
        assertTrue(row.canvasForTests().isVisible());
        row.show(StatusLines.none(WINDOW)); // 'laststatus' 3, a background editor's window
        assertEquals(first, text.getBottomMargin(), "a line of no rows leaves the row, empty");
        assertFalse(row.canvasForTests().isVisible());
        row.show(StatusLines.none(StatusRows.NO_WINDOW)); // no window: ignored, not this window's
        assertEquals(first, text.getBottomMargin());
    }

    /**
     * {@code 'laststatus'} 0, or 1 (an editor's window is alone in its tab page): the session's
     * rows have no status row, and the row goes, with the line it drew; the command line's stays.
     * A line with rows (a second window in the tab page, with 1) draws nothing then: there is no
     * row for it.
     */
    @Test
    void noStatusRowsTakeTheRowAway() {
        int before = text.getBottomMargin();
        int height = text.getLineHeight();
        row().show(line(WINDOW, "a.txt"));
        row.rows(new BottomRows(0, 1));
        assertEquals(before + height, text.getBottomMargin(), "the command line's row only");
        assertFalse(row.canvasForTests().isVisible());
        row.show(line(WINDOW, "a.txt"));
        assertFalse(row.canvasForTests().isVisible(), "no row to draw it in");
        row.rows(BottomRows.DEFAULT);
        assertEquals(before + 2 * height, text.getBottomMargin(), "both rows back");
        assertTrue(row.canvasForTests().isVisible(), "the last line drawn again");
    }

    @Test
    void aShownLineAddsOneLineOfMarginAndDisposeTakesItBack() {
        int before = text.getBottomMargin();
        row().show(line(WINDOW, "a.txt  1,1"));
        assertEquals(before + (1 + COMMAND) * text.getLineHeight(), text.getBottomMargin(),
                "the status line's row and the command line's");
        assertTrue(row.canvasForTests().isVisible());
        assertEquals("a.txt  1,1", row.canvasForTests().grid().row(0));

        row.dispose();
        assertEquals(before, text.getBottomMargin(), "the widget's own margin back");
        assertTrue(row.canvasForTests().isDisposed());
    }

    /** A margin the widget had before (another plug-in's, a theme's) is kept under the row's. */
    @Test
    void anExistingMarginIsKept() {
        text.setBottomMargin(7);
        int rows = (1 + COMMAND) * text.getLineHeight();
        row().show(line(WINDOW, "x"));
        assertEquals(7 + rows, text.getBottomMargin());
        row.show(line(WINDOW, "y")); // a second line adds nothing more
        assertEquals(7 + rows, text.getBottomMargin());
        row.dispose();
        assertEquals(7, text.getBottomMargin());
    }

    /** Every window's lines reach every editor; one shows its own window's only. */
    @Test
    void otherWindowsLinesAreIgnored() {
        row().show(line(WINDOW + 1, "other.txt"));
        assertFalse(row.canvasForTests().isVisible());

        row.show(line(WINDOW, "mine.txt"));
        GridSnapshot mine = row.canvasForTests().grid();
        row.show(line(WINDOW + 1, "other.txt"));
        assertSame(mine, row.canvasForTests().grid(), "still its own window's line");
    }

    /**
     * A user's {@code 'cmdheight'} 0: no row for the command line, so the status line sits on the
     * editor's bottom edge, where ui2's line is drawn over it while open; 1 brings the row back.
     */
    @Test
    void noCommandLineRowWithCmdheightZero() {
        int before = text.getBottomMargin();
        int height = text.getLineHeight();
        row().show(line(WINDOW, "a.txt"));
        row.rows(new BottomRows(1, 0));
        assertEquals(before + height, text.getBottomMargin(), "the status line's row only");
        Rectangle area = text.getClientArea();
        assertEquals(new Rectangle(0, area.height - height, area.width, height), row.canvasForTests().getBounds(),
                "on the bottom edge");
        row.rows(BottomRows.DEFAULT);
        assertEquals(before + 2 * height, text.getBottomMargin(), "the command line's row back");
    }

    /** The canvas lies over the margin, above the command line's row: one line high, the full width. */
    @Test
    void theCanvasIsAboveTheCommandLinesRow() {
        row().show(line(WINDOW, "a.txt"));
        Rectangle area = text.getClientArea();
        int height = text.getLineHeight();
        int top = area.height - (1 + COMMAND) * height;
        assertEquals(new Rectangle(0, top, area.width, height), row.canvasForTests().getBounds());

        shell.setSize(500, 200); // a resize moves it along
        shell.layout(true, true);
        area = text.getClientArea();
        top = area.height - (1 + COMMAND) * height;
        assertEquals(new Rectangle(0, top, area.width, height), row.canvasForTests().getBounds());
    }
}
