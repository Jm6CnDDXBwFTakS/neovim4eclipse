// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferChange;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBufferPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.LateAnswerException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.UnpushedEdits;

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
 * coming; the changes are applied in the order they arrive, each to the lines it was made to. Example: a
 * refactoring puts an {@code import} on top of a background file as a plug-in's timer changes Neovim's
 * line 3. Neovim has not got the import yet, so its line 3 is the document's line 4
 * ({@link UnpushedEdits}, as in {@link BufferSynchronizer}).
 *
 * <p>Neovim's change is dropped where it has no such place: it reaches into the lines Eclipse edited, or it
 * is Neovim's whole text beside an edit of Eclipse's. Once one is dropped Neovim's line numbers say nothing,
 * so the later ones are dropped too, until Neovim has Eclipse's text from the push that follows. So neither
 * side is left with a line that the other lacks, and no line of Eclipse's is replaced by another's. Dropped
 * as well, as in the attached editor: a change while the push is held because Neovim waits for a key.
 *
 * <p>From a push's reading of the document to Neovim's answer there are two texts that a change can be of:
 * the one before the push and the one it brings. One that comes before the answer is of the first
 * ({@link Write}). Neovim may answer after the push gave up waiting (a plug-in's handler waits in it): until then its text is still the
 * first, and from then on the one that push brought ({@link #lateWrites}).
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
 * again.
 */
public final class UnattachedDocumentSync implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(UnattachedDocumentSync.class.getName());

    private final IDocument document;
    private final DocumentBuffer buffer;
    private final DocumentBufferPort session;
    private final UiExecutor ui;
    private final Consumer<BufferChange> neovimListener = this::onNeovimChange;
    private final Consumer<String> delimiterWatcher = this::sendFileFormat;
    private final IDocumentListener documentListener = new IDocumentListener() {
        @Override
        public void documentAboutToBeChanged(DocumentEvent event) {
            LineDelimiters.keep(document);
            if (!applyingNeovim && !closed) {
                neovimHasEdit = splitLines.isEmpty() && LineDelimiters.onlyEndsALineAnew(document, event);
                eclipseEdit = EditedLines.ofDifference(document, event.getOffset(), event.getLength(), event.getText());
                if (!attached) { // else its editor's synchronizer does this
                    FinalNewlines.beforeEclipseEdit(document, event);
                }
            }
        }

        @Override
        public void documentChanged(DocumentEvent event) {
            if (!applyingNeovim && !closed && !attached) {
                LineDelimiters.editedByEclipse(document, neovimHasEdit);
                neovimHasEdit &= !FinalNewlines.afterEclipseEdit(document, event);
            }
            if (applyingNeovim || !neovimHasEdit) {
                onEclipseChange();
            }
        }
    };
    /** The edit {@link #documentListener} is told of changes nothing Neovim has ({@link LineDelimiters#onlyEndsALineAnew}). */
    private boolean neovimHasEdit;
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
     * plug-in's handler that waits in each must not be asked for ever: each one holds up the keys, and is logged.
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
    /** The edit {@link #documentListener} is told of, measured before it; {@code null} if it changes nothing. */
    private EditedLines eclipseEdit;
    /**
     * Eclipse's edits since a push last read the document: where Neovim's lines are in it, once Neovim has
     * that push. While the document is attached and its editor follows Neovim this means nothing, since
     * Neovim's changes come through the editor's {@link BufferSynchronizer}; {@link #detach} sets it again.
     * UI thread only.
     */
    private UnpushedEdits unpushed = new UnpushedEdits();
    /** The push on its way, or {@code null}. UI thread only. */
    private Write onItsWay;
    /**
     * The pushes Neovim did not answer in time, in the order they were sent: it carries them out
     * later. Example: a plug-in is told of each push, waits for six seconds and then changes line 1 itself.
     * The push waits for five. Without this record Neovim's line numbers were unknown after the late answer,
     * so the plug-in's change was dropped and the text pushed again, which set the plug-in to work again.
     * UI thread only.
     */
    private final List<Write> lateWrites = new ArrayList<>();
    /** A push came to run during {@link #hold}, and read nothing: {@link #resume} makes up for it. UI thread only. */
    private boolean pushSkipped;

    /**
     * A push that has read the document and whose write Neovim has not answered. Neovim's answers and changes
     * come in one order, and both are handed to the UI thread in it. So as long as this object is there, a
     * change being applied is from before the write: of the text Neovim had until then. UI thread only.
     */
    private static final class Write {
        /** Where the lines of that earlier text are in the document: {@link #unpushed} again if the push fails. */
        private UnpushedEdits before;
        /**
         * Once the push gave up waiting: where the lines of the text it brings are, for when Neovim has it
         * after all. {@code null} until then: {@link #unpushed} is that.
         */
        private UnpushedEdits after;
        /** {@link UnattachedDocumentSync#written} was told of the answer. */
        private boolean answered;

        Write(UnpushedEdits before) {
            this.before = before;
        }
    }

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
        LineDelimiters.watch(document, delimiterWatcher);
    }

    /** Neovim's {@code 'fileformat'} says how the document's lines end, attached or not. UI thread. */
    private void sendFileFormat(String delimiter) {
        session.setFileFormat(buffer, LineEndings.Format.of(delimiter));
    }

    /**
     * {@code 'fileformat'} was set in Neovim ({@code :set ff=dos}), attached or not: the document's lines all
     * get that ending ({@link LineDelimiters#convert}). A change of Eclipse's to its document like any other:
     * the editor is dirty, Eclipse's Undo takes it back, and Neovim hears nothing new, its lines being the
     * same. Then Neovim is told what the document has, whatever became of it, since setting the option marked
     * its buffer modified. UI thread.
     */
    public void setFileFormat(LineEndings.Format format) {
        UnattachedDocumentSync sync = current();
        if (sync.closed) {
            return;
        }
        if (sync.held != null) {
            sync.held.add(() -> setFileFormat(format)); // in its place among Neovim's changes, for the document they go to
            return;
        }
        try {
            LineDelimiters.convert(sync.document, format.delimiter());
        } catch (BadLocationException | RuntimeException e) {
            LOG.log(Level.WARNING, "Could not convert the line endings of " + describe(), e);
        }
        sync.sendFileFormat(LineDelimiters.of(sync.document));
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
        // Neovim counts its lines as it did. The new document may be the file as saved, and get the unsaved
        // text a moment later: what differs from the old one is an edit, too.
        next.unpushed = unpushed.copy();
        next.onItsWay = onItsWay;
        if (!splitLines.isEmpty()) {
            next.unpushed.neovimUnknown(); // it counts the lines otherwise, as snapshot() has it for a push
            next.neovimTextUnknown();
        }
        next.record(EditedLines.ofDifference(document, 0, document.getLength(), fresh.get()));
        applyHeld();
        next.pushSoon(); // always: in the place of one of this object's, which may be under way
        return next;
    }

    /**
     * The editor shows another document from now on, and it is not known yet whether the buffer moves there
     * ({@link #moveTo}) or stays: Neovim's changes are kept until one of that and {@link #resume}. Applied
     * now, one would be in the old document only. No push reads the document meanwhile: it would lack them.
     * Nothing for an attached document. UI thread.
     */
    public void hold() {
        if (!attached && !closed && held == null) {
            held = new ArrayList<>();
        }
    }

    /** Ends {@link #hold}: the buffer is still this document's. Nothing after {@link #moveTo}. UI thread. */
    public void resume() {
        if (applyHeld() | pushSkipped) {
            pushSkipped = false;
            pushSoon();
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
    @SuppressWarnings("resource") // borrowed, not opened here: whoever holds the sync closes it
    private UnattachedDocumentSync current() {
        UnattachedDocumentSync sync = this;
        for (UnattachedDocumentSync next = movedTo; next != null; next = next.movedTo) {
            sync = next;
        }
        return sync;
    }

    /** How often {@link #open()} asks in all for a buffer a plug-in's handler holds up. */
    private static final int LATE_OPENS = 3;

    /**
     * Gives a new Neovim this document while its editor is in the background: makes its buffer, in no
     * window, and pushes the text, unsaved changes included. For the editors that were open when Neovim
     * was restarted. Without it Neovim takes such a file for one no editor shows: it reads the file from
     * disk, and writes it itself. Example: a.txt has unsaved changes, Neovim is restarted from b.txt, and
     * {@code :cfdo %s/foo/BAR/ | update} runs over both files. a.txt on disk had the substitution without the
     * unsaved changes, and its editor the changes without the substitution.
     *
     * <p>The text is read as the push runs, so a change Eclipse makes meanwhile is in it. A plug-in's
     * handler that waits as the buffer is made ({@link LateAnswerException}) is waited for off this thread.
     * An editor that comes to the front first makes and fills the buffer itself; this finds it there. Any
     * thread; returns at once.
     */
    public void open() {
        open(LATE_OPENS);
    }

    private void open(int tries) {
        session.runAsync("open " + describe() + " in the background", () -> {
            UnattachedDocumentSync sync = current(); // the file may have been renamed meanwhile
            if (sync.closed) {
                return; // its editor closed: no buffer for it
            }
            try {
                session.openDocumentBuffer(buffer);
            } catch (LateAnswerException e) {
                LOG.log(Level.WARNING, "A Neovim plug-in waits as " + describe() + " is opened in the background", e);
                if (tries > 1) {
                    e.whenAnswered(() -> open(tries - 1));
                }
                return;
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Could not open " + describe() + " in Neovim; its editor does when it is shown", e);
                return;
            }
            if (!sync.attached) {
                sync.push();
            }
        });
    }

    /** The document is attached now: its {@link BufferSynchronizer} pushes Eclipse's changes. UI thread. */
    public void attach() {
        attached = true;
        session.setEditorMirrors(buffer, true);
    }

    /** {@link #detach(NeovimText, UnpushedEdits)} by an editor that has no record of its edits (any more). */
    public void detach(NeovimText neovim) {
        UnpushedEdits edits = new UnpushedEdits();
        edits.neovimUnknown();
        detach(neovim, edits);
    }

    /**
     * The document is not attached any more: this object pushes it once, and from now on Eclipse's
     * changes. Nothing to do if that is so already. UI thread.
     *
     * @param neovim what Neovim has of the changes made meanwhile
     * @param edits  for {@link NeovimText#BEHIND}: where Neovim's lines are in the document; this object's
     *               own from now on
     */
    void detach(NeovimText neovim, UnpushedEdits edits) {
        if (!attached) {
            return;
        }
        attached = false;
        if (neovim == NeovimText.CURRENT) {
            pushedEdits = eclipseEdits;
            unpushed = new UnpushedEdits();
            onItsWay = null;
            lateWrites.clear();
        } else if (neovim == NeovimText.BEHIND) {
            eclipseEdits++; // also if none was made: a push that failed left Neovim without the text
            unpushed = edits;
            onItsWay = null;
            lateWrites.clear(); // the editor's own push may come after them: a late answer makes the lines unknown
        }
        session.setEditorMirrors(buffer, false); // after the counts: Neovim's changes come here from now on
        pushSoon();
    }

    /**
     * Applies a change that was on its way to the document's {@link BufferSynchronizer} as that closed. A
     * push follows, since the one {@link #detach} queued may have read the document before this. Any thread.
     */
    void takeOver(BufferChange change) {
        // A macro's whole text; its lines, given out before it ended (BufferChange.ofMacro), go in beside
        // Eclipse's edits as any other line change does.
        boolean macro = change.lastLine() < 0 && change.asLines() != null;
        boolean outOfStep = macro && neovimLacksAChange(); // here and as it is applied: see onNeovimChange
        Runnable work = () -> {
            apply(change, outOfStep || (macro && neovimLacksAChange()));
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

    /** @param outOfStep it is not to go in beside a change of Eclipse's that Neovim lacks: the push restores Neovim */
    private void apply(BufferChange change, boolean outOfStep) {
        if (held != null) {
            held.add(() -> apply(change, outOfStep));
            return;
        }
        if (closed) {
            if (movedTo != null) {
                movedTo.apply(change, outOfStep);
            }
            return;
        }
        // Neovim's line numbers, turned into the document's: while a line is split (SplitLines), and while
        // Neovim lacks edits of Eclipse's (UnpushedEdits).
        int first = splitLines.eclipseLine(change.firstLine());
        int neovimLast = change.lastLine() < 0 ? -1 : splitLines.eclipseLine(change.lastLine());
        UnpushedEdits edits = onItsWay != null ? onItsWay.before : unpushed;
        OptionalInt shift = neovimLast >= 0 ? edits.shift(first, neovimLast, document.getNumberOfLines())
                : edits.isEmpty() ? OptionalInt.of(0) : OptionalInt.empty(); // the whole text lacks Eclipse's edit
        if (outOfStep || shift.isEmpty()) {
            LOG.fine(() -> "Eclipse changed " + describe() + " too, and Neovim gets its text: " + change);
            drop();
            return;
        }
        int last = neovimLast;
        if (last >= 0) {
            first += shift.getAsInt();
            last += shift.getAsInt();
        }
        if (last > FinalNewlines.neovimLineCount(document)) {
            // LineRangeEdit would clamp the range to the end of the document and apply it there.
            LOG.warning("Neovim's change of " + describe() + " does not fit the document (did Eclipse change it "
                    + "at the same time?); Neovim gets Eclipse's text instead: " + change);
            drop();
            return;
        }
        applyingNeovim = true;
        try {
            boolean finalNewline = FinalNewlines.of(document);
            String delimiter = LineDelimiters.of(document);
            Edit edit;
            int linesBefore = document.getNumberOfLines();
            int neovimLinesBefore = FinalNewlines.neovimLineCount(document, finalNewline);
            int eclipseSpan; // how many document lines Neovim's new lines take, before the edit
            if (last < 0) {
                edit = BufferSynchronizer.fullBufferEdit(document, change.newLines(), finalNewline);
                splitLines.replacedAll(change.newLines(), delimiter);
                eclipseSpan = neovimLinesBefore;
            } else {
                edit = BufferSynchronizer.rangeEdit(document,
                        new BufferChange(first, last, change.newLines()), finalNewline);
                splitLines.replaced(change.firstLine(), change.lastLine(), change.newLines(), delimiter);
                eclipseSpan = last - first;
            }
            Edit withFinalNewline = FinalNewlines.withFinalNewlineAgain(document, edit, delimiter);
            if (withFinalNewline != null) {
                edit = withFinalNewline;
                finalNewline = true;
            }
            if (edit != null) {
                UndoSteps.beforeChangeOnItsOwn(document); // see UndoSteps: Ctrl+Z back to the save clears the marker
                document.replace(edit.offset(), edit.length(), edit.text());
                applied(first, last, neovimLast, linesBefore);
            }
            // The lines the new text takes now, as the document counts them (SplitLines.correct), as
            // BufferSynchronizer does. Example: :bufdo s/$/\=nr2char(13)/ makes Neovim's "alpha\r",
            // which SplitLines alone may count other than the document does ("\r" typed before the
            // document's "\n" is two lines there); the next change before the push would then land
            // a line off.
            splitLines.correct(last < 0 ? 0 : change.firstLine(), change.newLines().size(),
                    eclipseSpan + FinalNewlines.neovimLineCount(document, finalNewline) - neovimLinesBefore);
            if (!splitLines.isEmpty()) {
                // Eclipse split a line of Neovim's at a "\r" (see SplitLines): Neovim gets the split
                // lines, or its line numbers stay off by one below it.
                pushSoon();
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not apply Neovim's change of " + describe() + "; Neovim gets Eclipse's "
                    + "text instead: " + change, e);
            drop();
        } finally {
            applyingNeovim = false;
        }
    }

    /**
     * Neovim's change replaced the document's lines {@code first .. last - 1} ({@code last} negative: all);
     * the document had {@code linesBefore}. {@code neovimLast} is {@code last} before it was moved past
     * Eclipse's edits ({@link UnpushedEdits#neovimEdited}). UI thread.
     */
    private void applied(int first, int last, int neovimLast, int linesBefore) {
        int linesNow = document.getNumberOfLines();
        // A write on its way, or a late one, takes the change out of Neovim again (pushAgain gives it back):
        // from then on it is an edit of the document that Neovim lacks, as Eclipse's own.
        int after = last < 0 ? linesBefore : last;
        if (onItsWay == null) {
            unpushed.neovimEdited(neovimLast, linesBefore, linesNow);
        } else {
            onItsWay.before.neovimEdited(neovimLast, linesBefore, linesNow);
            unpushed.edited(first, after, linesBefore, linesNow);
        }
        lateWrites.forEach(write -> write.after.edited(first, after, linesBefore, linesNow));
    }

    /**
     * The document does not get a change of Neovim's: Neovim gets the document's text, and until then none
     * of its lines has a place in the document. UI thread.
     */
    private void drop() {
        neovimTextUnknown();
        pushSoon();
    }

    /** None of the lines of the text Neovim has now has a place in the document; those a push brings will. UI thread. */
    private void neovimTextUnknown() {
        (onItsWay != null ? onItsWay.before : unpushed).neovimUnknown();
    }

    /** Eclipse made {@code edit} to the document ({@code null}: it changed nothing). UI thread. */
    private void record(EditedLines edit) {
        if (edit == null) {
            return;
        }
        int linesNow = document.getNumberOfLines();
        unpushed.edited(edit.first(), edit.after(), edit.linesBefore(), linesNow);
        if (onItsWay != null) {
            onItsWay.before.edited(edit.first(), edit.after(), edit.linesBefore(), linesNow);
        }
        lateWrites.forEach(write -> write.after.edited(edit.first(), edit.after(), edit.linesBefore(), linesNow));
    }

    // ---- Eclipse to Neovim ----

    /** On the UI thread (the document's listener). */
    private void onEclipseChange() {
        if (applyingNeovim || closed) {
            return;
        }
        record(eclipseEdit);
        eclipseEdits++; // while attached too: an editor just come back to does not follow Neovim yet
        pushSoon();
    }

    /**
     * Queues one push on the input thread, unless one is queued already: it reads the document when
     * it runs, so it includes this change too (a refactoring makes many in a row).
     *
     * <p>Not while the document is attached: the push of the attach brings the text, or the one that
     * {@link #detach} queues. (If Neovim does not answer the attach, the editor's {@link BufferSynchronizer}
     * knows that Neovim may lack the text: {@link BufferSynchronizer#pushNotMade}.) One from here would run
     * behind the keys typed since. Example: the user comes back to the editor and types {@code iNEW}, as a
     * change of Neovim's is dropped. Neovim would get "NE" amid the insert, whose text it is to get at
     * {@code Esc}. UI thread.
     */
    private void pushSoon() {
        if (closed || attached || !pushPending.compareAndSet(false, true)) {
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
     *
     * <p>At {@code Esc} Neovim has got the text typed in the insert already, as keys, though the editor's
     * record still says that it lacks those lines. So until the write none of its lines has a place.
     */
    void pushNow() {
        UnattachedDocumentSync sync = current();
        if (sync.neovimLacksAChange()) {
            onUi(sync::neovimTextUnknown);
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
        boolean done = false;
        boolean maybeLater = false;
        try {
            Runnable written = () -> {
                if (ui.isAvailable()) {
                    ui.asyncExec(() -> written(snapshot.write())); // behind Neovim's changes from before it
                }
            };
            done = session.setDocumentBufferLines(buffer, snapshot.lines(), written);
            if (done) {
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
            maybeLater = e instanceof TimeoutException;
            if (maybeLater && ++unansweredPushes < UNANSWERED_PUSHES) {
                pushAgain(); // Neovim carries this one out later: maybe over a change of its own
            }
        } finally {
            if (!done) {
                boolean later = maybeLater;
                onUi(() -> notWritten(snapshot.write(), later));
            }
        }
    }

    /** Neovim has the lines {@code write} brought, and its changes from now on are of them. UI thread. */
    private void written(Write write) {
        if (held != null) {
            held.add(() -> written(write)); // in order with the changes kept back
            return;
        }
        if (movedTo != null) {
            movedTo.written(write);
            return;
        }
        write.answered = true;
        splitLines.clear(); // a line split meanwhile: the write brought Eclipse's lines
        if (onItsWay == write) {
            onItsWay = null;
            lateWrites.clear(); // sent before this one: Neovim carried them out, or never will
            return;
        }
        // Neovim carried it out after the push gave up waiting (notWritten). It has the text of back
        // then now, without what it changed since.
        int at = lateWrites.indexOf(write);
        if (at < 0) {
            neovimTextUnknown(); // an editor pushed since, or the file was renamed: not known what came last
        } else if (onItsWay != null) {
            onItsWay.before = write.after;
        } else {
            unpushed = write.after;
        }
        lateWrites.subList(0, at + 1).clear(); // those before it were sent before it
        if (!(onItsWay != null ? onItsWay.before : unpushed).isEmpty()) {
            pushAgain(); // Neovim lacks something, and after too many pushes without an answer none is queued
        }
    }

    /**
     * The push {@code write} failed: Neovim has the text from before it. Also when it did not answer in time
     * ({@code maybeLater}): should it carry the write out later, {@link #written} hears of that, before any
     * change made after it. Or it has told already, in the moment between the push giving up and this: the
     * push was made, then, but nothing follows it if it was the last ({@link #UNANSWERED_PUSHES}). UI thread.
     */
    private void notWritten(Write write, boolean maybeLater) {
        if (held != null) {
            held.add(() -> notWritten(write, maybeLater));
        } else if (movedTo != null) {
            movedTo.notWritten(write, maybeLater);
        } else if (onItsWay == write) {
            onItsWay = null;
            if (maybeLater) {
                write.after = unpushed;
                lateWrites.add(write);
            }
            unpushed = write.before;
        } else if (write.answered && !unpushed.isEmpty()) {
            pushAgain(); // Neovim lacks something, as in written()
        }
    }

    /**
     * Queues another push, behind the keys queued by now, since a change of Neovim's may have come between
     * the last one's reading of the document and its arrival. Also after a push that Neovim did not
     * answer in time, which arrives all the same, later. Neovim writes nothing if the two agree. Not once
     * the document is attached, as {@link #pushSoon} says.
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

    /** The document's lines, its modification stamp and {@link #eclipseEdits}, read together, and the push that sends them. */
    private record Snapshot(List<String> lines, long stamp, long edits, Write write) {
    }

    /**
     * The document's lines and stamp, read on the UI thread (see {@link BufferSynchronizer#pushDocumentToNeovim});
     * {@code null} when there is nothing to push: closed meanwhile, or changes are kept back ({@link #hold}).
     */
    private Snapshot documentOnUi() {
        List<Snapshot> taken = new ArrayList<>(1);
        onUi(() -> {
            pushSkipped |= held != null;
            if (!closed && held == null) {
                taken.add(snapshot());
            }
        });
        return taken.isEmpty() ? null : taken.get(0);
    }

    /** Runs {@code work} on the UI thread and waits for it; not at all if the UI is gone. */
    private void onUi(Runnable work) {
        if (ui.isUiThread()) {
            work.run();
        } else if (ui.isAvailable()) {
            ui.syncExec(work);
        }
    }

    private Snapshot snapshot() {
        UnpushedEdits before = unpushed.copy();
        if (!splitLines.isEmpty()) {
            before.neovimUnknown(); // Neovim counts those lines otherwise, until the write
        }
        splitLines.clear(); // Neovim gets the document's lines, split as Eclipse splits them
        unpushed.take();
        onItsWay = new Write(before);
        return new Snapshot(FinalNewlines.linesToPush(document), BufferSynchronizer.stampOf(document), eclipseEdits,
                onItsWay);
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
        LineDelimiters.unwatch(document, delimiterWatcher);
    }
}
