// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.text.IDocument;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPos;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DocumentPush;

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
    /** True while Eclipse types in insert mode: Neovim's cursor reports are then dropped. */
    private BooleanSupplier eclipseTyping = () -> false;

    private volatile boolean disposed;
    /**
     * Set while an attach push places Neovim's cursor at the caret ({@code sync/DocumentPush}, "The
     * caret stays put meanwhile"): Neovim's reports until then are of a cursor about to move.
     */
    private volatile boolean placingNeovimCursor;
    /** Guards {@link #pushingEclipseChange} and {@link #heldReport}: the reader thread reports meanwhile. */
    private final Object pushLock = new Object();
    /**
     * Set while a change of Eclipse's is pushed and Neovim's cursor placed after it
     * ({@link #pushThenPlaceCursor}). Not {@link #placingNeovimCursor}: an attach may set that one
     * on the UI thread while such a push still runs, and the end of this push must not clear it.
     */
    private boolean pushingEclipseChange;
    /** The newest report that came while {@link #pushingEclipseChange}, or {@code null}. */
    private CursorPos heldReport;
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
        placingNeovimCursor = true;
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

    /** See the class comment, <em>While Eclipse types</em>. Called once, at setup. */
    void dropNeovimCursorWhile(BooleanSupplier eclipseTyping) {
        this.eclipseTyping = eclipseTyping;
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
                int offset = Math.min(DocumentPositions.byteColToOffset(doc, pos.line1Based(), pos.col0Based()),
                        doc.getLength());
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
                || applyingRemoteChange.getAsBoolean()) {
            return;
        }
        try {
            int[] lineCol = DocumentPositions.offsetToCursor(document.get(), cursorModelOffset());
            session.setCursorAsync(lineCol[0], lineCol[1]);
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

    /**
     * Runs {@code push}, which gives Neovim a change Eclipse made, then moves Neovim's cursor to
     * {@link #cursorModelOffset()}: the push can move that cursor (lines inserted above it push it
     * down) without moving Eclipse's caret. Until the cursor is placed the caret follows no report
     * of Neovim's, so the caret read here is the one Eclipse's change left (see the class comment).
     * Blocking: the session's input thread only.
     */
    void pushThenPlaceCursor(Runnable push) {
        synchronized (pushLock) {
            pushingEclipseChange = true;
            heldReport = null;
        }
        CursorPos placed = null;
        try {
            push.run();
            placed = placeNeovimCursor();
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

    /**
     * Moves Neovim's cursor to {@link #cursorModelOffset()} now. The caret is read on the UI thread,
     * which waits until Eclipse has finished what it is doing (an undo changes the document first
     * and selects after).
     *
     * @return where the cursor was placed, or {@code null} if it was not
     */
    private CursorPos placeNeovimCursor() {
        if (disposed || !ui.isAvailable()) {
            return null;
        }
        int[][] lineCol = new int[1][];
        ui.syncExec(() -> {
            IDocument doc = document.get();
            if (!disposed && !caret.isDisposed() && doc != null) {
                lineCol[0] = DocumentPositions.offsetToCursor(doc, cursorModelOffset());
            }
        });
        if (lineCol[0] == null) {
            return null;
        }
        try {
            session.setCursor(lineCol[0][0], lineCol[0][1]);
            return new CursorPos(lineCol[0][0], lineCol[0][1]);
        } catch (Exception e) {
            LOG.log(Level.FINE, "Eclipse→Neovim cursor after a push failed", e);
            return null;
        }
    }

    /** Stops both directions. UI thread. */
    void dispose() {
        disposed = true;
        if (!caret.isDisposed()) {
            caret.removeMoveListener(moveListener);
        }
    }
}
