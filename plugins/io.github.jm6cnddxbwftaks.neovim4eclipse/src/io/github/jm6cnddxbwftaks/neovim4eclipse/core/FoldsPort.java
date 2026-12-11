// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.List;
import java.util.function.Consumer;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FoldRegions;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;

/**
 * What mirroring an editor's folds into Neovim needs from the session (docs/design/FOLDING.md):
 * whether folding is on, sending Eclipse's fold regions, and hearing which folds Neovim has closed.
 * An interface, rather than the whole {@link NeovimSession}, so that the editor's fold code is tested
 * with a small fake. {@link NeovimSession} implements it.
 *
 * <p>The flow, for {@code zc} on a method: the key reaches Neovim, which closes its fold; the state
 * read after the key lists that fold's index; a {@link #addFoldStateListener listener} collapses the
 * matching annotation in Eclipse. The other way, a fold collapsed with the mouse in Eclipse is sent
 * with {@link #setFoldsAsync} and closed in Neovim.
 */
public interface FoldsPort {

    /**
     * Whether Neovim mirrors Eclipse's folds: {@code true} unless the user's config sets
     * {@code vim.g.neovim4eclipse_folds = 0} (or {@code false}). Read once when the session starts;
     * when false, nothing else in this interface needs to be used, and none of it costs anything.
     */
    boolean foldsEnabled();

    /**
     * Replaces the folds of {@code buffer} in Neovim with {@code folds} ({@link FoldRegions#forNeovim}),
     * or, when {@code folding} is false (the editor cannot fold), turns folding off in Neovim's
     * window; an editor that folds may send no fold (zf is still its to make). On
     * the input thread, after every key and command queued before. Returns at once. Nothing happens
     * when folding is off, when the buffer does not exist or has no text yet, or when it is not the
     * buffer Neovim shows: folds belong to Neovim's window, so they are sent again when Eclipse shows
     * the editor. {@code list} numbers this list: Neovim keeps it with the folds and the fold state
     * listeners hear it with each report ({@link FoldState#list()}), so that a report about an older
     * list can be told apart. The folds named in {@code kept} keep Neovim's open or closed state
     * instead of {@code folds}', read from the fold each was in the list before
     * ({@link FoldRegions.Kept}: the folds Eclipse has not changed since Neovim's last report,
     * editor/FoldMirror); when a kept state differs from Eclipse's, or during {@code zn} a fold is
     * sent collapsed (Neovim shows every fold open), the state is published as after a key. {@code skipped} runs, on the session's thread (or at once, when nothing was queued),
     * when the folds were not set: the buffer missing or not in the editor's window, or a failure. It does not run when folding is
     * off (nothing reports folds then) or when the session closes first.
     */
    void setFoldsAsync(DocumentBuffer buffer, long list, boolean folding, List<FoldRegions.Fold> folds,
            FoldRegions.Kept kept, Runnable skipped);

    /**
     * Opens, in Neovim, the folds of {@code buffer} at these indexes (0-based, in fold list
     * {@code list}; nothing happens if the buffer has another one by then), one level each, where
     * each is still an outermost closed fold; every other fold keeps its state. For a collapse the
     * editor ignored, so that Neovim shows that fold as Eclipse does (editor/FoldMirror, "Folds
     * Eclipse refuses"). Queued and skipped as {@link #setFoldsAsync} is; returns at once. When the
     * reopen ran, the state is then read and published as after a key (the closed folds, which may
     * include folds that were hidden inside a reopened one, and the cursor), with a key's
     * conditions: Neovim not waiting for more keys, the editor's window current. Then {@code done}
     * runs, on the session's thread (or at once, when nothing was queued), whether the reopen ran,
     * was skipped (the buffer not in the editor's window) or failed: the caller knows the reopen is
     * no longer on its way. It does not run when the session closes first.
     */
    void reopenFoldsAsync(DocumentBuffer buffer, long list, List<Integer> indexes, Runnable done);

    /**
     * Hears the closed folds after each key and after a {@link #reopenFoldsAsync reopen} (on a session
     * thread; hop to the UI thread yourself).
     */
    void addFoldStateListener(Consumer<FoldState> listener);

    void removeFoldStateListener(Consumer<FoldState> listener);

    /**
     * Hears a fold-making or fold-deleting command typed in Neovim ({@code zf}, {@code zd},
     * {@code zE}, {@code :fold}) in a buffer whose folds Eclipse defines, for that buffer's editor to
     * carry out ({@code util/HandFolds}; on a session thread).
     */
    void addFoldCommandListener(Consumer<HandFolds.Command> listener);

    void removeFoldCommandListener(Consumer<HandFolds.Command> listener);

    /**
     * Hears that a push of Eclipse's lines changed the lines of the editor's buffer in Neovim (the
     * attached one; {@code SET_LINES_MARKED} answered {@code "changed"}, or a line was split as
     * Eclipse splits it, {@code SPLIT_LINE_BREAKS}), or that a reload replaced them (a plug-in's
     * {@code :edit!}, or {@code :bunload} and a read), with that buffer's number,
     * on the session's thread, before the session runs anything queued after the push. A push that
     * changed nothing is not heard.
     *
     * <p>Why: Neovim moves its manual folds and the plug-in's fold marks on such a push in its own
     * way, not as Eclipse moves its fold positions. A replaced last line shrinks the fold (Eclipse's
     * 4-7, Neovim's 4-6), and a replaced first line moves the mark to the next line. The editor may
     * send no new folds after the edit (the Generic Editor's folds move with the text), so
     * editor/FoldMirror sends them again (docs/design/FOLDING.md, 3.4).
     */
    void addLinesPushedListener(Consumer<Integer> listener);

    void removeLinesPushedListener(Consumer<Integer> listener);
}
