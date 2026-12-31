// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentExtension4;
import org.eclipse.jface.text.IRegion;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineTextUtil;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TextDiff;

/**
 * Remembers, per document, whether its last line break is a final newline after Neovim's last
 * line (Vim's {@code 'eol'}), for everything that moves text between that document and its Neovim
 * buffer: {@link BufferSynchronizer} while an editor shows it, {@link UnattachedDocumentSync}
 * otherwise. One place, because a document moves between the two (its editor is switched away
 * from, and {@code :bufdo} then edits its buffer), and both must agree with the buffer.
 *
 * <p>Why it is remembered and not read from the text: see {@link LineTextUtil}. Example: after
 * {@code o} on the last line of {@code "a"}, the text {@code "a\n"} is {@code ["a", ""]} without a
 * final newline; read from the text it would be {@code ["a"]} with one.
 *
 * <p>An Eclipse edit can take the final newline: a text without one pasted over the whole file. An undo of that
 * edit has to bring it back. Eclipse's Ctrl+Z goes back to a state of the document, which is known to have had one
 * ({@link #HAD_UNTIL}). Neovim's {@code u} sends lines, and lines say nothing of a final newline: so the lines
 * the text had are kept, and the same lines again end as they did ({@link #TAKEN_FROM}).
 *
 * <p>Weak keys: an entry goes when its document is no longer used. UI thread, like the documents.
 *
 * <p>Public for {@link #neovimLineCount}, which the editor needs to keep Neovim's cursor inside the
 * buffer; the rest stays with {@code sync/}.
 */
public final class FinalNewlines {

    private static final Map<IDocument, Boolean> KNOWN = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Until which of its states (modification stamps) a document had its final newline: the newest one Eclipse
     * made an edit in while it had one. A document without one now has it again as soon as Eclipse's undo is back
     * at such a state, since an undo restores the stamp and a new change always gets a higher one. So no text is
     * compared, and an Enter typed at the end of the text is not taken for the final newline.
     *
     * <p>Not exact where Neovim's {@code u} and Ctrl+Z are mixed, since {@code u} is a new state for Eclipse. Example:
     * {@code x} pasted over all, {@code o}, {@code u}, {@code u}, then Ctrl+Z twice: Eclipse shows the line that
     * {@code o} opened again, and Neovim takes its line break for the final newline. The file is the same.
     */
    private static final Map<IDocument, Long> HAD_UNTIL = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The lines a document had before the Eclipse edit that took its final newline, for Neovim's {@code u}, which
     * brings lines and no stamp. Whole lines, not a hash: a wrong match would change the text. Not kept where the
     * lines are the same without the line break ({@link #takesOnlyTheLineBreak}).
     */
    private static final class TakenFrom {
        private final List<String> lines;
        /** The line the document last differed in, where the next comparison begins ({@link #mayRead}). */
        private int differs;

        TakenFrom(List<String> lines) {
            this.lines = lines;
        }
    }

    private static final Map<IDocument, TakenFrom> TAKEN_FROM = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The documents that were empty, their final newline to come ({@link #isToCome}), when an Eclipse edit put in a
     * text without one. Neovim's {@code u} empties them again, and the final newline is to come as before. Apart from
     * {@link #TAKEN_FROM}: that may hold the text from before a Delete that emptied the document, which a second
     * {@code u} brings back. Example: {@code ggdG}, {@code x} pasted by Eclipse, {@code u}, {@code u}.
     */
    private static final Set<IDocument> FILLED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private FinalNewlines() {
    }

    /**
     * Eclipse is about to make {@code edit}, which Neovim did not ask for: notes the state the document has its
     * final newline in, and its lines if the edit takes that. Reads the text only then, not at each key typed.
     * UI thread.
     */
    static void beforeEclipseEdit(IDocument document, DocumentEvent edit) {
        int length = document.getLength();
        boolean endsWithBreak = isLineBreakBefore(document, length);
        Boolean known = KNOWN.get(document);
        if (known == null ? !endsWithBreak : !known) {
            return; // it has none
        }
        if (document instanceof IDocumentExtension4 withStamps) {
            HAD_UNTIL.merge(document, withStamps.getModificationStamp(), Math::max);
        }
        String by = edit.getText() == null ? "" : edit.getText();
        if (length == 0) { // has one to come: an empty text that never had one was ruled out above
            if (!LineTextUtil.endsWithLineBreak(by)) {
                FILLED.add(document);
            }
            return;
        }
        if (!endsWithBreak || edit.getOffset() + edit.getLength() != length) {
            return;
        }
        // Also a text put behind the last line break takes the final newline: it is an ordinary line break then.
        boolean endsWithOne = by.isEmpty() ? isLineBreakBefore(document, edit.getOffset()) : LineTextUtil.endsWithLineBreak(by);
        if (endsWithOne) {
            return;
        }
        if (takesOnlyTheLineBreak(document, edit.getOffset(), by)) {
            TAKEN_FROM.remove(document);
        } else {
            TAKEN_FROM.put(document, new TakenFrom(LineTextUtil.splitDocumentLines(document.get())));
        }
    }

    /**
     * Whether {@code by}, put in place of the text from {@code offset} on, leaves the same lines without the last line
     * break. The user wants them without, and Neovim's lines cannot tell the two apart. Example: the last line break
     * deleted, then {@code x} and {@code u}: the lines are as they were, and the line break stays deleted.
     */
    private static boolean takesOnlyTheLineBreak(IDocument document, int offset, String by) {
        try {
            String end = document.get(offset, document.getLength() - offset);
            return end.equals(by + "\r\n") || end.equals(by + "\n") || end.equals(by + "\r");
        } catch (BadLocationException e) {
            return false; // not in the document: the edit fails as well
        }
    }

    /** Whether a line of {@code document} ends right before {@code offset}. */
    private static boolean isLineBreakBefore(IDocument document, int offset) {
        try {
            char last = offset == 0 ? 0 : document.getChar(offset - 1);
            return last == '\n' || last == '\r';
        } catch (BadLocationException e) {
            return false; // not in the document: the edit fails as well
        }
    }

    /**
     * Eclipse made {@code edit}. If it was an undo back to a state with the final newline ({@link #HAD_UNTIL}), the
     * document has that again. Example: a text pasted over the whole file, and Ctrl+Z. Without this Neovim had an
     * empty line more than the file, and {@code Gdd} deleted that one. UI thread.
     *
     * @return whether the document has it again: Neovim's lines may differ by one more than the edit tells
     */
    static boolean afterEclipseEdit(IDocument document, DocumentEvent edit) {
        Long hadUntil = HAD_UNTIL.get(document);
        int length = document.getLength();
        if (Boolean.FALSE.equals(KNOWN.get(document)) && hadUntil != null && document instanceof IDocumentExtension4 withStamps
                && withStamps.getModificationStamp() <= hadUntil && (length == 0 || isLineBreakBefore(document, length))) {
            hasOneAgain(document);
            return true;
        }
        TakenFrom taken = TAKEN_FROM.get(document);
        if (taken != null && mayRead(document, new Edit(edit.getOffset(), 0, ""), taken)
                && LineTextUtil.reads(document.get(), taken.lines, false)) {
            TAKEN_FROM.remove(document); // the same lines put in without it: see takesOnlyTheLineBreak
        }
        return false;
    }

    /**
     * Whether {@code document} is empty and to end with a final newline once it has text. Example: after {@code ggdG}, or
     * Ctrl+A and Delete, in a file that ended with one.
     */
    static boolean isToCome(IDocument document) {
        return document.getLength() == 0 && Boolean.TRUE.equals(KNOWN.get(document));
    }

    /**
     * The edit to make for a change of Neovim's, if it brings the lines back whose final newline an Eclipse
     * edit took: {@code edit} with that line break. The document has a final newline from then on, also if Neovim's
     * {@code Ctrl-R} brings the other text back: Vim would have given that one too. Example: a text pasted over the
     * whole file, and {@code u}.
     *
     * @param edit      what the change comes to for a document without a final newline; {@code null}: nothing
     * @param delimiter the line break to add
     * @return {@code null} for any other change: {@code edit} is right
     */
    static Edit withFinalNewlineAgain(IDocument document, Edit edit, String delimiter) {
        TakenFrom taken = TAKEN_FROM.get(document);
        if (edit == null || !Boolean.FALSE.equals(KNOWN.get(document))) {
            return null;
        }
        if (edit.text().isEmpty() && edit.length() == document.getLength() && FILLED.contains(document)) {
            hasOneAgain(document);
            return edit; // no text, so no line break yet
        }
        if (taken == null || !mayRead(document, edit, taken)) {
            return null;
        }
        String before = document.get();
        String after = before.substring(0, edit.offset()) + edit.text() + before.substring(edit.offset() + edit.length());
        if (!LineTextUtil.reads(after, taken.lines, false)) {
            return null;
        }
        Edit withLineBreak = TextDiff.documentEdit(before, after + delimiter);
        if (withLineBreak != null) { // null: Neovim deleted an empty last line, and that line break goes
            hasOneAgain(document);
        }
        return withLineBreak;
    }

    /**
     * Whether {@code document} may read {@code taken}'s lines after {@code edit}, without a copy of the text: a quick no
     * from the number of lines, the start of the edited line, and one line that differs elsewhere. Neovim may make
     * thousands of changes in a row on the UI thread, in a file of any size, each asking this. Example:
     * {@code :g/./normal A;} and {@code u}, in a text that has as many lines as the kept one.
     */
    private static boolean mayRead(IDocument document, Edit edit, TakenFrom taken) {
        List<String> lines = taken.lines;
        try {
            int first = document.getLineOfOffset(edit.offset());
            int removed = document.getLineOfOffset(edit.offset() + edit.length()) - first;
            int added = document.computeNumberOfLines(edit.text());
            if (document.getNumberOfLines() - removed + added != lines.size()) {
                return false;
            }
            int start = document.getLineOffset(first);
            String rest = edit.length() == 0 && edit.text().isEmpty()
                    ? document.get(edit.offset(), document.getLineInformation(first).getLength() - (edit.offset() - start))
                    : edit.text().lines().findFirst().orElse("");
            if (!lines.get(first).startsWith(document.get(start, edit.offset() - start) + rest)) {
                return false;
            }
            // From the line that differed last time on, and around: the changes in a row go through the file one
            // way or the other, so all of them together look at each line about once.
            for (int i = 0; i < lines.size(); i++) {
                int line = (taken.differs + i) % lines.size();
                if (line >= first && line <= first + added) {
                    continue; // the edit's own lines
                }
                IRegion now = document.getLineInformation(line < first ? line : line - added + removed);
                String kept = lines.get(line);
                if (now.getLength() != kept.length() || !kept.equals(document.get(now.getOffset(), now.getLength()))) {
                    taken.differs = line;
                    return false;
                }
            }
            return true;
        } catch (BadLocationException e) {
            return true; // cannot tell: the caller reads the text
        }
    }

    private static void hasOneAgain(IDocument document) {
        KNOWN.put(document, true);
        TAKEN_FROM.remove(document);
        FILLED.remove(document);
    }

    /**
     * Whether {@code document} has a final newline: as decided at its first push, or, before any
     * push, read from its text (all there is to go by then).
     */
    static boolean of(IDocument document) {
        Boolean known = KNOWN.get(document);
        return known != null ? known : LineTextUtil.endsWithLineBreak(document.get());
    }

    /**
     * How many lines Neovim's buffer has for {@code document} as it stands: Eclipse's lines, less
     * the empty one Eclipse shows after a final newline, which Neovim does not have (Vim's
     * {@code 'eol'}). The same count {@link LineTextUtil#toNeovim} gives, from the last character
     * alone, so it is cheap enough for every caret move in a long file.
     *
     * <p>Example: {@code "alpha\nbeta\n"} has 3 lines in Eclipse (the third empty) and 2 in Neovim.
     * After {@code o} on the last line of {@code "a"}, {@code "a\n"} has no final newline: its
     * empty second line is a line in Neovim too, so the count is 2.
     */
    public static int neovimLineCount(IDocument document) {
        Boolean known = KNOWN.get(document);
        return neovimLineCount(document, known == null || known);
    }

    /**
     * The same, for a caller that has read {@link #of} already.
     *
     * @param finalNewline whether a line break the text ends with is its final newline
     */
    static int neovimLineCount(IDocument document, boolean finalNewline) {
        int lines = document.getNumberOfLines();
        return finalNewline && isLineBreakBefore(document, document.getLength()) ? Math.max(1, lines - 1) : lines;
    }

    /**
     * The document's lines for Neovim ({@link LineTextUtil#toNeovim}), keeping its final newline as
     * decided before, without deciding it if it was not: a read, for the UI tests' text check at the
     * end of each test ({@code SyncProbe} in the tests). Read on the UI thread.
     */
    static List<String> linesForNeovim(IDocument document) {
        return LineTextUtil.toNeovim(document.get(), KNOWN.get(document)).lines();
    }

    /**
     * Like {@link #linesForNeovim}, for a push: also remembers the final newline decided, so that
     * later reads and pushes keep it. Read on the UI thread.
     */
    static List<String> linesToPush(IDocument document) {
        LineTextUtil.NeovimLines push = LineTextUtil.toNeovim(document.get(), KNOWN.get(document));
        KNOWN.put(document, push.finalNewline());
        return push.lines();
    }
}
