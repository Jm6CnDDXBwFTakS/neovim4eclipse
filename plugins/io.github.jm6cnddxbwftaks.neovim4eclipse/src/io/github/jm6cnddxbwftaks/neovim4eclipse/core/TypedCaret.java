// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.function.BooleanSupplier;

/**
 * Eclipse's caret in an insert Eclipse types, followed by Neovim's cursor. Each move belongs to the insert it was
 * made in: one that reaches the input thread after that insert has ended is dropped. A plug-in that ended it
 * may have moved Neovim's cursor on, and Neovim has had the caret since, with the typed text
 * ({@link TypedText}). Neovim makes the same check for a move on its way as the insert ends, and keeps a mark
 * at the caret, by which it can tell a cursor that a plug-in moved ({@code core/lua/typed_caret.lua}).
 *
 * <p>Example: "AB" typed before "alpha", then a plug-in's {@code <Esc>o}: the caret's move behind the "B"
 * must not take the cursor off the new line.
 */
final class TypedCaret {

    /** {@link #currentInsert()} when Eclipse types none. */
    static final long NONE = -1;

    /** The call to {@code core/lua/typed_caret.lua}, for the attached editor's window. Blocking, on the input thread. */
    @FunctionalInterface
    interface Neovim {
        /** @return the cursor now, or {@code null} if Neovim did not say */
        CursorPos place(int line1Based, int col0Based) throws Exception;
    }

    private final Neovim nvim;
    private final StateSync state;
    private final BooleanSupplier handedOver;

    /**
     * @param handedOver whether the insert there is, is not Eclipse's to type: Neovim types it
     *                   ({@link KeyInput#isNeovimDrivenInsert}), or the user's Esc or {@code Ctrl} key is on its way
     *                   ({@link KeyInput#isLeavingInsertMode}). Neovim's mode is still insert then, but the caret moves
     *                   for what comes behind that key: a click right after Esc, or Enter that accepts a rename and
     *                   puts the caret on the name's first letter
     */
    TypedCaret(Neovim nvim, StateSync state, BooleanSupplier handedOver) {
        this.nvim = nvim;
        this.state = state;
        this.handedOver = handedOver;
    }

    /** The insert Eclipse types now, for {@link #place}, or {@link #NONE}. Read as the caret moves. Any thread. */
    long currentInsert() {
        long insert = state.typingGeneration(); // before the mode: a change in between makes it out of date
        return state.isTypingMode() && !handedOver.getAsBoolean() ? insert : NONE;
    }

    /**
     * Moves Neovim's cursor to the caret, unless Eclipse's typing in that insert has ended since. Blocking RPC.
     *
     * @param insert {@link #currentInsert()} as the caret moved, not {@link #NONE}
     */
    void place(int line1Based, int col0Based, long insert) throws Exception {
        if (insert != state.typingGeneration()) {
            return;
        }
        CursorPos cursor = nvim.place(line1Based, col0Based);
        if (cursor != null) {
            state.rememberCursor(cursor);
        }
    }
}
