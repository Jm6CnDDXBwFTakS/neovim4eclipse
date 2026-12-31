// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** {@link PendingPastes}: each paste's text comes, or goes back to Eclipse, and never both. */
class PendingPastesTest {

    private final PendingPastes pastes = new PendingPastes();
    private final List<String> back = new ArrayList<>();

    private void add(String text) {
        pastes.add(text, () -> back.add(text));
    }

    private PendingPastes.Paste send() {
        PendingPastes.Paste next = pastes.next();
        pastes.sent(next);
        return next;
    }

    @Test
    void theyAreSentInOrderAndOnce() {
        add("one");
        add("two");
        assertEquals("one", pastes.next().text(), "until it is sent");
        assertEquals("one", send().text());
        assertEquals("two", send().text());
        assertNull(pastes.next());
    }

    @Test
    void oneGivenBackIsGivenBackOnce() {
        add("one");
        PendingPastes.Paste one = send();
        pastes.giveBack(one);
        pastes.giveBack(one);
        pastes.giveAllBack();
        assertEquals(List.of("one"), back);
    }

    @Test
    void oneThatIsInIsNotGivenBack() {
        add("one");
        PendingPastes.Paste one = send();
        pastes.isIn(one);
        pastes.giveBack(one);
        assertEquals(List.of(), back);
    }

    @Test
    void whatIsLeftGoesBackInOrder() {
        add("sent");
        add("queued");
        send();
        pastes.giveAllBack();
        assertNull(pastes.next(), "Eclipse has it");
        assertEquals(List.of("sent", "queued"), back);
    }

    /** Recognized by its longest line, whatever stands around it and whichever line ends it was pasted with. */
    @Test
    void itsTextInNeovimsLinesMeansItIsIn() {
        add("a\r\nlonger\r\n");
        pastes.next();
        pastes.shown(List.of("xa", "longer", "y"));
        send();
        pastes.shown(List.of("xa", "long", "er"));
        pastes.giveAllBack();
        assertEquals(List.of("a\r\nlonger\r\n"), back, "not sent at the first change, not in the second");

        add("a\r\nlonger\r\n");
        send();
        pastes.shown(List.of("xa", "longer", "y"));
        pastes.giveAllBack();
        assertEquals(1, back.size());
    }

    /** The same text pasted twice: each change of Neovim's stands for one. */
    @Test
    void theSameTextTwiceIsTwoPastes() {
        add("one");
        add("one");
        send();
        send();
        pastes.shown(List.of("one"));
        pastes.giveAllBack();
        assertEquals(List.of("one"), back);
    }

    /** Line breaks alone stand in any change; only Neovim's answer tells. */
    @Test
    void lineBreaksAloneAreNotRecognized() {
        add("\n\n");
        send();
        pastes.shown(List.of("", "x"));
        pastes.giveAllBack();
        assertEquals(List.of("\n\n"), back);
    }
}
