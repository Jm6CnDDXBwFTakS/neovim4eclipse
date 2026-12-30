// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.testing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@link TestLinks}' junctions, in folders whose names {@code cmd} would read as commands or variables. */
class TestLinksTest {

    /** Each of these means something to {@code cmd} on a command line: a second command, an escape, a variable. */
    private static final String AWKWARD = "a&b ^c %OS% !d";

    @TempDir
    Path dir;

    @Test
    void aJunctionInAFolderWithCmdsSpecialCharactersGoesWhereItShould() throws Exception {
        assumeTrue(TestLinks.windows(), "junctions are Windows'");
        Path target = Files.createDirectories(dir.resolve(AWKWARD).resolve("target " + AWKWARD));
        Files.writeString(target.resolve("x.txt"), "x");
        Path link = dir.resolve(AWKWARD).resolve("link " + AWKWARD);
        TestLinks.junction(link, target);
        assertTrue(Files.isSameFile(link, target), "the junction leads to the target");
        assertTrue(Files.exists(link.resolve("x.txt")));
    }

    @Test
    void aJunctionMayLeadToAMissingFolder() throws Exception {
        assumeTrue(TestLinks.windows(), "junctions are Windows'");
        Path link = dir.resolve("dangling.txt");
        TestLinks.junction(link, dir.resolve(AWKWARD));
        assertTrue(Files.exists(link, LinkOption.NOFOLLOW_LINKS), "the junction is there");
        assertFalse(Files.exists(link), "with nothing at its end");
    }

    @Test
    void aFailedJunctionSaysWhatMklinkSaid() throws Exception {
        assumeTrue(TestLinks.windows(), "junctions are Windows'");
        Path link = dir.resolve("missing folder").resolve("link");
        IOException failed = assertThrows(IOException.class, () -> TestLinks.junction(link, dir));
        assertTrue(failed.getMessage().contains("failed"), failed.getMessage());
    }

    @Test
    void offWindowsThereAreNoJunctions() {
        assumeTrue(!TestLinks.windows(), "off Windows");
        assertThrows(IllegalStateException.class, () -> TestLinks.junction(dir.resolve("j"), dir));
    }
}
