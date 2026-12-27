// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.function.BooleanSupplier;

/**
 * Eclipse's caret in an insert Eclipse types, and whether a plug-in that ended that insert moved
 * Neovim's cursor away from it. The comparison is made in Neovim, with a mark:
 * {@code core/lua/typed_caret.lua}, whose comments say how. This class knows which insert a caret move
 * belongs to, so that a mark from an earlier insert is never compared with.
 *
 * <p>Example: "AB" typed before "alpha", then a plug-in's {@code <Esc>o}. The mark is on "alpha", the
 * cursor on the new line: {@link #movedByNeovim}. "AB" is written to Neovim, {@link #keepCursor} leaves the
 * cursor on the new line, and the caret follows it there. After a plain {@code stopinsert} the cursor
 * is at the mark, and goes to the caret.
 *
 * <p>Not thread-safe: the session's input thread only, except {@link #currentInsert()}.
 */
final class TypedCaret {

    /** {@link #currentInsert()} when Eclipse types none, and {@link #placedIn} when nothing was placed. */
    static final long NONE = -1;

    /** The calls to {@code core/lua/typed_caret.lua}, for the attached editor's window. Blocking, on the input thread. */
    interface Neovim {
        /**
         * @param again whether the last placing was in the same insert
         * @param ended whether that insert has ended
         * @return the cursor now, or {@code null} if Neovim did not say
         */
        CursorPos place(int line1Based, int col0Based, boolean again, boolean ended) throws Exception;

        boolean moved() throws Exception;

        boolean keep(int caretLine1Based) throws Exception;
    }

    private final Neovim nvim;
    private final StateSync state;
    private final BooleanSupplier neovimTypes;
    /** The typing generation ({@link StateSync#typingGeneration()}) of the last {@link #place}; {@link #NONE} after any other move. */
    private long placedIn = NONE;

    /** @param neovimTypes whether Neovim types the insert there is ({@link KeyInput#isNeovimDrivenInsert}) */
    TypedCaret(Neovim nvim, StateSync state, BooleanSupplier neovimTypes) {
        this.nvim = nvim;
        this.state = state;
        this.neovimTypes = neovimTypes;
    }

    /** The insert Eclipse types now, for {@link #place}, or {@link #NONE}. Read as the caret moves. Any thread. */
    long currentInsert() {
        long insert = state.typingGeneration(); // before the mode: a change in between makes it out of date
        return state.isTypingMode() && !neovimTypes.getAsBoolean() ? insert : NONE;
    }

    /**
     * Moves Neovim's cursor to the caret, unless the insert it moved in has ended since and a
     * plug-in moved the cursor. Blocking RPC.
     *
     * @param insert {@link #currentInsert()} as the caret moved, not {@link #NONE}
     */
    void place(int line1Based, int col0Based, long insert) throws Exception {
        boolean ended = insert != state.typingGeneration();
        CursorPos cursor = nvim.place(line1Based, col0Based, placedIn == insert, ended);
        placedIn = insert;
        if (cursor != null) {
            state.rememberCursor(cursor);
        }
    }

    /** Neovim's cursor was placed for another reason (a click, Esc's work): the mark says nothing now. */
    void forget() {
        placedIn = NONE;
    }

    /**
     * Whether Neovim's cursor was moved since the caret was last placed in the insert that ended; false if
     * none was placed in it. Before the typed text is written. Blocking RPC.
     *
     * @param endedInsert {@link StateSync#endedInsert} as that end was reported: by now the plug-in may have
     *                    typed an insert of its own ({@code <Esc>ofoo<Esc>}), which ended last
     */
    boolean movedByNeovim(long endedInsert) throws Exception {
        boolean known = placedIn != NONE && placedIn >= endedInsert;
        placedIn = NONE;
        return known && nvim.moved();
    }

    /**
     * Leaves the cursor where {@link #movedByNeovim} found it, now that the typed text is written. Blocking RPC.
     *
     * @param caretLine1Based the line of Eclipse's caret
     * @return whether it stays there; if not, it belongs at the caret
     */
    boolean keepCursor(int caretLine1Based) throws Exception {
        return nvim.keep(caretLine1Based);
    }
}
