// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.junit.jupiter.api.Test;

/** Which lines an edit touches ({@link EditedLines}). */
class EditedLinesTest {

    private final IDocument document = new Document("alpha\nbeta\ngamma\n"); // 4 lines: the last one empty

    @Test
    void aLetterTouchesItsLineAndWholeLinesOnlyThemselves() {
        assertEquals(new EditedLines(1, 2, 4), EditedLines.of(document, 7, 0, "x"));
        assertEquals(new EditedLines(1, 1, 4), EditedLines.of(document, 6, 0, "top\n"), "a line put above beta");
        assertEquals(new EditedLines(1, 2, 4), EditedLines.of(document, 6, 5, ""), "beta deleted");
        assertEquals(new EditedLines(1, 3, 4), EditedLines.of(document, 10, 1, null), "joined with the line below");
    }

    @Test
    void outsideTheDocumentItIsEveryLine() {
        assertEquals(new EditedLines(0, 4, 4), EditedLines.of(document, 90, 0, "x"));
        assertEquals(new EditedLines(0, 4, 4), EditedLines.ofDifference(document, 90, 1, "x"));
    }

    /** A whole text set again: only the lines that differ. */
    @Test
    void ofAWholeTextOnlyWhatDiffersIsTouched() {
        int length = document.getLength();
        assertEquals(new EditedLines(1, 2, 4), EditedLines.ofDifference(document, 0, length, "alpha\nBETA\ngamma\n"));
        assertEquals(new EditedLines(1, 1, 4), EditedLines.ofDifference(document, 0, length, "alpha\nnew\nbeta\ngamma\n"));
        assertEquals(new EditedLines(1, 2, 4), EditedLines.ofDifference(document, 0, length, "alpha\ngamma\n"));
        assertEquals(new EditedLines(0, 3, 4), EditedLines.ofDifference(document, 0, length, null));
        assertNull(EditedLines.ofDifference(document, 0, length, document.get()));
        assertNull(EditedLines.ofDifference(document, 3, 0, ""));
    }
}
