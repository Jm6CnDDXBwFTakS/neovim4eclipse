// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.KeyListener;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineComposition;

/**
 * {@link GridInputMethod}: on macOS, what an input method commits in a canvas with the keyboard is typed
 * once, and a click or the focus leaving ends what it composes. The calls Cocoa makes for an input method
 * are made here on SWT's own view; a real one types in {@code InputMethodEndToEndTest}.
 */
class GridInputMethodTest {

    private static final LineComposition.Place INSERT = LineComposition.Place.of(false, -1, true);
    private static final LineComposition.Place LINE = LineComposition.Place.of(true, -1, false);
    private static final LineComposition.Place FLOAT = LineComposition.Place.of(false, 1002, false);

    private final List<String> typed = new ArrayList<>();
    private final List<Character> keys = new ArrayList<>();
    private Shell shell;
    private StyledText host;
    private GridCanvas canvas;
    private Runnable follow;
    /** Neovim's cursor, in the host's coordinates. */
    private Rectangle cursor = new Rectangle(60, 120, 8, 16);
    /** Where Neovim is now. */
    private LineComposition.Place neovim = INSERT;

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        host = new StyledText(shell, SWT.MULTI);
        host.setSize(400, 200);
        canvas = new GridCanvas(host, host); // over the text, as the command-line window
        canvas.setBounds(20, 100, 300, 80);
        follow = GridInputMethod.install(canvas, host, () -> cursor, () -> neovim, typed::add);
        canvas.addKeyListener(KeyListener.keyPressedAdapter(e -> { // the owner's, after it
            keys.add(e.character);
            GridInputMethod.handled(e);
        }));
    }

    @AfterEach
    void dispose() {
        shell.dispose();
    }

    /** The key press that repeats a commit carries the key that ended the composition: Enter, for か. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacACommitIsTypedOnceAndNotItsKeys() throws Exception {
        compose("か");
        commit("か");
        key('か', SWT.CR);
        assertEquals(List.of("か"), typed);
        assertEquals(List.of(), keys, "nor the Enter");
        assertEquals(0, composing());

        key('\r', SWT.CR);
        key('k', 'k');
        assertEquals(List.of('\r', 'k'), keys, "the next keys are the owner's");
        assertEquals(List.of("か"), typed);
    }

    /** One character of two halves is one key for Neovim, and its two key presses are both dropped. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacACharacterOfTwoHalvesStaysWhole() throws Exception {
        compose("𠮷<");
        commitWithAKey("𠮷<");
        assertEquals(List.of("𠮷", "<lt>"), typed);
        assertEquals(List.of(), keys);
        key('<', '<');
        assertEquals(List.of('<'), keys, "the user's own next key, though the same character");
    }

    /** A candidate picked with the mouse: no key press repeats it, so the next key is the user's own. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacACommitWithoutAKeyTakesNoLaterOne() throws Exception {
        compose("hello");
        commit("hello");
        while (Display.getDefault().readAndDispatch()) { // the mouse, then a key: two turns of the event loop
        }
        key('h', 'h');
        assertEquals(List.of("h", "e", "l", "l", "o"), typed);
        assertEquals(List.of('h'), keys);
    }

    /** Text that was not composed first comes as key presses alone: all of them. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacTextInsertedAtOnceComesWhole() throws Exception {
        commitWithAKey("……a");
        assertEquals(List.of('…', '…', 'a'), keys);
        assertEquals(List.of(), typed);
    }

    /** The same of an emoji: SWT presses each of its two halves, and the owner, which joins them, gets both. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacAnEmojiInsertedAtOnceStaysWhole() throws Exception {
        commitWithAKey("a😀b");
        assertEquals(List.of('a', '\uD83D', '\uDE00', 'b'), keys);
        assertEquals(List.of(), typed);
    }

    /** A float over the canvas takes a click without the focus: the canvas hears of neither. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacAClickOnAFloatEndsAComposition() throws Exception {
        GridCanvas over = new GridCanvas(canvas, GridCanvas.lookOf(canvas), SWT.NO_FOCUS);
        compose("今日");
        over.notifyListeners(SWT.MouseDown, new Event());
        assertEquals(0, composing());
        assertEquals(List.of(), typed);
        canvas.dispose();
        shell.notifyListeners(SWT.MouseDown, new Event()); // its filter went with it
    }

    /** SWT keeps Esc and Enter from the canvas while it holds a composition, so none may be left. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacAClickOrTheFocusLeavingEndsAComposition() throws Exception {
        for (int end : new int[] { SWT.MouseDown, SWT.FocusOut }) {
            compose("今日");
            assertEquals(1, composing(), "SWT knows of it");
            canvas.notifyListeners(end, new Event());
            assertEquals(0, composing(), "ended by event " + end);
            assertFalse(box().getVisible(), "nor drawn any more");
            assertEquals(-1, canvas.getIME().getCompositionOffset(), "SWT holds no key back any more");
        }
        assertEquals(List.of(), typed, "nothing of it was sent");
    }

    /** What is composed for a line, a float or an insert goes with it: as keys in Normal mode it would be commands. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacWhatNeovimClosesTakesItsCompositionAlong() throws Exception {
        for (LineComposition.Place gone : List.of(INSERT, LINE, FLOAT)) {
            neovim = gone;
            compose("dd");
            follow.run(); // a report that changes nothing
            assertEquals(1, composing(), "still open: " + gone);
            neovim = LineComposition.Place.TEXT;
            follow.run();
            assertEquals(0, composing(), "over with " + gone);
            assertFalse(box().getVisible());
        }
        assertEquals(List.of(), typed);
    }

    /** The Enter that keeps the text can come before Neovim's report is dealt with: the text and its keys are dropped. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacACommitForWhatIsGoneIsDropped() throws Exception {
        neovim = LINE;
        compose("dd");
        neovim = LineComposition.Place.TEXT;
        commitWithAKey("dd");
        assertEquals(List.of(), typed);
        assertEquals(List.of(), keys);

        compose("j"); // a new word is Normal mode's own
        commit("j");
        assertEquals(List.of("j"), typed);
    }

    /** The first letters after {@code :} are composed before Neovim has reported its line: they are for it. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacALineThatOpensMeanwhileTakesTheComposition() throws Exception {
        neovim = LineComposition.Place.TEXT;
        compose("か");
        neovim = LINE;
        follow.run();
        assertEquals(1, composing());
        neovim = LineComposition.Place.TEXT; // and it goes with that line
        follow.run();
        assertEquals(0, composing());
        assertEquals(List.of(), typed);
    }

    /** macOS asks these of the view with the keyboard at any time (<em>Look Up</em>): SWT throws without an answer. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacNothingIsSelectedAndNoCharacterIsUnderThePointer() {
        Event selection = asks(SWT.COMPOSITION_SELECTION);
        assertEquals("", selection.text);
        assertEquals(0, selection.start);
        assertEquals(0, selection.end);
        Event offset = asks(SWT.COMPOSITION_OFFSET);
        assertEquals(-1, offset.index + offset.count, "SWT's word for none");
    }

    /** Drawn over the cursor while it is composed, with macOS' list under the caret; gone with the commit. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacWhatIsComposedStandsAtTheCursor() throws Exception {
        assertFalse(canvas.getCaret().getVisible(), "Neovim's cursor is drawn with the cells");
        compose("今日");
        assertEquals(new Point(60, 120), box().getLocation());
        assertEquals(16, box().getSize().y, "its underline within the row");
        assertTrue(box().getVisible());
        assertSame(box(), host.getChildren()[0], "over Neovim's windows");
        assertEquals(new Rectangle(40, 20, 8, 16), canvas.getCaret().getBounds(), "the same place, in the canvas");

        cursor = new Rectangle(68, 136, 8, 16);
        host.notifyListeners(SWT.Paint, new Event());
        assertEquals(new Point(68, 136), box().getLocation(), "the cursor moved, and Neovim's windows were drawn again");
        assertEquals(new Point(48, 36), canvas.getCaret().getLocation());

        cursor = new Rectangle(76, 136, 8, 16);
        follow.run(); // after Neovim's floats alone were drawn
        assertEquals(new Point(76, 136), box().getLocation());

        commit("今日");
        assertFalse(box().getVisible());
        assertEquals(List.of("今", "日"), typed);
    }

    /** Not known where Neovim's cursor is: nothing is drawn in a wrong place, and the commit is still typed. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacWithoutACursorNothingIsDrawn() throws Exception {
        cursor = null;
        compose("か");
        assertEquals(1, host.getChildren().length, "the canvas alone");
        commit("か");
        assertEquals(List.of("か"), typed);
    }

    /** The command-line window closes while something is composed in it: its text over the editor goes too. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacTheComposedTextGoesWithTheCanvas() throws Exception {
        compose("か");
        canvas.dispose();
        assertEquals(0, host.getChildren().length);
        host.notifyListeners(SWT.Paint, new Event()); // its listener went with it
        follow.run();
        assertEquals(List.of(), typed);
    }

    /** Elsewhere the system composes in a plain canvas by itself. */
    @Test
    @DisabledOnOs(OS.MAC)
    void elsewhereTheCanvasStaysPlain() {
        assertNull(canvas.getIME());
        assertNull(canvas.getCaret());
        key('か', SWT.CR);
        assertEquals(List.of('か'), keys);
    }

    /** The composing text's box: the host's other child. */
    private Control box() {
        return Arrays.stream(host.getChildren()).filter(c -> c != canvas).findFirst().orElseThrow();
    }

    private void compose(String text) throws Exception {
        LineInputMethodTest.cocoa(canvas, "setMarkedText:selectedRange:", text, text.length());
    }

    private void commit(String text) throws Exception {
        LineInputMethodTest.cocoa(canvas, "insertText:", text, -1);
    }

    /**
     * {@link #commit} during a key press, when SWT repeats the text as key presses: it does so when the event
     * Cocoa handed out last is a key's or the system's. One of the system's is posted here, since it reaches
     * no other program and types nothing.
     */
    private void commitWithAKey(String text) throws Exception {
        commitWithAKey(canvas, text);
    }

    /** The same on any canvas of a shell. */
    static void commitWithAKey(Canvas canvas, String text) throws Exception {
        Shell shell = canvas.getShell();
        shell.setSize(400, 200);
        shell.open();
        KeyboardFocus.require(canvas, TestWait.millis());
        String cocoa = "org.eclipse.swt.internal.cocoa.";
        Class<?> event = Class.forName(cocoa + "NSEvent");
        Class<?> point = Class.forName(cocoa + "NSPoint");
        Class<?> graphics = Class.forName(cocoa + "NSGraphicsContext");
        Class<?> application = Class.forName(cocoa + "NSApplication");
        long systems = Class.forName(cocoa + "OS").getField("NSSystemDefined").getLong(null);
        Object app = application.getMethod("sharedApplication").invoke(null);
        Object posted = event.getMethod("otherEventWithType", long.class, point, long.class, double.class, long.class, graphics,
                short.class, long.class, long.class)
                .invoke(null, systems, point.getConstructor().newInstance(), 0L, 0.0, 0L, null, (short) 0, 0L, 0L);
        application.getMethod("postEvent", event, boolean.class).invoke(app, posted, true);
        long end = System.currentTimeMillis() + TestWait.millis();
        while (true) {
            Display.getDefault().readAndDispatch();
            Object current = application.getMethod("currentEvent").invoke(app);
            if (current != null && (long) event.getMethod("type").invoke(current) == systems) {
                break;
            }
            assertTrue(System.currentTimeMillis() < end, "the posted event came");
        }
        LineInputMethodTest.cocoa(canvas, "insertText:", text, -1);
    }

    private long composing() throws Exception {
        return LineInputMethodTest.cocoa(canvas, "hasMarkedText", null, -1) & 0xFF;
    }

    private void key(char character, int keyCode) {
        Event e = new Event();
        e.character = character;
        e.keyCode = keyCode;
        e.doit = true;
        canvas.notifyListeners(SWT.KeyDown, e);
    }

    private Event asks(int detail) {
        Event e = new Event();
        e.detail = detail;
        canvas.getIME().notifyListeners(SWT.ImeComposition, e);
        return e;
    }
}
