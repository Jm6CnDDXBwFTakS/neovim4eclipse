// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.List;
import java.util.function.Consumer;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineEndings;

/**
 * What keeping an Eclipse document that is <em>not</em> attached in step with its Neovim buffer
 * needs from the session ({@code sync/UnattachedDocumentSync}). {@link BufferPort} is the same for
 * the attached document.
 *
 * <h2>Why documents that are not attached change</h2>
 * Only one document is attached (Neovim has one window), but every open document keeps its buffer,
 * and Neovim can change any of them: {@code :bufdo %s/old/new/g} edits every buffer in turn,
 * {@code :argdo} and {@code :cdo} do the same for their lists, and a plug-in in the user's config
 * may call {@code nvim_buf_set_lines} on any buffer. The other way, Eclipse changes documents whose
 * editor is in the background: a rename refactoring edits every file that uses the name. Each such
 * change has to reach the other side, or the next edit there would be made at stale line numbers,
 * or the attach push would overwrite it.
 *
 * <p>An interface (rather than the whole {@link NeovimSession}) so that the sync class is tested
 * with a small fake in {@code tests/text}. {@link NeovimSession} implements it.
 */
public interface DocumentBufferPort {

    /**
     * Makes the document's buffer if this Neovim has none yet, in no window: the editor is in the
     * background, and Neovim new. {@link #setDocumentBufferLines} then loads the text. Blocking RPC:
     * input thread.
     *
     * @throws LateAnswerException when a plug-in's handler waits as the buffer is made; the same call
     *                             again, once it is over, takes that buffer
     */
    void openDocumentBuffer(DocumentBuffer buffer) throws Exception;

    /**
     * Makes the text of {@code buffer} equal to {@code lines}, attached or not, changing only the
     * lines that differ (so undo history and marks of the others survive). Neovim's line events for
     * this write are not reported: they would echo it back. A change Neovim makes to the buffer
     * by itself is reported, even one that comes just before or after the write
     * ({@link LuaScripts#SET_DOCUMENT_LINES}). Blocking RPC: call on the session's
     * input thread, that is, from work given to {@link #runAsync}.
     *
     * @param written run when Neovim's answer to the write arrives, also one that comes after this gave up
     *                waiting, on the thread that delivers Neovim's changes: every change delivered before is
     *                from before the write, every one after it was made to the written lines
     *                ({@link BufferPort#setBufferLines}). Must not block
     * @return {@code false}, having done nothing, when the buffer does not exist in this session
     *         (never attached, wiped, or from a Neovim that was restarted), or when Neovim had changed
     *         the file before an editor showed it: the next attach takes that text
     *         ({@link NeovimSession#takeChangedText}). Into a buffer without the document's text yet,
     *         this is the first load, which is no undo step
     */
    boolean setDocumentBufferLines(DocumentBuffer buffer, List<String> lines, Runnable written) throws Exception;

    /**
     * Runs {@code work} on the input thread, after every key and command queued before it.
     *
     * @param what short description for the log, should {@code work} fail
     */
    void runAsync(String what, Runnable work);

    /**
     * Says whether an editor's synchronizer mirrors this document now. Neovim may still be in its
     * window after the editor let go: a command half typed at an editor switch is finished there by
     * the next key, and that change must reach the document through the unattached route. Nothing
     * by default.
     */
    default void setEditorMirrors(DocumentBuffer buffer, boolean mirrors) {
    }

    /**
     * Says how the document's lines end, also when Neovim was told the same before (it may have changed the
     * option): Neovim's {@code 'fileformat'} follows it. Any thread; returns at once. Nothing by default.
     */
    default void setFileFormat(DocumentBuffer buffer, LineEndings.Format format) {
    }

    /**
     * Whether document work is held because Neovim waits for the rest of a command
     * ({@code NeovimSession.runAsync}). An Eclipse change waiting for its push then makes Neovim's
     * line numbers stale: the synchronizers drop Neovim's change, and the push restores its buffer.
     * (The attached editor applies a macro's change, which says where its lines are:
     * {@link BufferChange#asLines}.)
     */
    default boolean isHoldingDocumentWork() {
        return false;
    }

    /**
     * Notifies {@code listener} (on the RPC thread, in Neovim's order) of each change Neovim makes to
     * {@code buffer} while it is not attached. One listener per buffer: a second one replaces the first.
     */
    void addUnattachedChangeListener(DocumentBuffer buffer, Consumer<BufferChange> listener);

    /** Removes {@code listener}, if it is still the one registered for {@code buffer}. */
    void removeUnattachedChangeListener(DocumentBuffer buffer, Consumer<BufferChange> listener);
}
