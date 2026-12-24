// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ProxySelector;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;

/**
 * <i>Get Neovim</i>'s download from end to end, with GitHub: the pinned release's archive for this
 * machine ({@code neovim-downloads.properties}), downloaded and installed by the plug-in's own code
 * ({@link NeovimDownload}, {@link NeovimInstaller}), then run. Each part is tested apart without a
 * network (a local server in {@code NeovimDownloadTest}, a proxy in {@code NeovimDownloadProxyTest},
 * archives of the tests' own in {@code NeovimInstallerTest}); this is the one test that meets the
 * real things together: GitHub's redirect to its asset host, the real archive's size, SHA-256 and
 * file tree, and a Neovim that starts and says the pinned version.
 * <p>
 * Tagged {@code network}: it downloads a whole Neovim release (the size the data file gives), so
 * it runs only with {@code -Pnetwork} ({@code LikeCi --download}, which a release runs once on each
 * platform), never in CI or with {@code -PbeforePush}: those run often, and the answer changes only with
 * the pinned release or the plug-in's download code. It
 * downloads nothing the build has not pinned: the installer refuses an archive whose SHA-256 or file
 * tree is not the one in the data file, before anything from it runs. It uses Java's default
 * {@link ProxySelector}, not Eclipse's settings: through a proxy, set
 * {@code JAVA_TOOL_OPTIONS='-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>'}, which reaches the
 * test's JVM (Surefire starts one of its own, which Maven's {@code -D} does not reach).
 * <p>
 * It stands in for the download half of the manual check {@code gn-download}, so that a new Neovim
 * release (a changed data file) needs no person on three platforms; the card keeps the dialog's
 * part. On macOS it also checks what card {@code gn-gatekeeper} checks by hand: the program has no
 * {@code com.apple.quarantine} mark, which Gatekeeper would ask about. A test JVM is not Eclipse's
 * app, which may set that mark on what it writes, so the card stays for Eclipse itself.
 */
@Tag("network")
class NeovimDownloadLiveTest {

    @TempDir
    Path folder;

    @Test
    void thePinnedReleaseDownloadsInstallsAndRuns() throws Exception {
        NeovimRelease release = NeovimRelease.bundled();
        Optional<NeovimPlatform> platform = ProcessorProbe.await();
        // Fails rather than skips: this test runs only when asked for (LikeCi --download), and a
        // skip there would pass a release whose download was never tried.
        assertTrue(platform.isPresent(), "no Neovim release archive for this platform (" + System.getProperty("os.name")
                + " " + System.getProperty("os.arch") + "): Get Neovim cannot be tested here");
        NeovimRelease.Archive archive = release.forPlatform(platform.get()).orElseThrow();

        Path downloaded = NeovimDownload.download(archive, NeovimDownload.client(ProxySelector.getDefault(), null),
                folder, InstallProgress.NONE);
        NeovimInstaller.Result result;
        try {
            assertEquals(archive.size(), Files.size(downloaded), "the whole archive");
            result = NeovimInstaller.install(downloaded, release, platform.get(), folder,
                    NeovimInstaller.SwapGate.FREE, InstalledVersions::of, InstallProgress.NONE);
        } finally {
            NeovimDownload.deleteQuietly(downloaded);
        }

        assertEquals(NeovimInstaller.Outcome.INSTALLED, result.outcome());
        assertEquals(archive.sha256(), result.sha256(), "the pinned archive, checked");
        assertEquals(release.version(), InstalledVersions.of(result.program()), "the program runs and is the pinned release");
        if (PlatformUtil.isMac()) {
            assertNotQuarantined(result.program());
        }
    }

    /**
     * {@code /usr/bin/xattr <program>} lists the names of the program's extended attributes and
     * exits 0; the quarantine mark is {@code com.apple.quarantine}. A failed {@code xattr} (non-zero)
     * fails the test, rather than passing for "no mark". By its full path, as {@code ProcessorProbe}
     * runs the system's programs: not whatever a {@code PATH} finds first.
     */
    private static void assertNotQuarantined(Path program) throws Exception {
        Process xattr = new ProcessBuilder("/usr/bin/xattr", program.toString()).redirectErrorStream(true).start();
        String output = new String(xattr.getInputStream().readAllBytes()); // until xattr closes its output
        assertTrue(xattr.waitFor(TestWait.millis(), TimeUnit.MILLISECONDS), "xattr ended");
        assertEquals(0, xattr.exitValue(), "xattr " + program + ": " + output);
        assertFalse(output.contains("com.apple.quarantine"), "no quarantine mark on " + program + ": " + output);
    }
}
