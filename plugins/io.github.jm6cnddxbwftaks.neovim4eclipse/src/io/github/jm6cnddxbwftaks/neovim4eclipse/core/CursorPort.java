// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

/**
 * What following Eclipse's caret needs from the session: moving Neovim's cursor.
 *
 * <p>Positions are Neovim's: a 1-based line and a 0-based UTF-8 byte column (convert an Eclipse
 * offset with {@code editor/DocumentPositions}). An interface so that the caret glue
 * ({@code editor/CaretSync}) can be tested with a fake that records the positions.
 * {@link NeovimSession} implements it.
 */
public interface CursorPort {

    /** Queues a cursor move; any thread, returns at once (e.g. after a mouse click in Eclipse). */
    void setCursorAsync(int line1Based, int col0Based);

    /** Moves the cursor now. Blocking RPC: call on the session's input thread only. */
    void setCursor(int line1Based, int col0Based) throws Exception;

    /**
     * Follows Eclipse's selection now, after a change of Eclipse's: outside visual mode the cursor
     * goes to its first character, as {@link #setCursor}. In visual mode Neovim's selection becomes
     * Eclipse's ({@code v}, {@code V}), or ends when Eclipse has none, or it is a block
     * ({@code Ctrl-V}), which Eclipse cannot select. Example: {@code Vj} on lines 2 and 3, moved
     * down with Alt+Down: Neovim then has lines 3 and 4 selected, and {@code d} deletes what is
     * marked. Blocking RPC: call on the session's input thread only.
     */
    default void followSelection(EclipseSelection selection) throws Exception {
        setCursor(selection.first().line1Based(), selection.first().col0Based());
    }

    /** Queues {@link #followSelection}, as {@link #setCursorAsync}; any thread. */
    default void followSelectionAsync(EclipseSelection selection) {
        setCursorAsync(selection.first().line1Based(), selection.first().col0Based());
    }
}
