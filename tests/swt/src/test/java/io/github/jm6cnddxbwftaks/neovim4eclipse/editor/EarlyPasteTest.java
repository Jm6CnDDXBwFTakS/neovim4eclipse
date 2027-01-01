// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Which of a text widget's insertions go to Neovim. {@code StyledText.insert} asks with the same {@code SWT.Verify}
 * event as its {@code paste()}, and needs no clipboard.
 */
class EarlyPasteTest {

    private Shell shell;
    private StyledText widget;
    private EarlyPaste paste;
    private boolean takes = true;
    private final List<String> sent = new ArrayList<>();
    private Consumer<String> giveBack;

    @BeforeEach
    void open() {
        shell = new Shell(Display.getDefault());
        widget = new StyledText(shell, SWT.MULTI);
        widget.setText("ab");
        widget.setCaretOffset(1);
        // As JFace's text viewer: the first listener on the widget, which puts the text into the document itself.
        widget.addVerifyListener(e -> sent.add("Eclipse " + e.text));
        paste = new EarlyPaste(widget, new EarlyPaste.Neovim() {
            @Override
            public boolean takesPaste() {
                return takes;
            }

            @Override
            public void paste(String text, Consumer<String> notTaken) {
                sent.add("Neovim " + text);
                giveBack = notTaken;
            }
        });
    }

    @AfterEach
    void close() {
        paste.dispose();
        shell.dispose();
    }

    @Test
    void neovimGetsThePasteAndTheWidgetNothing() {
        widget.insert("PQ");
        assertEquals(List.of("Neovim PQ"), sent);
        assertEquals("ab", widget.getText());
    }

    @Test
    void eclipsePastesWhenItTypes() {
        takes = false;
        widget.insert("PQ");
        assertEquals(List.of("Eclipse PQ"), sent);
        assertEquals("aPQb", widget.getText());
    }

    /** Neovim was in no insert: the text goes in at the caret, which ends up behind it. */
    @Test
    void aPasteNeovimDidNotTakeIsEclipses() {
        widget.insert("PQ");
        takes = false;
        giveBack.accept("PQ");
        assertEquals("aPQb", widget.getText());
        assertEquals(3, widget.getCaretOffset());
    }

    /** Neovim refused it and is still in the insert: not asked again, or the text goes back and forth. The next is asked. */
    @Test
    void aPasteGivenBackIsNotOfferedAgain() {
        widget.insert("PQ");
        giveBack.accept("PQ");
        assertEquals(List.of("Neovim PQ", "Eclipse PQ"), sent);
        assertEquals("aPQb", widget.getText());
        assertEquals(3, widget.getCaretOffset());
        widget.insert("R");
        assertEquals("Neovim R", sent.get(2));
    }

    @Test
    void aSelectionADeletionAndAnotherWidgetAreNotNeovims() {
        widget.setSelection(0, 1);
        widget.insert("X");
        assertEquals("Xb", widget.getText());
        widget.replaceTextRange(0, 1, "");
        assertEquals("b", widget.getText());
        StyledText other = new StyledText(shell, SWT.MULTI);
        other.insert("Y");
        assertEquals("Y", other.getText());
        assertEquals(List.of("Eclipse X", "Eclipse "), sent);
    }

    @Test
    void nothingIsTakenOnceDisposed() {
        paste.dispose();
        widget.insert("PQ");
        assertEquals("aPQb", widget.getText());
    }

    /**
     * The editor's widget lives on when the user switches to another editor, and each switch back makes a new
     * {@code EarlyPaste}: one listener left behind by each kept every old controller in memory.
     */
    @Test
    void disposedItLeavesNoListenerOnTheWidget() {
        int before = widget.getListeners(SWT.Dispose).length;
        paste.dispose();
        assertEquals(before - 1, widget.getListeners(SWT.Dispose).length);
    }
}
