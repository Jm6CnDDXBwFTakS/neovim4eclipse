// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Mode;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ChangedLines;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ModeTransition;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimKeys;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.VimModes;

/**
 * What happens when a key is sent to Neovim: the key-input pipeline of a {@link NeovimSession}.
 *
 * <p>For each key: {@code nvim_input}, then {@code nvim_get_mode}; if Neovim is not blocked waiting
 * for more, the buffer is re-synced where needed and the new state is published. Around that sit
 * the special cases that make Eclipse and Neovim cooperate:
 * <ul>
 *   <li><b>Pending commands</b> ({@code f}, {@code r}, {@code gg}, ...): Neovim is blocked, so
 *       nothing else is asked (see {@link #input}).</li>
 *   <li><b>Insert mode</b>: Eclipse types; entering insert decides whether Neovim must see the keys
 *       instead ({@link #isNeovimDrivenInsert}); Esc and a {@code Ctrl} key Neovim handles in the
 *       middle of it are <em>sync points</em>: the typed text is re-typed into Neovim's insert, and
 *       then Neovim handles the key itself, so {@code .} and a count repeat the text
 *       ({@link #leaveInsertMode}, {@link #syncInsertThenInput}).</li>
 *   <li><b>Macro playback</b> ({@code @a}): buffer events are held back and the final text is
 *       pulled once ({@link #awaitPlayback}).</li>
 *   <li><b>The mouse</b> in normal and visual mode goes the same way as a key ({@link #mouse}).</li>
 * </ul>
 *
 * <p>Everything here blocks on RPC and runs on the session's single input thread, which keeps keys
 * in order.
 *
 * <h2>Dependencies</h2>
 * KeyInput does not know {@link NeovimSession}. It is given what it uses:
 * <ul>
 *   <li>{@link StateSync}: the mode, reading it, buffer-event suppression and publishing (shared
 *       with the rest of the session);</li>
 *   <li>{@link StatusTracker}: macro recording;</li>
 *   <li>the small {@link Neovim} interface: the few raw calls it makes itself;</li>
 *   <li>a supplier for what the editor installs later: the document push before leaving insert
 *       mode.</li>
 * </ul>
 * So {@code KeyInputTest} runs it with a fake Neovim and a real {@code StateSync} on a fake (see
 * {@code docs/LEARNING.md}, "Ports and fakes").
 */
final class KeyInput {

    private static final Logger LOG = Logger.getLogger(KeyInput.class.getName());

    /** A key that takes longer than this end to end is logged as a warning (diagnostics). */
    private static final long SLOW_KEY_WARNING_MS = 250;
    /** {@code CTRL-X CTRL-Z} as raw characters: stops a completion without changing the text. */
    private static final String END_COMPLETION = "\u0018\u001a";
    /**
     * The keys in a typed text that mean something only together, for {@link LuaScripts#TYPED_KEYS}: Neovim gets
     * them in one go, so that a plug-in that takes keys leaves no half of them ({@code core/lua/typed_keys.lua} says
     * how far that holds). A {@code CTRL-X} alone would take the user's next key.
     */
    static final List<String> KEYS_TOGETHER = List.of(InsertReplay.ENTER, END_COMPLETION);
    /** Neovim's name of the key that ends an insert as Vim's {@code Ctrl-C} (case ignored: {@code <C-C>} too). */
    private static final String CTRL_C = NeovimSession.CTRL_C;
    /**
     * How often {@link #awaitTextTaken} waits, {@link Rpc#TIMEOUT_SEC} each: 25 seconds for a handler that
     * waits or blocks (up to twice that for one that does both in turn: Neovim's answer and its notice have
     * that time each). Not for ever: Esc and every key wait behind it.
     */
    private static final int TEXT_TAKEN_TRIES = 5;
    /** Default upper bound for waiting on a macro to finish ({@code 1000@a} can run for a while). */
    static final Duration MACRO_TIMEOUT = Duration.ofSeconds(60);

    /** For {@link Neovim#typeText}: whichever buffer Neovim is in. */
    static final int CURRENT_BUFFER = 0;

    /** A macro's playback that has begun ({@link Neovim#beginPlayback}). */
    @FunctionalInterface
    interface Playback {
        /**
         * Asks Neovim for the buffer's lines, once the key that starts the macro is typed. Does not
         * block or throw.
         *
         * @return done once the editor has what the macro changed; failed if Neovim gave no answer
         */
        CompletableFuture<Void> askForResult();
    }

    /** The raw Neovim calls KeyInput makes itself. They block, on the input thread, unless they say otherwise. */
    interface Neovim {
        /** Types {@code keys} (Neovim notation) as if the user pressed them ({@code nvim_input}). */
        void type(String keys) throws Exception;

        /**
         * Types raw {@code text} with no mapping or abbreviation applied
         * ({@code nvim_feedkeys(text, 'n')}): the re-typing of what Eclipse typed, which the user's
         * insert mappings must not change. Only into an open insert ({@link LuaScripts#TYPE_TEXT}):
         * outside Insert and Replace mode nothing is typed, since the text would run as commands. And only into
         * its own buffer: a line break typed into a plug-in's prompt answers the plug-in.
         *
         * @param bufnr the buffer the text belongs to, or {@link #CURRENT_BUFFER}
         * @return {@code true} if typed, {@code false} if Neovim was not in an insert of that buffer
         */
        boolean typeText(String text, int bufnr) throws Exception;

        /**
         * Moves the cursor left over {@code text} inside the open insert, with {@code <C-g>U<Left>}
         * ({@link LuaScripts#BACK_OVER}): the typed text after Eclipse's caret, so that a count and
         * {@code .} repeat the move with the text, as mini.pairs' own move is repeated.
         *
         * @param bufnr as for {@link #typeText}
         * @return {@code true} if moved, {@code false} if Neovim was not in Insert mode in that buffer
         */
        boolean backOver(String text, int bufnr) throws Exception;

        /**
         * Returns once Neovim has consumed all pending input. Any cheap request does that, because
         * Neovim answers requests only when idle ({@code nvim_get_mode} does not: it is answered out
         * of band, even while keys are pending).
         */
        void awaitKeysConsumed() throws Exception;

        /**
         * Returns once Neovim is about to wait for a key: in a plain insert, at the next
         * {@code SafeState} after a request's answer ({@code LuaScripts.SAFE_STATE_NOTICE}), so also
         * after a handler that let Neovim answer in its middle (a {@code :sleep}, a
         * {@code vim.wait()}) and after the timers and {@code vim.schedule} callbacks already queued;
         * elsewhere (a prompt, a completion, {@code 'eventignore'} ignoring {@code SafeState}), as
         * {@link #awaitKeysConsumed}. Throws when either takes longer than a request may
         * ({@code Rpc.TIMEOUT_SEC} each, so at most twice that).
         */
        void awaitWaitingForKey() throws Exception;

        /**
         * Returns once Neovim has taken the text {@link #typeText} fed it and the handlers that started have
         * ended, or it cannot say so: as {@link #awaitWaitingForKey}, with its time limits, while Neovim
         * still has text to take. Once it has none, the wait is short and runs out without an exception: a
         * handler that asks for a key itself ({@code getchar()}) keeps Neovim from ever waiting for one.
         */
        void awaitTypedTextTaken() throws Exception;

        /**
         * The next key starts a macro in the attached buffer: from now until the answer to
         * {@link Playback#askForResult} the buffer's changes are held back ({@link HeldPlaybacks}).
         */
        Playback beginPlayback();

        /** Moves Neovim's cursor; {@code col0} is a 0-based UTF-8 byte column. */
        void setCursor(int line1, int col0) throws Exception;

        /**
         * Inserts {@code text} at the cursor of Neovim's insert ({@link LuaScripts#PASTE_IN_INSERT}), never read as keys,
         * and waits for the answer as long as for any.
         *
         * @param ended gets {@code null} once Neovim has answered, or why it did not take the text; also when that is
         *              known only after this method gave up waiting. Any thread
         */
        void paste(String text, Consumer<Throwable> ended) throws Exception;

        /** Hands one mouse event to Neovim's own mouse ({@link LuaScripts#MOUSE}). */
        void mouse(MouseInput event) throws Exception;

        /**
         * Whether {@code key} (Neovim notation, {@code <C-n>}) has an Insert-mode mapping in the
         * current buffer ({@link LuaScripts#INSERT_KEY_MAPPED}).
         */
        boolean insertKeyMapped(String key) throws Exception;
    }

    private final Neovim nvim;
    private final StateSync state;
    private final StatusTracker status;
    private final Duration macroTimeout;

    /**
     * True while Neovim, not Eclipse, types the current insert: the editor forwards every key to
     * Neovim instead of inserting it itself (see {@code KeyInterceptor}). For the whole insert when
     * {@link #neovimOwnsInsert}; for a while in the other cases ({@link #handBackPending}).
     */
    private volatile boolean neovimDrivenInsert;
    /**
     * True while insert mode was entered from blockwise visual ({@code I}, {@code A}, {@code c}, ...),
     * while recording a macro, or in a plug-in's focused floating window ({@link #inFocusedFloat}),
     * or once an Insert-mode mapping took one of its completion keys ({@link #mappedInInsert}).
     * Vim repeats the text typed on the first line onto every line of the block when Esc is pressed,
     * a macro must contain every typed key, a picker's prompt is no document Eclipse could type
     * into, and a completion plug-in's menu follows only the keys it sees; all of them only work if
     * Neovim itself sees the typing, to the end of the insert. Cleared when the insert ends; not by
     * {@code Ctrl-O}'s one command while it stays in {@code niI}, after which the insert goes on
     * ({@link #insertGoesOn}); one that passes through another mode ({@code <C-o>dw}) clears it.
     */
    private volatile boolean neovimOwnsInsert;
    /**
     * Whether Neovim's current window was a plug-in's focused floating window (a picker's prompt)
     * at its last mode report ({@link #onModeReport}, reader thread). An insert that
     * begins there is Neovim's to its end. Example: Telescope opens its prompt and starts insert
     * mode with {@code nvim_feedkeys("A")}, other pickers from a {@code vim.schedule} callback:
     * either way after the key that opened it was answered;
     * the report of that insert says it began in the float, and every key typed then goes to the
     * prompt, none into the document.
     *
     * <p>Why with the mode, and not from {@code WinEnter}: the plug-in switches windows quietly in
     * places ({@code 'eventignore'}), so a value kept from window events could be stale; one read
     * by Neovim at the mode change is current. The mode read after a key ({@link #inputKey},
     * {@code nvim_get_mode}) may be answered before Neovim has handled the key, but when it does
     * show the insert, the report of it was sent before that answer, and the reader thread hands
     * notices on in order: then this value is the insert's.
     *
     * <p>Leaving the editor moves Neovim out of such a float, its insert ended
     * ({@code LuaScripts.WINDOWS}' {@code move_out_of_float}; Eclipse mode closes it with
     * {@code leave_float}, and {@code close_undrawn} closes an undrawn one the same way). Should a float
     * close by other means during its insert (its plug-in closes it), the insert may go on in the
     * editor's window, still Neovim's until Esc: its text reaches Eclipse by line
     * events, as a block insert's does, and Esc syncs.
     */
    private volatile boolean inFocusedFloat;
    /**
     * The mode of the last report ({@link #onModeReport}), to tell where an insert begins. Written
     * on the reader thread only, in the order Neovim sent the reports (not by the mode reads of
     * {@code StateSync.publishState}, which may be older).
     */
    private volatile String reportedMode = "n";
    /**
     * Set when an insert Eclipse types became Neovim-driven for a moment, so that typing goes back to
     * Eclipse once Neovim is in plain insert mode again ({@link #handBackToEclipse}):
     * <ul>
     *   <li>a sync point's key left Neovim waiting for another ({@code Ctrl-R}, {@code Ctrl-V},
     *       {@code Ctrl-K}, ...): {@code Ctrl-R a} inserts register {@code a}, then Eclipse types;</li>
     *   <li>a key was typed within the millisecond before Eclipse had Neovim's text, at the start of
     *       an insert or after a sync point ({@link #driveFromNeovim}): it goes to Neovim, then
     *       Eclipse types the next;</li>
     *   <li>an input method was composing when Eclipse would have typed ({@link #keepWhileComposing}).</li>
     * </ul>
     * Never for an insert Neovim owns ({@link #neovimOwnsInsert}). Cleared when the insert ends.
     */
    private volatile boolean handBackPending;
    /**
     * Completion keys routed on the UI thread whose sync point has not run yet
     * ({@link #completionQueued}, {@link #syncInsertThenComplete}). Until it has, Neovim's mode
     * does not say that it completes, but the user has pressed the key: {@link #isCompleting} counts
     * both, so the key contexts are right for the very next key.
     */
    private final AtomicInteger completionsQueued = new AtomicInteger();
    /**
     * Keys queued for Neovim ({@link #keyQueued}, UI thread) and keys taken from that queue
     * ({@link #inputQueued}, input thread). Equal when no key waits: a hand-back starts only then,
     * and is called off if a key was queued after Neovim's text was read for it.
     */
    private final AtomicLong keysQueued = new AtomicLong();
    private volatile long keysTaken;
    /** The pastes queued among the keys, or sent and not in Neovim yet. */
    private final PendingPastes pastes = new PendingPastes();
    /**
     * Whether Neovim took a key or a mouse event of the user's ({@link #type}, {@link #mouse},
     * and a click on a page, a float or the command-line window, {@code NeovimSession.gridMouse}):
     * set as it is sent ({@link #noteInput}), never cleared. A Neovim that leaves Eclipse ({@code :restart},
     * {@code :detach}, {@code :connect} past the {@code :} line) before taking one was told to by
     * code that runs without a key, the user's config, and would leave again at every new start:
     * {@code Activator.restartAfter} starts no new one then ({@link #tookInput}).
     */
    private volatile boolean tookInput;
    /**
     * Set while {@link #leaveInsertMode} runs, until Neovim's state is read at its end, and while
     * {@link #syncInsertThenInput} hands the typed text over, until its key is sent. What Neovim
     * reports until then is of text it does not have yet (the re-typing types into the old lines) or of
     * a cursor about to be dragged into the editor's view, so the editor ignores those cursors and
     * top lines ({@code NeovimSession.isLeavingInsertMode}). Example: the caret on line 1, the wheel
     * scrolled the editor to line 101 in insert mode; the re-typing's cursor report on line 1 would
     * make Eclipse reveal line 1 before the editor's view is sent.
     */
    private volatile boolean leavingInsert;
    /**
     * Esc and sync-point tasks queued on the UI thread that have not started yet
     * ({@link #handOver}). Eclipse stops typing when such a key is routed
     * ({@code StateSync.pauseEclipseTyping}), but {@link #leavingInsert} is set only once the input
     * thread starts the task; Neovim's reports in between are the same echoes, of text it does not
     * have yet, and are ignored as well ({@link #isLeavingInsertMode}). Example, on a loaded
     * machine: the caret on line 13, the wheel scrolled the editor to line 4 in insert mode, Esc;
     * before the task started, Neovim answered Eclipse's last caret move with its window's top line,
     * line 1, and the editor scrolled back there, so line 1 was the view the task then sent to Neovim.
     */
    private final AtomicInteger handOversQueued = new AtomicInteger();

    /**
     * What the editor an insert was typed in does at Esc and at a sync point. The two go with the key from
     * the moment it is pressed ({@code NeovimSession.handingOver}), since another editor may be attached by
     * the time a busy Neovim gets to it.
     *
     * @param bufnr the buffer of the editor's document, the only one the typed text may go to
     *              ({@link Neovim#typeText}), or {@link #CURRENT_BUFFER} for no editor
     * @param push pushes the editor's document, or {@code null} for no push
     * @param view sends the editor's view to Neovim ({@code NeovimSession.leaveInsertTopLine}), which drags
     *             a cursor outside the view into it when the editor no longer showed its caret (the wheel
     *             scrolled it away while Eclipse typed). At Esc it runs once the {@code <Esc>} is handled,
     *             so only a Normal-mode cursor is dragged: the insert's cursor must stay on the caret for
     *             Neovim's Esc, whose count copies the insert there ({@link #leaveInsertMode}). At a
     *             {@code Ctrl} key's sync point it runs before the key, once Neovim's cursor is on the
     *             caret. After the cursor in both, because a later {@code setCursor} would move the cursor
     *             back off the screen. {@code null} for none.
     */
    record EditorSteps(int bufnr, Runnable push, Runnable view) {
    }

    /** See {@link #setComposing}. */
    private volatile BooleanSupplier composing;

    /** Set by a lone {@code @}: the next key names the macro register and starts the playback. */
    private boolean macroRegisterPending;
    /**
     * The last macro's playback: done once the editor has what the macro changed. Still to come after
     * the key that started it if the macro stopped with Neovim waiting for a key it did not hold:
     * register {@code a} holds {@code ddf}; {@code @a} deletes a line, then {@code f} waits for its
     * character. {@code null} for none, and for one that ran longer than {@link #macroTimeout}.
     * Input thread only.
     */
    private CompletableFuture<Void> playback;
    /** {@link #runBeforeNextKey}'s work, or {@code null}. */
    private final AtomicReference<Runnable> beforeNextKey = new AtomicReference<>();

    KeyInput(Neovim nvim, StateSync state, StatusTracker status) {
        this(nvim, state, status, MACRO_TIMEOUT);
    }

    /** @param macroTimeout how long to wait for a macro to finish (tests use milliseconds) */
    KeyInput(Neovim nvim, StateSync state, StatusTracker status, Duration macroTimeout) {
        this.nvim = nvim;
        this.state = state;
        this.status = status;
        this.macroTimeout = macroTimeout;
        state.setBeforeEclipseTypes(this::keepWhileComposing);
    }

    /**
     * Whether an input method composes text for Neovim now ({@code editor/LineInputMethod}), asked on the UI
     * thread. {@code null}: no editor, so nothing is composed.
     */
    void setComposing(BooleanSupplier composing) {
        this.composing = composing;
    }

    /**
     * Eclipse is about to be let type in the insert, and an input method composes for Neovim: the insert stays
     * Neovim's until the composition is over. Composing text is a key on its way, which only its commit sends:
     * Neovim would type the committed word while Eclipse types too. The commit hands the insert back, as any
     * key typed in the gap does ({@link #handBackPending}); a composition dropped sends none, and then the
     * next key does, typed in another editor too if that was activated meanwhile. Example: {@code Ctrl-W}, and か begun before Neovim's text for it has reached the editor.
     */
    private void keepWhileComposing() {
        BooleanSupplier now = composing;
        if (now != null && now.getAsBoolean() && !neovimOwnsInsert) {
            driveFromNeovim();
        }
    }

    /** Insert mode in which Neovim, not Eclipse, must receive the typed keys (see the field comment). */
    boolean isNeovimDrivenInsert() {
        return neovimDrivenInsert;
    }

    /** Whether Neovim types the current insert to its end ({@link #neovimOwnsInsert}). Any thread. */
    boolean isNeovimOwnedInsert() {
        return neovimOwnsInsert;
    }

    /**
     * Makes the current insert Neovim-driven until Neovim has the keys typed meanwhile (see
     * {@link NeovimSession#driveInsertFromNeovim()} and {@link #handBackPending}). Any thread.
     */
    void driveFromNeovim() {
        neovimDrivenInsert = true;
        handBackPending = true;
    }

    /**
     * A completion key was routed and its sync point is about to be queued. Neovim types the
     * insert from this moment ({@link #driveFromNeovim}), not only once the key has been sent:
     * Neovim's popup menu arrives while the key is being handled, and the editor draws it only in
     * an insert Neovim types ({@code util/Grids.eclipseTypes}). UI thread.
     */
    void completionQueued() {
        completionsQueued.incrementAndGet();
        driveFromNeovim();
    }

    /**
     * {@link #handOver} for a completion key: counted first ({@link #completionQueued}), and not
     * left counted when the work will never run (the session is closed). UI thread.
     */
    void handOverCompletion(Predicate<InputThread.Task> queue, InputThread.Task work) {
        completionQueued();
        handOver(task -> {
            boolean queued = queue.test(task);
            if (!queued) {
                completionsQueued.updateAndGet(n -> Math.max(0, n - 1));
            }
            return queued;
        }, work);
    }

    /**
     * Whether Neovim completes, or is about to, in an insert that goes back to Eclipse afterwards:
     * a completion key waits in the queue, or Neovim's mode is a completing one
     * ({@link VimModes#isCompleting}) in an insert it drives for a while. While it holds, every key
     * is Neovim's ({@link #mayHandBack}), the {@code Ctrl} letters too ({@code util/KeyContextRule}):
     * {@code Ctrl-Y} accepts and {@code Ctrl-E} cancels, where Eclipse would redo and switch editors.
     * Not for an insert Neovim owns to its end (recording a macro, a block-visual {@code I}, one
     * begun in a plug-in's focused floating window, the rest of one after a mapped completion key):
     * there
     * the keys are Neovim's anyway, and the Ctrl Keys page's choice stands as before. Any thread.
     */
    boolean isCompleting() {
        return completionsQueued.get() > 0
                || (neovimDrivenInsert && !neovimOwnsInsert && VimModes.isCompleting(state.mode()));
    }

    /**
     * Whether every {@code Ctrl} letter is Neovim's now, whatever the Ctrl Keys page says
     * ({@code util/KeyContextRule}): Neovim completes, or is about to, in any insert it drives,
     * one it owns to its end included. Wider than {@link #isCompleting}, which also decides what
     * the completion's keys do and when the insert goes back to Eclipse; this decides only whose
     * the letters are. Example: a mapped {@code Ctrl-N} that starts Neovim's own list
     * ({@code inoremap <C-n> <C-n>}), or a plain one while recording a macro: Neovim is in
     * {@code ic}, and {@code Ctrl-Y} accepts the match even where the page gave {@code Ctrl+Y} to
     * Eclipse's Redo. A plug-in's own menu (nvim-cmp's) leaves Neovim in {@code i}: there the
     * page's choice stands. Decided from Neovim's mode at the key, not from a flag kept along the
     * way. Any thread.
     */
    boolean takesEveryCtrlLetter() {
        return completionsQueued.get() > 0 || (neovimDrivenInsert && VimModes.isCompleting(state.mode()));
    }

    /**
     * Whether {@code mode} goes on with the insert there was: a typing mode, or {@code Ctrl-O}'s
     * one command in an insert Neovim owns ({@link VimModes#isInsertCommand}). Neovim is back in
     * that insert once the command ends, so it stays Neovim's: a recorded macro keeps every key,
     * and a completion plug-in's mapping that runs {@code <C-o>} (mode {@code niI} for a moment)
     * does not give the rest of the insert to Eclipse. An insert Eclipse types ends its Neovim-driven
     * moment at {@code Ctrl-O}, as before: entering insert again is the usual handshake.
     */
    private boolean insertGoesOn(String mode) {
        return VimModes.isTyping(mode) || (neovimOwnsInsert && VimModes.isInsertCommand(mode));
    }

    /**
     * Neovim reported {@code mode}, made in a plug-in's focused floating window or not
     * ({@link #inFocusedFloat}): an insert that begins in one is Neovim's to its end, and so is
     * replace mode ({@code R}, {@code gR}), wherever it begins: Neovim writes each letter over the
     * one there, and its Backspace brings the old letter back. Only where it
     * begins: an insert Eclipse already types stays Eclipse's when the current window changes during
     * it, since handing it over there would need Eclipse's typed text sent first. Called with each
     * report, before the mode is dispatched ({@link #onModeChanged}). Reader thread.
     */
    void onModeReport(String mode, boolean focusedFloat) {
        inFocusedFloat = focusedFloat;
        boolean began = !VimModes.isTyping(reportedMode) && VimModes.isTyping(mode);
        reportedMode = mode;
        if (began && (focusedFloat || VimModes.isReplace(mode))) {
            neovimDrivenInsert = true;
            neovimOwnsInsert = true;
            handBackPending = false;
        }
    }

    /**
     * Called with every mode change: leaving insert mode ends a Neovim-driven insert, unless the
     * insert goes on ({@link #insertGoesOn}).
     */
    void onModeChanged(String mode) {
        if (!insertGoesOn(mode)) {
            neovimDrivenInsert = false;
            neovimOwnsInsert = false;
            handBackPending = false;
        }
    }

    /**
     * Another buffer became the attached one (an editor switch). A key typed in the new editor is an
     * ordinary key there, also while the playback of a macro in the buffer before is not over: it does
     * not wait for that one, whose changes go to its own document ({@link HeldPlaybacks}). Example:
     * {@code @a} stops waiting in {@code f}, the user switches editors and presses Esc. Input thread only.
     */
    void onAttachedBufferChanged() {
        playback = null;
    }

    /** A key is about to be queued for {@link #inputQueued} (see {@link #keysQueued}). Any thread. */
    void keyQueued() {
        keysQueued.incrementAndGet();
    }

    /** A key counted by {@link #keyQueued} that is not sent after all. Input thread. */
    void keyDropped() {
        keysTaken++; // only the input thread writes it
    }

    /** {@link #input} for a key queued after {@link #keyQueued}. Input thread. */
    void inputQueued(String keys) throws Exception {
        keysTaken++; // only the input thread writes it
        input(keys);
    }

    /**
     * Whether text Eclipse is about to paste is Neovim's to insert, as a key typed now would be: in a plain insert that
     * Eclipse may not type in yet, or whose keys go to Neovim for a moment ({@link #handBackPending}).
     *
     * <p>In every other case the editor pastes, and pushes the change ({@code BufferSynchronizer.pushLocalChanges}): in an
     * insert Neovim owns or completes in; while it waits for the rest of a command, which a paste is not; and while an
     * Esc or a {@code Ctrl} key hands over what Eclipse typed, since the document goes with it. In Normal mode too, also
     * with an {@code i} still on its way: held back until Neovim has the key and given back then, the text would come
     * behind keys typed after it. UI thread.
     */
    boolean takesPaste() {
        return isPlainInsert(state.mode()) && !state.isWaitingForArgument() && !isCompleting() && !isLeavingInsertMode()
                && (neovimDrivenInsert || !state.isEclipseTypingReady());
    }

    /** Whether {@code mode} is an insert that goes back to Eclipse: no completion ({@code ic}), no replace ({@code R}). */
    private boolean isPlainInsert(String mode) {
        return "i".equals(mode) && !neovimOwnsInsert && !inFocusedFloat && status.recordingRegister().isEmpty();
    }

    /**
     * A paste is about to be queued for {@link #pasteQueued}: as for a key typed now ({@code KeyRouter}), Eclipse does
     * not type in the insert until Neovim has the text. Example: {@code Ctrl+V} while the editor still finishes the
     * insert before; without this, a {@code z} right behind it was Eclipse's, and stood before the text. UI thread.
     *
     * @param notTaken gives the text back to Eclipse, if Neovim does not take it ({@link PendingPastes})
     */
    void pasteComing(String text, Runnable notTaken) {
        pastes.add(text, notTaken);
        keyQueued();
        driveFromNeovim();
    }

    /**
     * The session has ended, and with it the queue: the pastes that are not in Neovim yet go back to Eclipse. The user
     * saw a paste be accepted, and nothing else holds its text. Example: a plug-in keeps Neovim busy as the insert
     * begins, and the user pastes and runs <em>Restart Neovim</em>. Any thread.
     */
    void givePastesBack() {
        pastes.giveAllBack();
    }

    /** The document has got lines Neovim changed: a paste's text, maybe. UI thread. */
    void neovimsLinesShown(List<String> lines) {
        pastes.shown(lines);
    }

    /**
     * Pastes the next text at Neovim's cursor, announced by {@link #pasteComing} and handled in order with the keys, as
     * one of them: once it is the last, Eclipse types again. Example: {@code i}, {@code Ctrl+V}, {@code z} typed fast:
     * the text goes behind the {@code i} and before the {@code z}. If the insert is over by now (a plug-in's
     * {@code stopinsert}, an Esc sent as a key before), Neovim changes nothing and Eclipse gets the text back. So it
     * does if Neovim fails, but not if it only takes long: then the paste is still to come. Input thread.
     */
    void pasteQueued() throws Exception {
        keysTaken++; // only the input thread writes it
        PendingPastes.Paste paste = pastes.next();
        if (paste == null) {
            return; // the session has ended, and Eclipse has the text (givePastesBack)
        }
        Mode mode = state.readMode();
        if (mode == null || mode.blocking() || !isPlainInsert(mode.mode())) {
            pastes.giveBack(paste);
            return; // Neovim may wait for a key, and answer nothing until then
        }
        noteInput();
        pastes.sent(paste);
        try {
            nvim.paste(paste.text(), failure -> {
                if (failure == null) {
                    pastes.isIn(paste);
                } else {
                    pastes.giveBack(paste);
                }
            });
        } catch (TimeoutException | InterruptedException e) {
            throw e; // still to come, or the session closes
        } catch (Exception e) {
            pastes.giveBack(paste);
            try {
                finishPaste(); // Eclipse gets the insert back too
            } catch (Exception again) {
                e.addSuppressed(again);
            }
            throw e;
        }
        finishPaste();
    }

    /** What follows a paste, as after any key: the last of those queued gives the insert back to Eclipse. */
    private void finishPaste() throws Exception {
        Mode mode = state.readMode();
        if (mode != null && mode.blocking()) {
            return; // a plug-in's handler asks for a key; the next one goes on
        }
        finishKey();
        state.publishState();
        if (mayHandBack()) {
            handBackToEclipse();
        }
    }

    /** Whether a hand-back to Eclipse is waiting for Neovim to stop waiting (tests). */
    boolean isHandBackPending() {
        return handBackPending;
    }

    /**
     * Sends one key to Neovim, or a word an input method committed in an insert, and refreshes Eclipse.
     *
     * <p>Every key, including digits (counts), {@code p}, {@code P} and {@code .}, is a plain
     * {@code nvim_input}: Neovim does all the editing, Enter on a {@code :} line too. A command
     * Eclipse carries out ({@code :w}, {@code :q}) reaches it from Neovim, as {@code :Eclipse}
     * ({@link LuaScripts#HOST_COMMANDS}).
     *
     * <p><b>Pending commands.</b> After {@code f}, {@code F}, {@code t}, {@code r}, the first
     * {@code g} of {@code gg}, {@code z}, ... Neovim is <em>blocked</em> waiting for the next
     * character and defers almost every API call (only {@code nvim_get_mode} and {@code nvim_input}
     * are answered). Asking for the cursor then would wait for a reply that cannot arrive until the
     * next key is sent, which is queued behind this very call. So when {@code getMode} reports
     * {@code blocking}, we return immediately and sync after the command completes.
     *
     * <p>Buffer text reaches Eclipse through line events. A full re-sync is done only when entering
     * insert mode and after a few keys where it is cheap insurance ({@link NvimKeys#isBufferMutating}:
     * {@code p P x X s ~ . u <C-r>}); never after every key, which previously caused multi-second
     * hangs on {@code ciw}.
     */
    void input(String keys) throws Exception {
        long startNanos = System.nanoTime();
        try {
            inputKey(keys);
        } finally {
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            if (ms >= SLOW_KEY_WARNING_MS) {
                // The key itself only at FINE: a WARNING goes to Eclipse's Error Log (.metadata/.log),
                // and the key may be a character of a password typed into inputsecret() or a :!
                // prompt (0.2.1 security review).
                LOG.warning("A key took " + ms + " ms (mode=" + state.mode() + ")");
                LOG.fine(() -> "the slow key: input('" + keys + "')");
            }
        }
    }

    /**
     * Ends a completion Neovim is in, keeping the text as it stands ({@code CTRL-X CTRL-Z},
     * {@code :help i_CTRL-X_CTRL-Z}), and with it gives the insert back to Eclipse. For what is
     * not a key: the user clicked into the text or the editor lost the focus while the list was
     * open. Nothing when Neovim does not complete (any more): the mode is read here, on the input
     * thread, behind every key queued before, so the two keys can never arrive in Normal mode,
     * where {@code Ctrl-X} would subtract from a number; and {@link Neovim#typeText} types them
     * only into an open insert, with no mapping applied. Not in an insert Neovim owns: while
     * recording, the keys would become part of the macro.
     */
    void endCompletion() throws Exception {
        Mode mode = state.readMode();
        if (mode == null || mode.blocking() || !VimModes.isCompleting(mode.mode()) || !neovimDrivenInsert
                || neovimOwnsInsert) {
            return;
        }
        // Typed without mappings, as the re-typed text is: the user's own insert-mode mapping of
        // Ctrl-X must not run because of a click. And only into an open insert (typeText).
        if (nvim.typeText(END_COMPLETION, CURRENT_BUFFER)) {
            nvim.awaitKeysConsumed();
            state.readMode();
            state.publishState();
            if (mayHandBack()) {
                handBackToEclipse();
            }
        }
    }

    /**
     * One mouse event (a click, a drag, a release in the editor), handled by Neovim's own mouse as a
     * key is: Neovim moves the cursor or selects, then the new mode, cursor and selection are
     * published. The editor's selection then shows Neovim's visual selection.
     *
     * <p>While Neovim waits for the rest of a command ({@code f}, {@code r}) the event is dropped:
     * Neovim would not answer the script until that command is complete, and the script needs it to
     * find the clicked character on Neovim's screen ({@link LuaScripts#MOUSE}).
     */
    void mouse(MouseInput event) throws Exception {
        Mode before = state.readMode();
        if (before == null || before.blocking()) {
            LOG.fine(() -> "mouse " + event + " dropped: Neovim waits for the rest of a command");
            return;
        }
        noteInput();
        nvim.mouse(event);
        nvim.awaitKeysConsumed(); // the script queued the event as input
        Mode mode = state.readMode();
        if (mode != null && mode.blocking()) {
            return;
        }
        state.publishState();
    }

    /** Sends the user's {@code keys} to Neovim ({@link Neovim#type}), noting that it takes them ({@link #tookInput}). */
    private void type(String keys) throws Exception {
        noteInput();
        nvim.type(keys);
    }

    /**
     * Notes that Neovim takes a key or a click of the user's ({@link #tookInput}). Before the send,
     * not after: Neovim may run the key's {@code :restart} and its end may reach
     * {@code Activator.restartAfter} before this thread is back from the send. A send that fails
     * then counts all the same, which costs only a restart, as before the guard.
     */
    void noteInput() {
        tookInput = true;
    }

    /**
     * Whether Neovim took a key or a mouse event of the user's. Example: {@code false} for a Neovim
     * whose {@code init.lua} ran {@code :detach} at {@code FileType}, {@code true} once {@code :restart}
     * was typed. Any thread.
     */
    boolean tookInput() {
        return tookInput;
    }

    /** See {@link BufferPort#runBeforeNextKey}. Any thread. */
    void runBeforeNextKey(Runnable work) {
        beforeNextKey.set(work);
    }

    /**
     * Runs the work the key's own changes asked for ({@link #runBeforeNextKey}). An idle Neovim has
     * handled the key by now, and its changes are delivered: the answer to the mode request came after
     * them. (A Neovim in a timer's {@code vim.wait()} answers earlier; the work then runs from the
     * queue, or after the next key.) The state is published first, since the push places Neovim's
     * cursor at Eclipse's caret, which must be where the key put the cursor. Input thread.
     */
    private void finishKey() {
        if (beforeNextKey.get() == null) {
            return;
        }
        state.publishState();
        Runnable work = beforeNextKey.getAndSet(null);
        if (work != null) {
            work.run();
        }
    }

    private void inputKey(String keys) throws Exception {
        LOG.fine(() -> "input(" + keys + ") mode=" + state.mode());

        boolean wasTyping = state.isTypingMode();
        String modeBefore = state.mode();
        // A playback that is not over yet goes on with this key, which ends the macro's wait.
        boolean inPlayback = playback != null && !playback.isDone();
        // The key after a lone @ names the macro register and starts a playback.
        boolean startsPlayback = macroRegisterPending && !wasTyping && !inPlayback;
        macroRegisterPending = false;

        Playback started = startsPlayback ? nvim.beginPlayback() : null;
        Mode mode;
        try {
            type(keys);
            mode = state.readMode();
        } finally {
            if (started != null) {
                // Asked for at once, also when Neovim waits for a key now or the key failed: Neovim
                // answers once it is idle, and only that answer releases the changes held back.
                playback = started.askForResult();
            }
        }
        if (mode != null && mode.blocking()) {
            // Waiting for the rest of the command (see the method comment): nothing to sync yet, and
            // a buffer request would not be answered until the wait is over.
            macroRegisterPending = "@".equals(keys) && !wasTyping;
            return; // Neovim sends the pending command itself (msg_showcmd "2f")
        }
        if (started != null || inPlayback) {
            awaitPlayback();
            finishKey();
            state.publishState();
            return;
        }
        finishKey(); // before the sync: once the editor has that, Eclipse may type
        ModeTransition transition = ModeTransition.after(modeBefore, state.mode(), neovimDrivenInsert,
                !status.recordingRegister().isEmpty(), inFocusedFloat, keys);
        switch (transition) {
            case ENTER_NEOVIM_INSERT -> {
                neovimDrivenInsert = true;
                neovimOwnsInsert = true; // to the end: never handed back, even if a gap key asked for it
            }
            case LEAVE_NEOVIM_INSERT -> {
                if (!insertGoesOn(state.mode())) { // Ctrl-O in an insert Neovim owns: it goes on
                    neovimDrivenInsert = false;
                    neovimOwnsInsert = false;
                }
            }
            // ENTER_INSERT leaves the flag alone, never clears it: the key listener may already have
            // made this insert Neovim-driven (a key typed before the sync below reached the editor).
            case ENTER_INSERT, TEXT_CHANGED, NONE -> { }
        }
        if (transition == ModeTransition.ENTER_INSERT) {
            state.syncBuffer(noKeyWaitsAfter(keysTaken)); // the insert-start handshake
        } else if (transition.syncsBuffer()) {
            state.syncBuffer();
        }
        state.publishState();
        if (mayHandBack()) {
            handBackToEclipse();
        }
    }

    /**
     * The check, on the UI thread once the editor has applied an insert's first full sync, that lets
     * Eclipse type only if no key waits for Neovim behind the one that entered the insert. If keys
     * wait, they reach Neovim's insert after the sync was read, so their line events would land
     * among Eclipse's typing: the insert stays Neovim's ({@link #handBackPending}), and the last of
     * those keys hands it back ({@link #handBackToEclipse}), as for a key typed before the sync.
     *
     * <p>Example: {@code ihello<Esc>ibye} typed fast. The keys after Esc go to Neovim, queued behind
     * the leave (NeovimSession.leaveInsertModeAsync). The second {@code i} enters insert mode while
     * {@code b}, {@code y} and {@code e} still wait in the queue; the mode change has ended the
     * Neovim-driven insert they were sent in, so without this check Eclipse typed the next key, and
     * Neovim's events for {@code bye} could then overwrite it. The same holds for {@code ibye} typed
     * fast in Normal mode: {@code b}, {@code y} and {@code e} were routed as Normal-mode keys before
     * Neovim reported the insert.
     *
     * @param taken the keys taken from the queue when the sync was read ({@link #keysTaken})
     */
    private BooleanSupplier noKeyWaitsAfter(long taken) {
        return () -> {
            if (keysQueued.get() == taken) {
                return true;
            }
            if (state.isTypingMode() && !neovimDrivenInsert) {
                neovimDrivenInsert = true;
                handBackPending = true;
            }
            return false;
        };
    }

    /**
     * Whether the insert Neovim drives now may go back to Eclipse ({@link #handBackPending}). Not
     * while Neovim completes ({@link VimModes#isCompleting}): the next key steers the completion
     * ({@code Ctrl-N} for the next match, {@code Ctrl-Y}, {@code Ctrl-E}) or ends it, which Neovim
     * alone can tell, so it must reach Neovim. The key that ends it brings plain insert mode back,
     * and with it the hand-back. Example: {@code al}, {@code Ctrl-N} ({@code alpha}, mode
     * {@code ic}), {@code Ctrl-N} ({@code alphabet}), {@code (}: Neovim inserts the bracket, its
     * mode is {@code i}, Eclipse types the next key. Nor in replace mode (the Insert key, typed while
     * Neovim drives), which only Neovim types.
     */
    private boolean mayHandBack() {
        return handBackPending && neovimDrivenInsert && !neovimOwnsInsert && !inFocusedFloat && state.isTypingMode()
                && !VimModes.isCompleting(state.mode()) && !VimModes.isReplace(state.mode()) && completionsQueued.get() == 0
                && status.recordingRegister().isEmpty();
    }

    /**
     * Gives the rest of an insert back to Eclipse once Neovim has the keys it was given meanwhile
     * (docs/design/INSERT_CTRL_KEYS.md, section 5). Example: Eclipse typed {@code foo}, the user
     * pressed {@code Ctrl-R} (Neovim drives, since it waits for a register name), then {@code a}:
     * Neovim inserts register {@code a} and is in plain insert mode again. Or a letter typed in the
     * millisecond after {@code Ctrl-W}, before Eclipse had Neovim's text, went to Neovim. The same
     * handshake as at the start of an insert follows: a full sync, and once the editor has applied
     * it, Eclipse types. {@code .} still repeats the whole insert, since Neovim's insert never ended.
     *
     * <p><b>Keys in flight.</b> Keys typed while Neovim drives go to Neovim, queued in order. A key
     * queued before the editor applied the sync, but typed into Neovim after the read, would arrive
     * as a buffer event while Eclipse already types, and could land among Eclipse's own typing. So
     * the hand-back starts only when no key waits, and is called off when the editor applies the
     * sync if one was queued since. The insert then stays Neovim's, and the next key retries.
     */
    private void handBackToEclipse() {
        long taken = keysTaken;
        if (keysQueued.get() != taken) {
            return; // keys wait: the last of them retries
        }
        state.syncBuffer(() -> {
            // On the UI thread, where keys are routed: nothing can be queued during this check.
            if (!mayHandBack() || keysQueued.get() != taken) {
                return false;
            }
            handBackPending = false;
            neovimDrivenInsert = false;
            return true;
        });
    }

    /**
     * After {@code @a}: waits until the editor has what the macro changed. Its many buffer events are
     * held back; instead the editor gets the final text once and applies it as a single minimal edit.
     * This is also much faster than applying every intermediate change on the UI thread, and it cannot
     * show half-finished states. The answer comes when the macro has finished (Neovim gives it only
     * when idle), hence the long timeout.
     *
     * <p>With the text go the lines the macro changed ({@link HeldChanges}): if Eclipse edited the
     * document while the macro played, the whole text would take that edit out again.
     *
     * <p>A macro that runs longer than the timeout goes on, its changes still held back: the editor
     * gets them when it ends. Only the keys behind it no longer wait.
     */
    private void awaitPlayback() {
        try {
            playback.get(macroTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // The next keys are ordinary ones. One that waited too could wait for itself: once the macro
            // ends, Neovim takes the "f" typed behind it and waits for a character, which would be
            // queued behind the "f".
            playback = null;
            LOG.log(Level.WARNING, "a macro is still running; the editor gets its changes when it ends", e);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "buffer sync after macro failed", e);
        }
    }

    /**
     * Leaves an insert Eclipse typed: Esc is a sync point ({@link #syncInsertThenInput}), its key
     * {@code <Esc>}, and Neovim does all of Esc itself.
     * <ol>
     *   <li>Steps 1 to 3 of a sync point ({@link #handOverTypedText}): the typed text is re-typed
     *       into Neovim's insert, the document is pushed (Eclipse's text is authoritative:
     *       auto-indent, a closing bracket), and Neovim's cursor goes to the caret.</li>
     *   <li>The key ({@code <Esc>}, or {@code <C-c>} below) is sent, with buffer events on, also
     *       when the hand-over failed. For {@code <Esc>} Neovim
     *       then does what Vim's Esc does: it repeats the insert for a count ({@code 3ihi} gives
     *       {@code hihihi}, {@code 2o} two lines with Neovim's own indent), runs
     *       {@code InsertLeave}, and puts its cursor one character left. The count's copies reach
     *       the document as buffer events, as any change of Neovim's does. Without a count the
     *       insert's text is already in the document, and Esc changes nothing.</li>
     *   <li>The editor's view goes to Neovim ({@link EditorSteps#view}), last, so that it drags
     *       only a Normal-mode cursor.</li>
     * </ol>
     * Example: {@code 3i}, {@code hi} typed in Eclipse, Esc: Neovim gets {@code hi}, its cursor after
     * it, then {@code <Esc>}, and the document gets {@code hihi} more, the caret on the last {@code i}.
     *
     * <p>Without a plan (nothing typed, or not one plain insertion) only the document is pushed and
     * the cursor put on the caret: the text is right, but {@code .} and a count know no typed text
     * ({@code 3o} still opens its two more lines, empty, as Vim's {@code 3o<Esc>} does).
     *
     * <p>{@code Ctrl-C} takes the same route with {@code <C-c>} as its key: Neovim then ends the
     * insert as its {@code Ctrl-C} does in a terminal, a user's {@code <C-c>} mapping included: as
     * {@code Esc} does, with a count's copies and {@code InsertLeave} (Vim's {@code Ctrl-C} drops
     * both). Example: {@code 3ihi} and {@code Ctrl-C} leave {@code hihihi}. As in Vim,
     * {@code <C-c>} also interrupts what Neovim is running then, where that code checks
     * for an interrupt. So it waits for the work the hand-over started
     * ({@link #awaitIdleBeforeCtrlC}): the cursor move and the push start {@code CursorMovedI} and
     * {@code TextChangedI}, which run after Neovim answered {@code setCursor}, and the timers and
     * {@code vim.schedule} callbacks their handlers queue; a {@code <C-c>} arriving while one of
     * them is busy interrupted it instead of ending the insert. Work set to run later
     * ({@code vim.defer_fn}) is not waited for: it runs once the insert has ended.
     *
     * @param sync   what to hand over, or {@code null} for nothing but the document
     * @param key    the key that ends the insert: {@code <Esc>}, or {@code <C-c>}
     * @param editor of the editor the insert was typed in
     * @param beforeKey run once the text is handed over, or could not be, and the key is next
     */
    void leaveInsertMode(InsertReplay.SyncPoint sync, String key, EditorSteps editor, Runnable beforeKey)
            throws Exception {
        leavingInsert = true;
        handOverStarted();
        try {
            try {
                if (!handOverTypedText(sync, false, editor)) {
                    LOG.warning("Neovim was no longer in this insert, so the typed text was not re-typed "
                            + "(it would have run as commands); dot-repeat and a count will not include it");
                }
            } finally {
                // Sent even where Neovim had left the insert behind Eclipse's back (a timer's
                // stopinsert, handOverTypedText then typed nothing): in Normal mode <Esc> only ends a
                // pending command and <C-c> shows Neovim's hint on how to quit, and the editor's
                // insert ends with the mode Neovim reports. And
                // sent when the hand-over failed (a request timed out): Neovim would otherwise stay
                // in insert mode with Eclipse's typing paused, until the next Esc.
                beforeKey.run();
                awaitIdleBeforeCtrlC(key);
                type(key);
            }
            nvim.awaitKeysConsumed(); // the count's copies have been dispatched, the cursor has moved
            // The view last, after the Esc: SET_TOPLINE's `show` drags a cursor outside the editor's
            // view into it, and before the Esc that would be the insert's cursor, so Neovim's Esc
            // (a count's copies, '^, InsertLeave) would act where it was dragged. Example: 3ihi on
            // line 1, the wheel scrolled the editor to line 101, Esc: the copies belong on line 1.
            // After the Esc it moves a Normal-mode cursor only, as the editor's view asks (D6).
            if (editor.view() != null) {
                editor.view().run();
            }
        } finally {
            leavingInsert = false;
            neovimDrivenInsert = false;
            neovimOwnsInsert = false;
            handBackPending = false;
        }
        // After the flag: the editor ignores Neovim's cursor and top line while Esc is handled
        // (the re-typing's and the <Esc>'s reports would scroll the editor to the old caret), and
        // takes the final ones from here.
        state.syncModeAndCursor();
        finishKey(); // a count's copies may have been copied on by a linked rename
    }

    /**
     * Before a {@code <C-c>}, waits until Neovim is about to wait for a key
     * ({@link Neovim#awaitWaitingForKey}): a request's round trip, and in a plain insert the
     * {@code SafeState} notice after it (about a millisecond when Neovim was idle). Not a fixed
     * time. Neovim takes
     * {@code <C-c>} at once even while it is busy, as an interrupt. Probed on Neovim 0.12.7, with a
     * user's {@code CursorMovedI} handler that the hand-over's cursor move started:
     * <ul>
     *   <li>a loop or {@code system()}: a {@code <C-c>} sent at once cut the handler short, and the
     *       insert ended with the count's copies, as Esc ends it. Neovim answers a request only
     *       after such a handler, so the round trip alone waits for it.</li>
     *   <li>{@code :sleep} or {@code vim.wait()}: these handle queued work themselves, so Neovim
     *       answered the request at once, in the middle of the handler, and a {@code <C-c>} sent
     *       then interrupted the handler or was used up, and the insert stayed open. The
     *       {@code SafeState} notice comes as the handler ends (half a second for
     *       {@code :sleep 500m}).</li>
     *   <li>a timer callback or a {@code vim.schedule} callback the handler queued, with a
     *       {@code :sleep} or {@code vim.wait()}: not yet running when Neovim answered (nothing in
     *       {@code state()}), so a wait arranged only for a running handler sent the
     *       {@code <C-c>} at once, and it interrupted the callback; the insert stayed open. The
     *       {@code SafeState} notice comes once the callback has run.</li>
     *   <li>{@code input()} or {@code confirm()}: the handler waits for a key in another mode
     *       ({@code c}, {@code r?}), so the {@code <C-c>} goes at once and cancels the prompt, as in
     *       a terminal.</li>
     *   <li>{@code getchar()}: the handler waits for a key in mode {@code i}, which looks like a
     *       {@code :sleep} by every sign Neovim gives, and gets the {@code <C-c>} once the wait runs
     *       out: {@code SafeState} comes only after a key.</li>
     * </ul>
     *
     * <p>With {@code 'eventignore'} ignoring {@code SafeState} no notice would come, so none is
     * waited for, and the {@code <C-c>} goes after the round trip alone.
     *
     * <p>{@code <Esc>} needs no wait: it does not interrupt. A failed wait (no answer or no notice,
     * each within a request's time, {@link Rpc#TIMEOUT_SEC}) is logged, and the key is sent all the same,
     * for the reason the caller sends it after a failed hand-over.
     */
    private void awaitIdleBeforeCtrlC(String key) {
        if (!CTRL_C.equalsIgnoreCase(key)) {
            return;
        }
        try {
            nvim.awaitWaitingForKey();
        } catch (InterruptedException e) {
            // The input thread was interrupted (the session closes, and its shutdown interrupted
            // the request before an answer): keep the interrupt; the caller's send then fails too.
            // A wait for the notice that the shutdown failed first ends in the branch below, with
            // one warning as the session closes.
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOG.log(Level.WARNING,
                    "Neovim did not come to wait for a key before Ctrl-C; sending it all the same", e);
        }
    }

    /**
     * Whether {@link #leaveInsertMode} or {@link #syncInsertThenInput} runs now, or is queued
     * (see {@link #leavingInsert} and {@link #handOversQueued}). Any thread.
     */
    boolean isLeavingInsertMode() {
        return leavingInsert || handOversQueued.get() > 0;
    }

    /**
     * Eclipse stops typing and {@code queue} puts {@code work} on the input thread: the Esc
     * ({@link #leaveInsertMode}) or the sync point ({@link #syncInsertThenInput}) that hands the
     * typed text to Neovim. Neovim's reports are ignored from this moment until the work starts
     * ({@link #handOversQueued}), and then while it runs ({@link #leavingInsert}). The count goes up
     * before the pause, since the pause alone makes the editor take Neovim's reports again; so every
     * moment is covered by one of the two. UI thread.
     *
     * @param queue queues the work, {@code false} if it will never run (the session is closed)
     */
    void handOver(Predicate<InputThread.Task> queue, InputThread.Task work) {
        handOversQueued.incrementAndGet();
        state.pauseEclipseTyping();
        if (!queue.test(work)) {
            handOverStarted(); // it never will: nothing to wait for
        }
    }

    /**
     * A queued Esc or sync point starts, with {@link #leavingInsert} already set, or was refused
     * ({@link #handOver}). Never below 0: a call that was not queued (a test calls
     * {@link #leaveInsertMode} itself) counts nothing.
     */
    private void handOverStarted() {
        handOversQueued.updateAndGet(n -> Math.max(0, n - 1));
    }

    /**
     * Returns once Neovim has taken the re-typed text, so that the push comes after it and writes over it.
     * Text that comes after the push is in Neovim twice, and then in the document. The wait is for a
     * plug-in's handler that the cursor move at the base position started ({@code CursorMovedI}). It takes
     * two forms, and {@link Neovim#awaitTypedTextTaken}, asked again when it runs out of time, is right for both:
     * <ul>
     *   <li>The handler lets Neovim answer in its middle ({@code vim.wait()}, as a synchronous request to a
     *       language server; {@code :sleep}): the text was fed, but is taken only as the handler ends. An
     *       answer says nothing then; that Neovim is about to wait for a key does.</li>
     *   <li>The handler blocks Neovim (a loop, {@code system()}): nothing is answered until it ends.</li>
     * </ul>
     * A handler that outlasts {@link #TEXT_TAKEN_TRIES} still brings the text twice, and so does one that waits
     * where {@code 'eventignore'} holds {@code SafeState}, so that Neovim cannot say it. Input thread.
     */
    private void awaitTextTaken() {
        try {
            for (int tries = 0; tries < TEXT_TAKEN_TRIES; tries++) {
                try {
                    nvim.awaitTypedTextTaken();
                    return;
                } catch (TimeoutException e) {
                    LOG.log(Level.FINE, "Neovim has not taken the re-typed text yet", e);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // the session closes: the push fails at once too
        } catch (Exception e) {
            LOG.log(Level.FINE, "Neovim cannot be asked whether it took the re-typed text", e);
        }
    }

    /**
     * Types the plan's text at its base position into Neovim's open insert, with no mapping or
     * abbreviation applied ({@link Neovim#typeText}), so the user's own insert mappings can stay
     * (docs/design/INSERT_CTRL_KEYS.md, section 3). Example: with {@code inoremap jk <Esc>}, Eclipse's
     * typed {@code jk} is re-typed as two letters and does not end the insert half way.
     * {@link Neovim#awaitKeysConsumed()} follows every chunk, so the text is processed before the
     * next step. Then, if the caret is inside the typed text's last line, the cursor moves back to
     * it inside the insert ({@link Neovim#backOver}), as mini.pairs moves it back over the bracket
     * it closed: the count and {@code .} repeat the move with the text.
     *
     * @return {@code false} if Neovim was not in an insert (any more), so the rest was not typed:
     *         the text must not become Normal-mode commands ({@link LuaScripts#TYPE_TEXT})
     */
    private boolean typeAtBase(InsertReplay.Plan plan, int bufnr) throws Exception {
        nvim.setCursor(plan.baseLine1Based(), plan.baseCol0Based());
        for (String chunk : plan.textChunks()) {
            if (!nvim.typeText(chunk, bufnr)) {
                return false;
            }
            nvim.awaitKeysConsumed();
        }
        if (!plan.backOver().isEmpty()) {
            if (!nvim.backOver(plan.backOver(), bufnr)) {
                return false;
            }
            nvim.awaitKeysConsumed();
        }
        return true;
    }

    /**
     * A <em>sync point</em>: a {@code Ctrl} key Neovim handles in the middle of an insert Eclipse
     * types (docs/design/INSERT_CTRL_KEYS.md, section 2); Esc is one too ({@link #leaveInsertMode}).
     * Example: Eclipse typed {@code foo bar}, the user presses {@code Ctrl+W}.
     * <ol>
     *   <li>The typed text is re-typed into Neovim's still-open insert ({@code foo bar}), so the
     *       insert Neovim records goes on.</li>
     *   <li>The document is pushed: Eclipse's text is authoritative (auto-indent, a closing bracket
     *       Eclipse added, or typing the re-typing cannot express).</li>
     *   <li>Neovim's cursor goes to the caret, and Neovim's window to the editor's view (Eclipse
     *       scrolled alone while it typed).</li>
     *   <li>The key is sent: Neovim's own {@code <C-w>} deletes {@code bar} as Vim does, {@code .}
     *       later repeats the whole insert, {@code Ctrl-U} still knows where the insert began.</li>
     *   <li>Its change reaches the document as a buffer event. If Neovim is still in insert mode,
     *       Eclipse types again once the editor has applied it: the same handshake as at the start of
     *       an insert ({@link StateSync#isEclipseTypingReady()}), with a full sync for a document of
     *       up to {@link ChangedLines#COMPARE_WHOLE_UP_TO_LINES} lines. After {@code Ctrl-O} Neovim is in
     *       {@code niI} until its one command ends, and entering insert again syncs then.</li>
     * </ol>
     * If the key leaves Neovim waiting for another ({@code Ctrl-R} for a register, {@code Ctrl-V},
     * {@code Ctrl-K}), Neovim drives the insert until it has that key: every key goes to it, and it
     * answers no request until that key arrives, so nothing is read here. Then Eclipse types again
     * ({@link #handBackToEclipse}).
     *
     * <p>Buffer events stay suppressed from the re-typing until the key: Eclipse has that text
     * already, and applying Neovim's events for it would insert it twice. Their cursor reports are
     * dropped by the editor meanwhile ({@link #isLeavingInsertMode()}).
     *
     * @param sync   what to hand over, or {@code null} for nothing but the document
     * @param key    the key, in Neovim notation ({@code <C-w>})
     * @param editor as for {@link #leaveInsertMode}
     */
    void syncInsertThenInput(InsertReplay.SyncPoint sync, String key, EditorSteps editor) throws Exception {
        syncInsertThenInput(sync, key, editor, false);
    }

    /**
     * A sync point whose key starts Neovim's completion ({@code <C-n>}, {@code <C-p>},
     * {@code <C-x><C-l>}), counted by {@link #completionQueued} when it was routed. As
     * {@link #syncInsertThenInput}, except at its end: while Neovim completes, typing does not go
     * back to Eclipse ({@link #mayHandBack}). A completion that is over at once (the keys were
     * {@code <C-x>} and one that names no kind, or Neovim left the insert meanwhile) hands back as
     * a key typed in a Neovim-driven insert does ({@link #handBackToEclipse}).
     */
    void syncInsertThenComplete(InsertReplay.SyncPoint sync, String keys, EditorSteps editor) throws Exception {
        try {
            syncInsertThenInput(sync, keys, editor, true);
        } finally {
            completionsQueued.updateAndGet(n -> Math.max(0, n - 1));
        }
        if (mayHandBack()) {
            handBackToEclipse();
        }
    }

    private void syncInsertThenInput(InsertReplay.SyncPoint sync, String key, EditorSteps editor, boolean completion)
            throws Exception {
        boolean inInsert;
        leavingInsert = true;
        handOverStarted();
        try {
            inInsert = handOverTypedText(sync, true, editor);
            // Asked again now: the insert can have ended while Neovim took the text (typed_keys.lua).
            Mode now = state.readMode();
            inInsert &= now == null || now.blocking() || VimModes.isTyping(now.mode());
        } finally {
            leavingInsert = false;
        }
        if (!inInsert) {
            // Neovim left the insert behind Eclipse's back (a timer's stopinsert): the key is not sent
            // either, since in Normal mode Ctrl-W or Ctrl-R is another command. The editor hears the
            // real mode and ends its insert; the document is already pushed.
            LOG.warning("Neovim was no longer in this insert, so the typed text was not re-typed, or not all of it "
                    + "(it would have run as commands), and the key was not sent");
            state.publishState();
            return;
        }
        boolean mapped = completion && mappedInInsert(key);
        if (mapped) {
            // The rest of this insert is Neovim's (mappedInInsert): Eclipse types none of it.
            // Marked before the key is sent, so that a mapping which leaves the insert ends the
            // marking too (onModeChanged), instead of having it set again behind that report. Kept
            // if sending fails: a timed-out key may still reach Neovim and its mapping still run,
            // and an insert Neovim types is right whether the key arrived or not.
            neovimDrivenInsert = true;
            neovimOwnsInsert = true;
            handBackPending = false;
        }
        type(key);
        Mode mode = state.readMode();
        if (mode != null && mode.blocking()) {
            // Neovim answers no request until it has the key it waits for: nothing more is read.
            // Marked only while the insert goes on. A key (or a mapping) that left it for a
            // pending operator (mode no, as after <Esc>d) ended the insert: the report of that mode
            // ends the marking, and setting it here, after the report, left a Neovim-driven insert
            // behind with none going on.
            if (insertGoesOn(mode.mode())) {
                neovimDrivenInsert = true;
                if (!mapped && !neovimOwnsInsert) {
                    handBackPending = true; // until Neovim has the key it waits for (inputKey)
                }
            }
            return;
        }
        // The key's buffer events have been dispatched once Neovim has consumed it; the cursor is
        // published after them, so the caret lands on the changed text.
        nvim.awaitKeysConsumed();
        state.readMode(); // again: only now has Neovim surely taken the key, and a completion shows in the mode
        finishKey(); // before Eclipse may type
        state.publishState();
        if (mapped) {
            // Neovim types on; its text came as buffer events, and a short document is compared
            // whole as well, without ever letting Eclipse type in this insert again.
            if (state.isTypingMode() && (sync == null || ChangedLines.comparesWhole(sync.documentLines()))) {
                state.syncBuffer(() -> false);
            }
            return;
        }
        if (completion) {
            // Neovim types this insert since the key was routed (completionQueued). While it
            // completes it types on; its text for the match came as a buffer event, and a short
            // document is compared whole as well, without letting Eclipse type. The key that ends
            // the completion hands the insert back (inputKey); if it is over already, the caller does.
            if (state.isTypingMode() && VimModes.isCompleting(state.mode())
                    && (sync == null || ChangedLines.comparesWhole(sync.documentLines()))) {
                state.syncBuffer(() -> false);
            }
            return;
        }
        if (state.isTypingMode()) {
            // The handshake: Eclipse types again once the document has Neovim's text. The key's line
            // events bring that text; a short document is also compared whole, which repairs any
            // difference (ChangedLines.COMPARE_WHOLE_UP_TO_LINES), a long one only waits for them.
            if (sync == null || ChangedLines.comparesWhole(sync.documentLines())) {
                state.syncBuffer();
            } else {
                state.letEclipseTypeOnceApplied();
            }
        }
    }

    /**
     * Whether {@code key}, a completion key about to go to Neovim ({@link #syncInsertThenComplete}:
     * {@code <C-n>}, {@code <C-p>}, {@code <C-x><C-l>}), is taken by an Insert-mode mapping
     * ({@link Neovim#insertKeyMapped}), asked of Neovim right before the key is sent. Such a mapping
     * is a completion plug-in's or the user's, and what it does may come later than the key's
     * answer: nvim-cmp's {@code Ctrl-N} inserts the match about 150 ms after the key, once its
     * sources have answered. Handed back to Eclipse at once, the insert would have Eclipse typing
     * while that text arrives: Neovim's cursor report is dropped then ({@code editor/CaretSync}), so
     * the caret stays before the match and the next letters land inside the word
     * ({@code al}, {@code Ctrl-N}, {@code p} gave {@code alppha}), and keys typed in those 150 ms
     * would reach Neovim's text later than its change. So Neovim types the rest of that insert, as
     * in a macro being recorded ({@link #neovimOwnsInsert}): the plug-in's menu follows the typing,
     * and its Enter and {@code Tab} work as it defines them. The cost: Eclipse's typing helpers
     * (closing brackets, auto-indent) are left out until {@code Esc}.
     *
     * <p>Only the completion keys are asked about: Neovim maps none of them itself (a Lua spec
     * fails if a release starts to), while it does map other insert {@code Ctrl} keys
     * ({@code Ctrl-W} to {@code <C-G>u<C-W>}, {@code Ctrl-U}, {@code Ctrl-S}), and asking about those
     * would take Eclipse's typing away after a plain {@code Ctrl-W}. An unmapped completion key,
     * Neovim's own {@code Ctrl-N}, hands back as before. A failed question counts as unmapped, the
     * behavior before. Input thread.
     */
    private boolean mappedInInsert(String key) {
        try {
            return nvim.insertKeyMapped(key);
        } catch (InterruptedException e) {
            // Counted as unmapped; the flag is kept so that the key's send and waits that follow
            // end at once, as any interrupted input-thread task's do.
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            LOG.log(Level.FINE, "Could not ask whether " + key + " is mapped in Insert mode", e);
            return false;
        }
    }

    /**
     * Steps 1 to 3 of {@link #syncInsertThenInput}, and of {@link #leaveInsertMode}: the one place
     * typed text is re-typed into Neovim.
     *
     * @param viewBeforeKey whether the editor's view goes to Neovim here ({@link EditorSteps#view}):
     *                      at a {@code Ctrl} key, not at Esc, which sends it after its key
     * @param editor        of the editor the insert was typed in
     *
     * @return {@code false} if Neovim was found outside an insert, so the typed text was not
     *         re-typed (the caller logs it) and a {@code Ctrl} key must not be sent
     */
    private boolean handOverTypedText(InsertReplay.SyncPoint sync, boolean viewBeforeKey, EditorSteps editor)
            throws Exception {
        boolean inInsert = true;
        state.setSuppressBufferEvents(true);
        try {
            InsertReplay.Plan typed = sync == null ? null : sync.typed();
            if (typed != null) {
                // Waits as long as Neovim is busy (BusyWait): each step below gives up after a few seconds, so
                // without this a plug-in at work would cost '.' the typed text, and hold a Ctrl-C up for them all.
                state.readMode();
                try {
                    inInsert = typeAtBase(typed, editor.bufnr());
                } catch (InterruptedException e) {
                    // The session closes: with the interrupt kept, each step below ends at once too.
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    // The push below still makes the text right; only . misses the typed text.
                    LOG.log(Level.WARNING, "re-typing the typed text into Neovim failed; dot-repeat will not include it", e);
                }
                awaitTextTaken();
            }
            if (editor.push() != null) {
                editor.push().run();
            }
            if (sync != null) {
                nvim.setCursor(sync.caretLine1Based(), sync.caretCol0Based());
            }
        } finally {
            state.setSuppressBufferEvents(false);
        }
        if (viewBeforeKey && editor.view() != null) {
            nvim.awaitKeysConsumed();
            editor.view().run();
        }
        return inInsert;
    }
}
