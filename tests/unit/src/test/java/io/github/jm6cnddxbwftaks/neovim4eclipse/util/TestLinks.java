// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;

/**
 * Links on disk for the tests of this package. Windows makes a symbolic link only with Developer
 * Mode or admin rights; a <em>junction</em> (a link to a folder, {@code mklink /J}) needs neither, and
 * Java has no API for one. Example: {@code folderLink(app.resolve("deep"), app.resolve("a/b"))} is a
 * symbolic link on Linux and macOS, and on Windows one if it may, else a junction.
 */
final class TestLinks {

    private TestLinks() {
    }

    /**
     * A link at {@code link} to the folder {@code target}: a symbolic link, else on Windows a
     * junction; the test is skipped where neither can be made.
     */
    static void folderLink(Path link, Path target) throws IOException, InterruptedException {
        try {
            Files.createSymbolicLink(link, target);
            return;
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(FilePaths.Platform.current().windows(), "no symbolic links here: " + e);
        }
        junction(link, target.toAbsolutePath()); // mklink /J wants the target's full path
    }

    /** A Windows junction at {@code link} to {@code target}, by {@code mklink /J}. */
    static void junction(Path link, Path target) throws IOException, InterruptedException {
        Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true).start();
        assertTrue(p.waitFor(TestWait.millis(), TimeUnit.MILLISECONDS), "mklink did not finish");
        String output = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.exitValue(), "mklink /J failed: " + output);
        assertTrue(Files.isDirectory(link), "the junction reads as a folder");
    }
}
