// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.OptionalInt;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPos;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.EclipseSelection;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DocumentPush;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;

/**
 * Keeps the editor's caret and Neovim's cursor in the same place, in both directions:
 * <ul>
 *   <li><b>Neovim to Eclipse</b> ({@link #showNeovimCursor}): after {@code j}, {@code w},
 *       {@code gg} ... the caret moves to where Neovim put the cursor.</li>
 *   <li><b>Eclipse to Neovim</b>: any caret move in the widget moves Neovim's cursor (to the
 *       start of the selection when Eclipse selected text). In normal and visual mode the left
 *       mouse button does not move the caret: it goes to Neovim's own mouse ({@link NeovimMouse}),
 *       and the cursor comes back the other way; clicks in insert mode and Eclipse's own caret
 *       moves (Open Declaration, a search hit) still come through here.</li>
 * </ul>
 *
 * <p><b>The echo problem.</b> Moving the caret from Neovim's side fires the widget's caret listener,
 * which would send the same position straight back to Neovim (and, while Neovim is mid-command,
 * could move its cursor at the wrong moment). So every caret change that comes from Neovim runs
 * inside {@link #runAsFromNeovim}, and the listener ignores changes made while it runs. The same goes
 * for document rewrites applied from Neovim ({@code IDocument.set} resets the caret to 0): those are
 * recognized by {@code applyingRemoteChange}.
 *
 * <p><b>While Eclipse types, Neovim's cursor reports are dropped</b> ({@link #onNeovimCursor}).
 * In insert mode Eclipse types and Neovim gets the text only at {@code Esc}, so Neovim's lines are
 * out of date. The caret moves still reach Neovim, which clamps them to its old lines and reports
 * the clamped place back. Example: after {@code O} above a class's {@code }} and a method typed
 * with Enter (JDT then adds two lines), the caret went to column 5 of the new line, Neovim's line
 * there was still {@code }}, so it reported column 1, and the caret jumped there. No key reaches
 * Neovim while Eclipse types, so such a report is only that echo. At {@code Esc} the text is pushed
 * and Neovim's cursor is right again.
 *
 * <p><b>While a change of Eclipse's is pushed, they are held back</b> ({@link #pushThenPlaceCursor}).
 * Lines written above Neovim's cursor push it down, and Neovim reports the new place. Example:
 * {@code ggdd}, then Eclipse's undo: the line comes back above Neovim's cursor, which is then on
 * line 2, while Eclipse's caret is on the restored line 1. Followed, the report would move the caret
 * to line 2 just before it is read to say where Neovim's cursor belongs, and the next {@code dd}
 * would delete the wrong line.
 *
 * <p><b>A cursor a plug-in moved as it ended an insert stays where it is</b> ({@link #pushTypedText}), and
 * the caret goes there: the one push after which the caret does not decide.
 *
 * <p>Neovim columns are UTF-8 bytes, Eclipse columns UTF-16 chars; {@link DocumentPositions}
 * converts between them. The caret is seen through {@link EditorCaret}, in document offsets (the
 * widget's own offsets leave out folded code), so this class is tested without a widget. Created
 * and disposed on the UI thread.
 */
final class CaretSync implements DocumentPush.Caret {

    private static final Logger LOG = Logger.getLogger(CaretSync.class.getName());

    private final EditorCaret caret;
    private final CursorPort session;
    private final UiExecutor ui;
    /** The editor's current document (may be {@code null}). */
    private final Supplier<IDocument> document;
    /** Whether caret moves in Eclipse should reach Neovim (Neovim mode on). */
    private final BooleanSupplier followEclipseCaret;
    /** True while the synchronizer applies a change from Neovim to the document. */
    private final BooleanSupplier applyingRemoteChange;
    /** True while Eclipse makes a change to the document that a push follows ({@link #leaveCursorToPushDuring}). */
    private BooleanSupplier eclipseEditing = () -> false;
    /** True while Eclipse types in insert mode: Neovim's cursor reports are then dropped. */
    private BooleanSupplier eclipseTyping = () -> false;

    private volatile boolean disposed;
    /**
     * Set while an attach push places Neovim's cursor at the caret ({@code sync/DocumentPush}, "The
     * caret stays put meanwhile"): Neovim's reports until then are of a cursor about to move.
     */
    private volatile boolean placingNeovimCursor;
    /**
     * Counts the changes of Neovim's that went into the document while its cursor was to be placed at
     * the caret: a caret read before one may be of another line now. Written on the UI thread.
     */
    private volatile int changesWhilePlacing;
    /** {@link #changesWhilePlacing} as an attach last read the caret. */
    private volatile int changesAttachSaw;
    /** Guards {@link #pushingEclipseChange} and {@link #heldReport}: the reader thread reports meanwhile. */
    private final Object pushLock = new Object();
    /**
     * Set while a change of Eclipse's is pushed and Neovim's cursor placed after it
     * ({@link #pushThenPlaceCursor}), and for the text of an insert Neovim ended already from the end of
     * that insert ({@link #holdNeovimCursor}). Not {@link #placingNeovimCursor}: an attach may set that one
     * on the UI thread while such a push still runs, and the end of this push must not clear it.
     */
    private boolean pushingEclipseChange;
    /** The newest report that came while {@link #pushingEclipseChange}, or {@code null}. */
    private CursorPos heldReport;
    private IntFunction<OptionalInt> documentLine = OptionalInt::of;
    private ColumnFinder documentColumn = (line, byteColumn) -> OptionalInt.empty();
    /** Set while a caret change from Neovim is applied, so the listener does not echo it back. */
    private volatile boolean applyingFromNeovim;

    private final Runnable moveListener = this::onEclipseCaretMoved;

    CaretSync(EditorCaret caret, CursorPort session, UiExecutor ui, Supplier<IDocument> document,
            BooleanSupplier followEclipseCaret, BooleanSupplier applyingRemoteChange) {
        this.caret = caret;
        this.session = session;
        this.ui = ui;
        this.document = document;
        this.followEclipseCaret = followEclipseCaret;
        this.applyingRemoteChange = applyingRemoteChange;
        caret.addMoveListener(moveListener);
    }

    /** Drops Neovim's cursor reports from now on (an attach push places the cursor). Any thread. */
    @Override
    public void ignoreNeovimCursor() {
        changesAttachSaw = changesWhilePlacing;
        placingNeovimCursor = true;
    }

    /** See {@link DocumentPush.Caret#afterNeovimChange}. Waits for the UI thread: input thread only. */
    @Override
    public CursorPos afterNeovimChange() {
        int changes = changesWhilePlacing; // before the caret is read: one in between is seen next time
        if (changes == changesAttachSaw) {
            return null;
        }
        changesAttachSaw = changes;
        return cursorFromCaret();
    }

    /** Takes Neovim's cursor reports again. Any thread. */
    @Override
    public void followNeovimCursor() {
        placingNeovimCursor = false;
    }

    /**
     * Whether an attach push is placing Neovim's cursor at the caret ({@link #ignoreNeovimCursor}).
     * The editor's viewport drops Neovim's top lines for the same span. Any thread.
     */
    boolean isPlacingNeovimCursor() {
        return placingNeovimCursor;
    }

    /**
     * Sets which of the document's lines Neovim's cursor line is (both 0-based), empty for none
     * ({@code BufferSynchronizer.documentLineOf}). Example: {@code dd}, then at once an undo of
     * Eclipse's that adds a line above: Neovim reports its cursor on line 2 before it has that line,
     * and the caret belongs on line 3. On a line Eclipse edited the caret stays where it is, and the
     * push places Neovim's cursor there. Called once, at setup.
     */
    void findNeovimLinesWith(IntFunction<OptionalInt> documentLine) {
        this.documentLine = documentLine;
    }

    /** Finds the column Neovim's cursor is in on a line that reads differently in Neovim ({@link #findNeovimColumnsWith}). */
    @FunctionalInterface
    interface ColumnFinder {
        /**
         * @param documentLine     0-based
         * @param neovimByteColumn 0-based
         * @return the document's column in characters; empty when the line reads the same in Neovim
         */
        OptionalInt find(int documentLine, int neovimByteColumn);
    }

    /**
     * Sets how Neovim's column is found on a line to which a linked rename copied Neovim's change
     * ({@code BufferSynchronizer.documentColumnOf}). Example: {@code ciw} on the second name of
     * {@code foo = foo;}: Neovim's cursor is in column 6, and Eclipse, which emptied the first name
     * too, must type in column 3. Called once, at setup.
     */
    void findNeovimColumnsWith(ColumnFinder documentColumn) {
        this.documentColumn = documentColumn;
    }

    /** See the class comment, <em>While Eclipse types</em>. Called once, at setup. */
    void dropNeovimCursorWhile(BooleanSupplier eclipseTyping) {
        this.eclipseTyping = eclipseTyping;
    }

    /**
     * Sets when Eclipse is in the middle of a change to the document that a push follows
     * ({@code BufferSynchronizer.isEclipseEditing}). The widget moves the caret along with its text then,
     * and that move is not sent: it counts lines Neovim does not have yet. The push, which comes after,
     * places Neovim's cursor at the caret ({@link #pushThenPlaceCursor}). Example: the caret on line 2,
     * and Organize Imports adds three lines above it. Sent, "line 5" put Neovim's cursor on line 5 of the
     * old text; its report, three lines lower in the document, moved the caret to line 8, and {@code dd}
     * deleted that line. A move Eclipse makes once the change is done is sent, behind the push: its undo
     * selects the line it brought back. Called once, at setup.
     */
    void leaveCursorToPushDuring(BooleanSupplier eclipseEditing) {
        this.eclipseEditing = eclipseEditing;
    }

    /**
     * A cursor Neovim reported (after a key, or a {@code CursorMoved}/{@code CursorMovedI} event):
     * moves the caret there, unless Eclipse is typing or one of its changes is being pushed (see
     * the class comment). Any thread.
     */
    void onNeovimCursor(CursorPos pos) {
        if (eclipseTyping.getAsBoolean() || placingNeovimCursor) {
            return;
        }
        synchronized (pushLock) {
            if (pushingEclipseChange) {
                heldReport = pos;
                return;
            }
        }
        showNeovimCursor(pos);
    }

    /**
     * The caret through a change of Neovim's that goes into the document now: call before the change,
     * and run the answer after it. UI thread.
     *
     * <p>Normally the caret goes to Neovim's cursor. Not while that cursor is about to be placed at
     * the caret ({@link #pushThenPlaceCursor}, an attach): Neovim's last report is then out of date,
     * and the caret is what says where the cursor belongs, so it stays on its text
     * ({@link #offsetAfter}). Example: a plug-in answers Eclipse's undo with an edit of its own, which
     * reaches the document before the cursor is placed. Nor while an edit of Eclipse's waits for its
     * push, which places the cursor: with a line added above, Neovim's line 3 is the document's line 4.
     *
     * @param edit         the change, or {@code null} when the document has it already
     * @param eclipseAhead whether Eclipse edited the document and Neovim does not have that yet
     * @param neovimCursor Neovim's last reported cursor, read after the change
     */
    Runnable beforeNeovimChange(Edit edit, boolean eclipseAhead, Supplier<CursorPos> neovimCursor) {
        boolean attaching = placingNeovimCursor;
        synchronized (pushLock) {
            if (!attaching && !pushingEclipseChange && !eclipseAhead) {
                return () -> showNeovimCursor(neovimCursor.get());
            }
        }
        IDocument doc = document.get();
        if (edit == null || disposed || caret.isDisposed() || doc == null) {
            return () -> { };
        }
        IntSupplier belongs = offsetAfter(doc, edit, cursorModelOffset());
        return () -> {
            int offset = belongs.getAsInt();
            if (cursorModelOffset() != offset) { // the widget put it elsewhere (see offsetAfter)
                runAsFromNeovim(() -> caret.moveCaret(offset));
            }
            changesWhilePlacing++;
        };
    }

    /**
     * Where {@code offset} is after {@code edit}, as Neovim keeps its cursor through a change of lines:
     * before the edit where it was, after it moved along with its text, and inside it on the same line
     * and column. The widget differs in two cases. It puts a caret inside the replaced text at the
     * end of the new text; one edit reaches from the first to the last line that differ, so a
     * formatter that changes lines 2 and 10 would move a caret on line 5 to line 10. And it leaves a
     * caret at a line's start where it is when a line is inserted there, so on the new line.
     *
     * @return the offset, to be read once the edit is made
     */
    private static IntSupplier offsetAfter(IDocument doc, Edit edit, int offset) {
        boolean lineInsertedHere = edit.length() == 0 && offset == edit.offset()
                && (edit.text().endsWith("\n") || edit.text().endsWith("\r"));
        if (offset <= edit.offset() && !lineInsertedHere) {
            return () -> offset;
        }
        if (offset >= edit.offset() + edit.length()) {
            return () -> offset + edit.text().length() - edit.length();
        }
        try {
            int line = doc.getLineOfOffset(offset);
            int column = offset - doc.getLineOffset(line);
            return () -> {
                try {
                    IRegion now = doc.getLineInformation(Math.min(line, doc.getNumberOfLines() - 1));
                    return now.getOffset() + Math.min(column, now.getLength());
                } catch (BadLocationException e) {
                    return Math.min(offset, doc.getLength());
                }
            };
        } catch (BadLocationException e) {
            return () -> Math.min(offset, doc.getLength());
        }
    }

    /**
     * Moves the caret to Neovim's cursor. Any thread: applied at once on the UI thread (so nothing
     * can interleave after a document edit and leave the caret at 0), else posted to it.
     */
    void showNeovimCursor(CursorPos pos) {
        if (pos == null || disposed) {
            return;
        }
        if (!ui.isAvailable()) {
            return;
        }
        if (ui.isUiThread()) {
            applyOnUi(pos);
        } else {
            ui.asyncExec(() -> applyOnUi(pos));
        }
    }

    private void applyOnUi(CursorPos pos) {
        if (disposed || caret.isDisposed()) {
            return;
        }
        runAsFromNeovim(() -> {
            try {
                IDocument doc = document.get();
                if (doc == null || doc.getNumberOfLines() <= 0) {
                    return;
                }
                OptionalInt line = documentLine.apply(pos.line1Based() - 1);
                if (line.isEmpty()) {
                    return;
                }
                OptionalInt column = documentColumn.find(line.getAsInt(), pos.col0Based());
                int offset = Math.min(column.isPresent()
                        ? doc.getLineOffset(line.getAsInt()) + column.getAsInt()
                        : DocumentPositions.byteColToOffset(doc, line.getAsInt() + 1, pos.col0Based()), doc.getLength());
                caret.moveCaret(offset); // unfolds code the cursor moved into
            } catch (Exception e) {
                LOG.log(Level.FINE, "Cursor apply failed", e);
            }
        });
    }

    /** Runs a caret or selection change that comes from Neovim, so that it is not echoed back. UI thread. */
    void runAsFromNeovim(Runnable change) {
        applyingFromNeovim = true;
        try {
            change.run();
        } finally {
            applyingFromNeovim = false;
        }
    }

    /** The user clicked or moved the caret in Eclipse: push the position to Neovim. */
    private void onEclipseCaretMoved() {
        if (disposed || applyingFromNeovim || caret.isDisposed() || !followEclipseCaret.getAsBoolean()
                || applyingRemoteChange.getAsBoolean() || eclipseEditing.getAsBoolean()) {
            return;
        }
        try {
            EclipseSelection now = selected(document.get());
            if (now.last() == null) {
                session.setCursorAsync(now.first().line1Based(), now.first().col0Based());
            } else {
                session.followSelectionAsync(now);
            }
        } catch (Exception e) {
            LOG.log(Level.FINE, "Eclipse→Neovim cursor failed", e);
        }
    }

    /**
     * Where Neovim's cursor belongs, as a document offset: the start of Eclipse's selection when
     * there is one, else the caret. Eclipse's undo selects the text it brings back, with the caret
     * after it (on the next line when a whole line comes back), while Vim's {@code u} puts the
     * cursor on the restored line. UI thread.
     */
    private int cursorModelOffset() {
        return caret.selectionLength() > 0 ? caret.selectionStart() : caret.caretOffset();
    }

    /** Eclipse's selection now, as Neovim's positions. UI thread. */
    private EclipseSelection selected(IDocument doc) throws BadLocationException {
        int length = caret.selectionLength();
        if (length == 0) {
            return EclipseSelection.none(position(doc, cursorModelOffset()));
        }
        int start = caret.selectionStart();
        int after = start + length;
        // The last character's own place: of an emoji's two chars the first, whose column is the emoji's.
        int last = length > 1 && Character.isLowSurrogate(doc.getChar(after - 1)) ? after - 2 : after - 1;
        return new EclipseSelection(position(doc, start), position(doc, last), position(doc, after),
                caret.caretOffset() == start);
    }

    private static CursorPos position(IDocument doc, int offset) {
        int[] lineCol = DocumentPositions.offsetToCursor(doc, offset);
        return new CursorPos(lineCol[0], lineCol[1]);
    }

    /**
     * A push is about to be queued ({@link #pushThenPlaceCursor}): the caret follows no report of
     * Neovim's from now on, as during the push, until {@link #releaseNeovimCursor}. For the text of an
     * insert Neovim ended: cursor moves sent while Eclipse typed may still be on their way, and their
     * reports count Neovim's lines. Example: "AB", Enter above "alpha", "beta": the caret's line 2 is
     * "beta" in Neovim, and the caret would follow it there. Any thread, before the push is queued.
     */
    void holdNeovimCursor() {
        synchronized (pushLock) {
            pushingEclipseChange = true;
            heldReport = null;
        }
    }

    /**
     * Ends {@link #holdNeovimCursor}, behind the push: if none was needed, Neovim had the text, and
     * the caret goes to the last cursor it reported meanwhile. The session's input thread only.
     *
     * @param visual whether Neovim is in Visual mode by now: the selection it drew stays, since the cursor
     *               reported before it is out of date ({@code v} typed right behind the insert)
     */
    void releaseNeovimCursor(boolean visual) {
        synchronized (pushLock) {
            CursorPos held = heldReport;
            heldReport = null;
            pushingEclipseChange = false;
            if (held != null && !visual) {
                onNeovimCursor(held);
            }
        }
    }

    /**
     * Runs {@code push}, which gives Neovim a change Eclipse made, then moves Neovim's cursor to
     * {@link #cursorModelOffset()}, and in visual mode both ends of its selection to Eclipse's
     * ({@link CursorPort#followSelection}): the push can move that cursor (lines inserted above it push it
     * down) without moving Eclipse's caret. Until the cursor is placed the caret follows no report
     * of Neovim's, so the caret read here is the one Eclipse's change left (see the class comment).
     * Blocking: the session's input thread only.
     */
    void pushThenPlaceCursor(Runnable push) {
        pushThenPlaceCursor(push, false);
    }

    /**
     * {@link #pushThenPlaceCursor} for the text of an insert Neovim ended: if the plug-in that ended it
     * also moved the cursor, the cursor stays there, and the caret goes to it. Example: {@code <Esc>o}
     * after "AB" typed on "alpha": Neovim gets "ABalpha", and the next letters go on the new line below.
     * Blocking: the session's input thread only.
     *
     * @param endedInsert which insert ({@link CursorPort#hasNeovimMovedCursor})
     */
    void pushTypedText(Runnable push, long endedInsert) {
        pushThenPlaceCursor(push, session.hasNeovimMovedCursor(endedInsert));
    }

    private void pushThenPlaceCursor(Runnable push, boolean neovimMovedCursor) {
        synchronized (pushLock) {
            pushingEclipseChange = true;
            heldReport = null;
        }
        CursorPos placed = null;
        try {
            push.run();
            if (!neovimMovedCursor || !keepNeovimCursor()) {
                placed = placeNeovimCursor();
            }
        } finally {
            synchronized (pushLock) { // a newer report waits, so it is followed after the held one
                CursorPos held = heldReport;
                heldReport = null;
                pushingEclipseChange = false;
                // A report of another line than the placed one is of the push, and out of date. One
                // of the same line can be where Neovim put the placed cursor: with the caret after a
                // line's last letter, Neovim's cursor goes on that letter in normal mode, and the
                // caret follows. It can have come before the placing, and be the only one: when the
                // push itself moved the cursor to that letter, placing it there again moves nothing,
                // and Neovim reports nothing more. If nothing was placed, the caret goes where
                // Neovim's cursor is.
                if (held != null && (placed == null || held.line1Based() == placed.line1Based())) {
                    onNeovimCursor(held);
                }
            }
        }
    }

    /** {@link CursorPort#keepNeovimCursor}; the report it brings is held as any is, until the push is done. */
    private boolean keepNeovimCursor() {
        CursorPos at = cursorFromCaret();
        return at != null && session.keepNeovimCursor(at.line1Based());
    }

    /**
     * Moves Neovim's cursor to {@link #cursorModelOffset()} now, and again if a change of Neovim's
     * went into the document since the caret was read. Example: the caret is read on line 1; a plug-in
     * puts a header above it, and the caret moves along to line 2; then Neovim's cursor is placed on
     * line 1, the header. Such a change is in the document once the placing is answered: Neovim sends
     * both on one channel, in order.
     *
     * @return where the cursor was placed, or {@code null} if it was not
     */
    private CursorPos placeNeovimCursor() {
        try {
            CursorPos placed = null;
            for (int placing = 0; placing < DocumentPush.CURSOR_PLACINGS; placing++) {
                int changes = changesWhilePlacing; // before the read: see afterNeovimChange
                EclipseSelection now = selectedFromCaret();
                if (now == null) {
                    break;
                }
                session.followSelection(now);
                placed = now.first();
                if (changes == changesWhilePlacing) {
                    break;
                }
            }
            return placed;
        } catch (Exception e) {
            LOG.log(Level.FINE, "Eclipse→Neovim cursor after a push failed", e);
            return null;
        }
    }

    /**
     * {@link #cursorModelOffset()} as a position of Neovim's. The caret is read on the UI thread,
     * which waits until Eclipse has finished what it is doing (an undo changes the document first
     * and selects after). Not for the UI thread.
     *
     * @return {@code null} if the editor or the UI is gone
     */
    private CursorPos cursorFromCaret() {
        EclipseSelection now = selectedFromCaret();
        return now == null ? null : now.first();
    }

    /** As {@link #cursorFromCaret}, with the selection's end. */
    private EclipseSelection selectedFromCaret() {
        if (disposed || !ui.isAvailable()) {
            return null;
        }
        EclipseSelection[] now = new EclipseSelection[1];
        ui.syncExec(() -> {
            IDocument doc = document.get();
            if (!disposed && !caret.isDisposed() && doc != null) {
                try {
                    now[0] = selected(doc);
                } catch (BadLocationException e) {
                    LOG.log(Level.FINE, "Eclipse's selection is outside the document", e);
                }
            }
        });
        return now[0];
    }

    /** Stops both directions. UI thread. */
    void dispose() {
        disposed = true;
        if (!caret.isDisposed()) {
            caret.removeMoveListener(moveListener);
        }
    }
}
