// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * What keeping one Eclipse document in step with Neovim's buffer needs from the session: write the
 * buffer, queue work after the keys already sent, and hear about Neovim's own changes.
 *
 * <p>An interface (rather than the whole {@link NeovimSession}) so that the synchronizer
 * ({@code sync/BufferSynchronizer}) can be tested with a small fake that records the pushed lines
 * and runs queued work when the test says so. {@link NeovimSession} implements it.
 */
public interface BufferPort {

    /**
     * Makes the attached buffer's text equal to {@code lines}. Blocking RPC: call on the session's
     * input thread, that is, from work given to {@link #runAsync}.
     *
     * @param written run when Neovim's answer to the write arrives, on the thread that delivers its
     *                changes ({@link #addBufferChangeListener}): every change delivered before is
     *                from before the write (or its echo), every one after it was made to the
     *                written lines. Must not block. Not run when Neovim refuses the write
     *                ({@code E565} while an {@code <expr>} mapping waits, say): the buffer then has
     *                the lines from before, and this method throws
     * @return the buffer's lines as the push found them, for telling a repair from an ordinary push
     *         ({@code util/ChangedLines.Known}); {@code null} when the push loaded a new buffer, which
     *         had nothing to compare
     */
    List<String> setBufferLines(List<String> lines, Runnable written) throws Exception;

    /**
     * Whether the attached buffer, which {@link #setBufferLines} and {@link #setBufferRegion} write to, is
     * the one of a document other than {@code buffer}'s. Example: Neovim did not answer in time as an editor
     * came to the front, and has no buffer for its document yet: the attached one is still the last
     * editor's, and a push would put this document's text there. Not the home buffer, which is no
     * document's: it serves an editor whose own buffer was wiped in Neovim and which the user kept. On the
     * input thread, where that changes, so the answer holds until the push is made.
     */
    default boolean isOtherDocumentAttached(DocumentBuffer buffer) {
        return false;
    }

    /**
     * Makes part of the attached buffer equal to {@code lines}: its lines from {@code first} up to,
     * not including, its last {@code unchangedAtEnd} lines, which stay as they are. Only the lines
     * that differ inside that part are written. For a push of just the lines typed in insert mode
     * ({@code util/ChangedLines}). Blocking RPC: input thread, as {@link #setBufferLines}.
     *
     * @return {@code false} if the buffer cannot be written this way (its first push, or the part is
     *         not inside it): the caller then pushes the whole document
     */
    default boolean setBufferRegion(int first, int unchangedAtEnd, List<String> lines) throws Exception {
        return false;
    }

    /**
     * Splits lines of {@code buffer} that hold carriage returns into the lines Eclipse's document
     * shows them as, and keeps Neovim's cursor on the part it was in
     * ({@link LuaScripts#SPLIT_LINE_BREAKS}). A line that no longer reads as its parts joined by
     * {@code \r} (a key changed it since) is left alone. When the buffer is the attached one, shown
     * in its window, the new cursor is reported as Neovim's. Blocking RPC: input thread, as
     * {@link #setBufferLines}.
     *
     * <p>The buffer is named, not taken to be the attached one: the split runs on the input thread
     * after the keys sent before it, and the user may have switched editors in between. Example:
     * {@code Ctrl-V Ctrl-M} in one editor, then a click into another before the split runs: the
     * first editor's buffer is split, not the second's.
     *
     * @param buffer the document's buffer; {@code null} for the attached buffer (the home buffer,
     *               which has no document of its own)
     * @param parts  by Neovim line number (0-based), the lines it becomes; example: {@code 1 ->
     *               ["beta1", "2x"]} for {@code "beta1\r2x"}
     */
    default void splitLineBreaks(DocumentBuffer buffer, Map<Integer, List<String>> parts) throws Exception {
    }

    /**
     * Runs {@code work} on the input thread, after every key and command queued before it.
     *
     * @param what short description for the log, should {@code work} fail
     */
    void runAsync(String what, Runnable work);

    /**
     * Runs {@code work} on the input thread as soon as Neovim has handled the key it is at, before the
     * next one and before an insert the key began is Eclipse's to type; {@link #runAsync} would run it
     * behind every key typed ahead. For a push of what Eclipse did in answer to the key's own change:
     * call it from that change's delivery ({@link #addBufferChangeListener}). A second call replaces
     * the first.
     *
     * <p>Only an earlier chance, not a promise: a change that no key made (a plug-in's timer) leaves
     * {@code work} waiting for a next key. So queue the same work with {@link #runAsync} too, and let
     * whichever comes second do nothing. Nothing by default.
     */
    default void runBeforeNextKey(Runnable work) {
    }

    /**
     * Waits until the handlers a plug-in's end of an insert set off have run, keys it fed included, so that
     * what they change is in the document before Eclipse's text is written over Neovim's. Example: an
     * {@code InsertLeave} handler waits a few ms in {@code vim.wait()} and then changes a line. Not
     * for a prompt, and for a handler that waits for a key (2 s) no longer than Esc does. Blocking RPC:
     * call on the session's input thread. Nothing by default.
     */
    default void awaitInsertLeaveHandlers() {
    }

    /**
     * Whether document work is held because Neovim waits for the rest of a command
     * ({@code NeovimSession.runAsync}). An Eclipse change waiting for its push then makes Neovim's
     * line numbers stale: the synchronizers drop Neovim's change, and the push restores its buffer.
     * (Not a macro's change, which says where its lines are: {@link BufferChange#asLines}.)
     */
    default boolean isHoldingDocumentWork() {
        return false;
    }

    /** Notified (on a session thread) of each change Neovim makes to the attached buffer. */
    void addBufferChangeListener(Consumer<BufferChange> listener);

    void removeBufferChangeListener(Consumer<BufferChange> listener);

    /**
     * Notified (on a session thread) after each key or other queued work, once Neovim has handled it
     * and every buffer change it caused was delivered ({@link NeovimSession#addInputHandledListener}).
     */
    void addInputHandledListener(Runnable listener);

    void removeInputHandledListener(Runnable listener);
}
