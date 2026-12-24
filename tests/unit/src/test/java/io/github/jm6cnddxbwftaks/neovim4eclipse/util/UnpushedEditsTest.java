// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;

import org.junit.jupiter.api.Test;

/** Where a change of Neovim's belongs in a document Eclipse has edited ({@link UnpushedEdits}). */
class UnpushedEditsTest {

    private static final OptionalInt NOWHERE = OptionalInt.empty();

    private final UnpushedEdits edits = new UnpushedEdits();

    @Test
    void withoutAnEditTheNumbersAreTheSame() {
        assertTrue(edits.isEmpty());
        assertEquals(OptionalInt.of(0), edits.shift(3, 5, 10));
    }

    /** Two lines put above line 4 of 10. */
    @Test
    void belowNewLinesTheNumbersAreHigher() {
        edits.edited(4, 4, 10, 12);
        assertEquals(OptionalInt.of(0), edits.shift(3, 4, 12), "the line above them");
        assertEquals(OptionalInt.of(2), edits.shift(4, 5, 12), "the line below them");
        assertEquals(NOWHERE, edits.shift(3, 5, 12), "both");
    }

    @Test
    void aLineEclipseEditedHasNoPlace() {
        edits.edited(4, 5, 10, 10);
        assertEquals(NOWHERE, edits.shift(4, 5, 10));
        assertEquals(OptionalInt.of(0), edits.shift(5, 6, 10));
    }

    /** Eclipse deleted lines 4 to 6; Neovim puts one right below them, at the document's line 4. */
    @Test
    void aLinePutBelowDeletedLinesMovesOnlyWhatIsBelow() {
        edits.edited(4, 7, 10, 7);
        assertEquals(OptionalInt.of(-3), edits.shift(7, 7, 7));
        edits.neovimEdited(7, 7, 8);
        assertEquals(NOWHERE, edits.shift(4, 5, 8), "a deleted line");
        assertEquals(OptionalInt.of(-3), edits.shift(8, 9, 8));
    }

    /** Eclipse put a line on top of 10; a macro then deleted one of Neovim's, no one knows which. */
    @Test
    void aSkippedTextOfAnotherLengthLeavesNoLineAPlace() {
        edits.edited(0, 0, 10, 11);
        edits.skippedText(10, 11);
        assertEquals(OptionalInt.of(1), edits.shift(3, 4, 11), "as long as expected: nothing new");
        edits.skippedText(9, 11);
        assertEquals(NOWHERE, edits.shift(3, 4, 11));
        assertEquals(NOWHERE, edits.shift(8, 9, 11), "the last line");
    }

    /** The same with no edit of Eclipse's: the text was skipped since a push had failed. */
    @Test
    void aSkippedTextOfAnotherLengthCountsWithoutAnEditToo() {
        edits.skippedText(10, 10);
        assertTrue(edits.isEmpty());
        edits.skippedText(9, 10);
        assertEquals(NOWHERE, edits.shift(3, 4, 10));
    }

    /** A line put above line 2, whose push fails: Neovim may have it or not, so what is below has no place. */
    @Test
    void afterAFailedPushOfNewLinesOnlyWhatIsAboveThemHasAPlace() {
        edits.edited(2, 2, 10, 11);
        UnpushedEdits.Taken taken = edits.take();
        edits.edited(5, 6, 11, 11);
        edits.putBack(taken);
        assertEquals(OptionalInt.of(0), edits.shift(1, 2, 11));
        assertEquals(NOWHERE, edits.shift(8, 9, 11));
        edits.putBack(edits.take()); // the next push fails too, with nothing new
        assertEquals(NOWHERE, edits.shift(8, 9, 11));
        edits.take();
        assertEquals(OptionalInt.of(0), edits.shift(8, 9, 11), "pushed");
    }

    /** An edit inside a line, whose push fails: the others have the same numbers on both sides. */
    @Test
    void afterAFailedPushWithoutNewLinesTheOthersKeepTheirPlace() {
        edits.edited(2, 3, 10, 10);
        edits.putBack(edits.take());
        assertEquals(NOWHERE, edits.shift(2, 3, 10));
        assertEquals(OptionalInt.of(0), edits.shift(8, 9, 10));

        UnpushedEdits none = new UnpushedEdits();
        none.putBack(none.take());
        assertTrue(none.isEmpty(), "a failed push that had nothing to send");
    }

    @Test
    void afterAPushTheNumbersAreTheSameAgain() {
        edits.edited(0, 0, 10, 11);
        edits.take();
        assertEquals(OptionalInt.of(0), edits.shift(0, 10, 11));
    }

    /**
     * Random edits on both sides, against the lines themselves: every line has a name of its own, so
     * a change applied at a wrong place would replace other names than Neovim's. A change is applied
     * exactly where the document has the same lines.
     */
    @Test
    void aChangeIsAppliedOnlyWhereTheDocumentHasNeovimsLines() {
        int applied = 0;
        for (int seed = 0; seed < 2_000; seed++) {
            Random random = new Random(seed);
            UnpushedEdits tracked = new UnpushedEdits();
            List<String> neovim = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                neovim.add("line" + i);
            }
            List<String> document = new ArrayList<>(neovim);
            for (int step = 0; step < 6; step++) {
                List<String> lines = names(random, "s" + seed + "." + step);
                if (random.nextBoolean()) {
                    int first = random.nextInt(document.size() + 1);
                    int last = Math.min(document.size(), first + random.nextInt(3));
                    int before = document.size();
                    replace(document, first, last, lines);
                    tracked.edited(first, last, before, document.size());
                    continue;
                }
                int first = random.nextInt(neovim.size() + 1);
                int last = Math.min(neovim.size(), first + random.nextInt(3));
                List<String> replaced = List.copyOf(neovim.subList(first, last));
                OptionalInt shift = tracked.shift(first, last, document.size());
                replace(neovim, first, last, lines);
                if (shift.isEmpty()) {
                    tracked.dropped(first, last, lines.size(), document.size());
                    continue;
                }
                int at = first + shift.getAsInt();
                int end = last + shift.getAsInt();
                assertEquals(replaced, document.subList(at, end), "seed " + seed + ", step " + step);
                int before = document.size();
                replace(document, at, end, lines);
                tracked.neovimEdited(last, before, document.size());
                applied++;
            }
        }
        assertTrue(applied > 1_000, "applied " + applied);
    }

    private static List<String> names(Random random, String prefix) {
        List<String> names = new ArrayList<>();
        for (int i = random.nextInt(3); i > 0; i--) {
            names.add(prefix + "." + i);
        }
        return names;
    }

    private static void replace(List<String> lines, int first, int last, List<String> with) {
        lines.subList(first, last).clear();
        lines.addAll(first, with);
    }
}
