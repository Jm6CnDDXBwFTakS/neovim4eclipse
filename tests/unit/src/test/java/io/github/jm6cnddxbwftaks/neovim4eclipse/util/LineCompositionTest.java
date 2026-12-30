// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** {@link LineComposition}: an input method's composition while it is Neovim's (its line, Normal mode), as decisions. */
class LineCompositionTest {

    /**
     * The widget's only in an insert Eclipse types; Neovim's everywhere else, Normal mode in the
     * text included: composed into the document there, each step went into Neovim's undo history.
     */
    @Test
    void aCompositionIsTheWidgetsOnlyInAnInsertEclipseTypes() {
        assertTrue(LineComposition.composesInNeovim(true, false, false, false), "a : line");
        assertTrue(LineComposition.composesInNeovim(true, false, true, true), "a : line from an insert (Ctrl-O :)");
        assertTrue(LineComposition.composesInNeovim(false, false, false, false), "Normal mode, in the text or a float");
        assertTrue(LineComposition.composesInNeovim(false, true, true, true), "r waiting for its character, reported as Replace mode");
        assertTrue(LineComposition.composesInNeovim(false, false, true, false),
                "an insert Neovim types: Replace mode, a prompt's insert, one whose text the editor waits for");
        assertFalse(LineComposition.composesInNeovim(false, false, true, true), "an insert Eclipse types");
    }

    /** A line or a float that goes takes its composition with it; one that opens takes over what was typed ahead for it. */
    @Test
    void aCompositionEndsWhenTheLineOrFloatItIsForIsGone() {
        LineComposition.Place text = LineComposition.Place.TEXT;
        LineComposition.Place line = LineComposition.Place.of(true, -1, false);
        LineComposition.Place prompt = LineComposition.Place.of(false, 1001, false);
        LineComposition.Place other = LineComposition.Place.of(false, 1002, false);
        assertEquals(text, LineComposition.Place.of(false, -1, false));
        assertEquals(line, LineComposition.Place.of(true, 1001, false), "a line opened from a float's prompt takes the keys");
        assertTrue(line.goneAt(text), "the line closed");
        assertTrue(line.goneAt(prompt), "the line closed, back to the float it was opened from");
        assertTrue(prompt.goneAt(text), "the float closed");
        assertTrue(prompt.goneAt(other), "another float");
        assertFalse(line.goneAt(line));
        assertFalse(prompt.goneAt(prompt), "the float was redrawn");
        assertFalse(text.goneAt(line), "composed before Neovim reported the line");
        assertFalse(prompt.goneAt(line), "a : typed in the float");
        assertFalse(text.goneAt(prompt), "composed before Neovim reported the float");
        LineComposition.Place insert = LineComposition.Place.of(false, -1, true);
        assertTrue(insert.goneAt(text), "a plug-in ended the insert");
        assertTrue(LineComposition.Place.of(false, 1001, true).goneAt(prompt), "in a float too");
        assertFalse(insert.goneAt(insert));
        assertFalse(text.goneAt(insert), "composed before Neovim reported the insert");
        assertFalse(insert.goneAt(line), "a plug-in's question, or the expression of Ctrl-R =");
    }

    /** Only a commit Windows makes as the focus leaves is an end; a commit with the focus here is sent everywhere. */
    @Test
    void aCommitAsTheFocusLeavesWindowsIsAnEnd() {
        assertTrue(LineComposition.commitIsAnEnd(1, true, false), "Windows, the focus gone: SWT's WM_KILLFOCUS commit");
        assertFalse(LineComposition.commitIsAnEnd(1, true, true), "Windows, a commit typed here");
        assertFalse(LineComposition.commitIsAnEnd(0, true, false), "Windows, still composing: nothing committed");
        assertFalse(LineComposition.commitIsAnEnd(1, false, false), "Linux, macOS: their input methods do not commit then");
    }

    /** One key per character, a character past U+FFFF too, and {@code <} never starts key notation. */
    @Test
    void committedTextBecomesLiteralKeys() {
        assertEquals(List.of("a", "<lt>", "E", "s", "c", ">", "\u3042", "\uD83D\uDE00"),
                LineComposition.asKeys("a<Esc>\u3042\uD83D\uDE00"));
    }

    private final LineComposition line = new LineComposition();

    /** Japanese "ka", Space for the candidate 可, Enter: nothing is sent until the commit, then 可 once. */
    @Test
    void aCompositionIsSentOnceAtItsCommit() {
        assertEquals("", line.changed("k", 0));
        assertEquals("k", line.composing());
        assertEquals("", line.changed("か", 0));
        assertEquals("", line.changed("可", 0));
        assertEquals("可", line.composing());
        assertEquals("可", line.changed("可", 1));
        assertEquals("", line.composing(), "nothing composing after the commit");
    }

    /** The committed character comes again as a key press (on macOS with Enter's key code): dropped, once. */
    @Test
    void theKeyPressThatRepeatsTheCommitIsDropped() {
        line.changed("可", 1);
        assertTrue(line.dropKey('可'));
        assertFalse(line.dropKey('可'), "a second one is a key of its own");
    }

    /** A commit of two characters: both key presses are dropped, in order. */
    @Test
    void eachCommittedCharactersKeyIsDropped() {
        assertEquals("可能", line.changed("可能", 2));
        assertTrue(line.dropKey('可'));
        assertTrue(line.dropKey('能'));
        assertFalse(line.dropKey('x'));
    }

    /** A system that sends no key press after the commit: the next key is an ordinary one, not swallowed. */
    @Test
    void anotherKeyEndsTheExpectedEcho() {
        line.changed("可", 1);
        assertFalse(line.dropKey('x'), "an ordinary key");
        assertFalse(line.dropKey('可'), "the echo is past: this one is typed");
    }

    /** Told that no key press will come, it drops none, the same character included; what is composed since goes on. */
    @Test
    void aForgottenEchoTakesNoKey() {
        line.changed("ls", 2);
        assertTrue(line.dropKey('l'));
        line.changed("か", 0);
        line.changed("ls", 2);
        line.changed("か", 0);
        line.forgetEcho();
        assertFalse(line.dropKey('l'));
        assertEquals("か", line.composing());
    }

    /** Part of the text committed, the rest still composing (a phrase converted in pieces). */
    @Test
    void aPartialCommitSendsItsPartAndKeepsTheRestComposing() {
        assertEquals("日本", line.changed("日本ご", 2));
        assertEquals("ご", line.composing());
    }

    /** No key presses and nothing composing before any composition, or after one ended. */
    @Test
    void anEndedCompositionLeavesNothing() {
        assertFalse(line.dropKey('a'));
        line.changed("か", 0);
        line.end();
        assertEquals("", line.composing());
        assertFalse(line.dropKey('か'));
        assertEquals("", line.changed(null, 0), "a missing text is none");
    }

    /** The echo of a commit outlives the composition's end: its key presses still come, and are dropped once. */
    @Test
    void theEchoOfACommitOutlivesTheEnd() {
        assertFalse(line.expectsEcho());
        assertEquals("i", line.changed("i", 1));
        assertTrue(line.expectsEcho());
        line.end(); // the insert the i began closed the filters
        assertTrue(line.expectsEcho());
        assertTrue(line.dropKey('i'), "the echo");
        assertFalse(line.expectsEcho());
        assertFalse(line.dropKey('i'), "the next i is typed");
    }

    /** An input method commits the word whose insert is over: neither it nor its key presses are sent, once. */
    @Test
    void aLateCommitOfAnAbandonedWordIsNotSent() {
        LineComposition composition = new LineComposition();
        composition.changed("dd", 0);
        composition.end();
        composition.abandon("dd");
        assertEquals("", composition.changed("", 0), "the input method cleared it");
        assertEquals("", composition.changed("dd", 2));
        assertTrue(composition.dropKey('d'));
        assertTrue(composition.dropKey('d'));
        assertEquals("dd", composition.changed("dd", 2), "once only");
    }

    /** What the user composes next is theirs, the same word too. */
    @Test
    void afterAnotherCompositionTheSameWordIsSent() {
        LineComposition composition = new LineComposition();
        composition.abandon("か");
        assertEquals("", composition.changed("k", 0));
        assertEquals("か", composition.changed("か", 1));
        composition.abandon("か");
        assertEquals("き", composition.changed("き", 1), "another commit is not the word");
        assertEquals("か", composition.changed("か", 1));
    }
}
