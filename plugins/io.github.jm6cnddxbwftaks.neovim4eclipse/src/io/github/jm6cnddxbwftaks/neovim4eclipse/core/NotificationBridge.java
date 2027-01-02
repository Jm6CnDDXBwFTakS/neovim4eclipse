// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Handle;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Incoming;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.StatusLines;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridEvent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PageBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewContent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewText;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.QuickfixEntries;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.JumpLabels;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimHighlight;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.SearchMatch;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewportSize;

/**
 * Receives raw Neovim RPC notifications (and two requests) and turns them into typed {@link Sink} calls.
 *
 * <p>The RPC layer hands every message to {@link #notification} or {@link #request} (see
 * {@link Incoming}), which pick the handler by the message's name with a {@code switch}. Example:
 * {@code notification("eclipse_mode", ["i", false])} becomes {@code sink.onMode("i", false)}. (These used to be
 * annotated methods that neovim-java found by reflection; a {@code switch} shows every name in one
 * place and needs no {@code public} methods.)
 *
 * <p>The notifications come from two places: Neovim's built-in buffer-attach events
 * ({@code nvim_buf_lines_event}) and custom {@code vim.rpcnotify} calls made by the Lua autocmds
 * in {@link LuaScripts#SETUP}. Malformed payloads are ignored rather than thrown, because an
 * exception here would be logged by the RPC library as an error on every keystroke.
 *
 * <p><b>Notification or request.</b> A notification ({@code vim.rpcnotify}) is fire-and-forget:
 * Neovim goes on at once. A request ({@code vim.rpcrequest}) makes Neovim wait for the answer, so
 * it is used only where Neovim needs a value back: {@code eclipse_clipboard_paste}, asked when
 * Neovim pastes from the system clipboard, and {@code eclipse_write}, asked when Neovim writes a
 * document buffer (Neovim must know whether the save worked), and {@code eclipse_attached_window},
 * asked once as Neovim's start ends (where the keys typed meanwhile go), and {@code eclipse_typed_text},
 * asked as an insert ends for the text Eclipse typed in it. The return value of
 * {@link #request} is the answer.
 */
final class NotificationBridge implements Incoming {

    private static final Logger LOG = Logger.getLogger(NotificationBridge.class.getName());

    /** Buffer number used when a notification does not say which buffer it is about. */
    static final int UNKNOWN_BUFFER = -1;

    /** Typed destination for notifications. */
    interface Sink {
        /**
         * @param mode            Neovim's mode, as {@code nvim_get_mode()} says it ({@code "i"})
         * @param inFocusedFloat  whether Neovim's current window was a plug-in's focused floating
         *                        window at the change ({@code LuaScripts.WINDOWS}' {@code focused_float}:
         *                        a picker's prompt); {@code false} when the report did not say
         */
        void onMode(String mode, boolean inFocusedFloat);

        /**
         * An insert is about to end: before its {@code InsertLeave} handlers run, which may ask for
         * something, and also where Neovim fires no {@code ModeChanged} for the end
         * ({@code core/lua/setup.lua}). The mode that follows comes as {@link #onMode}. Told so only where
         * Eclipse cannot have typed the insert; else {@link #onTypedText} tells of the end.
         *
         * @param inFocusedFloat as in {@link #onMode}
         */
        void onInsertEnding(boolean inFocusedFloat);

        /**
         * An insert is about to end, as for {@link #onInsertEnding}, and Neovim waits for the text Eclipse
         * typed in it ({@code core/lua/insert_end.lua}). Answered on the reader thread.
         *
         * @param winid the window Neovim is in, @param bufnr its buffer
         * @return {@link TypedText#toRpc()}, or {@code null} if Neovim has the text
         */
        List<Object> onTypedText(int winid, int bufnr, boolean inFocusedFloat);

        /** Neovim has written the text {@link #onTypedText} gave, or not: {@code problem} says why, {@code ""} if it has. */
        void onTypedTextWritten(String problem);

        /**
         * @param line1 1-based line; @param col0 0-based UTF-8 byte column (Neovim's convention)
         * @param bufnr the buffer the cursor is in, or {@link #UNKNOWN_BUFFER}
         * @param winid the window it is in, or {@link EditorWindow#UNKNOWN}
         */
        void onCursor(int line1, int col0, int bufnr, int winid);

        /**
         * Lines {@code [firstLine, lastLine)} (0-based) of buffer {@code bufnr} were replaced by
         * {@code newLines}; {@code lastLine == -1} means whole buffer.
         */
        void onBufferLines(int bufnr, int firstLine, int lastLine, List<String> newLines);

        /**
         * The line events of buffer {@code bufnr} that follow are the echo of Eclipse's own write
         * ({@code starts}), or are Neovim's own again ({@code !starts}): the two notifications
         * around {@link LuaScripts#SET_DOCUMENT_LINES}'s change.
         */
        void onEcho(int bufnr, boolean starts);

        /**
         * Neovim made {@code bufnr} its current buffer in window {@code winid} (a jump, {@code :b},
         * or a switch by Eclipse); {@code winid} is {@link EditorWindow#UNKNOWN} if not sent.
         * {@code jumped}: the move is in the window's jump history (false if not sent).
         * {@code projectFile}: the buffer's file when it belongs to an open project and has no editor
         * yet, read by {@link LuaScripts#PROJECT_FILES} ({@code gf}, {@code 'A}, a quickfix entry);
         * Eclipse opens its editor. {@code ""} for any other buffer, or if not sent.
         * {@code pageFollows}: {@code winid} is a help page's window, and Neovim's help put this
         * other help buffer there ({@code Ctrl-]}), which is now the page's
         * ({@link LuaScripts#WINDOWS}' {@code follow_page}); false if not sent.
         * {@code floatEntered}: {@code winid} is a plug-in's float Neovim stays in, as a picker's
         * prompt ({@link LuaScripts#WINDOWS}' {@code entered_float}); false if not sent.
         */
        void onBufferEnter(int bufnr, int winid, boolean jumped, String projectFile, boolean pageFollows,
                boolean floatEntered);

        /**
         * A document's buffer was unloaded and loaded again by Neovim ({@code :edit!} from a script;
         * {@link LuaScripts#DOCUMENT_BUFFER_MODULE}). {@code kept}: the text from before the unload was put
         * back, and only the attach is to be renewed; otherwise the buffer is empty, for Eclipse to
         * load the document's text into it ({@code false} if not sent).
         */
        void onBufferReload(int bufnr, boolean kept);

        /**
         * Neovim closed window {@code winid} by itself ({@code :tabclose}, a plug-in): the safety net
         * of {@link LuaScripts#WINDOWS}. The plug-in's own closes do not send it.
         */
        void onWindowClosed(int winid);

        /**
         * Neovim reached {@code SafeState} for wait {@code token}: it is about to wait for a key, the
         * autocommands and queued callbacks it had to run when asked have ended
         * ({@link LuaScripts#SAFE_STATE_NOTICE}).
         */
        void onSafeState(int token);

        /**
         * The current window's closed folds changed without a key (a plug-in's timer, a scheduled
         * callback): the fold module's redraw trigger ({@link LuaScripts#FOLDS}, "Fold changes
         * without a key"). It carries no state, only its number ({@code notice}; Long.MAX_VALUE: none),
         * which tells whether a snapshot already read covers it; the session reads it as after a key.
         */
        void onFoldsChanged(long notice);

        /**
         * A fold-making or fold-deleting command typed in a buffer whose folds Eclipse defines
         * ({@code zf}, {@code zd}, {@code zE}, {@code :fold}; {@link LuaScripts#FOLDS}, "Folds by
         * hand"): its kind and lines, for that buffer's editor to decide ({@code util/HandFolds}).
         */
        void onFoldCommand(HandFolds.Command command);

        /** {@code 'fileformat'} was set in a document's buffer ({@code :set ff=dos}): Eclipse converts the document. */
        void onFileFormat(int bufnr, LineEndings.Format format);

        /**
         * The ids of ui2's windows ({@link LuaScripts#UI2}): the command line, messages, pager and
         * prompts Neovim draws itself. The editor draws them whatever else it draws of Neovim's
         * floats, and with the cursor in them. Sent at start, each time ui2 makes one again, and
         * when {@code overlay} changes: the user's {@code 'cmdheight'} is 0, so the editor keeps no
         * row for the command line and draws it over the status line while it is open.
         * Example: {@code [1002, 1003, 1004, 1005]}, {@code false}, 1.
         *
         * @param cmd          the command line's window, the first of {@code wins}, or {@code -1} if not sent
         * @param msg          the message window, the second, or {@code -1} if not sent
         * @param commandRows  the command line's rows the editor keeps under the status line: the
         *                     user's {@code 'cmdheight'}, 1 by default, 0 with the overlay
         */
        void onUi2Windows(List<Integer> wins, int cmd, int msg, boolean overlay, int commandRows);

        /**
         * Every window's status line ({@link LuaScripts#STATUS_LINE}), sent when one that is not
         * the current window's may have changed: the cursor went to another window, a buffer was
         * modified or written, the colorscheme or {@code 'laststatus'} changed. Each editor draws
         * its own window's ({@code editor/StatusLineRow}).
         */
        void onStatusLines(List<StatusLines.Stamped> lines);

        /**
         * How every window numbers its lines ({@link LuaScripts#LINE_NUMBERS}): Neovim's whole state,
         * not a change to it. Sent while the script installs, and after an option, a color or the
         * windows changed it.
         */
        void onLineNumbers(LineNumbers.State state);

        /**
         * The rows a status line takes under an editor's window ({@link LuaScripts#STATUS_LINE}'s
         * {@code rows}, from {@code 'laststatus'}): 1 or 0. Sent while the script installs, and when
         * {@code :set laststatus} changes it. The editors keep that many rows for it
         * ({@code util/BottomRows}).
         */
        void onStatusRows(int rows);

        /**
         * Neovim deleted document buffer {@code bufnr}, or quit its window, by itself
         * ({@code <Cmd>bd}, {@code vim.cmd.quit()}): the safety nets in {@link LuaScripts#HOST_COMMANDS}
         * and {@link LuaScripts#DOCUMENT_BUFFER_MODULE}.
         *
         * @param winid the window the quit closed, or {@link EditorWindow#UNKNOWN} (a deleted buffer, or
         *              Neovim ending)
         */
        void onBufferClosed(int bufnr, int winid);

        /**
         * Text was yanked or deleted into a register other than {@code "+} and {@code "*}.
         *
         * @param regtype {@code v} (characters), {@code V} (lines) or Ctrl-V and a width (a block)
         */
        void onYank(List<String> lines, String regtype);

        /**
         * The clipboard provider's copy: Neovim wrote register {@code register} ({@code +} or {@code *}).
         *
         * @param lines with a final empty line for linewise and blockwise text (see {@link ClipboardRegisters})
         */
        void onClipboardCopy(String register, List<String> lines, String regtype);

        /**
         * The clipboard provider's paste: Neovim waits for the contents of register {@code register}.
         *
         * @return the answer sent to Neovim: a list of lines, or {@code [lines, regtype]}
         */
        Object onClipboardPaste(String register);

        /**
         * The window Eclipse has attached (its editor's, or the home window before any), asked by
         * Neovim as its start ends ({@code LuaScripts.WINDOWS}' {@code close_start_floats}), which
         * then goes to it. Answered on the reader thread from the session's own record, read as it
         * is then: no call to Neovim, no wait for the UI thread.
         */
        int attachedWindow();

        /**
         * Neovim writes buffer {@code bufnr} ({@code :w}, {@code :update}, {@code :bufdo update}; see
         * {@link LuaScripts#DOCUMENT_BUFFER_MODULE}) and waits until Eclipse has saved it.
         *
         * @param cmdarg the write's {@code ++opt} arguments ({@code v:cmdarg}), e.g. {@code " ++p"}
         * @return the error that fails the write, or the message Neovim shows
         */
        DocumentWrite.Result onWrite(int bufnr, DocumentWrite.Request request);

        /**
         * {@code :set wrap} or {@code :set nowrap} in Neovim's window {@code winid}, which shows
         * buffer {@code bufnr} ({@link LuaScripts#VIEWPORT}); Eclipse makes it the editor's word wrap.
         */
        void onWrap(int bufnr, boolean wrap, int winid);

        /**
         * An option that takes rows or columns of Neovim's screen besides the window's text changed
         * ({@code :set number}, {@code 'laststatus'}): the screen is resized again for the editor.
         */
        void onViewportOverheadChanged();

        /**
         * The matches of Neovim's search that window {@code winid}, showing buffer {@code bufnr},
         * has in its visible lines changed ({@link LuaScripts#SEARCH}); empty when there are none.
         */
        void onSearchMatches(int bufnr, List<SearchMatch> matches, int winid);

        /**
         * The highlights that window {@code winid}, showing buffer {@code bufnr}, has in its visible
         * lines changed ({@link LuaScripts#HIGHLIGHTS}), lowest priority first; empty when there are
         * none.
         */
        void onHighlights(int bufnr, List<NeovimHighlight> highlights, List<JumpLabels.Label> labels, int winid);

        /**
         * Neovim's window {@code winid}, which shows buffer {@code bufnr}, has {@code line1} (1-based) as its top
         * line now, and is scrolled {@code leftcol} cells sideways ({@code ViewportSize.NO_LEFTCOL}
         * when the report had none): it scrolled ({@code Ctrl-E}, {@code zt}, {@code zl}), or the
         * cursor report carried it. Comes before the cursor of the same report, so that the editor
         * scrolls first and the caret then lands on a visible cell without a scroll of its own
         * (docs/design/VIEWPORT.md, 3.2 and 3.5).
         */
        void onTopLine(int bufnr, int line1, int leftcol, int winid);

        /** A key mapped in Neovim asks the IDE to act ({@code gd}, {@code gt}, ...). */
        void onIdeAction(IdeAction action);

        /**
         * Neovim ran {@code :Eclipse[!] name args}, usually a {@code :q} or {@code :e file} that its
         * command line handed over ({@link LuaScripts#HOST_COMMANDS}); Eclipse carries it out.
         */
        void onHostCommand(HostCommand command);

        /**
         * Neovim waits until the host command it just sent is carried out, at most {@code limitMs}
         * milliseconds, for an answer to {@code id}.
         */
        void onCommandWait(int id, int limitMs);

        /**
         * Eclipse refuses the command Neovim just sent ({@code util/HostCommand.refusal}: a
         * hand-written {@code :Eclipse} with arguments it does not take), with Neovim's error for
         * it. {@code id} is the command's if Neovim waits for it, else 0: the error then ends the
         * wait, or is shown.
         */
        void onCommandRefused(String error, int id);

        /**
         * {@code :Eproblems[!] [severity]} or {@code :Etasks[!]} ran ({@link LuaScripts#QUICKFIX}):
         * Eclipse fills the quickfix list.
         *
         * @param arg the severity word or the task tags
         */
        void onQuickfix(QuickfixEntries.Kind kind, String arg, boolean bang);

        /** {@code :copen} with one of Eclipse's lists current: Eclipse shows the Problems or Tasks view. */
        void onShowView(QuickfixEntries.Kind kind);

        /**
         * Neovim is ending for a {@code :restart} that ran past the {@code :} line, having ended the
         * new server the restart started ({@link LuaScripts#SETUP}): Eclipse starts a new Neovim
         * for its editors instead.
         */
        void onRestarted();

        /**
         * A command line opened, of type {@code ":"}, {@code "/"}, {@code "?"} ... ({@code getcmdtype()}),
         * or closed ({@code ""}), from {@link LuaScripts#UI2}. Neovim draws the line itself (ui2); the
         * session only needs to know a search is being typed, whose preview the editor follows.
         */
        void onCmdlineType(String type);

        /** Neovim's {@code 'mouse'} option, at each change ({@link LuaScripts#WINDOWS}; {@code util/MouseOption}). */
        void onMouseOption(String option);

        /**
         * {@code :messages}: the message history, oldest first, for its page editor
         * ({@link LuaScripts#UI2}). Example: {@code [Message("", "a note"), Message("echoerr", "it broke")]}.
         */
        void onMessages(List<ViewText.Message> history);

        /**
         * Content for a page editor that is no message, which the {@code WinNew} net of
         * {@link LuaScripts#WINDOWS} took from its window ({@code eclipse_view_page}): the buffer
         * of a {@code :checkhealth} report or of a {@code :help} page. A default that does
         * nothing, for the fakes of tests that do not use it.
         */
        default void onViewContent(ViewContent content) {
        }

        /**
         * The grid events of one {@code redraw} notification, in order (the UI is attached with
         * {@code ext_multigrid}; see {@link GridEvent}): what Neovim's windows show.
         */
        void onGridEvents(List<GridEvent> events);

        /**
         * The command-line window opened ({@code q:}, {@code q/}, {@code Ctrl-F} on the command
         * line): window {@code winid}, of type {@code ":"}, {@code "/"} or {@code "?"}.
         */
        void onCommandWindow(int winid, String type);

        /** The command-line window closed. */
        void onCommandWindowClosed();

        /** Whether the {@code grid_line}s of {@code grid} are wanted (see {@link GridEvent#fromRedraw}). */
        default boolean wantsGridLines(int grid) {
            return true;
        }
    }

    private final Sink sink;

    NotificationBridge(Sink sink) {
        this.sink = sink;
    }

    /**
     * Dispatches a notification by name. Unknown names are ignored (see {@link Incoming}). Of the
     * {@code redraw} notifications, which Neovim sends several times per key, the command-line,
     * message and grid events are read; the grids are drawn only for the command-line window (the
     * editors show the documents themselves). The command-line events go first: a command's output
     * is titled with its command line ({@code :ls}), which the same notification may carry.
     */
    @Override
    public void notification(String method, List<?> args) {
        switch (method) {
            case "eclipse_mode" -> onMode(args);
            case "eclipse_insert_ending" -> sink.onInsertEnding(!args.isEmpty() && Boolean.TRUE.equals(args.get(0)));
            case "eclipse_typed_text_written" -> sink.onTypedTextWritten(problem(args));
            case "eclipse_cursor" -> onCursor(args);
            case "eclipse_buf_enter" -> onBufEnter(args);
            case "eclipse_buffer_closed" -> onBufferClosed(args);
            case "eclipse_reload" -> onBufferReload(args);
            case "eclipse_yank" -> onYank(args);
            case "eclipse_clipboard_copy" -> onClipboardCopy(args);
            case "eclipse_action" -> onAction(args);
            case "eclipse_command" -> onCommand(args);
            case "eclipse_quickfix" -> onQuickfix(args);
            case "eclipse_show_view" -> onShowView(args);
            case "eclipse_restarted" -> sink.onRestarted();
            case "eclipse_wrap" -> onWrap(args);
            case "eclipse_viewport" -> sink.onViewportOverheadChanged();
            case "eclipse_topline" -> onTopLine(args);
            case "eclipse_search" -> onSearch(args);
            case "eclipse_highlights" -> onHighlights(args);
            case "eclipse_window_closed" -> onWindowClosed(args);
            case "eclipse_safe_state" -> onSafeState(args);
            case "eclipse_folds_changed" -> onFoldsChanged(args);
            case "eclipse_fold_command" -> onFoldCommand(args);
            case "eclipse_file_format" -> onFileFormat(args);
            case "eclipse_ui2_windows" -> onUi2Windows(args);
            case "eclipse_status_rows" -> sink.onStatusRows(
                    !args.isEmpty() && args.get(0) instanceof Number rows && rows.intValue() == 0 ? 0 : 1);
            case "eclipse_status_lines" -> sink.onStatusLines(StatusLines.all(args.isEmpty() ? null : args.get(0)));
            case "eclipse_line_numbers" -> sink.onLineNumbers(LineNumbers.read(args));
            case "eclipse_view_page" -> onViewPage(args);
            case "eclipse_echo" -> onEcho(args);
            case "eclipse_cmdwin" -> onCommandWindow(args);
            case "eclipse_cmdwin_closed" -> sink.onCommandWindowClosed();
            case "eclipse_mouse_option" -> sink.onMouseOption(args.isEmpty() ? null : String.valueOf(args.get(0)));
            case "eclipse_cmdline" -> sink.onCmdlineType(args.isEmpty() ? "" : String.valueOf(args.get(0)));
            case "eclipse_messages" -> onMessages(args);
            case "nvim_buf_lines_event" -> onBufLines(args);
            case "redraw" -> {
                // A flush alone is passed on too: a large redraw comes in several notifications,
                // and its last may hold only lines of grids the plug-in does not draw (left out
                // above) and the flush, which ends the redraw: what changed in the earlier ones
                // is sent then (util/Grids.betweenRedraws).
                List<GridEvent> grid = GridEvent.fromRedraw(args, NotificationBridge::windowId, sink::wantsGridLines);
                if (!grid.isEmpty()) {
                    sink.onGridEvents(grid);
                }
            }
            default -> LOG.finest(() -> "Ignored notification " + method);
        }
    }

    private void onMode(List<?> args) {
        if (!args.isEmpty()) {
            sink.onMode(String.valueOf(args.get(0)), args.size() > 1 && Boolean.TRUE.equals(args.get(1)));
        }
    }

    private void onCursor(List<?> args) {
        if (args.size() >= 2) {
            Integer line = toInt(args.get(0));
            Integer col = toInt(args.get(1));
            Integer buf = args.size() >= 3 ? toInt(args.get(2)) : null;
            Integer top = args.size() >= 4 ? toInt(args.get(3)) : null;
            int win = window(args, 4);
            if (line != null && col != null) {
                if (buf != null && top != null && top >= 1) {
                    sink.onTopLine(buf, top, leftcol(args, 5), win); // first: see Sink.onTopLine
                }
                sink.onCursor(line, col, buf == null ? UNKNOWN_BUFFER : buf, win);
            }
        }
    }

    /** Payload: {@code [bufnr, winid, jumped, projectFile, pageFollows, floatEntered]} (see {@link Sink#onBufferEnter}). */
    private void onBufEnter(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        if (buf != null) {
            String file = args.size() > 3 && args.get(3) instanceof String name ? name : "";
            sink.onBufferEnter(buf, window(args, 1), args.size() > 2 && Boolean.TRUE.equals(args.get(2)), file,
                    args.size() > 4 && Boolean.TRUE.equals(args.get(4)), args.size() > 5 && Boolean.TRUE.equals(args.get(5)));
        }
    }

    /** Payload: {@code [bufnr, kept]}, from {@link LuaScripts#DOCUMENT_BUFFER_MODULE} (see {@link Sink#onBufferReload}). */
    private void onBufferReload(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        if (buf != null) {
            sink.onBufferReload(buf, args.size() > 1 && Boolean.TRUE.equals(args.get(1)));
        }
    }

    /** Payload: {@code [bufnr, starts]}, from {@link LuaScripts#SET_DOCUMENT_LINES}. */
    private void onEcho(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        if (buf != null) {
            sink.onEcho(buf, args.size() > 1 && Boolean.TRUE.equals(args.get(1)));
        }
    }

    /** Payload: {@code [winid]}, from {@link LuaScripts#WINDOWS}'s {@code WinClosed}. */
    private void onCommandWindow(List<?> args) {
        int win = window(args, 0);
        if (win != EditorWindow.UNKNOWN) {
            sink.onCommandWindow(win, args.size() > 1 ? String.valueOf(args.get(1)) : ":");
        }
    }

    /**
     * {@code eclipse_messages}: one argument, the history as a list of {@code {kind, text}}. An
     * entry that is not such a pair is skipped.
     */
    private void onMessages(List<?> args) {
        if (args.isEmpty() || !(args.get(0) instanceof List<?> entries)) {
            return;
        }
        List<ViewText.Message> history = new ArrayList<>();
        for (Object entry : entries) {
            if (entry instanceof List<?> pair && pair.size() >= 2) {
                history.add(new ViewText.Message(String.valueOf(pair.get(0)), String.valueOf(pair.get(1))));
            }
        }
        sink.onMessages(List.copyOf(history));
    }

    /**
     * A window's ID in a grid event ({@code win_pos}): Neovim sends it as a handle, decoded into a
     * {@link Handle}; a plain number is accepted too. -1 when it is neither.
     */
    static int windowId(Object raw) {
        if (raw instanceof Handle handle && handle.kind() == Handle.Kind.WINDOW) {
            return handle.intId();
        }
        Integer id = toInt(raw);
        return id == null ? -1 : id;
    }

    /**
     * Payload: {@code [kind, buffer, line]}, from the {@code WinNew} net of {@link LuaScripts#WINDOWS}:
     * a buffer of Neovim's own for a page editor ({@code util/PageBuffer}). Only the kinds
     * {@code "help"} and {@code "checkhealth"} are known, and only with a buffer number and a line
     * of 1 or more; anything else is ignored, so no buffer reaches a page editor under a name the
     * plug-in did not choose.
     */
    private void onViewPage(List<?> args) {
        if (args.size() < 3 || !(args.get(0) instanceof String kind)
                || !(PageBuffer.HELP.equals(kind) || PageBuffer.CHECKHEALTH.equals(kind))) {
            return;
        }
        Integer buffer = toInt(args.get(1));
        Integer line = toInt(args.get(2));
        if (buffer == null || line == null || buffer < 1 || line < 1) {
            return;
        }
        sink.onViewContent(new PageBuffer(kind, buffer, line));
    }

    /**
     * Payload: {@code [cmd, msg, pager, dialog, overlay, rows]}, the window ids from {@link LuaScripts#UI2}
     * (a window not sent is left out), whether the user's {@code 'cmdheight'} is 0 (anything but
     * {@code true} is no) and the command line's rows (the user's {@code 'cmdheight'}; missing or
     * not a number of 0 or more: 0 with the overlay, else 1).
     */
    private void onUi2Windows(List<?> args) {
        List<Integer> wins = new ArrayList<>();
        for (int i = 0; i < Math.min(4, args.size()); i++) {
            int win = window(args, i);
            if (win != EditorWindow.UNKNOWN && win > 0) {
                wins.add(win);
            }
        }
        int cmd = args.isEmpty() ? -1 : window(args, 0);
        int msg = args.size() < 2 ? -1 : window(args, 1);
        boolean overlay = args.size() > 4 && Boolean.TRUE.equals(args.get(4));
        Integer rows = args.size() > 5 ? toInt(args.get(5)) : null;
        int commandRows = overlay ? 0 : rows == null || rows < 1 ? 1 : rows;
        sink.onUi2Windows(List.copyOf(wins), cmd > 0 ? cmd : -1, msg > 0 ? msg : -1, overlay, commandRows);
    }

    private void onSafeState(List<?> args) {
        if (!args.isEmpty() && args.get(0) instanceof Number token) {
            sink.onSafeState(token.intValue());
        }
    }

    /**
     * The fold module's notice that closed folds changed without a key: its buffer, then its number
     * (StateSync, "fold notices"). A notice without a number is read whatever was read before.
     */
    private void onFoldsChanged(List<?> args) {
        Integer notice = args.size() > 1 ? toInt(args.get(1)) : null;
        sink.onFoldsChanged(notice == null ? Long.MAX_VALUE : notice.longValue());
    }

    /**
     * Payload: {@code [bufnr, kind, first, last, firstText, lastText]}, e.g.
     * {@code [3, "zf", 10, 12, "int a;", "}"]} after {@code zf2j} on line 10. A kind no command has,
     * or a part missing or of the wrong type, drops it: the editor acts only on a command it knows,
     * with lines it can check.
     */
    private void onFoldCommand(List<?> args) {
        if (args.size() < 6 || !(args.get(1) instanceof String word) || !(args.get(4) instanceof String firstText)
                || !(args.get(5) instanceof String lastText)) {
            return; // the lines' texts too: without them Eclipse could not tell its text changed since
        }
        Integer buf = toInt(args.get(0));
        Integer first = toInt(args.get(2));
        Integer last = toInt(args.get(3));
        Optional<HandFolds.Kind> kind = HandFolds.Kind.of(word);
        if (buf != null && first != null && last != null && kind.isPresent()) {
            sink.onFoldCommand(new HandFolds.Command(buf, kind.get(), first, last, firstText, lastText));
        }
    }

    /** Payload: {@code [bufnr, format]}, e.g. {@code [3, "dos"]}. A format Vim does not have is dropped. */
    private void onFileFormat(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        Optional<LineEndings.Format> format = LineEndings.Format.named(stringAt(args, 1));
        if (buf != null && format.isPresent()) {
            sink.onFileFormat(buf, format.get());
        }
    }

    private void onWindowClosed(List<?> args) {
        int win = window(args, 0);
        if (win != EditorWindow.UNKNOWN) {
            sink.onWindowClosed(win);
        }
    }

    /** The window id at {@code index}, or {@link EditorWindow#UNKNOWN} when not sent or not a number. */
    private static int window(List<?> args, int index) {
        Integer win = args.size() > index ? toInt(args.get(index)) : null;
        return win == null ? EditorWindow.UNKNOWN : win;
    }

    /**
     * Payload: {@code [bufnr, ranges, winid]}, from {@link LuaScripts#SEARCH}: {@code ranges} holds
     * four numbers per match (start line, start byte, end line, end byte). An incomplete last group
     * is left out.
     */
    private void onSearch(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        if (buf == null || args.size() < 2 || !(args.get(1) instanceof List<?> flat)) {
            return;
        }
        List<SearchMatch> matches = new ArrayList<>(flat.size() / 4);
        for (int i = 0; i + 3 < flat.size(); i += 4) {
            Integer l1 = toInt(flat.get(i));
            Integer c1 = toInt(flat.get(i + 1));
            Integer l2 = toInt(flat.get(i + 2));
            Integer c2 = toInt(flat.get(i + 3));
            if (l1 != null && c1 != null && l2 != null && c2 != null) {
                matches.add(new SearchMatch(l1, c1, l2, c2));
            }
        }
        sink.onSearchMatches(buf, matches, window(args, 2));
    }

    /**
     * The most highlight ranges taken from one {@code eclipse_highlights}. The script sends those
     * of the window's visible lines only, a few hundred on a full screen of matches; each becomes
     * a style range the editor paints, so a list far longer (a plug-in marking every character
     * with its own group) is cut here instead of slowing the UI thread.
     */
    static final int MAX_HIGHLIGHTS = 20_000;

    /**
     * Payload: {@code [bufnr, ranges, winid, labels]}, from {@link LuaScripts#HIGHLIGHTS}:
     * {@code ranges} holds six numbers per highlight (start line, start byte, end line, end byte,
     * background, text color; -1 for a color the group does not set). An incomplete last group is
     * left out, and so is one with neither color. {@code labels} are a jump plug-in's
     * ({@link JumpLabels#parse}); absent, there are none.
     */
    private void onHighlights(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        if (buf == null || args.size() < 2 || !(args.get(1) instanceof List<?> flat)) {
            return;
        }
        List<NeovimHighlight> highlights = new ArrayList<>(Math.min(flat.size() / 6, MAX_HIGHLIGHTS));
        for (int i = 0; i + 5 < flat.size() && highlights.size() < MAX_HIGHLIGHTS; i += 6) {
            Integer l1 = toInt(flat.get(i));
            Integer c1 = toInt(flat.get(i + 1));
            Integer l2 = toInt(flat.get(i + 2));
            Integer c2 = toInt(flat.get(i + 3));
            Integer bg = toInt(flat.get(i + 4));
            Integer fg = toInt(flat.get(i + 5));
            if (l1 != null && c1 != null && l2 != null && c2 != null && bg != null && fg != null
                    && (bg != NeovimHighlight.NO_COLOR || fg != NeovimHighlight.NO_COLOR)) {
                highlights.add(new NeovimHighlight(new SearchMatch(l1, c1, l2, c2), bg, fg));
            }
        }
        sink.onHighlights(buf, highlights, JumpLabels.parse(args.size() > 3 ? args.get(3) : null), window(args, 2));
    }

    /** Payload: {@code [bufnr, line1, winid, leftcol]}, from {@link LuaScripts#VIEWPORT}'s {@code WinScrolled}. */
    private void onTopLine(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        Integer top = args.size() >= 2 ? toInt(args.get(1)) : null;
        if (buf != null && top != null && top >= 1) {
            sink.onTopLine(buf, top, leftcol(args, 3), window(args, 2));
        }
    }

    /**
     * The leftcol at {@code index} (0 or more), or {@code ViewportSize.NO_LEFTCOL} when the report
     * has none or it is not a number of cells.
     */
    private static int leftcol(List<?> args, int index) {
        Integer col = args.size() > index ? toInt(args.get(index)) : null;
        return col != null && col >= 0 ? col : ViewportSize.NO_LEFTCOL;
    }

    /** Payload: {@code [bufnr, wrap, winid]}, from {@link LuaScripts#VIEWPORT}'s {@code OptionSet}. */
    private void onWrap(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        if (buf != null && args.size() >= 2 && args.get(1) instanceof Boolean wrap) {
            sink.onWrap(buf, wrap, window(args, 2));
        }
    }

    private void onBufferClosed(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        if (buf != null) {
            sink.onBufferClosed(buf, window(args, 1));
        }
    }

    /** Payload: {@code [regcontents, regtype]}; a missing type counts as characters. */
    private void onYank(List<?> args) {
        if (!args.isEmpty() && args.get(0) != null) {
            String regtype = args.size() >= 2 && args.get(1) != null ? String.valueOf(args.get(1)) : "v";
            sink.onYank(toStringList(args.get(0)), regtype);
        }
    }

    /** Payload: {@code [register, lines, regtype]}, from the copy function of the clipboard provider. */
    private void onClipboardCopy(List<?> args) {
        if (args.size() >= 3 && args.get(0) != null && args.get(1) != null) {
            sink.onClipboardCopy(String.valueOf(args.get(0)), toStringList(args.get(1)),
                    String.valueOf(args.get(2)));
        }
    }

    /**
     * Answers a request from Neovim; see the class comment.
     *
     * @throws UnsupportedOperationException for a request this bridge does not know (answered as an error)
     */
    @Override
    public Object request(String method, List<?> args) {
        return switch (method) {
            case "eclipse_clipboard_paste" -> onClipboardPaste(args);
            case "eclipse_write" -> onWrite(args);
            case "eclipse_attached_window" -> sink.attachedWindow();
            case "eclipse_typed_text" -> onTypedText(args);
            default -> throw new UnsupportedOperationException("Unknown request: " + method);
        };
    }

    /**
     * Payload: {@code [register]}, from the paste function of the clipboard provider. Neovim is
     * blocked until this returns. Never throws: an exception would reach Neovim as an RPC error, and
     * an empty list (nothing to paste) is the friendlier answer.
     */
    private Object onClipboardPaste(List<?> args) {
        String register = !args.isEmpty() && args.get(0) != null ? String.valueOf(args.get(0)) : "+";
        try {
            return sink.onClipboardPaste(register);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Reading the system clipboard for Neovim failed", e);
            return List.of();
        }
    }

    /**
     * Payload: {@code [bufnr, cmdarg, kind, target, first, last, bang]}, all but the first two only for
     * a write to another file ({@link DocumentWrite.Request#of}). Answers {@code [error, message]} ({@link DocumentWrite.Result}):
     * {@code ["", "\"a.txt\" 3L, 12B written"]} when the document was saved, {@code ["E212: ...", ""]}
     * when not. Never throws, for the same reason as {@link #onClipboardPaste}: the message is what
     * Neovim shows the user, an RPC error would only show a stack trace.
     */
    private Object onWrite(List<?> args) {
        Integer buf = args.isEmpty() ? null : toInt(args.get(0));
        if (buf == null) {
            return DocumentWrite.Result.failed("Eclipse got a write request without a buffer number").toRpc();
        }
        DocumentWrite.Request request = DocumentWrite.Request.of(stringAt(args, 1), stringAt(args, 2), stringAt(args, 3),
                intAt(args, 4), intAt(args, 5), args.size() > 6 && Boolean.TRUE.equals(args.get(6)));
        try {
            return sink.onWrite(buf, request).toRpc();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Saving buffer " + buf + " for Neovim failed", e);
            return DocumentWrite.Result.failed("Eclipse could not save the file: " + e.getMessage()).toRpc();
        }
    }

    /**
     * Payload: {@code [window, buffer, inFocusedFloat]}. Never throws, for the same reason as
     * {@link #onClipboardPaste}; without an answer Neovim's insert ends without the text, which then follows as
     * Eclipse's push.
     */
    private Object onTypedText(List<?> args) {
        Integer win = args.isEmpty() ? null : toInt(args.get(0));
        Integer buf = args.size() < 2 ? null : toInt(args.get(1));
        try {
            return sink.onTypedText(win == null ? EditorWindow.UNKNOWN : win, buf == null ? UNKNOWN_BUFFER : buf,
                    args.size() > 2 && Boolean.TRUE.equals(args.get(2)));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "The text of an insert was not given to Neovim as it ended", e);
            return null;
        }
    }

    /** Payload: {@code [ok, problem]}. */
    private static String problem(List<?> args) {
        boolean ok = !args.isEmpty() && Boolean.TRUE.equals(args.get(0));
        String problem = args.size() > 1 ? String.valueOf(args.get(1)) : "";
        return ok ? "" : problem.isEmpty() ? "no reason given" : problem;
    }

    /** Payload: {@code [name, count]}, or {@code [name, count, step]} for Back and Forward (see {@link IdeAction}). */
    private void onAction(List<?> args) {
        if (!args.isEmpty() && args.get(0) != null) {
            Integer count = args.size() >= 2 ? toInt(args.get(1)) : null;
            Integer step = args.size() >= 3 ? toInt(args.get(2)) : null;
            sink.onIdeAction(new IdeAction(String.valueOf(args.get(0)), count == null ? 0 : Math.max(0, count),
                    step == null ? 0 : Math.max(0, step)));
        }
    }

    /**
     * Payload: {@code [name, bang, args, window, buffer, id, limitMs]}, as {@code LuaScripts.HOST_COMMANDS}'
     * one sender ({@code tell}) always sends it ({@code ["edit", false, ["/ws/a.txt"], 1004, 7, 3, 8000]}):
     * the window and buffer it ran in, and the id of the answer Neovim waits for (0: none) with its
     * limit. Any other shape is no command of the plug-in's and is dropped with a log line. A name
     * or arguments Eclipse does not take are refused with Neovim's error for them
     * ({@link Sink#onCommandRefused}): the Lua side checks the same table first, so this happens only
     * for a hand-written {@code :Eclipse} it let through.
     */
    private void onCommand(List<?> args) {
        if (args.size() != COMMAND_VALUES || args.get(0) == null) {
            LOG.warning(() -> "Ignored eclipse_command " + args);
            return;
        }
        String name = String.valueOf(args.get(0));
        boolean bang = Boolean.TRUE.equals(args.get(1));
        List<String> commandArgs = toStringList(args.get(2));
        // The sixth and seventh: Neovim waits for this command, at most so many milliseconds.
        Integer id = toInt(args.get(5));
        Integer limitMs = toInt(args.get(6));
        boolean waits = id != null && id > 0 && limitMs != null && limitMs > 0;
        HostCommand command = HostCommand.of(name, bang, commandArgs);
        if (command == null) {
            sink.onCommandRefused(HostCommand.refusal(name, bang, commandArgs), waits ? id : 0);
            return;
        }
        HostCommand ran = whereItRan(command, args);
        sink.onHostCommand(waits ? ran.awaited(id) : ran);
        if (waits) { // whatever becomes of the command: Neovim waits for an answer to each
            sink.onCommandWait(id, limitMs);
        }
    }

    /** The values of an {@code eclipse_command} ({@link #onCommand}). */
    private static final int COMMAND_VALUES = 7;

    /**
     * {@code command} with the window (the fourth value) and the buffer (the fifth) it ran in; one
     * that is not a number of 1 or more leaves the command without, which the attached editor takes.
     */
    private static HostCommand whereItRan(HostCommand command, List<?> args) {
        Integer win = toInt(args.get(3));
        HostCommand ran = win == null || win < 1 ? command : command.from(win);
        Integer buffer = toInt(args.get(4));
        return buffer == null || buffer < 1 ? ran : ran.in(buffer);
    }

    /**
     * Payload: {@code [kind, arg, bang]}, as {@code :Eproblems! warning} sends it
     * ({@code ["problems", "warning", true]}). An unknown kind is dropped.
     */
    private void onQuickfix(List<?> args) {
        QuickfixEntries.Kind kind = args.isEmpty() ? null : QuickfixEntries.Kind.of(String.valueOf(args.get(0)));
        if (kind == null) {
            LOG.warning(() -> "Ignored eclipse_quickfix " + args);
            return;
        }
        String arg = args.size() > 1 && args.get(1) instanceof String text ? text : "";
        sink.onQuickfix(kind, arg, args.size() > 2 && Boolean.TRUE.equals(args.get(2)));
    }

    /** Payload: {@code [kind]} ({@code ["tasks"]}). An unknown kind is dropped. */
    private void onShowView(List<?> args) {
        QuickfixEntries.Kind kind = args.isEmpty() ? null : QuickfixEntries.Kind.of(String.valueOf(args.get(0)));
        if (kind != null) {
            sink.onShowView(kind);
        }
    }

    /**
     * Payload: {@code [bufnr, changedtick, firstline, lastline, linedata, more]}.
     *
     * <p>An event whose {@code changedtick} is nil is a <em>preview</em>, not a change: while you
     * type {@code :%s/a/X/g}, Neovim's {@code 'inccommand'} (on by default) shows the substitution
     * in the window, and the buffer itself stays as it was ({@code :help nvim_buf_lines_event}: "the
     * screen lines (display) changed but not the buffer contents"). Neovim sends no event when the
     * preview ends, by Esc or by the next preview replacing it, because the buffer never changed. So
     * a preview applied to Eclipse's document would stay there: the editor dirty, an undo step
     * recorded, and after Esc a document that differs from Neovim's buffer and that a save would
     * write (found 2026-10-30). It is dropped; Enter makes the real change, which comes with its
     * changedtick. Eclipse therefore shows no live preview of {@code :s}.
     */
    private void onBufLines(List<?> args) {
        if (args.size() < 5 || args.get(1) == null) {
            return;
        }
        Integer first = toInt(args.get(2));
        Integer last = toInt(args.get(3));
        if (first == null || last == null) {
            return;
        }
        Integer buf = bufferNumber(args.get(0));
        sink.onBufferLines(buf == null ? UNKNOWN_BUFFER : buf, first, last, toStringList(args.get(4)));
    }

    /**
     * The buffer number in an event: Neovim sends the buffer as a handle (a MessagePack extension
     * value, decoded into a {@link Handle}); a plain number is accepted too.
     */
    static Integer bufferNumber(Object raw) {
        if (raw instanceof Handle handle && handle.kind() == Handle.Kind.BUFFER) {
            return handle.intId();
        }
        return toInt(raw);
    }

    private static List<String> toStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                out.add(String.valueOf(o));
            }
        } else if (raw != null) {
            out.add(String.valueOf(raw));
        }
        return out;
    }

    /** The argument at {@code index} as text, or "" when there is none (or it is nil). */
    private static String stringAt(List<?> args, int index) {
        return args.size() > index && args.get(index) != null ? String.valueOf(args.get(index)) : "";
    }

    /** The argument at {@code index} as a number, or 0 when there is none. */
    private static int intAt(List<?> args, int index) {
        Integer value = args.size() > index ? toInt(args.get(index)) : null;
        return value == null ? 0 : value;
    }

    private static Integer toInt(Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.valueOf(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
