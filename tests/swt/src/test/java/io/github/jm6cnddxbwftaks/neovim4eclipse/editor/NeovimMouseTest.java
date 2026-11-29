// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.text.Document;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.MouseInput;

/**
 * The left mouse button handed to Neovim, on a real {@link StyledText}: which events become
 * {@link MouseInput}s, at which document position, and that the widget then does not act on them
 * itself. Neovim is a list that records the events; what Neovim does with them is tested in
 * {@code NeovimSessionIntegrationTest}.
 */
class NeovimMouseTest {

    private Shell shell;
    private StyledText widget;
    private final Document document = new Document("alpha beta\n\nlast line");
    private final List<String> sent = new ArrayList<>();
    private boolean forward = true;
    private int presses;
    /** What reached the widget's own mouse listeners (they come after the filter). */
    private final List<Integer> widgetSaw = new ArrayList<>();
    private NeovimMouse mouse;
    /** Presses left to Eclipse, where a plug-in's float with the keyboard closes. */
    private int eclipsePresses;

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        shell.setSize(400, 300);
        widget = new StyledText(shell, SWT.MULTI);
        widget.setBounds(0, 0, 400, 300);
        widget.setText(document.get());
        shell.open();
        for (int type : new int[] { SWT.MouseDown, SWT.MouseMove, SWT.MouseUp, SWT.MouseDoubleClick }) {
            widget.addListener(type, e -> widgetSaw.add(e.type));
        }
        mouse = new NeovimMouse(widget, offset -> offset, () -> document, () -> forward,
                e -> sent.add(e.action().luaName() + " " + e.line1() + ":" + e.col0() + e.modifiers()), () -> presses++,
                () -> eclipsePresses++);
    }

    @AfterEach
    void dispose() {
        mouse.dispose();
        shell.dispose();
    }

    /** A point on the character at document {@code offset} (its left half). */
    private Point on(int offset) {
        Point p = widget.getLocationAtOffset(offset);
        return new Point(p.x + 1, p.y + widget.getLineHeight() / 2);
    }

    private void event(int type, Point at, int button, int stateMask) {
        Event e = new Event();
        e.x = at.x;
        e.y = at.y;
        e.button = button;
        e.stateMask = stateMask;
        e.count = 1;
        widget.notifyListeners(type, e);
    }

    @Test
    void aClickGoesToNeovimAndNotToTheWidget() {
        event(SWT.MouseDown, on(6), 1, 0); // the b of beta
        event(SWT.MouseUp, on(6), 1, SWT.BUTTON1);

        assertEquals(List.of("press 1:6", "release 1:6"), sent);
        assertEquals(List.of(), widgetSaw, "the widget neither moves its caret nor selects");
        assertEquals(1, presses);
    }

    @Test
    void aDragSendsEachNewCharacterOnce() {
        event(SWT.MouseDown, on(0), 1, 0);
        event(SWT.MouseMove, on(1), 0, SWT.BUTTON1);
        event(SWT.MouseMove, on(1), 0, SWT.BUTTON1); // still on the l
        event(SWT.MouseMove, on(13), 0, SWT.BUTTON1); // line 3, "last line": the s
        event(SWT.MouseUp, on(13), 1, SWT.BUTTON1);

        assertEquals(List.of("press 1:0", "drag 1:1", "drag 3:1", "release 3:1"), sent);
    }

    /** A float closed under a press can lose its release: a hover must not become a drag. */
    @Test
    void aPressWhoseReleaseWasLostDoesNotDragOnAHover() {
        event(SWT.MouseDown, on(0), 1, 0);
        event(SWT.MouseMove, on(3), 0, 0);
        event(SWT.MouseMove, on(5), 0, 0);

        assertEquals(List.of("press 1:0"), sent);
        assertEquals(List.of(SWT.MouseMove, SWT.MouseMove), widgetSaw, "hovers are the widget's again");
    }

    /** The left button on a float that lets it through acts on the text at that point. */
    @Test
    void theLeftButtonThroughAFloatActsOnTheTextBelow() {
        Point from = on(6);
        Point to = on(13);
        mouse.fromFloat("press", "", from.x, from.y);
        mouse.fromFloat("drag", "", to.x, to.y);
        mouse.fromFloat("release", "S", to.x, to.y);

        assertEquals(List.of("press 1:6", "drag 3:1", "release 3:1S"), sent);
        assertEquals(1, presses);
    }

    @Test
    void shiftAndAltAreSentAsNeovimsModifiers() {
        event(SWT.MouseDown, on(2), 1, SWT.SHIFT);
        event(SWT.MouseUp, on(2), 1, SWT.SHIFT | SWT.ALT);

        assertEquals(List.of("press 1:2S", "release 1:2SA"), sent);
    }

    /** Ctrl+click (Cmd+click on macOS) is Eclipse's hyperlink; the right and middle buttons are Eclipse's too. */
    @Test
    void hyperlinkClicksAndOtherButtonsStayEclipses() {
        event(SWT.MouseDown, on(2), 1, SWT.MOD1);
        event(SWT.MouseUp, on(2), 1, SWT.MOD1);
        event(SWT.MouseDown, on(2), 3, 0);
        event(SWT.MouseDown, on(2), 2, 0);

        assertEquals(List.of(), sent);
        assertTrue(widgetSaw.contains(SWT.MouseDown));
        assertEquals(3, eclipsePresses, "each of them closes a float that has the keyboard");
    }

    /** A plain left click Neovim does not take now (Ex mode, an insert Eclipse types) closes no float. */
    @Test
    void aPlainLeftClickLeftToTheWidgetIsNoPressForEclipsesMenus() {
        forward = false;
        event(SWT.MouseDown, on(2), 1, 0);

        assertEquals(List.of(), sent);
        assertEquals(0, eclipsePresses);
    }

    @Test
    void movesWithoutAButtonStayEclipses() {
        event(SWT.MouseMove, on(3), 0, 0); // a hover

        assertEquals(List.of(), sent);
        assertEquals(List.of(SWT.MouseMove), widgetSaw);
    }

    /** Insert mode or Eclipse mode: the editor handles the mouse as without Neovim. */
    @Test
    void whenNeovimDoesNotHandleTheMouseTheWidgetDoes() {
        forward = false;
        event(SWT.MouseDown, on(2), 1, 0);
        event(SWT.MouseUp, on(2), 1, SWT.BUTTON1);

        assertEquals(List.of(), sent);
        assertEquals(List.of(SWT.MouseDown, SWT.MouseUp), widgetSaw);
    }

    @Test
    void theDoubleClickEventIsSwallowedTooNeovimCountsThePresses() {
        event(SWT.MouseDoubleClick, on(2), 1, 0);

        assertEquals(List.of(), widgetSaw);
    }

    // ---- the character under the pointer ----

    @Test
    void theRightHalfOfACharacterIsStillThatCharacter() {
        Point a = widget.getLocationAtOffset(0);
        Point l = widget.getLocationAtOffset(1);
        int rightHalf = l.x - 1;
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, rightHalf, a.y + 1));
    }

    @Test
    void theRightHalfOfAnEmojiIsTheEmojiNotTheMiddleOfIt() {
        widget.setText("\uD83D\uDE00b"); // a grinning face (a surrogate pair), then b
        Rectangle face = widget.getTextBounds(0, 1);
        Rectangle b = widget.getTextBounds(2, 2);
        int y = face.y + 1;
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, face.x + face.width - 2, y),
                "its right edge, one pixel in");
        assertEquals(2, NeovimMouse.widgetOffsetAt(widget, b.x + 1, y), "b itself");
    }

    /**
     * Each part of a character of several code points is that character. The places come from each
     * character's drawn box (getTextBounds), not from getLocationAtOffset: on macOS that puts every
     * offset after the combining accent too far right, so its numbers would test nothing real.
     */
    @Test
    void everyPartOfACharacterOfSeveralCodePointsIsThatCharacter() {
        // e and a combining acute accent, then a flag (two regional indicators, four UTF-16 chars).
        widget.setText("e\u0301\uD83C\uDDE9\uD83C\uDDEAb");
        Rectangle e = widget.getTextBounds(0, 1);
        Rectangle flag = widget.getTextBounds(2, 5);
        Rectangle b = widget.getTextBounds(6, 6);
        int y = e.y + 1;
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, e.x, y), "the accented e, its left edge");
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, e.x + e.width - 2, y), "the accented e, its right edge");
        // Two boxes may share their edge's pixel (on macOS the e's is 0+8, the flag's 7+20, b's
        // 26+9), and either character may win it: one pixel in is a character's alone.
        assertEquals(2, NeovimMouse.widgetOffsetAt(widget, flag.x + 1, y), "the flag, its left edge");
        assertEquals(2, NeovimMouse.widgetOffsetAt(widget, flag.x + flag.width / 2, y), "the flag, its middle");
        assertEquals(2, NeovimMouse.widgetOffsetAt(widget, flag.x + flag.width - 2, y), "the flag, its right edge");
        assertEquals(6, NeovimMouse.widgetOffsetAt(widget, b.x + 1, y), "b, its left edge");
        assertEquals(7, NeovimMouse.widgetOffsetAt(widget, b.x + b.width + 5, y), "right of the text: its end");
    }

    @Test
    void aWrappedLineIsReadRowByRow() {
        widget.setWordWrap(true);
        widget.setText("aaaa bbbb cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll mmmm nnnn oooo pppp");
        int last = widget.getText().length() - 1;
        Rectangle first = widget.getTextBounds(0, 0);
        Rectangle lastChar = widget.getTextBounds(last, last);
        assertTrue(lastChar.y > first.y, "the line wraps: " + first + " " + lastChar);
        assertEquals(last, NeovimMouse.widgetOffsetAt(widget, lastChar.x + 1, lastChar.y + 1), "on the last row");
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, first.x + 1, first.y + 1), "on the first row");
        assertEquals(last, NeovimMouse.widgetOffsetAt(widget, lastChar.x + 1, lastChar.y + lastChar.height + 20),
                "below the text: its last row");
    }

    /** Beside a wrapped row, as Neovim with 'wrap' in a terminal: that row's first or last character. */
    @Test
    void besideAWrappedRowIsThatRowsFirstOrLastCharacter() {
        widget.setWordWrap(true);
        widget.setLeftMargin(10);
        String text = "aaaa bbbb cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll mmmm nnnn oooo pppp qqqq rrrr";
        widget.setText(text);
        Rectangle first = widget.getTextBounds(0, 0);
        int secondRow = 0;
        while (secondRow < text.length() - 1 && widget.getTextBounds(secondRow, secondRow).y == first.y) {
            secondRow++;
        }
        Rectangle second = widget.getTextBounds(secondRow, secondRow);
        assertTrue(second.y > first.y, "the line wraps");
        int y = second.y + 1;
        assertEquals(secondRow, NeovimMouse.widgetOffsetAt(widget, 3, y),
                "left of the second row: its first character");
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, 3, first.y + 1), "left of the first row: the line's start");
        assertEquals(secondRow - 1, NeovimMouse.widgetOffsetAt(widget, 399, first.y + 1),
                "right of the first row: its last character");
        int last = text.length() - 1;
        Rectangle lastBox = widget.getTextBounds(last, last);
        assertEquals(text.length(), NeovimMouse.widgetOffsetAt(widget, lastBox.x + lastBox.width + 5, lastBox.y + 1),
                "right of the last row: the line's end");
    }

    @Test
    void theLinesSpacingIsReadByXAlone() {
        widget.setLineSpacing(12);
        widget.setText("ab\ncd");
        Rectangle a = widget.getTextBounds(0, 0);
        Rectangle d = widget.getTextBounds(4, 4);
        int gap = widget.getLinePixel(1) - 2; // in line 0, below its characters
        int rightHalf = a.x + a.width * 3 / 4;
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, rightHalf, gap),
                "the right half of a, in the spacing: " + a);
        assertEquals(4, NeovimMouse.widgetOffsetAt(widget, d.x + 1, d.y + 1), "d itself");
    }

    /** In the spacing under a wrapped row, a point is that row's, not the next one's. */
    @Test
    void theSpacingUnderAWrappedRowIsThatRows() {
        widget.setWordWrap(true);
        widget.setLineSpacing(12);
        String text = "aaaa bbbb cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll mmmm nnnn oooo pppp qqqq rrrr";
        widget.setText(text);
        int firstY = widget.getTextBounds(0, 0).y;
        int secondRow = 0;
        while (secondRow < text.length() - 1 && widget.getTextBounds(secondRow, secondRow).y == firstY) {
            secondRow++;
        }
        assertTrue(widget.getTextBounds(secondRow, secondRow).y > firstY, "the line wraps");
        int rowLast = secondRow - 1;
        while (text.charAt(rowLast) == ' ') {
            rowLast--; // the last letter of the first row
        }
        Rectangle letter = widget.getTextBounds(rowLast, rowLast);
        int gap = widget.getTextBounds(secondRow, secondRow).y - 2; // under the first row
        assertEquals(rowLast, NeovimMouse.widgetOffsetAt(widget, letter.x + letter.width * 3 / 4, gap),
                "the right half of the first row's last letter, in the spacing under it");
        assertEquals(secondRow - 1, NeovimMouse.widgetOffsetAt(widget, 399, gap),
                "right of the first row, in the spacing under it: that row's last character");
    }

    /** Below a wrapped line's last row, in its spacing: that row, not only the line's last character. */
    @Test
    void theSpacingUnderAWrappedLinesLastRowIsThatRows() {
        widget.setWordWrap(true);
        widget.setLeftMargin(10);
        widget.setLineSpacing(12);
        String text = "aaaa bbbb cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll mmmm nnnn oooo pppp qqqq rrrr";
        widget.setText(text);
        int lastY = widget.getTextBounds(text.length() - 1, text.length() - 1).y;
        assertTrue(lastY > widget.getTextBounds(0, 0).y, "the line wraps");
        int lastRow = text.length() - 1;
        while (lastRow > 0 && widget.getTextBounds(lastRow - 1, lastRow - 1).y == lastY) {
            lastRow--;
        }
        int under = widget.getLinePixel(1) - 2; // the spacing under the last row
        assertEquals(lastRow, NeovimMouse.widgetOffsetAt(widget, 3, under),
                "left of the last row: its first character");
        assertEquals(text.length(), NeovimMouse.widgetOffsetAt(widget, 399, under), "right of it: the line's end");
    }

    /** Flags pair up from the start of their run: a long run is never read split, wherever it is clicked. */
    @Test
    void aClickInALongRunOfFlagsIsNeverInsideAFlag() {
        String flag = "\uD83C\uDDE9\uD83C\uDDEA"; // two regional indicators, four UTF-16 chars
        String text = "a" + flag.repeat(40);
        widget.setText(text);
        Rectangle all = widget.getTextBounds(0, text.length() - 1);
        int y = all.y + 1;
        for (int x = 0; x <= all.x + all.width + 5; x++) {
            int offset = NeovimMouse.widgetOffsetAt(widget, x, y);
            assertTrue(offset == 0 || (offset - 1) % 4 == 0, "x " + x + " gave " + offset);
        }
    }

    @Test
    void aDragBelowWhatTheWidgetShowsKeepsTheColumn() {
        widget.setText("alpha beta\nsecond line\nthird line");
        widget.setSize(400, widget.getLineHeight() + widget.getLineHeight() / 2);
        int h = widget.getText().indexOf("third") + 2; // the i of third
        Rectangle box = widget.getTextBounds(h, h);
        assertEquals(h, NeovimMouse.widgetOffsetAt(widget, box.x + 1, box.y + 1), "under the i, out of sight");
    }

    @Test
    void leftOfTheTextIsTheLinesStart() {
        widget.setLeftMargin(10); // as every Eclipse text editor has one, of at least 2 pixels
        int y = widget.getTextBounds(0, 0).y + 1;
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, 3, y));
        assertEquals(0, NeovimMouse.widgetOffsetAt(widget, -20, y), "a drag out to the left");
    }

    @Test
    void aDragOutToTheLeftOfAScrolledLineStaysAtItsVisibleEdge() {
        widget.setText("x".repeat(400));
        widget.setHorizontalPixel(1000);
        int y = widget.getTextBounds(0, 0).y + 1;
        int offset = NeovimMouse.widgetOffsetAt(widget, -20, y);
        assertTrue(offset > 50, "the character at the visible left edge, not the line's start: " + offset);
    }

    @Test
    void rightToLeftTextIsTheCharacterClicked() {
        String text = "a \u05D0\u05D1\u05D2 b"; // a, alef bet gimel (drawn right to left), b
        widget.setText(text);
        for (int i = 0; i < text.length(); i++) {
            Rectangle box = widget.getTextBounds(i, i);
            int y = box.y + 1;
            assertEquals(i, NeovimMouse.widgetOffsetAt(widget, box.x + 1, y), "the left part of " + i + " " + box);
            assertEquals(i, NeovimMouse.widgetOffsetAt(widget, box.x + box.width - 2, y),
                    "the right part of " + i + " " + box);
        }
    }

    @Test
    void aClickIsNeverInsideACharacter() {
        String text = "e\u0301\uD83C\uDDE9\uD83C\uDDEAb";
        widget.setText(text);
        Rectangle all = widget.getTextBounds(0, text.length() - 1);
        int y = all.y + 1;
        for (int x = 0; x <= all.x + all.width + 10; x++) {
            int offset = NeovimMouse.widgetOffsetAt(widget, x, y);
            assertTrue(offset == 0 || offset == 2 || offset == 6 || offset == 7, "x " + x + " gave " + offset);
        }
    }

    @Test
    void rightOfTheTextIsTheLinesEnd() {
        Point a = widget.getLocationAtOffset(0);
        assertEquals(10, NeovimMouse.widgetOffsetAt(widget, 390, a.y + 1), "past \"alpha beta\"");
    }

    @Test
    void anEmptyLineAndBelowTheText() {
        int emptyLineY = widget.getLinePixel(1) + 1;
        assertEquals(11, NeovimMouse.widgetOffsetAt(widget, 50, emptyLineY));
        assertEquals(document.getLength(), NeovimMouse.widgetOffsetAt(widget, 390, 290),
                "below the last line: that line's end");
    }
}
