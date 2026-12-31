// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentExtension4;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;

/**
 * {@link FinalNewlines#neovimLineCount}: Neovim's lines for a document, without the empty one
 * Eclipse shows after a final newline, and always the same count a push gives.
 */
class FinalNewlinesTest {

    @Test
    void theEmptyLineAfterAFinalNewlineIsNotNeovims() {
        assertEquals(2, FinalNewlines.neovimLineCount(new Document("alpha\nbeta\n")));
        assertEquals(1, FinalNewlines.neovimLineCount(new Document("alpha\r\n")), "CRLF too");
        assertEquals(2, FinalNewlines.neovimLineCount(new Document("alpha\nbeta")), "no final newline: every line");
        assertEquals(1, FinalNewlines.neovimLineCount(new Document("")), "an empty buffer has one line");
        assertEquals(1, FinalNewlines.neovimLineCount(new Document("\n")));
    }

    /** After {@code o} on the last line of {@code "a"}: {@code "a\n"} is two lines in Neovim. */
    @Test
    void aLineBreakAddedToATextWithoutAFinalNewlineStartsALine() {
        IDocument document = new Document("a");
        FinalNewlines.linesToPush(document); // decides: no final newline
        document.set("a\n");
        assertEquals(2, FinalNewlines.neovimLineCount(document));
    }

    /** Ctrl+A, Delete, then {@code u}: the empty text in between does not end the final newline. */
    @Test
    void anEmptiedTextKeepsItsFinalNewlineForWhatComesBack() {
        IDocument document = new Document("one\ntwo\n");
        FinalNewlines.linesToPush(document);
        LineDelimiters.keep(document); // as its synchronizer does before each edit
        document.set("");
        assertEquals(List.of(""), FinalNewlines.linesToPush(document));
        assertNull(BufferSynchronizer.fullBufferEdit(document, List.of(""), FinalNewlines.of(document)),
                "Neovim's one empty line is no text: the document stays empty, and unchanged");
        assertEquals("one\ntwo\n",
                BufferSynchronizer.fullBufferEdit(document, List.of("one", "two"), FinalNewlines.of(document)).text());

        document.set("one\ntwo"); // Eclipse deleted the last line break alone
        FinalNewlines.linesToPush(document);
        assertFalse(FinalNewlines.of(document));
    }

    /**
     * An edit of Eclipse's, as the synchronizers tell of it, and the push that follows it.
     *
     * @return the document's state before it, for {@link #undone}
     */
    private static long eclipseEdits(IDocument document, int offset, int length, String text) throws Exception {
        long before = ((IDocumentExtension4) document).getModificationStamp();
        DocumentEvent edit = new DocumentEvent(document, offset, length, text);
        FinalNewlines.beforeEclipseEdit(document, edit);
        document.replace(offset, length, text);
        FinalNewlines.afterEclipseEdit(document, edit);
        FinalNewlines.linesToPush(document);
        return before;
    }

    /** Ctrl+Z: Eclipse's undo makes the reverse edit and gives the document the stamp it had. */
    private static List<String> undone(IDocument document, int offset, int length, String text, long stamp) throws Exception {
        DocumentEvent edit = new DocumentEvent(document, offset, length, text);
        FinalNewlines.beforeEclipseEdit(document, edit);
        ((IDocumentExtension4) document).replace(offset, length, text, stamp);
        FinalNewlines.afterEclipseEdit(document, edit);
        return FinalNewlines.linesToPush(document);
    }

    private static IDocument opened(String text) {
        IDocument document = new Document(text);
        FinalNewlines.linesToPush(document);
        return document;
    }

    /** The last line break alone deleted: Neovim's lines are the same as before, so they do not bring it back; Ctrl+Z does. */
    @Test
    void aDeletedLastLineBreakComesBackWithEclipsesUndoOnly() throws Exception {
        IDocument document = opened("a\nb\n");
        long stamp = eclipseEdits(document, 3, 1, "");
        assertFalse(FinalNewlines.of(document));
        document.replace(0, 1, ""); // Neovim's x
        assertNull(FinalNewlines.withFinalNewlineAgain(document, new Edit(0, 0, "a"), "\n"), "u");
        document.replace(0, 0, "a");

        eclipseEdits(document, 3, 0, "\n");
        assertEquals(List.of("a", "b", ""), FinalNewlines.linesToPush(document), "an Enter typed at the end begins a line");
        eclipseEdits(document, 0, 1, "// a");
        eclipseEdits(document, 0, 4, "a");
        assertEquals(List.of("a", "b", ""), FinalNewlines.linesToPush(document), "and an edit and its reverse leave that line");
        eclipseEdits(document, 3, 1, "");
        assertEquals(List.of("a", "b"), undone(document, 3, 0, "\n", stamp), "Ctrl+Z");
    }

    /** Neovim deletes the empty last line of such a text: that line break goes, and the two texts stay equal. */
    @Test
    void anEmptyLastLineNeovimDeletesIsNoFinalNewline() throws Exception {
        IDocument document = opened("a\nb\n");
        eclipseEdits(document, 0, 4, "x");
        document.replace(0, 1, "a\nb\n"); // Neovim's "a", "b" and an empty line
        assertEquals(List.of("a", "b", ""), FinalNewlines.linesToPush(document));
        assertNull(FinalNewlines.withFinalNewlineAgain(document, new Edit(3, 1, ""), "\n"));
        assertFalse(FinalNewlines.of(document));
    }

    /** The same lines pasted without the line break: that is what the user wants, also after x and u. */
    @Test
    void theSameLinesPastedWithoutTheLineBreakStayWithoutIt() throws Exception {
        for (String first : new String[] { "x", "a\nb" }) {
            IDocument document = opened("a\nb\n");
            eclipseEdits(document, 0, 4, first);
            eclipseEdits(document, 0, first.length(), "a\nb");
            document.replace(0, 1, "");
            assertNull(FinalNewlines.withFinalNewlineAgain(document, new Edit(0, 0, "a"), "\n"), first);
        }
    }

    /** A text put behind the last line break makes that an ordinary one; without that text it is the final newline again. */
    @Test
    void aTextPutBehindTheFinalNewlineTakesItUntilItIsUndone() throws Exception {
        IDocument document = opened("a\n");
        eclipseEdits(document, 2, 0, "b");
        assertFalse(FinalNewlines.of(document));
        Edit undo = FinalNewlines.withFinalNewlineAgain(document, new Edit(1, 2, ""), "\n");
        assertEquals(new Edit(2, 1, ""), undo, "u: Neovim's lines are \"a\" again");

        IDocument again = opened("a\n");
        long stamp = eclipseEdits(again, 2, 0, "b");
        assertEquals(List.of("a"), undone(again, 2, 1, "", stamp), "Ctrl+Z");
    }

    /** The lines come back one after the other, from the top or from the bottom: the last one brings the final newline. */
    @Test
    void linesThatComeBackOneByOneBringTheFinalNewlineWithTheLast() throws Exception {
        for (List<Integer> order : List.of(List.of(0, 1, 2, 3), List.of(3, 2, 1, 0), List.of(2, 0, 3, 1))) {
            IDocument document = opened("a\nb\nc\nd\n");
            eclipseEdits(document, 0, 8, "a;\nb;\nc;\nd;");
            for (int line : order) {
                Edit edit = new Edit(document.getLineOffset(line) + 1, 1, "");
                Edit withLineBreak = FinalNewlines.withFinalNewlineAgain(document, edit, "\n");
                boolean last = line == order.get(3);
                assertEquals(last, withLineBreak != null, order + ", line " + line);
                Edit made = last ? withLineBreak : edit;
                document.replace(made.offset(), made.length(), made.text());
            }
            assertEquals("a\nb\nc\nd\n", document.get(), order.toString());
        }
    }

    /**
     * {@code ggdG}, a text pasted by Eclipse, {@code u}, {@code u}: the empty text is one with a final newline to come
     * again, so the lines come back with it. Not in a file that had none.
     */
    @Test
    void aTextPutIntoAnEmptiedOneAndUndoneLeavesTheFinalNewlineToCome() throws Exception {
        for (String text : new String[] { "a\nb\n", "a\nb" }) {
            IDocument document = opened(text);
            document.set(""); // Neovim's ggdG
            eclipseEdits(document, 0, 0, "x\ny");
            assertFalse(FinalNewlines.of(document));
            Edit partly = new Edit(1, 2, "");
            assertNull(FinalNewlines.withFinalNewlineAgain(document, partly, "\n"), "some text is left");
            Edit undo = new Edit(0, 3, "");
            boolean hadOne = text.endsWith("\n");
            assertEquals(hadOne ? undo : null, FinalNewlines.withFinalNewlineAgain(document, undo, "\n"));
            document.set("");
            assertEquals(hadOne, FinalNewlines.isToCome(document));
        }
    }

    /** A text put into an emptied one with its last line break, which the user deletes then: the file is one without. */
    @Test
    void aLineBreakDeletedLaterIsNotToComeAgain() throws Exception {
        IDocument document = opened("a\n");
        document.set(""); // Neovim's ggdG
        eclipseEdits(document, 0, 0, "x\n");
        eclipseEdits(document, 1, 1, "");
        assertNull(FinalNewlines.withFinalNewlineAgain(document, new Edit(0, 1, ""), "\n"), "ggdG");
    }

    /** The whole text cut and pasted again without its last line break, faster than the push: it stays without. */
    @Test
    void theSameLinesPastedBeforeAPushStayWithoutTheLineBreak() throws Exception {
        IDocument document = opened("a\nb\n");
        DocumentEvent cut = new DocumentEvent(document, 0, 4, "");
        FinalNewlines.beforeEclipseEdit(document, cut);
        document.set("");
        FinalNewlines.afterEclipseEdit(document, cut);
        eclipseEdits(document, 0, 0, "a\nb");
        document.replace(0, 1, ""); // x
        assertNull(FinalNewlines.withFinalNewlineAgain(document, new Edit(0, 0, "a"), "\n"), "u");
    }

    /** A new file: the first text Eclipse puts in, before the first push, was never one with a final newline. */
    @Test
    void anEmptyTextBeforeTheFirstPushHadNoFinalNewline() throws Exception {
        IDocument document = new Document("");
        long stamp = eclipseEdits(document, 0, 0, "abc");
        assertEquals(List.of(""), undone(document, 0, 3, "", stamp));
        assertFalse(FinalNewlines.of(document));
    }

    /** Only the lines that had it get it back, and each line keeps its own line break. */
    @Test
    void onlyTheTextThatHadTheFinalNewlineGetsItBack() throws Exception {
        IDocument document = opened("a\r\nb\nc\r\n");
        eclipseEdits(document, 5, 3, "x"); // "c" and its line break
        assertNull(FinalNewlines.withFinalNewlineAgain(document, new Edit(5, 1, "d"), "\r\n"), "another text");
        assertFalse(FinalNewlines.of(document));
        Edit undo = FinalNewlines.withFinalNewlineAgain(document, new Edit(5, 1, "c"), "\r\n");
        document.replace(undo.offset(), undo.length(), undo.text());
        assertEquals("a\r\nb\nc\r\n", document.get());
        assertTrue(FinalNewlines.of(document));

        IDocument none = opened("a\nb");
        eclipseEdits(none, 0, 3, "x");
        assertNull(FinalNewlines.withFinalNewlineAgain(none, new Edit(0, 1, "a\nb"), "\n"), "it had none");
    }

    @Test
    void theCountIsTheOneAPushGives() {
        for (String text : new String[] { "", "a", "a\n", "a\nb\n", "a\n\n", "a\r\nb\r\n", "\n\n" }) {
            for (Boolean firstHadOne : new Boolean[] { null, true, false }) {
                IDocument document = new Document(firstHadOne == null ? text : firstHadOne ? "x\n" : "x");
                if (firstHadOne != null) {
                    FinalNewlines.linesToPush(document);
                    document.set(text);
                }
                assertEquals(FinalNewlines.linesForNeovim(document).size(), FinalNewlines.neovimLineCount(document),
                        () -> "\"" + text.replace("\n", "\\n").replace("\r", "\\r") + "\" after " + firstHadOne);
            }
        }
    }
}
