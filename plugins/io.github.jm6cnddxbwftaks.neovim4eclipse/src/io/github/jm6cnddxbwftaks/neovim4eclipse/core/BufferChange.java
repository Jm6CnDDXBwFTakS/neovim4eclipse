// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.List;

/**
 * A change to the Neovim buffer: lines {@code [firstLine, lastLine)} (0-based, exclusive end)
 * are replaced by {@code newLines}. {@code lastLine == -1} means "the whole buffer is
 * {@code newLines}" (used for full re-syncs).
 *
 * @param afterApply run by the listener that applies the change to the Eclipse document, on the
 *                   UI thread, right after applying it; {@code null} for none
 * @param asLines    for the whole buffer after a macro: the lines the macro changed, for a document that
 *                   has an edit the whole buffer lacks ({@link HeldChanges}), or {@link #ANYWHERE};
 *                   {@code null} for any other change, and for a macro that changed nothing
 */
public record BufferChange(int firstLine, int lastLine, List<String> newLines, Runnable afterApply,
        BufferChange asLines) {

    /** A macro's {@link #asLines} when it is not known which lines it changed. */
    public static final BufferChange ANYWHERE = new BufferChange(-1, -1, List.of());

    public BufferChange(int firstLine, int lastLine, List<String> newLines) {
        this(firstLine, lastLine, newLines, null);
    }

    public BufferChange(int firstLine, int lastLine, List<String> newLines, Runnable afterApply) {
        this(firstLine, lastLine, newLines, afterApply, null);
    }

    /**
     * A change of no line, only to run {@code afterApply} once the editor has applied every change
     * sent before it (they are applied in order). Example: at a sync point in a long document,
     * Eclipse may type again once Ctrl-W's own line events have reached the document, without
     * reading Neovim's whole buffer for it.
     */
    public static BufferChange marker(Runnable afterApply) {
        return new BufferChange(0, 0, List.of(), afterApply);
    }

    /**
     * The change without its text: the lines it replaces and how many come instead. A record's own
     * {@code toString} would list every new line, and a change that cannot be applied is logged
     * at WARNING, into Eclipse's Error Log ({@code .metadata/.log}): for a full sync that was the
     * whole document, perhaps a file of passwords (file-by-file security review of 0.2.1).
     * Example: {@code BufferChange[lines 3-5 replaced by 2 lines]}, {@code BufferChange[whole
     * buffer, 120 lines]}.
     */
    @Override
    public String toString() {
        int count = newLines == null ? 0 : newLines.size();
        String lines = count + (count == 1 ? " line" : " lines");
        return lastLine < 0 ? "BufferChange[whole buffer, " + lines + "]"
                : "BufferChange[lines " + firstLine + "-" + lastLine + " replaced by " + lines + "]";
    }

    /**
     * This change as a macro's, given to the document before the macro ends ({@code HeldPlaybacks.release}):
     * with {@link #asLines}, it goes in beside an edit Eclipse made meanwhile, where another key's change
     * would be dropped for Eclipse's.
     */
    BufferChange ofMacro() {
        return new BufferChange(firstLine, lastLine, newLines, afterApply,
                lastLine < 0 ? ANYWHERE : new BufferChange(firstLine, lastLine, newLines));
    }

    /** Whether this replaces no line with none: nothing to apply ({@link #marker}). */
    public boolean changesNothing() {
        return lastLine == firstLine && newLines.isEmpty();
    }
}
