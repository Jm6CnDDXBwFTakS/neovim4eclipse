// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/**
 * Neovim comes to rest: with nothing to do, it waits for a key. What keeps it from that is a script of the
 * plug-in's that schedules work each time Neovim redraws, when that work (or only waking up for it) makes
 * Neovim redraw again. The user sees a processor core busy for good; on Windows Neovim stopped answering.
 *
 * <p>Example: after a message, with {@code 'cmdheight'} 2 and {@code 'laststatus'} 0, Neovim 0.13.0 redraws
 * its own command-line window at every redraw, and {@code LuaScripts.SEARCH} and {@code LuaScripts.HIGHLIGHTS}
 * answered each redraw of any window. Hence every combination of the two options here, after a message.
 */
@Tag("integration")
class NeovimAtRestIntegrationTest {

    /**
     * Counts the times Neovim goes round its main loop ({@code SafeState} fires each time it is about to wait)
     * in each 50 ms, by a timer: {@code spans} is the number of spans over, {@code rounds} the last one's count.
     */
    private static final String COUNT_ROUNDS = """
            _G.at_rest = { spans = 0, rounds = 0 }
            local count = 0
            vim.api.nvim_create_autocmd('SafeState', { callback = function() count = count + 1 end })
            vim.uv.new_timer():start(50, 50, function()
              at_rest.spans, at_rest.rounds, count = at_rest.spans + 1, count, 0
            end)
            return 0""";

    /**
     * The most rounds in 50 ms that still count as rest. The test's own questions cause a few; a Neovim that
     * never rests makes over a thousand. Not a measure of speed: a slow machine makes fewer, never more.
     */
    private static final int FEW = 10;

    private static long number(NeovimSession s, String lua) throws Exception {
        return ((Number) s.lua("return " + lua)).longValue();
    }

    @Test
    void neovimRestsAfterAMessageForEveryLaststatusAndCmdheight() throws Exception {
        TestNeovim.require();
        try (NeovimSession s = NeovimSession.start(TestNeovim.PATH, List.of("--clean"))) {
            s.setEditorSizeAsync(80, 20);
            s.lua(COUNT_ROUNDS);
            for (int ch = 0; ch <= 3; ch++) {
                for (int ls = 0; ls <= 3; ls++) {
                    String options = "cmdheight=" + ch + " laststatus=" + ls;
                    s.lua("vim.api.nvim_echo({ { 'a message' } }, false, {}) return 0");
                    s.lua("vim.cmd('set " + options + "') return 0");
                    long set = number(s, "at_rest.spans");
                    // + 2: the span the options were set in does not count, only a whole one after it
                    TestWait.until("Neovim to rest with " + options,
                            () -> number(s, "at_rest.spans >= " + (set + 2) + " and at_rest.rounds or 1e6") <= FEW,
                            () -> "it goes round and round");
                }
            }
        }
    }
}
