// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridEvent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineComposition;

/**
 * The overlays a text editor shows (the message line, the frame of the {@code :} box) over a
 * page editor's {@link GridCanvas} instead: a page shown from a window of the editing Neovim has
 * no {@code StyledText}, and its messages and command line go over its grid. Sized by the grid's
 * row, not a text line.
 */
class OverlayOverPageTest {

    private static final int CELL_HEIGHT = 17;

    private Shell shell;
    private GridCanvas page;

    @BeforeEach
    void createPage() {
        shell = new Shell(Display.getDefault());
        shell.setSize(400, 300);
        Font font = shell.getFont();
        page = new GridCanvas(shell, new GridCanvas.Look() {
            @Override public Font font() { return font; }
            @Override public int foreground() { return 0x202020; }
            @Override public int background() { return 0xf0f0f0; }
            @Override public int lineHeight() { return CELL_HEIGHT; }
        }, SWT.NONE);
        page.setBounds(0, 0, 400, 300);
        shell.open();
    }

    @AfterEach
    void dispose() {
        shell.dispose();
    }

    @Test
    void anOverlayIsSizedByThePagesRow() {
        assertEquals(page.cellHeight(), OverlayFrame.lineHeight(page));
    }

    /**
     * The command-line window over a page ends on the top of the command line's rows, counted in
     * the page's rows, as the page keeps them ({@code WindowPane.placeRows}), and keeps its height.
     */
    @Test
    void theCommandLineWindowOverThePageEndsOnTheCommandLinesTop() {
        NeovimWindowPanel panel = new NeovimWindowPanel(page, new NeovimWindowPanel.Commands() {
            @Override public void type(String keys) { }
            @Override public void mouse(String button, String action, String modifier, int row, int col) { }
            @Override public void close() { }
            @Override public LineComposition.Place place(int focusedFloat) { return LineComposition.Place.TEXT; }
        }, () -> 1, () -> { });
        try {
            panel.show(NeovimWindowPanelTest.window());
            Rectangle bounds = panel.control().getBounds();
            Rectangle area = page.getClientArea();
            assertEquals(area.y + area.height - CELL_HEIGHT, bounds.y + bounds.height, "on the command line's row's top");
            assertEquals(OverlayFrame.outerHeight(7 * CELL_HEIGHT), bounds.height, "the window's 7 rows of the page");
        } finally {
            panel.dispose();
        }
    }

    /**
     * Wired as a page wires them ({@code WindowPane}): a float shown before {@code q:} opens lies
     * over the panel once it opens, the panel over the status line's row.
     */
    @Test
    void floatsLieOverTheCommandLineWindowOverThePage() {
        FloatingWindows floats = new FloatingWindows(page, (grid, button, action, modifier, row, col) -> { },
                (button, action, modifier, x, y) -> { });
        NeovimWindowPanel panel = new NeovimWindowPanel(page, new NeovimWindowPanel.Commands() {
            @Override public void type(String keys) { }
            @Override public void mouse(String button, String action, String modifier, int row, int col) { }
            @Override public void close() { }
            @Override public LineComposition.Place place(int focusedFloat) { return LineComposition.Place.TEXT; }
        }, () -> 1, () -> { });
        GridCanvas statusRow = new GridCanvas(page, GridCanvas.lookOf(page), SWT.NO_FOCUS);
        try {
            panel.lieUnder(floats);
            floats.keepUnder(() -> statusRow, false);
            GridSnapshot grid = new GridSnapshot(1002, 6, 2, Collections.nCopies(12, "x"), new int[12], Map.of(),
                    new GridEvent.DefaultColors(GridEvent.NO_COLOR, GridEvent.NO_COLOR), -1, -1);
            floats.show(List.of(new FloatWindow(grid, 3, 4, 10, 40, 50)));
            panel.show(NeovimWindowPanelTest.window());
            assertEquals(List.of(floats.canvas(1002), panel.control(), statusRow), Arrays.asList(page.getChildren()),
                    "top first: the float, the panel, the status line's row");
        } finally {
            panel.dispose();
            floats.clear();
        }
    }

    @Test
    void aFloatOverThePageTakesThePagesLook() {
        assertEquals(CELL_HEIGHT, GridCanvas.lookOf(page).lineHeight());
    }
}
