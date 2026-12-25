// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Which lines a macro changed while its line events were held back: all of them as one change.
 *
 * <p><b>Why.</b> After {@code @a} the editor gets Neovim's whole text once
 * ({@link KeyInput}, "Macro playback"). A whole text cannot be applied while Eclipse has an edit
 * Neovim lacks, since it would take that edit out, and Eclipse may edit the document at any time while
 * a long macro plays (a save's format, an undo). A change that names its lines can: it is moved past
 * Eclipse's edit, as any key's is ({@code util/UnpushedEdits}).
 *
 * <p><b>The idea.</b> Each event says which of Neovim's lines it replaces, counted after the events
 * before it. One range that covers them all, and how many lines were added in all, is enough: the text
 * is in the lines read at the end. Example, with {@code dd} on line 4 and then {@code A!} on line 2
 * (0-based) of ten lines:
 *
 * <pre>
 *   lines 4-5 replaced by 0   range 4-5, 1 line fewer
 *   lines 2-3 replaced by 1   range 2-5, 1 line fewer: lines 2-5 are now the two lines from line 2 on
 * </pre>
 *
 * <p>One of these serves one playback, from the key that starts it to Neovim's answer with the lines
 * ({@link HeldPlaybacks}). Whatever changes the buffer in between is counted, a plug-in's timer too.
 *
 * <p>A buffer emptied and filled again keeps the empty line Neovim always has, which no event counts:
 * the range may then miss that line, at the end, or name one line more than there were, until the push
 * that follows.
 *
 * <p>Pure Java. Not thread-safe: {@link HeldPlaybacks} guards it.
 */
final class HeldChanges {

    /** A whole text came: what it changed is not known. */
    private boolean wholeText;
    /** The first line changed, or -1 for none yet. */
    private int first = -1;
    /** The line after the last one changed, as the lines were counted when the playback began. */
    private int end;
    /** How many more lines there are now than when the playback began. */
    private int added;

    /** The events themselves, in order, for {@link HeldPlaybacks#release}. */
    private final List<BufferChange> events = new ArrayList<>();

    /**
     * An event was held back: lines {@code firstLine .. lastLine - 1}, as they are counted now, became
     * {@code newLines}. {@code lastLine} -1 is a whole text, which names no lines.
     */
    void add(int firstLine, int lastLine, List<String> newLines) {
        events.add(new BufferChange(firstLine, lastLine, newLines));
        int count = newLines.size();
        if (lastLine < 0) {
            wholeText = true;
            return;
        }
        // At or below the range, a line was "added" lines further up when the playback began.
        end = first < 0 ? lastLine : Math.max(end, lastLine - added);
        first = first < 0 ? firstLine : Math.min(first, firstLine);
        added += count - (lastLine - firstLine);
    }

    /** What was held back, event by event, in Neovim's order. */
    List<BufferChange> events() {
        return List.copyOf(events);
    }

    /**
     * All that was held back as one change.
     *
     * @param lines Neovim's lines after the last event
     * @return {@code null} if nothing was; {@link BufferChange#ANYWHERE} if one range cannot say it
     */
    BufferChange change(List<String> lines) {
        if (wholeText || end + added > lines.size()) {
            return BufferChange.ANYWHERE;
        }
        if (first < 0) {
            return null;
        }
        return new BufferChange(first, end, List.copyOf(lines.subList(first, end + added)));
    }
}
