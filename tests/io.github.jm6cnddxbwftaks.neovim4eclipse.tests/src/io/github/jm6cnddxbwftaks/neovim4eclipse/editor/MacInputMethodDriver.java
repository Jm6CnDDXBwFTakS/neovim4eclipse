// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.EndToEndTestBase.TIMEOUT_MS;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.Assumptions;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;

/**
 * macOS' {@link InputMethodDriver}: Apple's own Japanese input method (<i>Japanese – Romaji</i>).
 *
 * <p><b>Keys that only this program gets.</b> A key sent through the system, as {@code Display.post} sends
 * one, needs the Accessibility permission on macOS, which lets the program that has it control the whole
 * Mac. So the keys and clicks here are events the test puts into its own application's queue
 * ({@code [NSApp postEvent:atStart:]}). No other application can get one, whatever is in front, and the mouse
 * pointer stays where it is. From the queue on they go a real key's way: SWT takes them, its view asks
 * Cocoa what they mean, and Cocoa asks the input method. Not covered: the part before the queue, the
 * system's.
 *
 * <p>The input method wants a key as the system describes it, a {@code CGEvent} (made here, never posted),
 * wrapped in an {@code NSEvent}: one made by {@code NSEvent}'s own {@code keyEventWithType:...} reaches the
 * editor as a plain letter, uncomposed (measured).
 *
 * <p><b>The input context.</b> Cocoa's {@code NSTextInputContext} connects a view with the input method. In
 * an Eclipse a person started, macOS activates the editor's by itself. In the test Eclipse it does not
 * (measured; why is not known), and keys come in uncomposed; again so once the plug-in has ended a
 * composition. In a plain SWT window neither happens, with the same calls. So this driver activates the
 * context itself, for the first key and after a composition it did not end ({@link #activate}). What that
 * hides: should the plug-in ever leave the context of an Eclipse a person started inactive, these tests
 * would still pass; card {@code ime-keys} composes again after such an end (docs/MANUAL_CHECKS.md).
 *
 * <p><b>What it may touch.</b> The input source, the entry in the menu bar's input menu. It is the whole
 * system's, or the application's with <i>Automatically switch to a document's input source</i>; {@link
 * #restore} puts back the one the run found. No input source is added: without <i>Japanese – Romaji</i>
 * (<i>System Settings → Keyboard → Input Sources</i>) the tests skip. The input method learns the words
 * the tests keep (今日 and the like), as from your own typing.
 *
 * <p>The Cocoa and Carbon calls go through JNA, as {@link MicrosoftImeDriver}'s Win32 calls do; JNA is
 * loaded only when a driver that uses it runs. All of them on the UI thread, which on macOS is the main
 * thread: the input source calls (TIS) allow no other.
 */
final class MacInputMethodDriver implements InputMethodDriver {

    /** Romaji typing in hiragana, of Apple's Japanese input method: the end of its input source's id. */
    private static final String JAPANESE = ".RomajiTyping.Japanese";

    /** Virtual key codes ({@code kVK_...} in Carbon's {@code Events.h}): the same on every keyboard layout. */
    private static final int KEY_RETURN = 0x24;
    private static final int KEY_SPACE = 0x31;
    private static final int KEY_DELETE = 0x33; // the one other systems call Backspace
    private static final int KEY_ESCAPE = 0x35;

    /** {@code kCGEventFlagMaskShift}, {@code kCGEventFlagMaskCommand}. */
    private static final long SHIFT = 1L << 17;
    private static final long COMMAND = 1L << 20;

    /** {@code NSEventTypeLeftMouseDown}, {@code NSEventTypeLeftMouseUp}. */
    private static final long[] MOUSE_DOWN_UP = { 1, 2 };

    /** How long a Return or Esc that should end the composition is given before a second one ({@link #end}). */
    private static final long SECOND_PRESS_MS = 500;

    /** The input source the run found at its first test, for {@link #restore}. */
    private static String sourceBefore;

    private final StyledText widget;
    private final Display display;
    /** The input context {@link #activate} activated; {@code null}: the next key activates its own. */
    private Pointer active;
    /** Whether something was composed after the last key: gone by the next one, someone else ended it. */
    private boolean composed;

    MacInputMethodDriver(StyledText widget) {
        this.widget = widget;
        this.display = widget.getDisplay();
        if (sourceBefore == null) {
            sourceBefore = currentSource();
        }
    }

    static void requireJapanese() {
        Assumptions.assumeTrue(japaneseSource() != null, "no Japanese input method on this Mac: add Japanese - Romaji in"
                + " System Settings > Keyboard > Input Sources to run these tests");
    }

    @Override
    public void japanese() {
        requireInFront("the Japanese input method");
        select(japaneseSource());
    }

    @Override
    public void direct() {
        // The layout itself, also when the run found an input method on: its own, or the last one used.
        select(sourceId(carbon("TISCopyCurrentASCIICapableKeyboardLayoutInputSource"), true));
    }

    @Override
    public void restore() {
        select(sourceBefore); // whatever is in front: the calls need no window
    }

    private void select(String source) {
        if (!source.equals(currentSource())) {
            requireSelected(source);
            waitUntil("the input source " + source, TIMEOUT_MS, () -> source.equals(currentSource()));
            UiTestSupport.runUntilIdle(TIMEOUT_MS);
            active = null;
        }
    }

    // --- keys and clicks -------------------------------------------------------------------------

    @Override
    public void press(String... keys) {
        for (String key : keys) {
            switch (key) {
                case "space" -> stroke(KEY_SPACE, 0);
                case "Return" -> stroke(KEY_RETURN, 0);
                case "Escape" -> stroke(KEY_ESCAPE, 0);
                case "BackSpace" -> stroke(KEY_DELETE, 0);
                case "shift+Insert" -> stroke(keyFor('v').code(), COMMAND); // Eclipse's Paste on macOS
                default -> fail("no macOS key for the X name " + key);
            }
        }
    }

    @Override
    public void type(String characters) {
        for (char c : characters.toCharArray()) {
            Key key = keyFor(c);
            stroke(key.code(), key.shift() ? SHIFT : 0);
        }
    }

    /** With the list open, the first Return may only close it (Apple's input method, also outside Eclipse). */
    @Override
    public void keep() {
        end("Return", !lists().isEmpty());
    }

    /** The first Esc may only close the list, or take back what Live Conversion made of the kana. */
    @Override
    public void drop() {
        end("Escape", true);
    }

    /** Presses {@code key}, and if it {@code mayTakeTwo} once more, only while something is still composed: a further one would be Neovim's. */
    private void end(String key, boolean mayTakeTwo) {
        press(key);
        if (mayTakeTwo && !UiTestSupport.waitUntilOrGiveUp(SECOND_PRESS_MS, () -> !composing())) {
            press(key);
        }
    }

    private void stroke(int code, long modifiers) {
        requireInFront("the key " + code);
        activate();
        for (boolean down : new boolean[] { true, false }) {
            Pointer key = GRAPHICS.getFunction("CGEventCreateKeyboardEvent")
                    .invokePointer(new Object[] { null, (short) code, bool(down) });
            GRAPHICS.getFunction("CGEventSetFlags").invokeVoid(new Object[] { key, modifiers }); // not what you hold down now
            post(send(cocoaClass("NSEvent"), "eventWithCGEvent:", key));
            GRAPHICS.getFunction("CFRelease").invokeVoid(new Object[] { key });
            UiTestSupport.runUntilIdle(TIMEOUT_MS);
        }
        composed = composing();
    }

    /**
     * Activates the input context the next key goes to, where macOS does not (the class comment). Not before
     * each key: that ends a composition SWT does not know of, as in a canvas with no {@code IME} object
     * ({@code hasMarkedText} answers no there), and its {@code k} {@code a} came in as two letters.
     */
    private void activate() {
        Pointer context = context();
        if (!context.equals(active) || composed && !composing()) {
            send(context, "activate");
            active = context;
        }
    }

    /** {@inheritDoc} The event names the test's window and the place in it, counted from its lower left corner. */
    @Override
    public void click(Point at) {
        requireInFront("a click");
        Rectangle window = widget.getShell().getBounds();
        for (long type : MOUSE_DOWN_UP) {
            post(send(cocoaClass("NSEvent"),
                    "mouseEventWithType:location:modifierFlags:timestamp:windowNumber:context:eventNumber:clickCount:pressure:",
                    type, (double) (at.x - window.x), (double) (window.y + window.height - at.y), 0L,
                    System.nanoTime() / 1e9, windowNumber(widget.getShell()), null, 0L, 1L, 1f));
        }
        UiTestSupport.runUntilIdle(TIMEOUT_MS);
    }

    private static void post(Pointer event) {
        send(send(cocoaClass("NSApplication"), "sharedApplication"), "postEvent:atStart:", event, bool(false));
    }

    /** No other program would get the key, but the input method serves only the one in front. */
    private void requireInFront(String what) {
        assertEquals(widget.getShell(), display.getActiveShell(), "not sent, " + what
                + ": the test's window is not in front (leave the Mac alone while these tests run)");
    }

    /**
     * Whether the view with the keyboard shows text that is only composed ({@code NSTextInputClient}'s "marked"
     * text). Asked only of a view that knows the question, a canvas's: any other (a tree you clicked on, a
     * dialog's button) would end the whole JVM with an Objective-C exception, Japanese still on.
     */
    private boolean composing() {
        Pointer view = view();
        Pointer question = selector("hasMarkedText");
        return (SEND.invokeLong(message(view, "respondsToSelector:", question)) & 0xFF) != 0
                && (sendForLong(view, "hasMarkedText") & 0xFF) != 0;
    }

    /** A key of the current keyboard layout, and whether its character needs Shift. */
    private record Key(int code, boolean shift) {
    }

    /**
     * The key that types {@code c} on the keyboard layout in use, which is also the one the input method reads
     * romaji with: on Dvorak {@code k} is another key than on QWERTY. Asked of the layout's own table.
     */
    private static Key keyFor(char c) {
        Pointer source = carbon("TISCopyCurrentKeyboardLayoutInputSource");
        try {
            Pointer data = CARBON.getFunction("TISGetInputSourceProperty")
                    .invokePointer(new Object[] { source, constant("kTISPropertyUnicodeKeyLayoutData") });
            assertTrue(data != null, "the keyboard layout has a table of its keys");
            Pointer layout = CARBON.getFunction("CFDataGetBytePtr").invokePointer(new Object[] { data });
            int keyboard = CARBON.getFunction("LMGetKbdType").invokeInt(new Object[0]) & 0xFF;
            for (boolean shift : new boolean[] { false, true }) {
                for (int code = 0; code < 0x80; code++) {
                    if (characterOf(layout, keyboard, code, shift) == c) {
                        return new Key(code, shift);
                    }
                }
            }
        } finally {
            CARBON.getFunction("CFRelease").invokeVoid(new Object[] { source });
        }
        return fail("no key for " + c + " on this keyboard layout");
    }

    private static char characterOf(Pointer layout, int keyboard, int code, boolean shift) {
        Memory text = new Memory(8);
        IntByReference deadKeys = new IntByReference();
        LongRef length = new LongRef();
        CARBON.getFunction("UCKeyTranslate").invokeInt(new Object[] { layout, (short) code, (short) 0 /* kUCKeyActionDown */,
                shift ? 2 : 0 /* shiftKey >> 8 */, keyboard, 1 /* kUCKeyTranslateNoDeadKeysMask */, deadKeys, 4L, length.at, text });
        return length.value() == 1 ? text.getChar(0) : '\0';
    }

    /** A C {@code unsigned long} the callee writes. */
    private static final class LongRef {
        private final Memory at = new Memory(8);

        LongRef() {
            at.setLong(0, 0);
        }

        long value() {
            return at.getLong(0);
        }
    }

    // --- what the input method shows -------------------------------------------------------------

    /** {@inheritDoc} macOS shows the list with the first Space, its first entry often the kana themselves. */
    @Override
    public boolean converted(String kana, Canvas box) {
        return listIsOpen(box);
    }

    /**
     * {@inheritDoc} With <i>Live Conversion</i>, on by default, macOS converts while you type: {@code kyou} shows
     * 今日 with no Space, or a word in katakana. A single kana stays as it is.
     */
    @Override
    public boolean shows(String kana, String composition) {
        return composition.equals(kana) || kana.length() > 1 && !composition.isEmpty()
                && composition.codePoints().allMatch(c -> c > 0x7F) // no letter still waiting for its vowel
                && composition.codePoints().anyMatch(c -> Character.isIdeographic(c)
                        || Character.UnicodeScript.of(c) == Character.UnicodeScript.KATAKANA);
    }

    @Override
    public boolean listIsAt(Canvas box) {
        Rectangle at = display.map(box.getParent(), null, box.getBounds());
        int row = at.height; // the tolerance: less than one row of text either way
        for (Rectangle list : lists()) {
            boolean beside = Math.abs(list.x - at.x) < 2 * row; // the list's own margin and its row numbers
            boolean under = Math.abs(list.y - (at.y + at.height)) < row;
            boolean over = Math.abs(list.y + list.height - at.y) < row;
            if (beside && (under || over)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean listIsOpen(Canvas box) {
        return !lists().isEmpty();
    }

    @Override
    public String describeList(Canvas box) {
        return lists() + " (the composition at " + display.map(box.getParent(), null, box.getBounds()) + ")";
    }

    /**
     * The input method's windows, in SWT's display coordinates. The list is drawn by the input method's own
     * process, but its window belongs to the program that is typed in, on a layer over the normal windows (20,
     * measured), and is none of SWT's. The window list names places, owners and layers to any program; only
     * titles and pictures need the Screen Recording permission.
     */
    private List<Rectangle> lists() {
        List<Long> shells = new ArrayList<>();
        for (Shell shell : display.getShells()) {
            shells.add(windowNumber(shell));
        }
        List<Rectangle> lists = new ArrayList<>();
        Pointer windows = GRAPHICS.getFunction("CGWindowListCopyWindowInfo")
                .invokePointer(new Object[] { 1 /* kCGWindowListOptionOnScreenOnly */, 0 });
        try {
            long count = sendForLong(windows, "count");
            for (long i = 0; i < count; i++) {
                Pointer window = send(windows, "objectAtIndex:", i);
                if (number(window, "kCGWindowOwnerPID") == ProcessHandle.current().pid() && number(window, "kCGWindowLayer") > 0
                        && !shells.contains(number(window, "kCGWindowNumber"))) {
                    Memory rect = new Memory(4 * 8);
                    GRAPHICS.getFunction("CGRectMakeWithDictionaryRepresentation")
                            .invokeInt(new Object[] { send(window, "objectForKey:", string("kCGWindowBounds")), rect });
                    lists.add(new Rectangle((int) rect.getDouble(0), (int) rect.getDouble(8), (int) rect.getDouble(16),
                            (int) rect.getDouble(24)));
                }
            }
        } finally {
            GRAPHICS.getFunction("CFRelease").invokeVoid(new Object[] { windows });
        }
        return lists;
    }

    private static long number(Pointer window, String key) {
        return sendForLong(send(window, "objectForKey:", string(key)), "longValue");
    }

    @Override
    public Process startAnotherApplication() {
        return OtherApplication.start(other -> (sendForLong(send(cocoaClass("NSApplication"), "sharedApplication"), "isActive") & 0xFF) == 0);
    }

    // --- Cocoa and Carbon, through JNA -----------------------------------------------------------

    private static final NativeLibrary OBJC = NativeLibrary.getInstance("objc");
    private static final NativeLibrary GRAPHICS = NativeLibrary.getInstance("CoreGraphics");
    private static final NativeLibrary CARBON = NativeLibrary.getInstance("Carbon");
    private static final Function SEND = OBJC.getFunction("objc_msgSend");

    private static Pointer cocoaClass(String name) {
        return OBJC.getFunction("objc_getClass").invokePointer(new Object[] { name });
    }

    private static Pointer send(Pointer receiver, String selector, Object... arguments) {
        return SEND.invokePointer(message(receiver, selector, arguments));
    }

    private static long sendForLong(Pointer receiver, String selector) {
        return SEND.invokeLong(message(receiver, selector));
    }

    private static Object[] message(Pointer receiver, String selector, Object... arguments) {
        Object[] all = new Object[arguments.length + 2];
        all[0] = receiver;
        all[1] = selector(selector);
        System.arraycopy(arguments, 0, all, 2, arguments.length);
        return all;
    }

    private static Pointer selector(String name) {
        return OBJC.getFunction("sel_registerName").invokePointer(new Object[] { name });
    }

    /** Objective-C's {@code BOOL}, one byte. */
    private static byte bool(boolean value) {
        return (byte) (value ? 1 : 0);
    }

    private static Pointer string(String text) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        Memory bytes = new Memory(utf8.length + 1L);
        bytes.write(0, utf8, 0, utf8.length);
        bytes.setByte(utf8.length, (byte) 0);
        return send(cocoaClass("NSString"), "stringWithUTF8String:", bytes);
    }

    private static Pointer carbon(String function) {
        return CARBON.getFunction(function).invokePointer(new Object[0]);
    }

    /** One of Carbon's constant strings: the library's variable of that name holds it. */
    private static Pointer constant(String name) {
        return CARBON.getGlobalVariableAddress(name).getPointer(0);
    }

    /** The view with the keyboard: the editor's, or that of a window of Neovim's drawn over it. */
    private Pointer view() {
        Control focus = display.getFocusControl();
        return viewOf(focus == null ? widget : focus);
    }

    private Pointer context() {
        Pointer context = send(view(), "inputContext");
        assertTrue(context != null, "the editor has an input context");
        return context;
    }

    /** SWT's {@code Control.view}, public but only in macOS' SWT, and its {@code id}. */
    private static Pointer viewOf(Control control) {
        try {
            Object view = Control.class.getField("view").get(control);
            return new Pointer(view.getClass().getField("id").getLong(view));
        } catch (ReflectiveOperationException e) {
            return fail("SWT's view of " + control, e);
        }
    }

    private static long windowNumber(Shell shell) {
        return sendForLong(send(viewOf(shell), "window"), "windowNumber");
    }

    private static String currentSource() {
        return sourceId(carbon("TISCopyCurrentKeyboardInputSource"), true);
    }

    private static String sourceId(Pointer source, boolean release) {
        try {
            Pointer id = CARBON.getFunction("TISGetInputSourceProperty")
                    .invokePointer(new Object[] { source, constant("kTISPropertyInputSourceID") });
            return send(id, "UTF8String").getString(0, "UTF-8");
        } finally {
            if (release) {
                CARBON.getFunction("CFRelease").invokeVoid(new Object[] { source });
            }
        }
    }

    /** The id of Apple's Japanese input source among those the user has added; {@code null} for none. */
    private static String japaneseSource() {
        return find(id -> id.endsWith(JAPANESE), source -> {
        });
    }

    private static void requireSelected(String source) {
        int[] status = { -1 };
        find(source::equals, found -> status[0] = CARBON.getFunction("TISSelectInputSource").invokeInt(new Object[] { found }));
        assertEquals(0, status[0], "macOS switched to the input source " + source);
    }

    /** The first of the user's input sources whose id {@code wanted} takes: {@code use}d, and its id, or {@code null}. */
    private static String find(Predicate<String> wanted, Consumer<Pointer> use) {
        Pointer sources = CARBON.getFunction("TISCreateInputSourceList").invokePointer(new Object[] { null, bool(false) });
        try {
            long count = sendForLong(sources, "count");
            for (long i = 0; i < count; i++) {
                Pointer source = send(sources, "objectAtIndex:", i);
                String id = sourceId(source, false);
                if (wanted.test(id)) {
                    use.accept(source);
                    return id;
                }
            }
            return null;
        } finally {
            CARBON.getFunction("CFRelease").invokeVoid(new Object[] { sources });
        }
    }
}
