// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
 * which Eclipse it refuses to copy, when the copy counts as a new user's Eclipse, what
 * {@code --proxy} writes, and that the copy, never your Eclipse, gets it. Example of an Eclipse
 * here: a folder with {@code eclipse.ini} and {@code plugins/}, as {@code common/EclipseCopy.isEclipse} wants.
 */
class NewEclipseTest {

    /** An Eclipse: {@code eclipse.ini}, a program, a bundle, its configuration. */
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
    void anEclipseOutsideTheRootIsTaken(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        assertTrue(NewEclipse.refusal(eclipse, dir.resolve("n4e-checks")).isEmpty());
    }

    @Test
    void aFolderThatIsNoEclipseIsRefused(@TempDir Path dir) throws IOException {
        Path bin = Files.createDirectories(dir.resolve("usr/bin"));
        assertTrue(NewEclipse.refusal(bin, dir.resolve("n4e-checks")).orElseThrow().contains("not an Eclipse"));
    }

    /** An Eclipse under the root could be among what a launch empties, or be copied into itself. */
    @Test
    void anEclipseUnderTheRootIsRefused(@TempDir Path dir) throws IOException {
        Path root = dir.resolve("n4e-checks");
        for (String folder : List.of("mp-eclipse/eclipse", "eclipse/copy", "downloads/eclipse")) {
            Path eclipse = packageAt(root.resolve(folder));
            assertTrue(NewEclipse.refusal(eclipse, root).orElseThrow().contains("inside"), folder);
        }
    }

    /** A root inside your Eclipse: the launch would write into it, and the copy would copy itself. */
    @Test
    void aRootInsideYourEclipseIsRefused(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        assertTrue(NewEclipse.refusal(eclipse, eclipse.resolve("checks")).orElseThrow().contains("never changes"));
        assertTrue(NewEclipse.refusal(eclipse, eclipse).isPresent(), "your Eclipse itself as the root");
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
    void aLinkedFolderUnderTheRootIsRefused(@TempDir Path temp) throws IOException {
        // folderRefusal expects a folder under the real root, as the launch passes it: on macOS the
        // temporary folder is under /var, a link to /private/var, and its own path would read as a link.
        Path dir = temp.toRealPath();
        Path plain = Files.createDirectories(dir.resolve("ws-mp"));
        assertTrue(NewEclipse.folderRefusal(plain).isEmpty());
        assertTrue(NewEclipse.folderRefusal(dir.resolve("missing")).isEmpty(), "made by the launch");
        assertTrue(NewEclipse.folderRefusal(Files.writeString(dir.resolve("xdg-mp"), "")).orElseThrow().contains("is a file"));
        Path link = dir.resolve("mp-eclipse");
        try {
            Files.createSymbolicLink(link, Files.createDirectories(dir.resolve("Downloads")));
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here (Windows without the right): " + e);
        }
        assertTrue(NewEclipse.folderRefusal(link).orElseThrow().contains("a link"));
    }

    /** The copy's program stands where yours does: a plain folder, a macOS app, Windows' eclipse.exe. */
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

    /** Everything refused before anything is emptied; the workspace asked again after the question; made new, then read, then started. */
    @Test
    void aLaunchRefusesBeforeItEmptiesAndChecksTheCopyBeforeItStarts() {
        List<NewEclipse.Step> steps = NewEclipse.STEPS;
        assertEquals(NewEclipse.Step.REFUSE, steps.get(0));
        assertTrue(steps.indexOf(NewEclipse.Step.WORKSPACE_FREE) < steps.indexOf(NewEclipse.Step.ASK_TO_EMPTY));
        assertTrue(steps.indexOf(NewEclipse.Step.ASK_TO_EMPTY) < steps.indexOf(NewEclipse.Step.WORKSPACE_STILL_FREE));
        assertEquals(steps.indexOf(NewEclipse.Step.WORKSPACE_STILL_FREE) + 1, steps.indexOf(NewEclipse.Step.EMPTY));
        assertEquals(List.of(NewEclipse.Step.COPY, NewEclipse.Step.MAKE_NEW, NewEclipse.Step.READY, NewEclipse.Step.START),
                steps.subList(steps.size() - 4, steps.size()));
        assertEquals(List.of(NewEclipse.Step.values()), steps, "each step once");
    }

    /** A link in your Eclipse that leads out of it is copied as what it holds: nothing written or deleted goes through it. */
    @Test
    void aLinkOutOfYourEclipseIsCopiedSoNothingReachesItsTarget(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        Path elsewhere = Files.createDirectories(dir.resolve("etc/eclipse-settings"));
        try {
            Files.createSymbolicLink(eclipse.resolve("configuration/.settings"), elsewhere);
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here (Windows without the right): " + e);
        }
        Files.writeString(elsewhere.resolve("org.eclipse.core.net.prefs"), "proxiesEnabled=false\n");
        Path copy = NewEclipse.copy(eclipse, Files.createDirectories(dir.resolve("n4e-checks/mp-eclipse")));
        assertFalse(Files.isSymbolicLink(copy.resolve("configuration/.settings")), "copied, not linked");
        NewEclipse.newUserState(copy, true, 3128);
        assertTrue(Files.readString(copy.resolve(NewEclipse.NET_PREFERENCES)).contains("3128"));
        NewEclipse.newUserState(copy, false, 3128);
        assertEquals("proxiesEnabled=false\n", Files.readString(elsewhere.resolve("org.eclipse.core.net.prefs")),
                "nothing written or deleted outside the copy");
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

    /** {@code --proxy} writes into the copy alone; without it the copy loses your settings; yours stay as they were. */
    @Test
    void theCopyGetsTheProxyOrDefaultsAndYourEclipseStaysAsItWas(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        Files.createDirectories(eclipse.resolve(NewEclipse.NET_PREFERENCES).getParent());
        Files.writeString(eclipse.resolve(NewEclipse.NET_PREFERENCES), "proxiesEnabled=false\n");
        Path copies = Files.createDirectories(dir.resolve("n4e-checks/mp-eclipse"));
        Path copy = NewEclipse.copy(eclipse, copies);
        assertEquals(copies.resolve("eclipse"), copy);
        assertEquals("swt", Files.readString(copy.resolve("plugins/org.eclipse.swt_3.130.jar")));
        NewEclipse.newUserState(copy, true, 3128);
        assertTrue(Files.readString(copy.resolve(NewEclipse.NET_PREFERENCES)).contains("proxyData/HTTPS/port=3128"));
        NewEclipse.newUserState(copy, false, 3128);
        assertFalse(Files.exists(copy.resolve(NewEclipse.NET_PREFERENCES)), "no --proxy: Eclipse's defaults");
        assertEquals("proxiesEnabled=false\n", Files.readString(eclipse.resolve(NewEclipse.NET_PREFERENCES)), "yours kept");
    }

    /** What a new user lacks goes from the copy: configuration preferences, dropins, the plug-in's -D settings. */
    @Test
    void theCopyLosesWhatOnlyAUserOfThePlugInHas(@TempDir Path dir) throws IOException {
        Path eclipse = packageAt(dir.resolve("downloads/eclipse"));
        Path welcome = Path.of("configuration", ".settings", NewEclipse.PLUGIN + ".prefs");
        Files.createDirectories(eclipse.resolve(welcome).getParent());
        Files.writeString(eclipse.resolve(welcome), "welcomeShownForVersion=0.3\n");
        Files.createDirectories(eclipse.resolve("dropins/neovim/eclipse/plugins"));
        Files.writeString(eclipse.resolve("dropins/neovim/eclipse/plugins/" + NewEclipse.PLUGIN + "_0.3.2.jar"), "");
        Files.createDirectories(eclipse.resolve("links"));
        Files.writeString(eclipse.resolve("links/neovim.link"), "path=/opt/neovim4eclipse\n");
        Files.writeString(eclipse.resolve("eclipse.ini"), "-vmargs\n-Dneovim4eclipse.nvim=/usr/bin/nvim\n-Xmx2g\n");
        Path copy = NewEclipse.copy(eclipse, Files.createDirectories(dir.resolve("n4e-checks/mp-eclipse")));
        NewEclipse.newUserState(copy, false, 3128);
        assertFalse(Files.exists(copy.resolve(welcome)), "no record of a welcome note shown");
        try (var dropins = Files.list(copy.resolve("dropins"))) {
            assertEquals(0, dropins.count(), "dropins emptied");
        }
        assertFalse(Files.exists(copy.resolve("links")));
        assertEquals("-vmargs\n-Xmx2g\n", Files.readString(copy.resolve("eclipse.ini")));
        assertTrue(Files.exists(eclipse.resolve(welcome)), "yours kept");
        assertTrue(Files.readString(eclipse.resolve("eclipse.ini")).contains("neovim4eclipse.nvim"), "yours kept");
    }

    /** A bundles.info as an Eclipse package has it: two header lines, then one line per bundle. */
    private static Path innerWith(Path dir, String... bundles) throws IOException {
        Path inner = packageAt(dir.resolve("copy"));
        Path info = inner.resolve(NewEclipse.BUNDLES);
        Files.createDirectories(info.getParent());
        StringBuilder text = new StringBuilder("#encoding=UTF-8\n#version=1\n");
        for (String b : bundles) {
            text.append(b).append(",1.0.0,plugins/").append(b).append("_1.0.0.jar,4,false\n");
        }
        Files.writeString(info, text);
        return inner;
    }

    private static final String ROOTS = "org.eclipse.platform.ide/4.38.0\nOperation completed in 900 ms.\n";

    /** A copy without the plug-in and with the Marketplace client is a new user's Eclipse. */
    @Test
    void aCopyWithTheMarketplaceAndNoPlugInIsReady(@TempDir Path dir) throws IOException {
        Path inner = innerWith(dir, "org.eclipse.swt", NewEclipse.MARKETPLACE);
        assertTrue(NewEclipse.readiness(ROOTS, inner).isEmpty());
    }

    /** The plug-in's feature or bundle, no Marketplace client, or no answer from p2, keeps the copy from starting. */
    @Test
    void aCopyWithThePlugInOrNoMarketplaceIsNotReady(@TempDir Path dir) throws IOException {
        Path ready = innerWith(dir.resolve("a"), NewEclipse.MARKETPLACE);
        assertTrue(NewEclipse.readiness("Application error\n", ready).orElseThrow().contains("could not list"));
        assertTrue(NewEclipse.readiness(common.EclipseCopy.FEATURE + "/0.3.7\n" + ROOTS, ready).orElseThrow()
                .contains("feature 0.3.7"));
        assertTrue(NewEclipse.readiness(ROOTS, innerWith(dir.resolve("b"), NewEclipse.MARKETPLACE, NewEclipse.PLUGIN))
                .orElseThrow().contains("bundle " + NewEclipse.PLUGIN));
        assertTrue(NewEclipse.readiness(ROOTS, innerWith(dir.resolve("c"), "org.eclipse.swt")).orElseThrow()
                .contains("no Marketplace client"));
        Path none = innerWith(dir.resolve("d"), NewEclipse.MARKETPLACE);
        Files.delete(none.resolve(NewEclipse.BUNDLES));
        assertTrue(NewEclipse.readiness(ROOTS, none).orElseThrow().contains("bundles.info"));
    }

    /** The page's launch line for a new launch is the plain one: it copies your Eclipse, as every launch. */
    @Test
    void theLaunchLineOfANewCardIsThePlainOne() {
        String checklist = """
                ## Marketplace

                ### `mp-one` From the Marketplace

                - **On:** linux
                - **Launch:** new
                - **Areas:** always

                **Expect:** works.
                """;
        String json = ManualChecksTool.json(ManualChecksTool.parse(checklist));
        assertTrue(json.contains("ManualChecks.java launch mp-one</pre>"), json);
    }

    /** --proxy-port writes its port and implies --proxy; a port out of range stops the program. */
    @Test
    void theProxyPortIsTheOneGiven(@TempDir Path dir) throws IOException {
        ManualChecksTool.Options options = ManualChecksTool.Options.of(new String[] {"launch", "mp-setup", "--proxy-port", "8080"});
        assertTrue(options.proxy());
        assertEquals(8080, options.proxyPort());
        assertEquals(Proxy.DEFAULT_PORT, ManualChecksTool.Options.of(new String[] {"launch", "mp-setup", "--proxy"}).proxyPort());
        assertEquals(8080, ManualChecksTool.Options.portOrFail("8080"));
        Path copy = NewEclipse.copy(packageAt(dir.resolve("downloads/eclipse")), Files.createDirectories(dir.resolve("mp")));
        NewEclipse.newUserState(copy, true, 8080);
        assertTrue(Files.readString(copy.resolve(NewEclipse.NET_PREFERENCES)).contains("proxyData/HTTP/port=8080"));
    }
}
