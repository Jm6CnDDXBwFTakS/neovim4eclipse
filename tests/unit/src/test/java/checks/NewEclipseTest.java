// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link NewEclipse}, the {@code new} launch of {@code ManualChecks.java} (card {@code mp-setup}):
 * which package it refuses, what {@code --proxy} writes, and that the copy, never the package,
 * gets it. Example of a package here: a folder with {@code eclipse.ini} and {@code plugins/}, as
 * {@code common/EclipseCopy.isEclipse} wants.
 */
class NewEclipseTest {

    /** A package as unpacked: {@code eclipse.ini}, a program, a bundle, its configuration. */
    private static Path packageAt(Path folder) throws IOException {
        Files.createDirectories(folder.resolve("plugins"));
        Files.createDirectories(folder.resolve("configuration"));
        Files.writeString(folder.resolve("eclipse.ini"), "-vmargs\n");
        Files.writeString(folder.resolve("eclipse"), "#!/bin/sh\n");
        Files.writeString(folder.resolve("plugins/org.eclipse.swt_3.130.jar"), "swt");
        Files.writeString(folder.resolve("configuration/config.ini"), "osgi.bundles=x\n");
        return folder;
    }

    @Test
    void aNewPackageOutsideTheRootIsTaken(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        assertTrue(NewEclipse.refusal(eclipse, dir.resolve("n4e-checks")).isEmpty());
    }

    @Test
    void aFolderThatIsNoEclipseIsRefused(@TempDir Path dir) throws IOException {
        Path bin = Files.createDirectories(dir.resolve("usr/bin"));
        assertTrue(NewEclipse.refusal(bin, dir.resolve("n4e-checks")).orElseThrow().contains("not an Eclipse"));
    }

    /** A package under the root could be among what a launch empties, or be copied into itself. */
    @Test
    void aPackageUnderTheRootIsRefused(@TempDir Path dir) throws IOException {
        Path root = dir.resolve("n4e-checks");
        for (String folder : List.of("mp-eclipse/eclipse", "eclipse/copy", "downloads/eclipse")) {
            Path eclipse = packageAt(root.resolve(folder));
            assertTrue(NewEclipse.refusal(eclipse, root).orElseThrow().contains("inside"), folder);
        }
    }

    /** A root inside the package: setup would write into it, and the copy would copy itself. */
    @Test
    void aRootInsideThePackageIsRefused(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        assertTrue(NewEclipse.refusal(eclipse, eclipse.resolve("checks")).orElseThrow().contains("inside the package"));
        assertTrue(NewEclipse.refusal(eclipse, eclipse).isPresent(), "the package itself as the root");
    }

    /** A root that does not exist yet still compares by its real path: its nearest folder's, with the rest. */
    @Test
    void aMissingRootIsComparedByItsNearestFoldersRealPath(@TempDir Path dir) throws IOException {
        Path real = Files.createDirectories(dir.resolve("real"));
        Path link = dir.resolve("link");
        try {
            Files.createSymbolicLink(link, real);
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here (Windows without the right): " + e);
        }
        assertEquals(real.toRealPath().resolve("n4e-checks/x"), NewEclipse.realPath(link.resolve("n4e-checks/x")));
        assertFalse(Files.exists(real.resolve("n4e-checks")), "nothing made");
    }

    /** A folder a launch empties that is a link would be removed as a link and its target written into. */
    @Test
    void aLinkedFolderUnderTheRootIsRefused(@TempDir Path dir) throws IOException {
        Path plain = Files.createDirectories(dir.resolve("ws-mp"));
        assertTrue(NewEclipse.folderRefusal(plain).isEmpty());
        assertTrue(NewEclipse.folderRefusal(dir.resolve("missing")).isEmpty(), "made by the launch");
        Path link = dir.resolve("mp-eclipse");
        try {
            Files.createSymbolicLink(link, Files.createDirectories(dir.resolve("Downloads")));
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here (Windows without the right): " + e);
        }
        assertTrue(NewEclipse.folderRefusal(link).orElseThrow().contains("symbolic link"));
    }

    /** The copy's program stands where the package's does: a plain folder, a macOS app, Windows' eclipse.exe. */
    @Test
    void theProgramInTheCopyStandsWhereItStoodInThePackage() {
        Path copies = Path.of("root", "mp-eclipse");
        assertEquals(copies.resolve("eclipse/eclipse"), NewEclipse.programInCopy(Path.of("dl", "eclipse"),
                Path.of("dl", "eclipse", "eclipse"), copies.resolve("eclipse")));
        assertEquals(copies.resolve("Eclipse.app/Contents/MacOS/eclipse"), NewEclipse.programInCopy(Path.of("Apps", "Eclipse.app"),
                Path.of("Apps", "Eclipse.app", "Contents", "MacOS", "eclipse"), copies.resolve("Eclipse.app")));
        assertEquals(copies.resolve("eclipse/eclipse.exe"), NewEclipse.programInCopy(Path.of("dl", "eclipse"),
                Path.of("dl", "eclipse", "eclipse.exe"), copies.resolve("eclipse")));
    }

    /** Everything refused before anything is emptied; the workspace asked again after the question; p2 before the start. */
    @Test
    void aLaunchRefusesBeforeItEmptiesAndAsksP2BeforeItStarts() {
        List<NewEclipse.Step> steps = NewEclipse.STEPS;
        assertEquals(NewEclipse.Step.REFUSE, steps.get(0));
        assertTrue(steps.indexOf(NewEclipse.Step.WORKSPACE_FREE) < steps.indexOf(NewEclipse.Step.ASK_TO_EMPTY));
        assertTrue(steps.indexOf(NewEclipse.Step.ASK_TO_EMPTY) < steps.indexOf(NewEclipse.Step.WORKSPACE_STILL_FREE));
        assertEquals(steps.indexOf(NewEclipse.Step.WORKSPACE_STILL_FREE) + 1, steps.indexOf(NewEclipse.Step.EMPTY));
        assertTrue(steps.indexOf(NewEclipse.Step.COPY) < steps.indexOf(NewEclipse.Step.NOT_INSTALLED_IN_COPY));
        assertEquals(NewEclipse.Step.START, steps.get(steps.size() - 1));
        assertEquals(List.of(NewEclipse.Step.values()), steps, "each step once");
    }

    /** A link in the package that leads out of it is copied as what it holds: --proxy does not write through it. */
    @Test
    void theProxyIsNotWrittenThroughALinkOutOfTheCopy(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        Path elsewhere = Files.createDirectories(dir.resolve("etc/eclipse-settings"));
        try {
            Files.createSymbolicLink(eclipse.resolve("configuration/.settings"), elsewhere);
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here (Windows without the right): " + e);
        }
        Path copies = Files.createDirectories(dir.resolve("n4e-checks/mp-eclipse"));
        Path copy = NewEclipse.copy(eclipse, copies, true);
        assertFalse(Files.isSymbolicLink(copy.resolve("configuration/.settings")), "copied, not linked");
        assertTrue(Files.exists(copy.resolve(NewEclipse.NET_PREFERENCES)));
        assertFalse(Files.exists(elsewhere.resolve("org.eclipse.core.net.prefs")), "nothing written outside the copy");
    }

    /** Your own Eclipse, or a package already used for the card, has the plug-in: not a new one. */
    @Test
    void aPackageWithThePlugInIsRefused(@TempDir Path dir) throws IOException {
        Path root = dir.resolve("n4e-checks");
        for (String part : List.of("plugins/io.github.jm6cnddxbwftaks.neovim4eclipse_0.3.7.jar",
                "features/io.github.jm6cnddxbwftaks.neovim4eclipse.feature_0.3.7",
                "dropins/io.github.jm6cnddxbwftaks.neovim4eclipse_0.3.2.jar")) {
            Path eclipse = packageAt(dir.resolve("e" + part.hashCode()));
            Files.createDirectories(eclipse.resolve(part).getParent());
            Files.writeString(eclipse.resolve(part), "");
            assertTrue(NewEclipse.refusal(eclipse, root).orElseThrow().contains("has the plug-in"), part);
        }
    }

    /** A macOS app keeps eclipse.ini and plugins/ in Contents/Eclipse: the plug-in is looked for there. */
    @Test
    void aMacAppIsLookedIntoWhereItKeepsItsBundles(@TempDir Path dir) throws IOException {
        Path app = dir.resolve("Eclipse.app");
        Path inner = packageAt(app.resolve("Contents/Eclipse"));
        assertTrue(NewEclipse.refusal(app, dir.resolve("n4e-checks")).isEmpty());
        Files.writeString(inner.resolve("plugins/io.github.jm6cnddxbwftaks.neovim4eclipse_0.3.7.jar"), "");
        assertTrue(NewEclipse.refusal(app, dir.resolve("n4e-checks")).isPresent());
    }

    /** Manual, both protocols through the loopback proxy, as the probe showed p2 reads them. */
    @Test
    void theProxyPreferencesAreManualThroughTheLoopbackProxy() throws IOException {
        Properties p = new Properties();
        p.load(new java.io.StringReader(NewEclipse.proxyPreferences(3128)));
        assertEquals("true", p.getProperty("proxiesEnabled"));
        assertEquals("false", p.getProperty("systemProxiesEnabled"));
        for (String type : List.of("HTTP", "HTTPS")) {
            assertEquals("127.0.0.1", p.getProperty("proxyData/" + type + "/host"), type);
            assertEquals("3128", p.getProperty("proxyData/" + type + "/port"), type);
        }
    }

    /** {@code --proxy} writes into the copy alone; the package keeps no trace of the run. */
    @Test
    void theCopyGetsTheProxyAndThePackageStaysAsItWas(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        Path copies = Files.createDirectories(dir.resolve("n4e-checks/mp-eclipse"));
        Path copy = NewEclipse.copy(eclipse, copies, true);
        assertEquals(copies.resolve("eclipse"), copy);
        assertTrue(Files.readString(copy.resolve(NewEclipse.NET_PREFERENCES)).contains("proxyData/HTTPS/port=3128"));
        assertFalse(Files.exists(eclipse.resolve(NewEclipse.NET_PREFERENCES)), "the package has no proxy");
        assertEquals("swt", Files.readString(copy.resolve("plugins/org.eclipse.swt_3.130.jar")));
        Path direct = NewEclipse.copy(eclipse, Files.createDirectories(dir.resolve("other")), false);
        assertFalse(Files.exists(direct.resolve(NewEclipse.NET_PREFERENCES)), "no --proxy, no preferences");
    }

    /** The page's launch line for a new launch says that it needs --eclipse. */
    @Test
    void theLaunchLineOfANewCardNamesTheEclipse() {
        String checklist = """
                ## Marketplace

                ### `mp-one` From the Marketplace

                - **On:** linux
                - **Launch:** new
                - **Areas:** always

                **Expect:** works.
                """;
        String json = ManualChecksTool.json(ManualChecksTool.parse(checklist));
        assertTrue(json.contains("ManualChecks.java launch mp-one --eclipse &lt;the new Eclipse&#39;s program&gt;</pre>"), json);
    }
}
