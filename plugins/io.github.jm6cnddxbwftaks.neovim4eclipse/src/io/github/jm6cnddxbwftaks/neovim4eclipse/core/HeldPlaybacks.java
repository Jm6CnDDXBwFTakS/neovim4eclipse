// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The macros playing now, and the line events held back for each: from the key that starts a playback
 * until Neovim answers with the buffer's lines, the document gets none of the buffer's changes; the
 * answer brings them all at once. Except when the macro hands Eclipse a command ({@link #release}).
 *
 * <p><b>Why until the answer</b>, not until the macro seems to be over. Neovim's messages come in the
 * order things happened, so the answer is the one place that tells what the lines hold: every event
 * before it, no event after it. Released any earlier, an event is counted in lines the document does
 * not have. Example, with register {@code a} = {@code dd<Space>} and a mapping {@code <Space>w}:
 *
 * <pre>
 *   the document        alpha, beta, gamma, delta      (the dd is held)
 *   Neovim              beta, gamma, delta             and waits for the mapping's next key
 *   'timeoutlen' passes, a plug-in's timer changes Neovim's line 2 (0-based), "delta"
 *   applied at once     alpha, beta, DELTA, delta      "gamma" is gone
 * </pre>
 *
 * <p>One event alone, that is. All that are held may go to the document at any moment, in order
 * ({@link #release}), and do before Eclipse saves or closes it for the macro: {@code dd:w}, {@code ddZZ}.
 *
 * <p>So the lines are asked for as soon as the playback has begun ({@link KeyInput}); Neovim answers
 * once it is idle, however long the macro runs or waits.
 *
 * <p><b>Per buffer</b>, since a macro may leave the buffer it began in ({@code :bnext}), or the user
 * switches editors while it waits: its changes belong to that buffer's document, whichever is attached
 * by then, and another buffer's events are nobody's playback.
 *
 * <p>Pure Java. Thread-safe: a playback begins on the input thread; events and the answer come on the
 * reader thread.
 */
final class HeldPlaybacks {

    /** By buffer number. */
    private final Map<Integer, HeldChanges> playing = new HashMap<>();

    /**
     * A macro begins to play in buffer {@code bufnr}. If the answer for an earlier one there is still to
     * come, that one's record goes on: its answer brings what is held by then, and what follows comes
     * as single events, in order.
     */
    synchronized void begin(int bufnr) {
        playing.putIfAbsent(bufnr, new HeldChanges());
    }

    /**
     * A line event of buffer {@code bufnr} ({@link HeldChanges#add}).
     *
     * @return whether it is held, so that the document does not get it now
     */
    synchronized boolean hold(int bufnr, int firstLine, int lastLine, List<String> newLines) {
        HeldChanges held = playing.get(bufnr);
        if (held == null) {
            return false;
        }
        held.add(firstLine, lastLine, newLines);
        return true;
    }

    /**
     * Neovim answered with buffer {@code bufnr}'s {@code lines}: its events go to the document again.
     *
     * @return the whole text, with the lines that were changed ({@link BufferChange#asLines})
     */
    synchronized BufferChange end(int bufnr, List<String> lines) {
        HeldChanges held = playing.remove(bufnr);
        return new BufferChange(0, -1, lines, null, held == null ? null : held.change(lines));
    }

    /**
     * Takes out all that is held so far, by buffer, in Neovim's order; the playbacks go on, holding what
     * comes next. For a request of Neovim's that Eclipse carries out on its document: a macro's
     * {@code dd:w} saves the document without the line, {@code dd:q} closes an editor that knows it is
     * changed.
     *
     * <p>Safe at any moment, since it is all of it: the document then has every change before this
     * place, and the next event is counted in lines it has. The answer's whole text finds the document
     * so far, and names only the lines changed since ({@link BufferChange#asLines}).
     */
    synchronized Map<Integer, List<BufferChange>> release() {
        Map<Integer, List<BufferChange>> released = new HashMap<>();
        playing.replaceAll((bufnr, held) -> {
            if (!held.events().isEmpty()) {
                released.put(bufnr, held.events());
            }
            return new HeldChanges();
        });
        return released;
    }

    /** There will be no answer (the buffer is gone, the connection closed): nothing is held any more. */
    synchronized void giveUp(int bufnr) {
        playing.remove(bufnr);
    }
}
