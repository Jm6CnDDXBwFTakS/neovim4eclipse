// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import ci.LikeCi;
import common.Settings;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.RepositoryFiles;
import release.LocalTests;

/**
 * {@code releng/tools/ci/LikeCi.java} runs the tests on a developer's machine the way the Build
 * workflow runs them on GitHub, which is its whole point: when one changes and the other does not, a
 * local run no longer predicts CI. So the workflow must still contain, word for word, the commands
 * both run: the Maven commands of {@code --ci-only}, the Neovim install, the shell scripts' lint and
 * the text stack's print. Without {@code --ci-only} LikeCi runs more test groups
 * ({@link LikeCi#BEFORE_PUSH}, {@link LikeCi#INPUT_METHOD}), which the workflow does not have.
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

    /** A POM without its comments (a profile in a comment does not exist) and without white space between tags. */
    private static String pom(String path) throws IOException {
        return Files.readString(root().resolve(path)).replaceAll("(?s)<!--.*?-->", "").replaceAll(">\\s+", ">").replaceAll("\\s+<", "<");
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
        assertEquals(Optional.of(new LikeCi.Options(false, false, false, false)), LikeCi.Options.parse());
        assertEquals(Optional.of(new LikeCi.Options(true, false, false, false)), LikeCi.Options.parse("--ci-only"));
        assertEquals(Optional.of(new LikeCi.Options(false, true, false, false)), LikeCi.Options.parse("--clean"));
        assertEquals(Optional.of(new LikeCi.Options(false, false, true, false)), LikeCi.Options.parse("--download"));
        assertEquals(Optional.of(new LikeCi.Options(true, true, false, false)), LikeCi.Options.parse("--ci-only", "--clean"));
        assertEquals(Optional.of(new LikeCi.Options(true, true, false, false)), LikeCi.Options.parse("--clean", "--ci-only"));
        assertEquals(Optional.of(new LikeCi.Options(true, true, true, false)), LikeCi.Options.parse("--download", "--clean", "--ci-only"));
        assertEquals(Optional.of(new LikeCi.Options(true, false, false, true)), LikeCi.Options.parse("--clipboard", "--ci-only"));
    }

    /** Only {@code --download} fetches Neovim from GitHub for the test, and it comes last. */
    @Test
    void onlyTheDownloadSwitchRunsTheDownload() {
        for (int processors : List.of(1, 10)) {
            for (boolean ciOnly : List.of(false, true)) {
                List<List<String>> without = new LikeCi.Options(ciOnly, false, false, false).mavenRuns(processors, true);
                assertFalse(without.stream().flatMap(List::stream).anyMatch(LikeCi.DOWNLOAD::equals), "no download in " + without);
                List<List<String>> with = new ArrayList<>(without);
                with.add(List.of(LikeCi.DOWNLOAD));
                assertEquals(with, new LikeCi.Options(ciOnly, false, true, false).mavenRuns(processors, true));
            }
        }
    }

    /**
     * The input method tests come in a run of their own, after CI's groups and before the download, where
     * their session can start; {@code --ci-only} never has them. The UI tests' other runs leave their
     * tag out: they would fail there, outside the session.
     */
    @Test
    void theInputMethodTestsRunAloneAndOnlyInTheirSession() throws IOException {
        for (int processors : List.of(1, 10)) {
            LikeCi.Options all = new LikeCi.Options(false, false, true, false);
            List<List<String>> expected = new ArrayList<>(all.mavenRuns(processors, false));
            expected.add(expected.size() - 1, List.of(LikeCi.INPUT_METHOD));
            assertEquals(expected, all.mavenRuns(processors, true));
            LikeCi.Options ciOnly = new LikeCi.Options(true, false, true, false);
            assertEquals(ciOnly.mavenRuns(processors, false), ciOnly.mavenRuns(processors, true));
        }
        assertTrue(Files.isRegularFile(root().resolve(LikeCi.INPUT_METHOD_SESSION)), LikeCi.INPUT_METHOD_SESSION);

        String pom = pom("tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/pom.xml");
        Matcher lists = Pattern.compile("<ui.excludedGroups>([^<]+)</ui.excludedGroups>").matcher(pom);
        int seen = 0;
        while (lists.find()) {
            seen++;
            assertTrue(List.of(lists.group(1).split(",")).contains("inputMethod"), "runs the input method tests: " + lists.group());
        }
        assertEquals(2, seen, "the lists of -Pui and -PbeforePush; every other profile names the one tag it runs");
    }

    /**
     * Only Linux runs the input method tests in the session script: it needs Linux's programs, and stops
     * before Maven starts where they are missing, so on macOS the run would fail without a test having run.
     */
    @Test
    void onlyLinuxRunsTheInputMethodTestsInTheSession() {
        assertTrue(LikeCi.inSession("Linux", LikeCi.INPUT_METHOD));
        assertFalse(LikeCi.inSession("Mac OS X", LikeCi.INPUT_METHOD));
        assertFalse(LikeCi.inSession("Windows 11", LikeCi.INPUT_METHOD));
        for (String other : List.of(LikeCi.UI, LikeCi.INTEGRATION, LikeCi.BEFORE_PUSH, LikeCi.BEFORE_PUSH_BUT_UNIT, LikeCi.UNIT,
                LikeCi.TIMED, LikeCi.DOWNLOAD, LikeCi.CLEAN)) {
            assertFalse(LikeCi.inSession("Linux", other), other);
        }
    }

    /**
     * What runs at the same time, and where: LikeCi with processors to spare runs the unit module
     * beside the others and its time-measuring tests after them, alone; on fewer, and with {@code
     * --ci-only} always, one Maven run follows another.
     */
    @Test
    void theRunsAreSideBySideOnlyWithRoomAndNeverForCiOnly() {
        LikeCi.Options beforePush = new LikeCi.Options(false, false, false, false);
        assertEquals(List.of(List.of(LikeCi.BEFORE_PUSH_BUT_UNIT, LikeCi.UNIT), List.of(LikeCi.TIMED)), beforePush.mavenRuns(4, false));
        assertEquals(List.of(List.of(LikeCi.BEFORE_PUSH)), beforePush.mavenRuns(3, false));
        assertEquals(List.of(List.of(LikeCi.UI), List.of(LikeCi.INTEGRATION)), new LikeCi.Options(true, false, false, false).mavenRuns(10, false));
    }

    /**
     * The parts of a side-by-side run add up to the whole: the module and the tag one part
     * leaves out are the ones another runs. A time-measuring test in another module would run beside
     * the unit tests, which it must not: LikeCi then needs a run of its own for that module too.
     */
    @Test
    void theSideBySidePartsLeaveNothingOut() throws IOException {
        assertEquals(LikeCi.BEFORE_PUSH + " -pl !tests/unit", LikeCi.BEFORE_PUSH_BUT_UNIT);
        assertTrue(LikeCi.UNIT.endsWith(" -f tests/unit/pom.xml -PbeforePush -Dgroups=!timeoutReliant"), LikeCi.UNIT);
        assertTrue(LikeCi.TIMED.contains(" -f tests/unit/pom.xml -PtimeoutReliant "), LikeCi.TIMED);

        Pattern tagged = Pattern.compile("(?m)^\\s*@Tag\\(\"timeoutReliant\"\\)");
        List<String> elsewhere = new ArrayList<>();
        int inUnit = 0;
        for (Path file : RepositoryFiles.paths(root()).stream().filter(f -> f.toString().endsWith(".java")).toList()) {
            if (tagged.matcher(Files.readString(file)).find()) {
                if (file.startsWith(root().resolve("tests/unit"))) {
                    inUnit++;
                } else {
                    elsewhere.add(file.getFileName().toString());
                }
            }
        }
        assertTrue(inUnit > 0, "the pattern finds the unit module's tagged tests");
        assertEquals(List.of(), elsewhere, "timeoutReliant tests outside tests/unit: LikeCi would run them under load");
    }

    /**
     * Each profile LikeCi names is in every POM that needs it. The root POM's rule against unknown
     * profiles (next test) is content when one module has it, so {@code beforePush} renamed in the UI
     * tests' POM alone would leave those tests out of a run that passes.
     */
    @Test
    void theProfilesLikeCiNamesExist() throws IOException {
        String unit = "tests/unit/pom.xml";
        String ui = "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/pom.xml";
        Map<String, List<String>> poms = Map.of(LikeCi.UI, List.of(ui), LikeCi.INTEGRATION, List.of(unit),
                LikeCi.BEFORE_PUSH, List.of(ui, unit), LikeCi.UNIT, List.of(unit), LikeCi.TIMED, List.of(unit),
                LikeCi.DOWNLOAD, List.of(unit), LikeCi.INPUT_METHOD, List.of(ui), LikeCi.CLIPBOARD, List.of("pom.xml"));
        for (Map.Entry<String, List<String>> run : poms.entrySet()) {
            Matcher profile = Pattern.compile("-P(\\w+)").matcher(run.getKey());
            assertTrue(profile.find(), "no profile in: " + run.getKey());
            for (String pom : run.getValue()) {
                assertTrue(pom(pom).contains("<profile><id>" + profile.group(1) + "</id>"),
                        pom + " has no profile " + profile.group(1) + ", which LikeCi runs: " + run.getKey());
            }
        }
    }

    /**
     * The root POM refuses a profile that does not exist, in every module (they inherit it). Maven
     * only warns: without the rule, {@code ./mvnw verify} with a misspelled profile runs no UI test
     * and passes. The whole block is compared, not the rule's name looked for, since many small
     * additions turn it off and leave the name there: {@code <phase>none</phase>}, {@code
     * <level>WARN</level>}, {@code <inherited>false</inherited>}. For the same reason no other POM
     * may name the execution (it would change the inherited one), no POM may set the Enforcer's
     * properties, and each configures the Enforcer only inside an execution of its own. Example:
     * {@code <skip>} beside {@code <executions>} instead of in one skips the inherited rule too.
     */
    @Test
    void theBuildRefusesAnUnknownProfile() throws IOException {
        String rootPom = pom("pom.xml").replaceAll("<message>[^<]*</message>", "");
        // The main build's own plug-ins: not those a <profile> further down would add only when it is on.
        String active = rootPom.substring(rootPom.indexOf("</pluginManagement>"), rootPom.indexOf("</build>"));
        String rule = "<plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-enforcer-plugin</artifactId>"
                + "<executions><execution><id>known-profiles</id><goals><goal>enforce</goal></goals>"
                + "<configuration><rules><requireProfileIdsExist></requireProfileIdsExist></rules></configuration>"
                + "</execution></executions></plugin>";
        assertTrue(active.contains(rule), "pom.xml no longer has, as an active plug-in and with nothing added: " + rule);

        List<Path> poms = RepositoryFiles.paths(root()).stream().filter(f -> f.getFileName().toString().equals("pom.xml")).toList();
        assertTrue(poms.size() > 5, "the modules' POMs are found: " + poms);
        Pattern forEveryExecution = Pattern.compile("(?s)<artifactId>maven-enforcer-plugin</artifactId>(?:(?!</plugin>).)*<configuration");
        List<Path> naming = new ArrayList<>();
        for (Path file : poms) {
            String text = pom(root().relativize(file).toString());
            assertFalse(text.contains("enforcer.skip") || text.contains("enforcer.fail"), file + " turns the Enforcer's rules off");
            String outsideExecutions = text.replaceAll("(?s)<execution>.*?</execution>", "");
            assertFalse(forEveryExecution.matcher(outsideExecutions).find(), file + " configures the Enforcer for every execution, known-profiles too");
            if (text.contains("known-profiles")) {
                naming.add(root().relativize(file));
            }
        }
        assertEquals(List.of(Path.of("pom.xml")), naming, "only the root POM has the execution");
        assertFalse(Files.readString(root().resolve(".mvn/maven.config")).contains("enforcer."), ".mvn/maven.config changes the Enforcer");
    }

    /**
     * The download has a Maven profile of its own: every list of excluded tags in the unit module
     * names {@code network}, except that profile's. A profile that clears the list would download a
     * Neovim release at each run. So would the test without its tag, in every run and in CI.
     */
    @Test
    void onlyTheNetworkProfileRunsTheDownloadTest() throws Exception {
        Tag tag = Class.forName("io.github.jm6cnddxbwftaks.neovim4eclipse.util.NeovimDownloadLiveTest").getAnnotation(Tag.class);
        assertTrue(tag != null && tag.value().equals("network"), "NeovimDownloadLiveTest has lost its tag: " + tag);
        String pom = pom("tests/unit/pom.xml");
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
     * No routine run has the download, nor on macOS and Windows the tests that use the computer's
     * clipboard, so a release must ask for both: in the Release tool's
     * {@code tests} setting, which {@code check} also prints for macOS and Windows, and in those
     * two systems' cards. Without this check, a lost switch would go unnoticed.
     */
    @Test
    void aReleaseRunsTheDownloadAndTheClipboardTests() throws IOException {
        // The tracked file only, read with the Release tool's own parsers: a developer's git-ignored
        // local.properties may set another tests value (check then warns), and must not fail this.
        String tests = Settings.of(Files.readString(root().resolve("releng/tools/release/settings.properties"))).get("tests");
        LikeCi.Options options = LocalTests.parse(tests).options();
        assertTrue(!options.ciOnly() && options.download() && options.clipboard(), "tests=" + tests);

        String cards = Files.readString(root().resolve("docs/MANUAL_CHECKS.md"));
        for (String card : List.of("### `rl-tests-macos`", "### `rl-tests-windows`")) {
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
        assertEquals(Optional.empty(), LikeCi.Options.parse("--ci-only", "--ci-only"));
        assertEquals(Optional.empty(), LikeCi.Options.parse("--download", "--download"));
        assertEquals(Optional.empty(), LikeCi.Options.parse("--clipboard", "--clipboard"));
        assertEquals(Optional.empty(), LikeCi.Options.parse("--ci-only", "extra"));
    }
}
