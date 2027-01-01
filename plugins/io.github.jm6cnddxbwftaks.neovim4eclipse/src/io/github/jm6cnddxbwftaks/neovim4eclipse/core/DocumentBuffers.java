// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.core.Rpc.await;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Handle;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.NeovimApi;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.NeovimConnectionClosedException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EnterDecision;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FilePaths;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PageBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.VimModes;

/**
 * The Neovim buffers that mirror Eclipse documents, the windows of the editors that show them, and
 * which buffer and window are <em>attached</em>.
 *
 * <h2>Buffers in Neovim</h2>
 * A Neovim buffer is the text of one file in memory, with its own undo history and marks. A
 * <em>window</em> shows one buffer at a time. Giving each
 * Eclipse document its own buffer (instead of reloading one buffer on every editor switch) keeps
 * undo history and marks per file, and lets Vim's own file jumps ({@code Ctrl-O} across files,
 * {@code 'A}, {@code :b}) work.
 *
 * <ul>
 *   <li>The <em>home</em> buffer is an unlisted scratch buffer, shown when no document is (at
 *       start-up, after the attached document's buffer was wiped). Should Neovim wipe it too, a new
 *       one takes its place ({@link #adoptHome}).</li>
 *   <li>The <em>attached</em> buffer is the one mirrored into the attached editor: buffer reads and
 *       writes go to it, and only its cursor positions reach Eclipse. Its line events go to the
 *       attached editor; those of the other document buffers to their own documents
 *       ({@link #documentOf}, {@link DocumentBufferPort}).</li>
 *   <li>When Neovim enters another buffer by itself, the enter handler decides: follow it (another
 *       open document, or a file Eclipse opens an editor for) or switch back (help, a scratch buffer).</li>
 * </ul>
 *
 * <h2>Windows</h2>
 * Each editor can have its own Neovim window ({@link EditorWindow}, docs/design/WINDOWS.md), alone in
 * a hidden tabpage, so that it keeps its own cursor, scroll position, folds and jump history between
 * editor switches. The <em>home window</em>, the one Neovim started with, shows the home buffer, and
 * the document of an editor shown without a window of its own ({@link #show(DocumentBuffer)}, as all
 * editors were before windows). The <em>attached window</em> is the one showing the attached buffer:
 * cursor reports and the state snapshot count only from it ({@link #isAttached(int, int)}), so two
 * editors on one file are told apart. The Neovim side is {@link LuaScripts#WINDOWS}; which token
 * holds which window is {@link EditorWindows}.
 *
 * <h2>The focus</h2>
 * A page shown from a window of this Neovim can have the focus while a text editor stays attached
 * ({@link #focusPage}, {@link #focusedPage}): Neovim's current window is then the page's. The
 * attached buffer and window keep their meaning, the document's; only the focus moved.
 *
 * <p>Methods that talk to Neovim block and must run on the session's input thread.
 */
final class DocumentBuffers {

    private static final Logger LOG = Logger.getLogger(DocumentBuffers.class.getName());

    /**
     * {@link LuaScripts#SHOW_WINDOW}'s answer, and {@link #showWindow}'s, for a buffer wiped in
     * Neovim: nothing was shown. Not a window id (those are 1000 and up) nor
     * {@link EditorWindow#UNKNOWN} (-1, a window closed in Neovim).
     */
    private static final int BUFFER_GONE = -2;

    private final NeovimApi api;
    /** Shared with the session's other long waits. */
    private final BusyWait busy;
    /**
     * The home buffer: the one made at start, until Neovim wipes it ({@link #adoptHome}). Volatile:
     * read on the RPC threads ({@link #isAttached(int)} through {@link #attachedBufnr}).
     */
    private volatile Handle home;
    /** The editor windows (Java side); the home window is not one of them. */
    private final EditorWindows windows = new EditorWindows();
    /**
     * The windows Neovim is still opening, each with the call that does, after a show gave up on it
     * ({@link LateAnswerException}): the editor's next show takes that window rather than open a
     * second one, and {@link #closeWindow} closes it should the editor go first. Input thread only.
     */
    private final Map<EditorWindow, CompletableFuture<Object>> opening = new HashMap<>();
    /**
     * The same for the buffers Neovim is still making, a plug-in's {@code BufNew} or {@code BufAdd}
     * handler waiting. Guarded by itself: a call that ends is looked up on the RPC reader's thread
     * ({@link #dropCreation}).
     */
    private final List<Making> creating = new ArrayList<>();
    /**
     * How often in a row an editor's show may be given up and still be done again: once for each step
     * a plug-in's handler can hold up (making the buffer, setting it up, opening the window, entering
     * it). A handler that waits and then fails every time would otherwise have it tried for ever.
     */
    static final int MOST_LATE_SHOWS = 4;
    /** Whether the last show was given up or failed: Neovim may be in another file. Input thread only. */
    private boolean lastShowFailed;
    /**
     * The home window's id; {@link EditorWindow#UNKNOWN} after the user closed it. Neovim opens a
     * new one by itself, at once ({@link LuaScripts#WINDOWS}' {@code M.home_closed}), and the next
     * show of it ({@link LuaScripts#SHOW_WINDOW} with -1) learns its id.
     */
    private volatile int homeWin;
    /** The window showing the attached buffer; {@link EditorWindow#UNKNOWN} after it was closed in Neovim. */
    private volatile int attachedWin;
    /** Changed on the input thread only; read from any thread. */
    private volatile Handle attached;
    private volatile int attachedBufnr;
    /** The document mirrored into the attached buffer; {@code null} for the home buffer. */
    private volatile DocumentBuffer attachedDocument;
    /** Buffers created by {@link #show}, by number. */
    private final Map<Integer, Handle> created = new ConcurrentHashMap<>();
    /** The documents mirrored into the buffers in {@link #created}, by number. */
    private final Map<Integer, DocumentBuffer> documents = new ConcurrentHashMap<>();
    /** Called with the number of a document buffer Neovim switched to by itself. */
    private volatile Consumer<Integer> enterHandler;
    /**
     * Called with the number and the file of a buffer without an editor that Neovim switched to by
     * itself ({@code gf}, {@code 'A}; {@link LuaScripts#PROJECT_FILES}), in a project or not.
     */
    private volatile BiConsumer<Integer, String> projectFileHandler;
    /**
     * Called with the document whose buffer Neovim deleted or wiped, or whose window it quit, by
     * itself, and that editor's window ({@code null}: none, or not known; {@link #onClosed}).
     */
    private volatile BiConsumer<DocumentBuffer, EditorWindow> closedHandler;
    /**
     * The buffer Neovim entered last ({@code BufEnter}), that is, its current buffer as far as the
     * notifications read so far tell. Written on the RPC thread, read from any thread.
     */
    private volatile int enteredBufnr;
    /**
     * Whether Neovim's move into {@link #enteredBufnr} is in the window's jump history (see the
     * {@code BufEnter} autocommand of {@link LuaScripts#SETUP}). Written before it, on the same thread.
     */
    private volatile boolean enteredByJump;
    /**
     * The window of a page that has the focus ({@link #focusPage}), or {@link EditorWindow#UNKNOWN}
     * while the attached window has it, as it always did before pages. Neovim's current window is
     * then the page's, and the attached document stays attached: its buffer and window are still
     * the ones its events count from ({@link #isAttached(int, int)}). Example: the messages page
     * has the focus over a.txt's editor; {@code BufEnter} in the page's window is the focus moving
     * there, not something to undo, and a cursor report from it is no caret of a.txt's.
     * Written on the input and RPC threads, read from any thread.
     */
    private volatile int focusedPage = EditorWindow.UNKNOWN;
    /**
     * The pages' windows ({@link #openPage}) that are still open, each with its page's buffer: a
     * command from one of them is no text editor's ({@code util/CommandOrigin}), and the window
     * never shows another buffer ({@code util/EnterDecision}). Example: {@code :q} typed in the
     * messages page just before the code took the focus back is dropped, not run on the code.
     */
    private final Map<Integer, Integer> pageWindows = new ConcurrentHashMap<>();
    /**
     * Whether Neovim's move into {@link #enteredBufnr} happened in a page's window ({@code gf} on a
     * path in the page): the editor it opens then takes its own window, and the page's window does
     * not travel. Written before {@link #enteredBufnr}'s handlers run, on the same thread.
     */
    private volatile boolean enteredFromPage;
    /** Told of a page window Neovim closed by itself ({@link #setPageClosedHandler}). */
    private volatile IntConsumer pageClosedHandler;

    /**
     * @param home    the home buffer, shown in the home window
     * @param homeWin the home window, as {@link LuaScripts#WINDOWS} returned it
     */
    DocumentBuffers(NeovimApi api, BusyWait busy, Handle home, int homeWin) {
        this.api = api;
        this.busy = busy;
        this.home = home;
        this.homeWin = homeWin;
        this.attachedWin = homeWin;
        this.attached = home;
        this.attachedBufnr = bufnr(home);
        this.enteredBufnr = attachedBufnr;
    }

    static int bufnr(Handle buffer) {
        return buffer.intId();
    }

    /** The buffer mirrored into the attached document (the home buffer when none is). */
    Handle attached() {
        return attached;
    }

    int attachedBufnr() {
        return attachedBufnr;
    }

    /** The window showing the attached buffer: an editor's own, or the home window. */
    int attachedWin() {
        return attachedWin;
    }

    /**
     * The focused page's window, or {@link EditorWindow#UNKNOWN} while the attached window has the
     * focus ({@link #focusPage}).
     */
    int focusedPage() {
        return focusedPage;
    }

    /**
     * Gives the focus to a page's window {@code win}: Neovim's current window becomes it, while
     * the attached document stays attached. The focus is set first, so the {@code BufEnter} the
     * switch causes is known as Eclipse's own ({@link #onEntered}), as {@link #show} sets the
     * attachment first. A window gone in Neovim is not entered, and the focus stays where it was.
     *
     * @return whether Neovim entered it
     */
    boolean focusPage(int win) throws Exception {
        if (!pageWindows.containsKey(win)) {
            LOG.fine(() -> "Window " + win + " is no page's: not focused as one");
            return false;
        }
        int before = focusedPage;
        focusedPage = win;
        boolean entered = false;
        try {
            Object answer = leavingFloat(LuaScripts.FOCUS_WINDOW, List.of(String.valueOf(win), String.valueOf(attachedWin)));
            entered = answer instanceof Number n && n.intValue() == win;
            return entered;
        } finally {
            if (!entered) {
                focusedPage = before; // refused or failed: the focus stays
            }
        }
    }

    /**
     * Called with a page's window when Neovim closed it by itself ({@code :bwipeout} of the page's
     * buffer, a plug-in closing windows): the page editor that showed it closes too, so that no key
     * typed into it goes to whatever window Neovim is in now.
     */
    void setPageClosedHandler(IntConsumer handler) {
        pageClosedHandler = handler;
    }

    /**
     * Opens a page's window on buffer {@code bufnr} ({@link LuaScripts#OPEN_PAGE_WINDOW}): alone in
     * a tabpage, not entered, quietly, with a page's options. Returns its id, or
     * {@link EditorWindow#UNKNOWN} when the buffer is gone. Give it the focus with {@link #focusPage}.
     */
    int openPage(int bufnr) throws Exception {
        Object answer = await(api.execLua(LuaScripts.OPEN_PAGE_WINDOW, List.of(String.valueOf(bufnr))));
        if (!(answer instanceof Number n) || n.intValue() < 1) {
            return EditorWindow.UNKNOWN;
        }
        pageWindows.put(n.intValue(), bufnr);
        return n.intValue();
    }

    /**
     * Shows {@code page}'s buffer in page window {@code win}, or in a new page window when
     * {@code win} is no open one ({@link LuaScripts#SHOW_PAGE_BUFFER}), with the topic's line at the
     * top. Returns the window, or {@link EditorWindow#UNKNOWN} when the buffer is gone.
     */
    int showPage(PageBuffer page, int win) throws Exception {
        int target = pageWindows.containsKey(win) ? win : EditorWindow.UNKNOWN;
        Object answer = await(api.execLua(LuaScripts.SHOW_PAGE_BUFFER, List.of(String.valueOf(target),
                String.valueOf(page.buffer()), String.valueOf(page.line()), page.title())));
        if (!(answer instanceof Number n) || n.intValue() < 1) {
            return EditorWindow.UNKNOWN;
        }
        pageWindows.put(n.intValue(), page.buffer());
        return n.intValue();
    }

    /**
     * Opens another page window like {@code win}, on its buffer and of its kind
     * ({@link LuaScripts#OPEN_PAGE_LIKE}): a {@code :split} of the page. Returns its id, or
     * {@link EditorWindow#UNKNOWN} when {@code win} is no page window.
     */
    int openPageLike(int win) throws Exception {
        if (!pageWindows.containsKey(win)) {
            return EditorWindow.UNKNOWN;
        }
        Object answer = await(api.execLua(LuaScripts.OPEN_PAGE_LIKE, List.of(String.valueOf(win))));
        if (!(answer instanceof List<?> pair) || pair.size() < 2 || !(pair.get(0) instanceof Number w)
                || !(pair.get(1) instanceof Number b) || w.intValue() < 1) {
            return EditorWindow.UNKNOWN;
        }
        pageWindows.put(w.intValue(), b.intValue());
        return w.intValue();
    }

    /**
     * Closes page window {@code win} (its editor closed), quietly ({@link LuaScripts#CLOSE_WINDOW}),
     * and when it had the focus gives the focus back to the attached window. The page's buffer stays
     * for the page's other windows (a split's other half) and the next {@code :messages}.
     */
    void closePage(int win) throws Exception {
        if (pageWindows.remove(win) == null) {
            return;
        }
        boolean focused = focusedPage == win;
        if (focused) {
            focusedPage = EditorWindow.UNKNOWN;
        }
        Object answer = leavingFloat(LuaScripts.CLOSE_WINDOW, List.of(String.valueOf(win), String.valueOf(attachedBufnr)));
        WithHome<Number> closed = WithHome.of("CLOSE_WINDOW", answer, Number.class);
        boolean attachedHome = attachedWin == homeWin;
        homeWin = closed.first().intValue();
        if (attachedHome) {
            attachedWin = homeWin;
        }
        adoptHome(closed.homeBuf());
        if (focused) {
            returnToAttached(); // the close left Neovim in the home window
        }
    }

    /** Puts the page's own buffer back into its window {@code win} ({@link LuaScripts#RESTORE_PAGE_WINDOW}). */
    void restorePage(int win) throws Exception {
        await(api.execLua(LuaScripts.RESTORE_PAGE_WINDOW, List.of(String.valueOf(win))));
    }

    /** Whether {@code win} is a page's window ({@link #openPage}, still open). */
    boolean isPageWindow(int win) {
        return pageWindows.containsKey(win);
    }

    /** Whether Neovim's last move into another buffer was in a page's window. */
    boolean enteredFromPage() {
        return enteredFromPage;
    }

    /** Gives the focus back to the attached window ({@link #returnToAttached}); a page loses it. */
    void focusAttached() throws Exception {
        focusedPage = EditorWindow.UNKNOWN;
        returnToAttached();
    }

    /** The editor windows of this session. */
    EditorWindows windows() {
        return windows;
    }

    /**
     * The buffer Neovim entered last. When it differs from a buffer the enter handler was called
     * with, Neovim has moved on since: {@code :bufdo}, {@code :argdo} and {@code :cdo} enter every
     * buffer in turn, and only the last one is worth following.
     */
    int enteredBufnr() {
        return enteredBufnr;
    }

    /** Whether the move into {@link #enteredBufnr()} is in Neovim's jump history. */
    boolean enteredByJump() {
        return enteredByJump;
    }

    /** The document mirrored into the attached buffer, or {@code null} when the home buffer is attached. */
    DocumentBuffer attachedDocument() {
        return attachedDocument;
    }

    /**
     * Whether an event for {@code bufnr} concerns the attached document. Events whose buffer is
     * unknown are accepted, as they always were before buffers were per document.
     */
    boolean isAttached(int bufnr) {
        return bufnr == NotificationBridge.UNKNOWN_BUFFER || bufnr == attachedBufnr;
    }

    /**
     * Whether a cursor report or a snapshot from window {@code winid} on buffer {@code bufnr} is the
     * attached editor's: both must match ({@link EditorWindow#UNKNOWN} and
     * {@link NotificationBridge#UNKNOWN_BUFFER} match anything). Example: two editors on one file,
     * windows 1001 and 1002; with the first attached, a cursor report from 1002 (a script ran there)
     * is not its caret. And after {@code Ctrl-O} into another file the window matches but the buffer
     * does not.
     */
    boolean isAttached(int winid, int bufnr) {
        return (winid == EditorWindow.UNKNOWN || winid == attachedWin) && isAttached(bufnr);
    }

    /** Whether {@code buffer} was created by this registry and still exists. */
    boolean owns(DocumentBuffer buffer) {
        return buffer.owner == this && buffer.bufnr > 0;
    }

    /**
     * The document mirrored into buffer {@code bufnr}, or {@code null} for any other buffer (the
     * home buffer, help, a buffer the user made with {@code :enew}, one already wiped).
     */
    DocumentBuffer documentOf(int bufnr) {
        return documents.get(bufnr);
    }

    /** Neovim's handle on a document's buffer, or {@code null} while it does not exist in this session. */
    Handle handleOf(DocumentBuffer buffer) {
        return owns(buffer) ? created.get(buffer.bufnr) : null;
    }

    /**
     * Makes {@code buffer} the attached buffer and Neovim's current one, in the home window, creating
     * the buffer on first use (an editor without a window of its own).
     */
    void show(DocumentBuffer buffer) throws Exception {
        show(buffer, null, "", false);
    }

    /**
     * Makes {@code buffer} the attached buffer and {@code window} the attached window, Neovim's
     * current one, creating either on first use (and again after Restart Neovim, or after the window
     * was closed in Neovim: the safety net). A buffer wiped in Neovim without the safety net's
     * notice (a plug-in's {@code :noautocmd bwipeout}) is made anew too, for the document's push to fill.
     *
     * <p>Waits as long as Neovim is busy ({@link #awaitShown}), since the keys behind it are meant for
     * this window.
     *
     * @param window the editor's window, or {@code null} for the home window
     * @param folder the folder for {@code :lcd} when the window is opened ({@link LuaScripts#OPEN_WINDOW}),
     *               normally the editor's project; {@code null} or "" for a document with no folder
     *               of its own (an untitled one): see {@link #folderOfNewWindow}
     * @param keepExMode whether Ex mode stays open when its lines run in this window
     *               ({@link LuaScripts#SHOW_WINDOW}): only when the editor draws Ex mode's window
     * @throws LateAnswerException when a handler of a plug-in's, run by the show, waits in Neovim's own
     *                             loop: show again once its call is over. After
     *                             {@link #MOST_LATE_SHOWS} in a row an {@link IllegalStateException}
     * @throws Exception           when it failed for another reason: Neovim is in the home window then
     *                             ({@link #goHomeAfter})
     */
    void show(DocumentBuffer buffer, EditorWindow window, String folder, boolean keepExMode) throws Exception {
        lastShowFailed = true; // until it is done
        try {
            showOrMakeAnew(buffer, window, folder, keepExMode);
        } catch (LateAnswerException e) {
            if (window != null && !e.isFor(window.lateCall)) { // the same call: a second visit during one wait
                window.lateShows++;
                window.lateCall = e.call();
            }
            if (window != null && window.lateShows > MOST_LATE_SHOWS) {
                window.lateShows = 0; // the user's next visit to the editor tries again
                IllegalStateException givenUp = new IllegalStateException("A Neovim plug-in held up the show of "
                        + buffer.name + " " + MOST_LATE_SHOWS + " times; not tried again until the editor is activated", e);
                goHomeAfter(givenUp);
                throw givenUp;
            }
            throw e;
        } catch (Exception e) {
            goHomeAfter(e);
            throw e;
        }
        lastShowFailed = false;
        if (window != null) {
            window.lateShows = 0;
            window.lateCall = null;
        }
    }

    /**
     * A show failed for good: Neovim goes to the home window, on the empty home buffer. It would otherwise stay
     * in the file shown before, while the user looks at the new one, and an {@code x} would delete a character
     * there, unseen. In the home buffer the keys change no file. The next show, when the user comes back to an editor,
     * leaves it again. Example: a plug-in's {@code TabNew} handler runs {@code :tabclose}, so that no window of a
     * new editor's stays.
     */
    private void goHomeAfter(Exception failure) {
        if (connectionClosed(failure)) {
            return;
        }
        attachHome();
        attachedWin = homeWin;
        try {
            returnToAttached();
        } catch (Exception e) {
            failure.addSuppressed(e);
        }
    }

    /**
     * Whether Neovim is where the last show was to take it. {@code false} once it was given up or
     * failed: keys Neovim holds for the file shown would be typed into the one before. Input thread.
     */
    boolean isWhereShown() {
        return !lastShowFailed;
    }

    private void showOrMakeAnew(DocumentBuffer buffer, EditorWindow window, String folder, boolean keepExMode)
            throws Exception {
        focusedPage = EditorWindow.UNKNOWN; // an editor shown takes the focus from any page
        if (showOnce(buffer, window, folder, keepExMode) != BUFFER_GONE) {
            return;
        }
        // Wiped in Neovim, and no BufWipeout notice closed the editor (yet): a plug-in's
        // :noautocmd bwipeout, which sends none, or an ordinary :bwipeout whose notice the UI thread
        // has not acted on yet. Forget the buffer and make it anew, as a window closed in Neovim is
        // opened anew; the document's push then fills it. In the second case the editor closes all
        // the same: the notice was read before the answer that found the buffer gone, and named
        // this document then (onClosed), so its new number does not hide it. Until then, and if the
        // user keeps the editor (Cancel when asked about unsaved changes), the new buffer serves it.
        LOG.fine(() -> "Buffer " + buffer.bufnr + " (" + buffer.name + ") was wiped in Neovim; made anew");
        forget(buffer.bufnr);
        if (showOnce(buffer, window, folder, keepExMode) == BUFFER_GONE) {
            throw new IllegalStateException("Buffer " + buffer.bufnr + " (" + buffer.name
                    + ") was wiped in Neovim as soon as it was made");
        }
    }

    /**
     * The document's buffer in this Neovim, made on first use, without showing it: Neovim knows the
     * file as a document's from then on, and neither reads nor writes it itself. Without the document's
     * text at first ({@link DocumentBuffer#isLoaded}). Input thread.
     *
     * @throws LateAnswerException as {@link #show(DocumentBuffer, EditorWindow, String, boolean)} does; the next
     *                             call takes the buffer this one began to make
     */
    Handle open(DocumentBuffer buffer) throws Exception {
        Handle target = owns(buffer) ? created.get(buffer.bufnr) : null;
        if (target == null) {
            Created made = create(buffer);
            target = made.handle();
            buffer.reopened = made.reused();
            buffer.changedText = made.changed();
            buffer.changedElsewhere = made.stale();
            buffer.bufnr = bufnr(target);
            buffer.owner = this;
            buffer.loaded = false;
            buffer.markOutOfSync();
            documents.put(buffer.bufnr, buffer);
        }
        return target;
    }

    /**
     * One try of {@link #show(DocumentBuffer, EditorWindow, String, boolean)}: returns the window shown, or
     * {@link #BUFFER_GONE} when the buffer this session made for {@code buffer} was wiped in Neovim,
     * and nothing was shown. When SHOW_WINDOW found it gone, the attachment already names it (set
     * before the switch); when OPEN_WINDOW did, before any window was given, nothing was attached.
     */
    private int showOnce(DocumentBuffer buffer, EditorWindow window, String folder, boolean keepExMode) throws Exception {
        Handle target = open(buffer);
        // The window attached before, whose folder a new untitled window inherits (folderOfNewWindow).
        int before = attachedWin;
        int win = window == null ? homeWin : windowFor(window, target, folder, before);
        if (win == BUFFER_GONE) {
            return BUFFER_GONE; // nothing attached yet: the caller makes the buffer anew
        }
        // Attach first: the BufEnter this switch causes is then recognized as Eclipse's own.
        attached = target;
        attachedBufnr = buffer.bufnr;
        attachedDocument = buffer;
        attachedWin = win;
        int shown = showWindow(win, buffer.bufnr, keepExMode);
        if (shown == EditorWindow.UNKNOWN && window != null) {
            // Closed in Neovim since (the WinClosed notice may still be on its way): a new one.
            // SHOW_WINDOW did nothing, so the current window is still the one attached before.
            windows.forget(window);
            win = windowFor(window, target, folder, before);
            if (win == BUFFER_GONE) {
                return BUFFER_GONE;
            }
            attachedWin = win;
            shown = showWindow(win, buffer.bufnr, keepExMode);
        }
        if (shown != BUFFER_GONE) {
            attachedWin = shown;
        }
        return shown;
    }

    /**
     * The editor's window, opened in a new tabpage on {@code buffer} if it has none in this session;
     * {@link #BUFFER_GONE}, no window opened, when that buffer was wiped in Neovim. Example: a
     * document's second editor is shown for the first time after a plug-in's
     * {@code :noautocmd bwipeout} of its buffer; {@link #show(DocumentBuffer, EditorWindow, String, boolean)}
     * then makes the buffer anew and opens the window on that.
     *
     * @param before the window attached before this show (see {@link #folderOfNewWindow})
     */
    private int windowFor(EditorWindow window, Handle buffer, String folder, int before) throws Exception {
        if (windows.owns(window)) {
            return window.winid;
        }
        CompletableFuture<Object> kept = opening.remove(window);
        CompletableFuture<Object> call = kept != null && !kept.isCompletedExceptionally() ? kept
                : api.execLua(LuaScripts.OPEN_WINDOW,
                        List.of(String.valueOf(bufnr(buffer)), folderOfNewWindow(folder, before)));
        Object answer;
        try {
            answer = awaitShown(call);
        } catch (LateAnswerException e) {
            opening.put(window, call); // the next show takes it
            throw e;
        }
        if (!(answer instanceof Number id)) {
            throw new IllegalStateException("Unexpected answer opening a window: " + answer);
        }
        if (id.intValue() == BUFFER_GONE) {
            return BUFFER_GONE;
        }
        windows.add(window, id.intValue());
        LOG.fine(() -> "Opened window " + id + " on buffer " + bufnr(buffer));
        return id.intValue();
    }

    /**
     * Waits for a step of a show: as long as Neovim is busy ({@link BusyWait}), not only for
     * {@link Rpc#TIMEOUT_SEC}. Were the show given up, the keys typed in the new editor would go to the
     * window Neovim is in, the previous editor's, and change that file out of sight.
     */
    private <T> T awaitShown(CompletableFuture<T> step) throws Exception {
        return busy.await(step);
    }

    /**
     * The folder a new window is given (docs/design/WINDOWS.md, "Working folder per window"):
     * {@code folder} when there is one; else "" (keep the folder it copies, as a Vim window inherits
     * it) when the current window is another editor's, the editor attached just before; else, with
     * no editor before it, the user's home folder. Example: working in {@code app/src/Main.java},
     * open an untitled document: {@code :pwd} there shows {@code app}, and {@code :w notes.txt}
     * writes {@code app/notes.txt}.
     *
     * @param before the window attached before (and still Neovim's current one): an editor's
     *               window, or the home window
     */
    private String folderOfNewWindow(String folder, int before) {
        if (folder != null && !folder.isEmpty()) {
            return folder;
        }
        return windows.of(before) != null ? "" : System.getProperty("user.home", "");
    }

    /**
     * Runs {@code script}, one that can take Neovim out of a plug-in's float, in two steps: first
     * an insert begun in the float ends while Neovim is still in it
     * ({@link LuaScripts#END_FLOAT_INSERT}), then the script moves or closes. The one way every
     * route of Eclipse's leaves a float: a click, the keyboard going to another part, showing or
     * closing an editor or a page. Ended from the window Neovim lands in, an insert that has only
     * auto-indented would strip the white space at that window's cursor, a line of the document.
     * Two calls because {@code :stopinsert} takes effect only once the running call is over, when
     * Neovim is back in the insert's own loop. That is not always before it reads the next call:
     * under load Neovim can take both calls in one batch, and the move then runs with the insert
     * still on, which ends in the editor's window. So when the first step stopped an insert, the second is sent only once
     * Neovim reports a mode with no insert going on ({@link #awaitInsertEnded}), read from
     * Neovim at that moment. Input thread.
     *
     * <p>The first step is sent the script's route ({@link LuaScripts#FLOAT_EXITS}) and arguments,
     * so that it ends an insert only where the script will leave the float: a background editor
     * closing leaves the user's Telescope prompt in its insert.
     *
     * <p>A first step that fails (Neovim busy past {@link Rpc#await}'s limit, a script error) is
     * logged, and the script is sent all the same: the caller has already forgotten what it
     * closes (a page's window, say), and Neovim would leave the float, only with the insert ended
     * in the window it lands in, as before the two steps.
     *
     * @return the script's answer
     * @throws IllegalArgumentException for a script that is not in {@link LuaScripts#FLOAT_EXITS}
     */
    Object leavingFloat(String script, List<?> args) throws Exception {
        return await(sendLeavingFloat(script, args));
    }

    /** {@link #leavingFloat} without the wait for the script's own answer, for a caller that waits its own way. */
    private CompletableFuture<Object> sendLeavingFloat(String script, List<?> args) {
        String route = LuaScripts.FLOAT_EXITS.get(script);
        if (route == null) {
            throw new IllegalArgumentException("Not a script that leaves a float: " + script.lines().findFirst().orElse(""));
        }
        List<Object> first = new ArrayList<>(args.size() + 1);
        first.add(route);
        first.addAll(args);
        try {
            if (Boolean.TRUE.equals(await(api.execLua(LuaScripts.END_FLOAT_INSERT, first)))) {
                awaitInsertEnded();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // kept: the script below is still sent, its wait ends at once
            LOG.fine("Interrupted while ending a float's insert; leaving the float all the same");
        } catch (Exception e) {
            LOG.log(Level.FINE, "Could not end a float's insert first; leaving the float all the same", e);
        }
        return api.execLua(script, args);
    }

    /**
     * Returns once Neovim reports a mode in which no insert goes on
     * ({@link VimModes#insertGoesOn}), after the first step of {@link #leavingFloat} ran
     * {@code :stopinsert} in the float. {@code nvim_get_mode} is answered at once, even while
     * Neovim is busy, and reports the mode as it is: Insert until the insert's own loop has seen
     * the {@code :stopinsert} and ended it, in the float. Example: {@code o} in a float, a click
     * on the text: {@code i} once or twice, then {@code n}, and only then the move.
     *
     * <p>At most {@link Rpc#TIMEOUT_SEC}: then it gives up with a message in the log, and the
     * caller leaves the float all the same, as when the first step fails. A short pause between
     * the questions, as each one is a round trip Neovim answers at once.
     */
    private void awaitInsertEnded() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Rpc.TIMEOUT_SEC);
        while (VimModes.insertGoesOn(await(api.getMode()).mode())) {
            if (System.nanoTime() - deadline > 0) {
                LOG.info("A float's insert had not ended after :stopinsert; "
                        + "leaving the float all the same");
                return;
            }
            Thread.sleep(1);
        }
    }

    /**
     * Enters window {@code win} showing buffer {@code bufnr} ({@link LuaScripts#SHOW_WINDOW}), and
     * returns the window shown: for the home window its (perhaps new) id, which is remembered; for
     * an editor window {@link EditorWindow#UNKNOWN} when it was closed in Neovim; and
     * {@link #BUFFER_GONE}, nothing shown, when the buffer was wiped in Neovim.
     *
     * @param keepExMode see {@link #show(DocumentBuffer, EditorWindow, String, boolean)}
     */
    private int showWindow(int win, int bufnr, boolean keepExMode) throws Exception {
        boolean toHome = win == EditorWindow.UNKNOWN || win == homeWin;
        Object answer = awaitShown(sendLeavingFloat(LuaScripts.SHOW_WINDOW,
                List.of(String.valueOf(toHome ? -1 : win), String.valueOf(bufnr), keepExMode ? "1" : "0")));
        if (answer instanceof Number n && n.intValue() == BUFFER_GONE) {
            return BUFFER_GONE;
        }
        int shown = answer instanceof Number id && id.intValue() > 0 ? id.intValue() : EditorWindow.UNKNOWN;
        if (toHome && shown != EditorWindow.UNKNOWN) {
            homeWin = shown;
        }
        return shown;
    }

    /**
     * Closes an editor's window and its tabpage (its editor closed). The buffer stays, for the
     * document's other editors; {@link #close(DocumentBuffer)} wipes it after the last one. When it
     * was the attached window, the home buffer in the home window is attached until Eclipse shows the
     * next editor. One Neovim wiped is made anew there (CLOSE_WINDOW answers its number with the home
     * window's), and attached ({@link #adoptHome}). Example: a plug-in ran {@code :bwipeout 2}, then
     * the active editor closes: the home window shows the new home buffer 9, and keys typed before
     * the next editor's show go to 9, not to another document's buffer.
     *
     * <p>A window Neovim is still opening ({@link #opening}) is closed when that is over, without a
     * wait: it was never entered, so there is no float to leave and nothing to attach instead.
     */
    void closeWindow(EditorWindow window) throws Exception {
        dropOpening(window);
        if (!windows.owns(window)) {
            return;
        }
        int win = window.winid;
        windows.forget(window);
        if (attachedWin == win) {
            attachHome(); // first, without a call: should the close fail, the closed editor is not attached
            attachedWin = homeWin;
        }
        Object answer = leavingFloat(LuaScripts.CLOSE_WINDOW,
                List.of(String.valueOf(win), String.valueOf(attachedBufnr)));
        WithHome<Number> closed;
        try {
            closed = WithHome.of("CLOSE_WINDOW", answer, Number.class);
        } catch (IllegalStateException e) {
            // The session logs a failed window close at FINE only (normal once Neovim is gone); a
            // wrong answer means a stale or broken script, which should show in the Error Log.
            LOG.log(Level.WARNING, e.getMessage(), e);
            throw e;
        }
        boolean attachedHome = attachedWin == homeWin;
        homeWin = closed.first().intValue();
        if (attachedHome) {
            attachedWin = homeWin;
        }
        adoptHome(closed.homeBuf());
    }

    /** Closes the window Neovim is still opening for {@code window}, if any, once it is open. Does not wait. */
    private void dropOpening(EditorWindow window) {
        CompletableFuture<Object> late = opening.remove(window);
        if (late != null) {
            late.thenAccept(answer -> {
                if (answer instanceof Number id && id.intValue() > 0) {
                    api.execLua(LuaScripts.CLOSE_WINDOW, List.of(String.valueOf(id), String.valueOf(attachedBufnr)));
                }
            });
        }
    }

    /**
     * A buffer Neovim is still making, under {@code name} ("" for none), after the show of
     * {@code document} gave up on it. {@code dropped}: that document needs it no more.
     */
    private static final class Making {
        final DocumentBuffer document;
        final String name;
        final CompletableFuture<Object> call;
        boolean dropped;

        Making(DocumentBuffer document, String name, CompletableFuture<Object> call) {
            this.document = document;
            this.name = name;
            this.call = call;
        }
    }

    /**
     * The call that makes {@code document}'s buffer, under {@code name}: the one a show given up left
     * behind, else a new one. Made twice, the file's buffer would be an unnamed one, since the first
     * has the name. So a file closed and opened again while the first call goes on takes that over
     * ({@code dropped}), though it is another document by then, and may be spelled another way
     * ({@code A.TXT} on Windows), which {@code bufexists()} would find too.
     */
    private CompletableFuture<Object> creationOf(DocumentBuffer document, String name) {
        synchronized (creating) {
            for (Making making : creating) {
                boolean mine = making.document == document && making.name.equals(name);
                if (mine || making.dropped && !name.isEmpty() && !making.name.isEmpty()
                        && FilePaths.same(making.name, name, FilePaths.Platform.current())) {
                    creating.remove(making); // from here on no dropCreation closes it
                    if (making.call.isCompletedExceptionally()) {
                        break; // made nothing
                    }
                    return making.call;
                }
            }
        }
        // The file's buffer, as :e names one, kept from an earlier editor (same number, marks) or new;
        // left unnamed if another document's buffer has the name, or without one (an untitled editor).
        return api.execLua(LuaScripts.CREATE_DOCUMENT_BUFFER, List.of(name));
    }

    /**
     * {@code buffer}'s editor closed, or its document was renamed, while Neovim is still making the
     * buffer: it is closed once it is made, unless an editor on the same file has taken it by then
     * ({@link #creationOf}). Left as it is, it would keep the file's name, and the file's next editor
     * would get an unnamed buffer. Does not wait. The close is sent under the lock: a show that finds
     * the entry gone then asks for its buffer after the close, not between the two.
     */
    private void dropCreation(DocumentBuffer buffer) {
        List<Making> dropped;
        synchronized (creating) {
            dropped = creating.stream().filter(making -> making.document == buffer && !making.dropped).toList();
            dropped.forEach(making -> making.dropped = true);
        }
        dropped.forEach(making -> making.call.whenComplete((answer, failure) -> {
            synchronized (creating) {
                if (!creating.remove(making) || failure != null) {
                    return; // taken, or nothing made
                }
                Created made = createdFrom(answer, making.name);
                if (made.named()) {
                    api.execLua(LuaScripts.CLOSE_DOCUMENT_BUFFER, List.of(String.valueOf(bufnr(made.handle()))));
                } else {
                    api.bufDelete(made.handle(), true, false);
                }
            }
        }));
    }

    /**
     * The Neovim half of a window travelling on {@code Ctrl-O} across files (docs/design/WINDOWS.md,
     * E2): {@code mover}'s window jumped into the buffer {@code other}'s editor shows. {@code other}'s
     * window is quietly given {@code leftBehind} and its cursor ({@link LuaScripts#TRAVEL_WINDOW}),
     * and the two tokens swap windows ({@link EditorWindows#swap}). Example: editor A (window 1001,
     * a.txt) runs {@code :b b.txt}; editor B holds 1002 on b.txt. After the travel B holds 1001, which
     * shows b.txt and keeps the whole jump history, and A holds 1002, now on a.txt at A's cursor.
     * Eclipse then activates B's editor, whose show finds its window current already. When
     * {@code other} has no window yet (B was never attached in this session), it simply takes
     * {@code mover}'s, and {@code mover} gets a new one at its next show.
     *
     * @param line1 the 1-based line of {@code mover}'s cursor in {@code leftBehind} before the jump
     * @param col0  its 0-based byte column
     */
    void travel(EditorWindow mover, EditorWindow other, DocumentBuffer leftBehind, int line1, int col0)
            throws Exception {
        Handle back = handleOf(leftBehind);
        if (!windows.owns(mover) || back == null) {
            throw new IllegalStateException("travel needs an open window and buffer: " + mover + ", " + leftBehind.name);
        }
        int moverWin = mover.winid;
        if (!windows.owns(other)) {
            dropOpening(other); // it gets mover's window instead
            windows.transfer(mover, other);
            if (attachedWin == moverWin) {
                // The attached editor has no window now: should the attach of other's editor fail,
                // returnToAttached shows the attached buffer in the home window, not in other's.
                attachedWin = homeWin;
            }
            return;
        }
        await(api.execLua(LuaScripts.TRAVEL_WINDOW, List.of(String.valueOf(other.winid),
                String.valueOf(bufnr(back)), String.valueOf(line1), String.valueOf(col0))));
        windows.swap(mover, other);
        // The attached buffer (leftBehind, until Eclipse attaches other's editor) is now in mover's
        // new window. Should that attach fail, returnToAttached then puts it back there, and not
        // into the window other's editor now holds.
        if (attachedWin == moverWin) {
            attachedWin = mover.winid;
        }
    }

    /**
     * Neovim closed window {@code winid} by itself ({@code :tabclose}; the safety net of
     * {@link LuaScripts#WINDOWS}). Its editor gets a new window at its next show. When it was the
     * attached window, events count from no window until Eclipse returns to the attached buffer
     * (Neovim has entered some other window, whose {@code BufEnter} asks for that).
     */
    void onWindowClosed(int winid) {
        EditorWindow window = windows.forget(winid);
        LOG.fine(() -> "Neovim closed window " + winid + (window == null ? "" : ", an editor's"));
        if (winid == homeWin) {
            homeWin = EditorWindow.UNKNOWN;
        }
        if (winid == attachedWin) {
            attachedWin = EditorWindow.UNKNOWN;
        }
        if (winid == focusedPage) {
            focusedPage = EditorWindow.UNKNOWN; // Neovim enters another window, whose BufEnter decides
        }
        IntConsumer pageClosed = pageClosedHandler;
        if (pageWindows.remove(winid) != null && pageClosed != null) {
            pageClosed.accept(winid);
        }
    }

    /**
     * A document's buffer: new, or the file's buffer kept from a closed editor ({@code reused}).
     * {@code named}: it has the document's name (a buffer of {@link LuaScripts#CREATE_DOCUMENT_BUFFER}
     * that took it), rather than being an unnamed scratch buffer. {@code changed}: its lines when
     * Neovim had changed it before any editor showed the file, else {@code null}; {@code stale}: it had,
     * and another program the file too.
     */
    private record Created(Handle handle, boolean reused, boolean named, List<String> changed, boolean stale) {
    }

    private Created create(DocumentBuffer document) throws Exception {
        String name = document.name;
        // Listed, so :ls and :b see it. Scratch: no swap file, and no filetype detection runs. Its
        // buftype=nofile is then changed to acwrite, so that a write asks Eclipse to save
        // (LuaScripts.DOCUMENT_BUFFER): Neovim never writes the file itself.
        CompletableFuture<Object> call = creationOf(document, name);
        Created made;
        try {
            made = createdFrom(awaitShown(call), name);
        } catch (LateAnswerException e) {
            synchronized (creating) {
                creating.add(new Making(document, name, call)); // the next show takes it
            }
            throw e;
        }
        Handle buffer = made.handle();
        try {
            awaitShown(api.execLua(LuaScripts.DOCUMENT_BUFFER, List.of(String.valueOf(bufnr(buffer)))));
            // nvim_buf_attach: Neovim now sends nvim_buf_lines_event for this buffer. No initial
            // full-buffer event (false): the document is pushed into the buffer instead.
            awaitShown(api.bufAttach(buffer, false));
        } catch (Exception e) {
            undoCreate(made, e);
            throw e;
        }
        created.put(bufnr(buffer), buffer);
        return made;
    }

    /**
     * Takes back a buffer that {@link #create} made but could not finish (its
     * {@link LuaScripts#DOCUMENT_BUFFER} or {@code nvim_buf_attach} failed or timed out), best
     * effort.
     *
     * <p>Why: the buffer exists in Neovim, listed, but never entered {@link #created}, so the
     * document's next show would make another. A named one would even keep the file's name with
     * {@code buftype=nofile}, and {@link LuaScripts#CREATE_DOCUMENT_BUFFER} would then leave every
     * later buffer of that file unnamed ({@code :ls} shows the file twice, {@code :e} of it opens
     * the wrong one). So a named buffer is closed as a closed editor's is
     * ({@link LuaScripts#CLOSE_DOCUMENT_BUFFER}: unloaded, unlisted, plain {@code buftype}), which the
     * next show reuses, with its marks; an unnamed scratch buffer, which nothing could reuse, is
     * wiped. If that fails as well (Neovim hangs), it is logged and added to the first failure.
     */
    private void undoCreate(Created made, Exception cause) {
        Handle buffer = made.handle();
        try {
            if (made.named()) {
                await(api.execLua(LuaScripts.CLOSE_DOCUMENT_BUFFER, List.of(String.valueOf(bufnr(buffer)))));
            } else {
                await(api.bufDelete(buffer, true, false));
            }
            LOG.fine(() -> "Took back buffer " + bufnr(buffer) + ", whose setup failed: " + cause);
        } catch (Exception e) {
            cause.addSuppressed(e);
            LOG.warning(() -> "Buffer " + bufnr(buffer) + " could not be set up nor taken back; it may"
                    + " stay listed in Neovim (:ls) without an editor: " + e);
        }
    }

    /** What {@link #create}'s first call made: {@link LuaScripts#CREATE_DOCUMENT_BUFFER}'s answer for {@code name}. */
    private static Created createdFrom(Object result, String name) {
        if (!(result instanceof List<?> answer) || answer.size() < 3 || !(answer.get(0) instanceof Number bufnr)) {
            throw new IllegalStateException("Unexpected answer creating the buffer for " + name + ": " + result);
        }
        boolean named = Boolean.TRUE.equals(answer.get(1));
        if (!named && !name.isEmpty()) {
            LOG.fine(() -> "Buffer name already in use, left unnamed: " + name);
        }
        boolean reused = Boolean.TRUE.equals(answer.get(2));
        if (reused) {
            LOG.fine(() -> "Reusing the buffer kept from a closed editor of " + name + ": " + bufnr);
        }
        List<String> changed = answer.size() > 3 && answer.get(3) instanceof List<?> lines
                ? lines.stream().map(String::valueOf).toList() : null;
        return new Created(Handle.buffer(bufnr.longValue()), reused, named, changed,
                answer.size() > 3 && "stale".equals(answer.get(3)));
    }

    /**
     * Gives Neovim's buffer of {@code buffer} its new name ({@link DocumentBuffer#name}, already
     * changed by {@link NeovimSession#renameBufferAsync}), keeping the buffer, its undo history and
     * marks ({@link LuaScripts#RENAME_DOCUMENT_BUFFER}). Nothing for a buffer this Neovim has not
     * made: it is made under the new name when it is shown. Should Neovim refuse the name (a loaded
     * buffer has it), the buffer is closed as a closed editor's, so that the next show makes one
     * under the new name: a buffer under the old name would stand for a file that is not there.
     *
     * <p>When that buffer is the attached one, the close leaves the home buffer attached, and nothing
     * here shows the buffer again: a buffer made here would be empty, and a key typed into it would
     * reach the document as Neovim's change (a full sync of nothing). The editor's attach does it,
     * with the document's push: every rename of an attached document comes with one
     * ({@code editor/EditorAttachManager.rebind} hands the editor back to {@code attach}, which runs
     * on the same UI thread call), queued on the input thread right behind this rename, so no key
     * typed after the rename gets between the two.
     */
    void rename(DocumentBuffer buffer) throws Exception {
        dropCreation(buffer); // still being made, under the old name
        Handle handle = owns(buffer) ? created.get(buffer.bufnr) : null;
        if (handle == null) {
            return;
        }
        Object renamed = await(api.execLua(LuaScripts.RENAME_DOCUMENT_BUFFER,
                List.of(String.valueOf(bufnr(handle)), buffer.name)));
        if (!Boolean.TRUE.equals(renamed)) {
            LOG.warning(() -> "Neovim refused the name " + buffer.name + " for buffer " + bufnr(handle)
                    + "; the buffer is made anew under it");
            close(buffer);
        }
    }

    /**
     * Closes a document's buffer, its last editor closed: as Vim's {@code :bd}, unloaded and unlisted
     * but kept, with its number and marks, for the file's next editor
     * ({@link LuaScripts#CLOSE_DOCUMENT_BUFFER}). Its undo history goes, as in Vim.
     *
     * <p>The close is tried even when leaving the buffer failed: Java forgets the buffer first, so
     * a buffer left open would stay listed, attached and {@code acwrite} in Neovim with no editor
     * that knows it ({@code :ls} lists it, {@code :w} in it asks Eclipse to save a closed editor).
     * Should Neovim then enter some other buffer, Eclipse follows or switches back as for any such
     * move. When a step fails, the exception says which buffer may be left over (see
     * {@link #closeFailure}).
     */
    void close(DocumentBuffer buffer) throws Exception {
        dropCreation(buffer);
        if (!owns(buffer)) {
            return;
        }
        Handle doomed = forget(buffer.bufnr);
        buffer.owner = null;
        // First, before the return below: a buffer whose making anew failed (show) is attached
        // still but no longer in `created`, and its closed document must not stay attached.
        boolean wasAttached = attachedBufnr == buffer.bufnr;
        if (wasAttached) {
            // The home buffer is shown in the home window, as closeWindow does: set here, not after
            // RELEASE_BUFFER's answer, so that a close failing on the way does not leave a window
            // Neovim closed as the attached one. Example: the answer of a stale script cannot be
            // read, so the closed windows are not known; the attached one is the home window anyway.
            attachHome();
            attachedWin = homeWin;
        }
        if (doomed == null) {
            if (wasAttached) {
                // Neovim shows the home buffer too: its current window holds whatever buffer it took
                // when the old one was wiped, and a key typed now would go there. A failure is
                // logged at WARNING, as a failed close is, but says what failed: the buffer itself
                // is gone already (not in :ls), unlike the one closeFailure names.
                try {
                    returnToAttached();
                } catch (Exception e) {
                    IllegalStateException failure = new IllegalStateException("Showing the home buffer after "
                            + "closing the editor of buffer " + buffer.bufnr + " (" + buffer.name
                            + "), wiped in Neovim, failed; Neovim may show another buffer until the next editor", e);
                    if (!connectionClosed(e)) {
                        LOG.log(Level.WARNING, failure.getMessage(), e);
                    }
                    throw failure;
                }
            }
            return;
        }
        Exception failure = null;
        try {
            // Leave the buffer first: unloading the window's buffer makes Neovim enter some other one,
            // which Eclipse would follow by activating that editor. Editor windows still showing it
            // are closed; the home window shows the attached buffer instead.
            Object answer = leavingFloat(LuaScripts.RELEASE_BUFFER,
                    List.of(String.valueOf(bufnr(doomed)), String.valueOf(attachedBufnr)));
            // The closed windows' ids and the home buffer's number, made anew if Neovim wiped it.
            WithHome<List<?>> released = WithHome.of("RELEASE_BUFFER", answer, WithHome.LIST);
            // The windows first: should taking a new home buffer fail, none stays known after its
            // close. (An answer that cannot be read leaves them known: a later show of one finds it
            // closed and opens a new one, SHOW_WINDOW answering UNKNOWN, and closing one asks
            // CLOSE_WINDOW, which skips a window that is gone.)
            for (int winid : ids("RELEASE_BUFFER", released.first())) {
                windows.forget(winid);
                if (winid == attachedWin) {
                    // Not the closed document's editor: Neovim switched the attached window to the
                    // doomed buffer (:b 5 in it) and Eclipse had not followed yet when it closed.
                    attachedWin = homeWin;
                }
            }
            adoptHome(released.homeBuf()); // before the switch back below, which shows the home buffer
            returnToAttached();
        } catch (Exception e) {
            failure = e;
        }
        try {
            await(api.execLua(LuaScripts.CLOSE_DOCUMENT_BUFFER, List.of(String.valueOf(bufnr(doomed)))));
        } catch (Exception e) {
            if (failure == null) {
                failure = e;
            } else {
                failure.addSuppressed(e);
            }
        }
        if (failure != null) {
            throw closeFailure(bufnr(doomed), buffer.name, failure);
        }
    }

    /**
     * The exception for a close that failed: it names the buffer, which Neovim may still list,
     * so that the log says what to look for ({@code :ls}, {@code :bd 7}). The first failure is its
     * cause; a failure of the close after it is suppressed in that. Logged here at WARNING, since
     * the session logs a failed close at FINE only (it fails as a matter of course once Neovim is
     * gone, and then nothing is left over).
     */
    private static IllegalStateException closeFailure(int bufnr, String name, Exception cause) {
        IllegalStateException failure = new IllegalStateException("Closing buffer " + bufnr + " (" + name
                + ") failed; Neovim may still list it without an editor", cause);
        if (!connectionClosed(cause)) {
            LOG.log(Level.WARNING, failure.getMessage(), cause);
        }
        return failure;
    }

    /** Whether {@code e} failed because the connection to Neovim has ended (Neovim gone). */
    private static boolean connectionClosed(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof NeovimConnectionClosedException) {
                return true;
            }
        }
        return false;
    }

    /**
     * An answer of the form {@code {x, homeBuf}}: what a close script reports first, and the home
     * buffer's number, made anew if Neovim wiped it. CLOSE_WINDOW answers {@code {1000, 2}} (the
     * home window, then the home buffer); RELEASE_BUFFER {@code {{1001, 1002}, 2}} (the windows it
     * closed, then the home buffer).
     *
     * <p>{@link #of} throws on any other shape, the first element's type included; it does not
     * guess (nor does {@link #renewHome}, which throws on an answer that is not a number). A class
     * compiled against an older script (AGENTS.md, "Pitfalls") may still send RELEASE_BUFFER's
     * earlier answer, a bare list of window ids. Example: {@code {1001, 1002}} read without the
     * type check would be windows 1001 and home buffer 1002, and the plug-in would attach a buffer
     * that is not there. A document close that throws here is logged as a failed close
     * ({@link #closeFailure}); a window close logs it at WARNING itself.
     *
     * @param <T> the first element's type, as {@link #of} checked it
     */
    private record WithHome<T>(T first, int homeBuf) {
        /** {@code List.class} as the type of any list; {@link #ids} then checks each element. */
        @SuppressWarnings("unchecked") // List.class stands for every List<?>: the cast is sound
        static final Class<List<?>> LIST = (Class<List<?>>) (Class<?>) List.class;

        static <T> WithHome<T> of(String script, Object answer, Class<T> first) {
            if (answer instanceof List<?> l && l.size() == 2 && first.isInstance(l.get(0))
                    && l.get(1) instanceof Number buf) {
                return new WithHome<>(first.cast(l.get(0)), buf.intValue());
            }
            throw new IllegalStateException("Unexpected answer from " + script + ": " + answer);
        }
    }

    /**
     * The window ids a script answered, such as RELEASE_BUFFER's {@code {1001, 1002}}. Throws on an
     * entry that is not a number, as {@link WithHome#of} does on the answer's shape: skipping it
     * would leave a window Neovim closed known to Eclipse without a word.
     */
    private static List<Integer> ids(String script, List<?> answer) {
        List<Integer> ids = new ArrayList<>();
        for (Object o : answer) {
            if (!(o instanceof Number n)) {
                throw new IllegalStateException("Unexpected window id from " + script + ": " + answer);
            }
            ids.add(n.intValue());
        }
        return ids;
    }

    /**
     * {@link #returnToAttached}, for a {@code BufEnter} that named {@code entered} as the window
     * Neovim went into ({@link EnterDecision.Action#RETURN_BACK}), unless that window is one
     * Eclipse does not show (neither the attached editor's nor a page's) and Neovim is by now in
     * another window that is a plug-in's float the editor draws, or in the command-line window,
     * asked of Neovim now ({@link LuaScripts#STAYS_AFTER_ENTER}), not taken from the notice. A plug-in that sets a buffer
     * into a window it does not enter (a picker's preview float showing the open file) fires
     * {@code BufEnter} there for a moment while Neovim stays in the picker's input; going back to
     * the editor's window would take it out, which closes the picker. Anywhere else Neovim goes back
     * as before: the window named is the editor's or a page's (whose buffer must be put back, a
     * picker's preview set into the editor's window too), Neovim is in the window named (unless it
     * is the command-line window) or in a plain window of another tab page, the question fails, or the notice named no window
     * ({@link EditorWindow#UNKNOWN}).
     */
    void returnFromEnter(int entered) throws Exception {
        if (entered != EditorWindow.UNKNOWN && entered != attachedWin && !pageWindows.containsKey(entered)) {
            Object stays;
            try {
                stays = await(api.execLua(LuaScripts.STAYS_AFTER_ENTER, List.of(String.valueOf(entered))));
            } catch (Exception e) {
                LOG.log(Level.FINE, "Could not ask where Neovim is after entering window " + entered + "; going back", e);
                stays = false;
            }
            if (Boolean.TRUE.equals(stays)) {
                LOG.fine(() -> "Window " + entered + " was entered; Neovim stays in the float or command-line window it is in");
                return;
            }
        }
        returnToAttached();
    }

    /**
     * Switches Neovim back to the attached buffer in the attached window. If that window was closed
     * in Neovim, the home window shows the attached buffer from then on, until the editor's next
     * show opens it a window again. If the attached buffer itself was wiped in Neovim, the home
     * buffer in the home window is attached instead. Example: a plug-in runs {@code :bwipeout 4 5}
     * while 5 is attached; closing 4's editor then comes back to the home buffer, not to 5 (which
     * failed with "E86: Buffer 5 does not exist").
     *
     * <p>Ex mode, when its lines run in that window, stays open: the attached editor was never left, so it
     * still draws Ex mode's window and gives it the keyboard. Example: {@code exe "e nosuch.txt"} typed
     * there, a file Eclipse has no editor for; Neovim comes back to the editor's file, and the next
     * line is Ex mode's. Ended, {@code 2d} and Enter would be Normal mode's {@code d2<CR>}: three lines gone.
     * Not in the home window, which is no editor's own: Ex mode ends there.
     */
    void returnToAttached() throws Exception {
        int shown = showWindow(attachedWin, attachedBufnr, attachedWin != homeWin);
        if (shown == BUFFER_GONE) {
            // Wiped in Neovim behind Eclipse's back: a plug-in's :bwipeout of several buffers, the
            // attached one among them. Its editor closes too (the safety net's BufWipeout notice),
            // but that notice may come after this. Until the next show, the home buffer is attached,
            // in the home window (the step below).
            attachHome();
            shown = EditorWindow.UNKNOWN;
        }
        if (shown == EditorWindow.UNKNOWN) {
            attachedWin = homeWin;
            shown = showWindow(EditorWindow.UNKNOWN, attachedBufnr, false);
        }
        if (shown == BUFFER_GONE) {
            // Neovim found the buffer the home window was to show gone: the home buffer, wiped as
            // well (:bwipeout 2 5), which Neovim makes anew; or the attached document's, shown in
            // the home window since its own was closed in Neovim, which leaves the home buffer
            // (renewHome then changes nothing). Either way the home buffer is attached and shown.
            renewHome();
            attachHome();
            attachedWin = homeWin;
            shown = showWindow(EditorWindow.UNKNOWN, attachedBufnr, false);
        }
        if (shown == BUFFER_GONE) {
            // Wiped again at once: nothing to show. The home window stays the attached one, so that
            // the next show or BufEnter still finds a window id.
            LOG.fine(() -> "The new home buffer " + attachedBufnr + " was wiped in Neovim too; nothing shown");
            return;
        }
        attachedWin = shown;
        int page = focusedPage;
        if (page != EditorWindow.UNKNOWN && pageWindows.containsKey(page)) {
            // A page has the focus (the attached document closed under it, Neovim went elsewhere by
            // itself): back into the page's window, which keeps the keyboard. One place every way
            // back to the attached window passes; focusAttached ended the page's focus before.
            leavingFloat(LuaScripts.FOCUS_WINDOW, List.of(String.valueOf(page), "-1"));
        }
    }

    /**
     * Asks Neovim for the home buffer ({@link LuaScripts#HOME_BUFFER}), made anew there because the
     * one this session knew was wiped, and takes it ({@link #adoptHome}). Used where Neovim found the
     * home buffer gone (SHOW_WINDOW answered -2); a close learns it from CLOSE_WINDOW's answer instead.
     */
    private void renewHome() throws Exception {
        Object answer = await(api.execLua(LuaScripts.HOME_BUFFER, List.of()));
        if (!(answer instanceof Number n)) {
            throw new IllegalStateException("Unexpected answer for the home buffer: " + answer);
        }
        adoptHome(n.intValue());
    }

    /**
     * Takes {@code bufnr} as the home buffer when Neovim made a new one (the old one was wiped):
     * attached for line events as the start-up does ({@code NeovimSession.start}), and the attached
     * buffer if the old home buffer was. Nothing if it is the one this session knows. Example: a
     * plug-in ran {@code :bwipeout 2} (the home buffer's usual number); the home buffer is 9 from
     * then on.
     */
    private void adoptHome(int bufnr) throws Exception {
        int old = bufnr(home);
        if (bufnr == old) {
            return;
        }
        boolean homeAttached = attachedDocument == null && attachedBufnr == old;
        home = Handle.buffer(bufnr);
        if (homeAttached) {
            attachHome();
        }
        LOG.fine(() -> "The home buffer " + old + " was wiped in Neovim; the home buffer is " + bufnr + " now");
        await(api.bufAttach(home, true));
    }

    /**
     * Forgets buffer {@code bufnr}: no longer a document's in this session. Returns its handle, or
     * {@code null} if it had none. Example: its last editor closed, or Neovim wiped it and it is made
     * anew under another number.
     */
    private Handle forget(int bufnr) {
        documents.remove(bufnr);
        return created.remove(bufnr);
    }

    /**
     * Makes the home buffer the attached one (its window is the caller's to set). Example: the
     * attached document's editor closed, or its buffer was wiped in Neovim; Eclipse shows the next
     * editor's document later.
     */
    private void attachHome() {
        attached = home;
        attachedBufnr = bufnr(home);
        attachedDocument = null;
    }

    void setEnterHandler(Consumer<Integer> handler) {
        this.enterHandler = handler;
    }

    void setProjectFileHandler(BiConsumer<Integer, String> handler) {
        this.projectFileHandler = handler;
    }

    void setClosedHandler(BiConsumer<DocumentBuffer, EditorWindow> handler) {
        this.closedHandler = handler;
    }

    /**
     * Neovim deleted or wiped buffer {@code bufnr}, or quit a window showing it (the window closed, or
     * Neovim is ending), by itself
     * (the safety nets' {@code eclipse_buffer_closed}, {@link LuaScripts#DOCUMENT_BUFFER_MODULE}
     * and {@link LuaScripts#HOST_COMMANDS}). Hands the closed handler the document that buffer
     * {@code bufnr} belongs to as the notice is read; nothing for a buffer that is no document's
     * (the home buffer, help, a closed file's kept buffer, one Eclipse already gave up).
     *
     * <p>Why the document is looked up here, on the RPC reader thread, and not later where its editor
     * is closed (the UI thread): a show queued before the notice may meanwhile find the buffer gone
     * and make it anew under another number ({@link #show(DocumentBuffer, EditorWindow, String, boolean)}).
     * Looked up by the reported number on the UI thread, the document would then not be found, and
     * its editor would stay open. Here the number still names it: Neovim sends the notice during the
     * wipe, so before its answer to any later request, and the reader reads Neovim's messages in
     * order, completing that request (the show's) only after this returns. So the show cannot have
     * forgotten the number yet. Example: a plug-in runs {@code :bwipeout 5} just as the editor of
     * {@code a.txt} (buffer 5) is activated; its show finds 5 gone and makes the buffer anew as 7
     * before the UI thread gets to the notice, and the editor still closes, as it does for the same
     * wipe a moment later. (A {@code :noautocmd bwipeout} sends no notice: the editor stays, with
     * the buffer made anew.)
     *
     * <p>The window's token is looked up here too, for the same reason: the notice that makes Eclipse
     * forget the window comes right after this one. Not on the input thread, which moves tokens
     * between windows: a notice waiting there behind other work would be lost when the session closes.
     * The cost: until the input thread has caught up with Neovim (a window just opened, a jump whose
     * travel is not carried out yet), it may name another editor or none. It then only chooses among
     * the editors on this document, else the first opened ({@link EditorBuffers#editorShowing}), so
     * no other document's editor closes.
     *
     * @param winid the window a quit closed, or {@link EditorWindow#UNKNOWN}: of two editors on one
     *              document, the one to close
     */
    void onClosed(int bufnr, int winid) {
        DocumentBuffer document = documents.get(bufnr);
        BiConsumer<DocumentBuffer, EditorWindow> handler = closedHandler;
        if (document != null && handler != null) {
            handler.accept(document, windows.of(winid));
        }
    }

    /** The document mirrored into buffer {@code bufnr}, or {@code null} when it is no document's. */
    DocumentBuffer documentAt(int bufnr) {
        return documents.get(bufnr);
    }

    /**
     * Neovim entered buffer {@code bufnr} in window {@code winid} ({@code BufEnter}). In the attached
     * window, another document's buffer goes to the enter handler; anything else is undone with
     * {@code returnBack}: another buffer, or another window Neovim entered by itself (a
     * {@code :tabnext} the user typed, the window it entered after a {@code :tabclose}).
     *
     * A project's file without an editor ({@code projectFile} not empty) goes to the project file
     * handler, whose editor Eclipse then opens (docs/design/BUFFER_NUMBERS.md, 2.3). In a page's
     * window, anything but the page is put back with {@code restorePage}, and a document or file
     * goes to its handler as well, which opens its editor in a window of its own
     * ({@link #enteredFromPage}). The whole decision is {@link EnterDecision}; {@code returnBack}
     * carries out its way back ({@link #returnFromEnter}).
     *
     * @param jumped      whether the move is in the window's jump history ({@code :b}, {@code Ctrl-O};
     *                    not {@code :keepjumps})
     * @param projectFile the buffer's file when it is a project's and no document's, else {@code ""}
     * @param pageFollows whether {@code winid} is a help page's window that took this help buffer as
     *                    its page ({@code Ctrl-]} in the help editor): it is the page's buffer now
     * @param floatEntered whether {@code winid} is a plug-in's float Neovim stays in, as a picker's
     *                    prompt ({@code LuaScripts.WINDOWS}' {@code entered_float}): Neovim is
     *                    left there, unless it shows a document or a project file
     * @param restorePage puts the page's own buffer back into {@code winid}, a page's window
     */
    void onEntered(int bufnr, int winid, boolean jumped, String projectFile, boolean pageFollows, boolean floatEntered,
            Runnable returnBack, Runnable restorePage) {
        if (pageFollows && pageWindows.containsKey(winid)) {
            pageWindows.put(winid, bufnr);
        }
        Integer pageBuffer = winid == EditorWindow.UNKNOWN ? null : pageWindows.get(winid);
        enteredByJump = jumped;
        enteredFromPage = pageBuffer != null;
        enteredBufnr = bufnr; // after the two above: a follow-up queued for an earlier buffer must see it
        Consumer<Integer> handler = enterHandler;
        BiConsumer<Integer, String> fileHandler = projectFileHandler;
        EnterDecision.Action action = EnterDecision.decide(new EnterDecision.Enter(winid, bufnr, attachedWin,
                attachedBufnr, focusedPage, pageBuffer == null ? EnterDecision.NONE : pageBuffer,
                handler != null && created.containsKey(bufnr), fileHandler != null && !projectFile.isEmpty(), floatEntered));
        switch (action) {
            // Eclipse's own switch, Neovim came back, or the focus moved to a page. Never a reason
            // to take the focus from a page: this notice can be older than the page's focusPage
            // (read on another thread); only show, focusAttached and the page window's close end it.
            case ACCEPT -> { }
            case FOLLOW -> handler.accept(bufnr);
            case OPEN_FILE -> fileHandler.accept(bufnr, projectFile);
            case RETURN_BACK -> returnBack.run(); // help, a scratch buffer, a plug-in's buffer, ...
            case PAGE_BACK -> restorePage.run();
            case PAGE_BACK_THEN_FOLLOW -> {
                restorePage.run();
                handler.accept(bufnr);
            }
            case PAGE_BACK_THEN_OPEN_FILE -> {
                restorePage.run();
                fileHandler.accept(bufnr, projectFile);
            }
        }
    }
}
