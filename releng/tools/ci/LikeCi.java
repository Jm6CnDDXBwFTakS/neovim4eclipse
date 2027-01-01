// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package ci;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs the tests the way GitHub's Build workflow ({@code .github/workflows/build.yml}) runs them, on
 * this machine, so a failure that only CI would see shows up before a push. It also runs three test
 * groups CI leaves out (the Java editor's, those that measure time and those that type through a
 * real input method); {@code --ci-only} does not.
 * The check to run before pushing (AGENTS.md, CONTRIBUTING.md).
 *
 * <h2>Usage</h2>
 * <pre>
 *   java releng/tools/ci/LikeCi.java              before a push: CI's test groups and those it leaves out
 *   java releng/tools/ci/LikeCi.java --ci-only    only what CI runs: -Pui, then the integration tests
 *   java releng/tools/ci/LikeCi.java --clean      first deletes the build output
 *   java releng/tools/ci/LikeCi.java --download   also Get Neovim's real download: before a release
 *   java releng/tools/ci/LikeCi.java --clipboard  also the tests that use this computer's clipboard
 *   java releng/tools/ci/LikeCi.java --text-stack only prints this machine's fonts and text libraries
 * </pre>
 * The switches go together in any order ({@code --clean --clipboard}), except {@code --text-stack},
 * which stands alone.
 *
 * <p>{@code --text-stack} runs {@link #TEXT_STACK}, the command the Linux build job runs in its
 * step "Runner's text stack", and nothing else: the fonts {@code monospace} and
 * {@code sans-serif} resolve to, every font family installed, and the GTK, Pango, fontconfig,
 * FreeType and cairo versions. The UI tests measure drawn text, so a test that passes here and fails
 * on GitHub (or the other way round) often differs in exactly these; put the two prints side by
 * side. Not printed in a normal run: on a desktop the family list runs to hundreds of lines.
 *
 * <p>{@code --download} adds {@link #DOWNLOAD}: the one test that downloads the pinned Neovim from
 * GitHub, installs it and runs it ({@code NeovimDownloadLiveTest}). It has a switch of its own because
 * LikeCi runs many times a day, and each download would prove again what the last one did: the
 * answer changes only with the pin or with Get Neovim's code. So it runs right before a release,
 * once per system ({@code Release.java check} passes it; docs/MANUAL_CHECKS.md, "rl-tests-macos" and
 * "rl-tests-windows"). The download code itself is tested in every run, against a local server.
 *
 * <p>{@code --clipboard} adds {@link #CLIPBOARD}: the few tests that use the computer's own clipboard.
 * Every other test has a clipboard in memory (CONTRIBUTING.md, "The clipboard in tests"), so without
 * the switch a run on macOS or Windows leaves what you copied alone, and copying something meanwhile
 * fails no test. Under {@code xvfb-run} (Linux) they always run, as in CI: the virtual screen has a
 * clipboard of its own. A release passes the switch on every system.
 *
 * <p>The input method tests ({@link #INPUT_METHOD}) need, on Linux, programs of a desktop (IBus,
 * Anthy, a window manager, ...), on Windows the Japanese language with its Microsoft IME, and on macOS
 * the input source <i>Japanese - Romaji</i>. Where one is missing a line says that they did not run (on
 * Windows and macOS they skip themselves, and the list of skips says so), and the run can still pass: a
 * machine without them tests everything else. On macOS they type into Eclipse's test window alone, for
 * under a minute, but the input source they switch to is the whole Mac's: type elsewhere meanwhile, and
 * it may be Japanese. On Windows they press real keys on your desktop for about ten seconds, in Eclipse's test
 * window: leave the keyboard and the mouse alone meanwhile (a key goes out only while that window
 * is in front, so typing elsewhere fails those tests, and touches nothing else).
 *
 * <p>Without {@code --clean} a run builds on the {@code target/} folders already there, which is
 * faster but can test stale code: the compiler does not recompile a class whose source did not change,
 * so a caller of a changed method fails with {@code NoSuchMethodError}, and it keeps the old text
 * of a changed {@code static final String}. A runner always starts from a fresh checkout, so
 * {@code --clean} is also the closer copy of CI. Not while a runtime Eclipse started from the IDE
 * is open: {@code clean} deletes the plug-in's {@code lib/*.jar}, which that Eclipse uses.
 *
 * <h2>What it does, and why each step</h2>
 * <ol>
 *   <li><b>Lints the shell scripts</b> with {@link #SHELLCHECK}, as the build job does, if shellcheck
 *       is installed (it runs on Linux CI; the scripts run only there).</li>
 *   <li><b>Installs the pinned Neovim into {@code .tool-cache/like-ci/}</b> with
 *       {@code java releng/UpdateNeovimDownloads.java install auto}, the command CI uses: the release
 *       Get Neovim installs, checked. Not the developer's own dedicated Neovim, whose path the
 *       plug-in would treat differently; CI's Neovim is a program outside the plug-in's folder.
 *       Kept between runs while its files have the pinned tree hash, so only the first run (and the
 *       first after a Neovim upgrade) downloads it.</li>
 *   <li><b>Fetches the pinned plug-ins the tests run</b> ({@link #PLUGINS}) into
 *       {@code .tool-cache/test-plugins/}: each plug-in {@code releng/test-plugins.properties}
 *       lists, at the commit and archive hash it pins. A wrong hash fails the run.
 *       Without a network, or with a Java older than that tool needs, they are left out with a
 *       note and the tests that need them are skipped; the list of skips below names them. CI
 *       does not fetch them, so there those tests are skipped.</li>
 *   <li><b>With {@code --clean}, runs {@link #CLEAN}</b>, after the steps above so that a failed
 *       download leaves the last build in place. If it fails the run stops: tests on half-deleted
 *       output would say nothing.</li>
 *   <li><b>Runs the tests with Maven</b> ({@link Options#mavenRuns}: two runs at a time where there
 *       is room; with {@code --ci-only} CI's own commands, {@link #UI}, then {@link #INTEGRATION}) with
 *       {@code -Dnvim.path} set to it, from the repository's root, so everything is compiled first,
 *       as in CI (a change that does not compile fails here, not on GitHub). On Linux under
 *       {@code xvfb-run -a}, as the Linux job: the UI tests then get CI's virtual screen and no
 *       window manager, and the desktop stays free. The test modules run in folders of their own
 *       under {@code target/} (the root and UI test {@code pom.xml}), as on a runner.</li>
 *   <li><b>Runs the input method tests</b> ({@link #INPUT_METHOD}) after those, on Linux in the
 *       session {@link #INPUT_METHOD_SESSION} makes: in a run of their own, since the window manager
 *       and the input method in it would change what every other UI test sees, and CI has neither.
 *       On Windows and macOS on the desktop, in a step of its own too, so that the keys they press come
 *       while nothing else runs.</li>
 *   <li><b>Prints what was skipped</b>, per module, from the test reports: a skip hides a test, and
 *       one that is skipped here but not in CI (or the other way round) is a difference to know.</li>
 * </ol>
 * {@code LikeCiTest} checks that {@code build.yml} still runs {@link #UI}, {@link #INTEGRATION} and
 * {@link #INSTALL}, so the two cannot drift apart unnoticed.
 *
 * <p>What it cannot copy: the runner's own image (its tools, fonts, screen and speed). On Windows
 * the Maven wrapper runs through {@code cmd} here, while CI runs it from Git Bash.
 */
public final class LikeCi {

    /** The Neovim install, as each CI job runs it (the folder follows). */
    public static final String INSTALL = "java releng/UpdateNeovimDownloads.java install auto";
    /** The fetch of the plug-ins the tests run (docs/UPGRADING.md, "The plug-ins the tests run"). */
    public static final String PLUGINS = "java releng/tools/plugins/TestPlugins.java fetch";

    /** The build job's Maven arguments (the platforms job runs the same). */
    public static final String UI = "-B -ntp verify -Pui";

    /** The integration job's Maven arguments. */
    public static final String INTEGRATION = "-B -ntp test -f tests/unit/pom.xml -Pintegration";

    /** The Linux build job's virtual screen ({@code xvfb-run -s}), given rather than left to the script's default. */
    public static final String SCREEN = "-screen 0 1280x1024x24";

    /**
     * The Linux build job's step "Runner's text stack", word for word ({@code --text-stack}): which
     * font {@code monospace} and {@code sans-serif} become, every font family, and the versions of
     * the libraries that draw text. The whole list in braces with {@code || true}: a print for
     * comparing must never fail the Build, whatever a new image lacks ({@code fc-match} missing, a
     * package another Ubuntu names differently), and GitHub runs a step with {@code bash -e -o
     * pipefail}, where one failing command would end it; {@code -e} does not act inside a list
     * whose status {@code ||} tests. Debian and Ubuntu only ({@code dpkg-query}).
     */
    public static final String TEXT_STACK = "{ fc-match monospace; fc-match sans-serif; fc-list : family | sort -u;"
            + " dpkg-query -W -f='${Package} ${Version}\\n' 'libgtk-3-0*' 'libpango-1.0-0*' 'libfontconfig1*'"
            + " 'libfreetype6*' 'libcairo2*'; } || true";

    /**
     * The build job's lint of the shell scripts, as a line for {@code bash}, which expands its globs:
     * every {@code releng/*.sh}, the Neovim for Eclipse Prompt's bash files ({@code releng/tools/shell};
     * its zsh files shellcheck cannot read), and the Maven wrapper.
     */
    public static final String SHELLCHECK = "shellcheck releng/*.sh releng/tools/shell/*.sh releng/tools/shell/n4e-shell.bash releng/tools/shell/n4e-bashrc mvnw";

    /**
     * CI's test groups and two it leaves out, {@code heavyJava} and {@code timeoutReliant} (the poms'
     * {@code beforePush} profile), in one Maven run: what LikeCi runs without {@code --ci-only} on
     * fewer than {@link #ENOUGH_PROCESSORS}. The download is left out here too ({@link #DOWNLOAD}).
     */
    public static final String BEFORE_PUSH = "-B -ntp verify -PbeforePush";

    /**
     * The same on a machine with room, in three parts that together run what {@link #BEFORE_PUSH} runs:
     * every module but the unit tests, the unit tests (at the same time), and then, alone, those of
     * them that measure time. The unit module can run beside the rest because it shares nothing with
     * it: it compiles the plug-in's classes for itself, opens no window, and uses no clipboard. The
     * SWT tests, which do both, stay in the first part, before the UI tests, as they always ran.
     */
    public static final String BEFORE_PUSH_BUT_UNIT = BEFORE_PUSH + " -pl !tests/unit";

    /** The unit module's part: every group but {@code timeoutReliant} (and the download, as in {@link #BEFORE_PUSH}). */
    public static final String UNIT = "-B -ntp test -f tests/unit/pom.xml -PbeforePush -Dgroups=!timeoutReliant";

    /**
     * The unit tests that measure time, run with nothing beside them (CONTRIBUTING.md, "Tests on a
     * loaded machine"). Their classes have other tests too, which {@link #UNIT} ran: the suffix gives
     * this run's reports names of their own ({@code TEST-<class>-timeoutReliant.xml}), so they do not
     * replace that run's, which {@link #printSkips} counts. A renamed tag would leave nothing to run,
     * which must not pass.
     */
    public static final String TIMED = "-B -ntp test -f tests/unit/pom.xml -PtimeoutReliant"
            + " -Dsurefire.reportNameSuffix=timeoutReliant -DfailIfNoTests=true";

    /**
     * The UI tests that type Japanese through a real input method (docs: CONTRIBUTING.md, "The input
     * method tests"), without the modules that {@link #BEFORE_PUSH} ran already. The plug-in stays in
     * the build: the UI tests must be built with it (AGENTS.md, "Pitfalls").
     */
    public static final String INPUT_METHOD = "-B -ntp verify -PinputMethod -pl !tests/unit,!tests/text,!tests/swt";

    /**
     * Runs a command on a screen, a message bus and an input method of its own; {@link #INPUT_METHOD}
     * runs in it on Linux ({@link #inSession}). With {@code --check} it only looks for the programs it needs
     * and names the missing.
     */
    public static final String INPUT_METHOD_SESSION = "releng/input-method-session.sh";

    /**
     * The fewest processors for running the unit tests beside the UI tests: fewer (a small VM, or a
     * run pinned to one or two cores to imitate one) run {@link #BEFORE_PUSH}, one module after
     * another. The UI tests need about one, and the unit tests start many Neovims.
     */
    public static final int ENOUGH_PROCESSORS = 4;

    /** The test that downloads the pinned Neovim from GitHub, for {@code --download}; not a CI command. */
    public static final String DOWNLOAD = "-B -ntp test -f tests/unit/pom.xml -Pnetwork";

    /**
     * The Maven profile that adds the tests that use the computer's clipboard to {@link #UI}, {@link
     * #BEFORE_PUSH} and {@link #BEFORE_PUSH_BUT_UNIT}. Not part of those commands: CI's runners turn it on by themselves
     * (the root {@code pom.xml}: {@code CI=true}).
     */
    public static final String CLIPBOARD = "-PsystemClipboard";

    /** Deletes every module's build output, for {@code --clean}; not a CI command (a runner starts empty). */
    public static final String CLEAN = "-B -ntp clean";

    private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
    private static final boolean MAC = System.getProperty("os.name").startsWith("Mac");

    /**
     * Where the pinned Neovim is installed: {@code common.ToolCache.LIKE_CI}, copied here because
     * this file runs alone on JDK 21 and cannot import it ({@code ToolCacheTest} checks the copy).
     * Not under {@code target/}, so {@code ./mvnw clean} does not make the next run download again.
     */
    public static final String LIKE_CI = ".tool-cache/like-ci";

    private LikeCi() {
    }

    /**
     * What the command line asked for.
     *
     * @param ciOnly   run only the test groups CI runs, with its own commands ({@code --ci-only})
     * @param clean    delete the build output first ({@code --clean})
     * @param download run the test that downloads Neovim from GitHub too ({@code --download})
     * @param clipboard run the tests that use the computer's clipboard on a real screen too ({@code --clipboard})
     */
    public record Options(boolean ciOnly, boolean clean, boolean download, boolean clipboard) {

        /**
         * The options in {@code args}, in any order; empty for an unknown or repeated argument, so
         * that a typo such as {@code --cleam} stops the run instead of testing stale output.
         */
        public static Optional<Options> parse(String... args) {
            List<String> given = List.of(args);
            boolean ciOnly = given.contains("--ci-only");
            boolean clean = given.contains("--clean");
            boolean download = given.contains("--download");
            boolean clipboard = given.contains("--clipboard");
            return given.size() == (ciOnly ? 1 : 0) + (clean ? 1 : 0) + (download ? 1 : 0) + (clipboard ? 1 : 0)
                    ? Optional.of(new Options(ciOnly, clean, download, clipboard)) : Optional.empty();
        }

        /**
         * The Maven runs these options ask for on a machine with {@code processors}, with {@link
         * #INPUT_METHOD} where {@code inputMethod} says it can run (never with {@code --ci-only}), step by step;
         * the runs of one step go at the same time. Example: {@code --download} gives, with 10
         * processors, {@link #BEFORE_PUSH_BUT_UNIT} beside {@link #UNIT}, then {@link #TIMED}, then {@link
         * #DOWNLOAD}; with 2, {@link #BEFORE_PUSH}, then {@link #DOWNLOAD}. With {@code --ci-only} the runs are
         * CI's own, one after another as there: both write the unit module's {@code target/}. Each
         * step runs whatever the one before it did; the download is last because it is the extra
         * one, whose output is then easy to find.
         */
        public List<List<String>> mavenRuns(int processors, boolean inputMethod) {
            List<List<String>> steps = new ArrayList<>();
            if (ciOnly) {
                steps.add(List.of(UI));
                steps.add(List.of(INTEGRATION));
            } else if (processors < ENOUGH_PROCESSORS) {
                steps.add(List.of(BEFORE_PUSH));
            } else {
                steps.add(List.of(BEFORE_PUSH_BUT_UNIT, UNIT));
                steps.add(List.of(TIMED));
            }
            if (inputMethod && !ciOnly) {
                steps.add(List.of(INPUT_METHOD));
            }
            if (download) {
                steps.add(List.of(DOWNLOAD));
            }
            return steps;
        }
    }

    /**
     * Stops this program when started from cmd or PowerShell: a copy of
     * {@code common.Shell.requireSupportedShell}, since this file runs alone and cannot import it
     * ({@code ShellDisplayTest} checks the copy). The tools are supported on Linux, macOS, and in
     * Git Bash on Windows: both {@code MSYSTEM} set (Git Bash sets it) and the program that
     * started this one {@code bash.exe}, {@code sh.exe} or {@code java.exe}, or it stops.
     * CONTRIBUTING.md, "Developer tools: where they run".
     */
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

    public static void main(String[] args) throws Exception {
        requireSupportedShell("LikeCi");
        if (args.length == 1 && args[0].equals("--text-stack")) {
            System.exit(printTextStack());
        }
        Optional<Options> parsed = Options.parse(args);
        if (parsed.isEmpty()) {
            System.err.println("Usage: java releng/tools/ci/LikeCi.java [--ci-only] [--clean] [--download] [--clipboard] | --text-stack");
            System.exit(2);
        }
        Options options = parsed.get();
        Path root = Path.of("").toAbsolutePath();
        if (!Files.isRegularFile(root.resolve("releng/UpdateNeovimDownloads.java"))) {
            fail("run this from the repository's root folder");
        }
        List<String> failed = new ArrayList<>();
        if (lint(root) != 0) {
            failed.add(SHELLCHECK);
        }
        String nvim = installNeovim(root.resolve(LIKE_CI));
        if (fetchPlugins(root) != 0) {
            failed.add(PLUGINS);
        }
        if (options.clean() && run(root, CLEAN, nvim, false) != 0) {
            fail("failed: " + CLEAN);
        }
        Optional<String> noInputMethod = noInputMethodSession(root);
        long started = System.currentTimeMillis();
        for (List<String> step : options.mavenRuns(Runtime.getRuntime().availableProcessors(), noInputMethod.isEmpty())) {
            if (WINDOWS && step.contains(INPUT_METHOD)) {
                System.out.println("LikeCi: the input method tests press real keys for about ten seconds:"
                        + " leave the keyboard and the mouse alone");
            } else if (MAC && step.contains(INPUT_METHOD)) {
                System.out.println("LikeCi: the input method tests type Japanese in Eclipse's test window for under a"
                        + " minute, with the Mac's input source switched to it: leave the keyboard and the mouse alone");
            }
            failed.addAll(runTogether(root, step, nvim, options.clipboard()));
        }
        printSkips(root, started);
        if (!runsClipboardTests(options.clipboard())) {
            System.out.println("LikeCi: the tests that use this computer's clipboard did not run (--clipboard adds them)");
        }
        if (!options.ciOnly() && noInputMethod.isPresent()) {
            System.out.println("LikeCi: the input method tests did not run: " + noInputMethod.get());
        }
        if (!failed.isEmpty()) {
            fail("failed: " + String.join("; ", failed));
        }
        System.out.println("LikeCi: everything passed.");
    }

    /**
     * Runs {@link #TEXT_STACK} with {@code bash}, as the build job's step does (its workflow's default
     * shell); its exit status. Only where {@code fc-match} and {@code dpkg-query} are (Debian,
     * Ubuntu): elsewhere the list would compare with nothing on the runner.
     */
    private static int printTextStack() throws Exception {
        if (!onPath("fc-match") || !onPath("dpkg-query")) {
            System.err.println("LikeCi: --text-stack needs fc-match and dpkg-query (Debian or Ubuntu, as CI's runner)");
            return 2;
        }
        System.out.println("LikeCi: " + TEXT_STACK);
        return new ProcessBuilder("bash", "-c", TEXT_STACK).inheritIO().start().waitFor();
    }

    /**
     * Runs {@link #SHELLCHECK} with {@code bash}, as the build job does (the same line, its globs
     * expanded the same way), if shellcheck is installed (CI has it); its exit status. Not on
     * Windows: the scripts do not run there, and the {@code bash} Windows finds first can be WSL's
     * ({@code common/Shell.bash} says why), without shellcheck or a distribution.
     */
    private static int lint(Path root) throws Exception {
        if (WINDOWS) {
            return 0;
        }
        if (!onPath("shellcheck")) {
            System.out.println("LikeCi: no shellcheck here, so the shell scripts are not linted (CI lints them)");
            return 0;
        }
        System.out.println("LikeCi: " + SHELLCHECK);
        return new ProcessBuilder("bash", "-c", SHELLCHECK).directory(root.toFile()).inheritIO().start().waitFor();
    }

    /**
     * Runs {@link #PLUGINS}; its exit status, except that the status of a Java too old for that
     * tool (2, with the tool's own message) counts as done: the plug-ins are then not there, and
     * their tests are skipped, as without a network.
     */
    private static int fetchPlugins(Path root) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of(PLUGINS.substring("java ".length()).split(" ")));
        System.out.println("LikeCi: " + PLUGINS);
        int status = new ProcessBuilder(command).directory(root.toFile()).inheritIO().start().waitFor();
        return status == 2 ? 0 : status;
    }

    /** Runs {@link #INSTALL}; the program's path it prints. */
    private static String installNeovim(Path folder) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of(INSTALL.substring("java ".length()).split(" ")));
        command.add(folder.toString());
        Process p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String out = new String(p.getInputStream().readAllBytes()).strip();
        if (p.waitFor() != 0 || out.isEmpty()) {
            fail("the Neovim install failed");
        }
        return out.lines().reduce((a, b) -> b).orElseThrow(); // the last line: the program's path
    }

    /**
     * Whether the Maven run with {@code arguments} goes through {@link #INPUT_METHOD_SESSION} on the
     * system {@code osName} (as in {@code os.name}): {@link #INPUT_METHOD}, and only on Linux, whose
     * programs the script needs. Windows and macOS have their input method on the desktop, so there the
     * same run starts as every other one does.
     */
    public static boolean inSession(String osName, String arguments) {
        return osName.startsWith("Linux") && arguments.equals(INPUT_METHOD);
    }

    /**
     * Why the input method tests cannot run here, or nothing when they can: on Linux the script's own
     * list of what is missing (its error output is not the answer, so it goes to the user). On Windows and
     * macOS they always run: without a Japanese input method they skip themselves, which the list of skips
     * shows, since only the test asks the system.
     */
    private static Optional<String> noInputMethodSession(Path root) throws Exception {
        if (!inSession(System.getProperty("os.name"), INPUT_METHOD)) {
            return Optional.empty();
        }
        Process p = new ProcessBuilder("bash", INPUT_METHOD_SESSION, "--check").directory(root.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String out = new String(p.getInputStream().readAllBytes()).strip();
        return p.waitFor() == 0 ? Optional.empty() : Optional.of(out.isEmpty() ? INPUT_METHOD_SESSION + " --check failed" : out);
    }

    /**
     * Runs {@code step}'s Maven runs at the same time; those that failed. The first one's output
     * comes as it runs, as for a single run. Each other one's goes to a file and is printed whole
     * once it has ended and the first one too: two outputs mixed line by line could not be read, and
     * a failure's stack trace would be torn apart.
     */
    private static List<String> runTogether(Path root, List<String> step, String nvim, boolean clipboard) throws Exception {
        List<Process> processes = new ArrayList<>();
        List<Path> logs = new ArrayList<>();
        for (int i = 1; i < step.size(); i++) {
            Path log = root.resolve(LIKE_CI).resolve("beside-" + i + ".log");
            System.out.println("LikeCi: at the same time, its output in " + root.relativize(log) + " and here at the end:");
            processes.add(start(root, step.get(i), nvim, clipboard, ProcessBuilder.Redirect.to(log.toFile())));
            logs.add(log);
        }
        List<String> failed = new ArrayList<>();
        if (run(root, step.get(0), nvim, clipboard) != 0) {
            failed.add(step.get(0));
        }
        for (int i = 0; i < processes.size(); i++) {
            int status = processes.get(i).waitFor();
            System.out.println("LikeCi: the output of " + step.get(i + 1));
            Files.copy(logs.get(i), System.out);
            System.out.flush();
            if (status != 0) {
                failed.add(step.get(i + 1));
            }
        }
        return failed;
    }

    /** Runs the Maven wrapper with {@code arguments} and {@code -Dnvim.path}, its output shown here; its exit status. */
    private static int run(Path root, String arguments, String nvim, boolean clipboard) throws Exception {
        return start(root, arguments, nvim, clipboard, ProcessBuilder.Redirect.INHERIT).waitFor();
    }

    /** Starts the Maven wrapper with {@code arguments} and {@code -Dnvim.path}, its output and errors going to {@code output}. */
    private static Process start(Path root, String arguments, String nvim, boolean clipboard, ProcessBuilder.Redirect output) throws IOException {
        List<String> command = new ArrayList<>();
        // The unit module's own runs, the download test and clean open no window and need no display.
        boolean ui = arguments.equals(UI) || arguments.equals(BEFORE_PUSH) || arguments.equals(BEFORE_PUSH_BUT_UNIT);
        if (WINDOWS) {
            // .\ as in a shell: cmd does not look in the current folder when
            // NoDefaultCurrentDirectoryInExePath is set, as some shells and tools set it (Claude
            // Code's does). Not root.resolve("mvnw.cmd"): cmd would quote it once the path has a space.
            command.addAll(List.of("cmd", "/c", ".\\mvnw.cmd"));
        } else {
            if (inSession(System.getProperty("os.name"), arguments)) {
                command.addAll(List.of("bash", INPUT_METHOD_SESSION)); // with a virtual screen of its own
            }
            // As the Linux build job: the UI tests (and -PbeforePush, which has them) under xvfb-run.
            if (ui && onVirtualScreen()) {
                command.addAll(List.of("xvfb-run", "-a", "-s", SCREEN));
                // On a Wayland desktop GTK would otherwise take the desktop's screen, and its clipboard.
                command.addAll(List.of("env", "GDK_BACKEND=x11"));
            } else if (ui && System.getProperty("os.name").startsWith("Linux")) {
                System.err.println("LikeCi: no xvfb-run, so the UI tests use this desktop (CI uses xvfb-run)");
            }
            command.add("./mvnw");
        }
        command.addAll(List.of(arguments.split(" ")));
        if (ui && runsClipboardTests(clipboard)) {
            command.add(CLIPBOARD);
        }
        command.add("-Dnvim.path=" + nvim);
        System.out.println("LikeCi: " + String.join(" ", command));
        return new ProcessBuilder(command).directory(root.toFile()).inheritIO().redirectErrorStream(true)
                .redirectOutput(output).start();
    }

    /** Whether the UI tests run under {@code xvfb-run}: on Linux, where it is installed. */
    private static boolean onVirtualScreen() {
        return System.getProperty("os.name").startsWith("Linux") && onPath("xvfb-run");
    }

    /** Whether {@link #CLIPBOARD} is passed: asked for, or where the clipboard is the tests' own. */
    private static boolean runsClipboardTests(boolean asked) {
        return asked || onVirtualScreen();
    }

    /**
     * Whether {@code program} is on {@code PATH}, as the shell would find it: on Windows also with
     * each of {@code PATHEXT}'s extensions ({@code shellcheck} is {@code shellcheck.exe} there).
     * {@code releng/tools/common/Shell.java} has a copy (this file runs alone, on Java 21, and
     * cannot use it); a fix to one belongs in both.
     */
    private static boolean onPath(String program) {
        List<String> names = new ArrayList<>(List.of(program));
        if (WINDOWS) {
            for (String ext : env("PATHEXT", ".COM;.EXE;.BAT;.CMD").split(";")) {
                if (!ext.isBlank()) {
                    names.add(program + ext.toLowerCase(Locale.ROOT));
                }
            }
        }
        for (String dir : env("PATH", "").split(File.pathSeparator)) {
            for (String name : names) {
                if (!dir.isEmpty() && Files.isRegularFile(Path.of(dir, name)) && Files.isExecutable(Path.of(dir, name))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The environment variable {@code name}, or {@code orElse} when it is not set; a copy of
     * {@code Shell.env}. By name, never from the map {@code System.getenv()} returns: Windows
     * usually spells the search path {@code Path}, which {@code System.getenv("PATH")} finds and
     * the map's {@code get("PATH")} does not.
     */
    private static String env(String name, String orElse) {
        String value = System.getenv(name);
        return value == null ? orElse : value;
    }

    private static final Pattern SUITE =Pattern.compile("<testsuite\\b[^>]*\\btests=\"(\\d+)\"[^>]*\\bskipped=\"(\\d+)\"");
    private static final Pattern SKIPPED = Pattern.compile("<testcase\\b[^>]*\\bname=\"([^\"]*)\"[^>]*\\bclassname=\"([^\"]*)\"[^>]*>\\s*<skipped");

    /**
     * One line per test module: tests run and skipped, and the skipped tests' names (at most 20).
     * Only reports written by this run: a module's folder keeps those of earlier runs (another test
     * group, a class since renamed) until {@code clean}.
     */
    private static void printSkips(Path root, long started) throws IOException {
        for (String module : List.of("tests/unit", "tests/text", "tests/swt", "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests")) {
            Path reports = root.resolve(module).resolve("target/surefire-reports");
            if (!Files.isDirectory(reports)) {
                continue;
            }
            int tests = 0;
            List<String> skipped = new ArrayList<>();
            try (Stream<Path> files = Files.list(reports)) {
                for (Path report : files.filter(f -> f.getFileName().toString().matches("TEST-.*\\.xml"))
                        .filter(f -> f.toFile().lastModified() >= started).toList()) {
                    String xml = Files.readString(report);
                    Matcher suite = SUITE.matcher(xml);
                    if (suite.find()) {
                        tests += Integer.parseInt(suite.group(1));
                    }
                    Matcher skip = SKIPPED.matcher(xml);
                    while (skip.find()) {
                        String className = skip.group(2);
                        skipped.add(className.substring(className.lastIndexOf('.') + 1) + "." + skip.group(1));
                    }
                }
            }
            System.out.println("LikeCi: " + module + ": " + tests + " tests, " + skipped.size() + " skipped"
                    + (skipped.isEmpty() ? "" : ": " + String.join(", ", skipped.subList(0, Math.min(20, skipped.size())))
                            + (skipped.size() > 20 ? ", ..." : "")));
        }
    }

    private static void fail(String message) {
        System.err.println("LikeCi: " + message);
        System.exit(1);
    }
}
