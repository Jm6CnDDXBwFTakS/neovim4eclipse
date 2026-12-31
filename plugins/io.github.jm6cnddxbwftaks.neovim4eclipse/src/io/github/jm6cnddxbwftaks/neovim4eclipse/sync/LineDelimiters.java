// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentExtension4;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineTextUtil;

/**
 * The line delimiter of a document's file ({@code \n}, {@code \r\n} or {@code \r}), which ends the lines
 * Neovim's changes add: Neovim sends lines without one.
 *
 * <p><b>Why it is remembered.</b> A JFace document has no such property. It reads its default delimiter from
 * its first line each time, which goes wrong in two cases:
 *
 * <ul>
 * <li>The text has no line break left. On Windows, {@code ggdG} and {@code u} in a {@code \n} file brought
 * every line back with {@code \r\n}, the platform's.
 * <li>Neovim put a carriage return at the end of the first line ({@code A}, {@code Ctrl-V Ctrl-M}). That
 * {@code \r} and the {@code \n} behind it read as {@code \r\n}, and Neovim's next whole text gave every
 * line of the {@code \n} file that delimiter.
 * </ul>
 *
 * Either way Git showed the whole file as changed. Vim decides {@code 'fileformat'} once, as it reads the
 * file, and no edit of the text changes it. So here: the delimiter is the one the document had when it was
 * first asked for, and stays while a line still has it, or if Neovim ever put a {@code \r} into the text
 * ({@link OwnLineBreaks}). Otherwise Eclipse changed the line ends (the file read again, File &gt; Convert
 * Line Delimiters To), and the text is read anew. Where Neovim did put one in, only an edit of Eclipse's that
 * takes the last such line end away says so ({@link #editedByEclipse}).
 *
 * <p>Weak keys: an entry goes when its document is no longer used.
 */
final class LineDelimiters {

    /** How many lines are searched for one with a delimiter: this runs before every edit. */
    private static final int SEARCHED_LINES = 1000;

    /** The delimiter of a document's file. UI thread. */
    private static final class Own {
        private String delimiter;
        /** Whether it ended a line of the text before the edit now being made ({@link #keep}). */
        private boolean endedALine;

        Own(String delimiter) {
            this.delimiter = delimiter;
        }
    }

    private static final Map<IDocument, Own> REMEMBERED = Collections.synchronizedMap(new WeakHashMap<>());

    private LineDelimiters() {
    }

    /** The delimiter of {@code document}'s file. UI thread. */
    static String of(IDocument document) {
        Own own = REMEMBERED.get(document);
        if (own == null) {
            own = new Own(read(document));
            REMEMBERED.put(document, own);
        } else if (!OwnLineBreaks.hadCarriageReturns(document) && !endsALine(document, own.delimiter)) {
            readAnew(document, own);
        }
        return own.delimiter;
    }

    /**
     * Has {@code document} use its file's delimiter, too, while no line can tell. Call it before each edit,
     * which may be the one that takes the last line break, on the UI thread. JFace has a place for this, the
     * initial line delimiter: Eclipse's own Enter in an emptied file follows it.
     */
    static void keep(IDocument document) {
        if (document instanceof IDocumentExtension4 ext4) {
            ext4.setInitialLineDelimiter(of(document));
        }
        Own own = REMEMBERED.get(document);
        if (own != null) {
            own.endedALine = endsALine(document, own.delimiter);
        }
    }

    /**
     * Call it after each edit of Eclipse's own (typing, a file read again, File &gt; Convert Line Delimiters
     * To), {@link #keep} having come before it. If the edit took away the last line end of the file's kind and
     * others are there, those are the file's now, and it is as if Neovim never put a {@code \r} in. Example:
     * a {@code ^M} typed and undone in a {@code \n} file, which Eclipse then converts to {@code \r\n}; without
     * this, Neovim's next whole text would make every line {@code \n} again. UI thread.
     */
    static void editedByEclipse(IDocument document) {
        Own own = REMEMBERED.get(document);
        if (own != null && own.endedALine && !endsALine(document, own.delimiter) && readAnew(document, own)) {
            OwnLineBreaks.forget(document);
        }
    }

    /** Takes the file's delimiter from the text. {@code false}, and nothing changes, if it has no line break. */
    private static boolean readAnew(IDocument document, Own own) {
        String read = read(document);
        if (!endsALine(document, read)) {
            return false;
        }
        own.delimiter = read;
        return true;
    }

    private static boolean endsALine(IDocument document, String delimiter) {
        try {
            int lines = Math.min(document.getNumberOfLines(), SEARCHED_LINES);
            for (int line = 0; line < lines; line++) { // the first one, as a rule
                if (delimiter.equals(document.getLineDelimiter(line))) {
                    return true;
                }
            }
        } catch (BadLocationException e) {
            // cannot tell: as if none did
        }
        return false;
    }

    /**
     * What the text says: the first line's delimiter, else what the document was opened with (the project's
     * setting), else the platform's.
     *
     * <p>A {@code \r} that Neovim keeps inside a line ({@link SplitLines}) also ends a line here, so on line 1
     * of a {@code \n} file the first delimiter is {@code \r}. So a lone {@code \r} counts only when no line
     * below (in the first {@value #SEARCHED_LINES}) ends in {@code \n} or {@code \r\n}: a file that really
     * uses {@code \r} alone (classic Mac OS) still gets it.
     */
    private static String read(IDocument document) {
        String first = document instanceof IDocumentExtension4 ext4 ? ext4.getDefaultLineDelimiter() : null;
        if (first != null && !first.isEmpty() && !"\r".equals(first)) {
            return first;
        }
        boolean carriageReturn = "\r".equals(first);
        try {
            int lines = Math.min(document.getNumberOfLines(), SEARCHED_LINES);
            for (int line = 0; line < lines; line++) {
                String delimiter = document.getLineDelimiter(line);
                if ("\r".equals(delimiter)) {
                    carriageReturn = true;
                } else if (delimiter != null && !delimiter.isEmpty()) {
                    return delimiter;
                }
            }
        } catch (BadLocationException e) {
            // cannot tell: the platform's
        }
        return carriageReturn ? "\r" : LineTextUtil.platformLineDelimiter();
    }
}
