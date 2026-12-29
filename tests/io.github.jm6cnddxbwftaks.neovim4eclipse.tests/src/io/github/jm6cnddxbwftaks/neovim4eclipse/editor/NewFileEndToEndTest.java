// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.CommandManager;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.NotEnabledException;
import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.IFileBuffer;
import org.eclipse.core.filebuffers.IFileBufferListener;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Control;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchCommandConstants;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.editors.text.TextFileDocumentProvider;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.ide.FileStoreEditorInput;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.IDocumentProviderExtension;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;

/**
 * {@code :e newfile} opens an empty editor, and {@code :w} creates the file (docs/design/NEW_FILE.md).
 *
 * <p>Each test watches for dialogs ({@link #closeModalDialogsWhile}): Eclipse's own save of a missing
 * file opens Save As, which would otherwise block the test instead of failing it. No test may let
 * Eclipse save a missing file <em>outside</em> the workspace: its Save As is the system's native
 * dialog, which the watcher cannot close.
 *
 * <p>A test's folder outside the workspace is a JUnit {@code @TempDir}, which JUnit deletes after the
 * test, whatever the test left in it; the test uses its real path, since on macOS the temporary
 * folder's {@code /var} is a link to {@code /private/var}. The test only moves Neovim out of it
 * ({@link #leave}), which Windows needs before the delete. A symbolic link a test makes is in the
 * project, pointing into that folder, and the test removes it itself: JUnit's delete meets no link.
 */
class NewFileEndToEndTest extends EndToEndTestBase {

    /**
     * The active editor, once it is titled {@code title}, Neovim is attached to it, and it shows its
     * text and has the keyboard focus.
     *
     * <p>The last two are checked because the keys in these tests are sent straight to the editor's
     * text widget ({@code notifyListeners}), which works even while the widget is hidden. A text
     * editor on a workspace file that does not exist shows a status page ("File ... does not
     * exist.") in front of the widget, so a user could not type at all; the tests passed anyway
     * until this check.
     */
    private ITextEditor activeEditorNamed(String title) {
        waitUntil(title + " to open", TIMEOUT_MS, () -> {
            IEditorPart active = page().getActiveEditor();
            return active != null && title.equals(active.getTitle());
        }, () -> "; the active editor is " + page().getActiveEditor().getTitle());
        ITextEditor opened = (ITextEditor) page().getActiveEditor();
        waitForAttach(opened, title);
        StyledText text = widgetOf(opened);
        assertTrue(text.isVisible(), title + " shows its text, not a status page; the focused control shows: "
                + shownInstead(text));
        UiTestSupport.requireKeyboardFocus(text, TIMEOUT_MS);
        return opened;
    }

    /** What the focused text control shows, such as Eclipse's "File ... does not exist." page. */
    private static String shownInstead(StyledText editorText) {
        return editorText.getDisplay().getFocusControl() instanceof StyledText shown && shown != editorText
                ? "\"" + shown.getText() + "\"" : "(nothing)";
    }

    /** Types {@code text} in insert mode the way a person does: Eclipse types it, then Esc. */
    private void insert(StyledText target, String text) {
        type(target, 'i');
        settle(); // insert mode reached Eclipse, so Eclipse types what follows (not Neovim)
        type(target, text);
        UiTestSupport.escape(target);
        settle();
    }

    /**
     * Waits until Neovim shows {@code expected} in its line (ui2, {@link #expectShown}). One line
     * serves every editor, so {@code target} only names the editor the message is about.
     */
    private void expectMessage(ITextEditor target, String expected) {
        expectShown(expected);
    }

    /** Neovim's {@code v:errmsg}: the last error it reported. */
    private String errmsg() {
        AtomicReference<String> answer = new AtomicReference<>();
        session.evalAsync("v:errmsg", answer::set);
        waitUntil("v:errmsg", TIMEOUT_MS, () -> answer.get() != null);
        return answer.get();
    }

    /**
     * The error a {@code :w} that Neovim asked Eclipse for ends with: Neovim's own report of
     * Eclipse's answer ({@code NewFiles.write}), shown as Neovim shows an error in an autocommand,
     * in ui2's windows under its {@code Error in BufWriteCmd Autocommands} header. Checked as what
     * is left, not as a message seen on the way: an error Eclipse showed itself, then replaced by
     * Neovim's report of a vaguer one ("Eclipse could not save"), would pass a check of the text
     * shown. {@code v:errmsg} is the last error Neovim reported. One line serves every editor, so
     * {@code target} only names the editor the error is about.
     */
    private void expectFinalError(ITextEditor target, String expected) {
        waitUntil("v:errmsg " + expected, TIMEOUT_MS, () -> expected.equals(errmsg()), () -> ": " + errmsg());
        expectShown(expected);
        settle();
        assertEquals(expected, errmsg(), "the error Neovim reported last, once it is done");
    }

    private void closeAll() {
        page().closeAllEditors(false);
        editor = null;
    }

    @Test
    void editOfAMissingFileOpensAnEmptyEditorAndWriteCreatesIt() {
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e new.txt");

        ITextEditor opened = activeEditorNamed("new.txt");
        expectMessage(opened, "\"new.txt\" [New]");
        assertEquals("", documentOf(opened).get());
        IFile file = project.getFile("new.txt");
        assertFalse(file.exists(), "nothing on disk before :w");

        StyledText target = widgetOf(opened);
        insert(target, "hello");
        expectText(opened, "hello");
        runCommandLine(target, "w");

        assertEquals("hello", fileText("new.txt"));
        assertFalse(opened.isDirty());
        expectMessage(opened, "\"new.txt\" [New] [noeol] 1L, 5B written");
        assertEquals(List.of(), dialogs, "no Save As");

        type(target, "0x"); // a later :w is an ordinary save
        expectText(opened, "ello");
        runCommandLine(target, "w");
        assertEquals("ello", fileText("new.txt"));
        assertTrue(file.isSynchronized(IResource.DEPTH_ZERO), "the workspace knows the saved file (no F5 needed)");
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /**
     * After the first {@code :w} the editor is an ordinary workspace-file editor (so later saves go
     * through the workspace and project features work), and Neovim still has the same buffer: the
     * second {@code u} undoes the text typed before the write, as in Vim.
     */
    @Test
    void theFirstWriteSwitchesToTheWorkspaceFileAndKeepsNeovimsBuffer() {
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e kept.txt");
        ITextEditor opened = activeEditorNamed("kept.txt");
        StyledText target = widgetOf(opened);
        insert(target, "hello");
        expectText(opened, "hello");
        int bufnr = session.getAttachedBufnr();

        runCommandLine(target, "w");

        IFile file = project.getFile("kept.txt");
        assertEquals(file, opened.getEditorInput().getAdapter(IFile.class), "a workspace-file editor now");
        assertEquals(bufnr, session.getAttachedBufnr(), "the same Neovim buffer");
        expectMessage(opened, "\"kept.txt\" [New] [noeol] 1L, 5B written");
        type(target, 'x');
        expectText(opened, "hell");
        type(target, 'u');
        expectText(opened, "hello");
        type(target, 'u');
        expectText(opened, "");
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /**
     * A reported bug: write a new file, delete it in Eclipse, then {@code :e} the same
     * name again. The new editor must be empty, in Eclipse and in Neovim. It showed the old text,
     * from a file buffer Eclipse had failed to release (see {@link FileBufferRelease}).
     */
    @Test
    void aNewFileWrittenDeletedAndOpenedAgainIsEmpty() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e again.txt");
        ITextEditor first = activeEditorNamed("again.txt");
        insert(widgetOf(first), "hello");
        expectText(first, "hello");
        runCommandLine(widgetOf(first), "w");
        IFile file = project.getFile("again.txt");
        assertEquals("hello", fileText("again.txt"));

        file.delete(true, null); // as the Project Explorer's Delete does
        waitUntil("Eclipse to close the deleted file's editor", TIMEOUT_MS,
                () -> page().findEditor(first.getEditorInput()) == null);
        var buffers = FileBuffers.getTextFileBufferManager();
        assertNull(buffers.getTextFileBuffer(file.getLocation(), LocationKind.LOCATION),
                "no file buffer left over from the editor opened by location");
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        runCommandLine(widget, "e again.txt");
        ITextEditor second = activeEditorNamed("again.txt");
        assertEquals("", documentOf(second).get(), "Eclipse's document");
        assertEquals(List.of(""), session.getBufferLines(), "Neovim's buffer");
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /**
     * A new file's editor, and one opened from the project once another program has made the file: closing
     * the first leaves the second its text, whether the first was changed or not. It took the second's
     * document away, and the next save there failed ({@link FileBufferRelease}).
     */
    @Test
    void closingANewFilesEditorLeavesTheProjectsEditorOnTheSameFileItsText() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        for (boolean changed : new boolean[] {false, true}) {
            String name = changed ? "late2.txt" : "late1.txt";
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            runCommandLine(widget, "e " + name);
            ITextEditor first = activeEditorNamed(name);
            if (changed) {
                insert(widgetOf(first), "mine");
                expectText(first, "mine");
            }
            ITextEditor second = openMadeByAnotherProgram(name);
            assertNotSame(first, second);

            assertTrue(page().closeEditor(first, false));
            settle();

            assertNotNull(documentOf(second), "the other editor's document");
            page().activate(second);
            waitForAttach(second, name);
            type(widgetOf(second), "u");
            settle();
            assertEquals("theirs\n", documentOf(second).get(), "nothing of the closed editor's to undo");
            type(widgetOf(second), "0x");
            expectText(second, "heirs\n");
            runCommandLine(widgetOf(second), "w");
            assertEquals("heirs\n", fileText(name));
            assertNoFileBuffer(name, first);
            page().closeEditor(second, false);
            settle();
            assertNoFileBuffer(name, second);
        }
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /** Two editors on the new file's document: it stays while one of them is open, and goes with the last. */
    @Test
    void theLastOfTwoEditorsOnANewFileReleasesItsText() throws Exception {
        runCommandLine(widget, "e twin.txt");
        ITextEditor first = activeEditorNamed("twin.txt");
        ITextEditor clone = (ITextEditor) page().openEditor(first.getEditorInput(), first.getSite().getId(), true,
                IWorkbenchPage.MATCH_NONE);
        assertSame(documentOf(first), documentOf(clone));
        ITextEditor projects = openMadeByAnotherProgram("twin.txt");

        page().closeEditor(first, false);
        settle();
        assertNotNull(documentOf(clone), "the document of the editor still open on it");
        assertEquals("theirs\n", documentOf(projects).get());
        page().closeEditor(clone, false);
        settle();
        assertNoFileBuffer("twin.txt", clone);
        assertEquals("theirs\n", documentOf(projects).get());
        page().closeEditor(projects, false);
        settle();
        assertNoFileBuffer("twin.txt", projects);
        closeAll();
    }

    /** The same with all three closed in one go, as {@code :qa} and Close All do: no text of either stays. */
    @Test
    void closingAllEditorsOnANewFileAtOnceReleasesTheirText() throws Exception {
        runCommandLine(widget, "e all.txt");
        ITextEditor first = activeEditorNamed("all.txt");
        ITextEditor clone = (ITextEditor) page().openEditor(first.getEditorInput(), first.getSite().getId(), true,
                IWorkbenchPage.MATCH_NONE);
        assertSame(documentOf(first), documentOf(clone));
        ITextEditor projects = openMadeByAnotherProgram("all.txt");

        closeAll();
        settle();

        assertNoFileBuffer("all.txt", first);
        assertNoFileBuffer("all.txt", projects);
    }

    /**
     * Save As on the new file's editor, by the command and by a plug-in's own call: the project's editor on
     * the same file keeps its text here too. In the second run Eclipse handles events in the middle of it.
     */
    @Test
    void saveAsOfANewFilesEditorLeavesTheProjectsEditorItsText() throws Exception {
        for (boolean events : new boolean[] {false, true}) {
            String name = events ? "old2.saveas" : "old1.saveas";
            ITextEditor first = newFileInSaveAsEditor(name);
            ITextEditor projects = openMadeByAnotherProgram(name);
            TestSaveAsEditor.target = project.getFile("other-" + name);
            TestSaveAsEditor.saved = () -> {
                while (events && widget.getDisplay().readAndDispatch()) {
                    // what was queued runs now, inside the Save As
                }
            };
            try {
                first.doSaveAs();
            } finally {
                TestSaveAsEditor.saved = () -> { };
            }

            assertEquals("mine", fileText("other-" + name));
            assertNotNull(documentOf(projects), "the other editor's document");
            assertEquals("theirs\n", documentOf(projects).get());
            waitForNoFileBuffer(name, "the new file's own text");
            page().closeEditor(projects, false);
            page().closeEditor(first, false);
            settle();
            assertNoFileBuffer(name, projects);
        }
        closeAll();
    }

    /**
     * The project's editor has unsaved changes, so it stays when another program deletes the file. That one
     * makes it again while the Save As dialog of the new file's editor is open.
     */
    @Test
    void aFileThatComesBackDuringTheSaveAsDialogKeepsItsEditorsText() throws Exception {
        ITextEditor first = newFileInSaveAsEditor("back.saveas");
        ITextEditor projects = openMadeByAnotherProgram("back.saveas");
        documentOf(projects).set("unsaved");
        settle();
        IFile file = project.getFile("back.saveas");
        Files.delete(file.getLocation().toPath());
        file.refreshLocal(IResource.DEPTH_ZERO, null);
        settle();
        TestSaveAsEditor.target = project.getFile("back2.saveas");
        TestSaveAsEditor.dialog = () -> {
            try {
                Files.writeString(file.getLocation().toPath(), "again");
                file.refreshLocal(IResource.DEPTH_ZERO, null);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        try {
            first.doSaveAs();
        } finally {
            TestSaveAsEditor.dialog = () -> { };
        }

        assertEquals("mine", fileText("back2.saveas"));
        assertNotNull(documentOf(projects), "the other editor's document");
        assertEquals("unsaved", documentOf(projects).get());
        waitForNoFileBuffer("back.saveas", "the new file's own text");
        closeAll();
        settle();
        assertNoFileBuffer("back.saveas", projects);
    }

    /**
     * Every way to save a new file under its own name, which Eclipse makes a Save As, since the file does not
     * exist. No text stays behind, so the name opened again later, once the file was deleted, is empty.
     */
    @Test
    void savingANewFileUnderItsOwnNameLeavesNoTextBehind() throws Exception {
        for (String way : List.of(IWorkbenchCommandConstants.FILE_SAVE_AS, IWorkbenchCommandConstants.FILE_SAVE,
                IWorkbenchCommandConstants.FILE_SAVE_ALL, "at a close")) {
            String name = way.substring(way.lastIndexOf('.') + 1).replace(' ', '-') + ".saveas";
            ITextEditor opened = newFileInSaveAsEditor(name);
            TestSaveAsEditor.target = project.getFile(name);
            if ("at a close".equals(way)) {
                page().saveEditor(opened, false); // as the question at a close does on Save
                page().closeEditor(opened, false);
            } else {
                Command save = page().getWorkbenchWindow().getService(ICommandService.class).getCommand(way);
                waitUntil(way + " to be enabled", TIMEOUT_MS, save::isEnabled);
                page().getWorkbenchWindow().getService(IHandlerService.class).executeCommand(way, null);
                assertEquals("mine", documentOf(opened).get());
            }

            assertEquals("mine", fileText(name));
            assertEquals(project.getFile(name), opened.getEditorInput().getAdapter(IFile.class));
            waitForNoFileBuffer(name, "the new file's first text, " + way);
            page().closeEditor(opened, false);
            settle();
            assertNoFileBuffer(name, opened);
        }
        closeAll();
    }

    /**
     * Two Save As with no event handled between them (<i>Save All</i>): the second one's file comes back in its
     * dialog, so what the first one found out about it no longer holds.
     */
    @Test
    void theSecondSaveAsInOneGoLooksAtTheFilesAgain() throws Exception {
        ITextEditor first = newFileInSaveAsEditor("go1.saveas");
        ITextEditor second = newFileInSaveAsEditor("go2.saveas");
        ITextEditor projects = openMadeByAnotherProgram("go2.saveas");
        documentOf(projects).set("unsaved");
        settle();
        IFile file = project.getFile("go2.saveas");
        Files.delete(file.getLocation().toPath());
        file.refreshLocal(IResource.DEPTH_ZERO, null);
        settle();
        TestSaveAsEditor.target = project.getFile("go1b.saveas");
        first.doSaveAs();
        TestSaveAsEditor.target = project.getFile("go2b.saveas");
        TestSaveAsEditor.dialog = () -> {
            try {
                Files.writeString(file.getLocation().toPath(), "again");
                file.refreshLocal(IResource.DEPTH_ZERO, null);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        try {
            second.doSaveAs();
        } finally {
            TestSaveAsEditor.dialog = () -> { };
        }

        assertNotNull(documentOf(projects), "the other editor's document");
        assertEquals("unsaved", documentOf(projects).get());
        waitForNoFileBuffer("go2.saveas", "the new file's own text");
        closeAll();
    }

    /**
     * Save As onto a file whose buffer is there already, so that Eclipse makes none: another kind of editor
     * has it open (here the test itself uses the buffer).
     */
    @Test
    void saveAsOntoAFileWithABufferLeavesTheProjectsEditorItsText() throws Exception {
        ITextEditor first = newFileInSaveAsEditor("has.saveas");
        ITextEditor projects = openMadeByAnotherProgram("has.saveas");
        IFile target = project.getFile("target.saveas");
        TestSaveAsEditor.target = target;
        target.create(new ByteArrayInputStream("old".getBytes(StandardCharsets.UTF_8)), true, null);
        FileBuffers.getTextFileBufferManager().connect(target.getFullPath(), LocationKind.IFILE, null);
        try {
            first.doSaveAs();

            assertEquals("mine", fileText("target.saveas"));
            assertNotNull(documentOf(projects), "the other editor's document");
            assertEquals("theirs\n", documentOf(projects).get());
            waitForNoFileBuffer("has.saveas", "the new file's own text");
            closeAll();
            settle();
        } finally {
            FileBuffers.getTextFileBufferManager().disconnect(target.getFullPath(), LocationKind.IFILE, null);
        }
    }

    /**
     * Save As over a file that another kind of editor has open and changed (here a document provider of the
     * test's own), under the new file's own name: that editor keeps its document. The file is derived, so
     * Eclipse gives its buffer a warning at the first change, which must not pass for "made only for the write".
     */
    @Test
    void saveAsOverADerivedFileLeavesAnotherEditorItsText() throws Exception {
        String name = "derived.saveas";
        ITextEditor first = newFileInSaveAsEditor(name);
        IFile file = project.getFile(name);
        Files.writeString(file.getLocation().toPath(), "theirs");
        file.refreshLocal(IResource.DEPTH_ZERO, null);
        file.setDerived(true, null);
        var manager = FileBuffers.getTextFileBufferManager();
        var provider = new TextFileDocumentProvider();
        var input = new FileEditorInput(file);
        provider.connect(input);
        try {
            provider.validateState(input, null);
            provider.getDocument(input).set("unsaved");
            IFileBuffer theirs = manager.getFileBuffer(file.getFullPath(), LocationKind.IFILE);
            assertFalse(theirs.getStatus().isOK(), "the warning");
            TestSaveAsEditor.target = file;
            first.doSaveAs();
            waitForNoFileBuffer(name, "the new file's own text");

            assertSame(theirs, manager.getFileBuffer(file.getFullPath(), LocationKind.IFILE));
            closeAll();
            settle();
            assertSame(theirs, manager.getFileBuffer(file.getFullPath(), LocationKind.IFILE));
        } finally {
            provider.disconnect(input);
        }
        assertNull(manager.getFileBuffer(file.getFullPath(), LocationKind.IFILE), "no use is left");
    }

    /**
     * The project's editor saved under its own name, and the new file's editor closed with no event handled in
     * between: the written buffer has one use, and it is the project's editor's, not the write's.
     */
    @Test
    void saveAsUnderItsOwnNameAndACloseInOneGoLeaveTheProjectsEditorItsText() throws Exception {
        String name = "own.saveas";
        ITextEditor first = newFileInSaveAsEditor(name);
        ITextEditor projects = openMadeByAnotherProgram(name);
        documentOf(projects).set("changed");
        settle();
        TestSaveAsEditor.target = project.getFile(name);
        projects.doSaveAs();
        page().closeEditor(first, false);

        assertNotNull(documentOf(projects), "the other editor's document");
        assertEquals("changed", documentOf(projects).get());
        assertEquals("changed", fileText(name));
        waitForNoFileBuffer(name, "the new file's own text");
        closeAll();
        settle();
        assertNoFileBuffer(name, projects);
    }

    /** An editor whose document provider fails as it closes: Neovim still lets its buffer go. */
    @Test
    void anEditorWhoseProviderFailsAtItsCloseLeavesNoNeovimBuffer() throws Exception {
        ITextEditor opened = newFileInSaveAsEditor("fails-at-close.saveas");
        settle();
        TestSaveAsEditor.providerFails = true;
        try {
            page().closeEditor(opened, false);
        } finally {
            TestSaveAsEditor.providerFails = false;
        }
        AtomicReference<String> loaded = new AtomicReference<>();
        session.evalAsync("bufloaded('" + project.getFile("fails-at-close.saveas").getLocation() + "')", loaded::set);
        waitUntil("bufloaded()", TIMEOUT_MS, () -> loaded.get() != null);
        assertEquals("0", loaded.get(), "closed, so unloaded in Neovim");
    }

    /**
     * A Save As that fails leaves nothing behind: the file it was to replace opens with its own text. And a
     * second try works, beside an editor on the name too: the saved editor shows the text, not "Resource ...
     * does not exist".
     */
    @Test
    void aFailedSaveAsLeavesNoTextBehindAndCanBeTriedAgain() throws Exception {
        project.setDefaultCharset("ISO-8859-1", null);
        ITextEditor saved = newFileInSaveAsEditor("fails.saveas");
        newFileInSaveAsEditor("fails2.saveas"); // the other editor on the name of the second try
        IFile there = project.getFile("there.saveas");
        there.create(new ByteArrayInputStream("theirs".getBytes(StandardCharsets.UTF_8)), true, null);
        documentOf(saved).set("\u20ac"); // ISO-8859-1 has no euro sign
        for (IFile target : List.of(there, project.getFile("fails2.saveas"))) {
            TestSaveAsEditor.target = target;
            expectSaveAsFails(saved);
            waitUntil("the buffer made for the write to be released", TIMEOUT_MS, () -> FileBuffers
                    .getTextFileBufferManager().getFileBuffer(target.getFullPath(), LocationKind.IFILE) == null);
        }
        ITextEditor theirs = (ITextEditor) IDE.openEditor(page(), there);
        assertEquals("theirs", documentOf(theirs).get());
        assertFalse(theirs.isDirty(), "the file as it is on disk");

        documentOf(saved).set("text");
        saved.doSaveAs();
        settle();
        assertEquals("text", fileText("fails2.saveas"));
        IStatus status = ((IDocumentProviderExtension) saved.getDocumentProvider()).getStatus(saved.getEditorInput());
        assertTrue(status.isOK(), status.toString());
        closeAll();
    }

    /** The same for the second new file of a <i>Save All</i>, with no event handled since the first was saved. */
    @Test
    void aFailedSecondSaveAsInOneGoLeavesNoTextBehind() throws Exception {
        project.setDefaultCharset("ISO-8859-1", null);
        ITextEditor first = newFileInSaveAsEditor("all1.saveas");
        ITextEditor second = newFileInSaveAsEditor("all2.saveas");
        documentOf(second).set("\u20ac"); // ISO-8859-1 has no euro sign
        settle();
        IFile target = project.getFile("all2.saveas");
        TestSaveAsEditor.target = project.getFile("all1.saveas");
        first.doSaveAs();
        TestSaveAsEditor.target = target;
        expectSaveAsFails(second);

        waitUntil("the buffer made for the write to be released", TIMEOUT_MS, () -> FileBuffers
                .getTextFileBufferManager().getFileBuffer(target.getFullPath(), LocationKind.IFILE) == null);
        assertEquals("mine", documentOf(first).get());
        assertEquals("\u20ac", documentOf(second).get());
        closeAll();
    }

    /** The same for a file outside the workspace, whose buffer Eclipse keeps under its file store. */
    @Test
    void aFailedSaveAsOutsideTheWorkspaceLeavesNoTextBehind(@TempDir Path outside) throws Exception {
        ITextEditor saved = newFileInSaveAsEditor("out.saveas");
        IFileStore target = EFS.getLocalFileSystem().getStore(Files.writeString(outside.resolve("a-file"), "")
                .resolve("out.txt").toUri());
        TestSaveAsEditor.input = new FileStoreEditorInput(target); // a file is no folder: the write fails
        try {
            expectSaveAsFails(saved);
        } finally {
            TestSaveAsEditor.input = null;
        }
        waitUntil("the buffer made for the write to be released", TIMEOUT_MS,
                () -> FileBuffers.getTextFileBufferManager().getFileStoreFileBuffer(target) == null);
        assertEquals("mine", documentOf(saved).get());
        closeAll();
    }

    /**
     * The same onto a file that another kind of editor has open (here the test itself uses the buffer): once that
     * one lets it go, the file opens with its own text.
     */
    @Test
    void aFailedSaveAsOntoAFileWithABufferLeavesNoTextBehind() throws Exception {
        project.setDefaultCharset("ISO-8859-1", null);
        ITextEditor saved = newFileInSaveAsEditor("onto.saveas");
        IFile there = project.getFile("there.saveas");
        there.create(new ByteArrayInputStream("theirs".getBytes(StandardCharsets.UTF_8)), true, null);
        var manager = FileBuffers.getTextFileBufferManager();
        manager.connect(there.getFullPath(), LocationKind.IFILE, null);
        try {
            documentOf(saved).set("\u20ac"); // ISO-8859-1 has no euro sign
            TestSaveAsEditor.target = there;
            expectSaveAsFails(saved);
            waitUntil("the use taken for the write to be given back", TIMEOUT_MS,
                    () -> !manager.getFileBuffer(there.getFullPath(), LocationKind.IFILE).isShared());
        } finally {
            manager.disconnect(there.getFullPath(), LocationKind.IFILE, null);
        }

        assertNull(manager.getFileBuffer(there.getFullPath(), LocationKind.IFILE));
        ITextEditor theirs = (ITextEditor) IDE.openEditor(page(), there);
        assertEquals("theirs", documentOf(theirs).get());
        closeAll();
    }

    /**
     * The same when Eclipse handles events in the middle of the write, as a slow one's progress does. One of them
     * leaves another file without unsaved text, which must not be taken for the end of this write.
     */
    @Test
    void aFailedSaveAsThatHandledEventsLeavesNoTextBehind() throws Exception {
        project.setDefaultCharset("ISO-8859-1", null);
        ITextEditor saved = newFileInSaveAsEditor("slow.saveas");
        IFile target = project.getFile("slow-target.saveas");
        documentOf(saved).set("\u20ac"); // ISO-8859-1 has no euro sign
        TestSaveAsEditor.target = target;
        var manager = FileBuffers.getTextFileBufferManager();
        documentOf(editor).set("unsaved");
        IFileBufferListener slow = whenChanged(target, () -> {
            widget.getDisplay().asyncExec(editor::doRevertToSaved);
            while (widget.getDisplay().readAndDispatch()) {
                // everything queued so far
            }
        });
        manager.addFileBufferListener(slow);
        try {
            expectSaveAsFails(saved);
        } finally {
            manager.removeFileBufferListener(slow);
        }
        waitUntil("the buffer made for the write to be released", TIMEOUT_MS,
                () -> manager.getFileBuffer(target.getFullPath(), LocationKind.IFILE) == null);
        assertFalse(editor.isDirty(), "the event ran");
        assertEquals("\u20ac", documentOf(saved).get());
        closeAll();
    }

    /** Runs {@code work} once {@code file}'s buffer has unsaved text. A proxy: the interface has eleven methods. */
    private static IFileBufferListener whenChanged(IFile file, Runnable work) {
        return (IFileBufferListener) Proxy.newProxyInstance(IFileBufferListener.class.getClassLoader(),
                new Class<?>[] {IFileBufferListener.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "whenChanged " + file;
                    case "dirtyStateChanged" -> {
                        if ((Boolean) args[1] && file.getFullPath().equals(((IFileBuffer) args[0]).getLocation())) {
                            work.run();
                        }
                        yield null;
                    }
                    default -> null;
                });
    }

    private static void expectSaveAsFails(ITextEditor saved) {
        try {
            saved.doSaveAs();
        } catch (IllegalStateException expected) {
            return; // TestSaveAsEditor's, where Eclipse's own editor shows a message
        }
        fail("the Save As did not fail");
    }

    /**
     * Save As under the file's own name when two open projects contain it: Eclipse cannot tell which one is
     * meant, so the editor stays on the file by its location, and its own buffer is what is written.
     */
    @Test
    void saveAsThatStaysOnTheLocationLeavesTheProjectsEditorItsText() throws Exception {
        ITextEditor first = newFileInSaveAsEditor("both.saveas");
        ITextEditor projects = openMadeByAnotherProgram("both.saveas");
        TestSaveAsEditor.target = project.getFile("both.saveas");
        TestSaveAsEditor.input = new FileStoreEditorInput(EFS.getLocalFileSystem()
                .getStore(project.getFile("both.saveas").getLocation()));
        try {
            first.doSaveAs();
        } finally {
            TestSaveAsEditor.input = null;
        }

        assertEquals("mine", fileText("both.saveas"));
        assertNotNull(documentOf(projects), "the other editor's document");
        waitForNoFileBuffer("both.saveas", "the new file's own text");
        closeAll();
        settle();
        assertNoFileBuffer("both.saveas", projects);
    }

    /** The same with nothing unsaved, so that nothing is written: guarded before the command runs. */
    @Test
    void saveAsUnderItsOwnNameThatWritesNothingLeavesTheProjectsEditorItsText() throws Exception {
        String name = "clean.saveas";
        TestSaveAsEditor first = (TestSaveAsEditor) page().openEditor(new FileStoreEditorInput(EFS.getLocalFileSystem()
                .getStore(project.getFile(name).getLocation())), TestSaveAsEditor.ID);
        waitForAttach(first, name);
        first.askNothingAboutChanges();
        ITextEditor projects = openMadeByAnotherProgram(name);
        documentOf(projects).set("unsaved");
        page().activate(first);
        settle();
        assertFalse(first.isDirty());
        TestSaveAsEditor.target = project.getFile(name);
        TestSaveAsEditor.input = new FileStoreEditorInput(EFS.getLocalFileSystem()
                .getStore(project.getFile(name).getLocation()));
        try {
            page().getWorkbenchWindow().getService(IHandlerService.class)
                    .executeCommand(IWorkbenchCommandConstants.FILE_SAVE_AS, null);
        } finally {
            TestSaveAsEditor.input = null;
        }

        assertEquals("theirs\n", fileText(name), "nothing was written");
        assertNotNull(documentOf(projects), "the other editor's document");
        assertEquals("unsaved", documentOf(projects).get());
        waitForNoFileBuffer(name, "the new file's own text");
        closeAll();
        settle();
        assertNoFileBuffer(name, projects);
    }

    /** What is held before the command runs is given back when its dialog is canceled. */
    @Test
    void aCanceledSaveAsCommandHoldsNothing() throws Exception {
        String name = "canceled.saveas";
        TestSaveAsEditor first = (TestSaveAsEditor) newFileInSaveAsEditor(name);
        first.askNothingAboutChanges();
        ITextEditor projects = openMadeByAnotherProgram(name);
        page().activate(first);
        settle();
        IFileBuffer theirs = FileBuffers.getTextFileBufferManager()
                .getFileBuffer(project.getFile(name).getFullPath(), LocationKind.IFILE);
        AtomicReference<Boolean> held = new AtomicReference<>();
        TestSaveAsEditor.dialog = () -> {
            settle(); // as the real dialog does, with the Save As still on the stack
            held.set(theirs.isShared());
            throw new OperationCanceledException();
        };
        try {
            page().getWorkbenchWindow().getService(IHandlerService.class)
                    .executeCommand(IWorkbenchCommandConstants.FILE_SAVE_AS, null);
        } finally {
            TestSaveAsEditor.dialog = () -> { };
        }

        assertEquals(true, held.get(), "held while the dialog is open");
        waitUntil("the use to be given back", TIMEOUT_MS, () -> !theirs.isShared());
        assertEquals("theirs\n", documentOf(projects).get());
        assertEquals("mine", documentOf(first).get());
        closeAll();
    }

    /**
     * A second editor on the new file's name, on a buffer of its own or on the same one (<i>Clone</i>): the
     * saved editor shows the text. Eclipse shows "Resource ... does not exist" there when the buffer it wrote
     * the file with outlives the save, since it keeps the state from before the file was made. An empty text
     * is saved the same way.
     */
    @Test
    void aSavedNewFileShowsItsTextBesideASecondEditorOnTheName() throws Exception {
        for (String second : List.of("another", "clone", "clone, empty")) {
            String name = "shows-" + second.replaceAll("\\W+", "-") + ".saveas";
            ITextEditor other = newFileInSaveAsEditor(name);
            boolean another = "another".equals(second);
            ITextEditor saved = another ? newFileInSaveAsEditor("from-" + name)
                    : (ITextEditor) page().openEditor(other.getEditorInput(), TestSaveAsEditor.ID, true,
                            IWorkbenchPage.MATCH_NONE);
            String text = second.endsWith("empty") ? "" : "text";
            documentOf(saved).set(text);
            TestSaveAsEditor.target = project.getFile(name);
            saved.doSaveAs();
            settle();

            assertEquals(text, fileText(name), second);
            assertTrue(((IDocumentProviderExtension) saved.getDocumentProvider()).getStatus(saved.getEditorInput())
                    .isOK(), second + ": " + ((IDocumentProviderExtension) saved.getDocumentProvider())
                            .getStatus(saved.getEditorInput()));
            page().activate(saved);
            assertTrue(((Control) saved.getAdapter(Control.class)).isVisible(), second + ": the text is shown");
            closeAll();
            settle();
        }
    }

    /** An editor on the project's file {@code name}, which does not exist, whose Save As asks nothing; it reads "mine". */
    private ITextEditor newFileInSaveAsEditor(String name) throws Exception {
        page().activate(editor);
        ITextEditor opened = (ITextEditor) page().openEditor(new FileStoreEditorInput(EFS.getLocalFileSystem()
                .getStore(project.getFile(name).getLocation())), TestSaveAsEditor.ID);
        waitForAttach(opened, name);
        documentOf(opened).set("mine");
        return opened;
    }

    /** Waits until no file buffer is left under {@code name}'s location: released right after a Save As. */
    private void waitForNoFileBuffer(String name, String what) {
        waitUntil(what + " to be released", TIMEOUT_MS, () -> FileBuffers.getTextFileBufferManager()
                .getTextFileBuffer(project.getFile(name).getLocation(), LocationKind.LOCATION) == null);
    }

    /** A Save As that Eclipse announces and then does not run, since it is disabled, is over at once. */
    @Test
    void aDisabledSaveAsIsNotRunning() throws Exception {
        Command saveAs = new CommandManager().getCommand(IWorkbenchCommandConstants.FILE_SAVE_AS);
        saveAs.define("Save As", "", new CommandManager().getCategory("test"));
        saveAs.setHandler(new AbstractHandler() {
            @Override
            public boolean isEnabled() {
                return false;
            }

            @Override
            public Object execute(ExecutionEvent event) {
                return null;
            }
        });
        SaveAsWatch watch = new SaveAsWatch(() -> { });
        saveAs.addExecutionListener(watch);
        boolean refused = false;
        try {
            saveAs.executeWithChecks(new ExecutionEvent());
        } catch (NotEnabledException e) {
            refused = true;
        }
        assertTrue(refused, "a disabled command does not run");
        assertFalse(watch.running());
    }

    /** Writes {@code name} past Eclipse, tells the workspace of it, and opens it as the Project Explorer does. */
    private ITextEditor openMadeByAnotherProgram(String name) throws Exception {
        IFile file = project.getFile(name);
        Files.writeString(file.getLocation().toPath(), "theirs\n");
        file.refreshLocal(IResource.DEPTH_ZERO, null);
        ITextEditor opened = (ITextEditor) IDE.openEditor(page(), file);
        assertEquals("theirs\n", documentOf(opened).get());
        return opened;
    }

    /** That Eclipse holds no text of {@code name} for {@code closed}, under the key of its input. */
    private void assertNoFileBuffer(String name, ITextEditor closed) {
        IFile file = project.getFile(name);
        var buffers = FileBuffers.getTextFileBufferManager();
        assertNull(closed.getEditorInput().getAdapter(IFile.class) == null
                ? buffers.getTextFileBuffer(file.getLocation(), LocationKind.LOCATION)
                : buffers.getTextFileBuffer(file.getFullPath(), LocationKind.IFILE), name + " still has a file buffer");
    }

    /**
     * The first key typed in a new workspace file used to be lost: {@code ihello} gave {@code ello}.
     * That happened while the editor was opened as a workspace file; opened by location, as
     * {@code :e} does now, an existing empty file and a new file outside the workspace never lost it.
     */
    @Test
    void theFirstKeyTypedInANewWorkspaceFileIsKept() throws Exception {
        IFile missing = project.getFile("first.txt");
        runCommandLine(widget, "e first.txt");
        ITextEditor opened = activeEditorNamed("first.txt");

        insert(widgetOf(opened), "hello");
        expectText(opened, "hello");
        assertFalse(missing.exists(), "typing writes nothing");
        page().closeEditor(opened, false);
    }

    @Test
    void writeOnAnUntouchedNewEditorCreatesAnEmptyFile() {
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e empty.txt");
        ITextEditor opened = activeEditorNamed("empty.txt");

        runCommandLine(widgetOf(opened), "w");

        assertTrue(project.getFile("empty.txt").exists());
        assertEquals("", fileText("empty.txt"));
        expectMessage(opened, "\"empty.txt\" [New] 0L, 0B written");
        settle();
        page().activate(editor); // and back: no "File Changed" question on activation
        page().activate(opened);
        settle();
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    @Test
    void quittingWithoutWritingLeavesNothing() {
        runCommandLine(widget, "e gone.txt");
        ITextEditor opened = activeEditorNamed("gone.txt");
        insert(widgetOf(opened), "text");

        StyledText target = widgetOf(opened);
        runCommandLine(target, "q!");

        waitUntil("the editor to close", TIMEOUT_MS, () -> target.isDisposed());
        assertFalse(project.getFile("gone.txt").exists());
    }

    /**
     * Where file names ignore case (macOS, Windows), a window folder spelled in another case still
     * gives short names in messages: after {@code :lcd} to the project's folder in upper case,
     * {@code :e new.txt} says {@code "new.txt" [New]}, not the full path. Neovim shortens a name
     * only when it starts with the window's folder, so the folder and the name must agree by the
     * file system's rule. Skipped where names keep case (Linux), as the file system tells. The
     * manual test "Short file names in messages".
     */
    @Test
    void aNewFilesMessageNamesItShortAfterLcdInAnotherCase() {
        Path folder = Path.of(project.getLocation().toOSString());
        Path upper = folder.resolveSibling(folder.getFileName().toString().toUpperCase(Locale.ROOT));
        assumeTrue(!upper.toString().equals(folder.toString()) && Files.isDirectory(upper),
                "file names keep their case here");
        runCommandLine(widget, "lcd " + upper.toString().replace(" ", "\\ "));

        runCommandLine(widget, "e new.txt");

        ITextEditor opened = activeEditorNamed("new.txt");
        expectMessage(opened, "\"new.txt\" [New]");
        closeAll();
    }

    @Test
    void aMissingFolderNeedsPlusPlusP() {
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e sub/new.txt");
        ITextEditor opened = activeEditorNamed("new.txt");
        StyledText target = widgetOf(opened);
        insert(target, "x");

        runCommandLine(target, "w");
        expectFinalError(opened, NewFiles.NO_FOLDER);
        assertFalse(project.getFolder("sub").exists(), "no folder");
        assertTrue(opened.isDirty());

        runCommandLine(target, "w ++p");
        assertEquals("x", fileText("sub/new.txt"));
        assertFalse(opened.isDirty());
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /**
     * A symbolic link to a file that does not exist opens as a new file, as in Vim, but {@code :w}
     * does not write through it: that would create the link's target, wherever a cloned repository
     * made it point ({@link DanglingLinks}). {@code :w!} does. Skipped where links cannot be made.
     */
    @Test
    void aWriteThroughALinkToAMissingFileNeedsBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        Path link = Path.of(project.getLocation().toOSString()).resolve("notes.local");
        try {
            try {
                Files.createSymbolicLink(link, gone);
            } catch (IOException | UnsupportedOperationException e) {
                assumeTrue(false, "cannot make a symbolic link here: " + e);
            }
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e notes.local");
            ITextEditor opened = activeEditorNamed("notes.local");
            expectMessage(opened, "\"notes.local\" [New] " + DanglingLinks.newFileNote(link));
            StyledText target = widgetOf(opened);
            insert(target, "x");

            runCommandLine(target, "w");
            expectFinalError(opened, DanglingLinks.refusal("notes.local", link));
            assertFalse(Files.exists(gone), "nothing written through the link");
            assertTrue(opened.isDirty());

            runCommandLine(target, "w!");
            waitUntil("the link's target written", TIMEOUT_MS, () -> Files.exists(gone));
            assertEquals("x", Files.readString(gone, StandardCharsets.UTF_8));
            assertEquals(List.of(), dialogs);
            closeAll();
        } finally {
            // Closed first, unsaved: an editor left open on a deleted link (a failed assertion
            // above) makes Eclipse ask about the missing file in a dialog that blocks every later test.
            closeAll();
            Files.deleteIfExists(link);
            leave(dir);
        }
    }

    /**
     * A link to a missing file that the workspace lists as an existing file still opens as a new
     * file, and {@code :w!} writes its target, which the workspace file then shows.
     *
     * <p>Why: on Windows Eclipse's file system finds the link itself ({@code FindFirstFile} does not
     * follow it), so a refresh puts the link in the workspace as an existing {@code IFile}, and a
     * text editor reading it, by the workspace file or by its location, shows "File not found"
     * instead of its text. Linux's file system follows the link and never lists it, so the test makes
     * the same state another way: the workspace file is created as a plain file, which is then
     * replaced by the link behind Eclipse's back, with no refresh. Skipped where links cannot be made.
     */
    @Test
    void aLinkToAMissingFileThatTheWorkspaceListsStillOpensAsANewFile(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        IFile listed = project.getFile("listed.local");
        Path link = Path.of(listed.getLocation().toOSString());
        try {
            listed.create(new java.io.ByteArrayInputStream(new byte[0]), true, null);
            Files.delete(link);
            try {
                Files.createSymbolicLink(link, gone);
            } catch (IOException | UnsupportedOperationException e) {
                assumeTrue(false, "cannot make a symbolic link here: " + e);
            }
            assertTrue(listed.exists(), "the workspace lists the link as an existing file, as on Windows");
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e listed.local");
            ITextEditor opened = activeEditorNamed("listed.local");
            expectMessage(opened, "\"listed.local\" [New] " + DanglingLinks.newFileNote(link));
            StyledText target = widgetOf(opened);
            insert(target, "x");

            runCommandLine(target, "w");
            expectFinalError(opened, DanglingLinks.refusal("listed.local", link));
            assertFalse(Files.exists(gone), "nothing written through the link");

            runCommandLine(target, "w!");
            waitUntil("the link's target written", TIMEOUT_MS, () -> Files.exists(gone));
            assertEquals("x", Files.readString(gone, StandardCharsets.UTF_8));
            waitUntil("the editor clean", TIMEOUT_MS, () -> !opened.isDirty());
            assertEquals(listed, opened.getEditorInput().getAdapter(IFile.class),
                    "the editor switched to the workspace file");
            assertEquals("x", fileText("listed.local"), "the workspace file shows the written text");
            assertEquals(List.of(), dialogs);
            closeAll();
        } finally {
            closeAll(); // first, unsaved: see aWriteThroughALinkToAMissingFileNeedsBang
            Files.deleteIfExists(link);
            listed.refreshLocal(IResource.DEPTH_ZERO, null);
            leave(dir);
        }
    }

    /**
     * {@code :wa} leaves a new file that is a link to a missing file unsaved, as {@code :w} does;
     * {@code :wa!} passes its {@code !} on (util/HostCommandRunner) and writes through the link, as
     * {@code :w!} does. Skipped where links cannot be made.
     */
    @Test
    void writeAllThroughALinkToAMissingFileNeedsBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        Path link = Path.of(project.getLocation().toOSString()).resolve("all.local");
        try {
            try {
                Files.createSymbolicLink(link, gone);
            } catch (IOException | UnsupportedOperationException e) {
                assumeTrue(false, "cannot make a symbolic link here: " + e);
            }
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e all.local");
            ITextEditor opened = activeEditorNamed("all.local");
            StyledText target = widgetOf(opened);
            insert(target, "a");

            runCommandLine(target, "wa");
            expectMessage(opened, DanglingLinks.refusal("all.local", link));
            assertFalse(Files.exists(gone), "nothing written through the link");
            assertTrue(opened.isDirty());

            runCommandLine(target, "wa!");
            waitUntil("the link's target written", TIMEOUT_MS, () -> Files.exists(gone));
            assertEquals("a", Files.readString(gone, StandardCharsets.UTF_8));
            assertEquals(List.of(), dialogs);
            closeAll();
        } finally {
            // Closed first, unsaved: an editor left open on a deleted link (a failed assertion
            // above) makes Eclipse ask about the missing file in a dialog that blocks every later test.
            closeAll();
            Files.deleteIfExists(link);
            leave(dir);
        }
    }

    /**
     * {@code :wq} on a new file that is a link to a missing file refuses the write and leaves the
     * editor open, as Vim does after E13 or E212; {@code :wq!} passes its {@code !} on to the save
     * (util/HostCommandRunner), writes through the link and closes. Skipped where links cannot be made.
     */
    @Test
    void wqThroughALinkToAMissingFileNeedsBangAndOtherwiseKeepsTheEditor(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        Path link = Path.of(project.getLocation().toOSString()).resolve("wq.local");
        try {
            try {
                Files.createSymbolicLink(link, gone);
            } catch (IOException | UnsupportedOperationException e) {
                assumeTrue(false, "cannot make a symbolic link here: " + e);
            }
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e wq.local");
            ITextEditor opened = activeEditorNamed("wq.local");
            StyledText target = widgetOf(opened);
            insert(target, "q");

            runCommandLine(target, "wq");
            expectMessage(opened, DanglingLinks.refusal("wq.local", link));
            assertFalse(target.isDisposed(), "the editor stays open");
            assertFalse(Files.exists(gone), "nothing written through the link");

            runCommandLine(target, "wq!");
            waitUntil("the editor to close", TIMEOUT_MS, target::isDisposed);
            assertEquals("q", Files.readString(gone, StandardCharsets.UTF_8));
            assertEquals(List.of(), dialogs);
        } finally {
            // Closed first, unsaved: an editor left open on a deleted link (a failed assertion
            // above) makes Eclipse ask about the missing file in a dialog that blocks every later test.
            closeAll();
            Files.deleteIfExists(link);
            leave(dir);
        }
    }

    @Test
    void aNewFileOutsideTheWorkspaceIsCreatedByWrite(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path outside = dir.resolve("outside-new.txt");
        try {
            runCommandLine(widget, "e " + outside);
            ITextEditor opened = activeEditorNamed("outside-new.txt");
            assertNull(opened.getEditorInput().getAdapter(IFile.class), "not a workspace file");
            insert(widgetOf(opened), "out");
            expectText(opened, "out");

            runCommandLine(widgetOf(opened), "w");

            assertEquals("out", Files.readString(outside, StandardCharsets.UTF_8));
            assertFalse(opened.isDirty());
            closeAll();
        } finally {
            leave(dir);
        }
    }

    /**
     * Outside the workspace, a missing folder also needs {@code ++p}, and it is created with
     * {@code Files.createDirectories}. (If {@code :w} ever fell back to Eclipse's own save here, this
     * test would hang on the native Save As dialog instead of failing.)
     */
    @Test
    void aMissingFolderOutsideTheWorkspaceNeedsPlusPlusP(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path sub = dir.resolve("sub");
        Path outside = sub.resolve("new.txt");
        try {
            runCommandLine(widget, "e " + outside);
            ITextEditor opened = activeEditorNamed("new.txt");
            StyledText target = widgetOf(opened);
            insert(target, "out");
            expectText(opened, "out");

            runCommandLine(target, "w");
            expectFinalError(opened, NewFiles.NO_FOLDER);
            assertFalse(Files.exists(sub), "no folder");
            assertTrue(opened.isDirty());

            runCommandLine(target, "w ++p");
            assertEquals("out", Files.readString(outside, StandardCharsets.UTF_8));
            assertFalse(opened.isDirty());
            closeAll();
        } finally {
            leave(dir);
        }
    }

    /**
     * {@code :w} in an unchanged editor whose file another program moved away writes the editor's
     * text again, as Vim does, outside the workspace and in a project whose workspace still lists the
     * file ({@code :!mv % %.bak}, without a refresh). An empty file, or no file and "written", were
     * the ways the text got lost.
     */
    @Test
    void writeMakesAFileThatWasMovedAwayAgainWithItsText(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path outside = dir.resolve("outside.txt");
        Files.writeString(outside, "one\ntwo\n");
        IFile inside = createFile("inside.txt", "one\ntwo\n");
        List<String> dialogs = closeModalDialogsWhile(widget);
        try {
            for (Path file : List.of(outside, inside.getLocation().toPath())) {
                page().activate(editor);
                waitForAttach(editor, "test.txt");
                String name = file.getFileName().toString();
                runCommandLine(widget, "e " + file);
                ITextEditor opened = activeEditorNamed(name);
                Files.move(file, file.resolveSibling(name + ".bak"));

                runCommandLine(widgetOf(opened), "w");

                expectMessage(opened, "\"" + name + "\" [New] 2L, 8B written");
                assertEquals("one\ntwo\n", Files.readString(file), name + " on disk");
                expectText(opened, "one\ntwo\n");
                assertFalse(opened.isDirty(), name);
            }
            project.refreshLocal(IResource.DEPTH_INFINITE, null);
            settle();
            assertEquals("inside.txt", page().getActiveEditor().getTitle(), "the refresh finds the file, so the editor stays");
            assertEquals(List.of(), dialogs);
            closeAll();
        } finally {
            leave(dir);
        }
    }

    /**
     * The same for an editor with changes, whose file another program deleted: {@code :w} writes them.
     * Eclipse's own save opens Save As there, and with it closed the changes were gone.
     */
    @Test
    void writeMakesADeletedFileAgainFromAChangedEditor() throws Exception {
        IFile file = createFile("gone.txt", "one\ntwo\n");
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e gone.txt");
        ITextEditor opened = activeEditorNamed("gone.txt");
        type(widgetOf(opened), "dd");
        expectText(opened, "two\n");
        Files.delete(file.getLocation().toPath());

        runCommandLine(widgetOf(opened), "w");

        expectMessage(opened, "\"gone.txt\" [New] 1L, 4B written");
        assertEquals("two\n", Files.readString(file.getLocation().toPath()));
        assertFalse(opened.isDirty());
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /**
     * Writes {@code text} to {@code file} as another program would, and dates the write two seconds
     * after the time Eclipse had for the file before it ({@link IFile#getLocalTimeStamp}). Eclipse
     * tells a change on disk by that time alone, and on macOS its native file library keeps it in
     * whole seconds: for a file written at 12:00:02.774 Eclipse has 12:00:02.000, and a write at
     * 12:00:02.955 looks to it like no change. Linux and Windows keep milliseconds. Without the
     * date, the tests would depend on whether the second turned between Eclipse's last write or
     * refresh of the file and this write; a program's change seconds later, the case they mean, is
     * seen on every system.
     */
    private static void anotherProgramWrites(IFile file, String text) throws IOException {
        Path path = file.getLocation().toPath();
        long eclipses = file.getLocalTimeStamp();
        Files.writeString(path, text);
        Files.setLastModifiedTime(path, FileTime.fromMillis(eclipses + 2000));
    }

    /**
     * {@code :w} without {@code !} asks first (Eclipse's Update Conflict), as Vim does; the test closes
     * the question, which is a No: the other program's text stays on disk, and the editor's in the
     * editor, unsaved.
     */
    @Test
    void writeAsksBeforeItGoesOverAnotherProgramsChange() throws Exception {
        IFile file = createFile("asked.txt", "one\ntwo\n");
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e asked.txt");
        ITextEditor opened = activeEditorNamed("asked.txt");
        anotherProgramWrites(file, "of another program\n");

        runCommandLine(widgetOf(opened), "w");

        waitUntil("Eclipse's question", TIMEOUT_MS, () -> !dialogs.isEmpty());
        settle();
        assertEquals(1, dialogs.size(), () -> "one question: " + dialogs);
        assertEquals("of another program\n", Files.readString(file.getLocation().toPath()));
        expectText(opened, "one\ntwo\n");
        assertTrue(opened.isDirty(), "the editor's text is not on disk");
        closeAll();
    }

    /** {@code :w!} in an unchanged editor whose file another program changed writes the editor's text. */
    @Test
    void writeWithBangGoesOverAnotherProgramsChange() throws Exception {
        IFile file = createFile("both.txt", "one\ntwo\n");
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e both.txt");
        ITextEditor opened = activeEditorNamed("both.txt");
        anotherProgramWrites(file, "of another program\n");

        runCommandLine(widgetOf(opened), "w!");

        expectMessage(opened, "\"both.txt\" 2L, 8B written");
        assertEquals("one\ntwo\n", Files.readString(file.getLocation().toPath()));
        expectText(opened, "one\ntwo\n");
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /** The written message counts bytes in the file's encoding: é is 1 byte in ISO-8859-1, 2 in UTF-8. */
    @Test
    void theWrittenMessageCountsBytesInTheFilesEncoding() throws Exception {
        project.setDefaultCharset("ISO-8859-1", null);
        runCommandLine(widget, "e enc.txt");
        ITextEditor opened = activeEditorNamed("enc.txt");
        StyledText target = widgetOf(opened);
        insert(target, "é");
        expectText(opened, "é");

        runCommandLine(target, "w");

        expectMessage(opened, "\"enc.txt\" [New] [noeol] 1L, 1B written");
        try (var in = project.getFile("enc.txt").getContents(true)) {
            assertArrayEquals(new byte[] { (byte) 0xE9 }, in.readAllBytes(), "written in ISO-8859-1");
        }
        closeAll();
    }

    /**
     * The first write uses the encoding Eclipse will read the file in, not only the folder's: an XML
     * file's own header, a type's own ({@code .properties}: ISO-8859-1). Read back wrongly, the next
     * save would have lost the letter.
     */
    @Test
    void theFirstWriteUsesTheEncodingTheTextOrTheTypeGives() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><a>\u00e9</a>";
        for (String[] c : new String[][] { { "ISO-8859-1", "new.xml", xml, "UTF-8" },
                { "UTF-8", "messages_de.properties", "k=\u00fc", "ISO-8859-1" } }) {
            project.setDefaultCharset(c[0], null);
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            runCommandLine(widget, "e " + c[1]);
            ITextEditor opened = activeEditorNamed(c[1]);
            runCommandLine(widgetOf(opened), "call setline(1, '" + c[2] + "')");
            expectText(opened, c[2]);

            runCommandLine(widgetOf(opened), "w");

            waitUntil(c[1] + " in the workspace", TIMEOUT_MS, () -> project.getFile(c[1]).exists());
            expectText(opened, c[2]);
            try (var in = project.getFile(c[1]).getContents(true)) {
                assertArrayEquals(c[2].getBytes(c[3]), in.readAllBytes(), c[1] + " is written in " + c[3]);
            }
        }
        closeAll();
    }

    /** A first write that failed over the encoding the text names leaves nothing behind for the next one. */
    @Test
    void afterAFailedFirstWriteTheTextIsAskedForItsEncodingAgain() throws Exception {
        String wrong = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><a>\u20ac</a>"; // it has no euro sign
        String right = wrong.replace("ISO-8859-1", "UTF-8");
        project.setDefaultCharset("UTF-8", null);
        runCommandLine(widget, "e new.xml");
        ITextEditor opened = activeEditorNamed("new.xml");
        runCommandLine(widgetOf(opened), "call setline(1, '" + wrong + "')");
        expectText(opened, wrong);
        runCommandLine(widgetOf(opened), "w");
        settle();
        assertFalse(project.getFile("new.xml").exists(), "not written");

        runCommandLine(widgetOf(opened), "call setline(1, '" + right + "')");
        expectText(opened, right);
        runCommandLine(widgetOf(opened), "w");

        waitUntil("new.xml in the workspace", TIMEOUT_MS, () -> project.getFile("new.xml").exists());
        expectText(opened, right);
        try (var in = project.getFile("new.xml").getContents(true)) {
            assertArrayEquals(right.getBytes(java.nio.charset.StandardCharsets.UTF_8), in.readAllBytes());
        }
        closeAll();
    }

    /** No editor is registered for this extension: the Text Editor opens, never an outside program. */
    @Test
    void anUnknownExtensionOpensInTheTextEditor() {
        runCommandLine(widget, "e notes.unknownext");
        ITextEditor opened = activeEditorNamed("notes.unknownext");
        assertEquals(NewFiles.TEXT_EDITOR, opened.getSite().getId());
        closeAll();
    }

    @Test
    void wqCreatesTheFileAndClosesTheEditor() {
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e wq.txt");
        ITextEditor opened = activeEditorNamed("wq.txt");

        StyledText target = widgetOf(opened);
        runCommandLine(target, "wq"); // even untouched, as in Vim

        waitUntil("the editor to close", TIMEOUT_MS, () -> target.isDisposed());
        assertTrue(project.getFile("wq.txt").exists());
        assertEquals(List.of(), dialogs);
    }

    @Test
    void zzCreatesAChangedFileAndCloses() {
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e zz.txt");
        ITextEditor opened = activeEditorNamed("zz.txt");
        StyledText target = widgetOf(opened);
        insert(target, "z");

        type(target, "ZZ");

        waitUntil("the editor to close", TIMEOUT_MS, () -> target.isDisposed());
        assertEquals("z", fileText("zz.txt"));
        assertEquals(List.of(), dialogs);
    }

    @Test
    void xOnAnUntouchedNewEditorClosesWithoutCreatingTheFile() {
        runCommandLine(widget, "e x.txt");
        ITextEditor opened = activeEditorNamed("x.txt");

        StyledText target = widgetOf(opened);
        runCommandLine(target, "x");

        waitUntil("the editor to close", TIMEOUT_MS, () -> target.isDisposed());
        assertFalse(project.getFile("x.txt").exists());
    }

    @Test
    void writeAllCreatesNewFilesAndSavesTheOthers() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        document.replace(0, 0, "1");
        settle();
        runCommandLine(widget, "e all.txt");
        ITextEditor opened = activeEditorNamed("all.txt");
        insert(widgetOf(opened), "a");

        runCommandLine(widgetOf(opened), "wa");

        assertEquals("a", fileText("all.txt"));
        assertEquals("1alpha\nbeta\ngamma\n", fileText("test.txt"));
        assertFalse(editor.isDirty());
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /**
     * {@code :wa} creates a new file whose editor is in the background and switches that editor to
     * the workspace file, keeping its Neovim buffer. The document's sync must go with it: before,
     * only an attach made it again, so the {@code :bufdo} below changed Neovim's buffer but not the
     * document, and its {@code update} saved Eclipse's old text.
     */
    @Test
    void aNewFileThatWriteAllCreatedInTheBackgroundStillFollowsNeovim() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        runCommandLine(widget, "e new1.txt");
        ITextEditor first = activeEditorNamed("new1.txt");
        insert(widgetOf(first), "x");
        runCommandLine(widgetOf(first), "e new2.txt");
        ITextEditor second = activeEditorNamed("new2.txt");

        runCommandLine(widgetOf(second), "wa");
        assertEquals("x", fileText("new1.txt"));
        assertEquals(project.getFile("new1.txt"), first.getEditorInput().getAdapter(IFile.class),
                "new1.txt's editor shows the workspace file now");

        session.commandAsync("bufdo %s/x/y/e | update");

        waitUntil("new1.txt saved with Neovim's change", TIMEOUT_MS, () -> "y".equals(fileText("new1.txt")),
                () -> "; it reads " + fileText("new1.txt"));
        expectText(first, "y");
        assertEquals(List.of(), dialogs);
        closeAll();
    }

    /**
     * As in Neovim, {@code ./} is the window's folder (the project root), like a plain name; the
     * file's own folder is {@code %:h}, which Neovim expands. From {@code src/Nested.txt}. And
     * {@code :w name} and {@code :wq name} put their copies at the root alike ({@code :wq name} once
     * wrote beside the file), while {@code :w %:h/name} writes beside it.
     */
    @Test
    void dotSlashIsTheProjectRootAndPercentHIsTheFilesFolder() throws Exception {
        project.getFolder("src").create(true, true, null);
        IFile nested = createFile("src/Nested.txt", "nested\n");
        createFile("Foo.txt", "root\n");
        ITextEditor nestedEditor = (ITextEditor) IDE.openEditor(page(), nested, TEXT_EDITOR, true);
        waitForAttach(nestedEditor, "src/Nested.txt");

        runCommandLine(widgetOf(nestedEditor), "e ./Foo.txt");
        ITextEditor root = activeEditorNamed("Foo.txt");
        assertEquals(project.getFile("Foo.txt"), NewFiles.workspaceFileAt(EditorAttachManager.fileOf(root.getEditorInput())));
        assertEquals("root\n", documentOf(root).get(), "the root's Foo.txt");
        page().activate(nestedEditor);
        waitForAttach(nestedEditor, "src/Nested.txt");

        runCommandLine(widgetOf(nestedEditor), "e %:h/New.txt");
        ITextEditor created = activeEditorNamed("New.txt");
        assertEquals(project.getFile("src/New.txt"), NewFiles.workspaceFileAt(EditorAttachManager.fileOf(created.getEditorInput())));
        assertEquals("", documentOf(created).get(), "a new file beside Nested.txt");

        // :w name (Neovim's write) and :wq name (Eclipse's) put the copy in the same place, the root;
        // %:h/name puts it beside the file
        page().activate(nestedEditor);
        waitForAttach(nestedEditor, "src/Nested.txt");
        runCommandLine(widgetOf(nestedEditor), "w w-copy.txt");
        waitUntil("w-copy.txt at the root", TIMEOUT_MS, () -> project.getFile("w-copy.txt").exists());
        runCommandLine(widgetOf(nestedEditor), "w %:h/beside.txt");
        waitUntil("beside.txt in src", TIMEOUT_MS, () -> project.getFile("src/beside.txt").exists());
        runCommandLine(widgetOf(nestedEditor), "wq wq-copy.txt");
        waitUntil("src/Nested.txt to close", TIMEOUT_MS, () -> page().findEditor(nestedEditor.getEditorInput()) == null);
        assertEquals("nested\n", fileText("wq-copy.txt"), "at the root, as :w puts it");
        assertFalse(project.getFile("src/wq-copy.txt").exists());
        closeAll();
    }

    /**
     * An Eclipse link ({@code IFile.createLink}, kept in {@code .project}) to a file that does not
     * exist, opened by {@code :e}: a new file, whose message names the place, and which {@code :w}
     * creates there only with {@code !}, as through a symbolic link ({@link WritePlace}). After that it
     * is the editor's own file, saved by a plain {@code :w}.
     */
    @Test
    void aWriteThroughAnEclipseLinkToAMissingFileNeedsBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        try {
            link("out.txt", gone);
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e out.txt");
            ITextEditor opened = activeEditorNamed("out.txt");
            expectMessage(opened, "\"out.txt\" [New] " + DanglingLinks.newFileNote(gone.toString()));
            insert(widgetOf(opened), "x");

            runCommandLine(widgetOf(opened), "w");
            expectFinalError(opened, DanglingLinks.refusal("out.txt", gone.toString()));
            assertFalse(Files.exists(gone), "nothing written through the link");
            assertTrue(opened.isDirty());

            runCommandLine(widgetOf(opened), "w!");
            waitUntil("the link's target written", TIMEOUT_MS, () -> Files.exists(gone) && !opened.isDirty());
            assertEquals("x", Files.readString(gone, StandardCharsets.UTF_8));

            insert(widgetOf(opened), "y");
            runCommandLine(widgetOf(opened), "w");
            waitUntil("the second save", TIMEOUT_MS, () -> !opened.isDirty());
            assertEquals(2, Files.readString(gone, StandardCharsets.UTF_8).length());
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /** The same link put there while the first {@code :w} waits for the workspace, as by a {@code git pull}. */
    @Test
    void aLinkMadeWhileTheFirstWriteWaitsIsNotWrittenThrough(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path precious = Files.writeString(dir.resolve("x.txt"), "precious\n");
        try {
            for (String command : List.of("w", "w!")) {
                String name = command.equals("w") ? "one.txt" : "two.txt";
                page().activate(editor);
                waitForAttach(editor, "test.txt");
                runCommandLine(widget, "e " + name);
                ITextEditor opened = activeEditorNamed(name);
                insert(widgetOf(opened), "x");
                SessionProbe.lua(session, "vim.v.errmsg = ''");
                runDuringABuild(widgetOf(opened), command, () -> link(name, precious));
                waitUntil("the refusal of :" + command, TIMEOUT_MS,
                        () -> String.valueOf(SessionProbe.lua(session, "return vim.v.errmsg")).contains(precious.toString()));
                assertEquals("precious\n", Files.readString(precious), command);
                expectText(opened, "x");
                assertTrue(opened.isDirty(), command);
            }
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /** A file made there while the first {@code :w} waits is not written over. */
    @Test
    void aFileMadeWhileTheFirstWriteWaitsNeedsBang() throws Exception {
        runCommandLine(widget, "e made.txt");
        ITextEditor opened = activeEditorNamed("made.txt");
        insert(widgetOf(opened), "x");
        SessionProbe.lua(session, "vim.v.errmsg = ''");
        Path made = project.getLocation().toPath().resolve("made.txt");
        closeModalDialogsWhile(widgetOf(opened)); // Eclipse sees the file too, and asks whether to load it
        runDuringABuild(widgetOf(opened), "w", () -> Files.writeString(made, "precious\n"));
        waitUntil("the refusal", TIMEOUT_MS, () -> String.valueOf(SessionProbe.lua(session, "return vim.v.errmsg"))
                .contains(NewFiles.FILE_EXISTS));
        assertEquals("precious\n", Files.readString(made));
        expectText(opened, "x");
    }

    /**
     * The file made by another program after {@code :e}, behind a linked file and in a linked folder:
     * {@code :w} asks first (Eclipse's Update Conflict), as for any file changed meanwhile, and the
     * question closed is a No. The other program's text stays, and so does the editor's.
     */
    @Test
    void aFileMadeMeanwhileBehindAnEclipseLinkIsNotWrittenOverUnasked(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        try {
            link("out.txt", dir.resolve("gone.txt"));
            project.getFolder("ext").createLink(IPath.fromOSString(dir.toString()), IResource.NONE, null);
            List<String> dialogs = closeModalDialogsWhile(widget);
            for (String name : List.of("out.txt", "new.txt")) {
                page().activate(editor);
                waitForAttach(editor, "test.txt");
                Path real = dir.resolve(name.equals("out.txt") ? "gone.txt" : name);
                runCommandLine(widget, name.equals("out.txt") ? "e out.txt" : "e ext/new.txt");
                ITextEditor opened = activeEditorNamed(name);
                insert(widgetOf(opened), "x");
                Files.writeString(real, "theirs\n");

                dialogs.clear();
                runCommandLine(widgetOf(opened), "w");
                waitUntil("Eclipse's question", TIMEOUT_MS, () -> !dialogs.isEmpty());
                settle();
                assertEquals("theirs\n", Files.readString(real), name);
                expectText(opened, "x");
                assertTrue(opened.isDirty(), name);

                runCommandLine(widgetOf(opened), "w!");
                waitUntil("the write", TIMEOUT_MS, () -> !opened.isDirty());
                assertEquals("x", Files.readString(real), name);
            }
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /**
     * {@code :e} of a new file in a linked folder: {@code :w} makes it in the folder the link names,
     * without {@code !}, and never in a real folder of that name in the project, which Eclipse would not
     * show. Opened again after it was deleted, it is empty (the old file buffer is released).
     */
    @Test
    void aNewFileInALinkedFolderIsMadeWhereTheLinkPoints(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path real = dir.resolve("new.txt");
        try {
            project.getFolder("ext").createLink(IPath.fromOSString(dir.toString()), IResource.NONE, null);
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e ext/new.txt");
            ITextEditor opened = activeEditorNamed("new.txt");
            // EditPath.shown names the file with the system's separators: ext\new.txt on Windows.
            expectMessage(opened, "\"" + Path.of("ext", "new.txt") + "\" [New]");
            insert(widgetOf(opened), "x");
            runCommandLine(widgetOf(opened), "w");
            waitUntil("the file", TIMEOUT_MS, () -> Files.exists(real) && !opened.isDirty(), () -> ": " + errmsg());
            assertEquals("x", Files.readString(real));
            assertEquals(project.getFile("ext/new.txt"), opened.getEditorInput().getAdapter(IFile.class));
            assertFalse(Files.exists(project.getLocation().toPath().resolve("ext")), "no folder made in the project");

            page().closeEditor(opened, false);
            project.getFile("ext/new.txt").delete(true, null);
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            runCommandLine(widget, "e ext/new.txt");
            expectText(activeEditorNamed("new.txt"), "");
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /**
     * A real file can hide under the name of an Eclipse link (a cloned repository can bring both). The
     * editor shows the link's file, so its writes are judged there: refused without {@code !} while the
     * target is missing, and the hidden file stays as it is.
     */
    @Test
    void aFileHiddenUnderAnEclipseLinkIsNotAsked(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        Path hidden = project.getLocation().toPath().resolve("out.txt");
        try {
            link("out.txt", gone);
            Files.writeString(hidden, "hidden\n");
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e out.txt");
            ITextEditor opened = activeEditorNamed("out.txt");
            insert(widgetOf(opened), "x");
            runCommandLine(widgetOf(opened), "w");
            expectFinalError(opened, DanglingLinks.refusal("out.txt", gone.toString()));
            runCommandLine(widgetOf(opened), "w!");
            waitUntil("the link's target", TIMEOUT_MS, () -> Files.exists(gone) && !opened.isDirty());
            assertEquals("x", Files.readString(gone));
            assertEquals("hidden\n", Files.readString(hidden));
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            Files.deleteIfExists(hidden);
            leave(dir);
        }
    }

    /**
     * The link deleted between {@code :e} and the first {@code :w}, as by a {@code git pull}: the name is
     * a plain file of the project's now, and {@code :w} makes that one, as Vim writes a buffer by its
     * name. The link's old target is not made: that would take a {@code !}, and no name leads there.
     */
    @Test
    void aWriteAfterTheLinkIsGoneMakesTheFileOfThatName(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        Path symbolic = project.getLocation().toPath().resolve("sym.txt");
        try {
            link("out.txt", gone);
            link("all.txt", gone);
            project.getFolder("ext").createLink(IPath.fromOSString(dir.toString()), IResource.NONE, null);
            List<String> dialogs = closeModalDialogsWhile(widget);

            ITextEditor file = newFileWithAnX("out.txt", "out.txt");
            project.getFile("out.txt").delete(IResource.NONE, null);
            runCommandLine(widgetOf(file), "w");
            expectWrittenInTheProject(file, "out.txt");
            insert(widgetOf(file), "y");
            runCommandLine(widgetOf(file), "w");
            waitUntil("the second save", TIMEOUT_MS, () -> !file.isDirty(), () -> ": " + errmsg());
            assertEquals(2, fileText("out.txt").length());

            ITextEditor all = newFileWithAnX("all.txt", "all.txt");
            project.getFile("all.txt").delete(IResource.NONE, null);
            runCommandLine(widgetOf(all), "wa");
            expectWrittenInTheProject(all, "all.txt");

            ITextEditor inFolder = newFileWithAnX("ext/new.txt", "new.txt");
            project.getFolder("ext").delete(IResource.NONE, null);
            runCommandLine(widgetOf(inFolder), "w");
            expectFinalError(inFolder, NewFiles.NO_FOLDER);
            runCommandLine(widgetOf(inFolder), "w ++p");
            expectWrittenInTheProject(inFolder, "ext/new.txt");
            assertFalse(Files.exists(dir.resolve("new.txt")));

            if (canLink(symbolic, gone)) {
                ITextEditor sym = newFileWithAnX("sym.txt", "sym.txt");
                Files.delete(symbolic);
                runCommandLine(widgetOf(sym), "w");
                expectWrittenInTheProject(sym, "sym.txt");
            }
            assertFalse(Files.exists(gone), "nothing written at the links' old target");
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /**
     * As above with a real file at the name now: it is not the editor's, so it needs {@code !} (E13). Eclipse's own save asked for a name in a Save As dialog.
     */
    @Test
    void aFileWhereTheLinkWasIsOverwrittenOnlyWithBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path pulled = project.getLocation().toPath().resolve("out.txt");
        try {
            link("out.txt", dir.resolve("gone.txt"));
            List<String> dialogs = closeModalDialogsWhile(widget);

            ITextEditor real = newFileWithAnX("out.txt", "out.txt");
            project.getFile("out.txt").delete(IResource.NONE, null);
            Files.writeString(pulled, "pulled\n");
            runCommandLine(widgetOf(real), "w");
            expectFinalError(real, NewFiles.FILE_EXISTS);
            assertEquals("pulled\n", Files.readString(pulled));
            assertTrue(real.isDirty());
            runCommandLine(widgetOf(real), "w!");
            expectWrittenInTheProject(real, "out.txt");
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /**
     * The name leads to another place by the first {@code :w}: the link was changed, or a plain new file's
     * name became a link. The user saw the old place, and gave the {@code !} for it, so nothing is written,
     * at the old place, the new one or in the project, and the message names the new one.
     */
    @Test
    void aWriteIsRefusedWhenTheNameLeadsToAnotherPlace(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path there = Files.writeString(dir.resolve("there.txt"), "precious\n");
        Path missing = dir.resolve("missing.txt");
        Path symbolic = project.getLocation().toPath().resolve("sym.txt");
        try {
            List<String> dialogs = closeModalDialogsWhile(widget);
            for (Path target : List.of(there, missing)) {
                link("out.txt", dir.resolve("gone.txt"));
                ITextEditor linked = newFileWithAnX("out.txt", "out.txt");
                ITextEditor plain = newFileWithAnX("plain.txt", "plain.txt");
                for (String name : List.of("out.txt", "plain.txt")) {
                    project.getFile(name).createLink(IPath.fromOSString(target.toString()),
                            IResource.REPLACE | IResource.ALLOW_MISSING_LOCAL, null);
                }
                expectLeadsElsewhere(linked, "out.txt", target);
                expectLeadsElsewhere(plain, "plain.txt", target);
                assertFalse(Files.exists(project.getLocation().toPath().resolve("plain.txt")), "no hidden file");
                page().closeEditor(linked, false);
                page().closeEditor(plain, false);
                for (String name : List.of("out.txt", "plain.txt")) {
                    project.getFile(name).delete(IResource.NONE, null);
                }
            }
            link("out.txt", dir.resolve("gone.txt"));
            ITextEditor linked = newFileWithAnX("out.txt", "out.txt");
            ITextEditor plain = newFileWithAnX("plain.txt", "plain.txt");
            for (String name : List.of("out.txt", "plain.txt")) {
                project.getFile(name).createLink(URI.create("NO_SUCH_VARIABLE/x.txt"),
                        IResource.REPLACE | IResource.ALLOW_MISSING_LOCAL, null);
            }
            expectLeadsElsewhere(linked, "out.txt", "NO_SUCH_VARIABLE/x.txt");
            expectLeadsElsewhere(plain, "plain.txt", "NO_SUCH_VARIABLE/x.txt");
            page().closeEditor(linked, false);
            page().closeEditor(plain, false);
            project.getFile("out.txt").delete(IResource.NONE, null);

            // The link is the same one, but its target has become a link itself.
            Path between = dir.resolve("between.txt");
            link("out.txt", between);
            ITextEditor chained = newFileWithAnX("out.txt", "out.txt");
            if (canLink(between, there)) {
                expectLeadsElsewhere(chained, "out.txt", there);
            }
            if (canLink(symbolic, dir.resolve("gone.txt"))) {
                ITextEditor sym = newFileWithAnX("sym.txt", "sym.txt");
                Files.delete(symbolic);
                Files.createSymbolicLink(symbolic, there);
                expectLeadsElsewhere(sym, "sym.txt", there);
            }
            assertEquals("precious\n", Files.readString(there));
            assertFalse(Files.exists(missing) || Files.exists(dir.resolve("gone.txt")));
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            Files.deleteIfExists(symbolic);
            leave(dir);
        }
    }

    private void expectLeadsElsewhere(ITextEditor opened, String name, Object target) {
        page().activate(opened);
        waitForAttach(opened, name);
        for (String command : List.of("w", "w!")) {
            SessionProbe.lua(session, "vim.v.errmsg = ''");
            runCommandLine(widgetOf(opened), command);
            expectFinalError(opened, "E212: Can't open file for writing: \"" + name + "\" leads to " + target
                    + " since it was opened; write it under another name (:w name)");
            assertTrue(opened.isDirty(), command);
        }
    }

    /**
     * Two editors on the document cannot move to another file one by one, so the write is refused, with
     * the place the name leads to now, and both keep the text.
     */
    @Test
    void aWriteAfterTheLinkIsGoneIsRefusedInOneOfTwoEditors(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        try {
            link("out.txt", gone);
            ITextEditor first = newFileWithAnX("out.txt", "out.txt");
            NewFiles.open(page(), project.getLocation().toPath().resolve("out.txt"), "out.txt", IWorkbenchPage.MATCH_NONE);
            ITextEditor second = activeEditorNamed("out.txt");
            assertTrue(second != first, "a second editor");
            project.getFile("out.txt").delete(IResource.NONE, null);
            runCommandLine(widgetOf(second), "w!");
            expectFinalError(second, "E212: Can't open file for writing: \"out.txt\" leads to "
                    + project.getLocation().toPath().toRealPath().resolve("out.txt") + " since it was opened; write it under another name (:w name)");
            assertFalse(Files.exists(gone) || project.getFile("out.txt").exists());
            assertTrue(first.isDirty() && second.isDirty());
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /** {@code :e name} from the test file, and an {@code x} typed into the new file's editor. */
    private ITextEditor newFileWithAnX(String name, String title) {
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        runCommandLine(widget, "e " + name);
        ITextEditor opened = activeEditorNamed(title);
        insert(widgetOf(opened), "x");
        return opened;
    }

    private void expectWrittenInTheProject(ITextEditor written, String name) {
        IFile file = project.getFile(name);
        waitUntil(name + " written", TIMEOUT_MS, () -> file.exists() && !written.isDirty(), () -> ": " + errmsg());
        assertEquals("x", fileText(name));
        assertEquals(file, written.getEditorInput().getAdapter(IFile.class), "the editor shows it");
    }

    private static boolean canLink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            return false; // Windows without the right to
        }
    }

    /** {@code :wa} and {@code :wq} keep the rule of {@code :w} at an Eclipse link to a missing file; {@code :wq!} writes. */
    @Test
    void writeAllAndWriteQuitThroughAnEclipseLinkNeedBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        try {
            link("out.txt", gone);
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e out.txt");
            ITextEditor opened = activeEditorNamed("out.txt");
            insert(widgetOf(opened), "x");
            for (String command : List.of("wa", "wq")) {
                runCommandLine(widgetOf(opened), command);
                expectShown(DanglingLinks.refusal("out.txt", gone.toString()));
                settle();
                assertFalse(Files.exists(gone), command);
                assertTrue(opened.isDirty() && page().isPartVisible(opened), command + " keeps the editor");
            }
            runCommandLine(widgetOf(opened), "wq!");
            waitUntil("the editor to close", TIMEOUT_MS, () -> page().findEditor(opened.getEditorInput()) == null
                    && Files.exists(gone));
            assertEquals("x", Files.readString(gone));
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /**
     * An Eclipse link to a device is no file to open, as a symbolic link to one is not: a read of
     * {@code /dev/zero} never ends. Skipped where there is no such device (Windows).
     */
    @Test
    void anEclipseLinkToADeviceIsNotOpened() throws Exception {
        Path device = Path.of("/dev/null");
        assumeTrue(Files.exists(device), "no " + device + " here");
        link("out.txt", device);
        for (String command : List.of("e out.txt", "split out.txt")) {
            SessionProbe.lua(session, "vim.v.errmsg = ''");
            runCommandLine(widget, command);
            waitUntil("the refusal of :" + command, TIMEOUT_MS, () -> errmsg().contains("is not a file"), () -> ": " + errmsg());
            assertEquals(editor, page().getActiveEditor(), command);
        }
    }

    private void link(String name, Path target) throws Exception {
        project.getFile(name).createLink(IPath.fromOSString(target.toString()), IResource.ALLOW_MISSING_LOCAL, null);
    }

    /**
     * Two editors on such a file (a split) stay on the link's target after the first write: the second
     * {@code :w} saves it as any file of theirs, with no {@code !}.
     */
    @Test
    void aSplitOnAnEclipseLinksNewFileSavesItAgain(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        try {
            link("out.txt", gone);
            List<String> dialogs = closeModalDialogsWhile(widget);
            runCommandLine(widget, "e out.txt");
            ITextEditor opened = activeEditorNamed("out.txt");
            runCommandLine(widgetOf(opened), "split");
            waitUntil("the split", TIMEOUT_MS, () -> page().getActiveEditor() != opened
                    && "out.txt".equals(page().getActiveEditor().getTitle()));
            ITextEditor second = (ITextEditor) page().getActiveEditor();
            waitForAttach(second, "out.txt");
            insert(widgetOf(second), "x");
            runCommandLine(widgetOf(second), "w!");
            waitUntil("the first save", TIMEOUT_MS, () -> Files.exists(gone) && !second.isDirty());

            insert(widgetOf(second), "y");
            runCommandLine(widgetOf(second), "w");
            waitUntil("the second save", TIMEOUT_MS, () -> !second.isDirty());
            assertEquals(2, Files.readString(gone, StandardCharsets.UTF_8).length());
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            leave(dir);
        }
    }

    /** {@code :e} and {@code :split} of a linked file that exists open it as the project's file, not as a new one. */
    @Test
    void anExistingFileBehindAnEclipseLinkIsNotNew(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path outside = Files.writeString(dir.resolve("x.txt"), "there\n");
        IFile linked = project.getFile("out.txt");
        try {
            linked.createLink(IPath.fromOSString(outside.toString()), IResource.NONE, null);
            List<String> dialogs = closeModalDialogsWhile(widget);
            for (String command : List.of("e out.txt", "split out.txt")) {
                page().activate(editor);
                waitForAttach(editor, "test.txt");
                runCommandLine(widget, command);
                ITextEditor opened = activeEditorNamed("out.txt");
                assertEquals(linked, opened.getEditorInput().getAdapter(IFile.class), command);
                assertEquals("there\n", documentOf(opened).get(), command);
            }
            assertEquals(List.of(), dialogs);
        } finally {
            closeAll();
            leave(dir);
        }
    }
}
