// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.IME;

/**
 * The underline {@code StyledText} draws under what an input method composes: once the composition is over,
 * no line keeps it.
 *
 * <h2>The concept</h2>
 * {@code StyledText} does not take the underline from the input method's events, but from SWT's {@link IME}
 * object, each time it lays out a line: so many characters from the place SWT holds. It then keeps the line as
 * laid out until something changes it. That goes wrong for the user's own characters in three ways:
 * <ul>
 *   <li>The composition is Neovim's, so its events are kept from the widget ({@link LineInputMethod}). SWT
 *       holds it at the document's start, say; new highlights on line 1 meanwhile, and its first letters are
 *       underlined.</li>
 *   <li>The plug-in takes composing text out of the document while SWT still holds it. Example: 今日 composed in
 *       the middle of "beta" in an insert, which a plug-in ends: "ta" was underlined until the cursor went to
 *       another line.</li>
 *   <li>Text above changes while the widget composes, and SWT's place is a few characters too far
 *       ({@link ComposingText}), on the next line perhaps.</li>
 * </ul>
 * While something is composed it is left so. When it is over the lines are laid out again, once.
 *
 * <p>Whether there may be an underline is remembered in the widget: a composition can outlive the editor's
 * controller ({@link CompositionLeftover}).
 *
 * <p>UI thread only.
 */
final class CompositionUnderline {

    private static final String KEY = CompositionUnderline.class.getName();

    /** How many lines {@code StyledText} keeps as laid out (its renderer's {@code CACHE_SIZE}). */
    private static final int LINES_KEPT = 300;

    private CompositionUnderline() {
    }

    /**
     * At each {@code COMPOSITION_CHANGED} of {@code widget}'s, whoever gets it, before anyone does: SWT has
     * the event's text and what is committed of it already. A second call for the same event does nothing.
     */
    static void changed(StyledText widget) {
        if (drawnNow(widget)) {
            widget.setData(KEY, Boolean.TRUE);
        } else if (widget.getData(KEY) != null) {
            widget.setData(KEY, null);
            layOutAgain(widget);
        }
    }

    /** Whether a line laid out now gets the underline: something is composed and not committed, as StyledText asks. */
    private static boolean drawnNow(StyledText widget) {
        IME ime = widget.getIME();
        return CompositionLeftover.placeHeld(widget) && ime.getText().length() != ime.getCommitCount();
    }

    /**
     * Every line StyledText keeps, from the one above the first fully visible one: {@link StyledText#redraw()}
     * leaves that one out, though half of it may show, and a line scrolled away would come back underlined.
     */
    private static void layOutAgain(StyledText widget) {
        int first = Math.max(0, widget.getTopIndex() - 1);
        int last = Math.min(widget.getLineCount(), first + LINES_KEPT) - 1;
        int start = widget.getOffsetAtLine(first);
        int end = last + 1 < widget.getLineCount() ? widget.getOffsetAtLine(last + 1) - 1 : widget.getCharCount();
        widget.redrawRange(start, end - start, false);
    }
}
