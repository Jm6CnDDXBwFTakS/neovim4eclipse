// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Mode;

/**
 * Which insert a caret move belongs to, as {@link TypedCaret} tells Neovim. What Neovim does with it is
 * typed_caret_spec.lua. {@link StateSync} is the real one, told modes as Neovim reports them.
 */
class TypedCaretTest {

    /** Records the calls; says that a plug-in moved the cursor. */
    private final List<String> calls = new ArrayList<>();
    private final TypedCaret.Neovim nvim = new TypedCaret.Neovim() {
        @Override
        public CursorPos place(int line1Based, int col0Based, boolean again, boolean ended) {
            calls.add(line1Based + ":" + col0Based + (again ? " again" : "") + (ended ? " ended" : ""));
            return new CursorPos(line1Based, col0Based);
        }

        @Override
        public boolean moved() {
            calls.add("moved?");
            return true;
        }

        @Override
        public boolean keep(int caretLine1Based) {
            return true;
        }
    };
    private final StateSync state = new StateSync(new StateSync.Neovim() {
        @Override
        public Mode getMode() {
            throw new IllegalStateException("not asked in these tests");
        }

        @Override
        public Object stateSnapshot(boolean statusLine, boolean folds) {
            throw new IllegalStateException("not asked in these tests");
        }

        @Override
        public List<String> bufferLines() {
            throw new IllegalStateException("not asked in these tests");
        }
    }, new StateSync.Listeners() {
        @Override
        public void mode(String mode) {
        }

        @Override
        public void cursor(CursorPos cursor) {
        }

        @Override
        public void selection(VisualSelection selection) {
        }

        @Override
        public void folds(FoldState folds) {
        }

        @Override
        public boolean bufferChange(BufferChange change) {
            return true;
        }
    }, new StatusTracker(), (winid, bufnr) -> true, mode -> { });
    private boolean neovimTypes;
    private final TypedCaret caret = new TypedCaret(nvim, state, () -> neovimTypes);

    @Test
    void onlyAnInsertEclipseTypesHasACaret() {
        assertEquals(TypedCaret.NONE, caret.currentInsert());
        state.dispatchMode("i");
        assertNotEquals(TypedCaret.NONE, caret.currentInsert());
        neovimTypes = true;
        assertEquals(TypedCaret.NONE, caret.currentInsert());
    }

    @Test
    void aMoveSentInAnInsertThatEndedSaysSo() throws Exception {
        state.dispatchMode("i");
        long insert = caret.currentInsert();
        caret.place(1, 1, insert);
        caret.place(1, 2, insert);
        state.dispatchMode("n");
        state.dispatchMode("i"); // the plug-in began the next one at once
        caret.place(1, 3, insert);
        caret.place(1, 4, caret.currentInsert());
        assertEquals(List.of("1:1", "1:2 again", "1:3 again ended", "1:4"), calls);
        assertEquals(new CursorPos(1, 4), state.lastCursor());
    }

    @Test
    void neovimIsAskedOnlyIfTheCaretWasPlacedInTheInsertThatEnded() throws Exception {
        state.dispatchMode("i");
        assertFalse(caret.movedByNeovim(end()), "nothing was placed");

        state.dispatchMode("i");
        caret.place(1, 1, caret.currentInsert());
        long ended = end();
        assertTrue(caret.movedByNeovim(ended));
        assertFalse(caret.movedByNeovim(ended), "asked once per insert");

        state.dispatchMode("i");
        caret.place(1, 1, caret.currentInsert());
        caret.forget(); // a click
        assertFalse(caret.movedByNeovim(end()), "the cursor was placed for another reason since");

        state.dispatchMode("i");
        caret.place(1, 1, caret.currentInsert());
        end();
        state.dispatchMode("i");
        assertFalse(caret.movedByNeovim(end()), "the mark is of the insert before");
        assertEquals(List.of("1:1", "moved?", "1:1", "1:1"), calls);
    }

    /** A plug-in's {@code <Esc>ofoo<Esc>}: its own insert has ended too by the time the typed text is pushed. */
    @Test
    void anInsertThePluginTypedSinceChangesNothing() throws Exception {
        state.dispatchMode("i");
        caret.place(1, 1, caret.currentInsert());
        long ended = end();
        state.dispatchMode("i");
        end();
        assertTrue(caret.movedByNeovim(ended));
    }

    /** Neovim reports the end of the insert; which one it was, as the editor reads it then. */
    private long end() {
        state.dispatchMode("n");
        return state.endedInsert();
    }
}
