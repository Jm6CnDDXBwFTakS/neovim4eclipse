// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.text.BreakIterator;
import java.text.StringCharacterIterator;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.MouseInput;

/**
 * Hands the left mouse button in the editor to Neovim, so that clicking and dragging behave as in
 * Neovim with {@code 'mouse'} on: a click moves the cursor, a double click selects a word (from a
 * bracket, up to its match), a triple click the line ({@code V}), a quadruple click a block, a drag
 * selects, Shift+click extends the selection, and mappings of {@code <2-LeftMouse>} apply.
 *
 * <h2>How</h2>
 * A display <em>filter</em> sees the editor widget's mouse events before the widget does, and
 * swallows the left button's press, moves while it is held, release and double-click event
 * ({@code event.type = SWT.None}: SWT then delivers the event to no listener). Each becomes a
 * {@link MouseInput} with the document position of the character under the pointer, which the
 * session hands to Neovim ({@code NeovimSession.mouseAsync}). Neovim counts the clicks itself (its
 * {@code 'mousetime'}), and its cursor and visual selection come back as for a key.
 *
 * <p>Swallowing is needed because the editor would otherwise act too: its own drag selection and
 * caret moves would fight Neovim's selection. Because the widget no longer sees the press, this
 * class gives it the focus; with the {@code :} box open that abandons the line (the box closes on
 * another control taking the focus), and the click then lands in normal mode.
 *
 * <h2>What stays Eclipse's</h2>
 * <ul>
 *   <li>Insert mode, Eclipse mode, and whenever {@code forward} says no: everything.</li>
 *   <li>Ctrl+click (Cmd+click on macOS): hyperlinks such as Open Declaration. On macOS Ctrl+click
 *       is also the context menu.</li>
 *   <li>The right button (context menu) and the middle button (paste of the primary selection on
 *       Linux).</li>
 *   <li>Moves without a button: hovers, hyperlink underlines.</li>
 * </ul>
 * A press that stays Eclipse's still moves Neovim out of a plug-in's float that has the keyboard, as
 * a left click does: Eclipse's menu or hyperlink acts on the document, and the keys must not stay in
 * a picker.
 *
 * <p>Example: three quick clicks on line 7 send press and release three times at line 7; Neovim
 * enters {@code V}, and the editor shows line 7 selected. UI thread only.
 */
final class NeovimMouse {

    private final StyledText widget;
    /** Widget offset to document offset (folded code; see {@link WidgetOffsets}). */
    private final IntUnaryOperator toDocument;
    private final Supplier<IDocument> document;
    /** Whether Neovim handles the mouse now (Neovim mode, not insert mode). */
    private final BooleanSupplier forward;
    private final Consumer<MouseInput> neovim;
    /** Runs on every forwarded press, before it is sent: the editor abandons an open {@code :} line there. */
    private final Runnable onPress;
    /** Runs on a press that stays Eclipse's: Neovim moves out of a plug-in's float with the keyboard there. */
    private final Runnable onEclipsePress;
    private final Display display;
    private final Listener filter = this::onMouse;

    /** True from a forwarded press until its release: moves are drags, and the release is ours. */
    private boolean pressed;
    /** The last position sent, so that moves within one character send nothing. */
    private int[] lastPosition;

    /**
     * @param widget     the editor's text widget
     * @param toDocument widget offset to document offset
     * @param document   the editor's document
     * @param forward    asked at each press whether Neovim handles the mouse now
     * @param neovim     receives the events, in order
     * @param onPress    runs on each forwarded press
     * @param onEclipsePress runs on each press left to Eclipse (the right or middle button, Ctrl+click)
     */
    NeovimMouse(StyledText widget, IntUnaryOperator toDocument, Supplier<IDocument> document, BooleanSupplier forward,
            Consumer<MouseInput> neovim, Runnable onPress, Runnable onEclipsePress) {
        this.widget = widget;
        this.toDocument = toDocument;
        this.document = document;
        this.forward = forward;
        this.neovim = neovim;
        this.onPress = onPress;
        this.onEclipsePress = onEclipsePress;
        this.display = widget.getDisplay();
        for (int type : new int[] { SWT.MouseDown, SWT.MouseMove, SWT.MouseUp, SWT.MouseDoubleClick }) {
            display.addFilter(type, filter);
        }
    }

    /** Stops forwarding. UI thread. */
    void dispose() {
        for (int type : new int[] { SWT.MouseDown, SWT.MouseMove, SWT.MouseUp, SWT.MouseDoubleClick }) {
            display.removeFilter(type, filter);
        }
    }

    private void onMouse(Event event) {
        if (event.widget != widget || widget.isDisposed()) {
            return;
        }
        handle(event);
    }

    /**
     * The left button on a float that lets the mouse through ({@code FloatingWindows.Below}), at
     * ({@code x}, {@code y}) in the widget: handled as if it were on the text, since it is, for
     * Neovim. The float's canvas got the event, so the widget does not see it and nothing needs
     * swallowing. Example: a click on a notification over line 7 places the cursor on line 7.
     *
     * @param action   {@code "press"}, {@code "drag"} or {@code "release"}
     * @param modifier Neovim's modifier letters ({@code GridMouse.modifiers}), {@code "S"} or
     *                 {@code "A"} among them
     */
    void fromFloat(String action, String modifier, int x, int y) {
        if (widget.isDisposed()) {
            return;
        }
        Event event = new Event();
        event.type = switch (action) {
            case "press" -> SWT.MouseDown;
            case "drag" -> SWT.MouseMove;
            default -> SWT.MouseUp;
        };
        event.button = "drag".equals(action) ? 0 : 1;
        event.x = x;
        event.y = y;
        event.stateMask = (modifier.contains("S") ? SWT.SHIFT : 0) | (modifier.contains("A") ? SWT.ALT : 0)
                | ("drag".equals(action) ? SWT.BUTTON1 : 0);
        handle(event);
    }

    private void handle(Event event) {
        switch (event.type) {
            case SWT.MouseDown -> {
                if (!isNeovims(event)) {
                    if (event.button != 1 || isHyperlinkOrMenu(event)) {
                        onEclipsePress.run();
                    }
                    return;
                }
                swallow(event);
                if (!widget.isFocusControl()) {
                    // The widget did not see the press, so it would not take the focus itself.
                    // forceFocus, not setFocus: setFocus on a widget with children (an overlay is
                    // one) gives the focus to a child.
                    widget.forceFocus();
                }
                pressed = true;
                onPress.run();
                send(MouseInput.Action.PRESS, event, true);
            }
            case SWT.MouseDoubleClick -> {
                if (isNeovims(event)) {
                    swallow(event); // its presses went to Neovim, which counts the clicks itself
                }
            }
            case SWT.MouseMove -> {
                // Only with the button held: a press whose release was lost (a float it fell through
                // closed under the pointer) must not turn a hover into a Visual selection.
                if (pressed && (event.stateMask & SWT.BUTTON1) == 0) {
                    pressed = false;
                } else if (pressed) {
                    swallow(event);
                    send(MouseInput.Action.DRAG, event, false);
                }
            }
            case SWT.MouseUp -> {
                if (pressed && event.button == 1) {
                    swallow(event);
                    pressed = false;
                    send(MouseInput.Action.RELEASE, event, true);
                }
            }
            default -> { }
        }
    }

    /** A left-button event that Neovim handles now (see "What stays Eclipse's"). */
    private boolean isNeovims(Event event) {
        return event.button == 1 && !isHyperlinkOrMenu(event) && forward.getAsBoolean();
    }

    /** Ctrl or Cmd held: Eclipse's hyperlink, and on macOS Ctrl+click is the context menu. */
    private static boolean isHyperlinkOrMenu(Event event) {
        return (event.stateMask & (SWT.MOD1 | SWT.CTRL)) != 0;
    }

    private static void swallow(Event event) {
        event.type = SWT.None;
        event.doit = false;
    }

    /**
     * Sends the event at the character under the pointer. A drag to the character it was already
     * on sends nothing; presses and releases are always sent (Neovim counts the presses).
     */
    private void send(MouseInput.Action action, Event event, boolean always) {
        int[] position = DocumentPositions.offsetToCursor(document.get(),
                toDocument.applyAsInt(widgetOffsetAt(widget, event.x, event.y)));
        if (!always && lastPosition != null && lastPosition[0] == position[0] && lastPosition[1] == position[1]) {
            return;
        }
        lastPosition = position;
        String modifiers = MouseInput.modifiers((event.stateMask & SWT.SHIFT) != 0, (event.stateMask & SWT.ALT) != 0);
        neovim.accept(new MouseInput(action, modifiers, position[0], position[1]));
    }

    /**
     * The widget offset of the character whose drawn box holds the point, rather than the nearest
     * caret position: Neovim works on characters (a click on the right half of {@code a} is still on
     * {@code a}). Beside the text, as Neovim with {@code 'wrap'} has it in a terminal: left of a row
     * its first character (the line's start on the first row), right of a row its last character,
     * and right of the line's last row the line's end (Neovim's past-the-end cell). Above or below
     * the text it is the first or last line, and a point left of the widget is read at its left edge,
     * so a drag out of the widget keeps going in the line under the pointer. It is never an offset
     * inside a character of several code points.
     */
    static int widgetOffsetAt(StyledText widget, int x, int y) {
        int lineCount = widget.getLineCount();
        int line = Math.max(0, Math.min(widget.getLineIndex(y), lineCount - 1));
        int start = widget.getOffsetAtLine(line);
        String text = widget.getLine(line);
        if (text.isEmpty()) {
            return start;
        }
        // The line's rows, all of them when it wraps (getLinePixel takes the line count too: the
        // last line's bottom). A point above or below them is read on the nearest row.
        int top = widget.getLinePixel(line);
        int bottom = Math.max(top + 1, widget.getLinePixel(line + 1));
        int probeY = Math.max(top, Math.min(y, bottom - 1));
        LinePoint point = new LinePoint(widget, start, text, Math.max(0, x), probeY);
        int hint = widget.getOffsetAtPoint(new Point(point.x, point.y));
        boolean onTheText = hint >= start && hint <= start + text.length();
        return start + (onTheText ? point.near(hint - start) : point.besideTheText());
    }

    /**
     * A point on one line of the widget, and the line's characters around it. A character is one as
     * a person sees it (a grapheme cluster, as Neovim's cell holds it): an emoji (a surrogate pair,
     * two UTF-16 chars), a flag or an e with an accent after it (two code points). Where a
     * character is drawn comes from its own box (getTextBounds), never from getLocationAtOffset:
     * on macOS that puts every offset after a combining accent too far right (the accent counted as
     * a cell of its own). Offsets here count from the line's start.
     */
    private static final class LinePoint {
        /**
         * How far around an offset the characters are read, so that a long line is never read whole.
         * A character longer than this (dozens of stacked accents) is read as several.
         */
        private static final int WINDOW = 64;

        private final StyledText widget;
        private final int start;
        private final String text;
        private final int length;
        final int x;
        int y;
        private final BreakIterator characters = BreakIterator.getCharacterInstance(Locale.ROOT);

        LinePoint(StyledText widget, int start, String text, int x, int y) {
            this.widget = widget;
            this.start = start;
            this.text = text;
            this.length = text.length();
            this.x = x;
            this.y = y;
        }

        /**
         * The point on or near the text, from getOffsetAtPoint's hint: the nearest caret position (on
         * the right half of "a" the offset after it; in right-to-left text the one before), and on
         * macOS sometimes an offset inside a character. So the hint's character and its two
         * neighbors are tried: three boxes, and only in the spacing between two rows of a wrapped
         * line a search of the row above (O(log n) boxes) and a second hint.
         */
        int near(int hint) {
            int at = characterAt(Math.min(hint, length - 1));
            // In the spacing between two rows of a wrapped line the point is the upper row's, as
            // besideTheText has it. Linux (Pango) gives the spacing's lower half to the lower row,
            // so the hint may be there: read again on the row above, decided from the boxes.
            Rectangle atBox = box(at);
            if (atBox.y > y && at > 0) {
                int rowStart = first(o -> box(o).y >= atBox.y);
                if (rowStart > 0) {
                    Rectangle above = box(characterAt(rowStart - 1));
                    if (above.y + above.height <= y) {
                        y = above.y + above.height - 1;
                        int again = widget.getOffsetAtPoint(new Point(x, y)) - start;
                        if (again < 0 || again > length) {
                            return besideTheText();
                        }
                        at = characterAt(Math.min(again, length - 1));
                        hint = again;
                    }
                }
            }
            int[] candidates = { at, at == 0 ? -1 : characterAt(at - 1), endOf(at) };
            Rectangle[] boxes = new Rectangle[candidates.length];
            for (int i = 0; i < candidates.length; i++) {
                if (candidates[i] >= 0 && candidates[i] < length) {
                    boxes[i] = box(candidates[i]);
                    if (boxes[i].contains(x, y)) {
                        return candidates[i];
                    }
                }
            }
            // Above or below the characters' boxes but inside the line (its spacing, a code mining's
            // header over it): x alone, on the row the point is in or below. In the spacing under a
            // wrapped row's last character the hint is already the next row's first character, so
            // the row is the lowest of the candidates' rows that starts at or above the point.
            int row = boxes[0].y;
            int lowest = Integer.MIN_VALUE;
            for (Rectangle box : boxes) {
                if (box != null && box.y <= y && box.y > lowest) {
                    lowest = box.y;
                }
            }
            if (lowest != Integer.MIN_VALUE) {
                row = lowest;
            }
            for (int i = 0; i < candidates.length; i++) {
                Rectangle box = boxes[i];
                if (box != null && box.y == row && x >= box.x && x < box.x + box.width) {
                    return candidates[i];
                }
            }
            return hint >= length ? length : characterAt(hint); // between boxes: a character's start
        }

        /**
         * The point beside the text, where getOffsetAtPoint finds none: left or right of a row (also
         * the editor's left margin, and a drag out to the left), or below what the widget shows.
         */
        int besideTheText() {
            int last = characterAt(length - 1);
            int rowStart = 0;
            int rowEnd = length;
            if (box(last).y > box(0).y) { // the line wraps: the row at the point
                rowStart = first(o -> {
                    Rectangle box = box(o);
                    return box.y + box.height > y;
                });
                if (rowStart == length) { // below every box (the spacing under the last row)
                    int lastY = box(last).y;
                    rowStart = first(o -> box(o).y >= lastY);
                }
                // In the spacing under a row (where the boxes leave it out) the point is that row's.
                if (rowStart > 0 && box(rowStart).y > y) {
                    int aboveY = box(characterAt(rowStart - 1)).y;
                    rowStart = first(o -> box(o).y >= aboveY);
                }
                int rowY = box(rowStart).y;
                rowEnd = first(o -> box(o).y > rowY);
            }
            rowEnd = Math.max(rowEnd, endOf(rowStart)); // a row holds at least its first character
            int rowLast = characterAt(rowEnd - 1);
            Rectangle first = box(rowStart);
            Rectangle lastBox = box(rowLast);
            if (x < Math.min(first.x, lastBox.x)) {
                return rowStart;
            }
            if (x >= Math.max(first.x + first.width, lastBox.x + lastBox.width)) {
                return rowEnd == length ? length : rowLast;
            }
            // Over the row's text, below what the widget shows (a drag down out of it): the
            // character whose left edge is the last at or left of x.
            int from = rowStart;
            int to = rowEnd;
            int found = first(o -> o >= to || o >= from && box(o).x > x);
            return characterAt(Math.max(from, found - 1));
        }

        /** The first offset of the line at which {@code test} holds, for a test false then true along it. */
        private int first(IntPredicate test) {
            int lo = 0;
            int hi = length;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (test.test(characterAt(mid))) {
                    hi = mid;
                } else {
                    lo = mid + 1;
                }
            }
            return lo == length ? length : characterAt(lo);
        }

        /** The start of the character the offset is in (an offset below the line's length). */
        private int characterAt(int offset) {
            read(offset);
            return characters.isBoundary(offset) ? offset : characters.preceding(offset);
        }

        /** The end of the character that starts at {@code at}. */
        private int endOf(int at) {
            read(at);
            return characters.following(at);
        }

        private Rectangle box(int at) {
            return widget.getTextBounds(start + at, start + endOf(at) - 1);
        }

        private void read(int offset) {
            int from = Math.max(0, offset - WINDOW);
            if (from > 0 && Character.isLowSurrogate(text.charAt(from))) {
                from--; // never half a code point
            }
            // A flag is a pair of regional indicators, and which two pair up counts from the start of
            // their run: a window that began on a pair's second half would read every flag after it
            // split. So the window begins on a pair's first half (a scan of chars, no layout).
            if (isRegionalIndicator(from)) {
                int runStart = from;
                while (runStart >= 2 && isRegionalIndicator(runStart - 2)) {
                    runStart -= 2;
                }
                if ((from - runStart) / 2 % 2 == 1) {
                    from -= 2;
                }
            }
            int to = Math.min(length, offset + WINDOW);
            characters.setText(new StringCharacterIterator(text, from, to, offset));
        }

        private boolean isRegionalIndicator(int index) {
            int codePoint = text.codePointAt(index);
            return codePoint >= 0x1F1E6 && codePoint <= 0x1F1FF;
        }
    }
}
