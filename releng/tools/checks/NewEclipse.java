// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import common.EclipseCopy;

/**
 * The {@code new} launch of {@code ManualChecks.java} (card {@code mp-setup}): an Eclipse package
 * you downloaded and unpacked, started as a new user meets it, without the plug-in, with a plug-in
 * folder and a workspace of its own, both empty. Example:
 * <pre>
 *   java releng/tools/checks/ManualChecks.java launch mp-setup --eclipse ~/Downloads/eclipse/eclipse
 *   java releng/tools/checks/ManualChecks.java launch mp-setup --eclipse ~/Downloads/eclipse/eclipse --proxy
 * </pre>
 *
 * <h2>The package stays as you unpacked it</h2>
 * Each launch starts a fresh copy of the package, never the package itself: the Marketplace
 * install puts the plug-in into the Eclipse it runs in, and the card runs twice (direct, then
 * through a proxy), each time on an Eclipse that has never seen it. The copy is
 * {@link EclipseCopy#copyTree}'s, the one {@code InstallCheck} and the checks' Eclipse use: the
 * bundles are hard links (no new space; p2 never rewrites a bundle in place), the rest real
 * copies. So "unpack the package again" is one launch, in a few seconds.
 *
 * <h2>The rules, each checked in one place</h2>
 * <ul>
 * <li>What a launch deletes is only the contents of three folders under the root,
 * {@link #FOLDERS} ({@code mp-eclipse}, {@code xdg-mp}, {@code ws-mp}), after a question, and only
 * while no Eclipse runs in {@code ws-mp}. The package is never under the root ({@link #refusal}),
 * so it is never among what is deleted.</li>
 * <li>The package is a new Eclipse: one that has no part of the plug-in installed. The proof is
 * p2's own answer, asked of the copy before it starts ({@code -listInstalledRoots}, read by
 * {@link EclipseCopy#installedVersion}): it sees the feature wherever p2 put its files, so the
 * Marketplace and <i>Install New Software</i> are covered whatever the folder. {@link #refusal}
 * also stops a package whose {@code plugins/}, {@code features/} or {@code dropins/} shows the
 * plug-in, before anything is emptied. (An Eclipse made by the Eclipse Installer, whose bundles
 * and p2 data are shared under {@code ~/.p2}, is not a package from eclipse.org and not
 * supported: its copy would share that data.)</li>
 * <li>The tool downloads nothing: the package is yours to download and check, as any program from
 * the internet. {@code --proxy} writes one file, into the copy: where its path really ends is
 * checked before the write, so a link the package brings cannot carry it elsewhere.</li>
 * </ul>
 *
 * <p>The order of a launch is {@link #STEPS}: everything refused is refused before anything is
 * emptied, and the workspace is checked again after the question, which may wait a while.
 *
 * <h2>{@code --proxy}: the copy's Network Connections set before it starts</h2>
 * Eclipse keeps the proxy settings of <i>Window → Preferences → General → Network Connections</i>
 * in its configuration area, {@code configuration/.settings/org.eclipse.core.net.prefs}. Written
 * there before the first start ({@link #proxyPreferences}), they are what the dialog shows and
 * what p2, the Marketplace client and the plug-in's download use: Active Provider <i>Manual</i>,
 * HTTP and HTTPS through {@code checks/Proxy.java} on {@code 127.0.0.1:3128}. The proxy prints
 * each host it reaches, which is the check that the setting was used: without the file nothing
 * goes through it.
 */
final class NewEclipse {

    /** The copy of the package, under the root: the folder the copy goes in. */
    static final String COPY = "mp-eclipse";

    /** The plug-in folder ({@code XDG_DATA_HOME}) of the new Eclipse, under the root. */
    static final String XDG = "xdg-mp";

    /** The workspace of the new Eclipse, under the root. */
    static final String WORKSPACE = "ws-mp";

    /** The folders a launch empties, under the root; nothing else is deleted. */
    static final List<String> FOLDERS = List.of(COPY, XDG, WORKSPACE);

    /** The start of every file name of the plug-in's bundle and feature ({@code ..._0.3.7.jar}). */
    static final String PLUGIN = "io.github.jm6cnddxbwftaks.neovim4eclipse";

    /** Where a package keeps its preferences of Network Connections, below the folder with {@code eclipse.ini}. */
    static final Path NET_PREFERENCES = Path.of("configuration", ".settings", "org.eclipse.core.net.prefs");

    private NewEclipse() {
    }

    /** The steps of a launch ({@code ManualChecksTool.launchNew}), in order. */
    enum Step { REFUSE, WORKSPACE_FREE, ASK_TO_EMPTY, WORKSPACE_STILL_FREE, EMPTY, COPY, NOT_INSTALLED_IN_COPY, START }

    /** {@link Step} in the order a launch takes them. */
    static final List<Step> STEPS = List.of(Step.REFUSE, Step.WORKSPACE_FREE, Step.ASK_TO_EMPTY, Step.WORKSPACE_STILL_FREE,
            Step.EMPTY, Step.COPY, Step.NOT_INSTALLED_IN_COPY, Step.START);

    /**
     * Why {@code installation} may not be the new Eclipse, or empty when it may: it must be an
     * Eclipse ({@link EclipseCopy#isEclipse}), lie outside {@code root} (the folders a launch
     * empties are there, and a package inside would be copied into itself), hold the root neither
     * (the copy would copy itself, and {@code setup} would write into the package), and show no
     * plug-in in {@code plugins/}, {@code features/} or {@code dropins/} (the early stop for your
     * own Eclipse; the proof is p2's, on the copy). Both paths are real paths ({@code toRealPath}),
     * so a link cannot hide where the package is.
     */
    static Optional<String> refusal(Path installation, Path root) throws IOException {
        if (!EclipseCopy.isEclipse(installation)) {
            return Optional.of(installation + " is not an Eclipse installation (no eclipse.ini and plugins/ there):"
                    + " name the eclipse program of the package you unpacked");
        }
        if (installation.startsWith(root)) {
            return Optional.of(installation + " is inside " + root + ", whose " + String.join(", ", FOLDERS)
                    + " a launch empties: unpack the package somewhere else");
        }
        if (root.startsWith(installation)) {
            return Optional.of(root + " is inside the package " + installation + ", which a launch never changes:"
                    + " use another --root");
        }
        Path inner = installation.resolve(EclipseCopy.inner(installation));
        for (String folder : List.of("plugins", "features", "dropins")) {
            Optional<Path> found = plugInIn(inner.resolve(folder));
            if (found.isPresent()) {
                return Optional.of(installation + " has the plug-in already (" + found.get() + "): mp-setup wants a"
                        + " new Eclipse, a package from eclipse.org/downloads/packages unpacked into a new folder");
            }
        }
        return Optional.empty();
    }

    /** The first entry of {@code folder} (not below it) whose name starts with {@link #PLUGIN}, if any. */
    private static Optional<Path> plugInIn(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return Optional.empty();
        }
        try (Stream<Path> entries = Files.list(folder)) {
            return entries.filter(e -> e.getFileName().toString().toLowerCase(Locale.ROOT).startsWith(PLUGIN)).findFirst();
        }
    }

    /**
     * The real path of {@code path}, which may not exist yet: the real path of its nearest existing
     * folder, with the rest added. Example: with {@code /var} a link to {@code /private/var} and no
     * {@code n4e-checks} yet, {@code /var/n4e-checks} gives {@code /private/var/n4e-checks}.
     */
    static Path realPath(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        Path existing = absolute;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        return existing == null ? absolute : existing.toRealPath().resolve(existing.relativize(absolute).toString());
    }

    /**
     * Why {@code folder}, one of {@link #FOLDERS}, may not be emptied and filled, or empty when it
     * may: a symbolic link there (made by hand) would be removed as a link and its target written
     * into instead. Example: {@code mp-eclipse} linked to {@code ~/Downloads}.
     */
    static Optional<String> folderRefusal(Path folder) {
        return Files.isSymbolicLink(folder)
                ? Optional.of(folder + " is a symbolic link; a launch empties and fills it, so make it a plain folder (or delete it)")
                : Optional.empty();
    }

    /**
     * The program in the copy that stands where {@code program} stands in the package. Examples:
     * {@code ~/dl/eclipse/eclipse} copied to {@code <root>/mp-eclipse/eclipse} gives
     * {@code <root>/mp-eclipse/eclipse/eclipse}; {@code /Apps/Eclipse.app/Contents/MacOS/eclipse}
     * gives {@code .../mp-eclipse/Eclipse.app/Contents/MacOS/eclipse}.
     */
    static Path programInCopy(Path installation, Path program, Path copy) {
        return copy.resolve(installation.relativize(program).toString());
    }

    /**
     * The preferences of Network Connections that send HTTP and HTTPS through a proxy on
     * {@code 127.0.0.1:port}: Active Provider <i>Manual</i> ({@code proxiesEnabled} on, the
     * system's proxies off), the loopback addresses direct. Example, for 3128: the HTTPS lines are
     * {@code proxyData/HTTPS/host=127.0.0.1} and {@code proxyData/HTTPS/port=3128}.
     */
    static String proxyPreferences(int port) {
        StringBuilder text = new StringBuilder("""
                eclipse.preferences.version=1
                proxiesEnabled=true
                systemProxiesEnabled=false
                nonProxiedHosts=localhost|127.0.0.1
                """);
        for (String type : List.of("HTTP", "HTTPS")) {
            text.append("proxyData/").append(type).append("/host=127.0.0.1\n")
                    .append("proxyData/").append(type).append("/port=").append(port).append('\n')
                    .append("proxyData/").append(type).append("/hasAuth=false\n");
        }
        return text.toString();
    }

    /**
     * Copies {@code installation} into {@code copies} and, with {@code proxy}, writes
     * {@link #proxyPreferences} into the copy; returns the copy. {@code copies} is empty: the
     * caller emptied it.
     */
    static Path copy(Path installation, Path copies, boolean proxy) throws IOException {
        Path copy = copies.resolve(installation.getFileName().toString());
        Path inner = EclipseCopy.inner(installation);
        System.out.println("Copying " + installation + " to " + copy + " ...");
        long[] counts = EclipseCopy.copyTree(installation, copy, inner);
        System.out.println("  " + counts[0] + " files linked, " + counts[1] + " copied ("
                + counts[2] / (1024 * 1024) + " MB of new space)");
        if (proxy) {
            Path preferences = copy.resolve(inner).resolve(NET_PREFERENCES);
            // Before anything is made in it: configuration/ itself may be a link the package brought.
            if (!realPath(preferences.getParent()).startsWith(copy.toRealPath())) {
                throw new common.ToolFailure(preferences.getParent() + " leads out of the copy (a link in the package);"
                        + " --proxy writes only into the copy: set Network Connections by hand instead");
            }
            Files.createDirectories(preferences.getParent());
            // Where the folder really ends, not the route to it: a link the package brought along
            // (an absolute one outside it is kept as it is) must not carry the write out of the copy.
            if (!preferences.getParent().toRealPath().startsWith(copy.toRealPath())) {
                throw new common.ToolFailure(preferences.getParent() + " leads out of the copy (a link in the package);"
                        + " --proxy writes only into the copy: set Network Connections by hand instead");
            }
            // A real file of the copy (configuration/ is never linked), so the package keeps its own.
            Files.deleteIfExists(preferences);
            Files.writeString(preferences, proxyPreferences(Proxy.DEFAULT_PORT));
            System.out.println("Network Connections of the copy: Manual, HTTP and HTTPS through 127.0.0.1:"
                    + Proxy.DEFAULT_PORT + " (start java releng/tools/checks/Proxy.java in a window of its own)");
        }
        return copy;
    }
}
