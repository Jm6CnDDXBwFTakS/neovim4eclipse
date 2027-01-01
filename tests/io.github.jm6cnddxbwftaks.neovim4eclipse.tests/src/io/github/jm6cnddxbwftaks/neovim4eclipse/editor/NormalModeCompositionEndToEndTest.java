// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Event;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil;

/**
 * An input method's composition in the text outside an insert Eclipse types ({@link LineInputMethod},
 * {@code LineComposition.composesInNeovim}): in Normal mode the keys are Neovim's, so the composing
 * text stays out of the document, and only the commit reaches Neovim, as typed keys. Before, the
 * text widget composed into the document: each step went into Neovim's buffer and undo history, the
 * editor showed unsaved changes, and {@code u} brought the composing text back as text.
 *
 * <p>The events are synthetic, as in {@code LineInputMethodTest}: a composing step is an
 * {@code ImeComposition} event sent to the text widget, which reaches the display's filters as a
 * real one does; a commit is {@code LineInputMethod.composed} with a committed count, which no
 * synthetic event carries (the count is the IME object's). A real input method composes in
 * {@code InputMethodEndToEndTest}. The file is
 * "alpha\nbeta\ngamma\n", the cursor on beta's t.
 */
class NormalModeCompositionEndToEndTest extends EndToEndTestBase {

    private static final String TEXT = "alpha\nbeta\ngamma\n";

    @BeforeEach
    void cursorOnBetasT() {
        SessionProbe.lua(session, "vim.api.nvim_win_set_cursor(0, { 2, 2 })");
        waitUntil("the editor's caret on beta's t", TIMEOUT_MS, () -> {
            settle();
            return widget.getCaretOffset() == 8;
        });
    }

    private LineInputMethod lineInput() {
        return EditorAttachManager.getInstance().activeControllerForTests().lineInputForTests();
    }

    /** One composing step, as the text widget gets it from SWT; answers the event, its type cleared if a filter took it. */
    private Event composing(String text) {
        return composingAt(text, 0, 0);
    }

    /** {@link #composing}, replacing {@code start..end} of the text if the widget takes it, as SWT says. */
    private Event composingAt(String text, int start, int end) {
        Event e = new Event();
        e.detail = SWT.COMPOSITION_CHANGED;
        e.text = text;
        e.start = start;
        e.end = end;
        e.doit = true;
        widget.notifyListeners(SWT.ImeComposition, e);
        return e;
    }

    /** Neovim's own text of test.txt, lines joined by \n. */
    private String buffer() {
        return String.valueOf(SessionProbe.lua(session, "return table.concat(vim.api.nvim_buf_get_lines(0, 0, -1, false), '\\n')"));
    }

    /** Neovim's undo state: the change it is at, and whether the buffer is modified. */
    private String undoState() {
        return String.valueOf(SessionProbe.lua(session, "return vim.fn.undotree().seq_cur .. ' ' .. tostring(vim.bo.modified)"));
    }

    private void expectMode(String mode) {
        waitUntil("Neovim in mode " + mode, TIMEOUT_MS, () -> {
            settle();
            return mode.equals(session.getMode());
        }, () -> "; mode " + session.getMode());
    }

    /** Composing in Normal mode changes neither text, nor Neovim's undo history, nor the unsaved mark. */
    @Test
    void composingInNormalModeLeavesBothTextsAndTheUndoHistoryAlone() {
        for (String step : new String[] { "ｋ", "か", "可" }) {
            Event e = composing(step);
            assertEquals(SWT.None, e.type, "the filter took the composing step " + step);
            assertTrue(e.doit, "not refused: on macOS a refused commit makes Cocoa send the raw Enter");
        }
        assertEquals(TEXT, document.get(), "nothing composed in the document");
        Rectangle caret = widget.getCaret().getBounds();
        assertTrue(lineInput().boxForTests().getVisible(), "the composing text is shown");
        assertEquals(caret.x, lineInput().boxForTests().getBounds().x, "at the editor's caret, on Neovim's cursor");
        assertEquals(caret.y, lineInput().boxForTests().getBounds().y);
        composing(""); // the composition dropped (Esc in the input method)
        settle();
        assertFalse(lineInput().boxForTests().getVisible(), "nothing composing");
        assertEquals(TEXT, document.get());
        assertEquals(TEXT.stripTrailing(), buffer());
        assertEquals("0 false", undoState(), "no undo step, not modified");
        assertFalse(editor.isDirty(), "no unsaved changes");
    }

    /**
     * A commit in Normal mode is typed into Neovim as keys: after {@code r} its character replaces
     * the cursor's. While {@code r} waits Neovim reports Replace mode, which alone would read as an
     * insert Eclipse types: the composing text went into the document there.
     */
    @Test
    void aCommitAfterRReplacesTheCharacterUnderTheCursor() {
        type(widget, 'r');
        waitUntil("Neovim waiting for r's character", TIMEOUT_MS, () -> {
            settle();
            return session.isWaitingForArgument();
        }, () -> "; mode " + session.getMode());
        Event e = composing("か");
        assertEquals(SWT.None, e.type, "the filter took the composing step");
        assertEquals(TEXT, document.get(), "nothing composed in the document");
        lineInput().composed("か", 1);
        expectText("alpha\nbeかa\ngamma\n");
        assertEquals("alpha\nbeかa\ngamma", buffer());
        assertEquals("1 true", undoState(), "one change");
    }

    /**
     * A click in the text while composing in Normal mode moves Neovim's cursor and ends the
     * composition unsent. Neovim's mouse takes the press before any other display filter, and on
     * the line only closing the line ended a composition: here it stayed at the old cursor.
     */
    @Test
    void aClickWhileComposingEndsTheCompositionUnsent() {
        SessionProbe.lua(session, "vim.keymap.set('n', 'か', function() vim.g.ka_keys = (vim.g.ka_keys or 0) + 1 end)");
        try {
            clickWhileComposing();
        } finally {
            SessionProbe.lua(session, "pcall(vim.keymap.del, 'n', 'か') vim.g.ka_keys = nil");
        }
    }

    private void clickWhileComposing() {
        composing("か");
        assertTrue(lineInput().boxForTests().getVisible(), "composing");
        org.eclipse.swt.graphics.Point at = widget.getLocationAtOffset(2); // alpha's p
        for (int type : new int[] { SWT.MouseDown, SWT.MouseUp }) {
            Event click = new Event();
            click.x = at.x + 1;
            click.y = at.y + 1;
            click.button = 1;
            click.stateMask = type == SWT.MouseUp ? SWT.BUTTON1 : 0;
            widget.notifyListeners(type, click);
        }
        waitUntil("Neovim's cursor at the click", TIMEOUT_MS, () -> {
            settle();
            return "1,2".equals(SessionProbe.lua(session, "local c = vim.api.nvim_win_get_cursor(0) return c[1] .. ',' .. c[2]"));
        });
        assertFalse(lineInput().boxForTests().getVisible(), "the composition ended");
        assertEquals(0L, SessionProbe.lua(session, "return vim.g.ka_keys or 0"), "nothing committed");
        assertEquals(TEXT, document.get());
    }

    /**
     * A committed {@code i} (raw letters, as Pinyin commits them on Enter) starts an insert that
     * Eclipse types. The commit's own key press comes after the insert began here, the latest it
     * can: it is still dropped, not typed as a second {@code i}. On macOS the latest is at once: SWT presses
     * it in the call that brings the commit, and a later {@code i} is the user's own.
     */
    @Test
    void aCommittedIStartsAnInsertEclipseTypes() {
        lineInput().composed("i", 1);
        if (!PlatformUtil.isMac()) {
            expectMode("i");
        }
        type(widget, 'i'); // the commit's echo
        expectMode("i");
        type(widget, "x");
        type(widget, "\u001b");
        expectMode("n");
        expectText("alpha\nbexta\ngamma\n");
        assertEquals("alpha\nbexta\ngamma", buffer(), "Neovim has the insert, once");
    }

    /** A committed {@code dd} is two keys: one line deleted, once. */
    @Test
    void aCommittedDdDeletesOneLine() {
        lineInput().composed("dd", 2);
        expectText("alpha\ngamma\n");
        assertEquals("alpha\ngamma", buffer());
    }

    /** A committed {@code :} opens the line, and the next composition is drawn at the line's cursor. */
    @Test
    void aCommittedColonOpensTheLineWhereTheNextCompositionIsDrawn() {
        Rectangle caret = widget.getCaret().getBounds();
        lineInput().composed(":", 1);
        expectCommandLine(":");
        // Sent again until the line is drawn: before that, the line has no cursor cell to draw at.
        waitUntil("the composing text at the line's cursor, not at the caret", TIMEOUT_MS, () -> {
            settle();
            composing("か");
            return lineInput().boxForTests() != null && lineInput().boxForTests().getVisible()
                    && lineInput().boxForTests().getBounds().y != caret.y;
        }, () -> "; box " + (lineInput().boxForTests() == null ? null : lineInput().boxForTests().getBounds())
                + ", caret " + caret);
        assertNotEquals(caret.y, lineInput().boxForTests().getBounds().y);
        composing("");
        type(widget, "\u001b");
        expectCommandLine("");
        assertEquals(TEXT, document.get());
        // The line closed into Normal mode, where the filters stay on: the caret is back in the text
        // all the same, where the next composition stands.
        settle();
        assertEquals(widget.getLocationAtOffset(widget.getCaretOffset()), widget.getCaret().getLocation(),
                "the caret back at its offset, not on the line's last cell");
    }

    /** Replace mode is Neovim's to type: composing leaves the document alone, the commit replaces one character in both texts. */
    @Test
    void inReplaceModeACommitReplacesOneCharacterInBothTexts() {
        type(widget, 'R');
        expectMode("R");
        Event e = composing("か");
        assertEquals(SWT.None, e.type, "the filter took the composing step");
        assertEquals(TEXT, document.get(), "nothing composed in the document");
        lineInput().composed("か", 1);
        type(widget, "\u001b");
        expectMode("n");
        expectText("alpha\nbeかa\ngamma\n");
        assertEquals("alpha\nbeかa\ngamma", buffer());
    }

    /**
     * A committed word reaches Neovim whole, so that no plug-in can end the insert inside it. This one ends it as
     * soon as Neovim has typed all it was given ({@code TextChangedI} fires with no key left to read): sent letter by
     * letter, the first {@code d} was text, and the other two deleted the line.
     */
    @Test
    void aCommittedWordIsNotCutByTheInsertsEnd() {
        aCommittedWordIsNotCut(() -> { });
    }

    /** The same while Neovim waits for a key in the insert: {@code Ctrl-V} takes the word's first letter. */
    @Test
    void aCommittedWordAfterCtrlVIsNotCutByTheInsertsEnd() {
        aCommittedWordIsNotCut(() -> {
            session.inputAsync("<C-v>");
            waitUntil("Neovim to wait for Ctrl-V's character", TIMEOUT_MS, session::isWaitingForArgument);
        });
    }

    private void aCommittedWordIsNotCut(Runnable before) {
        SessionProbe.lua(session, "vim.api.nvim_create_autocmd('TextChangedI', { buffer = 0, once = true, command = 'stopinsert' })");
        type(widget, 'R');
        expectMode("R");
        before.run();
        composing("ddd");
        lineInput().composed("ddd", 3);
        expectMode("n");
        settle();
        assertEquals("alpha\nbeddd\ngamma", buffer());
        assertEquals("alpha\nbeddd\ngamma\n", document.get());
    }

    /**
     * Runs {@code lua} in Neovim and waits until {@code known} holds in the session, while the editor deals with none
     * of it: no event of the display runs meanwhile, so not through {@code SessionProbe.lua},
     * which runs them while it waits. The moment between the two is too short to meet otherwise.
     */
    private void knownToTheSessionAlone(String lua, BooleanSupplier known) throws Exception {
        SessionProbe.luaWithEventLoopHeld(session, lua);
        TestWait.until("the session to know of " + lua, known::getAsBoolean, () -> "mode " + session.getMode());
    }

    /** A plug-in ends the insert while a word is composed in it, and the word is committed before the editor heard. */
    @Test
    void aWordOfAnInsertThatIsOverIsNotSentAsCommands() throws Exception {
        type(widget, 'R');
        expectMode("R");
        composing("dd");
        knownToTheSessionAlone("vim.cmd.stopinsert()", () -> "n".equals(session.getMode()));
        lineInput().composed("dd", 2);
        settle();
        assertEquals(TEXT.stripTrailing(), buffer(), "dd deleted no line");
        assertEquals(TEXT, document.get());
    }

    /** A word begun after a plug-in ended the insert, before the editor heard of it, is Normal mode's: it goes on. */
    @Test
    void aWordBegunAsAnInsertEndsGoesOn() throws Exception {
        type(widget, 'R');
        expectMode("R");
        knownToTheSessionAlone("vim.cmd.stopinsert()", () -> "n".equals(session.getMode()));
        lineInput().composed("k", 0);
        settle();
        assertTrue(lineInput().composing(), "not ended with the insert");
    }

    /** The same as a picker closes its prompt. */
    @Test
    void aWordBegunAsAFloatClosesGoesOn() throws Exception {
        SessionProbe.lua(session, FloatingWindowsEndToEndTest.OPEN_PROMPT);
        waitUntil("the prompt drawn and entered", TIMEOUT_MS, () -> {
            settle();
            return Stream.of(widget.getChildren()).anyMatch(c -> c instanceof GridCanvas canvas
                    && !StatusLineRow.isRow(canvas) && !isNeovimsOwnFloat(canvas)) && "i".equals(session.getMode());
        });
        knownToTheSessionAlone("vim.cmd.stopinsert() vim.api.nvim_win_close(vim.g.n4e_float, true)", () -> session.pluginFloat() == -1 && "n".equals(session.getMode()));
        lineInput().composed("k", 0);
        settle();
        assertTrue(lineInput().composing(), "not ended with the float");
    }

    /** The same after a line a mapping opened and closed at once: the report of its opening comes later still. */
    @Test
    void aWordBegunAfterAMappingsLineGoesOn() throws Exception {
        SessionProbe.luaWithEventLoopHeld(session, "vim.api.nvim_feedkeys(vim.keycode(':let g:n4e_ran = 1<CR>'), 'nt', false)");
        TestWait.until("the line to run", () -> Long.valueOf(1).equals(SessionProbe.luaWithEventLoopHeld(session, "return vim.g.n4e_ran"))
                && !session.commandLineOpen(), () -> "line open: " + session.commandLineOpen());
        lineInput().composed("k", 0);
        settle();
        assertTrue(lineInput().composing(), "not ended with the line");
    }

    /**
     * macOS: what is selected in Visual mode is what SWT tells macOS, for <em>Look Up</em> (Ctrl+Cmd+D): the
     * text widget answers. In Normal mode nothing is selected. Composing there is Neovim's as ever, and the
     * selected text stays ({@code LineInputMethodTest} has the commit, the {@code :} line and a float).
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacVisualModesSelectionIsTheAnswerForLookUp() {
        assertEquals("", selectionToldToMacOS(), "Normal mode");
        type(widget, "viw");
        waitUntil("beta selected", TIMEOUT_MS, () -> {
            settle();
            return "beta".equals(widget.getSelectionText());
        }, () -> "; selected " + widget.getSelectionText());
        assertEquals("beta", selectionToldToMacOS(), "Visual mode");
        assertEquals(SWT.None, composing("か").type, "a composition is still Neovim's");
        assertEquals("", selectionToldToMacOS(), "composing");
        composing("");
        assertEquals(TEXT, document.get());
        type(widget, "\u001b");
        waitUntil("nothing selected after Visual mode", TIMEOUT_MS, () -> {
            settle();
            return selectionToldToMacOS().isEmpty();
        });
        assertEquals(TEXT, document.get());
        assertFalse(editor.isDirty(), "no unsaved changes");
    }

    /** The answer to SWT's question what is selected. */
    private String selectionToldToMacOS() {
        Event e = new Event();
        e.detail = SWT.COMPOSITION_SELECTION;
        widget.getIME().notifyListeners(SWT.ImeComposition, e);
        return e.text;
    }

    /** Unchanged: in an insert Eclipse types, the composition is the text widget's, as Eclipse's own editors compose. */
    @Test
    void inAnInsertEclipseTypesTheCompositionIsTheWidgets() {
        type(widget, 'i');
        expectMode("i");
        int at = widget.getCaretOffset();
        Event e = composingAt("か", at, at);
        // No document check here: StyledText composes from the IME object's own state, which a
        // synthetic event does not set (a real input method does: InputMethodEndToEndTest).
        assertEquals(SWT.ImeComposition, e.type, "no filter took it: the widget composes");
        composingAt("", at, at); // dropped (Esc in the input method)
        type(widget, "\u001b");
        expectMode("n");
        expectText(TEXT);
    }
}
