// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package release;

import java.util.List;
import java.util.Optional;

import ci.LikeCi;
import common.ToolFailure;

/**
 * The {@code tests} setting of the Release tool: the arguments {@code check} passes to
 * {@code releng/tools/ci/LikeCi.java} for its local test run, and prints for macOS and Windows.
 * {@code settings.properties} gives {@code --all --download --clipboard}; a {@code local.properties} may give
 * another, such as {@code --all} or nothing (only what CI runs) on a machine without a network.
 *
 * <p>Two rules, each checked in one place:
 * <ul>
 *   <li><b>Only what runs tests is accepted</b> ({@link #parse}): the setting must be arguments
 *       LikeCi itself accepts for a test run, read by LikeCi's own parser. {@code --text-stack}
 *       (LikeCi prints the fonts and exits 0) or a typo would otherwise let {@code check} record
 *       a commit as tested that no test ran on.</li>
 *   <li><b>A release without the download says so</b> ({@link #missingDownload}): the download
 *       test runs only with {@code --download} (CONTRIBUTING.md, "The download test"), so a setting
 *       without it is allowed but named, as a warning, before and after the test run. The same
 *       holds for {@code --clipboard} ({@link #missingClipboard}).</li>
 * </ul>
 *
 * @param setting the setting as LikeCi gets it, its arguments one space apart, for messages and the record
 * @param args    the setting split into LikeCi's arguments; empty for an empty setting
 * @param options what LikeCi will run with them
 */
public record LocalTests(String setting, List<String> args, LikeCi.Options options) {

    /**
     * The setting, or a failure that names it. Example: {@code "--all --download"} gives the
     * arguments {@code [--all, --download]}; {@code "--text-stack"} and {@code "--al"} fail.
     */
    public static LocalTests parse(String setting) {
        String text = setting == null ? "" : setting.strip();
        List<String> args = text.isEmpty() ? List.of() : List.of(text.split("\\s+"));
        Optional<LikeCi.Options> options = LikeCi.Options.parse(args.toArray(String[]::new));
        if (options.isEmpty()) {
            throw new ToolFailure("the tests setting \"" + text + "\" is not a LikeCi test run (it takes --all, --clean,"
                    + " --download and --clipboard, each once); fix it in releng/tools/release/local.properties or settings.properties");
        }
        // The setting as the run takes it, one space between arguments: a setting written across
        // lines (a properties file's \n) is recorded and shown on one line.
        return new LocalTests(String.join(" ", args), args, options.get());
    }

    /**
     * The warning when this run leaves out the download test, or nothing. Example, for
     * {@code --all}: "the tests setting (--all) has no --download, so this release does not test
     * Get Neovim's real download ...".
     */
    public Optional<String> missingDownload() {
        if (options.download()) {
            return Optional.empty();
        }
        return Optional.of("the tests setting (" + describe() + ") has no --download, so this release does not test Get Neovim's"
                + " real download from GitHub (most likely a releng/tools/release/local.properties sets it). Add --download"
                + " there, or run the download test alone: ./mvnw test -f tests/unit/pom.xml -Pnetwork");
    }

    /**
     * The warning when this run leaves out the tests that use the computer's clipboard, or nothing. The
     * check prints this setting for macOS and Windows, where they run only with {@code --clipboard}.
     */
    public Optional<String> missingClipboard() {
        if (options.clipboard()) {
            return Optional.empty();
        }
        return Optional.of("the tests setting (" + describe() + ") has no --clipboard, so on macOS and Windows this release does not"
                + " test the computer's own clipboard (most likely a releng/tools/release/local.properties sets it). Add --clipboard there");
    }

    /** The setting for a message: {@code "--all --download"}, or for an empty one {@code "with no options: only what CI runs"}. */
    public String describe() {
        return setting.isEmpty() ? "with no options: only what CI runs" : setting;
    }
}
