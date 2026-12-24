// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;

/**
 * Two editors on one file (Window › Editor › Clone) share one Neovim buffer ({@code core/EditorBuffers}),
 * and the buffer goes with the last of them; each has its own Neovim window (docs/design/WINDOWS.md).
 */
class TwoEditorsEndToEndTest extends EndToEndTestBase {

    /** Window › Editor › Clone on test.txt, attached. */
    private ITextEditor openSecondEditor() throws Exception {
        page().getActivePart().getSite().getService(IHandlerService.class)
                .executeCommand("org.eclipse.ui.window.newEditor", null);
        IEditorPart second = page().getActiveEditor();
        assertNotSame(editor, second, "a second editor");
        waitForAttach((ITextEditor) second, "the second editor on test.txt");
        return (ITextEditor) second;
    }

    /** How many of Neovim's buffers are test.txt's ({@code :ls!}: closed ones too). */
    private int testTxtBuffers() {
        Object count = SessionProbe.lua(session, "return #vim.tbl_filter(function(b) "
                + "return vim.api.nvim_buf_get_name(b):match('test%.txt$') ~= nil end, vim.api.nvim_list_bufs())");
        return ((Number) count).intValue();
    }

    /** test.txt's buffer number, and whether it is loaded: {@code "3 loaded"}, {@code "3 unloaded"}. */
    private String testTxtBuffer() {
        return String.valueOf(SessionProbe.lua(session, "for _, b in ipairs(vim.api.nvim_list_bufs()) do "
                + "if vim.api.nvim_buf_get_name(b):match('test%.txt$') then "
                + "return b .. (vim.api.nvim_buf_is_loaded(b) and ' loaded' or ' unloaded') end end return 'none'"));
    }

    private int currentWindow() {
        return ((Number) SessionProbe.lua(session, "return vim.api.nvim_get_current_win()")).intValue();
    }

    /**
     * Each editor has a Neovim window of its own: a window-local option set in one ({@code :setlocal
     * list}) is not set in the other, and is still set when the editor comes back.
     */
    @Test
    void eachEditorOnOneFileHasItsOwnNeovimWindow() throws Exception {
        ITextEditor second = openSecondEditor();
        settle();
        int secondWindow = currentWindow();
        SessionProbe.lua(session, "vim.wo.list = true");

        page().activate(editor);
        waitForAttach(editor, "the first editor");
        settle();
        assertNotEquals(secondWindow, currentWindow(), "another window");
        assertEquals(false, SessionProbe.lua(session, "return vim.wo.list"));

        page().activate(second);
        waitForAttach(second, "the second editor");
        settle();
        assertEquals(secondWindow, currentWindow());
        assertEquals(true, SessionProbe.lua(session, "return vim.wo.list"), "kept in its window");
        page().closeEditor(second, false);
    }

    /**
     * Esc and {@code x} in the first editor, then the second one, scrolled far away, before Neovim gets to
     * the keys. The {@code x} is for the first editor's line: the second one's view used to drag Neovim's
     * cursor to the line it showed, and the {@code x} went there.
     */
    @Test
    void escAndAKeyThenTheOtherEditorScrolledAwayChangeTheLineTypedOn() throws Exception {
        StringBuilder lines = new StringBuilder();
        for (int i = 1; i <= 300; i++) {
            lines.append("line ").append(i).append('\n');
        }
        document.set(lines.toString());
        ITextEditor second = openSecondEditor();
        widgetOf(second).setTopIndex(200);
        settle();
        page().activate(editor);
        waitForAttach(editor, "the first editor");
        type(widget, "50GA");
        waitUntil("Eclipse types", TIMEOUT_MS, session::isEclipseTypingReady);
        type(widget, " NEW");
        CountDownLatch busy = keepNeovimBusy();
        try {
            type(widget, "\u001b");
            type(widget, "x");
            activateWhileNeovimIsBusy(second);
        } finally {
            busy.countDown();
        }
        settle();
        assertEquals(lines.toString().replace("line 50\n", "line 50 NE\n"), document.get());
        page().closeEditor(second, false);
    }

    /**
     * {@code :q} in one of two editors on a modified file closes it without Eclipse's question about
     * saving, as Vim closes one of two windows on a buffer: the change stays, in the other editor.
     */
    @Test
    void quitInOneOfTwoEditorsOnAChangedFileClosesItWithoutAsking() throws Exception {
        ITextEditor second = openSecondEditor();
        type(widgetOf(second), "ggdd");
        expectText(second, "beta\ngamma\n");
        // A question would wait for an answer: closed (as Cancel), the editor stays and the wait fails.
        List<String> dialogs = closeModalDialogsWhile(widgetOf(second));
        session.commandAsync("q");
        waitUntil("the second editor to close", TIMEOUT_MS, () -> page().getEditorReferences().length == 1,
                () -> "; dialogs: " + dialogs);
        assertEquals(List.of(), dialogs, "no question about saving");
        waitForAttach(editor, "the first editor");
        expectText("beta\ngamma\n");
        assertTrue(editor.isDirty(), "the change is still there, unsaved");
    }

    /**
     * A quit that Neovim runs itself ({@code <Cmd>}) and refuses closes no editor, and Eclipse asks
     * nothing about the changes. Then, with the file saved, the control: one that Neovim carries out
     * closes the editor whose window it was, not the first opened on the file.
     */
    @Test
    void aQuitNeovimRefusesClosesNoEditorAndOneItRunsDoes() throws Exception {
        ITextEditor second = openSecondEditor();
        type(widgetOf(second), "ggdd");
        expectText(second, "beta\ngamma\n");
        settle();
        List<String> dialogs = closeModalDialogsWhile(widgetOf(second));
        SessionProbe.lua(session, "vim.v.errmsg = ''"
                + " vim.keymap.set('n', '<F7>', '<Cmd>silent! qa<CR>') vim.keymap.set('n', '<F8>', '<Cmd>q<CR>')");
        try {
            session.inputAsync("<F7>");
            settle(); // Neovim has handled the key, and what it sent has reached the UI
            String error = String.valueOf(SessionProbe.lua(session, "return vim.v.errmsg"));
            assertTrue(error.contains("E37") || error.contains("E162"), "Neovim refused: " + error);
            settle();
            assertEquals(2, page().getEditorReferences().length, "both editors stay");
            assertEquals(List.of(), dialogs, "and nothing is asked");
            expectText(second, "beta\ngamma\n");

            second.doSave(new NullProgressMonitor()); // no changes, so no question
            settle();
            session.inputAsync("<F8>");
            waitUntil("an editor to close", TIMEOUT_MS, () -> page().getEditorReferences().length == 1,
                    () -> "; dialogs: " + dialogs);
            assertEquals(List.of(), dialogs, "no question");
            assertSame(editor, page().getEditorReferences()[0].getEditor(false), "the second closed, whose window quit");
            waitForAttach(editor, "the first editor");
            expectText("beta\ngamma\n");
        } finally {
            page().closeEditor(second, false); // ends the watch for dialogs too, if the test failed
            SessionProbe.lua(session, "pcall(vim.keymap.del, 'n', '<F7>') pcall(vim.keymap.del, 'n', '<F8>')");
        }
    }

    /**
     * The only editor on a changed file still asks before {@code :q} closes it, a multi-page editor
     * too (the POM editor's kind): its text page, where Neovim is, is not "another editor" on the
     * document. The question is closed here as Cancel, so the editor stays, with its change.
     */
    @Test
    void quitInTheOnlyEditorOfAChangedFileStillAsksAMultiPageEditorToo() throws Exception {
        IFile file = createFile("pom.mpage", "<project/>\n");
        IEditorPart multiPage = IDE.openEditor(page(), file, true);
        assertTrue(multiPage instanceof TestMultiPageEditor, "opened in " + multiPage);
        ITextEditor sourcePage = EditorAttachManager.textEditorOf(multiPage);
        waitForAttach(sourcePage, "the Source page");
        try {
            type(widgetOf(sourcePage), 'x');
            expectText(sourcePage, "project/>\n");
            List<String> dialogs = closeModalDialogsWhile(widgetOf(sourcePage));
            session.commandAsync("q");
            waitUntil("Eclipse's question about saving", TIMEOUT_MS, () -> !dialogs.isEmpty());
            settle();
            assertTrue(multiPage.getSite().getPage() != null && page().findEditor(multiPage.getEditorInput()) == multiPage,
                    "still open after Cancel");
            assertTrue(multiPage.isDirty(), "with its change");
        } finally {
            page().closeEditor(multiPage, false);
        }
    }

    /**
     * A multi-page editor asks before {@code :q} closes it with changes even while a Text Editor
     * shows its text page's document: it may hold other documents, whose changes nothing else
     * keeps (the plug-in manifest editor's plugin.xml page, say).
     */
    @Test
    void quitInAMultiPageEditorAsksEvenWhenAnotherEditorShowsItsDocument() throws Exception {
        IFile file = createFile("pom.mpage", "<project/>\n");
        IEditorPart multiPage = IDE.openEditor(page(), file, true);
        assertTrue(multiPage instanceof TestMultiPageEditor, "opened in " + multiPage);
        ITextEditor plain = (ITextEditor) page().openEditor(multiPage.getEditorInput(), TEXT_EDITOR, true,
                IWorkbenchPage.MATCH_INPUT | IWorkbenchPage.MATCH_ID);
        try {
            assertNotSame(multiPage, plain, "a second editor on the file");
            waitForAttach(plain, "the Text Editor");
            page().activate(multiPage);
            ITextEditor sourcePage = EditorAttachManager.textEditorOf(multiPage);
            waitForAttach(sourcePage, "the Source page");
            type(widgetOf(sourcePage), 'x');
            expectText(sourcePage, "project/>\n");
            List<String> dialogs = closeModalDialogsWhile(widgetOf(sourcePage));
            session.commandAsync("q");
            waitUntil("Eclipse's question about saving", TIMEOUT_MS, () -> !dialogs.isEmpty());
            settle();
            assertTrue(List.of(page().getEditorReferences()).stream().anyMatch(r -> r.getEditor(false) == multiPage),
                    "still open after Cancel");
        } finally {
            page().closeEditor(plain, false);
            page().closeEditor(multiPage, false);
        }
    }

    /**
     * Closing both editors unloads the buffer, as Vim's {@code :bd} (gone from {@code :ls}, kept in
     * {@code :ls!}); reopening gives the same buffer number back (docs/design/BUFFER_NUMBERS.md), and
     * {@code u} undoes nothing: the history starts fresh with the saved file, as in Vim.
     *
     * <p>The reopened file also has its caret where it was left, as Vim's {@code :e} of a buffer
     * {@code :bd} kept puts the cursor on {@code '"} (docs/design/BUFFER_NUMBERS.md, 2.2), and keeps
     * its marks: {@code 'a} still goes to line 1.
     */
    @Test
    void closingTheLastEditorUnloadsTheBufferAndReopeningKeepsItsNumberWithAFreshHistory() throws Exception {
        type(widget, "ggdd");
        expectText("beta\ngamma\n");
        editor.doSave(null);
        type(widget, "ggmaG"); // 'a on line 1, the caret left on line 2
        settle();
        ITextEditor second = openSecondEditor();
        ITextEditor other = openOtherFile(); // stays open, so a buffer and an attached editor remain
        assertEquals(1, testTxtBuffers());
        String number = testTxtBuffer().split(" ")[0];

        page().closeEditor(second, false);
        page().closeEditor(editor, false);
        editor = null;
        settle();
        waitUntil("test.txt's buffer to be unloaded", TIMEOUT_MS, () -> testTxtBuffer().equals(number + " unloaded"),
                () -> "; it is " + testTxtBuffer());

        IFile file = project.getFile("test.txt");
        editor = (ITextEditor) IDE.openEditor(page(), file, TEXT_EDITOR, true);
        widget = widgetOf(editor);
        document = documentOf(editor);
        waitForAttach(editor, "the reopened test.txt");
        assertEquals(number + " loaded", testTxtBuffer(), "the same buffer, not a new number");
        assertEquals(1, testTxtBuffers());
        waitUntil("the caret on line 2, where it was left", TIMEOUT_MS,
                () -> widget.getLineAtOffset(widget.getCaretOffset()) == 1,
                () -> "; it is on line " + (widget.getLineAtOffset(widget.getCaretOffset()) + 1));
        assertEquals(2, cursorLine(), "Neovim's cursor too");
        settle(); // the attach's last steps, after the caret moved
        type(widget, "'a");
        waitUntil("'a to go to line 1, the line it kept", TIMEOUT_MS, () -> cursorLine() == 1,
                () -> "; Neovim is on line " + cursorLine());
        type(widget, 'u');
        settle();
        expectText("beta\ngamma\n");
        page().closeEditor(other, false);
    }
}
