// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe;

/**
 * The editor and Neovim agree on the rows at the bottom: whatever the user's {@code 'laststatus'}
 * and {@code 'cmdheight'}, and through each change (an editor opened, another one brought to the
 * front, {@code :set laststatus}, {@code :set cmdheight}),
 * <ul>
 * <li>Neovim's window has exactly the editor's text rows ({@code winheight(0)} equals the rows
 * {@code ViewportFollower} counts), so {@code H}, {@code L} and {@code Ctrl-D} land on the rows
 * shown;</li>
 * <li>the rows the editor keeps under its text ({@link StatusLineRow}) are the rows Neovim has
 * below its window, less the one row the overlay hides with a user's {@code 'cmdheight'} 0
 * ({@code LuaScripts.UI2}): a status line and a command line where Neovim has them, no empty row
 * where it has none;</li>
 * <li>Neovim's screen is resized at most once per change, and not at all when its size stays:
 * a second resize means the editor sent a size it then took back, and a plug-in that laid itself
 * out in between (a picker opened at once) is a row off. Counted with {@code VimResized}.</li>
 * </ul>
 * One test of the agreement itself, not of each part that keeps a copy of it (the margin, the
 * overhead Neovim adds, the lines): {@code StatusLineRowTest}, {@code StatusRowsTest} and
 * {@code viewport_spec.lua} test the parts. Example of what it catches: an editor's first size,
 * sent before Neovim's first status line, counted the status line's row as text, and Neovim's
 * screen grew a row, then shrank when the line came (two resizes for one attach).
 *
 * <p>{@code 'cmdheight'} 2 and more is left out: the editor keeps one row for the command line,
 * and ui2's window reaches up over the status line from the bottom edge
 * ({@code StatusLineRow.commandLineRows}). A restart is {@code RestartNeovimEndToEndTest}'s.
 */
class BottomRowsEndToEndTest extends EndToEndTestBase {

    /** Counts Neovim's screen resizes from here on ({@code g:neovim4eclipse_test_resizes}). */
    private static final String COUNT_RESIZES = """
            vim.g.neovim4eclipse_test_resizes = 0
            vim.api.nvim_create_autocmd('VimResized', {
              group = vim.api.nvim_create_augroup('neovim4eclipse_test_resizes', { clear = true }),
              callback = function() vim.g.neovim4eclipse_test_resizes = vim.g.neovim4eclipse_test_resizes + 1 end,
            })
            return 0""";

    private static final String STOP_COUNTING = """
            vim.api.nvim_create_augroup('neovim4eclipse_test_resizes', { clear = true })
            return 0""";

    /**
     * Neovim's side, for the current window: its text rows, the screen's rows, the rows below the
     * window (the screen's rows under the window's last: status line, command line) and the
     * resizes counted so far.
     */
    private static final String NEOVIM_LAYOUT = """
            local win = vim.api.nvim_get_current_win()
            local height = vim.fn.winheight(win)
            local top = vim.fn.win_screenpos(win)[1]
            return { height, vim.o.lines, vim.o.lines - (top - 1) - height, vim.g.neovim4eclipse_test_resizes or 0 }""";

    private record Layout(int windowRows, int screenRows, int rowsBelow, int resizes) {
    }

    private Layout neovim() {
        List<?> answer = (List<?>) SessionProbe.lua(session, NEOVIM_LAYOUT);
        return new Layout(number(answer.get(0)), number(answer.get(1)), number(answer.get(2)), number(answer.get(3)));
    }

    private static int number(Object value) {
        return ((Number) value).intValue();
    }

    /** The front editor's text rows, as {@code ViewportFollower} counts them for Neovim. */
    private static int editorRows(ITextEditor target) {
        org.eclipse.swt.custom.StyledText text = widgetOf(target);
        return ViewportFollower.cells(text, ViewportFollower.averageCharWidth(text))[1];
    }

    /** The rows the front editor keeps under its text. */
    private static int editorRowsBelow() {
        return EditorAttachManager.getInstance().getActiveController().statusLineRowForTests().rowsForTests();
    }

    /**
     * Waits until {@code front} and Neovim agree (see the class comment), then checks that the
     * screen was resized once if its size changed since {@code before}, and not at all otherwise.
     *
     * @param overlay whether the user's {@code 'cmdheight'} is 0: the editor keeps no row for the
     *                command line Neovim still has
     */
    private Layout agree(String step, ITextEditor front, boolean overlay, Layout before, List<String> failures) {
        Layout[] now = { null };
        int[] rows = { 0, 0 };
        try {
            waitUntil("the editor and Neovim to agree " + step, TIMEOUT_MS, () -> {
                settle();
                now[0] = neovim();
                rows[0] = editorRows(front);
                rows[1] = editorRowsBelow();
                return now[0].windowRows() == rows[0] && rows[1] == now[0].rowsBelow() - (overlay ? 1 : 0);
            }, () -> "; Neovim " + now[0] + ", editor rows " + rows[0] + ", rows below " + rows[1]);
        } catch (AssertionError e) {
            failures.add(e.getMessage());
            return neovim();
        }
        settle(); // nothing more comes: a late second resize would be counted here
        settle();
        Layout settled = neovim();
        int expected = settled.screenRows() == before.screenRows() ? 0 : 1;
        if (resizesTwiceToday(step)) {
            expected = 2;
        }
        int resizes = settled.resizes() - before.resizes();
        if (resizes != expected) {
            failures.add(step + ": Neovim's screen was resized " + resizes + " times, expected " + expected
                    + " (" + before.screenRows() + " rows before, " + settled.screenRows() + " after)");
        }
        return settled;
    }

    /**
     * The steps that resize Neovim's screen twice: the editor learns whether its window has a
     * status line from the line itself, which comes after the size the editor sent. With
     * {@code 'laststatus'} 0 or 1 a new editor keeps the status row until its first line says
     * there is none; {@code :set laststatus} resizes once for the overhead and once for the
     * margin; with 3 the background editor's line has no rows, so it comes back without the row.
     */
    private static boolean resizesTwiceToday(String step) {
        return step.startsWith("after :set laststatus=0") || step.startsWith("after :set laststatus=2")
                || step.startsWith("with other.txt opened (laststatus=0") || step.startsWith("with other.txt opened (laststatus=1")
                || step.startsWith("with test.txt back in front (laststatus=3");
    }

    /**
     * Every {@code 'laststatus'} (0 to 3) with {@code 'cmdheight'} 1 and 0, each set as a user
     * would, then an editor opened beside test.txt in its stack and test.txt brought back: the
     * same size, so no step resizes Neovim's screen unless the rows changed. All cases are run and
     * every disagreement is reported at once.
     */
    @Test
    void theEditorAndNeovimAgreeOnTheRowsBelowTheText() throws Exception {
        IFile other = project.getFile("other.txt");
        other.create(new ByteArrayInputStream("one\ntwo\n".getBytes(StandardCharsets.UTF_8)), true, null);
        List<String> failures = new ArrayList<>();
        SessionProbe.lua(session, COUNT_RESIZES);
        try {
            for (int cmdheight : new int[] { 1, 0 }) {
                for (int laststatus = 0; laststatus <= 3; laststatus++) {
                    String settings = "laststatus=" + laststatus + " cmdheight=" + cmdheight;
                    boolean overlay = cmdheight == 0;
                    // 'cmdheight' first: the overlay each step expects is then the one set.
                    Layout before = neovim();
                    SessionProbe.lua(session, "vim.cmd('set cmdheight=" + cmdheight + "') return 0");
                    before = agree("after :set cmdheight=" + cmdheight + " (" + settings + ")", editor, overlay, before,
                            failures);
                    SessionProbe.lua(session, "vim.cmd('set laststatus=" + laststatus + "') return 0");
                    before = agree("after :set laststatus=" + laststatus + " (" + settings + ")", editor, overlay, before,
                            failures);
                    ITextEditor second = (ITextEditor) IDE.openEditor(page(), other, TEXT_EDITOR, true);
                    waitForAttach(second, "other.txt");
                    before = agree("with other.txt opened (" + settings + ")", second, overlay, before, failures);
                    page().activate(editor);
                    waitForAttach(editor, "test.txt again");
                    before = agree("with test.txt back in front (" + settings + ")", editor, overlay, before, failures);
                    closeEditorsButTestTxt();
                }
            }
        } finally {
            SessionProbe.lua(session, STOP_COUNTING);
            SessionProbe.lua(session, "vim.cmd('set laststatus=2 cmdheight=1') return 0");
            closeEditorsButTestTxt();
            waitUntil("'cmdheight' 1 again", TIMEOUT_MS, () -> {
                settle();
                return session.commandLineRows() == 1;
            });
        }
        assertEquals(List.of(), failures, "every case agrees");
    }
}
