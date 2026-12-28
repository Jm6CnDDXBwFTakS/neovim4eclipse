// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Canvas;
import org.junit.jupiter.api.Assumptions;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil;

/**
 * One system's keyboard and Japanese input method, as {@link InputMethodEndToEndTest} uses them: the
 * test's steps are the same on every system, the way to press a key or find the candidate list is
 * not. On Linux {@link IbusDriver} (IBus with Anthy, keys by {@code xdotool}), on Windows {@link
 * MicrosoftImeDriver} (the Microsoft IME, keys by {@code SendInput}). macOS has none: there the
 * cards {@code ime-quick}, {@code ime-compose} and {@code ime-keys} stand (docs/MANUAL_CHECKS.md).
 *
 * <p>Every key and click goes to the system as a keyboard's or a mouse's would, so in front of the
 * input method, which turns {@code kyou} into きょう. The rules each driver keeps: a key is pressed
 * only while the test's own window has the keyboard (and a key pressed is always let go, which
 * changes nothing anywhere); {@link #restore} puts the input method back as the run found it, also
 * after a failure; nothing of the system's own settings changes.
 *
 * <p>Key names are X11's, as {@code xdotool} takes them: {@code space}, {@code Return}, {@code
 * Escape}, {@code BackSpace}, {@code shift+Insert}. Each driver knows those, and no more.
 */
interface InputMethodDriver {

    /**
     * Fails, or skips the tests, where they cannot run: on Linux outside the session that {@code
     * releng/input-method-session.sh} makes (they fail, since their keys would go to whatever window
     * has the keyboard), on Windows without a Japanese input method (skipped), on macOS (skipped).
     */
    static void requireHere() {
        if (PlatformUtil.isLinux()) {
            IbusDriver.requireSession();
        } else if (PlatformUtil.isWindows()) {
            MicrosoftImeDriver.requireJapanese();
        } else {
            Assumptions.assumeTrue(false, "no input method driver on this system: on macOS the cards ime-quick,"
                    + " ime-compose and ime-keys stand for these tests (docs/MANUAL_CHECKS.md)");
        }
    }

    /** This system's driver, for {@code widget}, the editor the keys go to; after {@link #requireHere}. */
    static InputMethodDriver forThisSystem(StyledText widget) {
        return PlatformUtil.isWindows() ? new MicrosoftImeDriver(widget) : new IbusDriver();
    }

    /** Turns the Japanese input method on, as its key or menu does, and waits until it is on. */
    void japanese();

    /** Turns it off (what a person calls "direct input"), and waits until it is off. */
    void direct();

    /** Presses each key by its X name, such as {@code Return} or {@code shift+Insert}. */
    void press(String... keys);

    /** Presses the keys of {@code characters}, Shift where one needs it ({@code ":"}). */
    void type(String characters);

    /** Clicks the first mouse button at {@code at}, in SWT's display coordinates. */
    void click(Point at);

    /**
     * Whether the candidate list is open right under the composing text {@code box} draws, or right
     * over it where the screen has no room below. The systems place the list by the caret SWT reports,
     * so this is the check that the caret stood at Neovim's cursor and not in the text.
     */
    boolean listIsAt(Canvas box);

    /** Whether a candidate list of the input method is open; {@code box} is where the composition is or was. */
    boolean listIsOpen(Canvas box);

    /** The candidate list's place, for a failure's message. */
    String describeList(Canvas box);

    /**
     * Starts another application, a window in a process of its own, and gives it the keyboard; it
     * has it when this returns. The caller ends the process.
     */
    Process startAnotherApplication();

    /**
     * Puts the input method back as the run found it (Linux: direct input; Windows: the keyboard
     * layout, the input method's on state and mode), only while the test's own window is in front,
     * which it brings there first. Runs after every test, also after a failure.
     */
    void restore();
}
