// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package shell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ci.LikeCi;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;

/**
 * The Neovim for Eclipse Prompt ({@code releng/tools/shell}): the JDK finder's rule
 * ({@link ToolShell}), the commands' copies of the tools' names, and both launchers run for real
 * where their shell is installed (zsh on Linux and macOS, bash on Linux and in Git Bash), with a
 * home folder of the test's own, so that your startup files play no part.
 */
class ToolShellTest {

    @Test
    void aReleaseFileNamesTheRelease() {
        assertEquals(25, ToolShell.release("IMPLEMENTOR=\"Debian\"\nJAVA_VERSION=\"25.0.5\"\n"));
        assertEquals(22, ToolShell.release("JAVA_VERSION=\"22\"\n"));
        assertEquals(8, ToolShell.release("JAVA_VERSION=\"1.8.0_402\"\n"), "the old scheme");
        assertEquals(-1, ToolShell.release("JAVA_RUNTIME_VERSION=\"25.0.5+8\"\n"), "no JAVA_VERSION");
    }

    /** A JDK has a release file and javac; a JRE (no javac) is none, since the tools compile their sources. */
    @Test
    void aFolderIsAJdkWithAReleaseFileAndJavac(@TempDir Path folder) throws IOException {
        Path jdk = jdk(folder.resolve("jdk-25"), "25.0.1");
        assertEquals(25, ToolShell.feature(jdk));
        Path jre = folder.resolve("jre-25");
        Files.createDirectories(jre.resolve("bin"));
        Files.writeString(jre.resolve("release"), "JAVA_VERSION=\"25\"\n");
        assertEquals(-1, ToolShell.feature(jre), "no javac");
        assertEquals(-1, ToolShell.feature(folder.resolve("missing")));
    }

    /** JAVA_HOME you set is kept, whatever it is, with a warning when the tools cannot run on it. */
    @Test
    void yourJavaHomeIsKept() {
        ToolShell.Choice good = ToolShell.choose("/my/jdk-25", Path.of("/usr/lib/jvm/java-25"), List.of(), p -> 25);
        assertNull(good.javaHome, "nothing to export: yours stays");
        assertNull(good.warning);
        assertTrue(good.found);
        ToolShell.Choice old = ToolShell.choose("/my/jdk-17", Path.of("/usr/lib/jvm/java-25"), List.of(), p -> p.toString().endsWith("17") ? 17 : 25);
        assertNull(old.javaHome, "not overridden by the newer one");
        assertTrue(old.warning.contains("is Java 17") && old.warning.contains("22 or newer"), old.warning);
        ToolShell.Choice none = ToolShell.choose("/my/jre", null, List.of(), p -> -1);
        assertTrue(none.warning.contains("is no JDK"), none.warning);
        assertTrue(ToolShell.choose("", Path.of("/jdk-25"), List.of(), p -> 25).javaHome != null, "an empty JAVA_HOME counts as unset");
    }

    /** Else the Java running the finder, if it is new enough; else the newest found; else none. */
    @Test
    void elseTheRunningJavaOrTheNewestFound() {
        Path running = Path.of("/usr/lib/jvm/java-25");
        assertEquals(running, ToolShell.choose(null, running, List.of(Path.of("/x/jdk-26")), p -> p.equals(running) ? 25 : 26).javaHome,
                "the java on PATH, your choice already, though a newer one is installed");
        Path old = Path.of("/usr/lib/jvm/java-17");
        List<Path> found = List.of(Path.of("/a/jdk-21"), Path.of("/a/jdk-23"), Path.of("/b/jdk-25"), Path.of("/c/jdk-25"));
        assertEquals(Path.of("/b/jdk-25"), ToolShell.choose(null, old, found, ToolShellTest::releaseInName).javaHome,
                "the newest; of two, the first listed");
        ToolShell.Choice none = ToolShell.choose(null, old, List.of(Path.of("/a/jdk-21")), ToolShellTest::releaseInName);
        assertFalse(none.found);
        assertNull(none.javaHome);
        assertTrue(none.warning.contains("no JDK of release 22"), none.warning);
    }

    /** The folders installers use, each pattern's newest name first, on each system. */
    @Test
    void theCandidatesAreTheInstallersFolders(@TempDir Path root, @TempDir Path home) throws IOException {
        Files.createDirectories(root.resolve("usr/lib/jvm/java-21-openjdk"));
        Files.createDirectories(root.resolve("usr/lib/jvm/java-25-openjdk"));
        Files.createDirectories(root.resolve("usr/lib/jvm/.hidden"));
        Files.createDirectories(home.resolve(".sdkman/candidates/java/24.0.1-tem"));
        assertEquals(List.of(root.resolve("usr/lib/jvm/java-25-openjdk"), root.resolve("usr/lib/jvm/java-21-openjdk"),
                home.resolve(".sdkman/candidates/java/24.0.1-tem")), ToolShell.candidates("linux", home, root));

        Files.createDirectories(root.resolve("Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home"));
        Files.createDirectories(root.resolve("opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home"));
        Files.createDirectories(root.resolve("opt/homebrew/opt/node/libexec"));
        assertEquals(List.of(root.resolve("Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home"),
                root.resolve("opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home"),
                home.resolve(".sdkman/candidates/java/24.0.1-tem")), ToolShell.candidates("mac os x", home, root));

        Files.createDirectories(root.resolve("Program Files/Eclipse Adoptium/jdk-25.0.1.8-hotspot"));
        Files.createDirectories(home.resolve(".jdks/openjdk-25"));
        assertEquals(List.of(root.resolve("Program Files/Eclipse Adoptium/jdk-25.0.1.8-hotspot"), home.resolve(".jdks/openjdk-25")),
                ToolShell.candidates("windows 11", home, root));
    }

    /** The finder's release number is the tools' own (their launchers' NEEDS_JAVA). */
    @Test
    void theFindersReleaseIsTheToolsOwn() throws IOException {
        Matcher m = Pattern.compile("static final int NEEDS_JAVA = (\\d+);")
                .matcher(Files.readString(root().resolve("releng/tools/checks/InstallCheck.java")));
        assertTrue(m.find());
        assertEquals(Integer.parseInt(m.group(1)), ToolShell.NEEDS_JAVA);
    }

    /** The launchers' messages name the finder's releases, and the finder compiles for the oldest it claims. */
    @Test
    void theFinderRunsOnTheReleaseTheLaunchersName(@TempDir Path classes) throws IOException {
        for (String launcher : List.of("n4e-shell", "n4e-shell.bash")) {
            String text = Files.readString(root().resolve("releng/tools/shell/" + launcher));
            assertTrue(text.contains("any Java of release " + ToolShell.RUNS_ON + " or newer"), launcher);
            assertTrue(text.contains("a JDK of release " + ToolShell.NEEDS_JAVA + " or newer"), launcher);
        }
        java.io.StringWriter errors = new java.io.StringWriter();
        boolean compiled = javax.tools.ToolProvider.getSystemJavaCompiler().getTask(errors, null, null,
                List.of("--release", Integer.toString(ToolShell.RUNS_ON), "-d", classes.toString()), null,
                javax.tools.ToolProvider.getSystemJavaCompiler().getStandardFileManager(null, null, StandardCharsets.UTF_8)
                        .getJavaFileObjects(root().resolve("releng/tools/shell/ToolShell.java"))).call();
        assertTrue(compiled, "ToolShell.java does not compile for Java " + ToolShell.RUNS_ON + ":\n" + errors);
    }

    /** CONTRIBUTING's table of the prompt's commands lists the commands n4e-commands.sh defines, no more, no fewer. */
    @Test
    void theDocsListTheCommandsThereAre() throws IOException {
        java.util.Set<String> defined = new java.util.TreeSet<>();
        Matcher fn = Pattern.compile("(?m)^(n4e-[a-z]+)\\(\\)").matcher(Files.readString(root().resolve("releng/tools/shell/n4e-commands.sh")));
        while (fn.find()) {
            defined.add(fn.group(1));
        }
        String contributing = Files.readString(root().resolve("CONTRIBUTING.md"));
        String section = contributing.substring(contributing.indexOf("### The Neovim for Eclipse Prompt"));
        section = section.substring(0, section.indexOf("\n### ", 1));
        java.util.Set<String> listed = new java.util.TreeSet<>();
        Matcher row = Pattern.compile("(?m)^\\| `(n4e-[a-z]+)").matcher(section);
        while (row.find()) {
            listed.add(row.group(1));
        }
        assertEquals(defined, listed);
    }

    /**
     * Each tool the commands name exists, and n4e-mvn installs the pinned Neovim as LikeCi does:
     * the commands file holds copies, which a moved tool or a new install would make wrong.
     */
    @Test
    void theCommandsNameTheToolsAsTheyAre() throws IOException {
        String commands = Files.readString(root().resolve("releng/tools/shell/n4e-commands.sh"));
        Matcher tool = Pattern.compile("java (releng/[^ ]+\\.java)").matcher(commands);
        java.util.Set<String> named = new java.util.TreeSet<>();
        while (tool.find()) {
            assertTrue(Files.isRegularFile(root().resolve(tool.group(1))), tool.group(1) + " is not there");
            named.add(tool.group(1));
        }
        assertEquals(6, named.size(), "ManualChecks, LikeCi, Release, InstallCheck, TestPlugins, the Neovim install: " + named);
        assertTrue(commands.contains(LikeCi.INSTALL + " " + LikeCi.LIKE_CI + ")"), "n4e-mvn's install is not LikeCi's");
    }

    /**
     * {@code n4e-shell -c}, in zsh: the JDK the test runs on found (JAVA_HOME unset, that Java first
     * on PATH), the commands there, the checkout as the folder.
     */
    @Test
    void zshRunsOneCommand(@TempDir Path home) throws Exception {
        String out = run(zsh(), home, "", "-c", "n4e-env; print -r -- \"pwd=$PWD\"");
        assertRan(out);
    }

    /** The same in bash, on Linux and in Git Bash (macOS has zsh's launcher: its own bash is 3.2). */
    @Test
    void bashRunsOneCommand(@TempDir Path home) throws Exception {
        String out = run(bash(), home, "", "-c", "n4e-env; echo \"pwd=$PWD\"");
        assertRan(out);
    }

    /**
     * The zsh prompt: your .zshenv read first, and the .zshrc in the ZDOTDIR it chose (marks they
     * set are there, an option too), the JDK first on PATH again though your .zshrc set PATH, the
     * mark before your prompt, ZDOTDIR yours, the checkout as the folder; and what zsh writes (the
     * completion cache of compinit) in your folder, never in the checkout's zdotdir/.
     */
    @Test
    void theZshPromptReadsYourStartupFilesFirst(@TempDir Path home) throws Exception {
        Files.writeString(home.resolve(".zshenv"), "ENVMARK=yes\nsetopt extended_glob\nZDOTDIR=$HOME/zconf\n");
        Files.createDirectories(home.resolve("zconf"));
        Files.writeString(home.resolve("zconf/.zshrc"),
                "RCMARK=yes\nPROMPT='mine> '\npath=(/usr/bin /bin)\nautoload -Uz compinit && compinit -u\n");
        String out = run(zsh(), home, "print -r -- \"result env=$ENVMARK rc=$RCMARK glob=$options[extendedglob] zdotdir=$ZDOTDIR"
                + " prompt=$PROMPT java=$(whence -p java) pwd=$PWD\"; exit\n");
        String result = resultLine(out);
        assertTrue(result.contains("env=yes rc=yes glob=on"), result);
        assertTrue(result.contains("zdotdir=" + home.resolve("zconf")), result);
        assertTrue(result.contains("prompt=%F{cyan}(neovim4eclipse)%f mine> "), result);
        assertTrue(result.contains("java=" + real(expectedJdk()).resolve("bin/java")), result);
        assertTrue(result.contains("pwd=" + real(root())), result);
        try (var files = Files.list(root().resolve("releng/tools/shell/zdotdir"))) {
            assertEquals(List.of(".zshenv"), files.map(f -> f.getFileName().toString()).sorted().toList(), "nothing written into the checkout");
        }
        assertTrue(Files.isRegularFile(home.resolve("zconf/.zcompdump")), "the completion cache in your folder");
    }

    /**
     * The bash prompt: your ~/.bashrc first, then the JDK first on PATH, the mark (added to your
     * PROMPT_COMMAND, which may end in a ";", without breaking it), the checkout.
     */
    @Test
    void theBashPromptReadsYourBashrcFirst(@TempDir Path home) throws Exception {
        Files.writeString(home.resolve(".bashrc"), "RCMARK=yes\nPS1='mine$ '\nPATH=/usr/bin:/bin\nPROMPT_COMMAND=\"history -a; \"\n");
        String out = run(bash(), home, "eval \"$PROMPT_COMMAND\"; echo \"result rc=$RCMARK prompt=$PS1 java=$(command -v java) pwd=$PWD\"; exit\n");
        assertFalse(out.contains("syntax error"), "your PROMPT_COMMAND, ending in \"; \", still runs: " + out);
        String result = resultLine(out);
        assertTrue(result.contains("rc=yes"), result);
        assertTrue(result.contains("prompt=\\[\\e[36m\\](neovim4eclipse)\\[\\e[0m\\] mine$ "), result);
        assertTrue(result.contains("pwd=" + bashPath(real(root()))), result);
        assertTrue(result.contains("java=" + bashPath(real(expectedJdk())) + "/bin/java"), result);
    }

    private static void assertRan(String out) {
        assertTrue(out.contains("Neovim for Eclipse Prompt"), out);
        assertTrue(out.contains("JAVA_HOME  " + expectedJdk()), out);
        assertTrue(out.lines().anyMatch(l -> l.startsWith("pwd=") && l.endsWith(real(root()).getFileName().toString())), out);
    }

    /** The test's line among what the shell printed (an interactive shell prints prompts and n4e-env too). */
    private static String resultLine(String out) {
        return out.lines().map(l -> l.substring(Math.max(0, l.indexOf("result ")))).filter(l -> l.startsWith("result "))
                .reduce((a, b) -> b).orElseThrow(() -> new AssertionError("no result line in:\n" + out));
    }

    /** The Java running the tests, which the launchers find first on PATH. */
    private static Path javaHome() {
        return Path.of(System.getProperty("java.home"));
    }

    /**
     * The JDK the launcher's finder chooses here, by its own rule: it runs on the test's Java (first
     * on PATH) and sees the same home folder and installs. That Java itself when it is 22 or newer;
     * else the newest found (CI runs the tests on Java 21). When it finds none, {@link #run} sets
     * JAVA_HOME to the test's Java, which the prompt then keeps, with a warning.
     */
    private static Path expectedJdk() {
        ToolShell.Choice choice = finderChoice();
        return choice.found ? choice.javaHome : javaHome();
    }

    private static ToolShell.Choice finderChoice() {
        String os = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT);
        String programFiles = System.getenv("ProgramFiles");
        Path root = !windows() ? Path.of("/") : Path.of(programFiles != null ? programFiles : "C:\\Program Files").getParent();
        return ToolShell.choose(null, javaHome(), ToolShell.candidates(os, Path.of(System.getProperty("user.home")), root), ToolShell::feature);
    }

    /**
     * Runs a launcher ({@code launcher}: the command that starts it, {@link #zsh} or {@link #bash})
     * with {@code args} from the checkout's root, with {@code home} as HOME, none of the variables
     * that would bring your own setup in (JAVA_HOME, ZDOTDIR, BASH_ENV, ENV, a terminal's), the
     * test's Java first on PATH, {@code input} on standard input; what it printed, both streams.
     * Waits as every test does ({@link TestWait}).
     */
    private static String run(List<String> launcher, Path home, String input, String... args) throws Exception {
        List<String> command = new ArrayList<>(withoutTerminal());
        command.addAll(launcher);
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).directory(root().toFile()).redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.keySet().removeIf(k -> List.of("JAVA_HOME", "ZDOTDIR", "BASH_ENV", "ENV", "TERM_PROGRAM", "TERM_SESSION_ID")
                .contains(k.toUpperCase(java.util.Locale.ROOT)));
        env.put("HOME", home.toString());
        if (!finderChoice().found) {
            env.put("JAVA_HOME", javaHome().toString()); // no JDK 22 here: the prompt keeps this one, with a warning
        }
        String path = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
        env.put(path, javaHome().resolve("bin") + File.pathSeparator + env.getOrDefault(path, ""));
        Process p = builder.start();
        p.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
        p.getOutputStream().close();
        CompletableFuture<byte[]> read = CompletableFuture.supplyAsync(() -> {
            try {
                return p.getInputStream().readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        if (!p.waitFor(TestWait.millis(), TimeUnit.MILLISECONDS)) {
            p.destroyForcibly();
            fail("the prompt did not finish: " + command);
        }
        String out = new String(read.get(TestWait.millis(), TimeUnit.MILLISECONDS), StandardCharsets.UTF_8);
        assertEquals(0, p.exitValue(), out);
        return out;
    }

    /**
     * The zsh launcher, run as the docs say (the file itself, which starts zsh -f), on Linux and
     * macOS where zsh is installed (macOS always has it; a Linux may not).
     */
    private static List<String> zsh() {
        assumeTrue(!windows(), "no zsh launcher on Windows");
        onPath("zsh");
        return List.of(root().resolve("releng/tools/shell/n4e-shell").toString());
    }

    /** bash on Linux, and Git Bash's on Windows (MSYSTEM set); not macOS's bash 3.2. */
    private static List<String> bash() {
        assumeTrue(!System.getProperty("os.name").toLowerCase().startsWith("mac"), "macOS has the zsh launcher");
        assumeTrue(!windows() || System.getenv("MSYSTEM") != null, "the bash launcher runs in Git Bash on Windows");
        return List.of(onPath(windows() ? "bash.exe" : "bash"), "releng/tools/shell/n4e-shell.bash");
    }

    private static String onPath(String program) {
        String path = System.getenv("PATH");
        for (String folder : (path == null ? "" : path).split(File.pathSeparator)) {
            if (!folder.isEmpty() && Files.isExecutable(Path.of(folder, program))) {
                return Path.of(folder, program).toString();
            }
        }
        assumeTrue(false, program + " is not on PATH");
        return program;
    }

    /** Perl's call that starts a program in a session of its own, as {@code setsid} does (macOS). */
    private static final List<String> PERL_SETSID = List.of("/usr/bin/perl", "-MPOSIX", "-e",
            "POSIX::setsid() or die; exec @ARGV or die", "--");

    /**
     * The prefix that starts a launcher with no terminal: {@code setsid -w} where it is installed
     * (Linux, util-linux); else, where {@code /usr/bin/perl} is (macOS, which has no {@code setsid}
     * command), Perl's {@code POSIX::setsid} followed by an {@code exec} of the launcher; else
     * nothing.
     *
     * <p>Why: an interactive shell takes the terminal even when its input is a pipe, if the test's
     * Java has one ({@code LikeCi} or a {@code ./mvnw} typed in a terminal). bash opens
     * {@code /dev/tty} on Linux (seen as its fd 255) for its job control and makes itself the
     * terminal's foreground, which leaves the test's Java in the background: the shell stops the
     * whole job with "suspended (tty input)" until someone types {@code fg}. zsh opens
     * {@code /dev/tty} on both systems when its input is not a terminal, and its line editor reads
     * the commands from there, not from the pipe: it draws its prompt on the terminal and waits for
     * keys until the test gives up ({@link TestWait}). CI and a session without a terminal never
     * see either. Both helpers start the shell in a session of its own, which has no terminal, so
     * {@code /dev/tty} cannot be opened (ENXIO) and the shell reads the pipe without job control.
     * {@code setsid -w} waits for the shell; Perl's {@code exec} becomes the shell, in the same
     * process: either way the exit status is the shell's.
     */
    private static List<String> withoutTerminal() {
        if (windows()) {
            return List.of();
        }
        String path = System.getenv("PATH");
        for (String folder : (path == null ? "" : path).split(File.pathSeparator)) {
            if (!folder.isEmpty() && Files.isExecutable(Path.of(folder, "setsid"))) {
                return List.of(Path.of(folder, "setsid").toString(), "-w");
            }
        }
        return Files.isExecutable(Path.of(PERL_SETSID.get(0))) ? PERL_SETSID : List.of();
    }

    private static boolean windows() {
        return System.getProperty("os.name").toLowerCase().startsWith("windows");
    }

    /**
     * A path as bash prints it: in Git Bash as its {@code cygpath -u} writes it, with the drive
     * under the prefix Git Bash mounts drives at ({@code /c/x} by default, {@code /mnt/c/x} with
     * another prefix in its {@code /etc/fstab}); elsewhere as it is.
     */
    private static String bashPath(Path path) throws Exception {
        if (!windows()) {
            return path.toString();
        }
        Process p = new ProcessBuilder(onPath("cygpath.exe"), "-u", path.toString()).redirectErrorStream(true).start();
        p.getOutputStream().close();
        CompletableFuture<byte[]> read = CompletableFuture.supplyAsync(() -> {
            try {
                return p.getInputStream().readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        if (!p.waitFor(TestWait.millis(), TimeUnit.MILLISECONDS)) {
            p.destroyForcibly();
            fail("cygpath did not finish");
        }
        return new String(read.get(TestWait.millis(), TimeUnit.MILLISECONDS), StandardCharsets.UTF_8).strip();
    }

    /** {@code path} with its links resolved, as the launchers see it ({@code ${0:A}}, {@code readlink -f}). */
    private static Path real(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The release in a test folder's name: {@code /a/jdk-21} is 21. */
    private static int releaseInName(Path folder) {
        String name = folder.getFileName().toString();
        return Integer.parseInt(name.substring(name.lastIndexOf('-') + 1));
    }

    private static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("AGENTS.md"))) {
            dir = dir.getParent();
        }
        assertTrue(dir != null, "no AGENTS.md above the working folder");
        return dir;
    }

    /** A fake JDK folder: a release file and an empty bin/javac. */
    private static Path jdk(Path folder, String version) throws IOException {
        Files.createDirectories(folder.resolve("bin"));
        Files.writeString(folder.resolve("bin/javac"), "");
        Files.writeString(folder.resolve("release"), "JAVA_VERSION=\"" + version + "\"\n");
        return folder;
    }
}
