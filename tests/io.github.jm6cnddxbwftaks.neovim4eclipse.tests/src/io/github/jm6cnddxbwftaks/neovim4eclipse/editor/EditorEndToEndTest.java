// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.ctrlKey;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.escape;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.Predicate;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextOperationTarget;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.link.LinkedModeModel;
import org.eclipse.jface.text.link.LinkedPosition;
import org.eclipse.jface.text.link.LinkedPositionGroup;
import org.eclipse.jface.text.link.LinkedModeUI;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Event;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.INavigationLocation;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IReusableEditor;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchCommandConstants;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.contexts.IContextActivation;
import org.eclipse.ui.contexts.IContextService;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.ui.texteditor.ITextEditorActionDefinitionIds;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import io.github.jm6cnddxbwftaks.neovim4eclipse.Activator;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ClipboardPort.Selection;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SystemClipboard;
import io.github.jm6cnddxbwftaks.neovim4eclipse.prefs.PreferenceConstants;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ClipboardForEachTest;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.MemoryClipboard;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.VimCtrlKeys;

/**
 * Real editor, real Neovim: types keys into the editor widget of test.txt and checks the document.
 * The setup, and how keys are delivered, is in {@link EndToEndTestBase}.
 */
class EditorEndToEndTest extends EndToEndTestBase {

    @Test
    void ddDeletesTheFirstLine() {
        type(widget, "gg");
        type(widget, "dd");
        expectText("beta\ngamma\n");
    }

    /**
     * {@code g??} encodes the line with ROT13, typed at once (faster than Neovim reports its state):
     * neither {@code ?} may open the backward-search prompt, which the second one once did.
     */
    @Test
    void gQuestionQuestionEncodesTheLine() {
        type(widget, "ggg??");
        expectText("nycun\nbeta\ngamma\n");
        assertEquals("", commandLine(), "a ? opened the search prompt");
    }

    @Test
    void xDeletesTheCharacterUnderTheCursor() {
        type(widget, "gg0x");
        expectText("lpha\nbeta\ngamma\n");
    }

    @Test
    void typedTextIsRepeatedWithDot() {
        type(widget, "gg");
        type(widget, 'A');
        // Wait until Eclipse may type (the buffer sync for entering insert mode has landed), so that
        // this test covers Eclipse's typing plus the re-typing into Neovim at Esc.
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, '!'); // typed by Eclipse, not Neovim
        assertFalse(session.isNeovimDrivenInsert());
        expectText("alpha!\nbeta\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        type(widget, "j.");
        expectText("alpha!\nbeta!\ngamma\n");
    }

    /**
     * {@code 3A;}: Eclipse types the {@code ;}, and Neovim's own Esc adds the two more copies the
     * count asks for (docs/design/INSERT_CTRL_KEYS.md, section 2). They reach the editor as Neovim's
     * changes, and {@code .} repeats the insert with its count. Each is one undo step, with the real
     * push ({@code LuaScripts.SET_LINES_MARKED}) inside the insert.
     */
    @Test
    void aCountedInsertTypedByEclipseIsRepeatedAtEsc() {
        type(widget, "gg3");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, ';'); // typed by Eclipse, not Neovim
        assertFalse(session.isNeovimDrivenInsert());
        expectText("alpha;\nbeta\ngamma\n");
        escape(widget);
        expectText("alpha;;;\nbeta\ngamma\n");
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        type(widget, "j.");
        expectText("alpha;;;\nbeta;;;\ngamma\n");
        type(widget, "u");
        expectText("alpha;;;\nbeta\ngamma\n");
        type(widget, "u");
        expectText("alpha\nbeta\ngamma\n");
    }

    /**
     * {@code R} writes over the text, also when typed slowly (Eclipse used to insert the letters
     * once it had taken the insert over); Backspace brings the old letter back, {@code .} repeats.
     */
    @Test
    void replaceModeWritesOverTheText() {
        typeSlowly("ggRxyz");
        type(widget, '\b');
        settle();
        expectText("xypha\nbeta\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        typeSlowly("j0.");
        expectText("xypha\nxyta\ngamma\n");
    }

    /**
     * A key typed as soon as insert mode is reported, before the editor has received Neovim's
     * buffer sync for it. Eclipse used to type it, and the sync then overwrote it.
     */
    @Test
    void textTypedRightAfterEnteringInsertModeIsKept() {
        type(widget, "gg");
        type(widget, 'A');
        waitUntil("insert mode", TIMEOUT_MS, session::isTypingMode);
        type(widget, "!?"); // no pause: Neovim takes over this insert
        expectText("alpha!?\nbeta\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        type(widget, "j.");
        expectText("alpha!?\nbeta!?\ngamma\n");
    }

    /**
     * A plug-in runs {@code :normal!} while Eclipse types (smooth scrolling, a timer's {@code zz}).
     * Neovim passes through Normal mode for it, and Eclipse once took the insert as ended: the next
     * letter went to Neovim, which lacked the ones before, and was lost, and {@code .} repeated only
     * what came after.
     */
    @Test
    void aPluginsNormalCommandInAnInsertLosesNoLetter() {
        for (String command : new String[] { "zz", "l", "viwy" }) {
            document.set("alpha\nbeta\n");
            settle();
            type(widget, "ggi");
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, "A");
            SessionProbe.lua(session, "vim.cmd('normal! " + command + "') return true");
            type(widget, "BCD");
            expectText("ABCDalpha\nbeta\n");
            escape(widget);
            settle();
            type(widget, "j0.");
            expectText("ABCDalpha\nABCDbeta\n");
            settle();
        }
    }

    /**
     * A plug-in ends the insert Eclipse types and moves the cursor, or begins an insert elsewhere. Neovim has the
     * typed text before anything the plug-in does next ({@code insert_end.lua}), so all of it goes as in a Neovim that
     * typed the text itself: each expectation is plain Neovim's, but for the one that says so.
     */
    @Test
    void aPluginThatEndsAnInsertDecidesWhereTheCursorGoes() {
        record Case(String typed, String lua, String keys, String expected) { }
        String onLeave = "vim.api.nvim_create_autocmd('InsertLeave', { once = true, callback = function() %s end }) vim.cmd.stopinsert()";
        for (Case c : new Case[] {
                new Case("AB", feed("<Esc>A"), "CD", "ABalphaCD\nbeta\ngamma\n"),
                new Case("AB", feed("<Esc>o"), "CD", "ABalpha\nCD\nbeta\ngamma\n"),
                new Case("AB", feed("<Esc>O"), "CD", "CD\nABalpha\nbeta\ngamma\n"),
                new Case("AB", feed("<Esc>jA"), "CD", "ABalpha\nbetaCD\ngamma\n"),
                // An insert of the plug-in's own, over before Eclipse writes the typed text.
                new Case("AB", feed("<Esc>ofoo<Esc>"), "x", "ABalpha\nfo\nbeta\ngamma\n"),
                new Case("AB", feed("<Esc>jA;<Esc>"), "x", "ABalpha\nbeta\ngamma\n"),
                new Case("AB", feed("<Esc>$"), "x", "ABalph\nbeta\ngamma\n"),
                new Case("AB", "vim.cmd.stopinsert() vim.schedule(function() vim.api.nvim_win_set_cursor(0, { 3, 0 }) end)",
                        "x", "ABalpha\nbeta\namma\n"),
                // Not Neovim's: the function runs before the insert has ended, so Neovim's line 3 is still "gamma".
                new Case("AB\r", "vim.cmd.stopinsert() vim.schedule(function() vim.api.nvim_win_set_cursor(0, { 3, 0 }) end)",
                        "x", "AB\nalpha\nbeta\namma\n"),
                new Case("AB\r", feed("<Esc>A"), "CD", "AB\nalphaCD\nbeta\ngamma\n"),
                new Case("AB", feed("<Esc>i"), "CD", "ACDBalpha\nbeta\ngamma\n"),
                new Case("AB", feed("<Esc>dd"), "x", "bta\ngamma\n"),
                new Case("AB", "vim.cmd.stopinsert()", "u", "alpha\nbeta\ngamma\n"),
                // In the insert, right before its end.
                new Case("AB", "vim.api.nvim_win_set_cursor(0, { 3, 2 }) vim.cmd.stopinsert()", "x", "ABalpha\nbeta\ngmma\n"),
                // The handlers see the typed text, and may change its line.
                new Case("AB", onLeave.formatted("vim.api.nvim_set_current_line(vim.api.nvim_get_current_line() .. ';')"),
                        "", "ABalpha;\nbeta\ngamma\n"),
                new Case("AB  \r", onLeave.formatted("vim.cmd([[silent! %s/\\s\\+$//e]])"), "", "AB\nalpha\nbeta\ngamma\n"),
                new Case("AB", onLeave.formatted("local all = vim.api.nvim_buf_get_lines(0, 0, -1, false) "
                        + "for i = 1, #all do all[i] = all[i]:upper() end vim.api.nvim_buf_set_lines(0, 0, -1, false, all)"),
                        "", "ABALPHA\nBETA\nGAMMA\n"),
                new Case("AB", onLeave.formatted("vim.api.nvim_buf_set_lines(0, 0, 0, false, { 'top' })"),
                        "x", "top\nAalpha\nbeta\ngamma\n"),
                new Case("AB", onLeave.formatted("vim.wait(2) vim.api.nvim_buf_set_lines(0, 2, 3, false, { 'GAMMA' })"),
                        "x", "Aalpha\nbeta\nGAMMA\n") }) {
            document.set("alpha\nbeta\ngamma\n");
            settle();
            type(widget, "ggi");
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, c.typed());
            settle();
            SessionProbe.lua(session, c.lua() + " return true");
            settle();
            type(widget, c.keys());
            expectText(c.expected());
            escape(widget);
            settle();
        }
    }

    private static String feed(String keys) {
        return "vim.api.nvim_feedkeys(vim.keycode('" + keys + "'), 'nt', false)";
    }

    /**
     * An {@code InsertLeave} handler asks for a password after a plug-in ended the insert. The answer goes to the
     * prompt, never into the document, also when a {@code :noautocmd normal!} before it hid the last mode.
     */
    @Test
    void aPasswordAskedForAsAnInsertEndsGoesToThePrompt() {
        for (String before : new String[] { "", "vim.cmd('normal! zz') ", "vim.cmd('noautocmd normal! zz') " }) {
            document.set("alpha\nbeta\n");
            settle();
            type(widget, "ggi");
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, "AB");
            settle();
            SessionProbe.lua(session, "vim.g.answer = nil vim.api.nvim_create_autocmd('InsertLeave', { once = true, "
                    + "callback = function() vim.g.answer = vim.fn.inputsecret('Password: ') end }) "
                    + "vim.schedule(function() " + before + "vim.cmd.stopinsert() end) return true");
            waitUntil("the end of the insert", TIMEOUT_MS, () -> !session.isTypingMode());
            type(widget, "pw\r");
            waitUntil("the prompt answered: " + before, TIMEOUT_MS,
                    () -> "pw".equals(SessionProbe.lua(session, "return vim.g.answer")));
            expectText("ABalpha\nbeta\n");
            escape(widget);
            settle();
        }
    }

    /** A click right behind Esc, before Neovim has said that the insert is over: the next command acts there. */
    @Test
    void aCaretMovedRightAfterEscapeTakesNeovimsCursorWithIt() {
        document.set("alpha\nbeta\ngamma\n");
        settle();
        type(widget, "ggi");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "AB");
        escape(widget);
        widget.setCaretOffset(widget.getOffsetAtLine(2));
        type(widget, "x");
        expectText("ABalpha\nbeta\namma\n");
    }

    /** The lines are only Eclipse's until the end, so Neovim cannot tell by itself that the selection was no plug-in's move. */
    @Test
    void aSelectionMadeInAnInsertAPluginEndsIsWhereTheCursorGoes() {
        document.set("alpha\nbeta\n");
        settle();
        type(widget, "ggi");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "AB\r");
        widget.setSelection(0, 2);
        settle();
        SessionProbe.lua(session, "vim.schedule(function() vim.cmd.stopinsert() end) return true");
        waitUntil("the end of the insert", TIMEOUT_MS, () -> "n".equals(session.getMode()));
        type(widget, "dd");
        expectText("alpha\nbeta\n");
    }

    /** Opens a plug-in's prompt with the focus, {@code busyMs} from now; {@code vim.g.answer} is what is entered there. */
    private void openPromptFloat(int busyMs) {
        session.evalAsync("luaeval('(function() vim.g.answer = nil vim.schedule(function() vim.uv.sleep(" + busyMs + ") "
                + "local b = vim.api.nvim_create_buf(false, true) vim.bo[b].buftype = \"prompt\" "
                + "vim.fn.prompt_setcallback(b, function(text) vim.g.answer = text end) "
                + "vim.g.prompt = vim.api.nvim_open_win(b, true, { relative = \"editor\", row = 3, col = 3, width = 30, height = 3 }) "
                + "end) return 1 end)()')", result -> { });
    }

    /** The key comes while the plug-in runs, so Neovim is in the prompt when the text arrives. */
    @Test
    void theTypedTextDoesNotAnswerAPluginsPrompt() {
        for (Runnable key : new Runnable[] { () -> escape(widget), () -> ctrlKey(widget, 't') }) {
            document.set("alpha\nbeta\n");
            settle();
            type(widget, "ggi");
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, "AB\r");
            settle();
            openPromptFloat(100);
            key.run();
            waitUntil("the prompt", TIMEOUT_MS, () -> SessionProbe.lua(session, "return vim.g.prompt") != null);
            settle();
            escape(widget);
            waitUntil("the end of the insert", TIMEOUT_MS, () -> "n".equals(session.getMode()));
            assertNull(SessionProbe.lua(session, "return vim.g.answer"));
            expectText("AB\nalpha\nbeta\n");
            SessionProbe.lua(session, "vim.api.nvim_win_close(vim.g.prompt, true) vim.g.prompt = nil return true");
        }
    }

    /** Neovim ends an insert as it leaves a prompt: {@code CD} would be a command, and delete "alpha". */
    @Test
    void typingGoesOnInTheTextWhenAPluginOpensAPrompt() {
        document.set("alpha\nbeta\n");
        settle();
        type(widget, "ggi");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "AB\r");
        settle();
        openPromptFloat(0);
        waitUntil("the prompt", TIMEOUT_MS, () -> SessionProbe.lua(session, "return vim.g.prompt") != null);
        settle();
        type(widget, "CD\r");
        escape(widget);
        expectText("AB\nCD\nalpha\nbeta\n");
        type(widget, "j.");
        expectText("AB\nCD\nalpha\nAB\nCD\nbeta\n");
        SessionProbe.lua(session, "vim.api.nvim_win_close(vim.g.prompt, true) vim.g.prompt = nil return true");
    }

    /** The plug-in keeps Neovim busy, so the click reaches it when the insert is over. With nothing typed no caret came. */
    @Test
    void aClickInAnInsertAPluginEndsCounts() {
        document.set("alpha\nbeta\ngamma\n");
        settle();
        type(widget, "ggi");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        settle();
        session.evalAsync("luaeval('vim.schedule(function() vim.uv.sleep(200) vim.cmd.stopinsert() end)')", result -> { });
        widget.setCaretOffset(widget.getOffsetAtLine(2));
        waitUntil("the end of the insert", TIMEOUT_MS, () -> "n".equals(session.getMode()));
        type(widget, "x");
        expectText("alpha\nbeta\namma\n");
    }

    /**
     * Saved in the middle of an insert a plug-in then ends: writing the typed text marks Neovim's buffer changed, and
     * {@code :wa} would write a file Eclipse has as saved.
     */
    @Test
    void aFileSavedInAnInsertAPluginEndsIsNotModified() {
        document.set("alpha\nbeta\n");
        settle();
        type(widget, "ggi");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "AB");
        editor.doSave(new NullProgressMonitor());
        waitUntil("saved", TIMEOUT_MS, () -> !editor.isDirty());
        SessionProbe.lua(session, "vim.api.nvim_create_autocmd('InsertLeave', { once = true, callback = function() "
                + "vim.g.at_leave = { vim.api.nvim_get_current_line(), vim.bo.modified } end }) "
                + "vim.schedule(function() vim.cmd.stopinsert() end) return true");
        waitUntil("the end of the insert", TIMEOUT_MS, () -> !session.isTypingMode());
        settle();
        assertEquals(List.of("ABalpha", false), SessionProbe.lua(session, "return vim.g.at_leave"));
        assertEquals(false, SessionProbe.lua(session, "return vim.bo.modified"));
    }

    /**
     * {@code .} after an insert a plug-in ended repeats what Eclipse typed ({@code dot_repeat.lua}; its spec has every
     * way into an insert). Each expectation is plain Neovim's.
     */
    @Test
    void dotRepeatsAnInsertAPluginEnded() {
        record Case(String entry, String typed, String after, String expected) { }
        for (Case each : new Case[] {
                new Case("A", "AB", "j.", "one twoAB\nthree fourAB\nfive\n"),
                new Case("A", "AB", "j3.", "one twoAB\nthree fourABABAB\nfive\n"),
                new Case("ciw", "AB", "j.", "AB two\nAB four\nfive\n"),
                new Case("viwc", "AB", "j.", "AB two\nAB four\nfive\n"),
                new Case("/o\rgg0cgn", "AB", "..", "ABne twAB\nthree fABur\nfive\n"),
                new Case("c/ [tf]\r", "AB", "j0.", "AB two\nAB four\nfive\n"),
                new Case("cw", "AB", "u", "one two\nthree four\nfive\n"),
                new Case("A", ":q! dd", "j.", "one two:q! dd\nthree four:q! dd\nfive\n"),
                new Case("A", "AB\r", "jj.", "one twoAB\n\nthree four\nfiveAB\n\n"),
                new Case("i", "AB", "jx.", "ABone two\ntee four\nfive\n"),
                new Case("i", "", "j.", "one two\nthree four\nfive\n") }) {
            document.set("one two\nthree four\nfive\n");
            settle();
            type(widget, "gg0" + each.entry);
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, each.typed);
            SessionProbe.lua(session, "vim.schedule(function() vim.cmd.stopinsert() end) return true");
            waitUntil("the end of the insert", TIMEOUT_MS, () -> !session.isTypingMode());
            settle();
            type(widget, each.after);
            expectText(each.expected);
            settle();
        }
    }

    /**
     * A plug-in asks for a password in the middle of an insert, which goes on behind the prompt. The keys are for the
     * prompt, and the letters after it for the insert again.
     */
    @Test
    void aPasswordAskedForInAnInsertGoesToThePrompt() {
        document.set("alpha\nbeta\n");
        settle();
        type(widget, "ggi");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "AB");
        SessionProbe.lua(session, "vim.schedule(function() vim.g.answer = vim.fn.inputsecret('Password: ') end) return true");
        waitUntil("the prompt", TIMEOUT_MS, () -> !session.isTypingMode());
        type(widget, "pw\r");
        waitUntil("the prompt answered", TIMEOUT_MS, () -> "pw".equals(SessionProbe.lua(session, "return vim.g.answer")));
        waitUntil("Eclipse typing again", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "CD");
        expectText("ABCDalpha\nbeta\n");
        escape(widget);
        settle();
        expectText("ABCDalpha\nbeta\n");
    }

    /**
     * The ends Neovim does not ask for the typed text at: its event is ignored. The text is pushed as the end is
     * heard of, before the next key.
     */
    @Test
    void anInsertThatEndsUnseenHandsTheTypedTextOverToo() {
        for (String ignored : new String[] { "InsertLeavePre", "all" }) {
            document.set("alpha\nbeta\n");
            settle();
            type(widget, "ggi");
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, "AB");
            SessionProbe.lua(session, "vim.o.eventignore = '" + ignored + "' vim.cmd.stopinsert() vim.defer_fn(function() "
                    + "vim.o.eventignore = '' vim.api.nvim_exec_autocmds('SafeState', {}) end, 1) return true");
            waitUntil("the end of the insert", TIMEOUT_MS, () -> !session.isTypingMode());
            settle();
            type(widget, "0x");
            expectText("Balpha\nbeta\n");
            settle();
        }
    }

    /**
     * A plug-in ends the insert Eclipse types ({@code stopinsert}, as in an autocommand on
     * {@code CursorHoldI}): with no Esc to hand the typed text over, Neovim gets it all the same, and
     * the next key acts on it.
     */
    @Test
    void anInsertAPluginEndsHandsTheTypedTextToNeovim() {
        record Case(String typed, String lua, String keys, String expected) { }
        for (Case c : new Case[] {
                new Case("AB", "vim.cmd.stopinsert()", "0x", "Balpha\nbeta\n"),
                // Neovim's last ModeChanged was the :normal's, so it fires none for the end.
                new Case("AB", "vim.cmd('normal! zz') vim.cmd.stopinsert()", "0x", "Balpha\nbeta\n"),
                // The cursor stays in column 0, so Neovim reports none.
                new Case("AB\r", "vim.cmd.stopinsert()", "x", "AB\nlpha\nbeta\n"),
                // The plug-in begins the next insert at once.
                new Case("AB", "vim.api.nvim_feedkeys(vim.keycode('<Esc>a'), 'nt', false)", "CD", "ABCDalpha\nbeta\n") }) {
            document.set("alpha\nbeta\n");
            settle();
            type(widget, "ggi");
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, c.typed());
            SessionProbe.lua(session, c.lua() + " return true");
            settle();
            type(widget, c.keys());
            expectText(c.expected());
            escape(widget);
            settle();
            waitUntil("Neovim to have the document's text", TIMEOUT_MS, () -> document.get().equals(
                    SessionProbe.lua(session, "return table.concat(vim.api.nvim_buf_get_lines(0, 0, -1, false), '\\n') .. '\\n'")));
        }
    }

    /** Keys typed before Neovim even reports insert mode reach Neovim in order, so they are inserted too. */
    @Test
    void textTypedTogetherWithTheInsertKeyIsKept() {
        type(widget, "ggA!");
        expectText("alpha!\nbeta\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
    }

    /** {@code gt} is mapped in Neovim to an IDE action: the whole chain from key to tab switch. */
    @Test
    void gtSwitchesToTheNextEditorTab() throws Exception {
        ITextEditor otherEditor = openOtherFile();
        IWorkbenchPage page = editor.getSite().getPage();

        type(widgetOf(otherEditor), "gt");
        waitUntil("the other tab to be active", TIMEOUT_MS, () -> page.getActiveEditor() != otherEditor);
        page.closeEditor(otherEditor, false);
    }

    /**
     * In a multi-page editor (here {@link TestMultiPageEditor}, like the POM
     * editor) the editor tab is the multi-page editor, not the text page Neovim is attached to.
     * {@code gt} on that page still moves to the next editor tab.
     */
    @Test
    void gtInAMultiPageEditorSwitchesToTheNextEditorTab() throws Exception {
        IFile file = createFile("pom.mpage", "<project/>\n");
        IEditorPart multiPage = IDE.openEditor(page(), file, true);
        assertTrue(multiPage instanceof TestMultiPageEditor, "opened in " + multiPage);
        ITextEditor sourcePage = EditorAttachManager.textEditorOf(multiPage);
        waitForAttach(sourcePage, "the Source page");

        type(widgetOf(sourcePage), "gt");

        // A gt that fails shows its error in Neovim's line and stays on this tab, so the wait fails.
        waitUntil("another tab to be active", TIMEOUT_MS, () -> page().getActiveEditor() != multiPage,
                () -> "; Neovim shows " + shownText());
        page().closeEditor(multiPage, false);
    }

    /**
     * Neovim's own jump into another open file ({@code 'A} here; {@code Ctrl-O} and {@code :b} work
     * the same way) is followed: Eclipse activates that file's editor and attaches to it, with the
     * caret where Neovim's cursor is. Of two editors on the file, the first one opened is chosen
     * ({@code core/EditorBuffers}).
     */
    @Test
    void neovimsJumpToAnotherFileActivatesTheFirstEditorOnIt() throws Exception {
        // File mark A on line 2 of test.txt, then the caret away from it: activating an editor alone
        // would put Neovim's cursor where the editor's caret is (line 3), following keeps Neovim's.
        type(widget, "jmAj");
        settle();
        IWorkbenchPage page = editor.getSite().getPage();
        // A second editor on the same file (Window > Editor > Clone): it shares test.txt's buffer.
        IEditorPart second = page.openEditor(editor.getEditorInput(), "org.eclipse.ui.DefaultTextEditor", true,
                IWorkbenchPage.MATCH_NONE);
        waitForAttach((ITextEditor) second, "the second editor on test.txt");
        ITextEditor otherEditor = openOtherFile();

        type(widgetOf(otherEditor), "'A");

        waitForAttach(editor, "the first editor on test.txt");
        assertEquals(editor, page.getActiveEditor());
        waitUntil("the caret on the mark's line", TIMEOUT_MS,
                () -> widget.getLineAtOffset(widget.getCaretOffset()) == 1);
        page.closeEditor(second, false);
        page.closeEditor(otherEditor, false);
    }

    /**
     * {@code Ctrl-^} (Ctrl+Shift+6 on a US keyboard) toggles between two files' editors, as it does
     * between two buffers in one Vim window. other.txt's editor is opened from test.txt's, so its
     * window's alternate file is test.txt; {@code Ctrl-^} there edits test.txt in that window,
     * which travels to test.txt's editor with its alternate, other.txt (docs/design/WINDOWS.md, E2),
     * and the next {@code Ctrl-^} comes back.
     */
    @Test
    void ctrlCaretTogglesBetweenTwoFilesEditors() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor other = openOtherFile();

        ctrlShift6(widgetOf(other));
        waitForAttach(editor, "test.txt, after Ctrl-^");
        assertEquals(editor, page.getActiveEditor());

        ctrlShift6(widget);
        waitForAttach(other, "other.txt, after a second Ctrl-^");
        assertEquals(other, page.getActiveEditor());
        page.closeEditor(other, false);
    }

    /** Ctrl+Shift+6 as GTK reports it: the key 6 and the control code 0x1E that Ctrl-^ is in ASCII. */
    private static void ctrlShift6(StyledText target) {
        Event event = new Event();
        event.keyCode = '6';
        event.character = (char) 0x1E;
        event.stateMask = SWT.CTRL | SWT.SHIFT;
        event.doit = true; // as for a real key press; a new Event defaults to false (key ignored)
        target.notifyListeners(SWT.KeyDown, event);
    }

    /**
     * {@code :e} of a file that already has an editor is Neovim's own {@code :edit}: the window
     * travels into that editor, as for {@code :b}, so {@code :e #} toggles between the two editors
     * as in one Vim window, and {@code Ctrl-O} goes back through the same jump history.
     */
    @Test
    void eOfAnOpenFileTravelsSoEHashTogglesAndCtrlOGoesBack() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor other = openOtherFile();
        page.activate(editor);
        waitForAttach(editor, "test.txt");

        runCommandLine(widget, "e other.txt");
        waitForAttach(other, "other.txt, after :e");
        runCommandLine(widgetOf(other), "e #");
        waitForAttach(editor, "test.txt, after :e #");
        runCommandLine(widget, "e #");
        waitForAttach(other, "other.txt, after a second :e #");
        assertEquals(other, page.getActiveEditor());

        session.inputAsync("<C-o>");
        waitForAttach(editor, "test.txt, after Ctrl-O");
        assertEquals(editor, page.getActiveEditor());
        page.closeEditor(other, false);
    }

    /**
     * As reported: {@code Ctrl-O} held down after a few {@code :e #} between two files went back and
     * forth between them for ever. Each travel left a stray jump in the window left behind (WINDOWS
     * module, put_buf), so a window came back with its place reset to the end of its history, and
     * {@code Ctrl-O} always found one more jump. Checked as Vim has it: while {@code Ctrl-O} is held
     * down, no window's jump history grows and no window's place in it moves forward (and the other
     * way for {@code Ctrl-I}).
     *
     * <p>Not "it stops after N presses": at the end of the editors' own histories {@code Ctrl-O} is
     * Eclipse's Back, whose history is the whole test Eclipse's, with earlier tests' editors in it.
     * For the same reason the editors that Back reopens are closed at the end.
     */
    @Test
    void ctrlOAndCtrlIHeldDownAfterEHashOnlyGoOneWay() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor other = openOtherFile();
        try {
            page.activate(editor);
            waitForAttach(editor, "test.txt");
            runCommandLine(widget, "e other.txt");
            waitForAttach(other, "other.txt, after :e");
            runCommandLine(widgetOf(other), "e #");
            waitForAttach(editor, "test.txt, after :e #");
            runCommandLine(widget, "e #");
            waitForAttach(other, "other.txt, after a second :e #");

            assertOnlyOneWay("<C-o>", -1);
            assertOnlyOneWay("<C-i>", +1);
        } finally {
            closeAllBut(page, editor);
        }
    }

    /**
     * As reported: after a few {@code :e #} between two files, {@code Ctrl-O} went back about nine
     * times and {@code Ctrl-I} forward about three. Neovim keeps two jumps (it drops repeats of a
     * place); Eclipse's Back then walked through every editor switch the plug-in had made for the
     * {@code :e} commands, and {@code Ctrl-I}'s first jump into the other file deleted Eclipse's way
     * forward (NavigationHistorySteps). Now {@code Ctrl-O} is one Neovim jump, then Back past the
     * plug-in's switches (and past the tab click, where the jump already is) to where other.txt was
     * opened; {@code Ctrl-I} comes back through the same places.
     */
    @Test
    void ctrlIRetracesCtrlOAfterEHash() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor other = openOtherFile();
        INavigationLocation otherOpened = page.getNavigationHistory().getCurrentLocation();
        try {
            page.activate(editor);
            waitForAttach(editor, "test.txt");
            runCommandLine(widget, "e other.txt");
            waitForAttach(other, "other.txt, after :e");
            runCommandLine(widgetOf(other), "e #");
            waitForAttach(editor, "test.txt, after :e #");
            runCommandLine(widget, "e #");
            waitForAttach(other, "other.txt, after a second :e #");

            List<String> back = pressAndRecord("<C-o>", 2, this::activeEditor);
            assertEquals(List.of("other.txt", "test.txt", "other.txt"), back);
            assertSame(otherOpened, page.getNavigationHistory().getCurrentLocation(),
                    "Back went to where other.txt was opened, past the plug-in's switches");
            assertEquals(reversed(back), pressAndRecord("<C-i>", 2, this::activeEditor));
        } finally {
            closeAllBut(page, editor);
        }
    }

    /**
     * {@code Ctrl-I} comes back to where a Back started even when Eclipse's history lost that
     * place: Back lands in test.txt, whose window has older jumps into other.txt; {@code Ctrl-O}
     * goes on through them, and the plug-in's switch into other.txt deletes the entry of the tab
     * click into third.txt ahead of it. {@code Ctrl-I} shows third.txt again.
     */
    @Test
    void ctrlIComesBackToAPlaceEclipsesHistoryLost() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor other = openOtherFile();
        ITextEditor third = openFile("third.txt", "third\n");
        try {
            page.activate(editor);
            waitForAttach(editor, "test.txt");
            runCommandLine(widget, "e other.txt");
            waitForAttach(other, "other.txt, after :e");
            runCommandLine(widgetOf(other), "e #");
            waitForAttach(editor, "test.txt, after :e #");
            page.activate(third); // a tab click
            waitForAttach(third, "third.txt");

            List<String> back = pressAndRecord("<C-o>", 3, this::activeEditor);
            assertEquals(List.of("third.txt", "test.txt", "other.txt", "test.txt"), back,
                    "Back, a Neovim jump in test.txt's window, Back");
            assertEquals(reversed(back), pressAndRecord("<C-i>", 3, this::activeEditor));
        } finally {
            closeAllBut(page, editor);
        }
    }

    /**
     * The other side of {@link #ctrlOStepsOverAPlaceWhoseFileIsGone}: an editor still open on a new
     * file not written yet ({@code :e new.txt}, nothing on disk) is a place {@code Ctrl-O} goes back
     * to, and it stays open, as Vim keeps a {@code [New]} buffer.
     */
    @Test
    void ctrlOBackToANewFileNotWrittenYetKeepsItsEditor() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        try {
            runCommandLine(widget, "e new.txt");
            waitUntil("new.txt's editor", TIMEOUT_MS, () -> page.getActiveEditor() != null
                    && "new.txt".equals(page.getActiveEditor().getTitle()));
            ITextEditor created = (ITextEditor) page.getActiveEditor();
            waitForAttach(created, "new.txt");
            page.activate(editor); // a tab click: Eclipse's switch, no Neovim jump
            waitForAttach(editor, "test.txt");

            session.inputAsync("<C-o>");

            waitForAttach(created, "new.txt again, after Ctrl-O");
            assertEquals(created, page.findEditor(created.getEditorInput()), "still open");
        } finally {
            closeAllBut(page, editor);
        }
    }

    /**
     * {@code Ctrl-O} back to a file deleted since (its project deleted): Eclipse's history keeps the
     * place, and its Back opens an error page in a new tab for it ("Unable to create part").
     * {@code Ctrl-O} closes that page and goes on (where depends on the history older tests left; in
     * a fresh Eclipse it stays in test.txt).
     * Eclipse's own Back ({@code Alt+Left}) still shows the page: Eclipse's behavior. Found
     * 2026-10-31 by a macOS run, where a deleted test project left such a place for a later
     * {@code Ctrl-O}.
     */
    @Test
    void ctrlOStepsOverAPlaceWhoseFileIsGone() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        IProject gone = ResourcesPlugin.getWorkspace().getRoot().getProject("e2e-gone");
        List<String> logged = new CopyOnWriteArrayList<>();
        ILogListener log = (status, plugin) -> logged.add(status.getMessage()
                + (status.getException() == null ? "" : " " + status.getException().getMessage()));
        try {
            gone.create(null);
            gone.open(null);
            IFile file = gone.getFile("g.txt");
            file.create(new ByteArrayInputStream("gone\n".getBytes(StandardCharsets.UTF_8)), true, null);
            ITextEditor g = (ITextEditor) IDE.openEditor(page, file, TEXT_EDITOR, true);
            waitForAttach(g, "g.txt");
            page.activate(editor);
            waitForAttach(editor, "test.txt");
            gone.delete(true, true, null); // g.txt's editor closes with its file
            waitUntil("g.txt's editor closed", TIMEOUT_MS, () -> page.findEditor(g.getEditorInput()) == null);

            Platform.addLogListener(log);
            session.inputAsync("<C-o>");

            // Eclipse's Back went to the place: it logs that it could not open the file there...
            waitUntil("Back to g.txt's place", TIMEOUT_MS, () -> logged.stream().anyMatch(m -> m.contains("e2e-gone/g.txt")));
            settle();
            // ...and the error page it opened for it is closed again.
            assertEquals(List.of(), Arrays.stream(page.getEditorReferences()).map(IEditorReference::getTitle)
                    .filter("g.txt"::equals).toList(), "no tab for the deleted file");
        } finally {
            Platform.removeLogListener(log);
            closeAllBut(page, editor);
            if (gone.exists()) {
                gone.delete(true, true, null);
            }
        }
    }

    /**
     * The place a Back started from is gone for good when its editor was closed: {@code Ctrl-I}
     * stops there, and does not reopen it. As {@link #ctrlIComesBackToAPlaceEclipsesHistoryLost},
     * with third.txt closed before the {@code Ctrl-I}.
     */
    @Test
    void ctrlIDoesNotReopenTheEditorABackLeftWhenItWasClosed() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor other = openOtherFile();
        ITextEditor third = openFile("third.txt", "third\n");
        try {
            page.activate(editor);
            waitForAttach(editor, "test.txt");
            runCommandLine(widget, "e other.txt");
            waitForAttach(other, "other.txt, after :e");
            runCommandLine(widgetOf(other), "e #");
            waitForAttach(editor, "test.txt, after :e #");
            page.activate(third);
            waitForAttach(third, "third.txt");
            pressAndRecord("<C-o>", 3, this::activeEditor);
            page.closeEditor(third, false);
            settle();

            assertEquals(List.of("test.txt", "other.txt", "test.txt", "test.txt"),
                    pressAndRecord("<C-i>", 3, this::activeEditor), "the last Ctrl-I has nowhere to go");
            assertTrue(java.util.Arrays.stream(page.getEditorReferences())
                    .noneMatch(ref -> "third.txt".equals(ref.getName())), "third.txt stays closed");
        } finally {
            closeAllBut(page, editor);
        }
    }

    /**
     * {@code Ctrl-I} undoes the newest {@code Ctrl-O} step first, even where a window has an older
     * one waiting (the trail in LuaScripts.SETUP). Here other.txt's editor holds the window that
     * made the first step, a Neovim jump; a later Back comes to that editor again, and
     * {@code Ctrl-I} there must undo the Back after it, not redo the jump. The caret's line tells
     * the two visits of test.txt apart: line 2 after the tab clicks, line 1 where it was opened.
     */
    @Test
    void ctrlIUndoesTheNewestCtrlOStepFirst() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor other = openOtherFile();
        try {
            page.activate(editor);
            waitForAttach(editor, "test.txt");
            page.activate(other);
            waitForAttach(other, "other.txt, a tab click");
            page.activate(editor);
            waitForAttach(editor, "test.txt, a tab click");
            type(widget, "j");
            settle();
            runCommandLine(widget, "e other.txt");
            waitForAttach(other, "other.txt, after :e");
            runCommandLine(widgetOf(other), "e #");
            waitForAttach(editor, "test.txt, after :e #");

            List<String> back = List.of("test.txt:2", "other.txt:1", "test.txt:2", "other.txt:1", "test.txt:1");
            assertEquals(back.get(0), activeEditorAndLine());
            for (String place : back.subList(1, back.size())) {
                session.inputAsync("<C-o>");
                waitUntil("Ctrl-O to " + place, TIMEOUT_MS, () -> { settle(); return place.equals(activeEditorAndLine()); },
                        () -> "; at " + activeEditorAndLine());
            }
            for (String place : reversed(back).subList(1, back.size())) {
                session.inputAsync("<C-i>");
                waitUntil("Ctrl-I to " + place, TIMEOUT_MS, () -> { settle(); return place.equals(activeEditorAndLine()); },
                        () -> "; at " + activeEditorAndLine());
            }
        } finally {
            closeAllBut(page, editor);
        }
    }

    /** {@code state} before and after each of {@code times} presses of {@code key}. */
    private List<String> pressAndRecord(String key, int times, java.util.function.Supplier<String> state) {
        List<String> seen = new ArrayList<>();
        seen.add(state.get());
        for (int i = 0; i < times; i++) {
            session.inputAsync(key);
            settle();
            seen.add(state.get());
        }
        return seen;
    }

    /** The active editor's name: {@code "test.txt"}. */
    private String activeEditor() {
        return editor.getSite().getPage().getActiveEditor().getTitle();
    }

    /** The active editor's name and Neovim's cursor line: {@code "test.txt:2"}. */
    private String activeEditorAndLine() {
        return activeEditor() + ":" + cursorLine();
    }

    private static List<String> reversed(List<String> list) {
        List<String> copy = new ArrayList<>(list);
        java.util.Collections.reverse(copy);
        return copy;
    }

    /** Closes every editor but {@code keep}: Back may have reopened earlier tests' editors. */
    private static void closeAllBut(IWorkbenchPage page, ITextEditor keep) {
        for (IEditorReference ref : page.getEditorReferences()) {
            if (ref.getEditor(false) != keep) {
                page.closeEditors(new IEditorReference[] { ref }, false);
            }
        }
    }

    /**
     * Presses {@code key} 8 times (enough for the old loop to come round four times) and checks
     * each window's jump history after each press: its length never grows, and its place moves only
     * in {@code direction} (-1 back, +1 forward) or stays. The windows' histories are read from
     * Neovim: {@code {winid, length, place}} for every editor window.
     */
    private void assertOnlyOneWay(String key, int direction) throws Exception {
        java.util.Map<Long, long[]> before = jumpHistories();
        List<String> seen = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            session.inputAsync(key);
            settle();
            java.util.Map<Long, long[]> now = jumpHistories();
            seen.add(String.valueOf(now.entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue()[0] + ":" + e.getValue()[1]).toList()));
            for (var e : now.entrySet()) {
                long[] was = before.get(e.getKey());
                if (was == null) {
                    continue; // a window opened meanwhile (Back reopened an older editor)
                }
                long[] is = e.getValue();
                assertTrue(is[0] <= was[0], key + ": window " + e.getKey() + "'s history grew: " + seen);
                assertTrue(Long.signum(is[1] - was[1]) * direction >= 0,
                        key + ": window " + e.getKey() + " moved the wrong way in its history: " + seen);
            }
            before = now;
        }
    }

    /** Each window's jump history: winid to {length, place}. */
    private java.util.Map<Long, long[]> jumpHistories() {
        Object answer = io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, """
                local out = {}
                for _, win in ipairs(vim.api.nvim_list_wins()) do
                  local list, place = unpack(vim.api.nvim_win_call(win, vim.fn.getjumplist))
                  out[#out + 1] = { win, #list, place }
                end
                return out""");
        java.util.Map<Long, long[]> histories = new java.util.HashMap<>();
        for (Object row : (List<?>) answer) {
            List<?> r = (List<?>) row;
            histories.put(((Number) r.get(0)).longValue(),
                    new long[] { ((Number) r.get(1)).longValue(), ((Number) r.get(2)).longValue() });
        }
        return histories;
    }

    /**
     * {@code Ctrl-O} across files goes back through one jump history, as in Vim with one window:
     * test.txt's Neovim window jumps into other.txt and travels to other.txt's editor (the two swap
     * windows, docs/design/WINDOWS.md, E2), so its history comes along. Here: {@code G} in test.txt
     * (a jump from line 1), {@code :b other.txt}, then {@code Ctrl-O} twice: back to test.txt line
     * 3, then to line 1, both in test.txt's editor.
     */
    @Test
    void ctrlOAcrossFilesGoesBackThroughTheWholeJumpHistory() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor other = openOtherFile();
        page.activate(editor);
        waitForAttach(editor, "test.txt");
        type(widget, "G");
        settle();
        runCommandLine(widget, "b other.txt");
        waitForAttach(other, "other.txt, after :b");

        session.inputAsync("<C-o>");
        waitForAttach(editor, "test.txt, after Ctrl-O");
        waitUntil("the caret on test.txt's last line", TIMEOUT_MS,
                () -> widget.getLineAtOffset(widget.getCaretOffset()) == 2);
        session.inputAsync("<C-o>");
        waitUntil("Neovim on test.txt's first line", TIMEOUT_MS, () -> cursorLine() == 1);
        assertEquals(editor, page.getActiveEditor(), "the second jump is inside test.txt");
        page.closeEditor(other, false);
    }

    /**
     * A buffer no editor shows (here a new empty one, made by Lua; also help or {@code :e} of a
     * file that is not open; {@code :enew} opens an untitled editor instead) is not followed: Neovim
     * is sent back to the attached document, so the next key still edits it. (The send-back is {@code core/DocumentBuffers.onEntered}; the
     * one in {@code EditorAttachManager} is for a document's buffer whose editor cannot show it,
     * such as a multi-page editor on a form page, which no test here sets up.)
     */
    @Test
    void neovimIsSentBackFromABufferNoEditorShows() throws Exception {
        type(widget, "G"); // line 3, "gamma"; in a new empty buffer the cursor would be on line 1
        settle();
        assertEquals(3, cursorLine());

        session.inputAsync(":lua vim.g.e2e_scratch = vim.api.nvim_create_buf(true, false)"
                + " vim.api.nvim_set_current_buf(vim.g.e2e_scratch)<CR>");
        try {
            settle();
            waitUntil("Neovim back in test.txt", TIMEOUT_MS, () -> cursorLine() == 3);

            type(widget, "ggx");
            expectText("lpha\nbeta\ngamma\n");
        } finally {
            // The listed, unnamed buffer would stay for every later test of this Neovim, and their
            // :bufdo would go through it too (the base class wipes only the project's files' buffers).
            settle();
            io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session,
                    "local b = vim.g.e2e_scratch if b and vim.api.nvim_buf_is_valid(b) then"
                    + " pcall(vim.api.nvim_buf_delete, b, { force = true }) end vim.g.e2e_scratch = nil return true");
        }
    }

    /**
     * {@code :bufdo} (also {@code :argdo}, {@code :cdo}) enters every buffer in turn. Eclipse follows
     * only the last one, where Vim ends: following each would activate (and attach to) every
     * editor on the way.
     */
    @Test
    void aCommandThatWalksThroughBuffersIsFollowedOnlyToTheLastOne() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor second = openFile("second.txt", "second\n");
        ITextEditor third = openFile("third.txt", "third\n"); // opened last: the highest buffer number
        page.activate(editor);
        waitForAttach(editor, "test.txt");
        List<IWorkbenchPart> activated = new ArrayList<>();
        IPartListener2 listener = new IPartListener2() {
            @Override
            public void partActivated(IWorkbenchPartReference partRef) {
                activated.add(partRef.getPart(false));
            }
        };
        page.addPartListener(listener);
        try {
            session.inputAsync(":bufdo let b:visited = 1<CR>");
            // Hold the UI thread until every BufEnter of :bufdo has been read, so that Eclipse handles
            // them all at once: the case the check is for. The question is queued after the keys and
            // Neovim answers it only once they are done, with the BufEnter notifications before the
            // answer (as NeovimBarrier in tests/unit). This used to be a 500 ms sleep, which on a
            // loaded machine could end before the last BufEnter, and then tested an easier case.
            java.util.concurrent.CompletableFuture<String> answered = new java.util.concurrent.CompletableFuture<>();
            session.evalAsync("1", answered::complete);
            answered.get(TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            waitForAttach(third, "third.txt, where :bufdo ends");
            assertEquals(List.of(third), activated);
        } finally {
            page.removePartListener(listener);
            page.closeEditor(second, false);
            page.closeEditor(third, false);
        }
    }

    /**
     * A listed buffer without a name that no editor shows (a plug-in's
     * {@code nvim_create_buf(true, false)}), entered once and sent back from, as in
     * {@link #neovimIsSentBackFromABufferNoEditorShows}, stays one more buffer for {@code :bufdo}:
     * the walk goes on through it to second.txt, here after a failed attach, as in
     * {@link #aFailedAttachHandsTheDocumentBackToItsSync}. The buffer is kept until the end.
     */
    @Test
    void bufdoGoesThroughAListedBufferNoEditorShowsAfterAFailedAttach() throws Exception {
        type(widget, "G");
        settle();
        session.inputAsync(":lua vim.g.e2e_scratch = vim.api.nvim_create_buf(true, false)"
                + " vim.api.nvim_set_current_buf(vim.g.e2e_scratch)<CR>");
        try {
            settle();
            waitUntil("Neovim back in test.txt", TIMEOUT_MS, () -> cursorLine() == 3);
            aFailedAttachHandsTheDocumentBackToItsSync();
        } finally {
            settle();
            io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session,
                    "local b = vim.g.e2e_scratch if b and vim.api.nvim_buf_is_valid(b) then"
                    + " pcall(vim.api.nvim_buf_delete, b, { force = true }) end vim.g.e2e_scratch = nil return true");
        }
    }

    /**
     * An attach that fails (its controller could not be made) leaves the document with its own sync
     * (sync/UnattachedDocumentSync), as a detach does: Eclipse's change to it in the background
     * still reaches its buffer, so the {@code :bufdo} below edits the text Eclipse has. Were the sync
     * left "attached" to a controller that does not exist, Neovim would edit its stale copy.
     */
    @Test
    void aFailedAttachHandsTheDocumentBackToItsSync() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor second = openFile("second.txt", "banana\n");
        page.activate(editor);
        waitForAttach(editor, "test.txt");
        EditorAttachManager manager = EditorAttachManager.getInstance();
        try {
            manager.setControllerMakerForTests((textEditor, s, buffer, window, takeCursor) -> {
                throw new IllegalStateException("no controller today (expected by the test)");
            });
            // try/catch, not assertThrows: the fragment does not import JUnit's function package.
            try {
                manager.attach(second, false);
                throw new AssertionError("the attach should have failed");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("expected by the test"), expected.toString());
            }
            manager.setControllerMakerForTests(null); // :bufdo below attaches as usual

            documentOf(second).replace(0, 0, "added\n");
            settle();
            session.commandAsync("bufdo %s/^/>/");

            waitUntil("second.txt changed", TIMEOUT_MS, () -> ">added\n>banana\n".equals(documentOf(second).get()),
                    () -> "; it reads " + documentOf(second).get().replace("\n", "\\n"));
        } finally {
            manager.setControllerMakerForTests(null);
            page.closeEditor(second, false);
            // test.txt stayed the active editor through the failed attach, so activating it again
            // attaches nothing: attach it directly, as the next test expects.
            manager.attach(editor, false);
            waitForAttach(editor, "test.txt");
        }
    }

    /**
     * A controller whose start fails half-way (here its last step) is closed before the attach
     * fails: nothing it registered stays. Before, its key interceptor and session listeners stayed
     * on a controller nobody had, which kept sending the editor's keys to Neovim and running host
     * commands ({@code :q} typed elsewhere closed this editor too). Here the key typed afterwards is
     * Eclipse's: it is inserted, not taken by Neovim as a delete.
     */
    @Test
    void aFailedStartLeavesNoControllerBehind() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor second = openFile("second.txt", "banana\n");
        page.activate(editor);
        waitForAttach(editor, "test.txt");
        EditorAttachManager manager = EditorAttachManager.getInstance();
        List<NeovimEditorController> failed = new ArrayList<>();
        try {
            NeovimEditorController.startedHookForTests = controller -> {
                failed.add(controller);
                throw new IllegalStateException("no start today (expected by the test)");
            };
            try {
                manager.attach(second, false);
                throw new AssertionError("the attach should have failed");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("expected by the test"), expected.toString());
            }
            NeovimEditorController.startedHookForTests = null;
            assertEquals(1, failed.size());
            assertTrue(failed.get(0).isClosed(), "the failed controller was closed");
            assertNull(manager.activeControllerForTests(), "no controller attached");

            type(widgetOf(second), 'x');
            settle();
            assertEquals("xbanana\n", documentOf(second).get(), "Eclipse typed the key");
        } finally {
            NeovimEditorController.startedHookForTests = null;
            page.closeEditor(second, false);
            manager.attach(editor, false); // as in aFailedAttachHandsTheDocumentBackToItsSync
            waitForAttach(editor, "test.txt");
        }
    }

    /**
     * A rename of the open, attached file (as Refactor > Rename or a move in the Project Explorer
     * does it, through the workspace) gives the editor a new input and a new document
     * ({@code AbstractTextEditor}'s {@code elementMoved}). Neovim follows with the same buffer,
     * renamed after the file: {@code u} undoes the edit made before the rename, an edit in Neovim
     * reaches the document the editor shows now, and {@code :w} saves it. Before, the plug-in stayed
     * on the old document (the edit reached no editor); then it made a new buffer, without the undo
     * history.
     */
    @Test
    void aRenameOfTheOpenFileKeepsItsBufferAndUndo() throws Exception {
        type(widget, 'x'); // before the rename
        expectText(editor, "lpha\nbeta\ngamma\n");
        int bufnr = session.getAttachedBufnr();
        IFile renamed = project.getFile("renamed.txt");
        project.getFile("test.txt").move(renamed.getFullPath(), true, null);
        waitUntil("the editor to show renamed.txt", TIMEOUT_MS,
                () -> renamed.equals(editor.getEditorInput().getAdapter(IFile.class)));
        assertTrue(documentOf(editor) != document, "Eclipse gave the editor a new document");
        waitForNeovimIn(renamed); // the same buffer, renamed after the file
        waitForAttach(editor, "renamed.txt");
        assertEquals(bufnr, session.getAttachedBufnr(), "the same Neovim buffer");

        type(widget, 'u');
        expectText(editor, "alpha\nbeta\ngamma\n");
        type(widget, "jx");
        expectText(editor, "alpha\neta\ngamma\n");
        runCommandLine(widget, "w");
        waitUntil("renamed.txt saved", TIMEOUT_MS, () -> "alpha\neta\ngamma\n".equals(fileText("renamed.txt")),
                () -> "; it reads " + fileText("renamed.txt").replace("\n", "\\n"));
    }

    /**
     * An editor Eclipse reuses for another file (as for search results, with "reuse editors") gets
     * a new input and a new document, as a rename does, but the old file is still there. Even when
     * the other file has the same text, it gets a Neovim buffer of its own: with the old one, its
     * {@code u} would undo the old file's change, and turn it into what that file was before. Every
     * case of the rule is {@code InputRebindTest} (tests/unit); this one goes through the
     * workbench's reuse of an editor, the case a rename and a Save As do not reach.
     */
    @Test
    void anEditorReusedForAFileWithTheSameTextGetsABufferOfItsOwn() throws Exception {
        type(widget, 'x');
        expectText(editor, "lpha\nbeta\ngamma\n");
        runCommandLine(widget, "w");
        waitUntil("test.txt saved", TIMEOUT_MS, () -> !editor.isDirty());
        int bufnr = session.getAttachedBufnr();
        IFile other = createFile("same.txt", "lpha\nbeta\ngamma\n");

        page().reuseEditor((IReusableEditor) editor, new FileEditorInput(other));
        waitForNeovimIn(other);
        waitForAttach(editor, "same.txt");
        assertTrue(bufnr != session.getAttachedBufnr(), "a buffer of its own, not test.txt's " + bufnr);

        type(widget, 'u'); // nothing to undo in same.txt
        settle();
        assertEquals("lpha\nbeta\ngamma\n", documentOf(editor).get());
        assertTrue(project.getFile("test.txt").exists(), "the old file is still there");
    }

    /**
     * File &gt; Save As gives the editor a new input with the same text, and the old file stays, as
     * for a reused editor; but it is the same text moving to a new name, so the Neovim buffer moves
     * along, undo history and all. Told apart by Eclipse's Save As command running
     * ({@code SaveAsWatch}); the editor ({@link TestSaveAsEditor}) only skips the name dialog.
     */
    @Test
    void saveAsKeepsTheBufferAndUndo() throws Exception {
        IFile file = createFile("a.saveas", "one\n");
        ITextEditor saving = (ITextEditor) IDE.openEditor(page(), file, true);
        assertTrue(saving instanceof TestSaveAsEditor, "opened in " + saving);
        waitForAttach(saving, "a.saveas");
        try {
            type(widgetOf(saving), 'x');
            expectText(saving, "ne\n");
            int bufnr = session.getAttachedBufnr();
            IFile saved = project.getFile("b.saveas");
            TestSaveAsEditor.target = saved;

            page().getWorkbenchWindow().getService(IHandlerService.class)
                    .executeCommand(IWorkbenchCommandConstants.FILE_SAVE_AS, null);
            assertEquals(saved, saving.getEditorInput().getAdapter(IFile.class), "the editor shows b.saveas");
            waitForNeovimIn(saved);
            waitForAttach(saving, "b.saveas");
            assertEquals(bufnr, session.getAttachedBufnr(), "the same Neovim buffer");

            type(widgetOf(saving), 'u');
            expectText(saving, "one\n");
        } finally {
            page().closeEditor(saving, false);
        }
    }

    /**
     * A Save As that is not the File &gt; Save As command keeps the buffer as well: the editor's
     * {@code doSaveAs} called directly, as an editor's own Save As action or another plug-in calls
     * it. The deleted-file prompt ({@code AbstractTextEditor.handleEditorInputChanged}) and Save of
     * a deleted file reach the same {@code performSaveAs} without {@code doSaveAs}; there the old
     * file is gone, which counts as a move as well. Told apart from a reused editor by the Save As
     * methods on the call stack (util/SaveAsFrames).
     */
    @Test
    void aSaveAsWithoutTheCommandKeepsTheBufferAndUndo() throws Exception {
        IFile file = createFile("c.saveas", "one\n");
        ITextEditor saving = (ITextEditor) IDE.openEditor(page(), file, true);
        assertTrue(saving instanceof TestSaveAsEditor, "opened in " + saving);
        waitForAttach(saving, "c.saveas");
        try {
            type(widgetOf(saving), 'x');
            expectText(saving, "ne\n");
            int bufnr = session.getAttachedBufnr();
            IFile saved = project.getFile("d.saveas");
            TestSaveAsEditor.target = saved;

            saving.doSaveAs();
            assertEquals(saved, saving.getEditorInput().getAdapter(IFile.class), "the editor shows d.saveas");
            assertTrue(file.exists(), "the old file is still there, as for a reused editor");
            waitForNeovimIn(saved);
            waitForAttach(saving, "d.saveas");
            assertEquals(bufnr, session.getAttachedBufnr(), "the same Neovim buffer");

            type(widgetOf(saving), 'u');
            expectText(saving, "one\n");
        } finally {
            page().closeEditor(saving, false);
        }
    }

    /**
     * {@code x}, another editor, and a rename of the first file, all while Neovim is busy: the {@code x} is
     * made once the file's editor, in the background, has its new document, and reaches it. It was Neovim's
     * alone, or, with the file unsaved, Eclipse's text took it back.
     */
    @Test
    void aKeyTypedBeforeARenameReachesTheRenamedFile() throws Exception {
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), createFile("other.txt", "one\n"), TEXT_EDITOR, true);
        String name = "test.txt";
        for (boolean unsaved : new boolean[] { false, true }) {
            page().activate(editor);
            waitForAttach(editor, name);
            StyledText typedIn = widgetOf(editor);
            if (unsaved) {
                type(typedIn, "jx");
                expectText(editor, "lpha\neta\ngamma\n");
                type(typedIn, "j");
            }
            settle();
            IFile renamed = project.getFile(unsaved ? "second.txt" : "first.txt");
            CountDownLatch busy = keepNeovimBusy();
            try {
                type(typedIn, 'x');
                activateWhileNeovimIsBusy(other);
                project.getFile(name).move(renamed.getFullPath(), true, null);
                waitUntil("the editor to show " + renamed.getName(), TIMEOUT_MS,
                        () -> renamed.equals(editor.getEditorInput().getAdapter(IFile.class)));
            } finally {
                busy.countDown();
            }
            settle();
            expectText(editor, unsaved ? "lpha\neta\namma\n" : "lpha\nbeta\ngamma\n");
            name = renamed.getName();
            page().activate(editor);
            waitForAttach(editor, name);
            settle();
            assertEquals(documentOf(editor).get(), String.join("\n", session.getBufferLines()) + "\n");
            editor.doSave(new NullProgressMonitor());
        }
        page().closeEditor(other, false);
    }

    /**
     * Neovim refuses the new name when a loaded buffer has it already (E95; here one loaded with
     * {@code bufload()}): the editor's buffer is closed, and the attach that follows the rename shows
     * one under the new name with the document pushed into it, so the editor's keys still edit its
     * own text, not the home buffer.
     */
    @Test
    void aRenameNeovimRefusesStillLeavesTheEditorOnItsFile() throws Exception {
        IFile renamed = project.getFile("taken.txt");
        String path = renamed.getLocation().toOSString();
        io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, "vim.fn.bufload(vim.fn.bufadd([==[" + path + "]==])) return true");
        project.getFile("test.txt").move(renamed.getFullPath(), true, null);
        waitUntil("the editor to show taken.txt", TIMEOUT_MS,
                () -> renamed.equals(editor.getEditorInput().getAdapter(IFile.class)));
        waitForNeovimIn(renamed);
        waitForAttach(editor, "taken.txt");

        typeSlowly("jx");
        expectText(editor, "alpha\neta\ngamma\n");
        settle();
        assertEquals(List.of("alpha", "eta", "gamma"), session.getBufferLines(), "Neovim's buffer is the editor's");
    }

    /**
     * A multi-page editor's text page moves to the renamed file by itself (its own
     * {@code elementMoved}), while the multi-page editor keeps its input: the plug-in hears it from
     * the page, and the page keeps its buffer and undo history as a plain editor does.
     */
    @Test
    void aRenameOfAFileOpenInAMultiPageEditorKeepsItsBufferAndUndo() throws Exception {
        IFile file = createFile("pom.mpage", "<project/>\n");
        IEditorPart multiPage = IDE.openEditor(page(), file, true);
        assertTrue(multiPage instanceof TestMultiPageEditor, "opened in " + multiPage);
        ITextEditor sourcePage = EditorAttachManager.textEditorOf(multiPage);
        waitForAttach(sourcePage, "the Source page");
        try {
            type(widgetOf(sourcePage), 'x');
            expectText(sourcePage, "project/>\n");
            int bufnr = session.getAttachedBufnr();
            IFile renamed = project.getFile("renamed.mpage");
            file.move(renamed.getFullPath(), true, null);
            waitUntil("the Source page to show renamed.mpage", TIMEOUT_MS,
                    () -> renamed.equals(sourcePage.getEditorInput().getAdapter(IFile.class)));
            waitForNeovimIn(renamed);
            waitForAttach(sourcePage, "the Source page of renamed.mpage");
            assertEquals(bufnr, session.getAttachedBufnr(), "the same Neovim buffer");

            type(widgetOf(sourcePage), 'u');
            expectText(sourcePage, "<project/>\n");
        } finally {
            page().closeEditor(multiPage, false);
        }
    }

    /**
     * {@code :bufdo ... | update} saves every changed file through Eclipse: the document buffers are
     * {@code buftype=acwrite}, and their write hook asks Eclipse to save (core/LuaScripts.DOCUMENT_BUFFER_MODULE).
     */
    @Test
    void bufdoUpdateSavesEveryChangedFileThroughEclipse() throws Exception {
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor second = openFile("second.txt", "banana\n");
        ITextEditor unchanged = openFile("third.txt", "kiwi\n");
        page.activate(editor);
        waitForAttach(editor, "test.txt");
        try {
            session.commandAsync("bufdo %s/a/A/ge | update");

            waitUntil("second.txt saved", TIMEOUT_MS, () -> "bAnAnA\n".equals(fileText("second.txt")),
                    () -> "; it reads " + fileText("second.txt").replace("\n", "\\n"));
            waitUntil("test.txt saved", TIMEOUT_MS, () -> "AlphA\nbetA\ngAmmA\n".equals(fileText("test.txt")));
            assertFalse(second.isDirty());
            assertFalse(editor.isDirty());
            assertFalse(unchanged.isDirty());
        } finally {
            page.closeEditor(second, false);
            page.closeEditor(unchanged, false);
        }
    }

    // The clipboard (Eclipse is Neovim's clipboard provider; see core/ClipboardRegisters), in memory here
    // (ClipboardForEachTest); the real one is ClipboardBridgeTest's. No g:clipboard of the developer's
    // can interfere: the UI tests read no personal Neovim config.

    /**
     * JUnit applied ClipboardForEachTest in the test Eclipse too. Were its registration lost, every other
     * clipboard test here would still pass, on the computer's clipboard.
     */
    @Test
    void theTestsHaveAClipboardOfTheirOwn() {
        assertTrue(SystemClipboard.INSTANCE.inUse() instanceof MemoryClipboard, "not the computer's clipboard");
    }

    @Test
    void plusPPastesTextCopiedInAnotherProgram() {
        setClipboard("copied ");
        type(widget, "\"+P");
        expectText("copied alpha\nbeta\ngamma\n");
    }

    @Test
    void plusYyCopiesTheLineToTheSystemClipboard() {
        setClipboard("before");
        type(widget, "j\"+yy");
        settle();
        waitUntil("the copy", TIMEOUT_MS, () -> ("beta" + System.lineSeparator()).equals(SystemClipboard.INSTANCE.paste(Selection.CLIPBOARD).orElse("")));
    }

    /**
     * A block yanked with a plain {@code y} is a block in {@code "*p} where {@code "*} is the same clipboard as
     * {@code "+} (Windows, macOS). On Linux {@code "*} is another one, so there {@code "+p} is asked.
     */
    @Test
    void aYankedBlockPastesAsABlockFromTheClipboard() {
        type(widget, "gg");
        session.inputAsync("<C-v>");
        waitUntil("visual block mode", TIMEOUT_MS, () -> "\u0016".equals(session.getMode()));
        type(widget, "jy");
        waitUntil("the yank", TIMEOUT_MS, () -> SystemClipboard.INSTANCE.paste(Selection.CLIPBOARD).isPresent());
        type(widget, "gtk".equals(SWT.getPlatform()) ? "\"+p" : "\"*p");
        expectText("aalpha\nbbeta\ngamma\n");
    }

    private static void setClipboard(String text) {
        SystemClipboard.INSTANCE.copy(Selection.CLIPBOARD, text);
    }

    /**
     * A change Eclipse makes by itself in normal mode (here: what a formatter or refactoring would
     * do) must reach Neovim. Otherwise {@code Gdd} would delete Neovim's stale last line, "gamma",
     * and its line event would remove "beta" from the document instead.
     */
    @Test
    void eclipsesOwnChangesInNormalModeReachNeovim() throws Exception {
        document.replace(0, 0, "zeta\n");
        type(widget, "G");
        type(widget, "dd");
        expectText("zeta\nalpha\nbeta\n");
    }

    /**
     * After Eclipse's undo brings back a deleted line, Neovim's cursor is where Eclipse's caret is,
     * on that line. Otherwise inserting the line above Neovim's cursor would push the cursor one
     * line down, and {@code j dd} would delete the wrong line.
     *
     * <p>Neovim is done with the {@code dd} before the undo: the text arrives before its report of the
     * cursor, and the caret follows a report that comes after the undo to "beta", the line it is about. The
     * undo's own selection then puts the caret back, but Eclipse makes one only while the editor has the
     * keyboard focus, which a desktop can take away for a moment.
     */
    @Test
    void afterEclipsesUndoNeovimsCursorIsOnTheRestoredLine() {
        type(widget, "ggdd");
        expectText("beta\ngamma\n");
        settle(); // see above: the text alone does not say that Neovim's cursor has been reported
        ITextOperationTarget target = editor.getAdapter(ITextOperationTarget.class);
        target.doOperation(ITextOperationTarget.UNDO);
        expectText("alpha\nbeta\ngamma\n");
        settle(); // let the push reach Neovim
        type(widget, "jdd");
        expectText("alpha\ngamma\n");
    }

    /**
     * Ctrl+A, Delete and {@code u}: the file's last line break is back too, and the saved file is as
     * it was. {@code Gdd} deletes the last line on both sides, so no line was added on either.
     */
    @Test
    void anUndoneDeleteOfTheWholeTextKeepsTheFilesLastLineBreak() throws Exception {
        type(widget, "gg"); // Neovim has the text
        settle();
        ITextOperationTarget target = editor.getAdapter(ITextOperationTarget.class);
        target.doOperation(ITextOperationTarget.SELECT_ALL);
        target.doOperation(ITextOperationTarget.DELETE);
        expectText("");
        settle(); // let the push reach Neovim
        type(widget, "u");
        expectText("alpha\nbeta\ngamma\n");
        type(widget, "Gdd");
        expectText("alpha\nbeta\n");
    }

    /**
     * {@code ggdG}, then {@code u}, {@code p} or an insert: the lines end as the file's did, not as this
     * computer's do. Both kinds are tried, so that one of them is not the computer's own.
     */
    @Test
    void anEmptiedFileKeepsItsLineEnds() throws Exception {
        for (String nl : List.of("\n", "\r\n")) {
            String text = "alpha" + nl + "beta" + nl;
            document.set(text);
            type(widget, "ggyG"); // Neovim has the text
            settle();
            type(widget, "ggdG");
            expectText("");
            type(widget, "u");
            expectText(text);
            type(widget, "ggdG");
            expectText("");
            type(widget, "p");
            expectText(nl + text);
            type(widget, "ggdG");
            expectText("");
            type(widget, "inew");
            escape(widget);
            expectText("new" + nl);
            type(widget, "ox");
            escape(widget);
            expectText("new" + nl + "x" + nl);
        }
    }

    /**
     * {@code :set ff=dos} converts the document as Eclipse's own command does: the caret stays, the editor is dirty,
     * {@code :w} on the same line saves the new text, and Eclipse's Undo takes it back. The option says how the
     * lines end, also after that.
     */
    @Test
    void setFileformatConvertsTheLineEndings() throws Exception {
        ITextEditor opened = openFile("ff.txt", "alpha\nbeta\ngamma\n");
        IDocument text = documentOf(opened);
        StyledText target = widgetOf(opened);
        type(target, "jl");
        settle();
        type(target, ":set ff=dos | w\r");
        waitUntil("ff.txt saved with CRLF", TIMEOUT_MS, () -> !opened.isDirty() && "alpha\r\nbeta\r\ngamma\r\n".equals(text.get()));
        assertEquals("alpha\r\nbeta\r\ngamma\r\n", Files.readString(project.getFile("ff.txt").getLocation().toFile().toPath()));
        settle();
        assertEquals(1, target.getLineAtOffset(target.getCaretOffset()), "the caret's line");
        assertEquals(1, target.getCaretOffset() - target.getOffsetAtLine(1), "the caret's column");
        assertEquals("dos false", formatAndModified());
        type(target, "yyp");
        waitUntil("a new line with CRLF", TIMEOUT_MS, () -> "alpha\r\nbeta\r\nbeta\r\ngamma\r\n".equals(text.get()));
        type(target, "u");
        waitUntil("u takes the line back, not the conversion", TIMEOUT_MS, () -> "alpha\r\nbeta\r\ngamma\r\n".equals(text.get()));
        type(target, ":set ff=unix\r");
        waitUntil("LF", TIMEOUT_MS, () -> "alpha\nbeta\ngamma\n".equals(text.get()));
        assertTrue(opened.isDirty(), "converted, not saved");
        waitUntil("Neovim knows", TIMEOUT_MS, () -> "unix true".equals(formatAndModified()));
        opened.getAdapter(ITextOperationTarget.class).doOperation(ITextOperationTarget.UNDO);
        waitUntil("CRLF again", TIMEOUT_MS, () -> "alpha\r\nbeta\r\ngamma\r\n".equals(text.get()));
        waitUntil("'fileformat' follows Eclipse's Undo", TIMEOUT_MS, () -> formatAndModified().startsWith("dos"));
    }

    /**
     * What Neovim does right behind the conversion is kept: a command on the same line, keys, an insert. The
     * conversion touches every line, and all of that was dropped as a change to lines Eclipse had just edited.
     */
    @Test
    void setFileformatKeepsWhatFollowsAtOnce() throws Exception {
        ITextEditor opened = openFile("ff2.txt", "alpha\nbeta\ngamma\n");
        IDocument text = documentOf(opened);
        StyledText target = widgetOf(opened);
        type(target, ":set ff=dos | %s/a/b/g | w\r");
        waitUntil("both, saved", TIMEOUT_MS, () -> !opened.isDirty() && "blphb\r\nbetb\r\ngbmmb\r\n".equals(text.get()));
        type(target, "gg:set ff=unix\rx:set ff=dos\rjx");
        waitUntil("x after each", TIMEOUT_MS, () -> "lphb\r\netb\r\ngbmmb\r\n".equals(text.get()));
        type(target, ":set ff=unix\rA!");
        escape(target);
        waitUntil("an insert", TIMEOUT_MS, () -> "lphb\netb!\ngbmmb\n".equals(text.get()));
        settle();
    }

    /**
     * The caret stays on its line at a line's start, on an empty line and in an insert at a line's end: places
     * next to a line end that is replaced. It went to the line above, or before the text just typed.
     */
    @Test
    void setFileformatKeepsTheCaretNextToALineEnd() throws Exception {
        ITextEditor opened = openFile("ff3.txt", "alpha\n\nbeta\ngamma\n");
        IDocument text = documentOf(opened);
        StyledText target = widgetOf(opened);
        type(target, "jj:set ff=dos\r");
        waitUntil("CRLF", TIMEOUT_MS, () -> "alpha\r\n\r\nbeta\r\ngamma\r\n".equals(text.get()));
        settle();
        assertEquals(text.getLineOffset(2), target.getCaretOffset(), "the start of beta");
        type(target, "k:set ff=unix\r");
        waitUntil("LF", TIMEOUT_MS, () -> "alpha\n\nbeta\ngamma\n".equals(text.get()));
        settle();
        assertEquals(text.getLineOffset(1), target.getCaretOffset(), "the empty line");
        type(target, "dd");
        waitUntil("dd takes that line", TIMEOUT_MS, () -> "alpha\nbeta\ngamma\n".equals(text.get()));
        type(target, "AXX");
        ctrlKey(target, 'o');
        type(target, ":set ff=dos\rYY");
        escape(target);
        waitUntil("typed on", TIMEOUT_MS, () -> "alpha\r\nbetaXXYY\r\ngamma\r\n".equals(text.get()));
        settle();
        assertEquals(7, target.getCaretOffset() - target.getOffsetAtLine(1), "on the last letter");
    }

    /** The view stays where it is: it moved up a line at each conversion. */
    @Test
    void setFileformatKeepsTheViewsTopLine() throws Exception {
        ITextEditor opened = openFile("ff4.txt", "line\n".repeat(200));
        StyledText target = widgetOf(opened);
        type(target, "100Gzz");
        settle();
        int top = target.getTopIndex();
        assertTrue(top > 0, "scrolled");
        for (String format : List.of("dos", "unix", "dos")) {
            type(target, ":set ff=" + format + "\r");
            waitUntil(format, TIMEOUT_MS, () -> documentOf(opened).get().contains("\r") == "dos".equals(format));
            settle();
            assertEquals(top, target.getTopIndex(), format);
            assertEquals(99, target.getLineAtOffset(target.getCaretOffset()), format);
        }
    }

    private String formatAndModified() {
        return String.valueOf(SessionProbe.lua(session, "return vim.bo.fileformat .. ' ' .. tostring(vim.bo.modified)"));
    }

    /**
     * A file with both kinds of line endings is left as it is, with a message that says how to make them one;
     * {@code :set ff=unix} does, though the option may say that already. Background editors too ({@code :bufdo}).
     */
    @Test
    void aFileWithMixedLineEndingsIsToldOfAndConvertedOnRequest() throws Exception {
        String mixed = "alpha\nbeta\r\ngamma\n";
        ITextEditor opened = openFile("mixed.txt", mixed);
        IDocument text = documentOf(opened);
        expectShown(LineEndings.of(mixed).mixedMessage("mixed.txt"));
        assertEquals(mixed, text.get());
        assertFalse(opened.isDirty(), "only told");
        ITextEditor second = openFile("mixed2.txt", mixed);
        session.commandAsync("bufdo set ff=unix");
        for (ITextEditor each : List.of(opened, second)) {
            waitUntil("all LF", TIMEOUT_MS, () -> "alpha\nbeta\ngamma\n".equals(documentOf(each).get()));
        }
        settle();
    }

    /**
     * A {@code ^M} at the end of the first line, typed fast ({@code A Ctrl-V Ctrl-M Esc}): the other lines
     * keep the file's line ends. Every one of a {@code \n} file got {@code \r\n}. How the {@code ^M} itself
     * is shown depends on how fast Eclipse drew it (a line's end, or an empty line), so line 1 is left out.
     */
    @Test
    void aCarriageReturnOnTheFirstLineLeavesTheOtherLineEndsAlone() throws Exception {
        document.set("alpha\nbeta\ngamma\n");
        type(widget, "gg0"); // Neovim has the text
        settle();
        type(widget, "A");
        ctrlKey(widget, 'v');
        ctrlKey(widget, 'm');
        escape(widget);
        type(widget, "Gox");
        escape(widget);
        waitUntil("the other lines to end as before", TIMEOUT_MS,
                () -> document.get().endsWith("beta\ngamma\nx\n"));
        settle();
        type(widget, "uu"); // Go, then the ^M
        expectText("alpha\nbeta\ngamma\n");
    }

    /**
     * A text without a last line break pasted over all of the file, then {@code u}, and again with Ctrl+Z: the
     * file is as it was, and {@code Gdd} deletes its last line, not an empty one only Neovim has.
     */
    @Test
    void anUndonePasteOverAllGivesTheFilesLastLineBreakBack() {
        type(widget, "gg"); // Neovim has the text
        settle();
        for (boolean inNeovim : new boolean[] { true, false }) {
            widget.selectAll();
            widget.insert("x\ny"); // one change, as Eclipse's Paste makes
            expectText("x\ny");
            settle(); // let the push reach Neovim
            if (inNeovim) {
                type(widget, "u");
            } else {
                editor.getAdapter(ITextOperationTarget.class).doOperation(ITextOperationTarget.UNDO);
            }
            expectText("alpha\nbeta\ngamma\n");
            settle();
        }
        type(widget, "Gdd");
        expectText("alpha\nbeta\n");
    }

    /**
     * A file emptied and saved is empty and unmarked after {@code i} and {@code Esc}, {@code x} and {@code ~}, as in
     * Vim. Then the text, typed or pasted, ends with a line break, as the file did; Ctrl+Z back at the empty text clears the mark, and {@code .} repeats the text without the line break.
     */
    @Test
    void anEmptiedAndSavedFileIsUnchangedUntilTextComes() {
        type(widget, "ggdG");
        expectText("");
        settle();
        editor.doSave(new NullProgressMonitor());
        for (String keys : new String[] { "i", "A", "x", "~" }) {
            type(widget, keys);
            settle();
            escape(widget);
            waitUntil("the file unchanged after " + keys, TIMEOUT_MS, () -> document.get().isEmpty() && !editor.isDirty());
            settle();
            assertEquals("", document.get(), keys);
            assertFalse(editor.isDirty(), keys);
        }
        beginInsert();
        type(widget, "a");
        expectText("a\n");
        assertEquals(1, widget.getCaretOffset(), "behind the letter");
        escape(widget);
        settle();
        undo();
        expectText("\n");
        undo();
        expectText("");
        assertFalse(editor.isDirty(), "the saved text again");
        settle();

        beginInsert();
        type(widget, "ab");
        escape(widget);
        settle();
        type(widget, ".");
        expectText("aabb\n");

        type(widget, "ggdG");
        expectText("");
        settle();
        beginInsert();
        widget.insert("pasted"); // as Eclipse's Paste does
        expectText("pasted\n");
        escape(widget);
    }

    /** Several inserts typed fast in an emptied file: the last one's text goes before the line break, on line 1. */
    @Test
    void insertsTypedFastInAnEmptiedFileKeepTheCaretOnItsLine() {
        type(widget, "ggdG");
        expectText("");
        settle();
        for (String first : new String[] { "i", "R", "a" }) {
            type(widget, first);
            escape(widget);
            type(widget, "x");
            beginInsert();
            type(widget, "z");
            expectText("z\n");
            escape(widget);
            settle();
            type(widget, "ggdG");
            expectText("");
            settle();
        }
    }

    /**
     * An insert that ends and the next one at once, by a mapping to {@code <Esc>A} or by keys typed fast: the text
     * goes where Neovim's cursor is by then, also when it is typed a while later, or the moment Eclipse may type.
     */
    @Test
    void textOfAnInsertBegunAsTheLastOneEndedGoesToNeovimsCursor() {
        SessionProbe.lua(session, "vim.keymap.set('i', '<C-g>', '<Esc>A')");
        try {
            for (boolean later : new boolean[] { true, false }) {
                onlyLineAb();
                beginInsert();
                type(widget, "q");
                ctrlKey(widget, 'g');
                typeZ(later);
                expectText("qabz\n");
                escape(widget);

                onlyLineAb();
                type(widget, "i");
                escape(widget);
                type(widget, "o");
                typeZ(later);
                expectText("ab\nz\n");
                escape(widget);
            }
        } finally {
            SessionProbe.lua(session, "vim.keymap.del('i', '<C-g>')");
        }
    }

    /**
     * Eclipse's Paste among keys typed fast, before Eclipse may type: the text goes where the keys go, no letter is
     * lost, and {@code .} repeats it. Pasted into the document instead, it hid the letters Neovim typed meanwhile,
     * and Esc took them away.
     */
    @Test
    void aPasteAmongKeysTypedFastKeepsTheLettersAroundIt() {
        SessionProbe.lua(session, "vim.keymap.set('i', '<C-g>', '<Esc>A')");
        try {
            onlyLineAb();
            beginInsertAtOnce();
            pasteText("PQ");
            type(widget, "z");
            expectAfterEsc("PQzab\n");
            type(widget, "$.");
            expectText("PQzaPQzb\n");

            onlyLineAb();
            type(widget, "i"); // not reported yet: Eclipse pastes, as in Normal mode, or Neovim does
            pasteText("PQ");
            type(widget, "z");
            expectAfterEsc("PQzab\n");

            onlyLineAb();
            beginInsertAtOnce();
            type(widget, "y");
            pasteText("P\nQ");
            type(widget, "z");
            expectAfterEsc("yP\nQzab\n");

            onlyLineAb();
            beginInsert();
            ctrlKey(widget, 'g');
            // Until the key is sent, and in Normal mode, between the mapping's <Esc> and its A, Eclipse pastes at its caret.
            waitUntil("the insert the A began", TIMEOUT_MS,
                    () -> !session.isLeavingInsertMode() && "i".equals(session.getMode()));
            pasteText("PQ");
            type(widget, "z");
            expectAfterEsc("abPQz\n");
        } finally {
            SessionProbe.lua(session, "vim.keymap.del('i', '<C-g>')");
        }
    }

    /** A plug-in's {@code vim.paste} fails: the text goes in without it, once, and in order with the keys. */
    @Test
    void aPasteAPlugInRefusesStillGoesIn() {
        SessionProbe.lua(session, "_G.n4e_paste, _G.n4e_pastes = vim.paste, 0 "
                + "vim.paste = function() _G.n4e_pastes = _G.n4e_pastes + 1 error('no paste') end");
        try {
            onlyLineAb();
            beginInsertAtOnce();
            type(widget, "y");
            pasteText("PQ");
            type(widget, "z");
            expectAfterEsc("yPQzab\n");
            assertEquals("1", String.valueOf(SessionProbe.lua(session, "return _G.n4e_pastes")));
        } finally {
            SessionProbe.lua(session, "vim.paste, _G.n4e_paste, _G.n4e_pastes = _G.n4e_paste, nil, nil");
        }
    }

    /** Neovim may not change the buffer: Eclipse pastes, once, and has the insert back. */
    @Test
    @TextMayDiffer("Eclipse's text is not in a buffer Neovim may not change")
    void aPasteNeovimRefusesIsEclipses() {
        onlyLineAb();
        SessionProbe.lua(session, "vim.api.nvim_create_autocmd('InsertEnter', { once = true, "
                + "callback = function() vim.bo.modifiable = false end })");
        try {
            beginInsertAtOnce();
            pasteText("PQ");
            expectText("PQab\n");
            waitUntil("Eclipse typing", TIMEOUT_MS,
                    () -> session.isEclipseTypingReady() && !session.isNeovimDrivenInsert());
        } finally {
            SessionProbe.lua(session, "vim.bo.modifiable = true");
        }
        escape(widget);
    }

    /** In a file with Windows' line ends the pasted text has them too: one line break each in Neovim, no extra line. */
    @Test
    void aPasteAmongKeysTypedFastKeepsWindowsLineEnds() throws Exception {
        document.set("ab\r\ncd\r\n");
        type(widget, "gg0");
        settle();
        beginInsertAtOnce();
        pasteText("P\r\nQ");
        type(widget, "z");
        expectAfterEsc("P\r\nQzab\r\ncd\r\n");
    }

    /** Neovim is in the insert, and Eclipse may not type yet. */
    private void beginInsertAtOnce() {
        type(widget, "i");
        waitUntil("the insert", TIMEOUT_MS, session::isTypingMode);
    }

    private void expectAfterEsc(String text) {
        escape(widget);
        expectText(text);
        settle(); // Neovim's text may still replace Eclipse's here
        assertEquals(text, document.get());
    }

    /** What {@code StyledText.paste()} does with the clipboard's text; the tests leave the computer's clipboard alone. */
    private void pasteText(String text) {
        int before = widget.getCharCount();
        widget.insert(text);
        if (widget.getCharCount() != before) {
            widget.setSelection(widget.getSelection().x + text.length());
        }
    }

    /** The text "ab", the cursor on the "a". */
    private void onlyLineAb() {
        settle();
        type(widget, "ggdG");
        expectText("");
        beginInsert();
        type(widget, "ab");
        escape(widget);
        type(widget, "0");
        settle();
        assertEquals("ab\n", document.get());
    }

    private void typeZ(boolean later) {
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        if (later) {
            settle();
        }
        type(widget, "z");
    }

    /** Saved in an insert without text: the file has the line break then, and Esc leaves it saved. */
    @Test
    void aSaveInAnInsertOfAnEmptiedFileStaysSavedAfterEsc() {
        type(widget, "ggdG");
        expectText("");
        settle();
        beginInsert();
        expectText("\n");
        editor.doSave(new NullProgressMonitor());
        waitUntil("the file saved", TIMEOUT_MS, () -> !editor.isDirty());
        escape(widget);
        settle();
        assertEquals("\n", document.get());
        assertFalse(editor.isDirty());
    }

    /** Eclipse's own Undo and Redo in an insert bring a text back as it was, without a line break more. */
    @Test
    void undoAndRedoOfAnEmptiedTextInAnInsertAddNoLineBreak() {
        type(widget, "gg");
        settle();
        beginInsert();
        ITextOperationTarget target = editor.getAdapter(ITextOperationTarget.class);
        target.doOperation(ITextOperationTarget.SELECT_ALL);
        target.doOperation(ITextOperationTarget.DELETE);
        expectText("");
        undo();
        expectText("alpha\nbeta\ngamma\n");
        target.doOperation(ITextOperationTarget.REDO);
        expectText("");
        undo();
        expectText("alpha\nbeta\ngamma\n");
        escape(widget);
        assertFalse(editor.isDirty());
    }

    private void beginInsert() {
        type(widget, "i");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        settle(); // the undo step of the insert's start ends behind that
    }

    private void undo() {
        editor.getAdapter(ITextOperationTarget.class).doOperation(ITextOperationTarget.UNDO);
    }

    /**
     * New text typed in place of all of it ends with a line break, as the file did, whoever deleted the old one.
     * {@code dd} on the empty line an Enter typed last leaves deletes that line, not the text above.
     */
    @Test
    void textTypedInPlaceOfAllKeepsTheFilesLastLineBreak() {
        type(widget, "ggdG");
        expectText("");
        type(widget, "i");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "new");
        escape(widget);
        expectText("new\n");
        settle();

        ITextOperationTarget target = editor.getAdapter(ITextOperationTarget.class);
        target.doOperation(ITextOperationTarget.SELECT_ALL);
        target.doOperation(ITextOperationTarget.DELETE);
        expectText("");
        settle();
        type(widget, "i");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "newer\r");
        escape(widget);
        expectText("newer\n\n");
        type(widget, "dd");
        expectText("newer\n");
    }

    /**
     * Eclipse adds or removes lines above the caret (Organize Imports, a formatter): the caret stays on its
     * line, and Neovim's cursor with it. The caret's move during the edit used to be sent to Neovim
     * before the lines were, and the caret then went as many lines too far.
     */
    @Test
    void afterAnEclipseEditAboveTheCaretItStaysOnItsLine() throws Exception {
        for (String[] edit : new String[][] { { "0", "a\nb\nc\n" }, { "6", "" }, { "3", "new\n" } }) {
            document.set("l0\nl1\nl2\nl3\nl4\nl5\nl6\nl7\nl8\n");
            settle();
            type(widget, "gg4j");
            settle();
            document.replace(0, Integer.parseInt(edit[0]), edit[1]);
            settle();
            assertEquals("l4", widget.getLine(widget.getLineAtOffset(widget.getCaretOffset())), edit[1]);
            String expected = document.get().replace("l4\n", "");
            type(widget, "dd");
            expectText(expected);
        }
    }

    /**
     * Eclipse inserts a line at the caret, which is above the line Neovim's cursor is on: the caret
     * stays before it, and Neovim's cursor, pushed down by the new line, is put back there. Nothing but the push
     * places it, since no caret moved in Eclipse. Neovim's report of the pushed-down cursor used to
     * move the caret first, and {@code dd} deleted "alpha".
     */
    @Test
    void afterEclipseInsertsALineAtTheCaretNeovimsCursorIsOnIt() throws Exception {
        type(widget, "gg");
        settle();
        document.replace(0, 0, "zeta\n");
        settle(); // let the push reach Neovim
        type(widget, "dd");
        expectText("alpha\nbeta\ngamma\n");
    }

    /**
     * A plug-in that changes the text whenever it changed (a formatter, a "last changed" stamp)
     * answers Eclipse's change right after its push. Its edit reaches Eclipse, and both sides go on
     * with the same text: it used to be lost, and Eclipse's next change took it out of Neovim too.
     */
    @Test
    void aPluginsAnswerToEclipsesChangeReachesEclipse() throws Exception {
        pluginAnswersNextChange("""
                vim.api.nvim_create_autocmd('TextChanged', { buffer = 0, once = true, callback = answer })
                """);
    }

    /** The same from a plug-in that watches the buffer's lines, as a syntax or a language plug-in does. */
    @Test
    void anAnswerScheduledFromTheBuffersLineEventsReachesEclipse() throws Exception {
        pluginAnswersNextChange("""
                vim.api.nvim_buf_attach(0, false, { on_lines = function()
                  vim.schedule(answer)
                  return true -- once
                end })
                """);
    }

    /**
     * A formatter answers with the whole text, changing the lines above and below the caret's: the
     * caret stays on its line, and Neovim's cursor with it. The widget alone would put the caret at
     * the end of the change, and {@code dd} deleted "GAMMA".
     */
    @Test
    void aFormattersAnswerAroundTheCaretLeavesItOnItsLine() throws Exception {
        type(widget, "ggj");
        settle();
        io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, """
                vim.api.nvim_create_autocmd('TextChanged', { buffer = 0, once = true, callback = function()
                  vim.api.nvim_buf_set_lines(0, 0, -1, true, { 'ALPHA', 'beta', 'GAMMA', 'delta' })
                end })
                return true
                """);
        document.replace(document.getLength(), 0, "delta\n");
        expectText("ALPHA\nbeta\nGAMMA\ndelta\n");
        settle();
        type(widget, "dd");
        expectText("ALPHA\nGAMMA\ndelta\n");
    }

    /**
     * A plug-in answers with a line above the caret's, around the moment Neovim's cursor is placed at
     * the caret: both stay on their line, and {@code dd} deletes it, not the one above.
     */
    @Test
    void aPluginsLineAboveTheCaretLeavesBothCursorsOnTheirLine() throws Exception {
        type(widget, "ggj");
        settle();
        io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, """
                vim.api.nvim_create_autocmd('TextChanged', { buffer = 0, once = true, callback = function()
                  vim.api.nvim_buf_set_lines(0, 0, 0, true, { 'header' })
                end })
                return true
                """);
        document.replace(document.getLength(), 0, "delta\n");
        expectText("header\nalpha\nbeta\ngamma\ndelta\n");
        settle();
        type(widget, "dd");
        expectText("header\nalpha\ngamma\ndelta\n");
    }

    /**
     * Eclipse changes the document just after a key was typed, before Neovim's change arrives: the
     * key's line numbers are from before Eclipse's. By them {@code dd} on "beta" deleted "alpha".
     */
    @Test
    void aKeyTypedJustBeforeEclipsesChangeDeletesItsOwnLine() throws Exception {
        type(widget, "ggj");
        settle();
        type(widget, "dd"); // its change waits for the UI thread, which is here
        document.replace(0, 0, "x\n");
        expectText("x\nalpha\ngamma\n");
        settle();
        type(widget, "dd"); // both cursors are on the line that took its place
        expectText("x\nalpha\n");
    }

    /** A plug-in that changes a file as it opens, right after Eclipse's text was loaded into its buffer. */
    @Test
    void aPluginsAnswerToAFileOpeningReachesEclipse() throws Exception {
        io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, """
                vim.api.nvim_create_autocmd('BufEnter', { pattern = '*answered.txt', once = true, callback = function(event)
                  vim.api.nvim_buf_attach(event.buf, false, { on_lines = function(_, buf)
                    vim.schedule(function()
                      vim.api.nvim_buf_set_lines(buf, -2, -1, true, { 'answer' })
                    end)
                    return true -- once
                  end })
                end })
                return true
                """);
        ITextEditor opened = openFile("answered.txt", "one\ntwo\n");
        expectText(opened, "one\nanswer\n");
    }

    /** @param plugin Lua that calls {@code answer}, which changes the last line, at the buffer's next change */
    private void pluginAnswersNextChange(String plugin) throws Exception {
        type(widget, "gg");
        settle();
        io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, """
                local function answer()
                  vim.api.nvim_buf_set_lines(0, -2, -1, true, { 'answer' })
                end
                """ + plugin + "return true");
        document.replace(0, 0, "zeta\n");
        expectText("zeta\nalpha\nbeta\nanswer\n");
        settle();
        document.replace(0, 1, "Z"); // Eclipse's next change: its push finds nothing else to write
        settle();
        type(widget, "dd"); // Neovim's cursor stayed on the inserted line, where the caret is
        expectText("alpha\nbeta\nanswer\n");
    }

    /**
     * Linked editing, as in a local rename (Alt+Shift+R): both "foo" are linked, so an edit of one is
     * copied to the other. Neovim's {@code ciw} must arrive as a change of the name only (a change of
     * the whole line would end linked mode), and the copies must reach Neovim.
     */
    @Test
    void ciwInALinkedRenameChangesEveryOccurrence() throws Exception {
        linkTwoFoos();
        type(widget, "gg0");
        type(widget, "ciw");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "bar");
        escape(widget);
        expectText("bar = bar;\n");
        waitUntil("normal mode", TIMEOUT_MS, () -> "n".equals(session.getMode()));
        type(widget, "$x"); // Neovim's next edit: it must see the renamed line
        expectText("bar = bar\n");
    }

    /** A {@code Ctrl} key in the rename changes both names, and gives the insert back: the copy is no edit of the user's. */
    @Test
    void aCtrlKeyInALinkedRenameGivesTheInsertBack() throws Exception {
        linkTwoFoos();
        type(widget, "gg0ciw");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "bar");
        ctrlKey(widget, 'h');
        expectText("ba = ba;\n");
        waitUntil("Eclipse typing again", TIMEOUT_MS,
                () -> session.isEclipseTypingReady() && !session.isNeovimDrivenInsert());
        settle();
        assertFalse(session.isNeovimDrivenInsert());
        escape(widget);
    }

    /** Normal-mode edits in linked mode: {@code x} on one name is copied to the other, in Neovim too. */
    @Test
    void xInALinkedRenameChangesEveryOccurrence() throws Exception {
        linkTwoFoos();
        type(widget, "gg0x");
        expectText("oo = oo;\n");
        settle(); // let the copy reach Neovim
        type(widget, "$x");
        expectText("oo = oo\n");
    }

    /**
     * Keys that move the cursor in a linked rename: the copy is on the caret's line, and the caret still
     * goes where Neovim's cursor does, so the second {@code ~} is on the second letter.
     */
    @Test
    void theCaretFollowsAKeyInALinkedRename() throws Exception {
        linkTwoFoos();
        type(widget, "gg0~");
        expectText("Foo = Foo;\n");
        settle();
        type(widget, "~");
        expectText("FOo = FOo;\n");
        settle();
        type(widget, "~");
        expectText("FOO = FOO;\n");
    }

    /**
     * {@code ciw} on the second name of the line: Eclipse deletes the first one too, and typing goes on
     * where the second one was. The caret used to stand in Neovim's column, which is past the line's
     * end by then, and the new name was typed after the {@code ;}.
     */
    @Test
    void ciwOnALaterNameOfTheLineTypesInItsPlace() throws Exception {
        LinkedModeModel model = linkTwoFoos();
        new LinkedModeUI(model, (ITextViewer) editor.getAdapter(ITextOperationTarget.class)).enter();
        type(widget, "gg06l");
        settle();
        type(widget, "ciw");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        assertEquals(3, widget.getCaretOffset(), "behind \" = \"");
        type(widget, "bar");
        escape(widget);
        expectText("bar = bar;\n");
    }

    /**
     * {@code Ctrl-H} in the middle of that typing is Neovim's, and a letter typed at once goes to Neovim
     * as well: its line would take back the first name's change if Neovim did not have that yet.
     */
    @Test
    void ctrlHAndALetterAtOnceInALinkedRenameChangeEveryOccurrence() throws Exception {
        LinkedModeModel model = linkTwoFoos();
        new LinkedModeUI(model, (ITextViewer) editor.getAdapter(ITextOperationTarget.class)).enter();
        type(widget, "gg06l");
        settle();
        type(widget, "ciw");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "bar");
        expectText("bar = bar;\n");
        UiTestSupport.ctrlKey(widget, 'h');
        type(widget, "x");
        expectText("bax = bax;\n");
        waitUntil("Eclipse typing again", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "y");
        expectText("baxy = baxy;\n"); // before Esc, which ends the rename at once
        escape(widget);
    }

    /**
     * One key that changes the name several times, with no moment for a push in between: {@code Ctrl-W},
     * which Neovim carries out letter by letter, {@code .} and a mapping. Each change took the other
     * name's copy back, and the rename ended.
     */
    @Test
    void aKeyWithSeveralChangesInALinkedRenameChangesEveryOccurrence() throws Exception {
        SessionProbe.lua(session, "vim.keymap.set('n', 'gz', 'ciwbar<Esc>') return true");
        for (String name : new String[] { "gg0", "gg06l" }) {
            for (String keys : new String[] { "ciw", "gz", "." }) { // "." repeats the mapping's ciw
                LinkedModeModel model = linkTwoFoos();
                new LinkedModeUI(model, (ITextViewer) editor.getAdapter(ITextOperationTarget.class)).enter();
                type(widget, name);
                settle();
                type(widget, keys);
                if (keys.equals("ciw")) {
                    waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
                    type(widget, "bar");
                    expectText("bar = bar;\n");
                    ctrlKey(widget, 'w');
                    type(widget, "x");
                    expectText("x = x;\n");
                } else {
                    expectText("bar = bar;\n");
                }
                settle();
                assertTrue(LinkedModeModel.hasInstalledModel(document), "the rename goes on after " + keys);
                escape(widget);
                settle();
            }
        }
        SessionProbe.lua(session, "vim.keymap.del('n', 'gz') return true");
    }

    /**
     * Keys typed ahead in a linked rename, with both names on one line. The second key reached Neovim
     * before the first one's copy did, and its line took that copy back, which ended the rename too.
     */
    @Test
    void keysTypedAtOnceInALinkedRenameChangeEveryOccurrence() throws Exception {
        linkTwoFoos();
        type(widget, "gg0xx");
        expectText("o = o;\n");
        settle();
        assertTrue(LinkedModeModel.hasInstalledModel(document), "the rename goes on");
        type(widget, "$x");
        expectText("o = o\n");
    }

    /**
     * Eclipse edits the document while a macro plays: both changes stay, also when Eclipse's moves the
     * lines the macro is on. Neovim's whole text at the end of the playback lacks Eclipse's edit.
     */
    @Test
    void anEclipseEditWhileAMacroPlaysKeepsBoth() throws Exception {
        SessionProbe.lua(session, "vim.fn.setreg('q', 'A!\\27j') return true");
        for (int line : new int[] { 0, 3 }) {
            document.set("alpha\nbeta\ngamma\ndelta\n");
            settle();
            type(widget, "gg");
            settle();
            type(widget, "2@q");
            document.replace(document.getLineOffset(line), 0, "new\n");
            expectText(line == 0 ? "new\nalpha!\nbeta!\ngamma\ndelta\n" : "alpha!\nbeta!\ngamma\nnew\ndelta\n");
            settle();
            expectText(line == 0 ? "new\nalpha!\nbeta!\ngamma\ndelta\n" : "alpha!\nbeta!\ngamma\nnew\ndelta\n");
        }
    }

    /**
     * A macro that changes the text and then saves and closes: the file on disk has the change. The
     * editor used to get a macro's changes only once it was over, so {@code ZZ} saved the text from
     * before it and closed an editor that counted as unchanged.
     */
    @Test
    void aMacroThatSavesAndClosesSavesItsChange() throws Exception {
        SessionProbe.lua(session, "vim.fn.setreg('q', 'ddZZ') return true");
        type(widget, "gg@q");
        waitUntil("the editor to close", TIMEOUT_MS, () -> page().findEditor(editor.getEditorInput()) == null);
        assertEquals("beta\ngamma\n", fileText("test.txt"));
        editor = null; // closed already
    }

    /**
     * A macro that ends with a mapping's first key, so that Neovim waits for the next one until
     * {@code 'timeoutlen'} ends the wait: the editor has the macro's change then, with the caret in its
     * place, without a key. An Eclipse edit made while it waits stays, and so does the macro's change.
     */
    @Test
    void aMacroThatEndsInAMappingsFirstKeyIsShownWithoutAKey() throws Exception {
        SessionProbe.lua(session, "vim.o.timeoutlen = 10 vim.keymap.set('n', '<Space>w', 'x') "
                + "vim.fn.setreg('q', 'jddj ') return true");
        document.set("alpha\nbeta\ngamma\ndelta\n");
        settle();
        type(widget, "gg");
        settle();
        type(widget, "@q");
        expectText("alpha\ngamma\ndelta\n");
        // j to "delta", then <Space>, which is l once the mapping is given up
        waitUntil("the caret on the e of delta", TIMEOUT_MS, () -> widget.getCaretOffset() == "alpha\ngamma\nd".length());

        type(widget, "gg@q");
        document.replace(0, 5, "ALPHA");
        expectText("ALPHA\ndelta\n");
        settle();
        expectText("ALPHA\ndelta\n");

        SessionProbe.lua(session, "vim.fn.setreg('q', 'vl ') return true");
        type(widget, "gg0@q");
        waitUntil("the macro's selection", TIMEOUT_MS, () -> "ALP".equals(widget.getSelectionText()));
    }

    /**
     * The editor is left while a macro waits for a key, which is then typed in another editor. The
     * macro's change reaches its own document. Not if Eclipse edited that document meanwhile: the
     * macro's line numbers are not the document's then, and would delete "alpha" for "beta", so
     * Eclipse's text stays, on both sides.
     */
    @Test
    void aMacroThatWaitsAsItsEditorIsLeftChangesNoOtherLine() throws Exception {
        SessionProbe.lua(session, "vim.fn.setreg('q', 'jddf') return true");
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), createFile("other.txt", "one\ntwo\n"), TEXT_EDITOR, true);
        for (boolean edited : new boolean[] { false, true }) {
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            document.set("alpha\nbeta\ngamma\n");
            settle();
            type(widget, "gg@q");
            waitUntil("Neovim waiting for the character of f", TIMEOUT_MS, session::isWaitingForArgument);
            if (edited) {
                document.replace(0, 0, "top\n");
            }
            page().activate(other);
            waitForAttach(other, "other.txt"); // or its widget would take the x as text
            type(widgetOf(other), "x");
            String expected = edited ? "top\nalpha\nbeta\ngamma\n" : "alpha\ngamma\n";
            expectText(expected);
            settle();
            assertEquals(expected, document.get());
            assertEquals(expected, SessionProbe.lua(session, "return table.concat(vim.api.nvim_buf_get_lines("
                    + "vim.fn.bufnr('test.txt'), 0, -1, true), '\\n') .. '\\n'"));
        }
        page().closeEditor(other, false);
    }

    /**
     * As above, but the user comes back before the macro ends: an edit Eclipse makes then stays. And
     * leaving a second time costs the macro nothing, though the editor has not followed Neovim between.
     */
    @Test
    void aMacroThatWaitsAsItsEditorIsLeftAndComeBackToChangesNoOtherLine() throws Exception {
        SessionProbe.lua(session, "vim.fn.setreg('q', 'jddf') return true");
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), createFile("other.txt", "one\ntwo\n"), TEXT_EDITOR, true);
        for (boolean edited : new boolean[] { true, false }) {
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            document.set("alpha\nbeta\ngamma\n");
            settle();
            type(widget, "gg@q");
            waitUntil("Neovim waiting for the character of f", TIMEOUT_MS, session::isWaitingForArgument);
            page().activate(other);
            waitForAttach(other, "other.txt");
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            if (edited) {
                document.replace(0, 0, "top\n");
                type(widget, "x");
            } else {
                page().activate(other);
                waitForAttach(other, "other.txt");
                type(widgetOf(other), "x");
            }
            String expected = edited ? "top\nalpha\nbeta\ngamma\n" : "alpha\ngamma\n";
            expectText(expected);
            settle();
            assertEquals(expected, document.get());
            assertEquals(expected, SessionProbe.lua(session, "return table.concat(vim.api.nvim_buf_get_lines("
                    + "vim.fn.bufnr('test.txt'), 0, -1, true), '\\n') .. '\\n'"));
        }
        page().closeEditor(other, false);
    }

    /**
     * The editor is left in the same turn of the UI thread as the keys were typed in, so that Neovim's
     * change is on its way to an editor that closes. An editor switch leaves only a moment for that, by
     * chance; letting go directly makes it certain.
     */
    @Test
    void aChangeOnItsWayAsTheEditorIsLeftIsKept() throws Exception {
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), createFile("other.txt", "one\ntwo\n"), TEXT_EDITOR, true);
        SessionProbe.lua(session, "vim.fn.setreg('q', 'jdd') return true");
        for (String keys : new String[] { "ggjdd", "gg@q" }) {
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            document.set("alpha\nbeta\ngamma\n");
            settle();
            type(widget, keys);
            EditorAttachManager.getInstance().detachQuietly();
            page().activate(other);
            waitForAttach(other, "other.txt");
            settle();
            assertEquals("alpha\ngamma\n", document.get(), keys);
            assertEquals("alpha gamma", SessionProbe.lua(session, "return table.concat(vim.api.nvim_buf_get_lines("
                    + "vim.fn.bufnr('test.txt'), 0, -1, true), ' ')"), keys);
        }
        page().closeEditor(other, false);
    }

    /**
     * Eclipse adds a line on top, and the user, on a line below, changes it and leaves the editor, all in
     * one turn of the UI thread, so that nothing of it has reached Neovim. The keys are for the text with
     * the new line: Neovim gets that before them. It used to get them first, and the changed "beta"
     * then went over another line.
     */
    @Test
    void anEclipseEditThenAKeyThenAnotherEditorKeepsAllThree() throws Exception {
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), createFile("other.txt", "one\ntwo\n"), TEXT_EDITOR, true);
        for (String[] keys : new String[][] { { "dd", "top alpha gamma" }, { "x", "top alpha eta gamma" } }) {
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            document.set("alpha\nbeta\ngamma\n");
            settle();
            type(widget, "ggj");
            settle();
            document.replace(0, 0, "top\n");
            type(widget, keys[0]);
            EditorAttachManager.getInstance().detachQuietly();
            page().activate(other);
            waitForAttach(other, "other.txt");
            settle();
            assertEquals(keys[1], document.get().trim().replace('\n', ' '), keys[0]);
            assertEquals(keys[1], SessionProbe.lua(session, "return table.concat(vim.api.nvim_buf_get_lines("
                    + "vim.fn.bufnr('test.txt'), 0, -1, true), ' ')"), keys[0]);
        }
        page().closeEditor(other, false);
    }

    /**
     * Keys that end an insert, then another editor, all before Neovim gets to the first of them (it is
     * busy). They are for the text of the editor they were typed in: the Esc brings that text to Neovim,
     * not the next editor's. The next editor's text used to go into the first one's buffer, so the
     * {@code x} deleted a character of it, and {@code u} brought it up in the first editor.
     */
    @Test
    void escThenAKeyThenAnotherEditorWhileNeovimIsBusy() throws Exception {
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), createFile("other.txt", "one\ntwo\n"), TEXT_EDITOR, true);
        typeThenLeaveWhileNeovimIsBusy("NEW", "x", other);
        assertEquals("alpha NE beta gamma", document.get().trim().replace('\n', ' '));
        assertEquals("one\ntwo\n", other.getDocumentProvider().getDocument(other.getEditorInput()).get());
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        settle();
        type(widget, "u");
        settle();
        assertEquals("alpha NEW beta gamma", document.get().trim().replace('\n', ' '));
        type(widget, "u");
        settle();
        assertEquals("alpha beta gamma", document.get().trim().replace('\n', ' '));
        page().closeEditor(other, false);
    }

    /** Esc and a key, then a rename of the file before Neovim gets to them: its buffer goes on, and so do the keys. */
    @Test
    void escThenAKeyThenARenameWhileNeovimIsBusy() throws Exception {
        typeThenWhileNeovimIsBusy("NEW", "x", () -> {
            NeovimEditorController before = EditorAttachManager.getInstance().activeControllerForTests();
            project.getFile("test.txt").move(project.getFile("renamed.txt").getFullPath(), true, null);
            waitUntil("the editor to attach to the renamed file", TIMEOUT_MS, () -> {
                NeovimEditorController c = EditorAttachManager.getInstance().activeControllerForTests();
                return c != null && c != before;
            });
        });
        String text = editor.getDocumentProvider().getDocument(editor.getEditorInput()).get();
        assertEquals("alpha NE beta gamma", text.trim().replace('\n', ' '));
    }

    /**
     * To another editor and back, a key, and to the other one again, all before Neovim gets to any of it.
     * The key's change was in Neovim only, and gone when the user came back to the file.
     */
    @Test
    void aKeyTypedOnTheWayBetweenTwoEditorsWhileNeovimIsBusyReachesItsFile() throws Exception {
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), createFile("other.txt", "one\ntwo\n"), TEXT_EDITOR, true);
        for (String[] keys : new String[][] { { "x", "lpha beta gamma" }, { "dd", "beta gamma" }, { "rZ", "Zlpha beta gamma" } }) {
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            document.set("alpha\nbeta\ngamma\n");
            settle();
            type(widget, "gg0");
            settle();
            CountDownLatch busy = keepNeovimBusy();
            try {
                activateWhileNeovimIsBusy(other);
                activateWhileNeovimIsBusy(editor);
                type(widget, keys[0]);
                activateWhileNeovimIsBusy(other);
            } finally {
                busy.countDown();
            }
            settle();
            assertEquals(keys[1], document.get().trim().replace('\n', ' '), keys[0]);
        }
        page().closeEditor(other, false);
    }

    /** Two lines typed, Esc, then another editor before Neovim gets to the Esc: the second line was there twice. */
    @Test
    void linesTypedJustBeforeAnotherEditorComeOnceWhileNeovimIsBusy() throws Exception {
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), createFile("other.txt", "one\ntwo\n"), TEXT_EDITOR, true);
        typeThenLeaveWhileNeovimIsBusy("NEW\rTWO", "", other);
        assertEquals("alpha NEW TWO beta gamma", document.get().trim().replace('\n', ' '));
        assertEquals("alpha NEW TWO beta gamma", SessionProbe.lua(session, "return table.concat("
                + "vim.api.nvim_buf_get_lines(vim.fn.bufnr('test.txt'), 0, -1, true), ' ')"));
        page().closeEditor(other, false);
    }

    /**
     * Opens a line below "alpha", types {@code text}, then Esc and {@code keys}, and activates
     * {@code next}, with Neovim busy from before the Esc until after the switch.
     */
    private void typeThenLeaveWhileNeovimIsBusy(String text, String keys, ITextEditor next) throws Exception {
        typeThenWhileNeovimIsBusy(text, keys, () -> {
            activateWhileNeovimIsBusy(next);
        });
    }

    /** What the user does in Eclipse meanwhile. */
    @FunctionalInterface
    private interface EclipseWork {
        void run() throws Exception;
    }

    /** As {@link #typeThenLeaveWhileNeovimIsBusy}, with {@code then} in place of the switch. */
    private void typeThenWhileNeovimIsBusy(String text, String keys, EclipseWork then) throws Exception {
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        document.set("alpha\nbeta\ngamma\n");
        settle();
        type(widget, "ggo");
        waitUntil("Eclipse types", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, text);
        CountDownLatch busy = keepNeovimBusy();
        try {
            escape(widget);
            type(widget, keys);
            then.run();
        } finally {
            busy.countDown();
        }
        settle();
    }

    /**
     * Neovim mode is switched off and on while a macro waits for a key, as if the editor were stuck. The
     * push that follows is held until the wait's end, and the macro's change comes before it: also beside
     * a line Eclipse typed while the mode was off.
     */
    @Test
    void aMacroThatWaitsAsNeovimModeIsSwitchedOffAndOnIsKept() throws Exception {
        SessionProbe.lua(session, "vim.fn.setreg('q', 'jddf') return true");
        for (boolean edited : new boolean[] { false, true }) {
            document.set("alpha\nbeta\ngamma\n");
            settle();
            type(widget, "gg@q");
            waitUntil("Neovim waiting for the character of f", TIMEOUT_MS, session::isWaitingForArgument);
            NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
            controller.setNeovimModeActive(false);
            if (edited) {
                document.replace(0, 0, "top\n");
            }
            controller.setNeovimModeActive(true);
            type(widget, "x");
            String expected = (edited ? "top\n" : "") + "alpha\ngamma\n";
            expectText(expected);
            settle();
            assertEquals(expected, document.get());
        }
    }

    /**
     * A plug-in wiped the file's buffer without the notice that closes the editor, and another one starts
     * every empty file with a header. Neovim mode off and on makes the buffer anew, empty for a moment;
     * the header it gets there is not the file's.
     */
    @Test
    void aPluginsHeaderInABufferMadeAnewIsNotTheFiles() throws Exception {
        document.set("alpha\nbeta\n");
        settle();
        SessionProbe.lua(session, "vim.api.nvim_create_autocmd('BufEnter', { group = vim.api.nvim_create_augroup('test_header', {}),"
                + " callback = function(ev) if vim.api.nvim_buf_line_count(ev.buf) == 1 and vim.fn.getline(1) == '' then"
                + " vim.g.test_header_added = true vim.api.nvim_buf_set_lines(ev.buf, 0, 0, true, { 'header' }) end end })"
                + " vim.cmd('noautocmd bwipeout! ' .. vim.fn.bufnr('test.txt')) return true");
        try {
            NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
            controller.setNeovimModeActive(false);
            controller.setNeovimModeActive(true);
            settle();
            assertEquals(true, SessionProbe.lua(session, "return vim.g.test_header_added"), "the case came up");
            assertEquals("alpha\nbeta\n", document.get());
            assertEquals("alpha beta", SessionProbe.lua(session,
                    "return table.concat(vim.api.nvim_buf_get_lines(0, 0, -1, true), ' ')"));
        } finally {
            SessionProbe.lua(session, "vim.api.nvim_del_augroup_by_name('test_header') vim.g.test_header_added = nil return true");
        }
    }

    /**
     * Eclipse edits the document right after a key (a formatter at a save, a refactoring). Neovim's
     * whole text, which follows the key, does not have that edit and used to take it out again.
     */
    @Test
    void anEclipseEditRightAfterAKeyIsKept() throws Exception {
        for (String[] kind : new String[][] { { "x", "lpha\n" }, { "~", "Alpha\n" }, { "rX", "Xlpha\n" }, { "A", "alpha\n" } }) {
            document.set("alpha\nbeta\ngamma\n");
            settle();
            type(widget, "gg0" + kind[0]);
            document.replace(document.getLength(), 0, "delta\n");
            expectText(kind[1] + "beta\ngamma\ndelta\n");
            if (kind[0].equals("A")) {
                waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
                escape(widget);
            }
            settle();
            assertEquals(kind[1] + "beta\ngamma\ndelta\n", document.get(), "after " + kind[0]);
        }
    }

    /**
     * With Eclipse's linked-mode UI on (as a Java rename or a template starts it), Esc is taken by
     * Eclipse to leave linked mode before the plug-in's key listener sees it. One Esc must still end
     * Neovim's insert mode too ({@code KeyInterceptor.afterKeyDown}), not leave the user typing.
     */
    @Test
    void oneEscLeavesBothLinkedModeAndInsertMode() throws Exception {
        LinkedModeModel model = linkTwoFoos();
        ITextViewer viewer = (ITextViewer) editor.getAdapter(ITextOperationTarget.class);
        LinkedModeUI ui = new LinkedModeUI(model, viewer);
        ui.enter();
        type(widget, "gg0");
        type(widget, "ciw");
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "bar");

        escape(widget);

        expectText("bar = bar;\n");
        waitUntil("normal mode after one Esc", TIMEOUT_MS, () -> "n".equals(session.getMode()),
                () -> "; mode " + session.getMode());
        assertFalse(LinkedModeModel.hasInstalledModel(document), "linked mode ended");
        type(widget, "$x"); // Neovim's next edit: it must see the renamed line
        expectText("bar = bar\n");
    }

    /** Makes the document "foo = foo;" with both names linked, the way a rename does. */
    private LinkedModeModel linkTwoFoos() throws Exception {
        document.set("foo = foo;\n");
        settle(); // Eclipse's own change is pushed to Neovim
        LinkedPositionGroup group = new LinkedPositionGroup();
        group.addPosition(new LinkedPosition(document, 0, 3));
        group.addPosition(new LinkedPosition(document, 6, 3));
        LinkedModeModel model = new LinkedModeModel();
        model.addGroup(group);
        model.forceInstall();
        return model;
    }

    /** {@code o} after a line ending in a brace starts one level further in, like the Eclipse formatter. */
    @Test
    void oIndentsTheFirstLineOfABlock() throws Exception {
        IFile file = project.getFile("Brace.java");
        file.create(new ByteArrayInputStream("class A {\n\tvoid f() {\n\t}\n}\n".getBytes(StandardCharsets.UTF_8)),
                true, null);
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor braceEditor = (ITextEditor) IDE.openEditor(page, file, "org.eclipse.ui.DefaultTextEditor", true);
        StyledText braceWidget = (StyledText) braceEditor.getAdapter(Control.class);
        IDocument braceDocument = braceEditor.getDocumentProvider().getDocument(braceEditor.getEditorInput());
        waitUntil("Neovim to attach to Brace.java", TIMEOUT_MS, () -> {
            NeovimEditorController c = EditorAttachManager.getInstance().activeControllerForTests();
            return c != null && c.getEditor() == braceEditor;
        });
        settle();

        type(braceWidget, "j");
        type(braceWidget, 'o');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(braceWidget, "x();");
        escape(braceWidget);
        waitUntil("the indented line", TIMEOUT_MS,
                () -> "class A {\n\tvoid f() {\n\t\tx();\n\t}\n}\n".equals(braceDocument.get()),
                () -> "; it reads " + braceDocument.get().replace("\n", "\\n").replace("\t", "\\t"));
        page.closeEditor(braceEditor, false);
    }

    /**
     * {@code o} in visual mode moves the cursor to the other end of the selection. Drawing the
     * selection moves the Eclipse caret, which must not be sent back to Neovim: that would put the
     * cursor back where it was. Here {@code o} then {@code j} shrinks the selection to "beta".
     */
    @Test
    void oInVisualLineModeMovesTheCursorToTheOtherEnd() {
        typeSlowly("ggVjoj");
        type(widget, 'd');
        expectText("alpha\ngamma\n");
    }

    /**
     * An editor closed with a {@code :} line open (its tab's x) takes the line with it: the keys typed
     * in the next editor are that editor's.
     */
    @Test
    void closingAnEditorCancelsItsOpenCommandLine() throws Exception {
        ITextEditor other = openOtherFile();
        openCommandLine(widgetOf(other), "messag");
        page().closeEditor(other, false);
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        settle();
        type(widget, "dd");
        expectText("beta\ngamma\n");
    }

    /**
     * Eclipse's Move Lines on a {@code V} selection keeps the moved lines marked, and {@code d}
     * then deletes those, not the lines whose numbers they had before.
     */
    @Test
    void afterMoveLinesDDeletesTheMarkedLines() throws Exception {
        typeSlowly("ggVj");
        runCommand("org.eclipse.ui.edit.text.moveLineDown");
        settle();
        expectText("gamma\nalpha\nbeta\n");
        type(widget, 'd');
        expectText("gamma\n");
    }

    /**
     * The Vim key contexts switch on the letters chosen for the mode (KeyContextRule): in normal mode
     * the Normal choices (Ctrl+F and Ctrl+W on, Ctrl+S off: {@link VimCtrlKeys#toNeovimByDefault}),
     * in insert mode the Insert choices (Ctrl+W on, Ctrl+F Eclipse's), whether Eclipse types or
     * Neovim drives the insert (block-visual {@code I}).
     */
    @Test
    void theKeyContextsSwitchOnTheLettersChosenForTheMode() {
        IContextService contexts = PlatformUI.getWorkbench().getService(IContextService.class);
        Predicate<Character> on = letter -> contexts.getActiveContextIds().contains(VimCtrlKeys.contextId(letter));
        waitUntil("normal mode's letters", TIMEOUT_MS, () -> on.test('f') && on.test('w') && !on.test('s'));

        type(widget, "gg");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        waitUntil("insert mode's letters while Eclipse types", TIMEOUT_MS, () -> on.test('w') && !on.test('f'));
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        waitUntil("normal mode's letters again", TIMEOUT_MS, () -> on.test('f') && on.test('w') && !on.test('s'));

        session.inputAsync("<C-v>");
        waitUntil("visual block mode", TIMEOUT_MS, () -> "\u0016".equals(session.getMode()));
        typeSlowly("j");
        type(widget, 'I');
        waitUntil("an insert Neovim drives", TIMEOUT_MS, session::isNeovimDrivenInsert);
        waitUntil("insert mode's letters while Neovim drives the insert", TIMEOUT_MS,
                () -> on.test('w') && on.test('o') && !on.test('f'));
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
    }

    /**
     * A sync point (docs/design/INSERT_CTRL_KEYS.md, section 2): Ctrl+W while Eclipse types hands the
     * typed text to Neovim, whose own Ctrl-W deletes the word; Eclipse then types on, and {@code .}
     * repeats the whole insert, Ctrl-W included, as in Vim.
     */
    @Test
    void ctrlWWhileEclipseTypesDeletesTheWordAndDotRepeatsTheWholeInsert() {
        type(widget, "gg");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, " foo bar");
        expectText("alpha foo bar\nbeta\ngamma\n");

        ctrlKey(widget, 'w');
        expectText("alpha foo \nbeta\ngamma\n");
        waitUntil("Eclipse types again", TIMEOUT_MS, session::isEclipseTypingReady);
        assertFalse(session.isNeovimDrivenInsert(), "Eclipse, not Neovim, types the rest");
        type(widget, "baz");
        expectText("alpha foo baz\nbeta\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());

        typeSlowly("j.");
        expectText("alpha foo baz\nbeta foo baz\ngamma\n");
    }

    /** Ctrl-U knows where the insert began, although Eclipse typed the text: it deletes only that. */
    @Test
    void ctrlUWhileEclipseTypesDeletesBackToWhereTheInsertBegan() {
        type(widget, "gg");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, " foo");
        expectText("alpha foo\nbeta\ngamma\n");
        ctrlKey(widget, 'u');
        expectText("alpha\nbeta\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
    }

    /**
     * Ctrl-T and Ctrl-D while Eclipse types: each is a sync point, and Neovim's own Ctrl-T indents the line by one {@code 'shiftwidth'}, Ctrl-D takes one
     * back. Each step is checked before the next key (one level, two, one again), so a lost key
     * fails the test; the caret stays after the text, where the insert goes on. The indent is the
     * one Neovim makes from the editor's settings (tabs or spaces, {@code core/LuaScripts}' indent
     * script), so the test reads it from Neovim rather than assuming one.
     */
    @Test
    void ctrlTAndCtrlDWhileEclipseTypesIndentByOneShiftwidthEach() {
        String oneLevel = indent(1);
        String twoLevels = indent(2);
        type(widget, "gg");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        ctrlKey(widget, 't');
        expectIndentedAlpha(oneLevel);
        ctrlKey(widget, 't');
        expectIndentedAlpha(twoLevels);
        ctrlKey(widget, 'd');
        expectIndentedAlpha(oneLevel);
        type(widget, '!');
        expectText(oneLevel + "alpha!\nbeta\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
    }

    /**
     * {@code levels} indent levels as Neovim writes them in this buffer: spaces with
     * {@code 'expandtab'}, else as many tabs as fit and spaces for the rest ({@code shiftwidth=4},
     * {@code tabstop=8}: two levels are one tab).
     */
    private String indent(int levels) {
        return (String) io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, """
                local width = vim.fn.shiftwidth() * LEVELS
                return vim.bo.expandtab and string.rep(' ', width)
                  or string.rep('\\t', math.floor(width / vim.bo.tabstop)) .. string.rep(' ', width % vim.bo.tabstop)"""
                .replace("LEVELS", Integer.toString(levels)));
    }

    /** Waits for the first line to be {@code indent} plus alpha, the caret after it, and Eclipse to type again. */
    private void expectIndentedAlpha(String indent) {
        expectText(indent + "alpha\nbeta\ngamma\n");
        int end = indent.length() + "alpha".length();
        waitUntil("the caret after alpha", TIMEOUT_MS, () -> widget.getCaretOffset() == end,
                () -> "; it is at " + widget.getCaretOffset());
        waitUntil("Eclipse types again", TIMEOUT_MS, session::isEclipseTypingReady);
    }

    /**
     * Ctrl-O runs one normal-mode command ({@code 0}: to the line's start) and the insert goes on
     * there; once Neovim is back in insert mode, Eclipse types again.
     */
    @Test
    void ctrlOWhileEclipseTypesRunsOneNormalCommandThenEclipseTypesOn() {
        type(widget, "gg");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, " foo");
        ctrlKey(widget, 'o');
        waitUntil("one normal-mode command", TIMEOUT_MS, () -> "niI".equals(session.getMode()));
        type(widget, '0');
        waitUntil("Eclipse types again", TIMEOUT_MS, session::isEclipseTypingReady);
        assertFalse(session.isNeovimDrivenInsert(), "Eclipse, not Neovim, types the rest");
        type(widget, "X");
        expectText("Xalpha foo\nbeta\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
    }

    /**
     * A normal-mode binding that had not been switched off yet when a key came in insert mode (the
     * key contexts follow the mode a moment late): the letter is Eclipse's in insert mode, so
     * Eclipse's command runs. Ctrl+D, given to Eclipse for insert mode, is Delete Line, not Vim's
     * unindent. The binding's delivery is simulated with the command's own entry point. The Esc
     * after it leaves both copies with the two lines: the push of the deletion came back from Neovim
     * as an echo, which deleted the next line too.
     */
    @Test
    @DisabledOnOs(value = OS.MAC, disabledReason = "Delete Line is Cmd+D on macOS: Ctrl+D runs nothing there")
    void aNormalModeBindingStillOnInInsertModeRunsEclipsesCommand() {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        store.setValue(PreferenceConstants.ctrlKeyInsert('d'), false);
        try {
            type(widget, "gg");
            type(widget, 'A');
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            EditorAttachManager.getInstance().activeControllerForTests().sendKey("<C-d>");
            expectText("beta\ngamma\n");
            assertTrue(session.isTypingMode(), "still in the insert");
            // The Esc pushes the deletion to Neovim; its echo must not delete "beta" as well.
            escape(widget);
            waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
            settle();
            expectText("beta\ngamma\n");
            assertEquals(List.of("beta", "gamma"), io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, "return vim.api.nvim_buf_get_lines(0, 0, -1, false)"));
        } finally {
            store.setToDefault(PreferenceConstants.ctrlKeyInsert('d'));
        }
    }

    /**
     * Ctrl-X then Ctrl-O asks for Eclipse's Content Assist (Vim's omni completion). The text editor
     * has no proposals to show, so the test checks that the command is run, through the workbench's
     * command service. Ticked for the test: Ctrl+X is Eclipse's in insert mode by default.
     */
    @Test
    void ctrlXCtrlOWhileEclipseTypesRunsContentAssist() {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        store.setValue(PreferenceConstants.ctrlKeyInsert('x'), true);
        try (CommandLog log = new CommandLog()) {
            List<String> run = log.run;
            type(widget, 'A');
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            ctrlKey(widget, 'x');
            ctrlKey(widget, 'o');
            waitUntil("Content Assist", TIMEOUT_MS,
                    () -> run.contains(ITextEditorActionDefinitionIds.CONTENT_ASSIST_PROPOSALS), run::toString);
            assertTrue(session.isTypingMode(), "not Ctrl-O's one normal-mode command");
            escape(widget);
            waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        } finally {
            store.setToDefault(PreferenceConstants.ctrlKeyInsert('x'));
        }
    }

    /**
     * Ctrl-X Ctrl-O while Neovim completes (after Ctrl-N, its list open): the completion ends with
     * its match kept, Eclipse types again, and Eclipse's Content Assist is run. Neovim's omni
     * completion is not: Neovim stays out of its Ctrl-X mode.
     */
    @Test
    void ctrlXCtrlOWhileNeovimCompletesEndsItAndRunsContentAssist() {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        store.setValue(PreferenceConstants.ctrlKeyInsert('x'), true);
        store.setValue(PreferenceConstants.ctrlKeyInsert('n'), true);
        try (CommandLog log = new CommandLog()) {
            List<String> run = log.run;
            document.set("apple\napricot\n");
            settle();
            typeSlowly("Go");
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, "ap");
            ctrlKey(widget, 'n');
            waitUntil("Neovim's list", TIMEOUT_MS, () -> popupMenu() != null);
            expectText("apple\napricot\napple\n");
            ctrlKey(widget, 'x');
            ctrlKey(widget, 'o');
            waitUntil("Content Assist", TIMEOUT_MS,
                    () -> run.contains(ITextEditorActionDefinitionIds.CONTENT_ASSIST_PROPOSALS), run::toString);
            waitUntil("the completion over", TIMEOUT_MS, () -> !session.isCompleting());
            waitUntil("Eclipse types again", TIMEOUT_MS, session::isEclipseTypingReady);
            waitUntil("Neovim's list gone", TIMEOUT_MS, () -> popupMenu() == null);
            assertEquals("i", session.getMode(), "Neovim is not in a Ctrl-X mode");
            expectText("apple\napricot\napple\n");
            type(widget, "s");
            expectText("apple\napricot\napples\n");
            escape(widget);
            waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
            settle();
            expectText("apple\napricot\napples\n");
        } finally {
            store.setToDefault(PreferenceConstants.ctrlKeyInsert('x'));
            store.setToDefault(PreferenceConstants.ctrlKeyInsert('n'));
        }
    }

    /**
     * Ctrl+X pressed and nothing after it (for Cut, out of habit), then a click into the text: the
     * Ctrl-X is forgotten, so the next Ctrl letter is not its second key. Ctrl+S, which Neovim
     * would take as Ctrl-X Ctrl-S (spelling suggestions), is Eclipse's Save again.
     *
     * <p>On macOS Save is Cmd+S, and Ctrl+S runs nothing. There the test checks the other side:
     * while a Ctrl-X waits, the editor gives Neovim every Ctrl letter ({@code util/KeyContextRule}),
     * so Ctrl+S would run the plug-in's own key command for it ({@link VimCtrlKeys#commandId}).
     * After the click it must not.
     */
    @Test
    void aClickForgetsACtrlXThatWaitsForItsSecondKey() {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        store.setValue(PreferenceConstants.ctrlKeyInsert('x'), true);
        try (CommandLog log = new CommandLog()) {
            List<String> run = log.run;
            type(widget, 'A');
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, "ab");
            ctrlKey(widget, 'x');
            settle();
            Event click = new Event();
            click.button = 1;
            click.count = 1;
            Point at = widget.getLocationAtOffset(0);
            click.x = at.x + 1;
            click.y = at.y + 1;
            widget.notifyListeners(SWT.MouseDown, click);
            widget.notifyListeners(SWT.MouseUp, click);
            settle();
            ctrlKey(widget, 's');
            if (org.eclipse.jface.util.Util.isMac()) {
                UiTestSupport.runUntilIdle(TIMEOUT_MS);
                settle();
                assertFalse(run.contains(VimCtrlKeys.commandId('s')),
                        () -> "Ctrl+S went to Neovim as Ctrl-X's second key: " + run);
                assertEquals("i", session.getMode(), "Neovim is not in a Ctrl-X mode");
            } else {
                waitUntil("Save", TIMEOUT_MS, () -> run.contains(org.eclipse.ui.IWorkbenchCommandConstants.FILE_SAVE), run::toString);
            }
            assertFalse(session.isCompleting(), "Ctrl+S was not Ctrl-X's second key");
            escape(widget);
            waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        } finally {
            store.setToDefault(PreferenceConstants.ctrlKeyInsert('x'));
        }
    }

    /**
     * Eclipse's Paste key (M1+V: Ctrl+V, on macOS Command+V) while Eclipse types for Neovim's insert
     * mode inserts the clipboard, and the insert goes on (the manual check ck-eclipse-keys). The
     * computer's clipboard: the editor's own Paste is Eclipse's, which reads no other.
     */
    @Test
    @Tag(ClipboardForEachTest.SYSTEM_CLIPBOARD)
    void eclipsesPasteKeyWorksWhileEclipseTypes() {
        type(widget, "gg");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        setClipboard(" pasted");
        UiTestSupport.m1Key(widget, 'v');
        expectText("alpha pasted\nbeta\ngamma\n");
        assertTrue(session.isTypingMode(), "still in the insert after the paste");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        expectText("alpha pasted\nbeta\ngamma\n");
    }

    /**
     * The same command among letters typed fast, before Eclipse may type ({@link EarlyPaste}); run by its id, since
     * {@code Ctrl+V} is Neovim's own key until the insert is reported. The computer's clipboard again.
     */
    @Test
    @Tag(ClipboardForEachTest.SYSTEM_CLIPBOARD)
    void eclipsesPasteAmongKeysTypedFastKeepsTheLettersAroundIt() throws Exception {
        setClipboard("PQ");
        type(widget, "gg");
        beginInsertAtOnce();
        type(widget, "x");
        runCommand("org.eclipse.ui.edit.paste");
        type(widget, "z");
        expectAfterEsc("xPQzalpha\nbeta\ngamma\n");
    }

    /**
     * Eclipse's own shortcuts still work while Eclipse types for Neovim's insert mode (the manual
     * check ck-eclipse-keys): Save (M1+S) saves, Content Assist (Ctrl+Space) is asked for, and the
     * insert goes on throughout. The keys go through the workbench's key bindings
     * ({@code UiTestSupport.m1Key}): Ctrl on Linux and Windows, Command on macOS.
     */
    @Test
    void eclipsesSaveAndContentAssistKeysWorkWhileEclipseTypes() {
        try (CommandLog log = new CommandLog()) {
            List<String> run = log.run;
            type(widget, "gg");
            type(widget, 'A');
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, " typed");
            expectText("alpha typed\nbeta\ngamma\n");

            UiTestSupport.m1Key(widget, 's');
            waitUntil("the save", TIMEOUT_MS, () -> !editor.isDirty());
            assertTrue(session.isTypingMode(), "still in the insert after the save");

            Event space = new Event();
            space.keyCode = ' ';
            space.character = ' ';
            space.stateMask = SWT.CTRL;
            space.doit = true;
            widget.notifyListeners(SWT.KeyDown, space);
            waitUntil("Content Assist", TIMEOUT_MS,
                    () -> run.contains(ITextEditorActionDefinitionIds.CONTENT_ASSIST_PROPOSALS), run::toString);
            assertTrue(session.isTypingMode(), "still in the insert after Content Assist");
            escape(widget); // closes Content Assist's popup if one opened
            escape(widget);
            waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
            expectText("alpha typed\nbeta\ngamma\n");
        }
    }

    /**
     * Fast typing with Ctrl-W mixed in loses nothing (the manual check ck-fast): every key goes at
     * once, with no wait between them, as a quick typist sends them. Eclipse and Neovim then hold the
     * same line, and {@code u} then Ctrl-R gives the same text back. Example: " one two three",
     * Ctrl-W, " four five", Ctrl-W, Ctrl-W, " six" leaves {@code alpha one two   six}. ({@code u}
     * takes back only the part after the last Ctrl-W: Neovim's default mappings start a new undo
     * step at each Ctrl-W and Ctrl-U, {@code :h default-mappings}.)
     * It checks the outcome only (no time limit of its own), so a slow machine just takes longer.
     */
    @Test
    void fastTypingWithCtrlWMixedInLosesNothing() {
        type(widget, "gg");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, " one two three");
        ctrlKey(widget, 'w');
        type(widget, " four five");
        ctrlKey(widget, 'w');
        ctrlKey(widget, 'w');
        type(widget, " six");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        String typed = "alpha one two   six";
        expectText(typed + "\nbeta\ngamma\n");
        waitUntil("Neovim's line is Eclipse's", TIMEOUT_MS,
                () -> typed.equals(io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session,
                        "return vim.fn.getline(1)")));
        type(widget, 'u');
        waitUntil("the undo, in Eclipse and Neovim alike", TIMEOUT_MS, () -> {
            String line = document.get().split("\n", -1)[0];
            return !typed.equals(line) && line.equals(io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe
                    .lua(session, "return vim.fn.getline(1)"));
        }, () -> "; the document is " + document.get());
        ctrlKey(widget, 'r');
        expectText(typed + "\nbeta\ngamma\n");
    }

    /**
     * Ctrl-C, when ticked for insert mode, ends the insert as Neovim's Ctrl-C in a terminal, which
     * ends it as Esc does: {@code 2A foo} leaves {@code foo foo}, and {@code .} repeats the typed
     * text with the count.
     */
    @Test
    void ctrlCEndsAnInsertAsNeovimsCtrlC() {
        IPreferenceStore store = Activator.getDefault().getPreferenceStore();
        store.setValue(PreferenceConstants.ctrlKeyInsert('c'), true);
        try {
            type(widget, "gg");
            type(widget, "2A");
            waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
            type(widget, " foo");
            ctrlKey(widget, 'c');
            waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
            expectText("alpha foo foo\nbeta\ngamma\n");
            typeSlowly("j.");
            expectText("alpha foo foo\nbeta foo foo\ngamma\n");
        } finally {
            store.setToDefault(PreferenceConstants.ctrlKeyInsert('c'));
        }
    }

    /**
     * Ctrl-R waits for a register name: Neovim drives the insert until it has one, so the {@code "}
     * that follows reaches it, and the unnamed register's text is inserted. Then Eclipse types
     * again, and {@code .} repeats the whole insert, the register's text included.
     */
    @Test
    void ctrlRWhileEclipseTypesInsertsARegisterThenEclipseTypesAgain() {
        typeSlowly("ggyiw"); // "alpha" in the unnamed register
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, " ");
        ctrlKey(widget, 'r');
        type(widget, '"');
        expectText("alpha alpha\nbeta\ngamma\n");
        waitUntil("Eclipse typing again", TIMEOUT_MS,
                () -> session.isEclipseTypingReady() && !session.isNeovimDrivenInsert());
        type(widget, "!");
        assertEquals("alpha alpha!\nbeta\ngamma\n", documentOf(editor).get(), "Eclipse typed it at once");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        typeSlowly("j.");
        expectText("alpha alpha!\nbeta alpha!\ngamma\n");
    }

    /**
     * Blockwise: {@code o} goes to the opposite corner, {@code O} to the other corner on the same
     * line. Ctrl-V is sent to Neovim directly (synthetic Ctrl keys miss the workbench bindings).
     */
    @Test
    void oAndCapitalOInVisualBlockModeMoveTheCursorToAnotherCorner() {
        type(widget, "gg");
        session.inputAsync("<C-v>");
        waitUntil("visual block mode", TIMEOUT_MS, () -> "\u0016".equals(session.getMode()));
        typeSlowly("jlo"); // cursor on "a" of "alpha", anchor on "e" of "beta"
        typeSlowly("O"); // cursor on "l", anchor on "b"
        typeSlowly("j"); // block: column 0-1 of "beta" only
        type(widget, 'd');
        expectText("alpha\nta\ngamma\n");
    }

    /**
     * {@code ZQ} is mapped in Neovim to Eclipse's close, which arrives after the key event is over.
     * Eclipse's own key listeners run after the plug-in's and use the editor; closed during the
     * event, the Java editor fails with a NullPointerException ("getViewer() is null").
     */
    @Test
    void zqClosesTheEditorAfterTheKeyEvent() {
        type(widget, "ZQ");
        assertFalse(widget.isDisposed(), "the editor must still exist while its key event runs");
        IWorkbenchPage page = editor.getSite().getPage();
        waitUntil("the editor to close", TIMEOUT_MS, () -> page.findEditor(editor.getEditorInput()) == null);
        editor = null; // closed already: nothing for closeEditor() to do
    }

    /** In a text file, which has no Open Declaration, {@code gd} is Neovim's own: to the word's first use. */
    @Test
    void gdInATextFileJumpsToTheFirstUseOfTheWord() {
        document.set("int x = 1;\ny = x;\n");
        settle(); // Eclipse's own change is pushed to Neovim
        type(widget, "G$h"); // on the x of "y = x;"
        type(widget, "gd");
        waitUntil("the caret on the first x", TIMEOUT_MS, () -> widget.getCaretOffset() == 4,
                () -> "; caret " + widget.getCaretOffset());
        type(widget, 'x');
        expectText("int  = 1;\ny = x;\n");
    }

    /**
     * Another plug-in may bind F3 for every text editor to a command the Text Editor has no handler
     * for (the test context in {@code fragment.xml} recreates that). {@code gd} is then Neovim's own,
     * not the error "gd: not available in this editor".
     */
    @Test
    void gdIsNeovimsOwnWhenTheF3CommandCannotRunHere() throws Exception {
        IContextService contexts = editor.getSite().getService(IContextService.class);
        IContextActivation activation = contexts.activateContext(
                "io.github.jm6cnddxbwftaks.neovim4eclipse.tests.context.unhandledF3");
        try {
            assertEquals("io.github.jm6cnddxbwftaks.neovim4eclipse.tests.commands.unhandledF3",
                    KeyBindings.commandIdFor("F3"), "F3 is bound, with no handler");
            document.set("int x = 1;\ny = x;\n");
            settle();
            type(widget, "G$h"); // on the x of "y = x;"
            type(widget, "gd");
            waitUntil("the caret on the first x", TIMEOUT_MS, () -> widget.getCaretOffset() == 4,
                    () -> "; caret " + widget.getCaretOffset());
        } finally {
            contexts.deactivateContext(activation);
        }
    }

    /**
     * The Generic Editor binds F3 to Open Hyperlink, how Language Server files go to a definition.
     * {@code gd} runs it only where a link is under the caret (here {@link TestHyperlinkDetector}'s
     * LINKME); on any other word it is Neovim's own, as in the plain Text Editor.
     */
    @Test
    void gdInTheGenericEditorOpensALinkOnlyWhereThereIsOne() throws Exception {
        IFile file = project.getFile("generic.txt");
        // Offsets: "word" at 2 and 14, LINKME at 7. None is 0, where the caret starts, so each wait
        // below can only be met by the step before it.
        file.create(new ByteArrayInputStream("a word LINKME\nword\n".getBytes(StandardCharsets.UTF_8)), true, null);
        IWorkbenchPage page = editor.getSite().getPage();
        ITextEditor generic = (ITextEditor) IDE.openEditor(page, file, "org.eclipse.ui.genericeditor.GenericEditor", true);
        try {
            waitForAttach(generic, "generic.txt in the Generic Editor");
            assertEquals("org.eclipse.ui.edit.text.open.hyperlink", KeyBindings.commandIdFor("F3"));
            StyledText genericWidget = widgetOf(generic);
            int openedBefore = TestHyperlinkDetector.OPENED.get();
            // Open Hyperlink where there is none shows a modal dialog ("Select a hyperlink target"),
            // which would block the test; close any such dialog, and fail below.
            List<String> dialogs = closeModalDialogsWhile(genericWidget);

            type(genericWidget, "G"); // on the second "word": no link there
            waitUntil("the caret on the second word", TIMEOUT_MS, () -> genericWidget.getCaretOffset() == 14,
                    () -> "; caret " + genericWidget.getCaretOffset());
            type(genericWidget, "gd");
            waitUntil("Neovim's gd: the caret on the first word", TIMEOUT_MS, () -> genericWidget.getCaretOffset() == 2,
                    () -> "; caret " + genericWidget.getCaretOffset() + ", dialogs " + dialogs);
            assertEquals(openedBefore, TestHyperlinkDetector.OPENED.get(), "no link was opened");
            assertEquals(List.of(), dialogs, "no dialog");

            type(genericWidget, "w"); // on LINKME; Neovim's cursor followed its own gd
            waitUntil("the caret on LINKME", TIMEOUT_MS, () -> genericWidget.getCaretOffset() == 7,
                    () -> "; caret " + genericWidget.getCaretOffset());
            type(genericWidget, "gd");
            waitUntil("the LINKME link opened", TIMEOUT_MS, () -> TestHyperlinkDetector.OPENED.get() == openedBefore + 1);
            assertEquals(List.of(), dialogs, "no dialog");
        } finally {
            page.closeEditor(generic, false);
        }
    }

    @Test
    void undoRevertsNeovimsChange() {
        type(widget, "ggdd");
        expectText("beta\ngamma\n");
        type(widget, 'u');
        expectText("alpha\nbeta\ngamma\n");
        assertEquals("n", session.getMode());
    }

    // ---- Eclipse's own edits reach Neovim (the parts without Java tooling) ----

    /** File › Revert (Eclipse's command, not {@code :e!}): Neovim gets the saved text back. */
    @Test
    void fileRevertReachesNeovim() throws Exception {
        type(widget, "ggdd");
        expectText("beta\ngamma\n");

        runCommand("org.eclipse.ui.file.revert");
        expectText("alpha\nbeta\ngamma\n");
        assertFalse(editor.isDirty());
        settle(); // let the push reach Neovim

        type(widget, "Gdd");
        expectText("alpha\nbeta\n");
    }

    /**
     * Neovim mode off (the Neovim toolbar toggle), an edit in plain Eclipse, Neovim mode on again:
     * the edit reaches Neovim when it is switched back on ({@code DocumentPush}), so {@code G dd}
     * deletes the real last line and {@code u} brings it back.
     */
    @Test
    void anEditWhileNeovimModeIsOffReachesNeovimWhenItIsBackOn() throws Exception {
        NeovimEditorController controller = EditorAttachManager.getInstance().activeControllerForTests();
        runCommand("io.github.jm6cnddxbwftaks.neovim4eclipse.commands.toggleMode");
        assertFalse(controller.isNeovimModeActive());
        document.replace(0, 0, "zeta\n");

        runCommand("io.github.jm6cnddxbwftaks.neovim4eclipse.commands.toggleMode");
        assertTrue(controller.isNeovimModeActive());
        settle();

        type(widget, "Gdd");
        expectText("zeta\nalpha\nbeta\n");
        type(widget, 'u');
        expectText("zeta\nalpha\nbeta\ngamma\n");
    }

    // ---- Keys ----

    /**
     * A macro recorded at full speed records its insert: the {@code i} starts insert mode before
     * Eclipse could take over the typing, so Neovim types {@code hello} and records it (KeyRouter).
     */
    @Test
    void aFastRecordingRecordsTheInsert() {
        type(widget, "ggqaihello");
        escape(widget);
        type(widget, "qj0@a");
        expectText("helloalpha\nhellobeta\ngamma\n");
    }

    /**
     * A macro recorded at a person's speed records its insert too: the session sees that Neovim is
     * recording (reg_recording() in its state) before the {@code i}, and makes the insert
     * Neovim-driven, so Neovim types {@code hello} and records it.
     */
    @Test
    void aSlowRecordingRecordsTheInsert() {
        typeSlowly("ggqaihello");
        escape(widget);
        settle();
        typeSlowly("qj0@a");
        expectText("helloalpha\nhellobeta\ngamma\n");
    }

    /**
     * Eclipse changes the document by itself (a paste with the mouse) in an insert Neovim types
     * while a macro is recorded: the change is not Neovim's typing, so it is pushed to Neovim
     * (NeovimEditorController's push gate), or Neovim's next line events and Esc would take it away.
     */
    @Test
    void anEditEclipseMakesWhileRecordingIsKept() throws Exception {
        typeSlowly("jqbA");
        waitUntil("an insert Neovim drives", TIMEOUT_MS, session::isNeovimDrivenInsert);
        typeSlowly("x");
        expectText("alpha\nbetax\ngamma\n");
        document.replace(0, 0, "pasted ");
        settle();
        typeSlowly("y");
        expectText("pasted alpha\nbetaxy\ngamma\n");
        escape(widget);
        typeSlowly("q");
        settle();
        expectText("pasted alpha\nbetaxy\ngamma\n");
        assertEquals(List.of("pasted alpha", "betaxy", "gamma"), session.getBufferLines(), "Neovim's lines");
    }

    /**
     * A carriage return inserted while a macro is recorded ({@code Ctrl-R Ctrl-R a}, register a
     * holding {@code "1\r2"}, inserts it literally): Neovim types the whole insert, its line is two
     * lines in Eclipse, and the keys after it still land on the right lines (SplitLines). After Esc
     * Neovim gets the split lines, so both count the same lines and {@code Gdd} deletes gamma.
     */
    @Test
    void aCarriageReturnInsertedWhileRecordingLeavesBothSidesWithTheSameLines() throws Exception {
        session.commandAsync("let @a = \"1\\r2\"");
        settle();
        typeSlowly("jqbA");
        waitUntil("an insert Neovim drives", TIMEOUT_MS, session::isNeovimDrivenInsert);
        ctrlKey(widget, 'r');
        ctrlKey(widget, 'r');
        typeSlowly("ax");
        expectText("alpha\nbeta1\r2x\ngamma\n");
        escape(widget);
        typeSlowly("q");
        settle(); // the push of the split lines included
        assertEquals(List.of("alpha", "beta1", "2x", "gamma"), session.getBufferLines(), "Neovim's lines");
        typeSlowly("Gdd");
        expectText("alpha\nbeta1\r2x\n");
    }

    /**
     * The same carriage return in an insert Eclipse types: Neovim drives while {@code Ctrl-R} waits
     * for the register, inserts it and hands typing back after a full sync, which is applied; at Esc
     * Neovim gets the split lines with Eclipse's typing.
     */
    @Test
    void aCarriageReturnInsertedBeforeAHandBackLeavesBothSidesWithTheSameLines() throws Exception {
        session.commandAsync("let @a = \"1\\r2\"");
        settle();
        typeSlowly("j");
        type(widget, 'A');
        waitUntil("Eclipse typing", TIMEOUT_MS, session::isEclipseTypingReady);
        ctrlKey(widget, 'r');
        ctrlKey(widget, 'r');
        type(widget, 'a');
        expectText("alpha\nbeta1\r2\ngamma\n");
        waitUntil("Eclipse types again", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, "x");
        expectText("alpha\nbeta1\r2x\ngamma\n");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
        settle(); // the push of the split lines included
        assertEquals(List.of("alpha", "beta1", "2x", "gamma"), session.getBufferLines(), "Neovim's lines");
        typeSlowly("Gdd");
        expectText("alpha\nbeta1\r2x\n");
    }

    /**
     * {@code o} on the last line of a file without a final newline shows one new line, not two, and
     * the file then ends with exactly one line break (see {@code LineTextUtil}). That empty last line
     * stays a line after Esc: {@code Go} goes to it and adds a second one, as in Vim, and Neovim has
     * both.
     */
    @Test
    void anEmptyLastLineWithoutAFinalNewlineStaysALine() throws Exception {
        document.set("alpha\nbeta");
        settle();
        typeSlowly("Go");
        expectText("alpha\nbeta\n"); // one new line, not two (LineTextUtil)
        escape(widget);
        settle();
        expectText("alpha\nbeta\n"); // and the file ends with exactly one line break
        typeSlowly("Go");
        escape(widget);
        settle();
        expectText("alpha\nbeta\n\n");
        assertEquals(List.of("alpha", "beta", "", ""), session.getBufferLines());
    }

    /**
     * {@code Ctrl+End} ({@code Cmd+End} on macOS), Eclipse's own key, puts the caret on the empty
     * line Eclipse shows after the final newline, which Neovim does not have: Neovim's cursor goes
     * to the end of the last line ({@code DocumentPositions.offsetToCursor}), and the caret follows
     * it there. Neovim's cursor stayed on line 1 before, so the next {@code x} deleted a character
     * there.
     */
    @Test
    void ctrlEndPutsTheCursorOnTheLastLineNeovimHas() {
        Event end = new Event();
        end.keyCode = SWT.END;
        end.stateMask = SWT.MOD1; // Ctrl+End, Cmd+End on macOS: StyledText's end of the text
        end.doit = true;
        widget.notifyListeners(SWT.KeyDown, end);
        waitUntil("Neovim's cursor on line 3", TIMEOUT_MS, () -> cursorLine() == 3);
        waitUntil("the caret on line 3", TIMEOUT_MS, () -> widget.getLineAtOffset(widget.getCaretOffset()) == 2);
        type(widget, "x");
        expectText("alpha\nbeta\ngamm\n");
    }

    /**
     * {@code Down} from the last line in insert mode puts the caret on the empty line Eclipse shows
     * after the final newline, and Eclipse types there. Neovim has no such line, so at Esc the
     * typed text is re-typed as a new line after the end of the last line it has
     * ({@code InsertReplay.Plan.typedOnANewLineAfter}): Neovim gets the same lines, and its cursor
     * ends on the {@code z}, where Vim leaves it. The re-typing failed before, and the cursor stayed on
     * {@code gamma}.
     */
    @Test
    void textTypedOnTheEmptyLastLineBecomesALineOfNeovims() throws Exception {
        typeSlowly("GA");
        waitUntil("insert mode", TIMEOUT_MS, () -> "i".equals(session.getMode()));
        Event down = new Event();
        down.keyCode = SWT.ARROW_DOWN;
        down.doit = true;
        widget.notifyListeners(SWT.KeyDown, down);
        typeSlowly("z");
        escape(widget);
        settle();
        expectText("alpha\nbeta\ngamma\nz");
        assertEquals(List.of("alpha", "beta", "gamma", "z"), session.getBufferLines());
        waitUntil("Neovim's cursor on the z", TIMEOUT_MS, () -> cursorLine() == 4);
    }

    /**
     * Esc with the caret on the empty line after the final newline, after typing on line 1
     * ({@code Ctrl+End}, {@code Cmd+End} on macOS, in insert mode is Eclipse's): the cursor after
     * Esc was counted in the document's text as line 4, which Neovim refused, and the rest of Esc's
     * work was broken off.
     * It ends at the end of the last line now ({@code InsertTracker}), and the insert ends cleanly.
     */
    @Test
    void escWithTheCaretOnTheEmptyLastLineEndsOnTheLastLine() throws Exception {
        typeSlowly("ix");
        Event end = new Event();
        end.keyCode = SWT.END;
        end.stateMask = SWT.MOD1; // Ctrl+End, Cmd+End on macOS: StyledText's end of the text
        end.doit = true;
        widget.notifyListeners(SWT.KeyDown, end);
        escape(widget);
        settle();
        expectText("xalpha\nbeta\ngamma\n");
        assertEquals(List.of("xalpha", "beta", "gamma"), session.getBufferLines());
        waitUntil("normal mode", TIMEOUT_MS, () -> "n".equals(session.getMode()));
        waitUntil("Neovim's cursor on line 3", TIMEOUT_MS, () -> cursorLine() == 3);
    }

    /**
     * Neovim's {@code 'modified'} follows the editor's dirty flag: a change in Eclipse sets it, a
     * save in Eclipse clears it, so {@code :update} writes what Eclipse would save.
     */
    @Test
    void neovimsModifiedFollowsTheEditorsDirtyFlag() throws Exception {
        document.replace(0, 0, "1");
        settle();
        waitUntil("'modified' set", TIMEOUT_MS,
                () -> Boolean.TRUE.equals(io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, "return vim.bo.modified")));
        editor.doSave(null);
        waitUntil("'modified' cleared", TIMEOUT_MS,
                () -> Boolean.FALSE.equals(io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, "return vim.bo.modified")));
    }

    /**
     * Eclipse's Undo key, so that Eclipse's key binding runs Undo: Ctrl+Z, or Cmd+Z on macOS. Undo is
     * bound to M1+Z, and M1 is Command on a Mac (there, Ctrl+Z runs nothing in Eclipse).
     *
     * <p>{@code UiTestSupport.m1Key} sends it to the widget, not as real key events through the
     * operating system ({@code Display.post}): on macOS those need the Accessibility permission, and
     * without it they are dropped.
     */
    private void postCtrlZ() {
        UiTestSupport.m1Key(widget, 'z'); // Undo runs before this returns; the callers then settle()
    }

    /**
     * Ctrl+Z after a Neovim edit makes the editor clean again every time, not only the first time:
     * each Neovim change starts its own step in Eclipse's undo history ({@code sync/UndoSteps}).
     * Real key events, so that Ctrl+Z goes through Eclipse's key bindings as when typed.
     */
    @Test
    void ctrlZBackToTheSavedTextMakesTheEditorCleanEveryTime() throws Exception {
        for (int round = 0; round < 3; round++) {
            editor.doSave(null);
            settle();
            typeSlowly("2Gyyp");
            settle();
            assertTrue(editor.isDirty(), "round " + round + ": yyp changed the file");
            postCtrlZ();
            settle();
            expectText("alpha\nbeta\ngamma\n");
            int r = round;
            waitUntil("round " + r + ": clean after Ctrl+Z", TIMEOUT_MS, () -> !editor.isDirty());
        }
    }

    /** {@code J} reaches Eclipse as two changes; one Ctrl+Z undoes both, back to the saved, clean text. */
    @Test
    void oneCtrlZUndoesAWholeJ() throws Exception {
        editor.doSave(null);
        settle();
        typeSlowly("ggJ");
        expectText("alpha beta\ngamma\n");
        postCtrlZ();
        settle();
        expectText("alpha\nbeta\ngamma\n");
        waitUntil("clean after one Ctrl+Z", TIMEOUT_MS, () -> !editor.isDirty());
    }

    /**
     * Neovim works in the editor's project ({@code :lcd}) and leaves it before Eclipse closes (or
     * deletes) the project: Windows refuses to delete a folder Neovim's process works in
     * ({@code ProjectFolderExit}). The teardown's delete checks the delete on Windows.
     */
    @Test
    void neovimLeavesTheProjectFolderBeforeEclipseClosesTheProject() throws Exception {
        java.nio.file.Path folder = project.getLocation().toPath().toRealPath();
        waitUntil("Neovim works in the project", TIMEOUT_MS, () -> folder.toString().equals(workingFolder()));
        project.close(null);
        assertEquals(folder.getParent().toString(), workingFolder());
    }

    /**
     * Eclipse announces a project's rename as a delete, so Neovim leaves its folder first; once the
     * project has its new folder, Neovim works in that one ({@code ProjectFolderExit}). It stayed in
     * the folder above, and {@code :w copy.txt} wrote there, outside every project.
     */
    @Test
    void neovimWorksInTheNewFolderAfterAProjectIsRenamed() throws Exception {
        java.nio.file.Path above = project.getLocation().toPath().toRealPath().getParent();
        waitUntil("Neovim works in the project", TIMEOUT_MS,
                () -> above.resolve(project.getName()).toString().equals(workingFolder()));
        org.eclipse.core.resources.IProject renamed = project.getWorkspace().getRoot().getProject("e2e-renamed");
        project.move(renamed.getFullPath(), true, null);
        project = renamed; // the teardown deletes it
        waitUntil("Neovim works in the renamed project", TIMEOUT_MS,
                () -> above.resolve("e2e-renamed").toString().equals(workingFolder()),
                () -> "; it works in " + workingFolder());
    }

    /** Neovim's process folder, real path (macOS: /var is /private/var). */
    private String workingFolder() {
        try {
            return java.nio.file.Path.of(String.valueOf(
                    io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.lua(session, "return vim.uv.cwd()")))
                    .toRealPath().toString();
        } catch (java.io.IOException e) {
            return e.toString();
        }
    }

    /** As {@link #fRAndTTakeColonAndSlashAsTheirArgument}, typed at full speed: Neovim reads every key. */
    @Test
    void fRAndTTypedFastTakeColonAndSlashAsTheirArgument() throws Exception {
        document.set("key: a/b/c\n");
        settle();
        type(widget, "0f:r/t/");
        settle();
        assertEquals("", commandLine(), "no command line");
        type(widget, 'x');
        expectText("key/ /b/c\n");
    }


    /** {@code f:} finds the colon (it does not open a command line), {@code r/} replaces it, {@code t/} stops before the next slash. */
    @Test
    void fRAndTTakeColonAndSlashAsTheirArgument() throws Exception {
        document.set("key: a/b/c\n");
        settle();
        typeSlowly("0f:r/t/");
        assertEquals("", commandLine(), "no command line");
        type(widget, 'x');
        expectText("key/ /b/c\n");
    }

    /**
     * The {@code q} that stops a recording takes no register, so the {@code :} right after it opens
     * Neovim's command line, and the recorded macro then plays back.
     *
     * <p>The keys are typed faster than Neovim reports its state: {@code jq} may arrive while the
     * session still says "not recording". That no longer matters: every key outside insert mode goes
     * to Neovim, which knows the {@code q} stops the recording and that the {@code :} after it opens
     * a command line. Before 0.1.7 {@code KeyRouter} guessed
     * both from the keys it routed, and this test caught the guess going wrong.
     */
    @Test
    void afterRecordingAMacroColonOpensTheLineAndTheMacroPlaysBack() {
        type(widget, "ggqaA;");
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> "n".equals(session.getMode()));
        type(widget, "jq");
        settle();
        waitUntil("the recording to stop", TIMEOUT_MS, () -> !session.isRecording());

        type(widget, ':');
        expectCommandLine(":");
        escape(widget);
        expectCommandLine("");

        type(widget, "@a");
        expectText("alpha;\nbeta;\ngamma\n");
    }

    /**
     * Dragging is Neovim's own mouse ({@link NeovimMouse}): it selects in visual mode, from the
     * character pressed to the character released, and {@code x} deletes the selection.
     */
    @Test
    void xAfterDraggingOverWordsDeletesTheSelection() throws Exception {
        document.set("one two three\n");
        settle();
        drag(4, 8); // from the t of "two" to the t of "three": "two t"
        waitUntil("Neovim's visual selection", TIMEOUT_MS, () -> new Point(4, 9).equals(widget.getSelection()),
                () -> "; selection " + widget.getSelection() + ", mode " + session.getMode());
        type(widget, 'x');
        expectText("one hree\n");
    }

    /**
     * Presses the left button on {@code from}, moves to {@code to} in two steps, releases it. Two,
     * as a real drag sends many: on each move StyledText moves the caret (the plug-in sends it to
     * Neovim then) before it extends the selection, so only from the second move on does the caret
     * event see a selection, and send its start.
     */
    private void drag(int from, int to) {
        Point start = pointOf(from);
        Point end = pointOf(to);
        widget.notifyListeners(SWT.MouseDown, mouse(start, 0));
        widget.notifyListeners(SWT.MouseMove, mouse(pointOf(to - 1), SWT.BUTTON1));
        widget.notifyListeners(SWT.MouseMove, mouse(end, SWT.BUTTON1));
        widget.notifyListeners(SWT.MouseUp, mouse(end, SWT.BUTTON1));
    }

    /** Inside the left half of the character at {@code offset}, so the caret goes before it. */
    private Point pointOf(int offset) {
        Point location = widget.getLocationAtOffset(offset);
        return new Point(location.x + 1, location.y + widget.getLineHeight(offset) / 2);
    }

    private static Event mouse(Point at, int stateMask) {
        Event event = new Event();
        event.button = 1;
        event.count = 1;
        event.x = at.x;
        event.y = at.y;
        event.stateMask = stateMask;
        return event;
    }
}
