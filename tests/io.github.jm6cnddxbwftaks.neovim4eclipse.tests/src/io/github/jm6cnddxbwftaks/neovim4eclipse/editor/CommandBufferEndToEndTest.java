// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;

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

    /** The same in a file Neovim did not read (a link to nothing, a pipe), which no editor may ever show. */
    @Test
    void aCommandInAFileNeovimDidNotReadIsRefused() throws Exception {
        Path link = project.getLocation().toFile().toPath().resolve("dangling.txt");
        Files.createSymbolicLink(link, project.getLocation().toFile().toPath().resolve("nowhere"));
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

    // ---- one command after another has closed or moved on ----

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
