// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.EndToEndTestBase.TIMEOUT_MS;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;

/**
 * Linux's {@link InputMethodDriver}: IBus with the Japanese input method Anthy, in the session that
 * {@code releng/input-method-session.sh} makes (a screen, a window manager and an IBus of its own,
 * so the tests neither type on your screen nor teach your own input method a word). Keys and clicks
 * by {@code xdotool}, which gives them to the X server as a keyboard would; {@link RealInput}'s keys
 * start in SWT, behind the input method, which would never see them.
 */
final class IbusDriver implements InputMethodDriver {

    /** IBus's names for the Japanese input method and for plain keys (what a person calls "direct input"). */
    private static final String JAPANESE = "anthy";
    private static final String DIRECT = "xkb:us::eng";

    /** Another application: a window with the keyboard, in a process of its own. */
    private static final String OTHER_TITLE = "Another application";
    private static final String OTHER_APPLICATION = """
            import gi
            gi.require_version('Gtk', '3.0')
            from gi.repository import Gtk
            window = Gtk.Window(title='%s')
            window.show()
            Gtk.main()
            """.formatted(OTHER_TITLE);

    static void requireSession() {
        assertEquals("1", System.getenv("N4E_INPUT_METHOD_SESSION"), "these tests press real keys, so they run only"
                + " in a session of their own: releng/input-method-session.sh ./mvnw verify -PinputMethod"
                + " -pl '!tests/unit,!tests/text,!tests/swt' -Dnvim.path=...");
    }

    @Override
    public void japanese() {
        engine(JAPANESE);
    }

    @Override
    public void direct() {
        engine(DIRECT);
    }

    private static void engine(String engine) {
        // The status says nothing: ibus ends with 1 also when it did switch. So ask what is on.
        output("ibus", "engine", engine);
        waitUntil("the input method " + engine, TIMEOUT_MS, () -> output("ibus", "engine").equals(engine));
    }

    @Override
    public void press(String... keys) {
        List<String> command = new ArrayList<>(List.of("xdotool", "key"));
        command.addAll(List.of(keys));
        run(command.toArray(String[]::new));
    }

    @Override
    public void type(String characters) {
        run("xdotool", "type", "--", characters);
    }

    @Override
    public void click(Point at) {
        run("xdotool", "mousemove", String.valueOf(at.x), String.valueOf(at.y), "click", "1");
    }

    @Override
    public boolean listIsAt(Canvas box) {
        Rectangle list = candidateList();
        if (list == null) {
            return false;
        }
        Point at = box.toDisplay(0, 0);
        int row = box.getSize().y; // the tolerance: less than one row of text either way
        boolean beside = Math.abs(list.x - at.x) < row;
        boolean under = Math.abs(list.y - (at.y + row)) < row;
        boolean over = Math.abs(list.y + list.height - at.y) < row;
        return beside && (under || over);
    }

    @Override
    public boolean listIsOpen(Canvas box) {
        return candidateList() != null;
    }

    @Override
    public String describeList(Canvas box) {
        return String.valueOf(candidateList());
    }

    /** The candidate list's window on the screen, or {@code null} when none is shown. */
    private static Rectangle candidateList() {
        for (String window : windowsNamed("^ibus-ui-gtk3$")) {
            Matcher size = Pattern.compile("X=(-?\\d+)\\s+Y=(-?\\d+)\\s+WIDTH=(\\d+)\\s+HEIGHT=(\\d+)")
                    .matcher(output("xdotool", "getwindowgeometry", "--shell", window));
            if (size.find()) {
                return new Rectangle(Integer.parseInt(size.group(1)), Integer.parseInt(size.group(2)),
                        Integer.parseInt(size.group(3)), Integer.parseInt(size.group(4)));
            }
        }
        return null;
    }

    @Override
    public Process startAnotherApplication() {
        Process other;
        try {
            other = new ProcessBuilder("python3", "-I", "-c", OTHER_APPLICATION)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            return fail("could not start python3", e);
        }
        try {
            List<String> windows = new ArrayList<>();
            waitUntil("the other application's window", TIMEOUT_MS, () -> {
                windows.clear();
                windows.addAll(windowsNamed(OTHER_TITLE));
                return !windows.isEmpty();
            });
            run("xdotool", "windowactivate", windows.get(0));
        } catch (RuntimeException | Error e) {
            other.destroy(); // as the test's own finally does once this returns
            throw e;
        }
        return other;
    }

    @Override
    public void restore() {
        output("ibus", "engine", DIRECT); // not waited for: the rest runs also when it did not switch
    }

    /** The ids of the visible windows whose title matches {@code pattern}, a regular expression. */
    private static List<String> windowsNamed(String pattern) {
        return output("xdotool", "search", "--onlyvisible", "--name", pattern).lines().filter(l -> l.matches("\\d+")).toList();
    }

    /** Runs a program that must succeed and say nothing. */
    private static void run(String... command) {
        Result result = result(command);
        assertTrue(result.status == 0 && result.output.isEmpty(), String.join(" ", command) + ": " + result);
    }

    private static String output(String... command) {
        return result(command).output;
    }

    private record Result(int status, String output) {
    }

    /**
     * Runs a program to its end with the event loop running: a key press reaches the input method
     * and comes back through GTK's loop. The output of these programs is a few lines, so it waits
     * in the pipe until then.
     */
    private static Result result(String... command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!UiTestSupport.waitUntilOrGiveUp(TIMEOUT_MS, () -> !process.isAlive())) {
                process.destroyForcibly();
                return fail("did not end: " + String.join(" ", command));
            }
            return new Result(process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip());
        } catch (IOException e) {
            return fail("could not run " + command[0], e);
        }
    }
}
