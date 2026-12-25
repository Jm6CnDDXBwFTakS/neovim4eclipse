// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

/**
 * What Eclipse has selected, as Neovim's positions, for {@link CursorPort#followSelection}. Example:
 * {@code beta} and its line break in {@code alpha\nbeta\ngamma}: first 2:0, last 2:4 (the line break),
 * after 3:0.
 *
 * @param first        the first selected character; the caret when nothing is selected
 * @param last         the last selected character, or {@code null} when nothing is selected
 * @param after        the position behind the last selected character, or {@code null}: where a
 *                     selection ends that leaves its last position out ({@code 'selection'} exclusive)
 * @param caretAtStart whether the caret is at the start: the selection was made upward
 */
public record EclipseSelection(CursorPos first, CursorPos last, CursorPos after, boolean caretAtStart) {

    /** Nothing selected, the caret at {@code caret}. */
    public static EclipseSelection none(CursorPos caret) {
        return new EclipseSelection(caret, null, null, false);
    }
}
