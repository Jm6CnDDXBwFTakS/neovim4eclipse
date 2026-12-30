// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Translates a Neovim line-range change ({@code nvim_buf_lines_event}) into a single
 * text replacement on an Eclipse-style document.
 *
 * <p>This is the trickiest piece of the Neovim to Eclipse sync, so it is kept free of Eclipse
 * types and covered by randomized tests. The document is accessed through {@link LineSource}.
 * The edit is as small as possible: unchanged text at either end of the lines is left out.
 *
 * <h2>Conventions</h2>
 * <ul>
 *   <li>A Neovim event replaces lines {@code [first, last)} (0-based, {@code last} exclusive)
 *       with {@code newLines}. Pure insertion has {@code first == last}; pure deletion has
 *       empty {@code newLines}.</li>
 *   <li>Eclipse counts an extra empty "phantom" line when a document ends with a line break.
 *       Whether that line is one of Neovim's lines depends on the caller's {@code finalLineBreak}:
 *       {@code true} means the document's last line break is the file's final newline, after
 *       Neovim's last line, so Neovim has {@code lineCount() - 1} lines; {@code false} means every
 *       Eclipse line is a Neovim line, the last one possibly empty.</li>
 *   <li>The result follows the exact rule in {@link LineTextUtil}: the document keeps ending (or
 *       not ending) with a final newline exactly as it did before the edit.</li>
 *   <li>A new line that holds a {@code \r} (or {@code \n}) is inserted as it is, so Eclipse splits
 *       it into more lines than Neovim has: {@code "\ra"} becomes {@code ""} and {@code "a"}. The
 *       edit is right for the document (it keeps the characters Neovim has), but the lines below
 *       it no longer have Neovim's numbers, so the caller translates line numbers until Neovim splits the line
 *       too ({@code sync/SplitLines}).</li>
 * </ul>
 *
 * <p>Why the caller says it, instead of this class reading it from the text: the text is
 * ambiguous. {@code "a\nb\n"} is either {@code ["a", "b"]} with a final newline or
 * {@code ["a", "b", ""]} without one, which is what {@code o} on the last line of {@code "a\nb"}
 * makes. Guessing "with" there counted one line too few, and the next full sync added a second
 * empty line.
 */
public final class LineRangeEdit {

    /** Minimal read-only view of a line-oriented document. */
    public interface LineSource {
        /** Number of lines, counting the empty line after a trailing delimiter. */
        int lineCount();

        /** Offset of the first character of {@code line} ({@code 0 <= line < lineCount()}). */
        int lineOffset(int line);

        /** Length of the line excluding its delimiter. */
        int lineContentLength(int line);

        /** Total document length. */
        int length();

        /** Document substring. */
        String text(int offset, int length);
    }

    /** A replacement of {@code length} characters at {@code offset} with {@code text}. */
    public record Edit(int offset, int length, String text) {
    }

    private LineRangeEdit() {
    }

    /**
     * Computes the minimal replacement, or {@code null} if the document already matches.
     *
     * @param doc      current document
     * @param first    first changed line (0-based, clamped into the buffer)
     * @param last     line after the last changed one; {@code < 0} or past the end means "through the last line"
     * @param newLines replacement lines; {@code null} is treated as empty
     * @param delim    line delimiter to insert
     * @param finalNewline whether the document's last line break is a final newline after Neovim's
     *                 last line (see the class comment); ignored when the document does not end
     *                 with a line break, unless it is empty: then what comes into it ends with one
     * @param ownBreaks whether a line that stays keeps its own line break ({@link #endings}); else every line of {@code newLines} gets {@code delim}. False where
     *                 Neovim's lines hold carriage returns ({@code sync/OwnLineBreaks})
     */
    public static Edit compute(LineSource doc, int first, int last, List<String> newLines, String delim,
            boolean finalNewline, boolean ownBreaks) {
        List<String> lines = newLines == null ? List.of() : newLines;
        if (finalNewline && doc.length() == 0) {
            return intoEmpty(first, last, lines, delim);
        }
        boolean finalLineBreak = finalNewline && endsWithLineBreak(doc);
        // Neovim's line count: Eclipse's phantom empty last line is not a Neovim line.
        int count = finalLineBreak ? doc.lineCount() - 1 : doc.lineCount();
        int firstLine = Math.max(0, Math.min(first, count));
        int lastLine = last < 0 ? count : Math.max(firstLine, Math.min(last, count));

        // Fast path: one existing line replaced by one line. Touch only its content so the
        // delimiter and later lines are left alone. Not for a line with a carriage return, which goes in
        // with its line break: Neovim's "beta1\r" before the document's "\n" is one line here, "beta1\r\n".
        // Example: Ctrl-V Ctrl-M at the end of "beta1", then "2": Neovim sends "beta1\r2". Replacing the
        // line's text "beta1" kept the "\r\n" after it, one carriage return too many; "beta1\r\n" to
        // "beta1\r2\n" is Neovim's text.
        if (lines.size() == 1 && lines.get(0).indexOf('\r') < 0 && firstLine < count && lastLine == firstLine + 1) {
            return diff(doc, doc.lineOffset(firstLine), doc.lineContentLength(firstLine), lines.get(0));
        }

        int start = firstLine < count ? doc.lineOffset(firstLine) : doc.length();
        int end = lastLine < count ? doc.lineOffset(lastLine) : doc.length();

        StringBuilder replacement = new StringBuilder();
        // Appending after a last line that has no line break: start a new line first.
        if (!lines.isEmpty() && firstLine >= count && !finalLineBreak) {
            replacement.append(delim);
        }
        List<String> endings = ownBreaks ? endings(doc, firstLine, lastLine, lines, delim)
                : Collections.nCopies(lines.size(), delim);
        for (int i = 0; i < lines.size(); i++) {
            replacement.append(lines.get(i));
            // The replaced span [start, end) includes the line break of its last line whenever a later
            // line exists (or the document ends with a line break), so the replacement must end with one.
            if (i < lines.size() - 1 || lastLine < count || finalLineBreak) {
                replacement.append(endings.get(i));
            }
        }
        // Deleting through an unterminated last line: also remove the line break that preceded it,
        // otherwise the document would gain a final line break it did not have.
        if (lines.isEmpty() && firstLine < lastLine && lastLine >= count && !finalLineBreak && firstLine > 0) {
            start = doc.lineOffset(firstLine - 1) + doc.lineContentLength(firstLine - 1);
        }
        String text = doc.text(start, end - start);
        Edit inSpan = TextDiff.documentEdit(text, replacement.toString());
        return inSpan == null ? null : new Edit(start + inSpan.offset(), inSpan.length(), inSpan.text());
    }

    /**
     * Neovim's lines for a document whose whole text was deleted, final newline included: that comes back
     * with them. Example: {@code u} after Ctrl+A and Delete in {@code "a\nb\n"}. An empty document is one
     * empty line in Neovim, which the new lines replace, follow or go before.
     */
    private static Edit intoEmpty(int first, int last, List<String> lines, String delim) {
        List<String> all = new ArrayList<>(lines);
        if (first >= 1) {
            all.add(0, "");
        } else if (last == 0) {
            all.add("");
        }
        boolean stillEmpty = all.isEmpty() || all.equals(List.of(""));
        return stillEmpty ? null : new Edit(0, 0, LineTextUtil.linesToDocumentText(all, delim, true));
    }

    /** Up to this many pairs of lines are compared to find the ones that stay ({@link #endings}): a few MB. */
    private static final int MOST_PAIRS = 1_000_000;

    /**
     * The line break that follows each of {@code lines}, which replace the document's lines
     * {@code first .. last - 1}: Neovim knows one line ending for the whole file, the document one for each
     * line. A line that reads the same as before keeps its own, wherever it is now (the longest common
     * subsequence of the two lists). Between two such lines, as many new lines as old ones are the old ones
     * changed ({@code >>} on two lines) and keep theirs in order; with another number the last one keeps the
     * last one's (Enter typed in a line), and the rest are new and get {@code delim}.
     *
     * <p>Example: {@code "a\r\n", "b\n", "c\r\n"} in a CRLF file, and a macro that deletes {@code a} and
     * appends {@code new}: {@code "b\n", "c\r\n", "new\r\n"}. With {@code delim} for each, or by position, a
     * save changed the line break of a line nobody touched.
     */
    private static List<String> endings(LineSource doc, int first, int last, List<String> lines, String delim) {
        int before = last - first;
        int after = lines.size();
        List<String> endings = new ArrayList<>(Collections.nCopies(after, delim));
        boolean mixed = false;
        for (int line = first; line < last && !mixed; line++) {
            mixed = !ending(doc, line, delim).equals(delim);
        }
        if (!mixed) {
            return endings; // nearly every file: no line is compared
        }
        int[] stays = linesThatStay(doc, first, before, lines);
        int oldGap = 0; // where the lines since the last one that stayed begin, in the old and the new list
        int newGap = 0;
        for (int line = 0; line <= after; line++) {
            int old = line < after ? stays[line] : before;
            if (old < 0) {
                continue;
            }
            if (old - oldGap == line - newGap) {
                for (int i = 0; newGap + i < line; i++) {
                    endings.set(newGap + i, ending(doc, first + oldGap + i, delim));
                }
            } else if (old > oldGap && line > newGap) {
                endings.set(line - 1, ending(doc, first + old - 1, delim));
            }
            if (line < after) {
                endings.set(line, ending(doc, first + old, delim));
            }
            oldGap = old + 1;
            newGap = line + 1;
        }
        return endings;
    }

    /**
     * For each of {@code lines} the old line (counted from {@code first}) it is, or -1: the lines both
     * begin and end with, and between those a longest common subsequence, unless that is more than
     * {@link #MOST_PAIRS} to compare.
     */
    private static int[] linesThatStay(LineSource doc, int first, int before, List<String> lines) {
        int after = lines.size();
        int[] stays = new int[after];
        Arrays.fill(stays, -1);
        int top = 0;
        while (top < Math.min(before, after) && reads(doc, first + top, lines.get(top))) {
            stays[top] = top;
            top++;
        }
        int bottom = 0;
        while (bottom < Math.min(before, after) - top && reads(doc, first + before - 1 - bottom, lines.get(after - 1 - bottom))) {
            bottom++;
            stays[after - bottom] = before - bottom;
        }
        int olds = before - top - bottom;
        int news = after - top - bottom;
        if ((long) olds * news > MOST_PAIRS) {
            return stays;
        }
        String[] old = new String[olds];
        for (int o = 0; o < olds; o++) {
            old[o] = doc.text(doc.lineOffset(first + top + o), doc.lineContentLength(first + top + o));
        }
        // length[o][n]: how many lines the old ones from o on and the new ones from n on have in common.
        int[][] length = new int[olds + 1][news + 1];
        for (int o = olds - 1; o >= 0; o--) {
            for (int n = news - 1; n >= 0; n--) {
                length[o][n] = old[o].equals(lines.get(top + n)) ? length[o + 1][n + 1] + 1
                        : Math.max(length[o + 1][n], length[o][n + 1]);
            }
        }
        for (int o = 0, n = 0; o < olds && n < news;) {
            if (old[o].equals(lines.get(top + n))) {
                stays[top + n++] = top + o++;
            } else if (length[o + 1][n] >= length[o][n + 1]) {
                o++;
            } else {
                n++;
            }
        }
        return stays;
    }

    private static boolean reads(LineSource doc, int line, String text) {
        int length = doc.lineContentLength(line);
        return length == text.length() && doc.text(doc.lineOffset(line), length).equals(text);
    }

    /** The document's own line break after {@code line}, or {@code delim} where it has none (its last line). */
    private static String ending(LineSource doc, int line, String delim) {
        if (line + 1 >= doc.lineCount()) {
            return delim;
        }
        int end = doc.lineOffset(line) + doc.lineContentLength(line);
        return doc.text(end, doc.lineOffset(line + 1) - end);
    }

    /**
     * The replacement of {@code [offset, offset + length)}, trimmed to the characters that really
     * change. Neovim reports whole lines, but Eclipse features that track text positions need the
     * small edit: in a linked rename (Alt+Shift+R) an edit that reaches outside the name ends the
     * rename, so {@code ciw} on the name must arrive as "replace the name", not "replace the line".
     */
    private static Edit diff(LineSource doc, int offset, int length, String replacement) {
        Edit inSpan = TextDiff.minimalEdit(doc.text(offset, length), replacement);
        return inSpan == null ? null : new Edit(offset + inSpan.offset(), inSpan.length(), inSpan.text());
    }

    private static boolean endsWithLineBreak(LineSource doc) {
        int len = doc.length();
        if (len == 0) {
            return false; // an empty document is one empty line without a final line break
        }
        char c = doc.text(len - 1, 1).charAt(0);
        return c == '\n' || c == '\r';
    }
}
