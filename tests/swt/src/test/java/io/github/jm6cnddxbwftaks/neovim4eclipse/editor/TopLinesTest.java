// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.AnnotationModel;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.jface.text.source.projection.ProjectionViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link TopLines} on a real {@link ProjectionViewer} with a bottom margin of two rows, as an editor has
 * under its text for the status line and the command line. 100 lines and a final newline: 101 here.
 */
class TopLinesTest {

    private static final int LINES = 101;

    private final Document document = new Document(
            IntStream.rangeClosed(1, LINES - 1).mapToObj(n -> "line " + n + "\n").collect(Collectors.joining()));
    private Shell shell;
    private ProjectionViewer viewer;
    private StyledText text;

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        viewer = new ProjectionViewer(shell, null, null, false, SWT.V_SCROLL);
        viewer.setDocument(document, new AnnotationModel());
        viewer.enableProjection();
        text = viewer.getTextWidget();
        text.setBottomMargin(2 * text.getLineHeight());
        viewer.getControl().setSize(600, 22 * text.getLineHeight() + text.getLineHeight() / 2);
        text.setSize(600, 22 * text.getLineHeight() + text.getLineHeight() / 2);
    }

    @AfterEach
    void dispose() {
        shell.dispose();
    }

    /** Where the editor stops: the widget's own end. */
    private int end() {
        text.setTopPixel(Integer.MAX_VALUE);
        return viewer.getTopIndex();
    }

    /** Every top line near the end is shown exactly, and {@link TopLines#last} is the end from anywhere. */
    private void expectExactUpToTheEnd() {
        int end = end();
        assertTrue(end > 0 && end < LINES - 1, "scrolls, and not until the last line is at the top: " + end);
        for (int line = end - 6; line < LINES; line++) {
            text.setTopPixel(0);
            TopLines.show(text, viewer, line);
            assertEquals(Math.min(line, end), viewer.getTopIndex(), "asked for " + line);
            assertEquals(end, TopLines.last(text, viewer), "the end, seen from " + line);
        }
    }

    @Test
    void theLastLinesAreShownAboveTheMargin() {
        expectExactUpToTheEnd();
        text.setTopPixel(0);
        assertEquals(end(), TopLines.last(text, viewer));
    }

    /** As code minings make them: an extra row above every fifth line. */
    @Test
    void tallerLinesCount() {
        for (int line = 0; line < LINES; line += 5) {
            text.setLineVerticalIndent(line, text.getLineHeight());
        }
        expectExactUpToTheEnd();
        int end = end();
        text.setTopPixel(0);
        int seenFromFar = TopLines.last(text, viewer);
        assertTrue(seenFromFar <= end, "never below the end: " + seenFromFar + ", " + end);
    }

    @Test
    void aTextThatFitsHasNoOtherTopLine() {
        document.set("one\ntwo\n");
        assertEquals(0, TopLines.last(text, viewer));
        TopLines.show(text, viewer, 1);
        assertEquals(0, viewer.getTopIndex());
    }

    /** Lines 4 to 20 collapsed under line 3: one of them stays near the fold, and the end is in document lines. */
    @Test
    void aLineHiddenInAFoldDoesNotGoToTheEnd() throws Exception {
        ProjectionAnnotation fold = new ProjectionAnnotation();
        int start = document.getLineOffset(2);
        viewer.getProjectionAnnotationModel().addAnnotation(fold, new Position(start, document.getLineOffset(20) - start));
        viewer.getProjectionAnnotationModel().collapse(fold);
        TopLines.show(text, viewer, 9);
        assertTrue(viewer.getTopIndex() <= 20, "near the fold: " + viewer.getTopIndex());
        expectExactUpToTheEnd();
    }
}
