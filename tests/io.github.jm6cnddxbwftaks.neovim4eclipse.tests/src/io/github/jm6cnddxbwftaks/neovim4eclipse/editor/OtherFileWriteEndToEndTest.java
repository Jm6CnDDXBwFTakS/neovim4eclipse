// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IStorage;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IPageLayout;
import org.eclipse.ui.IPersistableElement;
import org.eclipse.ui.IStorageEditorInput;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.ISetSelectionTarget;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;

/**
 * Writes to a file other than the editor's: {@code :w name}
 * writes a copy, {@code :2,3w name} some lines, {@code :w >> name} adds them to a file, as in Vim,
 * {@code :saveas name} is Eclipse's Save As without the dialog, and {@code :wq name} writes the copy
 * before closing. The editor's file is {@code test.txt}, {@code "alpha\nbeta\ngamma\n"};
 * each test makes it {@code "lpha\n..."} first ({@code 0x}), so the copy is told from the file.
 *
 * <p>Error checks come last in a test: Neovim shows an error of the write hook in two lines, in
 * ui2's message window.
 */
class OtherFileWriteEndToEndTest extends EndToEndTestBase {

    private static final String CHANGED = "lpha\nbeta\ngamma\n";

    /**
     * Closes the other editors a test opened, before the base class deletes the project: an editor
     * left open on a deleted file asks about it ("File Changed") when next activated, which would
     * block the next test class.
     */
    @AfterEach
    void closeTheOtherEditors() {
        page().closeAllEditors(false);
        editor = null;
    }

    private void change() {
        type(widget, "0x");
        expectText(CHANGED);
    }

    private String errmsg() {
        AtomicReference<String> answer = new AtomicReference<>();
        session.evalAsync("v:errmsg", answer::set);
        waitUntil("v:errmsg", TIMEOUT_MS, () -> answer.get() != null);
        return answer.get();
    }

    /** Waits until Neovim shows {@code expected} in its line (ui2, {@link #expectShown}). */
    private void expectMessage(String expected) {
        expectShown(expected);
    }

    private void backToTheTestFile() {
        page().activate(editor);
        waitForAttach(editor, "test.txt");
    }

    /**
     * A write to a name the file system cannot hold gets Vim's E212 for that name, not "Eclipse could
     * not save" the editor's own file. On Windows {@code :w a<b.txt} is such a name; a NUL byte is one
     * everywhere, so the test asks for the write as Neovim's write hook does
     * (DOCUMENT_BUFFER_MODULE's {@code eclipse_write} request), with a NUL in the name.
     */
    @Test
    void aWriteToANameTheFileSystemCannotHoldIsE212() throws Exception {
        List<String> before = memberNames();
        AtomicReference<String> answer = new AtomicReference<>();
        session.evalAsync("luaeval('vim.rpcrequest(vim.g.neovim4eclipse_channel, \"eclipse_write\", "
                + "vim.api.nvim_get_current_buf(), \"\", \"copy\", \"a\\0b.txt\", 0, 0, false)[1]')", answer::set);

        waitUntil("Eclipse's answer", TIMEOUT_MS, () -> answer.get() != null);
        assertTrue(answer.get().startsWith("E212: Can't open file for writing"), answer.get());
        assertEquals(before, memberNames(), "no file was written");
    }

    /** The names of the test project's files and folders, sorted. */
    private List<String> memberNames() throws Exception {
        project.refreshLocal(IResource.DEPTH_ONE, null);
        return Arrays.stream(project.members()).map(IResource::getName).sorted().toList();
    }

    /**
     * After {@code :sav} Neovim shows the buffer by the name as typed, and keeps it when the folder
     * changes: the editor's own write stays its own, and the file of that name in the other folder is
     * left alone.
     */
    @Test
    void theEditorsOwnWriteAfterSaveasStaysItsOwnInAnotherFolder() throws Exception {
        project.getFolder("b").create(true, true, null);
        IFile other = createFile("b/saved.txt", "precious\n");
        runCommandLine(widget, "sav saved.txt");
        waitUntil("the editor on saved.txt", TIMEOUT_MS, () -> project.getFile("saved.txt").equals(
                page().getActiveEditor().getEditorInput().getAdapter(IFile.class)));
        settle();
        assertEquals("saved.txt", SessionProbe.lua(session, "return vim.fn.bufname()"), "the name shown is relative");
        SessionProbe.lua(session, "vim.cmd.lcd('b')");
        try {
            change();
            runCommandLine(widget, "w");
            waitUntil("the editor saved", TIMEOUT_MS, () -> !editor.isDirty());
            assertEquals(CHANGED, fileText("saved.txt"));
            assertEquals("precious\n", fileText("b/saved.txt"), other + " is another file");
        } finally {
            SessionProbe.lua(session, "vim.cmd.lcd('..')");
        }
    }

    /**
     * A write to a name that begins with ~ is refused where Neovim takes such a name for absolute and
     * gives no folder with it (Linux, macOS). Where not (Windows), it is a copy in the project, as any
     * name's. Which of the two, Neovim is asked.
     */
    @Test
    void aWriteToANameThatBeginsWithATildeIsRefusedWhereNeovimGivesNoFolder() throws Exception {
        boolean absolute = (Boolean) SessionProbe.lua(session, "return vim.fn.isabsolutepath('~copy.txt') == 1");
        List<String> before = memberNames();
        change();
        try {
            runCommandLine(widget, "w ~copy.txt");
            if (absolute) {
                waitUntil("the write refused", TIMEOUT_MS,
                        () -> String.valueOf(SessionProbe.lua(session, "return vim.v.errmsg")).contains("type ./~copy.txt"));
                assertEquals(before, memberNames(), "nothing was written");
            } else {
                IFile copy = project.getFile("~copy.txt"); // removed with the project, after the test
                waitUntil("the copy in the project", TIMEOUT_MS, copy::exists);
                assertEquals(CHANGED, fileText("~copy.txt"));
                assertEquals("alpha\nbeta\ngamma\n", fileText("test.txt"), "the editor's file is untouched");
                assertTrue(editor.isDirty(), "the editor's changes are still unsaved");
            }
            assertFalse(Files.exists(Path.of("~copy.txt")), "nothing in Eclipse's own folder");
        } finally {
            // Neither refused nor given its folder, it lands in Eclipse's own: this module's, in the checkout.
            Files.deleteIfExists(Path.of("~copy.txt"));
        }
    }

    /** A file whose name begins with ~ is one of the project, as in Neovim, not one by the home folder. */
    @Test
    void aNameThatBeginsWithATildeIsAFileOfTheProject() throws Exception {
        runCommandLine(widget, "w ./~copy.txt");
        waitUntil("the copy in the project", TIMEOUT_MS, () -> project.getFile("~copy.txt").exists());
        assertEquals("alpha\nbeta\ngamma\n", fileText("~copy.txt"));

        runCommandLine(widget, "e ~copy.txt");
        waitUntil("its editor", TIMEOUT_MS, () -> page().getActiveEditor() != null
                && page().getActiveEditor().getEditorInput().getAdapter(IFile.class) instanceof IFile file
                && file.equals(project.getFile("~copy.txt")));
        page().closeEditor(page().getActiveEditor(), false);
    }

    @Test
    void aWriteUnderAnotherNameIsACopyAndTheEditorKeepsItsChanges() {
        List<String> dialogs = closeModalDialogsWhile(widget);
        change();
        runCommandLine(widget, "w copy.txt");

        expectMessage("\"copy.txt\" [New] 3L, 16B written");
        IFile copy = project.getFile("copy.txt");
        assertTrue(copy.exists() && copy.isSynchronized(IResource.DEPTH_ZERO), "a workspace file, known at once");
        assertEquals(CHANGED, fileText("copy.txt"));
        assertEquals("alpha\nbeta\ngamma\n", fileText("test.txt"), "the editor's file is untouched");
        assertTrue(editor.isDirty(), "the editor's changes are still unsaved, as in Vim");
        assertEquals("test.txt", editor.getTitle());

        runCommandLine(widget, "w"); // still a save of the editor's own file
        // The save goes through Eclipse a moment after Enter: wait for it, as for every outcome
        // (it failed on Windows pinned to one core when read at once).
        waitUntil("test.txt saved", TIMEOUT_MS, () -> !editor.isDirty() && CHANGED.equals(fileText("test.txt")),
                () -> "; it reads " + fileText("test.txt").replace("\n", "\\n") + ", dirty " + editor.isDirty());
        assertEquals(List.of(), dialogs);
    }

    /**
     * An editor Neovim has not been attached to has no Neovim buffer, so Neovim writes to its file
     * and Eclipse decides. (With a buffer, Neovim refuses first: see the next test.)
     */
    @Test
    void aCopyOverAFileOpenWithoutChangesReloadsItsEditor() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        ITextEditor other = openInTheBackground(createFile("other.txt", "other\n"));
        change();
        runCommandLine(widget, "w! other.txt");

        expectMessage("\"other.txt\" 3L, 16B written");
        assertEquals(CHANGED, fileText("other.txt"));
        expectText(other, CHANGED);
        assertFalse(other.isDirty());
        page().activate(other);
        waitForAttach(other, "other.txt");
        assertEquals(List.of(), dialogs, "no File Changed");
    }

    @Test
    void aCopyNeverGoesOverUnsavedChangesInAnotherEditor() throws Exception {
        ITextEditor other = openInTheBackground(createFile("unsaved.txt", "unsaved\n"));
        documentOf(other).replace(0, 1, ""); // unsaved changes, made without Neovim
        assertTrue(other.isDirty());
        change();
        runCommandLine(widget, "w! unsaved.txt");

        waitUntil("the refusal", TIMEOUT_MS, () -> errmsg().contains("has unsaved changes"), () -> ": " + errmsg());
        assertEquals("\"unsaved.txt\" has unsaved changes in an Eclipse editor; save or close it first", errmsg());
        assertEquals("unsaved\n", fileText("unsaved.txt"));
        assertEquals("nsaved\n", documentOf(other).get());
        assertTrue(editor.isDirty());
    }

    /**
     * {@code :w} to a file outside the workspace writes it there and leaves the editor as it was.
     * The folder is a JUnit {@code @TempDir}, deleted after the test. A copy does not move Neovim's
     * working folder, so nothing works there when JUnit deletes it.
     */
    @Test
    void aCopyOutsideTheWorkspaceGoesToDisk(@TempDir Path folder) throws Exception {
        Path out = folder.resolve("out.txt");
        change();
        runCommandLine(widget, "w " + out);

        expectMessage("\"out.txt\" [New] 3L, 16B written");
        assertEquals(CHANGED, Files.readString(out));
        assertTrue(editor.isDirty());
    }

    /**
     * {@code ++ff=dos} gives what is written those line endings: a copy, some lines, lines appended. The editor's
     * own text keeps its own, but in its own file, which then has them for good (Vim's next {@code :w} would
     * turn it back). {@code :wq} is Neovim's write too.
     */
    @Test
    void plusPlusFfGivesTheWrittenLinesTheirLineEnds() throws Exception {
        ITextEditor opened = openFile("ff.txt", "a\nb\n");
        IDocument text = documentOf(opened);
        StyledText target = widgetOf(opened);
        runCommandLine(target, "w ++ff=dos copy.txt");
        expectOnDisk("copy.txt", "a\r\nb\r\n");
        runCommandLine(target, "2w ++fileformat=mac part.txt");
        expectOnDisk("part.txt", "b\r");
        runCommandLine(target, "1w ++ff=unix >> copy.txt");
        expectOnDisk("copy.txt", "a\r\nb\r\na\n");
        assertEquals("a\nb\n", text.get());
        assertFalse(opened.isDirty(), "the editor's text is as it was");

        runCommandLine(target, "w ++ff=dos");
        expectOnDisk("ff.txt", "a\r\nb\r\n");
        waitUntil("saved", TIMEOUT_MS, () -> !opened.isDirty() && "a\r\nb\r\n".equals(text.get()));
        runCommandLine(target, "w");
        settle();
        expectOnDisk("ff.txt", "a\r\nb\r\n");
        runCommandLine(target, "saveas ++ff=unix moved.txt");
        expectOnDisk("moved.txt", "a\nb\n");
        waitUntil("the editor shows it", TIMEOUT_MS, () -> "moved.txt".equals(opened.getEditorInput().getName()));
        expectOnDisk("ff.txt", "a\r\nb\r\n");
        settle();
        runCommandLine(widgetOf(opened), "wq ++ff=dos");
        expectOnDisk("moved.txt", "a\r\nb\r\n");
        expectClosed(opened);
        backToTheTestFile();
    }

    /**
     * A refused {@code :saveas ++ff=dos} leaves the open text as it was. One that is written, but cannot move the
     * editor since a clone shows its document, does too: the editors stay on their file.
     */
    @Test
    void saveasPlusPlusFfConvertsOnlyWhatMoves() throws Exception {
        ITextEditor opened = openFile("ffs.txt", "a\nb\n");
        IDocument text = documentOf(opened);
        runCommandLine(widgetOf(opened), "saveas ++ff=dos nofolder/x.txt");
        waitUntil("the refusal", TIMEOUT_MS, () -> errmsg().contains("E212"), () -> ": " + errmsg());
        assertEquals("a\nb\n", text.get());
        assertFalse(opened.isDirty());

        runCommand("org.eclipse.ui.window.newEditor"); // Window › Editor › Clone
        ITextEditor clone = (ITextEditor) page().getActiveEditor();
        waitForAttach(clone, "the clone");
        runCommandLine(widgetOf(clone), "saveas ++ff=dos new.txt");
        expectOnDisk("new.txt", "a\r\nb\r\n");
        waitUntil("why it stays", TIMEOUT_MS, () -> errmsg().contains("so this one stays on ffs.txt"), () -> ": " + errmsg());
        assertEquals("a\nb\n", text.get());
        assertFalse(clone.isDirty());
        page().closeEditor(clone, false);
        backToTheTestFile();
    }

    private void expectOnDisk(String name, String expected) {
        waitUntil(name + " on disk", TIMEOUT_MS, () -> {
            try {
                return expected.equals(Files.readString(project.getLocation().toFile().toPath().resolve(name)));
            } catch (IOException e) {
                return false; // not written yet
            }
        });
    }

    @Test
    void aCopyIsInTheEditorsEncoding() throws Exception {
        IFile latin = createFile("latin.txt", "");
        latin.setCharset("ISO-8859-1", null);
        latin.setContents(new ByteArrayInputStream("café\n".getBytes(StandardCharsets.ISO_8859_1)), true, false, null);
        ITextEditor opened = openExisting(latin);
        runCommandLine(widgetOf(opened), "w latin-copy.txt");

        waitUntil("the copy", TIMEOUT_MS, () -> project.getFile("latin-copy.txt").exists());
        IFile copy = project.getFile("latin-copy.txt");
        assertEquals("ISO-8859-1", copy.getCharset(), "set on the new file, so Eclipse reads it back right");
        try (var in = copy.getContents()) {
            assertArrayEquals("café\n".getBytes(StandardCharsets.ISO_8859_1), in.readAllBytes());
        }
        expectShown("\"latin-copy.txt\" [New] 1L, 5B written");
    }

    /**
     * A copy whose file type has an encoding of its own ({@code .properties}: ISO-8859-1) reads back
     * as written, a new one and one written over; plain ASCII text needs no setting for it.
     */
    @Test
    void aCopyReadsBackAsWrittenWhateverItsTypesEncodingIs() throws Exception {
        project.setDefaultCharset("UTF-8", null);
        ITextEditor opened = openExisting(createFile("u.txt", "k=\u00fc\n"));
        createFile("old.properties", "a=1\n");
        for (String name : List.of("copy.properties", "old.properties")) {
            runCommandLine(widgetOf(opened), "w! " + name);
            IFile copy = project.getFile(name);
            waitUntil(name, TIMEOUT_MS, () -> copy.exists() && copy.getLocation().toFile().length() == 5);
            assertEquals("UTF-8", copy.getCharset(), name);
        }
        ITextEditor plain = openExisting(createFile("plain.txt", "k=v\n"));
        runCommandLine(widgetOf(plain), "w plain.properties");
        waitUntil("the copy", TIMEOUT_MS, () -> project.getFile("plain.properties").exists());
        assertEquals("ISO-8859-1", project.getFile("plain.properties").getCharset(), "the type's own, not set");
    }

    /** A text that names an encoding nobody has is written all the same, and Eclipse gets one that reads it. */
    @Test
    void aCopyThatNamesAnUnknownEncodingIsWritten() throws Exception {
        ITextEditor opened = openExisting(createFile("x.txt", "<?xml version=\"1.0\" encoding=\"nonsense\"?>\n<a/>\n"));
        String encoding = project.getFile("x.txt").getCharset();
        runCommandLine(widgetOf(opened), "w copy.xml");
        expectShown("\"copy.xml\" [New] 2L, 47B written");
        assertEquals(encoding, project.getFile("copy.xml").getCharset());
    }

    /** A character the encoding cannot hold: nothing is written, appended or made, and the editor stays. */
    @Test
    void aCopyThatWouldLoseACharacterIsNotWritten() throws Exception {
        IFile latin = createFile("latin.txt", "");
        latin.setCharset("ISO-8859-1", null);
        latin.setContents(new ByteArrayInputStream("one\ntwo\n".getBytes(StandardCharsets.ISO_8859_1)), true, false, null);
        createFile("there.txt", "there\n");
        ITextEditor opened = openExisting(latin);
        documentOf(opened).replace(4, 0, "\u20ac");
        settle();
        for (String command : List.of("w copy.txt", "wq! copy.txt", "w! there.txt", "w >> there.txt", "2,2w! there.txt",
                "w ++p sub/copy.txt")) {
            SessionProbe.lua(session, "vim.v.errmsg = ''");
            runCommandLine(widgetOf(opened), command);
            waitUntil("the refusal of " + command, TIMEOUT_MS, () -> errmsg().contains("E513"), () -> ": " + errmsg());
            assertTrue(errmsg().endsWith("E513: Write error: \"\u20ac\" in line 2 cannot be written in ISO-8859-1; "
                    + "nothing was written"), command + ": " + errmsg());
            settle();
            assertTrue(opened.isDirty(), command + " leaves the editor as it was");
            assertEquals("there\n", fileText("there.txt"), command);
            assertFalse(project.getFile("copy.txt").exists(), command);
            assertFalse(project.getFolder("sub").exists(), command);
        }
        runCommandLine(widgetOf(opened), "1,1w part.txt"); // the lines written all fit
        waitUntil("the lines that fit", TIMEOUT_MS, () -> project.getFile("part.txt").exists());
        assertEquals("one\n", fileText("part.txt"));
    }

    /**
     * Windows has no file whose name ends in a tab: a command that names one is refused, and the file
     * without the tab is left alone ({@code :wq! note\<Tab>} wrote over {@code note}). A typed tab is
     * Ctrl-V Tab, with a backslash before it.
     */
    @Test
    void onWindowsANameThatEndsInATabIsNotTheFileWithoutIt() throws Exception {
        assumeTrue(FilePaths.Platform.current().windows(), "elsewhere a name may end in a tab");
        createFile("note", "precious\n");
        change();
        List<String> before = memberNames();
        // Each with a part of its refusal: :file has another for an editor with unsaved changes.
        // :wq! and :x! are Neovim's :w! then :q, so they meet :w!'s own refusal, and the editor stays.
        for (List<String> refused : List.of(List.of("w! note", "E212"), List.of("wq! note", "E212"),
                List.of("x! note", "E212"), List.of("e note", "Can't find file"),
                List.of("sp note", "Can't find file"), List.of("file fresh", "no such name"),
                List.of("e fresh", "Can't find file"))) {
            String command = refused.get(0);
            SessionProbe.lua(session, "vim.v.errmsg = ''");
            session.inputAsync(":" + command + "\\<C-v><Tab><CR>");
            waitUntil("the refusal of " + command, TIMEOUT_MS, () -> errmsg().contains(refused.get(1)), () -> ": " + errmsg());
            settle();
            assertEquals("precious\n", fileText("note"), command);
            assertEquals(before, memberNames(), command);
            assertEquals(1, page().getEditorReferences().length, command + " opened or closed no editor");
            assertTrue(editor.isDirty(), command + " leaves the editor as it was");
        }
    }

    /**
     * Opens {@code file} with Neovim kept away from it, so it has no Neovim buffer, as an editor not
     * shown since Neovim started. (Any editor Neovim was attached to has one, and Neovim then refuses
     * a write to its file itself, E139.)
     */
    private ITextEditor openInTheBackground(IFile file) throws Exception {
        EditorAttachManager manager = EditorAttachManager.getInstance();
        ITextEditor opened;
        manager.setAutoAttach(false);
        try {
            opened = (ITextEditor) IDE.openEditor(page(), file, TEXT_EDITOR, false);
            settle();
        } finally {
            manager.setAutoAttach(true);
        }
        backToTheTestFile();
        AtomicReference<String> exists = new AtomicReference<>();
        session.evalAsync("bufexists('" + file.getLocation() + "')", exists::set);
        waitUntil("bufexists()", TIMEOUT_MS, () -> exists.get() != null);
        assertEquals("0", exists.get(), "no Neovim buffer for " + file.getName());
        return opened;
    }

    /** Opens {@code file}, already made, and waits until Neovim is attached to it. */
    private ITextEditor openExisting(IFile file) throws Exception {
        ITextEditor opened = (ITextEditor) IDE.openEditor(page(), file, TEXT_EDITOR, true);
        waitForAttach(opened, file.getName());
        return opened;
    }

    @Test
    void aCopyIntoAMissingFolderNeedsPlusPlusP() {
        change();
        runCommandLine(widget, "w ++p sub/deeper/copy.txt");
        expectMessage("\"copy.txt\" [New] 3L, 16B written");
        assertEquals(CHANGED, fileText("sub/deeper/copy.txt"));

        runCommandLine(widget, "w other/copy.txt");
        waitUntil("E212", TIMEOUT_MS, () -> errmsg().startsWith("E212"), () -> ": " + errmsg());
        assertFalse(project.getFolder("other").exists());
    }

    /** A folder made outside Eclipse ({@code :!mkdir docs}) is there for {@code :w} and {@code :file}. */
    @Test
    void aFolderMadeOutsideEclipseIsThereForAWriteAndARename() throws Exception {
        Path root = project.getLocation().toPath();
        Files.createDirectories(root.resolve("d1/sub"));
        Files.createDirectories(root.resolve("d2"));
        runCommandLine(widget, "w d1/sub/copy.txt");
        waitUntil("the copy", TIMEOUT_MS, () -> project.getFile("d1/sub/copy.txt").exists(), () -> ": " + errmsg());
        runCommandLine(widget, "file d2/moved.txt");
        waitUntil("the move", TIMEOUT_MS, () -> project.getFile("d2/moved.txt")
                .equals(editor.getEditorInput().getAdapter(IFile.class)), () -> ": " + errmsg());
    }

    @Test
    void someLinesGoToAnotherFile() {
        change();
        runCommandLine(widget, "2,3w part.txt");
        expectMessage("\"part.txt\" [New] 2L, 11B written");
        assertEquals("beta\ngamma\n", fileText("part.txt"));
        assertTrue(editor.isDirty());
    }

    @Test
    void linesAreAppendedToAFileAndAMissingOneNeedsBang() {
        change();
        runCommandLine(widget, "1w! >> log.txt");
        expectMessage("\"log.txt\" [New] 1L, 5B appended");
        runCommandLine(widget, "3w >> log.txt");
        expectMessage("\"log.txt\" 1L, 6B appended");
        assertEquals("lpha\ngamma\n", fileText("log.txt"));
        assertTrue(project.getFile("log.txt").isSynchronized(IResource.DEPTH_ZERO));

        runCommandLine(widget, "w >> missing.txt");
        waitUntil("E212", TIMEOUT_MS, () -> errmsg().startsWith("E212"), () -> ": " + errmsg());
        assertFalse(project.getFile("missing.txt").exists());
    }

    @Test
    void saveasMovesTheEditorToTheNewFileAndKeepsNeovimsUndo() {
        List<String> dialogs = closeModalDialogsWhile(widget);
        int bufnr = session.getAttachedBufnr();
        change();
        runCommandLine(widget, "saveas sa.txt");

        waitUntil("the editor on sa.txt", TIMEOUT_MS, () -> "sa.txt".equals(editor.getTitle()),
                () -> "; it is " + editor.getTitle());
        assertEquals(project.getFile("sa.txt"), editor.getEditorInput().getAdapter(IFile.class), "a workspace-file editor");
        assertEquals(CHANGED, fileText("sa.txt"));
        assertEquals("alpha\nbeta\ngamma\n", fileText("test.txt"), "the old file stays as it was");
        assertFalse(editor.isDirty());
        waitForAttach(editor, "sa.txt");
        assertEquals(bufnr, session.getAttachedBufnr(), "the same Neovim buffer");
        expectMessage("\"sa.txt\" [New] 3L, 16B written");

        type(widget, "u");
        expectText("alpha\nbeta\ngamma\n"); // Neovim's undo history came along
        runCommandLine(widget, "w");
        assertEquals("alpha\nbeta\ngamma\n", fileText("sa.txt"), "a later :w saves the new file");
        assertEquals(List.of(), dialogs);
    }

    /**
     * {@code :saveas} to a file outside the workspace moves the editor there. The folder is a JUnit
     * {@code @TempDir}, deleted after the test; Neovim's window may work in it (the editor, now on
     * {@code out.txt}, can {@code :lcd} there), and Windows deletes no folder a process works in, so
     * the test moves Neovim out first ({@link #leave}).
     */
    @Test
    void saveasOutsideTheWorkspace(@TempDir Path folder) throws Exception {
        Path out = folder.resolve("out.txt");
        try {
            change();
            runCommandLine(widget, "saveas " + out);

            waitUntil("the editor on out.txt", TIMEOUT_MS, () -> "out.txt".equals(editor.getTitle()));
            assertEquals(CHANGED, Files.readString(out));
            assertFalse(editor.isDirty());
        } finally {
            leave(folder);
        }
    }

    @Test
    void saveasToAFileOpenInAnotherEditorIsRefused() throws Exception {
        openInTheBackground(createFile("taken.txt", "taken\n"));
        change();
        runCommandLine(widget, "saveas! taken.txt");

        waitUntil("the refusal", TIMEOUT_MS, () -> errmsg().startsWith("E139"), () -> ": " + errmsg());
        assertEquals("taken\n", fileText("taken.txt"));
        assertEquals("test.txt", editor.getTitle());
        assertTrue(editor.isDirty());
    }

    private void expectClosed(ITextEditor target) {
        waitUntil("the editor to close", TIMEOUT_MS, () -> page().findEditor(target.getEditorInput()) == null);
    }

    /**
     * An untitled editor has no file of its own, so {@code :w a.txt} is a save as, not a copy: Vim
     * names a buffer without a file after the file it writes ({@code :help cpo-F}). The editor
     * becomes {@code a.txt} (in the folder of the editor before it, the project root), keeps its
     * Neovim buffer, which takes the new name, and a later {@code :w} saves {@code a.txt}.
     */
    @Test
    void writeWithANameSavesAnUntitledEditorAsThatFile() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        ITextEditor untitled = openUntitledFile();
        StyledText untitledWidget = widgetOf(untitled);
        int bufnr = session.getAttachedBufnr();
        // Kept in Neovim, not spliced into later Lua as text: on Windows the name has backslashes,
        // which a quoted Lua string would read as escapes (C:\Users: "invalid escape sequence").
        SessionProbe.lua(session, "_G.neovim4eclipse_test_untitled = vim.api.nvim_buf_get_name(0)");
        runCommandLine(untitledWidget, "call setline(1, 'hello')");
        expectText(untitled, "hello");

        runCommandLine(untitledWidget, "w a.txt");
        waitUntil("the editor on a.txt", TIMEOUT_MS, () -> "a.txt".equals(untitled.getTitle()),
                () -> "; it is " + untitled.getTitle() + ", Neovim shows " + shownText());
        assertEquals(project.getFile("a.txt"), untitled.getEditorInput().getAdapter(IFile.class), "a workspace-file editor");
        assertEquals("hello", fileText("a.txt"));
        assertFalse(untitled.isDirty());
        waitForAttach(untitled, "a.txt");
        assertEquals(bufnr, session.getAttachedBufnr(), "the same Neovim buffer");
        waitUntil("Neovim's buffer named a.txt, none left of the untitled name", TIMEOUT_MS,
                () -> Boolean.TRUE.equals(SessionProbe.lua(session, "return vim.api.nvim_buf_get_name(0):match('a%.txt$') ~= nil"
                        + " and vim.fn.bufexists(_G.neovim4eclipse_test_untitled) == 0")));

        runCommandLine(untitledWidget, "call setline(1, 'again')");
        expectText(untitled, "again");
        runCommandLine(untitledWidget, "w");
        waitUntil("a later :w to save a.txt", TIMEOUT_MS, () -> "again".equals(fileText("a.txt")));
        assertEquals(List.of(), dialogs);
        page().closeEditor(untitled, false);
    }

    /**
     * An untitled editor opened from a project's context menu (<i>New → Untitled Text File</i>, with
     * that project selected in the Project Explorer) works in that project's root, so
     * {@code :w c.txt} writes {@code c.txt} there, not beside the editor that was active before (found
     * 2026-10-31: right-click {@code mtplugin} while {@code mt/a.txt} is open; {@code c.txt} went to
     * {@code mt}). {@link SelectedProject}.
     */
    @Test
    void anUntitledEditorWorksInTheProjectSelectedInTheProjectExplorer() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        IProject other = ResourcesPlugin.getWorkspace().getRoot().getProject("e2e-selected");
        other.create(null);
        other.open(null);
        ISetSelectionTarget explorer = (ISetSelectionTarget) page().showView(IPageLayout.ID_PROJECT_EXPLORER);
        try {
            settle(); // the tree shows the new project once its resource change is handled
            explorer.selectReveal(new StructuredSelection(other));
            assertEquals(new StructuredSelection(other), page().getSelection(IPageLayout.ID_PROJECT_EXPLORER),
                    "the project selected, as a right-click selects it");
            ITextEditor untitled = openUntitledFile();
            StyledText untitledWidget = widgetOf(untitled);
            runCommandLine(untitledWidget, "call setline(1, 'selected')");
            expectText(untitled, "selected");

            runCommandLine(untitledWidget, "w c.txt");
            waitUntil("the editor on c.txt", TIMEOUT_MS, () -> "c.txt".equals(untitled.getTitle()),
                    () -> "; it is " + untitled.getTitle() + ", Neovim shows " + shownText());
            assertEquals(other.getFile("c.txt"), untitled.getEditorInput().getAdapter(IFile.class),
                    "in the selected project");
            assertFalse(project.getFile("c.txt").exists(), "not beside the editor before it");
            assertEquals(List.of(), dialogs);
        } finally {
            explorer.selectReveal(StructuredSelection.EMPTY); // the next tests' untitled editors: as before
            page().closeAllEditors(false); // before the delete: an editor on a deleted file asks
            other.delete(true, true, null);
        }
    }

    /**
     * {@code :enew} opens an untitled editor, as <i>File → New → Untitled Text File</i> does, which
     * works in the folder of the editor it was typed in, as a Vim window keeps its folder: another
     * project selected in the Project Explorer does not count here (it does for the menu, above).
     */
    @Test
    void enewOpensAnUntitledEditorThatWorksInTheEditorsFolder() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        IProject other = ResourcesPlugin.getWorkspace().getRoot().getProject("e2e-enew-selected");
        other.create(null);
        other.open(null);
        ISetSelectionTarget explorer = (ISetSelectionTarget) page().showView(IPageLayout.ID_PROJECT_EXPLORER);
        try {
            settle();
            explorer.selectReveal(new StructuredSelection(other));
            page().activate(editor);
            waitForAttach(editor, "test.txt");

            runCommandLine(widget, "enew");
            ITextEditor untitled = expectUntitledEditor();
            StyledText untitledWidget = widgetOf(untitled);
            runCommandLine(untitledWidget, "call setline(1, 'new')");
            expectText(untitled, "new");
            runCommandLine(untitledWidget, "w e.txt");
            waitUntil("the editor on e.txt", TIMEOUT_MS, () -> "e.txt".equals(untitled.getTitle()),
                    () -> "; it is " + untitled.getTitle() + ", Neovim shows " + shownText());
            assertEquals(project.getFile("e.txt"), untitled.getEditorInput().getAdapter(IFile.class),
                    "in the project of the editor :enew was typed in");
            assertFalse(other.getFile("e.txt").exists(), "not in the selected project");
            assertEquals(List.of(), dialogs);
        } finally {
            explorer.selectReveal(StructuredSelection.EMPTY);
            page().closeAllEditors(false);
            other.delete(true, true, null);
        }
    }

    /**
     * A {@code :lcd} typed in the editor goes with {@code :enew}: the new editor's window copies the
     * folder of the one it was typed in, as a Vim window keeps its local folder when {@code :enew}
     * empties it, rather than the project's root worked out again.
     */
    @Test
    void enewKeepsTheLcdOfTheEditorItWasTypedIn() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        IFolder sub = project.getFolder("enew-lcd");
        sub.create(true, true, null);
        try {
            runCommandLine(widget, "lcd enew-lcd"); // relative to the window's folder, the project's root
            runCommandLine(widget, "enew");
            ITextEditor untitled = expectUntitledEditor();
            StyledText untitledWidget = widgetOf(untitled);
            runCommandLine(untitledWidget, "call setline(1, 'local')");
            expectText(untitled, "local");
            runCommandLine(untitledWidget, "w f.txt");
            waitUntil("the editor on f.txt", TIMEOUT_MS, () -> "f.txt".equals(untitled.getTitle()),
                    () -> "; it is " + untitled.getTitle() + ", Neovim shows " + shownText());
            assertEquals(sub.getFile("f.txt"), untitled.getEditorInput().getAdapter(IFile.class),
                    "in the folder :lcd chose");
            assertFalse(project.getFile("f.txt").exists(), "not in the project's root");
            assertEquals(List.of(), dialogs);
        } finally {
            page().closeAllEditors(false);
            // Windows deletes no folder a process works in, and Neovim's window still has
            // enew-lcd as its :lcd until the closes reach Neovim (on one core, not yet). Eclipse
            // sends no event before a folder delete, only before a project's (ProjectFolderExit),
            // so the test moves Neovim out itself, as leave does for folders outside.
            settle();
            session.leaveFolder(sub.getLocation().toOSString(), TestWait.duration());
            sub.delete(true, null);
        }
    }

    /** The untitled editor's alternate file is the editor {@code :enew} came from: {@code Ctrl-^} goes back. */
    @Test
    void ctrlCaretInAnEnewEditorGoesBack() throws Exception {
        runCommandLine(widget, "enew");
        expectUntitledEditor();
        session.inputAsync("<C-^>");
        waitForAttach(editor, "test.txt, after Ctrl-^");
        assertEquals(editor, page().getActiveEditor());
    }

    /**
     * {@code :enew!} with unsaved changes and nothing selected in the Project Explorer (the manual
     * check en-bang, automated): an untitled editor opens as for {@code :enew}, and the changed
     * editor stays open with its changes, since an Eclipse editor is not a Vim window that
     * {@code !} would empty. No error (E492, E37) and no dialog.
     */
    @Test
    void enewBangWithUnsavedChangesKeepsThemAndOpensAnUntitledEditor() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        ISetSelectionTarget explorer = (ISetSelectionTarget) page().showView(IPageLayout.ID_PROJECT_EXPLORER);
        try {
            explorer.selectReveal(StructuredSelection.EMPTY);
            page().activate(editor);
            waitForAttach(editor, "test.txt");
            type(widget, "ggdd");
            expectText("beta\ngamma\n");
            assertTrue(editor.isDirty());

            // v:errmsg is the last error Neovim reported; cleared first, so an older one does not count.
            SessionProbe.lua(session, "vim.v.errmsg = ''; return 0");
            runCommandLine(widget, "enew!");
            expectUntitledEditor();
            settle(); // an error would be reported after the new editor shows
            assertEquals("", SessionProbe.lua(session, "return vim.v.errmsg"), "no error; Neovim shows " + shownText());
            // getEditorReferences, not the deprecated getEditors; getEditor(false) does not restore one.
            assertTrue(Arrays.stream(page().getEditorReferences()).anyMatch(ref -> ref.getEditor(false) == editor),
                    "the changed editor stays open");
            assertTrue(editor.isDirty(), "with its changes");
            assertEquals("beta\ngamma\n", document.get());
            assertEquals(List.of(), dialogs);
        } finally {
            page().closeAllEditors(false);
        }
    }

    /** Waits for the untitled editor {@code :enew} opens to be active, with Neovim attached to it. */
    private ITextEditor expectUntitledEditor() {
        waitUntil("an untitled editor", TIMEOUT_MS, () -> page().getActiveEditor() instanceof ITextEditor active
                && active != editor && active.getEditorInput().getAdapter(IFile.class) == null,
                () -> "; the active editor is " + page().getActiveEditor() + ", Neovim shows " + shownText());
        ITextEditor untitled = (ITextEditor) page().getActiveEditor();
        waitForAttach(untitled, "the untitled editor");
        return untitled;
    }

    /** {@code :wq b.txt} in an untitled editor saves it as {@code b.txt}, then closes it without asking. */
    @Test
    void wqWithANameSavesAnUntitledEditorAsThatFileAndClosesWithoutAsking() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        ITextEditor untitled = openUntitledFile();
        StyledText untitledWidget = widgetOf(untitled);
        runCommandLine(untitledWidget, "call setline(1, 'hello')");
        expectText(untitled, "hello");

        runCommandLine(untitledWidget, "wq b.txt");
        expectClosed(untitled);
        assertEquals("hello", fileText("b.txt"));
        assertEquals(List.of(), dialogs, "no question about the untitled document's changes");
    }

    /**
     * A {@code :w name} in an untitled editor that fails (a character the project's encoding has not)
     * does not leave the name taken: Eclipse keeps its file buffer connected when the save throws,
     * which looked like an editor that has the file open (E139) until Eclipse was restarted.
     */
    @Test
    void aNameWhoseWriteFailedCanBeWrittenAgain() throws Exception {
        project.setDefaultCharset("ISO-8859-1", null);
        ITextEditor untitled = openUntitledFile();
        runCommandLine(widgetOf(untitled), "call setline(1, 'a \u2192 b')");
        expectText(untitled, "a \u2192 b");
        runCommandLine(widgetOf(untitled), "w notes.txt");
        waitUntil("the refusal", TIMEOUT_MS, () -> errmsg().contains("E212"), () -> ": " + errmsg());
        assertFalse(Files.exists(project.getLocation().toPath().resolve("notes.txt")));

        runCommandLine(widgetOf(untitled), "call setline(1, 'a b')");
        expectText(untitled, "a b");
        runCommandLine(widgetOf(untitled), "w notes.txt");
        waitUntil("the file", TIMEOUT_MS, () -> "notes.txt".equals(untitled.getTitle()), () -> ": " + errmsg());
        assertEquals("a b", fileText("notes.txt"));
    }

    /**
     * The same for {@code :saveas}, and outside the workspace, where Eclipse keeps the buffer under the file
     * itself, not a path. Such a file has the workspace's encoding.
     */
    @Test
    void aFailedSaveasOrOutsideWriteCanBeTriedAgain(@TempDir Path outside) throws Exception {
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        String charset = root.getDefaultCharset(false);
        root.setDefaultCharset("ISO-8859-1", null);
        project.setDefaultCharset("ISO-8859-1", null);
        try {
            for (String write : List.of("saveas in.txt", "saveas " + outside.resolve("as.txt"),
                    "w " + outside.resolve("w.txt"))) {
                ITextEditor untitled = openUntitledFile();
                String name = Path.of(write.substring(write.indexOf(' ') + 1)).getFileName().toString();
                runCommandLine(widgetOf(untitled), "call setline(1, 'a \u2192 b')");
                expectText(untitled, "a \u2192 b");
                runCommandLine(widgetOf(untitled), "let v:errmsg = '' | " + write);
                waitUntil("the refusal", TIMEOUT_MS, () -> errmsg().contains("E212"), () -> ": " + write + errmsg());

                runCommandLine(widgetOf(untitled), "call setline(1, 'a b')");
                expectText(untitled, "a b");
                runCommandLine(widgetOf(untitled), write);
                waitUntil("the file", TIMEOUT_MS, () -> name.equals(untitled.getTitle()), () -> ": " + write + errmsg());
                assertEquals("a b", name.equals("in.txt") ? fileText(name) : Files.readString(outside.resolve(name)));
                assertEquals(0L, ((Number) SessionProbe.lua(session, "return #vim.tbl_filter(function(b) return "
                        + "vim.api.nvim_buf_get_name(b):find('Untitled') ~= nil end, vim.api.nvim_list_bufs())")).longValue(),
                        "a buffer left behind by " + write);
                page().closeEditor(untitled, false);
            }
        } finally {
            root.setDefaultCharset(charset, null);
        }
    }

    /** {@code :w! name} in an untitled editor, over a file Eclipse has not seen yet. */
    @Test
    void anUntitledEditorIsSavedOverAFileMadeOutsideEclipse() throws Exception {
        Path made = project.getLocation().toPath().resolve("made.txt");
        Files.writeString(made, "from the shell\n");
        ITextEditor untitled = openUntitledFile();
        runCommandLine(widgetOf(untitled), "call setline(1, 'mine')");
        expectText(untitled, "mine");
        runCommandLine(widgetOf(untitled), "w! made.txt");
        waitUntil("the save", TIMEOUT_MS, () -> "made.txt".equals(untitled.getTitle()), () -> ": " + errmsg());
        assertEquals("mine", Files.readString(made));
    }

    /**
     * An untitled document shown in two editors (Window › Editor › Clone) gets a copy: a save as could
     * move only one editor. Before, the file was written and then an error said the editor could not
     * move.
     */
    @Test
    void writeWithANameCopiesAClonedUntitledDocument() throws Exception {
        List<String> dialogs = closeModalDialogsWhile(widget);
        ITextEditor untitled = openUntitledFile();
        runCommandLine(widgetOf(untitled), "call setline(1, 'shared')");
        expectText(untitled, "shared");
        runCommand("org.eclipse.ui.window.newEditor"); // Window › Editor › Clone
        ITextEditor clone = (ITextEditor) page().getActiveEditor();
        waitForAttach(clone, "the clone");

        runCommandLine(widgetOf(clone), "w shared.txt");
        waitUntil("the copy written", TIMEOUT_MS, () -> project.getFile("shared.txt").exists());
        assertEquals("shared", fileText("shared.txt"));
        waitUntil("Vim's written message, no error", TIMEOUT_MS,
                () -> shownText().contains("\"shared.txt\" [New]"), () -> ": " + shownText());
        assertTrue(EditorAttachManager.hasNoFile(clone.getEditorInput()), "the clone stays untitled");
        assertTrue(EditorAttachManager.hasNoFile(untitled.getEditorInput()), "the first editor too");
        assertEquals(List.of(), dialogs);
        page().closeEditor(clone, false);
        page().closeEditor(untitled, false);
    }

    /**
     * Only an untitled editor has no file: read-only contents from elsewhere (a revision in Git's
     * history, an entry in a jar: {@link IStorageEditorInput}) have a name, and {@code :w name} there
     * writes a copy; so do workspace files.
     */
    @Test
    void onlyAnUntitledEditorCountsAsHavingNoFile() throws Exception {
        ITextEditor untitled = openUntitledFile();
        assertTrue(EditorAttachManager.hasNoFile(untitled.getEditorInput()), "untitled");
        page().closeEditor(untitled, false);
        assertFalse(EditorAttachManager.hasNoFile(editor.getEditorInput()), "a workspace file");
        IStorageEditorInput revision = new IStorageEditorInput() {
            @Override public IStorage getStorage() { return null; }
            @Override public boolean exists() { return false; }
            @Override public ImageDescriptor getImageDescriptor() { return null; }
            @Override public String getName() { return "test.txt 1a2b3c4"; }
            @Override public IPersistableElement getPersistable() { return null; }
            @Override public String getToolTipText() { return getName(); }
            @Override public <T> T getAdapter(Class<T> adapter) { return null; }
        };
        assertFalse(EditorAttachManager.hasNoFile(revision), "a revision from Git's history");
    }

    @Test
    void wqWithANameWritesTheCopyThenCloses() {
        ITextEditor target = editor;
        runCommandLine(widget, "wq copy.txt");
        expectClosed(target);
        assertEquals("alpha\nbeta\ngamma\n", fileText("copy.txt"));
    }

    @Test
    void wqBangWithANameDiscardsTheEditorsOwnChanges() {
        ITextEditor target = editor;
        change();
        runCommandLine(widget, "wq! copy.txt");
        expectClosed(target);
        assertEquals(CHANGED, fileText("copy.txt"), "the copy has the changes");
        assertEquals("alpha\nbeta\ngamma\n", fileText("test.txt"), "the file has not");
    }

    /**
     * {@code :wq name} is Neovim's {@code :w name}, then {@code :q}: Neovim's own E13 refuses an
     * existing file without {@code !}, and with no write the editor stays (host_commands.lua
     * write_quit; the other checks are those of {@code :w name}).
     */
    @Test
    void wqWithAnExistingNameNeedsBangAndStaysOpen() throws Exception {
        createFile("taken.txt", "taken\n");
        runCommandLine(widget, "wq taken.txt");
        expectShown("E13");
        assertEquals("taken\n", fileText("taken.txt"));
        assertTrue(page().findEditor(editor.getEditorInput()) != null, "still open");
    }

    /**
     * Neovim's own {@code :w other} (a copy) onto a symbolic link to a missing file: Neovim's E13
     * check follows the link and lets it pass as a missing file, so Eclipse refuses the write
     * without {@code !} ({@link DanglingLinks}); {@code :w!} writes through it. Skipped where links
     * cannot be made. The link's target is in a JUnit {@code @TempDir} (its real path: on macOS
     * {@code /var} is a link to {@code /private/var}); the link itself is in the project, so JUnit's
     * delete of that folder meets no link, and the test removes the link itself.
     */
    @Test
    void aCopyThroughALinkToAMissingFileNeedsBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        Path link = Path.of(project.getLocation().toOSString()).resolve("copy.local");
        try {
            try {
                Files.createSymbolicLink(link, gone);
            } catch (IOException | UnsupportedOperationException e) {
                assumeTrue(false, "cannot make a symbolic link here: " + e);
            }
            runCommandLine(widget, "w copy.local");
            waitUntil("the refusal", TIMEOUT_MS, () -> errmsg().contains("is a link to"), () -> ": " + errmsg());
            assertEquals(DanglingLinks.refusal("copy.local", link), errmsg());
            assertFalse(Files.exists(gone), "nothing written through the link");

            runCommandLine(widget, "w! copy.local");
            waitUntil("the link's target written", TIMEOUT_MS, () -> Files.exists(gone));
            assertEquals("alpha\nbeta\ngamma\n", Files.readString(gone, StandardCharsets.UTF_8));
        } finally {
            Files.deleteIfExists(link);
            leave(dir);
        }
    }

    /**
     * A file the project links to by Eclipse's own link ({@code IFile.createLink}, kept in
     * {@code .project}) is not on disk under its name in the project, so Neovim finds nothing there
     * and gives no E13. Eclipse knows which file it would overwrite ({@link WritePlace}): every write
     * of other text there needs {@code !}, and only an append does not.
     */
    @Test
    void aFileBehindAnEclipseLinkIsOverwrittenOnlyWithBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path outside = Files.writeString(dir.resolve("x.txt"), "precious\n");
        project.getFile("out.txt").createLink(IPath.fromOSString(outside.toString()), IResource.NONE, null);
        try {
            for (String command : List.of("w out.txt", "2,3w out.txt", "sav out.txt")) {
                expectRefused(widget, command, NewFiles.FILE_EXISTS);
                assertEquals("precious\n", Files.readString(outside), command);
            }
            ITextEditor untitled = openUntitledFile();
            expectRefused(widgetOf(untitled), "w out.txt", NewFiles.FILE_EXISTS);
            assertEquals("precious\n", Files.readString(outside), "an untitled editor's :w");
            backToTheTestFile();

            runCommandLine(widget, "2,2w >> out.txt");
            waitUntil("the append", TIMEOUT_MS, () -> "precious\nbeta\n".equals(textOf(outside)), () -> ": " + errmsg());
            runCommandLine(widget, "w! out.txt");
            waitUntil("the copy", TIMEOUT_MS, () -> "alpha\nbeta\ngamma\n".equals(textOf(outside)), () -> ": " + errmsg());
            assertFalse(Files.exists(project.getLocation().toPath().resolve("out.txt")), "no second file in the project");
        } finally {
            leave(dir);
        }
    }

    /**
     * A {@code git pull} puts a link at the new file's name while the write waits for the workspace: the file
     * the link leads to is not touched, with {@code !} too, since the user gave it for the place there was.
     */
    @Test
    void aLinkMadeWhileAWriteWaitsIsNotWrittenThrough(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path precious = Files.writeString(dir.resolve("x.txt"), "precious\n");
        try {
            int number = 0;
            for (String command : List.of("w ", "w! ", "2,3w ", "2,3w! ", "sav ", "sav! ")) {
                String name = "new" + number++ + ".txt";
                SessionProbe.lua(session, "vim.v.errmsg = ''");
                runDuringABuild(widget, command + name, () -> project.getFile(name)
                        .createLink(IPath.fromOSString(precious.toString()), IResource.NONE, null));
                waitUntil("the refusal of :" + command + name, TIMEOUT_MS, () -> errmsg().contains("E212")
                        && errmsg().contains(precious.toString()), () -> ": " + errmsg());
                assertEquals("precious\n", Files.readString(precious), command);
                assertEquals("test.txt", editor.getTitle(), command);
            }
        } finally {
            leave(dir);
        }
    }

    /** A file made at the name while the write waits needs {@code !} as any other: it is not written over. */
    @Test
    void aFileMadeWhileAWriteWaitsNeedsBang() throws Exception {
        Path folder = project.getLocation().toPath();
        int number = 0;
        for (String command : List.of("w ", "2,3w ", "sav ")) {
            String name = "made" + number++ + ".txt";
            SessionProbe.lua(session, "vim.v.errmsg = ''");
            runDuringABuild(widget, command + name, () -> Files.writeString(folder.resolve(name), "precious\n"));
            waitUntil("the refusal of :" + command + name, TIMEOUT_MS, () -> errmsg().contains(NewFiles.FILE_EXISTS),
                    () -> ": " + errmsg());
            assertEquals("precious\n", Files.readString(folder.resolve(name)), command);
            assertEquals("test.txt", editor.getTitle(), command);
        }
    }

    /** The other editor's text typed while a {@code :w!} over its file waits is not lost. */
    @Test
    void aChangeMadeWhileAWriteWaitsRefusesIt() throws Exception {
        ITextEditor other = openInTheBackground(createFile("other.txt", "other\n")); // with a buffer, Neovim refuses itself
        SessionProbe.lua(session, "vim.v.errmsg = ''");
        Display display = widget.getDisplay();
        runDuringABuild(widget, "w! other.txt", () -> display.syncExec(() -> documentOf(other).set("typed\n")));
        waitUntil("the refusal", TIMEOUT_MS, () -> errmsg().contains("unsaved changes"), () -> ": " + errmsg());
        assertEquals("other\n", fileText("other.txt"));
        assertEquals("typed\n", documentOf(other).get());
    }

    /**
     * The same in a linked folder: a file that is there needs {@code !}. A new one does not, as in a
     * folder that is a symbolic link: the link is not the file.
     */
    @Test
    void inALinkedFolderOnlyAnExistingFileNeedsBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path there = Files.writeString(dir.resolve("there.txt"), "precious\n");
        project.getFolder("ext").createLink(IPath.fromOSString(dir.toString()), IResource.NONE, null);
        try {
            expectRefused(widget, "w ext/there.txt", NewFiles.FILE_EXISTS);
            assertEquals("precious\n", Files.readString(there));
            // Made outside Eclipse, which has not seen it: the disk is asked, not the workspace.
            Path unseen = Files.writeString(dir.resolve("unseen.txt"), "precious\n");
            expectRefused(widget, "w ext/unseen.txt", NewFiles.FILE_EXISTS);
            assertEquals("precious\n", Files.readString(unseen));

            runCommandLine(widget, "w ext/new.txt");
            waitUntil("the new file", TIMEOUT_MS, () -> "alpha\nbeta\ngamma\n".equals(textOf(dir.resolve("new.txt"))),
                    () -> ": " + errmsg());
        } finally {
            leave(dir);
        }
    }

    /**
     * An Eclipse link to a missing file: a write would create it wherever the project's link points,
     * so it needs {@code !}, and the refusal names the place, as for a symbolic link. Named by its real
     * place, the file is an ordinary new one.
     */
    @Test
    void aFileIsMadeThroughAnEclipseLinkOnlyWithBang(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        link("out.txt", gone);
        link("named.txt", dir.resolve("named.txt"));
        try {
            for (String command : List.of("w out.txt", "sav out.txt", "w >> out.txt")) {
                expectRefused(widget, command, DanglingLinks.refusal("out.txt", gone.toString()));
                assertFalse(Files.exists(gone), command);
            }
            runCommandLine(widget, "w! out.txt");
            waitUntil("the link's target", TIMEOUT_MS, () -> "alpha\nbeta\ngamma\n".equals(textOf(gone)), () -> ": " + errmsg());

            runCommandLine(widget, "w " + dir.resolve("named.txt"));
            waitUntil("the named file", TIMEOUT_MS, () -> Files.exists(dir.resolve("named.txt")), () -> ": " + errmsg());
        } finally {
            leave(dir);
        }
    }

    /**
     * Neovim knows a linked file by its real name, so it cannot tell that {@code out.txt} is open in
     * another buffer (E139): the plug-in does. So also by a second link to the same file, or over
     * unsaved changes.
     */
    @Test
    void aFileOpenBehindAnEclipseLinkIsNotWrittenOver(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path outside = Files.writeString(dir.resolve("x.txt"), "precious\n");
        link("out.txt", outside);
        link("second.txt", outside);
        try {
            ITextEditor open = openExisting(project.getFile("out.txt"));
            waitForAttach(open, "out.txt");
            backToTheTestFile();
            for (String name : List.of("out.txt", "second.txt")) {
                for (String command : List.of("w! ", "2,3w! ", "w! >> ", "sav! ")) {
                    expectError(widget, command + name, "E139");
                }
            }
            assertEquals("precious\n", Files.readString(outside));
        } finally {
            page().closeAllEditors(false);
            leave(dir);
        }
    }

    /**
     * The same when a symbolic link is part of the way: {@code sym.txt} is a symbolic link to the file, and
     * {@code alias.txt} an Eclipse link by a folder that is one. The editor's file is found by where it
     * really is, not by a name. Skipped where symbolic links cannot be made.
     */
    @Test
    void aFileOpenByASymbolicLinkIsNotWrittenOverByAnEclipseLink(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path real = Files.createDirectory(dir.resolve("real"));
        Path outside = Files.writeString(real.resolve("x.txt"), "precious\n");
        IFile sym = project.getFile("sym.txt");
        try {
            Files.createSymbolicLink(dir.resolve("alias"), real);
            Files.createSymbolicLink(sym.getLocation().toPath(), outside);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "cannot make a symbolic link here: " + e);
        }
        try {
            sym.refreshLocal(IResource.DEPTH_ZERO, null);
            link("direct.txt", outside);
            link("alias.txt", dir.resolve("alias/x.txt"));
            for (IFile file : List.of(sym, project.getFile("alias.txt"))) {
                ITextEditor open = openExisting(file);
                waitForAttach(open, file.getName());
                documentOf(open).set("mine\n");
                backToTheTestFile();
                expectError(widget, "w! direct.txt", "E139");
                assertEquals("precious\n", Files.readString(outside), file.getName());
                assertTrue(open.isDirty(), file.getName());
                page().closeEditor(open, false);
            }
        } finally {
            page().closeAllEditors(false);
            Files.deleteIfExists(sym.getLocation().toPath());
            leave(dir);
        }
    }

    /** A linked file is written in the folder its link names: missing, it takes {@code ++p}, as any folder does. */
    @Test
    void theFolderOfAnEclipseLinksTargetIsMadeOnlyWhenAsked(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path deep = dir.resolve("sub/x.txt");
        link("out.txt", deep);
        try {
            for (String command : List.of("w! out.txt", "sav! out.txt")) {
                expectRefused(widget, command, NewFiles.NO_FOLDER);
                assertFalse(Files.exists(deep.getParent()), command);
            }
            runCommandLine(widget, "w! ++p out.txt");
            waitUntil("the file", TIMEOUT_MS, () -> "alpha\nbeta\ngamma\n".equals(textOf(deep)), () -> ": " + errmsg());
        } finally {
            leave(dir);
        }
    }

    /**
     * The editor's own file named by the Eclipse link to it, or by a linked folder: Neovim has the file's
     * real name and takes this one for another file's, but it is a save, never a copy over itself (E13,
     * E139). Eclipse saves the file whole, so some lines or an append are refused, as by its own name.
     */
    @Test
    void theEditorsOwnFileIsSavedByTheNameOfItsLinkToo(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path outside = Files.writeString(dir.resolve("x.txt"), "one\ntwo\n");
        link("out.txt", outside);
        project.getFolder("ext").createLink(IPath.fromOSString(dir.toString()), IResource.NONE, null);
        try {
            ITextEditor open = openExisting(project.getFile("out.txt"));
            String expected = "one\ntwo\n";
            for (String command : List.of("w out.txt", "w! out.txt", "up out.txt", "w ext/x.txt")) {
                documentOf(open).replace(0, 0, "Z");
                expected = "Z" + expected;
                String text = expected;
                settle();
                runCommandLine(widgetOf(open), command);
                waitUntil("the save by :" + command, TIMEOUT_MS, () -> text.equals(textOf(outside)) && !open.isDirty(),
                        () -> ": " + errmsg());
            }

            documentOf(open).replace(0, 0, "Z");
            settle();
            for (String command : List.of("1,1w! out.txt", "w >> out.txt")) {
                expectRefused(widgetOf(open), command, "Eclipse saves this file only whole; use :w");
            }
            expectRefused(widgetOf(open), "sav! out.txt", "\"out.txt\" is this editor's own file; use :w");
            assertEquals(expected, textOf(outside), "nothing written by the refused ones");

            runCommandLine(widgetOf(open), "wq out.txt");
            waitUntil("the editor to close", TIMEOUT_MS, () -> page().findEditor(open.getEditorInput()) == null,
                    () -> ": " + errmsg());
            assertEquals("Z" + expected, textOf(outside));
        } finally {
            page().closeAllEditors(false);
            leave(dir);
        }
    }

    /**
     * Each of two editors on the file by two links has a document of its own, and each saves its own. The
     * other one's text is then older than the file: Eclipse asks about it when it is next saved.
     */
    @Test
    void eachOfTwoLinksToOneFileSavesItsOwnEditor(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path outside = Files.writeString(dir.resolve("x.txt"), "one\n");
        link("out.txt", outside);
        link("second.txt", outside);
        try {
            for (String name : List.of("out.txt", "second.txt")) {
                openExisting(project.getFile(name));
            }
            for (String name : List.of("out.txt", "second.txt")) {
                ITextEditor open = openExisting(project.getFile(name));
                documentOf(open).set(name + "\n");
                settle();
                runCommandLine(widgetOf(open), "w! " + name);
                waitUntil("the save of " + name, TIMEOUT_MS, () -> (name + "\n").equals(textOf(outside)) && !open.isDirty(),
                        () -> ": " + errmsg());
            }
        } finally {
            page().closeAllEditors(false);
            leave(dir);
        }
    }

    /**
     * A new file's buffer has the link's name until the first write, so there it is the real name that
     * Neovim takes for another file's. In two editors on it, which stay as they are, some lines there
     * would leave only those in the file.
     */
    @Test
    void aNewFileIsSavedByItsRealNameToo(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path real = dir.resolve("new.txt");
        project.getFolder("ext").createLink(IPath.fromOSString(dir.toString()), IResource.NONE, null);
        try {
            runCommandLine(widget, "e ext/new.txt");
            waitUntil("new.txt to open", TIMEOUT_MS, () -> "new.txt".equals(page().getActiveEditor().getTitle()));
            ITextEditor first = (ITextEditor) page().getActiveEditor();
            waitForAttach(first, "new.txt");
            runCommandLine(widgetOf(first), "split");
            waitUntil("the split", TIMEOUT_MS, () -> page().getActiveEditor() != first
                    && "new.txt".equals(page().getActiveEditor().getTitle()));
            ITextEditor second = (ITextEditor) page().getActiveEditor();
            waitForAttach(second, "new.txt");
            documentOf(second).set("one\ntwo\n");
            settle();
            runCommandLine(widgetOf(second), "w " + real);
            waitUntil("the save", TIMEOUT_MS, () -> "one\ntwo\n".equals(textOf(real)) && !second.isDirty(),
                    () -> ": " + errmsg());
            for (String command : List.of("1,1w! ", "w >> ")) {
                expectRefused(widgetOf(second), command + real, "Eclipse saves this file only whole; use :w");
            }
            assertEquals("one\ntwo\n", textOf(real));
        } finally {
            page().closeAllEditors(false);
            leave(dir);
        }
    }

    /**
     * The {@code !} of {@code :w! second.txt} is for that name. After the editor's own link changed, a save
     * would write where that one leads, so the write is refused as one over a file open elsewhere.
     */
    @Test
    void aWriteByASecondLinkNeverGoesWhereTheEditorsOwnNameLeadsNow(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path gone = dir.resolve("gone.txt");
        Path precious = Files.writeString(dir.resolve("precious.txt"), "precious\n");
        link("out.txt", gone);
        link("second.txt", gone);
        try {
            runCommandLine(widget, "e out.txt");
            waitUntil("out.txt to open", TIMEOUT_MS, () -> "out.txt".equals(page().getActiveEditor().getTitle()));
            ITextEditor open = (ITextEditor) page().getActiveEditor();
            waitForAttach(open, "out.txt");
            documentOf(open).set("mine\n");
            settle();
            project.getFile("out.txt").createLink(IPath.fromOSString(precious.toString()), IResource.REPLACE, null);
            expectError(widgetOf(open), "w! second.txt", "E139");
            assertEquals("precious\n", textOf(precious));
            assertTrue(open.isDirty());
        } finally {
            page().closeAllEditors(false);
            leave(dir);
        }
    }

    /**
     * A link in a project to a device is not written, with {@code !} too: Eclipse would read it first. Named
     * by its own path it is, as in Vim. Skipped where there is no such device (Windows).
     */
    @Test
    void aLinkToADeviceIsNotWritten() throws Exception {
        Path device = Path.of("/dev/null");
        assumeTrue(Files.exists(device), "no " + device + " here");
        link("out.txt", device);
        for (String command : List.of("w! out.txt", "w! >> out.txt", "sav! out.txt")) {
            expectRefused(widget, command, "\"out.txt\" is not a file");
        }
        SessionProbe.lua(session, "vim.v.errmsg = ''");
        runCommandLine(widget, "w! " + device);
        expectMessage("\"null\"");
        assertEquals("", errmsg());
    }

    /**
     * A link by a path variable this Eclipse does not have, as a shared {@code .project} may bring: Eclipse
     * writes it without an error, to nowhere, so an untitled editor saved there would lose its text.
     */
    @Test
    void aLinkThatLeadsNowhereIsNotWritten() throws Exception {
        project.getFile("out.txt").createLink(URI.create("NO_SUCH_VARIABLE/x.txt"), IResource.ALLOW_MISSING_LOCAL, null);
        String refusal = "E212: Can't open file for writing: \"out.txt\" is a link to NO_SUCH_VARIABLE/x.txt,"
                + " which Eclipse cannot resolve";
        for (String command : List.of("w out.txt", "w! out.txt", "sav! out.txt")) {
            expectRefused(widget, command, refusal);
        }
        ITextEditor untitled = openUntitledFile();
        documentOf(untitled).set("mine\n");
        settle();
        expectRefused(widgetOf(untitled), "w! out.txt", refusal);
        assertEquals("mine\n", documentOf(untitled).get());
        assertTrue(untitled.isDirty());
    }

    /**
     * Neovim's {@code ++p} makes the folders of the name it was given, so for a linked folder {@code ext}
     * a real {@code ext/sub} in the project, which Eclipse hides: they go again, after a refused write
     * too. Not one that holds something.
     */
    @Test
    void plusPlusPLeavesNoFoldersUnderALinkedFoldersName(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Files.writeString(dir.resolve("there.txt"), "precious\n");
        project.getFolder("ext").createLink(IPath.fromOSString(dir.toString()), IResource.NONE, null);
        Path hidden = project.getLocation().toPath().resolve("ext");
        try {
            runCommandLine(widget, "w ++p ext/a/b/new.txt");
            waitUntil("the file", TIMEOUT_MS, () -> "alpha\nbeta\ngamma\n".equals(textOf(dir.resolve("a/b/new.txt"))),
                    () -> ": " + errmsg());
            settle();
            assertFalse(Files.exists(hidden), "after the copy");
            expectRefused(widget, "w ++p ext/there.txt", NewFiles.FILE_EXISTS);
            assertFalse(Files.exists(hidden), "after a refused one");

            Path kept = Files.writeString(Files.createDirectories(hidden.resolve("a")).resolve("mine.txt"), "mine\n");
            runCommandLine(widget, "w ++p ext/a/c/new.txt");
            waitUntil("the second file", TIMEOUT_MS, () -> Files.exists(dir.resolve("a/c/new.txt")), () -> ": " + errmsg());
            settle();
            assertFalse(Files.exists(hidden.resolve("a/c")), "the empty one");
            assertEquals("mine\n", textOf(kept));
        } finally {
            leave(dir);
        }
    }

    /**
     * The same where the project's folder has a symbolic link of the linked folder's name, or above it:
     * the link and the empty folder behind it stay. Skipped where symbolic links cannot be made.
     */
    @Test
    void aSymbolicLinkUnderALinkedFoldersNameIsNotRemoved(@TempDir Path temp) throws Exception {
        Path dir = temp.toRealPath();
        Path linked = Files.createDirectory(dir.resolve("linked"));
        Path other = Files.createDirectory(dir.resolve("other"));
        Path hidden = project.getLocation().toPath().resolve("ext");
        try {
            Files.createSymbolicLink(hidden, other);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "cannot make a symbolic link here: " + e);
        }
        try {
            Files.createDirectory(other.resolve("a"));
            project.getFolder("ext").createLink(IPath.fromOSString(linked.toString()), IResource.NONE, null);
            WritePlace.removeHiddenFolders(project.getFile("ext/a/new.txt"));
            assertTrue(Files.isSymbolicLink(hidden) && Files.isDirectory(other.resolve("a")));

            project.getFolder("ext").delete(IResource.NONE, null);
            project.refreshLocal(IResource.DEPTH_INFINITE, null);
            Files.delete(other.resolve("a")); // the workspace takes no link over a folder it knows
            project.getFolder("ext").refreshLocal(IResource.DEPTH_INFINITE, null);
            project.getFolder("ext/a").createLink(IPath.fromOSString(linked.toString()), IResource.NONE, null);
            Files.createDirectory(other.resolve("a"));
            WritePlace.removeHiddenFolders(project.getFile("ext/a/new.txt"));
            assertTrue(Files.isDirectory(other.resolve("a")), "outside the project");
        } finally {
            Files.deleteIfExists(hidden);
            leave(dir);
        }
    }

    private void link(String name, Path target) throws Exception {
        project.getFile(name).createLink(IPath.fromOSString(target.toString()), IResource.ALLOW_MISSING_LOCAL, null);
    }

    /** Runs {@code command}, which must fail with exactly {@code error}, each time anew. */
    private void expectRefused(StyledText target, String command, String error) {
        SessionProbe.lua(session, "vim.v.errmsg = ''");
        runCommandLine(target, command);
        waitUntil("the refusal of :" + command, TIMEOUT_MS, () -> error.equals(errmsg()), () -> ": " + errmsg());
    }

    /** Runs {@code command}, which must fail with an error that names {@code code} ({@code E139}). */
    private void expectError(StyledText target, String command, String code) {
        SessionProbe.lua(session, "vim.v.errmsg = ''");
        runCommandLine(target, command);
        waitUntil(code + " for :" + command, TIMEOUT_MS, () -> errmsg().contains(code), () -> ": " + errmsg());
    }

    /** The file's text now, or "" while it cannot be read. */
    private static String textOf(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
