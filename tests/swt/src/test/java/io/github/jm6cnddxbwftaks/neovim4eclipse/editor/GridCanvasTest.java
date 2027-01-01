// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridEvent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;

/**
 * {@link GridCanvas} painting into an image, so the test does not depend on the window being
 * visible: a cell's background is its highlight's, or the editor's where the highlight leaves it to
 * the default; the cursor is a block, or a bar in Insert mode.
 */
class GridCanvasTest {

    private static final RGB WHITE = new RGB(255, 255, 255);
    private static final RGB BLACK = new RGB(0, 0, 0);
    private static final RGB RED = new RGB(0xCC, 0, 0);

    private Shell shell;
    private StyledText host;
    private GridCanvas canvas;

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        host = new StyledText(shell, SWT.MULTI);
        host.setBackground(new Color(255, 255, 255));
        host.setForeground(new Color(0, 0, 0));
        host.setSize(400, 200);
        canvas = new GridCanvas(shell, host);
        canvas.setSize(400, 200);
    }

    @AfterEach
    void dispose() {
        shell.dispose();
    }

    /** A 4x2 grid: row 0 "ab" in highlight 1 (red background), then blanks; the cursor at (1, 0). */
    private static GridSnapshot grid() {
        List<String> text = new ArrayList<>(List.of("a", "b", " ", " ", " ", " ", " ", " "));
        int[] hl = { 1, 1, 0, 0, 0, 0, 0, 0 };
        GridEvent.HlAttr red = new GridEvent.HlAttr(1, 0xFFFFFF, 0xCC0000, false, false, false, false, false);
        return new GridSnapshot(1004, 4, 2, text, hl, Map.of(1, red),
                new GridEvent.DefaultColors(0xE0E2EA, 0x14161B), 1, 0);
    }

    private ImageData paint() {
        Point size = canvas.getSize();
        Image image = new Image(Display.getDefault(), size.x, size.y);
        GC gc = new GC(image);
        try {
            canvas.paint(gc);
        } finally {
            gc.dispose();
        }
        ImageData data = image.getImageData();
        image.dispose();
        return data;
    }

    private static RGB rgbAt(ImageData data, int x, int y) {
        return data.palette.getRGB(data.getPixel(x, y));
    }

    @Test
    void aHighlightsBackgroundAndTheEditorsWhereItHasNone() {
        canvas.show(grid());
        ImageData image = paint();
        int h = canvas.cellHeight();
        assertEquals(RED, rgbAt(image, middle(1), 1), "cell (0, 1): its highlight's red, the letter's edge aside");
        assertEquals(WHITE, rgbAt(image, middle(3), h / 2), "cell (0, 3): the editor's white, not Neovim's dark default");
    }

    @Test
    void theCursorIsABlockAndABarInInsertMode() {
        canvas.show(grid());
        int h = canvas.cellHeight();
        assertEquals(BLACK, rgbAt(paint(), middle(0), h + h / 2), "the blank cell under the cursor in reversed colors");
        canvas.setInsertCursor(true);
        ImageData insert = paint();
        assertEquals(BLACK, rgbAt(insert, 0, h + h / 2), "the bar at the cell's left edge");
        assertNotEquals(BLACK, rgbAt(insert, GridCanvas.BAR_WIDTH + 1, h + h / 2), "the rest of the cell is not covered");
    }

    /**
     * A character wider than its cell reaches into the next one, and that cell's background must not
     * cover it: an icon from a fallback font is one cell to Neovim and more than one on screen. Here
     * a cell holds two letters, which surely do not fit, and the cell after it, itself blank, has a
     * red background: some of it is no longer red, where the second letter lies. Any pixel that is
     * not the red will do, so the check does not depend on how a platform smooths the letter's edge.
     */
    @Test
    void textWiderThanItsCellIsNotCoveredByTheNextCellsBackground() {
        List<String> text = new ArrayList<>(List.of("MM", " ", " ", " "));
        int[] hl = { 0, 1, 1, 0 };
        GridEvent.HlAttr red = new GridEvent.HlAttr(1, 0xFFFFFF, 0xCC0000, false, false, false, false, false);
        canvas.show(new GridSnapshot(1004, 4, 1, text, hl, Map.of(1, red),
                new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), -1, -1));
        ImageData image = paint();
        int h = canvas.cellHeight();
        boolean inkOnRed = false;
        for (int x = canvas.cellX(1); x < canvas.cellX(2) && !inkOnRed; x++) {
            for (int y = 0; y < h && !inkOnRed; y++) {
                inkOnRed = !RED.equals(rgbAt(image, x, y));
            }
        }
        assertTrue(inkOnRed, "the second M shows in the next cell, over its background");
        assertEquals(RED, rgbAt(image, middle(2), 1), "the cell after it is still red");
    }

    @Test
    void theSizeShowsEveryCell() {
        canvas.show(grid());
        assertEquals(canvas.cellX(4), canvas.gridSize().x);
        assertEquals(2 * host.getLineHeight(), canvas.gridSize().y);
    }

    /**
     * A word drawn at once keeps its characters in their columns: the last letter of a long one lies
     * where it does when drawn alone. In the text font, which is monospaced, the word is one string.
     */
    @Test
    void aLongWordsLastLetterIsInItsColumn() {
        host.setFont(JFaceResources.getTextFont());
        assertTrue(TextColumns.even(host.getFont(), host.getFont()), "the text font's characters are as wide as its columns");
        assertLastLetterInItsColumn(".".repeat(40).split(""));
    }

    /**
     * A word in the text font measures as wide as its cells at every length, so it is drawn at once.
     * Without this check, a rounding that refused some words would only make drawing slow again
     * (on macOS and at a Windows zoom of 125 % a character is not a whole number of pixels wide).
     */
    @Test
    void aWordInTheTextFontIsAsWideAsItsCells() {
        host.setFont(JFaceResources.getTextFont());
        GC gc = new GC(canvas);
        try {
            gc.setFont(host.getFont());
            for (int n = 1; n <= TextColumns.EVEN_RUN; n++) {
                int width = gc.stringExtent("n".repeat(n)).x;
                assertTrue(Math.abs(width - canvas.cellX(n)) <= 1, n + " characters: " + width + ", cells " + canvas.cellX(n));
            }
        } finally {
            gc.dispose();
        }
    }

    /**
     * In a proportional font a word drawn at once would be too narrow ({@code i} is far narrower than
     * {@code 0}, the character the columns are measured with), so its characters are drawn one by one.
     */
    @Test
    void aProportionalFontsLettersAreInTheirColumnsToo() {
        Font proportional = proportionalFont();
        try {
            host.setFont(proportional);
            assertFalse(TextColumns.even(proportional, proportional), "i and M differ in width");
            assertLastLetterInItsColumn("i".repeat(20).split(""));
        } finally {
            host.setFont(null);
            proportional.dispose();
        }
    }

    /**
     * A monospaced font can draw {@code fi} as one sign a single cell wide: a word with it, drawn at
     * once, would put every later letter a cell to the left. Skipped where no such font is installed
     * (the names tried: Nimbus Mono PS on Linux, others that may have the sign).
     */
    @Test
    void lettersAfterANarrowerJoinedSignAreInTheirColumns() {
        for (String name : List.of("Nimbus Mono PS", "Courier", "Monaco", "Andale Mono")) {
            Font font = new Font(Display.getDefault(), name, 20, SWT.NORMAL); // large: thin stems are then still dark
            GC gc = new GC(Display.getDefault());
            gc.setFont(font);
            boolean joins = TextColumns.even(font, font) && gc.stringExtent("fifififififi").x < gc.stringExtent("nnnnnnnnnnnn").x;
            gc.dispose();
            try {
                if (joins) {
                    host.setFont(font);
                    assertLastLetterInItsColumn("fi".repeat(6).split(""));
                    return;
                }
            } finally {
                host.setFont(null);
                font.dispose();
            }
        }
        Assumptions.abort("no monospaced font here that joins fi into a narrower sign");
    }

    /** The first font here whose {@code i} is narrower than its {@code M}; the test is skipped without one. */
    private Font proportionalFont() {
        for (String name : List.of(host.getFont().getFontData()[0].getName(), "Arial", "Helvetica", "DejaVu Sans", "Sans")) {
            Font font = new Font(Display.getDefault(), name, 10, SWT.NORMAL);
            GC gc = new GC(Display.getDefault());
            gc.setFont(font);
            boolean differ = gc.stringExtent("iiiiiiiiii").x < gc.stringExtent("MMMMMMMMMM").x;
            gc.dispose();
            if (differ) {
                return font;
            }
            font.dispose();
        }
        return Assumptions.abort("no proportional font on this machine");
    }

    /** An {@code H} drawn after the cells {@code before} covers the pixels it does alone. */
    private void assertLastLetterInItsColumn(String... before) {
        List<String> word = new ArrayList<>(List.of(before));
        word.add("H");
        List<String> alone = new ArrayList<>(Collections.nCopies(before.length, " "));
        alone.add("H");
        int[] expected = inkOf(alone);
        int[] actual = inkOf(word);
        assertTrue(expected[0] >= 0, "the H shows");
        assertTrue(Math.abs(expected[0] - actual[0]) <= 1 && Math.abs(expected[1] - actual[1]) <= 1,
                "H from " + actual[0] + " to " + actual[1] + ", alone from " + expected[0] + " to " + expected[1]);
    }

    /** The first and last x with a dark pixel from the row's last column on, in a grid of the one row {@code cells}; -1 for none. */
    private int[] inkOf(List<String> cells) {
        canvas.show(new GridSnapshot(1004, cells.size(), 1, cells, new int[cells.size()], Map.of(),
                new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), -1, -1));
        canvas.setSize(canvas.gridSize()); // however large the desktop's text scaling makes a cell
        ImageData image = paint();
        int first = -1;
        int last = -1;
        for (int x = canvas.cellX(cells.size() - 1); x < image.width; x++) {
            for (int y = 0; y < canvas.cellHeight(); y++) {
                RGB rgb = rgbAt(image, x, y);
                if (rgb.red + rgb.green + rgb.blue < 3 * 128) {
                    first = first < 0 ? x : first;
                    last = x;
                }
            }
        }
        return new int[] { first, last };
    }

    /**
     * Text from another font stands on the baseline of the letters beside it. Checked against the
     * system: in one string, {@code H} and the character share a baseline, so there the character's
     * ink lies as far below the {@code H}'s as it must in two cells. In Menlo an emoji was 4 pixels
     * too low, Thai and Hindi 2.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacTextFromAnotherFontStandsOnTheLettersBaseline() {
        Map<String, String> samples = Map.of("emoji", "\uD83D\uDE00", "Japanese", "\u65E5", "Korean", "\uD55C", "Thai", "\u0E01",
                "Hindi", "\u0939", "Arabic", "\u0639", "Hebrew", "\u05E9");
        for (String name : List.of("Menlo", "Monaco")) {
            Font font = new Font(Display.getDefault(), name, 12, SWT.NORMAL);
            try {
                host.setFont(font);
                int letter = rowsWithInk(rowOf("H"), 0)[1];
                samples.forEach((script, text) -> {
                    ImageData together = image(gc -> gc.drawString("H   " + text, 0, 0, true));
                    int expected = rowsWithInk(together, widthOf("H   ") - 2)[1] - rowsWithInk(together, 0, widthOf("H"))[1];
                    int inkEnd = rowsWithInk(rowOf(text), 0)[1];
                    assertTrue(inkEnd >= 0, script + " in " + name + " shows");
                    int actual = inkEnd - letter;
                    assertTrue(Math.abs(expected - actual) <= 1, script + " in " + name + ": its ink ends " + actual
                            + " pixels below the letters' baseline, in one string with an H " + expected);
                });
            } finally {
                host.setFont(null);
                font.dispose();
            }
        }
    }

    /** An emoji ends above its row's bottom, so on the last row of a page none of it is cut off there. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacAnEmojiIsNotCutOffAtTheBottomOfTheLastRow() {
        for (String name : List.of("Menlo", "Monaco")) {
            Font font = new Font(Display.getDefault(), name, 12, SWT.NORMAL);
            try {
                host.setFont(font);
                int[] rows = rowsWithInk(rowOf("\uD83D\uDE00"), 0);
                assertTrue(rows[1] >= 0 && rows[1] < canvas.cellHeight(), name + ": ink from " + rows[0] + " to " + rows[1]
                        + " in a row " + canvas.cellHeight() + " high");
            } finally {
                host.setFont(null);
                font.dispose();
            }
        }
    }

    /**
     * What the font has itself is drawn as {@code drawString} draws it, pixel for pixel: plain letters
     * on every system, and on macOS, where they take the other way, an accented letter and the lines
     * of a floating window's border, which must join.
     */
    @Test
    void theFontsOwnCharactersAreDrawnWhereTheyWere() {
        host.setFont(JFaceResources.getTextFont());
        for (String text : List.of("x", "g", "\u00E9", "\u2502", "\u2500")) {
            int shift = Math.max(0, (canvas.cellHeight() - fontHeight()) / 2);
            ImageData plain = image(gc -> gc.drawString(text, 0, shift, true));
            assertArrayEquals(plain.data, rowOf(text).data, text);
        }
    }

    /** What {@code draw} paints in the host's font, black on white. */
    private ImageData image(Consumer<GC> draw) {
        Image image = new Image(Display.getDefault(), 200, 80);
        GC gc = new GC(image);
        try {
            gc.setBackground(new Color(255, 255, 255));
            gc.fillRectangle(0, 0, 200, 80);
            gc.setForeground(new Color(0, 0, 0));
            gc.setFont(host.getFont());
            draw.accept(gc);
            return image.getImageData();
        } finally {
            gc.dispose();
            image.dispose();
        }
    }

    /** A grid of the one cell {@code text}, painted into an image higher than its row: what reaches below it shows. */
    private ImageData rowOf(String text) {
        canvas.show(new GridSnapshot(1004, 1, 1, List.of(text), new int[1], Map.of(),
                new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), -1, -1));
        canvas.setSize(200, 80);
        return image(canvas::paint);
    }

    private int widthOf(String text) {
        int[] width = new int[1];
        image(gc -> width[0] = gc.stringExtent(text).x);
        return width[0];
    }

    private int fontHeight() {
        int[] height = new int[1];
        image(gc -> height[0] = gc.getFontMetrics().getHeight());
        return height[0];
    }

    /** The first and last y with ink from column {@code x} of the image on; -1 for none. */
    private static int[] rowsWithInk(ImageData image, int x) {
        return rowsWithInk(image, x, image.width);
    }

    private static int[] rowsWithInk(ImageData image, int from, int to) {
        int first = -1;
        int last = -1;
        for (int y = 0; y < image.height; y++) {
            for (int x = from; x < to; x++) {
                RGB rgb = rgbAt(image, x, y);
                if (rgb.red + rgb.green + rgb.blue < 600) {
                    first = first < 0 ? y : first;
                    last = y;
                }
            }
        }
        return new int[] { first, last };
    }

    /** The middle pixel of column {@code col}, where its cells lie ({@code util/CellMetrics}). */
    private int middle(int col) {
        return canvas.cellX(col) + canvas.metrics().cellWidth(col) / 2;
    }

}
