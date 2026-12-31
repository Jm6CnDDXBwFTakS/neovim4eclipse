// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentExtension4;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.IRegion;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferChange;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ChangedLines;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineTextUtil;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LinkedCopies;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TextDiff;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.UnpushedEdits;

/**
 * Keeps one Eclipse {@link IDocument} in sync with the Neovim buffer.
 *
 * <p>Direction of flow:
 * <ul>
 *   <li><b>Eclipse to Neovim</b>: only whole-document pushes ({@link #pushDocumentToNeovim()}),
 *       on attach, when Neovim mode is re-enabled, when leaving insert mode, and after a change
 *       Eclipse makes by itself outside insert mode, or while Neovim completes in it
 *       ({@link #pushLocalChanges}: a format, a refactoring, Eclipse's undo, a revert). While in insert mode Eclipse owns typing and Neovim
 *       learns about it at the push. A push changes only the lines that differ, so the buffer's
 *       undo history and marks survive it.</li>
 *   <li><b>Neovim to Eclipse</b>: line-range events from {@code nvim_buf_lines_event}, applied as
 *       minimal edits on the UI thread. A full buffer ({@code lastLine == -1}) is applied as the
 *       smallest edit that makes the texts equal.</li>
 * </ul>
 *
 * <p><b>A push and Neovim's changes around it.</b> A plug-in may change the buffer at any time, just
 * before a whole push writes it or just after. The order is Neovim's: its line events and its answer
 * to the write come on one channel. A change from <em>before</em> the write is dropped: its line
 * numbers are from before Eclipse's change, and the write puts Eclipse's lines in its place, so both
 * sides stay equal. A change from <em>after</em> it is applied: it was made to the lines the document
 * has. Example: a formatter plug-in answers {@code TextChanged} right after Eclipse's undo was
 * pushed; its edit is of the undone text and reaches the document. {@link #awaitedWrite} is set
 * while the write is on its way, and cleared at Neovim's answer. (Dropping everything until the push
 * returned lost such an edit: the texts then differed until the next push, which took it out of
 * Neovim too.)
 *
 * <p>If Eclipse has edited the document again by then, Neovim's line numbers are moved past those
 * edits ({@link UnpushedEdits}). Example: two undos in a row, the second one bringing back a line above
 * the one the plug-in edits. The same goes for a key's change that is on its way as Eclipse edits the
 * document. Only a change that reaches between the first and the last line Eclipse edited is dropped:
 * Eclipse's push follows. Neovim's whole text, which follows many keys ({@code x}, {@code p}, a macro),
 * reaches everywhere and is not applied then: it lacks Eclipse's edits and would take them out. The
 * key's own line events have brought its change already; a macro's come with the text, as one
 * ({@link BufferChange#asLines}).
 *
 * <p><b>Eclipse's answers to Neovim's changes.</b> In a linked rename Eclipse copies Neovim's change
 * to the other places the name stands ({@link #applyChange}). Those copies are pushed before Neovim
 * takes the next key ({@link BufferPort#runBeforeNextKey}): that key's change comes as whole lines
 * without them, and would take a copy on the same line back. Example: {@code xx} typed at once on
 * {@code foo = foo}. Until the push, Neovim's cursor columns are moved past the copies
 * ({@link LinkedCopies}).
 *
 * <p>All document mutation happens on the UI thread; {@link #isApplyingRemote()} lets UI listeners
 * tell a Neovim-driven change (caret moves, etc.) from a user-driven one.
 */
public final class BufferSynchronizer implements AutoCloseable, DocumentPush.Mirror {

    private static final Logger LOG = Logger.getLogger(BufferSynchronizer.class.getName());

    private final IDocument document;
    private final BufferPort session;
    private final UiExecutor ui;
    private final AtomicBoolean applyingRemote = new AtomicBoolean(false);
    /** Document changes seen while one Neovim change was applied (more than 1: see {@link #applyChange}). */
    private int changesWhileApplying;
    /**
     * Eclipse changed the document in reaction to a Neovim change, and Neovim has not been sent
     * the result yet. Until then, Neovim's full-text syncs are out of date and are not applied.
     */
    private volatile boolean neovimBehind;
    private final Consumer<BufferChange> bufferChangeListener = this::onNeovimBufferChange;
    /** Groups the changes of one Neovim command into one Eclipse undo step. UI thread. */
    private final UndoSteps undoSteps;
    /** Neovim has handled a key: the undo step of its changes ends (on the UI thread, after them). */
    private final Runnable inputHandledListener = this::closeUndoStepSoon;

    private volatile boolean listening;
    private volatile boolean closed;
    /** Takes over as this closes ({@link #handOverTo}), or {@code null}. */
    private volatile UnattachedDocumentSync successor;
    /**
     * The whole push whose write Neovim has not answered yet, or {@code null}: meanwhile Neovim's
     * changes are not applied (the class comment, "A push and Neovim's changes around it"). An object
     * for each push, so that an answer that comes after its push gave up waiting ends no later one's.
     */
    private volatile Object awaitedWrite;
    /**
     * A push of only the changed lines ({@link #pushChangedLinesToNeovim}) has read them and is not over.
     * Neovim's changes are applied meanwhile, but {@link #unpushed} has nothing of those lines any more, and
     * Neovim may lack them: a {@link #handOverTo successor} must not take it that Neovim has them.
     */
    private volatile boolean changedLinesOnTheirWay;
    /**
     * A change of Neovim's was dropped for {@link #awaitedWrite}: the push then finds a line that no
     * change of the document's explains, which is no drift to report ({@link TextRepairs}).
     */
    private volatile boolean droppedForWrite;
    /** Keeps the editor's caret right through each remote mutation. */
    private volatile CaretKeeper caretKeeper;
    /** When Eclipse's own document changes are pushed (see {@link #pushLocalChanges}); {@code null}: never. */
    private volatile BooleanSupplier localPushGate;
    /** Whether Neovim is in an insert ({@link #setInsertMode}). */
    private volatile BooleanSupplier insertMode = () -> false;

    /**
     * The final newline an empty document got at the start of an insert, so that whatever comes into it stands
     * before that line break: keys, Paste, the brackets Eclipse closes. Example: {@code ggdG}, {@code i}, {@code abc} in a
     * file that ended with one gives {@code "abc\n"}.
     *
     * @param before the document's state (modification stamp) without it
     * @param after  and with it
     */
    private record LineBreakForInsert(long before, long after) {
    }

    /** Until the insert is over ({@link #insertEnded}); {@code null}: none. UI thread. */
    private LineBreakForInsert lineBreakForInsert;
    /** See {@link #setAfterNeovimsLines}. */
    private Consumer<List<String>> afterNeovimsLines = lines -> { };
    /** See {@link #setBeforeUnpushedEdit}. */
    private Runnable beforeUnpushedEdit = () -> { };
    /** Runs each such push, on the session's input thread (see {@link #pushLocalChanges}). */
    private volatile Consumer<Runnable> localPushRunner = Runnable::run;
    /** A push of Eclipse's own changes is queued and has not read the document yet. */
    private final AtomicBoolean localPushPending = new AtomicBoolean(false);
    /** A push of {@link #pushTypedText} is queued and has not begun. */
    private final AtomicBoolean typedPushPending = new AtomicBoolean(false);
    private final IDocumentListener localChangeListener = new IDocumentListener() {
        @Override
        public void documentAboutToBeChanged(DocumentEvent event) {
            eclipseEditing = !applyingRemote.get() && pushesThisEdit();
            if (!applyingRemote.get()) {
                FinalNewlines.beforeEclipseEdit(document, event);
            }
            editedLines = EditedLines.of(document, event.getOffset(), event.getLength(), event.getText());
            if (applyingRemote.get() && changesWhileApplying > 0) {
                try {
                    IRegion line = document.getLineInformation(editedLines.first());
                    // Read once for each line: a name may stand on a very long line many times.
                    lineBeforeCopy = linkedCopies.isCopiedTo(editedLines.first()) ? null
                            : document.get(line.getOffset(), line.getLength());
                    copyColumn = event.getOffset() - line.getOffset();
                } catch (BadLocationException e) {
                    int lines = editedLines.linesBefore();
                    editedLines = new EditedLines(0, lines, lines); // cannot tell where: every line
                }
            }
        }

        @Override
        public void documentChanged(DocumentEvent event) {
            boolean push = eclipseEditing;
            eclipseEditing = false;
            int addedLines = document.getNumberOfLines() - editedLines.linesBefore();
            if (applyingRemote.get() && changesWhileApplying > 0 && addedLines == 0
                    && editedLines.after() == editedLines.first() + 1) {
                linkedCopies.copied(editedLines.first(), lineBeforeCopy, copyColumn, event.getLength(),
                        event.getText() == null ? 0 : event.getText().length());
            } else if (!editKeepsCopies || changesWhileApplying > 0) {
                linkedCopies.edited(editedLines.first(), editedLines.after(), addedLines);
            }
            if (applyingRemote.get()) {
                if (changesWhileApplying++ == 0) {
                    unpushed.neovimEdited(lastRemoteLine, editedLines.linesBefore(), document.getNumberOfLines());
                } else if (addedLines != 0) {
                    // Eclipse's reaction, pushed after it (applyChange). The copies a linked rename
                    // makes move no lines and are not recorded: Neovim's next keys are on the name
                    // too, and must reach it. Example: "~~" on the first of "foo = foo".
                    recordUnpushed();
                }
                return;
            }
            if (FinalNewlines.afterEclipseEdit(document, event)) {
                changedLines.forget(); // Neovim may have an empty last line more: the next push writes everything
            }
            // Also what no push follows at once, since the gate is closed: typing in insert mode or with
            // Neovim mode off, and a change of Eclipse's as an insert begins, before the whole text that
            // comes with it. Not before the first push if the gate is closed: it gives Neovim all of the text.
            push |= isPushingLocalChanges();
            if (listening || push) {
                recordUnpushed();
            }
            if (push) {
                queueLocalPushNow();
            }
        }

        /**
         * Asked once, before the edit, and kept until it is done: Neovim's report of an insert may arrive in between
         * (a paste right behind an {@code i}), and an edit made in Normal mode was then not pushed. The gate comes first
         * for the same reason: closed, the insert is known, and the editor may open it.
         */
        private boolean pushesThisEdit() {
            if (isPushingLocalChanges()) {
                return true;
            }
            beforeUnpushedEdit.run();
            return isPushingLocalChanges();
        }

        private void recordUnpushed() {
            unpushed.edited(editedLines.first(), editedLines.after(), editedLines.linesBefore(),
                    document.getNumberOfLines());
        }
    };
    /**
     * Eclipse's edits whose push has not read the document yet: they move Neovim's line numbers. Without
     * a linked rename's copies, unless they add or remove lines ({@link #localChangeListener}). UI thread.
     */
    private final UnpushedEdits unpushed = new UnpushedEdits();
    /** What a linked rename copied to the document's lines and no push has read yet. UI thread. */
    private final LinkedCopies linkedCopies = new LinkedCopies();
    /** The copy {@link #localChangeListener} is told of: its line's text before it ({@code null}: not the first there), and its column. */
    private String lineBeforeCopy;
    private int copyColumn;
    /** Neovim's change being applied was found past the copies on its line, which stay ({@link #editBesideCopies}). */
    private boolean editKeepsCopies;
    /** Eclipse is making a change that will be pushed ({@link #isEclipseEditing}). UI thread. */
    private boolean eclipseEditing;
    /** The edit {@link #localChangeListener} is told of, measured before it ({@link UnpushedEdits#edited}). */
    private EditedLines editedLines;
    /** While a change of Neovim's is applied, the line after the ones it replaces ({@link UnpushedEdits#neovimEdited}). */
    private int lastRemoteLine;

    /**
     * The lines that may differ from Neovim's buffer since a push last made it equal
     * ({@link #pushChangedLinesToNeovim}). Every change counts, Neovim's applied ones too. UI thread.
     */
    private final ChangedLines changedLines = new ChangedLines();
    /**
     * Neovim's lines that the document shows as more than one (a {@code \r} inside them), until a
     * push gives Neovim the document's lines: Neovim's line events are translated through it. Cleared
     * with {@link #changedLines} when a push reads the document. UI thread.
     */
    private final SplitLines splitLines = new SplitLines();
    /** The document's buffer, or {@code null} for the attached one (see the constructor). */
    private final DocumentBuffer buffer;
    /** The editor's part of a repair's report ({@link TextRepairs}). */
    private volatile RepairReporting reporting = RepairReporting.NONE;
    /** A repair was reported, for a synchronizer without a {@link #buffer} of its own to remember it. */
    private final AtomicBoolean repairReported = new AtomicBoolean();
    private final IDocumentListener changedLinesListener = new IDocumentListener() {
        @Override
        public void documentAboutToBeChanged(DocumentEvent event) {
            try {
                int offset = event.getOffset();
                changedLines.record(document.getLineOfOffset(offset),
                        document.getLineOfOffset(offset + event.getLength()), document.getNumberOfLines());
            } catch (BadLocationException e) {
                changedLines.forget(); // cannot tell where: the next push writes everything
            }
        }

        @Override
        public void documentChanged(DocumentEvent event) {
            // the lines before the change are what count
        }
    };

    /**
     * For a document with no buffer of its own (Neovim's home buffer), or a test of its sync.
     *
     * @param ui the UI thread, where the document is changed ({@code SwtUiExecutor} in the editor)
     */
    public BufferSynchronizer(IDocument document, BufferPort session, UiExecutor ui) {
        this(document, null, session, ui);
    }

    /**
     * @param buffer the document's buffer in Neovim, which work queued for later acts on (the split
     *               at carriage returns) even if another editor is attached by then; {@code null}
     *               for the attached buffer
     * @param ui     the UI thread, where the document is changed ({@code SwtUiExecutor} in the editor)
     */
    public BufferSynchronizer(IDocument document, DocumentBuffer buffer, BufferPort session, UiExecutor ui) {
        this.document = document;
        this.buffer = buffer;
        this.session = session;
        this.ui = ui;
        this.undoSteps = new UndoSteps(document);
        document.addDocumentListener(changedLinesListener);
    }

    /** The editor's caret through a change of Neovim's ({@code editor/CaretSync}). UI thread. */
    @FunctionalInterface
    public interface CaretKeeper {
        /**
         * Called right before a change of Neovim's goes into the document.
         *
         * @param edit         the change, or {@code null} when the document has it already
         * @param eclipseAhead whether Eclipse edited the document and Neovim does not have that yet:
         *                     the line of Neovim's cursor is then another one in the document
         * @return run right after the change: puts the caret where it belongs
         */
        Runnable beforeChange(Edit edit, boolean eclipseAhead);
    }

    /**
     * Whether Neovim has the document's text, as far as Eclipse's changes go: none waits for a push, is on
     * its way, or was in a push that failed. For the {@link #handOverTo successor}. UI thread.
     */
    UnattachedDocumentSync.NeovimText neovimText() {
        if (isPushUnsettled()) {
            return UnattachedDocumentSync.NeovimText.BEHIND;
        }
        if (!listening) {
            return UnattachedDocumentSync.NeovimText.NOT_FOLLOWED;
        }
        // A split line, too: Neovim counts its lines otherwise until the push that splits them there.
        return unpushed.isEmpty() && linkedCopies.isEmpty() && splitLines.isEmpty()
                ? UnattachedDocumentSync.NeovimText.CURRENT
                : UnattachedDocumentSync.NeovimText.BEHIND;
    }

    /**
     * Where Neovim's lines are in the document as this closes, for the {@link #handOverTo successor}: a
     * change of Neovim's that comes after it finds its lines by them. None has a place, until the successor's
     * push, where this object's other records would be needed to find it, nor where a push is on its way or
     * failed: Neovim may carry that one out yet, and it takes out what Neovim changed meanwhile. UI thread.
     */
    private UnpushedEdits unsentEdits() {
        UnpushedEdits edits = unpushed.copy();
        if (isPushUnsettled() || !linkedCopies.isEmpty() || !splitLines.isEmpty()) {
            edits.neovimUnknown();
        }
        return edits;
    }

    /**
     * Whether Neovim has every edit of Eclipse's, but for a linked rename's copies: its line numbers are the
     * document's then. An edit counts until the push that brings it is answered. UI thread.
     */
    public boolean neovimHasEclipsesEdits() {
        return unpushed.isEmpty() && !isPushUnsettled();
    }

    /** Whether Neovim may lack text that a push took from {@link #unpushed}: it is on its way, or it failed. */
    private boolean isPushUnsettled() {
        return awaitedWrite != null || changedLinesOnTheirWay || neovimBehind;
    }

    /**
     * The document's line that Neovim's cursor line {@code neovimLine} is (both 0-based): another one
     * while Neovim lacks lines Eclipse added or removed above it ({@link UnpushedEdits}). Empty when
     * Eclipse edited that line, or a failed push left it unknown: the caret then stays, and a push is
     * asked for, after which it follows again. (Without that, motions would go on moving only Neovim's
     * cursor until a key changed the text.) UI thread.
     */
    public OptionalInt documentLineOf(int neovimLine) {
        OptionalInt shift = unpushed.shift(neovimLine, neovimLine + 1, document.getNumberOfLines());
        if (shift.isEmpty()) {
            queueLocalPush(); // on its way already, unless it failed or the text was typed in an insert
        }
        return shift.isEmpty() ? shift : OptionalInt.of(neovimLine + shift.getAsInt());
    }

    /**
     * The column (0-based, in characters) that Neovim's {@code neovimByteColumn} is in the document's
     * line {@code documentLine}, while Neovim lacks what a linked rename copied to that line
     * ({@link LinkedCopies}); empty when the line reads the same in Neovim. UI thread.
     */
    public OptionalInt documentColumnOf(int documentLine, int neovimByteColumn) {
        return linkedCopies.columnOf(documentLine, neovimByteColumn);
    }

    public void setCaretKeeper(CaretKeeper caretKeeper) {
        this.caretKeeper = caretKeeper;
    }

    /** Sets what a repair's report says about the editor, and how the user is told ({@link TextRepairs}). */
    public void setRepairReporting(RepairReporting reporting) {
        this.reporting = reporting == null ? RepairReporting.NONE : reporting;
    }

    /** Whether a repair now is the document's first, and claims it ({@link DocumentBuffer#firstRepairReport}). */
    private boolean firstRepairReport() {
        return buffer != null ? buffer.firstRepairReport() : repairReported.compareAndSet(false, true);
    }

    /** @return {@code true} while a Neovim-originated change is being written into the document */
    public boolean isApplyingRemote() {
        return applyingRemote.get();
    }

    /**
     * Whether Eclipse is in the middle of a change of its own that a push follows: the document's
     * listeners are being told of it, the widget among them. A caret move now is the caret going along
     * with its text; the push places Neovim's cursor there ({@code CaretSync.leaveCursorToPushDuring}).
     * UI thread.
     */
    public boolean isEclipseEditing() {
        return eclipseEditing;
    }

    /**
     * Pushes every change Eclipse makes to the document by itself to Neovim, while {@code when} is
     * true. Without this, a format (Ctrl+Shift+F) or a refactoring in normal mode would leave
     * Neovim's buffer behind, and Neovim's next edit would be applied at stale line numbers.
     *
     * <p>Changes applied from Neovim are not pushed back ({@link #isApplyingRemote()}). Several
     * changes in a row (a refactoring makes many) are coalesced: one push is queued on the session's
     * input thread, and it reads the document when it runs. Being queued there also orders it
     * before any key typed afterward.
     *
     * <p>{@code runner} is given each push to run, so that it can act before and after it. The
     * editor uses it to move Neovim's cursor to Eclipse's caret ({@code CaretSync.pushThenPlaceCursor}):
     * Eclipse's undo puts the caret on the line it brings back, but inserting that line above
     * Neovim's cursor moves the cursor one line down.
     *
     * @param when      evaluated on the UI thread at each change; the editor passes "Neovim mode is on
     *                  and Neovim is not in insert mode, or completes in it": typing in insert mode
     *                  is pushed when it ends, but while Neovim completes it types, and a change
     *                  Eclipse makes then is no typing
     * @param runner    called on the session's input thread with each push, which it must run once,
     *                  there and then; may block on RPC. {@code null}: the push just runs
     */
    public void pushLocalChanges(BooleanSupplier when, Consumer<Runnable> runner) {
        localPushGate = when;
        localPushRunner = runner != null ? runner : Runnable::run;
        document.addDocumentListener(localChangeListener);
    }

    /**
     * What to do once lines Neovim changed are in the document. Not for its whole text, nor for a change the document
     * does not get. UI thread.
     */
    public void setAfterNeovimsLines(Consumer<List<String>> after) {
        afterNeovimsLines = after;
    }

    /**
     * What to do before a change Eclipse makes to the document by itself while the gate of {@link #pushLocalChanges} is
     * closed: the editor may open it. Not before one of Neovim's changes, or Eclipse's reaction to it (a linked
     * rename's copies). UI thread.
     */
    public void setBeforeUnpushedEdit(Runnable before) {
        beforeUnpushedEdit = before;
    }

    /**
     * Tells whether Neovim is in an insert (or replaces), for an insert in an empty document
     * ({@link #lineBreakForInsert}).
     *
     * @param typing evaluated on the UI thread, at each whole text of Neovim's for an empty document
     */
    public void setInsertMode(BooleanSupplier typing) {
        insertMode = typing;
    }

    /**
     * An insert is over. If it was in an empty document and nothing was entered, takes out the final newline that
     * the document got for it ({@link #lineBreakForInsert}): the file is empty again, and unchanged, as in Vim.
     * Example: {@code i} and {@code Esc} in a file emptied and saved.
     *
     * <p>"Nothing entered" is one check: the document is still at the state (modification stamp) that line break
     * made. Every way in changes the stamp: a key, Paste, a bracket Eclipse closes. Eclipse's undo of all that brings
     * the stamp back, and then there is nothing entered again. A save does not change it, so the caller tells: the file
     * has the line break then. UI thread.
     *
     * @param unsaved whether the document differs from its file, as Eclipse's mark shows
     */
    public void insertEnded(boolean unsaved) {
        LineBreakForInsert added = lineBreakForInsert;
        if (added == null || closed || insertMode.getAsBoolean()) {
            return; // the next insert has begun already: its end calls again
        }
        lineBreakForInsert = null;
        if (!unsaved || stamp(document) != added.after()) {
            return;
        }
        lastRemoteLine = 0;
        changesWhileApplying = 0;
        applyingRemote.set(true); // Neovim has one empty line either way: nothing to push
        try {
            if (!undoSteps.undoLast()) {
                ((IDocumentExtension4) document).replace(0, document.getLength(), "", added.before());
            }
        } catch (BadLocationException e) {
            LOG.log(Level.WARNING, "The line break of an insert without text stays", e); // cannot happen: all of the text
        } finally {
            applyingRemote.set(false);
        }
        if (stamp(document) != added.before()) { // the history undid something else: Neovim gets the text there is
            neovimBehind = true;
            queueLocalPush();
        }
    }

    /** The document's state, or -1 for a document that does not count its states. */
    private static long stamp(IDocument document) {
        return document instanceof IDocumentExtension4 withStamps ? withStamps.getModificationStamp() : -1;
    }

    /** Whether Eclipse's own changes are pushed now ({@link #pushLocalChanges}). UI thread. */
    private boolean isPushingLocalChanges() {
        BooleanSupplier gate = localPushGate;
        return !closed && gate != null && gate.getAsBoolean();
    }

    /** Queues a push of the document, if Eclipse's changes are pushed now. */
    private void queueLocalPush() {
        if (isPushingLocalChanges()) {
            queueLocalPushNow();
        }
    }

    private void queueLocalPushNow() {
        if (closed || !localPushPending.compareAndSet(false, true)) {
            return; // a queued push that has not read the document yet will include this change
        }
        session.runAsync("push Eclipse's change", this::runLocalPush);
    }

    /**
     * What an insert Eclipse typed gives Neovim as it ends without the user's Esc ({@code TypedText}): all the
     * document's lines, or {@code null} if Neovim lacks nothing, or a push that is on its way or failed must come
     * first ({@link #pushTypedText} makes it right then). As for a push, from here to {@code written}
     * Neovim's changes are dropped: they are in these lines, or from before their write. UI thread.
     */
    public TypedLines takeTypedText() {
        if (closed || !pushedOnce || unpushed.isEmpty() || isPushUnsettled()) {
            return null;
        }
        List<String> lines = FinalNewlines.linesToPush(document);
        changedLines.clear();
        splitLines.clear();
        Unsent unsent = takeUnsent();
        undoSteps.close(); // what a handler of the insert's end changes is a step of its own
        Object write = new Object();
        awaitedWrite = write;
        return new TypedLines(lines, problem -> {
            if (problem.isEmpty()) {
                written(write);
            } else {
                pushFailed("the text of an insert that ended", unsent, new IllegalStateException(problem));
            }
            droppedForWrite = false;
        });
    }

    /**
     * {@link #takeTypedText}'s answer.
     *
     * @param written to be told once, on the thread that delivers Neovim's changes and in order with them: {@code ""}
     *                once Neovim has the lines, or why it could not take them
     */
    public record TypedLines(List<String> lines, Consumer<String> written) {
    }

    /**
     * Neovim ended an insert Eclipse typed, by itself (a plug-in's {@code stopinsert}), so no Esc handed
     * the typed text over. Neovim asks for it there ({@link #takeTypedText}), and this finds nothing to do then. It is
     * for the ends where Neovim did not ask or could not write: its {@code InsertLeavePre} event was
     * ignored ({@code 'eventignore'}), or a plug-in opened a prompt in the middle of the insert, which gets
     * the keys. Queues a push of the text. Called
     * as the end is reported, so that the push stands before the keys typed on that text. Not left to
     * {@link #documentLineOf}, which asks for a push when Neovim's cursor is reported on a line typed in:
     * Neovim reports only a cursor that moved. Example: "AB", Enter, {@code stopinsert}: the cursor is in
     * column 0 and stays there, and {@code x} deleted a letter of the line below.
     *
     * <p>{@link #localPushGate} is not asked: a plug-in may begin the next insert right away
     * ({@code <Esc>a}), and Neovim needs the text for that one too. The plug-in's handlers run first
     * ({@link BufferPort#awaitInsertLeaveHandlers}): the push writes the document's lines over Neovim's, and
     * a change they made in between would be lost.
     *
     * <p>One in the queue stands for every end until it begins, since it reads the document then: {@code :%normal A;}
     * ends an insert on each line, and thousands of them queued would keep the next key waiting. Any thread.
     *
     * @param runner given the push to run once, there and then, as {@link #pushLocalChanges}' is
     * @param done called on the session's input thread behind the push, also if none was needed or it failed; not
     *             for a call the push in the queue stands for, whose own {@code done} is still to come
     * @return whether {@code done} will be called
     */
    public boolean pushTypedText(Consumer<Runnable> runner, Runnable done) {
        if (!typedPushPending.compareAndSet(false, true)) {
            return false;
        }
        session.runAsync("push the text of an insert Neovim ended", () -> {
            typedPushPending.set(false); // an end from now on queues another
            try {
                if (hasTypedText()) {
                    return;
                }
                session.awaitInsertLeaveHandlers();
                if (!hasTypedText()) { // Neovim asked for it meanwhile
                    localPushPending.set(false); // this one reads the document now
                    if (closed) {
                        pushAsClosed();
                    } else {
                        runner.accept(this::pushLocalChange);
                    }
                }
            } finally {
                done.run();
            }
        });
        return true;
    }

    /** Whether Neovim has what Eclipse typed; {@code false} also if this closed meanwhile ({@link #pushAsClosed}). */
    private boolean hasTypedText() {
        return Boolean.TRUE.equals(onUi(this::neovimHasEclipsesEdits));
    }

    /** Runs the push {@link #queueLocalPush} queued, unless {@link #pushCopies} was first. Input thread. */
    private void runLocalPush() {
        // Cleared before reading: a change from now on queues another push.
        if (localPushPending.compareAndSet(true, false)) {
            runPush(this::pushLocalChange);
        }
    }

    /** {@code push} the way {@link #pushLocalChanges} asked for; {@link #pushAsClosed} if this has closed. */
    private void runPush(Runnable push) {
        if (closed) {
            pushAsClosed();
        } else {
            localPushRunner.accept(push);
        }
    }

    /**
     * This closed before a push of its own had read the document: the {@link #successor} pushes now, in
     * its place among the keys. The keys queued behind the push were typed on the text it brings.
     * Example: Eclipse is busy for a moment and then does all of this at once: a refactoring's edit adds
     * a line on top, {@code x} on "beta", a switch to another editor. Neovim has to have the line before
     * the {@code x}: its answer "line 2 is now 'eta'" would else replace "alpha" in the document. Input
     * thread.
     */
    private void pushAsClosed() {
        UnattachedDocumentSync next = successor;
        if (next != null) {
            next.pushNow();
        }
    }

    /**
     * Pushes a linked rename's copies before Neovim's next key ({@link BufferPort#runBeforeNextKey}),
     * unless a push took them already. Also in an insert that goes on, where none is queued: after a
     * {@code Ctrl} key Neovim handled in the middle of it, the next letters may go to Neovim too.
     * Example: {@code Ctrl-H} on the second name of {@code foo = foo}, and {@code x} at once. Blocking
     * RPC: input thread.
     */
    private void pushCopies() {
        if (localPushPending.getAndSet(false) || neovimBehind) {
            runPush(this::pushLocalChange);
        }
    }

    /** What a push takes with the document's lines, to put it back if it fails. */
    private record Unsent(UnpushedEdits.Taken edits, boolean copies) {
    }

    /** A push reads the document in this same step: Neovim gets every edit and copy. UI thread. */
    private Unsent takeUnsent() {
        Unsent unsent = new Unsent(unpushed.take(), !linkedCopies.isEmpty());
        linkedCopies.clear();
        return unsent;
    }

    /** The push {@link #queueLocalPush} queued. Blocking RPC: input thread. */
    private void pushLocalChange() {
        closeUndoStepSoon(); // a plug-in's answer to Eclipse's change is a step of its own
        // Eclipse's own change: a difference elsewhere is a repair
        pushWhole("after an Eclipse edit that was not typing", Integer.MAX_VALUE, null);
    }

    /**
     * Starts applying Neovim to Eclipse changes. A whole push does so itself, from its write on; before
     * the first one Neovim's buffer has nothing of the document's.
     */
    @Override
    public void startRemoteListening() {
        if (listening || closed) {
            return;
        }
        listening = true;
        session.addBufferChangeListener(bufferChangeListener);
        session.addInputHandledListener(inputHandledListener);
        LOG.fine("BufferSynchronizer: remote listening enabled");
    }

    /**
     * {@inheritDoc}
     *
     * <p>As after a push that failed: the next change of Neovim's, or the next move of its cursor, asks for a
     * push (none is made if Neovim has no buffer for the document yet: {@link #isAnotherAttached}). Example: a
     * line was put on top of the file in the background, and Neovim, too busy to answer, never
     * got it. A change of its line 2 would replace another line here.
     */
    @Override
    public void pushNotMade() {
        neovimBehind = true;
        onUi(() -> {
            unpushed.neovimUnknown();
            return null;
        });
        startRemoteListening();
    }

    /**
     * Makes the Neovim buffer equal to the Eclipse document, changing only the lines that differ.
     * Blocking RPC: not for the UI thread.
     *
     * <p>The document's text is read on the UI thread ({@link #onUi}), the buffer
     * written here. A JFace document is not thread-safe: read from this thread while the UI thread
     * edits it (linked mode, a formatter, save actions), it could return torn text or throw.
     */
    @Override
    public void pushDocumentToNeovim() {
        pushWhole(null, Integer.MAX_VALUE, null);
    }

    @Override
    public void takeNeovimText(List<String> lines) {
        onUi(() -> {
            Edit edit = fullBufferEdit(document, lines, FinalNewlines.of(document));
            if (edit != null) {
                UndoSteps.beforeChangeOnItsOwn(document); // Eclipse's Undo takes it back as one step
                try {
                    document.replace(edit.offset(), edit.length(), edit.text());
                } catch (BadLocationException e) {
                    LOG.log(Level.WARNING, "Could not take Neovim's text", e);
                }
            }
            return null;
        });
    }

    /**
     * Compares the whole document with Neovim's buffer and repairs any difference, when an editor
     * comes back whose document did not change since its last push ({@link DocumentPush}): a whole
     * push that finds the copies equal writes nothing. Up to {@link ChangedLines#CHECK_WHOLE_UP_TO_LINES}
     * lines; a longer document is left as it is. Blocking RPC: not for the UI thread.
     */
    @Override
    public void checkDocumentAgainstNeovim() {
        if (!neovimBehind) { // else a push failed since, and Neovim may not have that text
            onUi(unpushed::take); // edits recorded since then were undone: the text is the one last pushed
        }
        pushWhole("on switching to the editor", ChangedLines.CHECK_WHOLE_UP_TO_LINES, null);
    }

    /**
     * After a save, compares the whole document with Neovim's buffer and repairs any difference, on
     * the session's input thread, so after the keys typed before. Only while {@code when} holds on
     * the UI thread as the document is read: the editor passes "Neovim mode is on and Eclipse is not
     * typing an insert" (an insert's text reaches Neovim at {@code Esc}; a push in the middle would
     * hand it over twice). Up to {@link ChangedLines#CHECK_WHOLE_UP_TO_LINES} lines.
     *
     * <p>Nothing while a change of Eclipse's waits for its push ({@link #pushLocalChanges}), which
     * compares the whole document itself, right behind. Example: an undo back to the saved text
     * makes the editor clean, as a save does, so this is queued before the undo's own push. Were
     * the undone line pushed here, Neovim's cursor would be pushed down with nothing to place it
     * at the caret again.
     *
     * <p>Why after a save: it is when the text is final for now, and rare; a stale line in Neovim's
     * copy would otherwise wait for the next push, and a Neovim command run on it could change the
     * wrong text in the file just saved.
     */
    public void checkAfterSaveAsync(BooleanSupplier when) {
        if (closed) {
            return;
        }
        session.runAsync("compare the document with Neovim after a save", () -> {
            if (closed) {
                return;
            }
            closeUndoStepSoon();
            pushWhole("after a save", ChangedLines.CHECK_WHOLE_UP_TO_LINES,
                    () -> !localPushPending.get() && when.getAsBoolean());
        });
    }

    /** The document's lines for a whole push, and what {@link #changedLines} knew as they were read. */
    private record WholePush(List<String> lines, ChangedLines.Known known, Unsent unsent) {
    }

    /** {@link #pushWhole}'s answer when the document is too long, or the gate closed: nothing pushed. */
    private static final WholePush NOT_NOW = new WholePush(List.of(), null, null);

    /**
     * {@link #pushDocumentToNeovim}, and with a {@code checkWhen} also reports a difference the push
     * repaired in a line no recorded change explains ({@link TextRepairs}). Only a push whose
     * {@link #changedLines} covers every change since the buffer last equaled the document can
     * tell: the push at {@code Esc} or a sync point, that of Eclipse's own changes, the comparison
     * after a save and the one when an unchanged editor comes back. Not the push at attach to a
     * changed document, which carries what changed while Neovim was not followed.
     *
     * <p>From the read of the document to Neovim's answer its changes are dropped, and from then on
     * applied, also when they were not before (an attach): see the class comment, "A push and
     * Neovim's changes around it".
     *
     * @param checkWhen when this push runs, for the report ({@code "at Esc or a sync point"}), or
     *                  {@code null}: no check
     * @param upToLines a longer document is not pushed
     * @param when      read on the UI thread with the lines: {@code false} pushes nothing; {@code null}
     *                  always pushes
     */
    private void pushWhole(String checkWhen, int upToLines, BooleanSupplier when) {
        if (closed) {
            pushAsClosed();
            return;
        }
        if (isAnotherAttached()) {
            return;
        }
        boolean checkRepair = checkWhen != null;
        Object write = new Object();
        WholePush push = null;
        try {
            push = onUi(() -> {
                if (document.getNumberOfLines() > upToLines || (when != null && !when.getAsBoolean())) {
                    return NOT_NOW; // read nothing, clear nothing: the next push still knows every change
                }
                // Read in the same step as the lines, before the clear: no edit falls between. After
                // linesToPush, which decides the final newline, so that FinalNewlines.of does not
                // read the whole text a second time.
                List<String> lines = FinalNewlines.linesToPush(document);
                ChangedLines.Known known = checkRepair
                        ? changedLines.known(endsWithLineBreak() && FinalNewlines.of(document))
                        : null;
                changedLines.clear();
                splitLines.clear(); // Neovim gets the document's lines, split as Eclipse splits them
                Unsent unsent = takeUnsent();
                // In the same step as the read: a change of Neovim's is in these lines, or dropped.
                awaitedWrite = write;
                startRemoteListening();
                return new WholePush(lines, known, unsent);
            });
            if (push == NOT_NOW) {
                return;
            }
            if (push == null) { // closed while this waited for the UI thread, or the UI is gone
                pushAsClosed();
                return;
            }
            List<String> lines = push.lines();
            List<String> before = session.setBufferLines(lines, () -> written(write));
            if (push.known() != null && before != null && !droppedForWrite) {
                TextRepairs.check(push.known(), before, LineTextUtil.nonEmptyLines(lines), // as the push wrote them
                        checkWhen, reporting, this::firstRepairReport);
            }
            failedBefore = false;
            pushedOnce = true;
            LOG.fine(() -> "Pushed " + lines.size() + " lines to Neovim");
        } catch (Exception e) {
            // Neovim lacks the document now (an empty buffer, if this was the first load), so
            // Neovim's whole-buffer text must not replace it: the next push writes everything
            // instead. Without this, a failed first load (before 0.2.1, a file of 33,000 lines did
            // that) let the next full-buffer sync from Neovim empty the Eclipse document.
            pushFailed("document", push == null ? null : push.unsent(), e);
        } finally {
            awaitedWrite = null; // nothing was pushed, or it failed: Neovim's changes are applied again
            droppedForWrite = false;
        }
    }

    /**
     * A push failed: the next one writes everything. Until then Neovim's whole text is not applied, and
     * its line numbers below the edits it was sent say nothing if those added or removed lines: Neovim
     * may have them or not ({@link UnpushedEdits#putBack}). Nor do any if a change of Neovim's was
     * dropped for this push, or if no push succeeded yet: Neovim's buffer may still be empty. A key's
     * change there is dropped, and queues the next push. Example: Eclipse put a line on top and
     * the push timed out; {@code dd} on "gamma" then deleted "beta" above it.
     *
     * <p>Each such change may push again and fail again (a buffer set {@code nomodifiable}), so only
     * the first failure in a row is logged as an error.
     *
     * @param what   what was pushed, for the log
     * @param unsent what the push had taken; {@code null} if it read nothing
     */
    private void pushFailed(String what, Unsent unsent, Exception e) {
        LOG.log(failedBefore ? Level.FINE : Level.SEVERE, "Failed to push " + what + " to Neovim", e);
        failedBefore = true;
        neovimBehind = true;
        onUi(() -> {
            // In one step, so that every change of Neovim's comes before it (dropped, and seen below) or
            // after it (judged by the record put back here).
            putBack(unsent);
            changedLines.forget();
            awaitedWrite = null;
            if (droppedForWrite || !pushedOnce) {
                unpushed.neovimUnknown();
            }
            return null;
        });
    }

    /**
     * Records {@code unsent} again; {@code null}: nothing to do. Copies are on Neovim's own line, which
     * it may have with them or not, so none of its lines has a place then. UI thread or input thread.
     */
    private void putBack(Unsent unsent) {
        if (unsent != null) {
            onUi(() -> {
                unpushed.putBack(unsent.edits());
                if (unsent.copies()) {
                    unpushed.neovimUnknown();
                }
                return null;
            });
        }
    }

    /**
     * Whether a push would write into another document's buffer ({@link BufferPort#isOtherDocumentAttached}):
     * none is made then. What it was to bring stays recorded for the next attach: this editor's, still queued,
     * or if that failed, the one as the user comes back to the editor. Input thread.
     */
    private boolean isAnotherAttached() {
        if (buffer == null || !session.isOtherDocumentAttached(buffer)) {
            return false;
        }
        LOG.fine("Another buffer is attached: the document is not pushed");
        return true;
    }

    /** The last push failed ({@link #pushFailed}). */
    private volatile boolean failedBefore;
    /** A push of the whole document succeeded: Neovim's lines are the document's, but for what is recorded. */
    private volatile boolean pushedOnce;

    /**
     * Neovim has the lines of the whole push {@code write}: its changes from now on are of those
     * lines, and are applied. Nothing to do when that push gave up waiting before the answer came, and not
     * called for one that was refused ({@link BufferPort#setBufferLines}). On the thread that delivers
     * Neovim's changes, in order with them.
     */
    private synchronized void written(Object write) {
        if (awaitedWrite == write) {
            neovimBehind = false; // before a change is applied, which may set it again
            awaitedWrite = null;
        }
    }

    /** See {@link ChangedLines#COMPARE_WHOLE_UP_TO_LINES}; tests lower it to see the region push on short documents. */
    private int compareWholeUpToLines = ChangedLines.COMPARE_WHOLE_UP_TO_LINES;

    /** Sets {@link #compareWholeUpToLines} (tests). */
    void setCompareWholeUpToLines(int lines) {
        compareWholeUpToLines = lines;
    }

    /**
     * Makes the Neovim buffer equal to the document by writing only the lines changed since the
     * last push ({@link ChangedLines}): at {@code Esc} and at a sync point, the lines typed in insert
     * mode, not the whole document. Example: one line typed into a file of 100k lines reads and
     * writes that line, where {@link #pushDocumentToNeovim} reads Neovim's whole buffer (19 ms) to
     * find it. The whole document is pushed (and compared, which repairs any difference) when it has
     * at most {@link ChangedLines#COMPARE_WHOLE_UP_TO_LINES} lines, when the change may reach the
     * last line (its final line break), when nothing is known yet, or when Neovim's buffer cannot be
     * written in part.
     * Blocking RPC: not for the UI thread.
     */
    public void pushChangedLinesToNeovim() {
        if (closed) {
            pushAsClosed();
            return;
        }
        if (isAnotherAttached()) {
            return;
        }
        RegionPush push = null;
        try {
            push = onUi(() -> {
                if (document.getNumberOfLines() <= compareWholeUpToLines) {
                    return null; // cheap enough to compare all of it, which repairs any difference
                }
                ChangedLines.Region region = changedLines.region(document.getNumberOfLines(), endsWithLineBreak()
                        && FinalNewlines.of(document));
                if (region == null) {
                    return null;
                }
                changedLines.clear();
                // The region holds every split line: Neovim's applied changes count among the
                // changed lines, and a line above the region has the same number on both sides.
                splitLines.clear();
                changedLinesOnTheirWay = !region.isEmpty();
                return new RegionPush(region, region.isEmpty() ? List.of() : linesOf(region.first(), region.end()),
                        takeUnsent());
            });
            if (push == null) {
                // the whole document, or the UI is gone (then it does nothing)
                pushWhole("at Esc or a sync point", Integer.MAX_VALUE, null);
                return;
            }
            if (!push.region().isEmpty() && !session.setBufferRegion(push.region().first(),
                    push.region().unchangedAtEnd(), push.lines())) {
                putBack(push.unsent()); // for the whole push to take, in case it fails
                pushDocumentToNeovim(); // the record was cleared with the region read: nothing to check
                return;
            }
            neovimBehind = false;
            failedBefore = false;
            LOG.log(Level.FINE, "Pushed lines {0} to Neovim", push.region());
        } catch (Exception e) {
            // As for a failed whole push: Neovim may lack the typed lines, so its whole-buffer text
            // must not replace the document's, and the next push writes everything.
            pushFailed("the changed lines", push == null ? null : push.unsent(), e);
        } finally {
            changedLinesOnTheirWay = false; // after neovimBehind says how it ended
        }
    }

    /** Whether the document's last character is a line break ({@code \n} or {@code \r}); cheap, unlike {@code get()}. UI thread. */
    private boolean endsWithLineBreak() {
        int length = document.getLength();
        try {
            char last = length == 0 ? 0 : document.getChar(length - 1);
            return last == '\n' || last == '\r';
        } catch (BadLocationException e) {
            return false;
        }
    }

    /** What {@link #pushChangedLinesToNeovim} writes: the region, the document's lines in it, and what they give Neovim. */
    private record RegionPush(ChangedLines.Region region, List<String> lines, Unsent unsent) {
    }

    /** The document's lines {@code first .. end - 1}, without their line delimiters. UI thread. */
    private List<String> linesOf(int first, int end) {
        List<String> lines = new ArrayList<>(end - first);
        try {
            for (int line = first; line < end; line++) {
                IRegion info = document.getLineInformation(line);
                lines.add(document.get(info.getOffset(), info.getLength()));
            }
        } catch (BadLocationException e) {
            throw new IllegalStateException("line out of the document", e);
        }
        return lines;
    }


    /**
     * {@code read}'s result, read on the UI thread, where the document changes, so between two of
     * its events. Waits for the UI thread when called from another one; the UI thread never waits
     * for the session's threads, so this cannot deadlock.
     *
     * @return the result, or {@code null} if there is no UI any more or the synchronizer was closed
     */
    private <T> T onUi(Supplier<T> read) {
        if (ui.isUiThread()) {
            return read.get();
        }
        if (!ui.isAvailable()) {
            return null;
        }
        List<T> result = new ArrayList<>(1);
        ui.syncExec(() -> {
            if (!closed) {
                result.add(read.get());
            }
        });
        return result.isEmpty() ? null : result.get(0);
    }

    /**
     * Eclipse document to Neovim lines. The empty "line" after a final line break is not a
     * Neovim line, and a final newline is assumed. For reading a document's lines (its indentation);
     * a push uses {@link FinalNewlines#linesToPush}, which knows the document's final newline.
     */
    public static List<String> documentToLines(IDocument document) {
        return LineTextUtil.splitDocumentLines(document.get());
    }

    // ---- Neovim to Eclipse ----

    private void onNeovimBufferChange(BufferChange change) {
        if (closed) {
            passOn(change);
            return;
        }
        if (change.changesNothing()) {
            runOnUi(() -> runAfterApplyOnceSplit(change)); // in order with the changes before it
            return;
        }
        if (awaitedWrite != null) {
            droppedForWrite = true; // from before a push's write, which puts the document's lines in its place
            return;
        }
        if (!bufferHasText()) {
            // Neovim made the buffer anew (a plug-in wiped it) and has none of the text: not a change of
            // the document's lines, even for an editor that has followed Neovim all along. The push that
            // brings the text is on its way, unless it failed: then this asks for it again. (The first
            // load's own line event comes here too, but while its write is awaited: dropped above.)
            if (ui.isAvailable()) {
                ui.asyncExec(() -> {
                    dropChange(change);
                    if (neovimBehind) {
                        queueLocalPush();
                    }
                });
            }
            return;
        }
        if (!listening || (localPushPending.get() && session.isHoldingDocumentWork() && change.asLines() == null)) {
            // A Neovim change the document does not get. The second case is a key finishing a command
            // while Eclipse's own change waits for its push: the command was begun on the text from
            // before that change, and the push restores Neovim's buffer. Posted, not waited for:
            // there is nothing to apply in order. Not a macro (Eclipse edited between "@" and "q"):
            // applyChange finds the place of the lines it changed.
            if (ui.isAvailable()) {
                ui.asyncExec(() -> {
                    if (closed) {
                        passOn(change); // not listening because it closed just now
                    } else {
                        dropChange(change);
                    }
                });
            }
            return;
        }
        if (ui.isUiThread()) {
            applyChange(change);
        } else if (ui.isAvailable()) {
            // syncExec on purpose: the document must have the change before the next key is processed,
            // or the change after it would be applied by stale line numbers.
            ui.syncExec(() -> {
                if (closed) {
                    passOn(change); // closed while this waited for the UI thread
                } else {
                    applyChange(change);
                }
            });
        }
    }

    /** Whether Neovim's buffer got the document's text yet ({@link DocumentBuffer#isLoaded}). */
    private boolean bufferHasText() {
        return buffer == null || buffer.isLoaded();
    }

    /**
     * A change of Neovim's that came for this editor as it closed: the document's {@link #successor} gets
     * it. Example: {@code dd} and at once a switch to another editor. The change waits for the UI thread,
     * which is about to let go of this editor; lost here, the successor's push would put the line back in
     * Neovim. Not a whole text that follows a key: the key's own line events came before it. Nor a change
     * of a buffer without the document's text.
     */
    private void passOn(BufferChange change) {
        UnattachedDocumentSync next = successor;
        if (next != null && bufferHasText() && !change.changesNothing()
                && (change.lastLine() >= 0 || change.asLines() != null)) {
            next.takeOver(change);
        }
    }

    /**
     * The document does not get {@code change}: lines may differ anywhere until the next push, which
     * then writes everything and finds no drift to report, and Neovim's lines below it have other
     * numbers from now on. UI thread.
     */
    private void dropChange(BufferChange change) {
        changedLines.forget();
        if (change.lastLine() >= 0) {
            unpushed.dropped(splitLines.eclipseLine(change.firstLine()), splitLines.eclipseLine(change.lastLine()),
                    change.newLines().size(), document.getNumberOfLines());
            splitLines.replaced(change.firstLine(), change.lastLine(), change.newLines(), lineDelimiter(document));
        }
    }

    private void applyChange(BufferChange change) {
        if (awaitedWrite != null) {
            droppedForWrite = true; // a push read the document while this waited for the UI thread: as above
            return;
        }
        if (!listening) {
            dropChange(change); // as above
            return;
        }
        boolean fullBuffer = change.lastLine() < 0;
        if (fullBuffer && change.asLines() != null && (neovimBehind || !unpushed.isEmpty())) {
            // Eclipse edited the document while a macro played, or a push failed: the lines the macro
            // changed go in beside what Neovim lacks, and its whole text is skipped below.
            if (change.asLines() == BufferChange.ANYWHERE) {
                unpushed.neovimUnknown(); // the macro is lost, and Neovim's lines are not where they were
            } else {
                applyChange(change.asLines());
            }
        }
        // Neovim's line numbers, turned into the document's while a line is split (SplitLines), and
        // while Neovim lacks edits of Eclipse's (UnpushedEdits).
        int first = 0;
        int last = 0;
        lastRemoteLine = 0;
        if (!fullBuffer) {
            first = splitLines.eclipseLine(change.firstLine());
            last = splitLines.eclipseLine(change.lastLine());
            OptionalInt shift = unpushed.shift(first, last, document.getNumberOfLines());
            if (shift.isEmpty()) {
                LOG.fine(() -> "Neovim's change is to lines Eclipse edited too: the push of those follows: " + change);
                dropChange(change);
                queueLocalPush(); // on its way already, unless it failed
                return;
            }
            lastRemoteLine = last;
            first += shift.getAsInt();
            last += shift.getAsInt();
        }
        boolean eclipseAhead = !unpushed.isEmpty();
        // Neovim's whole text lacks what Eclipse did since: it would take that out of the document. The
        // push that follows makes the texts equal. What Neovim changed has come as lines before it.
        boolean skipped = fullBuffer && (neovimBehind || eclipseAhead);
        applyingRemote.set(true);
        changesWhileApplying = 0;
        Runnable caretAfterwards = null;
        try {
            boolean newline = FinalNewlines.of(document);
            String delimiter = lineDelimiter(document);
            if (skipped) {
                changedLines.forget(); // the next push writes everything
            }
            Edit edit;
            boolean forInsert = false; // the edit is the line break of an insert in an empty document
            int linesBefore = document.getNumberOfLines();
            int neovimLinesBefore = FinalNewlines.neovimLineCount(document, newline);
            int eclipseSpan; // how many document lines Neovim's new lines take, before the edit
            if (fullBuffer) {
                // Neovim's text as it is, carriage returns too: right even while lines are split.
                edit = skipped ? null : fullBufferEdit(document, change.newLines(), newline);
                forInsert = !skipped && edit == null && FinalNewlines.isToCome(document) && insertMode.getAsBoolean();
                if (forInsert) {
                    edit = new Edit(0, 0, delimiter);
                    undoSteps.close(); // a step of its own, which insertEnded can undo
                }
                splitLines.replacedAll(change.newLines(), delimiter);
                eclipseSpan = neovimLinesBefore;
                if (skipped) { // counted with the empty line after a final line break, as the document counts
                    unpushed.skippedText(change.newLines().size() + linesBefore - eclipseSpan, linesBefore);
                }
            } else {
                // Lines the document has already, but with other line breaks, stay: Neovim's split
                // of "\ra" into "" and "a" (BufferPort.splitLineBreaks) would otherwise turn the
                // document's "\r" into its delimiter, and a save would write another byte.
                edit = editBesideCopies(first, last, change.newLines());
                editKeepsCopies = edit != null;
                if (editKeepsCopies) {
                    edit = edit.length() == 0 && edit.text().isEmpty() ? null : edit;
                } else if (!hasLines(first, last, change.newLines())) {
                    edit = rangeEdit(document, new BufferChange(first, last, change.newLines()), newline);
                }
                splitLines.replaced(change.firstLine(), change.lastLine(), change.newLines(), delimiter);
                eclipseSpan = last - first;
            }
            Edit withFinalNewline = editKeepsCopies ? null
                    : FinalNewlines.withFinalNewlineAgain(document, edit, delimiter);
            if (withFinalNewline != null) {
                edit = withFinalNewline;
                newline = true;
            }
            // The line break of an insert goes behind the caret, though both are at the start of the text: to the caret
            // it is no change. Taken for a line put in above, it left the caret on line 2 (i, Esc, x, i typed fast).
            caretAfterwards = caretBeforeChange(forInsert ? null : edit, eclipseAhead);
            if (edit != null) {
                undoSteps.beforeRemoteChange(); // one undo step per Neovim command (see UndoSteps)
                long before = stamp(document);
                document.replace(edit.offset(), edit.length(), edit.text());
                if (forInsert && before != -1) {
                    lineBreakForInsert = new LineBreakForInsert(before, stamp(document));
                }
            }
            // The lines the new text takes now, as the document counts them (SplitLines.correct), less the empty
            // one after a final newline: u in a text Ctrl+A and Delete emptied brings the final newline back
            // too, and its empty line is no part of Neovim's last line.
            if (!skipped) { // a skipped full sync says nothing about the document
                splitLines.correct(fullBuffer ? 0 : change.firstLine(), change.newLines().size(),
                        eclipseSpan + FinalNewlines.neovimLineCount(document, newline) - neovimLinesBefore);
            }
            if (!fullBuffer) {
                afterNeovimsLines.accept(change.newLines());
            }
        } catch (Exception e) {
            changedLines.forget(); // the document lacks Neovim's change, wherever it was
            LOG.log(Level.WARNING, "Error applying Neovim change " + change, e);
        } finally {
            applyingRemote.set(false);
            editKeepsCopies = false;
            restoreCaret(caretAfterwards != null ? caretAfterwards : caretBeforeChange(null, eclipseAhead));
        }
        if (skipped) {
            queueLocalPush(); // on its way already, unless it failed
        }
        // More than one change: Eclipse reacted to Neovim's edit with edits of its own, inside the
        // same replace. In a linked rename (Alt+Shift+R), "x" on the name is copied to every other
        // occurrence; Neovim must get those copies, or its next edit would hit stale text. The
        // full-text sync Neovim sends after the key would also undo them, so those are skipped
        // until the push (in insert mode, the one when insert mode ends). That push runs before
        // Neovim takes the next key; what this key still changes on the line goes in beside the copies
        // (editBesideCopies).
        if (changesWhileApplying > 1) {
            neovimBehind = true;
            queueLocalPush();
            session.runBeforeNextKey(this::pushCopies);
        } else if (!splitLines.isEmpty()) {
            // A line of Neovim's holds a line break of Eclipse's: Neovim's "\ra" (Ctrl-V Ctrl-M, or
            // :s with nr2char(13)) is one line there and two here (SplitLines). Neovim splits its
            // line the same way (BufferPort.splitLineBreaks), so both count the same lines again;
            // the document keeps the "\r" as that line's break until Neovim's next whole text, which
            // gives it the file's own (OwnLineBreaks).
            //
            // Neovim is not marked behind: its text is right, only its line numbers differ, and
            // SplitLines translates them, so its full syncs still apply. The split runs on the input
            // thread, behind the keys sent so far, and needs no gate: it is one step in Neovim
            // between two keys, and its line events come in Neovim's order. Example: qa i Ctrl-V
            // Ctrl-M b Esc q, where Neovim types the whole insert (it is recording): each key's
            // line event lands on the right lines until the split, and the split's own events
            // change nothing here.
            requestSplit();
        }
        runAfterApplyOnceSplit(change);
    }

    /**
     * The edit for a change of Neovim's to a line with a linked rename's copies that Neovim does not
     * have yet: only what it changed, so that the copies stay ({@link LinkedCopies#neovimChanged}).
     * Example: a mapping to {@code ciwbar<Esc>} on a name of {@code foo = foo}. {@code null} for any
     * other line, and where the change has no place beside the copies: Neovim's line is then taken as
     * it is, which ends the rename. UI thread.
     */
    private Edit editBesideCopies(int first, int last, List<String> lines) throws BadLocationException {
        if (last != first + 1 || lines.size() != 1 || lines.get(0).indexOf('\r') >= 0 || !linkedCopies.isCopiedTo(first)) {
            return null;
        }
        Edit inLine = linkedCopies.neovimChanged(first, lines.get(0));
        return inLine == null ? null
                : new Edit(document.getLineOffset(first) + inLine.offset(), inLine.length(), inLine.text());
    }

    /**
     * Whether the document's lines {@code first .. last - 1} read {@code lines}, line delimiters
     * aside. Only when their count matches and they are inside the document. UI thread.
     */
    private boolean hasLines(int first, int last, List<String> lines) {
        if (last - first != lines.size() || lines.isEmpty() || last > document.getNumberOfLines()) {
            return false;
        }
        try {
            for (int i = 0; i < lines.size(); i++) {
                IRegion line = document.getLineInformation(first + i);
                if (!document.get(line.getOffset(), line.getLength()).equals(lines.get(i))) {
                    return false;
                }
            }
            return true;
        } catch (BadLocationException e) {
            return false;
        }
    }

    /** A split is queued on the input thread and has not run yet (see {@link #requestSplit}). */
    private final AtomicBoolean splitPending = new AtomicBoolean(false);

    /** Queues Neovim's split of its lines at their carriage returns, once for several changes. UI thread. */
    private void requestSplit() {
        if (closed || !splitPending.compareAndSet(false, true)) {
            return;
        }
        session.runAsync("split Neovim's lines at carriage returns", () -> {
            splitPending.set(false);
            if (closed) {
                return;
            }
            try {
                // Read when it runs, on the UI thread: the lines events applied since are in it.
                Map<Integer, List<String>> parts = onUi(this::splitParts);
                if (parts != null && !parts.isEmpty()) {
                    session.splitLineBreaks(buffer, parts); // this document's, even if no longer attached
                }
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Could not split Neovim's lines at their carriage returns; "
                        + "Neovim gets Eclipse's lines instead", e);
                neovimBehind = true;
                queueLocalPush();
            }
        });
    }

    /**
     * For each split Neovim line (0-based), the document's lines it is shown as: what Neovim's line
     * becomes. Example: Neovim's line 1 "beta1\r2x" is the document's lines 1 and 2, "beta1" and
     * "2x". Read from the document, not cut at each "\r", since the document decides: a "\r" typed
     * before a "\n" stays a line of its own there ({@link SplitLines#correct}). UI thread.
     */
    private Map<Integer, List<String>> splitParts() {
        Map<Integer, List<String>> parts = new TreeMap<>();
        for (Map.Entry<Integer, Integer> split : splitLines.splits().entrySet()) {
            int first = splitLines.eclipseLine(split.getKey());
            if (first + split.getValue() >= document.getNumberOfLines()) {
                continue; // not in the document (it changed since): left to a later change
            }
            parts.put(split.getKey(), linesOf(first, first + split.getValue() + 1));
        }
        return parts;
    }

    /**
     * Runs the change's after-apply action, or, while Neovim's lines are split differently, once
     * Neovim has split them. The action lets Eclipse type (the handshake at an insert's start and at
     * a hand-back); Eclipse's caret must first be where Neovim's cursor is in Eclipse's lines.
     * Example: Ctrl-R Ctrl-R a, register a holding "1\r2", in an insert Eclipse types: the hand-back
     * sync has "beta1\r2", Neovim's cursor is after the 2 on its line 2, but that is Eclipse's line 3.
     * Behind the split, the caret goes to the cursor the split reports, and then Eclipse types.
     */
    private void runAfterApplyOnceSplit(BufferChange change) {
        if (change.afterApply() == null || (splitLines.isEmpty() && !splitPending.get())) {
            runAfterApply(change);
            return;
        }
        session.runAsync("let Eclipse type after the split", () -> {
            if (!closed && ui.isAvailable()) {
                ui.asyncExec(() -> {
                    restoreCaret(caretBeforeChange(null, !unpushed.isEmpty()));
                    runAfterApply(change);
                });
            }
        });
    }

    private void runAfterApply(BufferChange change) {
        if (change.afterApply() != null && listening && !closed) {
            change.afterApply().run(); // e.g. the session lets Eclipse type once insert mode's sync has landed
        }
    }

    /**
     * The edit that makes {@code document} read {@code newLines} (Neovim's whole buffer), or
     * {@code null} when it already does. Also used by {@link UnattachedDocumentSync}. Lines that read
     * the same keep their own line breaks, in a file with both kinds ({@link LineRangeEdit}).
     *
     * <p>A final newline the document lacks is put back. But an empty document stays empty while Neovim has its one
     * empty line: {@code ggdG} removes every line of {@code "one\ntwo\n"}, and the full sync that {@code i} or
     * {@code x} sends then changes nothing, so the file is not marked as changed, as in Vim. The final newline
     * comes with the first text: here with Neovim's, else at the start of the insert ({@link #lineBreakForInsert}).
     *
     * @param finalNewline whether the text ends with a final newline after the last line, as
     *                     remembered for the document ({@link FinalNewlines})
     */
    static Edit fullBufferEdit(IDocument document, List<String> newLines, boolean finalNewline) {
        String current = document.get();
        List<String> lines = LineTextUtil.nonEmptyLines(newLines);
        if (current.isEmpty() && lines.equals(List.of(""))) {
            return null;
        }
        if (!OwnLineBreaks.kept(document, lines) || (finalNewline && !LineTextUtil.endsWithLineBreak(current))) {
            // One delimiter for all; or not a change of lines only: the final newline is missing too.
            return TextDiff.documentEdit(current,
                    LineTextUtil.linesToDocumentText(lines, lineDelimiter(document), finalNewline));
        }
        // null when nothing changed: no spurious dirty flag. With the count: the document may take "\r\n" as
        // two line breaks (SplitLines.correct).
        boolean same = document.getNumberOfLines() == lines.size() + (finalNewline ? 1 : 0)
                && LineTextUtil.reads(current, lines, finalNewline);
        return same ? null : LineRangeEdit.compute(new DocumentLineSource(document), 0, -1, lines, lineDelimiter(document), finalNewline, true);
    }

    /** The edit that applies Neovim's line-range change to {@code document}; see {@link #fullBufferEdit}. */
    static Edit rangeEdit(IDocument document, BufferChange change, boolean finalNewline) {
        return LineRangeEdit.compute(new DocumentLineSource(document), change.firstLine(), change.lastLine(),
                change.newLines(), lineDelimiter(document), finalNewline,
                OwnLineBreaks.kept(document, change.newLines()));
    }

    /** See {@link CaretKeeper#beforeChange}; a failure costs the caret's place, never Neovim's change. */
    private Runnable caretBeforeChange(Edit edit, boolean eclipseAhead) {
        CaretKeeper keeper = caretKeeper;
        if (keeper != null && !closed) {
            try {
                return keeper.beforeChange(edit, eclipseAhead);
            } catch (Exception e) {
                LOG.log(Level.FINE, "The caret before Neovim's change", e);
            }
        }
        return () -> { };
    }

    private void restoreCaret(Runnable afterwards) {
        if (!closed) {
            try {
                afterwards.run();
            } catch (Exception e) {
                LOG.log(Level.FINE, "The caret after Neovim's change", e);
            }
        }
    }

    /** Read on the UI thread (waiting for it when called from another), as the push reads the lines. */
    @Override
    public long documentStamp() {
        Long stamp = onUi(() -> stampOf(document));
        return stamp == null ? DocumentBuffer.NO_STAMP : stamp;
    }

    /** {@code document}'s modification stamp, or {@code DocumentBuffer.NO_STAMP} if it keeps none. */
    static long stampOf(IDocument document) {
        if (document instanceof IDocumentExtension4 ext4) {
            long stamp = ext4.getModificationStamp();
            return stamp == IDocumentExtension4.UNKNOWN_MODIFICATION_STAMP ? DocumentBuffer.NO_STAMP : stamp;
        }
        return DocumentBuffer.NO_STAMP;
    }

    /** How far {@link #lineDelimiter} looks past a lone {@code \r} for the file's real delimiter. */
    private static final int DELIMITER_SEARCH_LINES = 1000;

    /**
     * The delimiter that ends the document's lines, for the lines Neovim's changes add.
     *
     * <p>A JFace document's default delimiter is its first line's. A {@code \r} that Neovim keeps
     * inside a line ({@link SplitLines}) also ends a line here, so after {@code Ctrl-V Ctrl-M} on
     * line 1 of a {@code \n} file that first delimiter is {@code \r}, and Neovim's next full sync
     * would join every line with {@code \r}. So a lone {@code \r} counts only when no line below
     * (in the next {@value #DELIMITER_SEARCH_LINES}) ends in {@code \n} or {@code \r\n}: a file
     * that really uses {@code \r} alone (classic Mac OS) still gets it.
     */
    static String lineDelimiter(IDocument document) {
        if (document instanceof IDocumentExtension4 ext4) {
            String delim = ext4.getDefaultLineDelimiter();
            if ("\r".equals(delim)) {
                return delimiterPastCarriageReturns(document);
            }
            if (delim != null && !delim.isEmpty()) {
                return delim;
            }
        }
        return delimiterPastCarriageReturns(document);
    }

    /** The first line delimiter other than {@code \r}, else {@code \r}, else the platform's. */
    private static String delimiterPastCarriageReturns(IDocument document) {
        try {
            int lines = Math.min(document.getNumberOfLines(), DELIMITER_SEARCH_LINES);
            boolean carriageReturn = false;
            for (int line = 0; line < lines; line++) {
                String delim = document.getLineDelimiter(line);
                if ("\r".equals(delim)) {
                    carriageReturn = true;
                } else if (delim != null && !delim.isEmpty()) {
                    return delim;
                }
            }
            if (carriageReturn) {
                return "\r";
            }
        } catch (BadLocationException ignored) {
            // fall through to the platform default
        }
        return LineTextUtil.platformLineDelimiter();
    }

    /**
     * Ends the undo step of Neovim's latest changes, on the UI thread, without waiting for it: a key
     * must not wait for the UI. Changes applied before (with {@code syncExec}) are in the step; the
     * UI thread runs this after them.
     */
    private void closeUndoStepSoon() {
        if (ui.isUiThread()) {
            undoSteps.close();
        } else if (ui.isAvailable()) {
            ui.asyncExec(undoSteps::close);
        }
    }

    private void runOnUi(Runnable r) {
        if (!ui.isAvailable()) {
            return;
        }
        if (ui.isUiThread()) {
            r.run();
        } else {
            ui.syncExec(() -> {
                if (!closed) {
                    r.run();
                }
            });
        }
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    /**
     * {@code successor} carries the document's changes from this synchronizer's {@link #close} on: it is
     * told then what Neovim has of them, and gets the changes of Neovim's still on their way to this one.
     * Not called: nobody does (the editor got another document). UI thread.
     */
    public void handOverTo(UnattachedDocumentSync successor) {
        this.successor = successor;
    }

    @Override
    public void close() {
        UnattachedDocumentSync next = closed ? null : successor;
        try {
            if (next != null) {
                // First: from then on the session sends Neovim's changes there, and one that still comes
                // here finds the successor ready for it (passOn).
                next.detach(neovimText(), unsentEdits());
            }
        } finally {
            closed = true;
        }
        listening = false;
        session.removeBufferChangeListener(bufferChangeListener);
        session.removeInputHandledListener(inputHandledListener);
        document.removeDocumentListener(localChangeListener);
        document.removeDocumentListener(changedLinesListener);
        closeUndoStepSoon();
    }
}
