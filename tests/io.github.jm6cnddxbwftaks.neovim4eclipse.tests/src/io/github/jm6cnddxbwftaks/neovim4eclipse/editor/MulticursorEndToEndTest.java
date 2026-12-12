// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.escape;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;

/**
 * Neovim 0.13's multiple cursors ({@code :help multicursor}), which the plug-in does not support, in
 * a real editor. The document is the base class's {@code alpha\nbeta\ngamma\n}.
 *
 * <p>Eclipse types an insert at its one caret, so the plug-in clears the cursors as an insert begins
 * ({@code core/lua/setup.lua}, its InsertEnter autocommand): the insert lands at the main cursor
 * only, the same in Eclipse and in Neovim. Without that, Neovim put the text at the other cursors in
 * its buffer only, and the two copies differed. The base class's text check, after each test, fails
 * on any such drift. Normal-mode commands still act at every cursor: they are Neovim's own changes,
 * which the editor follows. The Lua side is {@code setup_spec.lua}.
 */
class MulticursorEndToEndTest extends EndToEndTestBase {

    @AfterEach
    void noCursors() {
        session.inputAsync("<Esc><C-l>"); // Ctrl-L clears the cursors (:help mcursor-clear)
        settle();
    }

    /** Neovim's buffer, read only once the editor shows {@code expected} and every key is handled. */
    private void expectBoth(String expected) {
        expectText(expected);
        settle(); // only now may the UI thread ask Neovim (SessionProbe: not right after a change)
        assertEquals(expected, SessionProbe.lua(session,
                "return table.concat(vim.api.nvim_buf_get_lines(0, 0, -1, false), '\\n') .. '\\n'"), "Neovim's text");
    }

    private int cursors() {
        settle();
        return ((Number) SessionProbe.lua(session, "return #vim.api.nvim_buf_get_extmarks(0, "
                + "vim.api.nvim_create_namespace('nvim.multicursor'), 0, -1, {})")).intValue();
    }

    private void normalMode() {
        escape(widget);
        waitUntil("normal mode", TIMEOUT_MS, () -> !session.isTypingMode());
    }

    /**
     * A cursor on line 1 ({@code Q}), the main cursor on line 2, then {@code A!?}: it lands on line 2
     * only, in both copies, whether Eclipse types it or Neovim (keys typed before the insert's
     * hand-over, {@code KeyInput.driveInsertFromNeovim}); {@code .} repeats it at the main cursor only.
     */
    @Test
    void anInsertWithCursorsLandsAtTheMainCursorOnly() {
        type(widget, "ggQjA!?");
        expectText("alpha\nbeta!?\ngamma\n");
        normalMode();
        expectBoth("alpha\nbeta!?\ngamma\n");
        assertEquals(0, cursors(), "the insert cleared the cursors");
        type(widget, "j.");
        expectBoth("alpha\nbeta!?\ngamma!?\n");
    }

    /**
     * A count ({@code 3A}) and Replace mode ({@code R}) are inserts Neovim would repeat at every
     * cursor at Esc: with the cursors cleared they land once, at the main cursor.
     */
    @Test
    void aCountedInsertAndReplaceLandOnce() {
        type(widget, "ggQj3A!");
        normalMode();
        expectBoth("alpha\nbeta!!!\ngamma\n");
        type(widget, "gg0QjRxy");
        normalMode();
        expectBoth("alpha\nxyta!!!\ngamma\n");
    }

    /** {@code x} with a cursor on line 1 and the main cursor on line 2 deletes at both, in both copies. */
    @Test
    void aNormalCommandActsAtEveryCursor() {
        type(widget, "ggQjx");
        expectBoth("lpha\neta\ngamma\n");
        assertEquals(1, cursors(), "Normal mode keeps the cursor");
    }
}
