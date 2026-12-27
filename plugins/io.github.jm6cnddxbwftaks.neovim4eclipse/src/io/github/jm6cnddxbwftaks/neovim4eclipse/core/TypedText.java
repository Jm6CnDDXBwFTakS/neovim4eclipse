// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.List;
import java.util.function.Consumer;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay;

/**
 * What Eclipse gives Neovim as an insert it typed ends without the user's Esc: a plug-in ended it
 * ({@code stopinsert}), and Neovim asks for the text before any handler runs ({@code core/lua/insert_end.lua}).
 *
 * <p>Example: "AB" typed before "alpha": the document's lines with "ABalpha" first, and the caret at line 1,
 * column 2.
 *
 * @param lines   all the document's lines; Neovim changes only those that differ
 * @param caret   Eclipse's caret, where Neovim's cursor goes
 * @param keys    the typed text as {@code normal!} types it, for {@code .} and the {@code .} register
 *                ({@code core/lua/dot_repeat.lua}); {@code ""} if they cannot have it
 *                ({@link InsertReplay.Plan#keys})
 * @param written told once how writing the lines went: {@code ""}, or what failed
 */
public record TypedText(List<String> lines, CursorPos caret, String keys, Consumer<String> written) {

    /** Gives the text, for the attached editor ({@link NeovimSession#setTypedTextSource}). */
    @FunctionalInterface
    public interface Source {
        /**
         * @return the text and caret now, or {@code null} if Neovim lacks nothing of an insert Eclipse types. From
         *         a text on, Eclipse types no more in this insert: keys go to Neovim. Any thread but the UI's
         *         own; may wait for that one.
         */
        TypedText take();
    }

    /**
     * The answer to Neovim's request, as {@code core/lua/insert_end.lua} reads it.
     *
     * @param dirty Eclipse's dirty flag, which {@code 'modified'} follows: writing lines sets that, and the
     *              document can be a saved one (Ctrl+S in the middle of the insert)
     */
    List<Object> toRpc(boolean dirty) {
        return List.of(lines, caret.line1Based(), caret.col0Based(), keys, dirty);
    }
}
