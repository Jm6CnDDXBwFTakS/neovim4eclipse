// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.FontMetrics;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link FoldPaintGate}: a fold annotation that refuses a collapse until it was painted over more
 * than one line, as the Generic Editor's does, collapses once the gate painted it; a fold of one
 * line stays refused. The document has lines {@code "l1"} to {@code "l4"}, three characters each.
 */
class FoldPaintGateTest {

    /**
     * As {@code IndentFoldingStrategy.FoldingAnnotation} (Eclipse bug 85874's workaround): an
     * expanded fold painted no taller than one line of the font is hidden, and {@code markCollapsed}
     * does nothing until a paint taller than that.
     */
    static final class Gated extends ProjectionAnnotation {
        private boolean visible;

        @Override
        public void paint(GC gc, Canvas canvas, Rectangle rectangle) {
            if (!isCollapsed()) {
                FontMetrics metrics = gc.getFontMetrics();
                if (metrics != null && rectangle.height / metrics.getHeight() <= 1) {
                    visible = false;
                    return;
                }
            }
            visible = true;
            super.paint(gc, canvas, rectangle);
        }

        @Override
        public void markCollapsed() {
            if (visible) {
                super.markCollapsed();
            }
        }
    }

    private final IDocument document = new Document("l1\nl2\nl3\nl4\n");
    private Shell shell;
    private StyledText widget;

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        widget = new StyledText(shell, SWT.NONE);
    }

    @AfterEach
    void dispose() {
        shell.dispose();
    }

    @Test
    void aFoldOfTwoLinesCollapsesOncePainted() {
        Gated gated = new Gated();
        gated.markCollapsed();
        assertFalse(gated.isCollapsed(), "refused before any paint");

        FoldPaintGate.Fold fold = new FoldPaintGate.Fold(gated, new Position(3, 6));
        assertEquals(List.of(fold), FoldPaintGate.open(widget, document, List.of(fold)));
        gated.markCollapsed();
        assertTrue(gated.isCollapsed(), "lines 2-3, painted out of sight");
    }

    @Test
    void aFoldOfOneLineStaysRefused() {
        Gated gated = new Gated();
        assertEquals(List.of(), FoldPaintGate.open(widget, document, List.of(new FoldPaintGate.Fold(gated, new Position(3, 3)))),
                "nothing painted");
        gated.markCollapsed();
        assertFalse(gated.isCollapsed(), "line 2 alone: the case the gate is there for");
    }

    @Test
    void nothingIsPaintedWithoutAWidget() {
        Gated gated = new Gated();
        widget.dispose();
        assertEquals(List.of(), FoldPaintGate.open(widget, document, List.of(new FoldPaintGate.Fold(gated, new Position(3, 6)))));
        gated.markCollapsed();
        assertFalse(gated.isCollapsed());
    }

    /**
     * The ruler shrinks the rectangle it gives a fold the mouse is over ({@code ProjectionAnnotation}'s
     * range indication, in place); each fold gets a rectangle of its own, so the next one still sees
     * two lines.
     */
    @Test
    void aFoldThatShrinksItsRectangleLeavesTheNextOneTwoLines() {
        ProjectionAnnotation shrinking = new ProjectionAnnotation() {
            @Override
            public void paint(GC gc, Canvas canvas, Rectangle rectangle) {
                rectangle.height = 1;
            }
        };
        Gated gated = new Gated();
        FoldPaintGate.open(widget, document, List.of(new FoldPaintGate.Fold(shrinking, new Position(0, 6)),
                new FoldPaintGate.Fold(gated, new Position(3, 6))));
        gated.markCollapsed();
        assertTrue(gated.isCollapsed());
    }

    @Test
    void spansLinesCountsDocumentLines() {
        assertTrue(FoldPaintGate.spansLines(document, new Position(0, 6)), "l1 and l2");
        assertFalse(FoldPaintGate.spansLines(document, new Position(0, 3)), "l1 with its line break");
        assertFalse(FoldPaintGate.spansLines(document, new Position(0, 0)), "empty");
        assertFalse(FoldPaintGate.spansLines(document, null));
        assertFalse(FoldPaintGate.spansLines(document, new Position(30, 6)), "past the end");
    }
}
