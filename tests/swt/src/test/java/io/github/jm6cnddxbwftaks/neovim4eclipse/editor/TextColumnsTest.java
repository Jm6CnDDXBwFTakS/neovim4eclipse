// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ColumnStarts;

/**
 * {@link TextColumns}: the columns it measures are the ones {@code StyledText} draws, at every
 * column of an ASCII line, scrolled sideways or not. On macOS, Menlo 12's layout is 7.2246 points a
 * column and a run's extent says 7.23; arithmetic on the extent put column 249 two points right of
 * the text, which is what this guards. On Linux and Windows at 100 % both are whole pixels.
 */
class TextColumnsTest {

    private Shell shell;
    private StyledText text;

    @BeforeEach
    void setUp() {
        shell = new Shell(Display.getDefault());
        shell.setLayout(new FillLayout());
        text = new StyledText(shell, SWT.H_SCROLL | SWT.V_SCROLL);
        text.setFont(JFaceResources.getTextFont());
        text.setLeftMargin(2);
        text.setText("0".repeat(TextColumns.RUN + 100));
        shell.setSize(600, 200);
        shell.open();
    }

    @AfterEach
    void tearDown() {
        shell.dispose();
    }

    /** Where the editor draws column {@code col}, from the line's start (scroll and margin taken out). */
    private int drawnAt(int col) {
        return text.getLocationAtOffset(col).x - text.getLeftMargin() + text.getHorizontalPixel();
    }

    @Test
    void eachColumnBeginsWhereTheEditorDrawsIt() {
        ColumnStarts columns = TextColumns.of(text.getFont());
        assertEquals(TextColumns.RUN, columns.measured());
        for (int col = 0; col <= TextColumns.RUN; col++) {
            assertEquals(drawnAt(col), columns.x(col), "column " + col + " (" + columns + ")");
        }
    }

    /** The editor scrolled to a column (the leftcol's first pixel) or inside one (the scroll bar). */
    @Test
    void scrolledTheColumnsStillLieUnderTheEditors() {
        ColumnStarts columns = TextColumns.of(text.getFont());
        for (int scroll : new int[] { columns.x(204), columns.x(204) + 2, columns.x(1000) + 1 }) {
            text.setHorizontalPixel(scroll);
            int shown = text.getHorizontalPixel(); // where the widget let itself be scrolled
            ColumnStarts view = columns.scrolledBy(shown);
            for (int col = 0; col < 80; col++) {
                int caretX = text.getLocationAtOffset(view.first() + col).x;
                assertEquals(caretX, text.getLeftMargin() + view.x(col), "scrolled to " + shown + ", column " + col);
            }
        }
    }

    /** Measured once per font: the same font, or a new one of the same face and size, is not measured again. */
    @Test
    void aFontIsMeasuredOnce() {
        Font font = text.getFont();
        assertSame(TextColumns.of(font), TextColumns.of(font));
        FontData data = font.getFontData()[0];
        Font again = new Font(font.getDevice(), data);
        try {
            assertSame(TextColumns.of(font), TextColumns.of(again));
        } finally {
            again.dispose();
        }
    }
}
