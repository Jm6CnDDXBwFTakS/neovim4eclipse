// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/** What the user is told of the changed files only Neovim holds: {@link ChangedWithoutEditor}. */
class ChangedWithoutEditorTest {

    private static final HeadedMessage QUESTION = new HeadedMessage("Stop Neovim?",
            List.of(new HeadedMessage.Point("Lost", "The undo history.")), "The end.");

    private static String textOf(ChangedWithoutEditor changed) {
        return changed.in(QUESTION).points().get(0).text();
    }

    @Test
    void withNoneTheQuestionStaysAsItIs() {
        assertTrue(ChangedWithoutEditor.NONE.isNone());
        assertSame(QUESTION, ChangedWithoutEditor.NONE.in(QUESTION));
    }

    @Test
    void theFilesAreNamedInFrontOfTheOtherPoints() {
        ChangedWithoutEditor changed = new ChangedWithoutEditor(List.of("/ws/a.txt", "/ws/b & c.txt"), true);
        assertFalse(changed.isNone());
        HeadedMessage message = changed.in(QUESTION);
        assertEquals(List.of("Not saved", "Lost"), message.points().stream().map(HeadedMessage.Point::heading).toList());
        assertTrue(textOf(changed).endsWith(":wa in an editor.\n/ws/a.txt\n/ws/b & c.txt"), textOf(changed));
        assertEquals("Stop Neovim?", message.intro());
        assertEquals("The end.", message.footer());
    }

    /** A {@code :cfdo} over hundreds of files must not make a dialog taller than the screen. */
    @Test
    void ofManyFilesTheFirstAreNamedAndTheOthersCounted() {
        List<String> files = IntStream.rangeClosed(1, ChangedWithoutEditor.NAMED + 3).mapToObj(i -> "/ws/" + i).toList();
        String text = textOf(new ChangedWithoutEditor(files, true));
        assertTrue(text.endsWith("/ws/" + ChangedWithoutEditor.NAMED + "\nand 3 more"), text);
        assertFalse(textOf(new ChangedWithoutEditor(files.subList(0, ChangedWithoutEditor.NAMED), true)).contains("more"));
    }

    @Test
    void noAnswerIsNotTheAnswerNone() {
        assertFalse(ChangedWithoutEditor.NOT_KNOWN.isNone());
        assertTrue(textOf(ChangedWithoutEditor.NOT_KNOWN).startsWith("Neovim does not answer."));
    }

    /** A cloned repository can hold such names. */
    @Test
    void aNameStaysOnItsLineAndReadsAsItIs() {
        String text = textOf(new ChangedWithoutEditor(List.of("/ws/a\nNothing is lost.txt", "/ws/\u202Etxt.exe"), true));
        assertTrue(text.endsWith("\n/ws/a?Nothing is lost.txt\n/ws/?txt.exe"), text);
    }
}
