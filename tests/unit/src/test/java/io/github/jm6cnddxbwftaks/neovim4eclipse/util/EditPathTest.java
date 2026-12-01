// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link EditPath}: the file an {@code :e} or {@code :wq} name means when it reaches Eclipse as
 * typed. Normally Neovim has already made it absolute (host_commands_spec.lua); the rule is
 * Neovim's either way: relative to the window's folder, {@code ./} and {@code ../} included.
 */
class EditPathTest {

    private static final Path HOME = Path.of("/home/user").toAbsolutePath();
    /** The window's folder: the project root, where the plug-in's {@code :lcd} puts it. */
    private static final Path PROJECT = Path.of("/ws/app").toAbsolutePath();

    /** An editor reads its whole file: a device, or a link to one, may have no end. */
    @Test
    void onlyARegularFileCanBeOpened(@TempDir Path folder) throws IOException {
        Path file = Files.writeString(folder.resolve("a.txt"), "text");
        assertNull(EditPath.whyNotOpened(file, "a.txt"));
        assertEquals("\"d\" is a directory", EditPath.whyNotOpened(folder, "d"));
        Path device = Path.of("/dev/null");
        assumeTrue(Files.exists(device), "a system with /dev/null");
        assertEquals("\"n\" is not a file", EditPath.whyNotOpened(device, "n"));
        Path link = Files.createSymbolicLink(folder.resolve("notes.txt"), device);
        assertEquals("\"notes.txt\" is not a file", EditPath.whyNotOpened(link, "notes.txt"));
        assertFalse(EditPath.mayNeverEnd(folder.resolve("missing")), "a missing file has its own rule");
        assertFalse(EditPath.mayNeverEnd(link, new FilePaths.Platform(true, true, UnaryOperator.identity())),
                "never on Windows, where ordinary files can look like this");
    }

    /** {@code /proc/self/pagemap} says it is a regular empty file and has no end: judged by where it is. */
    @Test
    void aKernelFileIsRefusedThoughItLooksRegular(@TempDir Path folder) throws IOException {
        Path kernel = Path.of("/proc/self/pagemap");
        assumeTrue(Files.isRegularFile(kernel), "a system with /proc");
        assertEquals("\"p\" is not a file", EditPath.whyNotOpened(kernel, "p"));
        Path link = Files.createSymbolicLink(folder.resolve("notes.txt"), kernel);
        assertEquals("\"notes.txt\" is not a file", EditPath.whyNotOpened(link, "notes.txt"));
    }

    /** Windows' device names, in any case, folder or spelling of the device namespace. */
    @Test
    void windowsDeviceNamesAreToldByName() {
        for (String device : List.of("NUL", "nul", "Con", "PRN", "AUX", "COM0", "COM9", "LPT1", "COM\u00B9", "LPT\u00B3",
                "CONIN$", "conout$", "C:\\work\\NUL", "C:NUL", "/work/CON", "NUL.txt", "con.tar.gz", "NUL .txt", "NUL ",
                "\\\\.\\COM1", "\\\\.\\NUL\\", "//./CON")) {
            assertTrue(EditPath.isWindowsDevice(device), device);
        }
        for (String file : List.of("NULL", "NULL.txt", "console", "COM", "COM10", "LPT", "AUX1", "a.NUL", "my NUL",
                "C:\\NUL\\notes.txt", "\\\\server\\share\\notes.txt")) {
            assertFalse(EditPath.isWindowsDevice(file), file);
        }
    }

    /**
     * {@code :e NUL} is refused though Java calls it missing; a real file of such a name still
     * opens (Windows 11 allows {@code NUL.txt}), and elsewhere the name is an ordinary one.
     */
    @Test
    void aWindowsDeviceNameIsRefusedOnWindowsOnly(@TempDir Path folder) throws IOException {
        FilePaths.Platform windows = new FilePaths.Platform(true, true, UnaryOperator.identity());
        FilePaths.Platform linux = new FilePaths.Platform(false, false, UnaryOperator.identity());
        assertEquals("\"NUL\" is not a file", EditPath.whyNotOpened(folder.resolve("NUL"), "NUL", windows));
        assertNull(EditPath.whyNotOpened(folder.resolve("NUL"), "NUL", linux));
        assertNull(EditPath.whyNotOpened(folder.resolve("new.txt"), "new.txt", windows), "a new file opens");
        Path real = folder.resolve("Nul.notes");
        Files.writeString(real, "text");
        assumeTrue(Files.exists(real), "a Windows that allows this name");
        assertNull(EditPath.whyNotOpened(real, "Nul.notes", windows), "an existing file opens");
    }

    /**
     * A port that is present may be reported as existing: a bare device name is refused anyway. A
     * plain file stands in for the port, so never on real Windows, where the write would reach it.
     */
    @Test
    void aBareDeviceNameIsRefusedThoughJavaSaysItExists(@TempDir Path folder) throws IOException {
        assumeTrue(!FilePaths.Platform.current().windows(), "a system where COM1 can be a plain file");
        FilePaths.Platform windows = new FilePaths.Platform(true, true, UnaryOperator.identity());
        Path port = folder.resolve("COM1");
        Files.writeString(port, "stands in for a port that exists");
        assertEquals("\"COM1\" is not a file", EditPath.whyNotOpened(port, "COM1", windows));
    }

    /** With an extension a name may be a real file on Windows 11; without one it never is. */
    @Test
    void onlyANameWithoutAnExtensionIsAlwaysADevice() {
        for (String always : List.of("NUL", "NUL.", "COM1 ", "C:\\work\\con", "\\\\.\\pipe\\name", "//./COM1")) {
            assertTrue(EditPath.isAlwaysWindowsDevice(always), always);
        }
        for (String notAlways : List.of("NUL.txt", "NUL .txt", "con.tar.gz", "notes.txt")) {
            assertFalse(EditPath.isAlwaysWindowsDevice(notAlways), notAlways);
        }
    }

    @Test
    void aRelativeNameIsInTheWindowsFolder() {
        assertEquals(PROJECT.resolve("Util.java"), EditPath.resolve("Util.java", HOME, PROJECT));
        assertEquals(PROJECT.resolve("src/Util.java"), EditPath.resolve("src/Util.java", HOME, PROJECT));
    }

    /** As in Neovim, {@code ./x} is the same file as {@code x} (until 0.1.9 it meant the file's folder). */
    @Test
    void dotSlashAndDotDotAreTheWindowsFolderToo() {
        assertEquals(PROJECT.resolve("Util.java"), EditPath.resolve("./Util.java", HOME, PROJECT));
        assertEquals(PROJECT.resolveSibling("x.txt"), EditPath.resolve("../x.txt", HOME, PROJECT),
                "not limited to the project");
    }

    @Test
    void homeAndAbsolutePathsAreUsedAsTheyAre() {
        assertEquals(HOME.resolve(".config/nvim/init.lua"), EditPath.resolve("~/.config/nvim/init.lua", HOME, PROJECT));
        assertEquals(HOME, EditPath.resolve("~", HOME, PROJECT));
        Path absolute = Path.of("/etc/hosts").toAbsolutePath();
        assertEquals(absolute, EditPath.resolve(absolute.toString(), HOME, PROJECT));
        assertEquals(absolute, EditPath.resolve(absolute.toString(), HOME, null), "no folder needed");
    }

    /**
     * A full path is Neovim's own answer, byte for byte: {@code note} and {@code "note "} are two files
     * ({@code :wq! note\\ } wrote over {@code note}). Not on Windows, whose file names end in no space.
     */
    @Test
    void aFullPathKeepsItsOuterSpaces(@TempDir Path folder) {
        assumeFalse(FilePaths.Platform.current().windows(), "Windows takes a trailing space away itself");
        for (String name : List.of("note ", "note\t", "note\u2003", " note")) {
            String path = folder + "/" + name;
            assertEquals(path, EditPath.resolve(path, HOME, PROJECT).toString());
            assertEquals(path, EditPath.resolve(path, HOME, null).toString(), "no folder needed");
        }
    }

    /**
     * Windows drops the spaces at a name's end itself, so {@code "note "} is {@code note} there. It has
     * no file whose name ends in a tab or another control character: {@code note} is another file, which
     * {@code :wq! note\<Tab>} wrote over.
     */
    @Test
    void onWindowsAFullPathLosesOnlySpacesAtItsEnd(@TempDir Path folder) {
        assumeTrue(FilePaths.Platform.current().windows(), "elsewhere a full path keeps them all");
        Path note = folder.resolve("note");
        for (String path : List.of(folder + "\\note", (folder + "/note").replace('\\', '/'))) {
            for (String spaces : List.of("", " ", "   ")) {
                assertEquals(note, EditPath.resolve(path + spaces, HOME, PROJECT), "[" + spaces + "]");
            }
            for (String end : List.of("\t", "\n", "\u000b", "\f", "\r", "\u001c", "\u001f", "\t ", " \t", " \t ")) {
                for (Path windowFolder : new Path[] { PROJECT, null }) {
                    assertNull(EditPath.resolve(path + end, HOME, windowFolder), "U+" + Integer.toHexString(end.charAt(0)));
                }
            }
            for (String kept : List.of("\u2003", "\u3000")) { // ordinary characters to Windows
                assertEquals(folder.resolve("note" + kept), EditPath.resolve(path + kept, HOME, PROJECT));
            }
        }
        assertEquals(Path.of("\\\\server\\share\\note"), EditPath.resolve("//server/share/note ", HOME, PROJECT));
        assertNull(EditPath.resolve("//server/share/note\t", HOME, PROJECT));
    }

    @Test
    void nothingForABlankNameOrARelativeOneWithoutAFolder() {
        assertNull(EditPath.resolve("a.txt", HOME, null), "a document without a file, outside any project");
        assertNull(EditPath.resolve("  ", HOME, PROJECT));
        assertNull(EditPath.resolve(null, HOME, PROJECT));
    }

    /** As Neovim's messages show a name ({@code :~:.}): {@code "new.txt" [New]}, not the full path. */
    @Test
    void aNameIsShownRelativeToTheWindowsFolderOrHome() {
        assertEquals("new.txt", EditPath.shown(PROJECT.resolve("new.txt"), HOME, PROJECT));
        assertEquals(Path.of("src", "A.java").toString(), EditPath.shown(PROJECT.resolve("src/A.java"), HOME, PROJECT));
        assertEquals("~" + java.io.File.separator + "notes.txt", EditPath.shown(HOME.resolve("notes.txt"), HOME, PROJECT));
        Path outside = Path.of("/etc/hosts").toAbsolutePath();
        assertEquals(outside.toString(), EditPath.shown(outside, HOME, PROJECT));
        assertEquals(PROJECT.resolve("x").toString(), EditPath.shown(PROJECT.resolve("x"), HOME, null), "no folder: in full");
    }

    @Test
    void aFolderInOtherCaseStillShortensTheNameWhereNamesIgnoreCase() {
        // macOS's rule (FilePaths): /ws/App and /ws/app are one folder; the part shown keeps its case.
        // The separators are this machine's, since the Paths are: on a Windows host /ws/app is
        // \ws\app, which only a rule that knows \ reads as a path (found 2026-10-29).
        boolean windows = FilePaths.Platform.current().windows();
        FilePaths.Platform ignoresCase = new FilePaths.Platform(windows, true, path -> path);
        assertEquals(Path.of("src/A.java").toString(),
                EditPath.shown(Path.of("/ws/app/src/A.java"), Path.of("/home/u"), Path.of("/ws/App"), ignoresCase));
        FilePaths.Platform keepsCase = new FilePaths.Platform(windows, false, path -> path);
        assertEquals(Path.of("/ws/app/src/A.java").toString(),
                EditPath.shown(Path.of("/ws/app/src/A.java"), Path.of("/home/u"), Path.of("/ws/App"), keepsCase),
                "case kept (Linux)");
    }
}
