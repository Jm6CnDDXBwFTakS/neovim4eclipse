// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions.Region;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/**
 * Eclipse's folds in a real Neovim through the session (docs/design/FOLDING.md): the opt-out read at
 * start, {@link NeovimSession#setFoldsAsync}, and the closed folds heard after keys sent one at a
 * time, as Eclipse sends them. What the Lua does in detail is the fold specs
 * ({@code folds_spec.lua} and beside it); here only what needs the session: the start-up read, the
 * input thread, the snapshot's second flag and the listener. Skipped when no {@code nvim} is found.
 */
@Tag("integration")
class NeovimFoldsIntegrationTest {

    private static final String NVIM = TestNeovim.PATH;

    /** The number the folds below are sent with, as editor/FoldMirror numbers its lists. */
    private static final long LIST = 7;

    /** A class 1-20 (index 0) with methods 3-8 (1) and 10-15 (2), all open. */
    private static final List<FoldRegions.Fold> CLASS = FoldRegions.forNeovim(List.of(
            new Region(1, 20, false), new Region(3, 8, false), new Region(10, 15, false)));

    private static NeovimSession start(String... extraArgs) throws Exception {
        TestNeovim.require();
        List<String> args = new ArrayList<>(List.of("--clean"));
        args.addAll(List.of(extraArgs));
        return NeovimSession.start(NVIM, args);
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

    /** A shown document buffer with 30 numbered lines and the class's folds sent. */
    private static DocumentBuffer documentWithFolds(NeovimSession s) throws Exception {
        return documentWithFolds(s, "");
    }

    /** As {@link #documentWithFolds(NeovimSession)}, in a buffer named {@code name} ("": none). */
    private static DocumentBuffer documentWithFolds(NeovimSession s, String name) throws Exception {
        DocumentBuffer doc = new DocumentBuffer(name);
        s.showBuffer(doc);
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            lines.add("line " + i);
        }
        s.setBufferLines(lines);
        AtomicBoolean skipped = new AtomicBoolean();
        s.setFoldsAsync(doc, LIST, true, CLASS, FoldRegions.Kept.NONE, () -> skipped.set(true));
        waitFor(() -> mirrored(s), "the folds to arrive");
        NeovimBarrier.pass(s);
        assertFalse(skipped.get(), "set: no skip heard");
        return doc;
    }

    private static boolean mirrored(NeovimSession s) {
        try {
            return Boolean.TRUE.equals(s.lua("return vim.b.neovim4eclipse_folds == true"));
        } catch (Exception e) {
            return false;
        }
    }

    private static void keys(NeovimSession s, String... keys) throws Exception {
        for (String key : keys) {
            s.input(key);
        }
    }

    private static int cursorLine(NeovimSession s) throws Exception {
        return ((Number) s.lua("return vim.fn.line('.')")).intValue();
    }

    /**
     * As at an editor's attach: the push that creates the buffer is queued, and the folds right
     * after it, before the buffer has a number. The folds must still reach that buffer.
     */
    @Test
    void foldsQueuedBehindThePushThatCreatesTheBufferArrive() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = new DocumentBuffer("");
            s.runAttachSetup(() -> {
                try {
                    s.showBuffer(doc);
                    s.setBufferLines(List.of("a", "b", "c", "d"));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            s.setFoldsAsync(doc, LIST, true, FoldRegions.forNeovim(List.of(new Region(2, 3, true))), FoldRegions.Kept.NONE, () -> { });
            waitFor(() -> mirrored(s), "the folds to arrive");
            assertEquals(2, ((Number) s.lua("return vim.fn.foldclosed(3)")).intValue());
        }
    }

    /**
     * A collapse Eclipse ignored (editor/FoldMirror, "Folds Eclipse refuses"): the reopen opens that
     * fold alone, one level, the closed folds it shows are heard at once, without a key, and then
     * {@code done} runs. A reopen for a buffer Neovim does not have is skipped, and {@code done}
     * runs too: the mirror must hear that it is no longer on its way.
     */
    @Test
    void aReopenOpensOneLevelAndTheClosedFoldsItShowsAreHeard() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            List<FoldState> heard = new CopyOnWriteArrayList<>();
            s.addFoldStateListener(heard::add);
            keys(s, "z", "M");
            assertEquals(List.of(0), heard.get(heard.size() - 1).closed());

            AtomicBoolean stale = new AtomicBoolean();
            s.reopenFoldsAsync(doc, LIST + 1, List.of(0), () -> stale.set(true));
            waitFor(stale::get, "done for a list the buffer does not have");
            assertEquals(1, ((Number) s.lua("return vim.fn.foldclosed(1)")).intValue(), "its indexes name nothing here");

            AtomicBoolean done = new AtomicBoolean();
            s.reopenFoldsAsync(doc, LIST, List.of(0), () -> done.set(heard.get(heard.size() - 1).closed().equals(List.of(1, 2))));
            waitFor(done::get, "the methods zM closed, heard after the reopen, before done");
            assertEquals(new FoldState(doc.bufnr(), LIST, List.of(1, 2)), heard.get(heard.size() - 1));
            assertEquals(-1, ((Number) s.lua("return vim.fn.foldclosed(1)")).intValue(), "the class is open");

            AtomicBoolean skipped = new AtomicBoolean();
            s.reopenFoldsAsync(new DocumentBuffer(""), LIST, List.of(0), () -> skipped.set(true));
            waitFor(skipped::get, "done for a buffer Neovim does not have");
        }
    }

    /**
     * Folds for a buffer Neovim's window does not show are not set, and the caller hears so: Neovim
     * keeps the list before, and editor/FoldMirror sends this one again when a report names that one.
     */
    @Test
    void foldsForABufferNotInTheWindowAreReportedSkipped() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            DocumentBuffer other = new DocumentBuffer("");
            s.showBuffer(other);
            s.setBufferLines(List.of("a", "b", "c"));
            AtomicBoolean skipped = new AtomicBoolean();
            s.setFoldsAsync(doc, LIST + 1, true, CLASS, FoldRegions.Kept.NONE, () -> skipped.set(true));
            waitFor(skipped::get, "the skip heard");
            assertEquals(LIST, ((Number) s.lua("return vim.b[" + doc.bufnr() + "].neovim4eclipse_folds_list")).longValue(),
                    "Neovim keeps the list before");
        }
    }

    /**
     * A {@code zc} whose report Eclipse dropped (a reconcile sent a new list meanwhile): the new list
     * names the method open but keeps Neovim's state, so the method stays closed, and the state is
     * heard at once, with the new list's number, without a key. Reports of the state Eclipse has may
     * come besides (the redraw trigger's read after a fold change: {@code zc}'s, the reopen's), and
     * change nothing.
     */
    @Test
    void aKeptStateThatDiffersFromEclipsesIsHeardWithoutAKey() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            List<FoldState> heard = new CopyOnWriteArrayList<>();
            s.addFoldStateListener(heard::add);
            keys(s, "3", "G", "z", "c");
            heard.clear();

            s.setFoldsAsync(doc, LIST + 1, true, CLASS, new FoldRegions.Kept(LIST, Map.of(0, 0, 1, 1, 2, 2)), () -> { });
            waitFor(() -> heard.contains(new FoldState(doc.bufnr(), LIST + 1, List.of(1))), "the kept state to be heard");

            heard.clear();
            s.setFoldsAsync(doc, LIST + 2, true, CLASS, new FoldRegions.Kept(LIST + 1, Map.of(0, 0, 2, 2)), () -> { }); // Eclipse expanded the method
            NeovimBarrier.pass(s);
            assertEquals(-1, ((Number) s.lua("return vim.fn.foldclosed(3)")).intValue(), "Eclipse's state");
            assertTrue(heard.stream().allMatch(f -> f.list() != LIST + 2 || f.closed().isEmpty()),
                    "as Eclipse has it: nothing else to hear; heard " + heard);
        }
    }

    /** The redraw trigger: a fold a timer closes is heard without a key, and once. */
    @Test
    void aFoldClosedWithoutAKeyIsHeardOnce() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            List<FoldState> heard = new CopyOnWriteArrayList<>();
            s.addFoldStateListener(heard::add);
            FoldState closed = new FoldState(doc.bufnr(), LIST, List.of(1));

            s.lua("vim.schedule(function() vim.cmd('3foldclose') end)"); // after this request: no key
            waitFor(() -> heard.contains(closed), "the closed fold heard without a key");
            NeovimBarrier.pass(s);
            assertEquals(1, heard.stream().filter(closed::equals).count(), "heard once: " + heard);
        }
    }

    /**
     * A key's fold change is read once, though the redraw after the key tells Eclipse too. The keys
     * go through the input thread, as an editor's do (keys() types them on the test's thread, beside
     * the notice's read).
     */
    @Test
    void aKeysFoldChangeIsReadOnce() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            List<FoldState> heard = new CopyOnWriteArrayList<>();
            s.addFoldStateListener(heard::add);
            FoldState closed = new FoldState(doc.bufnr(), LIST, List.of(1));

            for (String key : List.of("3", "G", "z", "c")) {
                s.inputAsync(key);
            }
            waitFor(() -> heard.contains(closed), "zc heard");
            NeovimBarrier.pass(s);
            CountDownLatch inputThread = new CountDownLatch(1);
            s.runAsync("test", inputThread::countDown); // behind the notice's read, if one was queued
            assertTrue(inputThread.await(TestWait.millis(), TimeUnit.MILLISECONDS));
            assertEquals(1, heard.stream().filter(closed::equals).count(),
                    "heard " + heard + "; notices sent " + s.lua("return package.loaded['neovim4eclipse.folds'].notices()"));
        }
    }

    /** zd where Neovim shows no fold is Neovim's own: E490 at once, nothing sent, nothing changed. */
    @Test
    void zdWhereThereIsNoFoldIsNeovimsOwnError() throws Exception {
        try (NeovimSession s = start()) {
            documentWithFolds(s);
            List<HandFolds.Command> heard = foldCommands(s);
            withoutTheMappings(s); // the slow route; the mapping's is in fold_keys_spec.lua
            keys(s, "2", "5", "G", "z", "d");
            NeovimBarrier.pass(s);
            assertTrue(heard.isEmpty(), "nothing for Eclipse: " + heard);
            assertTrue(String.valueOf(s.lua("return vim.v.errmsg")).startsWith("E490"), "Neovim's own error");
        }
    }

    @Test
    void zcAndZoChangeTheClosedFoldsHeardAfterTheKey() throws Exception {
        try (NeovimSession s = start()) {
            assertTrue(s.foldsEnabled());
            DocumentBuffer doc = documentWithFolds(s);
            List<FoldState> heard = new CopyOnWriteArrayList<>();
            s.addFoldStateListener(heard::add);

            keys(s, "3", "G", "z", "c");
            assertEquals(new FoldState(doc.bufnr(), LIST, List.of(1)), heard.get(heard.size() - 1));

            keys(s, "z", "M");
            assertEquals(List.of(0), heard.get(heard.size() - 1).closed(), "the methods inside are not listed");

            keys(s, "z", "R");
            assertEquals(List.of(), heard.get(heard.size() - 1).closed());
        }
    }

    @Test
    void jStepsOverAClosedFoldAndASearchOpensIt() throws Exception {
        // Vim's default 'foldopen' (the user's, untouched): j does not open a fold, / does.
        try (NeovimSession s = start()) {
            documentWithFolds(s);
            keys(s, "1", "0", "G", "z", "c", "2", "G");
            keys(s, "j", "j");
            assertEquals(4, cursorLine(s), "j into the open method 3-8 is fine");
            keys(s, "1", "0", "G", "k", "j", "j");
            assertEquals(16, cursorLine(s), "the closed fold 10-15 is one line for j");
            keys(s, "g", "g", "/", "l", "i", "n", "e", " ", "1", "2", "\r");
            assertEquals(12, cursorLine(s));
            assertEquals(-1, ((Number) s.lua("return vim.fn.foldclosed(12)")).intValue(), "the search opened it");
        }
    }

    /**
     * A push of Eclipse's lines that changes the editor's buffer is heard, with the buffer's number,
     * before the push returns; one that changes nothing is not, as a whole push or a part's
     * ({@link FoldsPort#addLinesPushedListener}: the folds go again after it).
     */
    @Test
    void aPushThatChangesTheBufferIsHeardAndAnEqualOneIsNot() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            List<Integer> heard = new CopyOnWriteArrayList<>();
            s.addLinesPushedListener(heard::add);
            List<String> lines = new ArrayList<>();
            for (int i = 1; i <= 30; i++) {
                lines.add("line " + i);
            }
            s.setBufferLines(lines);
            assertEquals(List.of(), heard, "the same lines");
            lines.set(7, "changed 8");
            s.setBufferLines(lines);
            assertEquals(List.of(doc.bufnr()), heard, "line 8 changed");
            assertTrue(s.setBufferRegion(7, 22, List.of("changed 8")));
            assertEquals(List.of(doc.bufnr()), heard, "a part with the same lines");
            assertTrue(s.setBufferRegion(7, 22, List.of("again 8")));
            assertEquals(List.of(doc.bufnr(), doc.bufnr()), heard, "a part with line 8 changed");
        }
    }

    /**
     * A plug-in's {@code :bunload} of the editor's buffer and a read of it later: Neovim loads it
     * empty, Eclipse loads its text again ({@link NeovimSession#reloadDocumentAsync}), and the reload
     * is heard as a push, so the folds go again. The unload drops the buffer's fold list number
     * (folds/mirror.lua's {@code BufUnload} hook), so a report read after it names no list. A reload of a
     * buffer that is not the editor's is not heard: its folds go when its editor is attached again.
     */
    @Test
    void aReloadAfterAnUnloadIsHeardForTheEditorsBufferOnly() throws Exception {
        try (NeovimSession s = start()) {
            // A name: Neovim reads an unnamed buffer without the plug-in's BufReadCmd, so no reload.
            DocumentBuffer doc = documentWithFolds(s, System.getProperty("java.io.tmpdir") + "/neovim4eclipse-test/Folds.txt");
            List<String> lines = new ArrayList<>();
            for (int i = 1; i <= 30; i++) {
                lines.add("line " + i);
            }
            s.setReloadHandler(d -> s.reloadDocumentAsync(d, lines)); // as EditorAttachManager does
            List<Integer> heard = new CopyOnWriteArrayList<>();
            s.addLinesPushedListener(heard::add);
            assertEquals(LIST, ((Number) s.lua("return vim.b.neovim4eclipse_folds_list")).intValue());

            // A plug-in's :enew and :bunload! of the editor's buffer (Neovim unloads no last buffer).
            // The session takes the window back to the editor's buffer, which reads it:
            // eclipse_reload, not kept (the unload's text is gone by the time Eclipse answers).
            s.lua("vim.cmd('enew') vim.cmd('bunload! " + doc.bufnr() + "') return true");
            waitFor(() -> heard.equals(List.of(doc.bufnr())), "the reload heard as a push");
            assertEquals(null, s.lua("return vim.b[" + doc.bufnr() + "].neovim4eclipse_folds_list"),
                    "the unload took the list number");
            assertEquals("line 30", String.valueOf(s.lua("return vim.api.nvim_buf_get_lines(0, 29, 30, false)[1]")));

            DocumentBuffer other = new DocumentBuffer("");
            s.showBuffer(other);
            s.reloadDocumentAsync(doc, lines); // into a buffer that is not the editor's now
            NeovimBarrier.pass(s);
            assertEquals(List.of(doc.bufnr()), heard, "not heard again");
        }
    }

    @Test
    void foldsMoveWithLinesAddedAbove() throws Exception {
        try (NeovimSession s = start()) {
            documentWithFolds(s);
            keys(s, "1", "0", "G", "z", "c");
            keys(s, "g", "g", "O", "\u001b"); // one line above everything, from Neovim
            List<FoldState> heard = new CopyOnWriteArrayList<>();
            s.addFoldStateListener(heard::add);
            keys(s, "1", "1", "G");
            assertEquals(List.of(2), heard.get(heard.size() - 1).closed());
            assertEquals(11, ((Number) s.lua("return vim.fn.foldclosed(11)")).intValue());
        }
    }

    /** The fold commands Neovim sends (zf, zd, zE, :fold), as the session hears them. */
    /**
     * The fold commands heard, by kind and lines; the lines' texts are checked once
     * ({@code aFoldCommandCarriesTheTextOfItsFirstAndLastLine}) and left out here.
     */
    private static List<HandFolds.Command> foldCommands(NeovimSession s) {
        List<HandFolds.Command> heard = new CopyOnWriteArrayList<>();
        s.addFoldCommandListener(c -> heard.add(new HandFolds.Command(c.bufnr(), c.kind(), c.first(), c.last())));
        return heard;
    }

    @Test
    void aFoldCommandCarriesTheTextOfItsFirstAndLastLine() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            List<HandFolds.Command> heard = new CopyOnWriteArrayList<>();
            s.addFoldCommandListener(heard::add);
            s.lua("vim.api.nvim_buf_set_lines(0, 24, 26, false, { 'first\\0with a NUL', 'last' })");
            keys(s, "2", "5", "G", "z", "f", "j");
            waitFor(() -> !heard.isEmpty(), "zfj sent");
            assertEquals(List.of(new HandFolds.Command(doc.bufnr(), HandFolds.Kind.CREATE, 25, 26, "first\0with a NUL", "last")),
                    heard, "a NUL as Eclipse has it");
        }
    }

    /** Types {@code typed} and checks that exactly {@code expected} was sent, and no fold changed in Neovim. */
    private static void sends(NeovimSession s, List<HandFolds.Command> heard, String typed, HandFolds.Command expected)
            throws Exception {
        String levels = foldLevels(s);
        heard.clear();
        keys(s, typed.split(""));
        waitFor(() -> !heard.isEmpty(), typed + " sent");
        NeovimBarrier.pass(s);
        assertEquals(List.of(expected), heard, typed);
        assertEquals(levels, foldLevels(s), typed + " changed no fold in Neovim: Eclipse decides");
        assertEquals("n", s.lua("return vim.api.nvim_get_mode().mode"), typed);
    }

    private static HandFolds.Command command(DocumentBuffer doc, HandFolds.Kind kind, int first, int last) {
        return new HandFolds.Command(doc.bufnr(), kind, first, last);
    }

    /**
     * A person pausing between {@code z} and {@code E} longer than {@code 'timeoutlen'} (the
     * Neovim's default, 1000 ms): with only mappings of the two keys, Neovim gave up waiting, ran its
     * own {@code zE} and deleted every fold. After the pause {@code z} is Neovim's own pending
     * command, and the key watcher drops the {@code E} typed then and sends the command to Eclipse,
     * as the mapping does. The pause is the point of this test, so it sleeps: it is not a wait for an
     * outcome (AGENTS.md, "Rules the code depends on"). Nothing could replace it: while Neovim waits
     * for the rest of a mapping and after it gave up alike, {@code nvim_get_mode} answers {@code n},
     * blocking, and every other request waits until a key ends the command.
     */
    @Test
    void aSlowZEGoesToEclipseToo() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            List<HandFolds.Command> heard = foldCommands(s);
            String levels = foldLevels(s);
            long pause = ((Number) s.lua("return vim.o.timeoutlen")).longValue() + 200;
            keys(s, "3", "G", "z");
            Thread.sleep(pause); // waits: the person's pause itself; Neovim shows no state that marks its end (above)
            keys(s, "E");
            waitFor(() -> !heard.isEmpty(), "zE sent");
            assertEquals(List.of(new HandFolds.Command(doc.bufnr(), HandFolds.Kind.DELETE_ALL, 3, 3)), heard);
            assertEquals(levels, foldLevels(s), "every fold is still there");
        }
    }

    // ---- the key watcher: a fold key typed while z is Neovim's own pending command ----
    // Tested here and not in fold_keys_spec.lua: the watcher reads Neovim's pending command as 'showcmd'
    // shows it, which Neovim keeps only while a UI is attached, and the Lua specs have none.

    /**
     * Takes away the mappings of the two keys, so that {@code z} is Neovim's own pending command at
     * once, as it is after {@code 'timeoutlen'} when the keys are typed apart; no pause needed.
     */
    private static void withoutTheMappings(NeovimSession s) throws Exception {
        s.lua("""
                for _, key in ipairs({ 'f', 'F', 'd', 'D', 'E' }) do
                  vim.keymap.del('n', 'z' .. key, { buf = 0 })
                  vim.keymap.del('x', 'z' .. key, { buf = 0 })
                end
                """);
    }

    /**
     * Each line's fold level, and a {@code c} where a closed fold starts, read with folding on for
     * the moment: under {@code zn} foldlevel() says 0 everywhere. Turning it on and back changes no
     * fold's state.
     */
    private static String foldLevels(NeovimSession s) throws Exception {
        return String.valueOf(s.lua("""
                local on = vim.wo.foldenable
                vim.api.nvim_set_option_value('foldenable', true, { scope = 'local', win = 0 })
                local r = {} for l = 1, 30 do r[#r+1] = vim.fn.foldlevel(l) .. (vim.fn.foldclosed(l) == l and 'c' or '') end
                vim.api.nvim_set_option_value('foldenable', on, { scope = 'local', win = 0 })
                return table.concat(r)
                """));
    }

    /**
     * The key watcher's half of fold_keys_spec.lua's table ("the fold commands in every context"): each
     * fold key typed after Neovim's own pending {@code z}, in the contexts listed (those this route
     * sees: the watcher acts on typed keys only, so no macro or {@code :normal}), checked against
     * the spec's rules: (1) exactly these fold commands reach Eclipse; (2) Neovim's folds (levels
     * and closed ones) stay as they were, or, in a row marked a gap, change; (3) Neovim ends in the
     * mode given (insert after {@code Ctrl-O}); (4) the user's {@code 'operatorfunc'} is theirs
     * after the keys; (5) E490 where Neovim's copy shows no fold in normal mode with folding on,
     * else no error. Whether (4) and (5) hold at once, before any SafeState, only the spec can see:
     * typed keys always end in one. Every failing row is reported, not only the first: a row that throws (a command that
     * never came) is caught, and the next starts from normal mode. A context found later is a row.
     */
    @Test
    void everyFoldKeyAfterAPendingZInEveryContextKeepsTheRules() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            withoutTheMappings(s);
            List<HandFolds.Command> heard = foldCommands(s);
            /**
             * setup: Lua run first ("" none); folding: what Eclipse sends first, "" nothing, "none"
             * an editor that folds and has no fold yet, "cannot" one that cannot fold.
             */
            record Row(String name, List<String> keys, List<HandFolds.Command> sent, String mode, String err,
                    String setup, String folding) {
                Row(String name, List<String> keys, List<HandFolds.Command> sent, String mode, String err) {
                    this(name, keys, sent, mode, err, "", "");
                }
            }
            HandFolds.Kind create = HandFolds.Kind.CREATE, delete = HandFolds.Kind.DELETE;
            HandFolds.Kind all = HandFolds.Kind.DELETE_ALL;
            List<Row> rows = List.of(
                    new Row("zf", List.of("25G", "z", "f", "j"), List.of(command(doc, create, 25, 26)), "n", ""),
                    new Row("zf with a count", List.of("25G", "2z", "f", "j"), List.of(command(doc, create, 25, 27)), "n", ""),
                    new Row("zf given up", List.of("25G", "z", "f", "<Esc>"), List.of(), "n", ""),
                    new Row("zf with a search motion", List.of("25G", "z", "f", "/line 28<CR>"), List.of(command(doc, create, 25, 27)), "n", ""),
                    new Row("zf after Ctrl-O", List.of("25G", "i", "<C-o>", "z", "f", "j"), List.of(command(doc, create, 25, 26)), "i", ""),
                    new Row("zF with a count", List.of("25G", "3z", "F"), List.of(command(doc, create, 25, 27)), "n", ""),
                    new Row("zF with a register and counts", List.of("25G", "2\"a3z", "F"), List.of(command(doc, create, 25, 30)), "n", ""),
                    new Row("zF on a closed fold", List.of("5G", "z", "F"), List.of(command(doc, create, 3, 8)), "n", "",
                            "vim.cmd('3foldclose')", ""),
                    new Row("zf from a closed fold", List.of("5G", "z", "f", "j"), List.of(command(doc, create, 3, 9)), "n", "",
                            "vim.cmd('3foldclose')", ""),
                    new Row("zf under zn", List.of("25G", "zn", "z", "f", "j"), List.of(command(doc, create, 25, 26)), "n", ""),
                    new Row("zd on a fold", List.of("4G", "z", "d"), List.of(command(doc, delete, 4, 4)), "n", ""),
                    new Row("zd on a closed fold", List.of("5G", "z", "d"), List.of(command(doc, delete, 5, 5)), "n", "",
                            "vim.cmd('3foldclose')", ""),
                    new Row("zD on a fold", List.of("4G", "z", "D"), List.of(command(doc, HandFolds.Kind.DELETE_NESTED, 4, 4)), "n", ""),
                    new Row("zd after Ctrl-O", List.of("4G", "i", "<C-o>", "z", "d"), List.of(command(doc, delete, 4, 4)), "i", ""),
                    new Row("zd where there is no fold", List.of("25G", "z", "d"), List.of(), "n", "E490"),
                    new Row("zD where there is no fold", List.of("25G", "z", "D"), List.of(), "n", "E490"),
                    new Row("zd under zn", List.of("4G", "zn", "z", "d"), List.of(command(doc, delete, 4, 4)), "n", ""),
                    new Row("zd under zn where there is no fold", List.of("25G", "zn", "z", "d"), List.of(command(doc, delete, 25, 25)), "n", ""),
                    new Row("zE", List.of("25G", "z", "E"), List.of(command(doc, all, 25, 25)), "n", ""),
                    new Row("zE with a register", List.of("25G", "\"a", "z", "E"), List.of(command(doc, all, 25, 25)), "n", ""),
                    new Row("visual zf", List.of("25GVj", "z", "f"), List.of(command(doc, create, 25, 26)), "n", ""),
                    new Row("visual zF", List.of("25GVj", "z", "F"), List.of(command(doc, create, 25, 26)), "n", ""),
                    new Row("visual zf onto a closed fold", List.of("2GVj", "z", "f"), List.of(command(doc, create, 2, 8)), "n", "",
                            "vim.cmd('3foldclose')", ""),
                    new Row("visual zd", List.of("25GVj", "z", "d"), List.of(command(doc, HandFolds.Kind.DELETE_SELECTED, 25, 26)), "n", ""),
                    new Row("visual zD", List.of("25GVj", "z", "D"), List.of(command(doc, HandFolds.Kind.DELETE_SELECTED_NESTED, 25, 26)), "n", ""),
                    new Row("visual zE", List.of("25GVj", "z", "E"), List.of(command(doc, all, 25, 26)), "n", ""),
                    // Last, as they change what Eclipse sent: an editor that cannot fold, where zE is Neovim's
                    // own (the gap: its folds go), then one that folds and has no fold yet.
                    new Row("gap: zE in an editor that cannot fold", List.of("25G", "z", "E"), List.of(), "n", "", "", "cannot"),
                    new Row("zf in an editor with no fold yet", List.of("25G", "z", "f", "j"), List.of(command(doc, create, 25, 26)), "n", "",
                            "", "none"),
                    new Row("zd in an editor with no fold yet", List.of("4G", "z", "d"), List.of(), "n", "E490", "", "")); // 4: was a fold
            List<String> failed = new ArrayList<>();
            for (Row row : rows) {
                try {
                    List<String> broken = keepsTheRules(s, heard, doc, row.name(), row.keys(), row.sent(), row.mode(), row.err(),
                            row.setup(), row.folding());
                    if (!broken.isEmpty()) {
                        failed.add(row.name() + ": " + String.join(", ", broken));
                    }
                } catch (Exception | AssertionError e) {
                    failed.add(row.name() + ": " + e);
                }
                s.input("<Esc><Esc>"); // what a row left pending (z in visual mode: two) ends here
                NeovimBarrier.pass(s);
            }
            assertEquals(List.of(), failed, "rows that broke a rule");
        }
    }

    /**
     * One row of {@link #everyFoldKeyAfterAPendingZInEveryContextKeepsTheRules}: the rules it broke,
     * none if it kept them. {@code folding} "cannot" sends, before the keys, that {@code doc}'s
     * editor cannot fold: Neovim folds alone there, so its folds must change. "none" sends that it
     * folds and has no fold yet.
     */
    private static List<String> keepsTheRules(NeovimSession s, List<HandFolds.Command> heard, DocumentBuffer doc, String name,
            List<String> keys, List<HandFolds.Command> sent, String mode, String err, String setup, String folding)
            throws Exception {
        boolean cannotFold = folding.equals("cannot");
        s.lua("vim.cmd('stopinsert') vim.wo.foldenable = true vim.cmd('silent! normal! zR')"
                + " vim.o.operatorfunc = 'MyOperator' vim.v.errmsg = '' " + setup);
        if (cannotFold) {
            s.setFoldsAsync(doc, LIST + 1, false, List.of(), FoldRegions.Kept.NONE, () -> { });
            waitFor(() -> !mirrored(s), "the editor that cannot fold");
            s.lua("vim.wo.foldenable = true"); // the user's own folds, there to see Neovim's zE take them
        } else if (folding.equals("none")) {
            s.setFoldsAsync(doc, LIST + 2, true, List.of(), FoldRegions.Kept.NONE, () -> { });
            waitFor(() -> mirrored(s), "the editor with no fold yet");
        }
        NeovimBarrier.pass(s);
        String levels = foldLevels(s);
        heard.clear();
        for (String key : keys) {
            s.input(key);
        }
        if (!sent.isEmpty()) {
            waitFor(() -> heard.size() >= sent.size(), name + " sent");
        }
        NeovimBarrier.pass(s);
        List<String> broken = new ArrayList<>();
        s.lua("vim.api.nvim_exec_autocmds('SafeState', {})"); // as Neovim does once it waits for a key
        if (!sent.equals(heard)) {
            broken.add("(1) sent " + heard);
        }
        if (levels.equals(foldLevels(s)) == cannotFold) {
            broken.add(cannotFold ? "(2) Neovim's own zE deleted nothing" : "(2) Neovim's folds changed");
        }
        Object now = s.lua("return vim.api.nvim_get_mode().mode");
        if (!mode.equals(now)) {
            broken.add("(3) mode " + now);
        }
        Object operatorfunc = s.lua("return vim.o.operatorfunc");
        if (!"MyOperator".equals(operatorfunc)) {
            broken.add("(4) operatorfunc " + operatorfunc);
        }
        String error = errmsg(s);
        if (err.isEmpty() ? !error.isEmpty() : !error.startsWith(err)) {
            broken.add("(5) error '" + error + "'");
        }
        return broken;
    }

    /**
     * After {@code zn}, a fold key typed after Neovim's own pending {@code z} turns folding on as Vim's
     * {@code zf} does, before its lines are read: {@code zF} from inside the key watcher
     * ({@code vim.on_key}), {@code zf} before the operator it starts: from line 5 both take in the
     * fold 3-8 closed before {@code zn} ({@code zF} 3-8, {@code zfj} 3-9). {@code zd} leaves folding off.
     */
    @Test
    void aSlowZfOrZFAfterZnTurnsFoldingOnFirstAndZdDoesNot() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            withoutTheMappings(s);
            List<HandFolds.Command> heard = foldCommands(s);
            record Row(List<String> keys, HandFolds.Command sent) {
            }
            for (Row row : List.of(new Row(List.of("5G", "zc", "zn", "z", "F"), new HandFolds.Command(doc.bufnr(), HandFolds.Kind.CREATE, 3, 8)),
                    new Row(List.of("5G", "zc", "zn", "z", "f", "j"), new HandFolds.Command(doc.bufnr(), HandFolds.Kind.CREATE, 3, 9)),
                    new Row(List.of("4G", "zn", "z", "d"), null))) {
                heard.clear();
                keys(s, row.keys().toArray(String[]::new));
                NeovimBarrier.pass(s);
                String name = String.join("", row.keys());
                assertEquals(row.sent() != null, s.lua("return vim.wo.foldenable"), name);
                if (row.sent() != null) {
                    assertEquals(List.of(row.sent()), heard, name);
                }
                keys(s, "<Esc>", "z", "N", "z", "R"); // folding on, every fold open, for the next
            }
        }
    }

    /** As the mappings do, with a count and a register before the z too; zf starts Neovim's operator. */
    @Test
    void aFoldKeyAfterNeovimsOwnPendingZIsSentWithACountAndARegisterToo() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            withoutTheMappings(s);
            List<HandFolds.Command> heard = foldCommands(s);
            sends(s, heard, "zE", command(doc, HandFolds.Kind.DELETE_ALL, 1, 1));
            sends(s, heard, "3Gzd", command(doc, HandFolds.Kind.DELETE, 3, 3));
            sends(s, heard, "3GzD", command(doc, HandFolds.Kind.DELETE_NESTED, 3, 3));
            sends(s, heard, "25Gzfj", command(doc, HandFolds.Kind.CREATE, 25, 26));
            sends(s, heard, "25G2zfj", command(doc, HandFolds.Kind.CREATE, 25, 27));
            sends(s, heard, "25G2zF", command(doc, HandFolds.Kind.CREATE, 25, 26));
            sends(s, heard, "\"azE", command(doc, HandFolds.Kind.DELETE_ALL, 25, 25));
            sends(s, heard, "\"a3zE", command(doc, HandFolds.Kind.DELETE_ALL, 25, 25));
            sends(s, heard, "25G2\"azF", command(doc, HandFolds.Kind.CREATE, 25, 26)); // a count before the register
            sends(s, heard, "25G2\"a3zF", command(doc, HandFolds.Kind.CREATE, 25, 30)); // both counts, multiplied
        }
    }

    /**
     * The line is read when the fold key comes, before keys typed right behind it run: {@code z},
     * then {@code d} and {@code jj} together name line 11 (in the fold 10-15), where the cursor
     * was, not 13.
     */
    @Test
    void aSlowFoldKeyNamesTheLineItWasTypedOnNotOneLaterKeysMovedTo() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            withoutTheMappings(s);
            List<HandFolds.Command> heard = foldCommands(s);
            keys(s, "1", "1", "G", "z");
            s.input("djj");
            waitFor(() -> !heard.isEmpty(), "zd sent");
            assertEquals(List.of(command(doc, HandFolds.Kind.DELETE, 11, 11)), heard);
            assertEquals(13, ((Number) s.lua("return vim.fn.line('.')")).intValue(), "jj ran after it");
        }
    }

    @Test
    void inVisualModeTheSelectionIsSentAndVisualModeLeftAndOtherKeysAfterZAreNeovims() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            withoutTheMappings(s);
            List<HandFolds.Command> heard = foldCommands(s);
            sends(s, heard, "25GVjzf", command(doc, HandFolds.Kind.CREATE, 25, 26));
            sends(s, heard, "26GVkzf", command(doc, HandFolds.Kind.CREATE, 25, 26));
            assertEquals(25, cursorLine(s), "the cursor where the selection starts, as after Vim's zf");
            sends(s, heard, "3GVjzF", command(doc, HandFolds.Kind.CREATE, 3, 4));
            sends(s, heard, "3GVjzd", command(doc, HandFolds.Kind.DELETE_SELECTED, 3, 4));
            sends(s, heard, "3GVjzD", command(doc, HandFolds.Kind.DELETE_SELECTED_NESTED, 3, 4));
            sends(s, heard, "3GVjzE", command(doc, HandFolds.Kind.DELETE_ALL, 3, 4));
            keys(s, "3", "G", "z", "c");
            assertEquals(3, ((Number) s.lua("return vim.fn.foldclosed(3)")).intValue(), "zc is Neovim's");
            keys(s, "z", "o");
            assertEquals(-1, ((Number) s.lua("return vim.fn.foldclosed(3)")).intValue());
        }
    }

    /** The same keys where {@code z} is not the pending command: a search, a replace, a register, typed text. */
    @Test
    void theSameKeysAreNotDroppedWhereZIsNotThePendingCommand() throws Exception {
        try (NeovimSession s = start()) {
            documentWithFolds(s);
            withoutTheMappings(s);
            s.lua("vim.api.nvim_buf_set_lines(0, 24, 26, false, { 'abc zE xyz', 'second' })");
            keys(s, "2", "5", "G", "0", "f", "E");
            assertEquals(6, ((Number) s.lua("return vim.fn.col('.')")).intValue(), "fE found the E");
            keys(s, "r", "d");
            assertEquals("abc zd xyz", s.lua("return vim.fn.getline(25)"), "rd replaced it with d");
            keys(s, "\"", "z", "d", "d");
            assertEquals("second", s.lua("return vim.fn.getline(25)"), "dd after the register z deleted the line");
            assertEquals("abc zd xyz\n", s.lua("return vim.fn.getreg('z')"));
            keys(s, "0", "i", "f", "E", "<Esc>");
            assertEquals("fEsecond", s.lua("return vim.fn.getline(25)"), "typed text in insert mode");
            assertEquals("", errmsg(s));
        }
    }

    /**
     * One command from insert mode ({@code Ctrl-O}) is normal mode to Neovim (mode {@code niI}):
     * a fold key after its pending {@code z} is dropped and sent there too, and insert mode goes
     * on. {@code zf} starts its operator as one more command from insert mode: its motion is a
     * motion, not typed text.
     */
    @Test
    void afterCtrlOInInsertModeTheKeyIsSentTooAndInsertModeGoesOn() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            withoutTheMappings(s);
            List<HandFolds.Command> heard = foldCommands(s);
            String levels = foldLevels(s);
            keys(s, "2", "5", "G", "i", "<C-o>", "z", "E");
            waitFor(() -> !heard.isEmpty(), "zE sent after Ctrl-O");
            assertEquals(List.of(command(doc, HandFolds.Kind.DELETE_ALL, 25, 25)), heard);
            assertEquals(levels, foldLevels(s), "every fold is still there");
            assertEquals("i", s.lua("return vim.api.nvim_get_mode().mode"));
            heard.clear();
            keys(s, "<C-o>", "z", "f", "j");
            waitFor(() -> !heard.isEmpty(), "zfj sent after Ctrl-O");
            assertEquals(List.of(command(doc, HandFolds.Kind.CREATE, 25, 26)), heard);
            assertEquals("line 25", s.lua("return vim.fn.getline(25)"), "no g@ typed into the text");
            assertEquals("i", s.lua("return vim.api.nvim_get_mode().mode"));
            keys(s, "<Esc>");
        }
    }

    /**
     * A key typed right behind the dropped one is Neovim's own, not the argument of the {@code z}
     * that was pending: the {@code Esc} that ends the {@code z} goes in front of it. Example:
     * {@code z}, then {@code E} and {@code j} sent together; the cursor goes down a line, where
     * {@code zj} would have gone to the next fold.
     */
    @Test
    void aKeySentTogetherWithTheDroppedOneIsNotTakenAsTheArgumentOfZ() throws Exception {
        try (NeovimSession s = start()) {
            documentWithFolds(s);
            withoutTheMappings(s);
            keys(s, "2", "0", "G", "z");
            keys(s, "Ek"); // one nvim_input with both keys
            assertEquals(19, ((Number) s.lua("return vim.fn.line('.')")).intValue(), "k moved up a line; zk would go to line 15");
        }
    }

    /**
     * Folds that Eclipse sends while {@code z} is pending wait for the next key: Neovim answers no
     * request until then, and asking would hold the input thread, and that key behind it, for the
     * RPC limit, after which the send fails. Held, it fails nothing and arrives after the key.
     */
    @Test
    void foldsSentWhileZIsPendingWaitForTheNextKeyAndArrive() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(InputThread.class, Level.FINE); NeovimSession s = start()) {
            DocumentBuffer doc = documentWithFolds(s);
            // All three through the session's one input thread, as the editor sends them, so the
            // order is fixed: z, the folds, j. (A key sent from this thread would race the folds.)
            s.inputAsync("z");
            s.setFoldsAsync(doc, LIST + 1, true, FoldRegions.forNeovim(List.of(new Region(1, 20, false))), FoldRegions.Kept.NONE, () -> { }); // the two methods are gone
            s.inputAsync("j");
            waitFor(() -> "0".equals(String.valueOf(luaOrNull(s, "return vim.fn.foldlevel(5) - 1"))), "the new folds applied");
            log.assertNotLoggedAtOrAbove(Level.FINE, "folds for");
        }
    }

    private static Object luaOrNull(NeovimSession s, String code) {
        try {
            return s.lua(code);
        } catch (Exception e) {
            return null;
        }
    }

    private static String errmsg(NeovimSession s) {
        try {
            return String.valueOf(s.lua("return vim.v.errmsg"));
        } catch (Exception e) {
            return e.toString();
        }
    }

    @Test
    void theOptOutTurnsFoldingOffAndTheUsersOwnFoldsStay() throws Exception {
        // As an init.lua would: set before the session reads it, and a global foldmethod of the user's.
        try (NeovimSession s = start("--cmd", "let g:neovim4eclipse_folds = 0 | set foldmethod=indent shiftwidth=4")) {
            assertFalse(s.foldsEnabled());
            DocumentBuffer doc = new DocumentBuffer("");
            s.showBuffer(doc);
            s.setBufferLines(List.of("class A {", "    int x;", "    int y;", "}"));
            List<FoldState> heard = new CopyOnWriteArrayList<>();
            s.addFoldStateListener(heard::add);
            s.setFoldsAsync(doc, LIST, true, CLASS, FoldRegions.Kept.NONE, () -> { }); // ignored
            keys(s, "j");
            NeovimBarrier.pass(s);

            assertEquals(List.of(), heard, "no fold state is read");
            assertEquals("indent", s.lua("return vim.wo.foldmethod"));
            assertEquals(Boolean.FALSE, s.lua("return package.loaded['neovim4eclipse.folds'] ~= nil"));
        }
    }

    @Test
    void foldingIsOnWhenTheVariableIsUnsetOrOne() throws Exception {
        try (NeovimSession s = start("--cmd", "let g:neovim4eclipse_folds = 1")) {
            assertTrue(s.foldsEnabled());
        }
    }
}
