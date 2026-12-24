// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;

/**
 * The lines an edit of a document touches, for {@code util/UnpushedEdits.edited}: measured before the edit,
 * when the document still has the old lines.
 *
 * <p>Example: in {@code "alpha\nbeta\n"}, a letter typed in "alpha" touches lines 0 to 1 (the second number
 * is the first line below it that stays); a whole line {@code "top\n"} put above "alpha" touches 0 to 0,
 * since "alpha" itself stays as it is.
 *
 * @param first       line of the edit's start (0-based)
 * @param after       the first line below that the edit leaves alone
 * @param linesBefore the document's line count before the edit
 */
record EditedLines(int first, int after, int linesBefore) {

    /** For the replacement of {@code length} characters at {@code offset} by {@code text}. */
    static EditedLines of(IDocument document, int offset, int length, String text) {
        int lines = document.getNumberOfLines();
        try {
            int first = document.getLineOfOffset(offset);
            int after = document.getLineOfOffset(offset + length);
            // Whether what is below the edit begins a line after it too: whole lines came or went.
            boolean endsALine = text == null || text.isEmpty()
                    ? offset == document.getLineOffset(first)
                    : text.endsWith("\n");
            boolean wholeLines = endsALine && offset + length == document.getLineOffset(after);
            return new EditedLines(first, wholeLines ? after : after + 1, lines);
        } catch (BadLocationException e) {
            return new EditedLines(0, lines, lines); // cannot tell where: every line
        }
    }

    /**
     * As {@link #of}, only for what differs between the old text and the new; {@code null} when nothing does.
     * Eclipse sets a whole text again where little changed, or nothing: a refactoring's file, a revert, a
     * rename of an unsaved file. Taken as it comes, such an edit touches every line.
     */
    static EditedLines ofDifference(IDocument document, int offset, int length, String text) {
        String now = text == null ? "" : text;
        String old;
        try {
            old = document.get(offset, length);
        } catch (BadLocationException e) {
            return of(document, offset, length, text);
        }
        int most = Math.min(old.length(), now.length());
        int start = 0;
        while (start < most && old.charAt(start) == now.charAt(start)) {
            start++;
        }
        int end = 0;
        while (end < most - start && old.charAt(old.length() - 1 - end) == now.charAt(now.length() - 1 - end)) {
            end++;
        }
        if (start == old.length() && start == now.length()) {
            return null;
        }
        return of(document, offset + start, length - start - end, now.substring(start, now.length() - end));
    }
}
