// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import common.EclipseCopy;
import common.Folders;

/**
 * The {@code new} launch of {@code ManualChecks.java} (card {@code mp-setup}): your Eclipse, copied
 * and made a new user's Eclipse, without the plug-in, with a plug-in folder and a workspace of its
 * own, both empty. Example:
 * <pre>
 *   java releng/tools/checks/ManualChecks.java launch mp-setup
 *   java releng/tools/checks/ManualChecks.java launch mp-setup --proxy
 * </pre>
 * The Eclipse is the one every tool copies: {@code --eclipse <program>}, else the {@code ECLIPSE}
 * environment variable, else the one {@link EclipseCopy#defaultEclipse} finds, of any version the
 * plug-in supports.
 *
 * <h2>A copy made new, as InstallCheck makes its copy</h2>
 * Each launch starts a fresh copy, never your Eclipse: the Marketplace install puts the plug-in
 * into the Eclipse it runs in, and the card runs twice (direct, then through a proxy), each time on
 * an Eclipse that has never seen it. The copy is {@link EclipseCopy#copyTree}'s (bundles hard
 * linked, the rest real copies), and is then made what a new user has, the way {@code InstallCheck}
 * makes its copy ({@link InstallCheckTool#forgetTrust}, the same code):
 * <ul>
 * <li>the plug-in is uninstalled with p2's director, if your Eclipse has it;</li>
 * <li>the keys, certificates and hosts you told p2 to trust, and the licenses you accepted, are
 * dropped from the copy's p2 profile, so the Marketplace install shows the license page and the
 * Trust dialogs (the update site's host, then the release key) a new user sees;</li>
 * <li>the copy's configuration-scope preferences are emptied ({@link #newUserState}): your
 * Network Connections ({@link #NET_PREFERENCES}) go, so it starts with Eclipse's defaults, or, with
 * {@code --proxy}, set to the loopback proxy; so does the plug-in's record that its welcome note was
 * shown;</li>
 * <li>{@code dropins/} is emptied and {@code links/} removed, and the plug-in's own {@code -Dneovim4eclipse.*} settings are
 * left out of the copy's {@code eclipse.ini}.</li>
 * </ul>
 * What else your Eclipse has (its other installed plug-ins, its p2 repositories, its
 * {@code -D} options) stays: the card is about the plug-in's install, which none of them touches.
 *
 * <h2>The rules, each checked in one place</h2>
 * <ul>
 * <li>What a launch deletes is only the contents of three folders under the root,
 * {@link #FOLDERS} ({@code mp-eclipse}, {@code xdg-mp}, {@code ws-mp}), after a question, and only
 * while no Eclipse runs in {@code ws-mp} (and its two logs, which each run writes anew). Your
 * Eclipse is never under the root, nor the root under it ({@link #refusal}), so it is never among
 * what is deleted or written.</li>
 * <li>The copy starts only as a new user's Eclipse: {@link #readiness} reads, after the uninstall,
 * what the copy would start with. p2's installed roots have no plug-in feature; the bundles the
 * copy starts ({@code bundles.info}, the list the simple configurator loads) have no bundle of
 * the plug-in, and do have the Marketplace client ({@link #MARKETPLACE}).</li>
 * <li>Every write goes into the copy: the copy holds no symbolic links ({@link #copy}), and your
 * Eclipse is refused unless a copy of it keeps to itself ({@link EclipseCopy#notSelfContained}: its
 * p2 data and configuration inside it, its p2 profile roaming), so the director, run in the copy,
 * works on the copy's.</li>
 * </ul>
 *
 * <p>The order of a launch is {@link #STEPS}: everything refused is refused before anything is
 * emptied, the workspace is checked again after the question (which may wait a while), and the
 * copy is made new before {@link #readiness} reads it.
 *
 * <h2>{@code --proxy}: the copy's Network Connections set before it starts</h2>
 * Eclipse keeps the proxy settings of <i>Window → Preferences → General → Network Connections</i>
 * in its configuration area, {@code configuration/.settings/org.eclipse.core.net.prefs}. Written
 * there before the first start ({@link #proxyPreferences}), they are what the dialog shows and
 * what p2, the Marketplace client and the plug-in's download use: Active Provider <i>Manual</i>,
 * HTTP and HTTPS through {@code checks/Proxy.java} on {@code 127.0.0.1:3128} (or the port
 * {@code --proxy-port} gives, for {@code Proxy.java --port}). The proxy prints
 * each host it reaches, which is the check that the setting was used: without the file nothing
 * goes through it.
 */
final class NewEclipse {

    /** The copy of your Eclipse, under the root: the folder the copy goes in. */
    static final String COPY = "mp-eclipse";

    /** The plug-in folder ({@code XDG_DATA_HOME}) of the new Eclipse, under the root. */
    static final String XDG = "xdg-mp";

    /** The workspace of the new Eclipse, under the root. */
    static final String WORKSPACE = "ws-mp";

    /**
     * The folders a launch empties, under the root; besides them it replaces only its two logs
     * there, {@code director-mp.log} and {@code eclipse-mp-setup.log}.
     */
    static final List<String> FOLDERS = List.of(COPY, XDG, WORKSPACE);

    /** The start of every name of the plug-in's bundle and feature ({@code ..._0.3.7.jar}). */
    static final String PLUGIN = "io.github.jm6cnddxbwftaks.neovim4eclipse";

    /** The Marketplace client's bundle that draws <i>Help → Eclipse Marketplace</i>. */
    static final String MARKETPLACE = "org.eclipse.epp.mpc.ui";

    /** Where an Eclipse keeps its preferences of Network Connections, below the folder with {@code eclipse.ini}. */
    static final Path NET_PREFERENCES = Path.of("configuration", ".settings", "org.eclipse.core.net.prefs");

    /** The bundles an Eclipse starts, below the folder with {@code eclipse.ini}. */
    static final Path BUNDLES = Path.of("configuration", "org.eclipse.equinox.simpleconfigurator", "bundles.info");

    private NewEclipse() {
    }

    /** The steps of a launch ({@code ManualChecksTool.launchNew}), in order. */
    enum Step { REFUSE, WORKSPACE_FREE, ASK_TO_EMPTY, WORKSPACE_STILL_FREE, EMPTY, COPY, MAKE_NEW, READY, START }

    /** {@link Step} in the order a launch takes them. */
    static final List<Step> STEPS = List.of(Step.REFUSE, Step.WORKSPACE_FREE, Step.ASK_TO_EMPTY, Step.WORKSPACE_STILL_FREE,
            Step.EMPTY, Step.COPY, Step.MAKE_NEW, Step.READY, Step.START);

    /**
     * Why {@code installation} may not be copied for the launch, or empty when it may: it must be
     * an Eclipse ({@link EclipseCopy#isEclipse}), lie outside {@code root} (the folders a launch
     * empties are there, and an Eclipse inside would be copied into itself), and hold the root
     * neither (the copy would copy itself). Both paths are real paths ({@link #realPath}), so a
     * link cannot hide where the Eclipse is. Example: {@code --eclipse
     * ~/var/n4e-checks/mp-eclipse/eclipse/eclipse}, the last run's copy, is refused.
     */
    static Optional<String> refusal(Path installation, Path root) {
        if (!EclipseCopy.isEclipse(installation)) {
            return Optional.of(installation + " is not an Eclipse installation (no eclipse.ini and plugins/ there):"
                    + " name the eclipse program itself with --eclipse or the ECLIPSE environment variable");
        }
        if (installation.startsWith(root)) {
            return Optional.of(installation + " is inside " + root + ", whose " + String.join(", ", FOLDERS)
                    + " a launch empties: name your own Eclipse, outside it");
        }
        if (root.startsWith(installation)) {
            return Optional.of(root + " is inside " + installation + ", which a launch never changes: use another --root");
        }
        return Optional.empty();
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
     * Why {@code folder}, one of {@link #FOLDERS} under the real {@code root}, may not be emptied
     * and filled, or empty when it may: where it really ends must be where it stands, or emptying
     * it would delete what a link points to. Checked on the real path, not on the kind of link, so
     * a symbolic link and a Windows junction (which {@code Files.isSymbolicLink} does not see) are
     * both refused. Example: {@code mp-eclipse} linked to {@code ~/Downloads}.
     */
    static Optional<String> folderRefusal(Path folder) throws IOException {
        if (Files.isSymbolicLink(folder) || Files.exists(folder) && !folder.toRealPath().equals(folder)) {
            return Optional.of(folder + " is a link (or a junction); a launch empties and fills it, so make it a plain"
                    + " folder (or delete it)");
        }
        return Files.exists(folder) && !Files.isDirectory(folder)
                ? Optional.of(folder + " is a file; a launch needs a folder there (delete the file)")
                : Optional.empty();
    }

    /**
     * The program in the copy that stands where {@code program} stands in your Eclipse. Examples:
     * {@code /opt/eclipse/eclipse} copied to {@code <root>/mp-eclipse/eclipse} gives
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
     * Copies {@code installation} into {@code copies}, which the caller emptied; returns the copy.
     * The copy holds no symbolic links: {@code plugins/} and {@code features/} are hard links, as
     * in every copy, the rest real files.
     */
    static Path copy(Path installation, Path copies) throws IOException {
        Path copy = copies.resolve(installation.getFileName().toString());
        System.out.println("Copying " + installation + " to " + copy + " ...");
        // No links in the copy (each copied as what it points to): a link your Eclipse has to a folder
        // outside it (its p2/ or configuration/) would carry the director's and forgetTrust's writes
        // there. Costs the space of what such a link holds, a linked JRE say.
        long[] counts = EclipseCopy.copyTree(installation, copy, EclipseCopy.inner(installation), false);
        System.out.println("  " + counts[0] + " files linked, " + counts[1] + " copied ("
                + counts[2] / (1024 * 1024) + " MB of new space)");
        return copy;
    }

    /**
     * Makes the copy's own state a new user's, before it first starts:
     * <ul>
     * <li>{@code configuration/.settings} emptied: an Eclipse unpacked anew has no preferences in
     * its configuration area. That takes your Network Connections ({@link #NET_PREFERENCES}) and
     * the plug-in's record that its welcome note was shown ({@code editor/WelcomeNotice}) out of
     * the copy, with the rest (recent workspaces, the update schedule), which the card does not
     * use. With {@code proxy}, {@link #proxyPreferences} for {@code port} is then written there.</li>
     * <li>{@code dropins/} emptied and {@code links/} removed: a new user has dropped nothing in,
     * and p2 does not uninstall what was.</li>
     * <li>the plug-in's own settings ({@code -Dneovim4eclipse.*}, such as
     * {@code -Dneovim4eclipse.nvim}, which would skip Get Neovim) left out of {@code eclipse.ini}.</li>
     * </ul>
     * Every path is the copy's, which holds no links ({@link #copy}); each changed file is deleted
     * before it is written, so even a hard link would only lose the copy's name.
     */
    static void newUserState(Path copy, boolean proxy, int port) throws IOException {
        Path inner = copy.resolve(EclipseCopy.inner(copy));
        Path settings = inner.resolve(NET_PREFERENCES).getParent();
        Folders.deleteTree(settings);
        Folders.deleteTree(inner.resolve("links"));
        Path dropins = inner.resolve("dropins");
        Folders.deleteTree(dropins);
        Files.createDirectories(dropins);
        Path ini = inner.resolve("eclipse.ini");
        if (Files.isRegularFile(ini)) {
            String text = Files.readString(ini, StandardCharsets.ISO_8859_1);
            String without = withoutPlugInSettings(text);
            if (!without.equals(text)) {
                Files.delete(ini);
                Files.writeString(ini, without, StandardCharsets.ISO_8859_1);
                System.out.println("  the plug-in's own settings (-D" + SETTINGS + "...) left out of the copy's eclipse.ini");
            }
        }
        if (proxy) {
            Files.createDirectories(settings);
            Files.writeString(inner.resolve(NET_PREFERENCES), proxyPreferences(port));
            System.out.println("Network Connections of the copy: Manual, HTTP and HTTPS through 127.0.0.1:" + port
                    + " (start java releng/tools/checks/Proxy.java" + (port == Proxy.DEFAULT_PORT ? "" : " --port " + port)
                    + " in a window of its own)");
        }
    }

    /** The prefix of the plug-in's system properties in {@code eclipse.ini} (README, Settings). */
    static final String SETTINGS = "neovim4eclipse.";

    /**
     * {@code eclipseIni} without its lines that set one of the plug-in's system properties.
     * Example: {@code -Dneovim4eclipse.nvim=/usr/bin/nvim} goes, {@code -Xmx2g} stays.
     */
    static String withoutPlugInSettings(String eclipseIni) {
        StringBuilder kept = new StringBuilder();
        for (String line : eclipseIni.split("(?<=\n)")) {
            if (!line.strip().startsWith("-D" + SETTINGS)) {
                kept.append(line);
            }
        }
        return kept.toString();
    }

    /**
     * Why the copy is not yet a new user's Eclipse, or empty when it is (see the class comment):
     * {@code roots} is the director's {@code -listInstalledRoots} output for the copy, after the
     * uninstall; {@code inner} the copy's folder with {@code eclipse.ini}. Example: a copy of an
     * Eclipse made from the Platform SDK, which has no Marketplace client, is refused.
     * ({@code dropins/} is emptied before, by {@link #newUserState}.)
     */
    static Optional<String> readiness(String roots, Path inner) throws IOException {
        if (!roots.contains("Operation completed")) {
            return Optional.of("p2's director could not list what the copy has installed");
        }
        Optional<String> feature = EclipseCopy.installedVersion(roots);
        if (feature.isPresent()) {
            return Optional.of("the copy still has the plug-in's feature " + feature.get() + " after the uninstall");
        }
        Path bundles = inner.resolve(BUNDLES);
        if (!Files.isRegularFile(bundles)) {
            return Optional.of("the copy has no " + BUNDLES + ", the list of the bundles it starts");
        }
        List<String> names = Files.readAllLines(bundles, StandardCharsets.UTF_8).stream()
                .filter(l -> !l.startsWith("#")).map(l -> l.split(",", 2)[0].strip()).toList();
        Optional<String> plugIn = names.stream().filter(n -> n.toLowerCase(Locale.ROOT).startsWith(PLUGIN)).findFirst();
        if (plugIn.isPresent()) {
            return Optional.of("the copy still starts the plug-in's bundle " + plugIn.get() + " (" + BUNDLES + ")");
        }
        if (!names.contains(MARKETPLACE)) {
            return Optional.of("the copy has no Marketplace client (" + MARKETPLACE + "): use an Eclipse package from"
                    + " eclipse.org/downloads/packages, such as Eclipse IDE for Java Developers, or install it from"
                    + " Help > Install New Software");
        }
        return Optional.empty();
    }
}
