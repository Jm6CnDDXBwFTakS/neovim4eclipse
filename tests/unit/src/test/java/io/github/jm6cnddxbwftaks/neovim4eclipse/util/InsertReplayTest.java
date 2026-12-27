// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay.Plan;

import org.junit.jupiter.api.Test;

class InsertReplayTest {

    @Test
    void theKeysOfAPlanAreItsTextInOnePiece() {
        assertEquals("ab" + InsertReplay.ENTER + "c",
                new InsertReplay.Plan(List.of("ab", InsertReplay.ENTER, "c"), 1, 0).keys());
        assertEquals("", new InsertReplay.Plan(List.of("ab)"), 1, 0, ")").keys(), "the cursor is inside the text");
    }

    /** A re-typed line break: Enter, then 0 Ctrl-D, which deletes Neovim's own indent of the line. */
    private static final String ENTER = InsertReplay.ENTER;

    // ---- tracksChange: which document changes are typing to re-type at Esc ----

    @Test
    void plainInsertModeTypingIsTracked() {
        assertTrue(InsertReplay.tracksChange(true, false, "i", false));
        assertTrue(InsertReplay.tracksChange(true, false, "ic", false)); // completion menu open
    }

    @Test
    void eclipseModeOrAClosedEditorIsNotTracked() {
        assertFalse(InsertReplay.tracksChange(false, false, "i", false));
    }

    @Test
    void neovimsOwnChangeBeingAppliedIsNotTracked() {
        assertFalse(InsertReplay.tracksChange(true, true, "i", false));
    }

    @Test
    void replaceModeIsNotTrackedBecauseEclipseInsertsWhereVimOverwrites() {
        assertFalse(InsertReplay.tracksChange(true, false, "R", false));
    }

    @Test
    void otherModesAndAnUnknownModeAreNotTracked() {
        for (String mode : new String[] {"n", "v", "V", "\u0016", "c", "no"}) {
            assertFalse(InsertReplay.tracksChange(true, false, mode, false), mode);
        }
        assertFalse(InsertReplay.tracksChange(true, false, null, false));
    }

    @Test
    void aNeovimDrivenInsertIsNotTrackedBecauseNeovimAlreadyHasTheKeys() {
        assertFalse(InsertReplay.tracksChange(true, false, "i", true));
    }

    // ---- insertedText ----

    @Test
    void plainInsertionAtTheBase() {
        assertEquals(" add", InsertReplay.insertedText("one\ntwo\n", "one add\ntwo\n", 3));
    }

    @Test
    void insertionAtStartAndEnd() {
        assertEquals("x", InsertReplay.insertedText("abc", "xabc", 0));
        assertEquals("x", InsertReplay.insertedText("abc", "abcx", 3));
    }

    @Test
    void insertedTextEqualToTheFollowingTextIsStillFoundAtTheBase() {
        // Inserting "ab" before an existing "ab": a prefix/suffix diff alone would be ambiguous.
        assertEquals("ab", InsertReplay.insertedText("abc", "ababc", 0));
    }

    @Test
    void multiLineInsertion() {
        assertEquals("1\n2\n3", InsertReplay.insertedText("ab", "a1\n2\n3b", 1));
    }

    @Test
    void notAPlainInsertion() {
        assertNull(InsertReplay.insertedText("abc", "abc", 1), "nothing typed");
        assertNull(InsertReplay.insertedText("abc", "ac", 1), "text was deleted");
        assertNull(InsertReplay.insertedText("abc", "xabcx", 0), "edits in two places");
        assertNull(InsertReplay.insertedText("abc", "axbc", 0), "inserted elsewhere than the base");
        assertNull(InsertReplay.insertedText("abc", "abcd", 9), "base out of range");
        assertNull(InsertReplay.insertedText(null, "a", 0));
    }

    // ---- toTextChunks: raw text for nvim_feedkeys ----

    @Test
    void plainTextPassesThrough() {
        assertEquals(List.of("hello world"), InsertReplay.toTextChunks("hello world"));
    }

    /** nvim_feedkeys takes raw text: no key notation, so text that looks like a key stays text. */
    @Test
    void specialCharactersStayAsTheyAre() {
        assertEquals(List.of("a<b" + ENTER + "c\td"), InsertReplay.toTextChunks("a<b\nc\td"));
        assertEquals(List.of("<Esc>"), InsertReplay.toTextChunks("<Esc>"));
    }

    @Test
    void allLineBreakStylesBecomeOneEnter() {
        assertEquals(List.of("a" + ENTER + "b" + ENTER + "c" + ENTER + "d"), InsertReplay.toTextChunks("a\r\nb\nc\rd"));
    }

    /** Enter and its 0 Ctrl-D stay in one chunk, so no chunk starts with a lone 0 or Ctrl-D. */
    @Test
    void aLineBreakIsNeverSplitBetweenChunks() {
        String text = "x".repeat(InsertReplay.CHUNK_CHARS - 1) + "\n" + "y";
        List<String> chunks = InsertReplay.toTextChunks(text);
        assertEquals(List.of("x".repeat(InsertReplay.CHUNK_CHARS - 1) + ENTER, "y"), chunks);
    }

    /** Typed, they would be insert-mode commands: \u0017 is Ctrl-W. */
    @Test
    void otherControlCharactersAreDropped() {
        assertEquals(List.of("ab"), InsertReplay.toTextChunks("a\u0001\u0017b\u007F"));
        assertEquals(List.of(), InsertReplay.toTextChunks("\u0001"));
    }

    @Test
    void unicodeIsKept() {
        assertEquals(List.of("é日\uD83D\uDE00"), InsertReplay.toTextChunks("é日\uD83D\uDE00"));
    }

    @Test
    void longTextIsSplitIntoSmallChunksWithoutLosingAnything() {
        String text = "x".repeat(InsertReplay.CHUNK_CHARS * 2 + 5);
        List<String> chunks = InsertReplay.toTextChunks(text);
        assertEquals(3, chunks.size());
        assertEquals(text, String.join("", chunks));
        assertEquals(InsertReplay.CHUNK_CHARS, chunks.get(0).length());
    }

    // ---- lineAndByteCol ----

    @Test
    void positionsOnTheFirstAndLaterLines() {
        assertEquals(List.of(1, 3), asList(InsertReplay.lineAndByteCol("one\ntwo", 3)));
        assertEquals(List.of(2, 0), asList(InsertReplay.lineAndByteCol("one\ntwo", 4)));
        assertEquals(List.of(2, 2), asList(InsertReplay.lineAndByteCol("one\ntwo", 6)));
    }

    @Test
    void crLfCountsAsOneLineBreak() {
        assertEquals(List.of(2, 1), asList(InsertReplay.lineAndByteCol("one\r\ntwo", 6)));
        assertEquals(List.of(2, 0), asList(InsertReplay.lineAndByteCol("one\r\ntwo", 5)));
    }

    @Test
    void columnsAreUtf8Bytes() {
        // "é" is 2 bytes, "日" is 3 bytes.
        assertEquals(List.of(1, 2), asList(InsertReplay.lineAndByteCol("é日x", 1)));
        assertEquals(List.of(1, 5), asList(InsertReplay.lineAndByteCol("é日x", 2)));
    }

    // ---- what a sync point re-types ----

    @Test
    void theTypedTextAndItsBase() {
        // "A add<Esc>" typed on line 1 of "one\ntwo\n"
        Plan plan = InsertReplay.syncPoint("one\ntwo\n", "one add\ntwo\n", 3, 7).typed();
        assertEquals(new Plan(List.of(" add"), 1, 3), plan);
    }

    @Test
    void aMultiLineInsertionIsTypedWithEnter() {
        Plan plan = InsertReplay.syncPoint("ab", "a1\n2b", 1, 4).typed();
        assertEquals(new Plan(List.of("1" + ENTER + "2"), 1, 1), plan);
    }

    @Test
    void nothingToReTypeWhenNothingWasTypedOrItIsNotOnePlainInsertion() {
        assertNull(InsertReplay.syncPoint("abc", "abc", 1, 1).typed());
        assertNull(InsertReplay.syncPoint("abc", "ac", 1, 1).typed());
        assertNull(InsertReplay.syncPoint("abc", "a" + "x".repeat(InsertReplay.MAX_REPLAY_CHARS + 1) + "bc", 1, 5).typed());
        assertNull(InsertReplay.syncPoint("abc", "a\u0001bc", 1, 2).typed(), "only an unprintable character was inserted");
    }

    // ---- backOver: the typed text after the caret (to match mini.pairs) ----

    /** {@code hi(} typed, Eclipse added the {@code )}: Neovim moves back over it inside the insert. */
    @Test
    void theClosingBracketAfterTheCaretIsMovedBackOver() {
        InsertReplay.SyncPoint sync = InsertReplay.syncPoint("", "hi()", 0, 3);
        assertEquals(new Plan(List.of("hi()"), 1, 0, ")"), sync.typed());
        assertEquals(List.of(1, 3), List.of(sync.caretLine1Based(), sync.caretCol0Based()));
    }

    @Test
    void backOverIsTheTypedTextFromTheCaretToItsEnd() {
        assertEquals("\")]", InsertReplay.backOver("x f(\"\")]", 2, 8, 5));
        assertEquals("", InsertReplay.backOver("x abc y", 2, 5, 5), "caret at the typed text's end");
        assertEquals("", InsertReplay.backOver("x abc y", 2, 5, 6), "caret after the typed text");
        assertEquals("", InsertReplay.backOver("x abc y", 2, 5, 1), "caret before the typed text");
    }

    /** Java's <code>{</code> Enter: the <code>}</code> is on the line after the caret, so no move. */
    @Test
    void noMoveBackOverALineBreak() {
        assertEquals("", InsertReplay.backOver("{\n\t\n}", 0, 5, 3));
        assertEquals("", InsertReplay.backOver("{\r\n\t\r\n}", 0, 7, 4));
        assertEquals("b", InsertReplay.backOver("a\nb", 0, 3, 2), "a line break before the caret is no matter");
    }

    // ---- sync points (a Ctrl key Neovim handles while Eclipse types) ----

    /** "foo bar" typed after "x ", then Ctrl-W: re-type it, and Neovim's cursor goes to the caret itself. */
    @Test
    void aSyncPointReTypesTheTextAndPutsTheCursorAtTheCaret() {
        String before = "x \nend";
        String after = "x foo bar\nend";
        InsertReplay.SyncPoint sync = InsertReplay.syncPoint(before, after, 2, 9);
        assertEquals(List.of("foo bar"), sync.typed().textChunks());
        assertEquals(List.of(1, 2), List.of(sync.typed().baseLine1Based(), sync.typed().baseCol0Based()));
        assertEquals(List.of(1, 9), List.of(sync.caretLine1Based(), sync.caretCol0Based()));
        assertEquals("", sync.typed().backOver());
    }

    @Test
    void aSyncPointWithNothingTypedOnlyPlacesTheCursor() {
        InsertReplay.SyncPoint sync = InsertReplay.syncPoint(null, "ab\ncd", -1, 4);
        assertNull(sync.typed());
        assertEquals(List.of(2, 1), List.of(sync.caretLine1Based(), sync.caretCol0Based()));
    }

    /** Typing that deleted text before the insertion point cannot be re-typed: the document push makes it right. */
    @Test
    void aSyncPointAfterADeletionHasNoTextToReType() {
        InsertReplay.SyncPoint sync = InsertReplay.syncPoint("abc", "aX", 1, 2);
        assertNull(sync.typed());
        assertEquals(List.of(1, 2), List.of(sync.caretLine1Based(), sync.caretCol0Based()));
    }

    /** The caret's column is in UTF-8 bytes, as Neovim counts: "é" is two. */
    @Test
    void aSyncPointCountsTheCaretInBytes() {
        InsertReplay.SyncPoint sync = InsertReplay.syncPoint("", "é", 0, 1);
        assertEquals(2, sync.caretCol0Based());
    }

    private static List<Integer> asList(int[] pair) {
        return List.of(pair[0], pair[1]);
    }

    /** Text typed where Neovim has no line becomes Enter and the text after the end of a line it has. */
    @Test
    void aPlanTypedOnANewLineStartsWithEnterAndKeepsItsMoveBack() {
        InsertReplay.Plan plan = new InsertReplay.Plan(List.of("ab"), 4, 0, "b").typedOnANewLineAfter(3, 5);
        assertEquals(new InsertReplay.Plan(List.of(ENTER, "ab"), 3, 5, "b"), plan);
    }

    /**
     * A line break at the end of such text takes the final newline's place: {@code z} and Enter make
     * one line {@code z}, Enter alone one empty line, not two.
     */
    @Test
    void aPlanTypedOnANewLineLeavesOutTheLineBreakItEndsWith() {
        assertEquals(List.of(ENTER, "z"),
                new InsertReplay.Plan(List.of("z" + ENTER), 4, 0).typedOnANewLineAfter(3, 5).textChunks());
        assertEquals(List.of(ENTER),
                new InsertReplay.Plan(List.of(ENTER), 4, 0).typedOnANewLineAfter(3, 5).textChunks());
        assertEquals(List.of(ENTER, "ab", "c"),
                new InsertReplay.Plan(List.of("ab", "c" + ENTER), 4, 0).typedOnANewLineAfter(3, 5).textChunks());
        assertEquals(List.of(ENTER, "a" + ENTER + "b"),
                new InsertReplay.Plan(List.of("a" + ENTER + "b"), 4, 0).typedOnANewLineAfter(3, 5).textChunks(),
                "a line break inside the text stays");
    }
}
