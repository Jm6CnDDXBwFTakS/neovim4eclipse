// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The Neovim API functions the plug-in calls, and nothing more.
 *
 * <p>Each method sends one msgpack-rpc request and returns a future of the answer; the method names
 * are Neovim's own without the {@code nvim_} prefix, so {@link #bufSetLines} is
 * {@code nvim_buf_set_lines} and {@code :help nvim_buf_set_lines()} documents it. Buffers and
 * windows are passed as {@link Handle}s, so the interface is as flat as Neovim's C API.
 *
 * <p>Why the plug-in has its own interface: the code that uses it ({@code NeovimSession},
 * {@code DocumentBuffers}) then does not depend on how the messages travel, which is how the
 * neovim-java library could be swapped for our own client ({@code docs/design/RPC_CLIENT.md}); tests can
 * also fake it. {@link MsgpackNeovimApi} implements it. Adding a function is one method here and
 * one there.
 *
 * <p>Thread rules: any thread may call these methods, but waiting for a future blocks, so it is done
 * on the session's input thread ({@code Rpc.await}), never on the SWT UI thread. A failed call
 * completes the future exceptionally with Neovim's message ({@code E94: ...}) somewhere in the cause
 * chain ({@code Rpc.errorMessage} finds it).
 *
 * <p>Dictionaries that Neovim takes as options are plain {@code Map}s with Neovim's key names, as
 * {@code :help} documents them; for example {@link #uiAttach}'s {@code {"rgb": false}}.
 */
public interface NeovimApi {

    /**
     * {@code nvim_exec_lua(code, args)}: runs a Lua chunk; inside it, {@code ...} are the arguments.
     * The answer is what the chunk returns, decoded into plain Java values (lists, maps, strings,
     * numbers, booleans, {@code null}).
     *
     * <p>An argument may be a list (of strings, or of lists), which the chunk gets as one Lua table.
     * Send data whose length the user's files decide that way, never as one argument each: Lua
     * holds {@code ...} on its stack, so Neovim 0.12.6 fails with "stack overflow" from about
     * 33,000 arguments (with {@code { ... }} in the chunk) and the embedded Neovim exits from
     * about 65,500, before the chunk runs (file-by-file security review of 0.2.1: a file of 70,000
     * lines made the shared Neovim exit when it opened). Example: a document's lines go as
     * {@code List.of(lines)}, and the chunk reads them with {@code local lines = ...}.
     */
    CompletableFuture<Object> execLua(String code, List<?> args);

    /**
     * {@link #execLua(String, List)}, and runs {@code answered} at the answer's place among Neovim's
     * messages, on the reader thread: what Neovim sent before the chunk ended is handled by then,
     * and nothing it sent later is ({@link RpcChannel#request(Runnable, String, Object...)}).
     *
     * @param answered must not block or throw; not run when the chunk fails
     */
    CompletableFuture<Object> execLua(String code, List<?> args, Runnable answered);

    /** {@code nvim_command(command)}: runs an Ex command, as if typed after {@code :}. */
    CompletableFuture<Void> command(String command);

    /**
     * {@code nvim_input(keys)}: queues keys as if typed, in key notation ({@code "<Esc>dd"}).
     * Answers at once with the number of bytes queued, before Neovim has processed them.
     */
    CompletableFuture<Integer> input(String keys);

    /**
     * {@code nvim_input_mouse(button, action, modifier, grid, row, col)}: a mouse event on a cell of
     * grid {@code grid} (with {@code ext_multigrid}, the window's own grid; 0 is the whole screen),
     * queued as typed input, so Neovim counts multiple clicks and drags itself. Example: a click on
     * row 2, column 5 of grid 4 is {@code ("left", "press", "", 4, 2, 5)} and the matching release;
     * the wheel turned up is {@code ("wheel", "up", "", 4, 2, 5)}.
     *
     * @param modifier Neovim's modifier letters ({@code "S"}, {@code "C"}, {@code "A"}, combined),
     *                 or {@code ""}
     */
    CompletableFuture<Void> inputMouse(String button, String action, String modifier, int grid, int row, int col);

    /**
     * {@code nvim_set_client_info(name, version, type, methods, attributes)}: tells Neovim who is on
     * this channel; {@code :lua =vim.api.nvim_get_chan_info(n).client} shows it.
     *
     * @param version    {@code {"major": 1, "minor": 2, "patch": 3, "prerelease": "..."}}
     *                   ({@code prerelease} optional)
     * @param type       {@code "remote"}, {@code "ui"}, {@code "embedder"}, {@code "host"} or
     *                   {@code "plugin"}
     * @param methods    the RPC methods this client offers, by name; empty for us
     * @param attributes optional {@code website}, {@code license}, {@code logo}
     */
    CompletableFuture<Void> setClientInfo(String name, Map<String, Object> version, String type,
            Map<String, Object> methods, Map<String, Object> attributes);

    /**
     * {@code nvim_chan_set(0, {detach = detach})} (Neovim 0.13): whether Neovim runs on when this
     * channel closes ({@code true}) or exits ({@code false}, as when the last such channel closes).
     * Channel 0 is this channel, the one the request comes over; a Lua script run through
     * {@code nvim_exec_lua} has no such channel, so this is a request of its own.
     */
    CompletableFuture<Void> setChannelDetach(boolean detach);

    /**
     * {@code nvim_ui_attach(width, height, options)}: registers this channel as a UI, which makes
     * Neovim send {@code redraw} notifications (ignored here). Needed under {@code --embed}: without
     * a UI, Neovim does not process {@code nvim_input} reliably.
     *
     * @param options for example {@code {"rgb": false, "ext_cmdline": false}}; mind that {@code rgb}
     *                defaults to {@code true}
     */
    CompletableFuture<Void> uiAttach(int width, int height, Map<String, Object> options);

    /**
     * {@code nvim_ui_try_resize(width, height)}: asks Neovim to make this UI's screen
     * {@code width} × {@code height} cells. Neovim resizes its windows to fit (the screen is the
     * smallest of all attached UIs; the plug-in is the only one), so {@code &lines},
     * {@code &columns} and {@code winheight(0)} change, and {@code VimResized} fires. Example:
     * {@code uiTryResize(104, 41)} for an editor of 100 × 40 with a status line and line numbers
     * (docs/design/VIEWPORT.md).
     */
    CompletableFuture<Void> uiTryResize(int width, int height);

    /** {@code nvim_get_mode()}: answered even while Neovim waits for the rest of a command. */
    CompletableFuture<Mode> getMode();

    /** {@code nvim_set_var(name, value)}: sets the global variable {@code g:name}. */
    CompletableFuture<Void> setVar(String name, Object value);

    /**
     * The caller's own channel ID: {@code nvim_get_chan_info(0).id} (channel 0 means "this
     * channel"). Lua code passes it to {@code vim.rpcnotify} and {@code vim.rpcrequest} to reach the
     * plug-in. The only field of {@code nvim_get_chan_info} the plug-in reads.
     */
    CompletableFuture<Integer> getChannelId();

    /** {@code nvim_create_buf(listed, scratch)}: a new, empty buffer. */
    CompletableFuture<Handle> createBuf(boolean listed, boolean scratch);

    /** {@code nvim_set_current_buf(buffer)}: shows {@code buffer} in the current window. */
    CompletableFuture<Void> setCurrentBuf(Handle buffer);

    /**
     * {@code nvim_buf_attach(buffer, send_buffer, {})}: from now on Neovim sends an
     * {@code nvim_buf_lines_event} notification for every change to {@code buffer}; with
     * {@code sendBuffer}, the first one holds the whole buffer.
     */
    CompletableFuture<Boolean> bufAttach(Handle buffer, boolean sendBuffer);

    /** {@code nvim_buf_set_name(buffer, name)}: fails if another buffer has that name already. */
    CompletableFuture<Void> bufSetName(Handle buffer, String name);

    /**
     * {@code nvim_buf_delete(buffer, {force = force, unload = unload})}: wipes the buffer (with
     * {@code unload}, only unloads it); {@code force} discards unsaved changes.
     */
    CompletableFuture<Void> bufDelete(Handle buffer, boolean force, boolean unload);

    /**
     * {@code nvim_buf_get_lines(buffer, start, end, strict)}: lines {@code start} (0-based) up to
     * {@code end} (exclusive; -1 is the end of the buffer), without line endings.
     */
    CompletableFuture<List<String>> bufGetLines(Handle buffer, int start, int end, boolean strict);

    /**
     * {@link #bufGetLines(Handle, int, int, boolean)}, and gives {@code read} the lines at the answer's
     * place among Neovim's messages, as {@link #execLua(String, List, Runnable)} does: line events
     * handled before are in the lines, later ones are not.
     *
     * @return done once {@code read} has run; failed if the request failed or {@code read} threw
     */
    CompletableFuture<Void> bufGetLines(Handle buffer, int start, int end, boolean strict, Consumer<List<String>> read);

    /**
     * {@code nvim_buf_set_lines(buffer, start, end, strict, lines)}: replaces lines {@code start} to
     * {@code end} (as in {@link #bufGetLines}) with {@code lines}. Example: {@code (buf, 1, 1, false,
     * ["x"])} inserts {@code x} as the second line.
     */
    CompletableFuture<Void> bufSetLines(Handle buffer, int start, int end, boolean strict, List<String> lines);

    /** {@code nvim_buf_line_count(buffer)}: how many lines it has, 1 for an empty buffer. */
    CompletableFuture<Integer> bufLineCount(Handle buffer);

    /** {@code nvim_win_get_cursor(window)}: see {@link WinCursor} for the bases. */
    CompletableFuture<WinCursor> winGetCursor(Handle window);

    /** {@code nvim_win_set_cursor(window, [row, col])}: see {@link WinCursor} for the bases. */
    CompletableFuture<Void> winSetCursor(Handle window, WinCursor cursor);
}
