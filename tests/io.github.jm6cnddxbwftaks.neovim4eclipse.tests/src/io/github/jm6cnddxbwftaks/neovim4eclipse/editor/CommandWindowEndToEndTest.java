// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.ui.texteditor.ITextEditorExtension6;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;

/**
 * Neovim's command-line window ({@code q:}) in a real editor: drawn over the editor's bottom
 * ({@link NeovimWindowPanel}), every key Neovim's, Enter running the line, the focus elsewhere
 * closing it without running anything, {@code Ctrl-F} on the {@code :} box opening it.
 */
class CommandWindowEndToEndTest extends EndToEndTestBase {

    @AfterEach
    void closeTheWindow() {
        session.closeCommandWindowAsync(); // a failed test leaves no window for the next one
        waitUntil("the command-line window closed", TIMEOUT_MS, () -> !session.isCommandWindowOpen());
        settle();
        SessionProbe.lua(session, "vim.g.n4e_cmdwin = nil");
    }

    /**
     * The panel's canvas below the editor's widget, or {@code null} when it is closed. ui2's
     * windows and Neovim's popup menu are drawn as canvases there too, and are skipped
     * ({@link #isNeovimsOwnFloat}).
     */
    private GridCanvas canvasOf(Composite parent) {
        for (Control child : parent.getChildren()) {
            if (child instanceof GridCanvas canvas && !canvas.isDisposed() && !StatusLineRow.isRow(canvas) && !isNeovimsOwnFloat(canvas)) {
                return canvas;
            }
            if (child instanceof Composite composite) {
                GridCanvas found = canvasOf(composite);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** Waits for the panel to show a row holding {@code text}, and returns its canvas. */
    private GridCanvas panelShowing(String text) {
        waitUntil("the command-line window showing " + text, TIMEOUT_MS, () -> {
            settle();
            GridCanvas canvas = canvasOf(widget);
            return canvas != null && rowsOf(canvas.grid()).contains(text);
        }, () -> {
            GridCanvas canvas = canvasOf(widget);
            return canvas == null ? "; no panel" : "; it shows " + rowsOf(canvas.grid());
        });
        return canvasOf(widget);
    }

    /** The panel's frame: the editor's child that holds the panel's canvas. */
    private Control frameOf(GridCanvas canvas) {
        Control control = canvas;
        while (control.getParent() != widget) {
            control = control.getParent();
        }
        return control;
    }

    private static void key(Control control, int keyCode, char character, int stateMask) {
        Event event = new Event();
        event.keyCode = keyCode;
        event.character = character;
        event.stateMask = stateMask;
        event.doit = true;
        control.notifyListeners(SWT.KeyDown, event);
    }

    private static void keys(Control control, String text) {
        for (char c : text.toCharArray()) {
            key(control, Character.isLetter(c) ? Character.toLowerCase(c) : c, c, Character.isUpperCase(c) ? SWT.SHIFT : 0);
        }
    }

    private Object g(String name) {
        return SessionProbe.lua(session, "return vim.g." + name);
    }

    /**
     * A click on a history line in the panel puts Neovim's cursor there, and Enter runs that line:
     * the panel's mouse reaches Neovim's own, on the window's grid.
     */
    @Test
    void aClickOnAHistoryLineThenEnterRunsThatLine() {
        SessionProbe.lua(session, "vim.fn.histadd(':', 'let g:n4e_cmdwin = 2')");
        SessionProbe.lua(session, "vim.fn.histadd(':', 'let g:n4e_cmdwin = 3')");
        type(widget, "q:");
        GridCanvas canvas = panelShowing("let g:n4e_cmdwin = 2");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        String[] rows = rowsOf(canvas.grid()).split("\n");
        int row = 0; // the row that shows the line, after the window's ":" column
        while (row < rows.length - 1 && !rows[row].endsWith("let g:n4e_cmdwin = 2")) {
            row++;
        }
        Event press = new Event();
        press.button = 1;
        press.x = canvas.cellX(1) + 1;
        press.y = row * canvas.cellHeight() + 1;
        canvas.notifyListeners(SWT.MouseDown, press);
        canvas.notifyListeners(SWT.MouseUp, press);
        waitUntil("Neovim's cursor on the clicked line", TIMEOUT_MS,
                () -> "let g:n4e_cmdwin = 2".equals(String.valueOf(SessionProbe.lua(session, "return vim.api.nvim_get_current_line()"))));
        key(canvas, SWT.CR, SWT.CR, 0);
        waitUntil("the clicked line ran", TIMEOUT_MS, () -> Long.valueOf(2).equals(g("n4e_cmdwin")),
                () -> "; g:n4e_cmdwin is " + g("n4e_cmdwin"));
    }

    /**
     * Ex mode ({@code 1q:}) goes along to the file a line jumps to: its window is drawn over that file's editor and has
     * the keyboard there, though Neovim reported it while the editor left was still the attached one. Else the next
     * line would be typed into the file. ExModeTest has what Neovim does with the lines.
     */
    @Test
    void exModeIsDrawnOverTheEditorALineJumpsToAndTakesTheNextLine() throws Exception {
        ITextEditor other = openFile("other.txt", "o1\no2\n");
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        UiTestSupport.requireKeyboardFocus(widget, TIMEOUT_MS);
        jumpInExMode(other);
        GridCanvas there = canvasOf(widgetOf(other));
        assertNotNull(there, "Ex mode drawn over other.txt");
        waitUntil("Ex mode has the keyboard", TIMEOUT_MS, there::isFocusControl); // by itself: not given to it here
        keys(there, "1d");
        key(there, SWT.CR, SWT.CR, 0);
        expectText(other, "o2\n");
        expectText(editor, "alpha\nbeta\ngamma\n");
    }

    /** Opens Ex mode over the test's editor. */
    private GridCanvas openExMode() {
        type(widget, "1q:");
        waitUntil("Ex mode open", TIMEOUT_MS, () -> String.valueOf(SessionProbe.lua(session,
                "return vim.fn.win_gettype() .. vim.api.nvim_buf_get_name(0)")).matches("command.*Ex mode.*"));
        return panelShowing("");
    }

    /** Opens Ex mode over the test's editor and types {@code b other.txt} in it. */
    private void jumpInExMode(ITextEditor other) {
        GridCanvas canvas = openExMode();
        keys(canvas, "b other.txt");
        key(canvas, SWT.CR, SWT.CR, 0);
        waitForAttach(other, "other.txt");
    }

    /**
     * What an attach sends for Neovim's current window finds Ex mode's there after a jump, and is sent again
     * once that closes. Word wrap on in the editor left and off in the other: Neovim, whose window went along with
     * {@code 'wrap'} on, would wrap other.txt's lines where Eclipse does not.
     */
    @Test
    void afterExModeNeovimHasTheWordWrapOfTheEditorJumpedTo() throws Exception {
        afterAJumpNeovimHasTheWordWrapOfTheEditorJumpedTo(other -> {
            GridCanvas there = canvasOf(widgetOf(other));
            keys(there, "vi");
            key(there, SWT.CR, SWT.CR, 0);
        });
    }

    /** The same when Neovim mode is switched off, which closes Ex mode's window, and on again. */
    @Test
    void afterNeovimModeOffAndOnNeovimHasTheWordWrapOfTheEditorJumpedTo() throws Exception {
        afterAJumpNeovimHasTheWordWrapOfTheEditorJumpedTo(other -> {
            assertTrue(EditorAttachManager.getInstance().toggleNeovimMode(other), "Neovim mode off");
            waitUntil("Ex mode closed", TIMEOUT_MS, () -> !session.isCommandWindowOpen());
            settle();
            assertTrue(EditorAttachManager.getInstance().toggleNeovimMode(other), "Neovim mode on");
        });
    }

    private void afterAJumpNeovimHasTheWordWrapOfTheEditorJumpedTo(Consumer<ITextEditor> leaveExMode) throws Exception {
        ITextEditor other = openFile("other.txt", "o1\no2\n");
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        ((ITextEditorExtension6) editor).setWordWrap(true);
        try {
            waitUntil("Neovim wraps test.txt", TIMEOUT_MS, () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.wo.wrap")));
            jumpInExMode(other);
            leaveExMode.accept(other);
            waitUntil("Ex mode closed, other.txt not wrapped", TIMEOUT_MS, () -> "other.txt false".equals(SessionProbe.lua(session,
                    "return vim.fs.basename(vim.api.nvim_buf_get_name(0)) .. ' ' .. tostring(vim.wo.wrap)")),
                    () -> "; word wrap in Eclipse " + widgetOf(other).getWordWrap());
            assertFalse(widgetOf(other).getWordWrap(), "nor in Eclipse");
        } finally {
            ((ITextEditorExtension6) editor).setWordWrap(false);
        }
    }

    /**
     * Detach and Attach Neovim with Ex mode open: the attach ends it, since the editor no longer draws its window.
     * Left open, it would have Neovim in Insert mode, and the next line would be typed into the file.
     */
    @Test
    void exModeEndsWhenItsEditorIsAttachedAgain() throws Exception {
        openExMode();
        EditorAttachManager.getInstance().detach();
        EditorAttachManager.getInstance().attach(editor, true);
        waitForAttach(editor, "test.txt");
        waitUntil("Ex mode closed", TIMEOUT_MS, () -> !session.isCommandWindowOpen() && "n".equals(session.getMode()));
        UiTestSupport.requireKeyboardFocus(widget, TIMEOUT_MS);
        type(widget, "dd");
        expectText(editor, "beta\ngamma\n");
    }

    @Test
    void qColonShowsTheHistoryAndEnterRunsTheLineUnderTheCursor() {
        SessionProbe.lua(session, "vim.fn.histadd(':', 'let g:n4e_cmdwin = 1')");
        type(widget, "q:");
        GridCanvas canvas = panelShowing("let g:n4e_cmdwin = 1");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        keys(canvas, "k");
        key(canvas, SWT.CR, SWT.CR, 0);
        waitUntil("the line ran", TIMEOUT_MS, () -> Long.valueOf(1).equals(g("n4e_cmdwin")), () -> "; g:n4e_cmdwin " + g("n4e_cmdwin"));
        waitUntil("the panel closed", TIMEOUT_MS, () -> {
            settle();
            return canvasOf(widget) == null;
        });
        waitUntil("the editor has the focus back", TIMEOUT_MS, widget::isFocusControl);
    }

    /**
     * A {@code :} line typed in the window that wraps to two rows lies over the window, as a
     * terminal draws a float over the command-line window: its first row, the one being typed,
     * shows.
     */
    @Test
    void aWrappedColonLineTypedInTheWindowLiesOverIt() {
        type(widget, "q:");
        GridCanvas canvas = panelShowing("");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        keys(canvas, ":echo '" + "x".repeat(300) + "'"); // wider than any editor's columns
        Control frame = frameOf(canvas);
        waitUntil("ui2's two-row line over the window", TIMEOUT_MS, () -> {
            settle();
            for (Control child : widget.getChildren()) { // top first
                if (child == frame) {
                    return false;
                }
                if (child instanceof GridCanvas line && line.grid() != null && line.grid().height() >= 2
                        && rowsOf(line.grid()).contains(":echo 'x")) {
                    return true;
                }
            }
            return false;
        }, () -> "; children top first: " + Arrays.toString(widget.getChildren()));
        key(canvas, SWT.ESC, (char) SWT.ESC, 0);
    }

    /**
     * A plug-in's window open before {@code q:} lies over the panel once it opens. The panel, a new
     * child of the editor, is put over the status line's row and under the floats when it opens
     * ({@code NeovimWindowPanel.lieUnder}), and again at Neovim's next change of its windows,
     * which opening the window brings too, so this checks the outcome, not which of the two did it
     * ({@code FloatingWindowsTest} checks the restack itself).
     */
    @Test
    void aWindowOpenBeforeQColonLiesOverThePanel() {
        SessionProbe.lua(session, """
                local buf = vim.api.nvim_create_buf(false, true)
                vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'note' })
                vim.g.n4e_note = vim.api.nvim_open_win(buf, false,
                  { relative = 'editor', row = 1, col = 1, width = 10, height = 1, focusable = false })""");
        try {
            waitUntil("the note drawn", TIMEOUT_MS, () -> {
                settle();
                return !pluginFloats(widget).isEmpty();
            });
            GridCanvas note = pluginFloats(widget).get(0);
            type(widget, "q:");
            // Not panelShowing: the note is a canvas over the editor too, and could pass for the panel.
            Control[] frame = {null};
            waitUntil("the panel open", TIMEOUT_MS, () -> {
                settle();
                for (Control child : widget.getChildren()) {
                    if (child instanceof Composite composite && !(child instanceof GridCanvas) && canvasOf(composite) != null) {
                        frame[0] = child;
                    }
                }
                return frame[0] != null;
            });
            List<Control> topFirst = List.of(widget.getChildren());
            assertTrue(topFirst.indexOf(note) >= 0 && topFirst.indexOf(note) < topFirst.indexOf(frame[0]),
                    "the note over the panel: note at " + topFirst.indexOf(note) + ", panel at " + topFirst.indexOf(frame[0]));
        } finally {
            SessionProbe.lua(session, "pcall(vim.api.nvim_win_close, vim.g.n4e_note, true)");
        }
    }

    /**
     * Neovim's list of a word completed in the window lies right under the line being typed (the
     * window's first, so a short list opens below it), not over it: it is placed by the panel, not
     * by Neovim's rows. So does one a config opens by itself ({@code complete()}).
     */
    @Test
    void aCompletionsListLiesUnderTheLineTypedInTheWindow() {
        for (int i = 0; i < 3; i++) {
            SessionProbe.lua(session, "vim.fn.histadd(':', 'let g:n4e_listed" + i + " = 1')");
        }
        type(widget, "q:");
        GridCanvas canvas = panelShowing("let g:n4e_listed2");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        keys(canvas, "ggO");
        // No key behind the O: the session then takes the insert as one Eclipse types, as at a
        // person's typing speed; the list was not drawn in such an insert.
        waitUntil("an insert Eclipse would type in an editor", TIMEOUT_MS, () -> {
            settle();
            return session.isTypingMode() && session.isEclipseTypingReady() && !session.isNeovimDrivenInsert();
        });
        keys(canvas, "echo g:n4e_lis");
        panelShowing("echo g:n4e_lis");
        key(canvas, 'n', (char) ('n' & 0x1f), SWT.CTRL);
        waitUntilListUnderTheFirstLine(canvas, "n4e_listed1");
        key(canvas, SWT.ESC, (char) SWT.ESC, 0);
        waitUntil("normal mode", TIMEOUT_MS, () -> { // Esc reports insert mode first, as the completion ends
            settle();
            return "n".equals(session.getMode());
        });
        keys(canvas, "O");
        waitUntil("insert mode", TIMEOUT_MS, () -> {
            settle();
            return "i".equals(session.getMode());
        });
        SessionProbe.lua(session, "vim.schedule(function() vim.fn.complete(1, { 'one_offered', 'two_offered' }) end)");
        waitUntilListUnderTheFirstLine(canvas, "two_offered");
    }

    /** Waits for Neovim's popup menu, holding {@code text}, drawn with its top on the panel's second row. */
    private void waitUntilListUnderTheFirstLine(GridCanvas canvas, String text) {
        waitUntil("the list with " + text + " under the window's first line", TIMEOUT_MS, () -> {
            settle();
            int second = widget.getDisplay().map(canvas, widget, 0, canvas.cellHeight()).y;
            for (Control child : widget.getChildren()) {
                if (child instanceof GridCanvas list && list.grid() != null && list.grid().window() == -1
                        && rowsOf(list.grid()).contains(text) && list.getLocation().y == second) {
                    return true;
                }
            }
            return false;
        }, () -> "; children: " + Arrays.toString(widget.getChildren()) + ", the panel's: " + rowsOf(canvas.grid()));
    }

    /**
     * A plug-in's window over {@code q:} takes the mouse as in a terminal: the wheel scrolls it, and
     * a click right behind the {@code i} (before Eclipse hears of the insert) moves the keys there
     * with the insert going on. Nothing is typed into the document, and a click in the text ends
     * the insert.
     */
    @Test
    void aClickOnAWindowOverQColonDuringAnInsertMovesTheKeysThere() {
        String document = widget.getText();
        type(widget, "q:");
        GridCanvas canvas = panelShowing("");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        SessionProbe.lua(session, """
                local buf = vim.api.nvim_create_buf(false, true)
                local lines = {}
                for i = 1, 30 do lines[i] = 'item ' .. i end
                vim.api.nvim_buf_set_lines(buf, 0, -1, false, lines)
                vim.g.n4e_note = vim.api.nvim_open_win(buf, false,
                  { relative = 'editor', row = 1, col = 1, width = 12, height = 3 })""");
        try {
            waitUntil("the window drawn", TIMEOUT_MS, () -> {
                settle();
                return !pluginFloats(widget).isEmpty();
            });
            GridCanvas list = pluginFloats(widget).get(0);
            Event wheel = new Event();
            wheel.count = -3; // toward the user: down
            wheel.x = 5;
            wheel.y = 5;
            wheel.doit = true;
            list.notifyListeners(SWT.MouseVerticalWheel, wheel);
            waitUntil("the window scrolled", TIMEOUT_MS,
                    () -> !Long.valueOf(1).equals(SessionProbe.lua(session, "return vim.fn.line('w0', vim.g.n4e_note)")));

            keys(canvas, "i");
            Event press = new Event();
            press.button = 1;
            press.x = 5;
            press.y = list.cellHeight() + 2;
            list.notifyListeners(SWT.MouseDown, press);
            list.notifyListeners(SWT.MouseUp, press);
            keys(canvas, "zy");
            waitUntil("the letters typed in the window clicked", TIMEOUT_MS, () -> {
                settle();
                return Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.api.nvim_get_current_win() == vim.g.n4e_note"
                        + " and vim.api.nvim_get_current_line():find('zy', 1, true) ~= nil"));
            }, () -> "; Neovim is in " + SessionProbe.lua(session, "return vim.api.nvim_buf_get_name(0) .. ' ' .. vim.api.nvim_get_mode().mode"));
            assertTrue(canvas.isFocusControl(), "the panel keeps the keyboard");
            assertEquals(document, widget.getText(), "nothing typed into the editor");

            UiTestSupport.requireKeyboardFocus(widget, TIMEOUT_MS); // a click into the editor
            waitUntil("q: closed and the insert over, in the editor's window", TIMEOUT_MS, () -> {
                settle();
                return !session.isCommandWindowOpen() && "n".equals(session.getMode())
                        && Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.api.nvim_get_current_win() ~= vim.g.n4e_note"));
            });
            assertEquals(document, widget.getText(), "nor after the way back");
        } finally {
            SessionProbe.lua(session, "pcall(vim.api.nvim_win_close, vim.g.n4e_note, true)");
        }
    }

    /**
     * {@code Ctrl-N} in a window clicked during an insert in {@code q:} draws Neovim's list, as in
     * {@code q:} itself: every key is Neovim's there.
     */
    @Test
    void ctrlNInAWindowClickedOverQColonDrawsTheList() {
        type(widget, "q:");
        GridCanvas canvas = panelShowing("");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        SessionProbe.lua(session, """
                local buf = vim.api.nvim_create_buf(false, true)
                vim.api.nvim_buf_set_lines(buf, 0, -1, false, { '', 'n4e_first n4e_second' })
                vim.g.n4e_note = vim.api.nvim_open_win(buf, false,
                  { relative = 'editor', row = 1, col = 1, width = 24, height = 2 })""");
        try {
            waitUntil("the window drawn", TIMEOUT_MS, () -> {
                settle();
                return !pluginFloats(widget).isEmpty();
            });
            keys(canvas, "i");
            // Eclipse would type such an insert in an editor, and the list was not drawn then.
            waitUntil("an insert Eclipse would type in an editor", TIMEOUT_MS, () -> {
                settle();
                return session.isTypingMode() && session.isEclipseTypingReady() && !session.isNeovimDrivenInsert();
            });
            GridCanvas note = pluginFloats(widget).get(0);
            Event press = new Event();
            press.button = 1;
            press.x = 5;
            press.y = 2;
            note.notifyListeners(SWT.MouseDown, press);
            note.notifyListeners(SWT.MouseUp, press);
            keys(canvas, "n4e");
            key(canvas, 'n', (char) ('n' & 0x1f), SWT.CTRL);
            waitUntil("the list drawn", TIMEOUT_MS, () -> {
                settle();
                for (Control child : widget.getChildren()) {
                    if (child instanceof GridCanvas list && list.grid() != null && list.grid().window() == -1
                            && rowsOf(list.grid()).contains("n4e_second")) {
                        return true;
                    }
                }
                return false;
            });
        } finally {
            SessionProbe.lua(session, "vim.cmd.stopinsert() pcall(vim.api.nvim_win_close, vim.g.n4e_note, true) return 0");
        }
    }

    /**
     * A line of Ex mode that asks ({@code :s///c}) runs in the document's window and waits for the
     * answer there: Ex mode stays open, for the next line.
     */
    @Test
    void anExModeLineThatAsksKeepsExModeOpen() {
        document.set("one two\n");
        settle();
        type(widget, "1q:");
        waitUntil("Ex mode open, with the keyboard", TIMEOUT_MS, () -> {
            settle();
            return session.isCommandWindowOpen() && canvasOf(widget) != null && canvasOf(widget).isFocusControl();
        });
        GridCanvas canvas = canvasOf(widget);
        keys(canvas, "s/one/1/c");
        key(canvas, SWT.CR, SWT.CR, 0);
        waitUntil("the question", TIMEOUT_MS, () -> {
            settle();
            return Arrays.stream(widget.getChildren()).anyMatch(child -> child instanceof GridCanvas asks
                    && asks.grid() != null && rowsOf(asks.grid()).contains("replace with"));
        });
        keys(canvas, "y");
        waitUntil("replaced", TIMEOUT_MS, () -> {
            settle();
            return document.get().startsWith("1 two");
        });
        assertEquals(":", SessionProbe.lua(session, "return vim.fn.getcmdwintype()"), "Ex mode still open");
        assertEquals("command", SessionProbe.lua(session, "return vim.fn.win_gettype()"), "and Neovim in it");
    }

    /**
     * {@code q:} closed with no autocommands leaves Neovim's {@code getcmdwintype()} set until the
     * next {@code q:}, with no window to close: the guard that closes {@code q:} when Neovim is in the
     * editor's window finds nothing to try.
     */
    @Test
    void qColonClosedWithoutAutocommandsStartsNoEndlessRound() {
        assertClosesTriedAtMost(0, "return close()", "vim.cmd('noautocmd close')");
    }

    /**
     * A close Neovim refuses is tried once as Neovim enters the editor's window and once as it waits
     * there, not at every wait for a key: each try brings the next wait, so that never ended.
     */
    @Test
    void aRefusedCloseOfQColonIsNotTriedForEver() {
        assertClosesTriedAtMost(2, "", """
                for _, win in ipairs(vim.api.nvim_list_wins()) do
                  if vim.api.nvim_win_get_buf(win) == vim.g.n4e_doc and vim.fn.win_gettype(win) == '' then
                    vim.api.nvim_set_current_win(win)
                  end
                end""");
    }

    /** Opens {@code q:}, lets {@code leave} take Neovim out of it, and counts the guard's closes, done by {@code close}. */
    private void assertClosesTriedAtMost(int most, String close, String leave) {
        SessionProbe.lua(session, "vim.g.n4e_doc = vim.api.nvim_get_current_buf() return 0");
        type(widget, "q:");
        GridCanvas canvas = panelShowing("");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        SessionProbe.lua(session, """
                local cmdwin = package.loaded['neovim4eclipse.cmdwin']
                vim.g.n4e_closes = 0
                local close = cmdwin.close
                cmdwin.close = function() vim.g.n4e_closes = vim.g.n4e_closes + 1 %s end
                package.loaded['n4e_close'] = close
                %s
                return 0""".formatted(close, leave));
        try {
            for (int round = 0; round < 5; round++) { // each answer comes after a wait for a key
                SessionProbe.lua(session, "return 0");
                settle();
            }
            assertTrue(((Number) g("n4e_closes")).intValue() <= most, "closes tried: " + g("n4e_closes"));
        } finally {
            SessionProbe.lua(session, "package.loaded['neovim4eclipse.cmdwin'].close = package.loaded['n4e_close']"
                    + " package.loaded['n4e_close'] = nil require('vim._core.cmdwin')._cleanup() return 0");
        }
    }

    /**
     * A plug-in closes {@code q:} while the user types in it: the insert ends with it, and what is
     * typed next is no text in the document.
     */
    @Test
    void qColonClosedByAPluginDuringAnInsertEndsTheInsert() {
        String document = widget.getText();
        type(widget, "q:");
        GridCanvas canvas = panelShowing("");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        keys(canvas, "iabc");
        panelShowing("abc");
        SessionProbe.lua(session, "vim.api.nvim_win_close(vim.api.nvim_get_current_win(), true) return 0");
        waitUntil("q: closed, the editor with the keyboard, in Normal mode", TIMEOUT_MS, () -> {
            settle();
            return !session.isCommandWindowOpen() && widget.isFocusControl() && "n".equals(session.getMode())
                    && "n".equals(SessionProbe.lua(session, "return vim.api.nvim_get_mode().mode"));
        });
        type(widget, "l"); // a letter in an insert, a motion in Normal mode
        waitUntil("the l handled", TIMEOUT_MS, () -> {
            settle();
            return Long.valueOf(1).equals(SessionProbe.lua(session, "return vim.api.nvim_win_get_cursor(0)[2]"));
        });
        assertEquals(document, widget.getText());
    }

    /**
     * A click on a window over {@code q:} that shows a file goes back to that file's editor, as any
     * enter of a file does; {@code q:} closes then, so that the keyboard goes where Neovim is and no
     * key meant for {@code q:} runs in the document unseen.
     */
    @Test
    void aClickOnAWindowShowingTheFileOverQColonClosesQColon() {
        String document = widget.getText();
        SessionProbe.lua(session, "vim.g.n4e_doc = vim.api.nvim_get_current_buf() return 0");
        type(widget, "q:");
        GridCanvas canvas = panelShowing("");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        SessionProbe.lua(session, """
                vim.g.n4e_note = vim.api.nvim_open_win(vim.g.n4e_doc, false,
                  { relative = 'editor', row = 1, col = 1, width = 12, height = 2 })""");
        try {
            waitUntil("the window drawn", TIMEOUT_MS, () -> {
                settle();
                return !pluginFloats(widget).isEmpty();
            });
            keys(canvas, "i");
            GridCanvas peek = pluginFloats(widget).get(0);
            Event press = new Event();
            press.button = 1;
            press.x = 5;
            press.y = 2;
            peek.notifyListeners(SWT.MouseDown, press);
            peek.notifyListeners(SWT.MouseUp, press);
            waitUntil("q: closed, the editor with the keyboard, in Normal mode", TIMEOUT_MS, () -> {
                settle();
                return !session.isCommandWindowOpen() && widget.isFocusControl() && "n".equals(session.getMode());
            });
            assertEquals(document, widget.getText(), "the file as it was");
        } finally {
            SessionProbe.lua(session, "pcall(vim.api.nvim_win_close, vim.g.n4e_note, true)");
        }
    }

    @Test
    void insertModeInTheWindowTypesIntoNeovimNotTheEditor() {
        String document = widget.getText();
        type(widget, "q:");
        GridCanvas canvas = panelShowing("");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        keys(canvas, "iabc");
        panelShowing("abc");
        assertEquals("i", session.getMode(), "Neovim's insert, in its window");
        assertEquals(document, widget.getText(), "nothing typed into the editor");
    }

    @Test
    void theFocusInTheEditorClosesTheWindowAndRunsNothing() {
        type(widget, "q:");
        GridCanvas canvas = panelShowing("");
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
        keys(canvas, "ilet g:n4e_cmdwin = 2");
        panelShowing("let g:n4e_cmdwin = 2");
        UiTestSupport.requireKeyboardFocus(widget, TIMEOUT_MS); // a click into the editor
        waitUntil("the window closed", TIMEOUT_MS, () -> {
            settle();
            return !session.isCommandWindowOpen() && canvasOf(widget) == null;
        });
        assertEquals(null, g("n4e_cmdwin"), "the line did not run");
        waitUntil("normal mode", TIMEOUT_MS, () -> "n".equals(session.getMode()));
    }

    @Test
    void ctrlFOnTheColonLineOpensTheWindowWithItsLine() {
        openCommandLine(widget, "echo 42");
        // On Neovim's line, Vim's Ctrl keys come through Eclipse's key bindings (SendKeyHandler), as here.
        EditorAttachManager.getInstance().activeControllerForTests().sendKey("<C-f>");
        GridCanvas canvas = panelShowing("echo 42");
        waitUntil("the command-line window open", TIMEOUT_MS, session::isCommandWindowOpen);
        UiTestSupport.requireKeyboardFocus(canvas, TIMEOUT_MS);
    }
}
