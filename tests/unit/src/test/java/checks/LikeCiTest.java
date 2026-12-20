// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import ci.LikeCi;
import common.Settings;
import release.LocalTests;

/**
 * {@code releng/tools/ci/LikeCi.java} runs on a developer's machine what the Build workflow runs on
 * GitHub, which is its whole point: when one changes and the other does not, a local run no
 * longer predicts CI. So the workflow must still contain LikeCi's commands, word for word.
 */
class LikeCiTest {

    /** The repository's root: the nearest folder above the working one with the Build workflow. */
    private static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve(".github/workflows/build.yml"))) {
            dir = dir.getParent();
        }
        assertTrue(dir != null, "no .github/workflows/build.yml above the working folder");
        return dir;
    }

    private static String buildYml() throws IOException {
        // Folded YAML lines (run: >) are joined with single spaces, as the runner sees them.
        return Files.readString(root().resolve(".github/workflows/build.yml")).replaceAll("\\s*\\n\\s*", " ");
    }

    @Test
    void theWorkflowRunsLikeCisCommands() throws IOException {
        String build = buildYml();
        assertTrue(build.contains(LikeCi.SHELLCHECK), "build.yml no longer runs: " + LikeCi.SHELLCHECK);
        assertTrue(build.contains(LikeCi.INSTALL), "build.yml no longer installs Neovim with: " + LikeCi.INSTALL);
        assertTrue(build.contains("./mvnw " + LikeCi.UI), "build.yml no longer runs: ./mvnw " + LikeCi.UI);
        assertTrue(build.contains("./mvnw " + LikeCi.INTEGRATION), "build.yml no longer runs: ./mvnw " + LikeCi.INTEGRATION);
        assertTrue(build.contains("xvfb-run -a -s \"" + LikeCi.SCREEN + "\" ./mvnw " + LikeCi.UI),
                "the Linux build job no longer runs under xvfb-run -a -s \"" + LikeCi.SCREEN + "\"");
        assertTrue(build.contains(LikeCi.TEXT_STACK), "build.yml's step \"Runner's text stack\" no longer runs: " + LikeCi.TEXT_STACK);
    }

    @Test
    void optionsComeInAnyOrder() {
        assertEquals(Optional.of(new LikeCi.Options(false, false, false)), LikeCi.Options.parse());
        assertEquals(Optional.of(new LikeCi.Options(true, false, false)), LikeCi.Options.parse("--all"));
        assertEquals(Optional.of(new LikeCi.Options(false, true, false)), LikeCi.Options.parse("--clean"));
        assertEquals(Optional.of(new LikeCi.Options(false, false, true)), LikeCi.Options.parse("--download"));
        assertEquals(Optional.of(new LikeCi.Options(true, true, false)), LikeCi.Options.parse("--all", "--clean"));
        assertEquals(Optional.of(new LikeCi.Options(true, true, false)), LikeCi.Options.parse("--clean", "--all"));
        assertEquals(Optional.of(new LikeCi.Options(true, true, true)), LikeCi.Options.parse("--download", "--clean", "--all"));
    }

    /** Only {@code --download} fetches Neovim from GitHub for the test, and it comes last. */
    @Test
    void onlyTheDownloadSwitchRunsTheDownload() {
        assertEquals(List.of(LikeCi.UI, LikeCi.INTEGRATION), new LikeCi.Options(false, false, false).mavenRuns());
        assertEquals(List.of(LikeCi.ALL), new LikeCi.Options(true, true, false).mavenRuns());
        assertEquals(List.of(LikeCi.UI, LikeCi.INTEGRATION, LikeCi.DOWNLOAD), new LikeCi.Options(false, false, true).mavenRuns());
        assertEquals(List.of(LikeCi.ALL, LikeCi.DOWNLOAD), new LikeCi.Options(true, false, true).mavenRuns());
    }

    /**
     * The download has a Maven profile of its own: every list of excluded tags in the unit module
     * names {@code network}, except that profile's. A new profile that clears the list ({@code
     * -Pall} once did) would download a Neovim release at each run. So would the test without its
     * tag, in every run and in CI.
     */
    @Test
    void onlyTheNetworkProfileRunsTheDownloadTest() throws Exception {
        Tag tag = Class.forName("io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimDownloadLiveTest").getAnnotation(Tag.class);
        assertTrue(tag != null && tag.value().equals("network"), "NeovimDownloadLiveTest has lost its tag: " + tag);
        String pom = Files.readString(root().resolve("tests/unit/pom.xml")).replaceAll("(?s)<!--.*?-->", "");
        int own = pom.indexOf("<id>network</id>");
        assertTrue(own >= 0 && LikeCi.DOWNLOAD.endsWith("-Pnetwork"), "LikeCi runs a profile tests/unit/pom.xml has");
        int ownEnd = pom.indexOf("</profile>", own);
        assertTrue(pom.substring(own, ownEnd).contains("<groups>network</groups>"), "the profile runs the tag");
        Matcher excluded = Pattern.compile("<excludedGroups\\b[^>]*?(?:/>|>([^<]*)</excludedGroups>)").matcher(pom);
        int seen = 0;
        while (excluded.find()) {
            if (excluded.start() < own || excluded.start() > ownEnd) {
                seen++;
                String tags = excluded.group(1) == null ? "" : excluded.group(1);
                assertTrue(List.of(tags.strip().split("\\s*,\\s*")).contains("network"),
                        "tests/unit/pom.xml: " + excluded.group() + " lets the download test run");
            }
        }
        assertTrue(seen > 0, "the pattern finds the pom's excludedGroups");
    }

    /**
     * No routine run has the download, so a release must ask for it: in the Release tool's
     * {@code tests} setting, which {@code check} also prints for macOS and Windows, and in those
     * two systems' cards. Without this check, a lost {@code --download} would go unnoticed.
     */
    @Test
    void aReleaseRunsTheDownload() throws IOException {
        // The tracked file only, read with the Release tool's own parsers: a developer's git-ignored
        // local.properties may set another tests value (check then warns), and must not fail this.
        String tests = Settings.of(Files.readString(root().resolve("releng/tools/release/settings.properties"))).get("tests");
        assertEquals(List.of(LikeCi.ALL, LikeCi.DOWNLOAD), LocalTests.parse(tests).options().mavenRuns(), "tests=" + tests);

        String cards = Files.readString(root().resolve("docs/MANUAL_CHECKS.md"));
        for (String card : List.of("### `rl-pall-macos`", "### `rl-pall-windows`")) {
            int start = cards.indexOf(card);
            assertTrue(start >= 0, "no card " + card);
            String text = cards.substring(start, cards.indexOf("\n### ", start));
            assertTrue(text.contains("LikeCi.java " + tests), card + " no longer runs LikeCi.java " + tests);
        }
    }

    /** A typo must stop the run: it would otherwise test the stale output it meant to delete. */
    @Test
    void anUnknownOrRepeatedOptionIsRefused() {
        assertEquals(Optional.empty(), LikeCi.Options.parse("--cleam"));
        assertEquals(Optional.empty(), LikeCi.Options.parse("--clean", "--clean"));
        assertEquals(Optional.empty(), LikeCi.Options.parse("--all", "--all"));
        assertEquals(Optional.empty(), LikeCi.Options.parse("--download", "--download"));
        assertEquals(Optional.empty(), LikeCi.Options.parse("--all", "extra"));
    }
}
