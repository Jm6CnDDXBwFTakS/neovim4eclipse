// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CellMetrics;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewportSize;

/**
 * {@link ViewportFollower}: the text area's size in cells, word wrap kept the same both ways, and
 * the top line taken from Neovim, with a real {@link StyledText} and fakes for the session and the
 * editor (whose lines are the widget's here: nothing is folded). Neovim's side (the grid,
 * {@code 'linebreak'}) is {@code ViewportSizeTest} and {@code viewport_spec.lua}.
 */
class ViewportFollowerTest {

    private final List<String> sent = new ArrayList<>();
    private Shell shell;
    private StyledText text;
    /** What the editor allows: {@code false} plays an editor without word wrap support. */
    private boolean editorCanWrap = true;
    private ViewportFollower follower;
    /** How often the editor was scrolled by the follower. */
    private int scrolls;

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        shell.setLayout(new FillLayout());
        text = new StyledText(shell, SWT.V_SCROLL | SWT.H_SCROLL);
        text.setText("one\ntwo\nthree\n");
        shell.setSize(500, 300);
        shell.layout();
        follower = new ViewportFollower(text, new ViewportFollower.Neovim() {
            @Override
            public void sendSize(int columns, int rows) {
                sent.add("size " + columns + "x" + rows);
            }

            @Override
            public void sendWrap(boolean wrap) {
                sent.add("wrap " + wrap);
            }

            @Override
            public void sendTopLine(int line1, int leftcol) {
                sent.add("top " + line1 + (leftcol == 0 ? "" : " col " + leftcol));
            }

            @Override
            public void sendScroll(int line1, int leftcol) {
                sent.add("scroll " + line1 + (leftcol == ViewportSize.NO_LEFTCOL ? "" : " col " + leftcol));
            }

            @Override
            public void sendFit(int leftcol) {
                sent.add("fit " + leftcol);
            }
        }, new ViewportFollower.Editor() {
            @Override
            public void setWordWrap(boolean wrap) {
                if (editorCanWrap) {
                    text.setWordWrap(wrap);
                }
            }

            @Override
            public int topLine() {
                return text.getTopIndex();
            }

            @Override
            public void setTopLine(int line0) {
                scrolls++;
                text.setTopIndex(line0);
            }
        });
    }

    /** A document of {@code count} lines, "line 1" to "line {count}". */
    private void lines(int count) {
        StringBuilder lines = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            lines.append("line ").append(i).append('\n');
        }
        text.setText(lines.toString());
    }

    @AfterEach
    void dispose() {
        follower.close();
        shell.dispose();
    }

    private String size() {
        int[] cells = ViewportFollower.cells(text, ViewportFollower.cellAdvance(text));
        return "size " + cells[0] + "x" + cells[1];
    }

    private void paint() {
        text.notifyListeners(SWT.Paint, new Event());
    }

    @Test
    void startSendsTheEditorsWrapThenItsSizeThenItsTopLine() {
        lines(200);
        text.setTopIndex(30);
        follower.start();
        assertEquals(List.of("wrap false", size(), "top 31"), sent,
                "Eclipse's word wrap wins on attach (D2); the top line needs the window's height");
    }

    /**
     * The attach sends the size before the document push, so that Neovim places its cursor in the
     * editor's rows; {@code start} then sends the wrap and the top line, not the same size again.
     * Once started, the early send does nothing.
     */
    @Test
    void theSizeSentFirstIsNotSentAgainAtStart() {
        lines(200);
        text.setTopIndex(30);
        follower.sendSizeFirst();
        assertEquals(List.of(size()), sent, "only the size, before the push");
        follower.start();
        assertEquals(List.of(size(), "wrap false", "top 31"), sent);
        follower.sendSizeFirst();
        assertEquals(List.of(size(), "wrap false", "top 31"), sent, "nothing once started");
    }

    @Test
    void neovimsTopLineScrollsTheEditorOnce() {
        lines(200);
        follower.start();
        follower.onNeovimTopLine(40, ViewportSize.NO_LEFTCOL);
        assertEquals(39, text.getTopIndex(), "line 40 at the top");
        follower.onNeovimTopLine(40, ViewportSize.NO_LEFTCOL); // the cursor report and WinScrolled carry the same line
        assertEquals(1, scrolls, "already there: no second scroll");
    }

    /**
     * At Esc, Neovim's cursor is dragged into the editor's view only if the editor no longer showed
     * its caret: the wheel scrolled it away while Eclipse typed (D6).
     */
    @Test
    void theCaretIsInViewUntilTheEditorScrollsAwayFromIt() {
        lines(200);
        text.setCaretOffset(text.getOffsetAtLine(5));
        assertTrue(follower.caretInView());
        text.setTopIndex(60); // the wheel, while Eclipse types
        assertFalse(follower.caretInView(), "above the view");
        text.setTopIndex(0);
        text.setCaretOffset(text.getOffsetAtLine(150));
        assertFalse(follower.caretInView(), "below the view");
    }

    @Test
    void theEditorsOwnScrollIsSentOnceAtThePaint() {
        lines(200);
        follower.start();
        sent.clear();
        text.setTopIndex(70); // the scroll bar, or Eclipse revealing a search hit
        paint();
        paint();
        assertEquals(List.of("scroll 71"), sent, "Neovim drags its cursor into the editor's view");
        assertEquals(71, follower.eclipseTopLine(), "what Esc sends to Neovim");
    }

    @Test
    void neovimsTopLineIsNotSentBackAsAScroll() {
        lines(200);
        follower.start();
        sent.clear();
        follower.onNeovimTopLine(40, ViewportSize.NO_LEFTCOL);
        paint();
        assertEquals(List.of(), sent, "no echo");
    }

    // ---- sideways (docs/design/VIEWPORT.md, 3.5) ----

    /** Lines of {@code width} characters, enough of them to fill the editor; word wrap off. */
    private void wideLines(int width) {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            lines.append("x".repeat(width)).append('\n');
        }
        text.setText(lines.toString());
    }

    private CellMetrics cells() {
        return TextColumns.cells(text.getFont(), text.getLineHeight());
    }

    /** The columns the editor shows, whole cells (its width over the cell, as Neovim's window has them). */
    private int columns() {
        return ViewportFollower.cells(text, ViewportFollower.cellAdvance(text))[0];
    }

    @Test
    void neovimsLeftcolScrollsTheEditorToThatColumnsPixel() {
        wideLines(400);
        follower.start();
        sent.clear();
        follower.onNeovimTopLine(1, 69);
        assertEquals(cells().x(69), text.getHorizontalPixel(), "column 69's pixel, as the floats count it");
        assertEquals(69, follower.eclipseLeftCol());
        paint();
        assertEquals(List.of(), sent, "no echo");
    }

    @Test
    void theEditorsOwnSidewaysScrollIsSentAsTheColumnHoldingItsFirstPixel() {
        wideLines(400);
        follower.start();
        sent.clear();
        CellMetrics cells = cells();
        text.setHorizontalPixel(cells.x(30) + 1); // the scroll bar, between two cells
        paint();
        paint();
        assertEquals(List.of("scroll 1 col 30"), sent, "Neovim drags its cursor into the editor's view");
        assertEquals(30, follower.eclipseLeftCol(), "what Esc sends to Neovim");
    }

    @Test
    void aScrollDownAloneDoesNotSendTheLeftcol() {
        wideLines(400);
        follower.start();
        sent.clear();
        text.setTopIndex(10);
        paint();
        assertEquals(List.of("scroll 11"), sent, "the sideways scroll is left as it is");
    }

    /**
     * {@code StyledText} stops where the longest line's end meets the right edge; Neovim's leftcol
     * further right is offered Eclipse's own, once while Neovim refuses it, again after they agreed.
     */
    @Test
    void whereEclipseCannotFollowItsColumnIsOfferedOnce() {
        int width = 100;
        wideLines(width);
        text.setHorizontalPixel(Integer.MAX_VALUE / 2);
        int farthest = cells().columnAt(text.getHorizontalPixel()); // the line's end at the right edge
        text.setHorizontalPixel(0);
        follower.start();
        sent.clear();
        assertTrue(farthest < width - 5, "the editor shows more than 5 columns: " + columns());
        follower.onNeovimTopLine(1, width - 5); // Neovim centered its cursor past the line's end
        int stopped = follower.eclipseLeftCol();
        assertEquals(farthest, stopped, "Eclipse stops where it can");
        assertEquals(List.of("fit " + stopped), sent);
        follower.onNeovimTopLine(1, width - 5); // Neovim refused (it reports nothing); a cursor report
        paint();
        assertEquals(List.of("fit " + stopped), sent, "a refused offer is not repeated: no trading columns back and forth");
        follower.onNeovimTopLine(1, stopped); // Neovim took it after all (the cursor moved left)
        follower.onNeovimTopLine(1, width - 5); // zl at Eclipse's limit: Neovim past it again
        assertEquals(List.of("fit " + stopped, "fit " + stopped), sent, "once agreed, the next stop short is offered again");
    }

    /**
     * While Eclipse stops short of Neovim's leftcol, the follower gives Neovim's leftcol for the
     * floats to count from; none once the two agree, once the user scrolls sideways (Neovim's next
     * report decides), or with word wrap.
     */
    @Test
    void neovimsLeftColIsGivenWhileEclipseStopsShortOfIt() {
        int width = 100;
        wideLines(width);
        follower.start();
        assertEquals(ViewportSize.NO_LEFTCOL, follower.neovimLeftColAhead(), "agreed at start");
        follower.onNeovimTopLine(1, width - 5); // past where Eclipse can scroll
        assertTrue(follower.eclipseLeftCol() < width - 5, "Eclipse stopped short");
        assertEquals(width - 5, follower.neovimLeftColAhead());
        follower.onNeovimTopLine(1, follower.eclipseLeftCol()); // Neovim took Eclipse's column
        assertEquals(ViewportSize.NO_LEFTCOL, follower.neovimLeftColAhead(), "agreed again");

        follower.onNeovimTopLine(1, width - 5);
        text.setHorizontalPixel(0); // the user's scroll bar
        paint();
        assertEquals(ViewportSize.NO_LEFTCOL, follower.neovimLeftColAhead(), "the user scrolled: Neovim's next report says");

        follower.onNeovimTopLine(1, width - 5);
        text.setWordWrap(true);
        assertEquals(ViewportSize.NO_LEFTCOL, follower.neovimLeftColAhead(), "nothing scrolls sideways with word wrap");
    }

    @Test
    void withWordWrapNothingScrollsSideways() {
        wideLines(400);
        text.setWordWrap(true);
        follower.start();
        sent.clear();
        follower.onNeovimTopLine(1, 69);
        assertEquals(0, text.getHorizontalPixel());
        assertEquals(0, follower.eclipseLeftCol());
        paint();
        assertEquals(List.of(), sent);
    }

    @Test
    void aTopLineBeforeStartIsIgnored() {
        lines(200);
        follower.onNeovimTopLine(40, ViewportSize.NO_LEFTCOL);
        assertEquals(0, text.getTopIndex());
        follower.onNeovimTopLine(0, ViewportSize.NO_LEFTCOL); // not a line
        assertEquals(0, scrolls);
    }

    @Test
    void aLargerEditorIsSentOnceAndTheSameSizeNotAgain() {
        follower.start();
        sent.clear();
        shell.setSize(800, 600);
        shell.layout();
        assertEquals(List.of(size()), sent);
        paint();
        assertEquals(1, sent.size(), "a paint at the same size sends nothing");
    }

    @Test
    void wordWrapToggledInEclipseIsSentAtTheNextPaint() {
        follower.start();
        sent.clear();
        text.setWordWrap(true); // what Alt+Shift+Y ends in
        paint();
        assertEquals("wrap true", sent.get(0));
        sent.clear();
        paint();
        assertEquals(List.of(), sent);
    }

    @Test
    void neovimsWrapBecomesTheEditorsWithoutComingBack() {
        follower.start();
        sent.clear();
        follower.onNeovimWrap(true);
        assertTrue(text.getWordWrap());
        paint();
        assertFalse(sent.contains("wrap true"), "no echo: " + sent);
    }

    @Test
    void anEditorThatCannotWrapTellsNeovimSo() {
        follower.start();
        sent.clear();
        editorCanWrap = false;
        follower.onNeovimWrap(true);
        assertFalse(text.getWordWrap());
        assertEquals("wrap false", sent.get(0), "Eclipse's state goes back to Neovim");
    }

    @Test
    void theCellsAreCountedInsideTheMargins() {
        // The arithmetic (whole characters and lines, at least 1 × 1) is ViewportSizeTest; here the
        // widget's area, margins and line height are what it is given.
        text.setMargins(10, 0, 10, 0);
        Rectangle area = text.getClientArea();
        double charWidth = (area.width - 20) / 80.0;
        int[] cells = ViewportFollower.cells(text, charWidth);
        assertEquals(80, cells[0], "the left and right margins are left out");
        assertEquals(area.height / text.getLineHeight(), cells[1], "the widget's line height");
    }

    /**
     * A text area with no room (the editor closing, or its part minimized) sends no size: Neovim's
     * screen keeps the size it has, and a later window still has room (E36 before). Back at its
     * size, nothing changed, so nothing is sent then either.
     */
    @Test
    void anEditorWithNoRoomSendsNoSize() {
        follower.start();
        sent.clear();
        text.setBounds(0, 0, 0, 0);
        paint();
        assertEquals(List.of(), sent, "no size for an area of 0 × 0");
        shell.layout(true, true);
        paint();
        assertEquals(List.of(), sent, "the same size as before: nothing new");
    }

    @Test
    void afterCloseNothingIsSent() {
        follower.start();
        follower.close();
        sent.clear();
        shell.setSize(900, 700);
        shell.layout();
        text.setWordWrap(true);
        paint();
        follower.onNeovimWrap(false);
        follower.onNeovimTopLine(2, ViewportSize.NO_LEFTCOL);
        assertEquals(List.of(), sent);
        assertEquals(0, scrolls);
    }
}
