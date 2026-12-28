// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.EndToEndTestBase.TIMEOUT_MS;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.junit.jupiter.api.Assumptions;

/**
 * Windows' {@link InputMethodDriver}: the Microsoft IME, which Windows has as the input method of
 * its Japanese language. Keys and clicks by SWT's {@link Display#post}, which hands them to Windows'
 * {@code SendInput}: they come as a keyboard's do, through the input method. Win32 calls SWT has no
 * public API for (the keyboard layout, the input method's state, the window at a point) go through
 * SWT's internal {@code org.eclipse.swt.internal.win32.OS}, by reflection, since the tests are
 * compiled on every system; the plug-in calls {@code ImmNotifyIME} the same way ({@code
 * LineInputMethod.cancelComposition}).
 *
 * <p><b>What it may touch.</b> Only the test's own window: the keyboard layout of its thread
 * ({@code ActivateKeyboardLayout}) and the input method's state on its editor ({@code
 * ImmSetOpenStatus}, {@code ImmSetConversionStatus}), each put back by {@link #restore} as the run's
 * first test found it. No language,
 * layout or setting of Windows is added or changed: without Japanese installed (<i>Settings → Time &
 * language → Language & region</i>) the tests skip. A key is pressed only while the test's window is
 * Windows' foreground window, checked before each one: {@code SendInput} gives a key to whatever
 * window is in front. A click goes instead to the window under the pointer, which may be another
 * program's that stays on top without being in front (Task Manager, a notification): the button
 * goes down only while the pointer is still at the point and over the test's own window ({@link
 * #click}). A key or button pressed is let go whatever is in front by then ({@link #release}), and
 * Shift right after its key: one held down would go on into another window. What the tests commit (今日 and the like) the Microsoft IME learns,
 * as from any typing; its own settings clear that history.
 */
final class MicrosoftImeDriver implements InputMethodDriver {

    /** Windows' language id of Japanese, the low word of its keyboard layout's handle ({@code HKL}). */
    private static final int JAPANESE = 0x0411;
    /** {@code GetAncestor}'s {@code GA_ROOT}: the top-level window. */
    private static final int GA_ROOT = 2;
    /** Hiragana, full width: {@code IME_CMODE_NATIVE | IME_CMODE_FULLSHAPE}; romaji, the Microsoft IME's default input. */
    private static final int HIRAGANA = 0x1 | 0x8;
    /** The Microsoft IME's own sentence mode: {@code IME_SMODE_PHRASEPREDICT}. */
    private static final int PHRASE_PREDICT = 0x8;
    private static final int VK_INSERT = 0x2D;
    private static final int VK_BACK = 0x08;
    private static final int VK_TAB = 0x09;
    private static final int VK_RETURN = 0x0D;
    private static final int VK_ESCAPE = 0x1B;
    private static final int VK_DELETE = 0x2E;

    /** Another application: a window that takes the keyboard, in a JVM of its own, for 30 s at most. */
    private static final String OTHER_APPLICATION = """
            import javax.swing.JFrame;
            import javax.swing.SwingUtilities;

            public class OtherApplication {
                public static void main(String[] arguments) throws Exception {
                    SwingUtilities.invokeAndWait(() -> {
                        JFrame frame = new JFrame("Another application");
                        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
                        frame.setBounds(40, 40, 300, 150);
                        frame.setVisible(true);
                        frame.toFront();
                    });
                    Thread.sleep(30_000); // the test ends it long before
                    System.exit(0);
                }
            }
            """;

    private final StyledText widget;
    private final Display display;

    /** An input method's state on the editor: on or off, and its modes ({@code ImmGetConversionStatus}). */
    private record ImeState(boolean open, int conversion, int sentence) {
    }

    /**
     * As the run found them, at its first test: the keyboard layout, and the state of that layout's
     * input method. Kept for the whole run, so that a test whose {@link #restore} failed cannot make
     * the next one take the state it left for the one to put back.
     */
    private static long layoutBefore;
    private static ImeState stateBefore;
    /**
     * The Japanese input method's own state, read when the run first switched to it from another
     * layout, before it was turned on: {@link #restore} puts it back before leaving it. {@code null}
     * while the run has not switched, or when it started in Japanese ({@link #stateBefore} is it).
     */
    private static ImeState japaneseBefore;

    MicrosoftImeDriver(StyledText widget) {
        this.widget = widget;
        this.display = widget.getDisplay();
        if (stateBefore == null) {
            layoutBefore = number(call("GetKeyboardLayout", 0));
            stateBefore = state();
        }
    }

    static void requireJapanese() {
        Assumptions.assumeTrue(japaneseLayout() != 0, "no Japanese input method on this computer: add Japanese in"
                + " Settings > Time & language > Language & region to run these tests");
    }

    /** The installed Japanese keyboard layout, {@code 0} for none. Asked of Windows each time, not kept. */
    private static long japaneseLayout() {
        long[] layouts = new long[64];
        int count = ((Number) call("GetKeyboardLayoutList", layouts.length, layouts)).intValue();
        for (int i = 0; i < count; i++) {
            if ((layouts[i] & 0xFFFF) == JAPANESE) {
                return layouts[i];
            }
        }
        return 0;
    }

    @Override
    public void japanese() {
        requireInFront("the Japanese input method");
        long japanese = japaneseLayout();
        call("ActivateKeyboardLayout", japanese, 0);
        waitUntil("the Japanese keyboard layout", TIMEOUT_MS, () -> number(call("GetKeyboardLayout", 0)) == japanese);
        // The layout's own messages first (WM_INPUTLANGCHANGE): the Microsoft IME starts closed on
        // them, and an input method opened before stayed closed for the keys (measured).
        UiTestSupport.runUntilIdle(TIMEOUT_MS);
        if (japaneseBefore == null && layoutBefore != japanese) {
            // Read once it has settled, not midway through the layout's start (see below).
            ImeState[] last = { null };
            waitUntil("the Japanese input method settled", TIMEOUT_MS, () -> {
                ImeState now = state();
                boolean same = now.equals(last[0]);
                last[0] = now;
                UiTestSupport.runUntilIdle(TIMEOUT_MS);
                return same;
            });
            japaneseBefore = last[0];
        }
        setOpen(true, HIRAGANA, PHRASE_PREDICT);
        // The layout may finish its start after the queue was idle, and close the input method again
        // (measured: about one run in two, then every key went in uncomposed): open it until it is
        // still open over an idle queue.
        waitUntil("the Microsoft IME on, in hiragana", TIMEOUT_MS, () -> {
            if (!inHiragana()) {
                setOpen(true, HIRAGANA, PHRASE_PREDICT);
            }
            UiTestSupport.runUntilIdle(TIMEOUT_MS);
            return inHiragana();
        });
    }

    private boolean inHiragana() {
        ImeState now = state();
        return now.open() && (now.conversion() & HIRAGANA) == HIRAGANA;
    }

    @Override
    public void direct() {
        requireInFront("direct input");
        if (isOpen()) {
            setOpen(false, -1, -1);
        }
        waitUntil("the input method off", TIMEOUT_MS, () -> !isOpen());
    }

    @Override
    public void press(String... keys) {
        for (String key : keys) {
            switch (key) {
                case "space" -> character(' ');
                case "Return" -> character(SWT.CR);
                case "Escape" -> character(SWT.ESC);
                case "BackSpace" -> character(SWT.BS);
                case "shift+Insert" -> stroke(SWT.INSERT, '\0', true);
                default -> fail("no Windows key for the X name " + key);
            }
        }
    }

    @Override
    public void type(String characters) {
        for (char c : characters.toCharArray()) {
            character(c);
        }
    }

    /**
     * Presses the key of {@code c} on the current keyboard layout, with Shift where it needs one:
     * SWT's {@code post} keeps only the key of {@code VkKeyScan}'s answer, so a {@code :} would come
     * as {@code ;} on a US keyboard. Asked of the layout, so a Japanese keyboard's keys come right too.
     * Backspace, Return, Delete, Esc and Tab are SWT's own keys ({@link #swtsOwnKey}), not the
     * layout's, and go without Shift; a line feed has no key and is refused. A character the layout
     * types only with Ctrl or Alt (AltGr) would come without them: no test types one.
     */
    private void character(char c) {
        assertTrue(c != SWT.LF, "no key for a line feed: SWT's post refuses it (press Return)");
        if (swtsOwnKey(c) != 0) {
            stroke(0, c, false); // a key of its own, not the layout's, and with no Shift
            return;
        }
        int scan = ((Number) call("VkKeyScan", (short) c)).intValue();
        assertTrue(scan != -1, "no key for " + c + " on this keyboard layout");
        stroke(0, c, c >= ' ' && (scan & 0x100) != 0);
    }

    /**
     * A key pressed and let go, with Shift around it when {@code shift} (both let go also when the
     * press failed half way), then waited for until Eclipse's thread has taken it: {@code SendInput}
     * only queues it, and the input method converts on its own time, so a test reading the
     * composition right after could read it from before the key. The sign is the key's toggle bit in
     * {@code GetKeyState}, the thread's own key state, which flips each time the thread takes a press
     * of that key from its queue. Shift is let go before the wait, not after: the thread reads the
     * key state as it stood when each event was queued, so the key still comes with Shift, and Shift
     * is never held while the wait runs (up to the test's timeout, perhaps into another window).
     */
    private void stroke(int keyCode, char character, boolean shift) {
        // The virtual key SWT's post sends, so that the wait watches the key that went out.
        assertTrue(keyCode == 0 || keyCode == SWT.INSERT, "no virtual key known here for the SWT key " + keyCode);
        int vk = keyCode == SWT.INSERT ? VK_INSERT
                : swtsOwnKey(character) != 0 ? swtsOwnKey(character)
                : ((Number) call("VkKeyScan", (short) character)).intValue() & 0xFF;
        int toggle = toggle(vk);
        try {
            if (shift) {
                post(SWT.KeyDown, SWT.SHIFT, '\0');
            }
            try {
                post(SWT.KeyDown, keyCode, character);
            } finally {
                release(keyCode, character);
            }
        } finally {
            if (shift) {
                release(SWT.SHIFT, '\0');
            }
        }
        waitUntil("the key " + vk + " taken by Eclipse", TIMEOUT_MS, () -> toggle(vk) != toggle);
        UiTestSupport.runUntilIdle(TIMEOUT_MS);
    }

    /**
     * The virtual key SWT's win32 {@code Display.post} gives a character itself, with no keyCode
     * ({@code 0} for one it asks {@code VkKeyScan}): Backspace, Return, Delete, Esc and Tab. As in
     * SWT 3.136; the Delete character asked of {@code VkKeyScan} would be Backspace's key.
     */
    private static int swtsOwnKey(char c) {
        return switch (c) {
            case SWT.BS -> VK_BACK;
            case SWT.CR -> VK_RETURN;
            case SWT.DEL -> VK_DELETE;
            case SWT.ESC -> VK_ESCAPE;
            case SWT.TAB -> VK_TAB;
            default -> 0;
        };
    }

    private static int toggle(int vk) {
        return ((Number) call("GetKeyState", vk)).intValue() & 1;
    }

    private void post(int type, int keyCode, char character) {
        send(key(type, keyCode, character), keyCode != 0 ? "key " + keyCode : "key '" + character + "'");
    }

    /**
     * Lets a key go, whichever window is in front now: the one exception to "only while the test's
     * window is in front". A key held down would repeat into whatever window has the keyboard, and a
     * Shift held would change every key you type after; letting go of a key changes nothing anywhere.
     */
    private void release(int keyCode, char character) {
        display.post(key(SWT.KeyUp, keyCode, character));
    }

    private static Event key(int type, int keyCode, char character) {
        Event e = new Event();
        e.type = type;
        e.keyCode = keyCode;
        e.character = character;
        return e;
    }

    /**
     * {@inheritDoc} Windows gives a click to the window under the pointer, not to the one in front,
     * so the button goes down only once the pointer has reached {@code at} and the window there is
     * the test's own: not another program's on top (an always-on-top window, a notification), nor a
     * place the mouse was moved to meanwhile. Points are SWT's, as {@link Display#post} and {@link
     * Display#getCursorLocation} count them.
     */
    @Override
    public void click(Point at) {
        Event move = new Event();
        move.type = SWT.MouseMove;
        move.x = at.x;
        move.y = at.y;
        send(move, "the mouse to " + at);
        waitUntil("the pointer at " + at, TIMEOUT_MS, () -> near(display.getCursorLocation(), at));
        requirePointerOverTheTest(at);
        Event down = new Event();
        down.type = SWT.MouseDown;
        down.button = 1;
        Event up = new Event();
        up.type = SWT.MouseUp;
        up.button = 1;
        send(down, "a click at " + at);
        display.post(up); // as a key is let go (release): whichever window is in front now
    }

    /** Fails unless the pointer is still at {@code at} and the window under it is the test's own. */
    private void requirePointerOverTheTest(Point at) {
        Point now = display.getCursorLocation();
        assertTrue(near(now, at), "no click: the pointer is no longer at " + at + " (now " + now + ")");
        Control under = display.getCursorControl();
        assertTrue(under != null && under.getShell() == widget.getShell(), "no click at " + at
                + ": the window under the pointer is not the test's ("
                + (under == null ? "another program's, or none" : "Eclipse's " + under.getShell()) + ")");
    }

    /** Whether {@code a} is {@code b} or a point beside it, in either direction. */
    private static boolean near(Point a, Point b) {
        return Math.abs(a.x - b.x) <= 1 && Math.abs(a.y - b.y) <= 1;
    }

    /** Posts {@code e}, only while the test's window has the keyboard: {@code SendInput} gives it to whichever does. */
    private void send(Event e, String what) {
        requireInFront(what);
        assertTrue(display.post(e), "Windows did not take " + what);
    }

    @Override
    public boolean listIsAt(Canvas box) {
        Rectangle at = windowRect(box.handle);
        Rectangle list = candidateList(at);
        if (list == null) {
            return false;
        }
        int row = at.height; // the tolerance: less than one row of text either way
        boolean beside = Math.abs(list.x - at.x) < row;
        boolean under = Math.abs(list.y - (at.y + at.height)) < row;
        boolean over = Math.abs(list.y + list.height - at.y) < row;
        return beside && (under || over);
    }

    @Override
    public boolean listIsOpen(Canvas box) {
        return candidateList(windowRect(box.handle)) != null;
    }

    @Override
    public String describeList(Canvas box) {
        Rectangle at = windowRect(box.handle);
        return candidateList(at) + " (the composition at " + at + ", in pixels)";
    }

    /**
     * The window of the Microsoft IME's list right under the composition at {@code at}, or right
     * over it, in pixels; {@code null} for none. The list is a window of another process (a {@code
     * Windows.UI.Core.CoreWindow} of Windows' text input host, measured on Windows 11), whose corner
     * stands at the composition's: the window at a point just outside that corner is the list when
     * it belongs to another process, and the editor itself when no list is open. Its suggestions
     * while composing, before a conversion, are a list there too.
     */
    private static Rectangle candidateList(Rectangle at) {
        for (int y : new int[] { at.y + at.height + 2, at.y - 2 }) {
            long window = windowAt(at.x + 2, y);
            if (window != 0 && processOf(window) != ProcessHandle.current().pid()) {
                return windowRect(window);
            }
        }
        return null;
    }

    @Override
    public Process startAnotherApplication() {
        Process other;
        try {
            Path folder = Files.createTempDirectory("n4e-other-application");
            Path source = folder.resolve("OtherApplication.java");
            // deleteOnExit deletes the last registered first: the file, then its folder.
            folder.toFile().deleteOnExit();
            source.toFile().deleteOnExit();
            Files.writeString(source, OTHER_APPLICATION);
            other = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), source.toString())
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            return fail("could not start another application", e);
        }
        try {
            // Started by the program in front, it may take the foreground (Windows' foreground rules).
            waitUntil("the other application with the keyboard", TIMEOUT_MS,
                    () -> processOf(number(call("GetForegroundWindow"))) == other.pid());
        } catch (RuntimeException | Error e) {
            other.destroy(); // or its window would come to the front in a later test
            throw e;
        }
        return other;
    }

    @Override
    public void restore() {
        if (!inFront()) {
            widget.getShell().forceActive();
            UiTestSupport.waitUntilOrGiveUp(TIMEOUT_MS, this::inFront);
        }
        requireInFront("putting the keyboard layout and the input method back");
        long japanese = japaneseLayout();
        if (japaneseBefore != null && number(call("GetKeyboardLayout", 0)) == japanese) {
            set(japaneseBefore); // the Japanese input method's own state, before leaving it
        }
        if (number(call("GetKeyboardLayout", 0)) != layoutBefore) {
            call("ActivateKeyboardLayout", layoutBefore, 0);
            waitUntil("the keyboard layout back", TIMEOUT_MS, () -> number(call("GetKeyboardLayout", 0)) == layoutBefore);
            UiTestSupport.runUntilIdle(TIMEOUT_MS); // its own messages first, as in japanese()
        }
        set(stateBefore);
    }

    // --- Win32, through SWT's internal OS -----------------------------------------------------

    /** Whether the test's own window is Windows' foreground window, the one that gets the keys. */
    private boolean inFront() {
        long shell = number(call("GetAncestor", widget.getShell().handle, GA_ROOT));
        return number(call("GetForegroundWindow")) == shell;
    }

    private void requireInFront(String what) {
        assertTrue(inFront(), "not sent, " + what + ": the test's window is not in front, so the keys would go"
                + " to another window (" + describeForeground() + ")");
    }

    private static String describeForeground() {
        long window = number(call("GetForegroundWindow"));
        return window == 0 ? "no window in front" : "in front: a window of process " + processOf(window);
    }

    private boolean isOpen() {
        long context = context();
        try {
            return (Boolean) call("ImmGetOpenStatus", context);
        } finally {
            call("ImmReleaseContext", widget.handle, context);
        }
    }

    /** Opens or closes the input method on the editor; a mode of {@code -1} leaves the mode as it is. */
    private void setOpen(boolean open, int conversion, int sentence) {
        long context = context();
        try {
            call("ImmSetOpenStatus", context, open);
            if (conversion >= 0) {
                call("ImmSetConversionStatus", context, conversion, sentence);
            }
        } finally {
            call("ImmReleaseContext", widget.handle, context);
        }
    }

    /** The current input method's state on the editor. */
    private ImeState state() {
        long context = context();
        try {
            boolean open = (Boolean) call("ImmGetOpenStatus", context);
            int[] conversion = new int[1];
            int[] sentence = new int[1];
            call("ImmGetConversionStatus", context, conversion, sentence);
            return new ImeState(open, conversion[0], sentence[0]);
        } finally {
            call("ImmReleaseContext", widget.handle, context);
        }
    }

    /** Puts {@code state} on the current input method: its modes first, then on or off. */
    private void set(ImeState state) {
        long context = context();
        try {
            call("ImmSetConversionStatus", context, state.conversion(), state.sentence());
            call("ImmSetOpenStatus", context, state.open());
        } finally {
            call("ImmReleaseContext", widget.handle, context);
        }
    }

    private long context() {
        long context = number(call("ImmGetContext", widget.handle));
        assertTrue(context != 0, "the editor has no input context");
        return context;
    }

    private static long windowAt(int x, int y) {
        try {
            Object point = osClass("POINT").getConstructor().newInstance();
            point.getClass().getField("x").setInt(point, x);
            point.getClass().getField("y").setInt(point, y);
            return number(call("WindowFromPoint", point));
        } catch (ReflectiveOperationException e) {
            return fail("SWT's POINT", e);
        }
    }

    /** A window's place on the screen, in pixels. */
    private static Rectangle windowRect(long window) {
        try {
            Object rect = osClass("RECT").getConstructor().newInstance();
            call("GetWindowRect", window, rect);
            Class<?> c = rect.getClass();
            int left = c.getField("left").getInt(rect);
            int top = c.getField("top").getInt(rect);
            return new Rectangle(left, top, c.getField("right").getInt(rect) - left, c.getField("bottom").getInt(rect) - top);
        } catch (ReflectiveOperationException e) {
            return fail("SWT's RECT", e);
        }
    }

    private static long processOf(long window) {
        int[] process = new int[1];
        call("GetWindowThreadProcessId", window, process);
        return process[0];
    }

    private static long number(Object value) {
        return ((Number) value).longValue();
    }

    private static Class<?> osClass(String name) throws ClassNotFoundException {
        return Control.class.getClassLoader().loadClass("org.eclipse.swt.internal.win32." + name);
    }

    /**
     * Calls the static {@code OS} method {@code name} whose parameters take {@code arguments}, an
     * {@code int} widened to a {@code long} where the method wants one.
     */
    private static Object call(String name, Object... arguments) {
        try {
            for (Method m : osClass("OS").getMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != arguments.length) {
                    continue;
                }
                Object[] passed = fit(m.getParameterTypes(), arguments);
                if (passed != null) {
                    return m.invoke(null, passed);
                }
            }
        } catch (ReflectiveOperationException e) {
            return fail("SWT's OS." + name, e);
        }
        return fail("no OS." + name + " in this SWT");
    }

    private static Object[] fit(Class<?>[] types, Object[] arguments) {
        Object[] passed = arguments.clone();
        for (int i = 0; i < types.length; i++) {
            Object a = passed[i];
            if (types[i] == long.class && a instanceof Integer n) {
                passed[i] = n.longValue();
            } else if (types[i] == long.class && a instanceof Long
                    || types[i] == int.class && a instanceof Integer
                    || types[i] == short.class && a instanceof Short
                    || types[i] == boolean.class && a instanceof Boolean
                    || !types[i].isPrimitive() && types[i].isInstance(a)) {
                continue;
            } else {
                return null;
            }
        }
        return passed;
    }
}
