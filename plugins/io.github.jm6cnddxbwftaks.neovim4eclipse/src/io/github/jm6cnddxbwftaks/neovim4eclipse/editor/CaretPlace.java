// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;

/**
 * An editor's caret and selection as lines and columns, to put back after a change that gives lines other
 * line endings ({@code :set ff=dos}): every offset below the first line is another one then, and every line and
 * column the same.
 *
 * <p>Why the widget cannot be left to it: the conversion is made in a rewrite session, in which the text viewer
 * keeps the caret as an offset. One at a line's start touches the line end before it, which is replaced, and came
 * out at the end of the line above. Neovim's cursor followed it there, so the next {@code dd} deleted that line.
 *
 * @param anchorLine   the selection's other end, or the caret's place without one; 0-based
 * @param anchorColumn in UTF-16 chars
 */
record CaretPlace(int anchorLine, int anchorColumn, int caretLine, int caretColumn) {

    private static final Logger LOG = Logger.getLogger(CaretPlace.class.getName());

    /** Runs {@code change}, which only gives lines of {@code document} other line ends; each caret keeps its place. UI thread. */
    static void keep(List<EditorCaret> carets, IDocument document, Runnable change) {
        Map<EditorCaret, CaretPlace> places = new LinkedHashMap<>();
        for (EditorCaret caret : carets) {
            try {
                places.put(caret, of(caret, document));
            } catch (BadLocationException e) {
                LOG.log(Level.FINE, "No place to keep for a caret", e);
            }
        }
        change.run();
        places.forEach((caret, place) -> {
            try {
                if (!caret.isDisposed()) {
                    place.restore(caret, document);
                }
            } catch (BadLocationException e) {
                LOG.log(Level.FINE, "A caret lost its place", e);
            }
        });
    }

    static CaretPlace of(EditorCaret caret, IDocument document) throws BadLocationException {
        int at = caret.caretOffset();
        int anchor = at;
        if (caret.selectionLength() > 0) {
            int start = caret.selectionStart();
            anchor = at == start ? start + caret.selectionLength() : start;
        }
        int anchorLine = document.getLineOfOffset(anchor);
        int caretLine = document.getLineOfOffset(at);
        return new CaretPlace(anchorLine, anchor - document.getLineOffset(anchorLine),
                caretLine, at - document.getLineOffset(caretLine));
    }

    void restore(EditorCaret caret, IDocument document) throws BadLocationException {
        int at = offset(document, caretLine, caretColumn);
        int anchor = offset(document, anchorLine, anchorColumn);
        if (anchor != at) {
            caret.select(anchor, at);
        } else if (caret.caretOffset() != at || caret.selectionLength() > 0) {
            caret.moveCaret(at);
        }
    }

    private static int offset(IDocument document, int line, int column) throws BadLocationException {
        IRegion now = document.getLineInformation(Math.min(line, document.getNumberOfLines() - 1));
        return now.getOffset() + Math.min(column, now.getLength());
    }
}
