// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WaitAnswer.Answer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WaitAnswer.Front;

/** {@link WaitAnswer}: when Neovim's wait for a command ends, and whether the keys typed ahead go on. */
class WaitAnswerTest {

    @Test
    void whatIsInFront() {
        assertEquals(Front.NEOVIMS, WaitAnswer.front(true, false, false, false), "a page editor, whatever the rest");
        assertEquals(Front.ANOTHERS, WaitAnswer.front(false, false, true, false), "a form page, an editor of no text");
        assertEquals(Front.ANOTHERS, WaitAnswer.front(false, true, false, false), "Neovim mode off");
        assertEquals(Front.NOT_YET, WaitAnswer.front(false, true, true, false), "a text editor not attached yet");
        assertEquals(Front.NEOVIMS, WaitAnswer.front(false, true, true, true));
    }

    @Test
    void noAnswerWhileTheCommandRunsOrTheEditorIsOnItsWay() {
        assertNull(WaitAnswer.answer(true, Front.NEOVIMS, ""), "a dialog of the command is open");
        assertNull(WaitAnswer.answer(false, Front.NOT_YET, ""));
    }

    @Test
    void theKeysGoOnOnlyAfterACommandCarriedOutWithNeovimInFront() {
        assertEquals(new Answer("", true), WaitAnswer.answer(false, Front.NEOVIMS, ""), ":e b.txt, b.txt attached");
        assertEquals(new Answer("E37: No write since last change", true),
                WaitAnswer.answer(false, Front.NEOVIMS, "E37: No write since last change"), "refused: Neovim stays, the keys are its");
        assertEquals(new Answer(WaitAnswer.NOT_CARRIED_OUT, false), WaitAnswer.answer(false, Front.NEOVIMS, null),
                "never carried out: the keys are dropped, and the error says why");
        assertEquals(new Answer(WaitAnswer.NOT_CARRIED_OUT, false), WaitAnswer.answer(false, Front.ANOTHERS, null),
                "never carried out, Neovim mode off");
        assertEquals(new Answer("", false), WaitAnswer.answer(false, Front.ANOTHERS, ""), "a form page in front: for neither");
    }
}
