// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.EndToEndTestBase.TIMEOUT_MS;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Predicate;

/**
 * Another application that takes the keyboard from Eclipse, for {@link InputMethodDriver#startAnotherApplication}
 * on Windows and macOS: a small window in a JVM of its own, so that no program of yours is touched.
 */
final class OtherApplication {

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

    private OtherApplication() {
    }

    /** Starts it and waits until {@code hasKeyboard} says that it has the keyboard; ends it if that never comes. */
    static Process start(Predicate<Process> hasKeyboard) {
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
            waitUntil("the other application with the keyboard", TIMEOUT_MS, () -> hasKeyboard.test(other));
        } catch (RuntimeException | Error e) {
            other.destroy(); // or its window would come to the front in a later test
            throw e;
        }
        return other;
    }
}
