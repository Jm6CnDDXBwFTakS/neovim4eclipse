// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.logging.Level;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/**
 * The session's half of the search highlighting ({@link SearchPort}) while Neovim waits for the rest
 * of a command: after {@code r}, or the first key of a mapping ({@code Z} of {@code ZZ}), Neovim
 * answers no API call but a few. A request sent then holds the input thread, and the key that ends
 * the wait behind it, until {@link Rpc#TIMEOUT_SEC}. Example: Eclipse changes the text (a quick fix)
 * and the user types {@code ZZ}; the editor's new visible lines were sent between the two keys, so
 * the second came 5 s late, when {@code 'timeoutlen'} had long made the first a key of its own and
 * Neovim ran its own {@code ZZ}. What the Lua does with the lines is {@code search_spec.lua}.
 */
@Tag("integration")
class NeovimSearchIntegrationTest {

    /** Runs {@code request} on a loaded document while Neovim waits after {@code r}, then ends the wait. */
    private static void whileNeovimWaits(String what, BiConsumer<NeovimSession, DocumentBuffer> request)
            throws Exception {
        TestNeovim.require();
        // The input thread logs a request that ran into the limit as "<what> failed", at FINE.
        try (ExpectedLog log = ExpectedLog.of(InputThread.class, Level.FINE);
                NeovimSession s = NeovimSession.start(TestNeovim.PATH, List.of("--clean"))) {
            DocumentBuffer doc = new DocumentBuffer("");
            s.showBuffer(doc);
            s.setBufferLines(List.of("one", "two"));
            s.inputAsync("r"); // Neovim waits for the character to replace with
            s.queuedWorkDone().get(TestWait.millis(), TimeUnit.MILLISECONDS);
            request.accept(s, doc);
            s.inputAsync("Q");
            s.queuedWorkDone().get(TestWait.millis(), TimeUnit.MILLISECONDS);
            assertEquals("Qne", s.lua("return vim.api.nvim_get_current_line()"), "the key ended the r");
            log.assertNotLoggedAtOrAbove(Level.FINE, what + " failed");
        }
    }

    @Test
    void theVisibleLinesAreSentAfterTheKeyThatEndsACommand() throws Exception {
        whileNeovimWaits("search view", (s, doc) -> s.setSearchViewAsync(doc, 1, 2));
    }

    @Test
    void theMatchesAreAskedForAgainAfterTheKeyThatEndsACommand() throws Exception {
        whileNeovimWaits("search matches again for ", (s, doc) -> s.resendSearchAsync(doc));
    }
}
