// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * The rows an editor keeps under its text for what Neovim draws below its window: the status
 * line's and the command line's. One value, from Neovim's own options, read where the editor is
 * laid out; never guessed from a status line that came or did not come.
 *
 * <ul>
 * <li>{@code status}: the rows the status line takes under an editor's window when that window is
 * the current one: 1 with {@code 'laststatus'} 2 or 3, 0 with 0, and 0 with 1, since an editor's
 * window is alone in its tab page ({@code LuaScripts.STATUS_LINE}'s {@code rows}). With 3 a
 * background editor's window has no line of its own in Neovim, but its editor keeps the row
 * (empty): when it comes to the front its window has the line again, and the text does not move.</li>
 * <li>{@code command}: the command line's rows, the user's {@code 'cmdheight'} (1 by default, 2 or
 * more as set, as in a terminal), or 0 with a user's {@code 'cmdheight'} 0, where ui2's line is
 * drawn over the status line ({@code LuaScripts.UI2}'s overlay; Neovim keeps 1 then).</li>
 * </ul>
 *
 * <p>Example: Neovim's defaults give {@code (1, 1)}, two rows under the text; {@code :set ls=0}
 * gives {@code (0, 1)}; {@code :set ch=0} with a status line {@code (1, 0)}. Before the editor
 * read this, it learned of the status row from the line itself, which comes after the size it
 * sent: Neovim's screen was resized twice for one change ({@code BottomRowsEndToEndTest}).
 *
 * @param status  the status line's rows, 0 or 1
 * @param command the command line's rows, 0 or more
 */
public record BottomRows(int status, int command) {

    /** Neovim's defaults ({@code 'laststatus'} 2, {@code 'cmdheight'} 1), until Neovim says otherwise. */
    public static final BottomRows DEFAULT = new BottomRows(1, 1);

    /** Both rows, the margin under the text. Example: 2 with the defaults. */
    public int total() {
        return status + command;
    }

    /** The same with {@code rows} status rows. */
    public BottomRows withStatus(int rows) {
        return new BottomRows(rows, command);
    }

    /** The same with {@code rows} command rows. */
    public BottomRows withCommand(int rows) {
        return new BottomRows(status, rows);
    }
}
