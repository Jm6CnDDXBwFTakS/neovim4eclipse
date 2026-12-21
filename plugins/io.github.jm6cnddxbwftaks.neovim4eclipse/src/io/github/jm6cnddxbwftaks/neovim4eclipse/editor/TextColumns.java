// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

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

    private static final Map<List<Object>, ColumnStarts> MEASURED = lastUsed();

    /**
     * What {@link #even} lays out: each printable ASCII character with an {@code n} after it, so that
     * no two symbols stand together and become one sign ({@code <=}, in a font with ligatures).
     */
    private static final String PRINTABLE = IntStream.rangeClosed('!', '~')
            .mapToObj(c -> (char) c + "n").collect(Collectors.joining());

    /** The longest string {@link #even} answers for: the length it measured. */
    static final int EVEN_RUN = PRINTABLE.length();

    private static final Map<List<Object>, Boolean> EVEN = lastUsed();

    /** A map that keeps the {@link #KEPT} entries used last. */
    private static <V> Map<List<Object>, V> lastUsed() {
        return new LinkedHashMap<>(KEPT, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<List<Object>, V> eldest) {
                return size() > KEPT;
            }
        };
    }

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

    /**
     * Whether a string of up to {@link #EVEN_RUN} plain characters drawn at once in {@code font} puts
     * each of them in its column of {@code base}, within a pixel: whether each printable ASCII
     * character is as wide as {@code base}'s columns. True for a monospaced text font and its bold
     * and italic. False for a proportional font, where {@code "iii"} drawn at once is far narrower
     * than three columns, and for a bold wider than its plain font: their characters must be drawn
     * one by one, each at its column. Measured once per pair of fonts. It does not see characters
     * that join into a narrower sign ({@code fi} in some fonts): {@link GridCanvas} measures each word
     * for that. UI thread.
     */
    static boolean even(Font font, Font base) {
        List<Object> key = List.of(font.getDevice(), Arrays.asList(font.getFontData()), Arrays.asList(base.getFontData()));
        return EVEN.computeIfAbsent(key, k -> measureEven(font, of(base)));
    }

    private static boolean measureEven(Font font, ColumnStarts columns) {
        TextLayout layout = new TextLayout(font.getDevice());
        try {
            layout.setFont(font);
            layout.setText(PRINTABLE);
            int origin = layout.getLocation(0, false).x;
            for (int i = 1; i <= EVEN_RUN; i++) {
                int start = (i < EVEN_RUN ? layout.getLocation(i, false) : layout.getLocation(i - 1, true)).x - origin;
                if (Math.abs(start - columns.x(i)) > 1) {
                    return false;
                }
            }
            return true;
        } catch (IllegalArgumentException | SWTException e) {
            LOG.fine(() -> "no character positions for " + Arrays.toString(font.getFontData()) + ": " + e.getMessage());
            return false; // one by one is always right
        } finally {
            layout.dispose();
        }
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
