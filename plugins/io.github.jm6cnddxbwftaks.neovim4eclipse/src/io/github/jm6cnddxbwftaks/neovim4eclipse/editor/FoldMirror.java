// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.Annotation;
import org.eclipse.jface.text.source.IAnnotationModel;
import org.eclipse.jface.text.source.IAnnotationModelListener;
import org.eclipse.jface.text.source.projection.IProjectionListener;
import org.eclipse.jface.text.source.projection.IProjectionPosition;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.jface.text.source.projection.ProjectionAnnotationModel;
import org.eclipse.jface.text.source.projection.ProjectionViewer;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions.Fold;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions.Region;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;

/**
 * Keeps one editor's folds and Neovim's the same (docs/design/FOLDING.md): Eclipse's fold regions go
 * to Neovim, and the folds Neovim opens or closes are expanded or collapsed in Eclipse.
 *
 * <p><b>Eclipse's side of folding.</b> An editor that folds shows its text through a
 * {@link ProjectionViewer}. Each fold is a {@link ProjectionAnnotation} in the viewer's
 * {@link ProjectionAnnotationModel}, with a {@link Position} over the lines it covers; collapsing the
 * annotation hides those lines in the widget except its <em>caption line</em>. For a Java method with
 * Javadoc the caption is the signature, not the first line: the position is an
 * {@link IProjectionPosition}, whose {@code computeCaptionOffset} says where the caption starts.
 *
 * <p><b>Both directions.</b>
 * <ul>
 *   <li><b>To Neovim</b> ({@link #send()}): every annotation's lines and state (Neovim's state
 *       kept for a fold Eclipse has not changed since the last report, see {@code agreed}), through
 *       {@link FoldRegions#forNeovim}, at attach and after every change of the model that did not
 *       come from Neovim: a reconcile (new or moved methods), a fold collapsed with the ruler or
 *       {@code Ctrl}+{@code Numpad-}, Open Declaration unfolding its target. A reconcile changes many
 *       annotations at once, so changes are coalesced: one send per UI-thread turn.</li>
 *   <li><b>From Neovim</b> ({@link #applyNeovimState}): the indexes of the outermost closed folds,
 *       read after each key. {@link FoldRegions#stateChange} turns them into annotations to
 *       collapse and expand. Those changes are made with a flag set, so the model listener does not
 *       send them back. The flag covers the UI thread's own changes only: a reconcile on the
 *       reconciler's thread in the same moment is still sent ({@link #onModelChanged}).</li>
 * </ul>
 *
 * <p>Example: {@code zc} on a method. Neovim closes its fold; the state after the key lists the
 * method's index; this class collapses its annotation; the widget hides the body; the caret goes to
 * the method's caption line ({@link #captionOffset}).
 *
 * <p><b>Held while Eclipse types.</b> In insert mode Eclipse types and Neovim gets the text only at
 * {@code Esc}, so Neovim's buffer lacks the lines being typed. Folds sent then (the reconcile after
 * typing a method makes one) would land on the wrong lines. So {@link #send()} waits while
 * {@code hold} says so, and {@link #resume()} (at the end of insert mode, after the document push)
 * sends what was held. The list last sent stays the one Neovim has, so the state Neovim reports
 * meanwhile still maps to the right annotations.
 *
 * <p><b>Folds Eclipse refuses.</b> An editor may ignore a collapse. The Generic Editor (where
 * {@code .txt} and other plain files open since Eclipse 4.36, 2025-06) folds by indentation, and its
 * fold annotation's {@code markCollapsed()} does nothing until the ruler has painted that fold over
 * more than one line, an old workaround of Eclipse's (bug 85874, which keeps folds of one line from
 * being drawn); LSP4E's language-server folds in the Generic Editor do the same. The ruler paints
 * only the folds on the screen, so a fold below it, or one Neovim closes before the ruler's first
 * paint after Eclipse made it (at opening, or at a reconcile), would stay expanded. So a collapse
 * that Eclipse refuses is tried once more inside the same apply, after {@link FoldPaintGate} has
 * painted that fold out of sight, which opens the gate for a fold of two or more lines. Example:
 * {@code zM} in a long {@code .txt} file collapses every fold, the ones below the screen too.
 *
 * <p>A fold refused even then (of one line, or an editor that refuses for its own reasons) is read
 * back: the model's change event still fires, inside the apply, where it is taken as Neovim's own
 * (no echo), so nothing else would tell Neovim. {@link #applyNeovimState} therefore has Neovim open
 * the folds Eclipse left expanded ({@code FoldsPort.reopenFoldsAsync}), one level each: the folds
 * inside keep their state, as they would after a {@code zo}. The session then reads Neovim's state as
 * after a key, so a closed fold that the reopen shows is collapsed in Eclipse too (or reopened in
 * turn, if Eclipse ignores that one as well), and the caret follows Neovim's cursor. Only collapses
 * are read back: no editor is known to ignore an expand. A reopen on its way is not asked for again
 * ({@code reopening}): the keys typed before it lands would each ask, and a late one could undo a
 * {@code zc} that Eclipse took. While Eclipse types, the reopen waits for {@link #resume()}, like a
 * send.
 *
 * <p>When projection is off (the user turned folding off in the editor), Neovim gets an empty list,
 * which turns folding off in Neovim's window too; turning it on sends the regions again.
 *
 * <p>SWT and JFace only, no workbench, so {@code FoldMirrorTest} (tests/swt) runs it on a real
 * {@link ProjectionViewer}. UI thread, except the model listener, which may be called from the
 * reconciler's thread and only schedules a send.
 */
final class FoldMirror implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(FoldMirror.class.getName());

    private final ProjectionViewer viewer;
    private final UiExecutor ui;
    /** Sends the folds to Neovim ({@code FoldsPort.setFoldsAsync} for this editor's buffer). */
    private final Sender sender;

    /**
     * Sends a fold list to Neovim with its number ({@code FoldsPort.setFoldsAsync}), and whether the
     * viewer folds now (projection on: an empty list then still makes zf the editor's); Neovim keeps the
     * number beside the folds and reports it with their state. {@code skipped} runs, on any thread,
     * when the list did not reach Neovim's window (its window showed another buffer, as with the
     * command-line window {@code q:} open). The folds named in {@code kept} keep Neovim's state (see
     * {@code agreed}).
     */
    @FunctionalInterface
    interface Sender {
        void send(long list, boolean folding, List<Fold> folds, FoldRegions.Kept kept, Runnable skipped);
    }
    /**
     * Opens folds in Neovim by their index in {@link #sent} ({@code FoldsPort.reopenFoldsAsync}): the
     * folds Neovim closed and Eclipse would not collapse; see "Folds Eclipse refuses" above.
     */
    private final Reopener reopener;

    /**
     * Opens folds in Neovim ({@code FoldsPort.reopenFoldsAsync}) and runs {@code done}, on any thread,
     * once that is no longer on its way: ran, skipped or failed.
     */
    @FunctionalInterface
    interface Reopener {
        void reopen(long list, List<Integer> indexes, Runnable done);
    }

    /**
     * Numbers for the fold lists sent, unique among every editor's mirror (one Neovim buffer can be
     * mirrored by one editor, then by the next one after a re-attach), so a report about one list is
     * never taken for another's.
     */
    private static final AtomicLong LISTS = new AtomicLong();
    /** True while sends must wait (Eclipse is typing in insert mode); see the class comment. */
    private final BooleanSupplier hold;
    /** A send was held; {@link #resume()} makes it. UI thread. */
    private boolean held;
    /**
     * A send after a push is held (Eclipse types: a push at a sync point, Ctrl-W in insert mode):
     * Neovim keeps the list whose folds the push moved until {@link #resume()}, so a report about
     * it, read through the moved marks, is dropped meanwhile ({@link #applyNeovimState}). Every
     * report from before the push reached the UI thread before the held send did, and was applied.
     * UI thread.
     */
    private boolean heldAfterPush;
    /**
     * Folds (indexes in {@link #sent}) whose reopen is on its way. Each key's report until it lands
     * asks to collapse them again, Eclipse ignores that again, and a second reopen would follow; one
     * queued behind a {@code zc} typed once the ruler has drawn the fold would undo that {@code zc}.
     * An index leaves the set in one place, when its reopen is done (ran, skipped or failed: the
     * {@link Reopener}'s {@code done}), so a reopen Neovim dropped never blocks a later one; the set
     * also empties when a new list is sent. UI thread.
     */
    private final Set<Integer> reopening = new HashSet<>();
    /**
     * Folds Eclipse ignored while sends were held (Eclipse typing): {@link #resume()} reopens them,
     * unless a whole send was held, which carries Eclipse's states anyway. UI thread.
     */
    private final Set<Integer> heldReopens = new TreeSet<>();

    /** The list last sent; Neovim reports folds by their index in it. */
    private List<Fold> sent = List.of();
    /**
     * The number {@link #sent} went to Neovim with; -1 before the first send. A fold report names the
     * list Neovim had when it read its folds, and one about another list is dropped: its indexes
     * point into that list. Example: a reconcile sends a new list while a key's report about the old
     * one is on its way; applied to the new list, index 2 could be another fold. UI thread.
     */
    private long list = -1;
    /**
     * The number of a list Neovim skipped ({@link Sender}'s {@code skipped}), while it is the newest;
     * -1 otherwise. Neovim then keeps the list before, and every report names that one and is
     * dropped: Eclipse would stop following {@code zc} and {@code zo}. So the first report about an
     * older list sends the folds again, once: by then Neovim's window shows the buffer again (a
     * report comes only from the attached editor's window). Only a skipped list is resent: a report
     * about an older list is also what a key's report read before the newest list landed looks
     * like, and that one needs no resend. Example: {@code 3dd} then {@code q:} in the Generic
     * Editor; its reconcile, a moment later, sends while {@code q:} is open; the first key after
     * {@code q:} closes sends again. Like every send, the resend keeps Neovim's states for the folds
     * Eclipse has not changed ({@link #agreed}): those are the user's, set while their reports were
     * dropped, and that first report may be the {@code zc} a resend with Eclipse's states would undo.
     * UI thread.
     */
    private long skippedList = -1;
    /**
     * The annotations a report about the newest list showed the same on both sides, with their
     * collapsed state then ({@link FoldRegions#agreedAfter}: not inside a closed fold Neovim
     * reported, and not a collapse Eclipse refused). A send marks a fold whose annotations are all
     * here and still have that state to keep Neovim's state ({@link Sender}): Eclipse has not
     * collapsed or expanded it since, so any change in Neovim's state since is the user's, from a
     * report Eclipse dropped. A fold sent with Eclipse's state leaves this map until the next
     * report, so a collapse then an expand in Eclipse, with no key between, is still Eclipse's. A
     * fold Eclipse changed (a click on the ruler, Collapse All), one with an annotation not here (new
     * from a reconcile, before the first report, hidden in Neovim) takes Eclipse's state. Example:
     * {@code zc} on a method while Eclipse reconciles; the reconcile's send names the method open,
     * the report of the {@code zc} names the list before and is dropped, and without this the send
     * would open the method again in Neovim. By identity, which follows a fold moved by typing; an
     * editor that hands an annotation to other lines (the Generic Editor's reconcile reuses them)
     * moves its collapsed state there too, as Eclipse does, and the kept state goes with it: the
     * agreed one, unless the user changed it in Neovim. UI thread.
     */
    private final Map<ProjectionAnnotation, Boolean> agreed = new IdentityHashMap<>();
    /**
     * Each annotation's collapsed state as Neovim last heard it: sent with Eclipse's state, or
     * applied from a report that showed it the same on both sides. An annotation whose state differs
     * now was collapsed or expanded by Eclipse since, and its send is on its way (scheduled for this
     * UI turn, or held while Eclipse types): a report read before Neovim got it leaves that fold
     * alone, or it would undo Eclipse's change. Example: a click on the ruler collapses a method
     * while a key's report, naming it open, waits in the UI queue ahead of the send. A fold kept at
     * a send keeps the entry it had, which matches {@link #agreed}. UI thread.
     */
    private final Map<ProjectionAnnotation, Boolean> told = new IdentityHashMap<>();
    /**
     * The annotations behind each sent fold, by index. Usually one; two annotations over the same
     * lines become one fold ({@link FoldRegions#forNeovim}) and are collapsed and expanded together.
     *
     * <p>Only a key, from Neovim's indexes to Eclipse's annotations: never a copy of their state. A
     * check reads that from the annotation at the moment it runs ({@code isCollapsed()}), and one
     * about every fold Eclipse shows walks the annotation model itself ({@link #handCommand}, the
     * hand folds in {@code outermostCollapsed}). An annotation the model dropped since the send (a
     * reconcile while Eclipse types holds the send back) stays here until the next one; Neovim's
     * report may still name it, and applying it to an annotation no longer shown changes nothing
     * Eclipse draws ({@code FoldMirrorTest.aFoldRemovedWhileItsSendIsHeldIsNotReopened}).
     */
    private List<List<ProjectionAnnotation>> annotationsByIndex = List.of();
    /**
     * True while Neovim's state is being applied: those model changes are not sent back. Written and
     * read on the UI thread only ({@link #onModelChanged} asks {@code ui.isUiThread()} first), so it
     * needs no {@code volatile}.
     */
    private boolean applyingNeovimState;
    /** A send is scheduled for this UI-thread turn. Any thread. */
    private volatile boolean sendScheduled;
    /**
     * A push of Eclipse's lines changed Neovim's buffer since the last send ({@link #afterPush}): the
     * next send carries Eclipse's states, none kept. Set on the session's thread, taken by the send.
     */
    private final AtomicBoolean pushedSinceSend = new AtomicBoolean();
    private volatile boolean closed;
    /** The model listened to; it changes when projection is turned off and on again. */
    private ProjectionAnnotationModel model;

    private final IAnnotationModelListener modelListener = this::onModelChanged;
    private final IProjectionListener projectionListener = new IProjectionListener() {
        @Override
        public void projectionEnabled() {
            listenToModel();
            scheduleSend();
        }

        @Override
        public void projectionDisabled() {
            listenToModel();
            scheduleSend();
        }
    };

    /** For tests: never held, and a collapse the editor ignores is not reported back. */
    FoldMirror(ProjectionViewer viewer, UiExecutor ui, Sender sender) {
        this(viewer, ui, sender, () -> false, (list, indexes, done) -> done.run());
    }

    FoldMirror(ProjectionViewer viewer, UiExecutor ui, Sender sender, BooleanSupplier hold,
            Reopener reopener) {
        this.viewer = viewer;
        this.ui = ui;
        this.sender = sender;
        this.hold = hold;
        this.reopener = reopener;
        viewer.addProjectionListener(projectionListener);
        listenToModel();
    }

    /** Listens to the viewer's current annotation model ({@code null} while projection is off). */
    private void listenToModel() {
        ProjectionAnnotationModel current = viewer.getProjectionAnnotationModel();
        if (current == model) {
            return;
        }
        if (model != null) {
            model.removeAnnotationModelListener(modelListener);
        }
        model = current;
        if (model != null) {
            model.addAnnotationModelListener(modelListener);
        }
    }

    /** Whether the viewer folds now: projection on and a model there. */
    private boolean folding() {
        return viewer.isProjectionMode() && viewer.getProjectionAnnotationModel() != null;
    }

    // ---- to Neovim ----

    /**
     * Sends every fold region and its state to Neovim now (an empty list when the viewer does not
     * fold). Called at attach, after the document push was queued, so that the lines exist in Neovim
     * when the folds arrive (both run in order on the session's input thread). UI thread.
     */
    void send() {
        if (closed) {
            return;
        }
        sendScheduled = false;
        if (hold.getAsBoolean()) {
            held = true;
            heldAfterPush |= pushedSinceSend.get();
            return;
        }
        held = false;
        heldAfterPush = false;
        boolean afterPush = pushedSinceSend.getAndSet(false); // after sendScheduled's reset: a later push sends again
        reopening.clear(); // the indexes named the old list
        heldReopens.clear();
        IDocument document = viewer.getDocument();
        if (!folding() || document == null) {
            sent = List.of();
            annotationsByIndex = List.of();
            agreed.clear();
            told.clear();
            sendNumbered(false, List.of(), FoldRegions.Kept.NONE);
            return;
        }
        // The lines of each annotation, and the annotations behind each range (see annotationsByIndex).
        List<Region> regions = new ArrayList<>();
        Map<String, List<ProjectionAnnotation>> byRange = new LinkedHashMap<>();
        for (Iterator<Annotation> it = model.getAnnotationIterator(); it.hasNext();) {
            if (!(it.next() instanceof ProjectionAnnotation annotation) || annotation.isMarkedDeleted()) {
                continue;
            }
            Position position = model.getPosition(annotation);
            Region region = regionOf(document, position, annotation.isCollapsed());
            if (region != null) {
                regions.add(region);
                byRange.computeIfAbsent(key(region.firstLine(), region.lastLine()), k -> new ArrayList<>())
                        .add(annotation);
            }
        }
        List<Fold> folds = FoldRegions.forNeovim(regions);
        List<List<ProjectionAnnotation>> annotations = new ArrayList<>(folds.size());
        // Each annotation's index in the list sent before: Neovim reads a kept state from that fold.
        Map<ProjectionAnnotation, Integer> before = new IdentityHashMap<>();
        for (int i = 0; i < annotationsByIndex.size(); i++) {
            for (ProjectionAnnotation annotation : annotationsByIndex.get(i)) {
                before.put(annotation, i);
            }
        }
        Map<Integer, Integer> keep = new HashMap<>();
        Set<ProjectionAnnotation> present = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < folds.size(); i++) {
            List<ProjectionAnnotation> behind = byRange.getOrDefault(key(folds.get(i).firstLine(), folds.get(i).lastLine()),
                    List.of());
            annotations.add(behind);
            present.addAll(behind);
            Integer was = behind.isEmpty() ? null : before.get(behind.get(0));
            // Kept only when the same annotations, all of them, made fold `was`: one fold split in
            // two would hand the merged fold's state to both.
            if (!afterPush && was != null && annotationsByIndex.get(was).size() == behind.size()
                    && behind.stream().allMatch(a -> was.equals(before.get(a))
                            && Boolean.valueOf(a.isCollapsed()).equals(agreed.get(a)))) {
                keep.put(i, was); // Eclipse has not changed it since both sides agreed
            } else {
                behind.forEach(agreed::remove); // Eclipse's state, sent: Eclipse's until the next report
                behind.forEach(a -> told.put(a, a.isCollapsed()));
            }
        }
        agreed.keySet().retainAll(present); // removed annotations never come back
        told.keySet().retainAll(present);
        sent = folds;
        annotationsByIndex = annotations;
        sendNumbered(true, folds, new FoldRegions.Kept(list, keep));
    }

    /** Sends {@code folds} under a new number, noting it if Neovim skips it. UI thread. */
    private void sendNumbered(boolean folding, List<Fold> folds, FoldRegions.Kept keep) {
        long number = LISTS.incrementAndGet();
        list = number;
        skippedList = -1;
        sender.send(number, folding, folds, keep, () -> ui.asyncExec(() -> {
            if (list == number) { // a newer list replaces it anyway
                skippedList = number;
            }
        }));
    }

    /** A 1-based line's text without its line break, or {@code null} outside the document. */
    private static String lineText(IDocument document, int line) {
        if (line < 1 || line > document.getNumberOfLines()) {
            return null;
        }
        try {
            int offset = document.getLineOffset(line - 1);
            String delimiter = document.getLineDelimiter(line - 1);
            return document.get(offset, document.getLineLength(line - 1) - (delimiter == null ? 0 : delimiter.length()));
        } catch (BadLocationException e) {
            return null;
        }
    }

    /**
     * The 1-based lines a fold's position covers, or {@code null} if it is gone or outside the
     * document. Eclipse's positions run from the start of the first line to the start of the line
     * after the last one (they include its line break), so the last line is the one holding the last
     * character: {@code "b\nc\nd\n"} at offset 2 covers lines 2 to 4.
     */
    static Region regionOf(IDocument document, Position position, boolean collapsed) {
        if (position == null || position.isDeleted() || position.getLength() <= 0) {
            return null;
        }
        try {
            int first = document.getLineOfOffset(position.getOffset());
            int last = document.getLineOfOffset(position.getOffset() + position.getLength() - 1);
            return new Region(first + 1, last + 1, collapsed);
        } catch (BadLocationException e) {
            return null;
        }
    }

    private static String key(int first, int last) {
        return first + ":" + last;
    }

    /**
     * A push of Eclipse's lines changed Neovim's buffer: sends the folds again, with Eclipse's states
     * (coalesced, as a change of the model is; held while Eclipse types, so the send at the end of
     * insert mode is this one). Any thread; the session calls it on its own, after the push.
     *
     * <p>Why again: Neovim moves its folds and their marks on a push in its own way. A line Eclipse
     * replaced at a fold's end shrinks the fold in Neovim (Eclipse's 4-7, Neovim's 4-6: the two hide
     * other lines), and one replaced at its start moves the fold's mark to the next line, so a
     * {@code zc} there is not reported. The editor may send nothing new after the edit: the Generic
     * Editor's folds move with the text, and JDT's when the regions stay. Example: Find/Replace on a
     * method's closing line.
     *
     * <p>Why Eclipse's states: Neovim's are read through the marks the push moved, and a closed fold
     * would read as open. Eclipse's are current: every report of Neovim's from before the push
     * reached the UI thread before this send (both hop there in the session's order), and one read
     * after the push names the list this send replaces, so it is dropped (while the send is held, by
     * {@link #heldAfterPush}). A reload (a plug-in's {@code :edit!}) changes the buffer in Neovim a
     * task before the session hears of it, so the report of the key that ran it comes first: the
     * unload drops the buffer's list number (folds/mirror.lua), and that report names none and is
     * dropped. The costs: until a report agrees again, a send keeps nothing, so a
     * {@code zc} typed while Eclipse reconciles right after the push may open again. A send already
     * waiting when the push came (a reconcile's) is this send: a {@code zc} reported between it
     * and the push is dropped with its list, and the fold stays open in both. And a {@code zc}
     * typed in insert mode after a sync point's push ({@code Ctrl-O zc}) is dropped and undone at
     * {@code Esc}.
     */
    void afterPush() {
        pushedSinceSend.set(true);
        scheduleSend();
    }

    /** Sends what was held while Eclipse typed, if anything ({@link #send()}). UI thread. */
    void resume() {
        if (closed) {
            return;
        }
        if (held) {
            send();
        } else if (!heldReopens.isEmpty() && !hold.getAsBoolean()) { // typing again (Esc, then i): wait
            List<Integer> indexes = List.copyOf(heldReopens);
            heldReopens.clear();
            reopen(indexes);
        }
    }

    /**
     * The model changed: unless the change is Neovim's own, send the folds again (coalesced).
     *
     * <p>Neovim's own changes are the ones {@link #applyNeovimState} makes, on the UI thread, while
     * {@link #applyingNeovimState} is set. The flag says nothing about other threads: JDT's folding
     * changes the model on the reconciler's thread, and a reconcile can land while the UI thread is
     * inside {@code applyNeovimState} (a {@code zc} right after typing a method). Dropping that
     * change would leave Neovim with the old fold list until the next reconcile, and the indexes it
     * reports would then point at the wrong annotations. So only a change on the UI thread is
     * skipped; any other one is sent.
     */
    private void onModelChanged(IAnnotationModel changed) {
        if (closed || (ui.isUiThread() && applyingNeovimState)) {
            return;
        }
        scheduleSend();
    }

    private void scheduleSend() {
        if (sendScheduled || closed) {
            return;
        }
        sendScheduled = true;
        ui.asyncExec(this::send);
    }

    // ---- from Neovim ----

    /**
     * Collapses and expands Eclipse's folds to match Neovim's (the outermost closed folds' indexes,
     * read after a key or a reopen). Folds inside a closed one keep Eclipse's state
     * ({@link FoldRegions#stateChange}). A report whose {@code reportedList} is not the number of the
     * list sent last ({@link #list}) is dropped, its indexes pointing into another list; when that
     * newest list was skipped by Neovim ({@code skippedList}), the folds are sent again, once. A fold
     * Eclipse collapsed or expanded since Neovim last heard its state keeps Eclipse's ({@link #told}).
     * Must run before the caret is moved, so that the caret lands on text that is shown. UI thread.
     */
    void applyNeovimState(long reportedList, List<Integer> closedInNeovim) {
        if (closed) {
            return;
        }
        // Before the checks below: a skipped empty list (folding turned off, or every fold gone,
        // while q: was open) must be sent again too, or Neovim keeps folds Eclipse no longer has.
        if (reportedList != list) { // another list's indexes: dropped
            if (skippedList == list) { // Neovim never got the newest list: once, send it again
                skippedList = -1;
                send();
            }
            return;
        }
        if (heldAfterPush) { // read through marks a push moved; the held send brings Eclipse's states
            return;
        }
        if (!folding() || sent.isEmpty()) {
            return;
        }
        List<Boolean> collapsed = new ArrayList<>(annotationsByIndex.size());
        for (List<ProjectionAnnotation> annotations : annotationsByIndex) {
            collapsed.add(annotations.stream().anyMatch(ProjectionAnnotation::isCollapsed));
        }
        FoldRegions.StateChange change = withoutEclipsesOwn(
                FoldRegions.stateChange(sent, collapsed, new HashSet<>(closedInNeovim)));
        if (change.isEmpty()) {
            agree(closedInNeovim);
            return;
        }
        applyingNeovimState = true;
        try {
            // Expand first: an outer fold opened by zo then shows its inner folds, collapsed after.
            for (int index : change.expand()) {
                annotationsByIndex.get(index).forEach(model::expand);
            }
            for (int index : change.collapse()) {
                annotationsByIndex.get(index).forEach(model::collapse);
            }
            collapseThroughThePaintGate(stillExpanded(change.collapse()));
        } catch (RuntimeException e) {
            LOG.log(Level.FINE, "applying Neovim's folds failed", e);
        } finally {
            applyingNeovimState = false;
        }
        agree(closedInNeovim);
        // Read back what Eclipse did. A collapse the editor ignored, even through its paint gate,
        // fired its model event inside this apply, taken as Neovim's own above, so nothing else would
        // tell Neovim: open those folds in Neovim, and only those (a resend of every fold would also
        // reset the folds hidden inside a closed one, which Neovim keeps as Vim does). While Eclipse
        // types, the folds Neovim has may lag the text, so the reopen waits for resume(), after the
        // typed text reached Neovim.
        List<Integer> refused = stillExpanded(change.collapse()).stream()
                .filter(index -> !reopening.contains(index)) // asked for already, on its way
                .toList();
        if (!refused.isEmpty()) {
            if (hold.getAsBoolean()) {
                heldReopens.addAll(refused);
            } else {
                reopen(refused);
            }
        }
    }

    /** {@code change} without the folds Eclipse changed since Neovim last heard them ({@link #told}). */
    private FoldRegions.StateChange withoutEclipsesOwn(FoldRegions.StateChange change) {
        return new FoldRegions.StateChange(
                change.collapse().stream().filter(i -> !changedByEclipse(i)).toList(),
                change.expand().stream().filter(i -> !changedByEclipse(i)).toList());
    }

    private boolean changedByEclipse(int index) {
        return annotationsByIndex.get(index).stream()
                .anyMatch(a -> told.containsKey(a) && told.get(a) != a.isCollapsed());
    }

    /**
     * Notes the folds the report about the newest list showed the same on both sides as agreed
     * ({@link #agreed}), read after it was applied, and forgets the others. UI thread.
     */
    private void agree(List<Integer> closedInNeovim) {
        List<Boolean> collapsed = new ArrayList<>(annotationsByIndex.size());
        for (List<ProjectionAnnotation> annotations : annotationsByIndex) {
            collapsed.add(annotations.stream().anyMatch(ProjectionAnnotation::isCollapsed));
        }
        Set<Integer> same = FoldRegions.agreedAfter(sent, collapsed, new HashSet<>(closedInNeovim));
        for (int i = 0; i < annotationsByIndex.size(); i++) {
            for (ProjectionAnnotation annotation : annotationsByIndex.get(i)) {
                if (same.contains(i)) {
                    agreed.put(annotation, annotation.isCollapsed());
                    told.put(annotation, annotation.isCollapsed());
                } else {
                    agreed.remove(annotation);
                }
            }
        }
    }

    /** The number the folds last sent went with ({@link Sender}); -1 before the first send. */
    long list() {
        return list;
    }

    private void reopen(List<Integer> indexes) {
        reopening.addAll(indexes);
        // A fold held while Eclipse typed and asked for since (a report that came after the Esc,
        // before resume ran) is on its way now: resume must not ask again.
        heldReopens.removeAll(indexes);
        long forList = list;
        // done comes after the reopen's own fold report was queued to the UI thread, so that report
        // is applied while the folds are still marked as on their way. An index of an older list
        // (a send came between) says nothing about the new one.
        reopener.reopen(forList, indexes, () -> ui.asyncExec(() -> {
            if (list == forList) {
                reopening.removeAll(indexes);
            }
        }));
    }

    /**
     * Collapses again the folds at {@code indexes}, which Eclipse has just refused, once their paint
     * gate is open ({@link FoldPaintGate}), the painted ones only: an editor that collapses a fold
     * only once its ruler drew it then collapses it now. A fold still refused (one line, or an editor
     * that refuses for another reason) is left to the read-back after the apply. Inside the apply, so the change is Neovim's
     * own (no echo). UI thread.
     */
    private void collapseThroughThePaintGate(List<Integer> indexes) {
        if (indexes.isEmpty()) {
            return;
        }
        List<FoldPaintGate.Fold> folds = new ArrayList<>();
        for (int index : indexes) {
            for (ProjectionAnnotation annotation : annotationsByIndex.get(index)) {
                folds.add(new FoldPaintGate.Fold(annotation, model.getPosition(annotation)));
            }
        }
        FoldPaintGate.open(viewer.getTextWidget(), viewer.getDocument(), folds)
                .forEach(fold -> model.collapse(fold.annotation()));
    }

    /** Of the folds at these indexes, the ones Eclipse shows expanded (none of their annotations collapsed). */
    private List<Integer> stillExpanded(List<Integer> toCollapse) {
        return toCollapse.stream()
                .filter(index -> annotationsByIndex.get(index).stream().noneMatch(ProjectionAnnotation::isCollapsed))
                .toList();
    }

    // ---- folds by hand ----

    /**
     * A fold made by hand ({@code zf}, {@code zF}, {@code :fold}; docs/design/FOLDING.md, 3.5): an
     * annotation of the plug-in's own beside the editor's, which {@code zd}, {@code zD} and
     * {@code zE} may delete. Its class is the mark: {@link HandFolds} deletes only folds made with it,
     * so a fold the editor made is never deleted, whatever the lines. The editor's reconciler leaves
     * an annotation it did not make alone (Java editor, Generic Editor, LSP4E), so it lasts until
     * {@code zd}, until its lines are deleted (its position is then deleted, and the next send leaves
     * it out), or until the editor closes; it is not saved, as Vim keeps manual folds only with
     * {@code :mkview}.
     */
    static final class HandFold extends ProjectionAnnotation {
    }

    /**
     * Carries out a fold command typed in Neovim ({@code zf}, {@code zd}, {@code zD}, {@code zE},
     * {@code :fold}) as {@link HandFolds} decides it over the folds the editor holds now: adds a
     * collapsed {@link HandFold}, or removes hand folds. The change reaches Neovim as any change of
     * the annotations does (a send), so Neovim's folds stay Eclipse's copy. Returns the decision, for
     * its message; {@code null} when the editor does not fold. Collapsing a new fold moves the caret
     * out of its lines: the caller runs this as from Neovim. UI thread.
     *
     * <p>Example: {@code zfj} on line 3, outside the editor's folds, adds a hand fold on lines 3-4,
     * collapsed; Neovim gets a list with that fold, closed.
     */
    HandFolds.Decision handCommand(HandFolds.Command command) {
        IDocument document = viewer.getDocument();
        if (closed || !folding() || document == null) {
            return null;
        }
        List<ProjectionAnnotation> annotations = new ArrayList<>();
        List<HandFolds.Fold> folds = new ArrayList<>();
        for (Iterator<Annotation> it = model.getAnnotationIterator(); it.hasNext();) {
            if (it.next() instanceof ProjectionAnnotation annotation && !annotation.isMarkedDeleted()) {
                Region region = regionOf(document, model.getPosition(annotation), annotation.isCollapsed());
                if (region != null) {
                    annotations.add(annotation);
                    folds.add(new HandFolds.Fold(region.firstLine(), region.lastLine(), region.collapsed(),
                            annotation instanceof HandFold));
                }
            }
        }
        if (HandFolds.stale(command, line -> lineText(document, line))) {
            return HandFolds.staleDecision(command);
        }
        HandFolds.Decision decision = HandFolds.decide(folds, command, document.getNumberOfLines());
        try {
            if (decision.creates()) {
                int start = document.getLineOffset(decision.createFirst() - 1);
                int end = decision.createLast() < document.getNumberOfLines()
                        ? document.getLineOffset(decision.createLast())
                        : document.getLength();
                // Added open, then collapsed: the collapse is the viewer's to apply (it hides the lines).
                // A plain ProjectionAnnotation always takes it; the paint gate is for the Generic
                // Editor's own annotations, which wait until the ruler drew them (FoldPaintGate).
                HandFold fold = new HandFold();
                model.addAnnotation(fold, new Position(start, end - start));
                model.collapse(fold);
            }
        } catch (BadLocationException e) {
            LOG.log(Level.FINE, "hand fold outside the document", e);
        }
        for (int index : decision.delete()) {
            if (annotations.get(index) instanceof HandFold fold) { // the class decides, again: never one of the editor's
                model.removeAnnotation(fold);
            }
        }
        return decision;
    }

    // ---- the caret ----

    /**
     * Where the caret goes for a document offset hidden in a collapsed fold that Neovim has closed
     * too: the start of that fold's caption line, so that Eclipse does not unfold what Neovim keeps
     * closed. Returns -1 when the offset is not inside a mirrored collapsed fold or a hand fold
     * (which the send after {@link #handCommand} closes in Neovim; then the caller reveals it, as
     * before folds were mirrored). Of nested collapsed folds, the outermost wins: it
     * is the one the widget shows.
     *
     * <p>Example: a collapsed position on lines 10-20 whose caption is line 14 (an
     * {@code IProjectionPosition} that names a caption line other than its first); Neovim's
     * cursor on line 12 (inside the closed fold) puts the caret at the start of line 14.
     */
    int captionOffset(int modelOffset) {
        return outermostCollapsed(modelOffset, FoldMirror::captionStart);
    }

    /**
     * Where the later end of a visual selection goes when it lies inside a closed fold: the start of
     * the line after that fold (the document's end when the fold is its last line), so that Eclipse's
     * selection takes in every line of the fold, as Neovim's does, and its commands (Toggle Comment,
     * Copy, Shift Right) act on them all. Returns -1 when the offset is not inside a mirrored
     * collapsed fold or a hand fold. Of nested collapsed folds, the outermost wins. The offset returned may itself be
     * hidden, the first line of the next collapsed fold (a Javadoc's {@code /**} line): the caller
     * shows it at that fold's caption, and Eclipse's selection still ends before the hidden line.
     *
     * <p>Example: {@code V} on line 4, then {@code jj} onto a closed method on lines 6-8. Neovim
     * selects lines 4-8; this gives the start of line 9, and Eclipse selects lines 4-8 too, the fold
     * still collapsed. The caret, at the selection's end, shows at the start of line 9.
     */
    int afterFoldOffset(int modelOffset) {
        return outermostCollapsed(modelOffset, FoldMirror::afterFold);
    }

    /**
     * {@code place} of the outermost mirrored collapsed fold that holds {@code modelOffset}, or -1.
     */
    private int outermostCollapsed(int modelOffset, Place place) {
        if (closed || !folding()) {
            return -1;
        }
        // The folds Neovim has, and the hand folds: one just made is collapsed here before the send
        // that closes it in Neovim, and Neovim's cursor may already be inside it (:3,5fold with the
        // cursor on line 4). Unfolding it for that cursor would undo the command.
        List<ProjectionAnnotation> candidates = new ArrayList<>();
        annotationsByIndex.forEach(candidates::addAll);
        for (Iterator<Annotation> it = model.getAnnotationIterator(); it.hasNext();) {
            if (it.next() instanceof HandFold fold) {
                candidates.add(fold);
            }
        }
        IDocument document = viewer.getDocument();
        int best = -1;
        int bestLength = -1;
        for (ProjectionAnnotation annotation : candidates) {
            Position position = model.getPosition(annotation);
            if (!annotation.isCollapsed() || position == null || position.isDeleted()
                    || modelOffset < position.getOffset() || modelOffset >= position.getOffset() + position.getLength()) {
                continue;
            }
            if (position.getLength() > bestLength) {
                bestLength = position.getLength();
                best = place.of(document, position);
            }
        }
        return best;
    }

    /** A place in or after a collapsed fold, as a document offset. */
    @FunctionalInterface
    private interface Place {
        int of(IDocument document, Position position);
    }

    /**
     * The start of the line after a collapsed position's last line, or the document's end when there
     * is none. Eclipse's positions end at the next line's start already; one that ends inside a line
     * is taken to its line's end.
     */
    private static int afterFold(IDocument document, Position position) {
        int end = position.getOffset() + position.getLength();
        if (document == null) {
            return end;
        }
        try {
            if (end >= document.getLength()) {
                return document.getLength();
            }
            int lastLine = document.getLineOfOffset(Math.max(position.getOffset(), end - 1));
            return lastLine + 1 < document.getNumberOfLines() ? document.getLineOffset(lastLine + 1) : document.getLength();
        } catch (BadLocationException e) {
            return Math.min(end, document.getLength());
        }
    }

    /** The start of a collapsed position's caption line. */
    private static int captionStart(IDocument document, Position position) {
        if (position instanceof IProjectionPosition projection && document != null) {
            try {
                int caption = position.getOffset() + projection.computeCaptionOffset(document);
                return document.getLineOffset(document.getLineOfOffset(caption));
            } catch (BadLocationException e) {
                // fall back to the first line
            }
        }
        return position.getOffset();
    }

    /** For tests: the list last sent. */
    List<Fold> sentFolds() {
        return sent;
    }

    @Override
    public void close() {
        closed = true;
        viewer.removeProjectionListener(projectionListener);
        if (model != null) {
            model.removeAnnotationModelListener(modelListener);
            model = null;
        }
    }
}
