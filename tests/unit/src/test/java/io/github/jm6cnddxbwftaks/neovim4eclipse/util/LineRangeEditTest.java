// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;

import org.junit.jupiter.api.Test;

/**
 * Tests {@link LineRangeEdit} against a string-backed document that mimics Eclipse's
 * {@code IDocument} line model (including the empty "phantom" line after a trailing delimiter).
 */
class LineRangeEditTest {

    /** Applies the change to a document whose line break at the end, if any, is a final newline. */
    private static String apply(String doc, int first, int last, List<String> newLines, String delim) {
        return apply(doc, true, first, last, newLines, delim);
    }

    private static String apply(String doc, boolean finalNewline, int first, int last, List<String> newLines,
            String delim) {
        Edit edit = LineRangeEdit.compute(new StringLineSource(doc), first, last, newLines, delim, finalNewline,
                newLines == null || newLines.stream().noneMatch(line -> line.indexOf('\r') >= 0)); // as sync/OwnLineBreaks
        if (edit == null) {
            return doc;
        }
        return doc.substring(0, edit.offset()) + edit.text() + doc.substring(edit.offset() + edit.length());
    }

    // ---- targeted cases ----

    @Test
    void replaceSingleLineKeepsDelimiterAndNeighbors() {
        assertEquals("a\nX\nc\n", apply("a\nb\nc\n", 1, 2, List.of("X"), "\n"));
    }

    @Test
    void replaceSingleLineKeepsCrLfDelimiter() {
        assertEquals("a\r\nX\r\nc\r\n", apply("a\r\nb\r\nc\r\n", 1, 2, List.of("X"), "\r\n"));
    }

    /** In a file with both kinds of line break each line keeps its own; a new line gets the file's first. */
    @Test
    void eachLineKeepsItsOwnLineBreak() {
        String mixed = "a\r\nb\nc\r\nd\n";
        assertEquals(mixed, apply(mixed, 0, 4, List.of("a", "b", "c", "d"), "\r\n"));
        assertEquals("a\r\nB\nC\r\nd\n", apply(mixed, 1, 3, List.of("B", "C"), "\r\n"), ":2,3s");
        assertEquals("a\r\nb c\r\nd\n", apply(mixed, 1, 3, List.of("b c"), "\r\n"), "2GJ");
        assertEquals("b\nc\r\nd\n", apply(mixed, 0, 4, List.of("b", "c", "d"), "\r\n"), "the whole text after dd");
        assertEquals("b\nc\r\nd\nnew\r\n", apply(mixed, 0, 4, List.of("b", "c", "d", "new"), "\r\n"),
                "as many lines as before, but each is another one: a macro's ggddGonew");
        assertEquals("a\r\nx\r\nb\n\tc\r\nd\n", apply(mixed, 0, 4, List.of("a", "x", "b", "\tc", "d"), "\r\n"),
                "changes in two places");
        assertEquals("a\r\nb\nx\r\nc\r\nd\n", apply(mixed, 0, 4, List.of("a", "b", "x", "c", "d"), "\r\n"), "a new line");
    }

    /** One half of a CRLF is never added or taken away by itself: a document counts wrong after that. */
    @Test
    void aLineBreakIsNeverCutInTwo() {
        assertEquals(new Edit(1, 2, "\nz\n"), TextDiff.aroundLineBreaks("a\r\nb\n", new Edit(1, 1, "\nz")));
        assertEquals(new Edit(1, 1, "\r\n"), TextDiff.aroundLineBreaks("a\nb", new Edit(1, 0, "\r")));
        assertEquals(new Edit(1, 2, "\n"), TextDiff.aroundLineBreaks("a\r\nb", new Edit(1, 1, "")));
        assertEquals(new Edit(1, 2, "\r"), TextDiff.aroundLineBreaks("a\r\nb", new Edit(2, 1, "")));
        assertEquals(new Edit(1, 3, "\r\n"), TextDiff.aroundLineBreaks("a\rx\nb", new Edit(2, 1, "")));
        assertEquals(new Edit(1, 1, "x"), TextDiff.aroundLineBreaks("a\nb", new Edit(1, 1, "x")));
    }

    /**
     * Neovim's one line "\ra" keeps its carriage return in the document, which then counts one
     * line more than Neovim: the caller translates line numbers until Neovim splits it too (sync/SplitLines).
     */
    @Test
    void aCarriageReturnInsideALineIsKeptAndSplitsIt() {
        String after = apply("a\nb\nc\n", 0, 1, List.of("\ra"), "\n");
        assertEquals("\ra\nb\nc\n", after);
        assertEquals(5, new StringLineSource(after).lineCount(), "\"\", a, b, c and the phantom line");
    }

    @Test
    void identicalContentIsANoOp() {
        assertNull(LineRangeEdit.compute(new StringLineSource("a\nb\n"), 0, 1, List.of("a"), "\n", true, true));
        assertNull(LineRangeEdit.compute(new StringLineSource("a\nb\n"), 0, 2, List.of("a", "b"), "\n", true, true));
    }

    @Test
    void joiningLinesDoesNotGlueTheFollowingLine() {
        // Regression: `J` on "a\nb\nc" yields first=0,last=2,["a b"]. The old code lost the
        // delimiter and produced "a bc".
        assertEquals("a b\nc\n", apply("a\nb\nc\n", 0, 2, List.of("a b"), "\n"));
    }

    @Test
    void pureInsertionInTheMiddleAddsWholeLines() {
        // Regression: `first == last` was treated as a full-buffer replace and wiped the document.
        assertEquals("a\nX\nb\nc\n", apply("a\nb\nc\n", 1, 1, List.of("X"), "\n"));
        assertEquals("a\nX\nY\nb\nc\n", apply("a\nb\nc\n", 1, 1, List.of("X", "Y"), "\n"));
    }

    @Test
    void linewisePasteAboveTheCurrentLineAddsANewLine() {
        // `yyP` on line 2 of "a\nb\nc": Neovim reports an insertion at index 1.
        assertEquals("a\nb\nb\nc\n", apply("a\nb\nc\n", 1, 1, List.of("b"), "\n"));
        // Same result if Neovim instead reports "line before + new line" as one replaced range.
        assertEquals("a\nb\nb\nc\n", apply("a\nb\nc\n", 0, 1, List.of("a", "b"), "\n"));
    }

    @Test
    void linewisePasteOnASingleLineDocumentAddsANewLine() {
        assertEquals("foo\nfoo", apply("foo", 0, 0, List.of("foo"), "\n"));
        assertEquals("foo\nfoo\n", apply("foo\n", 0, 0, List.of("foo"), "\n"));
    }

    @Test
    void insertionAtTheStart() {
        assertEquals("X\na\nb\n", apply("a\nb\n", 0, 0, List.of("X"), "\n"));
    }

    @Test
    void appendAfterLastLineWithFinalNewlineKeepsIt() {
        assertEquals("a\nb\nc\n\n", apply("a\nb\nc\n", 3, 3, List.of(""), "\n"));
        assertEquals("a\nb\nX\n", apply("a\nb\n", 2, 2, List.of("X"), "\n"));
        assertEquals("a\n\n", apply("a\n", 1, 1, List.of(""), "\n")); // Neovim `o` on the only line
    }

    @Test
    void appendAfterLastLineWithoutFinalNewlineStartsANewLineAndAddsNoFinalNewline() {
        assertEquals("a\nb", apply("a", 1, 1, List.of("b"), "\n"));
        assertEquals("a\nb\nc", apply("a", 1, 1, List.of("b", "c"), "\n"));
    }

    /**
     * Without a final newline, a line break at the end starts an empty last line: {@code "a\nb\n"}
     * is {@code ["a", "b", ""]}, what {@code o} on the last line of {@code "a\nb"} makes.
     */
    @Test
    void anEmptyLastLineWithoutAFinalNewlineIsALine() {
        assertEquals("a\nb\n", apply("a\nb", false, 2, 2, List.of(""), "\n"), "o on the last line");
        assertEquals("a\nb\n\n", apply("a\nb\n", false, 3, 3, List.of(""), "\n"), "o on the empty last line");
        assertEquals("a\nb\nX", apply("a\nb\n", false, 2, 3, List.of("X"), "\n"), "typing on it");
        assertEquals("a\nb", apply("a\nb\n", false, 2, 3, List.of(), "\n"), "dd on it");
        assertEquals("a\nb\n", apply("a\nb\n", false, 0, -1, List.of("a", "b", ""), "\n"), "a full sync");
    }

    @Test
    void deleteMiddleLine() {
        assertEquals("a\nc\n", apply("a\nb\nc\n", 1, 2, List.of(), "\n"));
    }

    @Test
    void deleteSeveralLines() {
        assertEquals("a\nd\n", apply("a\nb\nc\nd\n", 1, 3, List.of(), "\n"));
    }

    @Test
    void deleteLastLineKeepsTheFinalNewlineStateOfTheDocument() {
        assertEquals("a\n", apply("a\nb\n", 1, 2, List.of(), "\n"));
        assertEquals("a", apply("a\nb", 1, 2, List.of(), "\n"), "no final newline before, none after");
    }

    @Test
    void replacingTheLastLineKeepsTheFinalNewlineStateOfTheDocument() {
        assertEquals("a\nX\n", apply("a\nb\n", 1, 2, List.of("X"), "\n"));
        assertEquals("a\nX", apply("a\nb", 1, 2, List.of("X"), "\n"));
        assertEquals("a\nX\nY\n", apply("a\nb\n", 1, 2, List.of("X", "Y"), "\n"));
        assertEquals("a\nX\nY", apply("a\nb", 1, 2, List.of("X", "Y"), "\n"));
    }

    @Test
    void trailingBlankLinesAreRealLines() {
        assertEquals("a\n\n\n", apply("a\n\n", 2, 2, List.of(""), "\n"));
        assertEquals("a\n", apply("a\n\n", 1, 2, List.of(), "\n"));
    }

    @Test
    void replaceOneLineWithSeveral() {
        assertEquals("a\nX\nY\nc\n", apply("a\nb\nc\n", 1, 2, List.of("X", "Y"), "\n"));
    }

    @Test
    void replaceSeveralLinesWithOne() {
        assertEquals("a\nX\nd\n", apply("a\nb\nc\nd\n", 1, 3, List.of("X"), "\n"));
    }

    @Test
    void negativeLastMeansThroughEndOfDocumentAndKeepsFinalNewlineState() {
        assertEquals("X\nY\n", apply("a\nb\nc\n", 0, -1, List.of("X", "Y"), "\n"));
        assertEquals("X\nY", apply("a\nb\nc", 0, -1, List.of("X", "Y"), "\n"));
    }

    @Test
    void nullNewLinesIsADeletion() {
        assertEquals("a\nc\n", apply("a\nb\nc\n", 1, 2, null, "\n"));
    }

    @Test
    void emptyDocumentReceivesFirstLine() {
        assertEquals("hello", apply("", false, 0, 1, List.of("hello"), "\n")); // a file opened empty has none
    }

    // ---- randomized: result must EXACTLY equal the model edit on the line list ----

    @Test
    void randomEditsMatchTheLineListModelExactly() {
        Random random = new Random(20260101L);
        String[] delimiters = { "\n", "\r\n" };
        for (int round = 0; round < 5000; round++) {
            String delim = delimiters[random.nextInt(delimiters.length)];
            boolean finalNewline = random.nextBoolean();
            // Any lines, an empty last line without a final newline too: the flag tells them apart.
            List<String> model = randomLines(random, 1 + random.nextInt(6), true);
            String doc = LineTextUtil.linesToDocumentText(model, delim, finalNewline);

            int first = random.nextInt(model.size() + 1);
            int last = first + random.nextInt(model.size() - first + 1);
            List<String> replacement = randomLines(random, random.nextInt(4), false);
            boolean wholeBuffer = first == 0 && last == model.size();
            if (wholeBuffer && replacement.isEmpty()) {
                replacement = List.of(""); // a Neovim buffer always keeps at least one line
            }

            List<String> expectedLines = new ArrayList<>(model.subList(0, first));
            expectedLines.addAll(replacement);
            expectedLines.addAll(model.subList(last, model.size()));
            String expected = LineTextUtil.linesToDocumentText(expectedLines, delim, finalNewline);

            String result = apply(doc, finalNewline, first, last, replacement, delim);

            assertEquals(expected, result, "round " + round + " doc=" + escape(doc) + " first=" + first
                    + " last=" + last + " new=" + replacement + " finalNewline=" + finalNewline);
        }
    }

    private static List<String> randomLines(Random random, int count, boolean allowEmpty) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            lines.add(allowEmpty && random.nextInt(4) == 0 ? "" : "l" + random.nextInt(100));
        }
        return lines;
    }

    private static String escape(String s) {
        return s.replace("\r", "\\r").replace("\n", "\\n");
    }

    /** {@code ciw} on "count": the edit covers only the word, so a linked rename around it survives. */
    @Test
    void aChangedWordIsReplacedAloneNotItsWholeLine() {
        String doc = "a\n  int count = 1;\nb\n";
        Edit edit = LineRangeEdit.compute(new StringLineSource(doc), 1, 2, List.of("  int  = 1;"), "\n", true, true);
        assertEquals(new Edit(8, 5, ""), edit);
    }

    /** After Ctrl+A and Delete: what Neovim puts into the empty text ends with the final newline it had. */
    @Test
    void linesForAnEmptiedDocumentBringItsFinalNewlineBack() {
        assertEquals("a\nb\n", apply("", true, 0, 1, List.of("a", "b"), "\n"));
        assertEquals("a\r\n", apply("", true, 0, -1, List.of("a"), "\r\n"), "one line too");
        assertEquals("a\n\n", apply("", true, 0, 0, List.of("a"), "\n"), "O: the empty line stays below");
        assertEquals("\na\n", apply("", true, 1, 1, List.of("a"), "\n"), "o: it stays above");
        assertEquals("", apply("", true, 0, 1, List.of(""), "\n"), "still empty");
        assertEquals("a", apply("", false, 0, 1, List.of("a"), "\n"), "it had none");
    }

    /** Deleting a line still removes the line and its line break, and nothing else. */
    @Test
    void aDeletedLineIsStillOneEdit() {
        Edit edit = LineRangeEdit.compute(new StringLineSource("a\nb\nc\n"), 1, 2, List.of(), "\n", true, true);
        assertEquals(new Edit(2, 2, ""), edit);
    }
}
