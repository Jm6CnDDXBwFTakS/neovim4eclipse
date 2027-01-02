// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.jface.preference.PreferenceStore;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.AnnotationModel;
import org.eclipse.jface.text.source.CompositeRuler;
import org.eclipse.jface.text.source.LineNumberRulerColumn;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.jface.text.source.projection.ProjectionViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.UiExecutor;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.EventLoop;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers.Look;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineNumbers.Looks;

/**
 * {@link LineNumberColumns} and its {@link LineNumberColumn}s on real viewers with a ruler, without
 * Neovim: which editor has a column, what it says beside each line, and that it leaves nothing
 * behind. The labels' rules are {@code LineNumbersTest}'s; a real Neovim and a real workbench,
 * {@code LineNumbersEndToEndTest}'s.
 */
class LineNumberColumnsTest {

    private static final int LINES = 120;
    private static final int WINDOW = 1000;
    private static final int OTHER_WINDOW = 1001;
    /** Any names: the class is told which preferences they are. */
    private static final String ECLIPSE_NUMBERS = "eclipseNumbers";
    private static final String ECLIPSE_COLOR = "eclipseColor";

    private final PreferenceStore preferences = new PreferenceStore();
    private final LineNumberColumns columns = new LineNumberColumns(UiExecutor.IMMEDIATE, ECLIPSE_NUMBERS, ECLIPSE_COLOR);
    private final FakeSource source = new FakeSource();
    private Shell shell;
    private ProjectionViewer viewer;
    private ProjectionViewer otherViewer;
    private StyledText text;

    @BeforeEach
    void open() {
        shell = new Shell(Display.getDefault());
        shell.setLayout(new FillLayout());
        viewer = newViewer();
        otherViewer = newViewer();
        text = viewer.getTextWidget();
        shell.setSize(900, 400);
        shell.open();
        shell.layout(true, true);
    }

    @AfterEach
    void close() {
        shell.dispose();
    }

    private ProjectionViewer newViewer() {
        ProjectionViewer made = new ProjectionViewer(shell, new CompositeRuler(), null, false, SWT.V_SCROLL | SWT.MULTI);
        made.setDocument(new Document(IntStream.rangeClosed(1, LINES).mapToObj(n -> "line " + n)
                .collect(Collectors.joining("\n"))), new AnnotationModel());
        made.enableProjection();
        return made;
    }

    /** The session's answer, set by a test. */
    private static final class FakeSource implements LineNumberColumns.Source {
        final List<Consumer<Void>> listeners = new CopyOnWriteArrayList<>();
        final Map<Integer, LineNumbers> windows = new HashMap<>();
        Looks looks = Looks.PLAIN;

        /** Neovim's {@code 'number'} and {@code 'relativenumber'} of {@code window}. */
        void set(int window, boolean number, boolean relative) {
            windows.put(window, new LineNumbers(window, number, relative, 4, false));
            changed();
        }

        void changed() {
            listeners.forEach(l -> l.accept(null));
        }

        @Override public void addLineNumbersListener(Consumer<Void> l) { listeners.add(l); }
        @Override public void removeLineNumbersListener(Consumer<Void> l) { listeners.remove(l); }
        @Override public LineNumbers.State lineNumbers() { return new LineNumbers.State(windows, looks); }
    }

    private void follow() {
        columns.follow(viewer, () -> WINDOW, source, preferences);
    }

    /** What stands beside the widget's first {@code count} lines. */
    private List<String> labels(int count) {
        LineNumberColumn column = columns.columnOf(text);
        assertNotNull(column, "the editor has a column");
        return IntStream.range(0, count).mapToObj(column::labelAt).toList();
    }

    private void caretOnLine(int line1) {
        text.setCaretOffset(text.getOffsetAtLine(line1 - 1));
    }

    @Test
    void theColumnComesAndGoesWithTheOptions() {
        follow();
        assertNull(columns.columnOf(text), "Neovim's default: no numbers");
        source.set(WINDOW, true, false);
        caretOnLine(3);
        assertEquals(List.of("1", "2", "3", "4"), labels(4));
        Control canvas = columns.columnOf(text).getControl();
        source.set(WINDOW, true, true);
        assertEquals(List.of("2", "1", "3", "1"), labels(4));
        source.set(WINDOW, false, true);
        assertEquals(List.of("2", "1", "0", "1"), labels(4));
        assertSame(canvas, columns.columnOf(text).getControl(), "the same column throughout");
        source.set(WINDOW, false, false);
        assertNull(columns.columnOf(text));
        assertTrue(canvas.isDisposed());
    }

    @Test
    void theDistancesFollowTheCaret() {
        follow();
        source.set(WINDOW, false, true);
        caretOnLine(1);
        assertEquals(List.of("0", "1", "2"), labels(3));
        caretOnLine(3);
        assertEquals(List.of("2", "1", "0"), labels(3));
    }

    /**
     * In a visual selection Neovim's line counts: with {@code v$} on line 2 and with {@code V} on an
     * empty line 3 the caret is at the start of line 3.
     */
    @Test
    void inAVisualSelectionNeovimsCursorLineCounts() {
        follow();
        source.set(WINDOW, false, true);
        text.setSelection(text.getOffsetAtLine(0), text.getOffsetAtLine(2));
        columns.visualCursor(text, 2);
        assertEquals(List.of("1", "0", "1"), labels(3), "v$");
        columns.visualCursor(text, 3);
        assertEquals(List.of("2", "1", "0"), labels(3), "V");
        columns.visualCursor(text, 0);
        assertEquals(List.of("2", "1", "0"), labels(3), "a selection of Eclipse's: the caret's line");
        columns.visualCursor(text, 1);
        text.setSelection(text.getOffsetAtLine(2));
        assertEquals(List.of("2", "1", "0"), labels(3), "no selection: the caret's line");
    }

    /** As {@code 3j} counts: the lines closed in a fold are one. */
    @Test
    void aClosedFoldIsOneLine() throws Exception {
        follow();
        source.set(WINDOW, true, true);
        closeLines2To10();
        caretOnLine(4); // the widget's fourth: 1, 2 (to 10), 11, 12
        assertEquals(List.of("3", "2", "1", "12", "1"), labels(5));
        source.set(WINDOW, true, false);
        assertEquals(List.of("1", "2", "11", "12", "13"), labels(5));
    }

    private void closeLines2To10() throws BadLocationException {
        ProjectionAnnotation fold = new ProjectionAnnotation();
        int start = viewer.getDocument().getLineOffset(1);
        viewer.getProjectionAnnotationModel().addAnnotation(fold,
                new Position(start, viewer.getDocument().getLineOffset(10) - start));
        viewer.getProjectionAnnotationModel().collapse(fold);
    }

    /**
     * Lines added or removed inside a closed fold change no text on screen, only the numbers below it:
     * Organize Imports with the imports folded.
     */
    @Test
    void aChangeInsideAClosedFoldIsSeen() throws Exception {
        follow();
        source.set(WINDOW, true, false);
        closeLines2To10();
        IDocument document = viewer.getDocument();
        int inside = document.getLineOffset(4);
        drawnAgainAfter(() -> replace(document, inside, 0, "new\nnew\n"));
        assertEquals(List.of("1", "2", "13"), labels(3));
        drawnAgainAfter(() -> replace(document, inside, "new\n".length(), ""));
        assertEquals(List.of("1", "2", "12"), labels(3));
        LineNumberColumn column = columns.columnOf(text);
        int narrow = column.getWidth();
        drawnAgainAfter(() -> replace(document, inside, 0, "new\n".repeat(1000)));
        EventLoop.until("room for four digits", () -> column.getWidth() > narrow
                && column.getControl().getSize().x == column.getWidth());
    }

    /** The viewer got another document (a file reopened in place): that one counts then, and the old one not. */
    @Test
    void anotherDocumentIsFollowed() throws Exception {
        follow();
        source.set(WINDOW, true, false);
        CountingDocument first = new CountingDocument();
        viewer.setDocument(first, new AnnotationModel());
        assertEquals(1, first.ours());
        viewer.setDocument(new Document(IntStream.rangeClosed(1, LINES).mapToObj(n -> "other " + n)
                .collect(Collectors.joining("\n"))), new AnnotationModel());
        assertEquals(0, first.ours());
        closeLines2To10();
        IDocument document = viewer.getDocument();
        int inside = document.getLineOffset(4);
        drawnAgainAfter(() -> replace(document, inside, 0, "new\n"));
        assertEquals(List.of("1", "2", "12"), labels(3));
        CountingDocument last = new CountingDocument();
        viewer.setDocument(last, new AnnotationModel());
        source.set(WINDOW, false, false);
        assertEquals(0, last.ours(), "the column gone");
    }

    /** A document that counts the columns' listeners on it. */
    private static final class CountingDocument extends Document {
        private int ours;

        @Override
        public void addDocumentListener(IDocumentListener listener) {
            super.addDocumentListener(listener);
            ours += isOurs(listener) ? 1 : 0;
        }

        @Override
        public void removeDocumentListener(IDocumentListener listener) {
            super.removeDocumentListener(listener);
            ours -= isOurs(listener) ? 1 : 0;
        }

        private static boolean isOurs(IDocumentListener listener) {
            return listener.getClass().getName().startsWith(LineNumberColumn.class.getName());
        }

        int ours() {
            return ours;
        }
    }

    private static void replace(IDocument document, int offset, int length, String with) {
        try {
            document.replace(offset, length, with);
        } catch (BadLocationException e) {
            throw new AssertionError(e);
        }
    }

    /** With Eclipse's numbers on, only the distances are added, and Eclipse's column is left alone. */
    @Test
    void besideEclipsesNumbers() {
        LineNumberRulerColumn eclipses = new LineNumberRulerColumn();
        viewer.addVerticalRulerColumn(eclipses);
        preferences.setValue(ECLIPSE_NUMBERS, true);
        follow();
        source.set(WINDOW, true, false);
        assertNull(columns.columnOf(text), "'number': they are there already");
        source.set(WINDOW, true, true);
        caretOnLine(2);
        assertEquals(List.of("1", "0", "1"), labels(3));
        preferences.setValue(ECLIPSE_NUMBERS, false);
        assertEquals(List.of("1", "2", "1"), labels(3));
        source.set(WINDOW, false, false);
        assertFalse(eclipses.getControl().isDisposed(), "Eclipse's column is Eclipse's");
        assertFalse(preferences.getBoolean(ECLIPSE_NUMBERS));
    }

    /**
     * Whatever column joins the ruler later, ours stays the one beside the text: the viewer adds a column at
     * the ruler's end, as folding's when it is turned on. The cursor's line of a visual selection, which
     * Neovim does not say again, survives the move.
     */
    @Test
    void aColumnAddedLaterDoesNotComeInBetween() {
        follow();
        source.set(WINDOW, false, true);
        text.setSelection(text.getOffsetAtLine(0), text.getOffsetAtLine(2));
        columns.visualCursor(text, 2);
        for (int added = 1; added <= 2; added++) {
            LineNumberColumn before = columns.columnOf(text);
            LineNumberRulerColumn later = new LineNumberRulerColumn();
            viewer.addVerticalRulerColumn(later);
            EventLoop.until("ours the last again", () -> columns.columnOf(text) != before && oursIsLast());
            assertTrue(before.getControl().isDisposed(), "one column of ours, not two");
            assertFalse(later.getControl().isDisposed(), "the other one is not ours to remove");
            assertEquals(List.of("1", "0", "1"), labels(3));
        }
    }

    /** Whether no other column of the ruler stands between ours and the text. */
    private boolean oursIsLast() {
        Control ours = columns.columnOf(text).getControl();
        return Arrays.stream(ours.getParent().getChildren()).noneMatch(c -> c.getLocation().x > ours.getLocation().x);
    }

    /** Each editor as its own window says; one in the background keeps its column. */
    @Test
    void eachEditorHasItsWindowsOptions() {
        follow();
        columns.follow(otherViewer, () -> OTHER_WINDOW, source, preferences);
        source.set(WINDOW, false, true);
        assertNotNull(columns.columnOf(text));
        assertNull(columns.columnOf(otherViewer.getTextWidget()));
        source.set(OTHER_WINDOW, true, false);
        assertNotNull(columns.columnOf(text));
        assertNotNull(columns.columnOf(otherViewer.getTextWidget()));
    }

    /** {@code Ctrl-O} into another file takes the window along: the editor left shows what it had. */
    @Test
    void anEditorWithoutAWindowForAMomentKeepsItsColumn() {
        int[] id = { WINDOW };
        columns.follow(viewer, () -> id[0], source, preferences);
        source.set(WINDOW, true, true);
        LineNumberColumn column = columns.columnOf(text);
        id[0] = StatusRows.NO_WINDOW;
        source.changed();
        assertSame(column, columns.columnOf(text));
        preferences.setValue(ECLIPSE_NUMBERS, true);
        assertEquals("0", column.labelAt(0), "Eclipse's preference still counts");
        id[0] = OTHER_WINDOW; // its next window, whose options are not here yet
        source.changed();
        assertSame(column, columns.columnOf(text));
        source.set(OTHER_WINDOW, false, false);
        assertNull(columns.columnOf(text));
    }

    /** The options can come before the editor knows its window's id: then the next call decides. */
    @Test
    void theWindowsIdMayComeAfterItsOptions() {
        int[] id = { StatusRows.NO_WINDOW };
        columns.follow(viewer, () -> id[0], source, preferences);
        source.set(WINDOW, true, false);
        assertNull(columns.columnOf(text));
        id[0] = WINDOW;
        source.changed();
        assertNotNull(columns.columnOf(text));
    }

    /** Neovim has no line after the final newline, where Eclipse shows an empty one. */
    @Test
    void theEmptyLineAfterTheFinalNewlineHasNoNumber() {
        follow();
        source.set(WINDOW, true, true);
        viewer.getDocument().set("a\nb\n");
        assertEquals(List.of("1", "1", ""), labels(3));
        viewer.getDocument().set("");
        assertEquals(List.of("1"), labels(1), "an empty file has its one line in Neovim too");
    }

    @Test
    void aLongerFileNeedsAWiderColumn() {
        follow();
        source.set(WINDOW, true, false);
        LineNumberColumn column = columns.columnOf(text);
        int narrow = column.getWidth();
        assertEquals(narrow, column.getControl().getSize().x);
        viewer.getDocument().set("x\n".repeat(1500));
        assertTrue(column.getWidth() > narrow, column.getWidth() + " for four digits, " + narrow + " for three");
        assertEquals(column.getWidth(), column.getControl().getSize().x, "and it is laid out so");
        viewer.getDocument().set("x\n");
        assertEquals(narrow, column.getWidth());
    }

    /** A zoom: JFace gives the ruler the font, which gives it to its columns. */
    @Test
    void aLargerFontNeedsAWiderColumn() {
        follow();
        source.set(WINDOW, true, false);
        LineNumberColumn column = columns.columnOf(text);
        int before = column.getWidth();
        FontData data = text.getFont().getFontData()[0];
        Font larger = new Font(text.getDisplay(), data.getName(), data.getHeight() * 2, data.getStyle());
        try {
            text.setFont(larger);
            column.setFont(larger);
            assertTrue(column.getWidth() > before, column.getWidth() + " after " + before);
            assertEquals(column.getWidth(), column.getControl().getSize().x);
        } finally {
            shell.dispose();
            larger.dispose();
        }
    }

    /** The column as its paint listener draws it. */
    private ImageData painted() {
        Control canvas = columns.columnOf(text).getControl();
        Point size = canvas.getSize();
        Image image = new Image(canvas.getDisplay(), size.x, size.y);
        GC gc = new GC(image);
        try {
            Event paint = new Event();
            paint.gc = gc;
            canvas.notifyListeners(SWT.Paint, paint);
            return image.getImageData(100); // one pixel per point
        } finally {
            gc.dispose();
            image.dispose();
        }
    }

    /** The colors of the rows {@code top} to {@code bottom} (exclusive). */
    private static List<RGB> colors(ImageData image, int top, int bottom) {
        return IntStream.range(Math.max(0, top), Math.min(bottom, image.height)).boxed()
                .flatMap(y -> IntStream.range(0, image.width).mapToObj(x -> image.palette.getRGB(image.getPixel(x, y))))
                .distinct().toList();
    }

    /** Whether {@code channel} is the one color in {@code colors}, and is there: {@code (r, 0, 0)} on black. */
    private static boolean isOnly(List<RGB> colors, ToIntFunction<RGB> channel) {
        return colors.stream().anyMatch(c -> channel.applyAsInt(c) > 0)
                && colors.stream().allMatch(c -> c.red + c.green + c.blue == channel.applyAsInt(c));
    }

    /** No numbers beside the status line and the command line, which cover the text's last lines. */
    @Test
    void nothingIsDrawnBesideTheRowsUnderTheText() {
        follow();
        source.set(WINDOW, true, false);
        int line = text.getLineHeight();
        int end = text.getClientArea().height;
        List<RGB> background = List.of(text.getBackground().getRGB());
        assertFalse(colors(painted(), end - 2 * line, end).equals(background), "the last lines have numbers");
        int covered = end - 3 * line - line / 2; // a line half shown above them
        text.setBottomMargin(end - covered);
        assertEquals(background, colors(painted(), covered, end));
        assertFalse(colors(painted(), covered - line, covered).equals(background), "the last line that shows");
        assertFalse(colors(painted(), 0, covered).equals(background));
    }

    /** The colors Neovim sends; a group's background fills the line's height. */
    @Test
    void theNumbersHaveTheGroupsColors() {
        follow();
        Look plain = Look.PLAIN;
        source.looks = new Looks(new Look(-1, 0x00FF00, true, true), plain, new Look(-1, 0x0000FF, false, false), plain);
        source.set(WINDOW, false, true);
        caretOnLine(2);
        ImageData image = painted();
        int line = text.getLineHeight();
        int right = image.width - 1;
        assertEquals(text.getBackground().getRGB(), image.palette.getRGB(image.getPixel(right, line / 2)), "above");
        assertEquals(new RGB(0, 255, 0), image.palette.getRGB(image.getPixel(right, line + line / 2)), "the cursor's");
        assertEquals(new RGB(0, 0, 255), image.palette.getRGB(image.getPixel(right, 2 * line + line / 2)), "below");
    }

    /**
     * A group without a color: Eclipse's for line numbers, and the text's for {@code CursorLineNr}. The
     * strongest color in a line is its glyphs', whose edges are blended with the background.
     */
    @Test
    void withoutAColorTheNumbersHaveEclipses() {
        preferences.setValue(ECLIPSE_COLOR, "255,0,0");
        text.setForeground(new Color(0, 0, 255));
        text.setBackground(new Color(0, 0, 0));
        follow();
        source.windows.put(WINDOW, new LineNumbers(WINDOW, true, false, 4, true));
        source.changed();
        caretOnLine(2);
        int line = text.getLineHeight();
        assertTrue(isOnly(colors(painted(), 0, line), c -> c.red), "Eclipse's: " + colors(painted(), 0, line));
        assertTrue(isOnly(colors(painted(), line, 2 * line), c -> c.blue), "the text's: " + colors(painted(), line, 2 * line));
        preferences.setValue(ECLIPSE_COLOR, "0,255,0"); // another theme
        assertTrue(isOnly(colors(painted(), 0, line), c -> c.green), "the new one: " + colors(painted(), 0, line));
    }

    /** The labels above are worked out when asked; here, that a moved cursor or a scroll draws them again. */
    @Test
    void aMovedCursorAndAScrollDrawThemAgain() {
        follow();
        source.set(WINDOW, false, true);
        drawnAgainAfter(() -> caretOnLine(3));
        drawnAgainAfter(() -> text.setTopIndex(20));
        text.setSelection(text.getOffsetAtLine(20), text.getOffsetAtLine(22));
        drawnAgainAfter(() -> columns.visualCursor(text, 22));
        // The widget tells of the move while the selection, and with it the line above, still stands. Out
        // of view, as the text drawn again without the selection would have the numbers checked anyway.
        text.setTopIndex(40);
        drawnAgainAfter(() -> text.setCaretOffset(text.getOffsetAtLine(25)));
    }

    /**
     * A dialog over the numbers closes and the cursor moves: the uncovered strip is drawn first, with the
     * new distances, and the rows outside it must still follow.
     */
    @Test
    void aStripDrawnAloneDoesNotCountAsTheWhole() {
        follow();
        source.set(WINDOW, false, true);
        drawnAgainAfter(() -> caretOnLine(3)); // at rest, and drawn as a whole
        Control canvas = columns.columnOf(text).getControl();
        boolean[] whole = { false };
        caretOnLine(6);
        GC gc = new GC(canvas);
        try {
            Event strip = new Event(); // sent by hand: when the system paints one is up to it
            strip.gc = gc;
            strip.width = 5;
            strip.height = 5;
            canvas.notifyListeners(SWT.Paint, strip);
        } finally {
            gc.dispose();
        }
        canvas.addListener(SWT.Paint, e -> whole[0] |= e.height >= canvas.getSize().y);
        EventLoop.until("all the numbers drawn", () -> whole[0]);
    }

    /** {@code :set ch=3}, {@code :set ls=0}: more or fewer rows under the text, and nothing else changes. */
    @Test
    void otherRowsUnderTheTextAreSeen() {
        follow();
        source.set(WINDOW, true, false);
        drawnAgainAfter(() -> text.setBottomMargin(3 * text.getLineHeight()));
        drawnAgainAfter(() -> text.setBottomMargin(0));
    }

    /** Lines that move while the text, the caret and the scroll position stay: a code mining's row. */
    @Test
    void linesThatMovedAreNumberedWhereTheyAre() {
        follow();
        source.set(WINDOW, true, false);
        int line = text.getLineHeight();
        drawnAgainAfter(() -> text.setLineVerticalIndent(1, line));
        List<RGB> background = List.of(text.getBackground().getRGB());
        assertEquals(background, colors(painted(), line, 2 * line), "the row above line 2");
        assertFalse(colors(painted(), 2 * line, 3 * line).equals(background), "line 2");
    }

    /**
     * Runs {@code change} with the window at rest, and waits until the numbers are drawn again by
     * themselves. Without a caret: on Linux each blink of it draws the text again, which would hide a
     * change nothing else tells of (an editor without the focus has no blink).
     */
    private void drawnAgainAfter(Runnable change) {
        text.setCaret(null);
        // Earlier paints, the opened window's and the last step's, are over: one still to come would pass for the change's.
        for (Control control : List.of(text, columns.columnOf(text).getControl())) {
            boolean[] drawn = { false };
            control.addListener(SWT.Paint, e -> drawn[0] = true);
            control.redraw();
            EventLoop.until("drawn: " + control, () -> drawn[0]);
            while (shell.getDisplay().readAndDispatch()) { // and what they queued
            }
        }
        boolean[] drawnAgain = { false };
        columns.columnOf(text).getControl().addListener(SWT.Paint, e -> drawnAgain[0] = true);
        change.run();
        EventLoop.until("the numbers drawn again", () -> drawnAgain[0]);
    }

    /** The ruler's double-click action and menu ask it for the line last clicked. */
    @Test
    void aClickTellsTheRulerItsLine() {
        CompositeRuler ruler = new CompositeRuler();
        ProjectionViewer clicked = new ProjectionViewer(shell, ruler, null, false, SWT.V_SCROLL | SWT.MULTI);
        clicked.setDocument(new Document("a\nb\nc\nd"), new AnnotationModel());
        columns.follow(clicked, () -> WINDOW, source, preferences);
        source.set(WINDOW, true, false);
        shell.layout(true, true);
        int[] lines = { -1, 0 };
        ruler.getControl().addMouseListener(new MouseAdapter() { // as an editor's ruler actions
            @Override
            public void mouseDoubleClick(MouseEvent e) {
                lines[0] = ruler.getLineOfLastMouseButtonActivity();
            }

            @Override
            public void mouseDown(MouseEvent e) {
                lines[1]++;
            }
        });
        StyledText beside = clicked.getTextWidget();
        Control canvas = columns.columnOf(beside).getControl();
        for (int type : new int[] { SWT.MouseDown, SWT.MouseUp, SWT.MouseDoubleClick }) {
            Event click = new Event();
            click.button = 1;
            click.x = 2;
            click.y = beside.getLinePixel(2) + 1;
            canvas.notifyListeners(type, click);
            assertEquals(2, ruler.getLineOfLastMouseButtonActivity());
        }
        assertEquals(2, lines[0]);
        assertEquals(0, lines[1], "a single click is not the editor's, as beside Eclipse's numbers");
    }

    @Test
    void releasedEditorsAndNeovimsLeaveNothing() {
        follow();
        columns.follow(otherViewer, () -> OTHER_WINDOW, source, preferences);
        source.set(WINDOW, true, false);
        source.set(OTHER_WINDOW, true, false);
        columns.release(text);
        assertEquals(1, columns.size());
        assertEquals(1, source.listeners.size());
        follow();
        assertNotNull(columns.columnOf(text), "attached again");
        columns.release(new FakeSource());
        assertEquals(2, columns.size(), "another Neovim's end is not this one's");
        columns.release(source);
        assertEquals(0, columns.size());
        assertEquals(List.of(), source.listeners);
        source.changed();
        preferences.setValue(ECLIPSE_NUMBERS, true);
        assertNull(columns.columnOf(text));
    }

    /** A restarted Neovim: its first editor is asked about alone, the others' window ids are the old one's. */
    @Test
    void anotherNeovimStartsAnew() {
        follow();
        columns.follow(otherViewer, () -> OTHER_WINDOW, source, preferences);
        source.set(OTHER_WINDOW, true, false);
        FakeSource restarted = new FakeSource();
        restarted.set(OTHER_WINDOW, true, false);
        columns.follow(viewer, () -> WINDOW, restarted, preferences);
        assertEquals(1, columns.size());
        assertEquals(List.of(), source.listeners);
        assertNull(columns.columnOf(otherViewer.getTextWidget()));
    }

    @Test
    void aClosedEditorIsForgotten() {
        follow();
        source.set(WINDOW, true, false);
        viewer.getControl().dispose();
        assertEquals(0, columns.size());
        source.set(WINDOW, true, true); // no editor left to ask: nothing fails
    }
}
