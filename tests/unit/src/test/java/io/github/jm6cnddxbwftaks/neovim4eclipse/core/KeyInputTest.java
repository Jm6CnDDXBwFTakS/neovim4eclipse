// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Mode;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ChangedLines;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay;

/**
 * The key-input pipeline without Neovim. A scripted fake plays Neovim: each key may switch it to a
 * new mode ({@link ScriptedNeovim#after}), and every call is recorded in order, so a test reads as
 * "typing these keys makes these calls and the editor hears this".
 *
 * <p>{@link KeyInput} runs on a real {@link StateSync} and {@link StatusTracker}; the fake answers
 * for both. Recorded calls look like {@code "type x"}, {@code "snapshot"} (the per-key state read),
 * {@code "bufferLines"} (a full sync), {@code "setCursor 1:2"}. What the editor hears is in
 * {@link #heard}: {@code "mode i"}, {@code "buffer [text]"}.
 *
 * <p>These tests check the order of requests, not what Neovim does with them; the integration tests
 * ({@code NeovimSessionIntegrationTest}) run the same paths against a real {@code nvim}.
 */
class KeyInputTest {

    /** Neovim as far as KeyInput and StateSync can see it. */
    private final class ScriptedNeovim implements KeyInput.Neovim, StateSync.Neovim {
        final List<String> calls = new ArrayList<>();
        /** Mode Neovim is in after each key; keys not listed leave the mode as it is. */
        final Map<String, Mode> after = new HashMap<>();
        Mode mode = new Mode("n", false);
        List<String> lines = List.of("text");
        /** Typing this key throws (a lost connection). */
        String failingKey;
        /** What a paste ends in; {@code null}: it goes in. */
        Exception pasteFailure;
        /** Tells how the last paste ended, as a late answer does. */
        Consumer<Throwable> pasteEnded;
        /** Typing text is interrupted: the session closes. */
        boolean interruptedAtText;
        /** Typing this text times out: Neovim takes it later ({@link #untaken}). */
        String lateText;
        /** How often {@link #awaitTypedTextTaken} times out first. */
        int untaken;
        /** Typing this key makes Neovim send a buffer line event (as editing in Neovim does). */
        String keyWithLineEvent;
        /** The buffer Neovim is in; not {@link #BUFNR} once a plug-in has entered a window of its own. */
        int currentBufnr = BUFNR;
        /** Re-typing this text finds Neovim outside an insert (a timer's stopinsert): nothing is typed. */
        String refusedText;
        /** The keys with an Insert-mode mapping ({@link KeyInput.Neovim#insertKeyMapped}); not recorded in calls. */
        final java.util.Set<String> mappedInInsert = new java.util.HashSet<>();
        /** Asking whether a key is mapped fails (a busy Neovim). */
        boolean mappedQuestionFails;
        /** The keys asked about ({@link KeyInput.Neovim#insertKeyMapped}), in order. */
        final List<String> askedMapped = new ArrayList<>();
        /** Runs while a key is being typed, before its call returns (a report arriving meanwhile). */
        Runnable whileTyping = () -> { };

        @Override
        public void type(String keys) throws Exception {
            calls.add("type " + keys);
            whileTyping.run();
            if (keys.equals(failingKey)) {
                throw new IllegalStateException("connection lost");
            }
            if (keys.equals(keyWithLineEvent)) {
                lineEvent(0, 1, "event for " + keys);
            }
            mode = after.getOrDefault(keys, mode);
            answerIfIdle();
        }

        /** The attached buffer changed: as the session does, a macro's change is held. */
        void lineEvent(int firstLine, int lastLine, String... newLines) {
            if (!playbacks.hold(BUFNR, firstLine, lastLine, List.of(newLines))) {
                state.dispatchBufferChange(firstLine, lastLine, List.of(newLines));
            }
        }

        private static final int BUFNR = 1;
        private final HeldPlaybacks playbacks = new HeldPlaybacks();
        /** The question for a macro's result, until Neovim is idle; {@code null} for none. */
        private CompletableFuture<Void> asked;
        /** The macro runs on, longer than anybody waits. */
        boolean macroRuns;

        @Override
        public KeyInput.Playback beginPlayback() {
            calls.add("hold the changes");
            playbacks.begin(BUFNR);
            return () -> {
                calls.add("ask for the lines");
                CompletableFuture<Void> question = new CompletableFuture<>();
                asked = question;
                answerIfIdle();
                return question;
            };
        }

        /** Neovim answers the question once it no longer waits or runs, as it does any request. */
        void answerIfIdle() {
            if (asked != null && !mode.blocking() && !macroRuns) {
                CompletableFuture<Void> question = asked;
                asked = null;
                state.dispatchPlayback(playbacks.end(BUFNR, lines));
                question.complete(null);
            }
        }

        @Override
        public boolean typeText(String text, int bufnr) throws Exception {
            if (text.equals(refusedText) || (bufnr != KeyInput.CURRENT_BUFFER && bufnr != currentBufnr)) {
                calls.add("feed " + text + " refused");
                return false;
            }
            if (interruptedAtText) {
                throw new InterruptedException();
            }
            if (text.equals(lateText)) {
                calls.add("feed " + text + " unanswered");
                throw new TimeoutException();
            }
            try {
                type(text); // the same, recorded as "feed": raw text, with no mapping applied
            } finally {
                calls.set(calls.size() - 1, "feed " + text);
            }
            return true;
        }

        @Override
        public void paste(String text, Consumer<Throwable> ended) throws Exception {
            calls.add("paste " + text);
            pasteEnded = ended;
            if (pasteFailure != null) {
                throw pasteFailure;
            }
            ended.accept(null);
        }

        @Override
        public boolean backOver(String text, int bufnr) {
            if (text.equals(refusedText)) {
                calls.add("back over " + text + " refused");
                return false;
            }
            calls.add("back over " + text);
            return true;
        }

        @Override
        public void awaitKeysConsumed() {
            calls.add("keysConsumed");
        }

        /** Whether {@link #awaitWaitingForKey} fails, as a wait that ran out. */
        boolean waitingForKeyFails;

        @Override
        public void awaitWaitingForKey() {
            calls.add("waitingForKey");
            if (waitingForKeyFails) {
                throw new IllegalStateException("no SafeState");
            }
        }

        @Override
        public void awaitTypedTextTaken() throws TimeoutException {
            calls.add("textTaken");
            if (untaken > 0) {
                untaken--;
                throw new TimeoutException();
            }
            if (lateText != null) {
                String text = lateText;
                lateText = null;
                lineEvent(0, 1, "late " + text);
            }
        }

        @Override
        public void setCursor(int line1, int col0) {
            calls.add("setCursor " + line1 + ":" + col0);
        }

        @Override
        public boolean insertKeyMapped(String key) {
            askedMapped.add(key);
            if (mappedQuestionFails) {
                throw new IllegalStateException("no answer");
            }
            return mappedInInsert.contains(key);
        }

        @Override
        public void mouse(MouseInput event) {
            calls.add("mouse " + event.action().luaName() + " " + event.line1() + ":" + event.col0());
            mode = after.getOrDefault("mouse " + event.action().luaName(), mode);
        }

        @Override
        public Mode getMode() {
            return mode;
        }

        @Override
        public Object stateSnapshot(boolean statusLine, boolean folds) {
            calls.add("snapshot");
            Object[] raw = new Object[StateSnapshot.BUFNR + 1];
            Arrays.fill(raw, "");
            raw[StateSnapshot.CURSOR_LINE] = 1;
            raw[StateSnapshot.CURSOR_COL] = 0;
            raw[StateSnapshot.RECORDING] = recording;
            raw[StateSnapshot.BUFNR] = 1;
            return Arrays.asList(raw);
        }

        @Override
        public List<String> bufferLines() {
            calls.add("bufferLines");
            return lines;
        }
    }

    /** Hears mode and buffer changes, as the editor does. */
    private final class Editor implements StateSync.Listeners {
        final List<BufferChange> changes = new ArrayList<>();

        @Override
        public void mode(String mode) {
            heard.add("mode " + mode);
        }

        @Override
        public void cursor(CursorPos cursor) {
        }

        @Override
        public void selection(VisualSelection selection) {
        }

        @Override
        public void folds(FoldState folds) {
        }

        @Override
        public boolean bufferChange(BufferChange change) {
            heard.add("buffer " + change.newLines());
            changes.add(change);
            return true;
        }
    }

    private final List<String> heard = new ArrayList<>();
    private final ScriptedNeovim nvim = new ScriptedNeovim();
    private final Editor editor = new Editor();
    private final StatusTracker status = new StatusTracker();
    /** The register being recorded into, as the state snapshot reports it ("" = not recording). */
    private String recording = "";
    private Runnable push = () -> nvim.calls.add("push document");
    private Runnable view;
    private final StateSync state = new StateSync(nvim, editor, status, (winid, bufnr) -> bufnr == 1, this::modeChanged);
    private final KeyInput keys = new KeyInput(nvim, state, status, Duration.ofMillis(50));

    /** Wired like the session: every mode change reaches KeyInput first. */
    private void modeChanged(String mode) {
        keys.onModeChanged(mode);
    }

    private void leaveInsertMode(InsertReplay.SyncPoint sync, String key) throws Exception {
        keys.leaveInsertMode(sync, key, new KeyInput.EditorSteps(ScriptedNeovim.BUFNR, push, view), () -> { });
    }

    private void syncInsertThenInput(InsertReplay.SyncPoint sync, String key) throws Exception {
        keys.syncInsertThenInput(sync, key, new KeyInput.EditorSteps(ScriptedNeovim.BUFNR, push, view));
    }

    private void syncInsertThenComplete(InsertReplay.SyncPoint sync, String completionKeys) throws Exception {
        keys.syncInsertThenComplete(sync, completionKeys, new KeyInput.EditorSteps(ScriptedNeovim.BUFNR, push, view));
    }

    private void type(String... sequence) throws Exception {
        for (String key : sequence) {
            keys.input(key);
        }
    }

    // ---- ordinary keys ----

    @Test
    void aMotionIsTypedThenTheStateIsRead() throws Exception {
        type("j");

        assertEquals(List.of("type j", "snapshot"), nvim.calls);
    }

    @Test
    void aKeyThatChangesTextAlsoSyncsTheBuffer() throws Exception {
        type("x");

        assertEquals(List.of("type x", "bufferLines", "snapshot"), nvim.calls);
    }

    /**
     * Eclipse's answer to a key's change (a linked rename's copies) is pushed once the key is handled
     * and the caret is where it put the cursor, before the whole text is read, and not again after
     * the next key.
     */
    @Test
    void workAskedForDuringAKeyRunsBeforeTheNextOne() throws Exception {
        nvim.after.put("w", new Mode("i", false)); // the last key of ciw: the insert is Eclipse's after the sync
        nvim.whileTyping = () -> {
            nvim.whileTyping = () -> { };
            keys.runBeforeNextKey(() -> nvim.calls.add("push"));
        };

        type("w", "x");

        assertEquals(List.of("type w", "snapshot", "push", "bufferLines", "snapshot", "type x", "snapshot"), nvim.calls);
    }

    /** The same for a {@code Ctrl} key in the middle of an insert, before Eclipse types again, and for Esc. */
    @Test
    void workAskedForDuringASyncPointRunsBeforeEclipseTypes() throws Exception {
        nvim.mode = new Mode("i", false);
        type("k");
        Runnable ask = () -> {
            nvim.whileTyping = () -> { };
            keys.runBeforeNextKey(() -> nvim.calls.add("push"));
        };
        nvim.calls.clear();
        nvim.whileTyping = ask;
        syncInsertThenInput(null, "<C-w>");
        assertEquals(List.of("type <C-w>", "keysConsumed", "snapshot", "push", "snapshot", "bufferLines"),
                nvim.calls.subList(nvim.calls.indexOf("type <C-w>"), nvim.calls.size()));

        nvim.after.put("<Esc>", new Mode("n", false));
        nvim.whileTyping = ask;
        leaveInsertMode(null, "<Esc>");
        assertEquals("push", nvim.calls.get(nvim.calls.size() - 1), "a count's copies: " + nvim.calls);
    }

    /** Neovim waits for the rest of a command and takes no push: it runs after the key that ends the wait. */
    @Test
    void workAskedForWaitsWhileNeovimDoes() throws Exception {
        nvim.after.put("f", new Mode("n", true));
        nvim.after.put("a", new Mode("n", false));
        keys.runBeforeNextKey(() -> nvim.calls.add("push"));

        type("f", "a");

        assertEquals(List.of("type f", "type a", "snapshot", "push", "snapshot"), nvim.calls);
    }

    /** Neovim shows the pending command itself ({@code msg_showcmd}, see StatusTrackerTest). */
    @Test
    void whileNeovimWaitsForTheRestOfACommandNothingIsAsked() throws Exception {
        nvim.after.put("f", new Mode("n", true)); // waiting for the character

        type("f");

        assertEquals(List.of("type f"), nvim.calls);
    }

    // ---- insert mode ----

    @Test
    void enteringInsertSyncsTheBufferAndEclipseMayTypeOnceItIsApplied() throws Exception {
        nvim.after.put("i", new Mode("i", false));

        type("i");

        assertEquals(List.of("type i", "bufferLines", "snapshot"), nvim.calls);
        assertFalse(keys.isNeovimDrivenInsert());
        editor.changes.get(0).afterApply().run(); // the editor applied the sync
        assertTrue(state.isEclipseTypingReady());
    }

    @Test
    void anInsertStartedWhileRecordingAMacroIsDrivenByNeovim() throws Exception {
        recording = "q";
        type("j"); // the snapshot reports the recording
        nvim.after.put("i", new Mode("i", false));

        type("i");

        assertTrue(keys.isNeovimDrivenInsert(), "every typed key must reach the macro");
    }

    @Test
    void leavingInsertModeEndsANeovimDrivenInsert() throws Exception {
        nvim.after.put("i", new Mode("i", false));
        nvim.after.put("<Esc>", new Mode("n", false));
        type("i");
        keys.driveFromNeovim(); // a key arrived before Eclipse could type

        type("<Esc>");

        assertFalse(keys.isNeovimDrivenInsert());
    }

    // ---- leaving insert mode after Eclipse typed: Esc is a sync point ----

    /** "abc" typed after 3i, then Esc: re-typed into the open insert, pushed, cursor on the caret, then Neovim's own Esc. */
    @Test
    void escHandsTheTypedTextOverThenNeovimHandlesTheEsc() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.after.put("<Esc>", new Mode("n", false));
        nvim.keyWithLineEvent = "abc"; // Neovim's echo of the re-typing: must not reach the editor

        leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>");

        assertEquals(List.of("setCursor 1:0", "feed abc", "keysConsumed", "textTaken",
                "push document", "setCursor 1:3", "type <Esc>", "keysConsumed",
                "snapshot"), nvim.calls, "Neovim's cursor on the caret before the Esc, none set after it: Neovim moves it one left");
        assertEquals(List.of("mode n"), heard, "the re-typed text's line event is not applied twice");
    }

    /** {@code 3ihi}: Neovim's Esc inserts the count's copies, and they reach the editor as buffer events. */
    @Test
    void theCountsCopiesFromNeovimsEscReachTheEditor() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.after.put("<Esc>", new Mode("n", false));
        nvim.keyWithLineEvent = "<Esc>";

        leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("hi"), 1, 0), 1, 2), "<Esc>");

        assertTrue(heard.contains("buffer [event for <Esc>]"), "buffer events are on for the Esc: " + heard);
    }

    /**
     * The caret inside the typed text's last line (Eclipse closed a bracket): after the re-typing the
     * cursor moves back over the {@code )} inside the insert, as mini.pairs' {@code <C-g>U<Left>} does,
     * so that the count and {@code .} repeat the move too.
     */
    @Test
    void escMovesBackOverTheTypedTextAfterTheCaretInsideTheInsert() throws Exception {
        nvim.mode = new Mode("i", false);

        leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("hi()"), 1, 0, ")"), 1, 3), "<Esc>");

        assertEquals(List.of("setCursor 1:0", "feed hi()", "keysConsumed", "back over )", "keysConsumed",
                "textTaken", "push document", "setCursor 1:3", "type <Esc>", "keysConsumed",
                "snapshot"), nvim.calls);
    }

    /**
     * Ctrl-C takes Esc's route (the text re-typed and pushed first) but sends Neovim its own
     * {@code <C-c>}, which ends the insert as Neovim's Ctrl-C does in a terminal.
     * Before it, a wait until Neovim waits for a key: the autocommands the cursor move started, and
     * the callbacks they queued, have run, so the {@code <C-c>} does not interrupt one of them
     * instead of ending the insert.
     */
    @Test
    void ctrlCHandsTheTextOverWaitsForNeovimThenSendsItsOwnCtrlC() throws Exception {
        nvim.mode = new Mode("i", false);

        leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("hi"), 1, 0), 1, 2), "<C-c>");

        assertEquals(List.of("setCursor 1:0", "feed hi", "keysConsumed", "textTaken",
                "push document", "setCursor 1:2", "waitingForKey", "type <C-c>", "keysConsumed",
                "snapshot"), nvim.calls);
    }

    /** A wait before {@code <C-c>} that runs out still sends the key, as after a failed hand-over. */
    @Test
    void ctrlCIsSentEvenWhenTheWaitBeforeItFails() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.waitingForKeyFails = true;

        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            leaveInsertMode(null, "<C-c>");
            log.assertLogged(Level.WARNING, "Neovim did not come to wait for a key before Ctrl-C");
        }

        assertTrue(nvim.calls.contains("type <C-c>"), "the key is sent: " + nvim.calls);
        assertFalse(keys.isLeavingInsertMode());
    }

    @Test
    void escIsBeingHandledFromTheReTypingUntilNeovimHasTakenTheEsc() throws Exception {
        nvim.keyWithLineEvent = "abc";
        push = () -> nvim.calls.add("push, leaving " + keys.isLeavingInsertMode());
        nvim.whileTyping = () -> nvim.calls.add("leaving " + keys.isLeavingInsertMode());
        assertFalse(keys.isLeavingInsertMode());

        leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>");

        assertTrue(nvim.calls.contains("push, leaving true"),
                "Neovim's top lines from the re-typing are ignored until the push: " + nvim.calls);
        assertEquals("leaving true", nvim.calls.get(nvim.calls.indexOf("type <Esc>") + 1),
                "and while the Esc moves Neovim's cursor: " + nvim.calls);
        assertFalse(keys.isLeavingInsertMode(), "Neovim's final cursor, read at the end, counts");
    }

    /**
     * Eclipse stops typing as soon as Esc is routed, on the UI thread, and the input thread starts
     * the leave later. Neovim's reports in between are echoes of its old text and view: on a loaded
     * machine one scrolled the editor back to Neovim's old top line, which the view step then sent.
     */
    @Test
    void aQueuedEscIsHandledAsLeavingBeforeItsTaskStarts() throws Exception {
        typingEclipse();
        nvim.keyWithLineEvent = "abc";
        push = () -> nvim.calls.add("push, leaving " + keys.isLeavingInsertMode());
        List<InputThread.Task> queued = new ArrayList<>();

        keys.handOver(queued::add, () -> leaveInsertMode(
                new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>"));

        assertFalse(state.isEclipseTypingReady(), "Eclipse stopped typing");
        assertTrue(keys.isLeavingInsertMode(), "queued: Neovim's cursors and top lines are ignored already");
        queued.get(0).run(); // the input thread, later
        assertTrue(nvim.calls.contains("push, leaving true"), nvim.calls.toString());
        assertFalse(keys.isLeavingInsertMode(), "Neovim's final cursor, read at the end, counts");
    }

    @Test
    void aQueuedSyncPointIsHandledAsLeavingUntilItsKey() throws Exception {
        typingEclipse();
        List<InputThread.Task> queued = new ArrayList<>();

        keys.handOver(queued::add, () -> syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 0), "<C-u>"));

        assertTrue(keys.isLeavingInsertMode());
        queued.get(0).run();
        assertFalse(keys.isLeavingInsertMode(), "the key's own reports count");
    }

    @Test
    void aHandOverThatWillNeverRunIsNotWaitedFor() throws Exception {
        typingEclipse();

        keys.handOver(task -> false, () -> fail("a closed session runs nothing"));

        assertFalse(state.isEclipseTypingReady(), "Eclipse stopped typing all the same");
        assertFalse(keys.isLeavingInsertMode(), "Neovim's reports count again");
    }

    @Test
    void aLeaveThatWasNotQueuedLeavesNoCountBehind() throws Exception {
        leaveInsertMode(null, "<Esc>"); // not through handOver
        List<InputThread.Task> queued = new ArrayList<>();

        keys.handOver(queued::add, () -> { });

        assertTrue(keys.isLeavingInsertMode(), "the count did not go below zero");
    }

    /** Insert mode with the editor's sync applied: Eclipse types. */
    private void typingEclipse() throws Exception {
        nvim.after.put("i", new Mode("i", false));
        type("i");
        editor.changes.get(editor.changes.size() - 1).afterApply().run();
        assertTrue(state.isEclipseTypingReady());
        nvim.calls.clear();
    }

    /**
     * At Esc the view step runs once Neovim has handled the Esc, not before it as at a {@code Ctrl}
     * key: its {@code show} drags a cursor outside the editor's view into it, and the insert's
     * cursor must stay on the caret for Neovim's Esc (a count copies the insert there).
     */
    @Test
    void atEscTheViewStepRunsOnceNeovimHandledTheEsc() throws Exception {
        view = () -> nvim.calls.add("view");

        leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>");

        assertEquals(List.of("setCursor 1:0", "feed abc", "keysConsumed", "textTaken",
                "push document", "setCursor 1:3", "type <Esc>", "keysConsumed", "view", "snapshot"), nvim.calls);
    }

    /**
     * A hand-over that fails (here the push) still sends the Esc: else Neovim stays in insert mode
     * with Eclipse's typing paused until the next Esc. The leave is over for the editor too: it
     * takes Neovim's reports again.
     */
    @Test
    void aFailedHandOverStillSendsEsc() throws Exception {
        push = () -> {
            throw new IllegalStateException("push failed");
        };

        assertThrows(IllegalStateException.class,
                () -> leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>"));

        assertEquals(List.of("setCursor 1:0", "feed abc", "keysConsumed", "textTaken",
                "type <Esc>"), nvim.calls);
        assertFalse(keys.isLeavingInsertMode());
    }

    /** Nothing to re-type (nothing typed, or not one plain insertion): the document is pushed, the cursor put on the caret. */
    @Test
    void withoutAPlanTheDocumentIsPushedAndTheCursorPutOnTheCaretBeforeEsc() throws Exception {
        leaveInsertMode(new InsertReplay.SyncPoint(null, 2, 4), "<Esc>");

        assertEquals(List.of("push document", "setCursor 2:4", "type <Esc>", "keysConsumed", "snapshot"), nvim.calls);
    }

    @Test
    void aFailedReTypingStillPushesAndSendsEscAndResumesBufferEvents() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.failingKey = "abc";

            leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>");

            assertEquals(List.of("setCursor 1:0", "feed abc", "textTaken", "push document",
                    "setCursor 1:3", "type <Esc>", "keysConsumed", "snapshot"), nvim.calls);
            state.dispatchBufferChange(0, 1, List.of("later"));
            assertEquals(List.of("mode n", "buffer [later]"), heard);
            log.assertLogged(Level.WARNING, "re-typing the typed text into Neovim failed");
        }
    }

    /** The session closes while the text is re-typed: the interrupt is kept, so that no later step waits. */
    @Test
    void anInterruptWhileReTypingIsKept() throws Exception {
        nvim.interruptedAtText = true;

        leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>");

        assertTrue(Thread.interrupted(), "still set (and cleared here, for the next test)");
    }

    /**
     * Neovim is busy for longer than a request waits, and takes the typed text late: the push comes after
     * the text, else Neovim has it twice. Its line event is still of text the document has.
     */
    @Test
    void textNeovimTakesLateIsWaitedForBeforeThePush() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.lateText = "abc";
            nvim.untaken = 2;

            leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>");

            assertEquals(List.of("setCursor 1:0", "feed abc unanswered", "textTaken", "textTaken",
                    "textTaken", "push document", "setCursor 1:3", "type <Esc>", "keysConsumed",
                    "snapshot"), nvim.calls);
            assertEquals(List.of("mode n"), heard, "the late text is not applied");
            log.assertLogged(Level.WARNING, "re-typing the typed text into Neovim failed");
        }
    }

    /** A Neovim that never answers is not waited for without end: the push and the Esc are tried. */
    @Test
    void aNeovimThatDoesNotAnswerIsGivenUp() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.lateText = "abc";
            nvim.untaken = 5;

            leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("abc"), 1, 0), 1, 3), "<Esc>");

            assertEquals(List.of("setCursor 1:0", "feed abc unanswered", "textTaken", "textTaken",
                    "textTaken", "textTaken", "textTaken", "push document", "setCursor 1:3", "type <Esc>", "keysConsumed",
                    "snapshot"), nvim.calls);
            log.assertLogged(Level.WARNING, "re-typing the typed text into Neovim failed");
        }
    }

    /**
     * Neovim left the insert behind Eclipse's back (a timer's {@code stopinsert}): the typed text is
     * not re-typed, since in Normal mode a pasted {@code :!cmd} would run. The document push makes
     * the text right; only {@code .} and the count miss it. The {@code <Esc>} is sent all the same:
     * in Normal mode it only ends a pending command.
     */
    @Test
    void escOutsideInsertModeTypesNothingAndStillPushesAndSendsEsc() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.refusedText = ":!rm -rf x";

            leaveInsertMode(new InsertReplay.SyncPoint(
                    new InsertReplay.Plan(List.of(":!rm -rf x", "more"), 1, 0), 1, 3), "<Esc>");

            assertEquals(List.of("setCursor 1:0", "feed :!rm -rf x refused", "textTaken",
                    "push document", "setCursor 1:3", "type <Esc>", "keysConsumed",
                    "snapshot"), nvim.calls, "no later chunk is typed either");
            state.dispatchBufferChange(0, 1, List.of("later"));
            assertEquals(List.of("mode n", "buffer [later]"), heard, "buffer events count again");
            log.assertLogged(Level.WARNING, "Neovim was no longer in this insert");
        }
    }

    /** The insert ended between the re-typing and the move back: the move is refused, and nothing more is typed. */
    @Test
    void aMoveBackOutsideInsertModeIsRefused() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.refusedText = ")";

            leaveInsertMode(new InsertReplay.SyncPoint(new InsertReplay.Plan(List.of("hi()"), 1, 0, ")"), 1, 3), "<Esc>");

            assertEquals(List.of("setCursor 1:0", "feed hi()", "keysConsumed", "back over ) refused",
                    "textTaken", "push document", "setCursor 1:3", "type <Esc>", "keysConsumed",
                    "snapshot"), nvim.calls);
            log.assertLogged(Level.WARNING, "Neovim was no longer in this insert");
        }
    }

    // ---- Enter on Neovim's own : command line ----

    /**
     * Enter on a {@code :} line is typed like any key, {@code :q} too: Neovim hands a command Eclipse
     * carries out back as {@code :Eclipse quit} (LuaScripts.HOST_COMMANDS). No buffer sync follows:
     * Eclipse runs such a command later (a revert, {@code :e!}, must not be overwritten).
     */
    // ---- sync points: a Ctrl key Neovim handles while Eclipse types ----

    /** "foo bar" then Ctrl-W: the text into Neovim's open insert (no Esc), push, caret, view, then the key. */
    @Test
    void aSyncPointHandsTheTypedTextOverThenSendsTheKeyInTheSameInsert() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.keyWithLineEvent = "foo bar"; // the re-typing's echo: Eclipse has that text already
        view = () -> nvim.calls.add("view");
        InsertReplay.Plan typed = new InsertReplay.Plan(List.of("foo bar"), 1, 2);

        syncInsertThenInput(new InsertReplay.SyncPoint(typed, 1, 9), "<C-w>");

        assertEquals(List.of("setCursor 1:2", "feed foo bar", "keysConsumed", "textTaken",
                "push document", "setCursor 1:9", "keysConsumed", "view", "type <C-w>", "keysConsumed", "snapshot",
                "bufferLines"), nvim.calls);
        assertFalse(nvim.calls.contains("type <Esc>"), "the insert goes on");
        assertFalse(heard.contains("buffer [event for foo bar]"), "not applied twice");
        assertFalse(keys.isNeovimDrivenInsert());
        editor.changes.get(editor.changes.size() - 1).afterApply().run(); // the editor applied the sync
        assertTrue(state.isEclipseTypingReady(), "Eclipse types again");
    }

    /**
     * At a sync point Neovim turns out to be in Normal mode: the typed text is not re-typed and the
     * key is not sent either (Normal-mode Ctrl-W is a window command); the document is still pushed
     * and the editor hears the real mode.
     */
    @Test
    void aSyncPointOutsideInsertModeSendsNeitherTextNorKey() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.refusedText = "foo bar";
            InsertReplay.Plan typed = new InsertReplay.Plan(List.of("foo bar"), 1, 2);

            syncInsertThenInput(new InsertReplay.SyncPoint(typed, 1, 9), "<C-w>");

            assertEquals(List.of("setCursor 1:2", "feed foo bar refused", "textTaken",
                    "push document", "setCursor 1:9", "snapshot"), nvim.calls);
            assertTrue(heard.contains("mode n"), "the editor hears Normal mode: " + heard);
            log.assertLogged(Level.WARNING, "the key was not sent");
        }
    }

    /** A plug-in entered its prompt while Eclipse typed: the text is the document's, and so is the key. */
    @Test
    void aSyncPointInAnotherBufferTypesNothingAndSendsNoKey() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.mode = new Mode("i", false);
            nvim.currentBufnr = 7;
            InsertReplay.Plan typed = new InsertReplay.Plan(List.of("foo bar"), 1, 2);

            syncInsertThenInput(new InsertReplay.SyncPoint(typed, 1, 9), "<C-w>");

            assertEquals(List.of("setCursor 1:2", "feed foo bar refused", "textTaken",
                    "push document", "setCursor 1:9", "snapshot"), nvim.calls);
            log.assertLogged(Level.WARNING, "the key was not sent");
        }
    }

    /** Neovim took the text, but a handler of its typing ended the insert ({@code stopinsert} at {@code TextChangedI}). */
    @Test
    void aSyncPointWhoseInsertEndsAsTheTextIsTypedSendsNoKey() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.mode = new Mode("i", false);
            nvim.after.put("foo bar", new Mode("n", false));
            InsertReplay.Plan typed = new InsertReplay.Plan(List.of("foo bar"), 1, 2);

            syncInsertThenInput(new InsertReplay.SyncPoint(typed, 1, 9), "<C-w>");

            assertFalse(nvim.calls.contains("type <C-w>"), nvim.calls.toString());
            assertTrue(nvim.calls.contains("push document"), nvim.calls.toString());
            assertTrue(heard.contains("mode n"), "the editor hears Normal mode: " + heard);
            log.assertLogged(Level.WARNING, "the key was not sent");
        }
    }

    /** In a long document the key's line events are enough: Eclipse types once they are applied, without a full sync. */
    @Test
    void aSyncPointInALongDocumentWaitsOnlyForTheKeysEvents() throws Exception {
        nvim.mode = new Mode("i", false);
        int lines = ChangedLines.COMPARE_WHOLE_UP_TO_LINES + 1;

        syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 0, lines), "<C-w>");

        assertFalse(nvim.calls.contains("bufferLines"), nvim.calls.toString());
        assertTrue(lastChange().changesNothing(), "a marker after the key's events");
        lastChange().afterApply().run();
        assertTrue(state.isEclipseTypingReady());
    }

    /** Ctrl-W's own change is Neovim's, so it reaches the editor. */
    @Test
    void theKeysChangeReachesTheEditor() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.keyWithLineEvent = "<C-w>";

        syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 0), "<C-w>");

        assertTrue(heard.contains("buffer [event for <C-w>]"), heard.toString());
    }

    @Test
    void aSyncPointIsHandledAsLeavingUntilTheKey() throws Exception {
        nvim.mode = new Mode("i", false);
        push = () -> nvim.calls.add("push, leaving " + keys.isLeavingInsertMode());

        syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 0), "<C-u>");

        assertTrue(nvim.calls.contains("push, leaving true"), "the re-typing's cursors are dropped: " + nvim.calls);
        assertFalse(keys.isLeavingInsertMode());
    }

    /** Ctrl-R waits for a register name: Neovim drives the rest of the insert, and nothing is asked. */
    @Test
    void aKeyNeovimWaitsAfterLetsNeovimDriveTheRestOfTheInsert() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.after.put("<C-r>", new Mode("i", true));

        syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 0), "<C-r>");

        assertEquals(List.of("push document", "setCursor 1:0", "type <C-r>"), nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert());
    }

    /**
     * Ctrl-R then {@code a}: Neovim inserts register a and is in plain insert mode again, so typing
     * goes back to Eclipse with the insert-start handshake (a full sync, Eclipse types once applied).
     */
    @Test
    void onceNeovimHasTheKeyItWaitedForEclipseTypesAgain() throws Exception {
        ctrlRWaitingForARegister();
        nvim.after.put("a", new Mode("i", false));

        queue("a");

        assertTrue(nvim.calls.contains("bufferLines"), "the handshake: " + nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert(), "Neovim drives until the editor has applied the sync");
        lastChange().afterApply().run(); // the editor applied the sync
        assertFalse(keys.isNeovimDrivenInsert());
        assertFalse(keys.isHandBackPending());
        assertTrue(state.isEclipseTypingReady(), "Eclipse types again");
    }

    /** Ctrl-K e: Neovim still waits for the digraph's second letter: no hand-back yet, and nothing asked. */
    @Test
    void whileNeovimStillWaitsTheInsertStaysNeovims() throws Exception {
        ctrlRWaitingForARegister();
        nvim.after.put("<C-r>", new Mode("i", true)); // Ctrl-R Ctrl-R waits for the register too

        queue("<C-r>");

        assertFalse(nvim.calls.contains("bufferLines"), nvim.calls.toString());
        assertTrue(keys.isNeovimDrivenInsert());
        assertTrue(keys.isHandBackPending());
    }

    /** {@code a} then {@code b} typed fast: {@code b} waits behind {@code a}, so {@code a} does not hand back; {@code b} does. */
    @Test
    void aKeyThatWaitsInTheQueuePutsTheHandBackOffToTheLastKey() throws Exception {
        ctrlRWaitingForARegister();
        nvim.after.put("a", new Mode("i", false));
        keys.keyQueued(); // a
        keys.keyQueued(); // b, queued behind it

        keys.inputQueued("a");
        assertFalse(nvim.calls.contains("bufferLines"), "a key waits: " + nvim.calls);
        keys.inputQueued("b");

        assertTrue(nvim.calls.contains("bufferLines"), nvim.calls.toString());
        lastChange().afterApply().run();
        assertFalse(keys.isNeovimDrivenInsert());
    }

    /** A key queued after the read and before the editor applied the sync: Neovim keeps the insert, the next key retries. */
    @Test
    void aKeyQueuedBeforeTheSyncIsAppliedCallsTheHandBackOff() throws Exception {
        ctrlRWaitingForARegister();
        nvim.after.put("a", new Mode("i", false));
        queue("a");

        keys.keyQueued(); // the user typed b; it goes to Neovim, which drives
        lastChange().afterApply().run();

        assertTrue(keys.isNeovimDrivenInsert(), "b reaches Neovim after the read: Eclipse must not type yet");
        assertFalse(state.isEclipseTypingReady());
        assertTrue(keys.isHandBackPending(), "the next key retries");
        keys.inputQueued("b");
        lastChange().afterApply().run();
        assertFalse(keys.isNeovimDrivenInsert());
    }

    /** A letter typed in the millisecond before Eclipse had Neovim's text went to Neovim; then Eclipse types again. */
    @Test
    void aKeyTypedBeforeEclipseMayTypeIsHandedBackOnceNeovimHasIt() throws Exception {
        nvim.mode = new Mode("i", false);
        state.readMode(); // in an insert Eclipse types
        keys.driveFromNeovim(); // the key router: a key came before the insert's sync was applied
        nvim.calls.clear();

        queue("x");

        assertTrue(nvim.calls.contains("bufferLines"), nvim.calls.toString());
        lastChange().afterApply().run();
        assertFalse(keys.isNeovimDrivenInsert());
        assertTrue(state.isEclipseTypingReady());
    }

    /**
     * {@code ihello<Esc>ibye} typed fast: the second {@code i} enters insert mode while {@code b}
     * (and more) still wait in the queue for Neovim. The insert's sync must not let Eclipse type:
     * Neovim's events for those keys come after it. Neovim keeps the insert; the last key hands it
     * back.
     */
    @Test
    void anInsertEnteredWhileKeysWaitStaysNeovimsUntilTheLastOfThem() throws Exception {
        nvim.mode = new Mode("n", false);
        state.readMode();
        nvim.after.put("i", new Mode("i", false));
        keys.keyQueued(); // i
        keys.keyQueued(); // b, queued behind it before Neovim reported the insert

        keys.inputQueued("i");
        lastChange().afterApply().run(); // the editor applied the insert's sync

        assertFalse(state.isEclipseTypingReady(), "b waits for Neovim: Eclipse must not type yet");
        assertTrue(keys.isNeovimDrivenInsert(), "the keys go to Neovim meanwhile");
        assertTrue(keys.isHandBackPending());

        nvim.calls.clear();
        keys.inputQueued("b"); // the last key: the hand-back
        assertTrue(nvim.calls.contains("bufferLines"), nvim.calls.toString());
        lastChange().afterApply().run();
        assertFalse(keys.isNeovimDrivenInsert());
        assertTrue(state.isEclipseTypingReady(), "Eclipse types the next key");
    }

    /**
     * か is being composed for Neovim as Eclipse would be let type (at an insert's start, after a {@code Ctrl-W},
     * at a hand-back): the insert stays Neovim's, and the committed word, a key, hands it back.
     */
    @Test
    void anInsertStaysNeovimsWhileAnInputMethodComposesForIt() throws Exception {
        AtomicBoolean composing = new AtomicBoolean(true);
        keys.setComposing(composing::get);
        nvim.mode = new Mode("n", false);
        state.readMode();
        nvim.after.put("i", new Mode("i", false));

        queue("i");
        lastChange().afterApply().run(); // the insert's start
        assertTrue(keys.isNeovimDrivenInsert(), "the word is for Neovim");
        assertTrue(keys.isHandBackPending());

        keys.keyQueued(); // か committed, and き begun at once
        keys.inputQueued("か");
        lastChange().afterApply().run(); // the hand-back
        assertTrue(keys.isNeovimDrivenInsert(), "the next word is, too");

        composing.set(false);
        queue("き");
        lastChange().afterApply().run();
        assertFalse(keys.isNeovimDrivenInsert());
        assertTrue(state.isEclipseTypingReady(), "Eclipse types the next key");
    }

    /** {@code i}, Eclipse's Paste and {@code z} typed fast: Neovim gets the three in order, and then Eclipse types. */
    @Test
    void aPasteBeforeEclipseMayTypeGoesToNeovimInOrder() throws Exception {
        nvim.mode = new Mode("n", false);
        state.readMode();
        nvim.after.put("i", new Mode("i", false));
        List<String> back = new ArrayList<>();
        keys.keyQueued();
        assertFalse(keys.takesPaste(), "Normal mode, as far as anyone knows: Eclipse pastes");
        keys.inputQueued("i");
        assertTrue(keys.takesPaste(), "the editor has not applied Neovim's text yet");

        keys.pasteComing("PQ", () -> back.add("PQ"));
        assertTrue(keys.takesPaste(), "a second paste goes the same way");
        keys.keyQueued();
        keys.pasteQueued();
        keys.inputQueued("z");
        lastChange().afterApply().run();

        assertEquals(List.of("type i", "paste PQ", "type z"),
                nvim.calls.stream().filter(call -> call.startsWith("type") || call.startsWith("paste")).toList());
        assertEquals(List.of(), back);
        assertTrue(state.isEclipseTypingReady());
        assertFalse(keys.isNeovimDrivenInsert());
        assertFalse(keys.takesPaste(), "Eclipse types and pastes now");
    }

    /** Eclipse waits only for the end of the insert before: a key right behind the paste is Neovim's, too. */
    @Test
    void aPasteWhileTheLastInsertIsFinishedKeepsEclipseFromTyping() throws Exception {
        boolean[] ending = { true };
        state.setInsertEnding(() -> ending[0]);
        nvim.mode = new Mode("n", false);
        state.readMode();
        nvim.after.put("i", new Mode("i", false));
        queue("i");
        lastChange().afterApply().run();
        assertTrue(keys.takesPaste());

        keys.pasteComing("PQ", () -> { });
        state.insertFinished(() -> ending[0] = false);
        assertTrue(keys.isNeovimDrivenInsert(), "the paste is still on its way");
        keys.pasteQueued();
        lastChange().afterApply().run();
        assertFalse(keys.isNeovimDrivenInsert(), "Eclipse types the next key");
    }

    /**
     * The insert is over when Neovim gets to the paste, or waits for a register's name: the text is Eclipse's, and
     * Neovim is asked for nothing it could not answer.
     */
    @Test
    void aPasteNeovimHasNoInsertForGoesBackToEclipse() throws Exception {
        for (Mode mode : List.of(new Mode("n", false), new Mode("i", true), new Mode("ic", false), new Mode("R", false))) {
            nvim.mode = new Mode("i", false);
            state.readMode();
            List<String> back = new ArrayList<>();
            keys.pasteComing("PQ", () -> back.add("PQ"));
            nvim.mode = mode;
            nvim.calls.clear();
            keys.pasteQueued();
            assertEquals(List.of("PQ"), back, mode.toString());
            assertEquals(List.of(), nvim.calls.stream().filter(call -> !call.contains("ode")).toList(), mode.toString());
            assertFalse(keys.takesPaste(), mode.toString());
        }
    }

    /** The session ends with pastes in the queue: Eclipse gets each once, in order, also if a task still runs. */
    @Test
    void pastesStillQueuedAsTheSessionEndsGoBackToEclipse() throws Exception {
        nvim.mode = new Mode("i", false);
        state.readMode();
        List<String> back = new ArrayList<>();
        keys.pasteComing("PQ", () -> back.add("PQ"));
        keys.pasteComing("RS", () -> back.add("RS"));
        keys.givePastesBack();
        keys.givePastesBack();
        keys.pasteQueued();
        assertEquals(List.of("PQ", "RS"), back);
        assertFalse(nvim.calls.contains("paste PQ"));
    }

    /** A paste Neovim refuses, or cannot take any more, is Eclipse's; one it is only slow with is still to come. */
    @Test
    void aPasteThatFailsGoesBackToEclipse() throws Exception {
        nvim.mode = new Mode("i", false);
        state.readMode();
        List<String> back = new ArrayList<>();
        for (Exception failure : List.of(new TimeoutException(), new IllegalStateException("Neovim is closed"))) {
            nvim.pasteFailure = failure;
            keys.pasteComing("PQ", () -> back.add(failure.getClass().getSimpleName()));
            assertThrows(failure.getClass(), () -> keys.pasteQueued());
        }
        assertEquals(List.of("IllegalStateException"), back);
    }

    /** Neovim took longer than a call may: Eclipse gets the text as the session ends, unless it came or was answered. */
    @Test
    void aSlowPasteIsKeptUntilItsTextCame() throws Exception {
        nvim.mode = new Mode("i", false);
        state.readMode();
        List<String> back = new ArrayList<>();
        nvim.pasteFailure = new TimeoutException();
        for (String how : List.of("lost", "came", "answered", "refused")) {
            keys.pasteComing(how, () -> back.add(how));
            assertThrows(TimeoutException.class, keys::pasteQueued);
            switch (how) {
                case "came" -> keys.neovimsLinesShown(List.of("so it came in"));
                case "answered" -> nvim.pasteEnded.accept(null);
                case "refused" -> nvim.pasteEnded.accept(new IllegalStateException("nomodifiable"));
                default -> { }
            }
        }
        assertEquals(List.of("refused"), back);
        keys.givePastesBack();
        assertEquals(List.of("refused", "lost"), back);
    }

    /** At an Esc or a {@code Ctrl} key the document is on its way to Neovim: a paste goes into it, as before the key. */
    @Test
    void aPasteDuringAHandOverIsEclipses() throws Exception {
        nvim.mode = new Mode("i", false);
        state.readMode();
        assertTrue(keys.takesPaste());
        keys.handOver(task -> true, () -> { });
        assertFalse(keys.takesPaste());
    }

    /**
     * か begun while the editor still finishes the insert before this one (a mapping to {@code <Esc>A}): Eclipse's turn
     * begins behind that, and the insert stays Neovim's until the word is committed.
     */
    @Test
    void anInsertStaysNeovimsForAWordBegunWhileTheLastOneIsFinished() throws Exception {
        for (boolean composes : new boolean[] { true, false }) {
            boolean[] ending = { true };
            AtomicBoolean composing = new AtomicBoolean();
            keys.setComposing(composing::get);
            state.setInsertEnding(() -> ending[0]);
            nvim.mode = new Mode("n", false);
            state.readMode();
            nvim.after.put("i", new Mode("i", false));
            queue("i");
            lastChange().afterApply().run();
            assertFalse(keys.isNeovimDrivenInsert());

            composing.set(composes);
            state.insertFinished(() -> ending[0] = false);
            assertTrue(state.isEclipseTypingReady());
            assertEquals(composes, keys.isNeovimDrivenInsert(), "the word is for Neovim");

            state.insertFinished(() -> { }); // of an editor closed meanwhile: nothing waits for it
            assertEquals(composes, keys.isNeovimDrivenInsert());
        }
    }

    /** The insert ended before its sync was applied: nothing is marked, or the next insert would start as Neovim's. */
    @Test
    void composingInNormalModeMarksNoInsert() throws Exception {
        keys.setComposing(() -> true);
        nvim.mode = new Mode("i", false);
        state.readMode();
        state.syncBuffer();
        nvim.mode = new Mode("n", false);
        state.readMode();
        lastChange().afterApply().run();
        assertFalse(keys.isNeovimDrivenInsert());
    }

    /** No key waits when the insert's sync is applied: Eclipse types at once, as before. */
    @Test
    void anInsertEnteredWithNoKeyWaitingLetsEclipseType() throws Exception {
        nvim.mode = new Mode("n", false);
        state.readMode();
        nvim.after.put("i", new Mode("i", false));

        queue("i");
        lastChange().afterApply().run();

        assertTrue(state.isEclipseTypingReady());
        assertFalse(keys.isNeovimDrivenInsert());
    }

    /** A block-visual I: Neovim types to the end (Esc repeats the text on every line), even after a gap key. */
    @Test
    void anInsertFromBlockwiseVisualIsNotHandedBack() throws Exception {
        nvim.mode = new Mode("\u0016", false);
        state.readMode();
        nvim.after.put("I", new Mode("i", false));
        queue("I");
        keys.driveFromNeovim(); // a gap key as well
        nvim.calls.clear();

        queue("x");

        assertFalse(nvim.calls.contains("bufferLines"), nvim.calls.toString());
        assertTrue(keys.isNeovimDrivenInsert());
    }

    // ---- an insert that begins in a plug-in's focused floating window (a picker's prompt) ----

    /** Neovim's report of a mode, as the session hands it on: where it was made, then the mode. */
    private void report(String mode, boolean inFocusedFloat) {
        keys.onModeReport(mode, inFocusedFloat);
        state.dispatchMode(mode);
    }

    /**
     * Telescope starts insert mode in its prompt from a {@code vim.schedule} callback, after the key
     * that opened it was answered: only the report says so. The insert is Neovim's at once, and a
     * key typed before Eclipse could type is not handed back: Eclipse never types into the document.
     */
    @Test
    void anInsertReportedFromAFocusedFloatIsNeovimsToItsEnd() throws Exception {
        report("i", true);

        assertTrue(keys.isNeovimDrivenInsert(), "every key goes to the prompt");
        keys.driveFromNeovim(); // a key typed before Eclipse had Neovim's text, as KeyRouter does
        nvim.mode = new Mode("i", false);
        queue("x");
        assertFalse(nvim.calls.contains("bufferLines"), "no hand-back to Eclipse: " + nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert());
        assertFalse(state.isEclipseTypingReady());
    }

    /**
     * Replace mode is Neovim's from its report on, so also when no key began it (a plug-in's
     * {@code nvim_feedkeys("R")}), and a key typed before that report was handled gives nothing back.
     */
    @Test
    void replaceModeIsNeovimsToItsEnd() throws Exception {
        report("R", false);

        assertTrue(keys.isNeovimDrivenInsert(), "every key goes to Neovim, which writes over the text");
        keys.driveFromNeovim();
        nvim.mode = new Mode("R", false);
        nvim.calls.clear();
        queue("x");
        assertFalse(nvim.calls.contains("bufferLines"), "no hand-back to Eclipse: " + nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert());
        report("n", false);
        assertFalse(keys.isNeovimDrivenInsert(), "over with the insert");
    }

    /** The Insert key in an insert Neovim drives for the moment: replace mode is not handed back to Eclipse. */
    @Test
    void aPendingHandBackDoesNotGoOffInReplaceMode() throws Exception {
        ctrlRWaitingForARegister();
        nvim.after.put("a", new Mode("R", false));

        queue("a");

        assertFalse(nvim.calls.contains("bufferLines"), "no hand-back: " + nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert());
    }

    /**
     * A hand-back pending from an insert in the text, and Neovim carried into a float meanwhile:
     * Eclipse must not start typing, as its keys would go to the document, not the float.
     */
    @Test
    void aPendingHandBackDoesNotGoOffInAFloat() throws Exception {
        ctrlRWaitingForARegister();
        keys.onModeReport("i", false);
        keys.onModeReport("i", true); // the same insert, its window now a float: no new owner
        nvim.after.put("a", new Mode("i", false));

        queue("a");

        assertFalse(nvim.calls.contains("bufferLines"), "no hand-back: " + nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert());
    }

    /** A picker that starts insert mode within its command: the mode read after the key decides, the same way. */
    @Test
    void anInsertAfterAKeyInAFocusedFloatIsNeovimsToItsEnd() throws Exception {
        nvim.after.put("<CR>", new Mode("i", false));
        keys.onModeReport("n", true); // Neovim's report of the float, made while it handled the key

        queue("<CR>");

        assertTrue(keys.isNeovimDrivenInsert());
        keys.driveFromNeovim();
        nvim.calls.clear();
        queue("x");
        assertFalse(nvim.calls.contains("bufferLines"), "no hand-back to Eclipse: " + nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert());
    }

    @Test
    void anInsertReportedFromTheEditorsWindowIsEclipsesAsBefore() {
        report("i", false);

        assertFalse(keys.isNeovimDrivenInsert());
    }

    /**
     * Only where an insert begins counts: Eclipse's insert stays Eclipse's when a float takes the
     * focus during it (Neovim is sent back from that float: util/EnterDecision), since Eclipse's typed text is not
     * in Neovim yet.
     */
    @Test
    void anInsertEclipseTypesStaysEclipsesWhenAFloatTakesTheFocus() {
        report("i", false);
        report("ic", true); // still an insert, now reported from a float

        assertFalse(keys.isNeovimDrivenInsert());
    }

    /** Esc in the prompt ends the insert; the next one, in the editor's window, is Eclipse's again. */
    @Test
    void theNextInsertInTheEditorsWindowIsEclipsesAgain() {
        report("i", true);
        report("n", true);
        assertFalse(keys.isNeovimDrivenInsert());

        report("n", false); // the picker closed: back in the editor's window
        report("i", false);

        assertFalse(keys.isNeovimDrivenInsert());
    }

    /** While recording, the macro must hold every typed key: Neovim types to the end. */
    @Test
    void anInsertWhileRecordingIsNotHandedBack() throws Exception {
        recording = "q";
        nvim.mode = new Mode("i", false);
        state.syncModeAndCursor(); // the snapshot reports the recording
        keys.driveFromNeovim();
        nvim.calls.clear();

        queue("x");

        assertFalse(nvim.calls.contains("bufferLines"), nvim.calls.toString());
        assertTrue(keys.isNeovimDrivenInsert());
    }

    /** Esc while Neovim still waits ends the insert: no hand-back is left for the next one. */
    @Test
    void leavingTheInsertDropsTheHandBack() throws Exception {
        ctrlRWaitingForARegister();
        nvim.after.put("<Esc>", new Mode("n", false));

        queue("<Esc>");

        assertFalse(keys.isHandBackPending());
        assertFalse(keys.isNeovimDrivenInsert());
    }

    // ---- Neovim's completion: Ctrl-N, Ctrl-P, the Ctrl-X modes ----

    /** Ctrl-N as the session queues it: counted on the UI thread, then its sync point on the input thread. */
    private void ctrlNCompleting() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.after.put("<C-n>", new Mode("ic", false));
        keys.completionQueued();
        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");
    }

    /**
     * {@code al}, Ctrl-N: Neovim inserts the first match and completes on (mode {@code ic}). It
     * types the insert from here; the document is compared with Neovim's text, but applying that
     * does not let Eclipse type.
     */
    @Test
    void afterCtrlNNeovimTypesWhileItCompletes() throws Exception {
        ctrlNCompleting();

        assertEquals(List.of("push document", "setCursor 1:2", "type <C-n>", "keysConsumed", "snapshot", "bufferLines"),
                nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert());
        assertTrue(keys.isCompleting());
        lastChange().afterApply().run(); // the editor applied the sync
        assertFalse(state.isEclipseTypingReady(), "the next key steers the completion: it is Neovim's");
        assertTrue(keys.isNeovimDrivenInsert());
    }

    /**
     * Ctrl-N mapped in Insert mode, as nvim-cmp and blink.cmp map it: their menu leaves Neovim in
     * plain Insert mode ({@code i}, not {@code ic}), and the match may come later than the key's
     * answer. Neovim types the rest of the insert: no hand-back, and the applied sync does not
     * let Eclipse type.
     */
    @Test
    void aMappedCtrlNLeavesTheRestOfTheInsertToNeovim() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedInInsert.add("<C-n>");
        keys.completionQueued();

        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");

        assertTrue(keys.isNeovimDrivenInsert());
        assertFalse(keys.isHandBackPending());
        lastChange().afterApply().run(); // the editor applied the sync
        assertFalse(state.isEclipseTypingReady(), "Neovim types on");
        assertTrue(keys.isNeovimDrivenInsert());
    }

    /** The same Ctrl-N unmapped, over at once (no match): Eclipse types again, as before. */
    @Test
    void anUnmappedCtrlNOverAtOnceHandsTheInsertBack() throws Exception {
        nvim.mode = new Mode("i", false);
        keys.completionQueued();

        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");
        lastChange().afterApply().run();

        assertTrue(state.isEclipseTypingReady(), "Eclipse types again");
        assertFalse(keys.isNeovimDrivenInsert());
    }

    /**
     * Only the completion keys are asked about: Neovim maps Ctrl-W itself ({@code <C-G>u<C-W>}),
     * so a mapped Ctrl-W is no sign of a plug-in, and Eclipse types again after it as before.
     */
    @Test
    void aMappedCtrlWIsNotAskedAboutAndHandsBack() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedInInsert.add("<C-w>");

        syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 2), "<C-w>");
        lastChange().afterApply().run();

        assertEquals(List.of(), nvim.askedMapped);
        assertTrue(state.isEclipseTypingReady(), "Eclipse types again");
    }

    /** A question that fails counts as no mapping: the key is still sent, and the insert handed back. */
    @Test
    void aFailedMappingQuestionHandsBackAsBefore() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedQuestionFails = true;
        keys.completionQueued();

        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");
        lastChange().afterApply().run();

        assertEquals(List.of("<C-n>"), nvim.askedMapped);
        assertTrue(nvim.calls.contains("type <C-n>"), nvim.calls.toString());
        assertTrue(state.isEclipseTypingReady());
    }

    /**
     * A mapped Ctrl-N that leaves the insert (a plug-in's mapping ending in {@code <Esc>}): the
     * report of Normal mode can arrive while the key is still being sent. The marking was set
     * before, so that report ends it, and the next insert is Eclipse's again.
     */
    @Test
    void aMappedCompletionKeyThatLeavesTheInsertLeavesNoMarkingBehind() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedInInsert.add("<C-n>");
        nvim.after.put("<C-n>", new Mode("n", false));
        nvim.whileTyping = () -> keys.onModeChanged("n");
        keys.completionQueued();

        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");

        assertFalse(keys.isNeovimDrivenInsert());
        assertFalse(keys.isHandBackPending());
    }

    /**
     * A mapped Ctrl-N whose send failed (timed out): the key may still reach Neovim and its
     * mapping run, so the insert stays Neovim's; nothing is handed back to Eclipse.
     */
    @Test
    void aMappedCompletionKeyThatFailsToSendLeavesTheInsertToNeovim() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedInInsert.add("<C-n>");
        nvim.failingKey = "<C-n>";
        keys.completionQueued();

        assertThrows(IllegalStateException.class,
                () -> syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>"));

        assertTrue(keys.isNeovimDrivenInsert());
        assertFalse(keys.isHandBackPending(), "not given back to Eclipse while the match may still come");
    }

    /**
     * A mapped Ctrl-N that leaves Neovim waiting for another key (a mapping that calls
     * {@code getchar()}): nothing more is asked of Neovim, which would answer only after that key,
     * and the insert stays Neovim's, with no hand-back once the key arrives.
     */
    @Test
    void aMappedCompletionKeyThatWaitsForAnotherKeepsTheInsertNeovims() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedInInsert.add("<C-n>");
        nvim.after.put("<C-n>", new Mode("i", true));
        keys.completionQueued();

        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");

        assertTrue(keys.isNeovimDrivenInsert());
        assertFalse(keys.isHandBackPending());
        assertFalse(nvim.calls.contains("bufferLines"), nvim.calls.toString());
    }

    /**
     * A mapped Ctrl-N that starts Neovim's own list ({@code inoremap <C-n> <C-n>}, mode {@code ic}):
     * the insert is Neovim's to its end, so the completion's routing is not that of one handed back
     * ({@code isCompleting}), but every Ctrl letter is Neovim's while the list is open, so that
     * {@code Ctrl-Y} accepts even where the Ctrl Keys page gave it to Eclipse. With a plug-in's own
     * menu Neovim stays in {@code i}, and the page's choice stands.
     */
    @Test
    void aMappedCtrlNThatOpensNeovimsListTakesEveryCtrlLetter() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedInInsert.add("<C-n>");
        nvim.after.put("<C-n>", new Mode("ic", false));
        keys.completionQueued();

        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");

        assertFalse(keys.isCompleting());
        assertTrue(keys.takesEveryCtrlLetter());
        nvim.after.put("<C-y>", new Mode("i", false));
        queue("<C-y>");
        assertFalse(keys.takesEveryCtrlLetter(), "the list is closed: the page decides again");
        assertTrue(keys.isNeovimDrivenInsert());
    }

    /**
     * Ctrl-O's one command in an insert Neovim owns (here a mapped Ctrl-N's; a mapping that runs
     * {@code <C-o>} does the same) does not end it: Neovim is back in that insert once the command
     * ends, and goes on typing it. Esc then ends it.
     */
    @Test
    void ctrlOInAnInsertNeovimOwnsKeepsItNeovims() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedInInsert.add("<C-n>");
        keys.completionQueued();
        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");
        nvim.after.put("<C-o>", new Mode("niI", false));
        nvim.after.put("zz", new Mode("i", false));

        keys.onModeChanged("niI"); // the reports, on the reader thread
        keys.onModeChanged("i");
        assertTrue(keys.isNeovimDrivenInsert(), "the reports of niI and back keep it");
        queue("<C-o>");
        assertTrue(keys.isNeovimDrivenInsert(), "in niI");
        queue("zz");
        assertTrue(keys.isNeovimDrivenInsert(), "back in the insert, still Neovim's");

        nvim.after.put("<Esc>", new Mode("n", false));
        queue("<Esc>");
        assertFalse(keys.isNeovimDrivenInsert());
    }

    /** In an insert Eclipse types, Ctrl-O ends a Neovim-driven moment as before. */
    @Test
    void ctrlOInAnInsertEclipseTypesEndsItsNeovimDrivenMoment() throws Exception {
        nvim.mode = new Mode("i", false);
        keys.driveFromNeovim();

        keys.onModeChanged("niI");

        assertFalse(keys.isNeovimDrivenInsert());
        assertFalse(keys.isHandBackPending());
    }

    /**
     * A key that leaves the insert for a pending operator ({@code inoremap <C-w> <Esc>d}, mode
     * {@code no}, Neovim waiting for the motion): the insert is over, and no Neovim-driven insert
     * is left behind for the Normal-mode keys that follow.
     */
    @Test
    void aKeyThatLeavesTheInsertForAPendingOperatorLeavesNoMarking() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.after.put("<C-w>", new Mode("no", true));

        syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 2), "<C-w>");

        assertFalse(keys.isNeovimDrivenInsert());
        assertFalse(keys.isHandBackPending());
    }

    /** The same for a mapped completion key. */
    @Test
    void aMappedCompletionKeyThatLeavesForAPendingOperatorLeavesNoMarking() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.mappedInInsert.add("<C-n>");
        nvim.after.put("<C-n>", new Mode("no", true));
        nvim.whileTyping = () -> keys.onModeChanged("no");
        keys.completionQueued();

        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-n>");

        assertFalse(keys.isNeovimDrivenInsert());
        assertFalse(keys.isHandBackPending());
    }

    /** From the moment Ctrl-N is routed, before its task has run, the completion counts as going on. */
    @Test
    void aQueuedCompletionCountsBeforeItsTaskRuns() throws Exception {
        nvim.mode = new Mode("i", false);
        assertFalse(keys.isCompleting());
        keys.completionQueued();
        assertTrue(keys.isCompleting(), "the key contexts give Neovim every Ctrl letter for the very next key");
    }

    /** The session is closed and the key's task will never run: the completion is not left counted. */
    @Test
    void aCompletionWhoseTaskIsRefusedDoesNotStayCounted() throws Exception {
        nvim.mode = new Mode("i", false);
        keys.handOverCompletion(task -> false, () -> { });
        assertFalse(keys.isCompleting());
        assertFalse(keys.isLeavingInsertMode());
    }

    /** Ctrl-N again moves to the next match: still completing, so no hand-back. */
    @Test
    void aKeyThatSteersTheCompletionDoesNotHandBack() throws Exception {
        ctrlNCompleting();
        nvim.calls.clear();

        queue("<C-n>");

        assertFalse(nvim.calls.contains("bufferLines"), "no hand-back handshake: " + nvim.calls);
        assertTrue(keys.isNeovimDrivenInsert());
        assertTrue(keys.isCompleting());
    }

    /** The key that ends the completion ({@code (}, Ctrl-Y, Ctrl-E) brings plain insert mode back, and Eclipse types again. */
    @Test
    void theKeyThatEndsTheCompletionHandsTheInsertBack() throws Exception {
        ctrlNCompleting();
        nvim.after.put("(", new Mode("i", false));

        queue("(");

        assertFalse(keys.isCompleting());
        assertTrue(nvim.calls.contains("type ("), "Neovim inserted the bracket");
        lastChange().afterApply().run(); // the editor applied the hand-back's sync
        assertFalse(keys.isNeovimDrivenInsert());
        assertTrue(state.isEclipseTypingReady(), "Eclipse types the next key");
    }

    /** Ctrl-X and a key that names no kind of completion: over at once, so typing goes back with the usual handshake. */
    @Test
    void aCompletionThatIsOverAtOnceHandsBackAtOnce() throws Exception {
        nvim.mode = new Mode("i", false);
        keys.completionQueued();

        syncInsertThenComplete(new InsertReplay.SyncPoint(null, 1, 2), "<C-x><C-a>");

        assertFalse(keys.isCompleting());
        assertTrue(keys.isNeovimDrivenInsert(), "Neovim's since the key was routed, until the editor has its text");
        lastChange().afterApply().run(); // the editor applied the hand-back's sync
        assertFalse(keys.isNeovimDrivenInsert());
        assertTrue(state.isEclipseTypingReady());
    }

    /** A click into the text while the list is open: the completion ends with the text kept, and Eclipse types. */
    @Test
    void endingTheCompletionSendsCtrlXCtrlZAndHandsBack() throws Exception {
        ctrlNCompleting();
        nvim.after.put("\u0018\u001a", new Mode("i", false));
        nvim.calls.clear();

        keys.endCompletion();

        assertTrue(nvim.calls.contains("feed \u0018\u001a"), "Ctrl-X Ctrl-Z, typed with no mapping applied: " + nvim.calls);
        lastChange().afterApply().run();
        assertTrue(state.isEclipseTypingReady());
    }

    /** No completion going on: nothing is typed. In Normal mode Ctrl-X would subtract from a number. */
    @Test
    void endingACompletionThatIsNotGoingOnTypesNothing() throws Exception {
        keys.endCompletion();
        nvim.mode = new Mode("i", false);
        keys.endCompletion();
        assertEquals(List.of(), nvim.calls);
    }

    /** While recording, Neovim owns the insert: the plug-in's keys would land in the macro, so none is sent. */
    @Test
    void anInsertNeovimOwnsIsNeverEndedByThePlugIn() throws Exception {
        recording = "q";
        type("j"); // the snapshot reports the recording
        nvim.after.put("i", new Mode("i", false));
        type("i");
        assertTrue(keys.isNeovimDrivenInsert());
        nvim.after.put("<C-n>", new Mode("ic", false));
        type("<C-n>");
        nvim.calls.clear();

        assertFalse(keys.isCompleting(), "the Ctrl Keys page's choice stands, as in any recorded insert");
        keys.endCompletion();

        assertEquals(List.of(), nvim.calls);
    }

    private void ctrlRWaitingForARegister() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.after.put("<C-r>", new Mode("i", true));
        syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 0), "<C-r>");
        assertTrue(keys.isHandBackPending());
        nvim.calls.clear();
    }

    /** One key as the session queues it: counted, then typed on the input thread. */
    private void queue(String key) throws Exception {
        keys.keyQueued();
        keys.inputQueued(key);
    }

    private BufferChange lastChange() {
        return editor.changes.get(editor.changes.size() - 1);
    }

    /** Ctrl-O: one normal-mode command; entering insert again after it is the usual sync. */
    @Test
    void ctrlOLeavesInsertForOneCommandWithoutABufferSync() throws Exception {
        nvim.mode = new Mode("i", false);
        nvim.after.put("<C-o>", new Mode("niI", false));

        syncInsertThenInput(new InsertReplay.SyncPoint(null, 1, 0), "<C-o>");

        assertFalse(nvim.calls.contains("bufferLines"), nvim.calls.toString());
        assertTrue(heard.contains("mode niI"));
    }

    @Test
    void enterOnAColonLineIsTypedAndSyncsNoBuffer() throws Exception {
        nvim.mode = new Mode("c", false);
        nvim.after.put("<CR>", new Mode("n", false));

        type("<CR>");

        assertEquals(List.of("type <CR>", "snapshot"), nvim.calls);
    }

    // ---- the mouse ----

    @Test
    void aMouseEventGoesToNeovimThenTheStateIsRead() throws Exception {
        nvim.after.put("mouse drag", new Mode("v", false));

        keys.mouse(new MouseInput(MouseInput.Action.PRESS, "", 2, 3));
        keys.mouse(new MouseInput(MouseInput.Action.DRAG, "", 3, 1));

        assertEquals(List.of("mouse press 2:3", "keysConsumed", "snapshot", "mouse drag 3:1", "keysConsumed",
                "snapshot"), nvim.calls);
        assertEquals(List.of("mode n", "mode v"), heard, "the drag started visual mode");
    }

    /** {@code d} then a click: Neovim would not run the script until {@code d} is complete. */
    @Test
    void aMouseEventWhileNeovimWaitsForTheRestOfACommandIsDropped() throws Exception {
        nvim.mode = new Mode("no", true);

        keys.mouse(new MouseInput(MouseInput.Action.PRESS, "", 2, 3));

        assertEquals(List.of(), nvim.calls);
    }

    // ---- macro playback ----

    @Test
    void aMacroIsAppliedAsOneBufferChangeAfterItFinished() throws Exception {
        nvim.after.put("@", new Mode("n", true)); // waiting for the register name
        nvim.after.put("a", new Mode("n", false));
        nvim.keyWithLineEvent = "a"; // the macro's own edits arrive as line events
        nvim.lines = List.of("after macro");

        type("@", "a");

        assertEquals(List.of("type @", "hold the changes", "type a", "ask for the lines", "snapshot"), nvim.calls);
        assertEquals(List.of("buffer [after macro]", "mode n"), heard);
        assertEquals(new BufferChange(0, 1, List.of("after macro")), lastChange().asLines(), "the lines it changed");
    }

    /**
     * {@code @a} with {@code a} = {@code ddf}: the {@code dd}'s line event is held back, then {@code f}
     * waits for its character. Neovim answers nothing while it waits; the key that ends the wait lets
     * it answer the question asked before, and the deleted line leaves the document too.
     */
    @Test
    void aMacroThatStopsWaitingForAKeyIsSyncedAfterThatKey() throws Exception {
        nvim.after.put("@", new Mode("n", true)); // waiting for the register name
        nvim.after.put("a", new Mode("n", true)); // the macro's f waits for its character
        nvim.after.put("x", new Mode("n", false));
        nvim.keyWithLineEvent = "a"; // the dd
        nvim.lines = List.of("after macro");

        type("@", "a");
        assertEquals(List.of(), heard, "the dd's event is held back");

        type("x");

        assertEquals(List.of("type @", "hold the changes", "type a", "ask for the lines", "type x", "snapshot"),
                nvim.calls, "asked once");
        assertEquals(List.of("buffer [after macro]", "mode n"), heard);
        assertEquals(new BufferChange(0, 1, List.of("after macro")), lastChange().asLines(), "the lines it changed");
    }

    /**
     * {@code a} = {@code dd<Space>}, and {@code <Space>} is a mapping's first key: {@code 'timeoutlen'}
     * ends the wait, no key does. The editor has the macro's change then, before a plug-in's timer
     * changes a line counted without the deleted one.
     */
    @Test
    void aWaitThatEndsByItselfBringsTheMacroWithoutAKey() throws Exception {
        nvim.after.put("@", new Mode("n", true));
        nvim.after.put("a", new Mode("n", true));
        nvim.keyWithLineEvent = "a";
        nvim.lines = List.of("after macro", "a timer's in the wait");
        type("@", "a");
        nvim.lineEvent(1, 2, "a timer's in the wait");
        assertEquals(List.of(), heard, "counted in lines the document does not have");

        nvim.mode = new Mode("n", false);
        nvim.answerIfIdle();
        nvim.lineEvent(1, 2, "a timer's after it");

        assertEquals(List.of("buffer [after macro, a timer's in the wait]", "buffer [a timer's after it]"), heard);
    }

    /**
     * {@code @a} stops waiting in {@code f}, then another editor is attached: the key typed there
     * that ends the wait is an ordinary key, which waits for no macro.
     */
    @Test
    void aKeyInAnotherEditorDoesNotWaitForAMacro() throws Exception {
        nvim.after.put("@", new Mode("n", true));
        nvim.after.put("a", new Mode("n", true));
        nvim.after.put("<Esc>", new Mode("n", false));
        type("@", "a");
        nvim.macroRuns = true;

        keys.onAttachedBufferChanged(); // NeovimSession.showWindow, for another buffer
        nvim.calls.clear();
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            type("<Esc>"); // would log "a macro is still running" if it waited
            log.assertNothingAtOrAbove(Level.WARNING);
        }

        assertEquals(List.of("type <Esc>", "snapshot"), nvim.calls);
    }

    /** Once that sync is done, the next keys are ordinary keys again. */
    @Test
    void afterTheKeyThatFinishesAMacroKeysAreOrdinary() throws Exception {
        nvim.after.put("@", new Mode("n", true));
        nvim.after.put("a", new Mode("n", true));
        nvim.after.put("x", new Mode("n", false));
        type("@", "a", "x");
        nvim.calls.clear();

        type("j");

        assertEquals(List.of("type j", "snapshot"), nvim.calls);
    }

    /**
     * A macro that runs longer than a key waits: its changes stay held back, for their line numbers
     * count without those before them, and all come when it ends.
     */
    @Test
    void aMacroThatDoesNotFinishInTimeIsAppliedWhenItEnds() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            nvim.after.put("@", new Mode("n", true));
            nvim.after.put("a", new Mode("n", false));
            nvim.keyWithLineEvent = "a";
            nvim.macroRuns = true;
            type("@", "a");
            log.assertLogged(Level.WARNING, "a macro is still running");
            type("j"); // an ordinary key: it does not wait for the macro again
            assertEquals(1, log.records().stream().filter(r -> r.getLevel() == Level.WARNING).count());

            nvim.lineEvent(1, 2, "later");
            assertFalse(heard.stream().anyMatch(told -> told.startsWith("buffer")), heard.toString());

            nvim.macroRuns = false;
            nvim.lines = List.of("event for a", "later");
            nvim.answerIfIdle();
            assertEquals("buffer [event for a, later]", heard.get(heard.size() - 1));
            assertEquals(new BufferChange(0, 2, nvim.lines), lastChange().asLines());
        }
    }

    /** The key that names the register got lost: the editor hears Neovim again after the answer. */
    @Test
    void aFailedKeyDuringMacroStartResumesBufferEvents() {
        nvim.after.put("@", new Mode("n", true));
        nvim.failingKey = "a";

        assertThrows(IllegalStateException.class, () -> type("@", "a"));
        nvim.mode = new Mode("n", false);
        nvim.answerIfIdle();

        nvim.lineEvent(0, 1, "later");
        assertEquals("buffer [later]", heard.get(heard.size() - 1));
    }
}
