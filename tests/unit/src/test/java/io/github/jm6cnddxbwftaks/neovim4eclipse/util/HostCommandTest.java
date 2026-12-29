// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand.Kind;

/**
 * {@link HostCommand}: the commands Neovim hands to Eclipse, by Neovim's full name. Abbreviations,
 * {@code !} and ranges are Neovim's to parse; that real lines arrive in this form is tested against
 * a real Neovim ({@code NeovimSessionIntegrationTest}).
 */
class HostCommandTest {

    private static Kind kind(String name, String... args) {
        HostCommand cmd = HostCommand.of(name, false, List.of(args));
        return cmd == null ? null : cmd.kind();
    }

    @Test
    void eachFullNameHasItsKind() {
        assertEquals(Kind.WRITE_ALL, kind("wall"));
        assertEquals(Kind.QUIT, kind("quit"));
        // A window alone in its tab per editor (docs/design/WINDOWS.md): closing it closes the editor.
        assertEquals(Kind.QUIT, kind("close"));
        assertEquals(Kind.QUIT, kind("tabclose"));
        assertEquals(Kind.QUIT_ALL, kind("qall"));
        assertEquals(Kind.QUIT_ALL, kind("quitall"));
        assertEquals(Kind.WRITE_QUIT, kind("wq"));
        assertEquals(Kind.WRITE_QUIT, kind("xit"));
        assertEquals(Kind.WRITE_QUIT, kind("exit"));
        assertEquals(Kind.WRITE_QUIT_ALL, kind("wqall"));
        assertEquals(Kind.WRITE_QUIT_ALL, kind("xall"));
        assertEquals(Kind.EDIT, kind("edit", "a.txt"));
        assertEquals(Kind.NEW_UNTITLED, kind("enew"));
        assertEquals(Kind.TAB_NEXT, kind("tabnext"));
        assertEquals(Kind.TAB_PREVIOUS, kind("tabprevious"));
        assertEquals(Kind.TAB_PREVIOUS, kind("tabNext"), ":tabN is backward, whatever its spelling suggests");
        assertEquals(Kind.TAB_FIRST, kind("tabfirst"));
        assertEquals(Kind.TAB_FIRST, kind("tabrewind"));
        assertEquals(Kind.TAB_LAST, kind("tablast"));
        assertEquals(Kind.TERMINAL, kind("terminal"));
        assertEquals(Kind.TERMINAL, kind("terminal", "make", "|", "tee", "log"), "a | is part of :terminal's command");
        assertEquals(Kind.RESTART, kind("restart"));
        assertEquals(Kind.RESTART, kind("restart", "+qall"), "what follows :restart is Eclipse's to drop, not Neovim's to run");
    }

    /** {@code :bd} and its relatives close the editor, like {@code :q}; with buffers, those editors. */
    @Test
    void bufferCommandsCloseThisEditorOrTheNamedOnes() {
        for (String name : List.of("bdelete", "bwipeout", "bunload")) {
            assertEquals(Kind.QUIT, kind(name), name);
            assertEquals(Kind.BUFFER_DELETE, kind(name, "3", "other.txt"), name);
        }
        assertEquals(List.of("3", "other.txt"), HostCommand.of("bdelete", true, List.of("3", "other.txt")).args());
    }

    @Test
    void argumentsACommandDoesNotTakeMakeItNeovims() {
        assertNull(kind("quit", "foo"));
        assertNull(kind("wall", "x"));
        assertNull(kind("tablast", "2"));
        assertNull(kind("enew", "a.txt"), ":enew takes no name (E488 from Neovim)");
        assertNull(kind("tabnext", "two"));
        assertNull(kind("tabnext", "1", "2"));
        assertEquals(Kind.TAB_NEXT, kind("tabnext", "3"));
    }

    @Test
    void otherCommandsAreNotEclipses() {
        assertNull(kind("substitute"));
        assertNull(kind("q"), "abbreviations never arrive: Neovim sends full names");
        assertNull(kind("Quit"));
        assertNull(HostCommand.of(null, false, null));
    }

    @Test
    void bangIsForce() {
        assertTrue(HostCommand.of("quit", true, List.of()).force());
        assertFalse(HostCommand.of("quit", false, List.of()).force());
    }

    /** Writes are Neovim's: its write hook asks Eclipse (core/DocumentWrite). */
    @Test
    void writeAndUpdateAreNeovims() {
        assertNull(kind("write"));
        assertNull(kind("update"));
    }

    @Test
    void wqWritesUnchangedFilesXDoesNot() {
        assertTrue(HostCommand.of("wq", false, List.of()).writesUnchanged());
        assertFalse(HostCommand.of("xit", false, List.of()).writesUnchanged());
        assertFalse(HostCommand.of("exit", false, List.of()).writesUnchanged());
    }

    @Test
    void theFileAndTheCount() {
        assertEquals("my file.txt", HostCommand.of("edit", false, List.of("my file.txt")).file());
        assertEquals("", HostCommand.of("edit", true, List.of()).file(), ":e! alone reverts");
        assertEquals("/ws/a.txt", HostCommand.of("edit", false, List.of("++ff=unix", "/ws/a.txt")).file(),
                "++opt words are not part of the name (Eclipse picks the encoding and line ends)");
        assertEquals(3, HostCommand.of("tabnext", false, List.of("3")).count());
        assertEquals(0, HostCommand.of("tabnext", false, List.of()).count());
    }

    /**
     * The table Neovim's side checks before it hands a line over (LuaScripts.HOST_COMMANDS): every
     * rule it checks is written here once, the argument rule, the wait, the largest count and the
     * window commands waited for.
     */
    @Test
    void rulesForNeovimNameEveryCommandAndWhatItTakes() {
        Map<String, String> rules = new HashMap<>();
        for (String word : HostCommand.rulesForNeovim().split(" ")) {
            String[] nameAndRule = word.split("=");
            rules.put(nameAndRule[0], nameAndRule[1]);
        }
        assertEquals("none", rules.get("quit"));
        assertEquals("any,waits,file,cmd", rules.get("edit"));
        assertEquals("any,file,on_buffer,write", rules.get("wq"));
        assertEquals("any,file,on_buffer,update", rules.get("xit"));
        assertEquals("name,file", rules.get("file"));
        assertEquals("buffers,on_buffer", rules.get("bdelete"));
        assertEquals("count,waits", rules.get("tabnext"));
        assertEquals("count,waits", rules.get("tabNext"));
        assertEquals(String.valueOf(HostCommand.COUNT_MAX), rules.remove("@count"));
        assertEquals("focus,split,tab,tabgo,tabonly,totab", rules.remove("@window_waits"));
        assertEquals(HostCommand.TABLE.keySet(), rules.keySet());
    }

    /**
     * A count is digits up to {@link HostCommand#COUNT_MAX}, leading zeros allowed, as the Lua side
     * reads it ({@code tonumber}): what one side takes, the other does.
     */
    @Test
    void aCountIsDigitsUpToTheLargest() {
        assertEquals(999_999, HostCommand.of("tabnext", false, List.of("999999")).count());
        assertEquals(7, HostCommand.of("tabnext", false, List.of("007")).count());
        assertEquals(7, HostCommand.of("tabnext", false, List.of("00000000007")).count(), "zeros do not count against the limit");
        assertNull(HostCommand.of("tabnext", false, List.of("1000000")));
        assertNull(HostCommand.of("tabnext", false, List.of("99999999999")));
        assertNull(HostCommand.of("tabnext", false, List.of("3x")));
        assertNull(HostCommand.of("tabnext", false, List.of("1", "2")));
    }

    /** A command {@link HostCommand#of} refuses gets Neovim's error for the same mistake in its own commands. */
    @Test
    void aRefusalIsNeovimsError() {
        assertNull(HostCommand.refusal("quit", false, List.of()), "taken: no error");
        assertEquals("E488: Trailing characters: foo", HostCommand.refusal("quit", false, List.of("foo")));
        assertEquals("E475: Invalid argument: 1234567", HostCommand.refusal("tabnext", false, List.of("1234567")));
        assertEquals("E471: Argument required", HostCommand.refusal("file", false, List.of()));
        assertEquals("E475: Invalid argument: bogus", HostCommand.refusal("window", false, List.of("bogus")));
        assertEquals("E492: Not an Eclipse command: substitute", HostCommand.refusal("substitute", false, List.of()));
    }

    /** A command whose work threw: its message's first line, or the exception's name, in one line. */
    @Test
    void theErrorOfACommandThatThrewIsOneLine() {
        String prefix = "neovim4eclipse: Eclipse failed to carry out the command: ";
        String suffix = " (see the Error Log)";
        assertEquals(prefix + "Resource is out of sync" + suffix,
                HostCommand.failed(new IllegalStateException("Resource is out of sync\n\tat the second line")));
        assertEquals(prefix + "NullPointerException" + suffix, HostCommand.failed(new NullPointerException()),
                "no message: the exception's name");
        assertEquals(prefix + "IllegalArgumentException" + suffix, HostCommand.failed(new IllegalArgumentException("  ")));
    }
}
