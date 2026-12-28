// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.custom.StyledTextContent;
import org.eclipse.swt.custom.TextChangeListener;
import org.eclipse.swt.custom.TextChangedEvent;
import org.eclipse.swt.custom.TextChangingEvent;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.IME;

/**
 * The text an input method is composing in the text widget itself (an insert Eclipse types, Eclipse
 * mode), and where in the document it really stands.
 *
 * <h2>Why not ask SWT</h2>
 * While something is composed, its text is in the document, and each event of the input method
 * replaces it: か, then かき. SWT remembers the place, and moves it when the text before it changes,
 * but counts wrong: {@code StyledText.handleTextChanged} adds the caret's distance inside the composition
 * to it each time ({@code IME.getCaretOffset()} where {@code getCompositionOffset()} is meant). Example:
 * か composed in "be|ta", a plug-in of Neovim's stamps line 1, and SWT looks for か one character too
 * far right: the next event replaces the user's "t", and か stays. In plain Eclipse text rarely changes
 * above while someone composes; Neovim's plug-ins do it from timers.
 *
 * <p>So the place is taken from the composition's first event, which SWT has right, moved with every
 * change of the text, and put right in SWT before each later event ({@link #before}).
 *
 * <pre>
 *   first event: か at 8           text at 8, length 1
 *   a change at 0, 3 more chars    text at 11     (SWT: 12)
 *   next event: かき               replaces 11..12, not 12..13
 * </pre>
 *
 * <p>A change of the composing text itself by someone else, or a new document, and the place is not
 * known any more: {@link #takeOut} then removes nothing, and the next event replaces nothing, but puts
 * its text at the caret. Example: か composed after "xy", and {@code Ctrl+Backspace}, which the input
 * method lets through, deletes it; with the next key SWT would put かき in place of the user's letter
 * that stands there now. The cost: a か that was changed but not deleted stays beside the new text.
 *
 * <p>UI thread only.
 */
final class ComposingText {

    private final StyledText widget;
    /** The text {@link #listener} is on; the widget gets another with another document. */
    private StyledTextContent content;
    /** Where the composing text stands, in the widget's characters; -1: not known. */
    private int start = -1;
    /** How many characters of it are in the document; 0: nothing is composed. */
    private int length;
    /** The change the event now on its way to the widget makes: not one to move {@link #start} for. */
    private int ownReplaced = -1;
    private int ownInserted = -1;

    private final TextChangeListener listener = new TextChangeListener() {
        @Override
        public void textChanging(TextChangingEvent change) {
            changing(change);
        }

        @Override
        public void textChanged(TextChangedEvent event) {
            // counted in textChanging
        }

        @Override
        public void textSet(TextChangedEvent event) {
            start = -1;
        }
    };

    ComposingText(StyledText widget) {
        this.widget = widget;
    }

    /**
     * The widget was composing before this object was made (Neovim is attached in the middle of a word):
     * its text and place are taken from SWT, which has them right while no text before them changed.
     * {@link #takeOut} looks again, and removes only that very text.
     */
    void adopt() {
        IME ime = widget.getIME();
        if (CompositionLeftover.of(widget) == null && CompositionLeftover.placeHeld(widget)) {
            start = ime.getCompositionOffset();
            length = ime.getText().length();
            listen();
        }
    }

    /** Whether text the widget composes is in the document now. */
    boolean present() {
        return length > 0;
    }

    /**
     * The input method changed the composition ({@code COMPOSITION_CHANGED}), and the widget is about to
     * put that into the document: with the place corrected, if the text before it changed since the
     * last event. {@code committed}: the composition ends; the widget takes its text out, and the key
     * presses that follow type it.
     */
    void before(Event change, boolean committed) {
        if (!present()) {
            start = change.start; // a first event: what it replaces is the selection
            listen();
        } else if (start == -1 || widget.getContent() != content) {
            start = widget.getCaretOffset(); // the text it would replace is not there any more
            change.start = start;
            change.end = start;
            widget.getIME().setCompositionOffset(start);
            listen();
        } else if (start != change.start) {
            change.start = start;
            change.end = start + length;
            widget.getIME().setCompositionOffset(start); // the caret's, too
        }
        length = committed ? 0 : change.text.length();
        ownReplaced = change.end - change.start;
        ownInserted = length;
    }

    /**
     * Takes the composing text out of the document. The widget is told what the input method says when
     * the user empties a composition, so it removes the text and puts its caret there as it always does.
     * Only that very text, where it is known to stand: nothing else is ever removed.
     */
    void takeOut() {
        IME ime = widget.getIME();
        if (present() && start != -1 && widget.getContent() == content && start + length <= widget.getCharCount()
                && ime.getText().equals(widget.getTextRange(start, length))) {
            Event emptied = new Event();
            emptied.detail = SWT.COMPOSITION_CHANGED;
            emptied.start = start;
            emptied.end = start + length;
            emptied.text = "";
            ime.setCompositionOffset(start); // StyledText puts its caret by this one
            ime.notifyListeners(SWT.ImeComposition, emptied);
        }
        forget();
    }

    /** Nothing is composed in the widget any more, or it is no concern of this object's. */
    void forget() {
        length = 0;
        start = -1;
        if (content != null) {
            content.removeTextChangeListener(listener);
            content = null;
        }
    }

    private void listen() {
        if (content != widget.getContent()) {
            if (content != null) {
                content.removeTextChangeListener(listener);
            }
            content = widget.getContent();
            content.addTextChangeListener(listener);
        }
    }

    private void changing(TextChangingEvent change) {
        if (start == -1) {
            return;
        }
        if (change.start == start && change.replaceCharCount == ownReplaced && change.newCharCount == ownInserted) {
            ownReplaced = -1; // once: the same change again is someone else's
        } else if (change.start + change.replaceCharCount <= start) {
            start += change.newCharCount - change.replaceCharCount;
        } else if (change.start < start + length) {
            start = -1; // the composing text itself was changed
        }
    }
}
