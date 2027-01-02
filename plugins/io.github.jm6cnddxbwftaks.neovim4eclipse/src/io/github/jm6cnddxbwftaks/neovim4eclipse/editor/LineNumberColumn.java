// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.Arrays;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntSupplier;
import java.util.stream.IntStream;

import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.ITextInputListener;
import org.eclipse.jface.text.ITextListener;
import org.eclipse.jface.text.IViewportListener;
import org.eclipse.jface.text.JFaceTextUtil;
import org.eclipse.jface.text.source.CompositeRuler;
import org.eclipse.jface.text.source.IAnnotationModel;
import org.eclipse.jface.text.source.IVerticalRulerColumn;
import org.eclipse.jface.text.source.SourceViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CaretListener;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.MouseListener;
import org.eclipse.swt.events.PaintListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontMetrics;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.sync.FinalNewlines;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridEvent;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers;

/**
 * Neovim's {@code 'number'} and {@code 'relativenumber'} beside an editor's text: one more column of
 * the editor's ruler, the strip at the left where Eclipse shows breakpoints, folds and its own line
 * numbers. {@link LineNumbers} says what stands beside a line; this class draws it.
 *
 * <h2>Why not Eclipse's own column</h2>
 * JFace's {@code LineNumberRulerColumn} can be subclassed to write other numbers, but it keeps a
 * picture of itself and, when the text scrolls, moves the old picture and draws only the lines that
 * came into view. A line's own number never changes, so that is right for it; a distance changes for
 * every line when the cursor moves, and {@code 3Ctrl-E} or {@code j} on the last row would leave the
 * old ones standing. This column draws every shown line each time (well under a millisecond, and
 * many changes between two paints cost one).
 *
 * <h2>Where the cursor is</h2>
 * The distances count from the editor's caret, not from a line Neovim reports: the caret is right
 * while Eclipse types an insert too, when Neovim's cursor waits for {@code Esc}, and it stays in an
 * editor that is in the background. They are counted in the widget's lines, where a closed fold is one
 * line, as {@code j} counts it. {@link #cursorLine} has the one exception, a visual selection.
 *
 * <p>The ruler ({@link CompositeRuler}) makes the canvas when the column is added to the viewer and
 * disposes it when the column is removed or the editor closes; the listeners live as long as the
 * canvas. UI thread only.
 */
final class LineNumberColumn implements IVerticalRulerColumn {

    private final SourceViewer viewer;
    private final StyledText text;
    private CompositeRuler ruler;
    private Canvas canvas;
    private final Display display;
    private StyledFonts fonts;
    private LineNumbers numbers;
    private LineNumbers.Looks looks;
    /** Eclipse's color for line numbers, for a group that names none. */
    private Color eclipseColor;
    /** Neovim's cursor line in a visual selection, 1-based; 0 without one. */
    private final IntSupplier visualCursorLine;
    /** Told when another column came between this one and the text ({@link #isBesideTheText}). */
    private final Runnable displaced;
    private int width;
    /** {@link LineNumbers#cells} the width was measured for. */
    private int cells;
    /** The cursor's line when the column was last drawn: a move within it changes no number. */
    private int drawnCursorLine = -1;
    /** {@link #shownLines} when the column was last drawn. */
    private int[] drawnLines = {};
    /** The document {@link #documentListener} is on; {@code null} without one. */
    private IDocument document;
    /** A {@link #check} is queued: many changes at once need one. Set from any thread. */
    private final AtomicBoolean checkQueued = new AtomicBoolean();

    /**
     * The cursor moved. Checked later, not here: {@code StyledText.setCaretOffset} tells of the move while
     * the selection it is about to clear still stands, and {@link #cursorLine} goes by that.
     */
    private final CaretListener caretListener = e -> queueCheck();
    private final IViewportListener viewportListener = topPixel -> redraw();
    /**
     * The lines moved without the text, the caret or the scroll position changing: a code mining above a
     * line, a word wrapped in a narrower editor; or the rows under the text became more or fewer
     * ({@code :set ch=3}). The text is drawn again then, which is the only sign of it, and what Eclipse's
     * own columns go by too (JFace's {@code VisibleLinesTracker}).
     */
    private final PaintListener textPaintListener = e -> queueCheck();
    /** The text became narrower or wider, as it does when a column joins the ruler ({@link #isBesideTheText}). */
    private final Listener textResizeListener = e -> queueCheck();
    /**
     * Lines were added or removed inside a closed fold: nothing in the widget changes, so nothing is
     * drawn and no text event comes, but the lines below have other numbers. Example: Organize Imports
     * with the imports folded, or an edit of those lines in another editor on the file.
     */
    private final IDocumentListener documentListener = new IDocumentListener() {
        @Override
        public void documentAboutToBeChanged(DocumentEvent event) {
            // Nothing: the check needs the lines after the change.
        }

        @Override
        public void documentChanged(DocumentEvent event) {
            queueCheck();
        }
    };
    private final ITextInputListener inputListener = new ITextInputListener() {
        @Override
        public void inputDocumentAboutToBeChanged(IDocument oldInput, IDocument newInput) {
            // Nothing: followed once the viewer has the new one.
        }

        @Override
        public void inputDocumentChanged(IDocument oldInput, IDocument newInput) {
            listenTo(newInput);
        }
    };
    /** Typed text, a fold opened or closed, another document: other lines, maybe a longer last number. */
    private final ITextListener textListener = e -> fitWidth();

    LineNumberColumn(SourceViewer viewer, LineNumbers numbers, LineNumbers.Looks looks, Color eclipseColor,
            IntSupplier visualCursorLine, Runnable displaced) {
        this.viewer = viewer;
        this.text = viewer.getTextWidget();
        this.display = text.getDisplay();
        this.numbers = numbers;
        this.looks = looks;
        this.eclipseColor = eclipseColor;
        this.visualCursorLine = visualCursorLine;
        this.displaced = displaced;
        this.width = measureWidth();
    }

    /** The options or the colors changed ({@code :set rnu}, another colorscheme, another Eclipse theme). */
    void show(LineNumbers newNumbers, LineNumbers.Looks newLooks, Color newEclipseColor) {
        eclipseColor = newEclipseColor;
        numbers = newNumbers;
        looks = newLooks;
        fitWidth();
    }

    @Override
    public Control createControl(CompositeRuler parentRuler, Composite parent) {
        ruler = parentRuler;
        canvas = newCanvas(parentRuler, parent);
        fonts = new StyledFonts(canvas.getDisplay());
        canvas.addPaintListener(e -> paint(e.gc, e.width >= canvas.getSize().x && e.height >= canvas.getSize().y));
        canvas.addDisposeListener(e -> {
            viewer.removeViewportListener(viewportListener);
            viewer.removeTextListener(textListener);
            viewer.removeTextInputListener(inputListener);
            listenTo(null);
            if (!text.isDisposed()) {
                text.removeCaretListener(caretListener);
                text.removePaintListener(textPaintListener);
                text.removeListener(SWT.Resize, textResizeListener);
            }
            fonts.dispose();
        });
        viewer.addViewportListener(viewportListener);
        viewer.addTextListener(textListener);
        viewer.addTextInputListener(inputListener);
        listenTo(viewer.getDocument());
        text.addCaretListener(caretListener);
        text.addPaintListener(textPaintListener);
        text.addListener(SWT.Resize, textResizeListener);
        return canvas;
    }

    private void listenTo(IDocument newDocument) {
        if (document != null) {
            document.removeDocumentListener(documentListener);
        }
        document = newDocument;
        if (document != null) {
            document.addDocumentListener(documentListener);
        }
    }

    /**
     * Has {@link #check} run soon, on the UI thread. Not at once: a document tells of a change before the
     * folds and the widget have it, maybe on another thread; the widget tells of a moved caret before it
     * clears the selection; and a check can lay the ruler out again, which must not happen in the middle
     * of a paint.
     */
    private void queueCheck() {
        if (!display.isDisposed() && checkQueued.compareAndSet(false, true)) {
            display.asyncExec(() -> {
                checkQueued.set(false);
                check();
            });
        }
    }

    /** Draws the numbers again if they or their places are no longer those drawn, or the column has lost its own. */
    private void check() {
        if (canvas.isDisposed() || text.isDisposed()) {
            return; // removed or closed since this was queued
        }
        if (!isBesideTheText()) {
            displaced.run(); // removes this column and adds another
        } else if (numbers.cells(neovimLines()) != cells) {
            fitWidth();
        } else if (cursorLine() != drawnCursorLine || !Arrays.equals(shownLines(), drawnLines)) {
            redraw();
        }
    }

    /**
     * The column's widget, which tells the ruler where it is clicked, as JFace's own columns do: the
     * ruler puts its mouse listeners and its menu on every column, and they ask it for the line of the
     * last click. Example: a double-click beside line 40 toggles a breakpoint there, not on the line
     * last clicked in another column. Of the ruler's listeners only a double-click reaches the editor's,
     * again as in JFace's {@code LineNumberRulerColumn} (a single click there selects an annotation).
     */
    private static Canvas newCanvas(CompositeRuler ruler, Composite parent) {
        MouseListener tellTheRuler = new MouseAdapter() {
            @Override
            public void mouseDown(MouseEvent e) {
                ruler.setLocationOfLastMouseButtonActivity(e.x, e.y);
            }

            @Override
            public void mouseUp(MouseEvent e) {
                ruler.setLocationOfLastMouseButtonActivity(e.x, e.y);
            }

            @Override
            public void mouseDoubleClick(MouseEvent e) {
                ruler.setLocationOfLastMouseButtonActivity(e.x, e.y);
            }
        };
        Canvas made = new Canvas(parent, SWT.NO_FOCUS | SWT.NO_BACKGROUND | SWT.DOUBLE_BUFFERED) {
            @Override
            public void addMouseListener(MouseListener listener) {
                if (listener == tellTheRuler) {
                    super.addMouseListener(listener);
                } else {
                    addListener(SWT.MouseDoubleClick, e -> listener.mouseDoubleClick(new MouseEvent(e)));
                }
            }
        };
        made.addMouseListener(tellTheRuler); // before the ruler's, which read what it says
        return made;
    }

    /** Where the text ends, in pixels: above the rows kept under it ({@code util/BottomRows}). */
    private int textEnd() {
        return Math.max(0, text.getClientArea().height - text.getBottomMargin());
    }

    /** The last line in view, 0-based; before {@code JFaceTextUtil.getPartialTopIndex} when none is. */
    private int lastLine() {
        return Math.min(JFaceTextUtil.getPartialBottomIndex(text), text.getLineCount() - 1);
    }

    /**
     * What the picture depends on besides the cursor and the options: each line in view with its
     * document line and where it begins, where the last one and the text end, and how many lines Neovim has.
     */
    private int[] shownLines() {
        int last = lastLine();
        return IntStream.concat(
                IntStream.rangeClosed(JFaceTextUtil.getPartialTopIndex(text), last)
                        .flatMap(line -> IntStream.of(JFaceTextUtil.widgetLine2ModelLine(viewer, line), text.getLinePixel(line))),
                IntStream.of(text.getLinePixel(last + 1), textEnd(), neovimLines())).toArray();
    }

    /**
     * @param whole false when only a part of the column is drawn, such as the strip a closing dialog
     *        uncovers: the rest still shows what was drawn before, so {@link #check} must go on comparing
     *        with that
     */
    private void paint(GC gc, boolean whole) {
        Color background = text.getBackground();
        Point size = canvas.getSize();
        gc.setBackground(background);
        gc.fillRectangle(0, 0, size.x, size.y);
        int cursor = cursorLine();
        if (whole) {
            drawnCursorLine = cursor;
            drawnLines = shownLines();
        }
        gc.setFont(text.getFont());
        int space = gc.textExtent("0").x;
        // Nothing beside the rows kept under the text, the status line's and the command line's
        // (#textEnd): they cover the lines there, the last one often by half.
        int end = textEnd();
        gc.setClipping(0, 0, size.x, end);
        int last = lastLine();
        for (int line = JFaceTextUtil.getPartialTopIndex(text); line <= last; line++) {
            int top = text.getLinePixel(line);
            if (top >= end) {
                return;
            }
            int distance = line - cursor;
            LineNumbers.Look look = numbers.look(looks, distance);
            gc.setFont(fonts.of(text.getFont(), look.bold(), look.italic()));
            gc.setForeground(color(look.foreground(), numbers.standsOut(distance) ? text.getForeground() : eclipseColor));
            gc.setBackground(color(look.background(), background));
            if (look.background() != GridEvent.NO_COLOR) {
                gc.fillRectangle(0, top, size.x, text.getLinePixel(line + 1) - top); // all rows of a wrapped line
            }
            String label = label(line, distance);
            int x = numbers.atLeft(distance) ? 0 : size.x - space - gc.textExtent(label).x;
            gc.drawString(label, x, top + baselineShift(gc, line), true);
        }
    }

    /** How far below the line's top the number starts, so that it stands on the text's baseline. */
    private int baselineShift(GC gc, int line) {
        FontMetrics metrics = gc.getFontMetrics();
        int shift = text.getBaseline(text.getOffsetAtLine(line)) - metrics.getAscent() - metrics.getLeading();
        return Math.max(0, shift) + text.getLineVerticalIndent(line); // room kept above a line, as code minings do
    }

    private static Color color(int rgb, Color unset) {
        return rgb == GridEvent.NO_COLOR ? unset : GridCanvas.color(rgb);
    }

    /**
     * What stands beside line {@code line} of the widget, 0-based. {@code ""} for the empty line Eclipse
     * shows after a file's final newline: Neovim has no line there, and {@code j} does not reach it.
     */
    String labelAt(int line) {
        return label(line, line - cursorLine());
    }

    /** {@link #labelAt} for a known distance: a paint asks for the cursor's line once, not for every line. */
    private String label(int line, int distance) {
        int documentLine = JFaceTextUtil.widgetLine2ModelLine(viewer, line);
        return documentLine < 0 || documentLine >= neovimLines() ? "" : numbers.label(documentLine + 1, distance);
    }

    /**
     * The widget's line with Neovim's cursor: the caret's, but in a visual selection the line Neovim
     * reported. An Eclipse selection ends after its last character, so with {@code v$}, which takes the
     * line break, the caret stands at the start of the next line. That cannot be told from the widget: with
     * {@code V} on an empty line the caret stands at a line's start too, and is on the cursor's line.
     *
     * <p>In a closed fold Neovim puts the visual cursor on the fold's last line, which the widget does not
     * have: the fold's one line is the nearest shown above it. With the caret at the selection's start it
     * stands on that line already.
     */
    private int cursorLine() {
        int reported = visualCursorLine.getAsInt();
        if (reported > 0 && text.getSelectionCount() > 0) {
            boolean caretAtEnd = text.getCaretOffset() == text.getSelection().y;
            for (int documentLine = reported - 1; documentLine >= 0; documentLine--) {
                int line = JFaceTextUtil.modelLineToWidgetLine(viewer, documentLine);
                if (line >= 0) {
                    return line;
                }
                if (!caretAtEnd) {
                    break; // the caret's line
                }
            }
        }
        return text.getLineAtOffset(Math.min(text.getCaretOffset(), text.getCharCount()));
    }

    /**
     * Whether this is the ruler's last column. One added later can come after it: Eclipse adds its folding
     * column at the end, and places its line numbers and Quick Diff by the columns it knows, which ours is
     * not. Example: {@code :set rnu}, then folding turned on. Every column added makes the text narrower, so
     * {@link #textResizeListener} has this checked whatever added it.
     */
    boolean isBesideTheText() {
        if (ruler == null) {
            return true; // not in a ruler yet, so nothing is in between
        }
        IVerticalRulerColumn last = null;
        for (Iterator<IVerticalRulerColumn> columns = ruler.getDecoratorIterator(); columns.hasNext();) {
            last = columns.next();
        }
        return last == this;
    }

    private int neovimLines() {
        return viewer.getDocument() == null ? 1 : FinalNewlines.neovimLineCount(viewer.getDocument());
    }

    /** The width the numbers need now; remembers what it was measured for ({@link #cells}). */
    private int measureWidth() {
        cells = numbers.cells(neovimLines());
        GC gc = new GC(text);
        try {
            gc.setFont(text.getFont());
            return gc.textExtent("0".repeat(cells)).x;
        } finally {
            gc.dispose();
        }
    }

    /** Draws the numbers again, after laying the ruler out again if they need another width. */
    private void fitWidth() {
        int fitting = measureWidth();
        if (fitting != width) {
            width = fitting;
            if (ruler != null) {
                ruler.relayout();
            }
        }
        redraw();
    }

    @Override
    public void redraw() {
        if (canvas != null && !canvas.isDisposed()) {
            canvas.redraw();
        }
    }

    @Override
    public int getWidth() {
        return width;
    }

    @Override
    public Control getControl() {
        return canvas;
    }

    /** The editor's font changed (the preferences, a zoom): the numbers are drawn in the text's own. */
    @Override
    public void setFont(Font font) {
        fitWidth();
    }

    @Override
    public void setModel(IAnnotationModel model) {
        // Numbers, no annotations.
    }
}
