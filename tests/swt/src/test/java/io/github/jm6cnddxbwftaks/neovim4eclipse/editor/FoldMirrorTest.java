// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.AnnotationModel;
import org.eclipse.jface.text.source.projection.IProjectionPosition;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.jface.text.source.projection.ProjectionAnnotationModel;
import org.eclipse.jface.text.source.projection.ProjectionViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions.Fold;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;

/**
 * {@link FoldMirror} on a real {@link ProjectionViewer}, as the Java editor uses one. The document has
 * nine lines {@code "l1"} to {@code "l9"}, three characters each, so line {@code n} starts at offset
 * {@code 3 * (n - 1)}. Folds: an outer one over lines 2-8 (index 0) with two inside, 3-4 (1) and 6-7
 * (2). What Neovim does with the list is {@code folds_spec.lua}.
 */
class FoldMirrorTest {

    private final IDocument document = new Document("l1\nl2\nl3\nl4\nl5\nl6\nl7\nl8\nl9\n");
    private final List<List<Fold>> sends = new ArrayList<>();
    /** The skip callback of each list sent: running one is Neovim skipping that list. */
    private final List<Runnable> skips = new ArrayList<>();
    /** The indexes of the folds that keep Neovim's state, per list sent. */
    private final List<Set<Integer>> keeps = new ArrayList<>();
    /** What each list sent keeps, in full: the list before and each kept fold's index in it. */
    private final List<FoldRegions.Kept> kepts = new ArrayList<>();
    /** Records each list sent (without its number), the folds that keep Neovim's state, and its skip. */
    private final FoldMirror.Sender send = (list, folding, folds, kept, skipped) -> {
        sends.add(folds);
        keeps.add(kept.previousIndex().keySet());
        kepts.add(kept);
        skips.add(skipped);
    };
    private Shell shell;
    private ProjectionViewer viewer;
    private ProjectionAnnotationModel model;
    private ProjectionAnnotation outer;
    private ProjectionAnnotation first;
    private ProjectionAnnotation second;
    private FoldMirror mirror;

    private static int line(int n) {
        return 3 * (n - 1);
    }

    /** The position of lines {@code from} to {@code to}, as Eclipse makes them: up to the next line's start. */
    private static Position lines(int from, int to) {
        return new Position(line(from), line(to + 1) - line(from));
    }

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        viewer = new ProjectionViewer(shell, null, null, false, SWT.NONE);
        viewer.setDocument(document, new AnnotationModel());
        viewer.enableProjection();
        model = viewer.getProjectionAnnotationModel();
        outer = new ProjectionAnnotation();
        first = new ProjectionAnnotation();
        second = new ProjectionAnnotation();
        model.addAnnotation(outer, lines(2, 8));
        model.addAnnotation(first, lines(3, 4));
        model.addAnnotation(second, lines(6, 7));
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send);
        mirror.send();
        sends.clear();
    }

    @AfterEach
    void dispose() {
        mirror.close();
        shell.dispose();
    }

    @Test
    void theRegionsAreSentAsLinesInNeovimsOrder() {
        model.collapse(second);
        assertEquals(List.of(new Fold(2, 8, false), new Fold(3, 4, false), new Fold(6, 7, true)), last());
    }

    @Test
    void aFoldCollapsedInEclipseIsSentAgain() {
        model.collapse(first);
        assertFalse(sends.isEmpty(), "a collapse from the ruler reaches Neovim");
        assertTrue(last().get(1).collapsed());
    }

    @Test
    void sendsWaitWhileHeldAndResumeSendsThem() {
        boolean[] typing = { true };
        FoldMirror held = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> typing[0], (list, indexes, done) -> done.run());
        try {
            sends.clear();
            model.collapse(first); // a change while Eclipse types (a reconcile, say)
            held.send();
            assertEquals(1, sends.size(), "only the mirror without a hold sent");
            assertEquals(List.of(), held.sentFolds(), "the held mirror keeps the list Neovim has");

            typing[0] = false;
            held.resume();
            assertEquals(2, sends.size());
            assertTrue(held.sentFolds().get(1).collapsed());
            held.resume();
            assertEquals(2, sends.size(), "nothing more was held");
        } finally {
            held.close();
        }
    }

    @Test
    void neovimsStateIsAppliedAndNotSentBack() {
        apply(List.of(1, 2)); // zc on both methods
        assertTrue(first.isCollapsed());
        assertTrue(second.isCollapsed());
        assertFalse(outer.isCollapsed());
        assertEquals(List.of(), sends, "no echo");

        apply(List.of(2)); // zo on the first
        assertFalse(first.isCollapsed());
        assertTrue(second.isCollapsed());
    }

    /** As IndentFoldingStrategy.FoldingAnnotation before the ruler has painted it: a collapse does nothing. */
    private static ProjectionAnnotation ignoringCollapse() {
        return new ProjectionAnnotation() {
            @Override
            public void markCollapsed() {
                // ignored
            }
        };
    }

    /**
     * The Generic Editor's fold annotation ignores {@code markCollapsed()} until the ruler has painted
     * it; this viewer has no ruler, so the annotation here ignores it always. Its model event comes
     * inside the apply and is not sent, so only reading the state back tells Neovim: that fold alone is
     * reopened there (a resend of every fold would reset the ones hidden inside closed folds).
     */
    @Test
    void aCollapseEclipseIgnoresIsReopenedInNeovimAlone() {
        ProjectionAnnotation ignoring = ignoringCollapse();
        model.removeAnnotation(second);
        model.addAnnotation(ignoring, lines(6, 7));
        List<List<Integer>> reopened = new ArrayList<>();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> false, reopens(reopened));
        mirror.send();
        sends.clear();

        apply(List.of(1, 2)); // zc on both methods
        assertTrue(first.isCollapsed());
        assertFalse(ignoring.isCollapsed());
        assertEquals(List.of(List.of(2)), reopened, "the ignored fold, by its index, once");
        assertEquals(List.of(), sends, "no resend of every fold");

        reopened.clear();
        apply(List.of(1)); // Neovim reopened it: nothing to change, nothing sent
        assertEquals(List.of(), reopened);
        assertEquals(List.of(), sends);
    }

    /**
     * A fold behind the Generic Editor's paint gate ({@link FoldPaintGateTest.Gated}) that the ruler
     * has not painted: the first collapse is refused, the mirror opens the gate and collapses it
     * again in the same apply, so Eclipse shows it collapsed and Neovim is not asked to reopen it.
     */
    @Test
    void aFoldBehindAPaintGateCollapsesWithoutAReopen() {
        FoldPaintGateTest.Gated gated = new FoldPaintGateTest.Gated();
        model.removeAnnotation(second);
        model.addAnnotation(gated, lines(6, 7));
        List<List<Integer>> reopened = new ArrayList<>();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> false, reopens(reopened));
        mirror.send();
        sends.clear();

        apply(List.of(2)); // zc on it, before the ruler drew it
        assertTrue(gated.isCollapsed(), "collapsed through the gate");
        assertEquals(List.of(), reopened, "nothing for Neovim to reopen");
        assertEquals(List.of(), sends, "no echo");
    }

    /** A fold annotation that counts its paints, and may ignore a collapse. */
    private static final class Counting extends ProjectionAnnotation {
        private final boolean ignoring;
        private int paints;

        Counting(boolean ignoring) {
            this.ignoring = ignoring;
        }

        @Override
        public void paint(org.eclipse.swt.graphics.GC gc, org.eclipse.swt.widgets.Canvas canvas, org.eclipse.swt.graphics.Rectangle r) {
            paints++;
        }

        @Override
        public void markCollapsed() {
            if (!ignoring) {
                super.markCollapsed();
            }
        }
    }

    /** Only a fold Eclipse refused is painted, once; one it took is left alone. */
    @Test
    void onlyARefusedFoldIsPainted() {
        Counting taking = new Counting(false);
        Counting refusing = new Counting(true);
        model.removeAnnotation(first);
        model.removeAnnotation(second);
        model.addAnnotation(taking, lines(3, 4));
        model.addAnnotation(refusing, lines(6, 7));
        List<List<Integer>> reopened = new ArrayList<>();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> false, reopens(reopened));
        mirror.send();
        sends.clear();

        apply(List.of(1, 2));
        assertTrue(taking.isCollapsed());
        assertEquals(0, taking.paints, "taken at once: not painted");
        assertEquals(1, refusing.paints, "refused: painted once");
        assertEquals(List.of(List.of(2)), reopened, "still refused: reopened in Neovim");
    }

    /** While Eclipse types, Neovim's folds may lag the text: the reopen waits for resume. */
    @Test
    void aCollapseIgnoredWhileEclipseTypesIsReopenedAtResume() {
        ProjectionAnnotation ignoring = ignoringCollapse();
        model.removeAnnotation(second);
        model.addAnnotation(ignoring, lines(6, 7));
        boolean[] typing = { false };
        List<List<Integer>> reopened = new ArrayList<>();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> typing[0], reopens(reopened));
        mirror.send();
        sends.clear();

        typing[0] = true;
        apply(List.of(2));
        assertEquals(List.of(), reopened, "nothing named while held");
        typing[0] = false;
        mirror.resume();
        assertEquals(List.of(List.of(2)), reopened, "the ignored fold alone, at resume");
        assertEquals(List.of(), sends, "no resend of every fold");
        mirror.resume();
        assertEquals(1, reopened.size(), "nothing more was held");
    }

    /**
     * A fold Eclipse removed while its send waits (Eclipse types; a reconcile dropped it) is still in
     * the list Neovim has: a report naming it closed changes no annotation Eclipse shows, asks no
     * reopen for it, and the held send at resume carries the folds Eclipse has now.
     */
    @Test
    void aFoldRemovedWhileItsSendIsHeldIsNotReopened() {
        boolean[] typing = { false };
        List<List<Integer>> reopened = new ArrayList<>();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> typing[0], reopens(reopened));
        mirror.send();
        sends.clear();

        typing[0] = true;
        model.removeAnnotation(first); // a reconcile while Eclipse types: the send waits
        mirror.send();
        assertEquals(List.of(), sends, "held");
        apply(List.of(1)); // zc on 3-4 in Neovim, which still has it
        assertFalse(second.isCollapsed(), "only index 1's annotation, which Eclipse no longer shows");
        assertFalse(outer.isCollapsed());
        typing[0] = false;
        mirror.resume();
        assertEquals(List.of(), reopened, "no reopen for a fold Eclipse removed");
        assertEquals(List.of(new Fold(2, 8, false), new Fold(6, 7, false)), last(), "the held send, without it");
    }

    /** A send held too carries Eclipse's states: it goes at resume, and no reopen besides. */
    @Test
    void aHeldSendTakesThePlaceOfAHeldReopen() {
        ProjectionAnnotation ignoring = ignoringCollapse();
        model.removeAnnotation(second);
        model.addAnnotation(ignoring, lines(6, 7));
        boolean[] typing = { false };
        List<List<Integer>> reopened = new ArrayList<>();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> typing[0], reopens(reopened));
        mirror.send();
        sends.clear();

        typing[0] = true;
        apply(List.of(2));
        mirror.send(); // a reconcile while Eclipse types: held
        typing[0] = false;
        mirror.resume();
        assertEquals(List.of(List.of(new Fold(2, 8, false), new Fold(3, 4, false), new Fold(6, 7, false))), sends);
        assertFalse(keeps.get(keeps.size() - 1).contains(2), "the refused fold takes Eclipse's state (open)");
        assertEquals(List.of(), reopened);
    }

    /** Neovim's report of its closed folds, about the list the mirror sent last. */
    private void apply(List<Integer> closed) {
        mirror.applyNeovimState(mirror.list(), closed);
    }

    /**
     * A report read before the newest list reached Neovim names the list before: its indexes point
     * into that list, so it is dropped, and the next report, about the new list, is applied.
     */
    @Test
    void aReportAboutAnOlderListIsDropped() {
        long older = mirror.list();
        model.removeAnnotation(first); // a reconcile: lines 3-4 fold no more, so index 1 is 6-7 now
        mirror.send();
        assertTrue(mirror.list() > older);

        mirror.applyNeovimState(older, List.of(1)); // zc on 3-4, read before the new list arrived
        assertFalse(second.isCollapsed(), "index 1 of the old list is not this list's index 1");
        apply(List.of(1)); // zc on 6-7, about the new list
        assertTrue(second.isCollapsed());
    }

    /**
     * Neovim skipped the newest list (its window showed {@code q:}) and keeps reporting the one
     * before: the first such report sends the folds again, once, and the reports about the new list
     * are applied.
     */
    @Test
    void aSkippedListIsSentAgainAtTheFirstReportAboutAnOlderOne() {
        apply(List.of()); // both sides agree: every fold open
        long older = mirror.list();
        model.removeAnnotation(second); // a reconcile while q: is open
        sends.clear();
        mirror.send();
        skips.get(skips.size() - 1).run(); // Neovim skipped it
        sends.clear();

        keeps.clear();
        mirror.applyNeovimState(older, List.of(1)); // the first key after q: closed
        assertEquals(1, sends.size(), "sent again");
        assertEquals(List.of(Set.of(0, 1)), keeps, "keeping Neovim's states, which the dropped reports held");
        assertFalse(first.isCollapsed(), "the stale report itself is not applied");
        mirror.applyNeovimState(older, List.of(1)); // read before the resend landed
        assertEquals(1, sends.size(), "once");
        apply(List.of(1));
        assertTrue(first.isCollapsed(), "a report about the resent list is applied");
    }

    /**
     * Folding turned off while {@code q:} is open: Neovim skipped the empty list and keeps its folds.
     * The first report about the list before sends the empty list again, though Eclipse folds no more.
     */
    @Test
    void aSkippedEmptyListIsSentAgainToo() {
        long older = mirror.list();
        viewer.disableProjection(); // sends the empty list
        assertEquals(List.of(), last());
        skips.get(skips.size() - 1).run();
        sends.clear();
        mirror.applyNeovimState(older, List.of(1));
        assertEquals(List.of(List.of()), sends);
    }

    /**
     * Collapsed in Eclipse while {@code q:} is open: the skipped list is sent again with Eclipse's
     * state for that fold, which Eclipse changed, and Neovim's for the others.
     */
    @Test
    void aFoldEclipseChangedWhileItsListWasSkippedTakesEclipsesStateAtTheResend() {
        apply(List.of());
        long older = mirror.list();
        model.collapse(first);
        skips.get(skips.size() - 1).run();
        sends.clear();
        keeps.clear();
        mirror.applyNeovimState(older, List.of());
        assertEquals(List.of(Set.of(0, 2)), keeps);
        assertTrue(last().get(1).collapsed());
    }

    // ---- which folds keep Neovim's state ----

    /** A new mirror (an attach) sends Eclipse's states: nothing was agreed yet. */
    @Test
    void theFirstSendKeepsNoNeovimState() {
        apply(List.of()); // the old mirror agreed with Neovim
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send);
        mirror.send();
        assertEquals(Set.of(), keeps.get(keeps.size() - 1));
    }

    /**
     * A reconcile after a report: every fold Eclipse has not changed keeps Neovim's state, so a
     * {@code zc} whose report the reconcile's list made stale is not undone.
     */
    @Test
    void aFoldEclipseHasNotChangedSinceTheLastReportKeepsNeovimsState() {
        apply(List.of());
        model.removeAnnotation(second);
        assertEquals(Set.of(0, 1), keeps.get(keeps.size() - 1));
    }

    /** A collapse in Eclipse (the ruler, Collapse All) is Eclipse's: that fold takes Eclipse's state. */
    @Test
    void aFoldEclipseCollapsedSinceTheLastReportTakesEclipsesState() {
        apply(List.of());
        model.collapse(first);
        assertEquals(Set.of(0, 2), keeps.get(keeps.size() - 1));
        assertTrue(last().get(1).collapsed());
    }

    /** A fold the reconcile added has no agreed state: Eclipse's. */
    @Test
    void aNewFoldTakesEclipsesState() {
        apply(List.of());
        model.addAnnotation(new ProjectionAnnotation(), lines(1, 9));
        assertEquals(List.of(new Fold(1, 9, false), new Fold(2, 8, false), new Fold(3, 4, false), new Fold(6, 7, false)),
                last());
        assertEquals(Set.of(1, 2, 3), keeps.get(keeps.size() - 1));
    }

    /** A kept fold names its index in the list before, from which Neovim reads its state. */
    @Test
    void aKeptFoldNamesItsIndexInTheListBefore() {
        apply(List.of());
        long before = mirror.list();
        model.removeAnnotation(first); // the list is now 2-8 (0) and 6-7 (1); 6-7 was index 2
        assertEquals(new FoldRegions.Kept(before, Map.of(0, 0, 1, 2)), kepts.get(kepts.size() - 1));
    }

    /**
     * Collapsed in Eclipse while it types (the send held): a report about the list Neovim has, read
     * before Neovim got the collapse, names the fold open, and must not expand it again.
     */
    @Test
    void aReportDoesNotUndoACollapseNeovimHasNotHeardYet() {
        boolean[] typing = { false };
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> typing[0], (list, indexes, done) -> done.run());
        mirror.send();
        apply(List.of());
        typing[0] = true;
        model.collapse(first); // held
        apply(List.of(2)); // Neovim: 3-4 open (as before the collapse), 6-7 closed (zc)
        assertTrue(first.isCollapsed(), "Eclipse's collapse stays");
        assertTrue(second.isCollapsed(), "the rest of the report is applied");
        typing[0] = false;
        sends.clear();
        mirror.resume();
        assertTrue(last().get(1).collapsed(), "and reaches Neovim");
        apply(List.of()); // Neovim now expands it (zo): applied
        assertFalse(first.isCollapsed());
    }

    /**
     * A push of Eclipse's lines moved Neovim's folds and marks: the folds go again with Eclipse's
     * states, none read from the moved marks, even for folds both sides agreed on. A report agreeing
     * again makes the next send keep them.
     */
    @Test
    void aSendAfterAPushCarriesEclipsesStates() {
        apply(List.of(1)); // both agree: 3-4 closed, the rest open
        int count = sends.size();
        mirror.afterPush();
        assertEquals(count + 1, sends.size(), "sent again, with no change of the model");
        assertEquals(Set.of(), keeps.get(keeps.size() - 1), "nothing kept");
        assertTrue(last().get(1).collapsed(), "Eclipse's state of 3-4");
        apply(List.of(1)); // Neovim's report, after the send
        mirror.send(); // a later send, not after a push
        assertEquals(Set.of(0, 1, 2), keeps.get(keeps.size() - 1), "kept again once a report agreed");
    }

    /**
     * A push while Eclipse types: the send waits for the resume at Esc, and is the one after the
     * push; a report meanwhile is dropped, since Neovim reads it through the marks the push moved.
     */
    @Test
    void aSendAfterAPushWhileEclipseTypesWaitsAndCarriesEclipsesStates() {
        boolean[] typing = { false };
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> typing[0], (list, indexes, done) -> done.run());
        mirror.send();
        apply(List.of());
        typing[0] = true;
        int count = sends.size();
        mirror.afterPush(); // a sync point's push in insert mode
        assertEquals(count, sends.size(), "held");
        apply(List.of(1)); // a report read through the marks the push moved (Neovim keeps the old list)
        assertFalse(first.isCollapsed(), "dropped while the send after the push is held");
        typing[0] = false;
        mirror.resume();
        assertEquals(count + 1, sends.size());
        assertEquals(Set.of(), keeps.get(keeps.size() - 1));
        apply(List.of(1)); // about the list sent at resume
        assertTrue(first.isCollapsed(), "reports apply again");
    }

    /** Collapsed, then expanded again in Eclipse with no key between: Eclipse's state, both times. */
    @Test
    void aFoldEclipseCollapsedAndExpandedAgainTakesEclipsesState() {
        apply(List.of());
        model.collapse(first);
        model.expand(first);
        assertEquals(Set.of(0, 2), keeps.get(keeps.size() - 1));
        assertFalse(last().get(1).collapsed());
    }

    /**
     * {@code zM}: Neovim reports the outer fold closed and cannot see the inner ones. Eclipse's
     * state for them is not agreed, so Expand All (here: expanding them) stays Eclipse's.
     */
    @Test
    void foldsInsideAReportedClosedFoldAreNotAgreed() {
        apply(List.of(0)); // Eclipse collapses the outer fold
        model.expand(outer); // Eclipse expands everything; the inner folds were open already
        assertEquals(Set.of(), keeps.get(keeps.size() - 1), "the outer changed, the inner ones unknown");
    }

    /** A report applied makes its states the agreed ones: a fold Neovim closed is kept closed. */
    @Test
    void aStateFromNeovimBecomesTheAgreedOne() {
        apply(List.of(1)); // zc in Neovim: Eclipse collapses lines 3-4
        assertTrue(first.isCollapsed());
        model.removeAnnotation(second);
        assertEquals(Set.of(0, 1), keeps.get(keeps.size() - 1));
    }

    /** A report read before the newest list landed is dropped, and nothing is sent: that list is on its way. */
    @Test
    void aReportAboutAnOlderListSendsNothingWhenTheNewestWasNotSkipped() {
        long older = mirror.list();
        model.removeAnnotation(second);
        mirror.send();
        sends.clear();
        mirror.applyNeovimState(older, List.of(1));
        assertEquals(List.of(), sends);
    }

    /** A skip of a list that a newer one replaced says nothing about the newer one. */
    @Test
    void aSkipOfAnOlderListDoesNotMarkTheNewest() {
        long older = mirror.list();
        mirror.send();
        Runnable firstSkip = skips.get(skips.size() - 1);
        mirror.send();
        firstSkip.run();
        sends.clear();
        mirror.applyNeovimState(older, List.of(1));
        assertEquals(List.of(), sends);
    }

    /** A reopener that records what it is asked and is done at once. */
    private static FoldMirror.Reopener reopens(List<List<Integer>> reopened) {
        return (list, indexes, done) -> {
            reopened.add(indexes);
            done.run();
        };
    }

    /** A reopener whose reopens stay on their way until the test finishes them. */
    private static final class SlowReopens implements FoldMirror.Reopener {
        final List<List<Integer>> asked = new ArrayList<>();
        private final List<Runnable> onTheirWay = new ArrayList<>();

        @Override
        public void reopen(long list, List<Integer> indexes, Runnable done) {
            asked.add(indexes);
            onTheirWay.add(done);
        }

        /** Every reopen asked so far is over: ran, skipped or failed alike. */
        void finish() {
            List<Runnable> done = List.copyOf(onTheirWay);
            onTheirWay.clear();
            done.forEach(Runnable::run);
        }
    }

    /**
     * Keys typed before a reopen is done each report the fold still closed: no second reopen. Once
     * it is done, whether or not Neovim reported anything (a reopen dropped because the editor's
     * window showed another buffer reports nothing), a new close that Eclipse ignores is reopened.
     */
    @Test
    void aReopenOnItsWayIsNotAskedForAgain() {
        ProjectionAnnotation ignoring = ignoringCollapse();
        model.removeAnnotation(second);
        model.addAnnotation(ignoring, lines(6, 7));
        SlowReopens reopens = new SlowReopens();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> false, reopens);
        mirror.send();

        apply(List.of(2)); // zc
        apply(List.of(2)); // j, before the reopen is done
        apply(List.of(2)); // k
        assertEquals(List.of(List.of(2)), reopens.asked, "one reopen");

        reopens.finish(); // dropped: Neovim still has the fold closed, and reported nothing
        apply(List.of(2)); // the next key
        assertEquals(List.of(List.of(2), List.of(2)), reopens.asked, "asked again once over");
    }

    /** A reopen for the list before a send says nothing about the new list's folds. */
    @Test
    void aReopenForAnOlderListDoesNotFreeTheNewOnes() {
        ProjectionAnnotation ignoring = ignoringCollapse();
        model.removeAnnotation(second);
        model.addAnnotation(ignoring, lines(6, 7));
        SlowReopens reopens = new SlowReopens();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> false, reopens);
        mirror.send();

        apply(List.of(2));
        mirror.send(); // a new list: nothing is on its way for it
        apply(List.of(2));
        assertEquals(2, reopens.asked.size());
        reopens.onTheirWay.get(0).run(); // the old list's reopen is over
        apply(List.of(2));
        assertEquals(2, reopens.asked.size(), "the new list's reopen is still on its way");
    }

    /**
     * A fold held while Eclipse typed, then asked for by a report that ran after the Esc and before
     * the resume: the resume does not ask for it again while it is on its way.
     */
    @Test
    void aHeldReopenAskedForSinceIsNotAskedAgainAtResume() {
        ProjectionAnnotation ignoring = ignoringCollapse();
        model.removeAnnotation(second);
        model.addAnnotation(ignoring, lines(6, 7));
        boolean[] typing = { false };
        SlowReopens reopens = new SlowReopens();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> typing[0], reopens);
        mirror.send();

        typing[0] = true;
        apply(List.of(2)); // held
        typing[0] = false; // Esc
        apply(List.of(2)); // a report that ran before the resume
        mirror.resume();
        assertEquals(List.of(List.of(2)), reopens.asked, "one reopen");
    }

    /** Insert mode ended and began again before the resume ran: the reopen keeps waiting. */
    @Test
    void aResumeWhileEclipseTypesAgainKeepsTheReopenHeld() {
        ProjectionAnnotation ignoring = ignoringCollapse();
        model.removeAnnotation(second);
        model.addAnnotation(ignoring, lines(6, 7));
        boolean[] typing = { true };
        List<List<Integer>> reopened = new ArrayList<>();
        mirror.close();
        mirror = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> typing[0], reopens(reopened));
        typing[0] = false;
        mirror.send();
        typing[0] = true;

        apply(List.of(2));
        mirror.resume(); // Esc, then i before the resume ran
        assertEquals(List.of(), reopened);
        typing[0] = false;
        mirror.resume();
        assertEquals(List.of(List.of(2)), reopened);
    }

    @Test
    void aReconcileOnAnotherThreadWhileNeovimsStateIsAppliedIsStillSent() throws InterruptedException {
        // An executor whose UI thread is this test's thread, and which queues work as SWT does.
        Thread uiThread = Thread.currentThread();
        List<Runnable> queued = new ArrayList<>();
        UiExecutor ui = new UiExecutor() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public boolean isUiThread() {
                return Thread.currentThread() == uiThread;
            }

            @Override
            public synchronized void asyncExec(Runnable work) {
                queued.add(work);
            }

            @Override
            public void syncExec(Runnable work) {
                throw new UnsupportedOperationException();
            }
        };
        mirror.close();
        mirror = new FoldMirror(viewer, ui, send);

        // While Neovim's zc is applied on the UI thread, JDT's reconciler adds a fold on its own.
        // (Adding a listener calls it at once, so it acts only once armed.)
        ProjectionAnnotation added = new ProjectionAnnotation();
        Thread[] reconciler = { null };
        boolean[] armed = { false };
        model.addAnnotationModelListener(changed -> {
            if (armed[0] && reconciler[0] == null && Thread.currentThread() == uiThread) {
                reconciler[0] = new Thread(() -> model.addAnnotation(added, lines(5, 5)), "reconciler");
                reconciler[0].start();
                try {
                    // The usual wait limit; the assertion below fails if the change did not finish.
                    reconciler[0].join(TestWait.millis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        mirror.send();
        queued.clear(); // the sends scheduled while listening started: Neovim has these folds
        sends.clear();
        armed[0] = true;
        apply(List.of(1));
        assertTrue(first.isCollapsed());
        assertFalse(reconciler[0].isAlive(), "the reconciler's change finished");

        List<Runnable> work;
        synchronized (ui) {
            work = new ArrayList<>(queued);
        }
        work.forEach(Runnable::run);
        assertFalse(sends.isEmpty(), "the reconcile reached Neovim");
    }

    @Test
    void foldsInsideAClosedOneKeepEclipsesState() {
        model.collapse(first);
        sends.clear();
        apply(List.of(0)); // zM: Neovim reports the outer fold alone
        assertTrue(outer.isCollapsed());
        assertTrue(first.isCollapsed(), "kept");
        assertFalse(second.isCollapsed(), "kept");

        apply(List.of()); // zR
        assertFalse(outer.isCollapsed());
        assertFalse(first.isCollapsed());
    }

    @Test
    void theCaptionOfAPlainPositionIsItsFirstLine() {
        model.collapse(first);
        assertEquals(line(3), mirror.captionOffset(line(4) + 1));
        assertEquals(-1, mirror.captionOffset(line(5)), "not in a collapsed fold");
    }

    @Test
    void theOutermostCollapsedFoldGivesTheCaption() {
        model.collapse(first);
        model.collapse(outer);
        assertEquals(line(2), mirror.captionOffset(line(4)));
    }

    @Test
    void aProjectionPositionsCaptionIsItsCaptionLine() {
        // As JDT does for a method with Javadoc: lines 2-3 the comment, line 4 the signature.
        ProjectionAnnotation method = new ProjectionAnnotation();
        model.removeAllAnnotations();
        model.addAnnotation(method, new CaptionPosition(line(2), line(7) - line(2), line(4) - line(2)));
        mirror.send();
        model.collapse(method);
        assertEquals(line(4), mirror.captionOffset(line(3)));
        assertEquals(List.of(new Fold(2, 6, true)), last());
    }

    @Test
    void turningProjectionOffSendsNoFoldsAndOnSendsThemAgain() {
        viewer.disableProjection();
        assertEquals(List.of(), last());
        assertEquals(-1, mirror.captionOffset(line(4)));
        viewer.enableProjection();
        // A new, empty model: the editor's folding provider fills it; here nothing does.
        viewer.getProjectionAnnotationModel().addAnnotation(new ProjectionAnnotation(), lines(5, 6));
        assertEquals(List.of(new Fold(5, 6, false)), last());
    }

    @Test
    void theCaretGoesToTheCaptionOfAClosedFoldWithoutUnfoldingIt() {
        model.collapse(first);
        StyledTextCaret caret = new StyledTextCaret(viewer.getTextWidget(), new WidgetOffsets(viewer.getTextWidget(), viewer));
        caret.setFoldPlaces(mirror::captionOffset, mirror::afterFoldOffset);

        assertTrue(caret.moveCaret(line(4) + 1)); // Neovim's cursor on line 4, inside the closed fold
        assertTrue(first.isCollapsed(), "still folded");
        assertEquals(line(3), caret.caretOffset());
    }

    /**
     * {@code V} from the line above onto a closed fold: Neovim selects the whole fold, so Eclipse's
     * selection runs to the start of the line after it, which its commands then act on. Backward,
     * the later end is the anchor's; the earlier end keeps the caption's start. Neither unfolds.
     */
    @Test
    void aSelectionsLaterEndInAClosedFoldGoesAfterTheFold() {
        model.collapse(first); // lines 3-4, caption line 3
        StyledTextCaret caret = caretWithFoldPlaces();

        assertTrue(caret.select(line(2), line(4) + 1)); // anchor on line 2, cursor inside the fold
        assertTrue(first.isCollapsed(), "still folded");
        assertEquals(line(2), caret.selectionStart());
        assertEquals(line(5) - line(2), caret.selectionLength(), "lines 2-4, up to line 5's start");
        assertEquals(line(5), caret.caretOffset(), "the caret at the start of the line after the fold");
        assertEquals(new org.eclipse.jface.text.Region(line(2), line(5) - line(2)), selectedRange(), "what Eclipse's commands read");

        assertTrue(caret.select(line(4) + 1, line(2))); // anchor inside the fold, cursor above it
        assertTrue(first.isCollapsed(), "still folded");
        assertEquals(line(5) - line(2), caret.selectionLength());
        assertEquals(line(2), caret.caretOffset());

        assertTrue(caret.select(line(5), line(4) + 1)); // cursor inside the fold, anchor below: the earlier end
        assertEquals(line(3), caret.caretOffset(), "the caption's start");
        assertTrue(first.isCollapsed(), "still folded");
    }

    /**
     * The line after the fold is the first line of the next closed fold, hidden: a Javadoc's
     * {@code /**} line above the method's caption. The end goes to that fold's caption, and Eclipse's
     * selection, mapped back to the document, still ends before the hidden line.
     */
    @Test
    void aLaterEndBeforeAHiddenLineEndsBeforeIt() {
        ProjectionAnnotation javadoc = new ProjectionAnnotation();
        model.removeAllAnnotations();
        model.addAnnotation(first, lines(3, 4));
        model.addAnnotation(javadoc, new CaptionPosition(line(5), line(8) - line(5), line(6) - line(5))); // 5-7, caption 6
        mirror.send();
        model.collapse(first);
        model.collapse(javadoc);
        StyledTextCaret caret = caretWithFoldPlaces();

        assertTrue(caret.select(line(2), line(4) + 1));
        assertTrue(first.isCollapsed() && javadoc.isCollapsed(), "both still folded");
        assertEquals(new org.eclipse.jface.text.Region(line(2), line(5) - line(2)), selectedRange(), "lines 2-4, not the hidden line 5");
    }

    /** A closed fold that ends the document: the later end is the document's end. */
    @Test
    void aLaterEndInAFoldAtTheDocumentsEndIsTheEnd() {
        ProjectionAnnotation last = new ProjectionAnnotation();
        model.removeAllAnnotations();
        model.addAnnotation(last, lines(8, 9));
        mirror.send();
        model.collapse(last);
        StyledTextCaret caret = caretWithFoldPlaces();

        assertTrue(caret.select(line(7), line(9) + 1));
        assertTrue(last.isCollapsed(), "still folded");
        assertEquals(new org.eclipse.jface.text.Region(line(7), document.getLength() - line(7)), selectedRange());
    }

    @Test
    void theOffsetAfterAFoldIsTheNextLinesStart() {
        model.collapse(first);
        assertEquals(line(5), mirror.afterFoldOffset(line(4) + 1), "after lines 3-4");
        assertEquals(-1, mirror.afterFoldOffset(line(8)), "not in a collapsed fold");
        model.collapse(outer);
        assertEquals(line(9), mirror.afterFoldOffset(line(4)), "the outermost: after lines 2-8");

        ProjectionAnnotation method = new ProjectionAnnotation();
        model.removeAllAnnotations();
        model.addAnnotation(method, new CaptionPosition(line(2), line(7) - line(2), line(4) - line(2)));
        mirror.send();
        model.collapse(method);
        assertEquals(line(7), mirror.afterFoldOffset(line(3)), "after lines 2-6, whatever the caption");
    }

    private StyledTextCaret caretWithFoldPlaces() {
        StyledTextCaret caret = new StyledTextCaret(viewer.getTextWidget(), new WidgetOffsets(viewer.getTextWidget(), viewer));
        caret.setFoldPlaces(mirror::captionOffset, mirror::afterFoldOffset);
        return caret;
    }

    /** The selection as the editor's commands read it: the viewer maps the widget's range to the document. */
    private org.eclipse.jface.text.Region selectedRange() {
        org.eclipse.swt.graphics.Point range = viewer.getSelectedRange();
        return new org.eclipse.jface.text.Region(range.x, range.y);
    }

    @Test
    void withoutACaptionLookupTheCaretUnfoldsAsBefore() {
        model.collapse(first);
        StyledTextCaret caret = new StyledTextCaret(viewer.getTextWidget(), new WidgetOffsets(viewer.getTextWidget(), viewer));

        assertTrue(caret.moveCaret(line(4) + 1));
        assertFalse(first.isCollapsed());
        assertEquals(line(4) + 1, caret.caretOffset());
    }

    // ---- folds by hand ----

    private HandFolds.Decision hand(HandFolds.Kind kind, int first, int last) {
        return mirror.handCommand(new HandFolds.Command(1, kind, first, last));
    }

    private List<ProjectionAnnotation> handFolds() {
        List<ProjectionAnnotation> found = new ArrayList<>();
        model.getAnnotationIterator().forEachRemaining(a -> {
            if (a instanceof FoldMirror.HandFold fold) {
                found.add(fold);
            }
        });
        return found;
    }

    /** zf: a hand fold, collapsed in Eclipse, and sent to Neovim with the others, closed. */
    @Test
    void zfAddsACollapsedHandFoldThatIsSent() {
        HandFolds.Decision decision = hand(HandFolds.Kind.CREATE, 3, 7); // the two methods inside it

        assertTrue(decision.creates());
        List<ProjectionAnnotation> made = handFolds();
        assertEquals(1, made.size());
        assertTrue(made.get(0).isCollapsed(), "collapsed in Eclipse");
        assertEquals(lines(3, 7), model.getPosition(made.get(0)));
        assertTrue(last().contains(new Fold(3, 7, true)), "sent closed: " + last());
    }

    /** Neovim read lines 3-7 as "l3" to "l7"; a line Eclipse inserted since moves them: nothing is made. */
    @Test
    void aCommandWhoseLinesEclipseChangedSinceIsDropped() throws Exception {
        HandFolds.Decision fresh = mirror.handCommand(new HandFolds.Command(1, HandFolds.Kind.CREATE, 3, 7, "l3", "l7"));
        assertTrue(fresh.creates(), "the texts match: made");
        hand(HandFolds.Kind.DELETE_ALL, 1, 1);
        sends.clear();
        document.replace(0, 0, "inserted\n");

        HandFolds.Decision stale = mirror.handCommand(new HandFolds.Command(1, HandFolds.Kind.CREATE, 3, 7, "l3", "l7"));

        assertFalse(stale.creates());
        assertEquals("zf: " + HandFolds.TEXT_CHANGED, stale.message());
        assertTrue(handFolds().isEmpty());
    }

    /**
     * A hand fold just made holds the caret at its caption before Neovim has it: Neovim's cursor on
     * a line inside it (:3,4fold with the cursor on line 4) must not unfold it.
     */
    @Test
    void aHandFoldNotYetSentHoldsTheCaretAtItsCaption() {
        // Held: Eclipse types, so nothing is sent and the mirror knows no fold Neovim has.
        FoldMirror held = new FoldMirror(viewer, UiExecutor.IMMEDIATE, send, () -> true, (list, indexes, done) -> done.run());
        try {
            assertTrue(held.handCommand(new HandFolds.Command(1, HandFolds.Kind.CREATE, 3, 4)).creates());
            assertEquals(List.of(), held.sentFolds(), "not sent");

            assertEquals(line(3), held.captionOffset(line(4) + 1));
            assertEquals(line(5), held.afterFoldOffset(line(4)));
        } finally {
            held.close();
        }
    }

    /** As Vim grows a fold to take in one it would cross: zf over 8-9 with a fold on 2-8 makes 2-9. */
    @Test
    void zfOverAFoldItWouldCrossTakesItInWhole() {
        hand(HandFolds.Kind.CREATE, 8, 9);

        assertEquals(List.of(new Fold(2, 9, true)), last().stream().filter(Fold::collapsed).toList());
    }

    @Test
    void zdDeletesTheHandFoldAndItGoesFromNeovim() {
        hand(HandFolds.Kind.CREATE, 3, 7);
        sends.clear();

        HandFolds.Decision decision = hand(HandFolds.Kind.DELETE, 5, 5); // inside the outer fold: the hand fold is the innermost

        assertEquals(List.of(), handFolds());
        assertNull(decision.message());
        assertEquals(List.of(new Fold(2, 8, false), new Fold(3, 4, false), new Fold(6, 7, false)), last(),
                "sent without it, the methods open again");
        assertFalse(model.getPosition(outer) == null, "the editor's folds stay");
    }

    /** zd on a method: nothing deleted, and the reason to show. The class decides, not the lines. */
    @Test
    void zdOnAFoldTheEditorMadeLeavesItAndSaysWhy() {
        HandFolds.Decision decision = hand(HandFolds.Kind.DELETE, 3, 3);

        assertEquals("zd: " + HandFolds.ECLIPSE_FOLD, decision.message());
        assertTrue(decision.error());
        assertFalse(model.getPosition(first) == null, "the method's fold is still there");
        assertTrue(sends.isEmpty(), "nothing changed, nothing sent");
    }

    @Test
    void zEDeletesOnlyTheHandFolds() {
        hand(HandFolds.Kind.CREATE, 3, 7);
        hand(HandFolds.Kind.CREATE, 3, 4); // the very lines of the method 3-4: both are kept
        assertEquals(2, handFolds().size());

        HandFolds.Decision decision = hand(HandFolds.Kind.DELETE_ALL, 1, 1);

        assertEquals(List.of(), handFolds());
        assertEquals("zE: " + HandFolds.ECLIPSE_FOLDS_STAY, decision.message());
        for (ProjectionAnnotation annotation : List.of(outer, first, second)) {
            assertFalse(model.getPosition(annotation) == null, "the editor's folds stay");
        }
    }

    /** Its lines deleted, a hand fold is gone from the list (its position deleted with them). */
    @Test
    void aHandFoldWhoseLinesAreDeletedIsNoLongerSent() throws Exception {
        hand(HandFolds.Kind.CREATE, 3, 7);
        model.expandAll(0, document.getLength());

        document.replace(line(3), line(8) - line(3), ""); // lines 3-7, and the methods with them
        mirror.send();

        assertEquals(List.of(new Fold(2, 3, false)), last(), "only the outer fold is left, on l2 and l8");
    }

    private List<Fold> last() {
        assertFalse(sends.isEmpty(), "nothing was sent");
        return sends.get(sends.size() - 1);
    }

    /** A position whose caption is not its first line, like JDT's for a member with a comment. */
    private static final class CaptionPosition extends Position implements IProjectionPosition {
        private final int captionOffset;

        CaptionPosition(int offset, int length, int captionOffset) {
            super(offset, length);
            this.captionOffset = captionOffset;
        }

        @Override
        public IRegion[] computeProjectionRegions(IDocument document) throws BadLocationException {
            // Hide everything but the caption line: the comment above it and the body below it.
            int captionLine = document.getLineOfOffset(offset + captionOffset);
            int captionStart = document.getLineOffset(captionLine);
            int afterCaption = captionStart + document.getLineLength(captionLine);
            return new IRegion[] {
                    new org.eclipse.jface.text.Region(offset, captionStart - offset),
                    new org.eclipse.jface.text.Region(afterCaption, offset + length - afterCaption) };
        }

        @Override
        public int computeCaptionOffset(IDocument document) {
            return captionOffset;
        }
    }
}
