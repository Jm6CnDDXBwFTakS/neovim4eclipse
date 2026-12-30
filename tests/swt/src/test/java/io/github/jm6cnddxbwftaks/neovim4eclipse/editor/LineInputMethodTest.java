// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.graphics.TextLayout;
import org.eclipse.swt.graphics.TextStyle;
import org.eclipse.swt.widgets.Caret;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.IME;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.LineComposition;

/**
 * {@link LineInputMethod} on a real {@code StyledText}: while Neovim's command line is open, an
 * input method's events do not reach the text widget (the document stays as it was), the committed
 * text goes to Neovim's line once, its echo as a key press is dropped, and the composing text is
 * drawn at the line's cursor. The events are synthetic: a real input method composes in
 * {@code InputMethodEndToEndTest} on Linux and Windows, and for a person on macOS
 * (docs/MANUAL_CHECKS.md, the {@code ime-*} cards).
 */
class LineInputMethodTest {

    private static final Rectangle CURSOR = new Rectangle(40, 100, 8, 16);

    private Shell shell;
    private StyledText widget;
    private final List<String> pasted = new ArrayList<>();
    private final List<Character> keysSeen = new ArrayList<>();
    private LineInputMethod line;

    @BeforeEach
    void create() {
        shell = new Shell(Display.getDefault());
        widget = new StyledText(shell, SWT.MULTI);
        widget.setSize(400, 200);
        widget.setText("the document");
        widget.addListener(SWT.KeyDown, e -> keysSeen.add(e.character));
        line = new LineInputMethod(widget, () -> CURSOR, pasted::add);
    }

    @AfterEach
    void dispose() {
        line.dispose();
        shell.dispose();
    }

    private Event composition(String text) {
        Event e = new Event();
        e.detail = SWT.COMPOSITION_CHANGED;
        e.text = text;
        e.doit = true;
        widget.notifyListeners(SWT.ImeComposition, e);
        return e;
    }

    private void key(char character) {
        Event e = new Event();
        e.character = character;
        e.doit = true;
        widget.notifyListeners(SWT.KeyDown, e);
    }

    /** With the line open, a composition goes no further than the filter: the document is untouched. */
    @Test
    void aCompositionDoesNotReachTheDocumentWhileTheLineIsOpen() {
        line.lineOpen(true);
        Event e = composition("か");
        assertEquals(SWT.None, e.type, "the filter took the event");
        assertTrue(e.doit, "not refused: on macOS a refused commit makes Cocoa send the raw Enter");
        assertEquals("the document", widget.getText());
        assertTrue(line.boxForTests().getVisible(), "the composing text is shown");
        assertEquals(CURSOR.x, line.boxForTests().getBounds().x, "at the line's cursor");
        assertEquals(CURSOR.y, line.boxForTests().getBounds().y);
    }

    /** A window of Neovim's stacked over the composing text (as SWT does under Wayland) does not stay over it. */
    @Test
    void theComposingTextGoesBackOverAWindowDrawnOverIt() {
        line.windowsDrawn(); // nothing composing yet: nothing to raise
        line.lineOpen(true);
        composition("か");
        Label window = new Label(widget, SWT.NONE);
        window.moveAbove(null);
        line.windowsDrawn();
        assertSame(line.boxForTests(), widget.getChildren()[0], "the composing text on top");
    }

    /** Neovim's cursor moved on along the line while the next syllable is composed: its text and the caret follow. */
    @Test
    void theComposingTextFollowsNeovimsCursor() {
        Rectangle[] cursor = { CURSOR };
        line.dispose();
        line = new LineInputMethod(widget, () -> cursor[0], pasted::add);
        line.lineOpen(true);
        line.composed("한", 1); // Korean: one key keeps the syllable
        line.composed("ㄱ", 0); // and begins the next
        cursor[0] = new Rectangle(72, 100, 8, 16);
        line.windowsDrawn();
        assertEquals(new Point(72, 100), line.boxForTests().getLocation());
        assertEquals(new Point(72, 100), widget.getCaret().getLocation(), "where the candidate list opens");
    }

    /** The commit goes to Neovim's line once; the key press that repeats it is dropped, the next key is not. */
    @Test
    void theCommitIsPastedOnceAndItsEchoKeyDropped() {
        line.lineOpen(true);
        line.composed("可", 0);
        line.composed("可", 1);
        assertEquals(List.of("可"), pasted);
        assertFalse(line.boxForTests().getVisible(), "nothing composing after the commit");
        key('可');
        key('x');
        assertEquals(List.of('x'), keysSeen, "the echo dropped, the next key kept");
    }

    /**
     * macOS: a commit of several characters comes as as many key presses, all of them dropped, and then the
     * user's own next key is kept, whatever it is. Example: Pinyin, {@code ls} and Enter, English, {@code s}.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacTheKeyAfterALongerCommitIsTheUsers() throws Exception {
        line.lineOpen(true);
        cocoa("setMarkedText:selectedRange:", "ls", 2);
        GridInputMethodTest.commitWithAKey(widget, "ls");
        assertEquals(List.of("ls"), pasted);
        assertEquals(List.of(), keysSeen, "both repeat the commit");
        key('s');
        assertEquals(List.of('s'), keysSeen);
    }

    /** macOS: a candidate picked with the mouse comes with no key press, so the next one is the user's own. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacACommitWithoutAKeyTakesNoLaterOne() throws Exception {
        line.lineOpen(true);
        cocoa("setMarkedText:selectedRange:", "ls", 2);
        cocoa("insertText:", "ls", -1);
        while (Display.getDefault().readAndDispatch()) { // the mouse, then a key: two turns of the event loop
        }
        key('l');
        assertEquals(List.of("ls"), pasted);
        assertEquals(List.of('l'), keysSeen);
    }

    /**
     * The editor closed with the line open: its widget is gone when it is disposed. The display's
     * filters go all the same; left on, they would keep the closed editor in memory until Eclipse exits.
     */
    @Test
    void theFiltersGoAlsoWhenTheWidgetIsGone() throws Exception {
        int before = filters();
        line.lineOpen(true);
        assertEquals(before + 3, filters(), "input method, key and click");
        widget.dispose();
        line.dispose();
        assertEquals(before - 1, filters(), "nor the one that watches whose a composition is");
    }

    /** How many filters the display has: SWT tells it nowhere, so its table is read. */
    private int filters() throws Exception {
        var field = Display.class.getDeclaredField("filterTable");
        field.setAccessible(true);
        Object table = field.get(shell.getDisplay());
        if (table == null) {
            return 0;
        }
        var types = table.getClass().getDeclaredField("types");
        types.setAccessible(true);
        return (int) java.util.Arrays.stream((int[]) types.get(table)).filter(type -> type != 0).count();
    }

    /**
     * Closed, the line takes nothing but the echo of a commit it sent: keys and the input method are
     * the editor's again. The echo may come after the close: a committed {@code i} in Normal mode
     * begins an insert Eclipse types before its key press arrives, which would type a second
     * {@code i}. Once the echo is past, the key filter goes too.
     */
    @Test
    void afterTheLineClosedNothingIsTakenButTheEchoStillDue() throws Exception {
        int before = filters();
        line.lineOpen(true);
        line.composed("可", 1);
        line.lineOpen(false);
        assertEquals(before + 1, filters(), "the key filter, until the echo has come");
        key('可');
        key('可');
        assertEquals(List.of('可'), keysSeen, "the echo dropped, the next 可 reaches the editor");
        assertEquals(before, filters());
        Event e = composition("か");
        assertEquals(SWT.ImeComposition, e.type, "the event goes on to the widget");
    }

    /** Closed with no echo due, every filter goes at once. */
    @Test
    void afterTheLineClosedWithNoEchoDueEveryFilterGoes() throws Exception {
        int before = filters();
        line.lineOpen(true);
        line.composed("か", 0);
        line.lineOpen(false);
        assertEquals(before, filters());
    }

    /**
     * Whose a composition is, is asked again at each event: after {@code r} no report turns the
     * filters on in time (Neovim reports Replace mode, and only later that it waits), and an insert
     * Eclipse types may begin before its report. Once taken, the event goes no further, so it is
     * handled once; and the filters' own count is as before once the line goes.
     */
    @Test
    void whoseTheCompositionIsIsAskedAtEachEvent() throws Exception {
        boolean[] neovims = { true };
        int before = filters();
        LineInputMethod asking = new LineInputMethod(widget, () -> CURSOR, pasted::add, on -> { }, () -> neovims[0], null);
        try {
            Event e = composition("か");
            assertEquals(SWT.None, e.type, "taken without lineOpen: the state said Neovim's");
            assertEquals("the document", widget.getText());
            asking.composed("可", 1);
            assertEquals(List.of("可"), pasted, "sent once");
            key('可'); // its echo, dropped: no key filter is left waiting for it
            neovims[0] = false;
            e = composition("か");
            assertEquals(SWT.ImeComposition, e.type, "the widget's now: the event goes on to it");
            assertEquals(before + 1, filters(), "only the watch is left on");
        } finally {
            asking.dispose();
        }
        assertEquals(before, filters());
    }

    /**
     * The filters switched off while composing (Eclipse mode turned on, the editor detached, an
     * insert Eclipse types reported) keep the document as it was. The Microsoft IME answers the
     * cancel at once with an event of its own, its {@code start} at the document's beginning (the
     * filter answered {@code COMPOSITION_SELECTION} with 0): let through to the widget, it replaced
     * the document's first character, and the switch then failed half done. A composition also stays
     * with its owner while it goes on, whatever the state says meanwhile.
     */
    @Test
    void theFiltersSwitchedOffWhileComposingKeepTheDocument() {
        boolean[] neovims = { true };
        boolean[] answering = { false };
        Consumer<Boolean> cancelAnswered = on -> {
            if (!on && !answering[0]) { // where the real cancel comes back: inside end()
                answering[0] = true;
                Event e = new Event();
                e.detail = SWT.COMPOSITION_CHANGED;
                e.text = "";
                e.start = 0;
                e.end = 1;
                e.doit = true;
                widget.notifyListeners(SWT.ImeComposition, e);
                answering[0] = false;
            }
        };
        LineInputMethod asking = new LineInputMethod(widget, () -> CURSOR, pasted::add, cancelAnswered, () -> neovims[0], null);
        try {
            assertEquals(SWT.None, composition("か").type, "Neovim's");
            neovims[0] = false;
            assertEquals(SWT.None, composition("かな").type, "still Neovim's: a composition stays with its owner");
            asking.lineOpen(false); // Eclipse mode turned on
            assertEquals("the document", widget.getText());
            assertEquals(List.of(), pasted, "nothing sent");
        } finally {
            asking.dispose();
        }
    }

    /**
     * The same answer to the cancel when a click ends the composition, the state meanwhile an
     * insert Eclipse types (its report still on its way to the filters): the filters stay on until
     * the answer has passed, so it changes nothing.
     */
    @Test
    void aClickEndingTheCompositionKeepsTheDocumentWhateverTheStateSays() {
        boolean[] neovims = { true };
        boolean[] answering = { false };
        Consumer<Boolean> cancelAnswered = on -> {
            if (!on && !answering[0]) { // the answer's own end asks again: answered once
                answering[0] = true;
                Event e = new Event();
                e.detail = SWT.COMPOSITION_CHANGED;
                e.text = "";
                e.start = 0;
                e.end = 1;
                e.doit = true;
                widget.notifyListeners(SWT.ImeComposition, e);
                answering[0] = false;
            }
        };
        LineInputMethod asking = new LineInputMethod(widget, () -> CURSOR, pasted::add, cancelAnswered, () -> neovims[0], null);
        try {
            composition("か");
            neovims[0] = false;
            asking.endComposition(); // as a press Neovim's mouse took
            assertEquals("the document", widget.getText());
            assertEquals(List.of(), pasted, "nothing sent");
        } finally {
            asking.dispose();
        }
    }

    /**
     * The keys are Eclipse's again (Eclipse mode, from the tool bar) while the input method has not
     * ended its composition yet: SWT still says where it stands, at the document's start, since the
     * filter answered so. Its events stay away from the widget up to the last one, the commit; the
     * next composition is the widget's own.
     *
     * <p>Not on macOS: SWT lets go of the place there within the call that ends the composition, so nothing is
     * left over ({@link #onMacAClickEndsSwtsCompositionToo}).
     */
    @Test
    @DisabledOnOs(OS.MAC)
    void aCompositionNotOverWhenTheLineClosesNeverReachesTheDocument() throws Exception {
        int before = filters();
        line.lineOpen(true);
        assertEquals(0, asksForItsPlace().start);
        composition("か");
        swtComposes("か", 0, 0);
        line.lineOpen(false);
        assertEquals(before + 1, filters(), "the input method's filter alone");
        assertEquals(SWT.None, replacing("かk", 0, 1).type);
        swtComposes("かき", 0, 2);
        assertEquals(SWT.None, replacing("かき", 0, 1).type, "nor its commit: the key presses that repeat it type it");
        assertEquals("the document", widget.getText());
        assertEquals(List.of(), pasted, "nor Neovim");
        assertEquals(before, filters());
        swtComposes("い", 3, 0);
        assertEquals(SWT.ImeComposition, replacing("い", 3, 3).type, "the widget's own");
        assertEquals("theい document", widget.getText());
    }

    /**
     * The same composition, emptied: GTK's SWT keeps the place then, so a plain key's commit still says
     * "the document's start" and is kept away (the key press types it). But a new composition asks for its
     * place first, and that question is the widget's to answer, or its text would stand at the start.
     *
     * <p>Not on macOS: only GTK's SWT keeps the place, and Cocoa's lets go of it within the call that ends the
     * composition.
     */
    @Test
    @DisabledOnOs(OS.MAC)
    void theNextCompositionAfterAnEmptiedOneIsTheWidgets() throws Exception {
        int before = filters();
        line.lineOpen(true);
        asksForItsPlace();
        composition("か");
        swtComposes("", 0, 0);
        line.lineOpen(false);
        assertEquals(before + 1, filters(), "the place is still the filter's answer");
        assertEquals(SWT.None, replacing("", 0, 1).type);
        swtComposes("", -1, 0);
        widget.setCaretOffset(3);
        assertEquals(3, asksForItsPlace().start, "at the caret");
        assertEquals(before, filters());
    }

    /**
     * The keys become Neovim's while the widget composes: the composing text leaves the document at
     * once, whenever the input method answers, and the answer ("replace か with nothing", when か is gone
     * already) takes nothing more. Nor does it once the keys are Eclipse's again.
     *
     * <p>Not on macOS, where the answer comes within the call and SWT holds no place afterwards
     * ({@link #onMacTheWidgetsCompositionEndsWhenTheKeysAreNeovims}).
     */
    @Test
    @DisabledOnOs(OS.MAC)
    void aCompositionOfTheWidgetsLeavesTheDocumentWhenTheKeysAreNeovims() throws Exception {
        int before = filters();
        widgetComposesAt3();
        line.lineOpen(true);
        assertEquals("the document", widget.getText());
        assertEquals(3, widget.getCaretOffset(), "the caret where the composition stood");
        assertEquals(SWT.None, replacing("", 3, 4).type);
        line.lineOpen(false);
        assertEquals(before + 1, filters(), "SWT still holds the place");
        assertEquals(SWT.None, replacing("", 3, 4).type, "an answer that comes only now");
        assertEquals("the document", widget.getText());
        assertEquals(List.of(), pasted);
        swtComposes("", -1, 0);
        assertEquals(3, asksForItsPlace().start, "the next composition is the widget's");
        assertEquals(before, filters());
    }

    /**
     * The text before the composition changes meanwhile (a plug-in of Neovim's stamps the first line):
     * SWT moves the composition's place too far, by the caret's distance inside it, each time. The
     * composing か is found all the same, and not the user's own か that stands where SWT looks.
     */
    @Test
    void changesBeforeTheCompositionDoNotMisleadIt() throws Exception {
        widget.setText("書いたか、と");
        widget.setCaretOffset(2);
        compose("か", 2, 2);
        assertEquals("書いかたか、と", widget.getText());
        widget.replaceTextRange(0, 0, "x");
        widget.replaceTextRange(0, 0, "y");
        assertEquals(6, widget.getIME().getCompositionOffset(), "SWT's count: 4 is right, the user's か is at 6");
        line.lineOpen(true);
        assertEquals("yx書いたか、と", widget.getText());
        assertEquals(4, widget.getCaretOffset());
    }

    /** The same while the composition goes on in the widget: SWT would replace the user's text beside it. */
    @Test
    void aCompositionOfTheWidgetsGoesOnInItsPlaceAfterAChangeBeforeIt() throws Exception {
        widgetComposesAt3();
        widget.replaceTextRange(0, 1, "THREE");
        int place = widget.getIME().getCompositionOffset();
        assertEquals(8, place, "SWT's count: 7 is right");
        compose("かき", place, place + 1);
        assertEquals("THREEheかき document", widget.getText());
        assertEquals(9, widget.getCaretOffset());
        widget.replaceTextRange(widget.getCharCount(), 0, " ends"); // after it: moves nothing
        swtComposes("かき", 7, 2);
        replacing("かき", 7, 9);
        assertEquals("THREEhe document ends", widget.getText(), "committed: the key presses type it");
        assertEquals(7, widget.getCaretOffset());
    }

    /** A character put right before the composing text, as long as its own step was: not taken for that step. */
    @Test
    void aCharacterPutBeforeTheComposingTextStays() throws Exception {
        widgetComposesAt3();
        widget.replaceTextRange(3, 0, "か");
        line.lineOpen(true);
        assertEquals("theか document", widget.getText());
        assertEquals(4, widget.getCaretOffset(), "after it: the composing か went, not this one");
    }

    /** Where the composing text itself was changed, or the whole text replaced, nothing is removed. */
    @Test
    void onlyTheComposingTextItselfIsTakenOut() throws Exception {
        widgetComposesAt3();
        widget.replaceTextRange(3, 1, "か"); // the same text, but someone else's now
        line.lineOpen(true);
        assertEquals("theか document", widget.getText());
        line.lineOpen(false);
        swtComposes("", -1, 0);
        asksForItsPlace(); // the one before is over

        widget.setText("the document");
        widgetComposesAt3();
        widget.setText("theか");
        line.lineOpen(true);
        assertEquals("theか", widget.getText());
    }

    /**
     * A key the input method lets through ({@code Ctrl+Backspace}) deletes the composing text, and the word
     * goes on: the next step replaces nothing of the user's text. SWT counts one character there still.
     */
    @Test
    void afterTheComposingTextIsDeletedTheNextStepReplacesNothing() throws Exception {
        widgetComposesAt3();
        widget.replaceTextRange(3, 1, "");
        widget.setCaretOffset(3);
        compose("かき", 3, 4);
        assertEquals("theかき document", widget.getText(), "the space after it stays");
        compose("かきく", 3, 5);
        assertEquals("theかきく document", widget.getText(), "its place is known again");
        line.lineOpen(true);
        assertEquals("the document", widget.getText());
    }

    /** Deleted with text before it ({@code Ctrl+U}): the next step stands at the caret, not at the old place. */
    @Test
    void afterMoreThanTheComposingTextIsDeletedTheNextStepStandsAtTheCaret() throws Exception {
        widgetComposesAt3();
        widget.replaceTextRange(0, 4, "");
        widget.setCaretOffset(0);
        compose("かき", 3, 4);
        assertEquals("かき document", widget.getText());
        assertEquals(2, widget.getCaretOffset());
        swtComposes("かき", 0, 2);
        replacing("かき", 0, 2);
        assertEquals(" document", widget.getText(), "committed: the key presses type it");
    }

    /** The widget gets another text while it composes: the next step replaces nothing of it. */
    @Test
    void afterANewTextTheNextStepReplacesNothingOfIt() throws Exception {
        widgetComposesAt3();
        widget.setText("other text");
        widget.setCaretOffset(5);
        compose("かき", 3, 4);
        assertEquals("otherかき text", widget.getText());
    }

    /**
     * The line, or the float, that something is composed for is gone, into Normal mode, which is Neovim's
     * too, so the filters stay on: the composition ends all the same, and nothing is sent.
     */
    @Test
    void aCompositionGoesWithItsLineOrFloat() {
        LineComposition.Place text = LineComposition.Place.TEXT;
        for (LineComposition.Place place : List.of(LineComposition.Place.of(true, -1, false), LineComposition.Place.of(false, 1001, false),
                LineComposition.Place.of(false, -1, true))) { // the last: Replace mode, ended by a plug-in
            line.follow(true, place);
            line.composed("か", 0);
            line.follow(true, place);
            assertTrue(line.boxForTests().getVisible(), "reported again: it goes on, at " + place);
            line.follow(true, text);
            assertFalse(line.boxForTests().getVisible(), "gone with " + place);
            line.composed("か", 1); // an input method that commits what it is told to drop
        }
        line.composed("か", 0);
        line.follow(true, LineComposition.Place.of(true, -1, false));
        assertTrue(line.boxForTests().getVisible(), "composed before the line was reported: it is for the line");
        assertEquals(List.of(), pasted);
    }

    /**
     * A word begun after an insert has ended, but before that was reported here, is not the insert's: it goes on when
     * the report comes. It ended with the insert, and the next letter ran as a command.
     */
    @Test
    void aWordBegunAsAnInsertEndsIsNotTheInserts() {
        LineComposition.Place insert = LineComposition.Place.of(false, -1, true);
        LineComposition.Place[] now = { insert };
        LineInputMethod asking = new LineInputMethod(widget, () -> CURSOR, pasted::add, on -> { }, null, () -> now[0]);
        try {
            asking.follow(true, insert);
            now[0] = LineComposition.Place.TEXT; // a plug-in's stopinsert; its report is still on its way
            asking.composed("k", 0);
            asking.follow(true, now[0]);
            assertTrue(asking.composing(), "Normal mode's word goes on");
            asking.composed("き", 0);
            asking.composed("き", 1);
            assertEquals(List.of("き"), pasted);

            now[0] = insert;
            asking.follow(true, insert);
            asking.composed("k", 0);
            now[0] = LineComposition.Place.TEXT;
            asking.composed("き", 0); // the same word: it stays the insert's
            asking.follow(true, now[0]);
            assertFalse(asking.composing(), "a word begun in the insert ends with it");
        } finally {
            asking.dispose();
        }
    }

    /**
     * An insert Eclipse types is over while a word is composed in it, and the input method commits that word:
     * neither the commit nor the key presses that repeat it go anywhere. The next key does.
     */
    @Test
    @DisabledOnOs(OS.MAC)
    void aLateCommitOfAnInsertThatIsOverIsDropped() throws Exception {
        widgetComposesAt3();
        line.beforeHandOver();
        swtComposes("か", 3, 1);
        assertEquals(SWT.None, replacing("か", 3, 3).type);
        key('か');
        key('x');
        assertEquals(List.of('x'), keysSeen);
    }

    /** The same when Normal mode was reported before the commit came. */
    @Test
    @DisabledOnOs(OS.MAC)
    void aLateCommitInNormalModeIsNotSent() throws Exception {
        widgetComposesAt3();
        line.lineOpen(true);
        swtComposes("か", 3, 1);
        assertEquals(SWT.None, replacing("か", 3, 3).type);
        key('か');
        key('x');
        assertEquals(List.of('x'), keysSeen);
        assertEquals("the document", widget.getText().replace("x", ""));
        assertEquals(List.of(), pasted);
    }

    /**
     * Text Eclipse typed goes to Neovim while something is composed in it: the composing text is out of the
     * document before the typed text is read from it, and what SWT still says of it changes nothing.
     */
    @Test
    void beforeTypedTextIsHandedOverTheComposingTextLeaves() throws Exception {
        line.beforeHandOver(); // nothing composed: no effect
        widgetComposesAt3();
        line.beforeHandOver();
        assertEquals("the document", widget.getText());
        assertEquals(3, widget.getCaretOffset());
        swtComposes("", 3, 0);
        assertEquals(SWT.None, replacing("", 3, 4).type, "the input method's answer");
        assertEquals("the document", widget.getText());
        swtComposes("", -1, 0);
        widgetComposesAt3(); // a new one is the widget's, if the insert goes on
    }

    /** Neovim is attached to an editor in the middle of a word: the composing text already there is known. */
    @Test
    void aCompositionBegunBeforeItIsTakenOutToo() throws Exception {
        line.dispose();
        widgetComposesAt3();
        line = new LineInputMethod(widget, () -> CURSOR, pasted::add);
        line.lineOpen(true);
        assertEquals("the document", widget.getText());
        assertEquals(3, widget.getCaretOffset());
    }

    /**
     * Whose the composition is changes with no report while the widget composes: its events go on to
     * it until the report ends the composition. Taken in the middle of an event, か would stay in the
     * document: SWT's record has the event's text already, the document the one before.
     */
    @Test
    void aCompositionOfTheWidgetsIsNotTakenDuringAnEvent() throws Exception {
        boolean[] neovims = { false };
        LineInputMethod asking = new LineInputMethod(widget, () -> CURSOR, pasted::add, on -> { }, () -> neovims[0], null);
        try {
            widgetComposesAt3();
            neovims[0] = true;
            swtComposes("かき", 3, 0);
            assertEquals(SWT.ImeComposition, replacing("かき", 3, 4).type);
            assertEquals("theかき document", widget.getText());
            asking.lineOpen(true); // the report
            assertEquals("the document", widget.getText());
        } finally {
            asking.dispose();
        }
    }

    /**
     * GTK keeps the place of a composition the user emptied in the widget: nothing is composed there any
     * more, so a key that comes after Neovim took over, and before the report of it, is Neovim's.
     *
     * <p>Only on Linux: on macOS and Windows SWT keeps no such place. A plain key sends no
     * {@code ImeComposition} event on macOS, and on Windows a commit without the focus, as in this test, counts
     * as the end of a composition ({@link LineComposition#commitIsAnEnd}).
     */
    @Test
    @EnabledOnOs(OS.LINUX)
    void aPlaceLeftByAnEmptiedCompositionKeepsNoKeyFromNeovim() throws Exception {
        boolean[] neovims = { false };
        LineInputMethod asking = new LineInputMethod(widget, () -> CURSOR, pasted::add, on -> { }, () -> neovims[0], null);
        try {
            widgetComposesAt3();
            swtComposes("", 3, 0);
            replacing("", 3, 4);
            widget.setCaretOffset(9);
            neovims[0] = true;
            swtComposes("x", 3, 1);
            assertEquals(SWT.None, replacing("x", 3, 3).type);
            assertEquals(List.of("x"), pasted);
            assertEquals(9, widget.getCaretOffset(), "the widget's caret did not jump to the old place");
        } finally {
            asking.dispose();
        }
    }

    /**
     * The controller goes while SWT holds a composition of Neovim's (another editor activated, Neovim
     * detached), the widget stays: its events are kept away all the same. The next controller, attached
     * to the widget again, takes over.
     *
     * <p>Not on macOS: SWT lets go of the place there within the call that ends the composition, so the
     * controller leaves nothing behind.
     */
    @Test
    @DisabledOnOs(OS.MAC)
    void whatIsLeftOfACompositionIsKeptAwayAlsoAfterTheControllerWent() throws Exception {
        int before = filters();
        line.lineOpen(true);
        asksForItsPlace();
        composition("か");
        swtComposes("か", 0, 0);
        line.dispose();
        assertEquals(SWT.None, replacing("", 0, 1).type, "the answer to the end comes later");
        swtComposes("", 0, 0);

        LineInputMethod next = new LineInputMethod(widget, () -> CURSOR, pasted::add);
        next.lineOpen(true);
        next.lineOpen(false);
        swtComposes("x", 0, 1);
        assertEquals(SWT.None, replacing("x", 0, 0).type, "GTK's commit of a plain key");
        assertEquals("the document", widget.getText());
        next.dispose();
        assertEquals(before - 1, filters(), "that was the last event of that place, and both controllers went");
    }

    /** The widget goes with something still kept from it: so does the filter. */
    @Test
    void whatIsKeptAwayGoesWithTheWidget() throws Exception {
        int before = filters();
        line.lineOpen(true);
        asksForItsPlace();
        swtComposes("か", 0, 0);
        line.dispose();
        assertEquals(before, filters(), "one kept, the controller's own gone");
        widget.dispose();
        assertEquals(before - 1, filters());
    }

    /**
     * {@code StyledText} draws SWT's composition underlined, also one the filter keeps from it: a line drawn
     * anew meanwhile (new highlights) has the user's own characters underlined, where SWT holds it. Once it is
     * over, committed or emptied, no line has.
     */
    @Test
    void aCompositionOfNeovimsLeavesNoUnderlineInTheText() throws Exception {
        for (int committed : new int[] { 2, 0 }) {
            line.lineOpen(true);
            asksForItsPlace();
            swtComposesUnderlined("今日", 0);
            replacing("今日", 0, 0);
            widget.setStyleRange(new StyleRange(4, 3, widget.getDisplay().getSystemColor(SWT.COLOR_RED), null));
            assertEquals("th", underlined(0), "drawn anew while composing");
            swtComposes(committed > 0 ? "今日" : "", 0, committed);
            replacing(committed > 0 ? "今日" : "", 0, 2);
            assertEquals("", underlined(0), "over, " + committed + " committed");
            assertEquals("the document", widget.getText());
            assertNotNull(widget.getStyleRangeAtOffset(4), "the highlight stays");
            swtComposes("", -1, 0);
        }
    }

    /**
     * The composing text of the widget's own leaves the document, as the keys become Neovim's or typed text is
     * handed over, while SWT still holds the composition: the letters after it take its underline. Once the
     * input method has answered, they have none.
     */
    @Test
    void aCompositionOfTheWidgetsLeavesNoUnderlineOnTheLettersAfterIt() throws Exception {
        for (Runnable ending : List.<Runnable>of(() -> line.lineOpen(true), () -> line.beforeHandOver())) {
            widget.setCaretOffset(3);
            asksForItsPlace();
            swtComposesUnderlined("か", 3);
            replacing("か", 3, 3);
            assertEquals("か", underlined(0));
            ending.run();
            assertEquals("the document", widget.getText());
            swtComposes("", 3, 0);
            replacing("", 3, 4); // the input method's answer; on macOS it has come already
            assertEquals("", underlined(0));
            swtComposes("", -1, 0);
            line.lineOpen(false);
        }
    }

    /** Input methods report an empty composition also when nothing was composed: that redraws nothing. */
    @Test
    void anEmptyCompositionWhereNoneWasRedrawsNothing() throws Exception {
        line.lineOpen(true);
        asksForItsPlace();
        swtComposesUnderlined("か", 0);
        replacing("か", 0, 0);
        assertFalse(anEmptyCompositionKeepsTheLineAsDrawn(), "the end of one redraws");
        assertTrue(anEmptyCompositionKeepsTheLineAsDrawn(), "nothing was composed");
    }

    /** The first line is half scrolled away, or a screen away, when the composition ends: it has no underline either. */
    @Test
    void aLineScrolledAwayMeanwhileKeepsNoUnderline() throws Exception {
        widget.setText("the document\n".repeat(60));
        for (int pixels : new int[] { widget.getLineHeight() / 2, widget.getLineHeight() }) {
            widget.setTopPixel(0);
            line.lineOpen(true);
            asksForItsPlace();
            swtComposesUnderlined("今日", 0);
            replacing("今日", 0, 0);
            widget.setStyleRange(new StyleRange(4, 3, widget.getDisplay().getSystemColor(SWT.COLOR_RED), null));
            assertEquals("th", underlined(0));
            widget.setTopPixel(pixels);
            assertEquals("th", underlined(0), "kept as laid out, " + pixels + " pixels down");
            swtComposes("", 0, 0);
            replacing("", 0, 2);
            assertEquals("", underlined(0), pixels + " pixels down");
            swtComposes("", -1, 0);
        }
    }

    /**
     * Text above changes twice while the widget composes (a plug-in's timer): SWT looks for the composing text on
     * the next line then, which gets the underline if it is laid out anew. Not once the text is committed.
     */
    @Test
    void theNextLineKeepsNoUnderlineWhenTextAboveChangesMeanwhile() throws Exception {
        widget.setText("ab\nsecond");
        widget.setCaretOffset(2);
        asksForItsPlace();
        swtComposesUnderlined("きょう", 2);
        replacing("きょう", 2, 2);
        widget.replaceTextRange(0, 0, "x");
        widget.replaceTextRange(0, 0, "x");
        widget.setStyleRange(new StyleRange(widget.getOffsetAtLine(1), 1, widget.getDisplay().getSystemColor(SWT.COLOR_RED), null));
        assertNotEquals("", underlined(1), "where SWT looks for it");
        int place = widget.getIME().getCompositionOffset();
        swtComposes("きょう", place, 3);
        replacing("きょう", place, place + 3);
        assertEquals("xxab\nsecond", widget.getText(), "the key presses that follow type it");
        assertEquals("", underlined(0) + underlined(1));
    }

    /** GTK keeps the place of an emptied composition: a plain key after the switch to Eclipse mode redraws nothing. */
    @Test
    void aKeyAfterAnEmptiedCompositionRedrawsNothing() throws Exception {
        line.lineOpen(true);
        asksForItsPlace();
        swtComposesUnderlined("か", 0);
        replacing("か", 0, 0);
        swtComposes("", 0, 0);
        replacing("", 0, 1);
        line.lineOpen(false);
        TextStyle mark = new TextStyle();
        mark.underline = true;
        layoutOf(0).setStyle(mark, 4, 4);
        swtComposes("x", 0, 1);
        replacing("x", 0, 0);
        assertEquals("d", underlined(0), "as drawn before");
    }

    /** The line as drawn is marked with a style of the test's: it goes with a redraw. */
    private boolean anEmptyCompositionKeepsTheLineAsDrawn() throws Exception {
        TextStyle mark = new TextStyle();
        mark.underline = true;
        layoutOf(0).setStyle(mark, 4, 4);
        swtComposes("", 0, 0);
        replacing("", 0, 0);
        return "d".equals(underlined(0));
    }

    /** {@link #swtComposes}, {@code text} at {@code start}, underlined as an input method has it drawn. */
    private void swtComposesUnderlined(String text, int start) throws Exception {
        swtComposes(text, start, 0);
        TextStyle underline = new TextStyle();
        underline.underline = true;
        for (var value : java.util.Map.of("ranges", new int[] { 0, text.length() - 1 }, "styles", new TextStyle[] { underline }).entrySet()) {
            var field = IME.class.getDeclaredField(value.getKey());
            field.setAccessible(true);
            field.set(widget.getIME(), value.getValue());
        }
    }

    /** The characters of a line that are drawn underlined. */
    private String underlined(int line) throws Exception {
        TextLayout layout = layoutOf(line);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < layout.getText().length(); i++) {
            TextStyle style = layout.getStyle(i);
            if (style != null && style.underline) {
                result.append(layout.getText().charAt(i));
            }
        }
        return result.toString();
    }

    /**
     * What {@code StyledText} draws a line from. It keeps it until something changes the line, and
     * says so nowhere: read from its renderer, which every system shares.
     */
    private TextLayout layoutOf(int line) throws Exception {
        var renderer = StyledText.class.getDeclaredField("renderer");
        renderer.setAccessible(true);
        var layout = renderer.getType().getDeclaredMethod("getTextLayout", int.class);
        layout.setAccessible(true);
        return (TextLayout) layout.invoke(renderer.get(widget), line);
    }

    /** か composed into the document by the widget itself, at offset 3: "theか document". */
    private void widgetComposesAt3() throws Exception {
        widget.setCaretOffset(3);
        assertEquals(3, asksForItsPlace().start);
        compose("か", 3, 3);
        assertEquals("theか document", widget.getText());
    }

    /** One step of a composition of the widget's own: {@code text} replaces what stands from {@code start} to {@code end}. */
    private void compose(String text, int start, int end) throws Exception {
        swtComposes(text, start, 0);
        assertEquals(SWT.ImeComposition, replacing(text, start, end).type, "it reaches the widget");
    }

    /** SWT asks where a composition goes, as it does before a new one; the answer is the event's. */
    private Event asksForItsPlace() {
        Event place = new Event();
        place.detail = SWT.COMPOSITION_SELECTION;
        widget.getIME().notifyListeners(SWT.ImeComposition, place);
        return place;
    }

    /** SWT's own record of a composition, which only a real input method sets: its fields are written. */
    private void swtComposes(String text, int start, int committed) throws Exception {
        IME ime = widget.getIME();
        for (var value : java.util.Map.<String, Object>of("text", text, "startOffset", start, "commitCount", committed,
                "caretOffset", text.length()).entrySet()) {
            var field = IME.class.getDeclaredField(value.getKey());
            field.setAccessible(true);
            field.set(ime, value.getValue());
        }
    }

    /**
     * An event of a composition that stands for the document's text from {@code start} to {@code end},
     * sent as SWT sends it: to the widget's {@code IME}, where {@code StyledText} listens, so that one
     * let through changes the document.
     */
    private Event replacing(String text, int start, int end) {
        Event e = new Event();
        e.detail = SWT.COMPOSITION_CHANGED;
        e.text = text;
        e.start = start;
        e.end = end;
        e.doit = true;
        widget.getIME().notifyListeners(SWT.ImeComposition, e);
        return e;
    }

    /** Linux: GTK's call that ends the input method's composition is found by reflection on this SWT. */
    @Test
    @EnabledOnOs(OS.LINUX)
    void onLinuxSwtsGtkCallToEndACompositionIsFound() {
        assertTrue(LineInputMethod.resetInputMethod(widget), "Composite.imHandle and gtk_im_context_reset found");
    }

    /** Disposed, it leaves nothing on the widget, which outlives it when the editor is attached again. */
    @Test
    void disposedItLeavesNoListenerOnTheWidget() {
        int before = widget.getListeners(SWT.Dispose).length;
        LineInputMethod asking = new LineInputMethod(widget, () -> CURSOR, pasted::add, on -> { }, () -> true, null);
        assertEquals(before + 1, widget.getListeners(SWT.Dispose).length);
        asking.dispose();
        assertEquals(before, widget.getListeners(SWT.Dispose).length);
    }

    /** A press Neovim's mouse took ends a composition, unsent; with the filters off it does nothing. */
    @Test
    void aPressNeovimTookEndsTheCompositionUnsent() {
        line.endComposition(); // nothing on, nothing composing: no effect
        line.lineOpen(true);
        line.composed("か", 0);
        line.endComposition();
        assertFalse(line.boxForTests().getVisible(), "the box goes");
        line.composed("か", 0);
        line.composed("可", 1);
        assertEquals(List.of("可"), pasted, "a new composition is sent at its commit, the old one never");
    }

    /** A click while composing ends the composition: nothing is sent, the box goes. */
    @Test
    void aClickEndsTheCompositionUnsent() {
        line.lineOpen(true);
        line.composed("か", 0);
        Event click = new Event();
        click.button = 1;
        widget.notifyListeners(SWT.MouseDown, click);
        assertEquals(List.of(), pasted);
        assertFalse(line.boxForTests().getVisible());
    }

    /**
     * Windows: the calls that cancel the input method's composition, SWT's internal Win32
     * {@code ImmGetContext}, {@code ImmNotifyIME} and {@code ImmReleaseContext}, are found by
     * reflection on this SWT, and run without throwing (this window has no composition, so they
     * cancel nothing). A later SWT without them makes this fail, not the plug-in: there it only
     * leaves the composition open, as before. Whether a click closes the Microsoft IME's candidate
     * list needs a real input method (docs/MANUAL_CHECKS.md, {@code ime-keys} step 2).
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void onWindowsSwtsWin32CallsToCancelACompositionAreFound() {
        assertTrue(LineInputMethod.cancelComposition(widget), "ImmGetContext, ImmNotifyIME and ImmReleaseContext found");
        assertEquals("the document", widget.getText());
    }

    /**
     * macOS: a composition the plug-in ended (by a click, or the focus leaving) is over for SWT
     * too, so the next key's commit deletes nothing in the document. Cocoa's calls on the widget's
     * own view stand in for the input method: {@code setMarkedText:selectedRange:} composes
     * {@code 今日} as it would (through SWT's {@code IME}, into the filter, which answers that the
     * composition begins at offset 0), and {@code insertText:} after the line has closed is the next
     * key. Without the empty composing text that ends SWT's composition, that key deleted the
     * document's first two characters: {@code "e document"}.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacAClickEndsSwtsCompositionToo() throws Exception {
        assertTheNextKeyDeletesNothingAfter(() -> {
            Event click = new Event();
            click.button = 1;
            widget.notifyListeners(SWT.MouseDown, click);
        });
    }

    /** macOS: as {@link #onMacAClickEndsSwtsCompositionToo}, for the focus leaving. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacTheFocusLeavingEndsSwtsCompositionToo() throws Exception {
        assertTheNextKeyDeletesNothingAfter(() -> widget.notifyListeners(SWT.FocusOut, new Event()));
    }

    private void assertTheNextKeyDeletesNothingAfter(Runnable ending) throws Exception {
        line.lineOpen(true);
        cocoa("setMarkedText:selectedRange:", "今日", 2);
        assertEquals(1, cocoa("hasMarkedText"), "SWT composes, as with an input method");
        assertTrue(line.boxForTests().getVisible(), "the composing text is shown at the line");
        ending.run();
        assertFalse(line.boxForTests().getVisible(), "the plug-in's composition ended");
        assertEquals(0, cocoa("hasMarkedText"), "SWT's composition ended with the plug-in's");
        assertEquals("", widget.getIME().getText());
        line.lineOpen(false);
        cocoa("insertText:", "x", -1);
        assertEquals("the document", widget.getText(), "the next key's commit deleted no text");
        assertEquals(List.of(), pasted, "nothing reached the line");
    }

    /**
     * macOS: text Eclipse typed goes to Neovim while something is composed in it. The composing text is out,
     * SWT's composition is over, and the event that ended it (kept from the widget by
     * {@link CompositionLeftover}, with the filters off) changed nothing; the next one is the widget's again.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacTheWidgetsCompositionEndsBeforeTypedTextIsHandedOver() throws Exception {
        cocoaComposesInTheWidgetAt3();
        line.beforeHandOver();
        assertSwtsCompositionIsOverAndTheNextKeyDeletesNothing();
        assertEquals(3, widget.getCaretOffset(), "the caret where the composition stood");
        cocoa("setMarkedText:selectedRange:", "か", 1);
        assertEquals("theか document", widget.getText(), "a new one is the widget's, if the insert goes on");
    }

    /** macOS: as {@link #onMacAClickEndsSwtsCompositionToo}, for a float that is gone, then Eclipse mode. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacAFloatThatIsGoneEndsSwtsCompositionToo() throws Exception {
        line.follow(true, LineComposition.Place.of(false, 5, false));
        cocoa("setMarkedText:selectedRange:", "今日", 2);
        assertEquals(1, cocoa("hasMarkedText"), "SWT composes, as with an input method");
        line.follow(true, LineComposition.Place.of(false, -1, false));
        assertEquals(0, cocoa("hasMarkedText"), "ended with the float, the filters still on");
        line.lineOpen(false);
        assertSwtsCompositionIsOverAndTheNextKeyDeletesNothing();
    }

    /** macOS: as {@link #aCompositionOfTheWidgetsLeavesNoUnderlineOnTheLettersAfterIt}, with SWT's own IME, through Cocoa. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacACompositionThePlugInEndsLeavesNoUnderline() throws Exception {
        for (Runnable ending : List.<Runnable>of(() -> line.lineOpen(true), () -> line.beforeHandOver())) {
            cocoaComposesInTheWidgetAt3();
            ending.run();
            assertEquals("the document", widget.getText());
            assertFalse(drawnDifferentlyAnew(), "the letters after it");
            line.lineOpen(false);
        }
        line.lineOpen(true);
        for (Runnable ending : List.<Runnable>of(this::clickInTheText, () -> line.lineOpen(false))) {
            line.lineOpen(true);
            cocoa("setMarkedText:selectedRange:", "今日", 2);
            widget.setStyleRange(new StyleRange(4, 3, widget.getDisplay().getSystemColor(SWT.COLOR_RED), null));
            assertTrue(drawnAsComposing(), "drawn anew while composing");
            ending.run();
            assertFalse(drawnDifferentlyAnew(), "where SWT held it");
        }
    }

    private void clickInTheText() {
        Event click = new Event();
        click.button = 1;
        widget.notifyListeners(SWT.MouseDown, click);
    }

    /** Whether the first characters have another style than the text's: SWT's for a composition. */
    private boolean drawnAsComposing() {
        try {
            return layoutOf(0).getStyle(0) != null;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** Whether the first line's styles, as drawn, are others than those it has when it is drawn anew. */
    private boolean drawnDifferentlyAnew() throws Exception {
        List<TextStyle> drawn = stylesOfLine1();
        widget.redraw();
        return !drawn.equals(stylesOfLine1());
    }

    private List<TextStyle> stylesOfLine1() throws Exception {
        TextLayout layout = layoutOf(0);
        List<TextStyle> styles = new ArrayList<>();
        for (int i = 0; i < layout.getText().length(); i++) {
            styles.add(layout.getStyle(i));
        }
        return styles;
    }

    /** macOS: the keys become Neovim's while the widget composes, then Eclipse's again. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacTheWidgetsCompositionEndsWhenTheKeysAreNeovims() throws Exception {
        cocoaComposesInTheWidgetAt3();
        line.lineOpen(true);
        assertEquals("the document", widget.getText(), "the composing text left at once");
        line.lineOpen(false);
        assertSwtsCompositionIsOverAndTheNextKeyDeletesNothing();
    }

    /**
     * macOS: the composing text was changed by someone else, so it is not taken out, and the user has text
     * selected elsewhere: ending the composition changes neither.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacEndingAChangedCompositionKeepsASelectionElsewhere() throws Exception {
        cocoaComposesInTheWidgetAt3();
        widget.replaceTextRange(3, 1, "z");
        widget.setSelection(6, 9);
        line.beforeHandOver();
        assertEquals(0, cocoa("hasMarkedText"));
        assertEquals("thez日 document", widget.getText());
        assertEquals("doc", widget.getSelectionText());
    }

    /**
     * macOS: the same, but SWT has let go of the composition already (an input method may empty its text
     * as it is told to drop it). SWT would take one more empty text for a new composition: it asks where that
     * stands, the widget answers with the selection, and the selected text would be replaced with nothing.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacACompositionSwtHasLetGoOfIsNotEndedAgain() throws Exception {
        cocoaComposesInTheWidgetAt3();
        widget.replaceTextRange(3, 1, "z");
        widget.setSelection(6, 9);
        swtComposes("", -1, 0);
        line.beforeHandOver();
        assertEquals("thez日 document", widget.getText());
        assertEquals("doc", widget.getSelectionText());
    }

    /**
     * macOS: <em>Look Up</em> (Ctrl+Cmd+D) in Visual mode gets the selected text, as in Eclipse mode, asked
     * as macOS asks for it. With "nothing selected" for an answer it found no word.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacLookUpFindsTheSelectedTextInVisualMode() throws Exception {
        widget.setSelection(4, 12);
        assertEquals("document", cocoaText(4, 8), "Eclipse mode");
        line.lineOpen(true);
        assertEquals("document", cocoaText(4, 8), "Visual mode");
        assertEquals("cum", cocoaText(6, 3), "a part of it");
        assertNull(cocoaText(0, 3), "text that is not selected, as in Eclipse mode");
        Event point = asks(SWT.COMPOSITION_OFFSET, widget.getLocationAtOffset(6));
        assertEquals(6, point.index + point.count, "the character under the pointer");
    }

    /** macOS: the answers stay "nothing selected" without a selection, on the line, in a float and for a block. */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacOnlyASelectionInTheTextIsAnswered() throws Exception {
        line.lineOpen(true);
        assertNull(cocoaText(4, 8), "Normal mode: nothing selected");
        widget.setSelection(4, 12);
        line.follow(true, LineComposition.Place.of(true, -1, false));
        assertNull(cocoaText(4, 8), "the : line");
        assertEquals(0, asks(SWT.COMPOSITION_OFFSET, widget.getLocationAtOffset(6)).index);
        line.follow(true, LineComposition.Place.of(false, 5, false));
        assertNull(cocoaText(4, 8), "a float");
        line.follow(true, LineComposition.Place.of(false, -1, false));
        assertEquals("document", cocoaText(4, 8), "the text again");
        widget.setText("one two\nsix ten");
        widget.setBlockSelection(true);
        widget.setBlockSelectionBounds(new Rectangle(0, 0, 30, widget.getLineHeight() * 2));
        assertNull(cocoaText(0, 3), "a block: its text is not one piece of the document");
    }

    /**
     * macOS: a composition begun in Visual mode, which SWT holds at the selection, never changes the
     * document: not while it goes on, not at its commit, and not with the next key after a click, in Eclipse
     * mode or in an insert.
     */
    @Test
    @EnabledOnOs(OS.MAC)
    void onMacACompositionBegunInVisualModeKeepsTheSelectedText() throws Exception {
        cocoaComposesOverTheSelection();
        cocoa("insertText:", "今日", -1);
        assertEquals("the document", widget.getText(), "committed");
        assertEquals(List.of("今日"), pasted, "to Neovim, once");
        assertEquals("document", cocoaText(4, 8), "over: the selection is the answer again");
        pasted.clear();

        cocoaComposesOverTheSelection();
        Event click = new Event();
        click.button = 1;
        widget.notifyListeners(SWT.MouseDown, click);
        assertEquals(-1, widget.getIME().getCompositionOffset(), "a click ends it");
        line.lineOpen(false);
        assertEquals("the document", widget.getText());

        line.lineOpen(true);
        cocoaComposesOverTheSelection();
        line.lineOpen(false); // Eclipse mode, or an insert Eclipse types
        assertEquals("document", widget.getSelectionText(), "the selection is still there");
        assertSwtsCompositionIsOverAndTheNextKeyDeletesNothing();
    }

    /** {@code 今日} composed for Neovim, through Cocoa, with "document" selected. */
    private void cocoaComposesOverTheSelection() throws Exception {
        line.lineOpen(true);
        widget.setSelection(4, 12);
        cocoa("setMarkedText:selectedRange:", "今", 1);
        cocoa("setMarkedText:selectedRange:", "今日", 2);
        assertEquals("the document", widget.getText(), "composing");
        assertTrue(line.composing());
        assertNull(cocoaText(4, 8), "nothing is selected while composing");
        Event place = asks(SWT.COMPOSITION_SELECTION, new Point(0, 0));
        assertEquals(widget.getIME().getCompositionOffset(), place.start, "one place, the one SWT holds");
        assertEquals(place.start, place.end);
    }

    /** SWT's question {@code detail} at {@code at}, sent as SWT's {@code IME} sends it. */
    private Event asks(int detail, Point at) {
        Event e = new Event();
        e.detail = detail;
        e.x = at.x;
        e.y = at.y;
        widget.getIME().notifyListeners(SWT.ImeComposition, e);
        return e;
    }

    /**
     * The document's text that the widget's Cocoa view gives macOS for {@code length} characters at
     * {@code start} ({@code attributedSubstringFromRange:}, the one SWT's view answers), or {@code null}
     * for none.
     */
    private String cocoaText(int start, int length) throws ReflectiveOperationException {
        Object view = org.eclipse.swt.widgets.Control.class.getField("view").get(widget);
        long id = view.getClass().getField("id").getLong(view);
        Class<?> os = Class.forName("org.eclipse.swt.internal.cocoa.OS");
        Class<?> nsRange = Class.forName("org.eclipse.swt.internal.cocoa.NSRange");
        Class<?> nsAttributed = Class.forName("org.eclipse.swt.internal.cocoa.NSAttributedString");
        long sel = (long) os.getMethod("sel_registerName", String.class).invoke(null, "attributedSubstringFromRange:");
        Object range = nsRange.getConstructor().newInstance();
        nsRange.getField("location").setLong(range, start);
        nsRange.getField("length").setLong(range, length);
        long text = (long) os.getMethod("objc_msgSend", long.class, long.class, nsRange).invoke(null, id, sel, range);
        if (text == 0) {
            return null;
        }
        Object string = nsAttributed.getMethod("string").invoke(nsAttributed.getConstructor(long.class).newInstance(text));
        return (String) string.getClass().getMethod("getString").invoke(string);
    }

    /** {@code 今日} composed into the document by the widget itself, through Cocoa: "the今日 document". */
    private void cocoaComposesInTheWidgetAt3() throws Exception {
        widget.setCaretOffset(3);
        cocoa("setMarkedText:selectedRange:", "今日", 2);
        assertEquals("the今日 document", widget.getText());
    }

    private void assertSwtsCompositionIsOverAndTheNextKeyDeletesNothing() throws Exception {
        assertEquals(0, cocoa("hasMarkedText"), "SWT's composition ended with the plug-in's");
        assertEquals(-1, widget.getIME().getCompositionOffset());
        cocoa("insertText:", "x", -1);
        assertEquals("the document", widget.getText(), "the next key's commit deleted no text");
        assertEquals(List.of(), pasted, "nothing reached Neovim");
    }

    /** {@code [view selector]} on the widget's Cocoa view (see the next method). */
    private long cocoa(String selector) throws ReflectiveOperationException {
        return cocoa(selector, null, -1);
    }

    /**
     * {@code [view selector]}, or {@code [view selector string]} (with the selected range
     * {@code (selected, 0)} when {@code selected} is not -1), on the widget's Cocoa view, through
     * SWT's internal classes: by reflection, since this module compiles on every system.
     */
    private long cocoa(String selector, String string, int selected) throws ReflectiveOperationException {
        return cocoa(widget, selector, string, selected);
    }

    /** The same on any control's view. */
    static long cocoa(org.eclipse.swt.widgets.Control control, String selector, String string, int selected)
            throws ReflectiveOperationException {
        Object view = org.eclipse.swt.widgets.Control.class.getField("view").get(control);
        long id = view.getClass().getField("id").getLong(view);
        Class<?> os = Class.forName("org.eclipse.swt.internal.cocoa.OS");
        long sel = (long) os.getMethod("sel_registerName", String.class).invoke(null, selector);
        if (string == null) {
            return (long) os.getMethod("objc_msgSend", long.class, long.class).invoke(null, id, sel);
        }
        Class<?> nsString = Class.forName("org.eclipse.swt.internal.cocoa.NSString");
        long text = nsString.getField("id").getLong(nsString.getMethod("stringWith", String.class).invoke(null, string));
        if (selected == -1) {
            return (long) os.getMethod("objc_msgSend", long.class, long.class, long.class).invoke(null, id, sel, text);
        }
        Class<?> nsRange = Class.forName("org.eclipse.swt.internal.cocoa.NSRange");
        Object range = nsRange.getConstructor().newInstance();
        nsRange.getField("location").setLong(range, selected);
        return (long) os.getMethod("objc_msgSend", long.class, long.class, long.class, nsRange).invoke(null, id, sel, text, range);
    }

    /**
     * The systems open the candidate list at the widget's caret: while composing, the caret sits at
     * the line's cursor; when the line closes it is back where it was.
     */
    @Test
    void theCaretFollowsTheLineWhileComposing() {
        Point before = widget.getCaret().getLocation();
        line.lineOpen(true);
        line.composed("か", 0);
        assertEquals(new Point(CURSOR.x, CURSOR.y), widget.getCaret().getLocation(), "at the line's cursor");
        line.composed("可", 1);
        line.lineOpen(false);
        assertEquals(before, widget.getCaret().getLocation(), "back after the line closed");
    }

    /**
     * Neovim redraws the text while a composition goes on (new highlights, a scroll, the caret
     * offset set): StyledText puts its caret back at the text, and the repaint that follows puts it
     * at the line's cursor again, where the systems keep the candidate list.
     */
    @Test
    void theCaretStaysAtTheLineWhenTheTextIsRedrawnWhileComposing() {
        widget.setText("the document\n".repeat(40));
        line.lineOpen(true);
        line.composed("か", 0);
        Point atCursor = new Point(CURSOR.x, CURSOR.y);
        assertEquals(atCursor, widget.getCaret().getLocation());

        widget.setCaretOffset(5); // CaretSync, say
        widget.setStyleRange(new StyleRange(0, 3, widget.getDisplay().getSystemColor(SWT.COLOR_RED), null));
        widget.setTopIndex(3); // a scroll
        assertNotEquals(atCursor, widget.getCaret().getLocation(), "StyledText moved it to the text");
        repaint();
        assertEquals(atCursor, widget.getCaret().getLocation(), "back at the line's cursor after the repaint");

        line.composed("可", 1); // committed: nothing composed, the caret is StyledText's again
        widget.setTopIndex(5);
        repaint();
        Point placedByStyledText = widget.getCaret().getLocation();
        assertNotEquals(atCursor, placedByStyledText, "not held there once the composition is over");
        line.lineOpen(false);
        assertEquals(placedByStyledText, widget.getCaret().getLocation(),
                "the line closed: StyledText's latest place stays, not the one from before the scroll");
    }

    /**
     * The repaint those changes queue, sent by hand: this shell is never shown, and a real paint
     * comes when the system's frame clock says (GTK), or not at all on a locked screen (macOS).
     */
    private void repaint() {
        Event paint = new Event();
        paint.gc = new GC(widget);
        try {
            widget.notifyListeners(SWT.Paint, paint);
        } finally {
            paint.gc.dispose();
        }
    }

    /**
     * Two compositions on one line, Neovim's cursor moved on between them: the caret goes back to
     * where StyledText had put it before the first, not to the first composition's cell.
     */
    @Test
    void aSecondCompositionKeepsThePlaceToGoBackTo() {
        AtomicReference<Rectangle> cell = new AtomicReference<>(CURSOR);
        LineInputMethod moving = new LineInputMethod(widget, cell::get, pasted::add);
        Point before = widget.getCaret().getLocation();
        moving.lineOpen(true);
        moving.composed("か", 0);
        moving.composed("可", 1); // committed: Neovim's cursor moves on along the line
        cell.set(new Rectangle(CURSOR.x + 16, CURSOR.y, CURSOR.width, CURSOR.height));
        moving.composed("き", 0);
        assertEquals(new Point(CURSOR.x + 16, CURSOR.y), widget.getCaret().getLocation());
        moving.lineOpen(false);
        assertEquals(before, widget.getCaret().getLocation(), "back where StyledText had it, not at the first cell");
        moving.dispose();
    }

    /**
     * In a float the widget has no caret ({@code CursorStyleController} hid Eclipse's): while
     * composing it has the stand-in, at the cursor's cell, where the systems open the candidate
     * list; at the commit it goes, and Eclipse's caret, back when the float closes, was not moved.
     */
    @Test
    void inAFloatTheStandInIsAtTheCursorWhileComposing() {
        CursorStyleController style = new CursorStyleController(widget);
        LineInputMethod inFloat = new LineInputMethod(widget, () -> CURSOR, pasted::add, style::composing, null, null);
        Caret eclipses = widget.getCaret();
        Point before = eclipses.getLocation();
        style.setHidden(true); // a float has the keys
        inFloat.lineOpen(true);
        inFloat.composed("か", 0);
        Caret standIn = widget.getCaret();
        assertNotNull(standIn, "a caret for the candidate list");
        assertNotSame(eclipses, standIn);
        assertEquals(new Point(CURSOR.x, CURSOR.y), standIn.getLocation(), "at the cursor's cell");
        inFloat.composed("可", 1); // committed: the composition is over
        assertNull(widget.getCaret(), "no caret again once nothing is composed");
        style.setHidden(false); // the float closes
        inFloat.lineOpen(false);
        assertSame(eclipses, widget.getCaret());
        assertEquals(before, eclipses.getLocation(), "Eclipse's caret was not moved");
        inFloat.dispose();
        style.dispose();
    }

    /**
     * Neovim's cursor cell not known yet (the float's canvas not made): no stand-in, which would
     * stay where StyledText put it, in the text, with no composing box over it.
     */
    @Test
    void withoutACursorCellAFloatGetsNoStandIn() {
        CursorStyleController style = new CursorStyleController(widget);
        LineInputMethod noCell = new LineInputMethod(widget, () -> null, pasted::add, style::composing, null, null);
        style.setHidden(true);
        noCell.lineOpen(true);
        noCell.composed("か", 0);
        assertNull(widget.getCaret(), "no caret in the text");
        noCell.lineOpen(false);
        noCell.dispose();
        style.dispose();
    }
}
