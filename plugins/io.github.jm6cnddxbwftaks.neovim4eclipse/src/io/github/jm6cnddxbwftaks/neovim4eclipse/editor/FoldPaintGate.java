// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Rectangle;

/**
 * Lets an editor collapse a fold it has not drawn yet, by drawing that fold once, out of sight.
 *
 * <p><b>The gate.</b> Some editors refuse a collapse until the ruler has painted the fold over more
 * than one line. The Generic Editor's fold annotation ({@code IndentFoldingStrategy.FoldingAnnotation},
 * a workaround for Eclipse bug 85874 that keeps folds of a single line from being drawn) sets a flag
 * in {@code paint} when the rectangle it is given is taller than one line of the font, and its
 * {@code markCollapsed} does nothing until then; LSP4E's language-server folds do the same. So a
 * {@code zc} typed right after Eclipse made a fold, before the ruler's first paint, and a {@code zM}
 * over folds below the screen, which the ruler never paints, did nothing in Eclipse.
 *
 * <p><b>Opening it.</b> {@link #open} paints each fold once, through the public
 * {@link ProjectionAnnotation#paint}, on an image two font lines tall: the smallest rectangle the
 * ruler gives a fold of two lines. Only folds of two or more document lines are painted, so a fold
 * of one line, the case the gate is there for, stays refused. Nothing is shown: the image is thrown
 * away. Asking the ruler to paint does not help, since on Linux it paints only at GTK's next frame,
 * and never for a fold below the screen.
 *
 * <p>Example: {@code zM} in a {@code .txt} file of 60 indented blocks. Eclipse first collapses the
 * eight on the screen; {@code FoldMirror} opens the gate of the other 52 and collapses them too. An
 * editor without the gate paints the same icon on the image and collapses as before.
 *
 * <p>SWT and JFace only, no workbench ({@code FoldPaintGateTest} and {@code FoldMirrorTest},
 * tests/swt). UI thread.
 */
final class FoldPaintGate {

    private static final Logger LOG = Logger.getLogger(FoldPaintGate.class.getName());

    /** Width of the image the folds are painted on: about the ruler's. Any size works. */
    private static final int WIDTH = 16;
    /**
     * Height of that image. Only the rectangle passed to {@code paint} has to be two lines tall;
     * drawing outside the image is clipped, so a larger font needs no larger image.
     */
    private static final int HEIGHT = 256;

    private FoldPaintGate() {
    }

    /**
     * Paints each of {@code folds} of two or more document lines once on an image, which lifts the
     * gate described in the class comment; the caller then collapses those again. Returns the folds
     * painted: none when the widget is gone, no fold spans two lines, or SWT could not make the
     * image (out of handles). A paint that fails is logged and left out; the rest are still painted.
     *
     * @param widget    the editor's text widget, for its display and font
     * @param document  the document the folds' positions are in
     * @param folds     the folds, each with its position
     */
    static List<Fold> open(StyledText widget, IDocument document, List<Fold> folds) {
        if (widget == null || widget.isDisposed() || document == null) {
            return List.of();
        }
        List<Fold> tall = folds.stream().filter(fold -> spansLines(document, fold.position())).toList();
        if (tall.isEmpty()) {
            return List.of(); // folds of one line: the case the gate is there for
        }
        Image image = null;
        GC gc = null;
        try {
            image = new Image(widget.getDisplay(), WIDTH, HEIGHT);
            gc = new GC(image);
            gc.setFont(widget.getFont()); // the gate divides the rectangle's height by this font's
            int twoLines = 2 * gc.getFontMetrics().getHeight();
            List<Fold> painted = new ArrayList<>(tall.size());
            for (Fold fold : tall) {
                try {
                    // A new rectangle each time: ProjectionAnnotation.paint shrinks the one it is
                    // given for a fold the mouse is over (its range indication), which would leave
                    // the next fold's rectangle one line tall and its gate shut.
                    fold.annotation().paint(gc, widget, new Rectangle(0, 0, WIDTH, twoLines));
                    painted.add(fold);
                } catch (RuntimeException e) {
                    LOG.log(Level.FINE, "painting a fold to open its gate failed", e);
                }
            }
            return painted;
        } catch (SWTError | SWTException e) { // no image or GC: the read-back reopens these folds
            LOG.log(Level.FINE, "no image to paint folds on", e);
            return List.of();
        } finally {
            if (gc != null && !gc.isDisposed()) {
                gc.dispose();
            }
            if (image != null && !image.isDisposed()) {
                image.dispose();
            }
        }
    }

    /** Whether {@code position} covers two or more lines of {@code document}. */
    static boolean spansLines(IDocument document, Position position) {
        if (position == null || position.isDeleted() || position.getLength() <= 0) {
            return false;
        }
        try {
            int first = document.getLineOfOffset(position.getOffset());
            int last = document.getLineOfOffset(position.getOffset() + position.getLength() - 1);
            return last > first;
        } catch (BadLocationException e) {
            return false; // a position the document no longer holds: leave it
        }
    }

    /** A fold annotation and its position in the document. */
    record Fold(ProjectionAnnotation annotation, Position position) {
    }
}
