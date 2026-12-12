// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * What each host {@code :} command asks of the IDE, without Eclipse: a fake {@link HostCommandRunner.Ide}
 * records the calls, so each test reads as "{@code :wqa} saves all, then closes all". Commands are written as
 * Neovim hands them over, by full name ({@code :Eclipse! quit} is {@code "quit!"}).
 * That Eclipse's save, close and tab switching work is tested in the UI tests ({@code HostCommandsTest}).
 */
class HostCommandRunnerTest {

    /** Records calls; {@link #saveWorks} decides whether saving succeeds. */
    private static final class FakeIde implements HostCommandRunner.Ide {
        final List<String> calls = new ArrayList<>();
        boolean saveWorks = true;

        @Override
        public boolean saveAll(boolean force) {
            calls.add(force ? "saveAll!" : "saveAll");
            return saveWorks;
        }

        @Override
        public void close(boolean force) {
            calls.add(force ? "close!" : "close");
        }

        @Override
        public void closeAll(boolean force) {
            calls.add(force ? "closeAll!" : "closeAll");
        }

        @Override
        public void closeBuffers(List<String> buffers, boolean force) {
            calls.add((force ? "closeBuffers! " : "closeBuffers ") + buffers);
        }

        @Override
        public void edit(String file, boolean force) {
            calls.add((force ? "edit! " : "edit ") + "[" + file + "]");
        }

        @Override
        public void rename(String file) {
            calls.add("rename [" + file + "]");
        }

        @Override
        public void newUntitled() {
            calls.add("newUntitled");
        }

        @Override
        public void goToTab(TabNavigation.Action action, int count) {
            calls.add("tab " + action + " " + count);
        }

        @Override
        public void window(WindowCommand command) {
            calls.add("window " + command.action() + " " + command.key() + " " + command.count());
        }

        @Override
        public void openTerminal(String command) {
            calls.add("terminal [" + command + "]");
        }

        @Override
        public void restartNeovim() {
            calls.add("restart");
        }
    }

    private final FakeIde ide = new FakeIde();
    private final HostCommandRunner runner = new HostCommandRunner(ide, Runnable::run);

    /** {@code "bwipeout! 3"}: the command, as {@code :Eclipse} sends it, by full name. */
    static HostCommand command(String nameAndArgs) {
        List<String> words = List.of(nameAndArgs.split(" "));
        String name = words.get(0);
        boolean bang = name.endsWith("!");
        HostCommand cmd = HostCommand.of(bang ? name.substring(0, name.length() - 1) : name, bang,
                words.subList(1, words.size()));
        assertNotNull(cmd, nameAndArgs + " is a host command");
        return cmd;
    }

    private List<String> run(String nameAndArgs) {
        runner.run(command(nameAndArgs));
        return ide.calls;
    }

    // ---- :terminal ----

    /**
     * {@code :terminal} opens Eclipse's Terminal; a command after it is passed on only to be named in
     * the message (it is not run), word for word.
     */
    @Test
    void terminalOpensEclipsesTerminalAndNamesTheCommandNotRun() {
        run("terminal");
        run("terminal make -j4");
        assertEquals(List.of("terminal []", "terminal [make -j4]", "terminal [++close ls]"), run("terminal ++close ls"));
    }

    /** {@code :restart}, {@code :restart!} and {@code ZR} are Eclipse's Restart Neovim; nothing after them runs. */
    @Test
    void restartIsEclipsesRestartNeovim() {
        run("restart");
        assertEquals(List.of("restart", "restart"), run("restart! +qall"));
    }

    // ---- writing and quitting ----

    @Test
    void writeAllSavesEveryEditor() {
        assertEquals(List.of("saveAll"), run("wall"));
    }

    /** {@code :wa!} passes its {@code !} on: a new file that is a link to a missing file is written through it. */
    @Test
    void writeAllBangPassesTheBangOn() {
        assertEquals(List.of("saveAll!"), run("wall!"));
    }

    @Test
    void quitClosesAndAsksAboutChanges() {
        assertEquals(List.of("close"), run("quit"));
    }

    @Test
    void quitBangDiscardsTheChanges() {
        assertEquals(List.of("close!"), run("quit!"));
    }

    @Test
    void bufferDeleteWithBuffersClosesThoseEditors() {
        // :%bd and :3,5bd arrive as the buffers they cover (Neovim's side turns the range into them).
        run("bdelete 3 4");
        run("bwipeout! 3");
        run("bdelete");
        // run() returns every call so far
        assertEquals(List.of("closeBuffers [3, 4]", "closeBuffers! [3]", "close", "closeBuffers [1, 2]"), run("bdelete 1 2"));
    }

    @Test
    void quitAllBangClosesEveryEditorWithoutAsking() {
        assertEquals(List.of("closeAll!"), run("qall!"));
    }

    /** An editor's :wq, :x and :exit are Neovim's write, then :q: one that comes here is refused before (HostCommands). */
    @Test
    void writeQuitIsNeverCarriedOutHere() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> run("wq"));
        assertEquals(List.of(), ide.calls);
    }

    @Test
    void writeQuitAllSavesEverythingThenClosesEverything() {
        assertEquals(List.of("saveAll", "closeAll!"), run("xall"));
    }

    @Test
    void writeQuitAllKeepsTheEditorsOpenWhenASaveFails() {
        ide.saveWorks = false;
        assertEquals(List.of("saveAll"), run("wqall"));
    }

    @Test
    void writeQuitAllBangKeepsTheEditorsOpenWhenASaveFails() {
        // :help :wqall: with ! too, "Vim will not quit" when a buffer cannot be written.
        assertEquals(List.of("saveAll!", "closeAll!"), run("wqall!"));
        ide.calls.clear();
        ide.saveWorks = false;
        assertEquals(List.of("saveAll!"), run("wqall!"));
    }

    // ---- :file ----

    /** {@code :file name} renames the editor's file; {@code :file} alone is no Eclipse command (it stays Neovim's). */
    @Test
    void fileWithANameRenamesTheEditorsFile() {
        run("file todo.txt");
        assertEquals(List.of("rename [todo.txt]", "rename [a b.txt]"), run("file a b.txt"), "one name, as Vim reads :file a b");
        assertEquals(null, HostCommand.of("file", false, List.of()), ":file alone is left to Neovim");
    }

    // ---- :e ----

    @Test
    void editOpensTheNamedFile() {
        assertEquals(List.of("edit [three.txt]"), run("edit three.txt"));
    }

    @Test
    void editBangWithoutAFileReloadsTheCurrentOne() {
        assertEquals(List.of("edit! []"), run("edit!"));
    }

    /** The old editor stays open, so {@code !} (discard its changes) changes nothing. */
    @Test
    void enewOpensAnUntitledEditorWithOrWithoutBang() {
        run("enew");
        run("enew!");
        assertEquals(List.of("newUntitled", "newUntitled"), ide.calls);
    }

    // ---- tabs ----

    @Test
    void tabCommandsPassTheirDirectionAndCount() {
        run("tabnext 3");
        run("tabprevious");
        run("tabfirst");
        run("tablast");
        assertEquals(List.of("tab NEXT 3", "tab PREVIOUS 0", "tab FIRST 0", "tab LAST 0"), ide.calls);
    }

    // ---- what is not a host command, and threads ----

    @Test
    void otherCommandsAndArgumentsAreNotEclipses() {
        assertNull(HostCommand.of("substitute", false, List.of()));
        assertNull(HostCommand.of("quit", false, List.of("foo")), ":q foo is Neovim's to report");
        assertNull(HostCommand.of("tabnext", false, List.of("x")));
        assertNull(HostCommand.of(null, false, List.of()));
    }

    @Test
    void theWorkRunsThroughTheUiExecutorAndTheAnswerDoesNotWaitForIt() {
        List<Runnable> queued = new ArrayList<>();
        HostCommandRunner later = new HostCommandRunner(ide, queued::add); // a UI thread that is busy

        // Every kind of command: none may touch the IDE from the calling thread.
        for (String command : List.of("wall", "quit", "qall", "xall", "edit x.txt", "tabnext",
                "tabprevious", "tabfirst", "tablast", "window focus l 2")) {
            later.run(command(command));
        }
        assertEquals(List.of(), ide.calls, "nothing happens until the UI thread runs the work");

        queued.forEach(Runnable::run);
        assertEquals(List.of("saveAll", "close", "closeAll", "saveAll", "closeAll!",
                "edit [x.txt]", "tab NEXT 0", "tab PREVIOUS 0", "tab FIRST 0", "tab LAST 0", "window FOCUS l 2"),
                ide.calls,
                "in order, and a save and its close in one piece of work");
    }
}
