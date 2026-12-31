// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.eclipse.jface.text.Document;
import org.junit.jupiter.api.Test;

/** {@link CaretPlace}: carets keep their line and column while a document's line endings are converted. */
class CaretPlaceTest {

    private final Document document = new Document("alpha\n\nbeta");

    private void convert(List<EditorCaret> carets) {
        CaretPlace.keep(carets, document, () -> document.set("alpha\r\n\r\nbeta"));
    }

    /** At a line's end, on an empty line, at a line's start, and at the text's end: the places next to a line end. */
    @Test
    void aCaretKeepsItsLineAndColumn() {
        int[][] places = { { 1, 0 }, { 1, 5 }, { 2, 0 }, { 3, 0 }, { 3, 4 } };
        for (int[] place : places) {
            document.set("alpha\n\nbeta");
            FakeCaret caret = new FakeCaret(document);
            caret.userMovesTo(place[0], place[1]);
            convert(List.of(caret));
            caret.assertCaretPosition(place[0], place[1]);
        }
    }

    @Test
    void aSelectionKeepsItsEndsAndTheSideOfItsCaret() {
        FakeCaret forward = new FakeCaret(document);
        forward.place(8, 2, 6); // "pha\n\nb", the caret after it
        FakeCaret backward = new FakeCaret(document);
        backward.place(2, 2, 6);
        convert(List.of(forward, backward));
        for (FakeCaret caret : List.of(forward, backward)) {
            assertEquals(2, caret.selectionStart());
            assertEquals(8, caret.selectionLength(), "two more, one for each line end");
        }
        assertEquals(10, forward.caretOffset());
        assertEquals(2, backward.caretOffset());
    }
}
