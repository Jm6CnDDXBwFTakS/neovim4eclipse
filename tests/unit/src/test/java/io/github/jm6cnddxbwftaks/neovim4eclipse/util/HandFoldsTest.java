// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds.Command;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds.Decision;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds.Fold;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds.Kind;

/**
 * {@link HandFolds}: what {@code zf}, {@code zd}, {@code zD} and {@code zE} do where Eclipse defines
 * the folds. Which keys send which command is {@code fold_keys_spec.lua}; the annotations,
 * {@code FoldMirrorTest}.
 */
class HandFoldsTest {

    private static final int LINES = 40;

    private static Fold eclipses(int first, int last) {
        return new Fold(first, last, false, false);
    }

    private static Fold hand(int first, int last) {
        return new Fold(first, last, true, true);
    }

    private static Decision decide(List<Fold> folds, Kind kind, int first, int last) {
        return HandFolds.decide(folds, new Command(3, kind, first, last), LINES);
    }

    private static Decision decide(List<Fold> folds, Kind kind, int line) {
        return decide(folds, kind, line, line);
    }

    // ---- zf ----

    @Test
    void zfMakesAFoldOnItsLines() {
        Decision decision = decide(List.of(eclipses(1, 20)), Kind.CREATE, 10, 12);

        assertTrue(decision.creates());
        assertEquals(10, decision.createFirst());
        assertEquals(12, decision.createLast());
        assertEquals(List.of(), decision.delete());
        assertNull(decision.message());
    }

    /** As in Vim: zf2j on line 6 with a fold on 3-7 makes 3-8 (probed), and the other way round. */
    @Test
    void aFoldItWouldCrossIsTakenInWhole() {
        Decision down = decide(List.of(eclipses(3, 7)), Kind.CREATE, 6, 8);
        assertEquals(List.of(3, 8), List.of(down.createFirst(), down.createLast()));

        Decision up = decide(List.of(eclipses(5, 9)), Kind.CREATE, 2, 6);
        assertEquals(List.of(2, 9), List.of(up.createFirst(), up.createLast()));
    }

    /** Growing over one fold can make it cross the next: grown until none crosses. */
    @Test
    void growingGoesOnUntilNothingCrosses() {
        Decision decision = decide(List.of(eclipses(5, 9), eclipses(8, 14)), Kind.CREATE, 2, 6);

        assertEquals(List.of(2, 14), List.of(decision.createFirst(), decision.createLast()));
    }

    @Test
    void foldsInsideOrAroundItAreLeftAsTheyAre() {
        Decision around = decide(List.of(eclipses(1, 30), eclipses(12, 14)), Kind.CREATE, 10, 20);

        assertEquals(List.of(10, 20), List.of(around.createFirst(), around.createLast()));
    }

    /** Eclipse cannot collapse a fold of one line: zf on one line makes none, and says so in a note. */
    @Test
    void aFoldOfOneLineIsNotMade() {
        Decision decision = decide(List.of(), Kind.CREATE, 7);

        assertFalse(decision.creates());
        assertEquals("zf: " + HandFolds.ONE_LINE, decision.message());
        assertFalse(decision.error());
    }

    /** The lines' texts are Neovim's when it read them; Eclipse's text there must still be that. */
    @Test
    void aCommandWhoseLinesNoLongerHoldNeovimsTextIsStale() {
        List<String> text = List.of("a", "b", "c", "d");
        IntFunction<String> line = n -> n >= 1 && n <= text.size() ? text.get(n - 1) : null;

        assertFalse(HandFolds.stale(new Command(1, Kind.CREATE, 2, 3, "b", "c"), line));
        assertTrue(HandFolds.stale(new Command(1, Kind.CREATE, 2, 3, "a", "b"), line), "a line inserted above");
        assertTrue(HandFolds.stale(new Command(1, Kind.DELETE, 4, 4, "d", "e"), line));
        assertTrue(HandFolds.stale(new Command(1, Kind.CREATE, 4, 5, "d", "e"), line), "past the end");
        assertFalse(HandFolds.stale(new Command(1, Kind.DELETE_ALL, 9, 9, "x", "y"), line), "zE names no lines");
        assertFalse(HandFolds.stale(new Command(1, Kind.CREATE, 2, 3), line), "not checked: a test's command");

        Decision stale = HandFolds.staleDecision(new Command(1, Kind.DELETE_SELECTED, 2, 3, "a", "b"));
        assertFalse(stale.creates());
        assertEquals(List.of(), stale.delete());
        assertEquals("zd: " + HandFolds.TEXT_CHANGED, stale.message());
        assertTrue(stale.error());
    }

    @Test
    void linesOutsideTheDocumentAreCutAndBackwardsLinesTurned() {
        Decision decision = decide(List.of(), Kind.CREATE, 45, 38);

        assertEquals(List.of(38, LINES), List.of(decision.createFirst(), decision.createLast()));
    }

    // ---- zd ----

    @Test
    void zdDeletesTheHandFoldAtTheCursor() {
        List<Fold> folds = List.of(eclipses(1, 30), new Fold(10, 12, false, true));

        assertEquals(List.of(1), decide(folds, Kind.DELETE, 11).delete());
    }

    @Test
    void zdOnAFoldEclipseMadeDeletesNothingAndSaysWhy() {
        List<Fold> folds = List.of(eclipses(1, 30), hand(10, 12));

        Decision decision = decide(folds, Kind.DELETE, 5);

        assertEquals(List.of(), decision.delete());
        assertEquals("zd: " + HandFolds.ECLIPSE_FOLD, decision.message());
        assertTrue(decision.error());
    }

    @Test
    void zdWhereThereIsNoFoldGivesVimsError() {
        Decision decision = decide(List.of(eclipses(1, 5)), Kind.DELETE, 9);

        assertEquals(HandFolds.NO_FOLD, decision.message());
        assertTrue(decision.error());
    }

    /** Neovim's zd takes the closed fold Neovim shows: the outermost collapsed one at the line. */
    @Test
    void onAClosedFoldZdTakesTheOutermostClosedOne() {
        List<Fold> folds = List.of(new Fold(10, 20, true, true), new Fold(12, 14, true, true));

        assertEquals(List.of(0), decide(folds, Kind.DELETE, 13).delete());
    }

    /** Open folds: the innermost at the line. */
    @Test
    void inOpenFoldsZdTakesTheInnermostOne() {
        List<Fold> folds = List.of(new Fold(10, 20, false, true), new Fold(12, 14, false, true));

        assertEquals(List.of(1), decide(folds, Kind.DELETE, 13).delete());
    }

    /** A hand fold on the very lines of one of Eclipse's: Neovim shows one fold; zd deletes the hand one. */
    @Test
    void aHandFoldOnTheLinesOfAnEclipseFoldIsDeletedAndEclipsesStays() {
        List<Fold> folds = List.of(new Fold(3, 8, true, false), new Fold(3, 8, true, true));

        assertEquals(List.of(1), decide(folds, Kind.DELETE, 5).delete());
    }

    // ---- zD ----

    @Test
    void zDDeletesTheHandFoldsInsideTheFoldAtTheCursor() {
        List<Fold> folds = List.of(hand(10, 20), hand(12, 14), hand(16, 18), hand(25, 30));

        assertEquals(List.of(0, 1, 2), decide(folds, Kind.DELETE_NESTED, 11).delete());
    }

    /** On one of Eclipse's folds: the hand folds inside it go, Eclipse's folds stay, which it says. */
    @Test
    void zDOnAnEclipseFoldDeletesTheHandFoldsInsideIt() {
        List<Fold> folds = List.of(new Fold(1, 30, false, false), hand(5, 8), eclipses(10, 12));

        Decision decision = decide(folds, Kind.DELETE_NESTED, 2);

        assertEquals(List.of(1), decision.delete());
        assertEquals("zD: " + HandFolds.ECLIPSE_FOLDS_STAY, decision.message());
        assertFalse(decision.error());
    }

    @Test
    void zDWithOnlyEclipseFoldsThereSaysWhy() {
        Decision decision = decide(List.of(eclipses(1, 30), eclipses(5, 8)), Kind.DELETE_NESTED, 2);

        assertEquals("zD: " + HandFolds.ECLIPSE_FOLD, decision.message());
    }

    // ---- {Visual}zd, {Visual}zD ----

    private static List<Integer> sorted(List<Integer> indexes) {
        return indexes.stream().sorted().toList();
    }

    /**
     * Vim walks the selected lines: the fold at each line (the innermost open one), then on after
     * its end. Probed in Neovim with an outer fold 1-20 and an inner one 3-7, both open.
     */
    @Test
    void visualZdAndZDTakeTheFoldAtEachSelectedLineAsVimDoes() {
        List<Fold> folds = List.of(new Fold(1, 20, false, true), new Fold(3, 7, false, true));

        assertEquals(List.of(1), decide(folds, Kind.DELETE_SELECTED, 4, 5).delete(), "V on 4-5, zd: the inner one");
        assertEquals(List.of(1), decide(folds, Kind.DELETE_SELECTED_NESTED, 4, 5).delete(), "V on 4-5, zD: the inner one");
        assertEquals(List.of(0, 1), sorted(decide(folds, Kind.DELETE_SELECTED, 4, 11).delete()), "V on 4-11, zd: both");
        assertEquals(List.of(0, 1), sorted(decide(folds, Kind.DELETE_SELECTED_NESTED, 1, 20).delete()), "V on all, zD: both");
    }

    @Test
    void visualZdPassesLinesInNoFoldAndGoesOnAfterEachFold() {
        List<Fold> folds = List.of(new Fold(5, 15, false, true), new Fold(7, 9, false, true), new Fold(20, 25, false, true),
                new Fold(30, 35, false, true));

        assertEquals(List.of(0, 1, 2), sorted(decide(folds, Kind.DELETE_SELECTED, 8, 21).delete()));
    }

    /**
     * The walk goes from fold to fold, not line by line: a selection over a long document with few
     * folds is decided at once (it runs on the UI thread). Line by line, this one took seconds.
     */
    @Test
    void aSelectionOverAVeryLongDocumentGoesFromFoldToFold() {
        List<Fold> folds = List.of(new Fold(10, 20, false, true), new Fold(1_500_000_000, 1_500_000_010, false, true));

        assertEquals(List.of(0, 1), sorted(HandFolds.decide(folds,
                new HandFolds.Command(1, Kind.DELETE_SELECTED, 1, 2_000_000_000), 2_000_000_000).delete()));
    }

    /** A delete that takes hand folds and leaves some of Eclipse's says so, as a note. */
    @Test
    void aDeleteThatKeepsSomeOfEclipsesFoldsSaysSoAsANote() {
        List<Fold> folds = List.of(new Fold(2, 4, false, true), eclipses(8, 12));

        Decision visual = decide(folds, Kind.DELETE_SELECTED, 1, 12);
        assertEquals(List.of(0), visual.delete());
        assertEquals("zd: " + HandFolds.ECLIPSE_FOLDS_STAY, visual.message());
        assertFalse(visual.error());

        Decision nested = decide(List.of(new Fold(5, 15, false, true), eclipses(8, 9)), Kind.DELETE_NESTED, 6);
        assertEquals(List.of(0), nested.delete(), "zD on a hand fold around a method");
        assertEquals("zD: " + HandFolds.ECLIPSE_FOLDS_STAY, nested.message());

        assertNull(decide(List.of(new Fold(2, 4, false, true)), Kind.DELETE, 3).message(), "only hand folds: nothing to say");
    }

    /** Lines from Neovim past the document's end are cut to it: the walk ends. */
    @Test
    void aDeleteOverLinesPastTheEndStopsAtTheLastLine() {
        List<Fold> folds = List.of(new Fold(5, 15, false, true));

        assertEquals(List.of(0), HandFolds.decide(folds, new HandFolds.Command(1, Kind.DELETE_SELECTED, 1, Integer.MAX_VALUE), 40).delete());
    }

    /** On a fold the editor made, zD deletes the hand folds inside it and goes on after it. */
    @Test
    void visualZDDeletesTheHandFoldsInsideEachFoldTaken() {
        List<Fold> folds = List.of(new Fold(5, 15, false, true), new Fold(7, 9, false, true), new Fold(20, 25, false, true),
                eclipses(8, 9));

        assertEquals(List.of(0, 1, 2), sorted(decide(folds, Kind.DELETE_SELECTED_NESTED, 8, 21).delete()));
    }

    @Test
    void visualZdOverOnlyEclipseFoldsSaysWhyAndOverNoFoldGivesVimsError() {
        assertEquals("zd: " + HandFolds.ECLIPSE_FOLD, decide(List.of(eclipses(5, 9)), Kind.DELETE_SELECTED, 1, 6).message());
        assertEquals(HandFolds.NO_FOLD, decide(List.of(eclipses(5, 9)), Kind.DELETE_SELECTED, 1, 3).message());
    }

    // ---- zE ----

    @Test
    void zEDeletesEveryHandFoldAndSaysEclipsesStay() {
        List<Fold> folds = List.of(eclipses(1, 30), hand(5, 8), hand(10, 12));

        Decision decision = decide(folds, Kind.DELETE_ALL, 1);

        assertEquals(List.of(1, 2), decision.delete());
        assertEquals("zE: " + HandFolds.ECLIPSE_FOLDS_STAY, decision.message());
        assertFalse(decision.error(), "not an error: the hand folds are gone");
    }

    @Test
    void zEWithOnlyHandFoldsSaysNothing() {
        Decision decision = decide(List.of(hand(5, 8)), Kind.DELETE_ALL, 1);

        assertEquals(List.of(0), decision.delete());
        assertNull(decision.message());
    }

    // ---- the words ----

    @Test
    void eachKindIsNamedByTheWordNeovimSends() {
        assertEquals(Kind.CREATE, Kind.of("zf").orElseThrow());
        assertEquals(Kind.DELETE_SELECTED, Kind.of("vzd").orElseThrow());
        assertTrue(Kind.of("zF").isEmpty(), "zF is sent as zf, with its lines");
        assertEquals("zD", Kind.DELETE_SELECTED_NESTED.typed());
    }

    /**
     * Every text Neovim shows for a fold command is in the user guide, word for word: the texts
     * have two homes, this class (what Neovim shows) and docs/USER_GUIDE.md, "Folding" (what users
     * read); the design notes name the constants instead of copying them. Read by reflection, so a new
     * message is checked without a change here. Example: {@code ECLIPSE_FOLDS_STAY}, "Eclipse's
     * folds kept", is in the guide as {@code zE: Eclipse's folds kept}.
     */
    @Test
    void everyMessageIsInTheUserGuideWordForWord() throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("docs/USER_GUIDE.md"))) {
            dir = dir.getParent();
        }
        assertTrue(dir != null, "no docs/USER_GUIDE.md above the working folder");
        String guide = Files.readString(dir.resolve("docs/USER_GUIDE.md")).replaceAll("\\s+", " ");
        List<String> missing = new ArrayList<>();
        int messages = 0;
        for (Field field : HandFolds.class.getFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                messages++;
                String text = (String) field.get(null);
                if (!guide.contains(text)) {
                    missing.add(field.getName() + ": " + text);
                }
            }
        }
        assertTrue(messages > 0, "HandFolds' messages found by reflection");
        assertEquals(List.of(), missing, "docs/USER_GUIDE.md, Folding: each message as HandFolds writes it");
    }
}
