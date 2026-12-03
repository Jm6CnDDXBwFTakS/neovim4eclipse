// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.eclipse.swt.SWTException;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.TextLayout;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CellMetrics;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ColumnStarts;

/**
 * Where a font's columns begin in a line of text, as the editor's own text layout puts them
 * ({@link ColumnStarts}): measured once per font and kept, for every part that places or counts
 * Neovim's cells ({@link CellMetrics}: the grid canvases, the editor's sideways scroll and size, the
 * floats' places).
 *
 * <p>The measure is an SWT {@link TextLayout} of {@link #RUN} ASCII characters in the font: its
 * {@code getLocation} of each character's start is the x {@code StyledText} gives that column (it
 * draws each line with such a layout), so a column measured here and the editor's character in it
 * begin on the same pixel. On macOS, Menlo 12's 4097 positions take a few milliseconds (other
 * platforms may take longer, once per font). Where the
 * layout gives no increasing positions, the run's extent over its length stands in
 * ({@link GridCanvas#advanceOf}), at {@code round(c × advance)} as before.
 *
 * <p>Fonts are kept by their device and {@code FontData}, not by the {@link Font} object: Eclipse
 * makes a new {@code Font} for the same text font now and then (a theme, a zoom back), and a
 * disposed font's handle can come back for another font. UI thread only.
 */
final class TextColumns {

    private static final Logger LOG = Logger.getLogger(TextColumns.class.getName());

    /** Characters measured: one pixel of drift past them takes as many columns again (ColumnStarts). */
    static final int RUN = 4096;

    /** The fonts measured last, by device and font data; a few, since an editor seldom has more. */
    private static final int KEPT = 16;

    private static final Map<List<Object>, ColumnStarts> MEASURED = new LinkedHashMap<>(KEPT, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<List<Object>, ColumnStarts> eldest) {
            return size() > KEPT;
        }
    };

    private TextColumns() {
    }

    /** The cells of {@code font} with lines {@code lineHeight} high. UI thread. */
    static CellMetrics cells(Font font, int lineHeight) {
        return new CellMetrics(of(font), Math.max(1, lineHeight));
    }

    /** Where {@code font}'s columns begin, measured the first time this font is asked for. UI thread. */
    static ColumnStarts of(Font font) {
        List<Object> key = List.of(font.getDevice(), Arrays.asList(font.getFontData()));
        return MEASURED.computeIfAbsent(key, k -> measure(font));
    }

    private static ColumnStarts measure(Font font) {
        TextLayout layout = new TextLayout(font.getDevice());
        try {
            layout.setFont(font);
            layout.setText("0".repeat(RUN));
            int[] starts = new int[RUN + 1];
            for (int i = 0; i < RUN; i++) {
                starts[i] = layout.getLocation(i, false).x;
            }
            starts[RUN] = layout.getLocation(RUN - 1, true).x; // where the run ends
            int origin = starts[0];
            for (int i = 0; i <= RUN; i++) {
                starts[i] -= origin;
            }
            return ColumnStarts.measured(starts);
        } catch (IllegalArgumentException | SWTException e) {
            // A layout that gives no increasing positions (a font without the character): the run's
            // extent, as the cells were measured before.
            LOG.fine(() -> "no column positions for " + Arrays.toString(font.getFontData()) + ": " + e.getMessage());
            return ColumnStarts.uniform(extentAdvance(font));
        } finally {
            layout.dispose();
        }
    }

    private static double extentAdvance(Font font) {
        GC gc = new GC(font.getDevice());
        try {
            return GridCanvas.advanceOf(gc, font);
        } finally {
            gc.dispose();
        }
    }
}
