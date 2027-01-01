// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IFile;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.jm6cnddxbwftaks.neovim4eclipse.Activator;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.NeovimSession;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;

/**
 * <em>Neovim → Restart Neovim...</em> ({@link RestartNeovimHandler}): the question comes first, and
 * Cancel keeps the running Neovim; a restart gives a new Neovim, attached to the editor, with the
 * editor's text. What the question says is lost (a {@code :let} variable) is gone, and what it says
 * comes back from ShaDa (a register) is there. The test Neovim's ShaDa file is under
 * {@code target/neovim-home/state} (this module's {@code pom.xml}).
 */
class RestartNeovimEndToEndTest extends EndToEndTestBase {

    private static final int DIALOG_CHECK_MS = 100;

    /**
     * Asks {@code target} for an expression's value. Waits with the event loop running, not with a
     * blocking {@code get()}: right after a restart the new Neovim's attach still has work for the UI
     * thread queued ahead of the answer, and a blocked UI thread would never let it through.
     */
    private static String eval(NeovimSession target, String expression) {
        CompletableFuture<String> answer = new CompletableFuture<>();
        target.evalAsync(expression, answer::complete);
        waitUntil("Neovim's answer to " + expression, TIMEOUT_MS, answer::isDone);
        return answer.getNow(null); // done: no wait
    }

    @Test
    void theCommandAsksFirstAndCancelKeepsNeovim() throws Exception {
        // Closing the question (as Esc would) is Cancel.
        List<String> dialogs = closeModalDialogsWhile(widget);

        runCommand("io.github.jm6cnddxbwftaks.neovim4eclipse.commands.restart");

        assertEquals(List.of(RestartNeovimHandler.TITLE), dialogs);
        assertSame(session, Activator.getDefault().currentSession(), "the same Neovim");
        assertTrue(session.isAlive());
    }

    /**
     * A file {@code :cfdo} changed that no editor shows is in Neovim only, so whatever ends Neovim says so
     * first: {@code :qa} is refused, the restart question names the file, and closing Eclipse asks. After
     * {@code :qa!} nothing is left to ask about.
     */
    @Test
    void nothingEndsNeovimWithoutAWordAboutAChangedFileNoEditorShows() throws Exception {
        assertTrue(exitQuestionWasInstalled, "Eclipse asks when it closes");
        IWorkbench workbench = PlatformUI.getWorkbench();
        NeovimExit exit = new NeovimExit(() -> session);
        createFile("wa.txt", "foo\n");
        createFile("wb.txt", "foo\n");
        assertTrue(exit.preShutdown(workbench, false), "nothing is changed: no question");

        runCommandLine(widget, "vimgrep /foo/j w*.txt");
        runCommandLine(widget, "cfdo %s/foo/BAR/");
        waitUntil("the changed file no editor shows", TIMEOUT_MS,
                () -> NeovimExit.changedIn(session).files().stream().anyMatch(name -> name.endsWith("wa.txt")));

        List<String> texts = new ArrayList<>();
        cancelDialogs(texts);
        assertFalse(exit.preShutdown(workbench, false), "Cancel keeps Eclipse open");
        assertEquals(1, texts.size(), texts.toString());
        assertTrue(texts.get(0).contains("wa.txt"), texts.get(0));
        assertTrue(texts.get(0).contains(NeovimExit.TITLE), texts.get(0));
        assertTrue(exit.preShutdown(workbench, true), "a forced close is not held up");
        RestartNeovimHandler.askAndRestart(widget.getShell());
        assertEquals(2, texts.size(), texts.toString());
        assertTrue(texts.get(1).contains("wa.txt"), texts.get(1));
        workbench.addWorkbenchListener(exit); // as installed: Eclipse's own restart calls it
        try {
            assertFalse(workbench.restart(), "Cancel keeps Eclipse running");
        } finally {
            workbench.removeWorkbenchListener(exit);
        }
        assertEquals(3, texts.size(), texts.toString());
        assertTrue(texts.get(2).contains(NeovimExit.RESTART_TITLE), texts.get(2));
        assertSame(session, Activator.getDefault().currentSession(), "the same Neovim");

        ITextEditor front = (ITextEditor) page().getActiveEditor();
        runCommandLine(widgetOf(front), "qa");
        assertTrue(page().getEditorReferences().length > 0, "nothing closed");
        runCommandLine(widgetOf(front), "qa!");
        waitUntil("every editor closed", TIMEOUT_MS, () -> page().getEditorReferences().length == 0);
        assertTrue(exit.preShutdown(workbench, false), "nothing is left to ask about");
        assertEquals(3, texts.size(), texts.toString());
    }

    /**
     * A plug-in keeps Neovim busy as an insert begins, Eclipse's Paste waits in the queue behind it, and the user
     * restarts Neovim: the text comes back into the document, which nothing else would ever get it from.
     */
    @Test
    void aPasteQueuedForNeovimIsKeptByARestart() {
        SessionProbe.lua(session, "vim.api.nvim_create_autocmd('InsertEnter', { once = true, callback = function() "
                + "vim.schedule(function() vim.uv.sleep(5000) end) end })");
        type(widget, "gg0i");
        waitUntil("the insert", TIMEOUT_MS, session::isTypingMode);
        String before = document.get();
        widget.insert("PQ");
        assertEquals(before, document.get(), "the paste is Neovim's");

        restartNeovimAfterThisTest();
        expectText("PQ" + before);
    }

    /** A plug-in's {@code vim.paste} inserts the text and works on, and the user restarts Neovim: the text stays, once. */
    @Test
    void aPasteThatIsInNeovimIsNotDoubledByARestart() {
        SessionProbe.lua(session, "local paste = vim.paste vim.paste = function(...) paste(...) vim.uv.sleep(5000) end");
        type(widget, "gg0i");
        waitUntil("the insert", TIMEOUT_MS, session::isTypingMode);
        String before = document.get();
        widget.insert("PQ");
        expectText("PQ" + before);

        restartNeovimAfterThisTest();
        settle(); // text given back would be in the document by now
        assertEquals("PQ" + before, document.get());
    }

    /** The text goes into Neovim only while the restart waits for it to quit, when no editor listens any more. */
    @Test
    void aPasteThatReachesNeovimAsItQuitsIsKept() {
        // The added line tells that vim.paste runs; the text comes behind it, once the editor is detached.
        SessionProbe.lua(session, "local paste = vim.paste vim.paste = function(...) "
                + "vim.api.nvim_buf_set_lines(0, -1, -1, false, { 'pasting' }) "
                + "vim.uv.sleep(500) paste(...) vim.uv.sleep(5000) end");
        type(widget, "gg0i");
        waitUntil("the insert", TIMEOUT_MS, session::isTypingMode);
        widget.insert("PQ");
        waitUntil("the paste under way", TIMEOUT_MS, () -> document.get().contains("pasting"));
        assertFalse(document.get().contains("PQ"), "not in yet");
        String before = document.get();

        restartNeovimAfterThisTest();
        expectText("PQ" + before);
    }

    /** Neovim has the text, but Eclipse is too busy to show it before the restart: it is not lost on the way. */
    @Test
    void aPasteEclipseHasNotShownYetIsKeptByARestart(@TempDir Path folder) throws Exception {
        Path inserted = folder.resolve("inserted");
        // The added line tells that vim.paste runs, the file that the text is in.
        SessionProbe.lua(session, "local paste = vim.paste vim.paste = function(...) "
                + "vim.api.nvim_buf_set_lines(0, -1, -1, false, { 'pasting' }) vim.uv.sleep(300) paste(...) "
                + "vim.fn.writefile({}, '" + inserted.toString().replace('\\', '/') + "') vim.uv.sleep(5000) end");
        type(widget, "gg0i");
        waitUntil("the insert", TIMEOUT_MS, session::isTypingMode);
        widget.insert("PQ");
        waitUntil("the paste under way", TIMEOUT_MS, () -> document.get().contains("pasting"));
        String before = document.get();
        TestWait.until("the text in Neovim", () -> Files.exists(inserted),
                () -> "it did not come"); // meanwhile the UI thread shows nothing
        assertEquals(before, document.get());
        assertFalse(before.contains("PQ"), "not shown yet");

        restartNeovimAfterThisTest();
        expectText("PQ" + before);
    }

    /** Neovim waits for the second key of a command, or is stuck: Eclipse says so, and can be closed all the same. */
    @Test
    void aNeovimThatDoesNotAnswerIsSaidNotTakenForNoChanges() throws Exception {
        type(widget, 'f');
        settle();
        List<String> texts = new ArrayList<>();
        cancelDialogs(texts);
        assertFalse(new NeovimExit(() -> session).preShutdown(PlatformUI.getWorkbench(), false));
        assertEquals(1, texts.size(), texts.toString());
        assertTrue(texts.get(0).contains("Neovim does not answer"), texts.get(0));
        type(widget, SWT.ESC);
    }

    /** Closes each modal dialog that opens during this test, as Esc would, and keeps its text in {@code texts}. */
    private void cancelDialogs(List<String> texts) {
        Runnable ended = UiTestSupport.dialogWatchStarted();
        widget.addDisposeListener(e -> ended.run());
        Display display = widget.getDisplay();
        display.timerExec(DIALOG_CHECK_MS, new Runnable() {
            @Override
            public void run() {
                if (widget.isDisposed()) {
                    return;
                }
                for (Shell shell : display.getShells()) {
                    // By title: the progress dialog of a slow answer is Eclipse's to close.
                    if (shell.isVisible() && List.of(NeovimExit.TITLE, NeovimExit.RESTART_TITLE, RestartNeovimHandler.TITLE)
                            .contains(shell.getText())) {
                        texts.add(UiTestSupport.textsOf(shell));
                        shell.close();
                    }
                }
                display.timerExec(DIALOG_CHECK_MS, this);
            }
        });
    }

    /**
     * Get Neovim's swap ({@code NeovimInstaller.SwapGate}) asks the Activator, at the moment of the
     * swap, whether the running Neovim comes from the folder being replaced: then the folder stays,
     * and the new Neovim waits for this restart.
     */
    @Test
    void anInstallLeavesTheFolderTheRunningNeovimComesFrom() {
        Path program = Path.of(session.program());
        assertTrue(program.isAbsolute(), program.toString());
        Path home = program.getParent().getParent(); // <home>/bin/nvim
        AtomicBoolean swapped = new AtomicBoolean();
        assertFalse(Activator.getDefault().swapUnlessRunningFrom(home, () -> {
            swapped.set(true);
            return true;
        }));
        assertFalse(swapped.get(), "the folder Neovim runs from is not swapped");
        assertTrue(Activator.getDefault().swapUnlessRunningFrom(home.resolveSibling("elsewhere"), () -> true),
                "another folder is");
    }

    @Test
    void aRestartStartsANewNeovimAttachedToTheEditor() {
        eval(session, "setreg('a', 'from the old Neovim')");
        eval(session, "execute('let g:set_by_hand = 1')");

        Activator.getDefault().restartNeovim();

        NeovimSession fresh = Activator.getDefault().currentSession();
        assertNotSame(session, fresh, "a new Neovim");
        assertFalse(session.isAlive(), "the old one is stopped");
        waitUntil("Neovim attached again", TIMEOUT_MS, () -> {
            NeovimEditorController c = EditorAttachManager.getInstance().activeControllerForTests();
            return c != null && c.getEditor() == editor && !c.isClosed();
        });
        assertEquals("0", eval(fresh, "exists('g:set_by_hand')"), "what was set by hand is gone");
        assertEquals("from the old Neovim", eval(fresh, "getreg('a')"), "registers come back from ShaDa");
        waitUntil("the editor's text in the new buffer", TIMEOUT_MS,
                () -> "alpha".equals(eval(fresh, "getline(1)")),
                () -> "; line 1 is " + eval(fresh, "getline(1)"));
        assertEquals("alpha\nbeta\ngamma\n", document.get(), "Eclipse's text is kept");
    }

    /**
     * An editor in the background with unsaved changes is a document of the new Neovim's too. Before, a
     * command over many files wrote the file on disk behind it, without the unsaved change, and the
     * editor kept its text without the command's.
     */
    @Test
    void anEditorInTheBackgroundIsADocumentOfTheNewNeovim() throws Exception {
        IFile file = createFile("behind.txt", "one foo\ntwo\n");
        ITextEditor behind = (ITextEditor) IDE.openEditor(page(), file, TEXT_EDITOR, true);
        waitForAttach(behind, "behind.txt");
        documentOf(behind).set("unsaved foo\n");
        page().activate(editor);
        waitForAttach(editor, "test.txt");

        Activator.getDefault().restartNeovim();
        waitForAttach(editor, "test.txt again");
        NeovimSession fresh = Activator.getDefault().currentSession();
        waitUntil("the background document in the new Neovim", TIMEOUT_MS,
                () -> "unsaved foo".equals(eval(fresh, "join(getbufline('behind.txt', 1, '$'), '|')")));
        assertEquals("1", eval(fresh, "getbufvar('behind.txt', '&modified')"), "unsaved there too");
        session = fresh; // for the command line below

        runCommandLine(widget, "vimgrep /foo/j behind.txt");
        runCommandLine(widget, "cfdo %s/foo/BAR/ | update");

        waitUntil("the command's change in the editor, saved", TIMEOUT_MS,
                () -> "unsaved BAR\n".equals(documentOf(behind).get()) && !behind.isDirty(),
                () -> "; the editor has " + documentOf(behind).get());
        assertEquals("unsaved BAR\n", Files.readString(file.getLocation().toPath()));
    }

    /**
     * A Neovim that leaves Eclipse before it took a key or a click ({@code :detach} run by code, as
     * an {@code init.lua} autocommand at {@code FileType} would) is not replaced: the next would leave too, one
     * Neovim after another ({@code Activator.restartAfter}). A dialog says so, and no Neovim starts
     * again, whatever attaches (closing the dialog activates the window, which auto-attaches; an
     * editor switched to), until <i>Restart Neovim</i>. Here an API call stands for the user's code.
     */
    @Test
    void aNeovimThatLeavesBeforeAnyInputIsReplacedOnlyByRestartNeovim() throws Exception {
        ITextEditor other = openOtherFile();
        page().activate(editor);
        Activator.getDefault().restartNeovim();
        NeovimSession fresh = Activator.getDefault().currentSession();
        attachedTo(editor, "test.txt in a new Neovim");
        assertFalse(fresh.tookInput(), "the new Neovim took no key or click of the user's");
        List<String> dialogs = closeModalDialogsWhile(widget);

        eval(fresh, "execute('lua vim.schedule(function() vim.cmd.detach() end)')");

        waitUntil("the dialog that says why", TIMEOUT_MS, () -> dialogs.contains(NeovimLeftNotice.TITLE));
        assertTrue(Activator.getDefault().currentSession() == null, "no new Neovim after the dialog closed");
        assertTrue(EditorAttachManager.getInstance().activeControllerForTests() == null, "the editor is detached");
        page().activate(other);
        EditorAttachManager.getInstance().attachActiveEditor(); // as the window's activation does
        UiTestSupport.runUntilIdle(TIMEOUT_MS);
        assertTrue(Activator.getDefault().currentSession() == null, "no Neovim for an editor switched to");
        assertEquals(List.of(NeovimLeftNotice.TITLE), dialogs, "one dialog, no \"Neovim not started\" notice");
        assertEquals("alpha\nbeta\ngamma\n", document.get(), "Eclipse's text is kept");

        page().activate(editor);
        Activator.getDefault().restartNeovim();
        NeovimSession again = Activator.getDefault().currentSession();
        assertTrue(again != null && again.isAlive(), "Restart Neovim starts one again");
        attachedTo(editor, "test.txt in the Neovim Restart Neovim started");
        page().closeEditor(other, false);
    }

    /** Ends {@code target}'s process as a crash or the Task Manager does, and waits until the session has noticed. */
    private static void kill(NeovimSession target) {
        // By the paths rule: the system names a process by its program's real path, and -Dnvim.path may
        // go through a link.
        Path program = Path.of(target.program());
        ProcessHandle.current().descendants()
                .filter(p -> p.info().command().filter(c -> FilePaths.same(Path.of(c), program)).isPresent())
                .forEach(ProcessHandle::destroyForcibly);
        waitUntil("the session to end", TIMEOUT_MS, () -> !target.isAlive());
    }

    /**
     * A Neovim that ends by itself (a crash, a kill) after the user worked in it is replaced: the
     * editor in front would otherwise stay on the ended session, and {@code dd} would be typed into
     * the file as two letters.
     */
    @Test
    void aNeovimThatCrashedIsReplacedForTheEditorInFront() {
        type(widget, 'j');
        settle();

        kill(session);

        waitUntil("a new Neovim", TIMEOUT_MS, () -> Activator.getDefault().currentSession() != null);
        NeovimSession fresh = Activator.getDefault().currentSession();
        assertNotSame(session, fresh);
        attachedTo(editor, "test.txt in the new Neovim");
        waitUntil("the line that says so", TIMEOUT_MS,
                () -> eval(fresh, "execute('messages')").contains(NeovimLeftNotice.REPLACED));
        UiTestSupport.settle(fresh, TIMEOUT_MS);
        type(widget, "dd");
        waitUntil("dd to delete the caret's line", TIMEOUT_MS, () -> "alpha\ngamma\n".equals(document.get()),
                () -> "; the text is " + document.get());
    }

    /**
     * One that crashes before it took any key or click is not replaced, so that one that always
     * crashes is not started in a loop; the dialog says so, as after a {@code :detach} of the config.
     */
    @Test
    void aNeovimThatCrashedBeforeAnyInputIsNotStartedAgain() {
        Activator.getDefault().restartNeovim();
        NeovimSession fresh = Activator.getDefault().currentSession();
        attachedTo(editor, "test.txt in a new Neovim");
        assertFalse(fresh.tookInput());
        List<String> dialogs = closeModalDialogsWhile(widget);

        kill(fresh);

        waitUntil("the dialog that says why", TIMEOUT_MS, () -> dialogs.contains(NeovimLeftNotice.TITLE));
        UiTestSupport.runUntilIdle(TIMEOUT_MS);
        assertTrue(Activator.getDefault().currentSession() == null, "no new Neovim");
        Activator.getDefault().restartNeovim();
        attachedTo(editor, "test.txt in the Neovim Restart Neovim started");
    }

    /**
     * The new Neovim learns the project folders at its first attach, as the first one did, so
     * {@code gf} onto a closed project file opens its editor instead of Neovim reading the file
     * itself (with its filetype, and the user's language servers). The manual test "After Restart
     * Neovim". Example: test.txt's first line is {@code alpha}, and the project has a file named
     * {@code alpha}; {@code gf} there opens that file's editor.
     */
    @Test
    void aRestartedNeovimKnowsTheProjectFolders() throws Exception {
        IFile alpha = createFile("alpha", "named on line 1\n");
        String path = alpha.getLocation().toOSString().replace("'", "''");
        try {
            Activator.getDefault().restartNeovim();
            NeovimSession fresh = Activator.getDefault().currentSession();
            attachedTo(editor, "test.txt in the new Neovim");
            waitUntil("the new Neovim to know the project", TIMEOUT_MS, () -> "1".equals(eval(fresh,
                    "luaeval(\"package.loaded['neovim4eclipse.project_files'].inside(_A) and 1 or 0\", '" + path + "')")));

            fresh.inputAsync("gg0gf");

            waitUntil("alpha's editor", TIMEOUT_MS, () -> page().getActiveEditor() != null
                    && page().getActiveEditor().getEditorInput() instanceof IFileEditorInput input
                    && input.getFile().equals(alpha));
            attachedTo((ITextEditor) page().getActiveEditor(), "alpha, opened by the new Neovim");
        } finally {
            IEditorPart opened = page().findEditor(new FileEditorInput(alpha));
            if (opened != null) {
                page().closeEditor(opened, false);
            }
        }
    }

    /**
     * The windows of the old Neovim are gone with it; each editor gets a new one in the new Neovim at
     * its next attach (docs/design/WINDOWS.md, the lazy rebuild): two editors, two windows, each in
     * its own tab besides the home tab.
     */
    /** Waits until Neovim is attached to {@code target} (not with waitForAttach: it settles the old session). */
    private static void attachedTo(ITextEditor target, String what) {
        waitUntil(what, TIMEOUT_MS, () -> {
            NeovimEditorController c = EditorAttachManager.getInstance().activeControllerForTests();
            return c != null && c.getEditor() == target && !c.isClosed();
        });
    }

    @Test
    void afterARestartEachEditorGetsANewWindow() throws Exception {
        ITextEditor other = openOtherFile();
        Activator.getDefault().restartNeovim();
        NeovimSession fresh = Activator.getDefault().currentSession();
        attachedTo(other, "other.txt in the new Neovim");
        String otherWindow = eval(fresh, "win_getid()");
        page().activate(editor);
        attachedTo(editor, "test.txt in the new Neovim");
        waitUntil("test.txt's window current", TIMEOUT_MS, () -> !otherWindow.equals(eval(fresh, "win_getid()")));
        assertNotEquals(otherWindow, eval(fresh, "win_getid()"));
        assertEquals("3", eval(fresh, "tabpagenr('$')"), "the home tab and one per editor");
        page().closeEditor(other, false);
    }

    /**
     * The editor does not scroll. The new Neovim's buffer reported its cursor on line 1 before the
     * cursor was placed at the caret; the caret went there and back, and Eclipse left the caret's
     * line at the bottom of the editor (DocumentPush, "The caret stays put meanwhile").
     *
     * <p>The old Neovim must agree on the view before the restart: the caret's move makes it jump to
     * line 151 and centre it (top line 140, Eclipse's 139), and the editor's scroll then makes it 141.
     * Waiting for the UI alone sometimes left the first answer applied last, so the editor was at 139
     * before the restart, which kept it there (found 2026-10-31: about 1 run in 40 on two cores).
     */
    @Test
    void aRestartLeavesTheCaretAndTheScrollPositionAlone() {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= 300; i++) {
            text.append("line ").append(i).append('\n');
        }
        document.set(text.toString());
        settle();
        widget.setCaretOffset(widget.getOffsetAtLine(150));
        waitUntil("the old Neovim's cursor on the caret's line", TIMEOUT_MS,
                () -> "151".equals(eval(session, "line('.')")));
        UiTestSupport.settle(session, TIMEOUT_MS); // its jump's top line applied before the scroll below
        widget.setTopIndex(140);
        waitUntil("the old Neovim and the editor at the same top line", TIMEOUT_MS,
                () -> widget.getTopIndex() == 140 && "141".equals(eval(session, "line('w0')")),
                () -> "; the editor's " + widget.getTopIndex() + ", Neovim's " + eval(session, "line('w0')"));
        UiTestSupport.settle(session, TIMEOUT_MS);
        assertEquals(140, widget.getTopIndex(), "the view before the restart");
        List<Integer> caretLines = new java.util.concurrent.CopyOnWriteArrayList<>();
        widget.addCaretListener(e -> caretLines.add(widget.getLineAtOffset(e.caretOffset)));

        Activator.getDefault().restartNeovim();
        NeovimSession fresh = Activator.getDefault().currentSession();
        waitUntil("the new Neovim's cursor on the caret's line", TIMEOUT_MS,
                () -> "151".equals(eval(fresh, "line('.')")));
        UiTestSupport.settle(fresh, TIMEOUT_MS);

        assertEquals(150, widget.getLineAtOffset(widget.getCaretOffset()), "the caret's line (0-based)");
        assertEquals(140, widget.getTopIndex(), "the editor did not scroll");
        assertFalse(caretLines.contains(0), "the caret never went to line 1: " + caretLines);
    }

    /**
     * A restart keeps the scroll position at every editor height, not only at this window's: the
     * editor's rows seldom fill its height exactly, and how much is left over decides whether a
     * change of the rows under the text (the status line's row made anew) makes Neovim scroll. So
     * the restart runs at as many heights in a row as a line is high, one pixel apart, which covers
     * every leftover. A small window, as on a CI runner: the restart once scrolled the editor by a
     * line at most heights of one ({@code StatusRows}: the attached editor keeps its row).
     */
    @Test
    void aRestartKeepsTheScrollPositionAtEveryEditorHeight() {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= 300; i++) {
            text.append("line ").append(i).append('\n');
        }
        document.set(text.toString());
        settle();
        Shell shell = widget.getShell();
        Point size = shell.getSize();
        boolean maximized = shell.getMaximized();
        List<String> scrolled = new ArrayList<>();
        try {
            for (int h = 520; h < 520 + widget.getLineHeight(); h++) {
                shell.setSize(size.x, h);
                NeovimSession now = Activator.getDefault().currentSession();
                UiTestSupport.settle(now, TIMEOUT_MS);
                widget.setCaretOffset(widget.getOffsetAtLine(150));
                waitUntil("Neovim's cursor on the caret's line", TIMEOUT_MS, () -> "151".equals(eval(now, "line('.')")));
                UiTestSupport.settle(now, TIMEOUT_MS);
                widget.setTopIndex(140);
                waitUntil("Neovim and the editor at the same top line", TIMEOUT_MS,
                        () -> widget.getTopIndex() == 140 && "141".equals(eval(now, "line('w0')")),
                        () -> "; the editor's " + widget.getTopIndex() + ", Neovim's " + eval(now, "line('w0')"));
                UiTestSupport.settle(now, TIMEOUT_MS);
                String beforeRestart = "editor " + widget.getTopIndex() + " nvim w0 " + eval(now, "line('w0')")
                        + " winh " + eval(now, "winheight(0)");

                Activator.getDefault().restartNeovim();
                NeovimSession fresh = Activator.getDefault().currentSession();
                waitUntil("the new Neovim's cursor on the caret's line", TIMEOUT_MS,
                        () -> "151".equals(eval(fresh, "line('.')")));
                UiTestSupport.settle(fresh, TIMEOUT_MS);
                if (widget.getTopIndex() != 140) {
                    scrolled.add(h + "px: top " + widget.getTopIndex() + " (before: " + beforeRestart + "; after: nvim w0 "
                            + eval(fresh, "line('w0')") + " winh " + eval(fresh, "winheight(0)") + ")");
                }
            }
        } finally {
            shell.setSize(size);
            shell.setMaximized(maximized);
            UiTestSupport.settle(Activator.getDefault().currentSession(), TIMEOUT_MS);
        }
        assertEquals(List.of(), scrolled, "the window heights at which the restart scrolled the editor");
    }
}
