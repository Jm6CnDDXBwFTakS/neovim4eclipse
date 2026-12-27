// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.function.Consumer;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPos;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.EclipseSelection;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DocumentPush;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;

/**
 * {@link CaretSync} with a {@link FakeCaret} and a recording {@link CursorPort}: no widget, no
 * Neovim. Neovim positions are a 1-based line and a 0-based UTF-8 byte column; caret positions a
 * 1-based line and a 0-based UTF-16 column.
 */
class CaretSyncTest {

    /** Records cursor moves as "async line:byteCol" or "now line:byteCol". */
    private static final class RecordingCursor implements CursorPort {
        final List<String> moves = new ArrayList<>();
        /**
         * Each selection to follow: its last character, the place after it, "up" with the caret at the
         * start; "none" without one.
         */
        final List<String> selectedTo = new ArrayList<>();
        /** Runs inside each {@link #setCursor}: what Neovim reports for it, or a failure. */
        Runnable duringSetCursor = () -> { };
        /** What a plug-in did as it ended an insert: where its cursor is, or {@code null} if it moved none. */
        CursorPos movedTo;
        /** Whether that cursor is on the caret's line only by its number ({@link CursorPort#keepNeovimCursor}). */
        boolean refusesToKeep;
        Consumer<CursorPos> report;

        @Override
        public void setCursorAsync(int line1Based, int col0Based) {
            moves.add("async " + line1Based + ":" + col0Based);
        }

        @Override
        public void setCursor(int line1Based, int col0Based) {
            moves.add("now " + line1Based + ":" + col0Based);
            duringSetCursor.run();
        }

        @Override
        public void followSelection(EclipseSelection selection) throws Exception {
            CursorPort.super.followSelection(selection);
            selectedTo.add(selection.last() == null ? "none"
                    : at(selection.last()) + " " + at(selection.after()) + (selection.caretAtStart() ? " up" : ""));
        }

        @Override
        public boolean hasNeovimMovedCursor(long endedInsert) {
            moves.add("moved in " + endedInsert + "?");
            return movedTo != null;
        }

        @Override
        public boolean keepNeovimCursor(int caretLine1Based) {
            moves.add("keep, caret on " + caretLine1Based);
            if (!refusesToKeep) {
                report.accept(movedTo);
            }
            return !refusesToKeep;
        }

        private static String at(CursorPos pos) {
            return pos.line1Based() + ":" + pos.col0Based();
        }
    }

    private final IDocument document = new Document("alpha\nbeta\naé b\n");
    private final FakeCaret caret = new FakeCaret(document);
    private final RecordingCursor neovim = new RecordingCursor();
    private boolean neovimModeOn = true;
    private boolean applyingRemote;
    private final CaretSync sync = new CaretSync(caret, neovim, UiExecutor.IMMEDIATE, () -> document,
            () -> neovimModeOn, () -> applyingRemote);

    @AfterEach
    void dispose() {
        sync.dispose();
    }

    @Test
    void neovimsCursorMovesTheCaretWithoutAnEcho() {
        sync.showNeovimCursor(new CursorPos(2, 1));
        caret.assertCaretPosition(2, 1);
        assertEquals(List.of(), neovim.moves);
    }

    @Test
    void neovimsByteColumnBecomesACharColumn() {
        sync.showNeovimCursor(new CursorPos(3, 3)); // "aé b": byte 3 is the space after the 2-byte é
        caret.assertCaretPosition(3, 2);
    }

    @Test
    void neovimsCursorClearsEclipsesSelection() {
        caret.userSelects(0, 5);
        neovim.moves.clear();
        sync.showNeovimCursor(new CursorPos(1, 0));
        caret.assertSelectionRange(0, 0);
    }

    @Test
    void aCursorInCodeThatStaysFoldedLeavesTheCaret() {
        caret.userMovesTo(1, 2);
        caret.hidden = true;
        sync.showNeovimCursor(new CursorPos(2, 0));
        caret.assertCaretPosition(1, 2);
    }

    @Test
    void whileEclipseTypesNeovimsCursorReportsAreDropped() {
        boolean[] typing = { true };
        sync.dropNeovimCursorWhile(() -> typing[0]);
        caret.userMovesTo(3, 2); // Eclipse typed: the caret is past the end of Neovim's old line
        sync.onNeovimCursor(new CursorPos(3, 1)); // Neovim clamped it and reported it back
        caret.assertCaretPosition(3, 2);

        typing[0] = false; // Esc: Neovim's lines are right again
        sync.onNeovimCursor(new CursorPos(1, 0));
        caret.assertCaretPosition(1, 0);
    }

    /**
     * Eclipse adds a line above the caret: the widget moves the caret along in the middle of the change,
     * before Neovim has the line. Nothing of that is sent. The move Eclipse makes after the change is.
     */
    @Test
    void theCaretsMoveDuringAnEclipseEditIsLeftToThePush() {
        boolean[] editing = { true };
        sync.leaveCursorToPushDuring(() -> editing[0]);
        caret.userMovesTo(3, 0);
        assertEquals(List.of(), neovim.moves);

        editing[0] = false;
        caret.userMovesTo(2, 0);
        assertEquals(List.of("async 2:0"), neovim.moves);
    }

    /** While an attach push places Neovim's cursor at the caret (DocumentPush.Caret). */
    @Test
    void whileThePushPlacesTheCursorNeovimsReportsAreIgnored() {
        caret.userMovesTo(3, 2);
        sync.ignoreNeovimCursor();
        sync.onNeovimCursor(new CursorPos(1, 0)); // a new buffer's cursor, before it is placed
        caret.assertCaretPosition(3, 2);

        sync.followNeovimCursor();
        sync.onNeovimCursor(new CursorPos(2, 1));
        caret.assertCaretPosition(2, 1);
    }

    @Test
    void theCaretRestoreAfterARemoteChangeStillApplies() {
        sync.dropNeovimCursorWhile(() -> true);
        sync.showNeovimCursor(new CursorPos(2, 1)); // the synchronizer's restore, not a report
        caret.assertCaretPosition(2, 1);
    }

    // ---- the caret through a change of Neovim's (beforeNeovimChange) ----

    private boolean eclipseAhead;

    /** A change of Neovim's goes into the document; the widget then has its caret at {@code widgetCaret}. */
    private void neovimChanges(int offset, int length, String text, int widgetCaret) {
        Runnable afterwards = sync.beforeNeovimChange(new Edit(offset, length, text), eclipseAhead, () -> new CursorPos(2, 1));
        try {
            document.replace(offset, length, text);
        } catch (BadLocationException e) {
            throw new AssertionError(e);
        }
        caret.place(widgetCaret, widgetCaret, 0);
        afterwards.run();
    }

    @Test
    void afterAChangeOfNeovimsTheCaretGoesToNeovimsCursor() {
        neovimChanges(0, 5, "ALPHA", 5);
        caret.assertCaretPosition(2, 1);
    }

    /** Neovim lacks a line Eclipse added above its cursor: the caret goes one line further down. */
    @Test
    void neovimsCursorLineIsFoundInTheDocument() {
        sync.findNeovimLinesWith(line -> line == 0 ? OptionalInt.empty() : OptionalInt.of(line + 1));
        sync.onNeovimCursor(new CursorPos(2, 1));
        caret.assertCaretPosition(3, 1);
        sync.onNeovimCursor(new CursorPos(1, 0)); // a line Eclipse edited
        caret.assertCaretPosition(3, 1);
    }

    /** A linked rename copied Neovim's change to the cursor's line: the column is found past the copy. */
    @Test
    void neovimsCursorColumnIsFoundPastALinkedRenamesCopies() {
        sync.findNeovimColumnsWith((line, column) -> line == 1 ? OptionalInt.of(column - 1) : OptionalInt.empty());
        sync.onNeovimCursor(new CursorPos(2, 3));
        caret.assertCaretPosition(2, 2);
        sync.onNeovimCursor(new CursorPos(1, 3)); // a line without a copy
        caret.assertCaretPosition(1, 3);
    }

    /**
     * Eclipse's own edit waits for its push: Neovim's cursor line is another line of the document,
     * and the push places the cursor at the caret.
     */
    @Test
    void whileEclipsesEditWaitsForItsPushTheCaretStaysOnItsText() {
        caret.userMovesTo(3, 0);
        eclipseAhead = true;
        neovimChanges(0, 0, "header\n", 11);
        caret.assertCaretPosition(4, 0);
    }

    /**
     * A plug-in's answer to Eclipse's undo reaches the document while the undo is pushed: the caret
     * stays where the undo put it, and says where Neovim's cursor belongs.
     */
    @Test
    void aChangeDuringAPushLeavesTheCaretWhereEclipsesChangePutIt() {
        caret.userMovesTo(1, 0);
        neovim.moves.clear();
        sync.pushThenPlaceCursor(() -> neovimChanges(6, 4, "BETA", 0));
        assertEquals(List.of("now 1:0"), neovim.moves);
        caret.assertCaretPosition(1, 0);
    }

    /**
     * A formatter changes lines 1 and 3, in one edit that reaches over the caret's line 2. The widget
     * puts the caret at the end of the new text; it goes back to its line and column.
     */
    @Test
    void aChangeAroundTheCaretDuringAPushKeepsItsLineAndColumn() {
        caret.userMovesTo(2, 2);
        neovim.moves.clear();
        sync.pushThenPlaceCursor(() -> neovimChanges(0, 12, "ALPHAS\nbeta\nA", 13));
        assertEquals(List.of("now 2:2"), neovim.moves, "and no echo of the caret's way back");
        caret.assertCaretPosition(2, 2);
    }

    /**
     * A plug-in ended an insert: if it moved the cursor too, the caret goes there once Neovim has the typed
     * text; else Neovim's cursor goes to the caret. Asked before the push, which moves the cursor's line.
     */
    @Test
    void afterTheTypedTextACursorThePluginMovedStays() {
        neovim.report = sync::onNeovimCursor;
        caret.userMovesTo(1, 2);
        for (boolean moved : new boolean[] { true, false }) {
            for (boolean refused : new boolean[] { false, true }) {
                caret.userMovesTo(1, 2);
                neovim.moves.clear();
                neovim.movedTo = moved ? new CursorPos(3, 0) : null;
                neovim.refusesToKeep = refused;
                sync.holdNeovimCursor();
                sync.pushTypedText(() -> neovim.moves.add("push"), 7);
                sync.releaseNeovimCursor(false);
                boolean kept = moved && !refused;
                caret.assertCaretPosition(kept ? 3 : 1, kept ? 0 : 2);
                List<String> expected = new ArrayList<>(List.of("moved in 7?", "push"));
                if (moved) {
                    expected.add("keep, caret on 1");
                }
                if (!kept) {
                    expected.add("now 1:2");
                }
                assertEquals(expected, neovim.moves);
            }
        }
    }

    /**
     * Neovim ended an insert by itself: until the typed text is pushed the caret follows no report, since
     * Neovim's line 3 may be another line here. If no push was needed, it goes to the last one reported.
     */
    @Test
    void theCaretFollowsNoReportUntilTheTypedTextIsPushed() {
        caret.userMovesTo(2, 0);
        sync.holdNeovimCursor();
        sync.onNeovimCursor(new CursorPos(3, 0));
        caret.assertCaretPosition(2, 0);
        sync.pushThenPlaceCursor(() -> { });
        sync.releaseNeovimCursor(false);
        caret.assertCaretPosition(2, 0);

        sync.holdNeovimCursor();
        sync.onNeovimCursor(new CursorPos(1, 1));
        sync.releaseNeovimCursor(true); // a selection was drawn since
        caret.assertCaretPosition(2, 0);

        sync.holdNeovimCursor();
        sync.onNeovimCursor(new CursorPos(1, 1));
        sync.releaseNeovimCursor(false);
        caret.assertCaretPosition(1, 1);
        sync.onNeovimCursor(new CursorPos(3, 0));
        caret.assertCaretPosition(3, 0);
    }

    /** Eclipse's undo selects the line it brings back; a formatter changes a word in it. */
    @Test
    void aChangeInsideTheSelectionDuringAPushKeepsTheSelectionsLine() {
        caret.place(11, 6, 5); // "beta\n", the caret after it
        sync.pushThenPlaceCursor(() -> neovimChanges(8, 1, "TT", 10));
        assertEquals(List.of("now 2:0"), neovim.moves);
    }

    /**
     * After a change of Eclipse's (Move Lines) both ends of its selection go to Neovim, whose visual
     * selection still names the old lines: the last character, not the offset after it.
     */
    @Test
    void afterAPushNeovimFollowsBothEndsOfTheSelection() {
        caret.place(14, 6, 8); // "beta\naé " from the start of line 2
        sync.pushThenPlaceCursor(() -> { });
        assertEquals(List.of("3:3 3:4"), neovim.selectedTo, "the space, after the 2-byte é");
        caret.place(11, 6, 5); // "beta\n": the line break is line 2's
        sync.pushThenPlaceCursor(() -> { });
        assertEquals("2:4 3:0", neovim.selectedTo.get(1));
        caret.userMovesTo(1, 0);
        sync.pushThenPlaceCursor(() -> { });
        assertEquals("none", neovim.selectedTo.get(2), "visual mode ends");
    }

    /** The end of a selection is its last character's own column, also of one with two chars; the caret's end is told. */
    @Test
    void aSelectionThatEndsWithAnEmojiOrGoesUpIsFollowedAsItIs() {
        document.set("a\uD83D\uDE00b\n");
        caret.place(3, 1, 2);
        sync.pushThenPlaceCursor(() -> { });
        caret.place(1, 1, 2);
        sync.pushThenPlaceCursor(() -> { });
        assertEquals(List.of("1:1 1:5", "1:1 1:5 up"), neovim.selectedTo);
    }

    /** A line inserted right at the caret pushes the caret's line down, as Neovim's cursor. */
    @Test
    void aLineInsertedAtTheCaretDuringAPushMovesItAlong() {
        caret.userMovesTo(2, 0);
        neovim.moves.clear();
        sync.pushThenPlaceCursor(() -> neovimChanges(6, 0, "header\n", 6));
        assertEquals(List.of("now 3:0"), neovim.moves);
    }

    /**
     * The caret's line is one a plug-in deletes: the caret goes on the last line there is, here the
     * empty one after the final newline (Neovim's cursor then goes on its last line,
     * {@code NeovimSession.setCursor}).
     */
    @Test
    void aCaretInDeletedLinesDuringAPushStaysInTheDocument() {
        caret.userMovesTo(3, 3);
        sync.pushThenPlaceCursor(() -> neovimChanges(6, 10, "", 6));
        caret.assertCaretPosition(2, 0);
    }

    /**
     * A plug-in puts a header above the caret after the caret was read, before Neovim's cursor is
     * placed there: placed once, Neovim's cursor would be on the header.
     */
    @Test
    void aChangeBeforeTheCursorIsPlacedHasItPlacedAgain() {
        caret.userMovesTo(2, 0);
        neovim.moves.clear();
        neovim.duringSetCursor = () -> {
            neovim.duringSetCursor = () -> { };
            neovimChanges(0, 0, "header\n", 13);
        };
        sync.pushThenPlaceCursor(() -> { });
        assertEquals(List.of("now 2:0", "now 3:0"), neovim.moves);
    }

    /** A plug-in that answers every placing with another change does not keep the keys waiting. */
    @Test
    void theCursorIsNotPlacedForEver() {
        caret.userMovesTo(1, 0);
        neovim.moves.clear();
        neovim.duringSetCursor = () -> neovimChanges(0, 0, "header\n", 0);
        sync.pushThenPlaceCursor(() -> { });
        assertEquals(DocumentPush.CURSOR_PLACINGS, neovim.moves.size());
    }

    /** An attach read the caret before; if a plug-in changed the text since, it is read again. */
    @Test
    void anAttachReadsTheCaretAgainOnlyAfterAChangeOfNeovims() {
        caret.userMovesTo(2, 1);
        sync.ignoreNeovimCursor();
        assertNull(sync.afterNeovimChange());
        neovimChanges(0, 0, "header\n", 14);
        assertEquals(new CursorPos(3, 1), sync.afterNeovimChange());
        assertNull(sync.afterNeovimChange(), "told once");
        sync.followNeovimCursor();
        sync.ignoreNeovimCursor();
        assertNull(sync.afterNeovimChange(), "the next attach starts over");
    }

    @Test
    void theUsersCaretMoveReachesNeovimInBytes() {
        caret.userMovesTo(3, 2);
        assertEquals(List.of("async 3:3"), neovim.moves);
    }

    @Test
    void aSelectionSendsNeovimToItsStart() {
        caret.userSelects(6, 4); // "beta", caret after it
        caret.assertSelectionRange(6, 4);
        assertEquals(List.of("async 2:0"), neovim.moves);
    }

    @Test
    void aSelectionSendsItsStartWhereverTheCaretIs() {
        VimText marked = VimText.parse("alpha\n«be|ta»\n"); // caret inside the selection
        IDocument doc = marked.document();
        FakeCaret placed = marked.fakeCaret(doc);
        RecordingCursor cursor = new RecordingCursor();
        CaretSync other = new CaretSync(placed, cursor, UiExecutor.IMMEDIATE, () -> doc, () -> true, () -> false);
        try {
            other.pushThenPlaceCursor(() -> { });
            assertEquals(List.of("now 2:0"), cursor.moves);
        } finally {
            other.dispose();
        }
    }

    @Test
    void nothingIsSentWhileNeovimModeIsOff() {
        neovimModeOn = false;
        caret.userMovesTo(2, 0);
        assertEquals(List.of(), neovim.moves);
    }

    @Test
    void nothingIsSentWhileAChangeFromNeovimIsApplied() {
        applyingRemote = true;
        caret.userMovesTo(2, 0); // e.g. a document rewrite moved the caret
        assertEquals(List.of(), neovim.moves);
    }

    // ---- a push of Eclipse's own change (pushThenPlaceCursor) ----

    @Test
    void afterAPushNeovimsCursorIsPlacedAtTheCaret() {
        caret.userMovesTo(2, 3);
        neovim.moves.clear();
        sync.pushThenPlaceCursor(() -> neovim.moves.add("push"));
        assertEquals(List.of("push", "now 2:3"), neovim.moves); // the blocking call, after the push
    }

    /**
     * Eclipse's undo brings back line 1 above Neovim's cursor, which the push moves down to line 2.
     * Neovim's report of that comes before the caret is read. Followed, it sent the cursor to line 2
     * for good, and the next {@code dd} deleted the wrong line.
     */
    @Test
    void theReportOfACursorThePushMovedDoesNotMoveTheCaretFirst() {
        caret.userMovesTo(1, 0);
        neovim.moves.clear();
        sync.pushThenPlaceCursor(() -> sync.onNeovimCursor(new CursorPos(2, 0)));
        assertEquals(List.of("now 1:0"), neovim.moves);
        caret.assertCaretPosition(1, 0);
    }

    /** The caret is after "alpha"; in normal mode Neovim's cursor goes on its last letter. */
    @Test
    void whereNeovimPutsThePlacedCursorOnItsLineIsFollowed() {
        caret.userMovesTo(1, 5);
        neovim.duringSetCursor = () -> sync.onNeovimCursor(new CursorPos(1, 4));
        sync.pushThenPlaceCursor(() -> sync.onNeovimCursor(new CursorPos(2, 4)));
        caret.assertCaretPosition(1, 4);
    }

    /**
     * The push shortens the line, so Neovim's cursor is on its last letter already when it is placed
     * after it: it stays there, and Neovim reports nothing more.
     */
    @Test
    void aReportOfThePlacedLineFromThePushItselfIsFollowedToo() {
        caret.userMovesTo(1, 5);
        sync.pushThenPlaceCursor(() -> sync.onNeovimCursor(new CursorPos(1, 4)));
        caret.assertCaretPosition(1, 4);
    }

    @Test
    void whenTheCursorCannotBePlacedTheCaretGoesWhereNeovimsCursorIs() {
        caret.userMovesTo(1, 0);
        neovim.duringSetCursor = () -> {
            throw new IllegalStateException("Neovim did not answer");
        };
        sync.pushThenPlaceCursor(() -> sync.onNeovimCursor(new CursorPos(2, 0)));
        caret.assertCaretPosition(2, 0);
    }

    @Test
    void afterAPushThatFailsNeovimsReportsAreFollowedAgain() {
        assertThrows(IllegalStateException.class, () -> sync.pushThenPlaceCursor(() -> {
            throw new IllegalStateException("the push failed");
        }));
        sync.onNeovimCursor(new CursorPos(2, 1));
        caret.assertCaretPosition(2, 1);
    }

    /** The editor attaches again (on the UI thread) while one of its pushes runs: the attach's wait goes on. */
    @Test
    void theEndOfAPushDoesNotEndAnAttachPushsWait() {
        caret.userMovesTo(3, 2);
        sync.pushThenPlaceCursor(sync::ignoreNeovimCursor);
        sync.onNeovimCursor(new CursorPos(1, 0));
        caret.assertCaretPosition(3, 2);
    }

    @Test
    void disposeStopsListening() {
        assertEquals(1, caret.listenerCount());
        sync.dispose();
        assertEquals(0, caret.listenerCount());
        sync.showNeovimCursor(new CursorPos(2, 0));
        caret.assertCaretPosition(1, 0);
    }
}
