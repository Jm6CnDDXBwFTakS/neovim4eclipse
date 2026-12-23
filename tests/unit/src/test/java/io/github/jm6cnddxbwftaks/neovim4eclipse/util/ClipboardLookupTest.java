// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import ci.LikeCi;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.RepositoryFiles;

/**
 * The computer's clipboard is reached in one place, {@code editor/ClipboardBridge}: no other source of
 * the plug-in or of its tests uses SWT's (or AWT's) clipboard class. Everything else goes through
 * {@code core/SystemClipboard}, where the tests put a clipboard in memory, so this one check is what
 * keeps a normal test run away from what the developer copied (CONTRIBUTING.md, "The clipboard in
 * tests"). It reads names: Eclipse's own Paste in an editor uses the real clipboard without
 * naming it, so a test that runs it must be tagged by hand.
 */
class ClipboardLookupTest {

    private static final Pattern CLIPBOARD_CLASS = Pattern.compile("\\bdnd\\s*\\.\\s*(?:Clipboard\\b|\\*)|\\bgetSystem(?:Clipboard|Selection)\\b");
    private static final String THE_BRIDGE = "/editor/ClipboardBridge.java";

    @Test
    void onlyTheBridgeUsesTheComputersClipboard() throws IOException {
        Path root = root();
        List<Path> users = RepositoryFiles.paths(root).stream()
                .filter(f -> f.toString().endsWith(".java") && (f.startsWith(root.resolve("plugins")) || f.startsWith(root.resolve("tests"))))
                .filter(f -> CLIPBOARD_CLASS.matcher(DisplayLookupTest.withoutComments(read(f))).find()).toList();
        assertEquals(1, users.size(), "use core/SystemClipboard instead: " + users);
        assertTrue(users.get(0).toUri().getPath().endsWith(THE_BRIDGE), users::toString);
    }

    /**
     * The tag is written in the poms and in LikeCi, where Java cannot name the constant: one that
     * differs would run the tests at every build, or never.
     */
    @Test
    void thePomLeavesOutTheTagAndTheProfileBringsItBack() throws IOException {
        String helper = read(root().resolve("tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/shared-swt/io/github/jm6cnddxbwftaks/neovim4eclipse/testing/ClipboardForEachTest.java"));
        Matcher constant = Pattern.compile("SYSTEM_CLIPBOARD = \"(\\w+)\"").matcher(helper);
        assertTrue(constant.find(), "the tag's constant moved");
        String tag = constant.group(1);
        String pom = read(root().resolve("pom.xml"));
        assertTrue(pom.contains("<clipboard.excludedGroups>" + tag + "</clipboard.excludedGroups>"), "left out by default: " + tag);
        assertTrue(pom.contains("<id>" + LikeCi.CLIPBOARD.substring("-P".length()) + "</id>"), "LikeCi's profile: " + LikeCi.CLIPBOARD);
        for (String module : List.of("tests/swt", "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests")) {
            assertTrue(read(root().resolve(module).resolve("pom.xml")).contains("${clipboard.excludedGroups}"), module + " leaves the tag out");
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("AGENTS.md"))) {
            dir = dir.getParent();
        }
        assertTrue(dir != null, "no AGENTS.md above the working folder");
        return dir;
    }
}
