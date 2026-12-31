// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;

/**
 * Gives Neovim what Eclipse's Paste would insert while Neovim, not Eclipse, types: a paste is typing, and goes
 * where the keys before and after it go.
 *
 * <h2>Why</h2>
 * Eclipse types in an insert only once the editor has Neovim's text for it; the keys before that are Neovim's
 * (docs/ARCHITECTURE.md, "Handing typing over to Eclipse"). Paste is a command of Eclipse's and no key, so it went
 * into the document at once, and nobody told Neovim. Example: {@code i}, {@code Ctrl+V} and {@code z} typed fast.
 * Neovim typed the {@code z} into a line without the pasted text, and at Esc Eclipse's line, which had no {@code z},
 * was written over it: the letter was lost.
 *
 * <h2>How</h2>
 * Every paste (the key, the menus) ends in {@code StyledText.paste()}, and that asks with an {@code SWT.Verify} event
 * before it changes the text. A display filter hears the event before the editor's own listeners, which would put
 * the text into the document themselves. {@link Neovim#takesPaste} decides; a selection is Eclipse's to replace.
 * What Neovim changes in the document arrives through the document and asks nothing.
 *
 * <p>If the insert, or Neovim, has ended by the time it is the paste's turn, the text comes back and is inserted at the
 * caret, as Eclipse does outside an insert. Keys typed meanwhile are ahead of it then. The same if Neovim refuses the text
 * (a plug-in's {@code vim.paste} that fails); a letter typed right behind it on that line is lost then, as in the example.
 *
 * <p><b>The cost.</b> Until Neovim has inserted the text, the document lacks it, as it lacks a letter typed then: a save
 * in that moment (a plug-in keeps Neovim busy as the insert begins) writes the file without it, and the editor is
 * marked changed only afterwards.
 *
 * <p>UI thread only.
 */
final class EarlyPaste {

    /** What this class asks of the session ({@code core/NeovimSession}). */
    interface Neovim {
        /** Whether a paste now is Neovim's. */
        boolean takesPaste();

        /** Queues the paste behind the keys; {@code notTaken} gets the text back, on the UI thread, if it is Eclipse's. */
        void paste(String text, Consumer<String> notTaken);
    }

    private final StyledText widget;
    private final Display display;
    private final Neovim neovim;
    private final Listener filter = this::onVerify;
    /** Text Neovim did not take is going in: Eclipse's, whatever Neovim does now. */
    private boolean insertingGivenBack;

    EarlyPaste(StyledText widget, Neovim neovim) {
        this.widget = widget;
        this.display = widget.getDisplay();
        this.neovim = neovim;
        display.addFilter(SWT.Verify, filter);
        widget.addListener(SWT.Dispose, e -> dispose()); // the display outlives an editor that failed to open
    }

    void dispose() {
        if (!display.isDisposed()) {
            display.removeFilter(SWT.Verify, filter);
        }
    }

    private void onVerify(Event event) {
        if (event.widget != widget || insertingGivenBack || !event.doit || event.text == null || event.text.isEmpty()
                || event.start != event.end || widget.getBlockSelection() || !neovim.takesPaste()) {
            return;
        }
        event.doit = false; // the widget inserts nothing
        neovim.paste(event.text, this::insert);
        event.type = SWT.None; // and no other listener hears of it
    }

    /**
     * Inserts text Neovim did not take, over the selection or at the caret, and puts the caret behind it. The end is
     * counted from the text's end: the editor may change what is inserted (tabs to spaces). Neovim is not asked again,
     * also if it is in an insert: a buffer it may not change ({@code 'nomodifiable'}), or a plug-in's {@code vim.paste}
     * that fails, refused the text each time, and it went back and forth without end.
     */
    private void insert(String text) {
        if (widget.isDisposed()) {
            return;
        }
        Point selection = widget.getSelection();
        int before = widget.getCharCount();
        int behind = before - selection.y;
        insertingGivenBack = true;
        try {
            widget.insert(text);
        } finally {
            insertingGivenBack = false;
        }
        if (widget.getCharCount() != before || selection.x != selection.y) {
            widget.setSelection(widget.getCharCount() - behind);
        }
    }
}
