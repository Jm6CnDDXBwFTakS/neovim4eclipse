// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.testing;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Links on disk for tests, the same in every test module (it lives in the UI test fragment's {@code shared/}
 * folder, as {@link TestWait} does).
 *
 * <p>Windows makes a symbolic link only with Developer Mode or admin rights. A <em>junction</em> (a link to a
 * folder, {@code mklink /J}) needs neither, and Java has no API for one, so {@link #junction} runs Windows' own
 * {@code cmd}. Java does not count a junction as a symbolic link: {@code Files.isSymbolicLink} is false, and a
 * junction to a missing folder is "there" only with {@code NOFOLLOW_LINKS}.
 *
 * <p>Why the paths go to {@code cmd} in environment variables: {@code cmd} reads its command line itself, and
 * a path in it with {@code &}, {@code ^} or {@code %NAME%} (an account name may hold an {@code &}, and the temp
 * folder is under it) would be taken for a command or a variable. The command line here is fixed text; the two
 * paths are its variables, which {@code cmd} puts in once ({@code %} in a path is not expanded again), inside
 * quotes, where {@code &}, {@code ^} and the like are plain text (a Windows file name cannot hold a {@code "}).
 * {@code /v:off} keeps {@code !} plain where a machine turns on delayed expansion, {@code /d} skips the AutoRun
 * commands a machine may set for {@code cmd}, and {@code cmd} is Windows' own, by its full path, never one found
 * in the current folder.
 */
public final class TestLinks {

    private TestLinks() {
    }

    /** Whether this is Windows, where junctions exist. */
    public static boolean windows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    /**
     * A link at {@code link} to {@code target}: a symbolic link, else on Windows a junction (so {@code target} is a
     * folder, or missing). Whether either was made: {@code false} only off Windows where a symbolic link may not
     * be made, for an {@code assumeTrue}. Example: {@code assumeTrue(TestLinks.link(via, real), "no links here")}.
     *
     * @throws IOException if a junction was tried and failed, with what {@code mklink} said
     */
    public static boolean link(Path link, Path target) throws IOException, InterruptedException {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            if (!windows()) {
                return false;
            }
        }
        junction(link, target);
        return true;
    }

    /**
     * A Windows junction at {@code link} to the folder {@code target}, which may be missing. Example:
     * {@code junction(dir.resolve("dangling.txt"), dir.resolve("gone"))}. Waits for {@code mklink} at most
     * {@link TestWait#millis()}.
     *
     * @throws IllegalStateException off Windows
     * @throws IOException if {@code mklink} failed or did not finish, with what it said
     */
    public static void junction(Path link, Path target) throws IOException, InterruptedException {
        if (!windows()) {
            throw new IllegalStateException("junctions are Windows'");
        }
        Path cmd = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "System32", "cmd.exe");
        ProcessBuilder builder = new ProcessBuilder(cmd.toString(), "/d", "/v:off", "/c", "mklink /J \"%N4E_LINK%\" \"%N4E_TARGET%\"")
                .redirectErrorStream(true);
        builder.environment().put("N4E_LINK", link.toAbsolutePath().toString());
        builder.environment().put("N4E_TARGET", target.toAbsolutePath().toString()); // mklink /J wants a full path
        Process mklink = builder.start();
        if (!mklink.waitFor(TestWait.millis(), TimeUnit.MILLISECONDS)) {
            mklink.destroyForcibly();
            throw new IOException("mklink /J did not finish within " + TestWait.millis() + " ms: " + link);
        }
        String said = new String(mklink.getInputStream().readAllBytes(), Charset.defaultCharset()).trim();
        if (mklink.exitValue() != 0 || !Files.exists(link, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("mklink /J " + link + " " + target + " failed (" + mklink.exitValue() + "): " + said);
        }
    }
}
