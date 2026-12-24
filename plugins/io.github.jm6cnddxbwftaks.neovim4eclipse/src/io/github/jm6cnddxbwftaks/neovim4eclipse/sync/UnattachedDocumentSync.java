// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferChange;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBufferPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineTextUtil;

/**
 * Keeps an Eclipse document in step with its Neovim buffer while the document is <em>not</em>
 * attached; {@link BufferSynchronizer} does it for the attached one. The editor keeps one per
 * document that has a buffer, for as long as an editor shows the document.
 *
 * <p>Both ways, so that {@code :bufdo %s/old/new/g} reaches every open file and a rename refactoring
 * reaches every buffer:
 * <ul>
 *   <li><b>Neovim to Eclipse:</b> each line event of the buffer is applied to the document on the UI
 *       thread. The editor then shows the change and is dirty; Save All (or {@code :wa}) saves it.</li>
 *   <li><b>Eclipse to Neovim:</b> every change Eclipse makes to the document is pushed to the buffer
 *       (only the lines that differ), several in a row as one push. Without it, Neovim's next edit of
 *       the buffer would be applied at stale line numbers.</li>
 * </ul>
 *
 * <h2>Attached or not</h2>
 * While the document is attached ({@link #attach}), its {@link BufferSynchronizer} pushes
 * Eclipse's changes (it knows when insert mode owns the typing), so this one does not. When the
 * document is detached, one push makes sure the buffer is left equal to the document: an editor
 * left in insert mode, say, has typed text Neovim has not seen. Neovim's events are routed by the
 * session, which sends only those of buffers it does not consider attached; they are applied in
 * order, also in an editor just come back to whose attach has not run yet ("When both change it" has
 * the exceptions).
 *
 * <h2>Why {@code asyncExec}, not {@code syncExec}</h2>
 * {@link BufferSynchronizer} applies Neovim's changes with {@code syncExec}: the next key must see
 * the document already changed. Nothing types into a document that is not attached, so here the RPC
 * thread does not wait. Waiting would also hold up the {@code BufEnter} notifications behind the
 * change: {@code :bufdo} would then be followed into every editor instead of only the last one.
 * The UI thread's queue keeps the changes in Neovim's order.
 *
 * <h2>When both change it</h2>
 * Eclipse and Neovim changing the same document at the same moment is a race neither side can see
 * coming; the changes are applied in the order they arrive. A Neovim change that no longer fits the
 * document (it replaces lines the document does not have any more) is logged and replaced by a push
 * of Eclipse's text, so that the two agree again. A change that still fits is applied as it is, unless
 * the push of Eclipse's change is held while Neovim waits for a key: its line numbers are old then, and
 * the push restores Neovim.
 *
 * <p>A push sends the text as it was when the push read it, so it writes over a change Neovim makes
 * between that and its arrival: the document gets the change, and Neovim lost it. Example: a refactoring
 * changes line 1 of a background file in the same few milliseconds in which a Neovim plug-in changes line
 * 3. So a push during which a change came, or that was not answered in time, is followed by another ({@link #pushAgain}).
 *
 * <p>A macro's change is not applied beside an Eclipse change Neovim lacks: the macro may have played
 * for seconds, or waited for a key, so this is no moment's race. Example: a macro's {@code jdd} is held
 * back while it waits for a key, Eclipse puts a line on top, and the user switches editors. Neovim's
 * line 2 is the document's line 3 then. Eclipse's text stays, Neovim gets it, and the macro can be run
 * again. (The attached editor moves the macro's lines past Eclipse's, {@code util/UnpushedEdits}; what
 * it recorded for that ends with it.)
 */
public final class UnattachedDocumentSync implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(UnattachedDocumentSync.class.getName());

    private final IDocument document;
    private final DocumentBuffer buffer;
    private final DocumentBufferPort session;
    private final UiExecutor ui;
    private final Consumer<BufferChange> neovimListener = this::onNeovimChange;
    private final IDocumentListener documentListener = new IDocumentListener() {
        @Override
        public void documentAboutToBeChanged(DocumentEvent event) {
        }

        @Override
        public void documentChanged(DocumentEvent event) {
            onEclipseChange();
        }
    };
    /** Written on the UI thread. */
    private volatile boolean attached;
    /** UI thread only. A change from Neovim is being written into the document: not to be pushed back. */
    private boolean applyingNeovim;
    /**
     * Neovim's lines the document shows as more than one, until the push reads the document. Example:
     * {@code :bufdo s/^/\=nr2char(13)/} sends a change per line before the push runs, each with
     * Neovim's line numbers (see {@link SplitLines}). UI thread only.
     */
    private final SplitLines splitLines = new SplitLines();
    /** A push is queued on the input thread and has not read the document yet. */
    private final AtomicBoolean pushPending = new AtomicBoolean(false);
    /** {@link #pushAgain} is queued and has not run yet: one is enough, however many pushes ask for it. */
    private final AtomicBoolean pushAgainPending = new AtomicBoolean(false);
    /**
     * How many pushes in a row may go unanswered (each waits five seconds) before none follows by itself. A
     * Neovim that hangs for good must not be asked for ever: each one holds up the keys, and is logged.
     */
    private static final int UNANSWERED_PUSHES = 5;
    /** The pushes in a row that Neovim did not answer in time. Input thread only. */
    private int unansweredPushes;
    /** A change of Neovim's came, and is in the UI thread's queue, since the last push began. */
    private volatile boolean changedSincePush;
    private volatile boolean closed;
    /** The sync of the document this one's buffer moved to ({@link #moveTo}), or {@code null}. Set on the UI thread. */
    private volatile UnattachedDocumentSync movedTo;
    /** Neovim's changes kept back since {@link #hold}, in order, or {@code null}. UI thread only. */
    private List<Runnable> held;
    /** What the editor knows of Neovim's text as it lets go of the document ({@link BufferSynchronizer#neovimText}). */
    public enum NeovimText {
        /** Neovim has every change Eclipse made. */
        CURRENT,
        /** Neovim lacks a change of Eclipse's, or may lack one, or counts its lines otherwise ({@link SplitLines}). */
        BEHIND,
        /**
         * The editor never came to follow Neovim: it was left before its attach ran, which is held while
         * a macro waits for a key. What was known before still holds.
         */
        NOT_FOLLOWED
    }

    /**
     * How many changes were made to the document that Neovim may lack, counted as they come: Eclipse's, and
     * while the document is attached every one, until {@link #detach} says what Neovim has. Not the same as
     * {@link #pushedEdits}: Neovim lacks some. Written on the UI thread.
     */
    private volatile long eclipseEdits;
    /** What {@link #eclipseEdits} was as the last push that succeeded read the document. */
    private volatile long pushedEdits;
    /**
     * A change of Neovim's was dropped, so its line numbers are not the document's until a push has read
     * the document: the changes after it are dropped too. UI thread only.
     */
    private boolean droppedOne;

    /** @param ui the UI thread, where the document is read and changed ({@code SwtUiExecutor} in the editor) */
    public UnattachedDocumentSync(IDocument document, DocumentBuffer buffer, DocumentBufferPort session,
            UiExecutor ui) {
        this.document = document;
        this.buffer = buffer;
        this.session = session;
        this.ui = ui;
    }

    /** Starts listening to both sides. UI thread. */
    public void start() {
        session.addUnattachedChangeListener(buffer, neovimListener);
        document.addDocumentListener(documentListener);
    }

    /**
     * The buffer's text is {@code fresh}'s from now on: the file was renamed, moved or saved under another
     * name, and Eclipse gave its editor a new document. This object closes, and the returned one goes on in
     * its place. What was on its way to the old document goes to the new one, or it would reach neither.
     * Example: Neovim is busy, and the user types {@code x} in a.txt, goes to b.txt and renames a.txt. The
     * {@code x} was Neovim's alone then, and Eclipse's text took it back. For a document in the background.
     * UI thread.
     */
    public UnattachedDocumentSync moveTo(IDocument fresh) {
        UnattachedDocumentSync next = new UnattachedDocumentSync(fresh, buffer, session, ui);
        next.start(); // before this one stops listening: no change of Neovim's falls between
        close(); // a push of its own that waits does nothing now
        movedTo = next;
        if (neovimLacksAChange()) {
            next.eclipseEdits++;
        }
        // Neovim counts its lines otherwise until a push: so does it for the new document.
        next.droppedOne = droppedOne || !splitLines.isEmpty();
        applyHeld();
        next.pushSoon(); // always: in the place of one of this object's, which may be under way
        return next;
    }

    /**
     * The editor shows another document from now on, and it is not known yet whether the buffer moves there
     * ({@link #moveTo}) or stays: Neovim's changes are kept until one of that and {@link #resume}. Applied
     * now, one would be in the old document only. Nothing for an attached document. UI thread.
     */
    public void hold() {
        if (!attached && !closed && held == null) {
            held = new ArrayList<>();
        }
    }

    /** Ends {@link #hold}: the buffer is still this document's. Nothing after {@link #moveTo}. UI thread. */
    public void resume() {
        if (applyHeld()) {
            pushSoon(); // one made meanwhile read the document without them
        }
    }

    /** Applies what {@link #hold} kept, if anything, and keeps no more. UI thread. */
    private boolean applyHeld() {
        List<Runnable> changes = held;
        held = null;
        if (changes == null || changes.isEmpty()) {
            return false;
        }
        changes.forEach(Runnable::run);
        return true;
    }

    /** The sync that carries the buffer's text now: this one, or the last it moved to. Any thread. */
    private UnattachedDocumentSync current() {
        UnattachedDocumentSync sync = this;
        for (UnattachedDocumentSync next = movedTo; next != null; next = next.movedTo) {
            sync = next;
        }
        return sync;
    }

    /** The document is attached now: its {@link BufferSynchronizer} pushes Eclipse's changes. UI thread. */
    public void attach() {
        attached = true;
        session.setEditorMirrors(buffer, true);
    }

    /**
     * The document is not attached any more: this object pushes it once, and from now on Eclipse's
     * changes. Nothing to do if that is so already. UI thread.
     *
     * @param neovim what Neovim has of the changes made meanwhile
     */
    public void detach(NeovimText neovim) {
        if (!attached) {
            return;
        }
        attached = false;
        if (neovim == NeovimText.CURRENT) {
            pushedEdits = eclipseEdits;
        } else if (neovim == NeovimText.BEHIND) {
            eclipseEdits++; // also if none was made: a push that failed left Neovim without the text
        }
        session.setEditorMirrors(buffer, false); // after the counts: Neovim's changes come here from now on
        pushSoon();
    }

    /**
     * Applies a change that was on its way to the document's {@link BufferSynchronizer} as that closed.
     * Not if Neovim lacks a change of Eclipse's: the synchronizer's record that would find the lines is
     * gone. A push follows either way, since the one {@link #detach} queued may have read the document
     * before this. Any thread.
     */
    void takeOver(BufferChange change) {
        boolean outOfStep = neovimLacksAChange(); // here and as it is applied: see onNeovimChange
        Runnable work = () -> {
            apply(change, outOfStep || neovimLacksAChange());
            current().pushSoon();
        };
        if (ui.isUiThread()) {
            work.run(); // at once: before the detach's push reads the document, if it can be
        } else if (ui.isAvailable()) {
            ui.asyncExec(work);
        }
    }

    /** Whether Eclipse changed the document and Neovim is not known to have that change. */
    private boolean neovimLacksAChange() {
        return eclipseEdits != pushedEdits;
    }

    // ---- Neovim to Eclipse ----

    /** On the RPC thread. */
    private void onNeovimChange(BufferChange change) {
        if (!ui.isAvailable()) {
            return;
        }
        // Asked here, at the change's place among Neovim's messages: a push it has not answered yet was
        // not in the text when the change was made. And again in apply, on the thread Eclipse changes the
        // document on, so that no change of Eclipse's falls between.
        boolean macro = change.asLines() != null;
        boolean outOfStep = neovimLacksAChange() && (macro || session.isHoldingDocumentWork());
        ui.asyncExec(() -> apply(change, outOfStep || (macro && neovimLacksAChange())));
        // After the change is queued, not before: the push that follows this then reads a document with it.
        changedSincePush = true;
    }

    /** @param outOfStep its line numbers are from before a change of Eclipse's: the push restores Neovim */
    private void apply(BufferChange change, boolean outOfStep) {
        if (held != null) {
            held.add(() -> apply(change, outOfStep));
            return;
        }
        if (closed) {
            if (movedTo != null) {
                // Dropped there too if this document would have dropped it, or counted its lines otherwise.
                movedTo.apply(change, outOfStep || droppedOne || !splitLines.isEmpty());
            }
            return;
        }
        if (outOfStep || droppedOne) {
            LOG.fine(() -> "Eclipse changed " + describe() + " too, and Neovim gets its text: " + change);
            droppedOne = true;
            pushSoon();
            return;
        }
        int first = splitLines.eclipseLine(change.firstLine());
        int last = change.lastLine() < 0 ? -1 : splitLines.eclipseLine(change.lastLine());
        if (last > neovimLineCount(document, FinalNewlines.of(document))) {
            // LineRangeEdit would clamp the range to the end of the document and apply it there.
            LOG.warning("Neovim's change of " + describe() + " does not fit the document (did Eclipse change it "
                    + "at the same time?); Neovim gets Eclipse's text instead: " + change);
            pushSoon();
            return;
        }
        applyingNeovim = true;
        try {
            boolean finalNewline = FinalNewlines.of(document);
            String delimiter = BufferSynchronizer.lineDelimiter(document);
            Edit edit;
            int linesBefore = document.getNumberOfLines();
            int eclipseSpan; // how many document lines Neovim's new lines take, before the edit
            if (last < 0) {
                edit = BufferSynchronizer.fullBufferEdit(document, change.newLines(), finalNewline);
                splitLines.replacedAll(change.newLines(), delimiter);
                eclipseSpan = neovimLineCount(document, finalNewline);
            } else {
                edit = BufferSynchronizer.rangeEdit(document,
                        new BufferChange(first, last, change.newLines()), finalNewline);
                splitLines.replaced(change.firstLine(), change.lastLine(), change.newLines(), delimiter);
                eclipseSpan = last - first;
            }
            if (edit != null) {
                UndoSteps.beforeChangeOnItsOwn(document); // see UndoSteps: Ctrl+Z back to the save clears the marker
                document.replace(edit.offset(), edit.length(), edit.text());
            }
            // The lines the new text takes now, as the document counts them (SplitLines.correct), as
            // BufferSynchronizer does. Example: :bufdo s/$/\=nr2char(13)/ makes Neovim's "alpha\r",
            // which SplitLines alone may count other than the document does ("\r" typed before the
            // document's "\n" is two lines there); the next change before the push would then land
            // a line off.
            splitLines.correct(last < 0 ? 0 : change.firstLine(), change.newLines().size(),
                    eclipseSpan + document.getNumberOfLines() - linesBefore);
            if (!splitLines.isEmpty()) {
                // Eclipse split a line of Neovim's at a "\r" (see SplitLines): Neovim gets the split
                // lines, or its line numbers stay off by one below it.
                pushSoon();
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not apply Neovim's change of " + describe() + "; Neovim gets Eclipse's "
                    + "text instead: " + change, e);
            pushSoon();
        } finally {
            applyingNeovim = false;
        }
    }

    /**
     * How many lines Neovim's buffer would have for this text: Neovim has no empty line after a final
     * line break, JFace counts one. Example: {@code "a\nb\n"} is 3 JFace lines, 2 Neovim lines; but
     * 3 Neovim lines when {@code finalNewline} is false (the last one empty, see {@code LineTextUtil}).
     */
    static int neovimLineCount(IDocument document, boolean finalNewline) {
        int lines = document.getNumberOfLines();
        return finalNewline && LineTextUtil.endsWithLineBreak(document.get()) ? lines - 1 : lines;
    }

    // ---- Eclipse to Neovim ----

    /** On the UI thread (the document's listener). */
    private void onEclipseChange() {
        if (applyingNeovim || closed) {
            return;
        }
        eclipseEdits++; // while attached too: an editor just come back to does not follow Neovim yet
        if (!attached) {
            pushSoon();
        }
    }

    /**
     * Queues one push on the input thread, unless one is queued already: it reads the document when
     * it runs, so it includes this change too (a refactoring makes many in a row).
     */
    private void pushSoon() {
        if (closed || !pushPending.compareAndSet(false, true)) {
            return;
        }
        session.runAsync("push " + describe() + " to its buffer", () -> {
            pushPending.set(false); // before reading: a change from now on queues another push
            push();
        });
    }

    /**
     * Pushes the document at once if Neovim lacks a change of Eclipse's: in the place of a push of the
     * document's {@link BufferSynchronizer} that comes to run after that closed. The one {@link #detach}
     * queued runs behind the keys typed before the switch, which are for the text this one brings.
     * Blocking RPC: input thread.
     */
    void pushNow() {
        UnattachedDocumentSync sync = current();
        if (sync.neovimLacksAChange()) {
            sync.push();
        }
    }

    /** Makes the buffer equal to the document. Blocking RPC: input thread. */
    private void push() {
        if (closed) {
            return;
        }
        changedSincePush = false; // before reading: a change from now on may not be in the text
        Snapshot snapshot = documentOnUi();
        if (snapshot == null) {
            return;
        }
        try {
            if (session.setDocumentBufferLines(buffer, snapshot.lines())) {
                pushedEdits = snapshot.edits();
                // The buffer equals the document at this stamp: the next attach can skip its push.
                buffer.markInSyncAt(snapshot.stamp());
                // Neovim's messages come in order: a change made before the push arrived was heard before its
                // answer. (A macro's come as it ends; the push waits behind the key that plays it.)
                if (changedSincePush) {
                    pushAgain();
                }
            }
            unansweredPushes = 0;
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not push " + describe() + " to Neovim", e);
            if (e instanceof TimeoutException && ++unansweredPushes < UNANSWERED_PUSHES) {
                pushAgain(); // Neovim is busy, and gets this one later: maybe over a change of its own
            }
        }
    }

    /**
     * Queues another push, behind the keys queued by now, since a change of Neovim's may have come between
     * the last one's reading of the document and its arrival. Also after a push that a busy Neovim did not
     * answer in time, which arrives all the same, later. Neovim writes nothing if the two agree. Not once
     * the document is attached: the attach has pushed it, the change included, and this one would run
     * behind the keys typed since, with text of an insert that Neovim gets at its end.
     */
    private void pushAgain() {
        if (!pushAgainPending.compareAndSet(false, true)) {
            return;
        }
        session.runAsync("push " + describe() + " to its buffer again", () -> {
            pushAgainPending.set(false); // before the push, which may ask for one more
            if (!attached) {
                push();
            }
        });
    }

    /** The document's lines, its modification stamp and {@link #eclipseEdits}, read together. */
    private record Snapshot(List<String> lines, long stamp, long edits) {
    }

    /** The document's lines and stamp, read on the UI thread (see {@link BufferSynchronizer#pushDocumentToNeovim}). */
    private Snapshot documentOnUi() {
        if (ui.isUiThread()) {
            return snapshot();
        }
        if (!ui.isAvailable()) {
            return null;
        }
        List<Snapshot> taken = new ArrayList<>(1);
        ui.syncExec(() -> {
            if (!closed) {
                taken.add(snapshot());
            }
        });
        return taken.isEmpty() ? null : taken.get(0);
    }

    private Snapshot snapshot() {
        splitLines.clear(); // Neovim gets the document's lines, split as Eclipse splits them
        droppedOne = false;
        return new Snapshot(FinalNewlines.linesToPush(document), BufferSynchronizer.stampOf(document), eclipseEdits);
    }

    private String describe() {
        return buffer.name().isEmpty() ? "buffer " + buffer.bufnr() : buffer.name();
    }

    /** Stops listening to both sides (the document's last editor closed, or Neovim was restarted). */
    @Override
    public void close() {
        closed = true;
        session.removeUnattachedChangeListener(buffer, neovimListener);
        document.removeDocumentListener(documentListener);
    }
}
