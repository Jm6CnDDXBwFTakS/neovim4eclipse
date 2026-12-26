// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/**
 * Work the editor queues while Neovim waits for the rest of a command ({@code NeovimSession.submit}).
 *
 * <p>After {@code r}, {@code f} or {@code "} Neovim answers no request until the next key. Work that
 * asked it something then kept the input thread for {@link Rpc#TIMEOUT_SEC}, and the user's next key
 * behind it: {@code f}, a turn of the wheel, {@code x}, and the {@code x} came 5 s late. Such work is
 * held, and runs once the wait ends. (Most tests type {@code r}, whose edit shows when it ended.)
 *
 * <p>No test here measures time. A question that ran into the limit shows in its answer (an error in
 * place of the value), in the log, or in the order things happened.
 */
@Tag("integration")
class NeovimHeldWorkIntegrationTest {

    private static NeovimSession start() throws Exception {
        TestNeovim.require();
        return NeovimSession.start(TestNeovim.PATH, List.of("--clean"));
    }

    /** Waits until the input thread has taken everything queued so far (held work counts as taken). */
    private static void queueTaken(NeovimSession s) throws Exception {
        s.queuedWorkDone().get(TestWait.millis(), TimeUnit.MILLISECONDS);
    }

    private static CompletableFuture<String> eval(NeovimSession s, String expression) {
        CompletableFuture<String> answer = new CompletableFuture<>();
        s.evalAsync(expression, answer::complete);
        return answer;
    }

    private static String value(CompletableFuture<String> answer) throws Exception {
        return answer.get(TestWait.millis(), TimeUnit.MILLISECONDS);
    }

    /** The answer is from after the key that ended the wait, so the question was asked only then. */
    @Test
    void aQuestionIsAskedAfterTheKeyThatEndsTheWait() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            s.inputAsync("r");
            CompletableFuture<String> line = eval(s, "getline(1)");
            queueTaken(s);
            assertFalse(line.isDone(), "held: Neovim would not answer");
            s.inputAsync("Q");
            assertEquals("Qne", value(line));
        }
    }

    /** The editor's own requests: the wheel, the scroll bar, the theme, the project's folders, a message. */
    @Test
    void whatTheEditorSendsWaitsForTheKeyToo() throws Exception {
        // A request that ran into the limit is logged as "<what> failed", at FINE: by the input thread
        // when run at once, by the session when held.
        try (ExpectedLog log = ExpectedLog.of(InputThread.class, Level.FINE);
                ExpectedLog heldLog = ExpectedLog.of(NeovimSession.class, Level.FINE);
                NeovimSession s = start()) {
            DocumentBuffer doc = new DocumentBuffer("");
            s.showBuffer(doc);
            s.setBufferLines(Collections.nCopies(200, "one"));
            s.lua("vim.o.background = 'light'");
            s.inputAsync("r");
            s.scrollLinesAsync(doc, 3, 200);
            s.scrollColumnsAsync(doc, 1);
            s.scrollToAsync(doc, 20, 0);
            s.setTopLineAsync(doc, 20, 0);
            s.setBackgroundAsync(true);
            s.setProjectFoldersAsync(List.of("/project"));
            s.echoAsync("a message", false);
            s.returnToAttachedBufferAsync();
            s.inputAsync("Q");
            queueTaken(s);
            assertEquals("Qne", s.lua("return vim.fn.getline(1)"), "the key ended the r, on the line it was typed on");
            assertEquals("dark", s.lua("return vim.o.background"), "held, not lost");
            assertEquals(20L, ((Number) s.lua("return vim.fn.line('w0')")).longValue(), "the scroll too");
            log.assertNotLoggedAtOrAbove(Level.FINE, "failed");
            heldLog.assertNotLoggedAtOrAbove(Level.FINE, "failed");
        }
    }

    /**
     * The question the command-line window's {@code BufEnter} asks ({@code DocumentBuffers.returnFromEnter})
     * is queued behind keys typed ahead: with {@code q:"} typed at once, behind the {@code "}. It failed
     * after 5 s then, was taken for "Neovim is elsewhere", and Neovim was sent back out of the window.
     */
    @Test
    void theCommandLineWindowStaysWhenItsQuestionMeetsAWaitingNeovim() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("vim.fn.histadd(':', 'let g:ran = 1')");
            // One mapping, so that Neovim has all three keys at once: the question always comes after the ".
            s.lua("vim.keymap.set('n', '<F5>', 'q:\"')");
            s.inputAsync("<F5>");
            queueTaken(s); // the BufEnter was reported before the mode that ended this key's work
            s.inputAsync("a");
            CompletableFuture<String> window = eval(s, "win_gettype()");
            assertEquals("command", value(window));
        }
    }

    /**
     * A paste stays in order with the keys. The {@code j} may begin the mapping, so Neovim waits
     * {@code 'timeoutlen'}; were the paste held then, the Enter would go past it and run the line
     * without it, and the text would land in the document.
     */
    @Test
    void aPasteIntoTheCommandLineIsNotOvertakenByEnter() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            s.lua("vim.o.timeoutlen = 500 vim.keymap.set('c', 'jk', '<Esc>')");
            for (String key : List.of(":", "l", "e", "t", "<Space>", "g", ":", "p", "=", "'", "j")) {
                s.inputAsync(key);
            }
            s.pasteAsync("XYZ'");
            s.inputAsync("<CR>");
            assertEquals("jXYZ", value(eval(s, "get(g:, 'p', 'not set')")));
            assertEquals(List.of("one", "two"), s.getBufferLines());
        }
    }

    /**
     * A wait can end with no key: the first key of a mapping waits only {@code 'timeoutlen'}. Held
     * work then runs without another key or request ({@code NeovimSession.askForWake}); it would else
     * stay until the next one, as a turn of the wheel that does nothing.
     */
    @Test
    void heldWorkRunsWhenTheWaitEndsWithNoKey() throws Exception {
        try (NeovimSession s = start()) {
            // Long enough that the question below finds Neovim waiting, short enough to wait for. (On a
            // machine so slow that it does not, the test passes without having tested the wake.)
            s.lua("vim.o.timeoutlen = 500 vim.keymap.set('n', '<Space>a', '<Nop>')");
            s.inputAsync("<Space>");
            assertEquals("n", value(eval(s, "mode()")));
        }
    }

    /** Two waits in a row, typed ahead: each question is answered between its own wait and the next. */
    @Test
    void eachWaitReleasesItsOwnWork() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            s.inputAsync("r");
            CompletableFuture<String> line = eval(s, "getline(1)");
            s.inputAsync("Q");
            s.inputAsync("l");
            s.inputAsync("r");
            CompletableFuture<String> second = eval(s, "getline(1)");
            s.inputAsync("R");
            assertEquals("Qne", value(line), "between the two");
            assertEquals("QRe", value(second));
        }
    }

    /** All held work runs in the order it was queued, whatever kind it is. */
    @Test
    void heldWorkKeepsItsOrder() throws Exception {
        List<String> ran = Collections.synchronizedList(new ArrayList<>());
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            s.inputAsync("r");
            s.evalAsync("1", x -> ran.add("question 1"));
            s.runAsync("document work", () -> ran.add("document work"));
            s.evalAsync("2", x -> ran.add("question 2"));
            queueTaken(s);
            assertEquals(List.of(), ran);
            s.inputAsync("Q");
            queueTaken(s);
            assertEquals(List.of("question 1", "document work", "question 2"), ran);
        }
    }

    /**
     * Only document work counts as such: while it is held, a synchronizer with an unsent change drops
     * Neovim's ({@code BufferSynchronizer.onNeovimBufferChange}), and a held scroll must cost no edit.
     */
    @Test
    void onlyHeldDocumentWorkIsReportedToTheSynchronizers() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            s.inputAsync("r");
            CompletableFuture<String> scroll = eval(s, "1");
            queueTaken(s);
            assertFalse(scroll.isDone(), "held");
            assertFalse(s.isHoldingDocumentWork(), "a question is no document work");
            CompletableFuture<Boolean> whileItRan = new CompletableFuture<>();
            s.runAsync("a push", () -> whileItRan.complete(s.isHoldingDocumentWork()));
            queueTaken(s);
            assertTrue(s.isHoldingDocumentWork(), "a push is");
            s.inputAsync("Q");
            queueTaken(s);
            assertEquals(Boolean.FALSE, whileItRan.get(TestWait.millis(), TimeUnit.MILLISECONDS), "not held any more as it runs");
            assertFalse(s.isHoldingDocumentWork());
        }
    }

    /** A click mid-command is dropped, as Neovim's own mouse does, but not one into an editor that is still to attach. */
    @Test
    void aClickMidCommandIsDroppedUnlessItFollowsHeldDocumentWork() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two", "three"));
            s.setCursor(1, 0);
            s.inputAsync("r");
            s.setCursorAsync(3, 2);
            s.inputAsync("Q");
            assertEquals("1", value(eval(s, "line('.')")), "dropped");
            s.inputAsync("r");
            s.runAsync("another editor attaches", () -> { });
            s.setCursorAsync(3, 2);
            s.inputAsync("R");
            assertEquals("3", value(eval(s, "line('.')")), "after the attach, where the user clicked");
            assertEquals("Rne", s.lua("return vim.fn.getline(1)"), "the r was finished where it was typed");
        }
    }
}
