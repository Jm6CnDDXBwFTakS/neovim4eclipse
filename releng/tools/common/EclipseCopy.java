// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package common;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * A throwaway copy of your Eclipse, and p2's director to install into it: what
 * {@code checks/ManualChecksTool} (the checks' Eclipse, with the build under test) and
 * {@code checks/InstallCheckTool} (a release from the update site) both need. Neither ever
 * installs into the Eclipse you work in.
 *
 * <h2>A copy, made cheap with hard links</h2>
 * Installing straight into your Eclipse would change the one you work in. A copy costs little:
 * the files under {@code plugins/} and {@code features/} (nearly all of an Eclipse, about 1 GB)
 * are <i>hard links</i> to yours, a second name for the same bytes, so they take no new space.
 * They are safe to share because p2 never rewrites a bundle in place: it adds new files and
 * deletes old ones, and deleting a link leaves your file alone. Everything p2 and Eclipse do
 * write ({@code configuration/}, {@code p2/}, {@code eclipse.ini}, {@code artifacts.xml}) is a
 * real copy. Where a link cannot be made (the copy on another disk), the file is copied.
 * Two things are not copied as they are: the OSGi framework's cache
 * ({@code configuration/org.eclipse.osgi}, about 30 MB, which a running Eclipse rewrites and the
 * copy rebuilds at its first start), and a symbolic link: one that ends inside your Eclipse
 * points at the same place in the copy, and one that leads out of it (which would let the copy
 * write through it) is copied as what it points to ({@link #keptLink}). No link of a copy ends
 * outside it.
 * Example, on Linux: {@code /opt/eclipse/eclipse-committers-2026-09-R-linux-gtk-aarch64} becomes
 * {@code ~/var/n4e-checks/eclipse/eclipse-committers-2026-09-R-linux-gtk-aarch64}; on macOS
 * {@code /Applications/Eclipse.app} becomes {@code ~/var/n4e-checks/eclipse/Eclipse.app}.
 *
 * <h2>p2's director</h2>
 * The director ({@code -application org.eclipse.equinox.p2.director}) is <i>Install New
 * Software</i> without a window. Run from the copy ({@link #director}), it installs into the copy
 * itself, but only because the copied p2 profile <i>roams</i>: a profile records the absolute
 * folders it installs into ({@code org.eclipse.equinox.p2.installFolder}, {@code ...cache}), and
 * p2 moves them to where it runs only when {@code org.eclipse.equinox.p2.roaming} is
 * {@code true}, as in every package from eclipse.org. A profile that does not roam (an Eclipse
 * made by the director without {@code -roaming}, say) still names your Eclipse in its copy, and
 * the copy's director would install into yours. So a copy is made only of an Eclipse that keeps
 * itself to itself ({@link #notSelfContained}). Each tool gives the director its own repository
 * and trust arguments; {@link #installedVersion} reads what it lists.
 */
public final class EclipseCopy {

    /** The Java options that make an Eclipse run in English ({@link #run}). */
    static final String ENGLISH = "-Duser.language=en -Duser.country=US";

    private EclipseCopy() {
    }

    /** The feature's installable unit, as p2 names a feature: its id plus {@code .feature.group}. */
    public static final String FEATURE = "io.github.jm6cnddxbwftaks.neovim4eclipse.feature.feature.group";

    /**
     * Your Eclipse program as a path: as given if it names a file, else looked up on {@code PATH}
     * (the Linux default is the bare {@code eclipse}).
     */
    public static Path program(String name) {
        Path given = Path.of(name);
        if (given.getNameCount() > 1 || Files.isRegularFile(given)) {
            if (!Files.isRegularFile(given)) {
                throw new ToolFailure("no Eclipse program at " + given + "; name it with --eclipse or the ECLIPSE environment variable");
            }
            return given.toAbsolutePath();
        }
        for (String folder : Shell.env("PATH", "").split(java.io.File.pathSeparator)) {
            if (!folder.isEmpty() && Files.isExecutable(Path.of(folder, name))) {
                return Path.of(folder, name);
            }
        }
        throw new ToolFailure("no Eclipse program " + name + " on PATH; name it with --eclipse or the ECLIPSE environment variable");
    }

    /**
     * The installation a program belongs to, the folder to copy: on macOS the {@code .app} around
     * it ({@code /Applications/Eclipse.app/Contents/MacOS/eclipse} gives {@code /Applications/Eclipse.app}),
     * elsewhere the program's folder ({@code C:\eclipse\eclipse.exe} gives {@code C:\eclipse}).
     */
    public static Path installation(Path program) {
        for (Path folder = program.getParent(); folder != null; folder = folder.getParent()) {
            if (folder.getFileName() != null && folder.getFileName().toString().endsWith(".app")) {
                return folder;
            }
        }
        return program.getParent();
    }

    /**
     * Whether a file of the installation may be a hard link to yours: one under the folder with
     * {@code eclipse.ini} ({@code inner}: empty, or {@code Contents/Eclipse} in a macOS app), in
     * {@code plugins/} or {@code features/}. Example: {@code plugins/org.eclipse.swt_3.130.jar}
     * yes, {@code configuration/config.ini} no.
     */
    public static boolean shared(Path relative, Path inner) {
        return relative.startsWith(inner.resolve("plugins")) || relative.startsWith(inner.resolve("features"));
    }

    /**
     * The folder inside an installation that holds {@code eclipse.ini}, {@code plugins/} and
     * {@code configuration/}: {@code Contents/Eclipse} in a macOS app, else the installation itself.
     */
    public static Path inner(Path installation) {
        Path mac = Path.of("Contents", "Eclipse");
        return Files.isRegularFile(installation.resolve(mac).resolve("eclipse.ini")) ? mac : Path.of("");
    }

    /**
     * Whether {@code installation} is an Eclipse: an {@code eclipse.ini} and a {@code plugins/}
     * folder where {@link #inner} says. Example: {@code /usr/bin}, the folder of a wrapper script
     * named {@code eclipse} on {@code PATH}, is not, and must not be copied.
     */
    public static boolean isEclipse(Path installation) {
        Path inner = installation.resolve(inner(installation));
        return Files.isRegularFile(inner.resolve("eclipse.ini")) && Files.isDirectory(inner.resolve("plugins"));
    }

    /**
     * Whether a file of the installation is left out of the copy: the OSGi framework's cache,
     * {@code configuration/org.eclipse.osgi}, which a running Eclipse rewrites (a copy could catch
     * it half written) and an Eclipse rebuilds when it is missing.
     */
    public static boolean skipped(Path relative, Path inner) {
        return relative.startsWith(inner.resolve("configuration").resolve("org.eclipse.osgi"));
    }

    /**
     * What a symbolic link {@code link} of the source becomes in the copy {@code target}, if it is
     * kept as a link: only one that really ends inside the source ({@code sourceReal}, a real
     * path), so that the copy's link ends inside the copy. An absolute one points at the same
     * place in the copy, read from where it really ends; a relative one stays as it is if it never
     * steps out of the source on its way. Any other (one that leads out, one to nothing) is empty:
     * the copy gets what it points to instead. Example: {@code bin/npm -> ../lib/npm-cli.js} stays;
     * {@code p2 -> /data/p2} is copied as a folder.
     */
    static Optional<Path> keptLink(Path link, Path source, Path sourceReal, Path target) throws IOException {
        if (!Files.exists(link) || !link.toRealPath().startsWith(sourceReal)) {
            return Optional.empty();
        }
        Path to = Files.readSymbolicLink(link);
        if (to.isAbsolute()) {
            return Optional.of(target.resolve(sourceReal.relativize(link.toRealPath()).toString()));
        }
        // Step by step, not by the normalized end: ../eclipse/plugins from the top ends inside on
        // paper, but its first step is outside, where the copy's own parent folder is another.
        int depth = source.relativize(link.getParent()).getNameCount();
        if (link.getParent().equals(source)) {
            depth = 0;
        }
        for (Path step : to) {
            depth += step.toString().equals("..") ? -1 : step.toString().equals(".") ? 0 : 1;
            if (depth < 0) {
                return Optional.empty();
            }
        }
        return Optional.of(to);
    }


    /**
     * Why a copy of {@code installation} would not keep to itself, or empty when it would: p2's
     * director and the Eclipse run from the copy must install into the copy alone, never into
     * {@code installation}. The check is on where the copy's install, configuration and p2 areas
     * end, read from the files that decide them, before anything is copied or deleted:
     * <ul>
     * <li>{@code configuration/config.ini}: {@code eclipse.p2.data.area} absent or under
     * {@code @config.dir/}, ending (by its real path) inside the installation; no other area but
     * the {@link #HARMLESS_AREAS};</li>
     * <li>{@code eclipse.ini}, and on macOS the launcher arguments of the app's
     * {@code Contents/Info.plist} ({@link #plistArguments}): no {@code -install} or
     * {@code -configuration}, no {@code -D} of an area but the {@link #HARMLESS_AREAS}, of p2's
     * area or of its profile, and a {@code -startup} jar that really ends inside the installation;</li>
     * <li>the self profile ({@code eclipse.p2.profile}), its newest file in p2's profile
     * registry: {@code org.eclipse.equinox.p2.roaming=true}, so p2 moves its folders to the copy
     * (see the class comment).</li>
     * </ul>
     * What it cannot read it refuses, so an Eclipse laid out otherwise is refused rather than
     * trusted. Examples: a package from eclipse.org passes; an Eclipse Installer install with its
     * bundle pool ({@code eclipse.p2.data.area=file:/home/you/.p2/}) does not, nor one the director
     * made without {@code -roaming}.
     */
    public static Optional<String> notSelfContained(Path installation) throws IOException {
        Path inner = installation.resolve(inner(installation)).toRealPath();
        String use = ", so a copy of it is not made. Use an Eclipse package from eclipse.org/downloads/packages, unpacked";
        Path configuration = inner.resolve("configuration");
        if (Files.exists(configuration) && !configuration.toRealPath().startsWith(inner)) {
            return Optional.of(installation + "'s configuration/ ends outside it (" + configuration.toRealPath() + ")" + use);
        }
        Path configIni = configuration.resolve("config.ini");
        java.util.Properties config = new java.util.Properties();
        if (Files.isRegularFile(configIni)) {
            try (var in = Files.newInputStream(configIni)) {
                config.load(in);
            }
        }
        for (String key : config.stringPropertyNames()) {
            if (!key.equals(P2_AREA) && movesAnArea(key)) {
                return Optional.of(installation + " names an area of its own (" + key + " in configuration/config.ini)" + use);
            }
        }
        Path ini = inner.resolve("eclipse.ini");
        Path plist = installation.resolve(Path.of("Contents", "Info.plist"));
        for (Path file : List.of(ini, plist)) {
            if (!Files.isRegularFile(file)) {
                continue;
            }
            String where = file.equals(ini) ? "eclipse.ini" : "Contents/Info.plist";
            String text = Files.readString(file, StandardCharsets.ISO_8859_1);
            if (file.equals(plist) && text.startsWith("bplist")) {
                return Optional.of(installation + "'s Contents/Info.plist is a binary property list, whose launcher"
                        + " arguments are not read" + use);
            }
            boolean isIni = file.equals(ini);
            Optional<List<String>> read = isIni ? Optional.of(text.lines().map(String::strip).toList()) : plistArguments(text);
            if (read.isEmpty()) {
                return Optional.of(installation + "'s Contents/Info.plist gives launcher arguments in a form that is not"
                        + " read (CDATA, character references, two Eclipse keys, no array after it, or not UTF-8)" + use);
            }
            List<String> lines = read.get();
            for (int i = 0; i < lines.size(); i++) {
                String option = lines.get(i);
                String property = option.startsWith("-D") ? option.substring(2).split("=", 2)[0] : "";
                // The launcher reads its own options in any case (-Install is -install).
                boolean startupOutside = option.equalsIgnoreCase("-startup") && i + 1 < lines.size()
                        && !startupInside(installation, lines.get(i + 1));
                if (option.equalsIgnoreCase("-install") || option.equalsIgnoreCase("-configuration") || startupOutside
                        || property.equals(P2_AREA) || property.equals(P2_PROFILE) || movesAnArea(property)) {
                    return Optional.of(installation + " sets " + option + " in " + where + use);
                }
            }
        }
        String p2Area = config.getProperty(P2_AREA, "@config.dir/../p2/").strip();
        Optional<Path> p2 = insideFromConfiguration(inner, p2Area);
        if (p2.isEmpty()) {
            return Optional.of(installation + " keeps its p2 data in " + p2Area + " (configuration/config.ini), outside"
                    + " itself" + use);
        }
        String profile = config.getProperty(P2_PROFILE, "").strip();
        if (profile.isEmpty()) {
            return Optional.of(installation + " names no p2 profile (" + P2_PROFILE + " in configuration/config.ini)" + use);
        }
        Path registry = p2.get().resolve(Path.of("org.eclipse.equinox.p2.engine", "profileRegistry", profile + ".profile"));
        Optional<Map<String, String>> properties = profileProperties(registry);
        if (properties.isEmpty()) {
            return Optional.of("the p2 profile " + profile + " of " + installation + " cannot be read in " + registry
                    + ", so whether it roams is not known" + use);
        }
        String roaming = properties.get().getOrDefault(ROAMING, "false");
        if (!roaming.equals("true")) {
            return Optional.of("the p2 profile " + profile + " of " + installation + " does not roam"
                    + " (" + ROAMING + "=" + roaming + ") and names its folders" + use);
        }
        for (String fixed : FIXED_FOLDERS) {
            if (properties.get().containsKey(fixed)) {
                return Optional.of("the p2 profile " + profile + " of " + installation + " names a folder roaming does"
                        + " not move (" + fixed + ")" + use);
            }
        }
        return Optional.empty();
    }

    /**
     * Whether the launcher jar {@code -startup} names really ends inside {@code installation}: the
     * launcher reads it from its own folder ({@code Contents/MacOS} in a macOS app, else the one
     * with {@code eclipse.ini}), and Equinox takes its install area from where that jar lies. One
     * that is absolute, steps out of the installation on its way, is missing, cannot be read as a
     * path, or really ends elsewhere is not. Example:
     * {@code plugins/org.eclipse.equinox.launcher_1.8.0.jar} in a package is inside;
     * {@code ../../other/plugins/launcher.jar} is not.
     */
    private static boolean startupInside(Path installation, String path) throws IOException {
        Path mac = installation.resolve(Path.of("Contents", "MacOS"));
        Path base = Files.isDirectory(mac) ? mac : installation.resolve(inner(installation));
        try {
            Path given = Path.of(path);
            if (given.isAbsolute() || given.getRoot() != null) {
                return false; // the copy would read the same jar, outside it (C:x.jar, \x.jar too)
            }
            // Step by step from the launcher's folder: one that leaves the installation on its way
            // reads, from the copy, a path the copy does not have.
            int depth = base.equals(installation) ? 0 : installation.relativize(base).getNameCount();
            for (Path step : given) {
                depth += step.toString().equals("..") ? -1 : step.toString().equals(".") ? 0 : 1;
                if (depth < 0) {
                    return false;
                }
            }
            Path jar = base.resolve(given);
            return Files.exists(jar) && jar.toRealPath().startsWith(installation.toRealPath());
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    /**
     * The launcher arguments a macOS app's {@code Info.plist} gives under the key {@code Eclipse},
     * each {@code <string>} of its {@code <array>}, as {@code eclipse.ini} gives one per line; an
     * empty list when the key is missing. Read only in the plain form Eclipse ships (comments taken
     * out first), and empty, so refused, when it is in any other: a CDATA section or a character
     * reference anywhere in the file (only the five XML entities), two such keys, no array right
     * after the key, anything in the array but plain strings, or a file that is not ASCII or UTF-8
     * (a NUL byte, as UTF-16 has).
     * A known form allowed, rather than the forms XML allows each guarded. Example:
     * {@code <key>Eclipse</key><array><string>-keyring</string><string>~/.eclipse_keyring</string></array>}
     * gives {@code -keyring}, {@code ~/.eclipse_keyring}.
     */
    static Optional<List<String>> plistArguments(String plist) {
        // Anywhere in the file, not only in the array: a CDATA section or a reference can hide the
        // key itself (Ecl&#105;pse) or fake a comment that would take the real key out.
        if (plist.indexOf('\0') >= 0 || plist.contains("<![CDATA[")
                || java.util.regex.Pattern.compile("&(?!(?:lt|gt|amp|quot|apos);)").matcher(plist).find()) {
            return Optional.empty();
        }
        String text = plist.replaceAll("(?s)<!--.*?-->", "");
        var key = java.util.regex.Pattern.compile("<key>\\s*Eclipse\\s*</key>").matcher(text);
        if (!key.find()) {
            return Optional.of(List.of());
        }
        int after = key.end();
        if (key.find()) {
            return Optional.empty();
        }
        String rest = text.substring(after);
        var empty = java.util.regex.Pattern.compile("^\\s*<array\\s*/>").matcher(rest);
        if (empty.find()) {
            return Optional.of(List.of());
        }
        String string = "<string>[^<&]*(?:&(?:lt|gt|amp|quot|apos);[^<&]*)*</string>";
        var array = java.util.regex.Pattern.compile("^\\s*<array>((?:\\s*" + string + ")*)\\s*</array>").matcher(rest);
        if (!array.find()) {
            return Optional.empty();
        }
        var strings = java.util.regex.Pattern.compile("<string>([^<]*)</string>").matcher(array.group(1));
        List<String> arguments = new java.util.ArrayList<>();
        while (strings.find()) {
            arguments.add(strings.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                    .replace("&apos;", "'").replace("&amp;", "&").strip());
        }
        return Optional.of(arguments);
    }

    private static final String P2_AREA = "eclipse.p2.data.area";
    private static final String ROAMING = "org.eclipse.equinox.p2.roaming";

    /**
     * Profile properties that name a folder p2 writes to and that roaming leaves as it is (p2's
     * roaming update moves only {@code installFolder} and {@code cache}; the Eclipse touchpoint
     * writes {@code config.ini}, {@code bundles.info} and {@code eclipse.ini} where these say). A
     * package's profile has neither.
     */
    static final List<String> FIXED_FOLDERS = List.of("org.eclipse.equinox.p2.configurationFolder",
            "org.eclipse.equinox.p2.launcherConfiguration");
    private static final String P2_PROFILE = "eclipse.p2.profile";

    /**
     * The properties naming an area that a copy may carry as it is: the workspace and the user's
     * folder, which the copy is started with its own of ({@code -data}), and the switch that
     * makes the workspace wait for that choice. Every other property with {@code area} in its
     * name moves an area the launcher or p2 reads (install, configuration, its default, its
     * shared and base forms, p2's data), so it is refused: a known set allowed, not a list of the
     * bad ones. A package from eclipse.org sets only {@code osgi.instance.area.default} and
     * {@code osgi.dataAreaRequiresExplicitInit}.
     */
    static final List<String> HARMLESS_AREAS = List.of("osgi.instance.area", "osgi.instance.area.default",
            "osgi.user.area", "osgi.user.area.default", "osgi.dataAreaRequiresExplicitInit");

    /** Whether {@code property} may move an area a copy would then share (see {@link #HARMLESS_AREAS}). */
    static boolean movesAnArea(String property) {
        return property.toLowerCase(Locale.ROOT).contains("area") && !HARMLESS_AREAS.contains(property);
    }

    /**
     * Where {@code area}, a value of {@code eclipse.p2.data.area}, really ends, if inside the folder
     * {@code inner} (a real path): only {@code @config.dir/...}, resolved against
     * {@code configuration/}, and only a folder that exists, compared by its real path, so a link
     * cannot lead it out. Example: {@code @config.dir/../p2/} is {@code <inner>/p2};
     * {@code @config.dir/../../.p2}, {@code file:/home/you/.p2/} and a {@code p2} linked to
     * {@code /shared/p2} are empty.
     */
    static Optional<Path> insideFromConfiguration(Path inner, String area) throws IOException {
        String prefix = "@config.dir/";
        if (!area.startsWith(prefix)) {
            return Optional.empty();
        }
        Path end = inner.resolve("configuration").resolve(area.substring(prefix.length()));
        if (!Files.isDirectory(end)) {
            return Optional.empty();
        }
        Path real = end.toRealPath();
        return real.startsWith(inner) ? Optional.of(real) : Optional.empty();
    }

    /**
     * The profile's own properties in the newest profile file of a profile's folder in p2's
     * registry ({@code <timestamp>.profile.gz} or {@code .profile}; the largest timestamp is the
     * one p2 reads), or empty if there is none to read. They are the first {@code <properties>}
     * block, before the units' own. Example: a package's {@code 1795771435539.profile.gz} has
     * {@code <property name='org.eclipse.equinox.p2.roaming' value='true'/>} there.
     */
    static Optional<Map<String, String>> profileProperties(Path profileFolder) throws IOException {
        if (!Files.isDirectory(profileFolder)) {
            return Optional.empty();
        }
        Optional<Path> newest;
        try (Stream<Path> files = Files.list(profileFolder)) {
            newest = files.filter(f -> f.getFileName().toString().matches("\\d{1,18}\\.profile(\\.gz)?"))
                    .max(java.util.Comparator.comparingLong(f -> Long.parseLong(f.getFileName().toString().split("\\.")[0])));
        }
        if (newest.isEmpty()) {
            return Optional.empty();
        }
        String xml;
        try (var in = Files.newInputStream(newest.get());
                var plain = newest.get().toString().endsWith(".gz") ? new java.util.zip.GZIPInputStream(in) : in) {
            xml = new String(plain.readAllBytes(), StandardCharsets.UTF_8);
        }
        int end = xml.indexOf("</properties>");
        if (end < 0) {
            return Optional.of(Map.of());
        }
        Map<String, String> properties = new java.util.HashMap<>();
        var m = java.util.regex.Pattern.compile("name=['\"]([^'\"]*)['\"]\\s+value=['\"]([^'\"]*)['\"]")
                .matcher(xml.substring(0, end));
        while (m.find()) {
            properties.putIfAbsent(m.group(1), m.group(2));
        }
        return Optional.of(properties);
    }

    /** The feature's version in the director's {@code -listInstalledRoots} output, if installed. */
    public static Optional<String> installedVersion(String listing) {
        return listing.lines().map(String::strip).filter(l -> l.startsWith(FEATURE + "/"))
                .map(l -> l.substring(FEATURE.length() + 1)).findFirst();
    }

    /**
     * The program to run the director with: on Windows {@code eclipsec.exe} beside
     * {@code eclipse.exe}, the console launcher, since {@code eclipse.exe} detaches from the
     * terminal and its output is lost.
     */
    public static Path director(Path program) {
        Path console = program.resolveSibling("eclipsec.exe");
        return Files.isRegularFile(console) ? console : program;
    }

    /** Copies the tree, hard-linking the {@link #shared} files; returns {linked, copied, bytes copied}. */
    public static long[] copyTree(Path source, Path target, Path inner) throws IOException {
        return copyTree(source, target, inner, true);
    }

    /**
     * {@link #copyTree}, with {@code symlinks} false acting as a Windows account that may not make
     * symbolic links: each link of the source is then copied as what it points to, a file or a
     * whole folder (tested on every platform this way).
     */
    public static long[] copyTree(Path source, Path target, Path inner, boolean symlinks) throws IOException {
        long[] counts = new long[3];
        Path sourceReal = source.toRealPath();
        Path sourceSpelled = source.toAbsolutePath().normalize();
        Files.walkFileTree(source, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path dir,
                    java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                Path relative = source.relativize(dir);
                if (skipped(relative, inner)) {
                    return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                }
                Files.createDirectories(target.resolve(relative.toString()));
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path file,
                    java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                Path relative = source.relativize(file);
                Path to = target.resolve(relative.toString());
                if (skipped(relative, inner)) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
                if (attrs.isSymbolicLink()) {
                    // A link is kept as a link only where it really ends inside the source (Node.js's
                    // bin/npm -> ../lib/...), so that the copy's link ends inside the copy. One that
                    // leads out (an absolute one elsewhere, a relative ../.., one to nothing) would let
                    // a write in the copy land outside it: it is copied as what it points to.
                    Optional<Path> kept = symlinks ? keptLink(file.toAbsolutePath().normalize(), sourceSpelled, sourceReal, target) : Optional.empty();
                    if (kept.isPresent()) {
                        try {
                            Files.createSymbolicLink(to, kept.get());
                            counts[1]++;
                            return java.nio.file.FileVisitResult.CONTINUE;
                        } catch (IOException | UnsupportedOperationException e) {
                            // Windows without the right to make links: copy what it points to instead.
                        }
                    }
                    // Never a hard link here, even under plugins/: a hard link to a symbolic link is
                    // that same link, still pointing into your Eclipse.
                    copyResolved(file, to, counts);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
                if (shared(relative, inner)) {
                    try {
                        Files.createLink(to, file);
                        counts[0]++;
                        return java.nio.file.FileVisitResult.CONTINUE;
                    } catch (IOException | UnsupportedOperationException e) {
                        // Another disk, or a file system without hard links: copy instead.
                    }
                }
                Files.copy(file, to, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
                counts[1]++;
                counts[2] += attrs.size();
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        return counts;
    }

    /**
     * Copies what the symbolic link {@code link} points to into {@code to}: a file as a file, a
     * folder with all it holds (a plain {@code Files.copy} would make an empty folder). A link to
     * nothing is left out: there is nothing to copy, and Eclipse cannot have used it.
     */
    private static void copyResolved(Path link, Path to, long[] counts) throws IOException {
        if (!Files.exists(link)) {
            return;
        }
        Path resolved = link.toRealPath();
        try (Stream<Path> paths = Files.walk(resolved)) { // a file walks as itself alone
            for (Path from : paths.toList()) {
                Path into = to.resolve(resolved.relativize(from).toString());
                if (Files.isDirectory(from)) {
                    Files.createDirectories(into);
                } else {
                    Files.copy(from, into, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
                    counts[1]++;
                    counts[2] += Files.size(from);
                }
            }
        }
    }

    /**
     * Whether an Eclipse runs in {@code workspace}: Eclipse holds an operating-system lock on
     * {@code <workspace>/.metadata/.lock} while it runs, so a lock this program cannot take means
     * one does. No lock file, no Eclipse.
     */
    public static boolean inUse(Path workspace) {
        Path lock = workspace.resolve(".metadata/.lock");
        if (!Files.isRegularFile(lock)) {
            return false;
        }
        try (var channel = java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.WRITE);
                var held = channel.tryLock()) {
            return held == null;
        } catch (java.nio.channels.OverlappingFileLockException e) {
            return true; // held by this very program (a test)
        } catch (IOException e) {
            // Not an Eclipse at work but a lock file this program may not open: say so, not "close it".
            throw new ToolFailure("cannot check whether an Eclipse runs in " + workspace + ": " + lock + " cannot be opened ("
                    + e.getMessage() + "). Fix its permissions, or delete it if no Eclipse uses the workspace");
        }
    }

    /**
     * Runs a command (an Eclipse, as the director) to its end; returns its output, also appended to
     * {@code log}. The Eclipse runs in English whatever this machine's language, so that its output
     * reads the same everywhere: the tools look for {@code Operation completed} and the director's
     * trust headings in it. {@code JAVA_TOOL_OPTIONS} sets the language (Eclipse takes its own
     * from Java's) and is added to any the environment has, not put in place of the
     * {@code eclipse.ini} options as a {@code -vmargs} on the command line would be; Java then
     * prints a "Picked up JAVA_TOOL_OPTIONS" line first.
     */
    public static String run(List<String> command, Path log) throws IOException, InterruptedException {
        return run(command, log, Map.of());
    }

    /**
     * {@link #run}, with {@code env} added to the environment. Example: the Eclipse tool sets
     * {@code JAVA_HOME} for a Platform download, which brings no Java of its own.
     */
    public static String run(List<String> command, Path log, Map<String, String> env) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(log.getParent().toFile()); // the log's folder: stray files land there
        Shell.putEnv(builder.environment(), env);
        english(builder.environment(), Shell.WINDOWS);
        Process process = builder.redirectErrorStream(true).start();
        String output;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            output = String.join("\n", reader.lines().toList());
        }
        process.waitFor();
        Files.writeString(log, String.join(" ", command) + "\n" + output + "\n\n",
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        return output;
    }

    /**
     * Adds {@link #ENGLISH} to the {@code JAVA_TOOL_OPTIONS} of a child's {@code environment}, after
     * any options it has. On Windows it goes under the name the variable already has there
     * ({@code Java_Tool_Options}, see {@link Shell#nameIn}): a second variable beside it would
     * leave it to chance which one Java picks up.
     *
     * @param windows whether Windows' rule for names applies
     */
    public static void english(Map<String, String> environment, boolean windows) {
        String name = Shell.nameIn(environment, "JAVA_TOOL_OPTIONS", windows);
        environment.put(name, (environment.getOrDefault(name, "") + " " + ENGLISH).strip());
    }

    /**
     * The Eclipse program used when none is named (with {@code --eclipse} or {@code ECLIPSE}): the
     * first of the places an Eclipse is usually installed that holds one, so that the tools (and the
     * Neovim for Eclipse Prompt, {@code shell/n4e-shell}) need no setting on most machines.
     * {@link #defaultEclipse(String, Path, Path, String)} lists the places.
     */
    public static String defaultEclipse() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        Path root = os.startsWith("windows") ? Path.of(Shell.env("SystemDrive", "C:") + "\\") : Path.of("/");
        return defaultEclipse(os, Path.of(System.getProperty("user.home")), root, Shell.env("PATH", ""));
    }

    /**
     * {@link #defaultEclipse()} on any system, for tests: the first of these that is a program,
     * names in reverse order where there are several (so the newer of one package first,
     * {@code java-2026-09} before {@code java-2025-06});
     * else the installer's place, for {@link #program} to say that nothing is there.
     * <ul>
     *   <li>macOS: {@code /Applications/Eclipse.app}, then any {@code Eclipse*.app} in
     *       {@code /Applications} and {@code ~/Applications} (the Eclipse Installer names one after
     *       its package, {@code Eclipse Java.app}); the program is {@code Contents/MacOS/eclipse}.</li>
     *   <li>Windows: {@code C:\eclipse\eclipse.exe}, then {@code ~\bin\eclipse\current\eclipse.exe}
     *       (a link you keep pointing at the one you use, in your own folder), then the Eclipse
     *       Installer's {@code ~\eclipse\<package>\eclipse\eclipse.exe}.</li>
     *   <li>Linux: {@code eclipse} on {@code PATH} (returned as the bare name, as before), then
     *       {@code /opt/eclipse/eclipse}, {@code /opt/eclipse/current/eclipse} (a link you keep
     *       pointing at the one you use), any {@code /opt/eclipse/<folder>/eclipse}, the Eclipse
     *       Installer's {@code ~/eclipse/<package>/eclipse/eclipse}, and {@code ~/eclipse/eclipse}.</li>
     * </ul>
     * Example: on Linux with no {@code eclipse} on {@code PATH} and
     * {@code /opt/eclipse/current -> eclipse-committers-2026-09-R-linux-gtk-aarch64}, it gives
     * {@code /opt/eclipse/current/eclipse}.
     *
     * @param os      {@code os.name} in lower case
     * @param home    your home folder
     * @param root    the file system's root ({@code /}, {@code C:\}), a test's folder in a test
     * @param pathEnv {@code PATH}
     */
    public static String defaultEclipse(String os, Path home, Path root, String pathEnv) {
        if (os.startsWith("mac")) {
            Path installer = root.resolve("Applications/Eclipse.app/Contents/MacOS/eclipse");
            List<Path> places = new java.util.ArrayList<>(List.of(installer));
            places.addAll(newestFirst(root.resolve("Applications"), "Eclipse", ".app", "Contents/MacOS/eclipse"));
            places.addAll(newestFirst(home.resolve("Applications"), "Eclipse", ".app", "Contents/MacOS/eclipse"));
            return firstProgram(places, false).orElse(installer).toString();
        }
        if (os.startsWith("windows")) {
            Path installer = root.resolve("eclipse").resolve("eclipse.exe");
            List<Path> places = new java.util.ArrayList<>(List.of(installer, home.resolve("bin/eclipse/current/eclipse.exe")));
            places.addAll(newestFirst(home.resolve("eclipse"), "", "", "eclipse/eclipse.exe"));
            return firstProgram(places, true).orElse(installer).toString();
        }
        for (String folder : pathEnv.split(java.io.File.pathSeparator)) {
            if (!folder.isEmpty() && isProgram(Path.of(folder, "eclipse"), false)) {
                return "eclipse";
            }
        }
        Path opt = root.resolve("opt/eclipse");
        List<Path> places = new java.util.ArrayList<>(List.of(opt.resolve("eclipse"), opt.resolve("current/eclipse")));
        places.addAll(newestFirst(opt, "", "", "eclipse"));
        places.addAll(newestFirst(home.resolve("eclipse"), "", "", "eclipse/eclipse"));
        places.add(home.resolve("eclipse/eclipse"));
        return firstProgram(places, false).map(Path::toString).orElse("eclipse");
    }

    /**
     * The entries of {@code folder} whose names start with {@code prefix} and end with
     * {@code suffix}, newest name first, each with {@code below} added. Nothing when the folder
     * cannot be read.
     */
    private static List<Path> newestFirst(Path folder, String prefix, String suffix, String below) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> list = Files.list(folder)) {
            return list.filter(p -> {
                String name = p.getFileName().toString();
                return name.startsWith(prefix) && name.endsWith(suffix) && !name.startsWith(".");
            }).sorted(java.util.Comparator.reverseOrder()).map(p -> p.resolve(below)).toList();
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private static Optional<Path> firstProgram(List<Path> places, boolean windows) {
        return places.stream().filter(p -> isProgram(p, windows)).findFirst();
    }

    /** A file that runs: on Windows any file (it has no executable bit), elsewhere one with that bit set. */
    private static boolean isProgram(Path file, boolean windows) {
        return Files.isRegularFile(file) && (windows || Files.isExecutable(file));
    }
}
