// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Mode;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.VimModes;

/**
 * The session's view of Neovim's state (mode, cursor, whether Eclipse may type), and how that state
 * is read from Neovim and passed to the listeners.
 *
 * <p>State arrives two ways: pushed by Neovim (autocmd notifications, buffer line events, through
 * {@link NotificationBridge}) and pulled after each key ({@link #publishState()}), because the
 * notifications can lag a key behind. Both end in the {@code dispatch*} methods, which update the
 * state and tell the {@link Listeners}.
 *
 * <p>Example: after {@code v} then {@code l}, {@link #syncModeAndCursor()} reads mode {@code "v"},
 * the cursor and the selection in one request, and the listeners get the mode, the new cursor and an
 * active selection. After {@code Esc} they get mode {@code "n"} and {@link VisualSelection#none()}.
 *
 * <p><b>A report beats an answer that was on its way.</b> The reader thread hands on Neovim's
 * messages in order, but the input thread wakes up with an answer later. Example: {@code nvim_get_mode}
 * answers {@code "i"}, Neovim's insert ends and it reports {@code "n"}; the reader records the
 * {@code "n"}, and only then does the input thread get to its {@code "i"}. Recorded, that older
 * answer would leave Eclipse in Insert mode while Neovim is in Normal mode, with no further report to
 * correct it. So an answer counts only if no report came while it was asked for
 * ({@link #settleRead}). Whatever Neovim did before the answer it has reported by then, so the
 * report is at least as current.
 *
 * <p><b>And Neovim reports its mode each time it is about to wait for a key</b> ({@code SafeState},
 * {@code core/lua/setup.lua}), even when it is the mode it reported last. {@code ModeChanged}
 * alone leaves gaps: it does not fire for a change made inside another autocommand that is not
 * {@code ++nested}, and an answer can catch such a passing mode. Example, seen with snacks.nvim's
 * picker on Windows: leaving the picker, Neovim reports {@code "n"}, {@code "i"}, {@code "n"};
 * an {@code nvim_get_mode} asked after the last of them answers {@code "i"}, which counts, as no
 * report came while it was out; Neovim then returns to Normal mode without a {@code ModeChanged}.
 * The {@code SafeState} report that follows sets it right, so the mode an answer brings stands
 * only until Neovim next waits for a key, except where {@code SafeState} does not fire: while an
 * operator is pending, during Insert-mode or command-line completion, and in Terminal mode
 * ({@code :help SafeState}; Terminal mode measured), where it stands until the next
 * {@code ModeChanged}. A report that repeats the mode the listeners last heard
 * is not passed on to them ({@link #dispatchMode}): it comes after every key and every request
 * of the plug-in's.
 *
 * <p>The reading methods block and run on the session's input thread; the getters and dispatch
 * methods may be called from any thread (the fields are volatile; the typing generation is guarded
 * by the instance, see {@link #typingGeneration}). Neovim is reached only through
 * the small {@link Neovim} interface, so tests use a fake.
 */
final class StateSync {

    private static final Logger LOG = Logger.getLogger(StateSync.class.getName());

    /** What state reading needs from Neovim. Blocking, on the input thread. */
    interface Neovim {
        /**
         * {@code nvim_get_mode}: one of the few calls Neovim answers even while it waits for the rest
         * of a command, which is why it is the gate for everything else.
         */
        Mode getMode() throws Exception;

        /**
         * Runs {@link LuaScripts#STATE_SNAPSHOT} (with a short timeout) and returns its raw answer,
         * read by {@link StateSnapshot}.
         *
         * @param statusLine whether to add the current window's status line ({@code LuaScripts.STATUS_LINE})
         * @param folds           whether to read the closed folds
         */
        Object stateSnapshot(boolean statusLine, boolean folds) throws Exception;

        /** The attached buffer's lines. */
        List<String> bufferLines() throws Exception;
    }

    /** Who hears about state changes ({@link SessionEvents} in the session). Any thread. */
    interface Listeners {
        void mode(String mode);

        void cursor(CursorPos cursor);

        void selection(VisualSelection selection);

        /** @return whether anybody was listening ({@link ChangeRoute}) */
        boolean bufferChange(BufferChange change);

        /**
         * The closed folds of the attached buffer, after each key (and after a fold reopen, which
         * reads the state as a key does) while folding is on.
         */
        void folds(FoldState folds);
    }

    private final Neovim nvim;
    private final Listeners listeners;
    private final StatusTracker status;
    /** Whether a window and buffer are the attached ones (the editor's window, the document it mirrors). */
    private final Attached isAttached;
    /** Told about every mode change before the listeners (see {@code KeyInput#onModeChanged}). */
    private final Consumer<String> onModeChanged;

    /** Set only through {@link #setMode}, which keeps {@link #typingGeneration} with it. */
    private volatile String mode = "n";
    private volatile CursorPos lastCursor = new CursorPos(1, 0);
    /**
     * Counts every start and end of a typing mode (insert, replace) and every
     * {@link #pauseEclipseTyping pause}: a full sync lets Eclipse type only in the generation it was
     * read in ({@link #isEclipseTypingReady()}). Guarded by {@code this}, as is
     * {@link #readyGeneration}.
     *
     * <p>Why a count and not a flag: the editor applies a sync later, on the UI thread, and by then
     * the generation may have moved on. Example: a sync read in normal mode (after a {@code :}
     * command) is applied only once {@code i} has been read, and the user's next key comes in
     * between. A flag set when that sync was applied let Eclipse type the key, as the mode was
     * {@code "i"} by then; then the insert's own sync, read before the key, replaced the document,
     * and the key was lost in Eclipse and, at Esc, in Neovim too. With the count, that old sync
     * belongs to generation 4 and the insert is generation 5: Eclipse waits for the insert's sync,
     * and the key goes to Neovim meanwhile ({@code KeyRouter}).
     */
    private long typingGeneration;
    /** How many mode reports Neovim has sent ({@link #dispatchMode}). Guarded by {@code this}. */
    private long modeReports;
    /**
     * The mode the listeners were last told, {@code null} before the first: a report that repeats
     * it ({@code SafeState}'s, see the class comment) is not passed on. Guarded by {@code this}.
     */
    private String modeTold;
    /** The {@link #typingGeneration} the last pause ended, -1 for none yet. Guarded by {@code this}. */
    private long caretGivenIn = -1;
    /** The generation in which Eclipse may type, -1 for none yet (see {@link #typingGeneration}). */
    private long readyGeneration = -1;
    /**
     * True while Neovim waits for one more character after {@code f}, {@code r}, {@code @}, {@code q}
     * ... (as of the last {@code nvim_get_mode}). The key listener then forwards a typed {@code :},
     * {@code /} or {@code ?} to Neovim as the argument instead of opening a prompt.
     */
    private volatile boolean waitingForArgument;
    /**
     * While true, Neovim's own buffer events are not forwarded to listeners. Used while text that
     * Eclipse already contains is re-typed into Neovim, where applying those events to the document
     * would insert the text twice (see {@link KeyInput}).
     */
    private volatile boolean suppressBufferEvents;
    /**
     * Whether the snapshot reads the closed folds: set once at session start, from the user's
     * {@code vim.g.neovim4eclipse_folds} ({@code NeovimSession.foldsEnabled()}).
     */
    private volatile boolean foldsEnabled;
    /**
     * Fold notices: the fold module numbers each {@code eclipse_folds_changed} it sends, and each
     * snapshot says the number of the last one sent before Neovim read it
     * ({@link StateSnapshot#foldNotices}). This is the highest such number of the snapshots
     * published. A notice up to it is covered by a snapshot already published, and the read it asks
     * for is dropped ({@link #syncAfterFoldsNotice}). Why: a key's own fold change usually reaches
     * the redraw trigger before the key's snapshot (Neovim redraws as soon as it has handled the
     * key), so every {@code zc} would otherwise be read twice. Neovim's count, read in the same
     * request as the folds, decides: when a message arrived here does not.
     */
    private volatile long foldNoticesRead;

    /** See {@link #setBeforeEclipseTypes}. */
    private volatile Runnable beforeEclipseTypes = () -> { };

    /** See {@link #setInsertEnding}. */
    private volatile BooleanSupplier insertEnding = () -> false;

    /**
     * Whether Neovim's current window and buffer are the attached ones; {@code DocumentBuffers.isAttached}
     * in the session. Example: after {@code Ctrl-O} into another file, the window is the editor's but
     * the buffer is not, and the cursor there is not the editor's caret.
     */
    @FunctionalInterface
    interface Attached {
        boolean test(int winid, int bufnr);
    }

    StateSync(Neovim nvim, Listeners listeners, StatusTracker status, Attached isAttached,
            Consumer<String> onModeChanged) {
        this.nvim = nvim;
        this.listeners = listeners;
        this.status = status;
        this.isAttached = isAttached;
        this.onModeChanged = onModeChanged;
    }

    /**
     * What to do each time Eclipse is about to be let type in an insert ({@code KeyInput} keeps the insert
     * Neovim's while an input method composes). Runs on the UI thread with this object locked: only a look
     * at a few fields.
     */
    void setBeforeEclipseTypes(Runnable before) {
        this.beforeEclipseTypes = before;
    }

    /**
     * Whether the editor still finishes an insert that ended before this one: Eclipse types only behind that
     * ({@link #isEclipseTypingReady()}). Asked on any thread with this object locked: only a look at a field.
     *
     * @param ending {@code null} for no editor
     */
    void setInsertEnding(BooleanSupplier ending) {
        this.insertEnding = ending == null ? () -> false : ending;
    }

    // ---- state ----

    /** The mode as last read or reported, for example {@code "n"}, {@code "i"}, {@code "v"}. */
    String mode() {
        return mode;
    }

    /** Insert/replace: printable keys are text. Who types it is {@link KeyInput}'s (Eclipse, but not in replace mode, say). */
    boolean isTypingMode() {
        return VimModes.isTyping(mode);
    }

    /**
     * Whether Eclipse may type in the current insert mode. Entering insert mode is followed by a
     * full buffer sync from Neovim; until the editor has applied it, text typed by Eclipse would be
     * overwritten by that sync. So this becomes true only once a full sync read in this insert (and
     * since the last pause) has been applied, and false again when insert mode ends. A sync read
     * earlier does not count, even if it is applied during this insert ({@link #typingGeneration}).
     *
     * <p>Nor while the insert before this one is still finished in the editor ({@link #setInsertEnding}): until then
     * the caret is not at Neovim's cursor. Example: a mapping to {@code <Esc>A}. Eclipse let type at once dropped the
     * cursor {@code A} had moved to, as it does with every report while it types, and all the text went in at the
     * old place.
     */
    synchronized boolean isEclipseTypingReady() {
        return readyGeneration == typingGeneration && isTypingMode() && !insertEnding.getAsBoolean();
    }

    /**
     * The insert Eclipse may type in now ({@link #isEclipseTypingReady()}), as its {@link #typingGeneration()}; -1 for
     * none. In one step: asked apart, the insert could end and another begin in between.
     */
    synchronized long insertEclipseTypes() {
        return isEclipseTypingReady() ? typingGeneration : -1;
    }

    /**
     * Eclipse stops typing in the current insert until a full sync read after this call has been
     * applied: at a sync point ({@code KeyInput#syncInsertThenInput}), Neovim's answer to the key is
     * about to change the text, and keys that follow go to Neovim, in order. A sync read before the
     * pause holds Neovim's text from before the key, so it starts a new generation. UI thread, at
     * the key.
     */
    synchronized void pauseEclipseTyping() {
        caretGivenIn = typingGeneration;
        typingGeneration++;
    }

    /**
     * Whether Neovim was given the caret of insert {@code insert} (an {@link #insertEclipseTypes()}) with its text, at
     * the user's key or as a plug-in ended it: both pause Eclipse's typing. A caret move made before that is out of date.
     */
    synchronized boolean isCaretGiven(long insert) {
        return insert <= caretGivenIn;
    }

    /**
     * Records the mode; a start or end of a typing mode begins a new {@link #typingGeneration}.
     * Example: {@code "n"} to {@code "i"} does, {@code "i"} to {@code "R"} (the Insert key) does not,
     * since the insert goes on: a replace that follows an insert Eclipse types keeps Eclipse typing.
     */
    private synchronized void setMode(String newMode) {
        boolean typing = VimModes.isTyping(newMode);
        if (typing != VimModes.isTyping(mode)) {
            typingGeneration++;
        }
        mode = newMode;
    }

    /** {@link #modeReports} now: taken before a request, for {@link #settleRead}. */
    private synchronized long modeReportsSoFar() {
        return modeReports;
    }

    /**
     * Records {@code answer}, a mode Neovim answered to a request, unless a report came since
     * {@code reportsBefore} (see the class comment), and gives the mode that stands.
     *
     * @param answer the mode in the answer, or {@code null} if it had none
     */
    private synchronized String settleRead(long reportsBefore, String answer) {
        if (answer != null && modeReports == reportsBefore) {
            setMode(answer);
        }
        return mode;
    }

    /**
     * {@link #settleRead}, and {@link #onModeChanged} told the mode that stands, in one step. Apart,
     * a report of an insert beginning in a float could land between them, and the older mode would
     * then clear what that report just set ({@code KeyInput.onModeChanged}): the insert would no
     * longer count as Neovim's, and later keys would be typed into the document.
     */
    private synchronized String settleAndTell(long reportsBefore, String answer) {
        String standing = settleRead(reportsBefore, answer);
        onModeChanged.accept(standing);
        return standing;
    }

    /** The current {@link #typingGeneration}: what a full sync remembers when it is read. */
    synchronized long typingGeneration() {
        return typingGeneration;
    }

    /** Whether Neovim is waiting for the argument character of a command ({@code f}, {@code @}, ...). */
    boolean isWaitingForArgument() {
        return waitingForArgument;
    }

    /** Last cursor reported by Neovim or set by Eclipse. */
    CursorPos lastCursor() {
        return lastCursor;
    }

    /** Records a cursor Eclipse has just set in Neovim (no listener is told: Eclipse moved it). */
    void rememberCursor(CursorPos cursor) {
        lastCursor = cursor;
    }

    /** See {@link #foldsEnabled}. */
    void setFoldsEnabled(boolean enabled) {
        foldsEnabled = enabled;
    }

    /** See {@link #suppressBufferEvents}. Any thread. */
    boolean isSuppressingBufferEvents() {
        return suppressBufferEvents;
    }

    /** See {@link #suppressBufferEvents}. */
    void setSuppressBufferEvents(boolean suppress) {
        suppressBufferEvents = suppress;
    }

    // ---- reading from Neovim (input thread) ----

    /**
     * Reads the mode and remembers it, and whether Neovim waits for an argument.
     *
     * @return the mode, or {@code null} if it could not be read
     */
    Mode readMode() {
        try {
            long reportsBefore = modeReportsSoFar();
            Mode read = nvim.getMode();
            if (read != null) {
                settleRead(reportsBefore, read.mode());
            }
            waitingForArgument = read != null && read.blocking();
            return read;
        } catch (Exception e) {
            LOG.log(Level.FINE, "getMode failed", e);
            return null;
        }
    }

    /** Whether Neovim is waiting for the rest of a command (and would defer most API calls). */
    boolean isBlocked() {
        Mode read = readMode();
        return read != null && read.blocking();
    }

    /**
     * Reads mode, cursor and visual selection from Neovim and notifies listeners. Does nothing while
     * Neovim waits for the rest of a command; the next completed key will publish the state.
     */
    void syncModeAndCursor() {
        if (isBlocked()) {
            return;
        }
        publishState();
    }

    /**
     * The read fold notice number {@code notice} asks for, unless a snapshot Neovim read after it was
     * published (see {@link #foldNoticesRead}); a burst of notices then costs one read. Input thread.
     */
    void syncAfterFoldsNotice(long notice) {
        if (foldNoticesRead >= notice) {
            return;
        }
        syncModeAndCursor();
    }

    /**
     * Publishes mode, cursor, visual selection, the current window's status line and the closed folds from one request
     * ({@link LuaScripts#STATE_SNAPSHOT}). Must only be called when Neovim is not blocked.
     *
     * <p>Cursor and selection are only published when Neovim's current buffer is the attached one:
     * after a jump to another file the cursor is in a buffer the editor does not show (yet). A
     * failed request publishes nothing; the next key tries again.
     */
    void publishState() {
        try {
            boolean folds = foldsEnabled;
            long reportsBefore = modeReportsSoFar();
            Object raw = nvim.stateSnapshot(true, folds);
            // The mode in the answer, not one read before the request, unless a report came while it
            // was out. Example: Eclipse runs :w, the plug-in closes Neovim's command line with Esc and
            // publishes. The mode read before was "c"; Neovim's ModeChanged notice "n" can arrive
            // while the request is out, and publishing the old "c" after it left the status bar on
            // -- COMMAND -- in normal mode.
            String snapshotMode = StateSnapshot.mode(raw);
            String current = settleAndTell(reportsBefore, snapshotMode);
            markTold(current);
            listeners.mode(current);
            String newest = mode;
            if (!current.equals(newest)) {
                markTold(newest);
                listeners.mode(newest); // a report came as the listeners were told: they end on it
            }
            if (isAttached.test(StateSnapshot.window(raw), StateSnapshot.buffer(raw))) {
                // The folds before the cursor: the editor applies them in this order (one UI queue),
                // so the caret lands on text that is shown. Example: after zo, a caret placed while
                // the fold was still collapsed in Eclipse would go to its caption line and stay there.
                List<Integer> closed = folds ? StateSnapshot.closedFolds(raw) : null;
                if (closed != null) {
                    listeners.folds(new FoldState(StateSnapshot.buffer(raw), StateSnapshot.foldsList(raw), closed));
                    // Only now: a snapshot of a window not attached (a picker's float) published no
                    // folds, and the notices it saw must still be read.
                    foldNoticesRead = Math.max(foldNoticesRead, StateSnapshot.foldNotices(raw));
                }
                CursorPos cursor = StateSnapshot.cursor(raw);
                if (cursor != null) {
                    dispatchCursor(cursor.line1Based(), cursor.col0Based());
                }
                // The snapshot's selection only with the mode it was read in: after a report of
                // another Visual mode it is out of date, and the next key publishes it anew.
                if (!VimModes.isVisual(current)) {
                    listeners.selection(VisualSelection.none());
                } else if (snapshotMode == null || snapshotMode.equals(current)) {
                    listeners.selection(StateSnapshot.selection(raw, current));
                }
            }
            status.updateRecording(StateSnapshot.recording(raw));
            // Its number says whether a line Neovim sent meanwhile is newer (StatusTracker).
            status.publishStatusLine(StateSnapshot.statusLine(raw), StateSnapshot.statusLineStamp(raw));
        } catch (Exception e) {
            LOG.log(Level.FINE, "state snapshot failed", e);
        }
    }

    /**
     * Pulls the whole buffer and publishes it as a full-buffer change. Not for per-key use. Once the
     * editor has applied it in insert mode, Eclipse may type ({@link #isEclipseTypingReady()}).
     */
    void syncBuffer() {
        syncBuffer(() -> true);
    }

    /**
     * {@link #syncBuffer()}, but Eclipse may type afterward only if {@code mayType} says so when the
     * editor has applied it (on the UI thread, where keys are routed, so no key slips in between).
     * Example: handing an insert back to Eclipse after {@code Ctrl-R a}
     * ({@code KeyInput#handBackToEclipse}) is called off if a key reached Neovim after the read.
     */
    void syncBuffer(BooleanSupplier mayType) {
        // Before the read: a mode change between the two then makes the sync not count, as it should.
        long generation = typingGeneration();
        try {
            List<String> lines = nvim.bufferLines();
            LOG.fine(() -> "full buffer sync: " + lines.size() + " lines");
            dispatchBufferChange(0, -1, lines, () -> {
                if (mayType.getAsBoolean()) {
                    letEclipseTypeIn(generation);
                }
            });
        } catch (Exception e) {
            LOG.log(Level.WARNING, "buffer sync failed", e);
        }
    }

    /**
     * Lets Eclipse type once the editor has applied the buffer events sent so far, without reading
     * Neovim's buffer ({@link BufferChange#marker}): the cheaper handshake at a sync point in a long
     * document ({@code KeyInput#syncInsertThenInput}).
     */
    void letEclipseTypeOnceApplied() {
        long generation = typingGeneration();
        dispatchBufferChange(0, 0, List.of(), () -> letEclipseTypeIn(generation));
    }

    /**
     * After-apply action of a full sync read in {@code generation}: the document now matches
     * Neovim, so Eclipse may type, if the sync was read in this insert and since the last pause.
     * {@link #setBeforeEclipseTypes} is asked here, whatever led to it, and once more if Eclipse has to wait for the
     * end of an insert before ({@link #insertFinished}).
     */
    private synchronized void letEclipseTypeIn(long generation) {
        if (generation == typingGeneration && isTypingMode()) {
            beforeEclipseTypes.run();
            readyGeneration = generation;
        }
    }

    /**
     * The editor has finished an insert that ended ({@link #setInsertEnding}). If this insert's text is applied
     * already, Eclipse's turn to type begins only now: {@link #setBeforeEclipseTypes} is asked, in one step with
     * {@code finished}. Example: か begun while Eclipse still waited is composed for Neovim; taken for Eclipse's from
     * here on, it was dropped at the next mode report. UI thread.
     *
     * @param finished makes the editor's answer to {@link #setInsertEnding} right
     */
    synchronized void insertFinished(Runnable finished) {
        if (insertEnding.getAsBoolean() && readyGeneration == typingGeneration && isTypingMode()) {
            beforeEclipseTypes.run();
        }
        finished.run();
    }

    // ---- dispatch (any thread) ----

    /** {@link #dispatchMode(String, Runnable)} with nothing to record along with the report. */
    void dispatchMode(String newMode) {
        dispatchMode(newMode, () -> { });
    }

    /**
     * Neovim reported {@code newMode} ({@code ModeChanged}, or {@code SafeState}'s report of the
     * mode it waits for a key in), newer than any answer on its way: records it and tells
     * {@code onModeChanged}, then the listeners, unless they were last told this mode already.
     *
     * @param withTheReport runs first, in one step with the recording ({@link #settleAndTell}):
     *                      {@code KeyInput.onModeReport}, where an insert began
     */
    void dispatchMode(String newMode, Runnable withTheReport) {
        boolean tell;
        synchronized (this) {
            withTheReport.run();
            modeReports++; // a repeat too: it is as current as any answer on its way
            setMode(newMode); // leaving insert ends Eclipse's typing (a new generation)
            onModeChanged.accept(newMode);
            tell = !newMode.equals(modeTold);
            modeTold = newMode;
        }
        if (tell) {
            listeners.mode(newMode);
        }
    }

    /**
     * Records that the listeners are told {@code told} now, right before they are: a report after
     * it that repeats it is not passed on ({@link #dispatchMode}). Example: the snapshot after a
     * key tells {@code "n"}, and the {@code SafeState} report that follows the key says
     * {@code "n"} too.
     */
    private synchronized void markTold(String told) {
        modeTold = told;
    }

    void dispatchCursor(int line1, int col0) {
        CursorPos pos = new CursorPos(line1, col0);
        lastCursor = pos;
        listeners.cursor(pos);
    }

    /**
     * Tells the listeners what a macro changed ({@link HeldPlaybacks}). Reader thread.
     *
     * @return whether anybody was listening
     */
    boolean dispatchPlayback(BufferChange change) {
        return listeners.bufferChange(change);
    }

    /** @return whether anybody was listening, or the change is meant for nobody */
    boolean dispatchBufferChange(int firstLine, int lastLine, List<String> newLines) {
        return dispatchBufferChange(firstLine, lastLine, newLines, null);
    }

    /**
     * @param afterApply run by the editor once it applied the change, or {@code null}
     * @return as {@link #dispatchBufferChange(int, int, List)}
     */
    boolean dispatchBufferChange(int firstLine, int lastLine, List<String> newLines, Runnable afterApply) {
        if (suppressBufferEvents) {
            return true;
        }
        return listeners.bufferChange(new BufferChange(firstLine, lastLine, newLines, afterApply));
    }
}
