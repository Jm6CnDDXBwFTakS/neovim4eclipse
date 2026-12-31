// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.Comparator;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The pastes Eclipse gave Neovim ({@link KeyInput#pasteComing}) whose text is not in Neovim yet. Only this class holds
 * their text: Eclipse left it out of the document, waiting for Neovim's change. So each paste must end in exactly one
 * of two ways: its text has come, or Eclipse gets it back.
 *
 * <p>Both ways {@linkplain Queue#remove(Object) take the paste out} of one queue, and only who took it out acts on it.
 * That is the whole rule: a paste is never given back twice, and never after its text came.
 *
 * <p>Example: a plug-in's own {@code vim.paste} inserts the text and then works on for some seconds. The user runs
 * <em>Restart Neovim</em> meanwhile, which fails the unanswered call. The document has the text ({@link #shown}),
 * so Eclipse keeps it once. Had the plug-in not inserted it yet, Eclipse would get it back.
 *
 * <p>"Come" means into the document, not into Neovim. Neovim's report waits for the UI thread, and gets nowhere if the
 * editor is detached first, as it is when a session ends. So the document's change counts, and {@link #giveAllBack} comes
 * right after the detaching, before the wait for Neovim to quit: it may still insert a paste then, and nobody would
 * show it. Neovim's answer counts too, since it is read only after the reports before it were dealt with.
 */
final class PendingPastes {

    /** One paste. Compared by identity: the same text may be pasted twice. */
    static final class Paste {
        private final String text;
        private final Runnable giveBack;
        /** Tells the text best in a changed line. Empty for line breaks only, which stand in any change. */
        private final String longestLine;
        private volatile boolean sent;

        private Paste(String text, Runnable giveBack) {
            this.text = text;
            this.giveBack = giveBack;
            this.longestLine = text.lines().max(Comparator.comparingInt(String::length)).orElse("");
        }

        String text() {
            return text;
        }

        private boolean isIn(List<String> lines) {
            return !longestLine.isEmpty() && lines.stream().anyMatch(line -> line.contains(longestLine));
        }
    }

    private final Queue<Paste> pastes = new ConcurrentLinkedQueue<>();

    /** @param giveBack gives {@code text} back to Eclipse; may run on any thread */
    void add(String text, Runnable giveBack) {
        pastes.add(new Paste(text, giveBack));
    }

    /**
     * The next paste to send, or {@code null} if Eclipse has it back already ({@link #giveAllBack}). It stays the next
     * until it is {@link #sent} or given back. Input thread.
     */
    Paste next() {
        for (Paste paste : pastes) {
            if (!paste.sent) {
                return paste;
            }
        }
        return null;
    }

    /** Neovim gets it now: from here on a change of its text may be this paste, and not a letter typed before. */
    void sent(Paste paste) {
        paste.sent = true;
    }

    /** Neovim has answered: the text is in. Any thread. */
    void isIn(Paste paste) {
        pastes.remove(paste);
    }

    /** Neovim did not take the text, or can no longer. Nothing happens if the text came all the same. Any thread. */
    void giveBack(Paste paste) {
        if (pastes.remove(paste)) {
            paste.giveBack.run();
        }
    }

    /**
     * Lines Neovim changed are in the document now: with a sent paste's text in them, it has come, though the answer may
     * take long yet, or never come. A plug-in that changes the text it inserts is not recognized: the answer tells
     * then. UI thread.
     */
    void shown(List<String> lines) {
        for (Paste paste : pastes) {
            if (paste.sent && paste.isIn(lines)) {
                pastes.remove(paste);
                return; // one change, one paste: the same text may be on its way twice
            }
        }
    }

    /** The session has ended: what has not come will not come any more. In the order of the pastes. Any thread. */
    void giveAllBack() {
        for (Paste paste = pastes.poll(); paste != null; paste = pastes.poll()) {
            paste.giveBack.run();
        }
    }
}
