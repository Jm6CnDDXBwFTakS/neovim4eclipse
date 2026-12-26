// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.JFaceTextUtil;
import org.eclipse.swt.custom.StyledText;

/**
 * An editor's top line at the end of its text: scrolling to it exactly, and the last one there is. All
 * lines are the document's, 0-based; the viewer converts them to the widget's where code is folded.
 * UI thread.
 *
 * <p><b>Why the editor is asked.</b> Eclipse stops scrolling with the text's end at the bottom, where
 * Neovim goes on until the last line is at the top. Neovim cannot know where Eclipse stops: a final newline
 * is one more line here, code minings make lines taller, word wrap may break them elsewhere, and Neovim may
 * hide lines Eclipse shows ({@code 'conceallevel'}). So the wheel's lines go to Neovim with
 * {@link #last}, and Neovim's window goes no further. Example: a text area of 23 lines on a file of 100
 * and a final newline, 101 lines here, has the last top line 78, Neovim's 79.
 */
final class TopLines {

    private TopLines() {
    }

    /**
     * Scrolls so that {@code line} is the top line, or as far as the text goes. A line hidden in a fold is
     * left to the viewer, which takes a line near it.
     */
    static void show(StyledText text, ITextViewer viewer, int line) {
        viewer.setTopIndex(line);
        int widgetLine = JFaceTextUtil.modelLineToWidgetLine(viewer, line);
        if (widgetLine >= 0 && text.getTopIndex() < widgetLine) {
            // Near the end SWT's setTopIndex stops as if the widget had no bottom margin, so the last lines
            // would stay under the status line's and the command line's rows. setTopPixel counts the margin,
            // and stops at the end itself.
            text.setTopPixel(text.getTopPixel() + text.getLinePixel(widgetLine) - text.getTopMargin());
        }
    }

    /** The top line once the editor is scrolled to its end; 0 when the whole text shows. */
    static int last(StyledText text, ITextViewer viewer) {
        return Math.max(0, JFaceTextUtil.widgetLine2ModelLine(viewer, lastWidgetLine(text)));
    }

    /**
     * {@link #last} in the widget's lines. Far from the end it counts every line as one row: exact without
     * code minings and word wrap, and else a line above the real end, never one below it. The heights are
     * only added up near the end, since SWT lays out each line it is asked about: too slow for a long,
     * wrapped file at every notch.
     */
    private static int lastWidgetLine(StyledText text) {
        int lines = text.getLineCount();
        int bottom = text.getClientArea().height - text.getBottomMargin();
        int rows = Math.max(1, (bottom - text.getTopMargin()) / text.getLineHeight());
        if (lines - text.getTopIndex() > 3 * rows) {
            return lines - rows;
        }
        int toScroll = text.getLinePixel(lines) - bottom; // below the last line: how far down it can still go
        int line = lines - 1;
        while (line > 0 && text.getLinePixel(line - 1) - text.getTopMargin() >= toScroll) {
            line--;
        }
        return line;
    }
}
