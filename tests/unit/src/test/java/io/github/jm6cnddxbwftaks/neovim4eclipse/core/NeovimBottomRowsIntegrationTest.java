// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BottomRows;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/**
 * The rows the session reports below Neovim's window ({@link NeovimSession#bottomRows}, from
 * {@code LuaScripts.STATUS_LINE}'s and {@code LuaScripts.UI2}'s reports) are the rows Neovim really
 * has there, for every {@code 'laststatus'} and {@code 'cmdheight'}: the editor keeps exactly them
 * under its text ({@code editor/StatusLineRow}, {@code editor/WindowPane}), so a disagreement would
 * show as a row too many or too few. With the user's {@code 'cmdheight'} 0 Neovim keeps its own 1
 * (the overlay), which the editor does not show: one row more on Neovim's side. The editor's side
 * of the same agreement is {@code BottomRowsEndToEndTest} (UI tests).
 */
@Tag("integration")
class NeovimBottomRowsIntegrationTest {

    /** Rows below the current window on Neovim's screen: its status line and the command line. */
    private static final String ROWS_BELOW = """
            local win = vim.api.nvim_get_current_win()
            return vim.o.lines - (vim.fn.win_screenpos(win)[1] - 1) - vim.fn.winheight(win)""";

    /**
     * Waits for {@code condition}, at most {@link TestWait#millis()}, and goes on without failing when it does not
     * hold by then: the test collects each combination that came out wrong and lists them all at the end.
     */
    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        try {
            TestWait.until("the reported rows", condition::getAsBoolean, () -> "they did not come");
        } catch (AssertionError timedOut) {
            // listed with the others in the test's assertion
        }
    }

    @Test
    void theReportedRowsAreNeovimsForEveryLaststatusAndCmdheight() throws Exception {
        TestNeovim.require();
        List<String> wrong = new ArrayList<>();
        try (NeovimSession s = NeovimSession.start(TestNeovim.PATH, List.of("--clean"))) {
            s.setEditorSizeAsync(80, 20);
            for (int ch : new int[] { 1, 0, 2 }) {
                for (int ls = 0; ls <= 3; ls++) {
                    s.lua("vim.cmd('set cmdheight=" + ch + " laststatus=" + ls + "') return 0");
                    BottomRows want = new BottomRows(ls >= 2 ? 1 : 0, ch);
                    waitFor(() -> want.equals(s.bottomRows()));
                    NeovimBarrier.pass(s); // a restore ui2 scheduled for a 0 has run
                    long below = ((Number) s.lua(ROWS_BELOW)).longValue();
                    long expected = s.bottomRows().total() + (ch == 0 ? 1 : 0);
                    if (!want.equals(s.bottomRows()) || below != expected) {
                        wrong.add("ls=" + ls + " ch=" + ch + ": reported " + s.bottomRows() + ", Neovim has " + below
                                + " rows below its window");
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }
}
