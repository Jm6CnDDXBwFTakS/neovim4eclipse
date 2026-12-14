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
 * Eclipse brought to the front, and it ends when Neovim's window leaves it, so that no line meant
 * for Ex mode is typed into a file. The same rules without Eclipse: {@code ex_mode_spec.lua}.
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

    @Test
    void aBufferJumpAndALineTypedAheadRunInTheEditorJumpedTo() throws Exception {
        ITextEditor other = openFile("other.txt", "o1\no2\n");
        page().activate(editor);
        waitForAttach(editor, "test.txt");
        openEx();
        session.inputAsync("b other.txt<CR>1d<CR>"); // the second line typed before Eclipse switched
        waitUntil("other.txt in front", TIMEOUT_MS, () -> inFront(other));
        expectText(other, "o2\n");
        expectText(editor, "alpha\nbeta\ngamma\n");
        waitUntil("Ex mode open over other.txt", TIMEOUT_MS, () -> exModeOpenOver("other.txt"));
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

    /**
     * The window guard: a file Neovim opens itself (`:exe "e other.txt"`, which no gate sees)
     * moves Neovim's window, Eclipse follows, and Ex mode ends, out of Insert mode: the next keys
     * are Normal mode keys in other.txt, not a line typed into it.
     */
    @Test
    void exModeEndsWhenNeovimMovesToAnotherFileItself() throws Exception {
        createFile("other.txt", "o1\n");
        openEx();
        ex("exe \"e other.txt\"");
        waitUntil("other.txt in front", TIMEOUT_MS, () -> editorNamed("other.txt") != null && inFront(editorNamed("other.txt")));
        ITextEditor other = editorNamed("other.txt");
        waitUntil("Ex mode ended, in Normal mode", TIMEOUT_MS, () -> !session.isCommandWindowOpen() && inNormalMode());
        session.inputAsync("ix<Esc>");
        expectText(other, "xo1\n");
        expectText(editor, "alpha\nbeta\ngamma\n");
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
