// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Handle;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Mode;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.NeovimApi;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.NeovimErrorException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.WinCursor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BottomRows;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CommandOrigin;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CommandWindowView;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.Diagnostic;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridEvent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.MouseOption;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.Grids;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EditPath;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.Indentation;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.JumpLabels;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LatestValue;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimHighlight;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimExecutable;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PageBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.QuickfixEntries;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.SearchMatch;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.StatusItem;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.StatusLines;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewContent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewText;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewportSize;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.VimModes;

/**
 * Façade over one embedded {@code nvim --embed} process, through the plug-in's own msgpack-rpc
 * client ({@link NeovimConnection}, {@code core/rpc}).
 *
 * <h2>Threading (important)</h2>
 * <ul>
 *   <li>Every blocking RPC ({@code await}) must run on the single <em>input thread</em>
 *       ({@link InputThread}), never on the SWT UI thread: a stalled call would freeze the IDE.
 *       The {@code *Async} methods queue work onto that thread, which also keeps multi-key
 *       sequences such as {@code ciw} in order.</li>
 *   <li>Listener callbacks run on the input thread or an RPC thread; listeners must hop to the UI
 *       thread themselves ({@code Display.asyncExec}).</li>
 *   <li>The public blocking methods ({@link #input}, {@link #getBufferLines}, ...) are intended
 *       for the input thread and for tests/integration code.</li>
 * </ul>
 *
 * <h2>State flow</h2>
 * Neovim owns the buffer. Text changes arrive through {@code nvim_buf_lines_event}; mode, cursor
 * and yanks arrive through the autocmds in {@link LuaScripts#SETUP}; messages and the pending
 * command arrive as UI events ({@code ext_messages}) and go to {@link StatusTracker}. After each key
 * the session also polls mode, cursor and visual selection, because notifications can lag a key
 * behind. Both paths go through {@link StateSync}.
 *
 * <p>Each Eclipse document has its own Neovim buffer ({@link DocumentBuffer}), so undo history and
 * marks survive switching editors. Exactly one of them is <em>attached</em> at a time: its events
 * reach the listeners. Line events of the other document buffers go to that document's own listener
 * ({@link DocumentBufferPort}), so {@code :bufdo} edits reach every file; cursor and mode events of
 * other buffers are dropped.
 */
public final class NeovimSession implements AutoCloseable, KeyRouter.Neovim, BufferPort, CursorPort,
        DocumentBufferPort, DiagnosticsPort, FoldsPort, ViewportPort, QuickfixPort, SearchPort {

    private static final Logger LOG = Logger.getLogger(NeovimSession.class.getName());

    /**
     * Upper bound for the per-key state read. Short on purpose: if Neovim unexpectedly defers the
     * request, a keystroke should cost a fraction of a second, not {@value Rpc#TIMEOUT_SEC}s.
     */
    private static final long STATE_TIMEOUT_MS = 750;
    /**
     * How long an Esc or a {@code Ctrl} key waits for a plug-in's handler that goes on once Neovim has taken
     * the typed text. Longer than the second a synchronous request to a language server may take by default
     * ({@code :help vim.lsp.buf_request_sync()}); a handler that waits for the user's next key
     * ({@code getchar()}) costs all of it at every Esc.
     */
    private static final long TAKEN_TEXT_WAIT_SEC = 2;
    /**
     * How often Neovim is asked again whether it has taken the typed text, while a handler waits before it
     * does. Such a handler may go on to wait for a key: the sooner that is known, the shorter the Esc.
     */
    private static final long TYPED_TEXT_ASK_SEC = 1;

    /** {@code Ctrl-C} in Neovim's notation. */
    static final String CTRL_C = "<C-c>";

    // ---- connection ----

    /** The process and RPC stack. */
    private final NeovimConnection connection;
    /** Shortcut for {@code connection.api()}. */
    private final NeovimApi api;
    /** Neovim's {@code "+} and {@code "*} registers in the system clipboard (Eclipse is the provider). */
    private final ClipboardRegisters clipboard;

    // ---- buffers and keys ----

    /** The key-input pipeline. */
    private final KeyInput keyInput;
    /** The raw Neovim calls {@link #keyInput} makes. */
    private final KeyInputNeovim neovimKeys = new KeyInputNeovim();
    /** Eclipse's caret in an insert Eclipse types. */
    private final TypedCaret typedCaret;
    /** Status bar parts and macro recording, published to listeners. */
    private final StatusTracker status = new StatusTracker();

    /** One Neovim buffer per Eclipse document, and which one is attached. */
    private final DocumentBuffers buffers;
    /** The input thread's waits for a busy Neovim, which only a {@code <C-c>} gets past. */
    private final BusyWait busy;
    /** Who hears of Neovim's changes to each document buffer that is not attached. */
    private final Map<DocumentBuffer, Consumer<BufferChange>> unattachedListeners = new ConcurrentHashMap<>();
    /**
     * Documents whose editor has let go though Neovim may still be in their window
     * ({@link #setEditorMirrors}): their changes take the unattached route. Each with an object of its
     * own for this letting go, so that an attach ends only the one it came after. Any thread.
     */
    private final Map<DocumentBuffer, Object> editorLetGo = new ConcurrentHashMap<>();
    /**
     * The buffer whose line events are now the echo of {@link #setDocumentBufferLines}, or
     * {@link NotificationBridge#UNKNOWN_BUFFER}: set and cleared by the {@code eclipse_echo}
     * notifications around the write ({@link LuaScripts#SET_DOCUMENT_LINES}), so exactly the write's
     * own events are dropped; they would bring Eclipse's text back to the document it came from.
     * RPC reader thread only.
     */
    private int echoBufnr = NotificationBridge.UNKNOWN_BUFFER;
    /** The macros playing now, whose line events wait for the macro's end. */
    private final HeldPlaybacks playbacks = new HeldPlaybacks();

    // ---- state ----

    /** Mode, cursor and typing state, and reading them from Neovim. */
    private final StateSync state;
    private volatile boolean closed;
    /**
     * True when the user's config makes every yank go to the clipboard provider
     * ({@code clipboard=unnamed[plus]}): the provider writes the OS clipboard (ours, see
     * {@link ClipboardRegisters}, or the user's own {@code g:clipboard}). Then plain yanks must not
     * also be copied: the two writers race, the text can differ (line separators), Neovim then no
     * longer recognizes its own register contents and pastes a whole-line yank ({@code yyP}) as
     * characters at the cursor. (The Lua hook stands down too; this is the second guard.)
     */
    private volatile boolean nvimManagesClipboard;
    /**
     * Whether Eclipse's folds are mirrored into Neovim ({@link FoldsPort#foldsEnabled()}): the answer
     * of {@link LuaScripts#FOLDS}, run once at start after the user's config. Written once, in
     * {@link #initialize}, before the session is handed out.
     */
    private volatile boolean foldsEnabled;
    /**
     * Whether Eclipse's problems are sent to Neovim ({@link DiagnosticsPort#problemsEnabled()}): the
     * answer of {@link LuaScripts#PROBLEMS}, run once at start after the user's config. Written once,
     * in {@link #initialize}, before the session is handed out.
     */
    private volatile boolean problemsEnabled;
    /**
     * Whether search matches are reported ({@link SearchPort#searchEnabled()}): the answer of
     * {@link LuaScripts#SEARCH}, run once at start after the user's config. Written once, in
     * {@link #initialize}, before the session is handed out.
     */
    private volatile boolean searchEnabled;
    /**
     * Whether Neovim's own highlights are reported ({@link SearchPort#highlightsEnabled()}): the
     * answer of {@link LuaScripts#HIGHLIGHTS}, run once at start after the user's config. Written
     * once, as {@link #searchEnabled}.
     */
    private volatile boolean highlightsEnabled;
    /**
     * Whether plug-ins' floating windows are drawn ({@link #floatingWindowsDrawn()}): false until the
     * start is done ({@link #initialize}), then for good. Before, Neovim's windows are not set up,
     * no editor shows them, and no key is typed, so no plug-in's float is drawn, and none is closed
     * for being undrawn ({@code Grids.unseenCursor}, which follows the same value). Written once,
     * read on the reader thread.
     */
    private volatile boolean floatsDrawn;
    /** The floating windows last reported to the listeners, lowest in the stack first. */
    private volatile List<FloatWindow> floatingWindows = List.of();
    /**
     * The plug-in's float Neovim's cursor is in, as of the last redraw, or -1
     * ({@code util/Grids.focusedFloat}): leaving the editor then moves Neovim out of it
     * ({@link #moveOutOfFloatAsync}), and Eclipse mode closes it ({@link #leaveFloatAsync}).
     */
    private volatile int focusedFloat = -1;
    /**
     * Where the cursor was last seen undrawn and Neovim asked about it ({@code util/Grids.unseenCursor}),
     * so that it is asked once while the cursor stays there (each redraw would ask again); null
     * once the cursor is on a drawn grid. Reader thread.
     */
    private Grids.UnseenCursor unseenAsked;
    /** Editor sizes not sent yet: only the newest counts (a window being dragged larger). */
    private final LatestValue<int[]> pendingEditorSize = new LatestValue<>();
    /** Wheel lines not sent yet, added up ({@link #scrollLinesAsync}); and the newest event's {@link Wheel}. */
    private final AtomicInteger pendingWheelLines = new AtomicInteger();
    private volatile Wheel wheel;
    /** Sideways wheel cells not sent yet, added up ({@link #scrollColumnsAsync}); and the buffer they are for. */
    private final AtomicInteger pendingWheelColumns = new AtomicInteger();
    private volatile DocumentBuffer wheelColumnsBuffer;
    /**
     * The waits for Neovim's {@code SafeState} notice, by their number, and the last number given
     * ({@link KeyInputNeovim#awaitSafeState}). Completed on the reader thread as the notice
     * arrives; the input thread waits for one, up to {@link Rpc#TIMEOUT_SEC}.
     */
    private final Map<Integer, CompletableFuture<Void>> safeStateWaits = new ConcurrentHashMap<>();
    private final AtomicInteger safeStateTokens = new AtomicInteger();
    /** The editor's newest scroll, not sent yet: a scroll-bar drag sends many, Neovim needs the last. */
    private final LatestValue<Scroll> pendingScroll = new LatestValue<>();
    /** The editor's newest view for search highlighting, not sent yet: only the last counts. */
    private final LatestValue<View> pendingSearchView = new LatestValue<>();
    /**
     * The last editor size, {@code {columns, rows}}, kept for a resize that Neovim asks for itself
     * ({@code :set number}) and while no editor is attached (D8). {@code null} until an editor sent one.
     */
    private volatile int[] editorSize;
    /** The grid last sent to Neovim: the same size is not sent twice. Input thread only. */
    private ViewportSize gridSent;
    /**
     * Set when {@link #resizeGrid} was skipped because the command-line window was open, or Neovim
     * waited for the rest of a command ({@code z}, {@code r}, {@code "}): the resize is tried again
     * after each piece of input-thread work until it goes through. Input thread.
     */
    private boolean gridPending;
    /**
     * Work held while Neovim waits for the rest of a command ({@link #submit}), in the order it was
     * queued, and run once the wait ends. Example: a marker changes while the user has typed
     * {@code ]} of {@code ]d}; asking Neovim for the current quickfix list then would hold the input
     * thread until {@link Rpc#TIMEOUT_SEC}, and the {@code d} queued behind it with it. Filled on
     * the input thread; emptied there, or dropped by {@link #close}.
     */
    private final Queue<Held> held = new ConcurrentLinkedQueue<>();
    /**
     * Whether document work ({@link #runAsync}: an editor's detach and attach, a push) is among
     * {@link #held}. Kept apart from "something is held", since a synchronizer drops Neovim's change
     * (but a macro's in the attached editor) while an unsent push is held ({@link #isHoldingDocumentWork}): a held scroll
     * must cost no edit. Written on the input thread; read by the synchronizers on the reader thread.
     */
    private volatile boolean documentWorkWaiting;
    /** Whether {@link #askForWake}'s question is on its way, so that one is asked at a time. Input thread. */
    private boolean wakeAsked;

    /**
     * Held work.
     *
     * @param what         its name for the log
     * @param failureLevel level at which its failure is logged, as for work run at once
     * @param document     whether it is document work ({@link #documentWorkWaiting})
     */
    private record Held(String what, Level failureLevel, InputThread.Task work, boolean document) {
    }

    /**
     * Answers promised to a caller ({@link #currentQuickfixAsync}) and not given yet. {@link #close}
     * fails them, before it asks Neovim to quit: their work may be held, queued and dropped with the
     * input thread, or being sent, and a caller waiting for one would otherwise wait for its own
     * timeout.
     */
    private final Set<CompletableFuture<?>> unanswered = ConcurrentHashMap.newKeySet();
    /** Loads a document's text into its buffer again; see {@link #setReloadHandler}. */
    private volatile Consumer<DocumentBuffer> reloadHandler;
    /** Pushes the attached editor's document before an insert ends; read only by {@link #handingOver}. */
    private volatile EditorPush leaveInsertPush;
    /** Sends the attached editor's view as an insert ends, or {@code null}; read only by {@link #handingOver}. */
    private volatile Runnable leaveInsertView;
    /** See {@link #setTypedTextSource}. */
    private volatile TypedText.Source typedTextSource;
    /** Answers a command Neovim waits for; see {@link #setCommandWaitHandler}. */
    private volatile CommandWaitHandler commandWaitHandler;
    /** Converts a document's line endings; see {@link #setFileFormatHandler}. */
    private volatile BiConsumer<DocumentBuffer, LineEndings.Format> fileFormatHandler;
    /** Saves a document when Neovim writes its buffer; see {@link #setWriteHandler}. */
    private volatile DocumentWrite.Handler writeHandler;
    /** Fills the quickfix lists of {@code :Eproblems} and {@code :Etasks}; see {@link #setQuickfixHandler}. */
    private volatile QuickfixPort.Handler quickfixHandler;
    /**
     * Starts a new Neovim after one that ended by itself, or for a {@code :restart}, {@code :detach}
     * or {@code :connect} past the {@code :} line; see {@link #setRestartHandler}.
     */
    private volatile Runnable restartHandler = () -> { };
    /** Neovim ended for a {@code :restart}; see {@link #endedForRestart}. */
    private volatile boolean endedForRestart;

    /** Mode, buffer change, cursor, selection and IDE action listeners. */
    private final SessionEvents events = new SessionEvents();
    /** Hands the focus events to the part with the focus ({@link #focus}). */
    private final FocusRouter focus = new FocusRouter();
    /** The page editors to close because Neovim closed their window ({@link #addPageClosedListener}). */
    private final ListenerList<Integer> pageClosedListeners = new ListenerList<>("page closed", Level.WARNING);

    /** Single thread that performs all blocking RPC, preserving key order. */
    private final InputThread inputThread = new InputThread();
    /** The newest mouse drag not sent yet (see {@link #mouseAsync}). */
    private final LatestValue<MouseInput> pendingDrag = new LatestValue<>();
    /** Runs submitted {@code :} commands, listings, searches and {@code :normal!}. */
    private final CommandRunner commands = new CommandRunner(new CommandRunnerNeovim());
    /**
     * Whether a search is being typed ({@code /} or {@code ?}), from ui2's command-line type
     * ({@link LuaScripts#UI2}): the editor then follows the match Neovim previews
     * ({@code 'incsearch'}, a {@code win_viewport}). RPC reader thread only.
     */
    private boolean searching;
    /** The type of the command line open now ({@code ":"}, {@code "/"} ...), {@code ""} for none; from ui2. */
    private volatile String cmdlineType = "";
    /**
     * The rows an editor keeps under its text ({@link #bottomRows()}): Neovim's defaults until the
     * scripts report theirs, which they do while the session starts ({@link LuaScripts#UI2},
     * {@link LuaScripts#STATUS_LINE}), before any editor is laid out. Written on the reader thread,
     * read on any.
     */
    private volatile BottomRows bottomRows = BottomRows.DEFAULT;
    /** How each window numbers its lines, as last sent; written on the reader thread, read on any. */
    private volatile LineNumbers.State lineNumbers = LineNumbers.State.NONE;
    /** Neovim's screen grids, from its UI events ({@code ext_multigrid}); RPC reader thread only. */
    private final Grids grids = new Grids();
    /**
     * The command-line window as last passed to its listeners ({@link #addCommandWindowListener}).
     * Written on the RPC reader thread; read by {@link #resizeGrid} on the input thread.
     */
    private volatile CommandWindowView commandWindow = CommandWindowView.CLOSED;
    /**
     * The grid the command-line window is drawn from, for its mouse events ({@link #commandWindowMouseAsync});
     * -1 while it is closed or not drawn yet. Written on the reader thread, with each drawn view.
     */
    private volatile int commandWindowGrid = -1;
    /**
     * The grid each drawn page window is drawn from, for its mouse events ({@link #pageMouseAsync}).
     * Written on the reader thread with each page snapshot, read on the input thread.
     */
    private final Map<Integer, Integer> pageGrids = new ConcurrentHashMap<>();
    /**
     * Neovim's {@code 'mouse'} as last reported ({@code LuaScripts.WINDOWS}), for {@link #gridMouse};
     * {@code null} before the first report. Written on the reader thread, read on the input thread.
     */
    private volatile String mouseOption;

    private NeovimSession(NeovimConnection connection, Handle homeBuffer, int homeWin, ClipboardPort clipboard) {
        this.connection = connection;
        this.api = connection.api();
        connection.onRanOn(this::ranOn);
        this.busy = new BusyWait(api);
        this.buffers = new DocumentBuffers(api, busy, homeBuffer, homeWin);
        // StateSync tells KeyInput about every mode change, and KeyInput uses StateSync. So StateSync is
        // built first and given this::modeChanged, which reaches keyInput only when a mode arrives.
        this.state = new StateSync(new StateSyncNeovim(), events, status, buffers::isAttached,
                this::modeChanged);
        this.keyInput = new KeyInput(neovimKeys, state, status);
        this.typedCaret = new TypedCaret(new TypedCaretNeovim(), state, keyInput::isNeovimDrivenInsert);
        this.clipboard = new ClipboardRegisters(clipboard, System.lineSeparator());
        focus.setCommandRule((c, target) -> CommandOrigin.belongsToFocus(c.origin(), target.pageWindow(),
                buffers.isPageWindow(c.origin())));
        buffers.setPageClosedHandler(win -> {
            grids.stopDrawingPage(win);
            pageGrids.remove(win);
            pageClosedListeners.fire(win);
        });
        listenForFocus();
    }

    /**
     * The focus router hears every focus event once, for the whole session; the part with the
     * focus gets them from it ({@link #focus}). Before the router, each text editor's controller
     * added and removed these ten listeners itself.
     */
    private void listenForFocus() {
        events.addModeListener(focus.mode);
        status.addRecordingListener(focus.recording);
        events.addIdeActionListener(focus.ideAction);
        events.addHostCommandListener(focus.hostCommand);
        events.addCmdlineTypeListener(focus.cmdlineType);
        events.addCommandWindowListener(focus.commandWindow);
        events.addFloatingWindowListener(focus.floatingWindows);
    }

    // ---- focus ----

    /**
     * Gives the focus events ({@link FocusTarget}: mode, status, {@code :} line, floats,
     * completion, host commands, ...) to {@code target}, the part that has the focus now. The text
     * editor's controller takes it when it attaches. Any thread.
     */
    public void focus(FocusTarget target) {
        focus.focus(target);
    }

    /** Whether {@code target} has the focus events now ({@link FocusRouter#has}). Any thread. */
    public boolean hasFocus(FocusTarget target) {
        return focus.has(target);
    }

    /** Whether a page editor's window has the focus events now ({@link FocusRouter#pageHasFocus}). Any thread. */
    public boolean pageHasFocus() {
        return focus.pageHasFocus();
    }

    /**
     * Hears a page's window that Neovim closed by itself (its buffer wiped, a plug-in closing
     * windows), or one that could not be entered, on the input thread: the page editor showing it
     * closes
     * ({@link DocumentBuffers#setPageClosedHandler}).
     */
    public void addPageClosedListener(Consumer<Integer> listener) {
        pageClosedListeners.add(listener);
    }

    public void removePageClosedListener(Consumer<Integer> listener) {
        pageClosedListeners.remove(listener);
    }

    /** Takes the focus from {@code target} if it still has it ({@link FocusRouter#release}). Any thread. */
    public void releaseFocus(FocusTarget target) {
        focus.release(target);
    }

    /**
     * Makes a page's Neovim window {@code win} the current one, with the focus, while the attached
     * document stays attached ({@link DocumentBuffers#focusPage}). Give the page's target the
     * focus events too ({@link #focus}). Queued on the input thread.
     */
    public void focusPageAsync(int win) {
        submit("focus page window " + win, Level.FINE, () -> {
            if (!buffers.focusPage(win)) {
                pageClosedListeners.fire(win); // gone, or no page's: its editor cannot show it
            }
        });
    }

    /** Gives the focus back to the attached editor's window ({@link DocumentBuffers#focusAttached}). Queued. */
    public void focusAttachedAsync() {
        submit("focus attached window", Level.FINE, buffers::focusAttached);
    }

    /**
     * Opens a page's window on buffer {@code bufnr} ({@link DocumentBuffers#openPage}) and returns its
     * id, or {@link EditorWindow#UNKNOWN} when the buffer is gone. Blocking: input thread only.
     */
    public int openPageWindow(int bufnr) throws Exception {
        return buffers.openPage(bufnr);
    }

    /**
     * Shows {@code text} as a page of the editing Neovim ({@link LuaScripts#PAGE_TEXT}): fills the
     * page's buffer ({@code neovim4eclipse://messages}), and when {@code win} is no open page window
     * opens one on it ({@link #openPageWindow}) and draws it ({@link #drawPageWindow}). Then calls
     * {@code shown} with the window, on the input thread; not at all when Neovim refused. Queued.
     * Example: {@code :messages} again: the same buffer refilled, the page's window kept.
     */
    public void showPageTextAsync(ViewText text, int win, IntConsumer shown) {
        submit("page " + text.title(), Level.WARNING, () -> {
            List<List<Object>> highlights = new ArrayList<>();
            for (ViewText.LineHighlight h : text.highlights()) {
                highlights.add(List.of(h.line(), h.group()));
            }
            String cursor = ViewText.MESSAGES.equals(text.title()) ? "end" : "top";
            Object answer = await(api.execLua(LuaScripts.PAGE_TEXT, List.of(text.title(), text.lines(), highlights, cursor)));
            if (!(answer instanceof Number buf)) {
                return;
            }
            int window = buffers.isPageWindow(win) ? win : buffers.openPage(buf.intValue());
            if (window != EditorWindow.UNKNOWN) {
                grids.drawPage(window);
                shown.accept(window);
            }
        });
    }

    /**
     * Shows {@code page}, a buffer Neovim made for a page ({@code :help}, {@code :checkhealth}), in
     * page window {@code win}, or in a new page window when {@code win} is none
     * ({@link DocumentBuffers#showPage}), draws it, and calls {@code shown} with the window on the
     * input thread; not at all when the buffer is gone. Queued. Example: {@code :help options}
     * with the help editor open: its window changes to {@code options.txt}.
     */
    public void showPageBufferAsync(PageBuffer page, int win, IntConsumer shown) {
        submit("page " + page.title(), Level.WARNING, () -> {
            int window = buffers.showPage(page, win);
            if (window != EditorWindow.UNKNOWN) {
                grids.drawPage(window);
                shown.accept(window);
            }
        });
    }

    /**
     * Opens another window like page window {@code win}, on the buffer it shows (a split of the
     * page: a second view, each with its own cursor, as {@code :split} gives in Neovim), draws it,
     * and calls {@code shown} with it on the input thread. Nothing when {@code win} is no page
     * window. Queued.
     */
    public void openSecondPageAsync(int win, IntConsumer shown) {
        submit("second page window", Level.WARNING, () -> {
            int window = buffers.openPageLike(win);
            if (window != EditorWindow.UNKNOWN) {
                grids.drawPage(window);
                shown.accept(window);
            }
        });
    }

    /** Closes page window {@code win} and draws it no more (its editor closed; {@link DocumentBuffers#closePage}). Queued. */
    public void closePageWindowAsync(int win) {
        stopDrawingPageWindow(win);
        submit("close page window " + win, Level.FINE, () -> buffers.closePage(win));
    }

    /** Puts a page window's own buffer back into it ({@link DocumentBuffers#restorePage}). Queued. */
    public void restorePageAsync(int win) {
        submit("restore page window " + win, Level.FINE, () -> buffers.restorePage(win));
    }

    /**
     * Whether Neovim's last move into another buffer was in a page's window ({@code gf} on a path in
     * the messages page): the editor followed into takes its own window, and the page's does not
     * travel. Read by the enter handlers, as {@link #wasEnteredByJump()}.
     */
    public boolean wasEnteredFromPage() {
        return buffers.enteredFromPage();
    }

    /** The focused page's window, or {@link EditorWindow#UNKNOWN} while the attached window has the focus. */
    public int focusedPage() {
        return buffers.focusedPage();
    }

    // ---- lifecycle ----

    /** Starts a session with no clipboard integration (tests, headless use). */
    public static NeovimSession start(String nvimPath, List<String> extraArgs) throws Exception {
        return start(nvimPath, extraArgs, ClipboardPort.NONE, "0.0.0");
    }

    /**
     * Launches Neovim, attaches as a UI, creates a scratch buffer and installs the Lua hooks.
     *
     * @param nvimPath  the {@code -Dneovim4eclipse.nvim} value: blank for the dedicated Neovim, or the
     *                  absolute path of a Neovim program (see {@link NvimExecutable}; a folder is refused)
     * @param extraArgs extra command-line arguments, e.g. {@code --clean} for tests
     * @param clipboard the system clipboard: receives text yanked in Neovim, and is read when Neovim
     *                  pastes from {@code "+} or {@code "*}
     * @param clientVersion this plug-in's version (OSGi {@code major.minor.micro.qualifier}), reported to Neovim
     * @throws Exception if the process cannot start or does not answer within {@value Rpc#TIMEOUT_SEC}s per call
     */
    public static NeovimSession start(String nvimPath, List<String> extraArgs, ClipboardPort clipboard,
            String clientVersion) throws Exception {
        NeovimConnection connection = NeovimConnection.open(nvimPath, extraArgs, clientVersion);
        try {
            return initialize(connection, clipboard);
        } catch (Exception e) {
            // For a failure before the session exists. After that, initialize has already closed
            // the whole session (abandon), this connection with it, and a second close does nothing.
            connection.close();
            throw e;
        }
    }

    /** Creates the home buffer, routes notifications here and installs the Lua hooks. */
    private static NeovimSession initialize(NeovimConnection connection, ClipboardPort clipboard) throws Exception {
        NeovimApi api = connection.api();
        // First: the one rule for comparing file paths, which later scripts use (LuaScripts.PATHS).
        await(api.execLua(LuaScripts.PATHS, List.of()));
        // Then what makes a buffer a document buffer, which uses PATHS, before any buffer is made
        // one (LuaScripts.DOCUMENT_BUFFER_MODULE; each editor's buffer: DOCUMENT_BUFFER).
        await(api.execLua(LuaScripts.DOCUMENT_BUFFER_MODULE, List.of()));
        // Before the home buffer goes into the current window: the config may have left the focus
        // in a floating window (lazy.nvim's installer), closed below (CLOSE_START_FLOAT).
        Object startFloat = await(api.execLua(LuaScripts.LEAVE_START_FLOAT, List.of()));

        // Until a document is shown, Neovim shows an unlisted scratch buffer (also what tests edit).
        Handle homeBuffer = await(api.createBuf(false, true));
        await(api.execLua(LuaScripts.SHOW_BUFFER, List.of(String.valueOf(homeBuffer.id()))));
        await(api.bufAttach(homeBuffer, true)); // line-change notifications
        await(api.execLua(LuaScripts.DELETE_STARTUP_BUFFER, List.of(String.valueOf(homeBuffer.id()))));
        // A window per editor, each in its own tabpage (docs/design/WINDOWS.md); the current window
        // stays the home window.
        Object homeWin = await(api.execLua(LuaScripts.WINDOWS, List.of(String.valueOf(homeBuffer.id()))));
        if (!(homeWin instanceof Number)) {
            throw new IllegalStateException("Unexpected answer installing the windows module: " + homeWin);
        }

        NeovimSession session = new NeovimSession(connection, homeBuffer, ((Number) homeWin).intValue(), clipboard);
        // From here on the session exists, with its input thread and the bridge's routing: a step
        // that fails (a script broken by the user's init.lua, a call that times out) closes it
        // whole, not just the connection (which start() closes), or each failed start would leave
        // one behind.
        try {
            NotificationBridge bridge = new NotificationBridge(session.new EventSink());
            connection.setIncoming(bridge);

            // Asked as a plain RPC call, channel 0 is the caller: this is Eclipse's channel number.
            int channel = await(api.getChannelId());
            await(api.execLua(LuaScripts.SETUP, List.of(String.valueOf(channel))));
            // Neovim draws its own command line, prompts, pager and messages (LuaScripts.UI2): always,
            // and before anything the plug-in echoes, so that ui2 shows it.
            Object ui2 = await(api.execLua(LuaScripts.UI2, List.of()));
            if (!Boolean.TRUE.equals(ui2)) {
                LOG.warning(() -> "Neovim's command line is not shown: " + ui2);
            }
            await(api.execLua(LuaScripts.IDE_KEYS, IdeKeys.toLuaArgs())); // gd, K, gr*: after init.lua
            // Before any document's buffer: each new buffer is checked against the project folders,
            // which Eclipse sends at the first attach (docs/design/BUFFER_NUMBERS.md, 2.3).
            await(api.execLua(LuaScripts.PROJECT_FILES, List.of(EditPath.KERNEL_FOLDERS)));
            await(api.execLua(LuaScripts.HOST_COMMANDS, List.of(HostCommand.rulesForNeovim())));
            await(api.execLua(LuaScripts.WINDOW_COMMANDS, List.of())); // after HOST_COMMANDS: its refuse hook
            // Ex mode's lines through the same gate as the : line's (after HOST_COMMANDS: its gate).
            Object exMode = await(api.execLua(LuaScripts.EX_MODE, List.of()));
            if (!Boolean.TRUE.equals(exMode)) { // the script's reason, as 1q: shows it
                LOG.warning(() -> "Ex mode is off: " + exMode);
            }
            await(api.execLua(LuaScripts.QUICKFIX, List.of())); // :Eproblems, :Etasks; :copen through WINDOWS
            // Once, here: the opt-out then costs nothing per key (docs/design/FOLDING.md, 3.6).
            session.foldsEnabled = Boolean.TRUE.equals(await(api.execLua(LuaScripts.FOLDS, List.of())));
            // Each editor's status line, drawn under its text (LuaScripts.STATUS_LINE).
            await(api.execLua(LuaScripts.STATUS_LINE, List.of()));
            // And its line numbers, if the user's config has them on (LuaScripts.LINE_NUMBERS).
            await(api.execLua(LuaScripts.LINE_NUMBERS, List.of()));
            session.state.setFoldsEnabled(session.foldsEnabled);
            LOG.info(() -> "folds " + (session.foldsEnabled ? "mirrored into Neovim" : "off (g:neovim4eclipse_folds)"));
            // The same for the problems (docs/design/DIAGNOSTICS.md, "Turning it off").
            session.problemsEnabled = Boolean.TRUE.equals(await(api.execLua(LuaScripts.PROBLEMS, List.of())));
            LOG.info(() -> "Eclipse's problems " + (session.problemsEnabled ? "sent to Neovim" : "off (g:neovim4eclipse_problems)"));
            // Neovim's window follows the editor: its size, scrolling and word wrap (docs/design/VIEWPORT.md).
            await(api.execLua(LuaScripts.VIEWPORT, List.of()));
            await(api.execLua(LuaScripts.TYPED_KEYS, KeyInput.KEYS_TOGETHER));
            await(api.execLua(LuaScripts.TYPED_CARET, List.of()));
            await(api.execLua(LuaScripts.DOT_REPEAT, List.of()));
            // Last: it uses the caret and the dot.
            await(api.execLua(LuaScripts.INSERT_END, List.of(LuaScripts.SET_LINES_MARKED)));
            // And for search highlighting (docs/design/SEARCH_HIGHLIGHTING.md, "Turning it off").
            session.searchEnabled = Boolean.TRUE.equals(await(api.execLua(LuaScripts.SEARCH, List.of())));
            LOG.info(() -> "search matches " + (session.searchEnabled ? "highlighted in the editor" : "off (g:neovim4eclipse_search_highlight)"));
            // And for the yank flash and window matches (the same doc, "The yank flash and window matches").
            // Its argument: the group prefixes of the jump plug-ins known without a setting.
            session.highlightsEnabled = Boolean.TRUE.equals(
                    await(api.execLua(LuaScripts.HIGHLIGHTS, List.of(JumpLabels.BUILT_IN_PREFIXES))));
            LOG.info(() -> "Neovim's highlights " + (session.highlightsEnabled ? "shown in the editor" : "off (g:neovim4eclipse_highlights)"));
            // Plug-ins' floating windows are drawn from here on (docs/ARCHITECTURE.md, "Neovim's
            // windows drawn from their grids"). Keys typed while Neovim starts go where a terminal
            // sends them: a float the editor draws keeps the keyboard, one it does not is closed, with
            // a message, now that ui2 shows messages (WINDOWS' close_start_floats: at UIEnter, or at once).
            session.floatsDrawn = true;
            int left = startFloat instanceof Number win ? win.intValue() : 0;
            await(api.execLua(LuaScripts.CLOSE_START_FLOAT, List.of(String.valueOf(left))));
            // Always: the Ctrl-X completions that could run a file's text are refused in Neovim itself.
            await(api.execLua(LuaScripts.CTRL_X_GUARD, List.of()));
            // And no file's modeline sets options (LuaScripts.NO_MODELINES).
            await(api.execLua(LuaScripts.NO_MODELINES, List.of()));
            // And a buffer named term://... starts no program (LuaScripts.NO_TERMINAL_URLS).
            await(api.execLua(LuaScripts.NO_TERMINAL_URLS, List.of()));
            // And a terminal Eclipse cannot show is named, not left unseen (LuaScripts.TERMINALS).
            await(api.execLua(LuaScripts.TERMINALS, List.of()));
            Object clipboardOption = await(api.execLua(LuaScripts.GET_CLIPBOARD_OPTION, List.of()));
            session.nvimManagesClipboard = managesSystemClipboard(
                    clipboardOption == null ? "" : String.valueOf(clipboardOption));
            LOG.info(() -> "Neovim 'clipboard' option = '" + clipboardOption + "'; "
                    + (session.nvimManagesClipboard ? "Neovim manages the OS clipboard, bridge disabled"
                            : "bridge copies yanks to the OS clipboard"));

            session.state.readMode();
        } catch (Exception | Error e) {
            session.abandon();
            throw e;
        }
        LOG.info("NeovimSession ready");
        return session;
    }

    public boolean isAlive() {
        return !closed && connection.isAlive();
    }

    /**
     * The Neovim program this session started, an absolute path: what <i>Get Neovim</i> compares
     * with the folder it replaces ({@code Activator.swapUnlessRunningFrom}).
     */
    public String program() {
        return connection.program();
    }

    /** Alias of {@link #close()}. */
    public void shutdown() {
        close();
    }

    @Override
    public void close() {
        shutDown(true);
    }

    /**
     * Closes a session whose start failed half-way ({@link #initialize}): as {@link #close}, but
     * without asking Neovim to quit first, which waits up to a second and a half for an answer a
     * Neovim that stopped answering (the usual failure: a call that timed out) will not give.
     */
    private void abandon() {
        shutDown(false);
    }

    /**
     * Ends the session once: {@link #close} with {@code askToQuit}, {@link #abandon} without.
     *
     * @param askToQuit whether Neovim is asked to quit ({@code :qa!}, waited for a moment) before
     *                  its process is ended
     */
    private void shutDown(boolean askToQuit) {
        if (closed) {
            return;
        }
        closed = true;
        keyInput.givePastesBack(); // before the wait for Neovim to quit (PendingPastes)

        // Before Neovim is asked to quit too, so every answer still open fails the same way: as
        // closed. Asked later, a question the input thread is sending just then fails first, with
        // the closed connection's error (seen on a one-core machine), or with the interrupt the
        // shutdown sends its work. Failing a future twice keeps the first failure.
        for (CompletableFuture<?> answer : List.copyOf(unanswered)) {
            answer.completeExceptionally(
                    new IllegalStateException(askToQuit ? "Neovim is closed" : "Neovim did not start"));
        }
        // A wait for a SafeState notice is no answer, but the same holds: a closed Neovim sends none.
        safeStateWaits.values()
                .forEach(wait -> wait.completeExceptionally(new IllegalStateException("Neovim is closed")));
        if (askToQuit) {
            connection.requestQuit();
        }
        inputThread.shutdown();
        held.clear();
        keyInput.givePastesBack(); // one queued since
        connection.close();
        LOG.info(askToQuit ? "NeovimSession closed" : "NeovimSession abandoned: its start failed");
    }

    // ---- state accessors and listeners ----

    /**
     * The errors the user's configuration ({@code init.lua}) reported while this Neovim started, or
     * "" if none: Neovim started anyway (see {@code NeovimConnection.waitForStartup}).
     */
    public String startupErrors() {
        return connection.startupErrors();
    }

    /**
     * Which of {@code names} (global variables, without {@code g:}) are set, and to what, as
     * {@code vim.g.<name>} to the value {@code vim.inspect} prints; in name order. For the problem
     * report: queued like any other request, so the UI thread never waits for Neovim.
     */
    public CompletableFuture<Map<String, String>> initSettingsAsync(List<String> names) {
        CompletableFuture<Map<String, String>> answer = new CompletableFuture<>();
        unanswered.add(answer);
        answer.whenComplete((set, error) -> unanswered.remove(answer));
        boolean queued = submit("the init.lua settings", Level.FINE, () -> {
            try {
                Map<String, String> set = new TreeMap<>();
                if (await(api.execLua(LuaScripts.INIT_SETTINGS, List.of(names))) instanceof List<?> pairs) {
                    for (Object pair : pairs) {
                        if (pair instanceof List<?> p && p.size() == 2) {
                            set.put(String.valueOf(p.get(0)), String.valueOf(p.get(1)));
                        }
                    }
                }
                answer.complete(set);
            } catch (Exception e) {
                answer.completeExceptionally(e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e);
                throw e;
            }
        });
        if (!queued) {
            answer.completeExceptionally(new IllegalStateException("Neovim is closed"));
        }
        return answer;
    }

    /**
     * Registers {@code :checkhealth neovim4eclipse} ({@link HealthCheck}) and the plug-in's help
     * page, {@code :help neovim4eclipse} ({@link PluginHelp}): writes the stub and the help file
     * into {@code runtimeFolder}, which goes on {@code 'runtimepath'}, and sends the check, both on the input thread, so the UI thread (where
     * the first editor's attach starts the session) waits for neither. Queued like any
     * {@code *Async} call: a {@code :checkhealth} queued after it finds the check. A failure is
     * logged at WARNING and costs only the check. Called once after {@link #start}. Any thread.
     *
     * @throws IllegalArgumentException at once, if a comma in the folder's name would split it on
     *                                  {@code 'runtimepath'} ({@link HealthCheck#fitsRuntimepath})
     */
    public void installHealthCheckAsync(Path runtimeFolder, HealthCheck.Info info) {
        if (!HealthCheck.fitsRuntimepath(runtimeFolder)) {
            throw new IllegalArgumentException("A comma in the folder's name would split it on 'runtimepath': " + runtimeFolder);
        }
        submit("register :checkhealth neovim4eclipse", Level.WARNING, () -> {
            HealthCheck.writeStub(runtimeFolder);
            PluginHelp.write(runtimeFolder);
            await(api.execLua(LuaScripts.HEALTH_CHECK, List.of(runtimeFolder.toString(), info.toLua())));
        });
    }

    /** The running Neovim's version ({@code 0.12.6}), or {@code ""} if unknown. */
    public String neovimVersion() {
        return connection.version();
    }

    public String getMode() {
        return state.mode();
    }

    /** Last cursor reported by Neovim (used to restore the caret after the document is rewritten). */
    public CursorPos getLastCursor() {
        return state.lastCursor();
    }

    /** Insert/replace: printable keys are text, typed by Eclipse or by Neovim ({@link #isNeovimDrivenInsert}). */
    public boolean isTypingMode() {
        return state.isTypingMode();
    }

    /**
     * Insert mode where Neovim, not Eclipse, must receive the typed keys: after a block-visual
     * insert, while recording a macro, or after {@link #driveInsertFromNeovim()}; and from a
     * {@code Ctrl-R} (or another key Neovim waits after) until Neovim has the key it waits for
     * ({@code KeyInput#handBackToEclipse}), or while an input method composes for Neovim as Eclipse would
     * have typed ({@link #setComposing}).
     */
    public boolean isNeovimDrivenInsert() {
        return keyInput.isNeovimDrivenInsert() && isTypingMode();
    }

    /**
     * Whether a command line is open now, as the last {@code eclipse_cmdline} said
     * ({@link LuaScripts#UI2}); in the order of those notifications, unlike the mode, which comes
     * on its own. Example: {@code :} typed, then a page clicked: {@code true} until the line ends.
     */
    public boolean commandLineOpen() {
        return !cmdlineType.isEmpty();
    }

    /**
     * Whether insert-mode {@code Ctrl-N}, {@code Ctrl-P} and the {@code Ctrl-X} modes are Neovim's
     * own completion, and not Eclipse's Word Completion: always. Neovim draws its popup menu
     * itself, as a float the editor copies ({@code util/Grids}); the switch that once turned the
     * plug-in's own list off was removed in 0.3.0.
     */
    public boolean completesInNeovim() {
        return true;
    }

    /**
     * Whether Neovim is completing in an insert it will hand back to Eclipse, or is about to
     * ({@code KeyInput#isCompleting}): the completion's keys are routed as such, and a click ends
     * it.
     */
    public boolean isCompleting() {
        return keyInput.isCompleting();
    }

    /**
     * Whether every {@code Ctrl} letter is Neovim's now, whatever the Ctrl Keys preference page
     * says ({@code util/KeyContextRule}): Neovim completes in any insert it drives, or is about to
     * ({@code KeyInput#takesEveryCtrlLetter}).
     */
    public boolean takesEveryCtrlLetter() {
        return keyInput.takesEveryCtrlLetter();
    }

    /**
     * Whether Esc, or a sync point before its key, is queued or being handled now: the typed text
     * re-typed into Neovim, the document pushed, Neovim's cursor and the editor's top line sent
     * ({@link #setLeaveInsertPush}, {@code KeyInput#syncInsertThenInput}). What Neovim reports
     * meanwhile is of text it does not have yet or of a window about to be scrolled to the editor's
     * view, so the editor ignores its cursors and top lines. From the moment the key is routed and
     * Eclipse stops typing ({@code KeyInput#handOver}).
     */
    public boolean isLeavingInsertMode() {
        return keyInput.isLeavingInsertMode();
    }

    /**
     * Eclipse types no more in the insert that goes on: keys go to Neovim from now on, behind what Neovim is at.
     * For {@link TypedText.Source#take}, in the same step as the text is read, so that no letter comes after
     * it. (An Esc and a {@code Ctrl} key do the same in {@code KeyInput#handOver}.) UI thread.
     */
    public void stopEclipseTyping() {
        state.pauseEclipseTyping();
    }

    /** Whether Eclipse may type in the current insert mode. See {@link StateSync#isEclipseTypingReady()}. */
    public boolean isEclipseTypingReady() {
        return state.isEclipseTypingReady();
    }

    /**
     * Makes the current insert driven by Neovim for now: every key goes to Neovim until Neovim has
     * them all, then Eclipse types again ({@code KeyInput#handBackToEclipse}). Used when a key
     * arrives before Eclipse may type ({@link #isEclipseTypingReady()}): once a key of an insert
     * went to Neovim, Eclipse must not type the following ones itself while it is on its way, or
     * Neovim's update for the earlier key could overwrite them. Any thread.
     */
    public void driveInsertFromNeovim() {
        keyInput.driveFromNeovim();
    }

    /**
     * The attached editor's push for Esc and the sync points: it brings the document's text to Neovim
     * once the typed text is re-typed there. A key pushes the buffer it was pressed in, also when another
     * editor's push is set before Neovim gets to it ({@link #handingOver}).
     *
     * @param buffer the buffer of the editor's document, the only one its typed text goes to; {@code null} for any
     */
    public void setLeaveInsertPush(DocumentBuffer buffer, Runnable push) {
        this.leaveInsertPush = new EditorPush(buffer, push);
    }

    /** The push of the editor whose document is in {@code buffer} ({@link #setLeaveInsertPush}). */
    private record EditorPush(DocumentBuffer buffer, Runnable push) {
    }

    /**
     * Runs at Esc on the input thread once Neovim's cursor is final, before Neovim's state is read:
     * the editor sends its view ({@link #leaveInsertTopLine}). A key keeps the view that is set when it is
     * pressed ({@link #handingOver}). {@code null} for none.
     */
    public void setLeaveInsertView(Runnable view) {
        this.leaveInsertView = view;
    }

    /**
     * Where Neovim gets the text Eclipse typed as an insert ends without the user's Esc ({@link TypedText}): the
     * attached editor. {@code null} for none; the end is then only told.
     */
    public void setTypedTextSource(TypedText.Source source) {
        this.typedTextSource = source;
    }

    /**
     * Whether an input method composes text for Neovim in the attached editor: Eclipse does not begin to type in
     * an insert meanwhile ({@code KeyInput#setComposing}). {@code null} for no editor.
     */
    public void setComposing(BooleanSupplier composing) {
        keyInput.setComposing(composing);
    }

    /**
     * Whether the attached editor still finishes an insert that ended: Eclipse does not type in the next one
     * meanwhile ({@code StateSync#setInsertEnding}). {@code null} for no editor.
     */
    public void setInsertEnding(BooleanSupplier ending) {
        state.setInsertEnding(ending);
    }

    /** The editor has finished one: {@code finished} records it for {@link #setInsertEnding}. UI thread. */
    public void insertFinished(Runnable finished) {
        state.insertFinished(finished);
    }

    /** Register being recorded into, or "" when not recording. */
    public String getRecordingRegister() {
        return status.recordingRegister();
    }

    public boolean isRecording() {
        return !status.recordingRegister().isEmpty();
    }

    /** Whether Neovim is waiting for the argument character of a command ({@code f}, {@code @}, ...). */
    public boolean isWaitingForArgument() {
        return state.isWaitingForArgument();
    }

    /**
     * Notified (on the RPC reader thread) of what a page editor shows: {@code :messages} with
     * its errors marked ({@code util/ViewText}), and the buffer of a {@code :help} page or a
     * {@code :checkhealth} report ({@code util/PageBuffer}).
     */
    public void addViewContentListener(Consumer<ViewContent> listener) {
        status.addViewContentListener(listener);
    }

    public void removeViewContentListener(Consumer<ViewContent> listener) {
        status.removeViewContentListener(listener);
    }

    /**
     * Window {@code window}'s status line as last evaluated ({@code util/StatusLines}), or
     * {@code null} before the first: an editor shows it as it attaches, until the next one comes.
     * Any thread.
     */
    public GridSnapshot statusLine(int window) {
        return status.statusLine(window);
    }

    /**
     * Notified (on a session thread) with a window's status line each time it changes, for every
     * window: each editor draws its own window's ({@code editor/StatusLineRow}).
     */
    public void addStatusLineListener(Consumer<GridSnapshot> listener) {
        status.addStatusLineListener(listener);
    }

    public void removeStatusLineListener(Consumer<GridSnapshot> listener) {
        status.removeStatusLineListener(listener);
    }

    /**
     * Asks Neovim for every window's status line again ({@code eclipse_status_lines}): an editor
     * that attaches, or whose size changed, shows its line without waiting for a key.
     */
    /**
     * Window {@code window}'s editor is {@code columns} wide: its status line is fitted to that
     * width, not to the window's (every tabpage shares one screen, the focused editor's size), and
     * every line is sent again when it changed ({@code LuaScripts.STATUS_LINE}'s {@code set_width}).
     */
    public void setStatusLineWidthAsync(int window, int columns) {
        submit("status line width", Level.FINE, () -> await(api.execLua(
                "local m = package.loaded['neovim4eclipse.statusline'] if m then m.set_width(...) end",
                List.of(window, columns))));
    }

    public void refreshStatusLinesAsync() {
        submit("status lines", Level.FINE,
                () -> await(api.execLua("local m = package.loaded['neovim4eclipse.statusline'] if m then m.send_all() end",
                        List.of())));
    }

    /**
     * Chooses which optional parts the status bar shows, so that Neovim is only asked for those
     * (the mode is always known). Takes effect with the next key; call {@link #refreshStatusAsync()}
     * to apply it immediately.
     */
    public void setStatusItems(Set<StatusItem> items) {
        status.setItems(items);
    }

    /** Re-reads mode, cursor and status bar parts from Neovim (e.g. after the preference changed). */
    public void refreshStatusAsync() {
        submit("refresh status", Level.FINE, this::syncModeAndCursorFromNeovim);
    }

    /** Notified with the register name when recording starts, and with "" when it stops. */
    public void addRecordingListener(Consumer<String> listener) {
        status.addRecordingListener(listener);
    }

    public void removeRecordingListener(Consumer<String> listener) {
        status.removeRecordingListener(listener);
    }

    public void addModeListener(Consumer<String> listener) {
        events.addModeListener(listener);
    }

    public void removeModeListener(Consumer<String> listener) {
        events.removeModeListener(listener);
    }

    public void addBufferChangeListener(Consumer<BufferChange> listener) {
        events.addBufferChangeListener(listener);
    }

    public void removeBufferChangeListener(Consumer<BufferChange> listener) {
        events.removeBufferChangeListener(listener);
    }

    /**
     * Notified (on the input thread) after each key, command or other piece of queued work, once
     * Neovim has handled it, or it was held ({@link #submit}), and after held work is released. Every
     * buffer change the work caused has been delivered by then: Neovim sends its change notifications
     * before the answer to the work's last request, which the work waits for (the state snapshot
     * after a key). The editor's synchronizer uses it to make one undo step of all the changes of one
     * command ({@code J} changes one line and deletes the next).
     */
    @Override
    public void addInputHandledListener(Runnable listener) {
        events.addInputHandledListener(listener);
    }

    @Override
    public void removeInputHandledListener(Runnable listener) {
        events.removeInputHandledListener(listener);
    }

    public void addCursorListener(Consumer<CursorPos> listener) {
        events.addCursorListener(listener);
    }

    public void removeCursorListener(Consumer<CursorPos> listener) {
        events.removeCursorListener(listener);
    }

    public void addSelectionListener(Consumer<VisualSelection> listener) {
        events.addSelectionListener(listener);
    }

    public void removeSelectionListener(Consumer<VisualSelection> listener) {
        events.removeSelectionListener(listener);
    }

    /**
     * Told the line of Neovim's cursor, 1-based, each time Neovim's visual selection was made
     * Eclipse's ({@link #followSelection}). Example: {@code 5GV}, then Eclipse's Move Lines Down: 6.
     * Not a {@link #addSelectionListener} report: the editor shows that selection already, as it is its
     * own, and only the line is news (the distances of {@code 'relativenumber'} count from it, and
     * the widget cannot tell it: {@code editor/LineNumberColumn}).
     */
    public void addFollowedSelectionListener(Consumer<Integer> listener) {
        events.addFollowedSelectionListener(listener);
    }

    public void removeFollowedSelectionListener(Consumer<Integer> listener) {
        events.removeFollowedSelectionListener(listener);
    }

    /**
     * Notified (on an RPC thread) when Neovim hands a command to Eclipse: {@code :q} typed, from a
     * mapping or a macro, run as {@code :Eclipse quit} (see {@link HostCommand}).
     */
    public void addHostCommandListener(Consumer<HostCommand> listener) {
        events.addHostCommandListener(listener);
    }

    public void removeHostCommandListener(Consumer<HostCommand> listener) {
        events.removeHostCommandListener(listener);
    }

    /** Notified (on an RPC thread) when a key mapped in Neovim asks the IDE to act; see {@link IdeAction}. */
    public void addIdeActionListener(Consumer<IdeAction> listener) {
        events.addIdeActionListener(listener);
    }

    public void removeIdeActionListener(Consumer<IdeAction> listener) {
        events.removeIdeActionListener(listener);
    }


    /**
     * Hears the command-line window open, change and close ({@link CommandWindowView}), on the RPC
     * reader thread: the listener hops to the UI thread itself. The window's grid comes after it
     * opened, once Neovim has drawn it, and again after each change.
     */
    public void addCommandWindowListener(Consumer<CommandWindowView> listener) {
        events.addCommandWindowListener(listener);
    }

    public void removeCommandWindowListener(Consumer<CommandWindowView> listener) {
        events.removeCommandWindowListener(listener);
    }

    /**
     * Hears which of Neovim's floating windows to draw, lowest in the stack first, each time they
     * change (one opened, was redrawn, moved or closed), on the RPC reader thread: the listener
     * hops to the UI thread itself. An empty list says the last one closed. The one with Neovim's
     * cursor in it carries the cursor ({@code FloatWindow.focused}); no plug-in's float is
     * reported before {@link #floatingWindowsDrawn()}; Neovim's own floats, ui2's and the popup
     * menu, are reported from the start.
     * Example: a plug-in's panel of key hints after {@code <Space>}, gone again with the next key.
     */
    public void addFloatingWindowListener(Consumer<List<FloatWindow>> listener) {
        events.addFloatingWindowListener(listener);
    }

    public void removeFloatingWindowListener(Consumer<List<FloatWindow>> listener) {
        events.removeFloatingWindowListener(listener);
    }

    /** The floating windows to draw as last reported; for an editor that starts listening now. */
    public List<FloatWindow> floatingWindows() {
        return floatingWindows;
    }

    /**
     * Whether plug-ins' floating windows are drawn: once the start is done, always, as a terminal
     * shows them. A float's place is a row and column of Neovim's screen
     * ({@code util/FloatPlacement}), which is the editor's size (docs/design/VIEWPORT.md), so a
     * panel "at the bottom" lands at the editor's bottom.
     */
    public boolean floatingWindowsDrawn() {
        return floatsDrawn;
    }

    /** The command-line window as last reported; for an editor that starts listening now. */
    public CommandWindowView commandWindow() {
        return commandWindow;
    }

    /** Whether Neovim's command-line window is open. */
    public boolean isCommandWindowOpen() {
        return commandWindow.open();
    }

    /**
     * Shows a message of the plug-in's own as Neovim shows its own ({@link LuaScripts#ECHO}): in
     * ui2's line, kept in {@code :messages}, an error in {@code ErrorMsg}. Example: {@code :e} with
     * changes gives {@code E37: No write since last change (add ! to override)}.
     */
    public void echoAsync(String message, boolean error) {
        submit("a message", Level.FINE, () -> await(api.execLua(LuaScripts.ECHO, List.of(message, error))));
    }

    /**
     * Sets Neovim's {@code 'background'} from Eclipse's theme ({@link LuaScripts#SET_BACKGROUND}):
     * {@code dark} for a dark editor background. Example: the editor attaches in the dark theme;
     * the user then switches Eclipse to the light one.
     */
    public void setBackgroundAsync(boolean dark) {
        String background = dark ? "dark" : "light";
        submit("'background' " + background, Level.FINE,
                () -> await(api.execLua(LuaScripts.SET_BACKGROUND, List.of(background))));
    }

    /**
     * Draws page window {@code win} ({@link #openPageWindow}) from now on: its grid goes to the
     * page grid listeners ({@link #addPageGridListener}) whenever it changes, which is while the
     * page has the focus (a page in a tabpage that is not current gets no redraws, and keeps its
     * last cells). Any thread.
     */
    public void drawPageWindow(int win) {
        grids.drawPage(win);
    }

    /** Draws page window {@code win} no more (its editor closed). Any thread. */
    public void stopDrawingPageWindow(int win) {
        grids.stopDrawingPage(win);
        pageGrids.remove(win);
    }

    /**
     * Hears each drawn page window's grid when it changes ({@link #drawPageWindow}), on the RPC
     * reader thread: the listener takes its own window's ({@link GridSnapshot#window()}) and hops
     * to the UI thread itself.
     */
    public void addPageGridListener(Consumer<GridSnapshot> listener) {
        events.addPageGridListener(listener);
    }

    public void removePageGridListener(Consumer<GridSnapshot> listener) {
        events.removePageGridListener(listener);
    }

    /**
     * Hears each drawn page window's status line row when it changes (the screen's row below the
     * page's window, as Neovim draws it, with its colors), on the RPC reader thread; the listener
     * takes its own window's ({@link GridSnapshot#window()}) and hops to the UI thread itself.
     */
    public void addPageStatusListener(Consumer<GridSnapshot> listener) {
        events.addPageStatusListener(listener);
    }

    public void removePageStatusListener(Consumer<GridSnapshot> listener) {
        events.removePageStatusListener(listener);
    }

    /**
     * The rows an editor keeps under its text for Neovim's status line and command line
     * ({@link BottomRows}): from {@code 'laststatus'} ({@link LuaScripts#STATUS_LINE}) and the
     * user's {@code 'cmdheight'} ({@link LuaScripts#UI2}), reported while the session starts and
     * on each change, so an editor laid out at its attach already has Neovim's own. Any thread.
     */
    public BottomRows bottomRows() {
        return bottomRows;
    }

    /**
     * The command line's rows an editor keeps under its status line: the user's {@code 'cmdheight'},
     * as Neovim's screen has them (1 by default), or 0 when the user's {@code 'cmdheight'} is 0 ({@link LuaScripts#UI2}):
     * the editor then shows one more text row, and ui2's line is drawn over the status line while
     * it is open ({@code util/Grids}). Any thread.
     */
    public int commandLineRows() {
        return bottomRows.command();
    }

    /**
     * Hears {@link #bottomRows()} change ({@code :set ls=0}, {@code :set ch=0}), on the RPC reader
     * thread; the listener hops to the UI thread itself.
     */
    public void addBottomRowsListener(Consumer<BottomRows> listener) {
        events.addBottomRowsListener(listener);
    }

    public void removeBottomRowsListener(Consumer<BottomRows> listener) {
        events.removeBottomRowsListener(listener);
    }

    /**
     * How each of Neovim's windows numbers its lines ({@code 'number'}, {@code 'relativenumber'}) and
     * the colors for it, as Neovim last sent them ({@link LuaScripts#LINE_NUMBERS}). Any thread.
     */
    public LineNumbers.State lineNumbers() {
        return lineNumbers;
    }

    /**
     * Hears that {@link #lineNumbers()} changed, or that an editor asked for it again
     * ({@link #announceLineNumbersAsync}); on a session thread, with {@code null}.
     */
    public void addLineNumbersListener(Consumer<Void> listener) {
        events.addLineNumbersListener(listener);
    }

    public void removeLineNumbersListener(Consumer<Void> listener) {
        events.removeLineNumbersListener(listener);
    }

    /**
     * Tells the line number listeners once more, after the work queued before this. For an editor that
     * attaches: Neovim sends a new window's options as it opens, which can arrive before the answer
     * that says which id the window has ({@link EditorWindow#winid}), and then no editor was theirs.
     * Example: queued behind the document's push, it runs when the window is open and its id known.
     */
    public void announceLineNumbersAsync() {
        runAsync("line numbers", events::lineNumbers);
    }

    /**
     * A mouse event on page window {@code win}'s grid, at its {@code row} and {@code col}
     * ({@code nvim_input_mouse} with that grid, as {@link #commandWindowMouseAsync}). Nothing until
     * the page's grid has been drawn once. Queued.
     */
    public void pageMouseAsync(int win, String button, String action, String modifier, int row, int col) {
        submitPastHeld("page mouse " + button + " " + action, Level.FINE, () -> {
            Integer grid = pageGrids.get(win);
            if (grid != null) {
                gridMouse(grid, button, action, modifier, row, col);
            }
        });
    }

    /**
     * A mouse event on a plug-in's floating window, at its {@code row} and {@code col}
     * ({@code nvim_input_mouse} with its grid, {@code FloatWindow.mouseGrid}), in order with the
     * keys. What it does is Neovim's and the plug-in's: Telescope's results select the row, a
     * double click opens it. Nothing in a mode {@code 'mouse'} leaves out ({@link #gridMouse}).
     * A window closed meanwhile costs nothing: Neovim finds no window for
     * its grid and drops the event, and never gives a new window the old number. Queued.
     */
    public void floatMouseAsync(int grid, String button, String action, String modifier, int row, int col) {
        submitPastHeld("floating window mouse " + button + " " + action, Level.FINE,
                () -> gridMouse(grid, button, action, modifier, row, col));
    }

    /**
     * Sends a mouse event on a grid, if {@code 'mouse'} enables Neovim's mode now
     * ({@code util/MouseOption}), the one way all three kinds of grid reach Neovim. The mode is
     * asked with {@code nvim_get_mode}, which Neovim answers even while it waits for a key. Input
     * thread. Example: {@code 'mouse'} {@code "nv"} and a prompt in Insert mode: nothing is sent.
     * Nothing either while Neovim waits for the rest of a command, as for a click in the text
     * ({@link KeyInput#mouse}): the click would be taken as that command's next key.
     */
    private void gridMouse(int grid, String button, String action, String modifier, int row, int col)
            throws Exception {
        // The mode first: its answer comes after any 'mouse' report Neovim sent before it, so a
        // mapping on the press that changed 'mouse' counts for its release.
        Mode mode = awaitWhileBusy(api.getMode());
        if (!mode.blocking() && MouseOption.allows(mouseOption, mode.mode())) {
            keyInput.noteInput(); // the user's click, as one in the text (tookInput)
            await(api.inputMouse(button, action, modifier, grid, row, col));
        }
    }

    /**
     * A mouse event on cell ({@code row}, {@code col}) of the command-line window, as drawn in its
     * panel: {@code nvim_input_mouse} on the window's grid, in order with the keys, so Neovim counts
     * double clicks and drags itself, and its {@code 'mouse'} and mappings apply. Nothing while the
     * window is not drawn. Any thread. Example: a click on the third history line is
     * {@code ("left", "press", "", 2, 0)}, then the release.
     *
     * @param button   {@code "left"}, {@code "middle"} or {@code "wheel"}
     * @param action   {@code "press"}, {@code "drag"} or {@code "release"}; {@code "up"},
     *                 {@code "down"}, {@code "left"} or {@code "right"} for the wheel
     * @param modifier Neovim's modifier letters ({@code "S"}, {@code "C"}, {@code "A"}), or {@code ""}
     */
    public void commandWindowMouseAsync(String button, String action, String modifier, int row, int col) {
        submitPastHeld("command-line window mouse " + button + " " + action, Level.FINE, () -> {
            int grid = commandWindowGrid;
            if (grid != -1) {
                gridMouse(grid, button, action, modifier, row, col);
            }
        });
    }

    /**
     * The grid the command-line window is drawn from, -1 while it is closed or not drawn yet; for
     * the integration test that sends a click to the grid of a window that has just closed (a click
     * right after an Enter that closed it reaches Neovim after the Enter).
     */
    int commandWindowGrid() {
        return commandWindowGrid;
    }

    /**
     * Closes the command-line window without running its line ({@link LuaScripts#CLOSE_COMMAND_WINDOW_KEYS});
     * nothing when it is not open. Example: the user clicks into another view while {@code q:} is
     * shown, maybe in Insert mode, maybe after a {@code d} still waiting for its motion.
     */
    public void closeCommandWindowAsync() {
        // Past held work: its keys end a wait (r typed in the window), which that work waits for.
        submitPastHeld("close the command-line window", Level.FINE, () -> await(api.input(LuaScripts.CLOSE_COMMAND_WINDOW_KEYS)));
    }

    // ---- per-document buffers (see DocumentBuffers) ----

    /**
     * Makes {@code buffer} the attached buffer and Neovim's current one, creating it on first use.
     * Blocking: input thread only.
     */
    public void showBuffer(DocumentBuffer buffer) throws Exception {
        showWindow(buffer, null, "");
    }

    /**
     * Makes {@code buffer} the attached buffer, shown in the editor's own Neovim window, which
     * becomes the current one: opened in a new tabpage on first use, and again after Restart Neovim
     * or after it was closed in Neovim (docs/design/WINDOWS.md). Blocking: input thread only.
     *
     * @param window the editor's window token; {@code null} shows the buffer in the home window,
     *               as {@link #showBuffer} does
     * @param folder the window's folder ({@code :lcd}), set once when it is opened: normally the
     *               editor's project (for an untitled document, the selected project's);
     *               {@code null} or "" (an untitled document with no project selected) takes the
     *               folder of the editor attached before, as a Vim window inherits it, or the home
     *               folder if none was. Ignored when {@code 'autochdir'} is set.
     */
    public void showWindow(DocumentBuffer buffer, EditorWindow window, String folder) throws Exception {
        showWindow(buffer, window, folder, false);
    }

    /**
     * {@link #showWindow(DocumentBuffer, EditorWindow, String)}, told what becomes of Ex mode.
     *
     * @param keepExMode whether Ex mode stays open when its lines run in this window: {@code true} when
     *               Neovim itself went to this file ({@code :b other.txt} typed there) and the editor
     *               draws Ex mode's window ({@link #commandWindow}) and gives it the keyboard; else Ex mode
     *               ends, or its next line would be typed into the file
     */
    public void showWindow(DocumentBuffer buffer, EditorWindow window, String folder, boolean keepExMode) throws Exception {
        int before = buffers.attachedBufnr();
        try {
            buffers.show(buffer, window, folder, keepExMode);
        } finally {
            if (buffers.attachedBufnr() != before) {
                keyInput.onAttachedBufferChanged(); // a macro still playing is in the other buffer
            }
        }
    }

    /**
     * Closes an editor's window and its tabpage (the editor closed). The buffer stays for the
     * document's other editors; {@link #closeBufferAsync} wipes it after the last.
     */
    public void closeWindowAsync(EditorWindow window) {
        submit("close window", Level.FINE, () -> buffers.closeWindow(window));
    }

    /**
     * A window travelling on {@code Ctrl-O} across files (docs/design/WINDOWS.md, E2): {@code mover},
     * the attached editor's window, has jumped into the buffer {@code other}'s editor shows. The two
     * editors swap windows; {@code other}'s old window gets {@code leftBehind} with the attached
     * editor's last cursor in it. The caller then shows {@code other}'s editor as usual. Blocking:
     * input thread only.
     */
    public void travelWindow(EditorWindow mover, EditorWindow other, DocumentBuffer leftBehind) throws Exception {
        // The last cursor reported in the attached buffer: the cursor reports of the jump, in the
        // other buffer, were not taken (DocumentBuffers.isAttached).
        CursorPos cursor = state.lastCursor();
        buffers.travel(mover, other, leftBehind, cursor.line1Based(), cursor.col0Based());
    }

    /**
     * {@link #travelWindow}, queued on the input thread, so that the attach that follows (its push
     * shows {@code other}'s editor) runs after it. UI thread.
     */
    public void travelWindowAsync(EditorWindow mover, EditorWindow other, DocumentBuffer leftBehind) {
        submit("window travel", Level.WARNING, () -> travelWindow(mover, other, leftBehind));
    }

    /** The id of the window showing the attached buffer (an editor's own, or the home window). */
    public int getAttachedWinid() {
        return buffers.attachedWin();
    }

    /**
     * Unloads a document's buffer and takes it off the buffer list (its last editor closed), as
     * Vim's {@code :bd} does: its text and undo history go, the buffer, its number and its marks
     * stay, so the file opened again gets them back ({@link DocumentBuffer#reopened};
     * {@link LuaScripts#CLOSE_DOCUMENT_BUFFER}, docs/design/BUFFER_NUMBERS.md).
     */
    public void closeBufferAsync(DocumentBuffer buffer) {
        submit("close buffer", Level.FINE, () -> buffers.close(buffer));
    }

    /**
     * The document's file has a new name (a rename or move of the open file, File › Save As): the
     * buffer is renamed after it, and keeps its number, undo history and marks
     * ({@link DocumentBuffers#rename}). The name is recorded at once, before Neovim hears of it, so
     * that a buffer made later, in this Neovim or in one started by Restart Neovim, gets the new
     * name too. Example: {@code a.txt} renamed to {@code b.txt}; {@code u} in {@code b.txt} undoes
     * the edit made in {@code a.txt}, and after Restart Neovim the buffer is {@code b.txt}. UI
     * thread (any thread works).
     */
    public void renameBufferAsync(DocumentBuffer buffer, String name) {
        buffer.rename(name);
        submit("rename buffer", Level.WARNING, () -> buffers.rename(buffer));
    }

    /**
     * Handles Neovim switching by itself to the buffer of another open document; the handler should
     * show that document, or call {@link #returnToAttachedBufferAsync()}. Without a handler, and for
     * any buffer that is not a document's, Neovim is switched back to the attached buffer, unless it
     * is by then in a plug-in's float the editor draws ({@link DocumentBuffers#returnFromEnter}).
     */
    public void setBufferEnterHandler(Consumer<Integer> handler) {
        buffers.setEnterHandler(handler);
    }

    /**
     * Handles Neovim deleting a document's buffer, or quitting its window, by itself
     * ({@code <Cmd>bd}, {@code vim.cmd.quit()}; the safety nets of {@link LuaScripts#HOST_COMMANDS}).
     * The handler gets the document whose buffer it was, as Neovim's notice is read
     * ({@link DocumentBuffers#onClosed}), and the editor's window a quit closed ({@code null}: none, or
     * not known), and should close the editor showing that document, of several the one whose window that was:
     * found by the document, not by its buffer number, which a show may have changed since (a
     * buffer wiped in Neovim is made anew). Not called for a buffer that is no document's. Called on
     * an RPC thread; not while the session is closing (Eclipse's own {@code :qa!} ends Neovim, which
     * sends the quit's notice too).
     */
    public void setBufferClosedHandler(BiConsumer<DocumentBuffer, EditorWindow> handler) {
        buffers.setClosedHandler(handler);
    }

    /**
     * Handles Neovim entering a file that has no editor yet, in a project or not ({@code gf},
     * {@code 'A}, a quickfix entry; read by {@link LuaScripts#PROJECT_FILES}): the handler gets the buffer number
     * and the file, opens the file's editor and follows into it, or calls
     * {@link #returnToAttachedBufferAsync()}. Called on an RPC thread. Without a handler, Neovim is
     * switched back.
     */
    public void setProjectFileHandler(BiConsumer<Integer, String> handler) {
        buffers.setProjectFileHandler(handler);
    }

    /**
     * Handles Neovim loading a document's buffer empty by itself (a plug-in's {@code :bunload}, then
     * a read later: {@link LuaScripts#DOCUMENT_BUFFER_MODULE}; an {@code :edit!} keeps the text instead). The
     * handler should read the document's text and pass it to {@link #reloadDocumentAsync}. Called on
     * an RPC thread.
     */
    public void setReloadHandler(Consumer<DocumentBuffer> handler) {
        this.reloadHandler = handler;
    }

    /**
     * Loads {@code lines}, the document's text, into its buffer again after Neovim loaded it empty
     * ({@link #setReloadHandler}), without an undo step, and has Neovim send the buffer's changes
     * again: unloading a buffer ended {@code nvim_buf_attach} for it. Then {@code 'modified'} follows
     * Eclipse's dirty flag. Nothing for a buffer that is gone. Any thread.
     */
    public void reloadDocumentAsync(DocumentBuffer buffer, List<String> lines) {
        List<String> target = lines.isEmpty() ? List.of("") : List.copyOf(lines);
        submit("reload " + buffer.name(), Level.FINE, () -> {
            Handle handle = buffers.handleOf(buffer);
            if (handle == null) {
                return;
            }
            // Before the attach: no line event for it. The lines as one list, however long.
            await(api.execLua(LuaScripts.RELOAD_DOCUMENT_BUFFER,
                    List.of(String.valueOf(buffer.bufnr), target, buffer.shownOnly)));
            await(api.bufAttach(handle, false));
            applyModified(buffer);
            reloaded(buffer);
        });
    }

    /**
     * A reload replaced the lines of {@code buffer} (a plug-in's {@code :edit!}, or its
     * {@code :bunload} and a read later): if it is the editor's, its folds go again, as after a push
     * ({@link FoldsPort#addLinesPushedListener}). Why: {@code :edit!} deletes every manual fold in
     * the window and moves the fold marks past the buffer's end, while Eclipse keeps its folds (a
     * method collapsed there showed open in Neovim, and {@code zc} found no fold). Session thread.
     */
    private void reloaded(DocumentBuffer buffer) {
        if (buffers.isAttached(buffer.bufnr)) {
            events.linesPushed(buffer.bufnr);
        }
    }

    /**
     * Renews {@code buffer}'s attach after Neovim reloaded it with its text kept
     * ({@link LuaScripts#DOCUMENT_BUFFER_MODULE}, "Reloaded by Neovim"): the unload ended
     * {@code nvim_buf_attach}, so Neovim's changes since then reached no one.
     *
     * <p><b>Re-attach after a reload.</b> The attach asks Neovim to send the whole buffer first
     * ({@code send_buffer}), in the same event stream as every later change, so nothing falls
     * between the two: keys queued before this task changed the buffer before the attach and are in
     * the whole buffer, keys after it arrive as normal changes. The synchronizer (attached or not)
     * turns the whole buffer into the minimal edit of the document, or none when nothing changed.
     * Example: {@code :edit!} from a plug-in, then {@code x} typed before the attach: the whole
     * buffer lacks the deleted character, and the document loses it too.
     *
     * <p>Not while Eclipse types in insert mode in this document: the document is then ahead of the
     * buffer until Esc re-types the typed text into Neovim, and the whole buffer would take that text
     * out of the document again. No key reaches Neovim's buffer meanwhile, so a plain attach loses
     * nothing. Session thread.
     */
    private void reattachAfterReloadAsync(DocumentBuffer buffer) {
        submit("re-attach " + buffer.name(), Level.FINE, () -> {
            Handle handle = buffers.handleOf(buffer);
            if (handle == null) {
                return;
            }
            boolean eclipseTypes = buffers.isAttached(buffer.bufnr) && isTypingMode() && !isNeovimDrivenInsert();
            await(api.bufAttach(handle, !eclipseTypes));
            reloaded(buffer);
        });
    }

    /**
     * Tells Neovim the open projects' folders ({@link LuaScripts#SET_PROJECT_FOLDERS}): it reads no
     * file inside them by itself ({@link LuaScripts#PROJECT_FILES}). Any thread.
     *
     * @param folders the folders as Eclipse gives them ({@code IPath.toOSString()})
     */
    public void setProjectFoldersAsync(List<String> folders) {
        List<String> copy = List.copyOf(folders);
        submit(copy.size() + " project folders", Level.FINE, () -> await(api.execLua(LuaScripts.SET_PROJECT_FOLDERS, List.of(copy))));
    }

    /** Switches Neovim back to the attached buffer (it entered one that Eclipse does not show). */
    public void returnToAttachedBufferAsync() {
        submit("return to attached buffer", Level.FINE, buffers::returnToAttached);
    }

    /**
     * After an editor's attach push, places Neovim's cursor where Vim would after {@code :e}
     * ({@link LuaScripts#GO_TO_LAST_POSITION}): runs the {@code +cmd} of the {@code :e +cmd name}
     * that opened this file ({@code :e +40 a.txt}), or, after the first push into a reused buffer
     * ({@link DocumentBuffer#reopened}, once per reopening), puts it on the buffer's {@code '"} mark,
     * as Vim does on {@code :e} of a buffer {@code :bd} kept. Input thread (the attach push).
     *
     * @return whether the cursor was moved (the caret is then to follow Neovim's cursor)
     */
    public boolean goToLastPositionIfReopened(DocumentBuffer buffer) throws Exception {
        boolean reopened = buffer.reopened;
        buffer.reopened = false;
        return Boolean.TRUE.equals(await(api.execLua(LuaScripts.GO_TO_LAST_POSITION,
                List.of(String.valueOf(reopened), String.valueOf(buffer.bufnr),
                        String.valueOf(buffers.attachedWin())))));
    }

    /**
     * The text Neovim gave {@code buffer}'s file before an editor showed it, for the document to take,
     * or {@code null}: there is none, another program changed the file since
     * ({@link DocumentBuffer#changedElsewhere}), or the document has unsaved changes of its own, which stay (its
     * push then replaces Neovim's text, as for any reused buffer). Asked once, before the first push.
     * The buffer counts as loaded then, so that the push finds the texts equal and Neovim's undo
     * history stays: {@code u} takes the {@code :cfdo} change back. Input thread.
     */
    public List<String> takeChangedText(DocumentBuffer buffer) {
        List<String> text = buffer.changedText;
        buffer.changedText = null;
        if (text == null) {
            if (buffer.changedElsewhere) {
                buffer.changedElsewhere = false;
                buffer.markLoaded(); // so the push of the file's text is a step u takes back
            }
            return null;
        }
        if (buffer.eclipseDirty) {
            LOG.warning("Neovim and Eclipse both changed " + buffer.name() + " before Neovim knew its editor;"
                    + " Eclipse's text stays");
            return null;
        }
        buffer.markLoaded();
        return text;
    }

    /**
     * Tells Neovim that Eclipse's Back went nowhere for {@code steps} {@code Ctrl-O} steps from
     * step id {@code first} on (the start of its history), so {@code Ctrl-I} does not first undo
     * steps that moved nothing ({@link LuaScripts#HISTORY_NOWHERE}).
     */
    public void historyBacksWentNowhereAsync(long first, int steps) {
        submit("Ctrl-O went nowhere", Level.FINE, () -> await(api.execLua(LuaScripts.HISTORY_NOWHERE,
                List.of(String.valueOf(first), String.valueOf(steps)))));
    }

    /**
     * Tells Neovim to forget its trail of {@code Ctrl-O} steps: the user switched editors in
     * Eclipse, and the Back steps Eclipse remembered are gone ({@link LuaScripts#HISTORY_FORGET}).
     */
    public void historyForgetAsync() {
        submit("forget the Ctrl-O trail", Level.FINE, () -> await(api.execLua(LuaScripts.HISTORY_FORGET, List.of())));
    }

    /** {@link #setDocumentBufferLines(DocumentBuffer, List, Runnable)} for a caller that need not know when it is written. */
    public boolean setDocumentBufferLines(DocumentBuffer buffer, List<String> lines) throws Exception {
        return setDocumentBufferLines(buffer, lines, () -> { });
    }

    @Override
    public void openDocumentBuffer(DocumentBuffer buffer) throws Exception {
        buffers.open(buffer);
    }

    @Override
    public boolean setDocumentBufferLines(DocumentBuffer buffer, List<String> lines, Runnable written) throws Exception {
        Handle handle = buffers.handleOf(buffer);
        if (handle == null) {
            return false;
        }
        if (!buffer.loaded) {
            if (buffer.changedText != null || buffer.changedElsewhere) {
                return false; // Neovim's own change of the file: the editor's attach takes it (takeChangedText)
            }
            return loadFirst(buffer, lines, written);
        }
        // Read, compared and set in one script, which marks its own echo (see SET_DOCUMENT_LINES).
        Object outcome = awaitWrite(api.execLua(LuaScripts.SET_DOCUMENT_LINES,
                List.of(String.valueOf(buffer.bufnr), List.copyOf(lines)), written));
        if ("gone".equals(outcome)) {
            return false; // wiped in Neovim meanwhile
        }
        if ("changed".equals(outcome)) {
            applyModifiedAfterWrite(buffer); // writing lines set 'modified'; Eclipse's dirty flag decides
        }
        return true;
    }

    @Override
    public void addUnattachedChangeListener(DocumentBuffer buffer, Consumer<BufferChange> listener) {
        unattachedListeners.put(buffer, listener);
    }

    @Override
    public void removeUnattachedChangeListener(DocumentBuffer buffer, Consumer<BufferChange> listener) {
        // Not when another listener took its place already (a renamed file's new document): the buffer has
        // a document then, whose editor may have let go of it.
        if (unattachedListeners.remove(buffer, listener)) {
            editorLetGo.remove(buffer);
        }
    }

    @Override
    public void setEditorMirrors(DocumentBuffer buffer, boolean mirrors) {
        if (mirrors) {
            // Queued, so that it stays behind held work: until the attach has run, a key finishing a
            // command in this buffer has no listening synchronizer, and takes the unattached route.
            // The editor may let go again before this runs: that stands. Example: Neovim is busy, and the
            // user goes from a.txt to b.txt and back, types x, and goes to b.txt once more. The x reaches
            // Neovim after this, and a.txt has no editor then: its change is the document's.
            Object letGo = editorLetGo.get(buffer);
            if (letGo != null) {
                submit("the editor mirrors its document", Level.FINE, () -> editorLetGo.remove(buffer, letGo));
            }
        } else {
            editorLetGo.put(buffer, new Object());
        }
    }

    @Override
    public boolean isHoldingDocumentWork() {
        return documentWorkWaiting;
    }

    /**
     * Saves the document when Neovim writes its buffer ({@code :w} from a mapping, {@code :update},
     * {@code :bufdo update}, {@code :wall}; see {@link LuaScripts#DOCUMENT_BUFFER_MODULE}). Called on the RPC
     * thread while Neovim waits for the answer, so it must return, even if the UI thread is busy.
     *
     * @param handler saves the document and answers with the written message or the error;
     *                without a handler a write fails with a message
     */
    public void setWriteHandler(DocumentWrite.Handler handler) {
        this.writeHandler = handler;
    }

    /**
     * Converts a document's line endings when {@code 'fileformat'} is set in its buffer ({@code :set ff=dos}). Called
     * on the RPC thread, so it must return at once; without a handler nothing is converted.
     */
    public void setFileFormatHandler(BiConsumer<DocumentBuffer, LineEndings.Format> handler) {
        this.fileFormatHandler = handler;
    }

    /** Answers a command Neovim waits for; see {@link #setCommandWaitHandler}. */
    @FunctionalInterface
    public interface CommandWaitHandler {
        /**
         * @param id      the command's, for {@link NeovimSession#answerCommandAsync}
         * @param limitMs how long Neovim waits for the answer
         */
        void waits(int id, int limitMs);
    }

    /**
     * Handles Neovim waiting until a host command is carried out ({@code :e new.txt}: what was typed
     * ahead goes into the new file). Called on an RPC thread, right after the command was passed on;
     * the handler calls {@link #answerCommandAsync} when it is done, whatever became of it. Without a
     * handler each is answered at once.
     */
    public void setCommandWaitHandler(CommandWaitHandler handler) {
        this.commandWaitHandler = handler;
    }

    /**
     * Ends Neovim's wait for command {@code id}, after everything queued before (the attach of the
     * editor it opened). Any thread.
     *
     * @param error the message the command fails with, which stops a mapping or a macro; "" for none
     * @param goOn  whether Eclipse has the editor in front where the keys typed ahead belong; else
     *              Neovim drops them. It drops them too when the show of that editor, queued before
     *              this, was given up or failed: Neovim is still in the file before then, and
     *              {@code :e b.txt<CR>ihello} would type into that one
     */
    public void answerCommandAsync(int id, String error, boolean goOn) {
        submit("the answer to command " + id, Level.FINE, () -> await(api.execLua(LuaScripts.COMMAND_DONE,
                List.of(String.valueOf(id), error, goOn && buffers.isWhereShown() ? "1" : "0"))));
    }

    /** Number of the buffer mirrored into the attached document. */
    public int getAttachedBufnr() {
        return buffers.attachedBufnr();
    }

    /**
     * Number of the buffer Neovim entered last, as far as its notifications have been read. A buffer
     * enter handler compares it with its argument to skip a buffer Neovim has already left again
     * ({@code :bufdo} walks through every buffer). Any thread.
     */
    public int getEnteredBufnr() {
        return buffers.enteredBufnr();
    }

    /**
     * Whether Neovim's move into {@link #getEnteredBufnr()} is in its window's jump history
     * ({@code :b}, {@code Ctrl-O}, {@code :bufdo}; not {@code :keepjumps}). Eclipse's record of the
     * editor switch that follows is then a repeat that Back may step over. Any thread.
     */
    public boolean wasEnteredByJump() {
        return buffers.enteredByJump();
    }

    // ---- buffer and cursor access (blocking) ----

    /**
     * Makes the attached buffer's text equal to {@code lines}. Only the differing line range is
     * replaced, and nothing at all when the text is equal, so that pushing the document does not add
     * undo steps or delete the marks of unchanged lines.
     *
     * <p>The first push into a new buffer loads the file: like Vim reading a file, it is not an undo
     * step ({@link LuaScripts#RELOAD_DOCUMENT_BUFFER}), so {@code u} right after opening does nothing.
     */
    @Override
    public List<String> setBufferLines(List<String> lines, Runnable written) throws Exception {
        List<String> target = lines.isEmpty() ? List.of("") : lines; // a buffer always has one line
        DocumentBuffer document = buffers.attachedDocument();
        if (document != null && !document.loaded) {
            loadFirst(document, target, written);
            return null;
        }
        List<?> answer = setAttachedLines(0, 0, target, true, written);
        if ("changed".equals(answer.get(0)) && document != null) {
            applyModifiedAfterWrite(document); // the change set 'modified'; Eclipse decides (a revert is not dirty)
        }
        List<String> before = new ArrayList<>();
        if (answer.size() > 1 && answer.get(1) instanceof List<?> old) {
            old.forEach(line -> before.add(String.valueOf(line)));
        }
        return before;
    }

    /**
     * The first load of a document's text into its buffer: no undo step, and {@code 'modified'} as Eclipse has it.
     *
     * @return {@code false} when the buffer was wiped in Neovim meanwhile; the next show makes it anew
     */
    private boolean loadFirst(DocumentBuffer document, List<String> lines, Runnable written) throws Exception {
        List<String> target = lines.isEmpty() ? List.of("") : List.copyOf(lines); // a buffer always has one line
        // By number: Neovim may be in a plug-in's float, or in another editor. One list, however long.
        Object outcome = awaitWrite(api.execLua(LuaScripts.RELOAD_DOCUMENT_BUFFER,
                List.of(String.valueOf(document.bufnr), target, document.shownOnly),
                () -> {
                    document.markLoaded(); // here, in order with Neovim's changes: the next one is to this text
                    written.run();
                }));
        if ("gone".equals(outcome)) {
            return false;
        }
        applyModifiedAfterWrite(document);
        return true;
    }

    @Override
    public boolean isOtherDocumentAttached(DocumentBuffer buffer) {
        DocumentBuffer attached = buffers.attachedDocument();
        return attached != null && attached != buffer;
    }

    /** {@link #setBufferLines(List, Runnable)} for a caller that need not know when it is written. */
    public List<String> setBufferLines(List<String> lines) throws Exception {
        return setBufferLines(lines, () -> { });
    }

    /**
     * Makes the attached buffer's lines from {@code first} up to its last {@code keep} equal to
     * {@code lines}, in one script that reads, compares and sets them and marks the change's line
     * events as its echo, which the session drops ({@link LuaScripts#SET_LINES_MARKED}). Every push
     * of Eclipse's lines into the editor's buffer after its first load passes here, so a change is
     * announced here, once ({@link FoldsPort#addLinesPushedListener}; also by
     * {@link #splitLineBreaks}, which replaces lines too).
     *
     * @param written run as the answer arrives, in order with Neovim's changes ({@link BufferPort#setBufferLines})
     * @return the script's answer: {@code "changed"}, {@code "equal"} or {@code "outside"} first, the
     *         part's old lines second when {@code wantOld}
     */
    private List<?> setAttachedLines(int first, int keep, List<String> lines, boolean wantOld, Runnable written)
            throws Exception {
        int bufnr = buffers.attachedBufnr();
        Object answer = awaitWrite(api.execLua(LuaScripts.SET_LINES_MARKED,
                List.of(bufnr, first, keep, lines, wantOld), written));
        if (answer instanceof List<?> list && !list.isEmpty()) {
            if ("changed".equals(list.get(0))) {
                events.linesPushed(bufnr);
            }
            return list;
        }
        throw new IllegalStateException("Unexpected answer from SET_LINES_MARKED: " + answer);
    }

    /**
     * See {@link BufferPort#splitLineBreaks}. Splits {@code buffer} whether attached or not (the
     * user may have switched editors since the split was asked for). The script moves the cursor of
     * the attached window only when that window shows the buffer; that cursor is then dispatched as
     * Neovim's, so that the editor's caret is on the split line's right part before Eclipse types
     * again (its own report of the move may come later). A buffer split while another editor is
     * attached moves no cursor, and nothing is dispatched: Neovim's cursor is in that other buffer.
     */
    @Override
    public void splitLineBreaks(DocumentBuffer buffer, Map<Integer, List<String>> parts) throws Exception {
        Handle handle = buffer == null ? buffers.attached() : buffers.handleOf(buffer);
        if (handle == null || parts.isEmpty()) {
            return; // not made yet, or wiped: its next push gives it the document's lines
        }
        int bufnr = DocumentBuffers.bufnr(handle);
        List<List<Object>> splits = new ArrayList<>(parts.size());
        parts.forEach((line0, lines) -> splits.add(List.of(line0 + 1, lines))); // Lua's lines are 1-based
        Object cursor = awaitWrite(api.execLua(LuaScripts.SPLIT_LINE_BREAKS, List.of(
                String.valueOf(bufnr), String.valueOf(buffers.attachedWin()), splits)));
        if (bufnr == buffers.attachedBufnr()) {
            events.linesPushed(bufnr); // a line split as Eclipse splits it moves folds as a push does
        }
        if (bufnr == buffers.attachedBufnr() && cursor instanceof List<?> pos && pos.size() == 2
                && pos.get(0) instanceof Number line && pos.get(1) instanceof Number col) {
            state.dispatchCursor(line.intValue(), col.intValue());
        }
    }

    /**
     * See {@link BufferPort#setBufferRegion}. Reads only that part of Neovim's buffer and replaces the
     * lines that differ, as {@link #setBufferLines} does for the whole buffer: nothing when they are
     * equal, so a push after a faithful re-typing adds no undo step. A part outside the buffer is
     * not written, and the caller pushes the whole document.
     */
    @Override
    public boolean setBufferRegion(int first, int unchangedAtEnd, List<String> lines) throws Exception {
        DocumentBuffer document = buffers.attachedDocument();
        Handle handle = buffers.attached();
        if (handle == null || (document != null && !document.loaded)) {
            return false; // the first push loads the file (setBufferLines)
        }
        String outcome = String.valueOf(setAttachedLines(first, unchangedAtEnd, lines, false, () -> { }).get(0));
        if ("outside".equals(outcome)) {
            LOG.fine(() -> "lines " + first + " to end-" + unchangedAtEnd + " are not in the buffer");
            return false;
        }
        if ("changed".equals(outcome) && document != null) {
            applyModifiedAfterWrite(document);
        }
        return true;
    }

    /**
     * Eclipse's dirty flag for {@code buffer}'s document changed (UI thread, from the editor's dirty
     * property): Neovim's {@code 'modified'} follows it ({@link LuaScripts#SET_MODIFIED}). Every push of
     * Eclipse's text sets it again, since writing lines marks a buffer modified. Any thread.
     */
    public void setModifiedAsync(DocumentBuffer buffer, boolean dirty) {
        buffer.eclipseDirty = dirty;
        String what = "modified " + dirty + " for " + buffer.name();
        submit(what, Level.FINE, () -> applyModified(buffer));
    }

    /** {@code 'fileformat'} goes with {@code 'modified'} ({@link LuaScripts#SET_MODIFIED}). */
    @Override
    public void setFileFormat(DocumentBuffer buffer, LineEndings.Format format) {
        buffer.fileFormat = format;
        submit("line endings " + format + " for " + buffer.name(), Level.FINE, () -> applyModified(buffer));
    }

    /**
     * Says whether Eclipse only shows {@code buffer}'s text (an old revision, the source of a class in a library): Neovim
     * then refuses to change it, with Vim's own E21 ({@link LuaScripts#SET_SHOWN_ONLY}). Said before the
     * first load, which sets it along with the text; for a loaded buffer, sent only when it is news. Any thread.
     */
    public void setShownOnly(DocumentBuffer buffer, boolean shownOnly) {
        if (buffer.shownOnly == shownOnly) {
            return;
        }
        buffer.shownOnly = shownOnly;
        submit("only shown: " + shownOnly + ", " + buffer.name(), Level.FINE, () -> {
            if (buffers.handleOf(buffer) != null && buffer.loaded) {
                await(api.execLua(LuaScripts.SET_SHOWN_ONLY, List.of(buffer.bufnr, buffer.shownOnly)));
            }
        });
    }

    /** Sets the buffer's {@code 'modified'} to its document's dirty flag, and its {@code 'fileformat'}, if the buffer exists. */
    private void applyModified(DocumentBuffer buffer) throws Exception {
        if (buffers.handleOf(buffer) == null || !buffer.loaded) {
            return;
        }
        await(api.execLua(LuaScripts.SET_MODIFIED, List.of(String.valueOf(buffer.bufnr),
                buffer.eclipseDirty ? "1" : "0", buffer.fileFormat.vimName())));
    }

    /**
     * {@link #applyModified} after Eclipse's lines were written. A failure is only logged: the lines are
     * in Neovim, and a push that failed now would count as not carried out. Example: a plug-in formats
     * on {@code TextChanged} for longer than a request may take; the write was answered before that, and
     * this request waits behind it. The next push or save sets the flag again.
     */
    private void applyModifiedAfterWrite(DocumentBuffer buffer) throws InterruptedException {
        try {
            applyModified(buffer);
        } catch (InterruptedException e) {
            throw e; // the session closes
        } catch (Exception e) {
            LOG.log(Level.FINE, "Could not set 'modified' after a push", e);
        }
    }

    @Override
    public void setDiagnosticsAsync(DocumentBuffer buffer, List<Diagnostic> diagnostics) {
        List<Diagnostic> copy = List.copyOf(diagnostics);
        String what = copy.size() + " problems for " + buffer.name();
        submit(what, Level.FINE, () -> {
            // Not created yet, wiped, or from a Neovim that was restarted: the number could be another
            // buffer's. Not loaded: the problems would land in an empty buffer, before its text.
            if (buffers.handleOf(buffer) == null || !buffer.loaded) {
                return;
            }
            await(api.execLua(LuaScripts.SET_DIAGNOSTICS, List.of(Diagnostic.toLuaArgs(buffer.bufnr, copy))));
        });
    }

    @Override
    public void setQuickfixHandler(QuickfixPort.Handler handler) {
        this.quickfixHandler = handler;
    }

    /**
     * Handles a {@code :restart} that ran past the {@code :} line ({@code <Cmd>restart},
     * {@code vim.cmd.restart()}): Neovim is ending, and has ended the new server it started
     * ({@link LuaScripts#SETUP}), so the handler starts a new Neovim for the editors, as
     * <i>Restart Neovim</i> does, without asking: nothing more is lost by then. Called on an RPC
     * thread, while Neovim is still ending; not while the session is closing. It may be called a
     * second time for one session (the {@code :restart}'s notice, then the end of a Neovim whose
     * exit outlasted the wait below): the handler must do nothing for a session already replaced
     * ({@code Activator.restartAfter} checks). The same after a Neovim that ended by itself (a crash,
     * a kill), and after a {@code :detach} or {@code :connect} past the {@code :} line, once the
     * Neovim that ran on is ended ({@code NeovimConnection.onRanOn}): the editor in front would
     * otherwise stay on an ended Neovim, its keys typed into the file as Eclipse's, until another
     * editor is attached.
     */
    public void setRestartHandler(Runnable handler) {
        this.restartHandler = handler;
    }

    /**
     * Whether this Neovim took a key or a mouse event of the user's ({@link KeyInput#tookInput}).
     * {@code Activator.restartAfter} starts a new Neovim only after one that did: a Neovim that
     * left Eclipse before taking any was told to by its config, as the next would be.
     * Any thread.
     */
    public boolean tookInput() {
        return keyInput.tookInput();
    }

    /**
     * Whether Neovim ended because a {@code :restart} was run. {@code Activator.restartAfter} says
     * nothing about the new Neovim then, since the user asked for one. Any thread.
     */
    public boolean endedForRestart() {
        return endedForRestart;
    }

    /** Neovim exited by itself, or ran on after a {@code :detach} or {@code :connect} and is ended now. */
    private void ranOn() {
        restartFor("Neovim ended, or closed its connection to Eclipse");
    }

    /** Runs {@link #setRestartHandler}'s handler, logging {@code why}, unless the session is closing. */
    private void restartFor(String why) {
        if (!closed) {
            LOG.info(() -> why + "; Eclipse is asked for a new Neovim");
            restartHandler.run();
        }
    }

    @Override
    public void setQuickfixAsync(QuickfixEntries.Kind kind, String arg, QuickfixEntries.Mode mode, boolean jump,
            List<QuickfixEntries.Entry> entries) {
        List<String> args = QuickfixEntries.toLuaArgs(kind, arg, mode, jump, entries);
        String what = entries.size() + " entries for " + kind.title();
        submit(what, Level.FINE, () -> await(api.execLua(LuaScripts.SET_QUICKFIX, List.of(args))));
    }

    @Override
    public CompletableFuture<QuickfixEntries.Current> currentQuickfixAsync() {
        CompletableFuture<QuickfixEntries.Current> answer = new CompletableFuture<>();
        unanswered.add(answer);
        answer.whenComplete((current, error) -> unanswered.remove(answer));
        boolean queued = submit("current quickfix list", Level.FINE, () -> {
            try {
                answer.complete(QuickfixEntries.Current.fromLua(await(api.execLua(LuaScripts.QUICKFIX_CURRENT, List.of()))));
            } catch (Exception e) {
                // await reports Neovim's failure inside an ExecutionException, and answer.get() wraps
                // what it is given in one more: hand on the failure itself, or the caller finds a
                // wrapper where it looks for the cause (ExecutionException, then ExecutionException).
                answer.completeExceptionally(e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e);
                throw e;
            }
        });
        if (!queued) {
            answer.completeExceptionally(new IllegalStateException("Neovim is closed"));
        }
        return answer;
    }

    @Override
    public boolean problemsEnabled() {
        return problemsEnabled;
    }

    @Override
    public boolean foldsEnabled() {
        return foldsEnabled;
    }

    @Override
    public void setFoldsAsync(DocumentBuffer buffer, long list, boolean folding, List<FoldRegions.Fold> folds,
            FoldRegions.Kept kept, Runnable skipped) {
        if (!foldsEnabled) {
            return;
        }
        List<FoldRegions.Fold> copy = List.copyOf(folds);
        String what = copy.size() + " folds for " + buffer.name();
        // Held while Neovim waits for the rest of a command (submit), as when the user has typed z
        // and thinks about the next key. Held sends run in order, so the newest folds win.
        boolean queued = submit(what, Level.FINE, () -> {
            boolean set = false;
            try {
                // As for the diagnostics: the number could be another buffer's, or the text not there
                // yet. SET_FOLDS itself skips a buffer that is not in the editor's window, and says
                // so. The number is read here, on the input thread: at attach the buffer is created
                // by the push queued just before.
                if (buffers.handleOf(buffer) == null || !buffer.loaded) {
                    return;
                }
                Object answer = await(api.execLua(LuaScripts.SET_FOLDS,
                        List.of(FoldRegions.toLuaArgs(buffer.bufnr, list, folding, copy, kept))));
                set = "set".equals(answer) || "kept".equals(answer);
                if ("kept".equals(answer)) {
                    // A state Neovim kept differs from Eclipse's (its report named the list before
                    // and was dropped), or during zn Eclipse sent a fold collapsed that Neovim shows
                    // open: tell the editor, as after a key, so it shows Neovim's.
                    state.syncModeAndCursor();
                }
            } finally {
                if (!set) {
                    skipped.run(); // skipped or failed alike: Neovim keeps the list before
                }
            }
        });
        if (!queued) {
            skipped.run();
        }
    }

    @Override
    public void reopenFoldsAsync(DocumentBuffer buffer, long list, List<Integer> indexes, Runnable done) {
        if (!foldsEnabled || indexes.isEmpty()) {
            done.run();
            return;
        }
        List<Integer> copy = List.copyOf(indexes);
        String what = copy.size() + " folds to reopen for " + buffer.name();
        // Queued and held as setFoldsAsync is, so it runs after the folds it names were set.
        boolean queued = submit(what, Level.FINE, () -> {
            try {
                if (buffers.handleOf(buffer) == null || !buffer.loaded) {
                    return;
                }
                List<String> args = new ArrayList<>();
                args.add(String.valueOf(buffer.bufnr)); // read here, on the input thread, as setFoldsAsync does
                args.add(String.valueOf(list));
                copy.forEach(index -> args.add(String.valueOf(index)));
                await(api.execLua(LuaScripts.REOPEN_FOLDS, List.of(args)));
                // Then the state, as after a key: the folds the reopen shows may be closed ones from
                // inside it, and Eclipse must show them so too (or reopen them in turn), now, not at
                // the next key; and the cursor, which the editor's caret may have to rejoin when
                // Eclipse hides the line it was on. Published before done runs.
                state.syncModeAndCursor();
            } finally {
                done.run(); // ran, skipped or failed: either way it is no longer on its way
            }
        });
        if (!queued) {
            done.run();
        }
    }

    @Override
    public boolean searchEnabled() {
        return searchEnabled;
    }

    @Override
    public void addSearchListener(Consumer<Matches> listener) {
        events.addSearchListener(listener);
    }

    @Override
    public void removeSearchListener(Consumer<Matches> listener) {
        events.removeSearchListener(listener);
    }

    @Override
    public boolean highlightsEnabled() {
        return highlightsEnabled;
    }

    @Override
    public void addHighlightsListener(Consumer<Highlights> listener) {
        events.addHighlightsListener(listener);
    }

    @Override
    public void removeHighlightsListener(Consumer<Highlights> listener) {
        events.removeHighlightsListener(listener);
    }

    @Override
    public void setSearchViewAsync(DocumentBuffer buffer, int top1, int bottom1) {
        if (!(searchEnabled || highlightsEnabled) || top1 < 1 || bottom1 < top1) {
            return;
        }
        if (pendingSearchView.offer(new View(buffer, top1, bottom1))) {
            submit("search view", Level.FINE, () -> {
                View latest = pendingSearchView.take();
                if (latest == null || buffers.handleOf(latest.buffer()) == null || !latest.buffer().loaded) {
                    return; // not created yet, or gone; SEARCH_VIEW itself skips a buffer not shown
                }
                await(api.execLua(LuaScripts.SEARCH_VIEW, List.of(String.valueOf(latest.buffer().bufnr),
                        String.valueOf(latest.top1()), String.valueOf(latest.bottom1()))));
            });
        }
    }

    @Override
    public void resendSearchAsync(DocumentBuffer buffer) {
        if (!(searchEnabled || highlightsEnabled)) {
            return;
        }
        String what = "search matches again for " + buffer.name();
        submit(what, Level.FINE, () -> {
            if (buffers.handleOf(buffer) == null || !buffer.loaded) {
                return; // not created yet, or gone; SEARCH_RESEND itself skips a buffer not shown
            }
            await(api.execLua(LuaScripts.SEARCH_RESEND, List.of(String.valueOf(buffer.bufnr))));
        });
    }

    @Override
    public void setEditorSizeAsync(int columns, int rows) {
        if (pendingEditorSize.offer(new int[] { columns, rows })) {
            submit("editor size", Level.FINE, () -> {
                int[] latest = pendingEditorSize.take();
                if (latest != null) {
                    editorSize = latest;
                    resizeGrid();
                }
            });
        }
    }

    /**
     * Measures Neovim's screen again for the editor's window at the editor size last given
     * ({@link #setEditorSizeAsync}), and resizes it if that changed: the columns beside the text
     * (line numbers, signs) are the window's own, so they are measured on the document's window,
     * also with Neovim in a float ({@code LuaScripts.WINDOWS}' {@code editor_window}). The attach's
     * push runs this right after attaching that window and before
     * placing the cursor ({@code sync/DocumentPush}), so that the cursor lands in a window of the
     * editor's size. Nothing before any size was given, or while a page
     * editor has the focus: the screen is the page's then, as for {@link #setEditorSizeAsync}'s
     * caller. Input thread.
     */
    public void fitScreenToWindow() throws Exception {
        if (!pageHasFocus()) {
            resizeGrid();
        }
    }

    /**
     * Resizes Neovim's screen for the last editor size: asks Neovim what its screen has besides the
     * window ({@link LuaScripts#VIEWPORT_OVERHEAD}), adds it ({@link ViewportSize#forEditor}) and
     * sends the grid if it changed. A new editor size that arrives while Neovim waits for the rest of
     * a command is held ({@link #submit}). Example: {@code z} typed, the window resized, then
     * {@code <Esc>}: the resize goes out after the {@code <Esc>}. A resize tried again after a key
     * ({@link #gridPending}) checks for the wait here: that key may have begun one ({@code z},
     * {@code r}, {@code "}), and Neovim would not answer the overhead question. Input thread.
     */
    private void resizeGrid() throws Exception {
        int[] size = editorSize;
        if (size == null) {
            return;
        }
        if (isBlocked() || commandWindow.open()) {
            // While the command-line window is open Neovim's editor window is shorter by its
            // rows, and the overhead would count them: the screen keeps its size until it closes.
            gridPending = true;
            return;
        }
        gridPending = false;
        Object answer = await(api.execLua(LuaScripts.VIEWPORT_OVERHEAD, List.of()));
        ViewportSize.Overhead overhead = ViewportSize.Overhead.NONE;
        if (answer instanceof List<?> pair && pair.size() == 2 && pair.get(0) instanceof Number rows
                && pair.get(1) instanceof Number columns) {
            overhead = new ViewportSize.Overhead(Math.max(0, rows.intValue()), Math.max(0, columns.intValue()));
        }
        ViewportSize grid = ViewportSize.forEditor(size[0], size[1], overhead);
        if (!grid.equals(gridSent)) {
            ViewportSize.Overhead used = overhead;
            LOG.fine(() -> "Neovim's screen " + grid + " for an editor of " + size[0] + "×" + size[1]
                    + " (overhead " + used.rows() + " rows, " + used.columns() + " columns)");
            await(api.uiTryResize(grid.columns(), grid.rows()));
            gridSent = grid;
        }
    }

    @Override
    public void setWrapAsync(DocumentBuffer buffer, boolean wrap) {
        submit("wrap " + wrap + " for " + buffer.name(), Level.FINE, () -> {
            if (buffers.handleOf(buffer) == null || !buffer.loaded) {
                return; // not created yet, or gone; SET_WRAP itself skips a buffer not shown
            }
            await(api.execLua(LuaScripts.SET_WRAP, List.of(String.valueOf(buffer.bufnr), flag(wrap))));
        });
    }

    @Override
    public void setTopLineAsync(DocumentBuffer buffer, int line1, int leftcol) {
        if (line1 < 1) {
            return;
        }
        submit("top line " + line1 + ", leftcol " + leftcol + " for " + buffer.name(), Level.FINE,
                () -> sendTopLine(buffer, line1, "keep", leftcol));
    }

    @Override
    public void scrollToAsync(DocumentBuffer buffer, int line1, int leftcol) {
        if (line1 < 1) {
            return;
        }
        if (pendingScroll.offer(new Scroll(buffer, line1, leftcol), Scroll::merge)) {
            submit("scroll", Level.FINE, () -> {
                Scroll latest = pendingScroll.take();
                if (latest != null) {
                    sendTopLine(latest.buffer(), latest.line1(), "drag", latest.leftcol());
                }
            });
        }
    }

    @Override
    public void scrollColumnsAsync(DocumentBuffer buffer, int cells) {
        if (cells == 0) {
            return;
        }
        wheelColumnsBuffer = buffer;
        // Added up, as the vertical wheel's lines are (scrollLinesAsync).
        if (pendingWheelColumns.getAndAdd(cells) == 0) {
            submit("sideways wheel", Level.FINE, () -> {
                int sum = pendingWheelColumns.getAndSet(0);
                DocumentBuffer target = wheelColumnsBuffer;
                if (sum != 0 && target != null && buffers.handleOf(target) != null && target.loaded) {
                    await(api.execLua(LuaScripts.SCROLL_COLUMNS,
                            List.of(String.valueOf(target.bufnr), String.valueOf(sum))));
                }
            });
        }
    }

    @Override
    public void fitLeftColAsync(DocumentBuffer buffer, int leftcol) {
        if (leftcol < 0) {
            return;
        }
        submit("fit leftcol " + leftcol + " for " + buffer.name(), Level.FINE, () -> {
            if (buffers.handleOf(buffer) != null && buffer.loaded) {
                await(api.execLua(LuaScripts.SET_LEFTCOL,
                        List.of(String.valueOf(buffer.bufnr), String.valueOf(leftcol), "fit")));
            }
        });
    }

    @Override
    public void scrollLinesAsync(DocumentBuffer buffer, int lines, int lastTopLine) {
        if (lines == 0) {
            return;
        }
        wheel = new Wheel(buffer, lastTopLine);
        // Added up, not replaced: every wheel event counts. The task takes the sum so far; one
        // that finds 0 (events that cancelled out) sends nothing.
        if (pendingWheelLines.getAndAdd(lines) == 0) {
            submit("wheel", Level.FINE, () -> {
                int sum = pendingWheelLines.getAndSet(0);
                Wheel newest = wheel;
                DocumentBuffer target = newest.buffer();
                if (sum != 0 && target != null && buffers.handleOf(target) != null && target.loaded) {
                    await(api.execLua(LuaScripts.SCROLL_LINES,
                            List.of(String.valueOf(target.bufnr), String.valueOf(sum),
                                    String.valueOf(newest.lastTopLine()))));
                }
            });
        }
    }

    /**
     * The buffer the mouse wheel turned over, and the last top line (1-based) its editor can show. One value, so
     * that one editor's line is never used for another's buffer when the wheel turns over both in a row.
     */
    private record Wheel(DocumentBuffer buffer, int lastTopLine) {
    }

    /** A scroll of the editor, for {@link #pendingScroll}; {@code leftcol} may be {@link ViewportSize#NO_LEFTCOL}. */
    private record Scroll(DocumentBuffer buffer, int line1, int leftcol) {

        /** {@code newer}, keeping {@code older}'s sideways scroll if it gives none (same buffer). */
        static Scroll merge(Scroll older, Scroll newer) {
            return older.buffer() != newer.buffer() ? newer
                    : new Scroll(newer.buffer(), newer.line1(), ViewportSize.newerLeftCol(older.leftcol(), newer.leftcol()));
        }
    }

    /**
     * At Esc, after Eclipse scrolled alone while it typed (decision D6): Neovim's window takes the
     * editor's top line, and its cursor is dragged into that view only if it is outside it (mode
     * {@code show} of {@link LuaScripts#SET_TOPLINE}). So the view stays where it was scrolled, as
     * with Neovim's own wheel, where the cursor would have been dragged along. Example: lines 1 to
     * 20 shown, the caret on line 10, the wheel scrolls the editor to 60; at Esc Neovim's window
     * shows 60 to 79 with the cursor on 60. The editor's sideways scroll ({@code leftcol}, or
     * {@link ViewportSize#NO_LEFTCOL}) goes along: Eclipse also scrolls sideways alone while it types, to keep
     * its caret in view. Runs once the cursor is final ({@link #setLeaveInsertView}). Input thread
     * only.
     *
     * <p>Only when the editor no longer showed its caret ({@code caretInView} false): else the view
     * goes as {@code keep}, Neovim's cursor stays and Neovim scrolls to keep it visible, as Vim
     * does. Example: {@code 3o}, {@code x}, Esc on the editor's last visible line: the copies go
     * below the view, Neovim's cursor is on the last, and Neovim scrolls down to it; {@code show}
     * would drag it back up into the old view, onto another line.
     */
    public void leaveInsertTopLine(DocumentBuffer buffer, int line1, int leftcol, boolean caretInView) throws Exception {
        sendTopLine(buffer, line1, caretInView ? "keep" : "show", leftcol);
    }

    /**
     * {@link LuaScripts#SET_TOPLINE}: {@code mode} is {@code keep}, {@code drag} or {@code show};
     * {@code leftcol} {@link ViewportSize#NO_LEFTCOL} leaves the sideways scroll. Input thread.
     */
    private void sendTopLine(DocumentBuffer buffer, int line1, String mode, int leftcol) throws Exception {
        if (line1 < 1 || buffers.handleOf(buffer) == null || !buffer.loaded) {
            return; // not created yet, or gone; SET_TOPLINE itself skips a buffer not shown
        }
        await(api.execLua(LuaScripts.SET_TOPLINE, List.of(String.valueOf(buffer.bufnr), String.valueOf(line1), mode,
                leftcol < 0 ? "" : String.valueOf(leftcol))));
    }

    @Override
    public void addTopLineListener(Consumer<TopLine> listener) {
        events.addTopLineListener(listener);
    }

    @Override
    public void removeTopLineListener(Consumer<TopLine> listener) {
        events.removeTopLineListener(listener);
    }

    @Override
    public void addWrapListener(Consumer<WrapChange> listener) {
        events.addWrapListener(listener);
    }

    @Override
    public void removeWrapListener(Consumer<WrapChange> listener) {
        events.removeWrapListener(listener);
    }

    @Override
    public void addFoldStateListener(Consumer<FoldState> listener) {
        events.addFoldListener(listener);
    }

    @Override
    public void removeFoldStateListener(Consumer<FoldState> listener) {
        events.removeFoldListener(listener);
    }

    @Override
    public void addFoldCommandListener(Consumer<HandFolds.Command> listener) {
        events.addFoldCommandListener(listener);
    }

    @Override
    public void removeFoldCommandListener(Consumer<HandFolds.Command> listener) {
        events.removeFoldCommandListener(listener);
    }

    @Override
    public void addLinesPushedListener(Consumer<Integer> listener) {
        events.addLinesPushedListener(listener);
    }

    @Override
    public void removeLinesPushedListener(Consumer<Integer> listener) {
        events.removeLinesPushedListener(listener);
    }

    public List<String> getBufferLines() throws Exception {
        List<String> lines = await(api.bufGetLines(buffers.attached(), 0, -1, false));
        return lines != null ? lines : List.of();
    }

    /** @param line1Based 1-based line; @param col0Based 0-based UTF-8 byte column */
    public void setCursor(int line1Based, int col0Based) throws Exception {
        WinCursor placed = new WinCursor(line1Based, col0Based);
        try {
            await(api.winSetCursor(attachedWindow(), placed));
        } catch (ExecutionException e) {
            if (!(e.getCause() instanceof NeovimErrorException refused)) {
                throw e;
            }
            placed = onTheLastLine(line1Based, refused);
        }
        state.rememberCursor(new CursorPos(placed.row(), placed.col()));
    }

    /**
     * See {@link CursorPort#followSelection}. Neovim's mode is read again by the script
     * ({@link LuaScripts#FOLLOW_SELECTION}); the check here only saves a script outside visual mode.
     */
    @Override
    public void followSelection(EclipseSelection selection) throws Exception {
        CursorPos first = selection.first();
        if (!VimModes.isVisual(state.mode())) {
            setCursor(first.line1Based(), first.col0Based());
            return;
        }
        boolean selected = selection.last() != null;
        CursorPos last = selected ? selection.last() : first;
        CursorPos after = selected ? selection.after() : first;
        Object cursor = await(api.execLua(LuaScripts.FOLLOW_SELECTION, List.of(String.valueOf(attachedWindow().id()),
                String.valueOf(first.line1Based()), String.valueOf(first.col0Based()),
                String.valueOf(last.line1Based()), String.valueOf(last.col0Based()),
                String.valueOf(after.line1Based()), String.valueOf(after.col0Based()),
                selected, selection.caretAtStart())));
        if (cursor instanceof List<?> at && at.size() == 2 && at.get(0) instanceof Number line
                && at.get(1) instanceof Number col) {
            state.rememberCursor(new CursorPos(line.intValue(), col.intValue()));
            events.followedSelection(line.intValue());
        } else {
            state.publishState(); // visual mode is over: the editor drops a block it shows
        }
    }

    /**
     * The safety net of {@link #setCursor}: Neovim refused a cursor, and if that was because the
     * line is past its last one, the cursor goes to the end of the last line instead, and that is
     * returned; any other refusal is thrown on. Costs nothing on the usual path: only a refusal
     * asks for the line count.
     *
     * <p>Why: the editor keeps the positions it sends on Neovim's lines
     * ({@code editor/DocumentPositions.offsetToCursor}), but Eclipse shows one line more than Neovim
     * has after a final newline, and a position computed some other way can still name that line.
     * Example: the cursor after Esc was counted in the document's own text, and named line 4 of a
     * three-line buffer; the refusal broke off the rest of Esc's work. Neovim knows its own line
     * count, so this holds for every caller, today's and later ones.
     */
    private WinCursor onTheLastLine(int line1Based, NeovimErrorException refused) throws Exception {
        Handle buffer = buffers.attached(); // the attached window's buffer
        int last = await(api.bufLineCount(buffer));
        if (line1Based <= last) {
            throw refused; // not a line past the end: a real error
        }
        List<String> lastLine = await(api.bufGetLines(buffer, last - 1, last, true));
        int end = lastLine.isEmpty() ? 0 : lastLine.get(0).getBytes(StandardCharsets.UTF_8).length;
        WinCursor placed = new WinCursor(last, end);
        await(api.winSetCursor(attachedWindow(), placed));
        LOG.fine(() -> "cursor line " + line1Based + " is past Neovim's last line, " + last + "; put at its end");
        return placed;
    }

    /**
     * The attached editor's Neovim window, for the caret's calls: the current one only while no
     * page has the focus ({@link #focusPageAsync}), so these name it. Neovim's current window when
     * the attached window was closed in Neovim, as before windows were named here.
     */
    private Handle attachedWindow() {
        int win = buffers.attachedWin();
        return win == EditorWindow.UNKNOWN ? Handle.CURRENT_WINDOW : Handle.window(win);
    }

    public CursorPos getCursor() throws Exception {
        WinCursor cursor = await(api.winGetCursor(attachedWindow()));
        // WinCursor is the RPC layer's type, CursorPos the listeners' (see WinCursor): same meaning.
        return cursor == null ? new CursorPos(1, 0) : new CursorPos(cursor.row(), cursor.col());
    }

    /**
     * Sets the attached buffer's tab and indent options. {@code 'tabstop'} is the editor's tab width,
     * so that the block selection Neovim computes in screen columns lines up with what Eclipse draws;
     * the indent options make {@code o}, {@code O}, {@code >>} indent like the code around them (see
     * {@link Indentation}). Blocking: input thread only.
     *
     * @param tabWidth the editor's displayed tab width
     */
    public void setIndentation(int tabWidth, Indentation indentation) throws Exception {
        await(api.execLua(LuaScripts.SET_INDENTATION, List.of(
                String.valueOf(buffers.attachedBufnr()),
                String.valueOf(tabWidth),
                flag(indentation.useTabs()),
                String.valueOf(indentation.width()),
                flag(indentation.braces()),
                indentation.cinoptions())));
    }

    /** A Lua script argument for a boolean: {@code "1"} or {@code "0"}. */
    private static String flag(boolean enabled) {
        return enabled ? "1" : "0";
    }

    /** Evaluates Lua in Neovim and returns its result. For tests that inspect Neovim's state. */
    Object lua(String code) throws Exception {
        return await(api.execLua(code, List.of()));
    }

    /** Runs an ex command (without the leading {@code :}). */
    public void command(String cmd) throws Exception {
        await(api.command(cmd));
    }

    // ---- asynchronous entry points (safe from the UI thread) ----

    /** Runs attach-time setup (document push, initial cursor) on the input thread ({@link #runAsync}). */
    public void runAttachSetup(Runnable work) {
        runAsync("attach setup", work);
    }

    /**
     * Runs {@code work} on the input thread, after every key and command queued before it. For
     * blocking calls from editor code, such as pushing the document.
     *
     * <p>Held while Neovim waits for the rest of a command, as all queued work is ({@link #submit}).
     * As in Neovim, the command stays in the window it was typed in and the next key finishes it
     * there; then Neovim moves to the new editor, before the key after that. Example: {@code r} in
     * one editor, a switch to another, {@code Q} replaces the character in the first, and {@code x}
     * deletes one in the second. While it is held, {@link #isHoldingDocumentWork} says so.
     *
     * @param what short description for the log, should {@code work} fail
     */
    public void runAsync(String what, Runnable work) {
        submit(new Held(what, Level.WARNING, work::run, true));
    }

    @Override
    public void runBeforeNextKey(Runnable work) {
        keyInput.runBeforeNextKey(work);
    }

    /**
     * Queues one key (Neovim notation) for ordered processing, or in an insert a whole word of an input
     * method's, which nothing may come between. One goes past the queue: a
     * {@code <C-c>} while Neovim is busy. The queue waits for Neovim then ({@link BusyWait}), and the
     * key would come too late for what it is meant for. Example: a mapping runs a {@code git} that never
     * ends; {@code Ctrl-C} ends it, as in a terminal.
     */
    public void inputAsync(String keys) {
        if (CTRL_C.equals(keys)) {
            interruptAsync();
            return;
        }
        keyInput.keyQueued(); // before the submit, so a hand-back sees it (KeyInput#handBackToEclipse)
        // No key in the label: a failure logs it at WARNING, into Eclipse's Error Log, and the key
        // may be part of a password typed into inputsecret() (KeyInput#input logs it at FINE).
        submitPastHeld("input of a key", Level.WARNING, () -> keyInput.inputQueued(keys));
    }

    /** {@link #inputAsync} for {@code <C-c>}: at once if Neovim is busy, else in its place among the keys. */
    private void interruptAsync() {
        AtomicBoolean key = busy.pressed();
        if (key.get()) {
            return; // Neovim is busy, and has it
        }
        keyInput.keyQueued(); // before the submit, as for inputAsync
        submitPastHeld("input of a key", Level.WARNING, () -> {
            if (busy.takeQueued(key)) {
                keyInput.inputQueued(CTRL_C);
            } else {
                keyInput.keyDropped(); // Neovim was found busy meanwhile, and has it
            }
        });
    }

    /**
     * Abandons an open {@code :}, {@code /} or {@code ?} line with {@code <C-c>}, for a click in the
     * text or the keyboard leaving, in order with the keys. <b>Nothing while Neovim waits for the
     * rest of a command on that line</b>, read here on the input thread: after {@code Ctrl-V} the
     * {@code <C-c>} would be typed into the line, and after {@code Ctrl-R} it would cancel the line
     * though the wait was all it should end. The line stays, and the next key finishes the command.
     */
    public void abandonLineAsync() {
        keyInput.keyQueued(); // before the submit, as for inputAsync
        submitPastHeld("abandon the command line", Level.WARNING, () -> {
            if (isBlocked()) {
                keyInput.keyDropped();
                LOG.fine("The command line stays: Neovim waits for the rest of a command");
                return;
            }
            keyInput.inputQueued(CTRL_C);
        });
    }

    /**
     * Hands a mouse event in the editor to Neovim's own mouse ({@link KeyInput#mouse}), on the input
     * thread, in order with the keys. Drags that arrive faster than Neovim answers replace each other
     * ({@link LatestValue}): only the newest position is sent, and a release still comes after it.
     */
    public void mouseAsync(MouseInput event) {
        if (event.action() == MouseInput.Action.DRAG) {
            if (pendingDrag.offer(event)) {
                submitPastHeld("mouse drag", Level.FINE, () -> {
                    MouseInput latest = pendingDrag.take();
                    if (latest != null) {
                        keyInput.mouse(latest);
                    }
                });
            }
            return;
        }
        submitPastHeld("mouse " + event.action().luaName(), Level.FINE, () -> keyInput.mouse(event));
    }

    /**
     * Moves the Neovim cursor (e.g. after a mouse click in Eclipse). <b>Dropped while Neovim waits for
     * the rest of a command</b>, as a click it handles itself is ({@link KeyInput#mouse}): held, it
     * would move the cursor away from what the next key did. But held behind held document work: the
     * click is then in the editor that work attaches. Example: {@code r} in one editor, a click into
     * another: once {@code r} is finished, the cursor is where the user clicked.
     *
     * <p>In an insert Eclipse types the move belongs to that insert ({@link TypedCaret}), and is dropped once a
     * plug-in has ended the insert and Neovim was given the caret with the typed text: it would undo a move of the
     * plug-in's. With nothing typed Neovim was given no caret, and the move counts. Not dropped either once the
     * user's Esc is on its way: a move made then is for behind it. Example: a fast Esc and a click.
     */
    public void setCursorAsync(int line1Based, int col0Based) {
        long insert = typedCaret.currentInsert();
        placeCursorAsync(insert == TypedCaret.NONE ? () -> setCursor(line1Based, col0Based)
                : () -> typedCaret.place(line1Based, col0Based, insert));
    }

    @Override
    public void awaitInsertLeaveHandlers() {
        try {
            neovimKeys.awaitInsertLeaveHandlers();
        } catch (Exception e) {
            LOG.log(Level.FINE, "Neovim is still busy after the end of an insert", e);
        }
    }

    @Override
    public void followSelectionAsync(EclipseSelection selection) {
        long insert = typedCaret.currentInsert();
        CursorPos first = selection.first();
        // In an insert the cursor alone follows, to the selection's start: a caret move like any other. Example: a word
        // selected, then a plug-in ends the insert. Without the mark (TypedCaret) that move would be taken for the plug-in's.
        placeCursorAsync(insert == TypedCaret.NONE ? () -> followSelection(selection)
                : () -> typedCaret.place(first.line1Based(), first.col0Based(), insert));
    }

    private void placeCursorAsync(InputThread.Task work) {
        String what = "setCursor";
        submitPastHeld(what, Level.FINE, () -> {
            if (documentWorkWaiting) {
                hold(new Held(what, Level.FINE, work, false));
            } else if (!isBlocked()) {
                work.run();
            }
        });
    }

    /**
     * Types {@code :cmd<CR>}, then refreshes buffer, mode and cursor in Eclipse. What the command
     * prints, Neovim shows itself (ui2, {@link LuaScripts#UI2}). See {@link CommandRunner#run}.
     */
    public void commandAsync(String cmd) {
        // No command line in the label, as for a key (inputAsync): a failure logs the label at
        // WARNING, into Eclipse's Error Log and .metadata/.log, and a line typed in the : box may
        // hold a secret (:!curl -H 'Authorization: token ...').
        submit("a : command", Level.WARNING, () -> commands.run(cmd));
    }

    /**
     * Eclipse's <i>Toggle Split Editor</i> as a Vim split ({@link LuaScripts#SPLIT_WINDOW}): Neovim
     * works out the side from {@code 'splitright'} or {@code 'splitbelow'} and sends the split back
     * as {@code :Eclipse window}, which the attached editor carries out. In order with the keys.
     *
     * @param sideBySide {@code :vsplit}; {@code false} for {@code :split}
     */
    public void splitWindowAsync(boolean sideBySide) {
        submit("split", Level.WARNING,
                () -> await(api.execLua(LuaScripts.SPLIT_WINDOW, List.of(sideBySide ? "1" : "0"))));
    }

    /**
     * Evaluates a Vim expression ({@code bufnr('other.txt')}, {@link LuaScripts#EVAL}) and passes its
     * value as text, or the error message, to {@code onResult}, on a session thread. Not typed: it
     * asks Neovim something, so it belongs in no macro or history.
     */
    public void evalAsync(String expression, Consumer<String> onResult) {
        submit("eval " + expression, Level.WARNING, () -> {
            String result;
            try {
                Object raw = await(api.execLua(LuaScripts.EVAL, List.of(expression)));
                result = raw == null ? "" : String.valueOf(raw);
            } catch (Exception e) {
                result = Rpc.errorMessage(e);
            }
            onResult.accept(result);
        });
    }

    /**
     * Pastes {@code text} where Neovim's cursor is, as a paste ({@code nvim_paste}): in the command
     * line, the box's Ctrl+V or an input method's committed text. On the input thread, in order with
     * the keys.
     *
     * <p><b>Not held while Neovim waits for the rest of a command</b>, since the keys go past held
     * work, and an Enter would run the line without the pasted text. Example: with
     * {@code cnoremap jk <Esc>}, {@code :e j}, a paste of {@code une.txt} and Enter: Neovim waits
     * {@code 'timeoutlen'} after the {@code j}, and the paste with it, but the Enter comes after it.
     * The cost: in a wait that outlasts {@link Rpc#TIMEOUT_SEC} (after {@code Ctrl-R}, which only a
     * key ends, or with {@code 'notimeout'}), the next key waits that long, and then goes first.
     */
    public void pasteAsync(String text) {
        submitPastHeld("paste", Level.WARNING, () -> paste(text));
    }

    private void paste(String text) throws Exception {
        await(api.execLua(LuaScripts.PASTE, List.of(text)));
    }

    /** The document has got lines Neovim changed: a paste's text, maybe ({@link PendingPastes}). UI thread. */
    public void neovimsLinesShown(List<String> lines) {
        keyInput.neovimsLinesShown(lines);
    }

    /** Whether what Eclipse pastes now is Neovim's to insert ({@link KeyInput#takesPaste}). UI thread. */
    public boolean takesPaste() {
        return keyInput.takesPaste();
    }

    /**
     * Pastes {@code text} into Neovim's insert, in order with the keys and counted as one of them
     * ({@link KeyInput#pasteQueued}). UI thread.
     *
     * @param notTaken runs, on any thread, if Neovim is in no insert by then or has ended: the text is Eclipse's to paste
     */
    public void pasteIntoInsertAsync(String text, Runnable notTaken) {
        keyInput.pasteComing(text, notTaken); // before the submit, as for inputAsync
        if (!submitPastHeld("paste into an insert", Level.WARNING, keyInput::pasteQueued)) {
            keyInput.givePastesBack(); // the session has just ended
        }
    }

    /**
     * Moves Neovim out of {@code folder} ({@link LuaScripts#LEAVE_FOLDER}) and waits until it has,
     * for at most {@code timeout}: called before Eclipse deletes or closes the project in that
     * folder, which Windows refuses while Neovim's process works in it.
     *
     * <p>The one wait for Neovim the UI thread may do (Eclipse deletes a project from the UI thread
     * too). It is bounded, so that a Neovim that holds requests (waiting for the character after
     * {@code f}) or waits for the UI thread itself costs at most {@code timeout}, after which the
     * delete goes on as it would have without this call. Sent straight to Neovim, not queued on the
     * input thread: work there can wait for the UI thread (a key whose changes the UI thread
     * applies), which here is waiting for this answer, so a queued request missed the bound in
     * about one project delete out of five in the UI tests. Writes to Neovim are serialized by the
     * RPC channel, so this cannot cut into a request of the input thread. And the request is written
     * on a thread of its own ({@link BoundedSend}), so that the bound covers the write too: with
     * Neovim not reading its input and the input thread stuck writing a large request, the write
     * would wait for the channel's lock for good.
     *
     * @return how many working folders Neovim moved, or {@code -1} when it did not answer in time,
     *         failed, or is closed
     */
    public int leaveFolder(String folder, Duration timeout) {
        if (!isAlive()) {
            return -1;
        }
        try {
            Object moved = BoundedSend.start("neovim4eclipse-leave-folder",
                    () -> api.execLua(LuaScripts.LEAVE_FOLDER, List.of(folder)))
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return moved instanceof Number n ? n.intValue() : 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        } catch (java.util.concurrent.TimeoutException e) {
            LOG.warning(() -> "Neovim did not leave " + folder + " within " + timeout.toMillis() + " ms");
            return -1;
        } catch (Exception e) { // Neovim's error, or a closed connection
            LOG.log(Level.WARNING, "Neovim could not leave " + folder, e);
            return -1;
        }
    }

    /**
     * The changed files only Neovim holds ({@link LuaScripts#CHANGED_WITHOUT_EDITOR}), by their full names.
     * Asked straight, not behind the input thread's work, for the reasons {@link #leaveFolder} gives. Any
     * thread; returns at once.
     *
     * @return fails when Neovim refuses or its connection ends. While Neovim waits for a key (after an
     *         {@code f}, say), or is stuck, the answer does not come: wait with a limit
     */
    public CompletableFuture<List<String>> filesChangedWithoutEditor() {
        return BoundedSend.start("neovim4eclipse-changed-files",
                () -> api.execLua(LuaScripts.CHANGED_WITHOUT_EDITOR, List.of()))
                .thenApply(names -> ((List<?>) names).stream().map(String::valueOf).toList());
    }

    /**
     * Puts the windows that left {@code old} ({@link #leaveFolder}) into {@code now}, the folder the
     * project has since: for a project renamed, which Eclipse announces as a delete. Queued.
     */
    public void returnToFolderAsync(String old, String now) {
        submit("return to folder " + now, Level.WARNING,
                () -> await(api.execLua(LuaScripts.LEAVE_FOLDER, List.of(old, now))));
    }

    /** Runs normal-mode {@code keys} without mappings, then refreshes Eclipse. See {@link CommandRunner#normal}. */
    public void normalAsync(String keys) {
        submit("normal! " + keys, Level.WARNING, () -> commands.normal(keys));
    }

    /**
     * Leaves insert mode with Esc, without re-typing typed text (see
     * {@link #leaveInsertModeAsync(InsertReplay.SyncPoint, String)}).
     */
    public void leaveInsertModeAsync() {
        leaveInsertModeAsync(null, "<Esc>");
    }

    /**
     * Leaves insert mode after Eclipse handled the typing: Esc (or {@code Ctrl-C}) as a sync point.
     * The typed text is re-typed into Neovim first when {@code sync} allows it, then Neovim handles
     * {@code key} itself, so that {@code .} and a count repeat the text. See
     * {@link KeyInput#leaveInsertMode}.
     *
     * <p>Eclipse stops typing now, on the UI thread, as at a sync point
     * ({@link #syncInsertThenInputAsync}): the mode stays insert until Neovim reports the change, and
     * until then a key typed after Esc would still be Eclipse's to insert. Example: {@code ihello},
     * then {@code <Esc>:w<CR>} typed fast; without the pause, {@code :w} and Enter landed in the
     * document. Paused, they take the Neovim-driven path ({@code KeyRouter}), queued behind this
     * task, and reach Neovim in Normal mode. The mode change ends the Neovim-driven insert again
     * ({@code KeyInput#onModeChanged}).
     *
     * <p>A {@code <C-c>} interrupts a busy Neovim first, as one in {@link #inputAsync} does: the typed text
     * waits for Neovim, and the key is behind that text. It is sent again in its place, since the first one
     * is used up by what it interrupts, and the insert stays open.
     *
     * @param sync what to hand over, or {@code null} for nothing but the document
     * @param key  the key that ends the insert, {@code <Esc>} or {@code <C-c>}
     */
    @Override
    public void leaveInsertModeAsync(InsertReplay.SyncPoint sync, String key) {
        Runnable beforeKey = () -> { };
        if (CTRL_C.equalsIgnoreCase(key)) {
            AtomicBoolean interrupt = busy.pressed();
            beforeKey = () -> busy.takeQueued(interrupt);
        }
        Runnable before = beforeKey;
        handOver("leave insert mode", editor -> keyInput.leaveInsertMode(sync, key, editor, before));
    }

    /**
     * A sync point: a {@code Ctrl} key Neovim handles in an insert Eclipse types. Eclipse stops
     * typing now, on the UI thread, so a key that follows goes to Neovim after this one
     * ({@code KeyRouter}); then, on the input thread, the typed text goes to Neovim and the key is
     * sent. See {@link KeyInput#syncInsertThenInput}.
     *
     * @param sync what to hand over, or {@code null} for nothing but the document
     */
    public void syncInsertThenInputAsync(InsertReplay.SyncPoint sync, String key) {
        handOver(key + " after the typed text", editor -> keyInput.syncInsertThenInput(sync, key, editor));
    }

    /**
     * A sync point whose key starts or steers Neovim's completion ({@code <C-n>}, {@code <C-p>},
     * {@code <C-x><C-l>}): as {@link #syncInsertThenInputAsync}, and Neovim types on until the
     * completion has ended ({@code KeyInput#isCompleting}). Counted from now, on the UI thread, so
     * the key contexts give Neovim every {@code Ctrl} letter before the next key is pressed.
     */
    @Override
    public void completeInNeovimAsync(InsertReplay.SyncPoint sync, String keys) {
        keyInput.handOverCompletion(task -> submitPastHeld(keys + " (completion) after the typed text", Level.WARNING, task),
                handingOver(editor -> keyInput.syncInsertThenComplete(sync, keys, editor)));
    }

    /**
     * Whether Neovim's cursor is in a plug-in's float (a picker's prompt), as of the last redraw:
     * the editor then moves Neovim out of it when the user leaves ({@link #moveOutOfFloatAsync}).
     * Any thread.
     */
    public boolean inPluginFloat() {
        return focusedFloat != -1;
    }

    /** The plug-in's float Neovim's cursor is in, as of the last redraw, or -1 ({@link #inPluginFloat}). Any thread. */
    public int pluginFloat() {
        return focusedFloat;
    }

    /**
     * Leaves the plug-in's float Neovim's cursor is in, closing it, an insert in it ended first
     * ({@code LuaScripts.WINDOWS}' {@code leave_float}): the user turned Neovim mode off, so its
     * keys are Eclipse's and the float would wait for keys it no longer gets. On the input thread,
     * so that a key typed before goes into the float first. Nothing when the cursor is in no
     * plug-in's float by then. For the user clicking away, {@link #moveOutOfFloatAsync}.
     */
    public void leaveFloatAsync() {
        leaveFloatAsync(-1);
    }

    /**
     * As {@link #leaveFloatAsync()}, and closes {@code win} too, the float the cursor was in when
     * the keyboard left a part ({@link #pluginFloat}, read then), though Neovim may have left it
     * since for the part that took the keyboard: only {@code win} closes then, so that part's own
     * float stays, and an insert Neovim carried out of {@code win} ends. -1: only the one
     * the cursor is in. Example: a picker's prompt open in a page, a click in the code: the
     * prompt closes, though Neovim is in the code's window by the time this runs.
     *
     * <p><b>Nothing while Neovim waits for the rest of a command</b> ({@code Ctrl-W}, {@code f}), as
     * losing the focus changes nothing in a terminal: the float stays, and the next key finishes
     * the command. Neovim would answer only after that key, which is queued behind this, and held
     * until then this would act on what the key began ({@link #leaveFloatWithLineAsync}). No key is
     * sent to end the wait: after {@code r} or {@code Ctrl-V}, {@code <C-c>} and {@code <Esc>} are
     * typed into the text.
     */
    public void leaveFloatAsync(int win) {
        submitPastHeld("leave the floating window", Level.FINE, () -> {
            if (isBlocked()) {
                LOG.fine("The floating window stays: Neovim waits for the rest of a command");
                return;
            }
            buffers.leavingFloat(LuaScripts.LEAVE_FLOAT, List.of(String.valueOf(win)));
        });
    }

    /**
     * Moves Neovim out of the plug-in's float its cursor is in, to the editor's or page's window,
     * and leaves the float open ({@code LuaScripts.WINDOWS}' {@code move_out_of_float}), as a click
     * outside a float does in a terminal: the user clicked the text or left for another part. The
     * plug-in decides whether its window survives it: Telescope closes on {@code BufLeave},
     * fzf-lua's list stays drawn. On the input thread, so that a key typed before goes into the
     * float first and a click after lands in the editor's window.
     *
     * <p><b>Nothing while Neovim waits for the rest of a command</b>, for the reasons at
     * {@link #leaveFloatAsync(int)}.
     *
     * @param win the float the cursor was in when the keyboard left a part
     *            ({@link #pluginFloat}, read then), or -1: when Neovim has moved on since, only an
     *            insert begun in that float ends
     */
    public void moveOutOfFloatAsync(int win) {
        submitPastHeld("move out of the floating window", Level.FINE, () -> {
            if (isBlocked()) {
                LOG.fine("Neovim stays in the floating window: it waits for the rest of a command");
                return;
            }
            buffers.leavingFloat(LuaScripts.MOVE_OUT_OF_FLOAT, List.of(String.valueOf(win)));
        });
    }

    /**
     * As {@link #moveOutOfFloatAsync}, for a press in the text that stays Eclipse's: a {@code :} line
     * opened from the float goes too, and one opened from the editor stays
     * ({@link LuaScripts#LEAVE_FLOAT_WITH_LINE}). On the input thread, after the keys typed before.
     *
     * <p><b>Dropped while Neovim waits for the rest of a command</b>, as a click in the text is
     * ({@link KeyInput#mouse}). Neovim would answer only after the next key, which is queued behind
     * this; and held until then, it would act on what that key began. Example: a picker, {@code
     * Ctrl-W}, a right click, {@code :d<CR>}: the {@code :} ends the wait, a held click would cancel
     * that line and close the picker, and {@code d<CR>} would delete lines of the document.
     */
    public void leaveFloatWithLineAsync() {
        submitPastHeld("leave the floating window and its line", Level.FINE, () -> {
            if (isBlocked()) {
                LOG.fine("A press left to Eclipse dropped: Neovim waits for the rest of a command");
                return;
            }
            buffers.leavingFloat(LuaScripts.LEAVE_FLOAT_WITH_LINE, List.of());
        });
    }

    /**
     * Ends a completion Neovim is in, the text kept as it stands, so that Eclipse types again
     * ({@code KeyInput#endCompletion}): for a click into the text or a loss of the focus while
     * the list is open. Queued behind the keys typed before; nothing if no completion is going on.
     */
    public void endCompletionAsync() {
        submit("end the completion", Level.WARNING, keyInput::endCompletion);
    }

    /**
     * As {@link #endCompletionAsync()}, then {@code after}, on the input thread: for
     * {@code Ctrl-X Ctrl-O} while Neovim completes, which opens Eclipse's content assist once
     * Eclipse types again. {@code after} runs whether or not a completion was still going on.
     */
    public void endCompletionThenAsync(Runnable after) {
        submit("end the completion, then go on", Level.WARNING, () -> {
            keyInput.endCompletion();
            after.run();
        });
    }

    /**
     * Eclipse stops typing and {@code work} is queued, with Neovim's cursors and top lines ignored
     * from this moment ({@code KeyInput#handOver}). UI thread.
     */
    private void handOver(String what, HandOver work) {
        keyInput.handOver(task -> submitPastHeld(what, Level.WARNING, task), handingOver(work));
    }

    /** What Esc or a sync point does on the input thread, given the steps of the editor it was pressed in. */
    @FunctionalInterface
    private interface HandOver {
        void run(KeyInput.EditorSteps editor) throws Exception;
    }

    /**
     * {@code work} with a push for the buffer of the editor that is attached now, as the key is pressed.
     * By the time the input thread gets to it, another editor may be attached, and its push would write
     * that editor's text into the buffer the insert was typed in. Example: a word typed in
     * {@code a.txt}, Esc, and {@code b.txt} activated while Neovim is busy: an {@code x} typed after the
     * Esc then worked on b's text, and {@code u} in {@code a.txt} brought b's text up.
     *
     * <p>If the editor attached by then shows the same buffer, the push is its own: after a rename or a
     * Save As the buffer has a new document and a new push, and the old one, whose document no editor
     * shows any more, does nothing.
     *
     * <p>The view is always the one of the editor the key was pressed in, which sends nothing once it has
     * closed. Two editors can show one buffer (Window › Editor › Clone), each with a scroll position of its
     * own. Example: a word typed on line 50 in the first, Esc, {@code x}, and the second activated at
     * once, scrolled to line 200: with the second's view, Neovim's cursor was dragged there and the
     * {@code x} deleted a character on line 200. UI thread.
     */
    private InputThread.Task handingOver(HandOver work) {
        EditorPush pressedIn = leaveInsertPush;
        Runnable view = leaveInsertView;
        return () -> {
            EditorPush now = leaveInsertPush;
            EditorPush ofItsBuffer = pressedIn != null && now.buffer() == pressedIn.buffer() ? now : pressedIn;
            DocumentBuffer buffer = ofItsBuffer == null ? null : ofItsBuffer.buffer();
            work.run(new KeyInput.EditorSteps(buffer == null ? KeyInput.CURRENT_BUFFER : buffer.bufnr(),
                    ofItsBuffer == null ? null : ofItsBuffer.push(), view));
        };
    }

    /**
     * Queues {@code work} on the input thread ({@link InputThread#submit}). Afterward, even if it
     * failed or was held, the input-handled listeners are told (see {@link #addInputHandledListener}).
     *
     * <p><b>Held while Neovim waits for the rest of a command</b> ({@code r}, {@code f}, {@code "}),
     * and run, in the order queued, once it answers again. Neovim answers no request then but
     * {@code nvim_get_mode} and {@code nvim_input}, so work that asks it something would keep the
     * input thread until {@link Rpc#TIMEOUT_SEC}, and with it the key that ends the wait. Example:
     * {@code f}, a turn of the wheel, {@code x}: the cursor goes to the {@code x} at once, and the
     * scroll reaches Neovim right after it. The check is here, in the one place all
     * such work passes through, so no caller needs one of its own. What must act during a wait goes
     * through {@link #submitPastHeld}.
     *
     * @return {@code false} if {@code work} will never run (the session is closed)
     */
    private boolean submit(String what, Level failureLevel, InputThread.Task work) {
        return submit(new Held(what, failureLevel, work, false));
    }

    /** {@link #submit(String, Level, InputThread.Task)} for work that may be document work. */
    private boolean submit(Held item) {
        return submitPastHeld(item.what(), item.failureLevel(), () -> {
            if (!held.isEmpty() || isBlocked()) { // behind what is held, which it may follow from
                hold(item);
            } else {
                item.work().run();
            }
        });
    }

    /**
     * {@link #submit} for what must run even while work is held: the keys, one of which ends the
     * wait, and the mouse and leaving, which do nothing while Neovim waits and must not be held to
     * act on what later keys began. Such work asks Neovim nothing without checking
     * {@link #isBlocked} first; the one exception is {@link #pasteAsync}, which says why.
     */
    private boolean submitPastHeld(String what, Level failureLevel, InputThread.Task work) {
        return inputThread.submit(what, failureLevel, () -> {
            try {
                releaseHeldIfWaitEnded();
                work.run();
                releaseHeldIfWaitEnded();
                resizeGridIfPending();
            } finally {
                events.inputHandled();
            }
        });
    }

    /** Holds {@code item} until Neovim answers again. Input thread. */
    private void hold(Held item) {
        LOG.fine(() -> item.what() + " waits: Neovim waits for the rest of a command");
        held.add(item);
        if (item.document()) {
            documentWorkWaiting = true;
        }
        askForWake();
    }

    /**
     * Asks Neovim for an answer it can give only once it no longer waits, and releases the held work
     * then. Not waited for. Without it, held work would stay until the next key or request when a
     * wait ends with no key: {@code <Space>} of a mapping, one turn of the wheel, and
     * {@code 'timeoutlen'} passes. Input thread.
     */
    private void askForWake() {
        if (wakeAsked) {
            return;
        }
        wakeAsked = true;
        api.execLua("return 0", List.of()).whenComplete((answer, error) -> {
            if (error == null) { // else the connection has ended, and the held work with it
                submitPastHeld("release what was held", Level.FINE, () -> {
                    wakeAsked = false;
                    if (!held.isEmpty()) { // a key typed since has made Neovim wait again
                        askForWake();
                    }
                });
            }
        });
    }

    /**
     * Runs the held work once Neovim no longer waits. Asked before each piece of work too: a wait
     * can end with no key. Example: {@code <Space>} of a mapping, a switch to another editor,
     * {@code 'timeoutlen'} passes; the next key belongs to the new editor, so the switch goes first.
     * Input thread.
     */
    private void releaseHeldIfWaitEnded() {
        while (!held.isEmpty() && !closed && !isBlocked()) { // held work itself can leave Neovim waiting
            Held item = held.poll();
            if (item == null) {
                return; // close() dropped it
            }
            documentWorkWaiting = held.stream().anyMatch(Held::document);
            try {
                item.work().run();
            } catch (Exception e) {
                LOG.log(item.failureLevel(), item.what() + " failed", e);
            }
        }
    }

    /** Tries a skipped resize again ({@link #gridPending}), behind the held work. Input thread. */
    private void resizeGridIfPending() throws Exception {
        if (gridPending && held.isEmpty() && !closed) {
            resizeGrid();
        }
    }

    /**
     * One request to Neovim that changes nothing, sent from the calling thread without going through
     * the input queue. For tests: Neovim answers requests from one client in order, so when this
     * completes, everything Neovim sent before its answer has reached the reader thread. It answers
     * {@code nvim_get_mode} even while it waits for the rest of a command (after {@code g}). Example:
     * a test's {@code settle} uses it in place of a fixed wait for a notification still on its way.
     */
    java.util.concurrent.Future<?> roundTrip() {
        return api.getMode();
    }

    /**
     * Completes once the input thread has run everything queued before this call: every
     * {@code *Async} call so far has been sent to Neovim (and answered, for the ones that wait for an
     * answer). For tests: {@code NeovimBarrier.pass} waits for it before its own round trip, since
     * a call the test thread sends itself overtakes work still in the queue. Example:
     * {@code setBackgroundAsync(true)} only queues the {@code 'background'} change; without this
     * wait a test could read the option before it is set. Work held by {@link #submit}
     * while Neovim waits for the rest of a command is not covered: it runs when the wait ends.
     * Completes at once if the session is closed (the queue is dropped). Any thread.
     */
    CompletableFuture<Void> queuedWorkDone() {
        CompletableFuture<Void> done = new CompletableFuture<>();
        // inputThread.submit, not submit(): this marker is not input, so the input-handled
        // listeners must not hear of it (some tests count those events).
        if (!inputThread.submit("queue barrier", Level.FINE, () -> done.complete(null))) {
            done.complete(null);
        }
        return done;
    }

    // ---- key input (see KeyInput) ----

    /** Sends one key to Neovim and refreshes Eclipse. Blocking: call on the input thread. See {@link KeyInput#input}. */
    public void input(String keys) throws Exception {
        keyInput.input(keys);
    }

    /** One mouse event, handled by Neovim's mouse. Blocking: call on the input thread. See {@link KeyInput#mouse}. */
    public void mouse(MouseInput event) throws Exception {
        keyInput.mouse(event);
    }

    // ---- synchronization from Neovim to listeners ----

    /** Whether Neovim is waiting for the rest of a command (and would defer most API calls). */
    private boolean isBlocked() {
        return state.isBlocked();
    }

    /**
     * Reads mode, cursor and visual selection from Neovim and notifies listeners, unless Neovim
     * waits for the rest of a command. See {@link StateSync#syncModeAndCursor()}.
     */
    public void syncModeAndCursorFromNeovim() {
        state.syncModeAndCursor();
    }

    /**
     * Pulls the whole buffer and publishes it as a full-buffer change. Not for per-key use. See
     * {@link StateSync#syncBuffer()}.
     */
    public void syncBufferFromNeovim() {
        state.syncBuffer();
    }

    /** Whether a {@code 'clipboard'} option value makes Neovim use the OS clipboard for yank/put. */
    static boolean managesSystemClipboard(String clipboardOption) {
        return clipboardOption != null && clipboardOption.contains("unnamed"); // unnamed, unnamedplus
    }

    /** Every mode change reaches KeyInput before the listeners (see the constructor). */
    private void modeChanged(String mode) {
        keyInput.onModeChanged(mode);
    }

    // ---- for DocumentBuffer (package-private) ----

    /** The per-document buffer registry, for {@link DocumentBuffer#isOpenIn}. */
    DocumentBuffers buffers() {
        return buffers;
    }

    /** The waits for a busy Neovim, for tests ({@link BusyWait#checkAfter}, {@link BusyWait#isLong}). */
    BusyWait busyWait() {
        return busy;
    }

    /** Whether a change of buffer {@code bufnr} is for the attached editor, not for {@link #mirrorUnattached}. */
    private boolean goesToAttachedEditor(int bufnr) {
        DocumentBuffer document = buffers.documentOf(bufnr);
        return buffers.isAttached(bufnr) && (document == null || !editorLetGo.containsKey(document));
    }

    /**
     * Whether a line event of buffer {@code bufnr} is of text Eclipse already has: the text typed in an
     * insert, which Esc or a sync point types again in Neovim ({@code KeyInput#handOverTypedText}). Such
     * an event takes the editor's way, where {@link StateSync#dispatchBufferChange} drops it, also when
     * the editor has let go of the document meanwhile: the document would get the text a second time.
     * Example: two lines typed, Esc, another editor activated while Neovim is busy: the second line was
     * in the document twice. Reader thread.
     */
    private boolean isTypedText(int bufnr) {
        return buffers.isAttached(bufnr) && state.isSuppressingBufferEvents();
    }

    /**
     * Gives a change to the document of a buffer that is not the attached editor's: another document's
     * ({@code :bufdo}, {@code :argdo}, a plug-in). A buffer that is no document's (help, {@code :enew})
     * is not mirrored in Eclipse, nor is a document's that has not got its text yet
     * ({@link DocumentBuffer#isLoaded}). Reader thread.
     */
    private void mirrorUnattached(int bufnr, BufferChange change) {
        DocumentBuffer document = buffers.documentOf(bufnr);
        Consumer<BufferChange> listener = document == null || !document.isLoaded() ? null : unattachedListeners.get(document);
        if (listener != null) {
            try {
                listener.accept(change);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Change of buffer " + bufnr + " not mirrored", e);
            }
        }
    }

    /**
     * What a macro did to buffer {@code bufnr}, by the route the buffer's line events take. A document
     * that is not attached gets nothing of a macro that changed nothing there. Reader thread, at the
     * answer's place among the events ({@link HeldPlaybacks}).
     */
    private void deliverPlayback(int bufnr, List<String> lines) {
        BufferChange change = playbacks.end(bufnr, lines);
        ChangeRoute.deliver(() -> goesToAttachedEditor(bufnr), () -> state.dispatchPlayback(change), () -> {
            if (change.asLines() != null) {
                mirrorUnattached(bufnr, change);
            }
        });
    }

    /**
     * Gives the documents what playing macros have changed so far, before Eclipse saves, closes or
     * otherwise works on one for Neovim. Example: {@code ddZZ} in register {@code a}: {@code @a} saved the
     * text from before the {@code dd} and closed an editor that did not know of it. Reader thread, so
     * in Neovim's order: the changes are queued for the UI thread before what follows them. The attached
     * editor gets them as a macro's ({@link BufferChange#ofMacro}).
     */
    private void deliverHeldChanges() {
        playbacks.release().forEach((bufnr, changes) -> changes.forEach(change -> ChangeRoute.deliver(
                () -> goesToAttachedEditor(bufnr), () -> state.dispatchPlayback(change.ofMacro()), () -> mirrorUnattached(bufnr, change))));
    }

    /** Routes {@link NotificationBridge} events into this session. */
    private final class EventSink implements NotificationBridge.Sink {
        /** What Neovim was given and has not said it wrote ({@link #onTypedTextWritten}). Reader thread. */
        private TypedText typedText;
        /** The buffer it is for. Reader thread. */
        private int typedTextBufnr;

        @Override
        public void onMode(String mode, boolean inFocusedFloat) {
            // On this reader thread, in the order Neovim reported, with the mode: where an insert began.
            state.dispatchMode(mode, () -> keyInput.onModeReport(mode, inFocusedFloat));
        }

        /**
         * As the mode {@code n}, unless Neovim types the insert to its end: it has the keys then, and {@code n}
         * would end that for {@code Ctrl-O}'s one command too ({@link KeyInput#isNeovimOwnedInsert}). Not
         * so for an insert Neovim types for a moment: Eclipse could take it back while a prompt is open.
         */
        @Override
        public void onInsertEnding(boolean inFocusedFloat) {
            if (!keyInput.isNeovimOwnedInsert()) {
                onMode("n", inFocusedFloat);
            }
        }

        /**
         * The text first, while the insert is still Eclipse's to type; then the end, as {@link #onInsertEnding}. What
         * a macro has changed before goes to the document before it is read ({@link #deliverHeldChanges}).
         */
        @Override
        public List<Object> onTypedText(int winid, int bufnr, boolean inFocusedFloat) {
            TypedText.Source source = typedTextSource;
            typedText = null;
            typedTextBufnr = bufnr;
            try {
                if (source != null && buffers.isAttached(winid, bufnr)) {
                    deliverHeldChanges();
                    typedText = source.take();
                }
            } finally {
                onInsertEnding(inFocusedFloat);
            }
            DocumentBuffer document = buffers.documentOf(bufnr);
            return typedText == null ? null : typedText.toRpc(document == null || document.eclipseDirty);
        }

        @Override
        public void onTypedTextWritten(String problem) {
            TypedText written = typedText;
            typedText = null;
            if (written != null) {
                written.written().accept(problem);
                if (problem.isEmpty()) {
                    events.linesPushed(typedTextBufnr); // another one may be attached by now
                }
            }
        }

        @Override
        public void onCursor(int line1, int col0, int bufnr, int winid) {
            if (buffers.isAttached(winid, bufnr)) {
                state.dispatchCursor(line1, col0);
            }
        }

        @Override
        public void onBufferLines(int bufnr, int firstLine, int lastLine, List<String> newLines) {
            if (bufnr != NotificationBridge.UNKNOWN_BUFFER && bufnr == echoBufnr) {
                return; // the echo of Eclipse's own write (setDocumentBufferLines)
            }
            DocumentBuffer document = buffers.documentOf(bufnr);
            if (document != null) {
                document.markOutOfSync(); // the next attach pushes again (DocumentBuffer.syncedStamp)
            }
            if (playbacks.hold(bufnr, firstLine, lastLine, newLines)) {
                return; // a macro's: comes with deliverPlayback
            }
            ChangeRoute.deliver(() -> goesToAttachedEditor(bufnr) || isTypedText(bufnr),
                    () -> state.dispatchBufferChange(firstLine, lastLine, newLines),
                    () -> mirrorUnattached(bufnr, new BufferChange(firstLine, lastLine, newLines)));
        }

        @Override
        public void onEcho(int bufnr, boolean starts) {
            echoBufnr = starts ? bufnr : NotificationBridge.UNKNOWN_BUFFER;
        }

        @Override
        public void onBufferEnter(int bufnr, int winid, boolean jumped, String projectFile, boolean pageFollows,
                boolean floatEntered) {
            buffers.onEntered(bufnr, winid, jumped, projectFile, pageFollows, floatEntered,
                    () -> submit("return to attached buffer", Level.FINE, () -> buffers.returnFromEnter(winid)),
                    () -> restorePageAsync(winid));
        }

        @Override
        public void onBufferReload(int bufnr, boolean kept) {
            DocumentBuffer document = buffers.documentAt(bufnr);
            if (closed || document == null) {
                return;
            }
            if (kept) {
                reattachAfterReloadAsync(document);
                return;
            }
            Consumer<DocumentBuffer> handler = reloadHandler;
            if (handler != null) {
                LOG.fine(() -> "Neovim loaded document buffer " + bufnr + " empty: Eclipse loads its text again");
                handler.accept(document);
            }
        }

        @Override
        public void onUi2Windows(List<Integer> wins, int cmd, int msg, boolean overlay, int commandRows) {
            grids.ui2Windows(wins, cmd, msg, overlay); // on the reader thread, as the grids' redraws
            setBottomRows(bottomRows.withCommand(commandRows)); // before the floats: the editor places them by its rows
            // A new ui2 window (ui2 makes its line's window anew after expanded output, and the
            // plug-in names it only once the redraw that made it has ended): until now it was an
            // ordinary float, drawn over the status line with the overlay. Between redraws no
            // flush is coming to send the floats again, so they go now; in a redraw, at its flush.
            if (grids.betweenRedraws()) {
                sendFloatsIfChanged();
            }
        }

        @Override
        public void onStatusRows(int rows) {
            grids.statusRows(rows); // on the reader thread, as the grids' redraws
            setBottomRows(bottomRows.withStatus(rows));
        }

        /** Keeps {@code rows} and tells the editors, if they changed. Reader thread. */
        private void setBottomRows(BottomRows rows) {
            if (!rows.equals(bottomRows)) {
                bottomRows = rows;
                events.bottomRows(rows);
            }
        }

        @Override
        public void onStatusLines(List<StatusLines.Stamped> lines) {
            lines.forEach(each -> status.publishStatusLine(each.line(), each.stamp()));
        }

        @Override
        public void onLineNumbers(LineNumbers.State state) {
            lineNumbers = state;
            events.lineNumbers();
        }

        @Override
        public void onSafeState(int token) {
            CompletableFuture<Void> wait = safeStateWaits.remove(token);
            if (wait != null) {
                wait.complete(null);
            }
        }

        @Override
        public void onFoldCommand(HandFolds.Command command) {
            if (!closed && foldsEnabled) {
                events.foldCommand(command);
            }
        }

        @Override
        public void onFileFormat(int bufnr, LineEndings.Format format) {
            DocumentBuffer document = buffers.documentOf(bufnr);
            BiConsumer<DocumentBuffer, LineEndings.Format> handler = fileFormatHandler;
            if (!closed && document != null && handler != null) {
                handler.accept(document, format);
            }
        }

        @Override
        public void onFoldsChanged(long notice) {
            if (!closed && foldsEnabled) {
                // On the input thread, as after a key: the snapshot brings the folds, then the cursor
                // and selection that may have moved with them. Held while Neovim waits for the rest of
                // a command; it reads nothing then if that command's key has published the folds.
                submit("folds changed", Level.FINE, () -> state.syncAfterFoldsNotice(notice));
            }
        }

        @Override
        public void onWindowClosed(int winid) {
            if (!closed) {
                // On the input thread, where the windows change: in order with the shows queued there.
                submit("window closed", Level.FINE, () -> buffers.onWindowClosed(winid));
            }
        }

        @Override
        public void onBufferClosed(int bufnr, int winid) {
            if (!closed) {
                LOG.fine(() -> "Neovim closed buffer " + bufnr + " by itself");
                deliverHeldChanges();
                // Here on the reader thread, not queued: the number is resolved to its document
                // before a queued show can make the buffer anew under another one (onClosed).
                buffers.onClosed(bufnr, winid);
            }
        }

        @Override
        public void onYank(List<String> lines, String regtype) {
            LOG.fine(() -> "yank regtype=" + regtype + " lines=" + lines.size()
                    + " bridge=" + !nvimManagesClipboard);
            if (!nvimManagesClipboard) {
                clipboard.copyYank(lines, regtype);
            }
        }

        @Override
        public void onClipboardCopy(String register, List<String> lines, String regtype) {
            LOG.fine(() -> "clipboard copy register=" + register + " regtype=" + regtype + " lines=" + lines.size());
            clipboard.copy(register, lines, regtype);
        }

        @Override
        public DocumentWrite.Result onWrite(int bufnr, DocumentWrite.Request request) {
            deliverHeldChanges();
            DocumentBuffer document = buffers.documentOf(bufnr);
            DocumentWrite.Handler handler = writeHandler;
            if (document == null || handler == null) {
                return DocumentWrite.Result.failed("Eclipse has no editor for buffer " + bufnr + "; nothing was saved");
            }
            return handler.save(document, request);
        }

        @Override
        public int attachedWindow() {
            return buffers.attachedWin();
        }

        @Override
        public Object onClipboardPaste(String register) {
            ClipboardRegisters.Paste paste = clipboard.paste(register);
            LOG.fine(() -> "clipboard paste register=" + register + " regtype=" + paste.regtype()
                    + " lines=" + paste.lines().size());
            return paste.toRpc();
        }

        @Override
        public void onWrap(int bufnr, boolean wrap, int winid) {
            if (winid != EditorWindow.UNKNOWN && winid != buffers.attachedWin()) {
                return; // another editor's window (a script ran there); its editor keeps its word wrap
            }
            LOG.fine(() -> "Neovim set " + (wrap ? "wrap" : "nowrap") + " for buffer " + bufnr);
            events.wrap(new WrapChange(bufnr, wrap));
        }

        @Override
        public void onTopLine(int bufnr, int line1, int leftcol, int winid) {
            if (buffers.isAttached(winid, bufnr)) {
                LOG.finest(() -> "Neovim's top line " + line1 + ", leftcol " + leftcol + " in buffer " + bufnr);
                events.topLine(new TopLine(bufnr, line1, leftcol));
            }
        }

        @Override
        public void onSearchMatches(int bufnr, List<SearchMatch> matches, int winid) {
            if (searchEnabled && buffers.isAttached(winid, bufnr)) {
                LOG.finest(() -> matches.size() + " search matches in view, buffer " + bufnr);
                events.search(new Matches(bufnr, matches));
            }
        }

        @Override
        public void onHighlights(int bufnr, List<NeovimHighlight> highlights, List<JumpLabels.Label> labels, int winid) {
            if (highlightsEnabled && buffers.isAttached(winid, bufnr)) {
                LOG.finest(() -> highlights.size() + " highlights and " + labels.size() + " labels in view, buffer " + bufnr);
                events.highlights(new Highlights(bufnr, highlights, labels));
            }
        }

        @Override
        public void onViewportOverheadChanged() {
            if (!closed) {
                submit("viewport overhead", Level.FINE, NeovimSession.this::resizeGrid);
            }
        }

        @Override
        public void onIdeAction(IdeAction action) {
            LOG.fine(() -> "IDE action " + action);
            deliverHeldChanges();
            events.ideAction(action);
        }

        @Override
        public void onHostCommand(HostCommand command) {
            LOG.fine(() -> "host command " + command);
            deliverHeldChanges();
            events.hostCommand(command);
        }

        @Override
        public void onCommandRefused(String error, int id) {
            LOG.fine(() -> "host command refused: " + error);
            if (id > 0) {
                answerCommandAsync(id, error, true); // Neovim stays where it is: the keys typed ahead are for it
            } else {
                echoAsync(error, true);
            }
        }

        @Override
        public void onCommandWait(int id, int limitMs) {
            CommandWaitHandler handler = commandWaitHandler;
            if (handler == null) {
                answerCommandAsync(id, "", true);
            } else {
                handler.waits(id, limitMs);
            }
        }

        @Override
        public void onQuickfix(QuickfixEntries.Kind kind, String arg, boolean bang) {
            QuickfixPort.Handler handler = quickfixHandler;
            LOG.fine(() -> ":" + (kind == QuickfixEntries.Kind.PROBLEMS ? "Eproblems" : "Etasks") + (bang ? "! " : " ") + arg);
            if (!closed && handler != null) {
                handler.request(kind, arg, bang);
            }
        }

        @Override
        public void onShowView(QuickfixEntries.Kind kind) {
            QuickfixPort.Handler handler = quickfixHandler;
            if (!closed && handler != null) {
                handler.showView(kind);
            }
        }

        @Override
        public void onRestarted() {
            endedForRestart = true; // before the handler, which reads it
            restartFor("Neovim ended for a :restart");
        }

        /** {@code :messages}: to the page editor; an empty history shows nothing, as in Vim. */
        @Override
        public void onMessages(List<ViewText.Message> history) {
            if (!history.isEmpty()) {
                status.onViewContent(ViewText.messages(history));
            }
        }

        @Override
        public void onMouseOption(String option) {
            mouseOption = option;
        }

        @Override
        public void onCmdlineType(String type) {
            searching = "/".equals(type) || "?".equals(type);
            cmdlineType = type;
            events.cmdlineType(type);
        }

        @Override
        public void onViewContent(ViewContent content) {
            status.onViewContent(content);
        }

        /**
         * Builds the grids; at each {@code flush} the command-line window's grid, if it is open and
         * changed, goes to the listeners, and so do the floating windows, if they changed.
         */
        @Override
        public void onGridEvents(List<GridEvent> gridEvents) {
            // Read once per batch, here on the grids' own thread: the drawing and the check for an
            // undrawn float (Grids.unseenCursor) both follow it. False until the start is done.
            grids.drawFloats(floatingWindowsDrawn());
            // Not while the command-line window is open: every key is Neovim's then, an insert there or
            // in a float over it too, though it is none the session drives.
            grids.eclipseTypes(isTypingMode() && !isNeovimDrivenInsert() && !isCommandWindowOpen());
            for (GridEvent event : gridEvents) {
                // While a search is typed, Neovim's view follows the match ('incsearch'); the attached
                // editor's window's cursor (not ui2's windows', which come in the same redraw) goes to
                // the editor's caret as any cursor from Neovim does, and Esc or Enter then sets it for
                // good through the state read after that key.
                if (event instanceof GridEvent.Viewport viewport && searching && viewport.win() == buffers.attachedWin()) {
                    state.dispatchCursor(viewport.curline() + 1, viewport.curcol());
                }
                grids.apply(event);
                if (event instanceof GridEvent.Flush) {
                    grids.snapshotIfChanged().ifPresent(this::commandWindowDrawn);
                    for (GridSnapshot page : grids.pagesIfChanged()) {
                        int grid = grids.pageGrid(page.window());
                        if (grid != -1) {
                            pageGrids.put(page.window(), grid);
                        }
                        events.pageGrid(page);
                    }
                    for (GridSnapshot status : grids.pageStatusIfChanged()) {
                        events.pageStatus(status);
                    }
                    sendFloatsIfChanged();
                }
            }
        }

        /**
         * The floats to the listeners, if they changed since the last time; and the one check for
         * "keys go only to a window Eclipse draws": with Neovim's cursor on a grid the editor does
         * not draw ({@code Grids.unseenCursor}), Neovim is asked to close the plug-in's float it is
         * in ({@code LuaScripts.CLOSE_UNDRAWN_FLOAT}), which it does only when that is what it
         * finds: a float its plug-in hid, one past {@code Grids}' limits. Every route
         * into an undrawn float ends at a redraw, so this one place covers them all. Reader thread.
         */
        private void sendFloatsIfChanged() {
            Optional<List<FloatWindow>> changed = grids.floatsIfChanged();
            int floatBefore = focusedFloat;
            focusedFloat = grids.focusedFloat(); // before the listeners are told: they ask for it (pluginFloat)
            changed.ifPresent(floats -> {
                floatingWindows = floats;
                events.floatingWindows(floats);
            });
            if (floatBefore != -1 && focusedFloat == -1 && VimModes.isTerminal(getMode())) {
                // A plug-in may close its terminal float with 'eventignore' set (fzf-lua does), and
                // Neovim then leaves Terminal mode without a ModeChanged. Read at the float's closing,
                // so that Eclipse does not show TERMINAL until the next key.
                submit("read the mode after a terminal float closed", Level.FINE, state::syncModeAndCursor);
            }
            Optional<Grids.UnseenCursor> unseen = grids.unseenCursor(); // the decision: util/Grids, GridsTest
            if (unseen.isEmpty()) {
                // Asked again once the cursor has been on a drawn grid: a float Neovim refused to
                // close (a changed buffer) and the user entered again takes the keys unseen again.
                unseenAsked = null;
            } else if (!unseen.get().equals(unseenAsked)) {
                Grids.UnseenCursor at = unseen.get();
                unseenAsked = at; // once for each: each redraw would ask again
                submit("close an undrawn floating window", Level.FINE,
                        () -> buffers.leavingFloat(LuaScripts.CLOSE_UNDRAWN_FLOAT,
                                List.of(String.valueOf(at.window()), Grids.PAST_LIMITS)));
            }
        }

        @Override
        public boolean wantsGridLines(int grid) {
            return grids.wantsLines(grid);
        }

        @Override
        public void onCommandWindow(int winid, String type) {
            grids.draw(winid);
            commandWindow = new CommandWindowView(true, type, null);
            events.commandWindow(commandWindow);
            grids.snapshotIfChanged().ifPresent(this::commandWindowDrawn); // when its grid came first
        }

        @Override
        public void onCommandWindowClosed() {
            grids.stopDrawing();
            commandWindowGrid = -1;
            commandWindow = CommandWindowView.CLOSED;
            events.commandWindow(commandWindow);
            submit("resize after the command-line window", Level.FINE, () -> {
                // nothing: submit runs a resize held while the window was open (gridPending)
            });
        }

        private void commandWindowDrawn(GridSnapshot grid) {
            CommandWindowView view = commandWindow;
            if (view.open()) {
                commandWindowGrid = grids.drawnGrid();
                commandWindow = new CommandWindowView(true, view.type(), grid);
                events.commandWindow(commandWindow);
            }
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return Rpc.await(future);
    }

    /**
     * Waits for the answer as long as Neovim is busy ({@link BusyWait}, which says for what). On another
     * thread than the input thread no longer than {@link #await}: a start reads the mode on the UI
     * thread, which must not hang with Neovim.
     */
    private <T> T awaitWhileBusy(CompletableFuture<T> call) throws Exception {
        return inputThread.isCurrent() ? busy.await(call) : await(call);
    }

    /**
     * {@link #awaitWhileBusy} for a script that writes Eclipse's text. A plug-in's handler that waits in the
     * middle of it, when Neovim is not busy, is not waited out: as the handler may be waiting for a key.
     *
     * @throws TimeoutException then; the text still arrives, later
     */
    private <T> T awaitWrite(CompletableFuture<T> write) throws Exception {
        try {
            return awaitWhileBusy(write);
        } catch (LateAnswerException e) {
            TimeoutException given = new TimeoutException("Eclipse's text is not in Neovim yet: a plug-in's handler waits");
            given.initCause(e);
            throw given;
        }
    }

    /** Gives {@link CommandRunner} the Neovim calls it needs. */
    private final class CommandRunnerNeovim implements CommandRunner.Neovim {
        @Override
        public void type(String keys) throws Exception {
            await(api.input(keys));
        }

        @Override
        public void awaitIdle(Duration timeout) throws Exception {
            api.execLua("return 0", List.of()).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        @Override
        public void normalWithoutMappings(String keys) throws Exception {
            await(api.execLua(LuaScripts.NORMAL_WITHOUT_MAPPINGS, List.of(keys)));
        }

        @Override
        public void syncBuffer() {
            syncBufferFromNeovim();
        }

        @Override
        public void syncModeAndCursor() {
            syncModeAndCursorFromNeovim();
        }
    }

    /** Gives {@link StateSync} the Neovim calls it needs. */
    private final class StateSyncNeovim implements StateSync.Neovim {
        @Override
        public Mode getMode() throws Exception {
            return awaitWhileBusy(api.getMode());
        }

        @Override
        public Object stateSnapshot(boolean statusLine, boolean folds) throws Exception {
            // Short timeout: see STATE_TIMEOUT_MS.
            return api.execLua(LuaScripts.STATE_SNAPSHOT, List.of(flag(statusLine), flag(folds)))
                    .get(STATE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }

        @Override
        public List<String> bufferLines() throws Exception {
            return getBufferLines();
        }
    }

    /** Gives {@link TypedCaret} the call to its Lua module. */
    private final class TypedCaretNeovim implements TypedCaret.Neovim {
        @Override
        public CursorPos place(int line1Based, int col0Based) throws Exception {
            Object cursor = await(api.execLua(LuaScripts.PLACE_TYPED_CARET,
                    List.of(attachedWindow().id(), line1Based, col0Based)));
            return cursor instanceof List<?> at && at.size() == 2 && at.get(0) instanceof Number line
                    && at.get(1) instanceof Number col ? new CursorPos(line.intValue(), col.intValue()) : null;
        }
    }

    /** Gives {@link KeyInput} the raw Neovim calls it makes itself. */
    private final class KeyInputNeovim implements KeyInput.Neovim {
        @Override
        public void type(String keys) throws Exception {
            await(api.input(keys));
        }

        @Override
        public boolean typeText(String text, int bufnr) throws Exception {
            return Boolean.TRUE.equals(await(api.execLua(LuaScripts.TYPE_TEXT, List.of(text, bufnr))));
        }

        @Override
        public boolean backOver(String text, int bufnr) throws Exception {
            return Boolean.TRUE.equals(await(api.execLua(LuaScripts.BACK_OVER, List.of(text, bufnr))));
        }

        @Override
        public void paste(String text, Consumer<Throwable> ended) throws Exception {
            CompletableFuture<Object> answer = api.execLua(LuaScripts.PASTE_IN_INSERT, List.of(text));
            answer.whenComplete((result, failure) -> ended.accept(failure));
            Object refusal = await(answer);
            if (refusal != null) {
                LOG.warning("A plug-in's vim.paste failed: " + refusal);
            }
        }

        @Override
        public void awaitWaitingForKey() throws Exception {
            awaitSafeState(false, false);
        }

        @Override
        public void awaitTypedTextTaken() throws Exception {
            awaitSafeState(true, false);
        }

        /** See {@link NeovimSession#awaitInsertLeaveHandlers}. */
        void awaitInsertLeaveHandlers() throws Exception {
            awaitSafeState(true, true);
        }

        /**
         * @param brieflyOnceTaken wait at most {@link #TAKEN_TEXT_WAIT_SEC} once Neovim has all fed text, and
         *                         ask every {@link #TYPED_TEXT_ASK_SEC} whether it has
         * @param afterInsert      wait in Normal mode too: the insert has ended
         */
        private void awaitSafeState(boolean brieflyOnceTaken, boolean afterInsert) throws Exception {
            int token = safeStateTokens.incrementAndGet();
            CompletableFuture<Void> safe = new CompletableFuture<>();
            safeStateWaits.put(token, safe); // before asking: the notice may come before the answer is read
            try {
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(Rpc.TIMEOUT_SEC);
                Object answer = askForSafeState(token, afterInsert, end);
                while (brieflyOnceTaken && "typed".equals(answer) && System.nanoTime() < end && !isSafeWithin(safe,
                        Math.min(TimeUnit.SECONDS.toNanos(TYPED_TEXT_ASK_SEC), end - System.nanoTime()))) {
                    answer = askForSafeState(token, afterInsert, end);
                }
                if (safe.isDone() || Boolean.FALSE.equals(answer)) {
                    return;
                }
                if (!brieflyOnceTaken) {
                    await(safe);
                } else if ("typed".equals(answer)) {
                    throw new TimeoutException("Neovim still has typed text to take");
                } else if (!isSafeWithin(safe, TimeUnit.SECONDS.toNanos(TAKEN_TEXT_WAIT_SEC))) {
                    LOG.fine("Neovim has the typed text, but a handler is still running");
                }
            } finally {
                safeStateWaits.remove(token);
            }
        }

        /** @param end when to give up ({@link System#nanoTime}), so that asking again does not make the wait longer */
        private Object askForSafeState(int token, boolean afterInsert, long end) throws Exception {
            return api.execLua(LuaScripts.SAFE_STATE_NOTICE, List.of(token, afterInsert))
                    .get(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS);
        }

        private boolean isSafeWithin(CompletableFuture<Void> safe, long nanos) throws Exception {
            try {
                safe.get(nanos, TimeUnit.NANOSECONDS);
                return true;
            } catch (TimeoutException e) {
                return false;
            }
        }

        @Override
        public void awaitKeysConsumed() throws Exception {
            await(api.execLua("return 0", List.of()));
        }

        @Override
        public KeyInput.Playback beginPlayback() {
            // Taken now: another editor may be attached by the time Neovim answers.
            Handle buffer = buffers.attached();
            int bufnr = buffers.attachedBufnr();
            playbacks.begin(bufnr);
            return () -> api.bufGetLines(buffer, 0, -1, false, lines -> deliverPlayback(bufnr, lines))
                    .whenComplete((done, failure) -> {
                        if (failure != null) {
                            playbacks.giveUp(bufnr);
                        }
                    });
        }

        @Override
        public void setCursor(int line1, int col0) throws Exception {
            NeovimSession.this.setCursor(line1, col0);
        }

        @Override
        public boolean insertKeyMapped(String key) throws Exception {
            return Boolean.TRUE.equals(await(api.execLua(LuaScripts.INSERT_KEY_MAPPED, List.of(key))));
        }

        @Override
        public void mouse(MouseInput event) throws Exception {
            await(api.execLua(LuaScripts.MOUSE, List.of("left", event.action().luaName(), event.modifiers(),
                    String.valueOf(event.line1()), String.valueOf(event.col0()))));
        }
    }
}
