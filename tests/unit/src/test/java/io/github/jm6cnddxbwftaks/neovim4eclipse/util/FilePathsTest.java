// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The one rule for comparing file paths ({@link FilePaths}): every case of the table Neovim's rule
 * passes too ({@code src/test/resources/path-cases.tsv}, {@code paths_spec.lua}), on the Linux,
 * macOS and Windows rules with the table's fake links, so this runs the Windows and macOS rules on
 * any machine. Then this machine's rule on real files.
 */
class FilePathsTest {

    /** The table's fake links (see its header), by platform. */
    private static final Map<String, Map<String, String>> LINKS = Map.of(
            "linux", Map.of("/lnk", "/ws"),
            "macos", Map.of("/var", "/private/var"),
            "windows", Map.of("C:/link", "C:/ws", "C:/PROGRA~1", "C:/Program Files"));

    /** The table's fake realpath: the longest matching link replaced; nothing for a last name starting with "new". */
    private static UnaryOperator<String> fakeRealPath(String platform) {
        return path -> {
            String name = path.substring(path.lastIndexOf('/') + 1);
            if (name.startsWith("new")) {
                return null;
            }
            String best = null;
            for (String from : LINKS.get(platform).keySet()) {
                if ((path.equals(from) || path.startsWith(from + "/")) && (best == null || from.length() > best.length())) {
                    best = from;
                }
            }
            return best == null ? path : LINKS.get(platform).get(best) + path.substring(best.length());
        };
    }

    private static FilePaths.Platform platform(String name) {
        return new FilePaths.Platform(name.equals("windows"), !name.equals("linux"), fakeRealPath(name));
    }

    private record Case(String op, String platform, String a, String b, boolean yes, String why) {
    }

    private static List<Case> cases() throws IOException {
        List<Case> list = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("src/test/resources/path-cases.tsv"), StandardCharsets.UTF_8)) {
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t", -1);
            list.add(new Case(f[0], f[1], f[2], f[3], f[4].equals("yes"), f[5]));
        }
        return list;
    }

    @Test
    void everyCaseOfTheSharedTableOnItsPlatformsRule() throws IOException {
        List<Case> list = cases();
        assertTrue(list.size() >= 20, "the table was read: " + list.size() + " cases");
        for (Case c : list) {
            FilePaths.Platform p = platform(c.platform());
            boolean got = c.op().equals("same") ? FilePaths.same(c.a(), c.b(), p) : FilePaths.inside(c.a(), c.b(), p);
            assertEquals(c.yes(), got, c.op() + " " + c.platform() + ": " + c.a() + " / " + c.b() + " (" + c.why()
                    + "); canonical " + FilePaths.canonical(c.a(), p) + " and " + FilePaths.canonical(c.b(), p));
        }
    }

    @Test
    void theFormIsNeovims() {
        // As vim.fs.normalize gives it (checked in Neovim 0.12.6, 2026-10-29), so the two rules agree.
        FilePaths.Platform windows = platform("windows");
        assertEquals("c:/ws/a.txt", FilePaths.canonical("C:\\ws\\x\\..\\A.txt", windows), "case folded, .. resolved");
        assertEquals("C:/WS/a.txt", FilePaths.normalize("c:/WS/a.txt/", true), "the drive letter upper-cased first");
        assertEquals("//srv/share/a", FilePaths.normalize("//srv/share/a", true), "a network share keeps its //");
        assertEquals("/", FilePaths.normalize("/", false));
        assertEquals("C:/", FilePaths.normalize("C:/", true));
        assertEquals("/ws/a\\b.txt", FilePaths.normalize("/ws/a\\b.txt", false), "\\ is a name character on Linux");
        assertEquals("", FilePaths.canonical("", windows));
        assertEquals("", FilePaths.canonical(null, windows));
    }

    @Test
    void theWrittenPartBelowAFolderKeepsItsCase() {
        FilePaths.Platform macos = platform("macos");
        assertEquals("src/A.java", FilePaths.below("/ws/app/src/A.java", "/ws/App", macos), "case ignored for the folder");
        assertEquals("folders/a.txt", FilePaths.below("/var/folders/a.txt", "/private/var", macos), "through /var");
        assertNull(FilePaths.below("/ws/app", "/ws/app", macos), "the folder itself");
        assertNull(FilePaths.below("/ws/app2/a", "/ws/app", macos));
        assertNull(FilePaths.below("/ws/App/a", "/ws/app", platform("linux")), "Linux keeps case");
    }

    @Test
    void aLinkUnderTheFolderThatChangesTheDepthGivesThePartBelowIt() {
        // /ws/app/deep is a link to /ws/app/a/b: the real path is one name deeper than the written one.
        FilePaths.Platform linux = new FilePaths.Platform(false, false,
                path -> path.startsWith("/ws/app/deep") ? "/ws/app/a/b" + path.substring("/ws/app/deep".length()) : path);
        assertEquals("deep/x.txt", FilePaths.below("/ws/app/deep/x.txt", "/ws/app", linux), "as written");
        assertEquals("a/b/x.txt", FilePaths.below("/ws/app/a/b/x.txt", "/ws/app", linux));
        // And the folder named through the link: the written path is not under it, the real one is.
        assertEquals("x.txt", FilePaths.below("/ws/app/a/b/x.txt", "/ws/app/deep", linux));
        assertEquals("x.txt", FilePaths.below("/ws/app/deep/x.txt", "/ws/app/a/b", linux));
    }

    @Test
    void thePartIsOnlyGivenWhenTheFolderAndItNameThePathsFile() {
        // A disk that keeps case after all, under a rule that ignores it: /ws/app is another folder,
        // a link to /ws/App/sub. Written, /ws/app/x.txt looks like x.txt below /ws/App, which is not it.
        FilePaths.Platform caseKept = new FilePaths.Platform(false, true,
                path -> path.startsWith("/ws/app/") ? "/ws/App/sub" + path.substring("/ws/app".length()) : path);
        assertEquals("sub/x.txt", FilePaths.below("/ws/app/x.txt", "/ws/App", caseKept));
        // A link under the folder that leads out of it: not below it at all.
        FilePaths.Platform out = new FilePaths.Platform(false, false,
                path -> path.startsWith("/ws/app/out") ? "/elsewhere" + path.substring("/ws/app/out".length()) : path);
        assertNull(FilePaths.below("/ws/app/out/x.txt", "/ws/app", out));
        // The root as the folder.
        assertEquals("a/b", FilePaths.below("/a/b", "/", platform("linux")));
        assertEquals("x/y", FilePaths.below("C:\\x\\y", "C:\\", platform("windows")));
    }

    @Test
    void aFolderOnANetworkShareGivesThePartBelowIt() {
        // A UNC path (\\server\share\...): two slashes start it, the server's name ignores case, and
        // either separator works.
        FilePaths.Platform windows = platform("windows");
        assertEquals("dir/x.txt", FilePaths.below("\\\\srv\\share\\dir\\x.txt", "//SRV/share", windows));
        assertEquals("x.txt", FilePaths.below("//srv/share/dir/x.txt", "\\\\srv\\share\\Dir", windows));
        assertNull(FilePaths.below("\\\\srv\\other\\x.txt", "\\\\srv\\share", windows), "another share");
        assertNull(FilePaths.below("\\\\other\\share\\x.txt", "\\\\srv\\share", windows), "another server");
    }

    @Test
    void aFolderRecordedThroughAJunctionGivesThePartBelowItsTarget() {
        FilePaths.Platform windows = platform("windows");
        assertEquals("p/A.java", FilePaths.below("C:\\ws\\p\\A.java", "C:\\link", windows));
        assertEquals("p/A.java", FilePaths.below("c:/link/p/A.java", "C:\\WS", windows), "case and the junction");
    }

    @Test
    void aRealLinkUnderTheFolder(@TempDir Path dir) throws IOException {
        Path app = Files.createDirectories(dir.resolve("app"));
        Files.createDirectories(app.resolve("a/b"));
        Files.writeString(app.resolve("a/b/x.txt"), "x");
        try {
            Files.createSymbolicLink(app.resolve("deep"), Path.of("a/b"));
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.assumeTrue(false, "no symbolic links here (Windows without the privilege): " + e);
        }
        FilePaths.Platform here = FilePaths.Platform.current();
        assertEquals("deep/x.txt", FilePaths.below(app.resolve("deep/x.txt").toString(), app.toString(), here));
        assertEquals("x.txt", FilePaths.below(app.resolve("a/b/x.txt").toString(), app.resolve("deep").toString(), here));
    }

    @Test
    void thisMachinesRuleOnRealFiles(@TempDir Path dir) throws IOException {
        Path real = Files.createDirectories(dir.resolve("real"));
        Files.writeString(real.resolve("a.txt"), "x");
        assertTrue(FilePaths.same(real.resolve("a.txt"), real.resolve("../real/./a.txt")));
        assertTrue(FilePaths.same(real.resolve("new.txt"), dir.resolve("real/new.txt")), "not there yet: its folder resolved");
        assertFalse(FilePaths.same(real.resolve("a.txt"), real.resolve("b.txt")));
        Path link = dir.resolve("link");
        try {
            Files.createSymbolicLink(link, real);
        } catch (IOException | UnsupportedOperationException e) {
            return; // no right to make one here (a Windows runner)
        }
        assertTrue(FilePaths.same(link.resolve("a.txt"), real.resolve("a.txt")), "through a link");
    }
}
