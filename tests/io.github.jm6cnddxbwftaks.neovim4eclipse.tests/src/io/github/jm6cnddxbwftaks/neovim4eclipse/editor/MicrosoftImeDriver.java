// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.EndToEndTestBase.TIMEOUT_MS;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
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
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.Assumptions;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.DWORD;
import com.sun.jna.platform.win32.WinDef.HKL;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.POINT;
import com.sun.jna.platform.win32.WinDef.RECT;
import com.sun.jna.platform.win32.WinDef.WORD;
import com.sun.jna.platform.win32.WinUser.INPUT;
import com.sun.jna.platform.win32.WinUser.KEYBDINPUT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;

/**
 * Windows' {@link InputMethodDriver}: the Microsoft IME, which Windows has as the input method of
 * its Japanese language. Keys and clicks by SWT's {@link Display#post}, which hands them to Windows'
 * {@code SendInput}: they come as a keyboard's do, through the input method. The input method is
 * turned on by its own key ({@code VK_IME_ON}, see {@link #japanese}); off, and into hiragana when
 * it came on in another mode, by SWT's {@link Shell#setImeInputMode}. The Win32 calls SWT has no
 * public API for (the window in front, the keyboard layout, the input method's exact state, the
 * window at a point, the IME-on key, which SWT's {@code post} has no name for) go through JNA 5
 * ({@code com.sun.jna}), which
 * Eclipse ships (5.15 in the release the build uses); the module compiles on every system, and JNA
 * is loaded only when this driver runs, on Windows. The test fragment's {@code MANIFEST.MF} imports
 * JNA's packages for this class alone (a manifest holds no comments): no other class of the tests
 * names a JNA type, so Linux and macOS never load it. The editor's window is found by {@code
 * GetFocus} while it has the focus, not by SWT's {@code Control.handle}, which only some systems'
 * SWT have.
 *
 * <p><b>What it may touch.</b> Only the test's own window: the keyboard layout of its thread
 * ({@code ActivateKeyboardLayout}) and the input method's state on its editor (its IME-on key,
 * {@code ImmSetOpenStatus}, {@code ImmSetConversionStatus}), each put back by {@link #restore} as
 * the run's first test found it. No language,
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
    /** Hiragana, full width: {@code IME_CMODE_NATIVE | IME_CMODE_FULLSHAPE}; romaji, the Microsoft IME's default input. */
    private static final int HIRAGANA = 0x1 | 0x8;
    /**
     * {@link #HIRAGANA} in SWT's words, as {@link Shell#setImeInputMode} maps them for a Japanese
     * input method (measured: conversion {@code 0x9}); {@link SWT#PHONETIC} with them would be katakana.
     */
    private static final int SWT_HIRAGANA = SWT.DBCS | SWT.NATIVE;
    /** The key that turns an input method on (Windows 10 and later): a key for it alone, no toggle. */
    private static final int VK_IME_ON = 0x16;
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
    /** The editor's window, for the input method's calls: {@code GetFocus} while it had the focus. */
    private final HWND editor;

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

    /** Made while {@code widget} has the keyboard focus (the test checks it first): its window is the focus window. */
    MicrosoftImeDriver(StyledText widget) {
        this.widget = widget;
        this.display = widget.getDisplay();
        assertTrue(widget.isFocusControl(), "the editor has the keyboard focus, so that GetFocus is its window");
        this.editor = Win32.INSTANCE.GetFocus();
        assertTrue(editor != null, "Windows has a focus window for the editor");
        if (stateBefore == null) {
            layoutBefore = currentLayout();
            stateBefore = state();
        }
    }

    static void requireJapanese() {
        Assumptions.assumeTrue(japaneseLayout() != 0, "no Japanese input method on this computer: add Japanese in"
                + " Settings > Time & language > Language & region to run these tests");
    }

    /** The installed Japanese keyboard layout, {@code 0} for none. Asked of Windows each time, not kept. */
    private static long japaneseLayout() {
        HKL[] layouts = new HKL[64];
        int count = User32.INSTANCE.GetKeyboardLayoutList(layouts.length, layouts);
        for (int i = 0; i < count; i++) {
            if ((value(layouts[i]) & 0xFFFF) == JAPANESE) {
                return value(layouts[i]);
            }
        }
        return 0;
    }

    @Override
    public void japanese() {
        requireInFront("the Japanese input method");
        long japanese = japaneseLayout();
        activate(japanese);
        waitUntil("the Japanese keyboard layout", TIMEOUT_MS, () -> currentLayout() == japanese);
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
        // On by the input method's own key, not by IMM (ImmSetOpenStatus, as setImeInputMode does):
        // the Microsoft IME keeps its state in TSF, and an IMM open made while it was still starting
        // after the layout came was undone by the IME itself at the next key, which then went in
        // uncomposed (measured: about one run in ten, its "open status" notice right after the first
        // key). Its own key changes its own state, so IMM and the keys after agree. Too early, the
        // key reaches the editor's window as a plain WM_KEYDOWN, for which SWT sends no key event
        // (its key table has no 0x16), so nothing reaches the plug-in or the text, and the input
        // method stays off: pressed again until it is on (measured: once in fifty).
        pressImeOn();
        waitUntil("the Microsoft IME on, in hiragana", TIMEOUT_MS, () -> {
            UiTestSupport.runUntilIdle(TIMEOUT_MS);
            ImeState now = state();
            if (!now.open()) {
                pressImeOn();
            } else if ((now.conversion() & HIRAGANA) != HIRAGANA) {
                // On in another mode (katakana, half width): the mode through IMM, with the input
                // method on, as SWT's setImeInputMode does. The Microsoft IME comes on in hiragana
                // (measured), so this is for a mode the user left it in.
                widget.getShell().setImeInputMode(SWT_HIRAGANA);
            }
            return inHiragana();
        });
    }

    /**
     * Presses the IME-on key and lets it go, in one {@code SendInput}, only while the test's window
     * is in front. SWT's {@code post} has no key for it. A key that went down is let go even when
     * Windows took only part of the call (input blocked meanwhile: {@code BlockInput}, or an elevated
     * program's window in front).
     */
    private void pressImeOn() {
        requireInFront("the IME-on key");
        INPUT[] keys = (INPUT[]) new INPUT().toArray(2);
        keyboard(keys[0], VK_IME_ON, 0);
        keyboard(keys[1], VK_IME_ON, KEYBDINPUT.KEYEVENTF_KEYUP);
        int taken = User32.INSTANCE.SendInput(new DWORD(2), keys, keys[0].size()).intValue();
        if (taken == 1) {
            INPUT[] up = (INPUT[]) new INPUT().toArray(1);
            keyboard(up[0], VK_IME_ON, KEYBDINPUT.KEYEVENTF_KEYUP);
            User32.INSTANCE.SendInput(new DWORD(1), up, up[0].size());
        }
        assertTrue(taken == 2, "Windows took " + taken + " of the IME-on key's 2 events");
    }

    private static void keyboard(INPUT input, int virtualKey, int flags) {
        input.type = new DWORD(INPUT.INPUT_KEYBOARD);
        input.input.setType("ki");
        input.input.ki.wVk = new WORD(virtualKey);
        input.input.ki.dwFlags = new DWORD(flags);
    }

    /** On, in hiragana: read on the editor's own input context, not as SWT maps it back. */
    private boolean inHiragana() {
        ImeState now = state();
        return now.open() && (now.conversion() & HIRAGANA) == HIRAGANA;
    }

    @Override
    public void direct() {
        requireInFront("direct input");
        if (state().open()) {
            widget.getShell().setImeInputMode(SWT.NONE);
        }
        waitUntil("the input method off", TIMEOUT_MS, () -> !state().open());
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
        int scan = keyScan(c);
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
                : keyScan(character) & 0xFF;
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

    /**
     * {@code VkKeyScan} of {@code c} on the thread's current layout, as SWT's {@code post} asks it: the
     * virtual key in the low byte, Shift's bit {@code 0x100} in the high one; {@code -1} for none.
     */
    private static int keyScan(char c) {
        return User32.INSTANCE.VkKeyScanExW(c, User32.INSTANCE.GetKeyboardLayout(0));
    }

    private static int toggle(int vk) {
        return Win32.INSTANCE.GetKeyState(vk) & 1;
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
        Rectangle at = pixels(box);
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
        return candidateList(pixels(box)) != null;
    }

    @Override
    public String describeList(Canvas box) {
        Rectangle at = pixels(box);
        return candidateList(at) + " (the composition at " + at + ", in pixels)";
    }

    /**
     * The place of {@code box}, a child of the editor ({@code LineInputMethod}'s), on the screen in
     * pixels, as Windows counts the list's. Measured on the editor's own window, not taken from a
     * zoom: SWT's points are pixels divided by a zoom it rounds (100 at 150%, 200 at 175%, unless
     * {@code swt.autoScale} says otherwise), which {@code Monitor.getZoom}, the monitor's true one,
     * is not. The scale is the editor's client area in pixels over the same in SWT's points; the
     * origin is that area's corner on the screen ({@code ClientToScreen}).
     */
    private Rectangle pixels(Canvas box) {
        RECT client = new RECT();
        User32.INSTANCE.GetClientRect(editor, client);
        Rectangle points = widget.getClientArea();
        assertTrue(points.width > 0 && points.height > 0, "the editor has a client area to measure");
        double scaleX = (double) (client.right - client.left) / points.width;
        double scaleY = (double) (client.bottom - client.top) / points.height;
        POINT origin = new POINT(0, 0);
        Win32.INSTANCE.ClientToScreen(editor, origin);
        Point at = box.getLocation(); // in the editor's client area, in points
        Point size = box.getSize();
        return new Rectangle(origin.x + (int) Math.round(at.x * scaleX), origin.y + (int) Math.round(at.y * scaleY),
                (int) Math.round(size.x * scaleX), (int) Math.round(size.y * scaleY));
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
            HWND window = Win32.INSTANCE.WindowFromPoint(new POINT.ByValue(at.x + 2, y));
            if (window != null && processOf(window) != ProcessHandle.current().pid()) {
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
            waitUntil("the other application with the keyboard", TIMEOUT_MS, () -> {
                HWND front = User32.INSTANCE.GetForegroundWindow();
                return front != null && processOf(front) == other.pid();
            });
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
        if (japaneseBefore != null && currentLayout() == japanese) {
            set(japaneseBefore); // the Japanese input method's own state, before leaving it
        }
        if (currentLayout() != layoutBefore) {
            activate(layoutBefore);
            waitUntil("the keyboard layout back", TIMEOUT_MS, () -> currentLayout() == layoutBefore);
            UiTestSupport.runUntilIdle(TIMEOUT_MS); // its own messages first, as in japanese()
        }
        set(stateBefore);
    }

    /**
     * Whether the test's window is Windows' foreground window, the one that gets the keys: the
     * system's state, read at the check. Not SWT's {@code getActiveShell}, the thread's own active
     * window, which changes only once the thread has handled the deactivation.
     */
    private boolean inFront() {
        HWND front = User32.INSTANCE.GetForegroundWindow();
        return front != null && front.equals(User32.INSTANCE.GetAncestor(editor, User32.GA_ROOT));
    }

    private void requireInFront(String what) {
        assertTrue(inFront(), "not sent, " + what + ": the test's window is not in front, so the keys would go"
                + " to another window (" + describeForeground() + ")");
    }

    private static String describeForeground() {
        HWND window = User32.INSTANCE.GetForegroundWindow();
        return window == null ? "no window in front" : "in front: a window of process " + processOf(window);
    }

    // --- Win32, through JNA ----------------------------------------------------------------------

    /**
     * The calls JNA's {@code User32} lacks, and the input method's ({@code imm32.dll}). Loaded the
     * first time a driver uses one, which happens only on Windows.
     */
    private interface Win32 extends StdCallLibrary {
        Win32 INSTANCE = Native.load("user32", Win32.class);

        HWND GetFocus();

        HKL ActivateKeyboardLayout(HKL layout, int flags);

        short GetKeyState(int virtualKey);

        HWND WindowFromPoint(POINT.ByValue point);

        boolean ClientToScreen(HWND window, POINT point);
    }

    private interface Imm32 extends StdCallLibrary {
        Imm32 INSTANCE = Native.load("imm32", Imm32.class);

        Pointer ImmGetContext(HWND window);

        boolean ImmReleaseContext(HWND window, Pointer context);

        boolean ImmGetOpenStatus(Pointer context);

        boolean ImmSetOpenStatus(Pointer context, boolean open);

        boolean ImmGetConversionStatus(Pointer context, IntByReference conversion, IntByReference sentence);

        boolean ImmSetConversionStatus(Pointer context, int conversion, int sentence);
    }

    private static long currentLayout() {
        return value(User32.INSTANCE.GetKeyboardLayout(0));
    }

    private static void activate(long layout) {
        Win32.INSTANCE.ActivateKeyboardLayout(new HKL(new Pointer(layout)), 0);
    }

    private static long value(HKL layout) {
        return Pointer.nativeValue(layout.getPointer());
    }

    /** The current input method's state on the editor. */
    private ImeState state() {
        Pointer context = context();
        try {
            IntByReference conversion = new IntByReference();
            IntByReference sentence = new IntByReference();
            boolean open = Imm32.INSTANCE.ImmGetOpenStatus(context);
            Imm32.INSTANCE.ImmGetConversionStatus(context, conversion, sentence);
            return new ImeState(open, conversion.getValue(), sentence.getValue());
        } finally {
            Imm32.INSTANCE.ImmReleaseContext(editor, context);
        }
    }

    /** Puts {@code state} on the current input method: its modes first, then on or off. */
    private void set(ImeState state) {
        Pointer context = context();
        try {
            Imm32.INSTANCE.ImmSetConversionStatus(context, state.conversion(), state.sentence());
            Imm32.INSTANCE.ImmSetOpenStatus(context, state.open());
        } finally {
            Imm32.INSTANCE.ImmReleaseContext(editor, context);
        }
    }

    private Pointer context() {
        Pointer context = Imm32.INSTANCE.ImmGetContext(editor);
        assertTrue(context != null, "the editor has no input context");
        return context;
    }

    /** A window's place on the screen, in pixels. */
    private static Rectangle windowRect(HWND window) {
        RECT rect = new RECT();
        User32.INSTANCE.GetWindowRect(window, rect);
        return new Rectangle(rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top);
    }

    private static long processOf(HWND window) {
        IntByReference process = new IntByReference();
        User32.INSTANCE.GetWindowThreadProcessId(window, process);
        return process.getValue();
    }
}
