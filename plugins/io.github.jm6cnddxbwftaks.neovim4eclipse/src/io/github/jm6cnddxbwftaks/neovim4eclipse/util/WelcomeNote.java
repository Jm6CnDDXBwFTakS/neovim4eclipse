// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.List;

/**
 * Decides whether to greet the user when Neovim first starts in an editor, and what to say: the
 * part of {@code editor/WelcomeNotice} that needs no Eclipse, so that it is unit-tested. The
 * dialog, the preferences and the UI thread stay in that class.
 *
 * <h2>Once, and again for each new minor version</h2>
 * The installation remembers the <em>feature line</em> it last greeted for: the version's
 * {@code major.minor} ({@code "0.1"} for 0.1.5). Comparing lines, not full versions, keeps patch
 * releases quiet; a minor release is where behavior may change before 1.0.0 (see CHANGELOG.md),
 * so that is when "what's new" is worth a dialog:
 *
 * <pre>
 *   last shown   running         decide()
 *   (none)       0.1.5.qualifier WELCOME   first run after installing
 *   "0.1"        0.1.6           NONE      a patch release
 *   "0.1"        0.2.0           UPDATED   a new minor version: point to the change log
 *   "0.2"        0.1.6           NONE      a downgrade says nothing
 *   "garbage"    0.1.5           WELCOME   an unreadable record counts as none
 * </pre>
 *
 * <p>Users who installed before this note existed have no record, so they get the welcome once
 * too, which is harmless and tells them about the toggle and the preferences.
 */
public final class WelcomeNote {

    /** What to show when Neovim starts in an editor. */
    public enum Kind {
        /** Nothing: already greeted for this feature line (or a newer one). */
        NONE,
        /** The welcome: what the plug-in does and where its switches are. */
        WELCOME,
        /** A short "updated to x.y" note with a link to the change log. */
        UPDATED
    }

    /** The dialog's title for both kinds. */
    public static final String TITLE = "Neovim for Eclipse";

    /**
     * The welcome's buttons, in order; the last, Close, is the default, so Enter just dismisses it.
     * The indexes are what a press reports ({@code dialogs/ButtonAction}): {@link #WELCOME_PREFERENCES},
     * {@link #WELCOME_DOCUMENTATION}.
     */
    public static final List<String> WELCOME_BUTTONS = List.of("Open Preferences", "Documentation", "Close");
    /** Index of "Open Preferences" in {@link #WELCOME_BUTTONS}. */
    public static final int WELCOME_PREFERENCES = 0;
    /** Index of "Documentation" in {@link #WELCOME_BUTTONS}. */
    public static final int WELCOME_DOCUMENTATION = 1;

    /** The update note's buttons, in order; the last, Close, is the default. */
    public static final List<String> UPDATED_BUTTONS = List.of("What's New", "Close");
    /** Index of "What's New" in {@link #UPDATED_BUTTONS}. */
    public static final int UPDATED_WHATS_NEW = 0;

    /** The toggle command (plugin.xml), whose key binding the welcome names. */
    public static final String TOGGLE_COMMAND_ID = "io.github.jm6cnddxbwftaks.neovim4eclipse.commands.toggleMode";

    /**
     * The toggle's key binding as {@code plugin.xml} declares it, in Eclipse's platform-neutral
     * notation ({@code M1} is Ctrl, or Command on macOS). The welcome names it when Eclipse cannot say
     * which binding is active (see {@code WelcomeNotice.toggleKey}); {@code PluginXmlConsistencyTest}
     * checks that it matches {@code plugin.xml}.
     */
    public static final String DEFAULT_TOGGLE_SEQUENCE = "M1+M2+F2";

    /**
     * Menu paths as the notes write them: the parts joined by {@code ›} with no-break spaces around
     * it, so a wrapping line never splits a path ("Preferences ›" at a line's end, "Neovim" on the
     * next, as the update note did on Linux).
     */
    static final String MENU_PATH_PREFERENCES = "Preferences\u00A0\u203A\u00A0Neovim";
    static final String MENU_PATH_WELCOME = "Neovim\u00A0\u203A\u00A0Welcome";

    /** The README, opened by the welcome's Documentation button. */
    public static final String DOCUMENTATION_URL = "https://github.com/Jm6CnDDXBwFTakS/neovim4eclipse#readme";

    /** The change log, opened by the update note's What's New button. */
    public static final String CHANGELOG_URL =
            "https://github.com/Jm6CnDDXBwFTakS/neovim4eclipse/blob/main/CHANGELOG.md";

    private WelcomeNote() {
    }

    /**
     * Whether to show a note now.
     *
     * @param lastShownLine the feature line recorded when a note was last shown ({@code "0.1"}), or
     *                      {@code null} / empty if none was
     * @param runningVersion the plug-in's bundle version, for example {@code "0.1.5.qualifier"}
     */
    public static Kind decide(String lastShownLine, String runningVersion) {
        int[] running = parse(runningVersion);
        int[] last = parse(lastShownLine);
        if (running == null) {
            return Kind.NONE; // cannot tell; better quiet than a dialog on every start
        }
        if (last == null) {
            return Kind.WELCOME;
        }
        int order = Integer.compare(running[0], last[0]) != 0
                ? Integer.compare(running[0], last[0])
                : Integer.compare(running[1], last[1]);
        return order > 0 ? Kind.UPDATED : Kind.NONE;
    }

    /**
     * The feature line to record after showing a note: {@code "0.1"} for {@code "0.1.5.qualifier"}.
     * Returns {@code null} for a version that cannot be read, so nothing misleading is stored.
     */
    public static String featureLine(String version) {
        int[] parsed = parse(version);
        return parsed == null ? null : parsed[0] + "." + parsed[1];
    }

    /**
     * The welcome's parts, which {@code dialogs/HeadedMessageDialog} lays out. For example, with the default key binding on Linux, the first point is
     * "Enable, Disable" with "Ctrl+Shift+F2, the Neovim toolbar button, or Quick Access ...".
     *
     * @param toggleKey the toggle command's key binding as Eclipse formats it ({@code "Ctrl+Shift+F2"},
     *                  on macOS {@code "⇧⌘F2"}), or {@code null} / empty if the user removed it
     */
    public static HeadedMessage welcome(String toggleKey) {
        String ways = "the Neovim toolbar button, or Quick Access (search \"Toggle Neovim\")";
        String toggle = toggleKey == null || toggleKey.isBlank()
                ? Character.toUpperCase(ways.charAt(0)) + ways.substring(1)
                : toggleKey + ", " + ways;
        return new HeadedMessage(
                "Neovim now handles the keys in this editor: a real Neovim, with your own init.lua, edits "
                        + "the file you see. Eclipse still owns files, content assist and its own commands.",
                List.of(new HeadedMessage.Point("Enable, Disable",
                        toggle + ". Off, the editor uses Eclipse's own keys."),
                        new HeadedMessage.Point("Eclipse Actions",
                                "gd and K use Eclipse's Open Declaration and hover. :w, :q, :e and gt act on "
                                        + "Eclipse's editors. The \"+ register is the system clipboard."),
                        new HeadedMessage.Point("Settings",
                                MENU_PATH_PREFERENCES + ": which Neovim runs, the toolbar button and the menu, the "
                                        + "status bar. On Ctrl Keys: which Ctrl+letter keys go to Neovim and "
                                        + "which stay Eclipse's.")),
                MENU_PATH_WELCOME + " shows this again. Documentation and known limitations are on the "
                        + "project page.");
    }

    /** The welcome as one text ({@link HeadedMessage#plain()}). */
    public static String welcomeMessage(String toggleKey) {
        return welcome(toggleKey).plain();
    }

    /**
     * The update note, for example "Neovim for Eclipse was updated to 0.2.0. ...".
     *
     * @param runningVersion the bundle version; only {@code major.minor.micro} is shown, not the
     *                       build qualifier
     */
    public static String updatedMessage(String runningVersion) {
        return "Neovim for Eclipse was updated to " + releaseVersion(runningVersion) + ".\n\n"
                + "The change log lists what is new and what behaves differently. "
                + "This note appears once for each new minor version; turn it off on " + MENU_PATH_PREFERENCES + ".";
    }

    /** {@code "0.2.0"} for {@code "0.2.0.v20261101-1200"}; the input itself if it has fewer parts. */
    static String releaseVersion(String version) {
        if (version == null) {
            return "";
        }
        String[] parts = version.split("\\.");
        return parts.length <= 3 ? version : parts[0] + "." + parts[1] + "." + parts[2];
    }

    /** {@code {major, minor}} of {@code "0.1"} or {@code "0.1.5.qualifier"}; {@code null} if unreadable. */
    private static int[] parse(String version) {
        if (version == null) {
            return null;
        }
        String[] parts = version.strip().split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            return major < 0 || minor < 0 ? null : new int[] { major, minor };
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
