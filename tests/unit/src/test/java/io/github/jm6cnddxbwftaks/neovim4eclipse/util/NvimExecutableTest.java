// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which Neovim a preference value names: the verified dedicated Neovim for a blank value, or the one
 * program an absolute path names; nothing is searched (NvimExecutable's class comment says why).
 */
class NvimExecutableTest {

    /** Stands in for {@code nvim --version}: every program runs as Neovim 0.12.6. */
    private static final Function<Path, NeovimVersion> RUNS = p -> new NeovimVersion(0, 12, 6);
    private static final Predicate<Path> ALL_VERIFIED = home -> true;
    private static final Predicate<Path> NONE_VERIFIED = home -> false;

    @TempDir
    Path tmp;

    private NvimExecutable.Resolved find(String configured, List<Path> homes, Predicate<Path> verified) {
        return NvimExecutable.find(configured, false, homes, verified, RUNS);
    }

    /** An install in {@code tmp/name}: bin/nvim and the runtime folder, as PluginNeovim.isInstall wants. */
    private Path install(String name) throws IOException {
        Path home = tmp.resolve(name);
        Files.createDirectories(home.resolve("bin"));
        Files.createFile(home.resolve("bin/nvim"));
        Files.createDirectories(home.resolve("share/nvim/runtime"));
        return home;
    }

    private Path file(String relative) throws IOException {
        Path f = tmp.resolve(relative);
        Files.createDirectories(f.getParent());
        return Files.createFile(f).toAbsolutePath();
    }

    // ---- blank: the dedicated Neovim, only if verified ----

    @Test
    void blankUsesTheVerifiedDedicatedNeovim() throws IOException {
        Path la = install("la");
        NvimExecutable.Resolved r = find("", List.of(la), ALL_VERIFIED);
        assertEquals(NvimExecutable.Kind.DEDICATED, r.kind());
        assertEquals(la.resolve("bin/nvim").toAbsolutePath().toString(), r.command());
        assertTrue(r.startable());
    }

    /**
     * The option naming the dedicated Neovim's own program is that install: the dedicated Neovim,
     * checked like it, and not run unchecked when its check fails.
     */
    @Test
    void theDedicatedProgramNamedByTheOptionIsTheDedicatedNeovim() throws IOException {
        Path la = install("la");
        String own = la.resolve("bin/nvim").toAbsolutePath().toString();
        assertEquals(NvimExecutable.Kind.DEDICATED, find(own, List.of(la), ALL_VERIFIED).kind());
        assertEquals(NvimExecutable.Kind.NO_DEDICATED, find(own, List.of(la), NONE_VERIFIED).kind(),
                "a copy that fails the check is not run as a program of the user's");
        assertEquals(NvimExecutable.Kind.PROGRAM, find(file("elsewhere/bin/nvim").toString(), List.of(la),
                ALL_VERIFIED).kind(), "any other program is still the user's own");
    }

    /**
     * A name the file system cannot hold is a missing program, not an exception: on Windows
     * {@code <}, {@code >} and the like, here a NUL byte, which every system refuses in a path.
     */
    @Test
    void aNameTheFileSystemCannotHoldIsMissing() throws IOException {
        Path la = install("la");
        // Under the temporary folder, so it is absolute on every system (on Windows "/no/..." has no
        // drive and would be NOT_ABSOLUTE before the path is ever made).
        String bad = tmp.toAbsolutePath() + File.separator + "<a>such\0</a>" + File.separator + "nvim";
        assertEquals(NvimExecutable.Kind.MISSING, find(bad, List.of(la), ALL_VERIFIED).kind());
        assertEquals(null, NvimExecutable.locate(bad), "Get Neovim's done note asks this too: no exception");
    }

    /** Naming the second processor's install runs that one, not the first verified home. */
    @Test
    void theNamedDedicatedInstallIsTheOneThatRuns() throws IOException {
        Path ma = install("ma");
        Path mx = install("mx");
        String x86 = mx.resolve("bin/nvim").toAbsolutePath().toString();
        NvimExecutable.Resolved r = find(x86, List.of(ma, mx), ALL_VERIFIED);
        assertEquals(NvimExecutable.Kind.DEDICATED, r.kind());
        assertEquals(x86, r.command());
        assertEquals(NvimExecutable.Kind.NO_DEDICATED, find(x86, List.of(ma, mx), home -> home.equals(ma)).kind(),
                "mx fails its check: not run, though ma passes");
    }

    /** An older plug-in's Neovim, a damaged copy or a changed file: never run, not even --version. */
    @Test
    void anUnverifiedDedicatedNeovimIsNotRunAtAll() throws IOException {
        Path la = install("la");
        List<Path> asked = new ArrayList<>();
        NvimExecutable.Resolved r = NvimExecutable.find(null, false, List.of(la), NONE_VERIFIED, p -> {
            asked.add(p);
            return new NeovimVersion(0, 12, 6);
        });
        assertEquals(NvimExecutable.Kind.NO_DEDICATED, r.kind());
        assertFalse(r.startable());
        assertEquals(List.of(), asked, "no --version of an unchecked program");
    }

    @Test
    void theFirstVerifiedHomeThatRunsHereWins() throws IOException {
        Path ma = install("ma");
        Path mx = install("mx");
        assertEquals(mx.resolve("bin/nvim").toAbsolutePath().toString(),
                find("  ", List.of(ma, mx), home -> home.equals(mx)).command(), "ma fails the check");
        NvimExecutable.Resolved r = NvimExecutable.find("", false, List.of(ma, mx), ALL_VERIFIED,
                p -> p.startsWith(ma) ? null : new NeovimVersion(0, 12, 6));
        assertEquals(mx.resolve("bin/nvim").toAbsolutePath().toString(), r.command(),
                "a verified install for another processor that cannot run here is passed over");
    }

    @Test
    void withoutADedicatedNeovimTheExpectedProgramIsNamed() {
        Path la = tmp.resolve("la");
        NvimExecutable.Resolved r = find("", List.of(la), NONE_VERIFIED); // no install: PluginNeovim.verified is false
        assertEquals(NvimExecutable.Kind.NO_DEDICATED, r.kind());
        assertEquals(la.resolve("bin/nvim").toAbsolutePath().toString(), r.command());
        assertEquals("nvim.exe", NvimExecutable.find(null, true, List.of(), ALL_VERIFIED, RUNS).command());
    }

    /** Nothing else counts for a blank value: not PATH, not the usual folders, not a nearby install. */
    @Test
    void blankLooksNowhereElse() throws IOException {
        install("opt/nvim-linux-arm64");
        assertEquals(NvimExecutable.Kind.NO_DEDICATED, find("", List.of(tmp.resolve("la")), NONE_VERIFIED).kind());
    }

    // ---- a value: exactly one program ----

    @Test
    void anAbsoluteProgramIsUsedAsItIsUnchecked() throws IOException {
        Path program = file("custom/bin/nvim");
        NvimExecutable.Resolved r = find(program.toString(), List.of(), NONE_VERIFIED);
        assertEquals(NvimExecutable.Kind.PROGRAM, r.kind());
        assertEquals(program.toString(), r.command());
        assertTrue(r.startable());
    }

    /** A folder was a search root until 0.2.1; now nothing below it runs, the program must be named. */
    @Test
    void aFolderIsRefusedAndNothingInsideItIsUsed() throws IOException {
        Path folder = install("nvim-linux-arm64");
        NvimExecutable.Resolved r = find(folder.toString(), List.of(), ALL_VERIFIED);
        assertEquals(NvimExecutable.Kind.FOLDER, r.kind());
        assertFalse(r.startable(), "not even its bin/nvim, though that is a whole verified install");
    }

    @Test
    void aMissingProgramIsReportedAsMissing() {
        String missing = tmp.resolve("no/such/nvim").toString();
        assertEquals(NvimExecutable.Kind.MISSING, find(missing, List.of(), ALL_VERIFIED).kind());
    }

    @Test
    void aCommandNameOrRelativePathIsRefused() {
        assertEquals(NvimExecutable.Kind.NOT_ABSOLUTE, find("nvim", List.of(), ALL_VERIFIED).kind());
        assertEquals(NvimExecutable.Kind.NOT_ABSOLUTE, find("bin/nvim", List.of(), ALL_VERIFIED).kind());
    }

    @Test
    void aLeadingTildeIsTheHomeFolder() {
        String home = System.getProperty("user.home");
        assertEquals(home + "/.local/share/neovim4eclipse-plugin/neovim", NvimExecutable.expandHome("~/.local/share/neovim4eclipse-plugin/neovim"));
        assertEquals(home, NvimExecutable.expandHome("~"));
        assertEquals("~user/x", NvimExecutable.expandHome("~user/x"), "only the current user's ~");
        assertEquals("/opt/~", NvimExecutable.expandHome("/opt/~"));
    }

    // ---- why a start is refused ----

    @Test
    void eachRefusalSaysWhatToDo() {
        String folder = tmp.toString();
        assertEquals(folder + " (from -Dneovim4eclipse.nvim) is a folder: name the Neovim program inside it, such as "
                + tmp.resolve("bin").resolve(NvimExecutable.defaultCommandName()),
                NvimExecutable.notFound(new NvimExecutable.Resolved(folder, NvimExecutable.Kind.FOLDER), folder)
                        .getMessage());
        assertEquals("No Neovim program at /no/nvim (from -Dneovim4eclipse.nvim)", NvimExecutable.notFound(
                new NvimExecutable.Resolved("/no/nvim", NvimExecutable.Kind.MISSING), " /no/nvim ").getMessage());
        assertEquals("-Dneovim4eclipse.nvim must name the absolute path of a Neovim program (a leading ~ is fine): "
                + "nvim", NvimExecutable
                .notFound(new NvimExecutable.Resolved("nvim", NvimExecutable.Kind.NOT_ABSOLUTE), "nvim").getMessage());
        assertTrue(NvimExecutable.notFound(new NvimExecutable.Resolved("/d/la/bin/nvim", NvimExecutable.Kind.NO_DEDICATED),
                "").getMessage().startsWith("The dedicated Neovim is missing, or its files differ from Neovim "));
    }

    // ---- the command line ----

    @Test
    void embedCommandAddsEmbedFlagAndGuardThenExtraArgs() throws IOException {
        String program = file("bin/nvim").toString();
        assertEquals(List.of(program, "--embed", "--cmd", NvimExecutable.startCommand(), "--clean"),
                NvimExecutable.embedCommand(program, List.of("--clean")));
    }

    /**
     * The guard variable first, as init.lua reads it, then each reader's "already loaded" variable, then the
     * autocommands that come before the user's. No double quote: Windows would lose it.
     */
    @Test
    void theStartCommandSetsTheGuardAndTurnsTheReadersOff() {
        assertFalse(NvimExecutable.startCommand().contains("\""));
        assertEquals("let g:neovim4eclipse=1 | let g:loaded_netrw=1 | let g:loaded_netrwPlugin=1"
                + " | let g:loaded_nvim_net_plugin=1 | let g:loaded_nvim_zip_plugin=1 | let g:loaded_zipPlugin=1"
                + " | let g:loaded_tarPlugin=1"
                + " | let g:loaded_nvim_dir_plugin=1 | " + NvimExecutable.FIRST_HOOKS,
                NvimExecutable.startCommand());
    }

    @Test
    void embedCommandSkipsNullAndBlankExtraArgs() throws IOException {
        String program = file("bin/nvim").toString();
        assertEquals(List.of(program, "--embed", "--cmd", NvimExecutable.startCommand()),
                NvimExecutable.embedCommand(program, null));
        assertEquals(List.of(program, "--embed", "--cmd", NvimExecutable.startCommand(), "-u"),
                NvimExecutable.embedCommand(program, java.util.Arrays.asList(null, " ", "-u")));
    }

    @Test
    void embedCommandRefusesWhatCannotStart() {
        assertThrows(NeovimNotFoundException.class, () -> NvimExecutable.embedCommand("nvim", null));
        assertThrows(NeovimNotFoundException.class, () -> NvimExecutable.embedCommand(tmp.toString(), null));
        assertThrows(NeovimNotFoundException.class,
                () -> NvimExecutable.embedCommand(tmp.resolve("missing").toString(), null));
    }

    /** Git Bash's SHELL would give Neovim on Windows bash with cmd.exe's flags; see prepareEnvironment. */
    @Test
    void shellIsDroppedOnWindowsOnly() {
        Map<String, String> windows = new HashMap<>(Map.of("SHELL", "/usr/bin/bash", "PATH", "C:\\bin"));
        NvimExecutable.prepareEnvironment(windows, true, false);
        assertEquals(Map.of("PATH", "C:\\bin"), windows);

        Map<String, String> linux = new HashMap<>(Map.of("SHELL", "/bin/zsh", "PATH", "/usr/bin"));
        NvimExecutable.prepareEnvironment(linux, false, false);
        assertEquals(Map.of("SHELL", "/bin/zsh", "PATH", "/usr/bin"), linux);

        // Windows ignores the case of the name, and Neovim takes 'shell' from Shell just the same.
        Map<String, String> otherCase = new HashMap<>(Map.of("Shell", "/usr/bin/bash", "Path", "C:\\bin"));
        NvimExecutable.prepareEnvironment(otherCase, true, false);
        assertEquals(Map.of("Path", "C:\\bin"), otherCase);
    }

    /**
     * An Eclipse started with {@code :!eclipse &} from a Neovim or a Vim has that one's folders in its
     * environment; the plug-in's own Neovim must not load them. A program the user named keeps
     * everything, and what users set on purpose stays for both.
     */
    @Test
    void theDedicatedNeovimGetsNothingAnotherVimSaysAboutItself() {
        Map<String, String> inherited = Map.of("VIM", "/usr/share/nvim", "VIMRUNTIME", "/usr/share/nvim/runtime",
                "MYVIMRC", "/home/you/.vimrc", "NVIM", "/run/nvim.1.0",
                "NVIM_APPNAME", "eclipse-nvim", "VIMINIT", "set nu", "NVIM_LOG_FILE", "/tmp/log");
        Map<String, String> dedicated = new HashMap<>(inherited);
        NvimExecutable.prepareEnvironment(dedicated, false, true);
        assertEquals(Map.of("NVIM_APPNAME", "eclipse-nvim", "VIMINIT", "set nu", "NVIM_LOG_FILE", "/tmp/log"), dedicated);

        Map<String, String> named = new HashMap<>(inherited);
        NvimExecutable.prepareEnvironment(named, false, false);
        assertEquals(inherited, named);
    }

    /** The same on the map a real child gets, which is a class of the JDK's own, not a HashMap. */
    @Test
    void shellIsDroppedFromARealChildsEnvironment() {
        boolean windows = PlatformUtil.isWindows();
        Map<String, String> env = new ProcessBuilder("nvim").environment();
        env.put("SHELL", "/usr/bin/bash");
        if (windows) {
            env.put("Shell", "/usr/bin/bash"); // the map keeps both spellings, and both would reach the child
        }
        NvimExecutable.prepareEnvironment(env, windows, false);
        assertEquals(!windows, env.keySet().stream().anyMatch(name -> name.equalsIgnoreCase("SHELL")), env.keySet().toString());
    }

    @Test
    void defaultCommandNameMatchesPlatform() {
        assertEquals(PlatformUtil.isWindows() ? "nvim.exe" : "nvim", NvimExecutable.defaultCommandName());
    }

    @Test
    void dedicatedFolderIsThePluginsNeovimFolder() {
        assertEquals(PluginFolders.dataHome().resolve("neovim4eclipse-plugin").resolve("neovim"),
                NvimExecutable.dedicatedFolder());
    }

    @Test
    void locateGivesAnExistingAbsoluteFileOnly() throws IOException {
        Path exe = file("path/nvim");
        assertEquals(exe, NvimExecutable.locate(exe.toString()));
        assertNull(NvimExecutable.locate("nvim"), "a command name is never looked up");
        assertNull(NvimExecutable.locate(tmp.resolve("missing").toString()));
        assertNull(NvimExecutable.locate(null));
    }
}
