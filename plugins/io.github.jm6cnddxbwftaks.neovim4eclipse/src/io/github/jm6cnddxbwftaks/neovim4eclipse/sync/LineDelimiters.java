// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.DocumentRewriteSession;
import org.eclipse.jface.text.DocumentRewriteSessionType;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentExtension4;
import org.eclipse.jface.text.IRegion;
import org.eclipse.text.edits.MultiTextEdit;
import org.eclipse.text.edits.ReplaceEdit;
import org.eclipse.text.edits.TextEdit;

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
 * Line Delimiters To), and the text is read anew; also when an edit of Eclipse's only gives a line another end, as
 * its Undo of a conversion does in a file with both kinds. Where Neovim did put one in, only an edit of Eclipse's
 * that takes the last such line end away says so ({@link #editedByEclipse}).
 *
 * <p>Neovim's {@code 'fileformat'} follows it ({@link #watch}), and {@code :set ff=dos} sets it ({@link #convert}).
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
        /** Told of each new delimiter; {@code null}: nobody. */
        private Consumer<String> watcher;

        Own(String delimiter) {
            this.delimiter = delimiter;
        }

        /** The one place it changes, so that the watcher misses none. */
        void set(String now) {
            if (!now.equals(delimiter)) {
                delimiter = now;
                if (watcher != null) {
                    watcher.accept(now);
                }
            }
        }
    }

    private static final Map<IDocument, Own> REMEMBERED = Collections.synchronizedMap(new WeakHashMap<>());

    private LineDelimiters() {
    }

    /** The delimiter of {@code document}'s file. UI thread. */
    static String of(IDocument document) {
        return entryOf(document).delimiter;
    }

    private static Own entryOf(IDocument document) {
        Own own = REMEMBERED.get(document);
        if (own == null) {
            own = new Own(read(document));
            REMEMBERED.put(document, own);
        } else if (!OwnLineBreaks.hadCarriageReturns(document) && !endsALine(document, own.delimiter)) {
            readAnew(document, own);
        }
        return own;
    }

    /**
     * Has {@code watcher} told of the delimiter now, and each time it is another one. One for each document:
     * a second takes the first one's place. UI thread.
     */
    static void watch(IDocument document, Consumer<String> watcher) {
        Own own = entryOf(document);
        own.watcher = watcher;
        watcher.accept(own.delimiter);
    }

    /** Ends {@link #watch}, if {@code watcher} is still the document's. */
    static void unwatch(IDocument document, Consumer<String> watcher) {
        Own own = REMEMBERED.get(document);
        if (own != null && own.watcher == watcher) {
            own.watcher = null;
        }
    }

    /**
     * Gives every line of {@code document} that has a line end the end {@code delimiter}, which is the file's own from then on:
     * {@code :set ff=dos}. The same edits as Eclipse's own File &gt; Convert Line Delimiters To: one for each line
     * end, so that breakpoints and bookmarks stay on their lines (a new text for the whole document would drop them), and
     * one step for Eclipse's Undo. The rewrite session has the editor draw once, at the end; the caret is the
     * caller's to keep, and collapsed folds open, as with Eclipse's command. A {@code \r} inside one of Neovim's lines
     * is a line end here, as Eclipse shows it ({@link SplitLines}). A text without a line end only remembers the
     * delimiter for its next line. UI thread.
     */
    static void convert(IDocument document, String delimiter) throws BadLocationException {
        MultiTextEdit edits = new MultiTextEdit();
        for (int line = 0; line < document.getNumberOfLines(); line++) {
            String now = document.getLineDelimiter(line);
            if (now != null && !now.equals(delimiter)) { // null: the last line
                IRegion region = document.getLineInformation(line);
                edits.addChild(new ReplaceEdit(region.getOffset() + region.getLength(), now.length(), delimiter));
            }
        }
        if (edits.hasChildren()) {
            UndoSteps undoStep = new UndoSteps(document);
            UndoSteps.beforeChangeOnItsOwn(document);
            undoStep.beforeRemoteChange();
            IDocumentExtension4 ext4 = document instanceof IDocumentExtension4 extension ? extension : null;
            DocumentRewriteSession session = ext4 == null || ext4.getActiveRewriteSession() != null ? null
                    : ext4.startRewriteSession(DocumentRewriteSessionType.SEQUENTIAL);
            try {
                edits.apply(document, TextEdit.NONE);
            } finally {
                if (session != null) {
                    ext4.stopRewriteSession(session);
                }
                undoStep.close();
            }
        }
        OwnLineBreaks.forget(document); // what Neovim put in is a line end like the others now
        entryOf(document).set(delimiter);
        keep(document);
    }

    /**
     * Whether {@code edit}, about to be made, only gives a line another line end: Neovim, whose lines have none,
     * has the text after it already. Such an edit is not pushed, and Neovim's own change to that line has its
     * place in the document. Example: {@code :set ff=dos | %s/a/b/g} converts every line, and the substitution
     * arrives right behind it; with those lines taken for Eclipse's edits it was dropped. True also for each edit
     * of Eclipse's File &gt; Convert Line Delimiters To, and of its Undo.
     *
     * <p>Not where lines come or go: a {@code \r} that becomes {@code \n} behind another {@code \r} is that
     * one's {@code \r\n} for the moment. Nor once Neovim put a {@code \r} in ({@link OwnLineBreaks}), which may
     * be text of a line there. UI thread.
     */
    static boolean onlyEndsALineAnew(IDocument document, DocumentEvent edit) {
        String now = edit.getText();
        if (!"\n".equals(now) && !"\r\n".equals(now) && !"\r".equals(now) || OwnLineBreaks.hadCarriageReturns(document)) {
            return false;
        }
        try {
            int line = document.getLineOfOffset(edit.getOffset());
            IRegion text = document.getLineInformation(line);
            String before = document.getLineDelimiter(line);
            int end = text.getOffset() + text.getLength();
            if (before == null || edit.getOffset() != end || edit.getLength() != before.length()) {
                return false;
            }
            int next = end + before.length();
            boolean joinsAbove = "\n".equals(now) && end > 0 && document.getChar(end - 1) == '\r';
            boolean joinsBelow = "\r".equals(now) && next < document.getLength() && document.getChar(next) == '\n';
            return !joinsAbove && !joinsBelow;
        } catch (BadLocationException e) {
            return false; // cannot tell: an edit like any other
        }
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
     * this, Neovim's next whole text would make every line {@code \n} again.
     *
     * <p>Also when the edit only gave a line another end: the file is what it would be if it were opened now.
     * Example: a file whose first line ends in {@code \n} and second in {@code \r\n}, converted to
     * {@code \r\n}, and Eclipse's Undo. The second line still ends in {@code \r\n}, and without this a new line
     * got that end, too. Any line's end counts, not only the first's: with a lone {@code \r} on line 1 and
     * {@code \n} after it, a conversion to {@code \r} and its Undo never touch line 1. UI thread.
     *
     * @param endsALineAnew {@link #onlyEndsALineAnew} said so of the edit
     */
    static void editedByEclipse(IDocument document, boolean endsALineAnew) {
        Own own = REMEMBERED.get(document);
        if (own != null && endsALineAnew) {
            readAnew(document, own);
        }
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
        own.set(read);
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
