// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.IME;
import org.eclipse.swt.widgets.Listener;

/**
 * What SWT still holds of an input method's composition that was Neovim's, after the keys went back
 * to Eclipse: kept from the text widget until SWT has let go of it.
 *
 * <h2>The concept</h2>
 * SWT's {@link IME} asks where a new composition stands in the text, remembers that place, and says
 * with each event "replace the part from there". While the keys are Neovim's, {@link LineInputMethod}
 * answers with the document's start (on macOS in Visual mode the selection is the answer) and keeps the
 * events from the widget, so nothing of them is in the document. One such event let through later
 * therefore replaces the user's own characters there: か
 * composed in Normal mode, Eclipse mode, one more key, and "alpha" was "かlpha". And later events do
 * come. The input method runs in a process of its own and answers a reset when it gets to it; and GTK's
 * SWT keeps the place of an emptied composition, and hands the next plain key over as a commit there.
 *
 * <h2>When it ends</h2>
 * Read from SWT itself: {@link IME#getCompositionOffset()} is -1 once the place is gone. That is so
 * after a commit, and when SWT asks where the next composition stands, which is then the widget's to
 * answer. A commit kept away is not lost: every system repeats it as key presses, which type it at
 * the caret. Example, on GTK: か composed in Normal mode, Eclipse mode, {@code x}. SWT says "x replaces
 * the document's start" (kept away, the last one), then presses {@code x}.
 *
 * <p>One per widget, remembered in the widget and not in the controller: SWT's place is the
 * widget's, and an editor's controller goes each time another editor is activated, or Neovim is
 * detached. It costs one display filter until the next key in that widget, or until the widget goes.
 *
 * <p>UI thread only.
 */
final class CompositionLeftover {

    private static final String KEY = CompositionLeftover.class.getName();

    private final StyledText widget;
    private final Display display;
    private final Listener filter = this::onIme;
    private final Listener disposeListener = e -> release();

    private CompositionLeftover(StyledText widget) {
        this.widget = widget;
        this.display = widget.getDisplay();
        display.addFilter(SWT.ImeComposition, filter);
        widget.addListener(SWT.Dispose, disposeListener);
        widget.setData(KEY, this);
    }

    /** Whether SWT holds a place in {@code widget} (in an editor, in its text) for a composition, whoever composes it. */
    static boolean placeHeld(Canvas widget) {
        IME ime = widget.getIME();
        return ime != null && ime.getCompositionOffset() != -1;
    }

    /** From now on SWT's events for the place it holds, if it holds one, do not reach {@code widget}. */
    static void keepFrom(StyledText widget) {
        if (placeHeld(widget) && of(widget) == null) {
            new CompositionLeftover(widget);
        }
    }

    /** What is kept from {@code widget} now, or {@code null}: then a place SWT holds is the widget's own. */
    static CompositionLeftover of(StyledText widget) {
        return (CompositionLeftover) widget.getData(KEY);
    }

    /** Lets the widget's events through again. */
    void release() {
        if (!display.isDisposed()) {
            display.removeFilter(SWT.ImeComposition, filter);
        }
        if (!widget.isDisposed()) {
            widget.removeListener(SWT.Dispose, disposeListener);
            widget.setData(KEY, null);
        }
    }

    /** An event of the widget's, before the widget: see the class comment. */
    void onIme(Event e) {
        if (widget.isDisposed() || e.widget != widget && e.widget != widget.getIME()) {
            return;
        }
        if (e.detail == SWT.COMPOSITION_CHANGED) {
            CompositionUnderline.changed(widget); // here too: the controller may be gone
        }
        if (!placeHeld(widget)) {
            release(); // SWT asks for a new composition's place: the widget's
        } else if (e.detail == SWT.COMPOSITION_CHANGED) {
            if (widget.getIME().getCommitCount() > 0) {
                release(); // the last one of this place
            }
            e.type = SWT.None;
        } // else a question during a composition (Cocoa asks for the selection at any time): it changes nothing
    }
}
