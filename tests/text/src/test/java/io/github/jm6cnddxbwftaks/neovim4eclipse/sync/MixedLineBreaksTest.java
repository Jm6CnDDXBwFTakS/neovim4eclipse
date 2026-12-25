// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.BufferChange;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineRangeEdit.Edit;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineTextUtil;

/** Neovim's changes in a file with both CRLF and LF: every line keeps its own, and the document's line count stays right. */
class MixedLineBreaksTest {

    /** {@code i}, {@code Esc}: Neovim sends its whole text, which is the document's. */
    @Test
    void theSameLinesChangeNothing() {
        IDocument document = new Document("aaa\r\nbbb\nccc\r\nddd\r\n");
        assertNull(BufferSynchronizer.fullBufferEdit(document, List.of("aaa", "bbb", "ccc", "ddd"), true));
    }

    /** After {@code >>} on two CRLF lines of an LF file, the next change is on the line Neovim means. */
    @Test
    void theChangeAfterOneOfSeveralLinesHitsItsLine() throws Exception {
        IDocument document = new Document("aaa\nbbb\r\nccc\r\nddd\neee\n");
        apply(document, BufferSynchronizer.rangeEdit(document, new BufferChange(1, 3, List.of("\tbbb", "\tccc")), true));
        apply(document, BufferSynchronizer.rangeEdit(document, new BufferChange(3, 4, List.of()), true));
        assertEquals("aaa\n\tbbb\r\n\tccc\r\neee\n", document.get());
    }

    /**
     * {@code Ctrl-V Ctrl-M} at the end of a line of an LF file: the document takes the {@code \r} and the
     * {@code \n} behind it as two line breaks, Neovim splits its line. The whole text then makes them two of
     * the document's own, so that the next change is on the line Neovim means.
     */
    @Test
    void aTypedCarriageReturnBecomesALineBreakOfTheDocuments() throws Exception {
        IDocument document = new Document("alpha\nbeta\ngamma\n");
        apply(document, BufferSynchronizer.rangeEdit(document, new BufferChange(1, 2, List.of("beta\r")), true));
        apply(document, BufferSynchronizer.fullBufferEdit(document, List.of("alpha", "beta", "", "gamma"), true));
        assertEquals("alpha\nbeta\n\ngamma\n", document.get());
        assertNull(BufferSynchronizer.fullBufferEdit(document, List.of("alpha", "beta", "", "gamma"), true));
    }

    /** The same inside a line of a CRLF file: the document counts its lines right after the whole text. */
    @Test
    void aCarriageReturnInACrlfFileLeavesTheLineCountRight() throws Exception {
        IDocument document = new Document("one\r\ntwo\r\nthree\r\nfour\r\n");
        apply(document, BufferSynchronizer.fullBufferEdit(document, List.of("one", "t\rwo", "three", "four"), true));
        apply(document, BufferSynchronizer.fullBufferEdit(document, List.of("one", "t", "wo", "three", "four"), true));
        assertEquals("one\r\nt\r\nwo\r\nthree\r\nfour\r\n", document.get());
        assertEquals(6, document.getNumberOfLines());
        assertEquals("three", document.get(document.getLineOffset(3), document.getLineInformation(3).getLength()));
    }

    /** Lines that end in {@code ^M}, put from a register, then indented and cleaned: one carriage return each, then none. */
    @Test
    void carriageReturnsInNeovimsLinesAreNotDoubled() throws Exception {
        IDocument document = new Document("x\n");
        apply(document, BufferSynchronizer.rangeEdit(document, new BufferChange(1, 1, List.of("a\r", "b\r")), true));
        apply(document, BufferSynchronizer.rangeEdit(document, new BufferChange(1, 3, List.of("\ta\r", "\tb\r")), true));
        assertEquals("x\n\ta\r\n\tb\r\n", document.get());
        apply(document, BufferSynchronizer.fullBufferEdit(document, List.of("x", "\ta", "\tb"), true));
        assertEquals("x\n\ta\n\tb\n", document.get(), ":%s/\\r//");
    }

    /** Any changes, each as Neovim's lines or as its whole text: the document has Neovim's lines, and counts them so. */
    @Test
    void anyChangesLeaveNeovimsLines() throws Exception {
        Random random = new Random(3); // the same edits in every run
        for (int round = 0; round < 3000; round++) {
            boolean finalNewline = random.nextBoolean();
            StringBuilder text = new StringBuilder("a");
            for (int i = random.nextInt(7); i > 0; i--) {
                text.append(random.nextBoolean() ? "\r\n" : "\n").append(word(random));
            }
            IDocument document = new Document(text + (finalNewline ? "\n" : "z"));
            List<String> neovim = new ArrayList<>(LineTextUtil.splitDocumentLines(document.get()));
            for (int change = 0; change < 4; change++) {
                int first = random.nextInt(neovim.size() + 1);
                int last = first + random.nextInt(neovim.size() - first + 1);
                List<String> lines = new ArrayList<>();
                for (int i = random.nextInt(4); i > 0; i--) {
                    lines.add(word(random));
                }
                if (lines.isEmpty() && last - first == neovim.size()) {
                    lines.add(""); // Neovim always has a line
                }
                neovim.subList(first, last).clear();
                neovim.addAll(first, lines);
                String before = document.get();
                boolean ends = finalNewline && LineTextUtil.endsWithLineBreak(before);
                apply(document, random.nextBoolean() ? BufferSynchronizer.fullBufferEdit(document, neovim, ends)
                        : BufferSynchronizer.rangeEdit(document, new BufferChange(first, last, lines), ends));
                String what = "round " + round + ": " + before + " -> " + neovim;
                List<String> now = new ArrayList<>();
                for (int line = 0; line < document.getNumberOfLines(); line++) {
                    now.add(document.get(document.getLineOffset(line), document.getLineInformation(line).getLength()));
                }
                assertEquals(new Document(document.get()).getNumberOfLines(), now.size(), what);
                if (ends) {
                    now.remove(now.size() - 1);
                }
                assertEquals(neovim, now, what);
            }
        }
    }

    private static String word(Random random) {
        return List.of("", "a", "b", "ab", "ba").get(random.nextInt(5));
    }

    private static void apply(IDocument document, Edit edit) throws BadLocationException {
        if (edit != null) {
            document.replace(edit.offset(), edit.length(), edit.text());
        }
    }
}
