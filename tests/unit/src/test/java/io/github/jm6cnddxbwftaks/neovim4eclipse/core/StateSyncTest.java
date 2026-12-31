// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Mode;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.StatusItem;

/**
 * State reading and publishing without Neovim: a fake answers the mode and the state snapshot, and
 * the listeners record what they heard, in order, as short strings such as {@code "cursor 2:3"}.
 */
class StateSyncTest {

    /** The attached buffer in these tests; any other number is a buffer the editor does not show. */
    private static final int ATTACHED = 1;

    /** Answers set per test; {@code null} for an answer means the request fails. */
    private static final class FakeNeovim implements StateSync.Neovim {
        Mode mode = new Mode("n", false);
        Object snapshot = snapshot(1, 0, ATTACHED);
        List<String> lines = List.of("alpha");
        /** The flags of the last snapshot request: statusline, folds. */
        /** The last snapshot's arguments: the statusline's width (0: none) and whether to read folds. */
        List<Object> snapshotFlags;
        /** Runs while a request is out: what Neovim reports before the input thread has the answer. */
        Runnable whileAnswering = () -> { };

        @Override
        public Mode getMode() {
            whileAnswering.run();
            if (mode == null) {
                throw new IllegalStateException("no answer");
            }
            return mode;
        }

        @Override
        public Object stateSnapshot(boolean statusLine, boolean folds) {
            snapshotFlags = List.of(statusLine, folds);
            whileAnswering.run();
            if (snapshot == null) {
                throw new IllegalStateException("timed out");
            }
            return snapshot;
        }

        @Override
        public List<String> bufferLines() {
            if (lines == null) {
                throw new IllegalStateException("no answer");
            }
            return lines;
        }
    }

    /** Records every event, and keeps the buffer changes so a test can run their after-apply action. */
    private static final class RecordingListeners implements StateSync.Listeners {
        final List<String> heard = new ArrayList<>();
        final List<BufferChange> changes = new ArrayList<>();

        @Override
        public void mode(String mode) {
            heard.add("mode " + mode);
        }

        @Override
        public void cursor(CursorPos cursor) {
            heard.add("cursor " + cursor.line1Based() + ":" + cursor.col0Based());
        }

        @Override
        public void selection(VisualSelection selection) {
            heard.add(selection.active()
                    ? "selection " + selection.mode() + " " + selection.startLine1Based() + ":"
                            + selection.startCol0Based() + "-" + selection.endLine1Based() + ":"
                            + selection.endCol0Based()
                    : "no selection");
        }

        @Override
        public void folds(FoldState folds) {
            heard.add("folds " + folds.bufnr() + " " + folds.closed());
        }

        @Override
        public boolean bufferChange(BufferChange change) {
            heard.add("buffer " + change.firstLine() + ".." + change.lastLine() + " " + change.newLines());
            changes.add(change);
            return true;
        }
    }

    private final FakeNeovim nvim = new FakeNeovim();
    private final RecordingListeners listeners = new RecordingListeners();
    private final StatusTracker status = new StatusTracker();
    private final StateSync state = new StateSync(nvim, listeners, status, (winid, bufnr) -> bufnr == ATTACHED,
            mode -> listeners.heard.add("onModeChanged " + mode)); // stands in for KeyInput#onModeChanged

    /**
     * A {@link LuaScripts#STATE_SNAPSHOT} answer (layout in {@link StateSnapshot}) with the cursor at
     * {@code line1:col0} in buffer {@code bufnr} and no visual selection.
     */
    private static List<Object> snapshot(int line1, int col0, int bufnr) {
        Object[] raw = new Object[StateSnapshot.FOLD_NOTICES + 1];
        Arrays.fill(raw, "");
        raw[StateSnapshot.CURSOR_LINE] = line1;
        raw[StateSnapshot.CURSOR_COL] = col0;
        raw[StateSnapshot.BUFNR] = bufnr;
        return new ArrayList<>(Arrays.asList(raw));
    }

    /** Like {@link #snapshot}, with a visual selection from {@code getpos()} (1-based columns). */
    private static List<Object> visualSnapshot(int line1, int col0, String mode, int startLine, int startCol1,
            int endLine, int endCol1) {
        List<Object> raw = snapshot(line1, col0, ATTACHED);
        raw.set(StateSnapshot.VISUAL_BOUNDS, startLine);
        raw.set(StateSnapshot.VISUAL_BOUNDS + 1, startCol1);
        raw.set(StateSnapshot.VISUAL_BOUNDS + 2, endLine);
        raw.set(StateSnapshot.VISUAL_BOUNDS + 3, endCol1);
        raw.set(StateSnapshot.VISUAL_BOUNDS + 4, mode);
        return raw;
    }

    // ---- syncModeAndCursor / publishState ----

    /**
     * Fold notices: a notice up to the number a published snapshot says Neovim had sent when it read
     * it is covered by it, and its read is dropped; a later one is read. Example: zc's redraw notice
     * 2 comes before the key's snapshot is read, which says 2; that snapshot holds the closed fold.
     */
    @Test
    void aFoldNoticeASnapshotAlreadyCoversIsNotReadAgain() {
        state.setFoldsEnabled(true);
        List<Object> raw = foldSnapshot(List.of(0L));
        raw.set(StateSnapshot.FOLD_NOTICES, 2L);
        nvim.snapshot = raw;
        state.publishState();
        nvim.snapshotFlags = null;

        state.syncAfterFoldsNotice(1);
        state.syncAfterFoldsNotice(2); // a burst: both sent before the snapshot was read

        assertNull(nvim.snapshotFlags, "both notices came before the snapshot was read");
    }

    @Test
    void aFoldNoticeSentAfterTheSnapshotWasReadIsRead() {
        state.setFoldsEnabled(true);
        List<Object> raw = foldSnapshot(List.of(0L));
        raw.set(StateSnapshot.FOLD_NOTICES, 2L);
        nvim.snapshot = raw;
        state.publishState();
        nvim.snapshotFlags = null;

        state.syncAfterFoldsNotice(3);

        assertEquals(List.of(true, true), nvim.snapshotFlags, "the notice may hold a change the snapshot missed");
    }

    /**
     * A snapshot of a window no editor shows (a picker's float took the keyboard) publishes no
     * folds: the notices it saw are still read, once the editor's window is current again.
     */
    @Test
    void aFoldNoticeASnapshotOfAnotherWindowSawIsStillRead() {
        state.setFoldsEnabled(true);
        List<Object> raw = foldSnapshot(List.of(0L));
        raw.set(StateSnapshot.BUFNR, ATTACHED + 1);
        raw.set(StateSnapshot.FOLD_NOTICES, 2L);
        nvim.snapshot = raw;
        state.publishState();
        nvim.snapshotFlags = null;

        state.syncAfterFoldsNotice(2);

        assertEquals(List.of(true, true), nvim.snapshotFlags);
    }

    @Test
    void aFoldNoticeWithNoSnapshotSinceIsRead() {
        state.syncAfterFoldsNotice(1);

        assertEquals(List.of(true, false), nvim.snapshotFlags);
    }

    @Test
    void inNormalModeModeCursorAndNoSelectionArePublished() {
        nvim.snapshot = snapshot(2, 3, ATTACHED);

        state.syncModeAndCursor();

        assertEquals(List.of("onModeChanged n", "mode n", "cursor 2:3", "no selection"), listeners.heard);
        assertEquals(new CursorPos(2, 3), state.lastCursor());
    }

    @Test
    void inVisualModeTheSelectionIsPublished() {
        nvim.mode = new Mode("v", false);
        nvim.snapshot = visualSnapshot(1, 4, "v", 1, 1, 1, 5);

        state.syncModeAndCursor();

        assertEquals(List.of("onModeChanged v", "mode v", "cursor 1:4", "selection v 1:0-1:4"),
                listeners.heard);
    }

    @Test
    void whileNeovimWaitsForTheRestOfACommandNothingIsPublished() {
        nvim.mode = new Mode("n", true); // after "f", waiting for the character

        state.syncModeAndCursor();

        assertEquals(List.of(), listeners.heard);
        assertNull(nvim.snapshotFlags, "no snapshot is requested while Neovim is blocked");
        assertTrue(state.isWaitingForArgument());
        assertEquals("n", state.mode());
    }

    @Test
    void cursorAndSelectionOfABufferTheEditorDoesNotShowAreDropped() {
        nvim.snapshot = snapshot(9, 9, ATTACHED + 1); // Neovim jumped to another file

        state.syncModeAndCursor();

        assertEquals(List.of("onModeChanged n", "mode n"), listeners.heard);
        assertEquals(new CursorPos(1, 0), state.lastCursor());
    }

    /**
     * The mode published is the snapshot's, not the one read before it. Eclipse ran {@code :w}: the
     * mode read at Enter was "c", and the Esc that closed Neovim's line made it "n" before Neovim
     * answered the snapshot. Publishing the old "c" left the status bar on {@code -- COMMAND --}.
     */
    @Test
    void theModeInTheSnapshotWinsOverTheOneReadBefore() {
        nvim.mode = new Mode("c", false);
        state.readMode(); // at Enter: Neovim was on its command line
        List<Object> raw = snapshot(1, 0, ATTACHED);
        while (raw.size() <= StateSnapshot.MODE) {
            raw.add("");
        }
        raw.set(StateSnapshot.MODE, "n");
        nvim.snapshot = raw;

        state.publishState();

        assertEquals(List.of("onModeChanged n", "mode n", "cursor 1:0", "no selection"), listeners.heard);
        assertEquals("n", state.mode());
    }

    @Test
    void aFailedSnapshotPublishesNothingAndDoesNotThrow() {
        nvim.snapshot = null;

        state.syncModeAndCursor();

        assertEquals(List.of(), listeners.heard);
    }

    /**
     * The current window's status line is asked for with every snapshot: each editor draws its own
     * window's under its text, whatever the status bar shows.
     */
    @Test
    void theStatusLineIsRequestedWithEverySnapshot() {
        status.setItems(Set.of(StatusItem.MODE));
        state.publishState();
        assertEquals(List.of(true, false), nvim.snapshotFlags);

        status.setItems(Set.of());
        state.publishState();
        assertEquals(List.of(true, false), nvim.snapshotFlags, "not tied to the status bar's parts");
    }

    // ---- folds ----

    /** A snapshot of the attached buffer whose fold element lists {@code closed}. */
    private static List<Object> foldSnapshot(Object closed) {
        List<Object> raw = snapshot(3, 0, ATTACHED);
        while (raw.size() <= StateSnapshot.FOLDS) {
            raw.add("");
        }
        raw.set(StateSnapshot.FOLDS, closed);
        return raw;
    }

    @Test
    void withFoldingOnTheClosedFoldsArePublishedBeforeTheCursor() {
        state.setFoldsEnabled(true);
        nvim.snapshot = foldSnapshot(List.of(0L, 2L));

        state.publishState();

        assertEquals(List.of(true, true), nvim.snapshotFlags);
        assertEquals(List.of("onModeChanged n", "mode n", "folds 1 [0, 2]", "cursor 3:0", "no selection"),
                listeners.heard);
    }

    @Test
    void anEmptyListIsPublishedButAMissingElementIsNot() {
        // Empty means "nothing closed" (zR, zn) and expands every fold; a short answer means nothing.
        state.setFoldsEnabled(true);
        nvim.snapshot = foldSnapshot(List.of());
        state.publishState();
        assertTrue(listeners.heard.contains("folds 1 []"), listeners.heard.toString());

        listeners.heard.clear();
        nvim.snapshot = snapshot(3, 0, ATTACHED);
        state.publishState();
        assertFalse(listeners.heard.stream().anyMatch(h -> h.startsWith("folds")), listeners.heard.toString());
    }

    @Test
    void withFoldingOffNoFoldsAreAskedForOrPublished() {
        nvim.snapshot = foldSnapshot(List.of(1L));

        state.publishState();

        assertEquals(List.of(true, false), nvim.snapshotFlags);
        assertFalse(listeners.heard.stream().anyMatch(h -> h.startsWith("folds")), listeners.heard.toString());
    }

    @Test
    void theFoldsOfABufferTheEditorDoesNotShowAreNotPublished() {
        state.setFoldsEnabled(true);
        List<Object> raw = foldSnapshot(List.of(1L));
        raw.set(StateSnapshot.BUFNR, ATTACHED + 1);
        nvim.snapshot = raw;

        state.publishState();

        assertFalse(listeners.heard.stream().anyMatch(h -> h.startsWith("folds")), listeners.heard.toString());
    }

    @Test
    void theRecordingRegisterReachesTheStatusTracker() {
        List<Object> raw = snapshot(1, 0, ATTACHED);
        raw.set(StateSnapshot.RECORDING, "q");
        nvim.snapshot = raw;

        state.publishState();

        assertEquals("q", status.recordingRegister());
    }

    // ---- readMode ----

    /**
     * Neovim answered {@code "i"}, then reported {@code "n"} as its insert ended, and the reader
     * thread recorded the report before the input thread got to the answer: the report stands, or
     * Eclipse would go on typing an insert Neovim has left. With no report meanwhile, the answer
     * counts again.
     */
    @Test
    void aModeAnswerOlderThanAReportDoesNotOverwriteIt() {
        state.dispatchMode("i");
        nvim.mode = new Mode("i", false);
        nvim.whileAnswering = () -> state.dispatchMode("n");

        state.readMode();

        assertEquals("n", state.mode());
        assertFalse(state.isTypingMode());
        nvim.whileAnswering = () -> { };
        nvim.mode = new Mode("v", false);
        state.readMode();
        assertEquals("v", state.mode(), "no report meanwhile: the answer counts");
    }

    /** The same for a snapshot: the listeners end on the report, and hear nothing of the old mode. */
    @Test
    void aSnapshotOlderThanAReportDoesNotOverwriteIt() {
        state.dispatchMode("v");
        List<Object> answer = visualSnapshot(1, 4, "v", 1, 1, 1, 5);
        while (answer.size() <= StateSnapshot.MODE) {
            answer.add("");
        }
        answer.set(StateSnapshot.MODE, "v"); // the answer's own mode, older than the report below
        nvim.snapshot = answer;
        nvim.whileAnswering = () -> state.dispatchMode("n");
        listeners.heard.clear();

        state.publishState();

        assertEquals("n", state.mode());
        assertEquals(List.of("onModeChanged n", "mode n", "onModeChanged n", "mode n", "cursor 1:4", "no selection"),
                listeners.heard, "the report, then the state published with it; no stale selection");
    }

    /**
     * The snapshot says Normal, and Neovim reports an insert beginning before the input thread has
     * that answer: {@code KeyInput.onModeChanged} must not hear the older mode, which would clear
     * what the report of the insert just set.
     */
    @Test
    void aSnapshotOlderThanAnInsertsReportDoesNotEndIt() {
        List<Object> answer = snapshot(1, 0, ATTACHED);
        while (answer.size() <= StateSnapshot.MODE) {
            answer.add("");
        }
        answer.set(StateSnapshot.MODE, "n");
        nvim.snapshot = answer;
        nvim.whileAnswering = () -> state.dispatchMode("i");

        state.publishState();

        assertEquals("i", state.mode());
        assertFalse(listeners.heard.contains("onModeChanged n"), listeners.heard.toString());
        assertFalse(listeners.heard.contains("mode n"), listeners.heard.toString());
    }

    @Test
    void aFailedModeReadReturnsNullAndKeepsTheLastMode() {
        state.dispatchMode("i");
        nvim.mode = null;

        assertNull(state.readMode());
        assertEquals("i", state.mode());
        assertFalse(state.isBlocked());
    }

    // ---- syncBuffer and when Eclipse may type ----

    @Test
    void syncBufferPublishesTheWholeBuffer() {
        nvim.lines = List.of("one", "two");

        state.syncBuffer();

        assertEquals(List.of("buffer 0..-1 [one, two]"), listeners.heard);
    }

    @Test
    void eclipseMayTypeOnlyOnceAFullSyncWasAppliedInInsertMode() {
        state.dispatchMode("i");
        state.syncBuffer();
        assertFalse(state.isEclipseTypingReady(), "the sync is not applied yet");

        listeners.changes.get(0).afterApply().run(); // the editor applied it

        assertTrue(state.isEclipseTypingReady());
    }

    /** A mapping to {@code <Esc>A}: the editor still finishes the first insert as the second one's text is there. */
    @Test
    void eclipseTypesOnlyOnceTheEditorHasFinishedTheInsertBefore() {
        boolean[] ending = { true };
        state.setInsertEnding(() -> ending[0]);
        state.dispatchMode("i");
        state.syncBuffer();
        listeners.changes.get(0).afterApply().run();
        assertFalse(state.isEclipseTypingReady());
        assertEquals(-1, state.insertEclipseTypes());

        ending[0] = false;
        assertTrue(state.isEclipseTypingReady());

        ending[0] = true;
        state.setInsertEnding(null); // the editor closed
        assertTrue(state.isEclipseTypingReady());
    }

    @Test
    void leavingInsertModeEndsEclipseTyping() {
        state.dispatchMode("i");
        state.syncBuffer();
        listeners.changes.get(0).afterApply().run();

        state.dispatchMode("n");
        state.dispatchMode("i"); // a new insert needs a new full sync first

        assertFalse(state.isEclipseTypingReady());
    }

    @Test
    void aFullSyncAppliedOutsideInsertModeDoesNotLetEclipseType() {
        state.syncBuffer();
        listeners.changes.get(0).afterApply().run();
        state.dispatchMode("i");

        assertFalse(state.isEclipseTypingReady());
    }

    /**
     * A sync read in normal mode (after a {@code :} command, say) that the editor applies only once
     * {@code i} has been read: it holds the text from before the insert, so it must not let Eclipse
     * type. If it did, Eclipse typed the next key, and the insert's own sync, applied after it,
     * took that key out again.
     */
    @Test
    void aSyncReadBeforeTheInsertDoesNotLetEclipseTypeInIt() {
        state.syncBuffer();
        nvim.mode = new Mode("i", false);
        state.readMode(); // the i is read; the editor has not applied the sync yet

        listeners.changes.get(0).afterApply().run();

        assertFalse(state.isEclipseTypingReady());
    }

    /** The same for a sync of an earlier insert, applied after its Esc and the next {@code i}. */
    @Test
    void aSyncOfAnEarlierInsertDoesNotLetEclipseTypeInTheNext() {
        state.dispatchMode("i");
        state.syncBuffer();
        state.dispatchMode("n");
        nvim.mode = new Mode("i", false);
        state.readMode();

        listeners.changes.get(0).afterApply().run();

        assertFalse(state.isEclipseTypingReady());
    }

    /** An insert ended and begun again with only {@link StateSync#readMode} hearing it needs a new sync. */
    @Test
    void anInsertReadAgainAfterNormalModeNeedsANewSync() {
        state.dispatchMode("i");
        state.syncBuffer();
        listeners.changes.get(0).afterApply().run();

        nvim.mode = new Mode("n", false);
        state.readMode();
        nvim.mode = new Mode("i", false);
        state.readMode();

        assertFalse(state.isEclipseTypingReady());
    }

    /**
     * A pause (a sync point's {@code Ctrl-W}) lasts until a sync read after it: one read before it
     * and applied after it holds Neovim's text from before the key.
     */
    @Test
    void aSyncReadBeforeAPauseDoesNotEndIt() {
        state.dispatchMode("i");
        state.syncBuffer();
        state.pauseEclipseTyping();

        listeners.changes.get(0).afterApply().run();
        assertFalse(state.isEclipseTypingReady(), "read before the pause");

        state.syncBuffer();
        listeners.changes.get(1).afterApply().run();
        assertTrue(state.isEclipseTypingReady(), "read after it");
    }

    @Test
    void aFailedBufferReadPublishesNothing() {
        try (ExpectedLog log = ExpectedLog.of(StateSync.class)) {
            nvim.lines = null;

            state.syncBuffer();

            assertEquals(List.of(), listeners.heard);
            log.assertLogged(Level.WARNING, "buffer sync failed");
        }
    }

    @Test
    void suppressedBufferEventsAreNotForwarded() {
        state.setSuppressBufferEvents(true);
        state.dispatchBufferChange(0, 1, List.of("typed"));
        state.syncBuffer();
        state.setSuppressBufferEvents(false);
        state.dispatchBufferChange(0, 1, List.of("after"));

        assertEquals(List.of("buffer 0..1 [after]"), listeners.heard);
    }

    // ---- dispatch ----

    @Test
    void aModeChangeReachesKeyInputBeforeTheListeners() {
        state.dispatchMode("i");

        assertEquals(List.of("onModeChanged i", "mode i"), listeners.heard);
        assertTrue(state.isTypingMode());
    }

    /**
     * The case {@code SafeState}'s report is for (see the class comment): Neovim's last
     * {@code ModeChanged} said {@code "n"}, an answer asked after it says {@code "i"} and counts, and
     * Neovim returns to Normal mode without another {@code ModeChanged}. Its report as it waits for
     * the next key repeats {@code "n"}, and that ends Eclipse's Insert mode.
     */
    @Test
    void aReportThatRepeatsTheLastModeCorrectsAnAnswerInBetween() {
        state.dispatchMode("n");
        nvim.mode = new Mode("i", false);
        state.readMode();
        assertEquals("i", state.mode(), "no report while it was out: the answer counts");

        state.dispatchMode("n");

        assertEquals("n", state.mode());
        assertFalse(state.isTypingMode());
    }

    /**
     * A report of the mode the listeners last heard reaches {@code KeyInput.onModeChanged}, not the
     * listeners: {@code SafeState} repeats it after every key. One of a mode they have not heard
     * reaches them, also when an answer recorded that mode first without telling them.
     */
    @Test
    void aReportOfTheModeTheListenersLastHeardIsNotPassedOn() {
        state.dispatchMode("n");
        listeners.heard.clear();

        state.dispatchMode("n");
        assertEquals(List.of("onModeChanged n"), listeners.heard);

        nvim.mode = new Mode("i", false);
        state.readMode(); // records "i", tells no listener
        state.dispatchMode("i");
        assertEquals(List.of("onModeChanged n", "onModeChanged i", "mode i"), listeners.heard);

        state.publishState(); // the snapshot after a key tells the mode, heard or not
        listeners.heard.clear();
        state.dispatchMode("n");
        assertEquals(List.of("onModeChanged n", "mode n"), listeners.heard, "the snapshot's mode was i");
    }

    @Test
    void aCursorSetByEclipseIsRememberedWithoutTellingTheListeners() {
        state.rememberCursor(new CursorPos(5, 2));

        assertEquals(new CursorPos(5, 2), state.lastCursor());
        assertEquals(List.of(), listeners.heard);
    }
}
