// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Level;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BottomRows;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CommandWindowView;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand;

/**
 * The session's listeners, one {@link ListenerList} per kind of event: mode, buffer change, cursor,
 * visual selection, closed folds and IDE action. (Status bar and recording listeners are in {@link StatusTracker},
 * which also decides when those change.)
 *
 * <p>{@link StateSync} fires the first five through {@link StateSync.Listeners}; IDE actions come
 * straight from {@link NotificationBridge}. {@link NeovimSession}'s public {@code add...Listener} and
 * {@code remove...Listener} methods pass through to this class.
 *
 * <p>Listeners are called on a session thread (the input thread or an RPC thread) and must hop to
 * the UI thread themselves. A throwing listener is logged and does not stop the others.
 */
final class SessionEvents implements StateSync.Listeners {

    private final ListenerList<String> modeListeners = new ListenerList<>("mode", Level.FINE);
    private final ListenerList<BufferChange> bufferChangeListeners = new ListenerList<>("buffer change", Level.WARNING);
    private final ListenerList<CursorPos> cursorListeners = new ListenerList<>("cursor", Level.WARNING);
    private final ListenerList<VisualSelection> selectionListeners = new ListenerList<>("selection", Level.WARNING);
    private final ListenerList<Integer> followedSelectionListeners =
            new ListenerList<>("followed selection", Level.WARNING);
    private final ListenerList<FoldState> foldListeners = new ListenerList<>("folds", Level.WARNING);
    private final ListenerList<HandFolds.Command> foldCommandListeners = new ListenerList<>("fold command", Level.WARNING);
    private final ListenerList<Integer> linesPushedListeners = new ListenerList<>("lines pushed", Level.WARNING);
    private final ListenerList<IdeAction> ideActionListeners = new ListenerList<>("IDE action", Level.WARNING);
    private final ListenerList<HostCommand> hostCommandListeners = new ListenerList<>("host command", Level.WARNING);
    /** {@link ListenerList} holds consumers; these take no value, so each is wrapped once, here. */
    private final ListenerList<Void> inputHandledListeners = new ListenerList<>("input handled", Level.WARNING);
    private final java.util.Map<Runnable, Consumer<Void>> inputHandledWrappers = new java.util.concurrent.ConcurrentHashMap<>();
    private final ListenerList<GridSnapshot> pageGridListeners = new ListenerList<>("page grid", Level.WARNING);
    private final ListenerList<GridSnapshot> pageStatusListeners = new ListenerList<>("page status line", Level.WARNING);
    private final ListenerList<BottomRows> bottomRowsListeners = new ListenerList<>("bottom rows", Level.WARNING);
    private final ListenerList<Void> lineNumbersListeners = new ListenerList<>("line numbers", Level.WARNING);
    private final ListenerList<String> cmdlineTypeListeners = new ListenerList<>("command line", Level.WARNING);
    private final ListenerList<CommandWindowView> commandWindowListeners = new ListenerList<>("command-line window",
            Level.WARNING);
    private final ListenerList<List<FloatWindow>> floatingWindowListeners = new ListenerList<>("floating windows",
            Level.WARNING);
    private final ListenerList<ViewportPort.WrapChange> wrapListeners = new ListenerList<>("wrap", Level.WARNING);
    private final ListenerList<ViewportPort.TopLine> topLineListeners = new ListenerList<>("top line", Level.WARNING);
    private final ListenerList<SearchPort.Matches> searchListeners = new ListenerList<>("search matches", Level.WARNING);
    private final ListenerList<SearchPort.Highlights> highlightsListeners = new ListenerList<>("highlights", Level.WARNING);

    // ---- firing ----

    @Override
    public void mode(String mode) {
        modeListeners.fire(mode);
    }

    @Override
    public void cursor(CursorPos cursor) {
        cursorListeners.fire(cursor);
    }

    @Override
    public void selection(VisualSelection selection) {
        selectionListeners.fire(selection);
    }

    /** Neovim's selection followed Eclipse's (see {@link NeovimSession#addFollowedSelectionListener}). */
    void followedSelection(int cursorLine1Based) {
        followedSelectionListeners.fire(cursorLine1Based);
    }

    @Override
    public boolean bufferChange(BufferChange change) {
        return bufferChangeListeners.fire(change);
    }

    @Override
    public void folds(FoldState folds) {
        foldListeners.fire(folds);
    }

    /** A fold command typed in Neovim (see {@link FoldsPort#addFoldCommandListener}). */
    void foldCommand(HandFolds.Command command) {
        foldCommandListeners.fire(command);
    }

    /** A push of Eclipse's lines changed buffer {@code bufnr} (see {@link FoldsPort#addLinesPushedListener}). */
    void linesPushed(int bufnr) {
        linesPushedListeners.fire(bufnr);
    }

    /** A key mapped in Neovim asks the IDE to act (see {@link IdeAction}). */
    void ideAction(IdeAction action) {
        ideActionListeners.fire(action);
    }

    /** Neovim has handled a key or other queued work (see {@code NeovimSession#addInputHandledListener}). */
    void inputHandled() {
        inputHandledListeners.fire(null);
    }

    /** Neovim handed a command to Eclipse ({@code :Eclipse quit}; see {@link HostCommand}). */
    void hostCommand(HostCommand command) {
        hostCommandListeners.fire(command);
    }

    /** {@code :set wrap} or {@code :set nowrap} in Neovim (see {@link ViewportPort#addWrapListener}). */
    void wrap(ViewportPort.WrapChange change) {
        wrapListeners.fire(change);
    }

    /** The attached window's visible search matches changed (see {@link SearchPort#addSearchListener}). */
    void search(SearchPort.Matches matches) {
        searchListeners.fire(matches);
    }

    /** The attached window's highlights changed (see {@link SearchPort#addHighlightsListener}). */
    void highlights(SearchPort.Highlights highlights) {
        highlightsListeners.fire(highlights);
    }

    /** Neovim's window scrolled (see {@link ViewportPort#addTopLineListener}). */
    void topLine(ViewportPort.TopLine top) {
        topLineListeners.fire(top);
    }

    /** The floating windows to draw changed (see {@code Grids.floatsIfChanged}); an empty list: none is left. */
    void floatingWindows(List<FloatWindow> windows) {
        floatingWindowListeners.fire(windows);
    }

    /** The command-line window opened, was redrawn or closed (see {@code CommandWindowView}). */
    void commandWindow(CommandWindowView view) {
        commandWindowListeners.fire(view);
    }

    /** A command line opened, of type {@code ":"}, {@code "/"} ..., or closed ({@code ""}); Neovim draws it (ui2). */
    void cmdlineType(String type) {
        cmdlineTypeListeners.fire(type);
    }

    /** A page window's grid changed (one snapshot per page; each page editor takes its own window's). */
    void pageGrid(GridSnapshot grid) {
        pageGridListeners.fire(grid);
    }

    // ---- registration ----

    /** A page window's status line row changed (one row of the screen, or none: height 0; {@code util/Grids.pageStatusIfChanged}). */
    void pageStatus(GridSnapshot row) {
        pageStatusListeners.fire(row);
    }

    void addPageStatusListener(Consumer<GridSnapshot> listener) {
        pageStatusListeners.add(listener);
    }

    void removePageStatusListener(Consumer<GridSnapshot> listener) {
        pageStatusListeners.remove(listener);
    }

    /** The rows an editor keeps under its text changed ({@code NeovimSession.bottomRows}). */
    void bottomRows(BottomRows rows) {
        bottomRowsListeners.fire(rows);
    }

    void addBottomRowsListener(Consumer<BottomRows> listener) {
        bottomRowsListeners.add(listener);
    }

    void removeBottomRowsListener(Consumer<BottomRows> listener) {
        bottomRowsListeners.remove(listener);
    }

    /** What {@code NeovimSession.lineNumbers} answers, or which editor's window is which, may have changed. */
    void lineNumbers() {
        lineNumbersListeners.fire(null);
    }

    void addLineNumbersListener(Consumer<Void> listener) {
        lineNumbersListeners.add(listener);
    }

    void removeLineNumbersListener(Consumer<Void> listener) {
        lineNumbersListeners.remove(listener);
    }

    void addPageGridListener(Consumer<GridSnapshot> listener) {
        pageGridListeners.add(listener);
    }

    void removePageGridListener(Consumer<GridSnapshot> listener) {
        pageGridListeners.remove(listener);
    }

    void addModeListener(Consumer<String> listener) {
        modeListeners.add(listener);
    }

    void removeModeListener(Consumer<String> listener) {
        modeListeners.remove(listener);
    }

    void addBufferChangeListener(Consumer<BufferChange> listener) {
        bufferChangeListeners.add(listener);
    }

    void removeBufferChangeListener(Consumer<BufferChange> listener) {
        bufferChangeListeners.remove(listener);
    }

    void addCursorListener(Consumer<CursorPos> listener) {
        cursorListeners.add(listener);
    }

    void removeCursorListener(Consumer<CursorPos> listener) {
        cursorListeners.remove(listener);
    }

    void addSelectionListener(Consumer<VisualSelection> listener) {
        selectionListeners.add(listener);
    }

    void removeSelectionListener(Consumer<VisualSelection> listener) {
        selectionListeners.remove(listener);
    }

    void addFollowedSelectionListener(Consumer<Integer> listener) {
        followedSelectionListeners.add(listener);
    }

    void removeFollowedSelectionListener(Consumer<Integer> listener) {
        followedSelectionListeners.remove(listener);
    }

    void addFoldListener(Consumer<FoldState> listener) {
        foldListeners.add(listener);
    }

    void removeFoldListener(Consumer<FoldState> listener) {
        foldListeners.remove(listener);
    }

    void addFoldCommandListener(Consumer<HandFolds.Command> listener) {
        foldCommandListeners.add(listener);
    }

    void removeFoldCommandListener(Consumer<HandFolds.Command> listener) {
        foldCommandListeners.remove(listener);
    }

    void addLinesPushedListener(Consumer<Integer> listener) {
        linesPushedListeners.add(listener);
    }

    void removeLinesPushedListener(Consumer<Integer> listener) {
        linesPushedListeners.remove(listener);
    }

    void addIdeActionListener(Consumer<IdeAction> listener) {
        ideActionListeners.add(listener);
    }

    void removeIdeActionListener(Consumer<IdeAction> listener) {
        ideActionListeners.remove(listener);
    }

    /**
     * Adds a listener once: adding the same {@code Runnable} again does nothing.
     *
     * <p>Why idempotent: the wrapper map holds one wrapper per {@code Runnable}. If a second add put
     * the same wrapper into the list a second time, one remove would take the map entry and one
     * copy out of the list, and the other copy would run forever with no way to remove it (the
     * map no longer knows it). Example: an editor that adds its listener on attach and again on a
     * re-attach, then removes it once on close. {@code synchronized} keeps the map and the list in
     * step when two threads add or remove the same listener at once.
     */
    synchronized void addInputHandledListener(Runnable listener) {
        if (inputHandledWrappers.containsKey(listener)) {
            return;
        }
        Consumer<Void> wrapper = ignored -> listener.run();
        inputHandledWrappers.put(listener, wrapper);
        inputHandledListeners.add(wrapper);
    }

    synchronized void removeInputHandledListener(Runnable listener) {
        Consumer<Void> wrapper = inputHandledWrappers.remove(listener);
        if (wrapper != null) {
            inputHandledListeners.remove(wrapper);
        }
    }

    void addHostCommandListener(Consumer<HostCommand> listener) {
        hostCommandListeners.add(listener);
    }

    void removeHostCommandListener(Consumer<HostCommand> listener) {
        hostCommandListeners.remove(listener);
    }

    void addCmdlineTypeListener(Consumer<String> listener) {
        cmdlineTypeListeners.add(listener);
    }

    void removeCmdlineTypeListener(Consumer<String> listener) {
        cmdlineTypeListeners.remove(listener);
    }

    void addCommandWindowListener(Consumer<CommandWindowView> listener) {
        commandWindowListeners.add(listener);
    }

    void removeCommandWindowListener(Consumer<CommandWindowView> listener) {
        commandWindowListeners.remove(listener);
    }

    void addFloatingWindowListener(Consumer<List<FloatWindow>> listener) {
        floatingWindowListeners.add(listener);
    }

    void removeFloatingWindowListener(Consumer<List<FloatWindow>> listener) {
        floatingWindowListeners.remove(listener);
    }

    void addWrapListener(Consumer<ViewportPort.WrapChange> listener) {
        wrapListeners.add(listener);
    }

    void removeWrapListener(Consumer<ViewportPort.WrapChange> listener) {
        wrapListeners.remove(listener);
    }

    void addSearchListener(Consumer<SearchPort.Matches> listener) {
        searchListeners.add(listener);
    }

    void removeSearchListener(Consumer<SearchPort.Matches> listener) {
        searchListeners.remove(listener);
    }

    void addHighlightsListener(Consumer<SearchPort.Highlights> listener) {
        highlightsListeners.add(listener);
    }

    void removeHighlightsListener(Consumer<SearchPort.Highlights> listener) {
        highlightsListeners.remove(listener);
    }

    void addTopLineListener(Consumer<ViewportPort.TopLine> listener) {
        topLineListeners.add(listener);
    }

    void removeTopLineListener(Consumer<ViewportPort.TopLine> listener) {
        topLineListeners.remove(listener);
    }
}
