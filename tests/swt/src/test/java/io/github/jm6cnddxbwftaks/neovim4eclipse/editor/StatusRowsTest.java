// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BottomRows;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.StatusLines;

/**
 * {@link StatusRows}: an editor's status row outlives the controller that asked for it, so an
 * editor in the background keeps its window's line ({@code 'laststatus'} 2 shows every window's).
 * The row itself is {@code StatusLineRowTest}'s; two editors side by side in a real workbench are
 * {@code StatusBarEndToEndTest}'s.
 */
class StatusRowsTest {

    private Shell shell;
    private StyledText first;
    private StyledText second;
    private final StatusRows rows = new StatusRows(UiExecutor.IMMEDIATE);

    @BeforeEach
    void open() {
        shell = new Shell(Display.getDefault());
        shell.setLayout(new FillLayout());
        first = new StyledText(shell, SWT.MULTI);
        second = new StyledText(shell, SWT.MULTI);
        shell.setSize(600, 300);
        shell.open();
        shell.layout(true, true);
    }

    @AfterEach
    void close() {
        shell.dispose();
    }

    /** A session's lines, as {@code NeovimSession} keeps and sends them. */
    private static final class FakeSource implements StatusRows.Source {
        final List<Consumer<GridSnapshot>> lineListeners = new CopyOnWriteArrayList<>();
        final List<Consumer<BottomRows>> rowsListeners = new CopyOnWriteArrayList<>();
        final Map<Integer, GridSnapshot> last = new HashMap<>();
        BottomRows bottomRows = BottomRows.DEFAULT;

        /** Neovim reports other rows ({@code :set ls=0}, {@code :set ch=0}). */
        void report(BottomRows rows) {
            bottomRows = rows;
            rowsListeners.forEach(l -> l.accept(rows));
        }

        void send(GridSnapshot line) {
            last.put(line.window(), line);
            lineListeners.forEach(l -> l.accept(line));
        }

        @Override public void addStatusLineListener(Consumer<GridSnapshot> l) { lineListeners.add(l); }
        @Override public void removeStatusLineListener(Consumer<GridSnapshot> l) { lineListeners.remove(l); }
        @Override public void addBottomRowsListener(Consumer<BottomRows> l) { rowsListeners.add(l); }
        @Override public void removeBottomRowsListener(Consumer<BottomRows> l) { rowsListeners.remove(l); }
        @Override public BottomRows bottomRows() { return bottomRows; }
        @Override public GridSnapshot statusLine(int window) { return last.get(window); }
        final List<String> widths = new CopyOnWriteArrayList<>();
        @Override public void setStatusLineWidthAsync(int window, int columns) { widths.add(window + "x" + columns); }
    }

    /** A line of {@code window} as {@code LuaScripts.STATUS_LINE} answers it. */
    private static GridSnapshot line(int window, String content) {
        List<String> cells = content.codePoints().mapToObj(Character::toString).toList();
        List<Integer> hl = cells.stream().map(c -> 1).toList();
        return StatusLines.of(window, List.of(true, cells, hl, List.of(List.of(0xFFFFFF, 0x333333, false, false, false, false, false))));
    }

    private static String shown(StatusLineRow row) {
        GridCanvas canvas = row.canvasForTests();
        return canvas.isVisible() && canvas.grid() != null ? canvas.grid().row(0).strip() : null;
    }

    /**
     * Two editors, each with its window: a line reaches its own editor's row whichever editor last
     * asked (the one with the keyboard), and the next controller of an editor gets the same row.
     */
    @Test
    void eachEditorKeepsItsRowAndShowsItsWindowsLine() {
        FakeSource session = new FakeSource();
        Object firstWindow = new Object();
        Object secondWindow = new Object();
        StatusLineRow firstRow = rows.rowFor(first, firstWindow, () -> 1000, session);
        StatusLineRow secondRow = rows.rowFor(second, secondWindow, () -> 1001, session); // the keyboard moved
        session.send(line(1000, "notes.txt"));
        session.send(line(1001, "ideas.txt"));
        assertEquals("notes.txt", shown(firstRow), "the editor in the background shows its line");
        assertEquals("ideas.txt", shown(secondRow));
        assertSame(firstRow, rows.rowFor(first, firstWindow, () -> 1000, session), "back to the first editor: the same row");
        assertEquals(1, session.lineListeners.size(), "one listener for every row");
        int margin = first.getBottomMargin();
        session.report(new BottomRows(1, 0)); // :set ch=0
        assertTrue(first.getBottomMargin() < margin, "the background editor's command line row goes too");
    }

    /** A row made for an editor shows its window's last line at once, before Neovim sends again. */
    /**
     * A row draws its window's newest line when it paints, not the line its task was made for:
     * listeners run outside the tracker's lock (core/StatusTracker), so an older line's task can
     * come after a newer line was kept. Example: the session keeps {@code INSERT}, then the
     * listener hears the older {@code NORMAL}; the row shows {@code INSERT}.
     */
    @Test
    void aRowDrawsItsWindowsNewestLineNotTheOneItHeard() {
        FakeSource session = new FakeSource();
        StatusLineRow row = rows.rowFor(first, new Object(), () -> 1000, session);
        session.last.put(1000, line(1000, " INSERT  a.c"));
        session.lineListeners.forEach(l -> l.accept(line(1000, " NORMAL  a.c")));
        assertEquals("INSERT  a.c", shown(row));
    }

    @Test
    void aNewRowShowsTheLastLineAtOnce() {
        FakeSource session = new FakeSource();
        session.send(line(1000, "notes.txt"));
        assertEquals("notes.txt", shown(rows.rowFor(first, new Object(), () -> 1000, session)));
    }

    /**
     * A new editor before its first attach: its window does not exist yet (the token reads
     * {@link StatusRows#NO_WINDOW}), and the row keeps the status line's row and the command line's,
     * so that the attach's first size already leaves both out. When the window opens and its first
     * line comes, the margin stays as it was: Neovim's screen is not resized a row. Example: before,
     * the row was taken away here, an editor of 23 rows sent 24, and a picker opened at once was laid
     * out a row off.
     */
    @Test
    void aNewEditorKeepsTheStatusRowBeforeItsWindowOpens() {
        FakeSource session = new FakeSource();
        int[] id = { StatusRows.NO_WINDOW };
        int before = first.getBottomMargin();
        StatusLineRow row = rows.rowFor(first, new Object(), () -> id[0], session);
        int kept = before + BottomRows.DEFAULT.total() * first.getLineHeight();
        assertEquals(kept, first.getBottomMargin(), "both rows before any window or line");
        rows.showLastLines(); // as the attach does, still before the window opens
        assertEquals(kept, first.getBottomMargin(), "a line of no window takes nothing away");
        assertEquals(null, shown(row));

        id[0] = 1000;
        session.send(line(1000, "notes.txt"));
        assertEquals(kept, first.getBottomMargin(), "the first line changes no margin");
        assertEquals("notes.txt", shown(row));
    }

    /**
     * A line of no rows (a closed window's, whose token still names it; with {@code 'laststatus'} 3
     * a background editor's) leaves the row empty, and its margin as it was: only the session's
     * rows change the margin. Example: before, the margin lost the status row here, and the editor,
     * back in front, sent a size one row too tall until its line came.
     */
    @Test
    void aLineOfNoRowsLeavesTheRowEmpty() {
        FakeSource session = new FakeSource();
        StatusLineRow row = rows.rowFor(first, new Object(), () -> 1000, session);
        session.send(line(1000, "notes.txt"));
        int margin = first.getBottomMargin();
        session.send(StatusLines.none(1000));
        assertEquals(null, shown(row));
        assertEquals(margin, first.getBottomMargin(), "the row kept, empty");
    }

    /**
     * {@code :set laststatus=0}: Neovim reports no status rows, and every editor's status row goes,
     * the one in the background too; the command line's stays. {@code :set laststatus=2} brings them
     * back, with the lines they drew.
     */
    @Test
    void theSessionsRowsDecideTheMargin() {
        FakeSource session = new FakeSource();
        StatusLineRow firstRow = rows.rowFor(first, new Object(), () -> 1000, session);
        rows.rowFor(second, new Object(), () -> 1001, session);
        session.send(line(1000, "notes.txt"));
        int line = first.getLineHeight();
        int bare = first.getBottomMargin() - 2 * line;
        session.report(new BottomRows(0, 1));
        assertEquals(bare + line, first.getBottomMargin(), "the command line's row only");
        assertEquals(bare + line, second.getBottomMargin(), "the background editor's too");
        assertEquals(null, shown(firstRow));
        session.report(BottomRows.DEFAULT);
        assertEquals(bare + 2 * line, first.getBottomMargin());
        assertEquals("notes.txt", shown(firstRow));
    }

    /**
     * A restarted Neovim: the editor it attaches to keeps its row, its height and its line (made
     * anew, it would start a row lower and resize Neovim's window twice); the other editors' rows go
     * (their window ids are the old Neovim's); the listeners move.
     */
    @Test
    void anotherNeovimKeepsTheAttachedEditorsRowAndDropsTheOthers() {
        FakeSource before = new FakeSource();
        Object window = new Object();
        StatusLineRow kept = rows.rowFor(first, window, () -> 1000, before);
        rows.rowFor(second, new Object(), () -> 1001, before);
        before.send(line(1000, "notes.txt"));
        int margin = first.getBottomMargin();
        FakeSource after = new FakeSource();
        assertSame(kept, rows.rowFor(first, window, () -> 1000, after));
        assertEquals("notes.txt", shown(kept), "its line until the new Neovim sends one");
        assertEquals(margin, first.getBottomMargin(), "the same height");
        assertEquals(1, rows.size(), "the other editor's old row went");
        assertEquals(0, before.lineListeners.size(), "no longer listening to the old Neovim");
        assertEquals(1, after.lineListeners.size());
        after.send(line(1000, "notes.txt [new]"));
        assertEquals("notes.txt [new]", shown(kept));
        assertTrue(!after.widths.isEmpty() && after.widths.stream().allMatch(w -> w.startsWith("1000x")),
                "the editor's width reported again, to the new Neovim: " + after.widths);
    }

    /**
     * A restarted Neovim reported its rows while it started: the kept row takes them at once. With
     * the same config they are the ones it had, and the margin stays; with another (init.lua changed
     * {@code 'cmdheight'} 0 to 1 before Restart Neovim) it changes once.
     */
    @Test
    void aKeptRowTakesTheNewNeovimsRows() {
        FakeSource before = new FakeSource();
        before.report(new BottomRows(1, 0));
        Object window = new Object();
        rows.rowFor(first, window, () -> 1000, before);
        before.send(line(1000, "notes.txt"));
        int margin = first.getBottomMargin();
        FakeSource same = new FakeSource();
        same.bottomRows = new BottomRows(1, 0);
        rows.rowFor(first, window, () -> 1000, same);
        assertEquals(margin, first.getBottomMargin(), "the same config: nothing moves");
        FakeSource other = new FakeSource(); // Neovim's defaults: 'cmdheight' 1
        rows.rowFor(first, window, () -> 1000, other);
        assertEquals(margin + first.getLineHeight(), first.getBottomMargin(), "the new Neovim's row");
    }

    /**
     * A background editor's window closed: Eclipse hears of it first and the editor's token reads
     * no id, so the line of no rows Neovim sends after finds the row by that and hides it.
     */
    @Test
    void aClosedWindowsRowHidesThoughTheTokenNoLongerNamesIt() {
        FakeSource session = new FakeSource();
        int[] id = { 1000 };
        StatusLineRow row = rows.rowFor(first, new Object(), () -> id[0], session);
        session.send(line(1000, "notes.txt"));
        id[0] = StatusRows.NO_WINDOW;
        session.send(StatusLines.none(1000));
        assertEquals(null, shown(row));
    }

    /**
     * The other order: the line of no rows is sent while the token still names the window, and
     * Eclipse forgets the window before the UI thread shows the line.
     */
    @Test
    void aClosedWindowsRowHidesWhicheverThreadIsFirst() {
        java.util.List<Runnable> queued = new java.util.ArrayList<>();
        StatusRows queuedRows = new StatusRows(new UiExecutor() {
            @Override public boolean isAvailable() { return true; }
            @Override public boolean isUiThread() { return true; }
            @Override public void asyncExec(Runnable work) { queued.add(work); }
            @Override public void syncExec(Runnable work) { work.run(); }
            @Override public void timerExec(int delayMs, Runnable work) { work.run(); }
        });
        FakeSource session = new FakeSource();
        int[] id = { 1000 };
        StatusLineRow row = queuedRows.rowFor(first, new Object(), () -> id[0], session);
        session.send(line(1000, "notes.txt"));
        session.send(StatusLines.none(1000));
        id[0] = StatusRows.NO_WINDOW;
        queued.forEach(Runnable::run);
        assertEquals(null, shown(row));
    }

    /** Neovim leaves an editor for good (Detach Neovim): its row and margin go, the other editor's stay. */
    @Test
    void aReleasedEditorLosesItsRow() {
        FakeSource session = new FakeSource();
        int bare = first.getBottomMargin();
        rows.rowFor(first, new Object(), () -> 1000, session);
        rows.rowFor(second, new Object(), () -> 1001, session);
        assertTrue(first.getBottomMargin() > bare, "the command line's row");
        rows.release(first);
        assertEquals(bare, first.getBottomMargin(), "the widget's own margin back");
        assertEquals(1, rows.size());
    }

    /** An ended Neovim's rows go and its listeners are removed; a newer one's are left alone. */
    @Test
    void anEndedNeovimsRowsGo() {
        FakeSource ended = new FakeSource();
        rows.rowFor(first, new Object(), () -> 1000, ended);
        FakeSource newer = new FakeSource();
        rows.rowFor(second, new Object(), () -> 1000, newer);
        rows.release(ended);
        assertEquals(1, rows.size(), "the newer Neovim's row stays");
        assertEquals(1, newer.lineListeners.size());
        rows.release(newer);
        assertEquals(0, rows.size());
        assertEquals(0, newer.lineListeners.size(), "no longer listening");
    }

    /** A disposed editor's row goes with it. */
    @Test
    void aClosedEditorsRowGoes() {
        FakeSource session = new FakeSource();
        rows.rowFor(first, new Object(), () -> 1000, session);
        rows.rowFor(second, new Object(), () -> 1001, session);
        second.dispose();
        assertEquals(1, rows.size());
    }
}
