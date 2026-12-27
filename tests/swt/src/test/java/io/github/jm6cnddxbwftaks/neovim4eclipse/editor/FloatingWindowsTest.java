// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ColumnStarts;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridEvent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewportSize;

/**
 * {@link FloatingWindows} on a real {@code StyledText}: a canvas per window, where Neovim put the
 * window, in Neovim's order under the editor's other children, never with the focus, and gone
 * when the window is. The editor here stands for one whose Neovim window has 40 columns and 10
 * rows.
 */
class FloatingWindowsTest {

    private Shell shell;
    private StyledText host;
    private FloatingWindows floats;
    /** What reached Neovim's mouse: {@code grid button action modifier row col}. */
    private final List<String> sent = new ArrayList<>();
    /** What fell through every window: {@code button action}. */
    private final List<String> below = new ArrayList<>();
    /** Where the last event that fell through every window was, in the host's coordinates. */
    private int belowX;

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        host = new StyledText(shell, SWT.MULTI);
        host.setSize(600, 300);
        floats = new FloatingWindows(host, (grid, button, action, modifier, row, col) -> sent
                .add(grid + " " + button + " " + action + " " + modifier + " " + row + " " + col),
                (button, action, modifier, x, y) -> {
                    below.add(button + " " + action);
                    belowX = x;
                });
    }

    @AfterEach
    void dispose() {
        shell.dispose();
    }

    private static FloatWindow window(int win, int columns, int rows, int row, int col, int zindex) {
        GridSnapshot grid = new GridSnapshot(win, columns, rows, Collections.nCopies(columns * rows, "x"),
                new int[columns * rows], Map.of(), new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), -1, -1);
        return new FloatWindow(grid, row, col, 10, 40, zindex);
    }

    /** {@code window(...)} with Neovim's cursor at {@code cursorRow}, {@code cursorCol} of its grid. */
    private static FloatWindow withCursor(int win, int cursorRow, int cursorCol, boolean fromBottom) {
        GridSnapshot grid = new GridSnapshot(win, 6, 2, Collections.nCopies(12, "x"), new int[12], Map.of(),
                new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), cursorRow, cursorCol);
        return new FloatWindow(grid, 3, 4, 10, 40, 50, fromBottom);
    }

    /**
     * The cell Neovim's cursor is in, where an input method's text and its candidates go: the window's
     * corner for the first cell, then as far right and down as the cells before it are wide and high.
     */
    @Test
    void theCursorsCellIsWhereNeovimsCursorIsInItsWindow() {
        floats.show(List.of(withCursor(1003, 0, 0, false)));
        GridCanvas canvas = floats.canvas(1003);
        Rectangle first = floats.cursorCell();
        assertEquals(canvas.getLocation(), new Point(first.x, first.y), "the first cell is the window's corner");
        assertTrue(first.width > 0 && first.height > 0, "a cell has a size: " + first);
        assertEquals(canvas.getSize().y, 2 * first.height, "two rows fill the window");

        floats.show(List.of(withCursor(1003, 0, 1, false)));
        Rectangle second = floats.cursorCell();
        assertEquals(new Point(first.x + first.width, first.y), new Point(second.x, second.y), "one to the right");

        floats.show(List.of(withCursor(1003, 1, 2, false)));
        Rectangle third = floats.cursorCell();
        assertEquals(new Point(second.x + second.width, first.y + first.height), new Point(third.x, third.y),
                "two to the right, in the second row");
    }

    /**
     * A picker's prompt with Neovim's cursor in it: drawn with the cursor, a bar in Insert mode
     * (also on a canvas made after the mode came) and a block otherwise; it still never takes the
     * focus, and only a plug-in's window counts as one the editor hides its caret for.
     */
    @Test
    void aWindowWithTheCursorDrawsItAsABarInInsertModeAndCountsAsFocused() {
        floats.setInsertMode(true);
        floats.show(List.of(window(1002, 6, 2, 0, 0, 40), withCursor(1003, 0, 2, false)));
        GridCanvas prompt = floats.canvas(1003);
        assertTrue(prompt.isInsertCursor(), "a canvas made in Insert mode draws a bar");
        assertTrue((prompt.getStyle() & SWT.NO_FOCUS) != 0, "the keys stay the editor's, which sends them to Neovim");
        assertTrue(floats.hasFocusedFloat());
        assertNotNull(floats.cursorCell());

        floats.setInsertMode(false); // Esc in the prompt
        assertFalse(prompt.isInsertCursor(), "a block in normal mode");
        assertFalse(floats.canvas(1002).isInsertCursor());

        floats.show(List.of(window(1002, 6, 2, 0, 0, 40), window(1003, 6, 2, 3, 4, 50)));
        assertFalse(floats.hasFocusedFloat(), "the cursor left it: the editor shows its caret again");
        floats.show(List.of(withCursor(1004, 0, 4, true)));
        assertFalse(floats.hasFocusedFloat(), "ui2's line with the cursor is Neovim's command line, not a plug-in's window");
        floats.clear();
        assertFalse(floats.hasFocusedFloat());
    }

    /** A mouse event at cell ({@code row}, {@code col}) of {@code canvas}; returns it, for its {@code doit}. */
    private static Event mouse(GridCanvas canvas, int type, int row, int col, int count) {
        Event e = new Event();
        e.button = type == SWT.MouseVerticalWheel ? 0 : 1;
        e.x = canvas.cellX(col) + 1;
        e.y = row * canvas.cellHeight() + 1;
        e.count = count;
        e.doit = true;
        canvas.notifyListeners(type, e);
        return e;
    }

    /**
     * The left button and the wheel go to the window's own grid, at its cell. A plug-in's window
     * that takes no mouse lets them through to what lies below, and neither scrolls the editor by
     * itself.
     */
    @Test
    void theMouseOnAWindowGoesToItsGridAndOneThatTakesNoneLetsItThrough() {
        FloatWindow plain = window(1002, 6, 2, 3, 4, 50);
        FloatWindow clickable = new FloatWindow(plain.grid(), 3, 4, 10, 40, 50, false, 7);
        floats.show(List.of(clickable, window(1003, 6, 2, 0, 20, 60)));
        GridCanvas canvas = floats.canvas(1002);
        mouse(canvas, SWT.MouseDown, 1, 2, 1);
        mouse(canvas, SWT.MouseUp, 1, 2, 1);
        Event wheel = mouse(canvas, SWT.MouseVerticalWheel, 1, 2, -3);
        assertEquals(List.of("7 left press  1 2", "7 left release  1 2", "7 wheel down  1 2"), sent);
        assertFalse(wheel.doit, "the editor below does not scroll too");

        sent.clear();
        GridCanvas noMouse = floats.canvas(1003);
        mouse(noMouse, SWT.MouseDown, 0, 0, 1);
        mouse(noMouse, SWT.MouseUp, 0, 0, 1);
        assertFalse(mouse(noMouse, SWT.MouseVerticalWheel, 0, 0, 3).doit, "nor under one that takes none");
        assertEquals(List.of(), sent);
        assertEquals(List.of("left press", "left release", "wheel up"), below);

        sent.clear();
        for (int held : new int[] { SWT.CTRL, SWT.MOD1 }) { // Eclipse's hyperlink keys, as in the text
            Event press = new Event();
            press.button = 1;
            press.stateMask = held;
            canvas.notifyListeners(SWT.MouseDown, press);
            Event wheelHeld = new Event();
            wheelHeld.count = 3;
            wheelHeld.stateMask = held;
            wheelHeld.doit = true;
            canvas.notifyListeners(SWT.MouseVerticalWheel, wheelHeld);
            assertFalse(wheelHeld.doit);
        }
        assertEquals(List.of(), sent, "Ctrl+click is no Vim tag jump here");

        floats.show(List.of(plain)); // the plug-in turned the window's mouse off
        mouse(canvas, SWT.MouseDown, 0, 0, 1);
        assertEquals(List.of(), sent);
    }

    /**
     * A click on a window without the mouse goes to the window under it, at that window's cell, and
     * the drag and release of that press follow, wherever the pointer goes.
     */
    @Test
    void aClickFallsThroughToTheWindowBelowAndItsDragFollows() {
        FloatWindow lower = window(1002, 6, 2, 3, 4, 50);
        floats.show(List.of(new FloatWindow(lower.grid(), 3, 4, 10, 40, 50, false, 7), window(1003, 6, 2, 3, 4, 60)));
        GridCanvas upper = floats.canvas(1003);
        mouse(upper, SWT.MouseDown, 0, 1, 1);
        Event drag = new Event();
        drag.x = upper.cellX(2) + 1;
        drag.y = upper.cellHeight() + 1;
        drag.stateMask = SWT.BUTTON1;
        upper.notifyListeners(SWT.MouseMove, drag);
        mouse(upper, SWT.MouseUp, 1, 2, 1);
        mouse(upper, SWT.MouseVerticalWheel, 0, 0, -3);
        assertEquals(List.of("7 left press  0 1", "7 left drag  1 2", "7 left release  1 2", "7 wheel down  0 0"), sent);
        assertEquals(List.of(), below);
    }

    /** A drag that fell through to the text goes on past the window's edge, at the real pointer. */
    @Test
    void aDragThroughAWindowGoesOnPastItsEdge() {
        floats.show(List.of(window(1003, 6, 2, 3, 4, 60)));
        GridCanvas canvas = floats.canvas(1003);
        mouse(canvas, SWT.MouseDown, 0, 0, 1);
        Event drag = new Event();
        drag.x = canvas.getBounds().width + 50;
        drag.y = 1;
        drag.stateMask = SWT.BUTTON1;
        canvas.notifyListeners(SWT.MouseMove, drag);

        assertEquals(List.of("left press", "left drag"), below);
        assertEquals(canvas.getBounds().x + canvas.getBounds().width + 50, belowX);
    }

    /** A second button pressed during a drag has a press of its own: the first keeps its target. */
    @Test
    void aSecondButtonDoesNotMisrouteTheFirstsDrag() {
        FloatWindow lower = window(1002, 6, 2, 3, 4, 50);
        floats.show(List.of(new FloatWindow(lower.grid(), 3, 4, 10, 40, 50, false, 7), window(1003, 6, 2, 3, 4, 60)));
        GridCanvas upper = floats.canvas(1003);
        mouse(upper, SWT.MouseDown, 0, 1, 1);
        for (int type : new int[] { SWT.MouseDown, SWT.MouseUp }) {
            Event middle = new Event();
            middle.button = 2;
            middle.x = upper.cellX(1) + 1;
            middle.y = 1;
            middle.stateMask = SWT.BUTTON1;
            upper.notifyListeners(type, middle);
        }
        Event drag = new Event();
        drag.x = upper.cellX(2) + 1;
        drag.y = upper.cellHeight() + 1;
        drag.stateMask = SWT.BUTTON1;
        upper.notifyListeners(SWT.MouseMove, drag);
        mouse(upper, SWT.MouseUp, 1, 2, 1);

        assertEquals(List.of("7 left press  0 1", "7 middle press  0 1", "7 middle release  0 1", "7 left drag  1 2",
                "7 left release  1 2"), sent);
    }

    /** Neovim's own window (ui2's line) that takes no mouse keeps the click: it is not in the text. */
    @Test
    void neovimsOwnWindowKeepsAClickItDoesNotTake() {
        FloatWindow plain = window(1002, 6, 2, 3, 4, 50);
        floats.show(List.of(new FloatWindow(plain.grid(), 3, 4, 10, 40, 50, true)));
        GridCanvas canvas = floats.canvas(1002);
        mouse(canvas, SWT.MouseDown, 0, 0, 1);
        mouse(canvas, SWT.MouseUp, 0, 0, 1);
        assertEquals(List.of(), sent);
        assertEquals(List.of(), below);
    }

    /** The middle button and the sideways wheel are Neovim's too; a positive sideways count is left. */
    @Test
    void theMiddleButtonAndTheSidewaysWheelGoToTheGrid() {
        FloatWindow plain = window(1002, 6, 2, 3, 4, 50);
        floats.show(List.of(new FloatWindow(plain.grid(), 3, 4, 10, 40, 50, false, 7)));
        GridCanvas canvas = floats.canvas(1002);
        for (int type : new int[] { SWT.MouseDown, SWT.MouseUp }) {
            Event middle = new Event();
            middle.button = 2;
            middle.x = canvas.cellX(1) + 1;
            middle.y = 1;
            canvas.notifyListeners(type, middle);
        }
        assertFalse(mouse(canvas, SWT.MouseHorizontalWheel, 0, 1, 3).doit, "the editor below does not scroll too");
        mouse(canvas, SWT.MouseHorizontalWheel, 0, 1, -3);
        assertEquals(List.of("7 middle press  0 1", "7 middle release  0 1", "7 wheel left  0 1", "7 wheel right  0 1"), sent);
    }

    @Test
    void aWindowGetsACanvasWhereNeovimPutIt() {
        floats.show(List.of(window(1002, 6, 2, 3, 4, 50)));
        GridCanvas canvas = floats.canvas(1002);
        assertNotNull(canvas);
        assertSame(host, canvas.getParent(), "a child of the editor's text: its edges cut the window off");
        Rectangle area = host.getClientArea();
        assertEquals(new Rectangle(area.x + canvas.cellX(4), area.y + 3 * canvas.cellHeight(), canvas.cellX(6),
                2 * canvas.cellHeight()), canvas.getBounds());
        assertEquals("xxxxxx", canvas.grid().row(0));
        assertTrue((canvas.getStyle() & SWT.NO_FOCUS) != 0, "it only shows: the keys stay the editor's");
    }

    /**
     * In an editor scrolled sideways, here to 3 pixels inside column 204's cell (where the scroll bar
     * can leave it), Neovim's window column 45 is the text's column 249, and the window stands where
     * the editor draws that character, the caret's x ({@code CellMetrics.scrolledBy}). Placed on
     * the unscrolled columns it would stand 3 pixels to the right, on every platform.
     */
    @Test
    void aWindowInAnEditorScrolledSidewaysStandsOnTheColumnTheEditorDraws() {
        host.setMargins(2, 0, 0, 0);
        host.setText("0".repeat(2000));
        shell.setSize(700, 400);
        shell.open();
        ColumnStarts columns = TextColumns.of(host.getFont());
        host.setHorizontalPixel(columns.x(204) + 3);
        assertEquals(columns.x(204) + 3, host.getHorizontalPixel(), "scrolled inside column 204");
        floats.show(List.of(new FloatWindow(window(1002, 6, 2, 3, 45, 50).grid(), 3, 45, 10, 80, 50)));
        GridCanvas canvas = floats.canvas(1002);
        int caretX = host.getLocationAtOffset(249).x;
        assertEquals(host.getClientArea().x + caretX, canvas.getBounds().x, "under the text's column 249");
    }

    /**
     * Where the editor stopped short of Neovim's leftcol (the longest line's end at the right
     * edge), Neovim's window column 44 is the text's column leftcol + 44: here the editor shows the
     * text from column 204 and Neovim's window from 205, and the window stands on the text's column
     * 249, the caret's, not on 248 one column to the left. Without a leftcol of Neovim's it counts
     * from the editor's first column again, and {@code placeAgain} moves it at once.
     */
    @Test
    void aWindowCountsFromNeovimsLeftColWhereTheEditorStoppedShortOfIt() {
        host.setText("0".repeat(2000));
        shell.setSize(700, 400);
        shell.open();
        ColumnStarts columns = TextColumns.of(host.getFont());
        host.setHorizontalPixel(columns.x(204));
        int[] neovimLeftCol = { 205 };
        floats.followNeovimLeftCol(() -> neovimLeftCol[0]);
        floats.show(List.of(new FloatWindow(window(1002, 6, 2, 3, 44, 50).grid(), 3, 44, 10, 80, 50)));
        GridCanvas canvas = floats.canvas(1002);
        int x = host.getClientArea().x;
        assertEquals(x + host.getLocationAtOffset(249).x, canvas.getBounds().x, "under the text's column 205 + 44");

        neovimLeftCol[0] = ViewportSize.NO_LEFTCOL; // the two agree again
        floats.placeAgain();
        assertEquals(x + host.getLocationAtOffset(248).x, canvas.getBounds().x, "under the editor's column 204 + 44");
    }

    /**
     * Inside the text's margins ({@code util/FloatPlacement}, "The text's margins"): a window at
     * column 4 begins the left margin plus 4 cells in, where the text's column 4 is drawn, and the
     * top margin down; ui2's windows keep the client area, as the status line's row does; a host
     * that is not a {@code StyledText} (a page editor's grid) has no margins.
     */
    @Test
    void aWindowLiesInsideTheTextsMarginsExceptUi2sAndOnAHostWithoutThem() {
        host.setMargins(2, 3, 4, 0);
        floats.show(List.of(window(1002, 6, 2, 3, 4, 50)));
        GridCanvas canvas = floats.canvas(1002);
        Rectangle area = host.getClientArea();
        assertEquals(area.x + 2 + canvas.cellX(4), canvas.getBounds().x, "the left margin and 4 cells");
        assertEquals(area.y + 3 + 3 * canvas.cellHeight(), canvas.getBounds().y, "the top margin and 3 rows");

        floats.show(List.of(withCursor(1003, 0, 0, true)));
        assertEquals(area.x + floats.canvas(1003).cellX(4), floats.canvas(1003).getBounds().x,
                "ui2's window: from the client area's edge");

        GridCanvas page = new GridCanvas(shell, GridCanvas.lookOf(host), SWT.NONE); // a page editor's grid
        page.setSize(600, 300);
        FloatingWindows pageFloats = new FloatingWindows(page, (grid, button, action, modifier, row, col) -> { });
        pageFloats.show(List.of(window(1004, 6, 2, 3, 4, 50)));
        GridCanvas onPage = pageFloats.canvas(1004);
        assertEquals(onPage.cellX(4), onPage.getBounds().x - page.getClientArea().x, "no margins");
        pageFloats.dispose();
    }

    @Test
    void aWindowOnTheLastRowSitsOnTheEditorsBottomEdgeAlsoAfterAResize() {
        floats.show(List.of(window(1002, 40, 2, 8, 0, 50)));
        GridCanvas canvas = floats.canvas(1002);
        Rectangle area = host.getClientArea();
        assertEquals(area.y + area.height, canvas.getBounds().y + canvas.getBounds().height);
        host.setSize(600, 420);
        area = host.getClientArea();
        assertEquals(area.y + area.height, canvas.getBounds().y + canvas.getBounds().height, "placed again at a resize");
    }

    /**
     * {@code StyledText} moves its children along when its text scrolls. A float does not belong to
     * the text: the editor's next paint puts it back where Neovim has it.
     */
    @Test
    void aFloatStaysWhereItIsWhenTheTextScrolls() {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= 200; i++) {
            text.append("line ").append(i).append('\n');
        }
        host.setText(text.toString());
        floats.show(List.of(window(1002, 40, 2, 8, 0, 50)));
        GridCanvas canvas = floats.canvas(1002);
        Rectangle before = canvas.getBounds();
        host.setTopPixel(5 * host.getLineHeight());
        assertEquals(before.y - 5 * host.getLineHeight(), canvas.getBounds().y, "SWT took the float along with the text");
        Event paint = new Event(); // the paint a scroll brings; sent by hand, since this shell is never shown
        paint.gc = new GC(host);
        try {
            host.notifyListeners(SWT.Paint, paint);
        } finally {
            paint.gc.dispose();
        }
        assertEquals(before, canvas.getBounds());
    }

    @Test
    void windowsLieInNeovimsOrderUnderTheEditorsOtherChildren() {
        Label overlay = new Label(host, SWT.NONE); // a child keepUnder does not name stays on top
        floats.show(List.of(window(1002, 6, 2, 3, 4, 50), window(1003, 6, 2, 3, 4, 1000)));
        List<Control> topFirst = Arrays.asList(host.getChildren());
        assertEquals(List.of(overlay, floats.canvas(1003), floats.canvas(1002)), topFirst,
                "SWT lists children top first: the overlay, the higher zindex, the lower");
    }

    /**
     * The status line's row lies under every window, as Neovim draws a float over a status line:
     * with {@code 'cmdheight'} 0 ui2's {@code :} line lies on it. Also for windows drawn later.
     */
    @Test
    void windowsLieOverTheStatusLinesRow() {
        Label statusRow = new Label(host, SWT.NONE);
        floats.keepUnder(() -> statusRow, false);
        floats.show(List.of(window(1002, 6, 2, 3, 4, 50)));
        floats.show(List.of(window(1002, 6, 2, 3, 4, 50), window(1003, 6, 2, 3, 4, 200)));
        assertEquals(List.of(floats.canvas(1003), floats.canvas(1002), statusRow), Arrays.asList(host.getChildren()),
                "top first: the windows, then the status line's row");
    }

    /**
     * The command-line window's panel lies under every window and over the status line's row, as
     * a terminal draws a float over the command-line window: a {@code :} line typed in {@code q:}
     * that wraps, or a message of several lines, shows whole. The panel, made while windows are
     * shown, lies below the row until {@link FloatingWindows#restack}; closed, it is skipped.
     */
    @Test
    void windowsLieOverTheCommandLineWindowsPanel() {
        Label[] panel = {null};
        Label statusRow = new Label(host, SWT.NONE);
        floats.keepUnder(() -> panel[0], true);
        floats.keepUnder(() -> statusRow, false);
        floats.show(List.of(window(1002, 6, 2, 3, 4, 200)));
        assertEquals(List.of(floats.canvas(1002), statusRow), Arrays.asList(host.getChildren()), "no panel while closed");
        panel[0] = new Label(host, SWT.NONE); // q: opens: SWT adds a new child below the others
        floats.restack();
        assertEquals(List.of(floats.canvas(1002), panel[0], statusRow), Arrays.asList(host.getChildren()),
                "top first: the window, the panel, the status line's row");
        floats.show(List.of(window(1002, 6, 2, 3, 4, 200), window(1003, 6, 4, 1, 4, 250)));
        assertEquals(List.of(floats.canvas(1003), floats.canvas(1002), panel[0], statusRow), Arrays.asList(host.getChildren()),
                "a window drawn later lies over the panel too");
    }

    /**
     * The panel and the status line's row are moved only when out of place, since on macOS a moved
     * panel loses the keyboard. A window just made does not count: SWT adds it below them, and it is
     * moved over them.
     */
    @Test
    void aNewWindowLeavesThePanelAndTheStatusRowInPlace() {
        List<String> kept = List.of("panel", "row");
        List<String> windows = List.of("float", "new");
        assertTrue(FloatingWindows.inPlace(List.of("float", "panel", "row", "new"), windows, kept), "the new one at the bottom");
        assertTrue(FloatingWindows.inPlace(List.of("new", "float", "panel", "row"), windows, kept), "every window over them");
        assertTrue(FloatingWindows.inPlace(List.of("input", "float", "panel", "row"), windows, kept), "another overlay over them");
        assertFalse(FloatingWindows.inPlace(List.of("panel", "input", "float", "row"), windows, kept), "the panel over another overlay");
        assertFalse(FloatingWindows.inPlace(List.of("row", "panel"), windows, kept), "in the wrong order");
        assertFalse(FloatingWindows.inPlace(List.of("row"), windows, kept), "one not a child of the host");
        assertTrue(FloatingWindows.inPlace(List.of("new"), windows, List.of()), "none kept: nothing to move");
    }

    /**
     * A click that falls through a window taking no mouse (a notification) over the command-line
     * window's panel stops there: the text the panel covers is not what the user sees, and a click
     * on the editor would close the window. Over the status line's row, with the panel elsewhere,
     * it goes on to the text as before.
     */
    @Test
    void aClickThroughAWindowOverThePanelStopsThere() {
        Label panel = new Label(host, SWT.NONE);
        panel.setBounds(0, 0, 300, 300);
        Label statusRow = new Label(host, SWT.NONE);
        statusRow.setBounds(300, 0, 300, 300);
        floats.keepUnder(() -> panel, true);
        floats.keepUnder(() -> statusRow, false);
        floats.show(List.of(window(1003, 6, 2, 0, 20, 60))); // takes no mouse; at column 20, over the panel
        GridCanvas note = floats.canvas(1003);
        assertTrue(panel.getBounds().contains(note.getBounds().x, note.getBounds().y), "the note over the panel");
        mouse(note, SWT.MouseDown, 0, 0, 1);
        mouse(note, SWT.MouseUp, 0, 0, 1);
        assertEquals(List.of(), below, "stopped on the panel");
        assertEquals(List.of(), sent);

        panel.setBounds(0, 0, 10, 10); // the panel elsewhere, the status line's row under the note
        statusRow.setBounds(note.getBounds());
        mouse(note, SWT.MouseDown, 0, 0, 1);
        assertEquals(List.of("left press"), below, "the status line's row lets it through to the text");
    }

    @Test
    void aRedrawnWindowKeepsItsCanvasAndAGoneOneLosesIt() {
        floats.show(List.of(window(1002, 6, 2, 3, 4, 50), window(1003, 6, 2, 5, 4, 60)));
        GridCanvas first = floats.canvas(1002);
        GridCanvas second = floats.canvas(1003);
        floats.show(List.of(window(1002, 8, 2, 3, 4, 50)));
        assertSame(first, floats.canvas(1002));
        assertEquals(first.cellX(8), first.getBounds().width, "its new size");
        assertNull(floats.canvas(1003));
        assertTrue(second.isDisposed());
        floats.clear();
        assertFalse(floats.isShowing());
        assertTrue(first.isDisposed());
        assertEquals(0, host.getChildren().length);
    }

    @Test
    void disposingLeavesNothingBehindAndIsHarmlessAfterTheEditorWentAway() {
        floats.show(List.of(window(1002, 6, 2, 3, 4, 50)));
        floats.dispose();
        assertEquals(0, host.getChildren().length);
        floats.show(List.of(window(1002, 6, 2, 3, 4, 50)));
        host.dispose();
        floats.dispose(); // the canvases went with the editor
        floats.show(List.of(window(1004, 6, 2, 3, 4, 50))); // a late report: nothing to draw on
        assertFalse(floats.isShowing());
    }
}
