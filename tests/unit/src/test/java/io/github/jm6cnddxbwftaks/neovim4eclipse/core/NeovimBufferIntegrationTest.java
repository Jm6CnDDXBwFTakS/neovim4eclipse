// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.Diagnostic;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.QuickfixEntries;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/** One Neovim buffer per Eclipse document, against a real {@code nvim} (skipped when none is found). */
@Tag("integration")
class NeovimBufferIntegrationTest {

    private static final String NVIM = TestNeovim.PATH;

    private static NeovimSession start() throws Exception {
        TestNeovim.require();
        return NeovimSession.start(NVIM, List.of("--clean"));
    }

    private static void waitFor(BooleanSupplier condition, String what) throws Exception {
        long deadline = System.currentTimeMillis() + TestWait.millis();
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(25);
        }
    }

    private static int currentBufnr(NeovimSession s) throws Exception {
        return ((Number) s.lua("return vim.api.nvim_get_current_buf()")).intValue();
    }

    /** Loading the file is not an undo step; later pushes (a format, Eclipse's undo) are. */
    @Test
    void undoRightAfterOpeningKeepsTheLoadedText() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = new DocumentBuffer("");
            s.showBuffer(doc);
            s.setBufferLines(List.of("x", "y"));
            s.input("u");
            assertEquals(List.of("x", "y"), s.getBufferLines());
            s.setBufferLines(List.of("x", "z"));
            s.input("u");
            assertEquals(List.of("x", "y"), s.getBufferLines());
        }
    }

    @Test
    void eachDocumentKeepsItsOwnUndoHistory() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("a1", "a2"));
            s.input("d");
            s.input("d");
            s.showBuffer(b);
            assertTrue(s.isOtherDocumentAttached(a) && !s.isOtherDocumentAttached(b), "pushes go to b's buffer");
            s.setBufferLines(List.of("b1"));
            s.showBuffer(a);
            assertEquals(List.of("a2"), s.getBufferLines());
            s.input("u");
            assertEquals(List.of("a1", "a2"), s.getBufferLines());
        }
    }

    @Test
    void pushingUnchangedTextAddsNoUndoStep() throws Exception {
        try (NeovimSession s = start()) {
            s.showBuffer(new DocumentBuffer(""));
            s.setBufferLines(List.of("x", "y"));
            s.input("d");
            s.input("d");
            s.setBufferLines(List.of("y")); // what a push after the change looks like
            s.input("u");
            assertEquals(List.of("x", "y"), s.getBufferLines());
        }
    }

    @Test
    void pushReplacesOnlyTheChangedLinesSoMarksElsewhereSurvive() throws Exception {
        try (NeovimSession s = start()) {
            s.showBuffer(new DocumentBuffer(""));
            s.setBufferLines(List.of("one", "two", "three"));
            s.input("m");
            s.input("a"); // mark a on line 1
            s.setBufferLines(List.of("one", "TWO", "three"));
            Object markLine = s.lua("return vim.api.nvim_buf_get_mark(0, 'a')[1]");
            assertEquals(1, ((Number) markLine).intValue());
        }
    }

    @Test
    void lineEventsOfOtherBuffersAreNotForwarded() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("a"));
            s.showBuffer(b);
            s.setBufferLines(List.of("b1", "b2"));
            List<BufferChange> changes = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(changes::add);

            s.lua("vim.api.nvim_buf_set_lines(" + a.bufnr() + ", 0, -1, false, {'changed elsewhere'})");
            s.input("d");
            s.input("d");
            waitFor(() -> !changes.isEmpty(), "the attached buffer's change");
            NeovimBarrier.pass(s); // a wrongly forwarded event would have arrived by now
            assertTrue(changes.stream().noneMatch(c -> c.newLines().contains("changed elsewhere")), changes.toString());
        }
    }

    /**
     * Typing {@code :%s/a/X/g} shows Neovim's {@code 'inccommand'} preview ({@code nosplit}, the default,
     * set by the test itself), which Neovim sends as line
     * events without a changedtick and never takes back. None reaches the document's listeners: not
     * while typing, not after Esc (the buffer is back as it was). After Enter the real change does.
     */
    @Test
    void aSubstitutePreviewIsNotAChange() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = new DocumentBuffer("");
            s.showBuffer(doc);
            s.setBufferLines(List.of("alpha", "beta", "gamma"));
            s.lua("vim.o.inccommand = 'nosplit'"); // Neovim's default, set here so the test does not depend on it
            List<BufferChange> changes = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(changes::add);

            s.input(":%s/a/X/g");
            NeovimBarrier.pass(s); // the preview's events would have arrived by now
            s.input("<BS><BS>");   // a second preview, :%s/a/X
            NeovimBarrier.pass(s);
            assertEquals(List.of(), changes, "no change while previewing");

            s.input("<Esc>");
            NeovimBarrier.pass(s);
            assertEquals(List.of(), changes, "none after Esc either");
            assertEquals(List.of("alpha", "beta", "gamma"), s.getBufferLines());

            s.input(":%s/a/X/g<CR>");
            waitFor(() -> changes.stream().anyMatch(c -> c.newLines().contains("XlphX")), "the substitution itself");
        }
    }

    /**
     * A change Neovim makes to a document's buffer clears its "in sync" stamp
     * (DocumentBuffer.syncedStamp), so the next attach pushes the document again; Eclipse's own write
     * does not.
     */
    /**
     * What the synchronizer relies on (sync/SplitLines): a carriage return inside a line
     * arrives as "\r" in the line event, a NUL byte as "\0" (Neovim keeps NUL as "\n" inside a line,
     * and its API turns it back for an RPC client), and lines pushed back come out as Eclipse split
     * them, with a NUL still a NUL.
     */
    @Test
    void carriageReturnsAndNulsInsideALineArriveAsThemselvesAndPushBack() throws Exception {
        try (NeovimSession s = start()) {
            s.showBuffer(new DocumentBuffer(""));
            s.setBufferLines(List.of("a", "b"));
            List<BufferChange> changes = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(changes::add);

            s.lua("vim.api.nvim_buf_set_lines(0, 0, 1, true, {'\\ra', 'x\\0y'})");
            waitFor(() -> changes.stream().anyMatch(c -> c.newLines().equals(List.of("\ra", "x\0y"))),
                    "the change with a carriage return and a NUL, as they are: " + changes);

            s.setBufferLines(List.of("", "a", "x\0y", "b")); // Eclipse's lines, as the push sends them
            assertEquals(4, ((Number) s.lua("return vim.api.nvim_buf_line_count(0)")).intValue());
            assertEquals(0, ((Number) s.lua("return vim.api.nvim_buf_get_lines(0, 2, 3, true)[1]:byte(2)")).intValue(),
                    "the NUL is still one");
        }
    }

    @Test
    void aChangeNeovimMakesToABufferClearsItsInSyncStamp() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("a"));
            s.showBuffer(b);
            s.setDocumentBufferLines(a, List.of("a", "by Eclipse"));
            a.markInSyncAt(7);
            NeovimBarrier.pass(s);
            assertTrue(a.isInSyncAt(7), "the echo of Eclipse's own write");

            s.lua("vim.api.nvim_buf_set_lines(" + a.bufnr() + ", 0, -1, false, {'by Neovim'})");
            waitFor(() -> !a.isInSyncAt(7), "the change to clear it");
        }
    }

    /** {@code :bufdo} edits buffers that are not attached; each change goes to that document's listener. */
    @Test
    void changesToADocumentThatIsNotAttachedGoToItsOwnListener() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("a old"));
            s.showBuffer(b);
            s.setBufferLines(List.of("b old"));
            List<BufferChange> ofA = new CopyOnWriteArrayList<>();
            List<BufferChange> ofB = new CopyOnWriteArrayList<>();
            List<BufferChange> attached = new CopyOnWriteArrayList<>();
            s.addUnattachedChangeListener(a, ofA::add);
            s.addUnattachedChangeListener(b, ofB::add);
            s.addBufferChangeListener(attached::add);

            s.command("bufdo s/old/new/");

            waitFor(() -> !ofA.isEmpty() && !attached.isEmpty(), "both changes");
            assertEquals(new BufferChange(0, 1, List.of("a new")), ofA.get(0));
            assertTrue(attached.stream().anyMatch(c -> c.newLines().contains("b new")), attached.toString());
            assertEquals(List.of(), ofB, "b is attached: its change goes to the attached editor");
        }
    }

    /** A buffer that has not got its document's text yet: what a plug-in writes there is not the document's. */
    @Test
    void aChangeOfABufferWithoutItsDocumentsTextIsNotTheDocuments() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.showBuffer(b);
            List<BufferChange> ofA = new CopyOnWriteArrayList<>();
            s.addUnattachedChangeListener(a, ofA::add);
            String header = "vim.api.nvim_buf_set_lines(" + a.bufnr() + ", 0, 0, false, {'header'})";

            s.lua(header);
            NeovimBarrier.pass(s);
            assertEquals(List.of(), ofA);

            s.showBuffer(a);
            s.setBufferLines(List.of("text"));
            s.showBuffer(b);
            s.lua(header);
            NeovimBarrier.pass(s);
            assertEquals(List.of(new BufferChange(0, 0, List.of("header"))), ofA);
        }
    }

    /**
     * Eclipse's change to a document in the background reaches its buffer, without coming back as a
     * line event; a buffer that was never attached (so does not exist yet) is left alone.
     */
    @Test
    void eclipseWritesADocumentBufferThatIsNotAttachedWithoutAnEcho() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("one", "two"));
            s.showBuffer(b);
            s.setBufferLines(List.of("b"));
            List<BufferChange> ofA = new CopyOnWriteArrayList<>();
            s.addUnattachedChangeListener(a, ofA::add);

            assertTrue(s.setDocumentBufferLines(a, List.of("one", "TWO")));

            assertEquals(List.of("one", "TWO"), s.lua("return vim.api.nvim_buf_get_lines(" + a.bufnr() + ", 0, -1, false)"));
            assertEquals(List.of("b"), s.getBufferLines(), "the attached buffer is untouched");
            s.lua("vim.api.nvim_buf_set_lines(" + a.bufnr() + ", 0, 1, false, {'ONE'})"); // Neovim's own change...
            waitFor(() -> !ofA.isEmpty(), "Neovim's own change");
            assertEquals(List.of(new BufferChange(0, 1, List.of("ONE"))), ofA, "...is the only one reported");
            assertFalse(s.setDocumentBufferLines(new DocumentBuffer(""), List.of("x")), "never attached");
        }
    }

    /**
     * Only the line events between the two {@code eclipse_echo} notifications are the echo of
     * Eclipse's write (LuaScripts.SET_DOCUMENT_LINES); a change Neovim makes by itself right before
     * or after them is reported. One script sends all of it, so Neovim sends it in exactly this
     * order: a change, the echo pair around a change, a change.
     */
    @Test
    void onlyTheChangeBetweenTheEchoNotificationsIsDropped() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("one", "two", "three"));
            s.showBuffer(b);
            List<BufferChange> ofA = new CopyOnWriteArrayList<>();
            s.addUnattachedChangeListener(a, ofA::add);
            int buf = a.bufnr();

            s.lua("local chan, buf = vim.g.neovim4eclipse_channel, " + buf + "\n"
                    + "vim.api.nvim_buf_set_lines(buf, 0, 1, false, {'before'})\n"
                    + "vim.rpcnotify(chan, 'eclipse_echo', buf, true)\n"
                    + "vim.api.nvim_buf_set_lines(buf, 1, 2, false, {'echo'})\n"
                    + "vim.rpcnotify(chan, 'eclipse_echo', buf, false)\n"
                    + "vim.api.nvim_buf_set_lines(buf, 2, 3, false, {'after'})");

            waitFor(() -> ofA.size() >= 2, "the changes before and after the echo");
            NeovimBarrier.pass(s);
            assertEquals(List.of(new BufferChange(0, 1, List.of("before")), new BufferChange(2, 3, List.of("after"))),
                    ofA, "the change between the notifications is the echo");
        }
    }

    /**
     * A push's answer comes at its place among Neovim's changes ({@code BufferPort.setBufferLines}'s
     * {@code written}), so an edit a plug-in makes in answer to the pushed text always comes after
     * it: here to the first load, and to a push that changes one line.
     */
    @Test
    void aPluginsAnswerToAPushComesAfterThePushIsWritten() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            s.showBuffer(a);
            List<String> order = new CopyOnWriteArrayList<>();
            for (String first : List.of("one", "ONE")) {
                // Set again for each push: it answers once. Settled first, so that the push is what it answers.
                NeovimBarrier.pass(s);
                s.lua("vim.api.nvim_create_autocmd('TextChanged', { buffer = " + a.bufnr() + ", once = true, "
                        + "callback = function() vim.api.nvim_buf_set_lines(0, -1, -1, true, { 'answer' }) end })");
                order.clear();
                Consumer<BufferChange> listener = change -> order.add(change.newLines().toString());
                s.addBufferChangeListener(listener);
                s.setBufferLines(List.of(first, "two"), () -> order.add("written"));
                waitFor(() -> order.contains("[answer]"), "the plug-in's answer to " + first);
                s.removeBufferChangeListener(listener);
                assertEquals(List.of("written", "[answer]"), order.subList(order.indexOf("written"), order.size()));
            }
            assertEquals(List.of("ONE", "two", "answer"), s.getBufferLines());
        }
    }

    /** Eclipse's write of lines the buffer already has changes nothing and reports nothing. */
    @Test
    void eclipsesWriteOfEqualLinesChangesNothing() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("same"));
            s.showBuffer(b);
            Object tick = s.lua("return vim.api.nvim_buf_get_changedtick(" + a.bufnr() + ")");

            assertTrue(s.setDocumentBufferLines(a, List.of("same")));

            assertEquals(tick, s.lua("return vim.api.nvim_buf_get_changedtick(" + a.bufnr() + ")"));
        }
    }

    @Test
    void neovimSwitchingToAnotherDocumentIsReportedButEclipsesOwnSwitchesAreNot() throws Exception {
        try (NeovimSession s = start()) {
            List<Integer> entered = new CopyOnWriteArrayList<>();
            s.setBufferEnterHandler(entered::add);
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.showBuffer(b);
            NeovimBarrier.pass(s); // their BufEnter notifications have been handled
            assertTrue(entered.isEmpty(), "Eclipse's own switches: " + entered);

            s.command("buffer " + a.bufnr());
            waitFor(() -> entered.contains(a.bufnr()), "the jump to the other document");
        }
    }

    /**
     * {@code :bufdo} enters every buffer. The handler hears of each, and {@code getEnteredBufnr}
     * names the last one, so the editor can skip the buffers Neovim has already left.
     */
    @Test
    void theLastBufferEnteredIsKnownWhenACommandWalksThroughSeveral() throws Exception {
        try (NeovimSession s = start()) {
            List<Integer> entered = new CopyOnWriteArrayList<>();
            s.setBufferEnterHandler(entered::add);
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            DocumentBuffer c = new DocumentBuffer("");
            s.showBuffer(a); // created in this order, so numbered a < b < c
            s.showBuffer(b);
            s.showBuffer(c);
            s.showBuffer(b);
            assertEquals(b.bufnr(), s.getEnteredBufnr(), "Eclipse's own switch");

            s.command("bufdo let b:visited = 1"); // a, b, c in buffer-number order: ends in c
            waitFor(() -> entered.size() >= 2, "the walk");
            assertEquals(List.of(a.bufnr(), c.bufnr()), entered, "b is attached, so only a and c are reported");
            assertEquals(c.bufnr(), s.getEnteredBufnr());

            s.command("buffer " + a.bufnr());
            waitFor(() -> s.getEnteredBufnr() == a.bufnr(), "the jump to a");
        }
    }

    @Test
    void enteringABufferThatIsNoDocumentSwitchesBack() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferEnterHandler(bufnr -> { });
            DocumentBuffer a = new DocumentBuffer("");
            s.showBuffer(a);
            s.command("enew");
            waitFor(() -> {
                try {
                    return currentBufnr(s) == a.bufnr();
                } catch (Exception e) {
                    return false;
                }
            }, "Neovim to return to the attached buffer");
        }
    }

    @Test
    void documentBuffersAreNamedListedAndNeverWrittenByNeovim() throws Exception {
        try (NeovimSession s = start()) {
            String name = System.getProperty("java.io.tmpdir") + "/neovim4eclipse-test/Example.java";
            DocumentBuffer a = new DocumentBuffer(name);
            s.showBuffer(a);
            int buf = a.bufnr();
            // The same file, not the same text: Neovim 0.13 on Windows gives the name back with / for \.
            String got = (String) s.lua("return vim.api.nvim_buf_get_name(" + buf + ")");
            assertTrue(FilePaths.same(Path.of(name), Path.of(got)), () -> name + " named " + got);
            assertEquals("acwrite", s.lua("return vim.bo[" + buf + "].buftype"), "written only through Eclipse");
            assertEquals("", s.lua("return vim.bo[" + buf + "].filetype"));
            assertEquals(Boolean.TRUE, s.lua("return vim.bo[" + buf + "].buflisted"));
            // Only the document is listed: the empty start-up buffer is gone.
            assertEquals(1, ((Number) s.lua("return #vim.fn.getbufinfo({ buflisted = 1 })")).intValue());
        }
    }

    /**
     * A save Eclipse could not do fails the write the way a real failed write does
     * ({@code E212: Can't open file for writing}): the command reports the error to whoever ran it,
     * so {@code :w | q} does not go on and {@code :bufdo update} stops there.
     */
    @Test
    void aFailedSaveFailsTheWriteAndTheBufferStaysModified() throws Exception {
        try (NeovimSession s = start()) {
            s.setWriteHandler((document, request) -> DocumentWrite.Result.failed("Eclipse could not save A.txt: read-only"));
            DocumentBuffer a = new DocumentBuffer(System.getProperty("java.io.tmpdir") + "/neovim4eclipse-test/A.txt");
            s.showBuffer(a);
            s.setBufferLines(List.of("a"));
            s.input("x");

            Exception failed = assertThrows(Exception.class, () -> s.command("write"));

            assertTrue(String.valueOf(failed.getMessage()).contains("Eclipse could not save A.txt: read-only"),
                    String.valueOf(failed.getMessage()));
            assertEquals(Boolean.TRUE, s.lua("return vim.bo.modified"), ":update tries again");

            // Typed (or from a mapping) rather than through the API: the error is a message, with
            // Neovim's header for an error in an autocommand, which Neovim shows (ui2). Through
            // :execute, since a typed :write is handed to Eclipse (LuaScripts.HOST_COMMANDS).
            s.input(":execute 'write'<CR>");
            waitFor(() -> Ui2Text.shown(s).contains("Error in BufWriteCmd Autocommands for \"<buffer=" + a.bufnr() + ">\":")
                    && Ui2Text.shown(s).contains("Eclipse could not save A.txt: read-only"), "the error: " + Ui2Text.shown(s));
        }
    }

    /**
     * Neovim's {@code 'modified'} follows Eclipse's dirty flag: set or cleared on request, and kept
     * through a push of Eclipse's text (writing lines would mark the buffer modified, though a
     * revert is not dirty). So {@code :update} writes exactly what Eclipse would save.
     */
    @Test
    void modifiedFollowsEclipsesDirtyFlag() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer(System.getProperty("java.io.tmpdir") + "/neovim4eclipse-test/A.txt");
            s.showBuffer(a);
            s.setModifiedAsync(a, true); // an editor with unsaved changes, attached
            waitFor(() -> a.eclipseDirty, "the flag recorded");
            s.setBufferLines(List.of("a"));
            assertEquals(Boolean.TRUE, s.lua("return vim.bo.modified"), "the first load keeps it modified");

            s.setModifiedAsync(a, false); // Ctrl+S in Eclipse; queued on the input thread
            waitFor(() -> Boolean.FALSE.equals(lua(s, "return vim.bo.modified")), "'modified' cleared");

            s.setBufferLines(List.of("b")); // :e! in Eclipse: the saved text comes back, not dirty
            assertEquals(Boolean.FALSE, s.lua("return vim.bo.modified"), "the push keeps Eclipse's flag");
            s.setModifiedAsync(a, true);
            waitFor(() -> Boolean.TRUE.equals(lua(s, "return vim.bo.modified")), "'modified' set");
        }
    }

    /**
     * Neovim has the lines when only the request after the write fails, so the push succeeded. A
     * {@code vim.bo} that refuses {@code modified} stands for a plug-in that keeps Neovim busy past that
     * request's time.
     */
    @Test
    void aPushSucceedsThoughModifiedCouldNotBeSetAfterIt() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer(System.getProperty("java.io.tmpdir") + "/neovim4eclipse-test/A.txt");
            s.showBuffer(a);
            s.lua("""
                    local bo = vim.bo
                    vim.bo = setmetatable({}, { __newindex = bo, __index = function(_, key)
                      if type(key) ~= 'number' then return bo[key] end
                      return setmetatable({}, { __index = bo[key], __newindex = function(_, name, value)
                        if name == 'modified' then error('refused') end
                        bo[key][name] = value
                      end })
                    end })
                    return true
                    """);
            s.setBufferLines(List.of("a", "b")); // the first load
            s.setBufferLines(List.of("a", "c"));
            assertTrue(s.setBufferRegion(0, 1, List.of("x")));
            assertTrue(s.setDocumentBufferLines(a, List.of("x", "d")));
            assertEquals(List.of("x", "d"), s.getBufferLines());
        }
    }

    private static Object lua(NeovimSession s, String code) {
        try {
            return s.lua(code);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A typed {@code :w} is Neovim's write (B2b): its write hook asks Eclipse to save, passing
     * {@code ++p}, and shows the message Eclipse answers, as Vim shows {@code "A.txt" 1L, 2B written}.
     * {@code :w !cmd} pipes the text instead and asks Eclipse nothing.
     */
    @Test
    void aTypedWriteAsksEclipseAndShowsTheWrittenMessage(@TempDir Path dir) throws Exception {
        // dir: where the file would be, a JUnit @TempDir (deleted after the test; the fake write
        // handler writes nothing there).
        try (NeovimSession s = start()) {
            List<String> asked = new CopyOnWriteArrayList<>();
            s.setWriteHandler((document, request) -> {
                asked.add(document.name() + " " + request.kind() + (request.createFolders() ? " ++p" : "")
                        + (request.target().isEmpty() ? "" : " " + request.target()));
                return DocumentWrite.Result.saved("\"A.txt\" 1L, 2B written");
            });
            DocumentBuffer a = new DocumentBuffer(dir.resolve("A.txt").toString());
            s.showBuffer(a);
            s.setBufferLines(List.of("a"));

            s.input(":w ++p<CR>");
            waitFor(() -> Ui2Text.shown(s).contains("\"A.txt\" 1L, 2B written"), "the written message: " + Ui2Text.shown(s));
            assertEquals(List.of(a.name() + " OWN ++p"), asked);

            // A copy names its file in full: Neovim resolves the name typed in its current folder.
            Path copy = dir.resolve("copy.txt");
            s.input(":w " + copy + "<CR>");
            waitFor(() -> asked.size() == 2, "the copy: " + asked);
            assertEquals(a.name() + " COPY " + copy, asked.get(1));

            // A filter command every system has: cmd has no cat, and /dev/null is nul there (a run
            // from Git Bash finds its cat, a run from PowerShell does not).
            s.input(PlatformUtil.isWindows() ? ":w !sort >nul<CR>" : ":w !cat >/dev/null<CR>");
            s.lua("return 0"); // the keys before it are done
            assertEquals(2, asked.size(), ":w !cmd is no write of the file: " + asked);
        }
    }

    /**
     * Closing a document keeps its buffer as Vim's {@code :bd} does: unloaded and unlisted, with its
     * number (docs/design/BUFFER_NUMBERS.md). A closed attached buffer falls back to the home buffer.
     */
    @Test
    void closingADocumentUnloadsItsBufferAndAClosedAttachedBufferFallsBackToHome() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(a);
            s.showBuffer(b);
            int aBuf = a.bufnr();
            int bBuf = b.bufnr();

            s.closeBufferAsync(a);
            waitFor(() -> !a.isOpenIn(s), "buffer a to close");
            waitFor(() -> unloadedButKept(s, aBuf), "buffer a to be unloaded, and kept");
            assertEquals(bBuf, s.getAttachedBufnr());

            s.closeBufferAsync(b);
            waitFor(() -> s.getAttachedBufnr() != bBuf, "the attached buffer to fall back");
            // The session records the fallback before Neovim has switched: on a slow machine (the
            // macOS CI runner) Neovim's current buffer was still b right after. Wait for Neovim too.
            waitFor(() -> {
                try {
                    return currentBufnr(s) != bBuf;
                } catch (Exception e) {
                    return false;
                }
            }, "Neovim to leave buffer b");
            // And for the unload, as for a above: it comes a moment after Neovim leaves b.
            waitFor(() -> unloadedButKept(s, bBuf), "buffer b to be unloaded, and kept");
            assertFalse(b.isOpenIn(s));
        }
    }

    /** A file's next document gets the buffer of its closed one: the same number, as after Vim's :bd. */
    @Test
    void aReopenedFileGetsItsBufferNumberBack() throws Exception {
        try (NeovimSession s = start()) {
            String name = System.getProperty("java.io.tmpdir") + "/neovim4eclipse-test/Reopened.txt";
            DocumentBuffer first = new DocumentBuffer(name);
            DocumentBuffer other = new DocumentBuffer(System.getProperty("java.io.tmpdir") + "/neovim4eclipse-test/Other.txt");
            s.showBuffer(first);
            s.showBuffer(other);
            int number = first.bufnr();
            s.closeBufferAsync(first);
            waitFor(() -> unloadedButKept(s, number), "the closed buffer to be unloaded");

            DocumentBuffer again = new DocumentBuffer(name);
            s.showBuffer(again);
            assertEquals(number, again.bufnr(), "the buffer :bd kept, not a new one");
        }
    }

    /** Whether buffer {@code bufnr} exists, unloaded and unlisted, as Vim's :bd leaves it. */
    private static boolean unloadedButKept(NeovimSession s, int bufnr) {
        try {
            return Boolean.TRUE.equals(s.lua("return vim.api.nvim_buf_is_valid(" + bufnr + ")"
                    + " and not vim.api.nvim_buf_is_loaded(" + bufnr + ") and not vim.bo[" + bufnr + "].buflisted"));
        } catch (Exception e) {
            return false;
        }
    }

    /** A listing shows the document buffers, and a listing's error is shown, by Neovim (ui2). */
    @Test
    void listingsShowTheDocumentBuffersAndTheirErrors() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer(System.getProperty("java.io.tmpdir") + "/neovim4eclipse-test/A.txt");
            s.showBuffer(a);
            s.commandAsync("ls");
            waitFor(() -> Ui2Text.shown(s).contains("A.txt"), "the one-line :ls: " + Ui2Text.shown(s));
            s.commandAsync("marks q");
            waitFor(() -> Ui2Text.shown(s).contains("E283:"), "no marks matching \"q\": " + Ui2Text.shown(s));
        }
    }

    /**
     * A document's lines, its problems and a quickfix list go to Neovim as one list each, however
     * long. Sent as one argument each, Lua's stack overflowed from about 33,000 lines (the load
     * failed, the editor showed an empty buffer), and the embedded Neovim exited from about 65,500: a cloned repository's file of 70,000 lines, or a
     * workspace with about 9,400 problems in :Eproblems, ended the Neovim every editor shares.
     */
    @Test
    void seventyThousandLinesAndTwelveThousandProblemsReachNeovim() throws Exception {
        int many = 70_000;
        List<String> lines = IntStream.range(0, many).mapToObj(i -> "line " + i).toList();
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(lines); // the first load (LOAD_WITHOUT_UNDO)
            assertEquals(many, ((Number) s.lua("return vim.api.nvim_buf_line_count(0)")).intValue());

            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(b);
            s.reloadDocumentAsync(a, lines.reversed()); // RELOAD_DOCUMENT_BUFFER, into a buffer not shown
            waitFor(() -> ("line " + (many - 1)).equals(firstLineOf(s, a.bufnr)), "the reload");
            s.showBuffer(a);

            int problems = 12_000;
            s.setDiagnosticsAsync(a, IntStream.range(0, problems)
                    .mapToObj(i -> new Diagnostic(i, 0, i, 1, Diagnostic.Severity.WARN, "w" + i)).toList());
            waitFor(() -> problems == count(s, "#vim.diagnostic.get(" + a.bufnr + ")"), "the problems");
            s.setQuickfixAsync(QuickfixEntries.Kind.PROBLEMS, "", QuickfixEntries.Mode.COMMAND, false,
                    IntStream.range(0, problems).mapToObj(i -> new QuickfixEntries.Entry(a.bufnr, "", "", i + 1, 1,
                            Diagnostic.Severity.WARN, "w" + i)).toList());
            waitFor(() -> problems == count(s, "#vim.fn.getqflist()"), "the quickfix list");
            assertEquals(2L, ((Number) s.lua("return 1 + 1")).longValue(), "Neovim is still there");
        }
    }

    /** An editor in the background when Neovim was restarted: its document's buffer, not the file on disk. */
    @Test
    void aDocumentOpenedInTheBackgroundIsNotReadFromDisk(@TempDir Path folder) throws Exception {
        Path file = Files.writeString(folder.resolve("b.txt"), "disk foo\n");
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            s.showBuffer(a);
            DocumentBuffer b = new DocumentBuffer(file.toString());
            s.setModifiedAsync(b, true);
            assertFalse(s.setDocumentBufferLines(b, List.of("eclipse foo")), "it has no buffer yet");
            s.openDocumentBuffer(b);
            assertFalse(b.isLoaded());
            assertTrue(s.setDocumentBufferLines(b, List.of("eclipse foo")));
            assertTrue(b.isLoaded());
            assertEquals(1, count(s, "vim.bo[" + b.bufnr + "].modified and 1 or 0"), "its unsaved changes");
            assertEquals(0, count(s, "vim.fn.undotree(" + b.bufnr + ").seq_last"), "the first load is no undo step");
            assertEquals("eclipse foo", firstLineOf(s, b.bufnr));
            assertEquals("acwrite", s.lua("return vim.bo[" + b.bufnr + "].buftype"));
            assertEquals(a.bufnr, count(s, "vim.api.nvim_get_current_buf()"), "Neovim stays where it was");
        }
    }

    /** Wiped where the plug-in cannot see it, between the buffer and its text: no push that worked. */
    @Test
    void theFirstLoadOfAWipedBufferDidNotHappen() throws Exception {
        try (NeovimSession s = start()) {
            s.showBuffer(new DocumentBuffer(""));
            DocumentBuffer b = new DocumentBuffer("");
            s.openDocumentBuffer(b);
            s.lua("vim.cmd('noautocmd bwipeout! " + b.bufnr + "')");
            assertFalse(s.setDocumentBufferLines(b, List.of("eclipse")));
        }
    }

    private static String firstLineOf(NeovimSession s, int bufnr) {
        try {
            return String.valueOf(s.lua("return vim.api.nvim_buf_get_lines(" + bufnr + ", 0, 1, false)[1]"));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static int count(NeovimSession s, String expression) {
        try {
            return ((Number) s.lua("return " + expression)).intValue();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /**
     * A plug-in works on each write of Eclipse's text for longer than a request is waited for
     * ({@code Rpc.TIMEOUT_SEC}; here until the test has seen the wait). Given up, the text would arrive later
     * and take out what Neovim added meanwhile. Both ways of writing: the attached buffer and another.
     */
    @Test
    void aWriteIsWaitedForAsLongAsNeovimIsBusy(@TempDir Path dir) throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer shown = new DocumentBuffer("");
            DocumentBuffer other = new DocumentBuffer("");
            for (DocumentBuffer document : List.of(other, shown)) {
                s.showBuffer(document);
                s.setBufferLines(List.of("a"));
            }
            s.busyWait().checkAfter(50);
            expectWaitedFor(s, shown, dir.resolve("1"), () -> s.setBufferLines(List.of("a", "b")));
            expectWaitedFor(s, other, dir.resolve("2"), () -> s.setDocumentBufferLines(other, List.of("a", "b"), () -> { }));
        }
    }

    private static void expectWaitedFor(NeovimSession s, DocumentBuffer document, Path over, Callable<?> write)
            throws Exception {
        s.lua("vim.api.nvim_buf_attach(" + document.bufnr + ", false, { on_lines = function()"
                + " while not vim.uv.fs_stat([[" + over + "]]) do vim.uv.sleep(5) end return true end })");
        CompletableFuture<Object> written = new CompletableFuture<>();
        s.runAsync("write", () -> {
            try {
                written.complete(write.call());
            } catch (Exception e) {
                written.completeExceptionally(e);
            }
        });
        try {
            waitFor(() -> s.busyWait().isLong(), "the write to wait for a busy Neovim");
        } finally {
            Files.createFile(over);
        }
        written.get(TestWait.millis(), TimeUnit.MILLISECONDS); // no TimeoutException from the write
        assertEquals(List.of("a", "b"), s.lua("return vim.api.nvim_buf_get_lines(" + document.bufnr + ", 0, -1, false)"));
    }
}
