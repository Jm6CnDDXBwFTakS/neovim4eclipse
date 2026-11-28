// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package shell;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The Neovim for Eclipse Prompt's finder: the JDK the developer tools run on. The launchers beside
 * this file ({@code n4e-shell} for zsh, {@code n4e-shell.bash} for bash) run it first, and export
 * what it prints. Example: on a Linux machine whose {@code java} is 17, with a JDK 25 in
 * {@code /usr/lib/jvm}, it prints {@code JAVA_HOME=/usr/lib/jvm/java-25-openjdk-arm64}.
 *
 * <h2>Why a finder, and why only the JDK</h2>
 * The tools under {@code releng/tools} are programs of several source files, which {@code java}
 * runs without a build only from Java 22 ({@link #NEEDS_JAVA}); a machine's {@code java} is often
 * older. Everything else the tools need they already find themselves, in one place each, so the
 * prompt sets nothing for them: the Eclipse program ({@code common/EclipseCopy.defaultEclipse}, when
 * {@code ECLIPSE} is not set) and the pinned Neovim (the same install LikeCi runs, in the prompt's
 * {@code n4e-mvn}). The search is in Java, not in the launchers, so that it is tested
 * ({@code ToolShellTest}) and does not depend on a shell's version (macOS ships bash 3.2).
 *
 * <h2>The rule</h2>
 * <ol>
 *   <li>{@code JAVA_HOME} set by you is kept, whatever it is: nothing is printed for it. One that is
 *       older than {@link #NEEDS_JAVA}, or no JDK at all, gets a warning, since the tools will
 *       refuse to run.</li>
 *   <li>Else the Java running this finder ({@code java} on {@code PATH}), when it is a JDK of
 *       release 22 or newer: your choice already.</li>
 *   <li>Else the newest JDK of release 22 or newer in the folders installers use
 *       ({@link #candidates}); of two with the same release, the one listed first.</li>
 *   <li>Else nothing, and an error: the prompt does not start.</li>
 * </ol>
 * A folder is a JDK when it has a {@code release} file and {@code bin/javac}; its release is that
 * file's {@code JAVA_VERSION} ({@code "25.0.5"} is 25, {@code "1.8.0_402"} 8). Reading the file is
 * enough: no Java is started for each folder, so the search stays fast.
 *
 * <h2>Running it</h2>
 * {@code java releng/tools/shell/ToolShell.java}, on any Java of release 11 or newer: a single
 * source file, which is why it imports nothing of {@code releng/tools/common} and holds its own
 * copy of the shell check ({@code ShellDisplayTest} keeps the copies equal). It prints one line
 * {@code JAVA_HOME=<folder>} when it chose a JDK, warnings on standard error, and exits 1 when it
 * found none. The launchers read only that one name from its output, as a value, never as a
 * command.
 */
public final class ToolShell {

    /** The first Java whose {@code java} launcher runs a program of several source files, as the tools' launchers say. */
    static final int NEEDS_JAVA = 22;

    /**
     * The oldest Java this file runs on (its own source launch, {@code java ToolShell.java}): any
     * {@code java} a machine has will do to find the JDK the tools need. {@code ToolShellTest}
     * compiles it for this release, and the launchers' messages name it.
     */
    static final int RUNS_ON = 11;

    /** {@code JAVA_VERSION="25.0.5"} in a JDK's {@code release} file. */
    private static final Pattern JAVA_VERSION = Pattern.compile("(?m)^JAVA_VERSION=\"([0-9]+)(?:\\.([0-9]+))?[^\"]*\"");

    private ToolShell() {
    }

    /**
     * What the finder decided.
     *
     * @param javaHome the JDK to export as {@code JAVA_HOME}, or {@code null} for none to export
     *                 (yours is kept, or none was found)
     * @param warning  a line for standard error, or {@code null}
     * @param found    whether the tools have a JDK to run on (yours counts, whatever its release)
     */
    static final class Choice {
        final Path javaHome;
        final String warning;
        final boolean found;

        Choice(Path javaHome, String warning, boolean found) {
            this.javaHome = javaHome;
            this.warning = warning;
            this.found = found;
        }
    }

    private static void requireSupportedShell(String tool) {
        if (!System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).startsWith("windows")) {
            return;
        }
        String msystem = System.getenv("MSYSTEM");
        String parent = ProcessHandle.current().parent().flatMap(p -> p.info().command())
                .map(c -> java.nio.file.Path.of(c).getFileName().toString().toLowerCase(java.util.Locale.ROOT)).orElse("");
        if (msystem == null || msystem.isBlank() || !java.util.List.of("bash.exe", "sh.exe", "java.exe").contains(parent)) {
            System.err.println(tool + ": runs on Linux, macOS and in Git Bash on Windows, not from cmd or PowerShell."
                    + " Run it from Git Bash.");
            System.exit(2);
        }
    }

    public static void main(String[] args) {
        requireSupportedShell("ToolShell");
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        Path home = Path.of(System.getProperty("user.home"));
        // On Windows the folder that holds Program Files (ProgramFiles, else the system drive's).
        String programFiles = System.getenv("ProgramFiles");
        String drive = System.getenv("SystemDrive");
        Path root = !os.startsWith("windows") ? Path.of("/")
                : programFiles != null && Path.of(programFiles).getParent() != null ? Path.of(programFiles).getParent()
                : Path.of((drive != null ? drive : "C:") + "\\");
        Choice choice = choose(System.getenv("JAVA_HOME"), Path.of(System.getProperty("java.home")),
                candidates(os, home, root), ToolShell::feature);
        if (choice.warning != null) {
            System.err.println("n4e-shell: " + choice.warning);
        }
        if (choice.javaHome != null) {
            System.out.println("JAVA_HOME=" + choice.javaHome);
        }
        System.exit(choice.found ? 0 : 1);
    }

    /**
     * The rule of the class comment. {@code feature} gives a folder's JDK release, or -1 when it is
     * no JDK. Example: {@code choose(null, /usr/lib/jvm/java-17, [/usr/lib/jvm/java-21,
     * /usr/lib/jvm/java-25], ...)} chooses {@code /usr/lib/jvm/java-25}.
     *
     * @param yours      {@code JAVA_HOME} as set, or {@code null} (an empty value counts as unset)
     * @param running    the home of the Java running the finder
     * @param candidates the JDKs installers put in known folders ({@link #candidates})
     */
    static Choice choose(String yours, Path running, List<Path> candidates, ToIntFunction<Path> feature) {
        if (yours != null && !yours.isBlank()) {
            int release;
            try {
                release = feature.applyAsInt(Path.of(yours));
            } catch (java.nio.file.InvalidPathException e) {
                release = -1; // JAVA_HOME="C:\jdk" with its quotes, say: no folder at all
            }
            String warning = release < 0 ? "JAVA_HOME (" + yours + ") is no JDK (no release file or bin/javac there); "
                    + "the tools need a JDK of release " + NEEDS_JAVA + " or newer: set JAVA_HOME to one, or unset it for n4e-shell to look"
                    : release < NEEDS_JAVA ? "JAVA_HOME (" + yours + ") is Java " + release + "; the tools need a JDK of release "
                            + NEEDS_JAVA + " or newer: set JAVA_HOME to one, or unset it for n4e-shell to look"
                    : null;
            return new Choice(null, warning, true);
        }
        if (running != null && feature.applyAsInt(running) >= NEEDS_JAVA) {
            return new Choice(running, null, true);
        }
        Path best = null;
        int bestRelease = -1;
        for (Path candidate : candidates) {
            int release = feature.applyAsInt(candidate);
            if (release >= NEEDS_JAVA && release > bestRelease) {
                best = candidate;
                bestRelease = release;
            }
        }
        if (best == null) {
            return new Choice(null, "no JDK of release " + NEEDS_JAVA + " or newer found (the java on PATH is older or no JDK, "
                    + "and none is in the usual folders); install one, or set JAVA_HOME to one", false);
        }
        return new Choice(best, null, true);
    }

    /**
     * The JDK folders installers make, in this order, each pattern's matches newest name first:
     * on Linux {@code /usr/lib/jvm/*}, then SDKMAN!'s and IntelliJ's ({@code ~/.sdkman/candidates/java/*},
     * {@code ~/.jdks/*}); on macOS {@code /Library/Java/JavaVirtualMachines/*}{@code /Contents/Home},
     * the same under {@code ~/Library}, Homebrew's ({@code /opt/homebrew/opt/openjdk*} on Apple
     * silicon, {@code /usr/local/opt/openjdk*} on Intel), SDKMAN!'s; on Windows
     * {@code Program Files\Java\*}, {@code \Eclipse Adoptium\*}, {@code \Microsoft\*},
     * {@code \Zulu\*}, and IntelliJ's {@code ~\.jdks\*}. Only folders that exist are listed;
     * whether one is a JDK is {@link #feature}'s to say.
     *
     * @param os   {@code os.name} in lower case
     * @param home your home folder
     * @param root the file system's root ({@code /}, or {@code C:\} on Windows), a test's folder in a test
     */
    static List<Path> candidates(String os, Path home, Path root) {
        List<Path> found = new ArrayList<>();
        if (os.startsWith("mac")) {
            found.addAll(children(root.resolve("Library/Java/JavaVirtualMachines"), "", "Contents/Home"));
            found.addAll(children(home.resolve("Library/Java/JavaVirtualMachines"), "", "Contents/Home"));
            found.addAll(children(root.resolve("opt/homebrew/opt"), "openjdk", "libexec/openjdk.jdk/Contents/Home"));
            found.addAll(children(root.resolve("usr/local/opt"), "openjdk", "libexec/openjdk.jdk/Contents/Home"));
            found.addAll(children(home.resolve(".sdkman/candidates/java"), "", ""));
        } else if (os.startsWith("windows")) {
            Path programs = root.resolve("Program Files");
            for (String vendor : List.of("Java", "Eclipse Adoptium", "Microsoft", "Zulu")) {
                found.addAll(children(programs.resolve(vendor), "", ""));
            }
            found.addAll(children(home.resolve(".jdks"), "", ""));
        } else {
            found.addAll(children(root.resolve("usr/lib/jvm"), "", ""));
            found.addAll(children(home.resolve(".sdkman/candidates/java"), "", ""));
            found.addAll(children(home.resolve(".jdks"), "", ""));
        }
        return found;
    }

    /**
     * The folders in {@code parent} whose names start with {@code prefix}, newest name first, each
     * with {@code below} added ({@code ""} for none). Example: {@code children(/usr/lib/jvm, "",
     * "")} gives {@code java-25-openjdk}, then {@code java-21-openjdk}. Nothing when {@code parent}
     * cannot be read.
     */
    private static List<Path> children(Path parent, String prefix, String below) {
        if (!Files.isDirectory(parent)) {
            return List.of();
        }
        try (Stream<Path> list = Files.list(parent)) {
            List<Path> names = list.filter(p -> p.getFileName().toString().startsWith(prefix))
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .sorted(Collections.reverseOrder())
                    .map(p -> below.isEmpty() ? p : p.resolve(below))
                    .filter(Files::isDirectory)
                    .collect(Collectors.toList());
            return names;
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /**
     * {@code home}'s JDK release, or -1 when it is no JDK: no {@code release} file with a
     * {@code JAVA_VERSION}, or no {@code bin/javac} (a JRE runs programs, but the tools compile
     * theirs). Example: a {@code release} file with {@code JAVA_VERSION="25.0.5"} gives 25.
     */
    static int feature(Path home) {
        boolean javac = Files.isRegularFile(home.resolve("bin/javac")) || Files.isRegularFile(home.resolve("bin/javac.exe"));
        if (!javac) {
            return -1;
        }
        try {
            return release(Files.readString(home.resolve("release")));
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }

    /**
     * The release a JDK's {@code release} file names, or -1. {@code JAVA_VERSION="25.0.5"} is 25,
     * {@code "22"} is 22, and the old scheme's {@code "1.8.0_402"} is 8.
     */
    static int release(String releaseFile) {
        Matcher m = JAVA_VERSION.matcher(releaseFile);
        if (!m.find()) {
            return -1;
        }
        int first = Integer.parseInt(m.group(1));
        return first == 1 && m.group(2) != null ? Integer.parseInt(m.group(2)) : first;
    }
}
