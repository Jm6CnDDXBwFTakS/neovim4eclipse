// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Future;
import java.util.logging.Level;

import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DocumentPush;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay;

/**
 * A Neovim plug-in takes its time. When that is as a file is opened, the keys typed in the new editor
 * must not change the previous file, whose window Neovim still is in. When Eclipse changes the text
 * meanwhile, both texts must be the same afterward.
 *
 * <p>The two kinds of slow are told apart after {@link #CHECK_MS} here, not after the plug-in's five
 * seconds, so that the tests are short; {@code RpcTest} and {@code DocumentBuffersTest} test the
 * decision itself.
 */
class SlowPluginEndToEndTest extends EndToEndTestBase {

    private static final long CHECK_MS = 100;

    private long usual;

    @BeforeEach
    void checkSoon() {
        usual = SessionProbe.checkBusyAfter(session, CHECK_MS);
        SessionProbe.lua(session, "vim.g.answered = nil vim.g.over = nil return 0");
    }

    @AfterEach
    void checkAsUsual() {
        SessionProbe.lua(session, "vim.g.answered = true return 0"); // a handler a failed test left waiting
        SessionProbe.checkBusyAfter(session, usual);
    }

    /** Opens other.txt with {@code handler} running once on {@code TabNew}, as its window opens. */
    private ITextEditor openOtherWith(String handler) throws Exception {
        return openOtherWith("TabNew", handler);
    }

    private ITextEditor openOtherWith(String event, String handler) throws Exception {
        var file = createFile("other.txt", "one\ntwo\n");
        SessionProbe.lua(session, "vim.api.nvim_create_autocmd('" + event + "', { once = true, callback = function() "
                + handler + " end }) return 0");
        ITextEditor other = (ITextEditor) IDE.openEditor(page(), file, TEXT_EDITOR, true);
        activateWhileNeovimIsBusy(other); // it is active: waits until its keys go to Neovim
        return other;
    }

    /** The handler works, and Neovim answers nothing meanwhile: the keys wait for the new window. */
    @Test
    void keysTypedWhileAPluginWorksGoIntoTheNewFile() throws Exception {
        ITextEditor other = openOtherWith("vim.uv.sleep(" + 10 * CHECK_MS + ")");
        type(widgetOf(other), "x");
        expectText(other, "ne\ntwo\n");
        expectText("alpha\nbeta\ngamma\n");
        expectNoTabPageLeft();
        page().closeEditor(other, false);
    }

    /**
     * The handler waits in Neovim's own loop, as for an answer from another program: the show gives up,
     * and is done again when the handler is over, without the user having to leave the editor.
     */
    @Test
    void theNewFileIsShownOnceAPluginsWaitIsOver() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            ITextEditor other = openOtherHeldUp(log);
            endTheWait();
            waitUntil("Neovim to be in other.txt", TIMEOUT_MS, () -> "other.txt".equals(
                    SessionProbe.lua(session, "return vim.fn.fnamemodify(vim.api.nvim_buf_get_name(0), ':t')")));
            settle();
            type(widgetOf(other), "x");
            expectText(other, "ne\ntwo\n");
            expectText("alpha\nbeta\ngamma\n");
            expectNoTabPageLeft();
            page().closeEditor(other, false);
        }
    }

    /** Opens other.txt whose {@code TabNew} handler waits, and waits until its show has given up. */
    private ITextEditor openOtherHeldUp(ExpectedLog log) throws Exception {
        ITextEditor other = openOtherWith("vim.wait(60000, function() return vim.g.answered end, 5) vim.g.over = true");
        waitUntil("the show to give up", TIMEOUT_MS, () -> log.records().stream()
                .anyMatch(r -> r.getLevel() == Level.WARNING && r.getMessage().startsWith("A Neovim plug-in waits")));
        return other;
    }

    private void endTheWait() {
        SessionProbe.lua(session, "vim.g.answered = true return 0");
        waitUntil("the handler to be over", TIMEOUT_MS,
                () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.g.over == true")));
        settle();
        waitForQueuedWork();
    }

    /**
     * The user goes on in another editor while the handler waits. As it ends, Neovim itself goes back
     * to the window it was in before the first (nvim_open_tabpage's way): not where the user is.
     */
    @Test
    void theEditorTheUserWentToKeepsNeovimWhenAPluginsWaitIsOver() throws Exception {
        ITextEditor third = openFile("third.txt", "uno\ndos\n");
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            ITextEditor other = openOtherHeldUp(log);
            activateWhileNeovimIsBusy(third);
            waitForQueuedWork(); // its show, done inside the handler's wait
            endTheWait();
            type(widgetOf(third), "x");
            expectText(third, "no\ndos\n");
            expectText("alpha\nbeta\ngamma\n");
            page().closeEditor(other, false);
            page().closeEditor(third, false);
            settle();
            assertEquals(2L, tabPages(), "tab pages: Neovim's home window and test.txt's");
        }
    }

    /** The user turned Neovim mode off meanwhile, to type: it stays off. */
    @Test
    void neovimModeStaysOffWhenAPluginsWaitIsOver() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            ITextEditor other = openOtherHeldUp(log);
            NeovimEditorController held = EditorAttachManager.getInstance().activeControllerForTests();
            held.setNeovimModeActive(false);
            endTheWait();
            NeovimEditorController again = EditorAttachManager.getInstance().activeControllerForTests();
            assertNotSame(held, again, "attached anew");
            assertFalse(again.isNeovimModeActive());
            page().closeEditor(other, false);
        }
    }

    /** What the first attach sends besides the text is sent too: here the wrap. */
    @Test
    void anEditorShownAgainHasItsWrapAndLines() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            ITextEditor other = openOtherHeldUp(log);
            endTheWait();
            waitUntil("other.txt's lines and wrap in Neovim", TIMEOUT_MS, () -> SessionProbe.lua(session,
                    "return vim.fn.getline(1) .. ' ' .. tostring(vim.wo.wrap)")
                    .equals("one " + widgetOf(other).getWordWrap()));
            page().closeEditor(other, false);
        }
    }

    /**
     * Typed in one go: the show of other.txt is given up, so Neovim, still in test.txt, drops what was
     * meant for the new file instead of typing it into the old one.
     */
    @Test
    void keysTypedAheadOfAFileHeldUpAreNotTypedIntoTheOldOne() throws Exception {
        createFile("other.txt", "one\ntwo\n");
        SessionProbe.lua(session, "vim.api.nvim_create_autocmd('TabNew', { once = true, callback = function() "
                + "vim.wait(60000, function() return vim.g.answered end, 5) vim.g.over = true end }) return 0");
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            type(widget, ":e other.txt\rihello");
            waitUntil("the show to give up", TIMEOUT_MS, () -> log.records().stream()
                    .anyMatch(r -> r.getLevel() == Level.WARNING && r.getMessage().startsWith("A Neovim plug-in waits")));
            endTheWait();
            ITextEditor other = (ITextEditor) page().getActiveEditor();
            waitForAttach(other, "other.txt");
            expectText("alpha\nbeta\ngamma\n");
            page().closeEditor(other, false);
        }
    }

    /**
     * The user goes to a page (here the messages) while the handler waits, and is still in it when that
     * ends: the page keeps Neovim, and the file works once the user comes back to it.
     */
    @Test
    void aPageTheUserWentToKeepsNeovimWhenAPluginsWaitIsOver() throws Exception {
        SessionProbe.lua(session, "vim.cmd.echomsg(\"'a message'\") return 0"); // none, no page
        runCommandLine(widget, "messages");
        waitUntil("the messages page", TIMEOUT_MS, () -> page().getActiveEditor() instanceof NeovimPageEditor);
        NeovimPageEditor messages = (NeovimPageEditor) page().getActiveEditor();
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) {
            ITextEditor other = openOtherHeldUp(log);
            page().activate(messages);
            waitUntil("the page to have the focus", TIMEOUT_MS, () -> session.pageHasFocus());
            endTheWait();
            waitUntil("Neovim to be in the page", TIMEOUT_MS, () -> SessionProbe.lua(session,
                    "return vim.api.nvim_get_current_win()").equals((long) session.focusedPage()));
            page().activate(other);
            waitForAttach(other, "other.txt");
            type(widgetOf(other), "x");
            expectText(other, "ne\ntwo\n");
            expectText("alpha\nbeta\ngamma\n");
            page().closeEditor(other, false);
            page().closeEditor(messages, false);
        }
    }

    /** A handler that never ends: Ctrl-C ends it, though the keys before it wait behind the show. */
    @Test
    void ctrlCInterruptsAPluginThatNeverEnds() throws Exception {
        expectCtrlCToInterrupt("TabNew");
    }

    /** The same while Neovim makes the file's buffer, before there is a window. */
    @Test
    void ctrlCInterruptsAPluginAsTheBufferIsMade() throws Exception {
        expectCtrlCToInterrupt("BufNew");
    }

    /** The same while Neovim enters the window. */
    @Test
    void ctrlCInterruptsAPluginAsTheWindowIsEntered() throws Exception {
        expectCtrlCToInterrupt("BufEnter");
    }

    /**
     * The command adds two lines on top as it ends, and Eclipse edits a line below meanwhile (a refactoring,
     * a paste). Eclipse's edit is sent after Neovim's change has come: sent before, it would take the
     * two lines out of Neovim, and {@code dd} on one side would delete another line than on the other.
     */
    @Test
    void aLongCommandAndAnEditInEclipseMeanwhileAreBothKept(@TempDir Path dir) throws Exception {
        Path over = dir.resolve("over");
        SessionProbe.lua(session, "vim.api.nvim_create_user_command('Slow', function() while not vim.uv.fs_stat([["
                + over + "]]) do vim.uv.sleep(5) end vim.api.nvim_buf_set_lines(0, 0, 0, false, { 'one', 'two' }) end, {})"
                + " return 0");
        try {
            type(widget, ":Slow\r");
            IDocument document = documentOf(editor);
            document.replace(document.getLength(), 0, "delta\n");
            waitUntil("the wait for a busy Neovim", TIMEOUT_MS, () -> SessionProbe.waitsForBusyNeovim(session));
            type(widget, "4Gdd");
        } finally {
            Files.createFile(over);
        }
        expectText("one\ntwo\nalpha\ngamma\ndelta\n");
        settle();
        assertEquals("one two alpha gamma delta",
                SessionProbe.lua(session, "return table.concat(vim.api.nvim_buf_get_lines(0, 0, -1, false), ' ')"));
    }

    /** A command that never ends, and a Ctrl-C pressed right after it, before anything knows that Neovim is busy. */
    @Test
    void ctrlCInterruptsACommandThatNeverEnds() throws Exception {
        type(widget, ":while 1 | endwhile\r");
        session.inputAsync("<C-c>");
        type(widget, "x");
        expectText("lpha\nbeta\ngamma\n");
        // The key that went past the queue is no key that waits: an insert Neovim types goes back to Eclipse.
        type(widget, "i");
        waitUntil("the insert", TIMEOUT_MS, () -> session.isTypingMode() && session.isEclipseTypingReady());
        session.syncInsertThenInputAsync(null, "<C-w>");
        waitUntil("Eclipse typing again", TIMEOUT_MS,
                () -> session.isEclipseTypingReady() && !session.isNeovimDrivenInsert());
        type(widget, "\u001b");
        settle();
    }

    /**
     * Ctrl-C ends an insert Eclipse types while a plug-in never ends: the typed text goes to Neovim before the
     * key and waits for it, so the key has to end the plug-in first, and then the insert.
     */
    @Test
    void ctrlCInterruptsAPluginThatNeverEndsInAnInsert() throws Exception {
        type(widget, "i");
        // Letters still on their way to Neovim are dropped by a Ctrl-C, as in a terminal: these are Eclipse's.
        waitUntil("Eclipse to type the insert", TIMEOUT_MS, () -> session.isTypingMode() && session.isEclipseTypingReady());
        type(widget, "new");
        SessionProbe.lua(session, "vim.schedule(function() vim.cmd('while 1 | endwhile') end) return 0");
        // As Ctrl+C sends it where the user gave it to Neovim.
        session.leaveInsertModeAsync(
                new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("new"), 1, 0), 1, 3), "<C-c>");
        type(widget, "."); // the typed text reached Neovim's insert: the dot repeats it
        waitUntil("the dot to be a command", TIMEOUT_MS, () -> documentOf(editor).get().startsWith("nenewwalpha\n"));
        settle();
        assertEquals("n", SessionProbe.lua(session, "return vim.api.nvim_get_mode().mode"));
        assertEquals("nenewwalpha", SessionProbe.lua(session, "return vim.fn.getline(1)"));
    }

    /** A Ctrl-C that ended an insert is over: it does not interrupt a long command typed after it. */
    @Test
    void ctrlCThatEndedAnInsertLeavesTheNextCommandAlone() throws Exception {
        type(widget, "i");
        waitUntil("Eclipse to type the insert", TIMEOUT_MS, () -> session.isTypingMode() && session.isEclipseTypingReady());
        session.leaveInsertModeAsync(null, "<C-c>");
        settle();
        long check = SessionProbe.checkBusyAfter(session, 50); // far less than the command takes
        try {
            type(widget, ":let t = reltime() | while reltimefloat(reltime(t)) < 1 | endwhile | call setline(1, 'done')\r");
            type(widget, "x");
            expectText("one\nbeta\ngamma\n");
        } finally {
            SessionProbe.checkBusyAfter(session, check);
        }
    }

    private void expectCtrlCToInterrupt(String event) throws Exception {
        ITextEditor other = openOtherWith(event, "vim.cmd('while 1 | endwhile')");
        waitUntil("the show to be held up", TIMEOUT_MS, () -> SessionProbe.waitsForBusyNeovim(session));
        type(widgetOf(other), "x");
        session.inputAsync("<C-c>"); // as Ctrl+C sends it where the user gave it to Neovim
        expectText(other, "ne\ntwo\n");
        expectText("alpha\nbeta\ngamma\n");
        expectNoTabPageLeft();
        page().closeEditor(other, false);
    }

    /** The display runs meanwhile: a show reads the document on the UI thread. */
    private void waitForQueuedWork() {
        Future<?> done = SessionProbe.queuedWorkDone(session);
        waitUntil("the queued work", TIMEOUT_MS, done::isDone);
    }

    private long tabPages() {
        return ((Number) SessionProbe.lua(session, "return #vim.api.nvim_list_tabpages()")).longValue();
    }

    private void expectNoTabPageLeft() {
        assertEquals(3L, tabPages(), "tab pages: Neovim's home window and the two editors'");
    }
}
