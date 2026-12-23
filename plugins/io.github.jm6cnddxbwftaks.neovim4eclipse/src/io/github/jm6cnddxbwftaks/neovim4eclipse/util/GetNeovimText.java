// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HeadedMessage.Link;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HeadedMessage.Point;

/**
 * The words of <i>Get Neovim</i>'s dialogs, as {@link HeadedMessage}s that
 * {@code dialogs/HeadedMessageDialog} lays out, kept apart from the dialogs ({@code prefs/GetNeovim})
 * so the unit tests can read them. Example of the confirmation ({@code [..]} is a field with Copy):
 *
 * <pre>
 *   Install the dedicated Neovim X.Y.Z for Linux arm64?
 *
 *   Folder      Dedicated to the plug-in; no other Neovim is changed.
 *               [/home/you/.local/share/neovim4eclipse-plugin/neovim/la]
 *   Download    This will download nvim-linux-arm64.tar.gz, 10.8 MB, from github.com, which
 *               redirects to release-assets.githubusercontent.com.
 *   From File   This will install an nvim-linux-arm64.tar.gz you already have.
 *               Get nvim-linux-arm64.tar.gz in your browser
 *   SHA-256     Either way, the plug-in checks the archive against this before unpacking.
 *               [2e58d259ffcc6145e5112ea02330126c6b57da09087bb9265fb2fa9aa10b485c]
 *               GitHub release page  ·  VirusTotal report
 * </pre>
 *
 * Why the SHA-256 and the links: the plug-in checks the archive against the hash pinned in it, and a
 * user who wants to check that hash themselves can compare it with GitHub's release page or look it
 * up on VirusTotal. The plug-in never contacts VirusTotal: only the user's click on the link sends
 * the hash, from their browser.
 *
 * <p>"Dedicated" is the word for the plug-in's own Neovim, in {@code neovim/<code>/} of the plug-in's
 * folder ({@link PluginNeovim}): installed for Eclipse alone, apart from any Neovim the user runs
 * elsewhere, which Get Neovim never changes. The dialogs, the preference page's note
 * ({@link NvimProbe}) and the docs all use it, so the user can tell the two apart.
 */
public final class GetNeovimText {

    /** The last row after the lines that name a Neovim of one's own ({@link NeovimOption#rows}). */
    static final String UNCHECKED = "It is run unchecked, so be sure it is Neovim.";

    /**
     * The host GitHub sends the download from, {@code release-assets.githubusercontent.com}, for a
     * wrapped label: its hyphen is the non-breaking one (U+2011), which looks the same. Why: a line may
     * end after a plain hyphen, and the dialog showed "release-" at the end of one line and
     * "assets.githubusercontent.com" on the next. Only for text that is read: it is no host name to
     * connect to or to copy, and a label's text cannot be selected.
     */
    static final String ASSET_HOST_IN_LABEL = "release\u2011assets.githubusercontent.com";

    /** The dialogs' title. */
    public static final String TITLE = "Get Neovim";

    /** The confirmation's buttons, in order; the first is the default. */
    public static final List<String> CONFIRM_BUTTONS = List.of("&Download", "Install from &File...", "Cancel");
    /** The failure dialog's buttons, in order; the first is the default. */
    public static final List<String> FAILED_BUTTONS = List.of("&Retry", "Install from &File...", "Close");

    private GetNeovimText() {
    }

    /**
     * {@code Get Neovim...}, the label of every Get Neovim button (the preference page, the "Neovim
     * not started" notice) and of the menu entry ({@code plugin.xml}, which
     * {@code PluginXmlConsistencyTest} holds to this). The ellipsis says a dialog follows before
     * anything is done, as for any command that asks first.
     *
     * <p>Why no version: one name for one action, in the menu, on the buttons and in the docs, and
     * pictures and docs that do not change with each Neovim release. The version is still shown
     * before anything is installed: the confirmation's heading names it ({@link #confirm}), and so
     * does the preference page's note when it is about the dedicated Neovim ({@link NvimProbe}).
     */
    public static final String LABEL = "Get Neovim...";

    /** The confirmation, before anything is downloaded or unpacked: where it goes, from where, and the check. */
    public static HeadedMessage confirm(NeovimRelease release, NeovimRelease.Archive archive, Path home) {
        return confirm(release, archive, home, null);
    }

    /**
     * {@link #confirm(NeovimRelease, NeovimRelease.Archive, Path)} with a first <i>Why</i> point and a
     * last <i>Instead</i> point, when the plug-in opened the dialog itself (at Eclipse's start, or an
     * editor could not start the dedicated Neovim). Example:
     *
     * <pre>
     *   Why      The dedicated Neovim is not installed. Neovim for Eclipse will only run with the
     *            dedicated Neovim; until it is installed or replaced, editors keep their normal
     *            Eclipse keys.
     *   ...
     *   Instead  To use a Neovim of your own, cancel and start Eclipse with:
     *            [-vmargs -Dneovim4eclipse.nvim=/path/to/nvim] (Copy)
     *            or add this line after -vmargs in eclipse.ini:
     *            [-Dneovim4eclipse.nvim=/path/to/nvim] (Copy)
     *            It is run unchecked, so be sure it is Neovim.
     * </pre>
     *
     * <p>Why "only run with the dedicated Neovim": nothing is searched (not the PATH), so a Neovim
     * already installed (say {@code /usr/bin/nvim}) is not picked up; nothing found by searching runs.
     * The dialog opens by itself only when the startup option {@code -Dneovim4eclipse.nvim}
     * ({@link NeovimOption}) is not set, so the sentence needs no condition. "Or replaced" fits the
     * other first sentence, the files differ from the release. <i>Instead</i> is the way to that
     * installed Neovim: a startup option, not a preference, since 0.2.1 (see {@link NeovimOption}). It shows only here, the one time the reader
     * did not choose to install: opened from the menu or the preference page, the dialog keeps to the
     * dedicated Neovim, the default. The no-archive dialog ({@link #noArchive}) says the same for a
     * machine Neovim publishes no archive for.
     *
     * @param why the reason, or {@code null} when the user opened the dialog
     */
    public static HeadedMessage confirm(NeovimRelease release, NeovimRelease.Archive archive, Path home, String why) {
        List<Point> points = new ArrayList<>();
        boolean openedByPlugIn = why != null && !why.isBlank(); // Why first, Instead last; neither from the menu
        if (openedByPlugIn) {
            points.add(new Point("Why", why + " Neovim for Eclipse will only run with the dedicated Neovim; until it "
                    + "is installed or replaced, editors keep their normal Eclipse keys."));
        }
        points.addAll(List.of(new Point("Folder", "Dedicated to the plug-in; no other Neovim is changed.")
                                .withCopy(home.toString()),
                        new Point("Download", "This will download " + archive.asset() + ", " + megabytes(archive.size())
                                + ", from github.com, which redirects to " + ASSET_HOST_IN_LABEL + "."),
                        new Point("From File", "This will install an " + archive.asset() + " you already have.")
                                .withLinks(inBrowser(archive)),
                        new Point("SHA-256", "Either way, the plug-in checks the archive against this before "
                                + "unpacking.").withCopy(archive.sha256())
                                .withLinks(releasePage(release), virusTotalLink(archive.sha256()))));
        if (openedByPlugIn) {
            // The command in a Copy field of its own, as in the old-setting note: wrapped in the
            // sentence it broke at the "/" of its path.
            points.addAll(NeovimOption.rows("Instead", "To use a Neovim of your own, cancel and start Eclipse with:",
                    NeovimOption.exampleProgram(), UNCHECKED));
        }
        return new HeadedMessage(
                "Install the dedicated Neovim " + release.version() + " for " + archive.platform().describe() + "?",
                points, "");
    }

    /**
     * The done note.
     *
     * @param waits      whether the new Neovim waits for <i>Restart Neovim</i>
     * @param otherInUse the startup option {@code -Dneovim4eclipse.nvim} names another Neovim, so the
     *                   download is not used until the option is removed and Eclipse restarted (the
     *                   plug-in cannot remove a startup option, so there is no button for it)
     */
    public static HeadedMessage done(NeovimVersion version, Path program, String sha256, boolean waits,
            boolean otherInUse) {
        List<Point> points = new ArrayList<>();
        points.add(new Point("Program", "").withCopy(program.toString()));
        if (waits) {
            points.add(new Point("Restart", "The new dedicated Neovim replaces the one running now from the same "
                    + "folder, in this Eclipse or another. Restart Neovim to finish, once no other Eclipse runs it."));
        }
        if (otherInUse) {
            points.add(new Point("Option", "Eclipse was started with -D" + NeovimOption.PROPERTY + ", which names "
                    + "another Neovim. Remove it (from the command line or eclipse.ini) and restart Eclipse to use "
                    + "the dedicated Neovim."));
        }
        points.add(new Point("SHA-256", "The archive matched the one pinned in the plug-in.").withCopy(sha256)
                .withLinks(virusTotalLink(sha256)));
        return new HeadedMessage("The dedicated Neovim " + version + " is installed.", points, "");
    }

    /**
     * The failure dialog: why, and what may help. Example for a proxy that wants a password:
     *
     * <pre>
     *   Neovim was not installed.
     *
     *   Why      The proxy asks for a password (HTTP 407), which Java does not send ...
     *   Fix      Add this line to eclipse.ini, after -vmargs, and restart Eclipse ...:
     *            [-Djdk.http.auth.tunneling.disabledSchemes=]
     *   Then     Enter the proxy's user and password in ... Network Connections, and retry.
     *   Instead  Download nvim-linux-arm64.tar.gz in a browser, then use Install from File.
     *            Get nvim-linux-arm64.tar.gz in your browser  ·  GitHub release page
     * </pre>
     *
     * Mostly <i>Why</i> is the exception's message, written for the user. Two reasons are laid out
     * instead, as their message holds a value to copy or compare: the {@code eclipse.ini} line for a
     * proxy password, and both hashes for a wrong archive (the message keeps them inline, for the log).
     */
    public static HeadedMessage failed(NeovimInstallException e, NeovimRelease release,
            NeovimRelease.Archive archive) {
        NeovimInstallException.Reason reason = e.reason();
        List<Point> points = new ArrayList<>();
        var found = e.found();
        if (reason == NeovimInstallException.Reason.PROXY_PASSWORD) {
            points.add(new Point("Why", "The proxy asks for a password (HTTP 407), which Java does not send "
                    + "through an HTTPS connection by default."));
            points.add(new Point("Fix", "Add this line to eclipse.ini, after -vmargs, and restart Eclipse "
                    + "(Eclipse's own updater needs it too):").withCopy(NeovimDownload.TUNNEL_AUTH_LINE));
            points.add(new Point("Then", "Enter the proxy's user and password in Window > Preferences > General > "
                    + "Network Connections, and retry."));
        } else if (found.isPresent()) {
            points.add(new Point("Why", found.get().fileName() + " is not the Neovim " + release.version()
                    + " archive for " + archive.platform().describe() + ": this file is another version, or damaged."));
            points.add(new Point("Expected", archive.asset() + ", " + bytes(archive.size()) + ", SHA-256:")
                    .withCopy(archive.sha256()));
            points.add(new Point("Your File", bytes(found.get().size()) + ", SHA-256:").withCopy(found.get().sha256()));
        } else {
            points.add(new Point("Why", e.getMessage()));
        }
        if (browserHelps(reason)) {
            points.add(new Point("Instead", "Download " + archive.asset() + " in a browser, then use Install from File.")
                    .withLinks(inBrowser(archive), releasePage(release)));
        }
        if (reason == NeovimInstallException.Reason.DOES_NOT_RUN) {
            // The official build does not run here (a musl Linux such as Alpine): the way left is a
            // Neovim of the system's, with the command in a Copy field, as in the no-archive dialog.
            points.addAll(ownNeovim(release.version()));
        }
        return new HeadedMessage("Neovim was not installed.", points, "");
    }

    /** Whether downloading the archive in a browser may get past the failure: not when the archive itself is the problem. */
    private static boolean browserHelps(NeovimInstallException.Reason reason) {
        return switch (reason) {
            case NETWORK, PROXY_PASSWORD, WRONG_ARCHIVE, WRONG_PLATFORM -> true;
            case DOES_NOT_RUN, BUSY, CANCELLED, FILES -> false;
        };
    }

    /** For a machine Neovim publishes no archive for, such as Linux on a 32-bit processor. */
    public static HeadedMessage noArchive(NeovimVersion version, String osName, String osArch) {
        return new HeadedMessage("Neovim publishes no release archive for " + osName + " on " + osArch + ".",
                ownNeovim(version),
                "");
    }

    /**
     * The <i>Instead</i> rows for a machine where the official build cannot run: a Neovim from the
     * system's packages, named with the startup option, the command in a Copy field (wrapped in a
     * sentence it broke at the {@code /} of its path).
     */
    private static List<Point> ownNeovim(NeovimVersion version) {
        return NeovimOption.rows("Instead", "Install Neovim " + version + " or newer from your system's packages, "
                + "and start Eclipse with:", "/usr/bin/nvim", UNCHECKED);
    }

    /** The VirusTotal page for a hash, which the user may open to see others' scans of the archive. */
    public static URI virusTotal(String sha256) {
        return URI.create("https://www.virustotal.com/gui/file/" + sha256.toLowerCase(Locale.ROOT));
    }

    private static Link virusTotalLink(String sha256) {
        return new Link("VirusTotal report", virusTotal(sha256));
    }

    private static Link releasePage(NeovimRelease release) {
        return new Link("GitHub release page", release.releasePage());
    }

    /**
     * The archive's own URL ({@code Get nvim-linux-arm64.tar.gz in your browser}): a direct download,
     * not a page, so the browser saves the file at once, for Install from File. The label names the
     * file so the user sees it is the archive itself, and the browser because that, not Eclipse, fetches
     * it. "Get", not "Download", which is the button and the row where Eclipse does.
     */
    private static Link inBrowser(NeovimRelease.Archive archive) {
        return new Link("Get " + archive.asset() + " in your browser", archive.url());
    }

    /** {@code 11,367,117 bytes}: exact, as the release page gives it, with separators to read it by. */
    static String bytes(long bytes) {
        return String.format(Locale.ROOT, "%,d bytes", bytes);
    }

    /** {@code 10.8 MB}. */
    static String megabytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
