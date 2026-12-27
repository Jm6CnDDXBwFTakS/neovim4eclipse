// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Mode;

/**
 * Which insert a caret move belongs to, as {@link TypedCaret} tells Neovim. What Neovim does with it is
 * typed_caret_spec.lua. {@link StateSync} is the real one, told modes as Neovim reports them.
 */
class TypedCaretTest {

    private final List<String> calls = new ArrayList<>();
    private final TypedCaret.Neovim nvim = (line1Based, col0Based) -> {
        calls.add(line1Based + ":" + col0Based);
        return new CursorPos(line1Based, col0Based);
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
            return List.of();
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
            change.afterApply().run(); // the editor applies the sync at once
            return true;
        }
    }, new StatusTracker(), (winid, bufnr) -> true, mode -> { });
    private boolean neovimTypes;
    private final TypedCaret caret = new TypedCaret(nvim, state, () -> neovimTypes);

    /** An insert begins, and the editor has its text: Eclipse types. */
    private void insertBegins() {
        state.dispatchMode("i");
        state.syncBuffer();
    }

    @Test
    void onlyAnInsertEclipseTypesHasACaret() {
        assertEquals(TypedCaret.NONE, caret.currentInsert());
        state.dispatchMode("i");
        assertEquals(TypedCaret.NONE, caret.currentInsert(), "keys go to Neovim until the editor has its text");
        state.syncBuffer();
        assertNotEquals(TypedCaret.NONE, caret.currentInsert());
        neovimTypes = true;
        assertEquals(TypedCaret.NONE, caret.currentInsert());
    }

    /** Esc is routed: a click now is for behind it, though Neovim is in the insert until it has the key. */
    @Test
    void aCaretMovedBehindTheUsersEscapeBelongsToNoInsert() {
        insertBegins();
        state.pauseEclipseTyping();
        assertEquals("i", state.mode());
        assertEquals(TypedCaret.NONE, caret.currentInsert());
    }

    /** Nothing was typed, so Neovim asked for no text and has no caret: the click is the last word. */
    @Test
    void aClickInAnInsertThatEndedWithNothingTypedCounts() throws Exception {
        insertBegins();
        long insert = caret.currentInsert();
        state.dispatchMode("n");
        caret.place(3, 0, insert);
        assertEquals(List.of("3:0"), calls);
    }

    /** The insert's end came with the caret (TypedText), and a plug-in may have moved the cursor on, into its next insert. */
    @Test
    void aMoveMadeInAnInsertThatEndedIsDropped() throws Exception {
        insertBegins();
        long insert = caret.currentInsert();
        caret.place(1, 1, insert);
        state.pauseEclipseTyping(); // Neovim has the text, but the end is not told yet
        caret.place(1, 2, insert);
        state.dispatchMode("n");
        caret.place(1, 3, insert);
        insertBegins();
        caret.place(1, 4, insert);
        assertEquals(new CursorPos(1, 1), state.lastCursor());
        caret.place(2, 0, caret.currentInsert());
        assertEquals(List.of("1:1", "2:0"), calls);
        assertEquals(new CursorPos(2, 0), state.lastCursor());
    }
}
