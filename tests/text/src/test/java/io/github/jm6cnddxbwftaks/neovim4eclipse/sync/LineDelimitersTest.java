// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.Position;
import org.eclipse.text.undo.DocumentUndoManagerRegistry;
import org.eclipse.text.undo.IDocumentUndoManager;
import org.junit.jupiter.api.Test;

/**
 * {@link LineDelimiters#convert} ({@code :set ff=dos}) and {@link LineDelimiters#watch}. How the delimiter is
 * remembered through Neovim's edits is in {@link BufferSynchronizerTest}.
 */
class LineDelimitersTest {

    private static final List<String> KINDS = List.of("\n", "\r\n", "\r");

    /** From any kind, or all of them mixed, to any: each line end Eclipse sees is the wanted one, and no text goes. */
    @Test
    void everyLineEndIsTheWantedOne() throws Exception {
        for (String from : List.of("\n", "\r\n", "\r", "mixed")) {
            for (String to : KINDS) {
                String mixedOrOne = "mixed".equals(from) ? "a\r\n\nb\r\r\n\rc\n" : String.join(from, "a", "", "b", "", "", "c", "");
                IDocument doc = new Document(mixedOrOne);
                LineDelimiters.convert(doc, to);
                assertEquals(String.join(to, "a", "", "b", "", "", "c", ""), doc.get());
                assertEquals(to, LineDelimiters.of(doc));
            }
        }
    }

    /**
     * Which edits change nothing Neovim has: another end for one line. Not a line that comes or goes, nor a
     * line end replaced together with text; nor anything once Neovim put a carriage return in.
     */
    @Test
    void anotherLineEndIsNothingNewToNeovim() {
        assertTrue(anew("a\nb\n", 1, 1, "\r\n"));
        assertTrue(anew("a\r\nb", 1, 2, "\n"));
        assertTrue(anew("a\n\nb", 2, 1, "\r"));
        assertFalse(anew("a\n\nb", 1, 1, "\r"), "a \\r\\n with the next line's for the moment");
        assertFalse(anew("a\r\rb", 2, 1, "\n"), "and with the one above");
        assertFalse(anew("a\r\nb", 1, 1, "\n"), "half of a line end");
        assertFalse(anew("a\r\nb", 2, 1, "\n"));
        assertFalse(anew("a\nb", 1, 0, "\n"), "a new line");
        assertFalse(anew("a\nb", 1, 1, ""), "joined");
        assertFalse(anew("ab\nc", 1, 2, "\n"));
        assertFalse(anew("a\nb", 2, 0, "\n"), "the last line has none");
        IDocument doc = new Document("a\nb\n");
        OwnLineBreaks.kept(doc, List.of("a\r"));
        assertFalse(LineDelimiters.onlyEndsALineAnew(doc, new DocumentEvent(doc, 1, 1, "\r\n")));
    }

    private static boolean anew(String text, int offset, int length, String now) {
        IDocument doc = new Document(text);
        return LineDelimiters.onlyEndsALineAnew(doc, new DocumentEvent(doc, offset, length, now));
    }

    /** The last line has no line end, and gets none. A text without any only remembers it, for its next line. */
    @Test
    void aLastLineWithoutALineEndKeepsNone() throws Exception {
        IDocument doc = new Document("a\nb");
        LineDelimiters.convert(doc, "\r\n");
        assertEquals("a\r\nb", doc.get());
        Document one = new Document("a");
        for (String to : KINDS) {
            LineDelimiters.convert(one, to);
            assertEquals("a", one.get());
            assertEquals(to, LineDelimiters.of(one));
            assertEquals(to, one.getDefaultLineDelimiter(), "Eclipse's own Enter follows it");
        }
    }

    /** A breakpoint or a bookmark is a position in the document: it stays on its text. */
    @Test
    void positionsStayOnTheirText() throws Exception {
        IDocument doc = new Document("one\ntwo\nthree\n");
        Position three = new Position(8, 5);
        doc.addPosition(three);
        LineDelimiters.convert(doc, "\r\n");
        assertTrue(!three.isDeleted());
        assertEquals("three", doc.get(three.getOffset(), three.getLength()));
    }

    /** Eclipse's Undo takes the conversion back in one step, the typing before it in another. */
    @Test
    void oneUndoStepTakesItBack() throws Exception {
        IDocument doc = new Document("one\ntwo\n");
        Object client = new Object();
        DocumentUndoManagerRegistry.connect(doc);
        IDocumentUndoManager undo = DocumentUndoManagerRegistry.getDocumentUndoManager(doc);
        undo.connect(client);
        try {
            List<String> told = new ArrayList<>();
            Consumer<String> watcher = told::add;
            LineDelimiters.watch(doc, watcher);
            doc.addDocumentListener(new EclipseEdits());
            doc.replace(0, 0, "x");
            LineDelimiters.convert(doc, "\r\n");
            assertEquals("xone\r\ntwo\r\n", doc.get());
            undo.undo();
            assertEquals("xone\ntwo\n", doc.get());
            assertEquals("\n", LineDelimiters.of(doc));
            assertEquals(List.of("\n", "\r\n", "\n"), told, "once for each new one");
            undo.undo();
            assertEquals("one\ntwo\n", doc.get());
        } finally {
            undo.disconnect(client);
            DocumentUndoManagerRegistry.disconnect(doc);
        }
    }

    @Test
    void aWatcherThatLeftHearsNothingAndLeavesTheNextOne() throws Exception {
        IDocument doc = new Document("one\n");
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        Consumer<String> left = first::add;
        LineDelimiters.watch(doc, left);
        LineDelimiters.watch(doc, second::add);
        LineDelimiters.unwatch(doc, left); // the old one's close, after the new one's start
        LineDelimiters.convert(doc, "\r\n");
        assertEquals(List.of("\n"), first);
        assertEquals(List.of("\n", "\r\n"), second);
    }

    /** What the synchronizers do around each edit of Eclipse's. */
    private static final class EclipseEdits implements IDocumentListener {
        @Override
        public void documentAboutToBeChanged(DocumentEvent event) {
            LineDelimiters.keep(event.getDocument());
        }

        @Override
        public void documentChanged(DocumentEvent event) {
            LineDelimiters.editedByEclipse(event.getDocument(), false);
        }
    }
}
