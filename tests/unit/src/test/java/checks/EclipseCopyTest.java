// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import common.EclipseCopy;

/**
 * {@link EclipseCopy}, the copy of your Eclipse that {@code ManualChecks launch} and
 * {@code InstallCheck} install into: what is hard-linked and what copied, symbolic links that must
 * not lead back into your Eclipse, and the director's listing.
 */
class EclipseCopyTest {

    /** The folder to copy is the program's, or on macOS the app bundle around it. */
    @Test
    void theInstallationIsTheProgramsFolderOrTheMacApp() {
        assertEquals(Path.of("/opt/eclipse"), EclipseCopy.installation(Path.of("/opt/eclipse/eclipse")));
        assertEquals(Path.of("/Applications/Eclipse.app"),
                EclipseCopy.installation(Path.of("/Applications/Eclipse.app/Contents/MacOS/eclipse")));
    }

    /** Only bundles and features are hard links; what p2 and Eclipse write is a copy of its own. */
    @Test
    void onlyPluginsAndFeaturesAreShared() {
        Path top = Path.of("");
        assertTrue(EclipseCopy.shared(Path.of("plugins/org.eclipse.swt.jar"), top));
        assertTrue(EclipseCopy.shared(Path.of("features/f_1/feature.xml"), top));
        assertFalse(EclipseCopy.shared(Path.of("configuration/config.ini"), top));
        assertFalse(EclipseCopy.shared(Path.of("p2/org.eclipse.equinox.p2.engine/x.profile.gz"), top));
        assertFalse(EclipseCopy.shared(Path.of("eclipse.ini"), top));
        Path mac = Path.of("Contents/Eclipse");
        assertTrue(EclipseCopy.shared(Path.of("Contents/Eclipse/plugins/a.jar"), mac));
        assertFalse(EclipseCopy.shared(Path.of("Contents/Eclipse/eclipse.ini"), mac));
        assertFalse(EclipseCopy.shared(Path.of("configuration/plugins/a"), top), "only the top plugins/");
    }

    @Test
    void copyTreeLinksTheSharedFilesAndCopiesTheRest(@TempDir Path dir) throws IOException {
        Path source = dir.resolve("eclipse");
        Files.createDirectories(source.resolve("plugins/b_1"));
        Files.createDirectories(source.resolve("configuration"));
        Files.writeString(source.resolve("plugins/a.jar"), "a");
        Files.writeString(source.resolve("plugins/b_1/b.txt"), "b");
        Files.writeString(source.resolve("configuration/config.ini"), "c");
        Files.createDirectories(source.resolve("configuration/org.eclipse.osgi/1"));
        Files.writeString(source.resolve("configuration/org.eclipse.osgi/1/cache"), "rebuilt by Eclipse");
        Path copy = dir.resolve("copy/eclipse");
        long[] counts = EclipseCopy.copyTree(source, copy, Path.of(""));
        assertEquals(3, counts[0] + counts[1], "three files in all: the OSGi cache is left out");
        assertFalse(Files.exists(copy.resolve("configuration/org.eclipse.osgi")));
        assertEquals("b", Files.readString(copy.resolve("plugins/b_1/b.txt")));
        Files.writeString(copy.resolve("configuration/config.ini"), "changed");
        assertEquals("c", Files.readString(source.resolve("configuration/config.ini")), "a copy, not a link");
        if (counts[0] == 2) { // a file system with hard links (all the developer machines)
            assertTrue(Files.isSameFile(source.resolve("plugins/a.jar"), copy.resolve("plugins/a.jar")));
        }
    }

    /**
     * The symbolic links of a real copy: an absolute one into the source points into the copy, a
     * relative one stays relative; without the right to make links (Windows), each is copied as
     * what it points to, a file or a whole folder, and never as a hard link to the source's link.
     * Skipped where the test itself may not make links.
     */
    @Test
    void symbolicLinksNeverLeadBackIntoTheSource(@TempDir Path dir) throws IOException {
        Path source = dir.resolve("eclipse").toAbsolutePath();
        Files.createDirectories(source.resolve("plugins/lib"));
        Files.writeString(source.resolve("plugins/lib/real.txt"), "real");
        Files.writeString(source.resolve("eclipse.ini"), "-vmargs");
        try {
            Files.createSymbolicLink(source.resolve("plugins/abs.txt"), source.resolve("plugins/lib/real.txt"));
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("this account may not make symbolic links: " + e);
        }
        Files.createSymbolicLink(source.resolve("plugins/rel.txt"), Path.of("lib", "real.txt"));
        Files.createSymbolicLink(source.resolve("folder"), source.resolve("plugins/lib"));
        Files.createSymbolicLink(source.resolve("dangling"), source.resolve("gone"));

        Path linked = dir.resolve("linked").toAbsolutePath();
        EclipseCopy.copyTree(source, linked, Path.of(""));
        assertEquals(linked.resolve("plugins/lib/real.txt"), Files.readSymbolicLink(linked.resolve("plugins/abs.txt")));
        assertEquals(Path.of("lib", "real.txt"), Files.readSymbolicLink(linked.resolve("plugins/rel.txt")));
        assertEquals(linked.resolve("plugins/lib"), Files.readSymbolicLink(linked.resolve("folder")));

        Path copied = dir.resolve("copied").toAbsolutePath();
        EclipseCopy.copyTree(source, copied, Path.of(""), false);
        for (String name : List.of("plugins/abs.txt", "plugins/rel.txt")) {
            Path file = copied.resolve(name);
            assertFalse(Files.isSymbolicLink(file), name);
            assertEquals("real", Files.readString(file));
            assertFalse(Files.isSameFile(file, source.resolve("plugins/lib/real.txt")), name + ": not a hard link");
        }
        assertEquals("real", Files.readString(copied.resolve("folder/real.txt")), "a folder link is copied with its files");
        assertFalse(Files.exists(copied.resolve("dangling"), java.nio.file.LinkOption.NOFOLLOW_LINKS), "a link to nothing");
        Files.writeString(copied.resolve("plugins/abs.txt"), "changed");
        assertEquals("real", Files.readString(source.resolve("plugins/lib/real.txt")), "writing the copy leaves the source");
    }

    @Test
    void theInstalledVersionIsReadFromTheDirectorsListing() {
        String feature = EclipseCopy.FEATURE;
        assertEquals("0.2.1.202611051917", EclipseCopy.installedVersion(
                "INFO: noise\norg.eclipse.jdt.feature.group/3.20\n" + feature + "/0.2.1.202611051917\n").orElseThrow());
        assertTrue(EclipseCopy.installedVersion("org.eclipse.jdt.feature.group/3.20").isEmpty());
    }

    /** A workspace whose lock someone holds is in use; without a lock file, or once released, it is not. */
    @Test
    void aHeldWorkspaceLockMeansAnEclipseRunsThere(@TempDir Path workspace) throws IOException {
        assertFalse(EclipseCopy.inUse(workspace), "no lock file");
        Path lock = workspace.resolve(".metadata/.lock");
        Files.createDirectories(lock.getParent());
        Files.createFile(lock);
        assertFalse(EclipseCopy.inUse(workspace), "a lock file nobody holds: Eclipse was closed");
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE); FileLock held = channel.lock()) {
            assertTrue(EclipseCopy.inUse(workspace));
        }
        assertFalse(EclipseCopy.inUse(workspace), "released");
    }

    /** A folder is copied only if it is an Eclipse: eclipse.ini and plugins/, also inside a macOS app. */
    @Test
    void onlyAnEclipseInstallationIsCopied(@TempDir Path dir) throws IOException {
        Path bin = dir.resolve("bin"); // the folder of a wrapper script named eclipse on PATH
        Files.createDirectories(bin);
        Files.writeString(bin.resolve("eclipse"), "#!/bin/sh");
        assertFalse(EclipseCopy.isEclipse(bin));
        Path linux = dir.resolve("eclipse");
        Files.createDirectories(linux.resolve("plugins"));
        Files.writeString(linux.resolve("eclipse.ini"), "-vmargs");
        assertTrue(EclipseCopy.isEclipse(linux));
        assertEquals(Path.of(""), EclipseCopy.inner(linux));
        Path app = dir.resolve("Eclipse.app");
        Files.createDirectories(app.resolve("Contents/Eclipse/plugins"));
        Files.writeString(app.resolve("Contents/Eclipse/eclipse.ini"), "-vmargs");
        assertTrue(EclipseCopy.isEclipse(app));
        assertEquals(Path.of("Contents", "Eclipse"), EclipseCopy.inner(app));
    }

    @Test
    void theOsgiCacheIsLeftOutOfTheCopy() {
        Path top = Path.of("");
        assertTrue(EclipseCopy.skipped(Path.of("configuration/org.eclipse.osgi/1/data"), top));
        assertFalse(EclipseCopy.skipped(Path.of("configuration/config.ini"), top));
        assertTrue(EclipseCopy.skipped(Path.of("Contents/Eclipse/configuration/org.eclipse.osgi"),
                Path.of("Contents", "Eclipse")));
    }

    /**
     * A link that leads out of your Eclipse (absolute, or relative past its top) is copied as what
     * it points to, so nothing written in the copy goes through it; one inside stays a link.
     */
    @Test
    void aLinkOutOfTheSourceIsCopiedNotKept(@TempDir Path dir) throws IOException {
        Path source = dir.resolve("eclipse").toAbsolutePath();
        Files.createDirectories(source.resolve("plugins"));
        Path shared = Files.createDirectories(dir.resolve("shared-p2"));
        Files.writeString(shared.resolve("profile.txt"), "yours");
        try {
            Files.createSymbolicLink(source.resolve("p2"), shared);
        } catch (IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("this account may not make symbolic links: " + e);
        }
        Files.createSymbolicLink(source.resolve("up"), Path.of("..", "shared-p2"));
        Files.createSymbolicLink(source.resolve("around"), Path.of("..", "eclipse", "plugins"));
        Files.createSymbolicLink(source.resolve("inside"), Path.of("plugins"));
        Path copy = dir.resolve("copy").toAbsolutePath();
        EclipseCopy.copyTree(source, copy, Path.of(""));
        for (String name : List.of("p2", "up", "around")) {
            assertFalse(Files.isSymbolicLink(copy.resolve(name)), name + " leads out (or steps out on its way): copied");
        }
        assertEquals(Path.of("plugins"), Files.readSymbolicLink(copy.resolve("inside")));
        Files.writeString(copy.resolve("p2/profile.txt"), "the copy's");
        assertEquals("yours", Files.readString(shared.resolve("profile.txt")));
    }

    /**
     * With no Eclipse named, the tools look where Eclipse is usually installed: on Linux the
     * {@code eclipse} on {@code PATH}, then {@code /opt/eclipse/current} (a link kept pointing at
     * the one in use) before any other folder there, newest name first, then the Eclipse
     * Installer's folder in your home; with none there, the bare name, for {@code program} to say so.
     */
    @Test
    void onLinuxTheDefaultEclipseIsLookedForWhereItIsUsuallyInstalled(@TempDir Path root, @TempDir Path home) throws IOException {
        assertEquals("eclipse", EclipseCopy.defaultEclipse("linux", home, root, ""), "none anywhere: the bare name");
        program(home.resolve("eclipse/java-2025-12/eclipse/eclipse"));
        assertEquals(home.resolve("eclipse/java-2025-12/eclipse/eclipse").toString(), EclipseCopy.defaultEclipse("linux", home, root, ""),
                "the Eclipse Installer's folder in your home");
        program(root.resolve("opt/eclipse/eclipse-committers-2025-06/eclipse"));
        program(root.resolve("opt/eclipse/eclipse-committers-2026-09/eclipse"));
        assertEquals(root.resolve("opt/eclipse/eclipse-committers-2026-09/eclipse").toString(),
                EclipseCopy.defaultEclipse("linux", home, root, ""), "in /opt/eclipse before your home, the newest name first");
        program(root.resolve("opt/eclipse/current/eclipse"));
        assertEquals(root.resolve("opt/eclipse/current/eclipse").toString(), EclipseCopy.defaultEclipse("linux", home, root, ""),
                "current before the others");
        Path bin = program(root.resolve("usr/bin/eclipse")).getParent();
        assertEquals("eclipse", EclipseCopy.defaultEclipse("linux", home, root, bin.toString()), "on PATH first, as before");
    }

    /** On macOS the installer's /Applications/Eclipse.app first, then any Eclipse*.app, in /Applications or yours. */
    @Test
    void onMacOsTheDefaultEclipseIsAnyEclipseApp(@TempDir Path root, @TempDir Path home) throws IOException {
        Path installer = root.resolve("Applications/Eclipse.app/Contents/MacOS/eclipse");
        assertEquals(installer.toString(), EclipseCopy.defaultEclipse("mac os x", home, root, ""), "none: the installer's place");
        Path yours = program(home.resolve("Applications/Eclipse Java.app/Contents/MacOS/eclipse"));
        assertEquals(yours.toString(), EclipseCopy.defaultEclipse("mac os x", home, root, ""), "an Eclipse*.app in your Applications");
        program(installer);
        assertEquals(installer.toString(), EclipseCopy.defaultEclipse("mac os x", home, root, ""), "the installer's first");
    }

    /** On Windows C:\eclipse first, then ~\bin\eclipse\current, then the Eclipse Installer's folder in your home. */
    @Test
    void onWindowsTheDefaultEclipseIsTheInstallersFolder(@TempDir Path root, @TempDir Path home) throws IOException {
        Path plain = root.resolve("eclipse").resolve("eclipse.exe");
        assertEquals(plain.toString(), EclipseCopy.defaultEclipse("windows 11", home, root, ""), "none: C:\\eclipse");
        Path installer = program(home.resolve("eclipse/java-2026-09/eclipse/eclipse.exe"));
        assertEquals(installer.toString(), EclipseCopy.defaultEclipse("windows 11", home, root, ""));
        Path current = program(home.resolve("bin/eclipse/current/eclipse.exe"));
        assertEquals(current.toString(), EclipseCopy.defaultEclipse("windows 11", home, root, ""), "current before the installer's");
    }

    /** An empty program file that may run, with its folders. */
    private static Path program(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "");
        file.toFile().setExecutable(true);
        return file;
    }

    /**
     * An Eclipse as a package from eclipse.org lays it out: {@code eclipse.ini}, {@code plugins/},
     * a {@code config.ini} naming its self profile, and that profile's newest file in p2's
     * registry, gzipped, with {@code roaming} as given.
     */
    private static Path selfContained(Path folder, String roaming) throws IOException {
        Files.createDirectories(folder.resolve("plugins"));
        Files.writeString(folder.resolve("plugins/org.eclipse.equinox.launcher_1.8.0.jar"), "jar");
        Files.writeString(folder.resolve("eclipse.ini"), "-startup\nplugins/org.eclipse.equinox.launcher_1.8.0.jar\n-vmargs\n");
        Files.createDirectories(folder.resolve("configuration"));
        Files.writeString(folder.resolve("configuration/config.ini"),
                "eclipse.p2.data.area=@config.dir/../p2/\neclipse.p2.profile=epp.package.java\n");
        Path profile = Files.createDirectories(folder.resolve("p2/org.eclipse.equinox.p2.engine/profileRegistry/epp.package.java.profile"));
        Files.write(profile.resolve("1700000000000.profile.gz"), gzip("<profile><properties size='1'>"
                + "<property name='org.eclipse.equinox.p2.roaming' value='false'/></properties></profile>"));
        Files.write(profile.resolve("1800000000000.profile.gz"), gzip("<profile id='epp.package.java'><properties size='2'>"
                + "<property name='org.eclipse.equinox.p2.installFolder' value='/opt/eclipse'/>"
                + (roaming == null ? "" : "<property name='org.eclipse.equinox.p2.roaming' value='" + roaming + "'/>")
                + "</properties></profile>"));
        return folder;
    }

    private static byte[] gzip(String text) throws IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        try (var out = new java.util.zip.GZIPOutputStream(bytes)) {
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    /** A package's own areas and a roaming profile: a copy keeps to itself. */
    @Test
    void aPackageWithARoamingProfileMayBeCopied(@TempDir Path dir) throws IOException {
        assertTrue(EclipseCopy.notSelfContained(selfContained(dir.resolve("e"), "true")).isEmpty());
        Path noArea = selfContained(dir.resolve("f"), "true");
        Files.writeString(noArea.resolve("configuration/config.ini"), "eclipse.p2.profile=epp.package.java\n");
        assertTrue(EclipseCopy.notSelfContained(noArea).isEmpty(), "no p2 area named: the default, inside");
    }

    /**
     * A profile that does not roam names your Eclipse's folders, and the copy's director would
     * install into it: the newest file decides (here it says false, or nothing, which is false).
     */
    @Test
    void aProfileThatDoesNotRoamIsRefused(@TempDir Path dir) throws IOException {
        assertTrue(EclipseCopy.notSelfContained(selfContained(dir.resolve("a"), "false")).orElseThrow().contains("does not roam"));
        assertTrue(EclipseCopy.notSelfContained(selfContained(dir.resolve("b"), null)).orElseThrow().contains("does not roam"),
                "no roaming property: p2 does not roam");
        Path unread = selfContained(dir.resolve("c"), "true");
        Files.writeString(unread.resolve("configuration/config.ini"), "eclipse.p2.profile=SDKProfile\n");
        assertTrue(EclipseCopy.notSelfContained(unread).orElseThrow().contains("cannot be read"), "what cannot be read is refused");
        Files.writeString(unread.resolve("configuration/config.ini"), "");
        assertTrue(EclipseCopy.notSelfContained(unread).orElseThrow().contains("names no p2 profile"));
    }

    /** Each way an area is moved out of the Eclipse, in config.ini or eclipse.ini, is refused. */
    @Test
    void anAreaNamedOutsideTheEclipseIsRefused(@TempDir Path dir) throws IOException {
        Path e = selfContained(dir.resolve("e"), "true");
        Path configIni = e.resolve("configuration/config.ini");
        String profile = "eclipse.p2.profile=epp.package.java\n";
        for (String line : List.of("eclipse.p2.data.area=file\\:/home/you/.p2/", "eclipse.p2.data.area=@config.dir/../../../.p2/",
                "osgi.install.area=file\\:/opt/eclipse/", "osgi.configuration.area=file\\:/opt/conf/",
                "osgi.sharedConfiguration.area=file\\:/opt/eclipse/configuration/",
                "osgi.configuration.area.default=file\\:/opt/eclipse/configuration/",
                "osgi.baseConfiguration.area=file\\:/opt/eclipse/configuration/")) {
            Files.writeString(configIni, profile + line + "\n");
            assertTrue(EclipseCopy.notSelfContained(e).isPresent(), line);
        }
        Files.writeString(configIni, profile + "eclipse.p2.data.area=@config.dir/../p2/\n");
        for (String ini : List.of("-install\n/opt/eclipse\n", "-configuration\n/opt/conf\n", "-Install\n/opt/eclipse\n",
                "-vmargs\n-Declipse.p2.data.area=/home/you/.p2\n", "-vmargs\n-Dosgi.install.area=/opt/eclipse\n",
                "-startup\n" + dir.toAbsolutePath().resolve("plugins/launcher.jar") + "\n",
                "-startup\nplugins/missing-launcher.jar\n",
                "-startup\n../" + e.getFileName() + "/plugins/org.eclipse.equinox.launcher_1.8.0.jar\n",
                "-startup\n../" + e.getFileName() + "-other/plugins/launcher.jar\n",
                "-vmargs\n-Dosgi.configuration.area.default=/opt/eclipse/configuration\n",
                "-vmargs\n-Dosgi.baseConfiguration.area=/opt/eclipse/configuration\n",
                "-vmargs\n-Declipse.p2.profile=SDKProfile\n")) {
            Files.writeString(e.resolve("eclipse.ini"), ini);
            assertTrue(EclipseCopy.notSelfContained(e).isPresent(), ini);
        }
    }

    /** What a package from eclipse.org sets about areas in eclipse.ini is allowed: only the workspace's. */
    @Test
    void theWorkspaceAreasOfAPackageAreAllowed(@TempDir Path dir) throws IOException {
        Path e = selfContained(dir.resolve("e"), "true");
        Files.writeString(e.resolve("eclipse.ini"), "-startup\nplugins/org.eclipse.equinox.launcher_1.8.0.jar\n-vmargs\n"
                + "-Dosgi.instance.area.default=@user.home/eclipse-workspace\n-Dosgi.dataAreaRequiresExplicitInit=true\n");
        assertTrue(EclipseCopy.notSelfContained(e).isEmpty());
    }

    /** A p2 folder linked out of the Eclipse ends outside it, whatever its spelled path: refused. */
    @Test
    void aP2FolderLinkedOutOfTheEclipseIsRefused(@TempDir Path dir) throws IOException {
        Path e = selfContained(dir.resolve("e"), "true");
        Path shared = dir.resolve("shared-p2");
        Files.move(e.resolve("p2"), shared);
        try {
            Files.createSymbolicLink(e.resolve("p2"), shared);
        } catch (IOException | UnsupportedOperationException ex) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here (Windows without the right): " + ex);
        }
        assertTrue(EclipseCopy.notSelfContained(e).orElseThrow().contains("outside itself"));
    }

    /** A roaming profile that names a configuration folder of its own: roaming does not move it, so refused. */
    @Test
    void aProfileNamingAFolderRoamingDoesNotMoveIsRefused(@TempDir Path dir) throws IOException {
        Path e = selfContained(dir.resolve("e"), "true");
        Path profile = e.resolve("p2/org.eclipse.equinox.p2.engine/profileRegistry/epp.package.java.profile");
        Files.write(profile.resolve("1900000000000.profile.gz"), gzip("<profile><properties size='2'>"
                + "<property name='org.eclipse.equinox.p2.roaming' value='true'/>"
                + "<property name='org.eclipse.equinox.p2.configurationFolder' value='/opt/eclipse/configuration'/>"
                + "</properties><units><unit><properties><property name='org.eclipse.equinox.p2.roaming' value='x'/>"
                + "</properties></unit></units></profile>"));
        assertTrue(EclipseCopy.notSelfContained(e).orElseThrow().contains("configurationFolder"));
    }

    /** A configuration folder linked out of the Eclipse ends outside it: refused. */
    @Test
    void aConfigurationLinkedOutOfTheEclipseIsRefused(@TempDir Path dir) throws IOException {
        Path e = selfContained(dir.resolve("e"), "true");
        Path elsewhere = dir.resolve("conf");
        Files.move(e.resolve("configuration"), elsewhere);
        try {
            Files.createSymbolicLink(e.resolve("configuration"), elsewhere);
        } catch (IOException | UnsupportedOperationException ex) {
            org.junit.jupiter.api.Assumptions.abort("no symbolic links here (Windows without the right): " + ex);
        }
        assertTrue(EclipseCopy.notSelfContained(e).orElseThrow().contains("configuration/ ends outside"));
    }

    /**
     * A macOS app's launcher arguments in Info.plist count as eclipse.ini's, read only in the plain
     * form Eclipse ships: any other form (CDATA or a character reference anywhere, two Eclipse keys,
     * something but strings in the array, UTF-16, binary) is refused. Comments are left out first.
     */
    @Test
    void aMacAppsInfoPlistArgumentsAreChecked(@TempDir Path dir) throws IOException {
        Path app = dir.resolve("Eclipse.app");
        Path inner = selfContained(app.resolve("Contents/Eclipse"), "true");
        Files.createDirectories(app.resolve("Contents/MacOS"));
        Files.writeString(inner.resolve("eclipse.ini"), "-startup\n../Eclipse/plugins/org.eclipse.equinox.launcher_1.8.0.jar\n");
        Path plist = app.resolve("Contents/Info.plist");
        String shipped = "<plist><dict><key>CFBundleName</key><string>Eclipse</string><key>Eclipse</key>%s<array>"
                + "<string>-keyring</string><string>~/.eclipse_keyring</string>"
                + "<!-- <string>-Dosgi.configuration.area=/opt/conf</string> -->%s</array></dict></plist>";
        Files.writeString(plist, String.format(shipped, "", ""));
        assertTrue(EclipseCopy.notSelfContained(app).isEmpty(), "a package's plist, a commented-out line in it");
        Files.writeString(plist, String.format(shipped, "", "<string>-Dosgi.configuration.area=/opt/conf</string>"));
        assertTrue(EclipseCopy.notSelfContained(app).orElseThrow().contains("-Dosgi.configuration.area"));
        for (String odd : List.of(String.format(shipped, "<!-- x -->", "<string><![CDATA[-install]]></string>"),
                String.format(shipped, "", "<string>&#45;install</string>"),
                String.format(shipped, "", "").replace("<key>Eclipse</key>", "<key>Ecl&#105;pse</key>"),
                "<string><![CDATA[<!--]]></string>" + String.format(shipped, "", "<string>-install</string>")
                        + "<string><![CDATA[-->]]></string>",
                String.format(shipped, "", "") + "<key>Eclipse</key><array></array>",
                String.format(shipped, "\n  ", "<string>-install</string><!-- </array> --><string>/opt</string>")
                        .replace("<array>", "<array><dict/>"))) {
            Files.writeString(plist, odd);
            assertTrue(EclipseCopy.notSelfContained(app).orElseThrow().contains("not read"), odd);
        }
        Files.write(plist, String.format(shipped, "", "").getBytes(java.nio.charset.StandardCharsets.UTF_16));
        assertTrue(EclipseCopy.notSelfContained(app).orElseThrow().contains("not read"), "UTF-16");
        Files.writeString(plist, "bplist00...");
        assertTrue(EclipseCopy.notSelfContained(app).orElseThrow().contains("binary"));
    }
}
