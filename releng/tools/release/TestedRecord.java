// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package release;

import java.util.Optional;

import common.ToolFailure;

/**
 * What {@code check} writes to {@code .tool-cache/release-tool/tested} once the local tests pass:
 * the commit, and the {@code tests} setting the run used ({@link LocalTests}). {@code promote}
 * wants the commit; the status shows the setting as recorded, not as the setting reads now, so
 * that a {@code local.properties} changed after the run cannot make it name a run that never was.
 *
 * <p>The file, two lines:
 * <pre>
 *   0bdfae21720724ac8070be1b8b1db1e85ff4aee8
 *   tests=--all --download
 * </pre>
 * A file from before the setting was recorded holds only the commit: it still counts for
 * {@code promote}, and the status says the setting was not recorded.
 *
 * @param commit  the commit the tests passed on (40 hex digits); empty when the file has none
 * @param setting the {@code tests} setting of that run, empty when the file does not say
 */
public record TestedRecord(String commit, Optional<String> setting) {

    private static final String SETTING = "tests=";

    /** The record for a run of {@code tests} on {@code commit}. */
    public static TestedRecord of(String commit, LocalTests tests) {
        return new TestedRecord(commit, Optional.of(tests.setting()));
    }

    /**
     * The record a file holds; {@link #NONE} when there is no file, it is empty, or its first line
     * is not a commit id, so that nothing but a recorded commit counts as tested.
     */
    public static TestedRecord parse(String text) {
        String[] lines = text == null ? new String[0] : text.strip().split("\\R");
        if (lines.length == 0 || !lines[0].strip().matches("[0-9a-f]{40}")) {
            return NONE;
        }
        Optional<String> setting = lines.length > 1 && lines[1].startsWith(SETTING)
                ? Optional.of(lines[1].substring(SETTING.length()).strip()) : Optional.empty();
        return new TestedRecord(lines[0].strip(), setting);
    }

    /** No recorded run. */
    public static final TestedRecord NONE = new TestedRecord("", Optional.empty());

    /** The file's text. */
    public String text() {
        return commit + "\n" + setting.map(s -> SETTING + s + "\n").orElse("");
    }

    /**
     * How the status names the run. Examples: {@code "LikeCi --all --download"}; {@code "LikeCi
     * with no options: only what CI runs; no download test"}; {@code "setting not recorded"}.
     */
    public String describe() {
        return setting.map(s -> {
            LocalTests tests;
            try {
                tests = LocalTests.parse(s);
            } catch (ToolFailure e) {
                // Not the text itself: a hand-edited file could hold terminal control characters.
                return "a recorded setting that is not a test run LikeCi takes";
            }
            return "LikeCi " + tests.describe() + (tests.options().download() ? "" : "; no download test");
        }).orElse("setting not recorded");
    }
}
