// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;

import org.eclipse.core.resources.IFile;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestLinks;

/**
 * A command acts on the file it was run in. Keys typed ahead, a mapping or a macro can move Neovim to
 * another open file and run a command there before Eclipse has followed: {@code :e other.txt}, then
 * {@code :q!}. Eclipse's focus is still in the first editor, whose unsaved changes a {@code :q!}
 * judged by the focus threw away. Each test sends the keys at once, so the command is there before
 * Eclipse has followed; the text check at the end of each compares Eclipse's and Neovim's text.
 */
class CommandBufferEndToEndTest extends EndToEndTestBase {

    private ITextEditor other;
    private StyledText otherWidget;

    /** test.txt, changed and with the focus; other.txt open behind it. */
    @BeforeEach
    void openOtherBehindAChangedTestTxt() throws Exception {
        other = (ITextEditor) IDE.openEditor(page(), file("other.txt", "one\ntwo\n"), TEXT_EDITOR, true);
        waitForAttach(other, "other.txt");
        otherWidget = widgetOf(other);
        page().activate(editor);
        waitForAttach(editor, "test.txt again");
        type(widget, 'x');
        expectText("lpha\nbeta\ngamma\n");
        settle();
    }

    /** Splits and clones too: one left on test.txt would ask about its changed file in the next test. */
    @AfterEach
    void closeEveryEditor() {
        page().closeAllEditors(false);
        editor = null;
    }

    private IFile file(String name, String text) throws Exception {
        IFile file = project.getFile(name);
        file.create(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), true, null);
        return file;
    }

    private static String onDisk(IFile file) throws Exception {
        try (var in = file.getContents(true)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void expectOtherClosedAndTestTxtKept() {
        waitUntil("other.txt's editor to close", TIMEOUT_MS, otherWidget::isDisposed,
                () -> "; test.txt's is " + (widget.isDisposed() ? "closed" : "open"));
        settle();
        assertFalse(widget.isDisposed(), "test.txt stays open");
        assertTrue(editor.isDirty(), "with its unsaved change");
        expectText("lpha\nbeta\ngamma\n");
        // Neovim is back with Eclipse: what is typed now is test.txt's.
        waitForAttach(editor, "test.txt after the close");
        type(widget, 'x');
        expectText("pha\nbeta\ngamma\n");
    }

    @Test
    void quitAfterAnEditOfAnotherOpenFileClosesThatFile() {
        session.inputAsync(":e other.txt<CR>:q!<CR>");
        expectOtherClosedAndTestTxtKept();
    }

    @Test
    void theSameFromAMapping() {
        SessionProbe.lua(session, "vim.keymap.set('n', '<F7>', ':e other.txt<CR>:q!<CR>')");
        session.inputAsync("<F7>");
        expectOtherClosedAndTestTxtKept();
    }

    @Test
    void theSameAfterB() {
        session.inputAsync(":b other.txt<CR>:bd!<CR>");
        expectOtherClosedAndTestTxtKept();
    }

    /** Eclipse busy meanwhile: what Neovim sent for both commands waits for the UI thread together. */
    @Test
    void theSameWithEclipseBusy() throws Exception {
        session.inputAsync(":e other.txt<CR>:q!<CR>");
        Object window = SessionProbe.lua(session, "return vim.api.nvim_get_current_win()"); // answered last
        assertTrue(window != null, "Neovim handled both");
        expectOtherClosedAndTestTxtKept();
    }

    @Test
    void writeQuitSavesAndClosesTheFileNeovimIsIn() throws Exception {
        session.inputAsync(":e other.txt<CR>dd:wq<CR>");
        expectOtherClosedAndTestTxtKept();
        assertEquals("two\n", onDisk(project.getFile("other.txt")), "other.txt is saved");
        assertEquals("alpha\nbeta\ngamma\n", onDisk(project.getFile("test.txt")), "test.txt is not");
    }

    /** {@code :e!} gives up the changes of the file Neovim is in, and no others. */
    @Test
    void revertIsOfTheFileNeovimIsIn() {
        session.inputAsync(":e other.txt<CR>:e!<CR>");
        waitForAttach(other, "other.txt");
        settle();
        assertTrue(editor.isDirty(), "test.txt keeps its unsaved change");
        assertEquals("lpha\nbeta\ngamma\n", document.get());
    }

    /** Without a move first, a command is the focused editor's, as ever. */
    @Test
    void aCommandInTheFocusedFileIsItsOwn() {
        session.inputAsync(":q!<CR>");
        waitUntil("test.txt's editor to close", TIMEOUT_MS, widget::isDisposed);
        assertFalse(otherWidget.isDisposed(), "other.txt stays open");
        editor = null; // closed already
    }

    /** Of two editors on the focused file, the focused one closes, not the first opened. */
    @Test
    void ofTwoEditorsOnTheFileTheFocusedOneCloses() throws Exception {
        runCommand("org.eclipse.ui.window.newEditor");
        ITextEditor second = (ITextEditor) page().getActiveEditor();
        waitForAttach(second, "the second editor on test.txt");
        settle();
        StyledText secondWidget = widgetOf(second);
        session.inputAsync(":q!<CR>");
        waitUntil("the second editor to close", TIMEOUT_MS, secondWidget::isDisposed);
        assertFalse(widget.isDisposed(), "the first stays");
        page().activate(editor);
        waitForAttach(editor, "the first editor");
    }

    /** A float on a buffer of no editor (a picker, a hover): the command is the focused editor's. */
    @Test
    void aCommandInABufferOfNoEditorIsTheFocusedEditors() {
        SessionProbe.lua(session, "vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), true,"
                + " { relative = 'editor', row = 1, col = 1, width = 20, height = 2 })");
        session.inputAsync(":wa<CR>");
        waitUntil("every editor saved", TIMEOUT_MS, () -> !editor.isDirty());
        session.inputAsync(":q<CR>"); // closes the float, in Neovim
        settle();
        assertFalse(widget.isDisposed());
    }

    /** The file's editor is a multi-page one: the whole editor closes, as for a {@code :q} typed in it. */
    @Test
    void aMultiPageEditorClosesWhole() throws Exception {
        IFile multi = file("behind.mpage", "<a/>\n");
        IEditorPart part = IDE.openEditor(page(), multi, true);
        assertTrue(part instanceof TestMultiPageEditor, "opened in " + part);
        ITextEditor source = EditorAttachManager.textEditorOf(part);
        waitForAttach(source, "the Source page");
        page().activate(editor);
        waitForAttach(editor, "test.txt again");
        session.inputAsync(":e behind.mpage<CR>:q!<CR>");
        IWorkbenchPage page = page();
        waitUntil("the multi-page editor to close", TIMEOUT_MS, () -> List.of(page.getEditorReferences()).stream()
                .noneMatch(r -> r.getEditor(false) == part));
        settle();
        assertFalse(widget.isDisposed(), "test.txt stays open");
        assertTrue(editor.isDirty());
        page.activate(editor);
        waitForAttach(editor, "test.txt after the close");
    }

    // ---- the file's editor is not open yet ----

    private IFile closedFile() throws Exception {
        IFile closed = file("closed.txt", "one\n");
        SessionProbe.lua(session, "vim.cmd.badd('closed.txt')");
        return closed;
    }

    /** {@code keys}, then "hello" put on line 1 and saved, all at once: they are the new editor's. */
    private void expectHelloIn(String name, String keys, String text) throws Exception {
        session.inputAsync(keys + "ihello<Esc>:w<CR>");
        waitUntil(name + " in front, saved", TIMEOUT_MS, () -> {
            IEditorPart front = page().getActiveEditor();
            return front != null && front.getTitle().equals(name) && !front.isDirty() && project.getFile(name).exists();
        });
        settle();
        project.getFile(name).refreshLocal(0, null);
        assertEquals(text, onDisk(project.getFile(name)));
        assertEquals("lpha\nbeta\ngamma\n", document.get(), "test.txt");
        assertTrue(editor.isDirty(), "test.txt is not saved");
        assertEquals("alpha\nbeta\ngamma\n", onDisk(project.getFile("test.txt")));
    }

    @Test
    void keysTypedAheadGoIntoTheNewFileOpened() throws Exception {
        expectHelloIn("new.txt", ":e new.txt<CR>", "hello");
    }

    @Test
    void keysTypedAheadGoIntoTheClosedFileOpened() throws Exception {
        closedFile();
        expectHelloIn("closed.txt", ":e closed.txt<CR>", "helloone\n");
    }

    @Test
    void keysTypedAheadGoIntoTheSplitOpened() throws Exception {
        closedFile();
        expectHelloIn("closed.txt", ":sp closed.txt<CR>", "helloone\n");
    }

    @Test
    void keysTypedAheadGoToTheLineOfAPlusCommand() throws Exception {
        closedFile();
        expectHelloIn("closed.txt", ":e +1 closed.txt<CR>", "helloone\n");
    }

    /** As Vim's: the mapping ends at its failed command, and nothing of it reaches the old file. */
    @Test
    void aMappingStopsAtAnEditEclipseRefuses() throws Exception {
        project.getFolder("dir").create(true, true, null);
        SessionProbe.lua(session, "vim.v.errmsg = '' vim.keymap.set('n', '<F7>', ':e dir<CR>ihello<Esc>')");
        session.inputAsync("<F7>");
        waitUntil("the refusal", TIMEOUT_MS,
                () -> String.valueOf(SessionProbe.lua(session, "return vim.v.errmsg")).contains("\"dir\" is a directory"));
        settle();
        expectText("lpha\nbeta\ngamma\n");
    }

    @Test
    void quitAfterAnEditOfANewFileClosesTheNewFile() throws Exception {
        session.inputAsync(":e new.txt<CR>:q!<CR>");
        waitUntil("new.txt opened and closed", TIMEOUT_MS,
                () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.fn.bufexists('new.txt') == 1"))
                        && page().getEditorReferences().length == 2);
        settle();
        assertFalse(widget.isDisposed(), "test.txt stays open");
        expectText("lpha\nbeta\ngamma\n");
        assertTrue(editor.isDirty());
    }

    /**
     * Neovim moves itself into a file no editor shows ({@code :b}, {@code gf}); a command that acts on
     * that file, typed ahead, finds no editor: it is refused, not carried out on the one in front.
     */
    @Test
    void aCommandInAFileWithNoEditorYetIsRefused() throws Exception {
        closedFile();
        for (String command : List.of(":q!<CR>", ":wq<CR>", ":e!<CR>", ":bd!<CR>", "ZQ", "ZZ")) {
            SessionProbe.lua(session, "vim.v.errmsg = ''");
            session.inputAsync(":b closed.txt<CR>" + command);
            waitUntil("closed.txt in front, or closed after " + command, TIMEOUT_MS, () -> {
                IEditorPart front = page().getActiveEditor();
                return front != null && front.getTitle().equals("closed.txt");
            });
            settle();
            assertFalse(widget.isDisposed(), "test.txt stays open after " + command);
            assertEquals("lpha\nbeta\ngamma\n", document.get(), command);
            assertTrue(editor.isDirty(), command + " neither saved nor reverted test.txt");
            page().closeEditor(page().getActiveEditor(), false);
            page().activate(editor);
            waitForAttach(editor, "test.txt again");
        }
    }

    /** In a float {@code :bd!} deletes the float's buffer; it closed the editor behind it, changes and all. */
    @Test
    void aCommandInAFloatsOwnBufferLeavesTheEditorBehindItAlone() throws Exception {
        for (String command : List.of("bd!", "wq", "x")) {
            SessionProbe.lua(session, "vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), true,"
                    + " { relative = 'editor', row = 1, col = 1, width = 20, height = 2 })");
            session.inputAsync(":" + command + "<CR>");
            settle();
            assertFalse(widget.isDisposed(), "test.txt stays open after " + command);
            assertTrue(editor.isDirty(), command + " did not save it");
            SessionProbe.lua(session, "vim.cmd('silent! fclose!')");
            settle();
        }
        expectText("lpha\nbeta\ngamma\n");
    }

    /** {@code ZQ} too is the file's Neovim is in. */
    @Test
    void zqAfterAnEditOfAnotherOpenFileClosesThatFile() {
        session.inputAsync(":e other.txt<CR>ZQ");
        expectOtherClosedAndTestTxtKept();
    }

    /**
     * A command that is no {@code :} line does not wait: Eclipse's own Toggle Split Editor would wait
     * for a script that waits for Eclipse, and hold every key until the request's limit.
     */
    @Test
    void toggleSplitEditorHoldsNoKeys() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(SessionProbe.inputThread(), Level.FINE)) {
            session.splitWindowAsync(false);
            waitUntil("the split", TIMEOUT_MS, () -> page().getEditorReferences().length == 3);
            settle();
            log.assertNotLoggedAtOrAbove(Level.FINE, "split failed");
        }
    }

    /** A {@code :e} from the command-line window: the file's text is in Neovim before anything is typed. */
    @Test
    void anEditFromTheCommandLineWindowLoadsTheFile() throws Exception {
        closedFile();
        session.inputAsync("q::e closed.txt<CR>");
        waitUntil("closed.txt in front", TIMEOUT_MS, () -> {
            IEditorPart front = page().getActiveEditor();
            return front != null && front.getTitle().equals("closed.txt");
        });
        waitForAttach((ITextEditor) page().getActiveEditor(), "closed.txt");
        settle();
        assertEquals(List.of("one"), SessionProbe.lua(session, "return vim.api.nvim_buf_get_lines(0, 0, -1, false)"));
    }

    /** A form page in front is not Neovim's: what was typed ahead is dropped, not typed into the old file. */
    @Test
    void keysTypedAheadOfAFormPageAreDropped() throws Exception {
        file("overview.mpage", "<a/>\n");
        IDE.openEditor(page(), project.getFile("overview.mpage"), true);
        page().activate(editor);
        waitForAttach(editor, "test.txt again");
        session.inputAsync(":tablast<CR>ihello<Esc>");
        waitUntil("the form page in front", TIMEOUT_MS, () -> page().getActiveEditor() instanceof TestMultiPageEditor);
        settle();
        assertEquals("lpha\nbeta\ngamma\n", document.get());
    }

    /**
     * The same in a file Neovim did not read (a link to nothing, a pipe), which no editor may ever show.
     * On Windows the link is a junction where the account may not make a symbolic link.
     */
    @Test
    void aCommandInAFileNeovimDidNotReadIsRefused() throws Exception {
        Path link = project.getLocation().toFile().toPath().resolve("dangling.txt");
        assumeTrue(TestLinks.link(link, link.resolveSibling("nowhere")), "a link can be made here");
        SessionProbe.lua(session, "vim.cmd.badd('dangling.txt')");
        for (String command : List.of(":q!<CR>", ":wq<CR>", ":e!<CR>", ":bd!<CR>", "ZQ", "ZZ")) {
            session.inputAsync(":b dangling.txt<CR>" + command);
            settle();
            assertFalse(widget.isDisposed(), "test.txt stays open after " + command);
            assertEquals("lpha\nbeta\ngamma\n", document.get(), command);
            assertTrue(editor.isDirty(), command + " neither saved nor reverted test.txt");
            page().activate(editor);
            waitForAttach(editor, "test.txt again");
        }
    }

    /** A page's command is carried out too: what follows it goes on where it led. */
    @Test
    void keysAfterACommandOfAPageGoOnInTheEditorItLedTo() throws Exception {
        SessionProbe.lua(session, "vim.cmd('echomsg \"a message, so that there is a page\"')");
        session.inputAsync(":messages<CR>");
        waitUntil("the messages page", TIMEOUT_MS, () -> page().getActiveEditor() instanceof NeovimPageEditor);
        settle();
        session.inputAsync(":wincmd k<CR>:let g:went_on = bufname()<CR>");
        waitUntil("an editor in front", TIMEOUT_MS, () -> page().getActiveEditor() instanceof ITextEditor);
        settle();
        assertTrue(String.valueOf(SessionProbe.lua(session, "return vim.g.went_on")).endsWith(".txt"),
                "the line after it ran in the editor");
    }

    // ---- one command after another has closed or moved on ----

    /** What follows a close goes on where Eclipse is then, and never into a file that was not named. */
    private void expectHelloInClosedTxtOnly(String close) throws Exception {
        IFile closed = closedFile();
        session.inputAsync(close + ":e closed.txt<CR>ihello<Esc>:w<CR>");
        waitUntil("closed.txt saved", TIMEOUT_MS, () -> {
            try {
                return "helloone\n".equals(Files.readString(closed.getLocation().toFile().toPath()));
            } catch (java.io.IOException e) {
                return false;
            }
        }, () -> "; in front: " + (page().getActiveEditor() == null ? "nothing" : page().getActiveEditor().getTitle()));
        settle();
        assertEquals("one\ntwo\n", onDisk(project.getFile("other.txt")), "other.txt, which came to the front, is untouched");
        assertFalse(other.isDirty());
    }

    @Test
    void anEditAfterAQuitOpensItsFile() throws Exception {
        expectHelloInClosedTxtOnly(":q!<CR>");
    }

    @Test
    void anEditAfterABufferDeleteInAMappingOpensItsFile() throws Exception {
        SessionProbe.lua(session, "vim.keymap.set('n', '<F7>', ':bd!<CR>:e closed.txt<CR>')");
        IFile closed = closedFile();
        session.inputAsync("<F7>ihello<Esc>:w<CR>");
        waitUntil("closed.txt saved", TIMEOUT_MS,
                () -> page().findEditor(new FileEditorInput(closed)) instanceof ITextEditor e && !e.isDirty()
                        && "helloone\n".equals(documentOf(e).get()));
        settle();
        assertEquals("one\ntwo\n", onDisk(project.getFile("other.txt")), "other.txt is untouched");
    }

    /** A help page's buffer is no document's, and no editor shows it yet: not the editor behind it. */
    @Test
    void quitAfterHelpDoesNotCloseTheEditorBehindIt() throws Exception {
        for (String close : List.of(":q!<CR>", "ZQ", ":bd!<CR>", ":wq<CR>")) {
            session.inputAsync(":help<CR>" + close);
            settle();
            assertFalse(widget.isDisposed(), "test.txt stays open after :help and " + close);
            assertTrue(editor.isDirty(), close + " did not save it");
            for (var reference : page().getEditorReferences()) {
                if (reference.getEditor(false) instanceof NeovimPageEditor help) {
                    page().closeEditor(help, false);
                }
            }
            page().activate(editor);
            waitForAttach(editor, "test.txt again");
        }
    }

    /** {@code %} is the buffer Neovim is in when the command runs, not the one it goes to next. */
    @Test
    void bufferDeleteOfThisBufferIsOfTheOneItRanIn() {
        SessionProbe.lua(session, "vim.keymap.set('n', '<F7>', ':bd! %<CR>:e test.txt<CR>')");
        session.inputAsync(":e other.txt<CR><F7>");
        expectOtherClosedAndTestTxtKept();
    }

    @Test
    void bufferDeleteOfThisBufferTypedAheadIsOfTheOneItRanIn() {
        session.inputAsync(":b other.txt<CR>:bd! %<CR>:b test.txt<CR>");
        expectOtherClosedAndTestTxtKept();
    }
}
