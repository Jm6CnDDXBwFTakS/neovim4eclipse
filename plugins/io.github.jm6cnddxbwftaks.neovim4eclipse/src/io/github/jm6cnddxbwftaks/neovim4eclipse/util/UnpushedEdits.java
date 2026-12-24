// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.OptionalInt;

/**
 * Where a change of Neovim's belongs in a document that Eclipse has edited since Neovim last got its
 * lines.
 *
 * <p><b>Why.</b> Eclipse's own edits reach Neovim with a push, a moment later. A change Neovim makes
 * meanwhile (a plug-in's answer to the push before, a key typed just before) names lines of the text
 * Neovim has. Applied by those numbers it would replace a wrong line:
 *
 * <pre>
 *   Neovim has   alpha, beta, gamma        Eclipse's undo puts "x" on top: x, alpha, beta, gamma
 *   a plug-in changes Neovim's line 2 (0-based), "gamma"; the document's line 2 is "beta"
 * </pre>
 *
 * <p><b>The idea.</b> As {@link ChangedLines}, two numbers say which lines Eclipse's edits left
 * alone: so many at the start, so many at the end. Above the edits a line has the same number on both
 * sides; below them it is further down by the lines the edits added ({@link #shift}: 1 in the
 * example, so "gamma" is the document's line 3). A change that reaches into the lines between has no
 * place in the document; the caller drops it, and the push writes Eclipse's lines over it.
 *
 * <p>Neovim's changes move the two borders too: one that is applied adds lines above or below the
 * edits ({@link #neovimEdited}), one that is dropped makes Neovim's text differ there as well
 * ({@link #dropped}, {@link #skippedText}).
 *
 * <p>Not {@link ChangedLines} itself, which counts Neovim's applied changes among the lines that
 * differ: harmless for a push, which then writes a few lines more, but here a second change of
 * Neovim's to the same line would find no place.
 *
 * <p>Line numbers are 0-based, {@code last} is the line after the range, and line counts are
 * {@code IDocument.getNumberOfLines} (with the empty line after a final line break). Pure Java. Not
 * thread-safe: the UI thread, where the document changes.
 */
public final class UnpushedEdits {

    /** No edit: every line is left alone. */
    private static final int ALL = Integer.MAX_VALUE;

    private int untouchedAtStart = ALL;
    private int untouchedAtEnd = ALL;
    /** The document's lines minus Neovim's. */
    private int added;
    /** It is not known how many lines Neovim has: only a line above the edits has a place. */
    private boolean countUnknown;

    /** What {@link #take} took, for {@link #putBack}. */
    public record Taken(int untouchedAtStart, int untouchedAtEnd, int added, boolean countUnknown) {
    }

    /**
     * A push reads the document now: Neovim gets its lines as they are, and there is no edit any more.
     *
     * @return the edits it sends; {@link #putBack} takes them back if the push fails
     */
    public Taken take() {
        Taken taken = new Taken(untouchedAtStart, untouchedAtEnd, added, countUnknown);
        untouchedAtStart = ALL;
        untouchedAtEnd = ALL;
        added = 0;
        countUnknown = false;
        return taken;
    }

    /** The same edits, on their own from now on. */
    public UnpushedEdits copy() {
        UnpushedEdits copy = new UnpushedEdits();
        copy.untouchedAtStart = untouchedAtStart;
        copy.untouchedAtEnd = untouchedAtEnd;
        copy.added = added;
        copy.countUnknown = countUnknown;
        return copy;
    }

    /**
     * The push that took {@code taken} failed: Neovim may lack those edits, besides the ones made since,
     * or have them. A push that timed out does either: Neovim, busy for longer than the wait, may carry
     * it out afterwards. So if the edits added or removed lines, no line below them has a place until
     * the next push. Example: a line put on top; Neovim's line 2 is the document's line 3, or its line 2
     * by now, and {@code dd} there would delete one line or the other.
     */
    public void putBack(Taken taken) {
        untouchedAtStart = Math.min(untouchedAtStart, taken.untouchedAtStart());
        untouchedAtEnd = Math.min(untouchedAtEnd, taken.untouchedAtEnd());
        added += taken.added();
        countUnknown |= taken.countUnknown() || taken.added() != 0;
    }

    /** Neovim changed lines, and what it changed is lost: none of its lines has a place. */
    public void neovimUnknown() {
        untouchedAtStart = 0;
        countUnknown = true;
    }

    /** Whether Neovim has every edit of Eclipse's. */
    public boolean isEmpty() {
        return untouchedAtStart == ALL;
    }

    /**
     * Eclipse edited the document.
     *
     * @param firstLine   line of the edit's start offset
     * @param afterLine   the first line below that the edit left alone, in the text before it. Example:
     *                    1 for a letter typed in line 0; 0 for a whole line put above line 0
     * @param linesBefore the document's line count before the edit
     * @param linesNow    its line count after it
     */
    public void edited(int firstLine, int afterLine, int linesBefore, int linesNow) {
        untouchedAtStart = Math.min(untouchedAtStart, firstLine);
        untouchedAtEnd = Math.min(untouchedAtEnd, linesBefore - afterLine);
        added += linesNow - linesBefore;
    }

    /**
     * How much further down Neovim's lines {@code first .. last - 1} are in the document, which has
     * {@code linesNow} lines; empty when Eclipse edited one of them.
     */
    public OptionalInt shift(int first, int last, int linesNow) {
        if (isEmpty() || last <= untouchedAtStart) {
            return OptionalInt.of(0);
        }
        return !countUnknown && first >= linesNow - added - untouchedAtEnd ? OptionalInt.of(added) : OptionalInt.empty();
    }

    /**
     * Neovim's change was applied, and the document's line count went from {@code linesBefore} to
     * {@code linesNow}.
     *
     * @param last as given to {@link #shift}, not moved by it: below lines Eclipse deleted, the moved
     *             number can be one above them
     */
    public void neovimEdited(int last, int linesBefore, int linesNow) {
        if (isEmpty()) {
            return;
        }
        if (last <= untouchedAtStart) {
            untouchedAtStart += linesNow - linesBefore;
        } else {
            untouchedAtEnd += linesNow - linesBefore;
        }
    }

    /**
     * Neovim replaced its lines {@code first .. last - 1} with {@code newLines} lines, and the document,
     * with {@code linesNow} lines, does not get that change.
     */
    public void dropped(int first, int last, int newLines, int linesNow) {
        if (isEmpty()) {
            return;
        }
        untouchedAtEnd = Math.min(untouchedAtEnd, linesNow - added - last);
        untouchedAtStart = Math.min(untouchedAtStart, first);
        added -= newLines - (last - first);
    }

    /**
     * Neovim sent its whole text, and the document, with {@code linesNow} lines, does not get it. A
     * text of as many lines as its changes so far came to says nothing new. Another number means a
     * change they did not tell of, anywhere (a macro's), so no line of Neovim's has a place in the
     * document any more.
     *
     * @param neovimLines the text's line count as {@code getNumberOfLines} would count it
     */
    public void skippedText(int neovimLines, int linesNow) {
        if (neovimLines != linesNow - added) {
            neovimUnknown();
        }
    }
}
