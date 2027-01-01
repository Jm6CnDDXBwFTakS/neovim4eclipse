// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;

/**
 * Neovim 0.13's Ex mode ({@code 1q:}) in a real Eclipse: its lines pass the {@code :} line's gate
 * ({@code core/lua/ex_mode/}), Eclipse carries out its commands, Ex mode opens again in the editor
 * Eclipse brought to the front, stays open when Neovim itself jumps to another file, and ends when
 * Neovim's window leaves it, so that no line meant for Ex mode is typed into a file. The same rules without Eclipse: {@code ex_mode_spec.lua}.
 *
 * <p>The keys go to Neovim as typed ({@link NeovimSession#inputAsync}): the command-line window
 * takes every key (CommandWindowEndToEndTest), and what is tested here is what Neovim and Eclipse
 * do with the lines. Each test ends with the text check (EndToEndTestBase): Eclipse's text and
 * Neovim's are the same.
 */
class ExModeTest extends EndToEndTestBase {

    @AfterEach
    void closeExMode() {
        session.closeCommandWindowAsync(); // a failed test leaves no window for the next one
        waitUntil("Ex mode closed", TIMEOUT_MS, () -> !session.isCommandWindowOpen());
        settle();
    }

    private void openEx() {
        session.inputAsync("1q:");
        waitUntil("Ex mode open", TIMEOUT_MS, this::exModeOpen);
    }

    private void ex(String line) {
        session.inputAsync(line + "<CR>");
    }

    private boolean exModeOpen() {
        return Boolean.TRUE.equals(SessionProbe.lua(session,
                "return vim.fn.win_gettype() == 'command' and vim.api.nvim_buf_get_name(0):find('Ex mode', 1, true) ~= nil"));
    }

    /** Whether Ex mode is open over the window of the file {@code name}, the one its lines run in. */
    private boolean exModeOpenOver(String name) {
        return exModeOpen() && name.equals(SessionProbe.lua(session, """
                local caller = vim.fn.win_getid(vim.fn.winnr('#'))
                return vim.fs.basename(vim.api.nvim_buf_get_name(vim.api.nvim_win_get_buf(caller)))
                """));
    }

    private boolean inNormalMode() {
        return "n".equals(SessionProbe.lua(session, "return vim.api.nvim_get_mode().mode"));
    }

    private boolean inFront(ITextEditor target) {
        return page().getActiveEditor() == target;
    }

    @Test
    void anEditOpensTheFileInEclipseAndExModeGoesOnThere() throws Exception {
        createFile("other.txt", "o1\no2\no3\n");
        openEx();
        ex("e other.txt");
        waitUntil("other.txt in front", TIMEOUT_MS, () -> editorNamed("other.txt") != null && inFront(editorNamed("other.txt")));
        ITextEditor other = editorNamed("other.txt");
        waitUntil("Ex mode open again, over other.txt", TIMEOUT_MS, () -> exModeOpenOver("other.txt"));
        ex("1d");
        expectText(other, "o2\no3\n");
        ex("vi");
        waitUntil("Ex mode closed by :vi", TIMEOUT_MS, () -> !session.isCommandWindowOpen() && inNormalMode());
        session.inputAsync("ix<Esc>");
        expectText(other, "xo2\no3\n");
        expectText(editor, "alpha\nbeta\ngamma\n");
    }

    /**
     * {@code :b} is Neovim's own, run in the window Ex mode's lines run in: Eclipse brings that file's editor to the
     * front, which shows this very window, and Ex mode stays open over it, also once Eclipse is done.
     */
    @Test
    void aBufferJumpAndALineTypedAheadRunInTheEditorJumpedTo() throws Exception {
        ITextEditor other = openFile("other.txt", "o1\no2\no3\n");
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        openEx();
        session.inputAsync("b other.txt<CR>1d<CR>"); // the second line typed before Eclipse switched
        waitUntil("other.txt in front", TIMEOUT_MS, () -> inFront(other));
        expectText(other, "o2\no3\n");
        exModeGoesOnIn(other, "other.txt", "o3\n");
    }

    /** Eclipse has attached {@code target}, whose window it shows then: Ex mode is still open, and its next line runs there. */
    private void exModeGoesOnIn(ITextEditor target, String name, String textAfterDeletingLine1) {
        waitForAttach(target, name);
        assertTrue(exModeOpenOver(name), "Ex mode stays open over " + name);
        ex("1d");
        expectText(target, textAfterDeletingLine1);
        ex("vi");
        waitUntil("Ex mode closed by :vi", TIMEOUT_MS, () -> !session.isCommandWindowOpen() && inNormalMode());
        session.inputAsync("ix<Esc>");
        expectText(target, "x" + textAfterDeletingLine1);
        expectText(editor, "alpha\nbeta\ngamma\n");
    }

    @Test
    void aLineWithAnEclipseCommandAmongOthersIsRefusedAndExModeStays() {
        openEx();
        ex("echo 1 | q");
        ex("2d");
        expectText("alpha\ngamma\n");
        assertTrue(exModeOpen(), "Ex mode stays");
        assertTrue(inFront(editor), "test.txt was not closed");
    }

    @Test
    void writeQuitSavesAndClosesTheEditorThroughEclipse() throws Exception {
        ITextEditor other = openFile("other.txt", "o1\no2\n");
        openEx();
        ex("1d");
        expectText(other, "o2\n");
        ex("wq");
        waitUntil("other.txt closed", TIMEOUT_MS, () -> editorNamed("other.txt") == null);
        assertEquals("o2\n", fileText("other.txt"));
        waitUntil("Ex mode stays closed, in Normal mode", TIMEOUT_MS, () -> !exModeOpen() && inNormalMode());
    }

    @Test
    void quitAllWithBangClosesTheEditorsAndKeepsNeovim() throws Exception {
        openOtherFile();
        openEx();
        ex("qa!");
        waitUntil("every editor closed", TIMEOUT_MS, () -> page().getEditorReferences().length == 0);
        assertTrue(session.isAlive(), "the embedded Neovim still runs");
        waitUntil("no Ex mode left", TIMEOUT_MS, () -> !exModeOpen() && inNormalMode());
    }

    /** A file Neovim opens itself ({@code :exe "e other.txt"}, which no gate sees): a jump in the same window, as {@code :b}. */
    @Test
    void exModeGoesOnInAFileNeovimOpensItself() throws Exception {
        createFile("other.txt", "o1\no2\n");
        openEx();
        ex("exe \"e other.txt\"");
        waitUntil("other.txt in front", TIMEOUT_MS, () -> editorNamed("other.txt") != null && inFront(editorNamed("other.txt")));
        exModeGoesOnIn(editorNamed("other.txt"), "other.txt", "o2\n");
    }

    /**
     * A file Eclipse has no editor for (there is none of that name): Neovim comes back to test.txt, whose editor
     * was never left, and Ex mode stays open there. Ended, {@code 2d} and Enter would be Normal mode's
     * {@code d2<CR>}, which deletes all three lines.
     */
    @Test
    void exModeStaysWhenEclipseCannotFollowTheJump() {
        openEx();
        ex("exe \"e nosuch.txt\"");
        ex("let g:n4e_jumped = 1");
        try {
            waitUntil("the jump", TIMEOUT_MS, () -> Long.valueOf(1).equals(SessionProbe.lua(session, "return vim.g.n4e_jumped")));
            waitUntil("Ex mode over test.txt again", TIMEOUT_MS, () -> exModeOpenOver("test.txt"));
            settle();
            ex("2d");
            expectText("alpha\ngamma\n");
            assertTrue(exModeOpenOver("test.txt"), "Ex mode stays");
        } finally {
            SessionProbe.lua(session, "vim.g.n4e_jumped = nil");
        }
    }

    /** The guard again, after a command no gate stops: `:Eclipse quit` typed as such. */
    @Test
    void eclipseQuitTypedInExModeClosesTheEditorAndExModeWithIt() throws Exception {
        openOtherFile();
        openEx();
        ex("Eclipse quit");
        waitUntil("other.txt closed", TIMEOUT_MS, () -> editorNamed("other.txt") == null);
        waitUntil("Ex mode ended, in Normal mode", TIMEOUT_MS, () -> !session.isCommandWindowOpen() && inNormalMode());
        waitForAttach(editor, "test.txt");
        session.inputAsync("ix<Esc>");
        expectText("xalpha\nbeta\ngamma\n");
    }
}
