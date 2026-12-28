// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.stream.Collectors;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.Mode;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.RpcChannel;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimExecutable;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.BlockSelection;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CommandWindowView;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.GridSnapshot;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.Indentation;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.InsertReplay;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PageBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.ViewText;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Runs against a real {@code nvim}. Skipped automatically when none is on the PATH
 * (override with {@code -Dnvim.path=/path/to/nvim}). Replaces the old {@code docs/SmokeTest.java}.
 *
 * <p>These tests were written without a Neovim available to the author; if one fails, check the
 * assertion against real Neovim behavior before assuming a product bug.
 */
@Tag("integration")
class NeovimSessionIntegrationTest {

    private static final String NVIM = TestNeovim.PATH;

    /**
     * How long a test waits for Neovim to get somewhere. Generous, because a loaded machine (a busy
     * CI runner) can take seconds; a passing test never waits that long. 15 s unless
     * {@code -Dtest.wait.seconds} says otherwise (see {@link TestWait}).
     */
    private static final long WAIT_MS = TestWait.millis();

    private static NeovimSession start() throws Exception {
        return start(List.of("--clean"));
    }

    private static NeovimSession start(List<String> args) throws Exception {
        TestNeovim.require();
        return NeovimSession.start(NVIM, args);
    }

    // ---- errors in the user's configuration ----

    /**
     * A typo in init.lua once made Neovim wait at a "Press ENTER" prompt Eclipse does not show, and
     * the start timed out. With ext_messages there is no prompt: Neovim starts (without that
     * init.lua: a syntax error stops all of it), and the error is reported.
     */
    @Test
    void aSyntaxErrorInTheConfigurationIsReportedAndNeovimStartsAnyway(@TempDir Path dir) throws Exception {
        Path init = dir.resolve("init.lua");
        Files.writeString(init, "vim.g.before = 1\nnnoremap ; :\n");
        try (ExpectedLog log = ExpectedLog.of(NeovimConnection.class);
                NeovimSession s = start(List.of("-u", init.toString()))) {
            assertTrue(s.startupErrors().contains("E5112"), s.startupErrors());
            log.assertLogged(Level.WARNING, "Neovim's configuration reported errors while starting");
            s.setBufferLines(List.of("one", "two"));
            keys(s, "d", "d");
            assertEquals(List.of("two"), s.getBufferLines(), "Neovim works after the error");
            assertEquals(0L, ((Number) s.lua("return vim.g.before or 0")).longValue(), "a syntax error runs nothing");
        }
    }

    /** A runtime error keeps what ran before it, as in a terminal. */
    @Test
    void aRuntimeErrorKeepsWhatRanBeforeIt(@TempDir Path dir) throws Exception {
        Path init = dir.resolve("init.lua");
        Files.writeString(init, "vim.g.before = 1\nerror('boom from init (expected by the test)')\nvim.g.after = 1\n");
        try (ExpectedLog log = ExpectedLog.of(NeovimConnection.class);
                NeovimSession s = start(List.of("-u", init.toString()))) {
            assertTrue(s.startupErrors().contains("boom from init"), s.startupErrors());
            log.assertLogged(Level.WARNING, "Neovim's configuration reported errors while starting");
            assertEquals(1L, ((Number) s.lua("return vim.g.before or 0")).longValue());
            assertEquals(0L, ((Number) s.lua("return vim.g.after or 0")).longValue());
        }
    }

    @Test
    void aCleanStartReportsNoErrors() throws Exception {
        try (NeovimSession s = start()) {
            assertEquals("", s.startupErrors());
        }
    }

    /**
     * Keys reach Neovim one by one through the session, special keys included, and what they do
     * comes back: the cursor and the text. Every key outside insert mode goes to Neovim as it is (no
     * key grammar in Java any more), so this is the one check of that path; what each key does is
     * Neovim's own behavior, not tested here (it used to be, a test per motion, paste and undo).
     */
    @Test
    void keysReachNeovimAndTheCursorAndTextComeBack() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b", "c"));
            keys(s, "g", "g", "j");
            assertEquals(2, s.getCursor().line1Based(), "gg, j");
            keys(s, "y", "y", "2", "p");
            assertEquals(List.of("a", "b", "b", "b", "c"), s.getBufferLines(), "a counted linewise paste");
            keys(s, "d", "d", ".");
            assertEquals(List.of("a", "b", "c"), s.getBufferLines(), "dd and its dot repeat");
            keys(s, "u");
            assertEquals(List.of("a", "b", "b", "c"), s.getBufferLines(), "undo");
            keys(s, "G", "<C-o>"); // a special key: back through the jump list
            assertEquals(3, s.getCursor().line1Based());
        }
    }

    /**
     * Regression: after f/F/t/r or the first g of gg, Neovim waits for another character and
     * defers most API calls. Polling state then used to cost the full 5 s RPC timeout per command.
     *
     * <p>The seven keys are compared with seven keys that leave nothing pending, timed just before,
     * rather than with a fixed limit: on a loaded machine seven plain keys alone can take seconds.
     * One stall would add 5 s; the 4 s margin allows for the load changing between the two.
     *
     * <p>Tagged {@code timeoutReliant}: it measures time, so a busy machine can fail it with nothing
     * wrong, and only {@code -PtimeoutReliant} runs it (CONTRIBUTING.md, "Tests on a loaded machine").
     * The decision it guards is checked without a clock in {@code KeyInputTest}
     * ({@code whileNeovimWaitsForTheRestOfACommandNothingIsAsked}), and that Neovim reports the wait
     * in {@code NeovimApiIntegrationTest} and {@link #waitingForACharacterShowsTheKeyInTheCommandArea}.
     */
    @Test
    @Tag("timeoutReliant")
    void pendingCommandsDoNotStallTheInputThread() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("hello world", "second line", "third line"));
            long plainMs = millisToType(s, "l", "l", "G", "k", "k", "h", "0");
            long pendingMs = millisToType(s, "f", "o", "G", "g", "g", "F", "o"); // fo, G, gg, Fo
            assertTrue(pendingMs < plainMs + 4000,
                    "pending commands took " + pendingMs + " ms, plain keys " + plainMs + " ms");
            assertEquals(1, s.getCursor().line1Based());
        }
    }

    private static long millisToType(NeovimSession s, String... keys) throws Exception {
        long start = System.nanoTime();
        keys(s, keys);
        return (System.nanoTime() - start) / 1_000_000;
    }

    // ---- status bar parts ----

    /**
     * Each key's snapshot brings the current window's status line ({@code LuaScripts.STATUS_LINE}),
     * Neovim's default format with the buffer's name; {@code :set laststatus=0} takes it away.
     */
    @Test
    void theCurrentWindowsStatusLineComesWithTheKeys() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            List<GridSnapshot> seen = new CopyOnWriteArrayList<>();
            s.addStatusLineListener(seen::add);
            keys(s, ":", "s", "e", "t", " ", "l", "s", "=", "2", "<CR>", "j");
            waitFor(() -> seen.stream().anyMatch(l -> l.height() == 1 && l.row(0).contains("2,1")), "status line: " + seen);
            keys(s, ":", "s", "e", "t", " ", "l", "s", "=", "0", "<CR>", "k");
            waitFor(() -> !seen.isEmpty() && seen.get(seen.size() - 1).height() == 0, "no status line: " + seen);
        }
    }

    // ---- keys handed to the IDE, command output ----

    /**
     * The safety net of {@link NeovimSession#setCursor}: a line past Neovim's last one puts the
     * cursor at the end of the last line (normal mode: on its last character), and the session
     * remembers that place; any other refusal is still an error.
     */
    @Test
    void aCursorPastTheLastLineGoesToTheEndOfIt() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("alpha", "beté"));
            s.setCursor(5, 0);
            assertEquals(new CursorPos(2, 3), s.getCursor(), "on the é, its last character (bytes 3 and 4)");
            assertThrows(Exception.class, () -> s.setCursor(0, 0), "line 0 is no line past the end");
        }
    }

    /** Neovim's own gd, for files without Open Declaration: the mapping is bypassed. */
    @Test
    void neovimsOwnGdJumpsToTheFirstUseOfTheWord() throws Exception {
        try (NeovimSession s = start()) {
            List<IdeAction> actions = new CopyOnWriteArrayList<>();
            s.addIdeActionListener(actions::add);
            s.setBufferLines(List.of("int x = 1;", "y = x;"));
            s.setCursor(2, 4); // on the x of "y = x;"
            s.normalAsync("gd");
            waitFor(() -> {
                try {
                    return s.getCursor().equals(new CursorPos(1, 4));
                } catch (Exception e) {
                    return false;
                }
            }, "the cursor on the first x");
            assertTrue(actions.isEmpty(), "the plug-in's gd mapping must not run: " + actions);
        }
    }

    /**
     * Neovim's own {@code gd} with nothing under the cursor fails as it does when typed: the error
     * ({@code E349: No identifier under cursor}) is shown by Neovim as an error, and Neovim
     * keeps it in {@code :messages}, because the script echoes it with {@code err = true}.
     */
    @Test
    void anErrorOfNeovimsOwnKeyIsShownAsAnError() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of(""));
            s.normalAsync("gd");
            waitFor(() -> Ui2Text.shown(s).contains("E349: No identifier under cursor"),
                    "E349 shown by Neovim, without the \"Vim:\" prefix pcall adds");
            assertFalse(Ui2Text.shown(s).contains("Vim:E349"));
            String history = (String) s.lua("return vim.api.nvim_exec2('messages', { output = true }).output");
            assertTrue(history.contains("E349: No identifier under cursor"), "kept in :messages: " + history);
        }
    }

    // Commands Eclipse carries out (LuaScripts.HOST_COMMANDS) are tested in Lua, without the session:
    // src/test/lua/host_commands_spec.lua (run by LuaScriptsInNeovimTest).

    // ---- messages: Neovim shows them itself, in ui2's windows (LuaScripts.UI2) ----

    /**
     * A typed command's output and its errors are shown by Neovim; the command is typed as written,
     * so the history has it without {@code :silent}.
     */
    @Test
    void typedCommandsShowWhatTheyPrint() throws Exception {
        try (NeovimSession s = start()) {
            s.commandAsync("echo 'hello from' 'neovim'");
            waitFor(() -> Ui2Text.shown(s).contains("hello from neovim"), "the echo");
            s.commandAsync("nosuchcommand");
            waitFor(() -> Ui2Text.shown(s).contains("E492: Not an editor command: nosuchcommand"), "the error");
            s.commandAsync("let g:x = 1");
            s.commandAsync("echo 'done'");
            waitFor(() -> Ui2Text.shown(s).contains("done"), "the last command's message");
            assertEquals("1", String.valueOf(s.lua("return vim.g.x")));
            assertEquals("echo 'done'", String.valueOf(s.lua("return vim.fn.histget(':', -1)")),
                    "the command is typed, so it is in the history as written");
        }
    }

    /** A listing is typed like every other command, so {@code @:} repeats it; Neovim shows it. */
    @Test
    void aListingIsShownAndIsInTheHistory() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("vim.api.nvim_create_buf(true, true); vim.api.nvim_create_buf(true, true)");
            s.commandAsync("ls!");
            waitFor(() -> Ui2Text.shown(s).contains("line 1"), "the buffer list");
            assertEquals("ls!", String.valueOf(s.lua("return vim.fn.histget(':', -1)")));
        }
    }

    /**
     * A shell command's output is shown by Neovim, one line per line: no {@code \r} left from
     * Windows' {@code \r\n}.
     */
    @Test
    void shellCommandOutputIsShownWithoutCarriageReturns() throws Exception {
        try (NeovimSession s = start()) {
            s.commandAsync(PlatformUtil.isWindows() ? "!echo shellout& echo second" : "!echo shellout; echo second");
            waitFor(() -> Ui2Text.shown(s).contains("second"), "the shell command's output");
            assertFalse(Ui2Text.shown(s).contains("\r"), "no carriage return");
        }
    }

    /**
     * Long output leaves Neovim ready for the next key: ui2 has no "Press ENTER" or "-- More --"
     * prompt to wait at; what does not fit is collapsed, and {@code g<} shows it whole.
     */
    @Test
    void longOutputLeavesNoPrompt() throws Exception {
        try (NeovimSession s = start()) {
            s.commandAsync("echo join(range(300), \"\\n\")");
            waitFor(() -> Ui2Text.shown(s).contains("299"), "the output");
            String mode = String.valueOf(s.lua("return vim.api.nvim_get_mode().mode"));
            assertEquals("n", mode, "no hit-enter (r) or more (rm) prompt");
        }
    }

    /**
     * The plug-in redirects nothing itself, so the user's {@code :redir} simply works.
     * {@code g:mine} is set only by {@code :redir END}, the last queued command, so the test waits
     * for the variable.
     */
    @Test
    void aTypedRedirCollectsWhatIsPrinted() throws Exception {
        try (NeovimSession s = start()) {
            s.commandAsync("redir => g:mine");
            s.commandAsync("echo 'kept'");
            s.commandAsync("redir END");
            waitFor(() -> String.valueOf(uncheckedLua(s, "return vim.g.mine")).contains("kept"),
                    "the user's :redir to collect the echo");
        }
    }

    private static Object uncheckedLua(NeovimSession s, String code) {
        try {
            return s.lua(code);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@code :messages} goes to a page editor, its errors marked ({@code LuaScripts.UI2} takes it
     * from ui2), and ui2's pager is not entered.
     */
    @Test
    void theMessageHistoryGoesToTheViewWithItsErrorsMarked() throws Exception {
        try (NeovimSession s = start()) {
            List<ViewText> texts = new CopyOnWriteArrayList<>();
            s.addViewContentListener(c -> {
                if (c instanceof ViewText t) {
                    texts.add(t);
                }
            });
            s.commandAsync("echomsg 'remember me'");
            s.commandAsync("lua vim.api.nvim_echo({ { 'E999: made up' } }, true, { err = true })");
            s.commandAsync("messages");
            waitFor(() -> !texts.isEmpty(), "the history");
            ViewText text = texts.get(0);
            assertEquals(ViewText.MESSAGES, text.title());
            int remembered = text.lines().indexOf("remember me");
            int error = text.lines().indexOf("E999: made up");
            assertTrue(remembered >= 0 && error > remembered, "the history: " + text.lines());
            assertTrue(text.highlights().contains(new ViewText.LineHighlight(error, "ErrorMsg")), text.highlights().toString());
            assertTrue(text.highlights().stream().noneMatch(h -> h.line() == remembered), "a plain message stays plain");
            NeovimBarrier.pass(s);
            assertTrue(Boolean.TRUE.equals(s.lua("return vim.api.nvim_get_current_win() ~= require('vim._core.ui2').wins.pager")),
                    "ui2's pager not entered");
        }
    }

    /** An empty history shows nothing, as in Vim: no empty view that takes the keyboard. */
    @Test
    void anEmptyHistoryOpensNothing() throws Exception {
        try (NeovimSession s = start()) {
            List<ViewText> texts = new CopyOnWriteArrayList<>();
            s.addViewContentListener(c -> {
                if (c instanceof ViewText t) {
                    texts.add(t);
                }
            });
            s.commandAsync("messages clear");
            s.commandAsync("messages");
            NeovimBarrier.pass(s);
            assertEquals(List.of(), texts);
        }
    }

    /**
     * {@code :checkhealth}'s report goes to a page editor too: its buffer, taken from its window by
     * the {@code WinNew} net and kept (unlisted, so {@code :ls} never lists {@code health://}).
     */
    @Test
    void aCheckhealthReportGoesToTheView() throws Exception {
        try (NeovimSession s = start()) {
            List<PageBuffer> pages = pagesOf(s);
            s.commandAsync("checkhealth vim.health");
            waitFor(() -> !pages.isEmpty(), "the report");
            PageBuffer page = pages.get(0);
            assertEquals(PageBuffer.CHECKHEALTH, page.title());
            assertEquals(1, page.line());
            assertTrue(linesOf(s, page).contains("vim.health"), linesOf(s, page));
            assertEquals(false, s.lua("return vim.bo[" + page.buffer() + "].buflisted"), "unlisted");
        }
    }

    /**
     * {@code :help} goes to a page editor: the help buffer, taken from its window by the
     * {@code WinNew} net, and the topic's line.
     */
    @Test
    void aHelpPageGoesToTheView() throws Exception {
        try (NeovimSession s = start()) {
            List<PageBuffer> pages = pagesOf(s);
            s.commandAsync("help help-context");
            waitFor(() -> !pages.isEmpty(), "the page");
            PageBuffer page = pages.get(0);
            assertEquals(PageBuffer.HELP, page.title());
            assertEquals("helphelp.txt", s.lua("return vim.fn.fnamemodify(vim.api.nvim_buf_get_name(" + page.buffer() + "), ':t')"));
            assertTrue(page.line() > 1, "the topic's line: " + page.line());
        }
    }

    /** {@code :checkhealth neovim4eclipse}: the plug-in's own check, registered after the start. */
    @Test
    void thePluginsOwnHealthCheckReports(@TempDir Path runtime) throws Exception {
        try (NeovimSession s = start()) {
            s.installHealthCheckAsync(runtime, new HealthCheck.Info(false, "0.2.27", "4.38.0"));
            List<PageBuffer> pages = pagesOf(s);
            s.commandAsync("checkhealth neovim4eclipse");
            waitFor(() -> !pages.isEmpty(), "the report");
            String report = linesOf(s, pages.get(0));
            assertTrue(report.contains("OK Neovim " + s.neovimVersion()), report);
            assertTrue(report.contains("WARNING A Neovim program of your own"), report);
            assertTrue(report.contains("Neovim for Eclipse 0.2.27"), report);
            assertTrue(report.contains("Eclipse 4.38.0"), report);
            assertTrue(report.contains("OK Modelines are off"), report);
            assertTrue(report.contains("OK The term:// reader is off"), report);
        }
    }

    /** {@code :help neovim4eclipse}: the plug-in's own page, found through the tags written beside it. */
    @Test
    void thePluginsOwnHelpPageIsFound(@TempDir Path runtime) throws Exception {
        try (NeovimSession s = start()) {
            s.installHealthCheckAsync(runtime, new HealthCheck.Info(false, "0.2.28", ""));
            List<PageBuffer> pages = pagesOf(s);
            s.commandAsync("help neovim4eclipse");
            waitFor(() -> !pages.isEmpty(), "the page");
            assertEquals("neovim4eclipse.txt",
                    s.lua("return vim.fn.fnamemodify(vim.api.nvim_buf_get_name(" + pages.get(0).buffer() + "), ':t')"));
        }
    }

    /** The page buffers {@code s} hands to page editors, as they come. */
    private static List<PageBuffer> pagesOf(NeovimSession s) {
        List<PageBuffer> pages = new CopyOnWriteArrayList<>();
        s.addViewContentListener(c -> {
            if (c instanceof PageBuffer page) {
                pages.add(page);
            }
        });
        return pages;
    }

    /**
     * The text of {@code page}'s buffer, its lines joined, once its checks are done: Neovim runs
     * them after {@code :checkhealth} and gives the report its filetype when the last one ends.
     */
    private static String linesOf(NeovimSession s, PageBuffer page) throws Exception {
        waitFor(() -> {
            try {
                return "checkhealth".equals(s.lua("return vim.bo[" + page.buffer() + "].filetype"));
            } catch (Exception e) {
                return false;
            }
        }, "the checks to end");
        return String.valueOf(s.lua("return table.concat(vim.api.nvim_buf_get_lines(" + page.buffer() + ", 0, -1, false), '\\n')"));
    }

    /**
     * A message no command waits for, from a timer, is still shown: the case of the diagnostics'
     * jump message, which Neovim echoes later, with vim.schedule.
     */
    @Test
    void aLaterMessageFromATimerIsShown() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("vim.defer_fn(function() vim.api.nvim_echo({ { 'from a timer' } }, false, {}) end, 50)");
            waitFor(() -> Ui2Text.shown(s).contains("from a timer"), "the timer's message");
        }
    }

    // ---- indentation ----

    @Test
    void oAndOIndentInsideBracesWithTabs() throws Exception {
        try (NeovimSession s = start()) {
            s.setIndentation(4, new Indentation(true, 4, true));
            s.setBufferLines(List.of("class A {", "\tvoid f() {", "\t}", "}"));
            s.setCursor(2, 0);
            keys(s, "o", "x", "(", ")", ";", "<Esc>");
            assertEquals(List.of("class A {", "\tvoid f() {", "\t\tx();", "\t}", "}"), s.getBufferLines());
            s.setCursor(4, 0); // the method's closing brace
            keys(s, "O", "y", ";", "<Esc>");
            assertEquals("\t\ty;", s.getBufferLines().get(3));
        }
    }

    @Test
    void oIndentsWithTheDetectedSpaceWidth() throws Exception {
        try (NeovimSession s = start()) {
            s.setIndentation(4, new Indentation(false, 2, true));
            s.setBufferLines(List.of("function f() {", "  if (a) {", "  }", "}"));
            s.setCursor(2, 0);
            keys(s, "o", "g", "(", ")", ";", "<Esc>");
            assertEquals("    g();", s.getBufferLines().get(2));
            keys(s, ">", ">");
            assertEquals("      g();", s.getBufferLines().get(2), ">> shifts by one detected level");
        }
    }

    // ---- the mouse (Neovim's own, see LuaScripts.MOUSE) ----

    /** Presses and releases the left button {@code times} times on line {@code line1}, byte {@code col0}. */
    private static void click(NeovimSession s, int line1, int col0, int times, String modifiers) throws Exception {
        for (int i = 0; i < times; i++) {
            s.mouse(new MouseInput(MouseInput.Action.PRESS, modifiers, line1, col0));
            s.mouse(new MouseInput(MouseInput.Action.RELEASE, modifiers, line1, col0));
        }
    }

    private static VisualSelection lastSelection(List<VisualSelection> seen) {
        return seen.isEmpty() ? VisualSelection.none() : seen.get(seen.size() - 1);
    }

    @Test
    void aClickMovesTheCursorEvenToALineOffNeovimsScreen() throws Exception {
        try (NeovimSession s = start()) {
            List<String> lines = new java.util.ArrayList<>();
            for (int i = 1; i <= 300; i++) {
                lines.add("line " + i);
            }
            s.setBufferLines(lines);
            click(s, 3, 2, 1, "");
            assertEquals(new CursorPos(3, 2), s.getLastCursor());
            click(s, 250, 1, 1, ""); // Neovim's window shows 40 lines: the script scrolls it
            assertEquals(new CursorPos(250, 1), s.getLastCursor());
            assertEquals("n", s.getMode());
        }
    }

    /**
     * Neovim counts a press as a double or triple click when it comes within {@code 'mousetime'}
     * of the one before, at the same place. The default, 500 ms, is too short on a loaded machine,
     * where one press can take a second to arrive, so the test allows 10 s. The triple click is on
     * another line, so it counts from one again without waiting out {@code 'mousetime'}.
     */
    @Test
    void aDoubleClickSelectsAWordAndATripleClickTheLine() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("vim.o.mousetime = 10000");
            s.setBufferLines(List.of("alpha beta gamma", "second"));
            List<VisualSelection> seen = new CopyOnWriteArrayList<>();
            s.addSelectionListener(seen::add);
            click(s, 1, 7, 2, "");
            assertEquals("v", s.getMode());
            assertEquals(6, lastSelection(seen).startCol0Based());
            assertEquals(9, lastSelection(seen).endCol0Based(), "beta");
            keys(s, "<Esc>");
            click(s, 2, 1, 3, "");
            assertTrue(lastSelection(seen).isLineWise(), "mode=" + s.getMode());
        }
    }

    @Test
    void aDragSelectsFromThePressToTheRelease() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abcd", "efgh", "ijkl"));
            List<VisualSelection> seen = new CopyOnWriteArrayList<>();
            s.addSelectionListener(seen::add);
            s.mouse(new MouseInput(MouseInput.Action.PRESS, "", 1, 1));
            s.mouse(new MouseInput(MouseInput.Action.DRAG, "", 2, 0));
            s.mouse(new MouseInput(MouseInput.Action.DRAG, "", 3, 2));
            s.mouse(new MouseInput(MouseInput.Action.RELEASE, "", 3, 2));
            VisualSelection last = lastSelection(seen);
            assertEquals("v", last.mode());
            assertEquals(List.of(1, 1, 3, 2), List.of(last.startLine1Based(), last.startCol0Based(),
                    last.endLine1Based(), last.endCol0Based()));
            keys(s, "d");
            assertEquals(List.of("al"), s.getBufferLines(), "d deletes what the drag selected");
        }
    }

    @Test
    void shiftClickExtendsTheSelection() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abcd", "efgh", "ijkl"));
            List<VisualSelection> seen = new CopyOnWriteArrayList<>();
            s.addSelectionListener(seen::add);
            click(s, 1, 1, 1, "");
            click(s, 2, 2, 1, "S");
            assertEquals("v", s.getMode());
            assertEquals(List.of(1, 1, 2, 2), List.of(lastSelection(seen).startLine1Based(),
                    lastSelection(seen).startCol0Based(), lastSelection(seen).endLine1Based(),
                    lastSelection(seen).endCol0Based()));
        }
    }

    /** With {@code 'mouse'} off Neovim ignores the mouse; a click then still moves the cursor. */
    @Test
    void withoutMouseAClickOnlyMovesTheCursor() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("alpha beta", "second"));
            s.lua("vim.o.mouse = ''");
            click(s, 1, 7, 2, "");
            assertEquals("n", s.getMode());
            assertEquals(new CursorPos(1, 7), s.getLastCursor());
        }
    }

    /** The grid of the one plug-in's float that takes the mouse, once it is reported. */
    private static int mouseGridOfTheFloat(NeovimSession s) throws Exception {
        waitFor(() -> s.floatingWindows().stream().anyMatch(f -> f.mouseGrid() != -1), "the float reported");
        return s.floatingWindows().stream().filter(f -> f.mouseGrid() != -1).findFirst().orElseThrow().mouseGrid();
    }

    /** A click on {@code row} of {@code grid}, as the float's canvas sends it, handled by Neovim once this returns. */
    private static void floatClick(NeovimSession s, int grid, int row) throws Exception {
        s.floatMouseAsync(grid, "left", "press", "", row, 1);
        s.floatMouseAsync(grid, "left", "release", "", row, 1);
        NeovimBarrier.pass(s);
    }

    /**
     * {@code 'mouse'} decides, by the mode at each key, as in a terminal: a mode it leaves out gets
     * no click or wheel on a floating window, and the same holds in the float's own insert.
     */
    @Test
    void aFloatsMouseFollowsTheMouseOption() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("""
                    local b = vim.api.nvim_create_buf(false, true)
                    local lines = {}
                    for i = 1, 40 do lines[i] = 'entry ' .. i end
                    vim.api.nvim_buf_set_lines(b, 0, -1, false, lines)
                    vim.g.float = vim.api.nvim_open_win(b, false,
                      { relative = 'editor', row = 1, col = 2, width = 20, height = 5 })
                    """);
            int grid = mouseGridOfTheFloat(s);
            String top = "return vim.fn.line('w0', vim.g.float)";
            String inFloat = "return vim.api.nvim_get_current_win() == vim.g.float";

            for (String without : List.of("", "vic")) { // no n: Normal mode gets nothing
                s.lua("vim.o.mouse = '" + without + "'");
                s.floatMouseAsync(grid, "wheel", "down", "", 1, 1);
                floatClick(s, grid, 2);
                assertEquals(1L, s.lua(top), "'mouse' " + without + ": not scrolled");
                assertEquals(false, s.lua(inFloat), "'mouse' " + without + ": not entered");
            }

            s.lua("vim.o.mouse = 'n'");
            s.floatMouseAsync(grid, "wheel", "down", "", 1, 1);
            NeovimBarrier.pass(s);
            assertTrue(((Number) s.lua(top)).longValue() > 1, "with n: scrolled");
            floatClick(s, grid, 2);
            assertEquals(true, s.lua(inFloat), "with n: entered");

            s.input("i");
            waitFor(() -> "i".equals(s.getMode()), "the float's insert");
            Object line = s.lua("return vim.api.nvim_win_get_cursor(0)[1]");
            floatClick(s, grid, 0); // 'mouse' is still n
            assertEquals(line, s.lua("return vim.api.nvim_win_get_cursor(0)[1]"), "Insert mode left out");
            s.lua("vim.o.mouse = 'i'");
            floatClick(s, grid, 0);
            assertNotEquals(line, s.lua("return vim.api.nvim_win_get_cursor(0)[1]"), "with i: the click lands");
        }
    }

    /**
     * A click in a mode {@code 'mouse'} leaves out does not reach a mapping of it, as in a
     * terminal. The mapping here changes the text, so a click that got through would show.
     */
    @Test
    void aMappingOfTheMouseDoesNotRunInAModeTheOptionLeavesOut() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("alpha beta"));
            s.lua("""
                    vim.keymap.set('n', '<LeftMouse>', 'x')
                    vim.o.mouse = 'vi'
                    local b = vim.api.nvim_create_buf(false, true)
                    vim.api.nvim_buf_set_lines(b, 0, -1, false, { 'one', 'two', 'three' })
                    vim.g.float = vim.api.nvim_open_win(b, false,
                      { relative = 'editor', row = 1, col = 2, width = 20, height = 3 })
                    """);
            floatClick(s, mouseGridOfTheFloat(s), 1);
            assertEquals("alpha beta", s.lua("return vim.api.nvim_buf_get_lines(0, 0, 1, false)[1]"),
                    "the mapping did not run on the text");
            assertEquals("n", s.getMode());
        }
    }

    /**
     * {@code 'mouse'} set inside another autocommand that is not {@code ++nested}, as a plug-in's
     * config run on lazy.nvim's {@code VeryLazy} (a {@code User} event) is: no {@code OptionSet}
     * fires there, and Neovim tells Eclipse as it is about to wait for a key ({@code SafeState}).
     * Before that, a click on a float still ran a {@code <LeftMouse>} mapping with the mouse off.
     */
    @Test
    void aMouseOptionSetInsideAnAutocommandCountsForTheNextClick() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("alpha beta"));
            s.lua("""
                    vim.o.mouse = 'nvi'
                    vim.g.clicks = 0
                    vim.keymap.set('n', '<LeftMouse>', function() vim.g.clicks = vim.g.clicks + 1 end)
                    local b = vim.api.nvim_create_buf(false, true)
                    vim.api.nvim_buf_set_lines(b, 0, -1, false, { 'one', 'two', 'three' })
                    vim.g.float = vim.api.nvim_open_win(b, false,
                      { relative = 'editor', row = 1, col = 2, width = 20, height = 3 })
                    vim.api.nvim_create_autocmd('User', { pattern = 'VeryLazy', once = true,
                      callback = function() vim.opt.mouse = '' end })
                    """);
            int grid = mouseGridOfTheFloat(s);
            s.lua("vim.api.nvim_exec_autocmds('User', { pattern = 'VeryLazy' })");
            floatClick(s, grid, 1);
            assertEquals(0L, s.lua("return vim.g.clicks"), "with the mouse off, the click is left out");
            s.lua("vim.o.mouse = 'nvi'");
            floatClick(s, grid, 1);
            assertEquals(1L, s.lua("return vim.g.clicks"), "with the mouse on again, the mapping runs");
        }
    }

    /** The command-line window's mouse goes through the same check: with {@code 'mouse'} empty, nothing. */
    @Test
    void theCommandLineWindowsMouseFollowsTheMouseOption() throws Exception {
        try (NeovimSession s = start()) {
            for (int i = 1; i <= 5; i++) {
                s.lua("vim.fn.histadd(':', 'echo " + i + "')");
            }
            keys(s, "q", ":");
            waitFor(() -> s.commandWindowGrid() != -1, "the window drawn");
            String line = "return vim.api.nvim_win_get_cursor(0)[1]";
            Object before = s.lua(line);
            s.lua("vim.o.mouse = ''");
            s.commandWindowMouseAsync("left", "press", "", 0, 1);
            s.commandWindowMouseAsync("left", "release", "", 0, 1);
            NeovimBarrier.pass(s);
            assertEquals(before, s.lua(line), "'mouse' empty: the click does nothing");
            s.lua("vim.o.mouse = 'nvi'");
            s.commandWindowMouseAsync("left", "press", "", 0, 1);
            s.commandWindowMouseAsync("left", "release", "", 0, 1);
            NeovimBarrier.pass(s);
            assertNotEquals(before, s.lua(line), "with n: the click moves the cursor");
        }
    }

    // ---- macros ----

    private static void waitFor(java.util.function.BooleanSupplier condition, String what) throws Exception {
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertTrue(condition.getAsBoolean(), "timed out waiting for " + what);
    }

    @Test
    void recordAndPlayBackAMacroWithInsertedText() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b", "c"));
            keys(s, "g", "g", "q", "a");
            assertEquals("a", s.getRecordingRegister());
            // While recording, insert mode is driven by Neovim so that every key is recorded.
            keys(s, "A");
            assertTrue(s.isNeovimDrivenInsert());
            keys(s, "!", "<Esc>", "j", "q");
            assertEquals("", s.getRecordingRegister());
            assertEquals(List.of("a!", "b", "c"), s.getBufferLines());

            keys(s, "@", "a");   // plays on line 2
            assertEquals(List.of("a!", "b!", "c"), s.getBufferLines());
            keys(s, "@", "@");   // repeats the last macro on line 3
            assertEquals(List.of("a!", "b!", "c!"), s.getBufferLines());
        }
    }

    @Test
    void countedMacroPlaybackRunsManyTimes() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("1", "2", "3", "4"));
            keys(s, "g", "g", "q", "a", "A", "x", "<Esc>", "j", "q");
            keys(s, "3", "@", "a");
            assertEquals(List.of("1x", "2x", "3x", "4x"), s.getBufferLines());
        }
    }

    @Test
    void macroPlaybackIsPublishedAsOneSyncNotPerChange() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b", "c", "d"));
            keys(s, "g", "g", "q", "a", "A", "!", "<Esc>", "j", "q");
            List<BufferChange> changes = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(changes::add);
            keys(s, "3", "@", "a");
            NeovimBarrier.pass(s); // any stray notification has arrived by now
            assertEquals(1, changes.size(), "macro playback must publish a single full-buffer change: " + changes);
            assertEquals(-1, changes.get(0).lastLine());
            assertEquals(new BufferChange(1, 4, List.of("b!", "c!", "d!")), changes.get(0).asLines());
        }
    }

    /**
     * A macro that ends waiting for a key: register {@code a} holds {@code ddf}. The playback
     * deletes line 1, whose event is held back, then waits for {@code f}'s character.
     * Once the character is typed, the editor gets the whole buffer, without the deleted line.
     */
    @Test
    void aMacroThatEndsWaitingForAKeyReachesTheEditorAfterThatKey() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b c", "d"));
            List<BufferChange> changes = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(changes::add);
            keys(s, ":let @a = 'ddf'<CR>", "g", "g");
            keys(s, "@", "a");
            keys(s, "c"); // f's character: the cursor moves to the c on "b c"
            NeovimBarrier.pass(s);
            assertFalse(changes.isEmpty(), "the editor heard the macro's change");
            BufferChange last = changes.get(changes.size() - 1);
            assertEquals(-1, last.lastLine(), "a full sync: " + changes);
            assertEquals(List.of("b c", "d"), last.newLines());
            assertEquals(new BufferChange(0, 1, List.of()), last.asLines(), "the lines the macro changed");
        }
    }

    /**
     * A macro that ends with a mapping's first key: {@code 'timeoutlen'} ends the wait, no key does. The
     * editor gets the deleted line then, and before any later change, which is counted without it.
     */
    @Test
    void aMacroThatEndsInAMappingsFirstKeyReachesTheEditorWithoutAKey() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b", "c", "d"));
            List<BufferChange> changes = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(changes::add);
            s.lua("vim.o.timeoutlen = 10 vim.keymap.set('n', '<Space>w', 'x') vim.fn.setreg('a', 'dd ')");
            s.inputAsync("@");
            s.inputAsync("a");
            waitFor(() -> !changes.isEmpty(), "the macro's change, with no key after it");
            s.lua("vim.api.nvim_buf_set_lines(0, 2, 3, false, {'D'})"); // as a plug-in's timer would
            waitFor(() -> changes.size() > 1, "the change after it");
            assertEquals(new BufferChange(0, -1, List.of("b", "c", "d"), null, new BufferChange(0, 1, List.of())),
                    changes.get(0));
            assertEquals(new BufferChange(2, 3, List.of("D")), changes.get(1));
        }
    }

    /**
     * {@code dd:w} and {@code dd:q} in a macro: the editor has the deleted line's change before it is asked
     * to save or to close, and each later change once.
     */
    @Test
    void aMacroThatSavesAndClosesGivesTheEditorItsChangesFirst() throws Exception {
        try (NeovimSession s = start()) {
            List<String> order = new CopyOnWriteArrayList<>();
            DocumentBuffer document = new DocumentBuffer("/ws/p/a.txt");
            s.showBuffer(document);
            s.setBufferLines(List.of("a", "b", "c", "d"));
            s.addBufferChangeListener(change -> order.add(change.lastLine() < 0
                    ? "end " + change.newLines() + " " + change.asLines() : change + " " + change.newLines()));
            s.setWriteHandler((buffer, request) -> {
                order.add("write");
                return DocumentWrite.Result.saved("");
            });
            s.addHostCommandListener(command -> order.add("command " + command.kind()));
            s.lua("vim.fn.setreg('a', 'dd:w\\rA!\\27:q\\rx')");
            keys(s, "@", "a");
            NeovimBarrier.pass(s);
            assertEquals(List.of(new BufferChange(0, 1, List.of()) + " []", "write",
                    new BufferChange(0, 1, List.of("b!")) + " [b!]", "command QUIT",
                    "end [b, c, d] " + new BufferChange(0, 1, List.of("b"))), order);
        }
    }

    /**
     * The user switches editors while a macro waits: its editor lets go of the document at once, and
     * the switch itself waits for the wait's end. What the macro changed goes to its own document, not to
     * the editor that is attached next.
     */
    @Test
    void aMacroThatWaitsAsItsEditorIsLeftReachesItsOwnDocument() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            DocumentBuffer b = new DocumentBuffer("");
            s.showBuffer(b);
            s.showBuffer(a);
            s.setBufferLines(List.of("a1", "a2", "a3"));
            List<BufferChange> ofA = new CopyOnWriteArrayList<>();
            List<BufferChange> attached = new CopyOnWriteArrayList<>();
            s.addUnattachedChangeListener(a, ofA::add);
            s.addBufferChangeListener(attached::add);
            s.lua("vim.fn.setreg('a', 'jddf')");
            s.inputAsync("@");
            s.inputAsync("a");
            CompletableFuture<Void> switched = new CompletableFuture<>();
            s.setEditorMirrors(a, false);
            s.runAsync("switch editors", () -> {
                try {
                    s.showBuffer(b);
                    switched.complete(null);
                } catch (Exception e) {
                    switched.completeExceptionally(e);
                }
            });
            s.inputAsync("<Esc>");
            waitFor(switched::isDone, "the switch, held until the wait's end");
            assertFalse(switched.isCompletedExceptionally());
            NeovimBarrier.pass(s);
            assertEquals(List.of(new BufferChange(0, -1, List.of("a1", "a3"), null,
                    new BufferChange(1, 2, List.of()))), ofA);
            assertEquals(List.of(), attached);
        }
    }

    @Test
    void exCommandsAreRecordedInTheMacroAndRepeatWithAtColon() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("foo", "foo", "foo"));
            keys(s, "g", "g", "q", "a");
            s.commandAsync("s/foo/bar/");
            waitFor(() -> uncheckedLines(s).get(0).equals("bar"), "the command to run");
            keys(s, "j", "q");
            keys(s, "@", "a");
            assertEquals(List.of("bar", "bar", "foo"), s.getBufferLines());

            keys(s, "j", "@", ":"); // repeats the last command line on line 3
            assertEquals(List.of("bar", "bar", "bar"), s.getBufferLines());
        }
    }

    /**
     * Neovim's bundled readers of URLs and archives are not loaded
     * ({@code NvimExecutable.READERS_OFF}): no autocommand reads {@code file://}, {@code http://},
     * {@code scp://} names or zip and tar files, so {@code gf} on a URL in a file's text fetches
     * nothing. The file named here exists and holds a line; with netrw it would be read.
     */
    @Test
    void neovimsUrlAndArchiveReadersAreNotLoaded() throws Exception {
        TestNeovim.require();
        Path dir = Files.createTempDirectory("readers");
        try (NeovimSession s = start(List.of("--clean"))) {
            Files.writeString(dir.resolve("target.c"), "int fetched;\n");
            // The readers' autocommand groups (readers_spec.lua checks that a Neovim started
            // without READERS_OFF has each of them, so a renamed group is noticed there).
            assertEquals(0L, ((Number) s.lua("""
                    local n = 0
                    for _, group in ipairs({ 'Network', 'nvim.net.remotefile', 'nvim.zip', 'tar', 'nvim.dir' }) do
                      n = n + vim.fn.exists('#' .. group)
                    end
                    return n + vim.fn.exists('#nvim.terminal#BufReadCmd')""")).longValue(),
                    "no reader of a URL or an archive is defined, and term:// names start nothing");
            assertEquals(0L, ((Number) s.lua("return vim.fn.exists(':Explore')")).longValue(), "netrw's commands are not defined");
            // Neovim 0.13's old zip reader, an optional package a config may load: off all the same.
            assertEquals(0L, ((Number) s.lua("vim.cmd.packadd('old-zip') return vim.fn.exists('#zip')")).longValue(),
                    "old-zip's reader is not defined, even once its package is added");
            s.lua("vim.fn.chdir('" + dir.toString().replace("\\", "/") + "')");
            s.setBufferLines(List.of("see file://target.c"));
            s.lua("vim.bo.modified = false; vim.api.nvim_win_set_cursor(0, { 1, 6 }); pcall(vim.cmd, 'normal! gf')");
            assertEquals(false, s.lua("""
                    for _, buf in ipairs(vim.api.nvim_list_bufs()) do
                      for _, line in ipairs(vim.api.nvim_buf_get_lines(buf, 0, -1, false)) do
                        if line:find('fetched', 1, true) then return true end
                      end
                    end
                    return false"""), "gf on the URL read nothing");
        } finally {
            Files.deleteIfExists(dir.resolve("target.c"));
            Files.deleteIfExists(dir);
        }
    }

    /**
     * The user's config sees {@code vim.g.neovim4eclipse} while it runs, before the plug-in's own
     * setup, and the variable is still set afterwards. The config here only records what it saw.
     */
    @Test
    void theConfigCanTellItRunsInsideEclipse() throws Exception {
        TestNeovim.require();
        Path config = Files.createTempFile("init", ".lua");
        try {
            Files.writeString(config,
                    "_G.saw = { guard = vim.g.neovim4eclipse, channel = vim.g.neovim4eclipse_channel or 'none' }\n");
            try (NeovimSession s = start(List.of("--clean", "-u", config.toString()))) {
                assertEquals("1", String.valueOf(s.lua("return _G.saw.guard")));
                assertEquals("none", s.lua("return _G.saw.channel"), "the plug-in's setup runs after the config");
                assertEquals("1", String.valueOf(s.lua("return vim.g.neovim4eclipse")));
            }
        } finally {
            Files.deleteIfExists(config);
        }
    }

    /**
     * What Neovim knows about us, pinned before the switch to our own client
     * ({@code docs/design/RPC_CLIENT.md}, step 7): the client info, and a UI of 120 x 40 with 24-bit
     * color and the {@code ext_*} features {@code NeovimConnection.TERMINAL_UI} lists. An empty Lua table has no type, so empty
     * {@code methods} and {@code attributes} may come back as a list or a map; both mean "none".
     */
    @Test
    void neovimKnowsTheClientAndATerminalUi() throws Exception {
        try (NeovimSession s = NeovimSession.start(NVIM, List.of("--clean"), ClipboardPort.NONE, "1.2.3.qual")) {
            Map<?, ?> client = (Map<?, ?>) s.lua("return vim.api.nvim_get_chan_info(vim.g.neovim4eclipse_channel).client");
            assertEquals("neovim4eclipse", client.get("name"));
            assertEquals("remote", client.get("type"));
            assertEquals(Map.of("major", 1L, "minor", 2L, "patch", 3L, "prerelease", "qual"),
                    NeovimApiIntegrationTest.numbersAsLong(client.get("version")));
            assertEquals(0, ((java.util.Collection<?>) values(client.get("methods"))).size());
            assertEquals(0, ((java.util.Collection<?>) values(client.get("attributes"))).size());

            List<?> uis = (List<?>) s.lua("return vim.api.nvim_list_uis()");
            assertEquals(1, uis.size());
            Map<?, ?> ui = (Map<?, ?>) NeovimApiIntegrationTest.numbersAsLong(uis.get(0));
            assertEquals(120L, ui.get("width"));
            assertEquals(40L, ui.get("height"));
            for (String option : List.of("rgb", "override", "ext_cmdline", "ext_hlstate", "ext_linegrid",
                    "ext_messages", "ext_multigrid", "ext_popupmenu", "ext_tabline", "ext_termcolors")) {
                boolean on = List.of("rgb", "ext_cmdline", "ext_messages", "ext_linegrid", "ext_multigrid")
                    .contains(option);
                assertEquals(on, ui.get(option), option); // see TERMINAL_UI
            }
        }
    }

    /** Closing on purpose (:qa!, then the end of Neovim's output) is not reported as a crash. */
    @Test
    void aNormalCloseLogsNoWarning() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(RpcChannel.class)) {
            try (NeovimSession s = start()) {
                s.command("echo 1");
            }
            log.assertNothingAtOrAbove(Level.WARNING);
        }
    }

    /** The Neovim processes this JVM started that still run. */
    private static List<ProcessHandle> nvimChildren() {
        return ProcessHandle.current().children()
                .filter(p -> p.info().command().map(c -> c.toLowerCase().contains("nvim")).orElse(false))
                .toList();
    }

    /**
     * The other side of {@link #aNormalCloseLogsNoWarning}: a Neovim that is killed (a crash, or
     * ending it in the Task Manager) is still reported as a warning, which reaches the Error Log.
     * The process is found as the child of this JVM that this test started: the Neovim children
     * that were there before it started are left out, as another test's Neovim may still be exiting
     * on a loaded machine (a CI runner), which made "exactly one child" fail with two.
     */
    @Test
    void aKilledNeovimIsLoggedAsAWarning() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(RpcChannel.class)) {
            List<Long> before = nvimChildren().stream().map(ProcessHandle::pid).toList();
            try (NeovimSession s = start()) {
                s.command("echo 1");
                List<ProcessHandle> nvims = nvimChildren().stream().filter(p -> !before.contains(p.pid())).toList();
                assertEquals(1, nvims.size(), "this test's Neovim: " + nvims);
                nvims.get(0).destroyForcibly();
                nvims.get(0).onExit().get(WAIT_MS, TimeUnit.MILLISECONDS);
                waitFor(() -> !s.isAlive(), "the session to notice");
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS); // the reader thread logs on its own
                while (true) {
                    try {
                        log.assertLogged(Level.WARNING, "Neovim exited unexpectedly");
                        break;
                    } catch (AssertionError notYet) {
                        if (System.nanoTime() > deadline) {
                            throw notYet;
                        }
                        Thread.sleep(20);
                    }
                }
            }
        }
    }

    /**
     * {@code :detach} (here through {@code <Cmd>}, which no : line check sees) closes Eclipse's
     * channel and leaves Neovim running, as a background server for a terminal to attach to. Here
     * nothing could reach it: the session ends, and Neovim's process with it, and Eclipse is asked
     * for a new Neovim, so that the editor in front is not left on one that drops every key.
     */
    @Test
    void neovimLeftRunningByADetachIsEndedWithItsSession() throws Exception {
        CountDownLatch restarted = new CountDownLatch(1);
        try (ExpectedLog channelLog = ExpectedLog.of(RpcChannel.class); // "Neovim exited unexpectedly"
                ExpectedLog log = ExpectedLog.of(NeovimConnection.class);
                NeovimSession s = start()) {
            s.setRestartHandler(restarted::countDown);
            long pid = ((Number) s.lua("return vim.fn.getpid()")).longValue();
            s.inputAsync("<Cmd>detach<CR>");
            waitFor(() -> !s.isAlive(), "the session to end");
            ProcessHandle nvim = ProcessHandle.of(pid).orElse(null);
            if (nvim != null) {
                try { // the process Neovim ran on in is ended, not waited for
                    nvim.onExit().get(WAIT_MS, TimeUnit.MILLISECONDS);
                } finally {
                    nvim.destroyForcibly(); // no Neovim left running if it was not
                }
            }
            log.assertLogged(Level.WARNING, "Neovim closed its connection to Eclipse and ran on");
            assertTrue(restarted.await(WAIT_MS, TimeUnit.MILLISECONDS), "Eclipse asked for a new Neovim");
            assertTrue(s.tookInput(), "the mapping's key was the user's: Activator.restartAfter starts a new Neovim");
        }
    }

    /**
     * A Neovim told to leave by code, not by a key of the user's, reports that it took no input:
     * {@code Activator.restartAfter} then starts no new Neovim, which the same code (the user's
     * {@code init.lua} at {@code FileType}, say) would end again, one Neovim after another. Here an
     * API call stands for that code. A click is the user's as a key is.
     */
    @Test
    void aNeovimThatLeftBeforeAnyKeyReportsNoInput() throws Exception {
        CountDownLatch restarted = new CountDownLatch(1);
        try (ExpectedLog channelLog = ExpectedLog.of(RpcChannel.class); // "Neovim exited unexpectedly"
                ExpectedLog log = ExpectedLog.of(NeovimConnection.class);
                NeovimSession s = start()) {
            s.setRestartHandler(restarted::countDown);
            long pid = ((Number) s.lua("return vim.fn.getpid()")).longValue();
            assertFalse(s.tookInput(), "a new Neovim took nothing yet");
            s.lua("vim.schedule(function() vim.cmd.detach() end)");
            waitFor(() -> !s.isAlive(), "the session to end");
            assertTrue(restarted.await(WAIT_MS, TimeUnit.MILLISECONDS), "the session still reports its end");
            ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly); // ended by then; nothing left running
            assertFalse(s.tookInput(), "no key or click reached it: Activator.restartAfter starts no new Neovim");
            log.assertLogged(Level.WARNING, "Neovim closed its connection to Eclipse and ran on");
        }
        try (NeovimSession s = start()) {
            s.mouse(new MouseInput(MouseInput.Action.PRESS, "", 1, 0));
            assertTrue(s.tookInput(), "a click is the user's");
        }
    }

    /**
     * A {@code silent detach!} in the configuration marks Eclipse's channel detachable: Neovim
     * would run on when Eclipse ends without closing it (killed, crashed). The plug-in turns that
     * off once the configuration has run.
     */
    @Test
    void aConfigurationsDetachIsTurnedOffForEclipsesChannel(@TempDir Path dir) throws Exception {
        Path init = dir.resolve("init.lua");
        Files.writeString(init, """
                vim.cmd('silent detach!')
                vim.g.detachable = vim.api.nvim_list_chans()[1].detach
                """);
        try (NeovimSession s = start(List.of("-u", init.toString()))) {
            assertEquals(true, s.lua("return vim.g.detachable"), "the configuration's detach! took");
            assertEquals(false, s.lua("""
                    for _, chan in ipairs(vim.api.nvim_list_chans()) do
                      if chan.stream == 'stdio' then
                        return chan.detach
                      end
                    end"""), "Eclipse's channel");
        }
    }

    /**
     * {@code :restart} past the {@code :} line (Neovim 0.13) starts a new server, which no UI would
     * attach to here: it is ended as this Neovim ends, Eclipse is asked for a new Neovim, and the
     * restart's {@code :qall} closes no editor (the quit net leaves it alone). {@code :restart!}
     * (and a counted {@code ZR}) sets {@code v:exitreason} to {@code restart!}, and is followed the
     * same way.
     */
    @ParameterizedTest
    @ValueSource(strings = { "restart", "restart!" })
    void aRestartPastTheGateEndsItsServerAndAsksForANewNeovim(String command, @TempDir Path dir) throws Exception {
        Path children = dir.resolve("children");
        CountDownLatch restarted = new CountDownLatch(1);
        List<EditorWindow> quits = new CopyOnWriteArrayList<>();
        EditorWindow window = new EditorWindow();
        try (NeovimSession s = start()) {
            s.setRestartHandler(restarted::countDown);
            s.setBufferClosedHandler((document, quit) -> quits.add(quit));
            s.showWindow(new DocumentBuffer(""), window, "");
            waitFor(() -> window.isOpenIn(s), "the editor's window");
            // The restart starts its server before its :qall, so it is there at QuitPre.
            s.lua("vim.g.children = [[" + children + "]] vim.api.nvim_create_autocmd('QuitPre', { callback = function()"
                    + " vim.fn.writefile(vim.tbl_map(tostring, vim.api.nvim_get_proc_children(vim.fn.getpid())),"
                    + " vim.g.children) end })");
            s.inputAsync("<Cmd>" + command + "<CR>");
            try {
                assertTrue(restarted.await(WAIT_MS, TimeUnit.MILLISECONDS), "Eclipse asked for a new Neovim");
                waitFor(() -> !s.isAlive(), "the old Neovim to end");
                List<String> pids = Files.readAllLines(children);
                assertFalse(pids.isEmpty(), "the restart started a server");
                for (String pid : pids) {
                    ProcessHandle server = ProcessHandle.of(Long.parseLong(pid)).orElse(null);
                    if (server != null) {
                        try {
                            server.onExit().get(WAIT_MS, TimeUnit.MILLISECONDS);
                        } catch (java.util.concurrent.TimeoutException e) {
                            fail("the restart's server " + pid + " still runs");
                        }
                    }
                }
                assertEquals(List.of(), quits, "no editor closed by the restart's :qall");
            } finally {
                // None left running, also when a check above failed: a server the restart started
                // and nothing ended would otherwise outlive the test run.
                if (Files.exists(children)) {
                    for (String pid : Files.readAllLines(children)) {
                        ProcessHandle.of(Long.parseLong(pid)).ifPresent(ProcessHandle::destroyForcibly);
                    }
                }
            }
        }
    }

    /**
     * Neovim's stderr is kept apart from the MessagePack on stdout: a line written there is logged,
     * and the session goes on (merged into stdout, it would have broken the stream).
     *
     * <p>On Windows only the second half is checked: there {@code nvim --embed} delivers nothing to
     * the stderr pipe (not its own writes, not even a child's {@code echo x 1>&2}), so there is no
     * line to log. {@code nvim --headless} without {@code --embed} does deliver it.
     */
    @Test
    void neovimsStderrIsLoggedAndDoesNotBreakTheSession() throws Exception {
        try (ExpectedLog log = ExpectedLog.of(NeovimConnection.class);
                NeovimSession s = NeovimSession.start(NVIM,
                        List.of("--clean", "--cmd", "lua io.stderr:write('stray text\\n')"))) {
            s.setBufferLines(List.of("still here"));
            assertEquals(List.of("still here"), s.getBufferLines());
            if (PlatformUtil.isWindows()) {
                return;
            }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS); // the stderr thread logs on its own
            while (true) {
                try {
                    log.assertLogged(Level.WARNING, "Neovim stderr: stray text");
                    break;
                } catch (AssertionError notYet) {
                    if (System.nanoTime() > deadline) {
                        throw notYet;
                    }
                    Thread.sleep(20);
                }
            }
        }
    }

    /**
     * A setup step that fails once the session exists fails the start, and the half-built session
     * is closed whole (NeovimSession.abandon): its Neovim ends, and its input thread too. The config here breaks SEARCH,
     * a late step, and just before has Neovim report a viewport change: the session puts that work
     * on its input thread, which a start that closed only the connection would leave running.
     */
    @Test
    void aStartThatFailsHalfWayLeavesNoNeovimAndNoInputThread() throws Exception {
        TestNeovim.require();
        String breakSearch = "lua local set = vim.api.nvim_set_decoration_provider; "
                + "vim.api.nvim_set_decoration_provider = function(ns, opts) "
                + "if ns == vim.api.nvim_create_namespace('neovim4eclipse_search') then "
                + "vim.rpcnotify(vim.g.neovim4eclipse_channel, 'eclipse_viewport') "
                + "error('broken by the test') end return set(ns, opts) end";
        Set<Long> neovimsBefore = neovims();
        Set<Thread> threadsBefore = inputThreads();

        try (ExpectedLog log = ExpectedLog.of(NeovimSession.class)) {
            Exception failure = assertThrows(Exception.class,
                    () -> NeovimSession.start(NVIM, List.of("--clean", "--cmd", breakSearch)).close());
            assertTrue(String.valueOf(failure.getMessage()).contains("broken by the test")
                    || String.valueOf(failure.getCause()).contains("broken by the test"), failure.toString());
            // The session itself was closed, not only its connection. Checked on the log, since the
            // thread alone cannot tell: the JDK also shuts an executor down once nothing refers to it,
            // at a garbage collection, so a forgotten input thread may be gone by the check below.
            log.assertLogged(Level.INFO, "abandoned");
        }

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS);
        while (true) {
            Set<Long> neovimsLeft = neovims();
            neovimsLeft.removeAll(neovimsBefore);
            Set<Thread> threadsLeft = inputThreads();
            threadsLeft.removeAll(threadsBefore);
            if (neovimsLeft.isEmpty() && threadsLeft.isEmpty()) {
                return;
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError("left after the failed start: Neovim " + neovimsLeft + ", input threads " + threadsLeft);
            }
            Thread.sleep(20);
        }
    }

    /** The process ids of this JVM's Neovims still running. */
    private static Set<Long> neovims() {
        return ProcessHandle.current().descendants().filter(ProcessHandle::isAlive)
                .filter(p -> p.info().command().map(c -> c.contains("nvim")).orElse(false))
                .map(ProcessHandle::pid).collect(Collectors.toCollection(HashSet::new));
    }

    /** The sessions' input threads still alive ({@code InputThread}'s name). */
    private static Set<Thread> inputThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.isAlive() && t.getName().equals("neovim4eclipse-input"))
                .collect(Collectors.toCollection(HashSet::new));
    }

    /** A Lua table that may have been decoded as a list or as a map. */
    private static Object values(Object table) {
        return table instanceof Map<?, ?> map ? map.values() : table;
    }

    @Test
    void neovimReportsItIsWaitingForTheArgumentOfAnAtCommand() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a"));
            s.input("@");
            assertTrue(s.isWaitingForArgument(), "the key after @ names the register");
            s.input("<Esc>");
            assertTrue(!s.isWaitingForArgument());
        }
    }

    private static List<String> uncheckedLines(NeovimSession s) {
        try {
            return s.getBufferLines();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- dot-repeat of text typed (by Eclipse) in insert mode ----

    /**
     * Simulates Eclipse ending an insert with Esc, in which it turned {@code before} into
     * {@code after} with the caret at {@code caret}: the sync point re-types the text, the push
     * writes {@code documentAfter}, and then Neovim handles the Esc. Waits until Neovim has finished
     * leaving insert mode. Also used by {@code MiniIntegrationTest}.
     *
     * <p>Waiting for the buffer to match is not enough: after the push, Neovim's own Esc still makes
     * a count's copies and moves its cursor where Vim leaves it. On a loaded machine a key sent
     * in between (the {@code j} before a {@code .}) was undone by that cursor move. So the wait is
     * for the input-handled notice, which comes after the whole queued work.
     */
    static void finishEclipseInsert(NeovimSession s, String before, String after, int base, int caret,
            List<String> documentAfter) throws Exception {
        finishEclipseInsert(s, before, after, base, caret, documentAfter, "<Esc>");
    }

    /** {@link #finishEclipseInsert(NeovimSession, String, String, int, int, List)}, ended by {@code key}: {@code <Esc>} or {@code <C-c>}. */
    static void finishEclipseInsert(NeovimSession s, String before, String after, int base, int caret,
            List<String> documentAfter, String key) throws Exception {
        s.setLeaveInsertPush(null, () -> {
            try {
                s.setBufferLines(documentAfter); // what BufferSynchronizer.pushFullDocumentToNeovim does
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        CountDownLatch handled = new CountDownLatch(1);
        Runnable listener = handled::countDown;
        s.addInputHandledListener(listener);
        try {
            s.leaveInsertModeAsync(InsertReplay.syncPoint(before, after, base, caret), key);
            assertTrue(handled.await(WAIT_MS, TimeUnit.MILLISECONDS), "Neovim left insert mode");
        } finally {
            s.removeInputHandledListener(listener);
        }
    }

    /**
     * Esc, and another editor attached before the input thread gets to the Esc: the push is of the
     * editor the text was typed in, not of the next one, whose text belongs in another buffer.
     */
    @Test
    void escPushesTheTextOfTheEditorItWasPressedIn() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one"));
            keys(s, "A");
            int current = ((Number) s.lua("return vim.api.nvim_get_current_buf()")).intValue();
            CountDownLatch busy = new CountDownLatch(1);
            s.runAsync("a long piece of work", () -> {
                try {
                    busy.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            DocumentBuffer typedIn = new DocumentBuffer("");
            typedIn.bufnr = current;
            List<String> pushed = new CopyOnWriteArrayList<>();
            s.setLeaveInsertPush(typedIn, () -> pushed.add("typed in"));
            s.leaveInsertModeAsync(InsertReplay.syncPoint("one\n", "one two\n", 3, 7), "<Esc>");
            s.setLeaveInsertPush(new DocumentBuffer(""), () -> pushed.add("attached next"));
            busy.countDown();
            waitFor(() -> !s.isTypingMode(), "the insert's end");
            assertEquals(List.of("typed in"), pushed);
            assertEquals(List.of("one two"), s.getBufferLines());
        }
    }

    /**
     * A plug-in's {@code CursorMovedI} handler that waits, by itself or from a callback: Neovim answers
     * requests in the middle of it, but takes the re-typed text only as it ends. The push still comes after
     * the text; before it, the text was there twice.
     */
    @ParameterizedTest
    @ValueSource(strings = { "vim.wait(200)", "vim.schedule(function() vim.wait(200) end)" })
    void theRetypedTextComesOnceWhenAHandlerWaits(String wait) throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "last"));
            keys(s, "i"); // the caret was moved since: the hand-over moves the cursor to it, which starts the handler
            List<BufferChange> heard = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(heard::add);
            s.lua("vim.api.nvim_create_autocmd('CursorMovedI', { callback = function() " + wait + " end })");
            finishEclipseInsert(s, "one\nlast\n", "one two\nlast\n", 3, 7, List.of("one two", "last"));
            // The Esc is behind the text in Neovim's typeahead. A barrier alone is answered in the handler too.
            waitFor(() -> "n".equals(s.getMode()), "Neovim to take the text and the Esc");
            NeovimBarrier.pass(s);
            assertEquals(List.of("one two", "last"), s.getBufferLines());
            assertEquals(List.of(), heard);
        }
    }

    /**
     * A handler that waits once Neovim has taken the re-typed text, or as it takes the last letter: the push
     * and the Esc come after it. In its middle the push would come before the letter, which was then there
     * twice, and a {@code Ctrl-W} would be read back before Neovim had handled it.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "vim.api.nvim_create_autocmd('TextChangedI', { callback = function() work() end })",
            "vim.on_key(function(key) if key == 'o' then work() end end)" })
    void thePushWaitsForAHandlerThatGoesOnOnceTheTextIsTaken(String handler) throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "last"));
            keys(s, "i");
            s.lua("local function work() vim.wait(200) vim.g.ended = 1 end " + handler);
            List<Object> endedAtPush = new CopyOnWriteArrayList<>();
            s.setLeaveInsertPush(null, () -> {
                try {
                    endedAtPush.add(s.lua("return vim.g.ended or 0"));
                    s.setBufferLines(List.of("one two", "last"));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            s.leaveInsertModeAsync(InsertReplay.syncPoint("one\nlast\n", "one two\nlast\n", 3, 7), "<Esc>");
            waitFor(() -> "n".equals(s.getMode()), "Neovim to take the text and the Esc");
            NeovimBarrier.pass(s);
            assertEquals(List.of(1L), endedAtPush);
            assertEquals(List.of("one two", "last"), s.getBufferLines());
        }
    }

    /**
     * A plug-in asks for a key at the insert's cursor moves ({@code getchar()}): the first call takes a
     * letter of the re-typed text, as it would take a typed one, and the last waits for the user's next key.
     * Neovim then never says that it waits for a key itself. It has the text, so the wait for that is short,
     * and not {@link Rpc#TIMEOUT_SEC} five times over. The next key is the Esc.
     */
    @Test
    void aHandlerThatAsksForAKeyDoesNotHoldUpTheEsc() throws Exception {
        try (NeovimSession s = start(); ExpectedLog log = ExpectedLog.of(KeyInput.class, Level.FINE)) {
            s.setBufferLines(List.of("one", "last"));
            keys(s, "i");
            s.lua("vim.api.nvim_create_autocmd('CursorMovedI', { callback = function() vim.fn.getchar() end })");
            finishEclipseInsert(s, "one\nlast\n", "one two\nlast\n", 3, 7, List.of("one two", "last"));
            assertEquals(List.of("one two", "last"), s.getBufferLines());
            log.assertNotLoggedAtOrAbove(Level.FINE, "Neovim has not taken the re-typed text yet");
        }
    }

    /**
     * As {@link #aHandlerThatAsksForAKeyDoesNotHoldUpTheEsc}, but the handler waits before it asks for its key,
     * so that Neovim first says it has text left to take. It is asked again soon, not after
     * {@link Rpc#TIMEOUT_SEC}. The handler here waits for just that: the second question.
     */
    @Test
    void aHandlerThatWaitsAndThenAsksForAKeyDoesNotHoldUpTheEsc() throws Exception {
        try (NeovimSession s = start(); ExpectedLog log = ExpectedLog.of(KeyInput.class, Level.FINE)) {
            s.setBufferLines(List.of("one", "last"));
            keys(s, "i");
            s.lua(COUNT_SAFE_STATE_QUESTIONS + """
                    vim.api.nvim_create_autocmd('CursorMovedI', { callback = function()
                      vim.wait(20000, function() return vim.g.asked >= 2 end)
                      vim.fn.getchar()
                    end })
                    """);
            finishEclipseInsert(s, "one\nlast\n", "one two\nlast\n", 3, 7, List.of("one two", "last"));
            assertEquals(List.of("one two", "last"), s.getBufferLines());
            log.assertNotLoggedAtOrAbove(Level.FINE, "Neovim has not taken the re-typed text yet");
        }
    }

    /**
     * A {@code vim.on_key} holds the last letter for longer than the short wait: Neovim still says that it has
     * text left to take, since a key that does nothing follows the letter, and the push waits. Without that
     * key it said that it had all of the text, and the letter came a second time, after the push.
     */
    @Test
    void aLastLetterHeldForLongComesOnce() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "last"));
            keys(s, "i");
            s.lua(COUNT_SAFE_STATE_QUESTIONS + """
                    vim.on_key(function(key)
                      if key == 'o' then vim.wait(20000, function() return vim.g.asked >= 4 end) end
                    end)
                    """);
            finishEclipseInsert(s, "one\nlast\n", "one two\nlast\n", 3, 7, List.of("one two", "last"));
            waitFor(() -> "n".equals(s.getMode()), "Neovim to take the text and the Esc");
            NeovimBarrier.pass(s);
            assertEquals(4L, s.lua("return vim.g.asked"), "asked until the letter was in");
            assertEquals(List.of("one two", "last"), s.getBufferLines());
        }
    }

    /**
     * Counts in {@code vim.g.asked} how often {@link LuaScripts#SAFE_STATE_NOTICE} arranges its notice: it
     * makes its autocommand group twice each time.
     */
    private static final String COUNT_SAFE_STATE_QUESTIONS = """
            local groups, create = 0, vim.api.nvim_create_augroup
            vim.g.asked = 0
            vim.api.nvim_create_augroup = function(name, opts)
              if name == 'neovim4eclipse_safe_state' then
                groups = groups + 1
                vim.g.asked = math.floor(groups / 2)
              end
              return create(name, opts)
            end
            """;

    /**
     * An editor is come back to and left again before the input thread gets to either: the document has no
     * editor by the time a key typed in between reaches Neovim, so the key's change is the document's.
     */
    @Test
    void aKeyTypedInAnEditorComeBackToAndLeftAgainReachesTheDocument() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("one"));
            List<BufferChange> ofDocument = new CopyOnWriteArrayList<>();
            s.addUnattachedChangeListener(a, ofDocument::add);
            CountDownLatch busy = new CountDownLatch(1);
            s.runAsync("a long piece of work", () -> {
                try {
                    busy.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            s.setEditorMirrors(a, false);
            s.setEditorMirrors(a, true);
            s.inputAsync("x");
            s.setEditorMirrors(a, false);
            busy.countDown();
            waitFor(() -> uncheckedLines(s).equals(List.of("ne")), "the key");
            NeovimBarrier.pass(s);
            assertEquals(List.of(new BufferChange(0, 1, List.of("ne"))), ofDocument);
        }
    }

    /**
     * Two lines typed by Eclipse, Esc, and the editor is left before Neovim gets to the Esc: the document
     * has the lines, so it hears nothing of their re-typing. What Neovim does after that is for it.
     */
    @Test
    void theRetypedTextIsNotForTheDocumentOfAnEditorThatWasLeft() throws Exception {
        try (NeovimSession s = start()) {
            DocumentBuffer a = new DocumentBuffer("");
            s.showBuffer(a);
            s.setBufferLines(List.of("one"));
            keys(s, "A");
            List<BufferChange> ofDocument = new CopyOnWriteArrayList<>();
            s.addUnattachedChangeListener(a, ofDocument::add);
            s.setEditorMirrors(a, false);
            finishEclipseInsert(s, "one\n", "one x\ny\n", 3, 7, List.of("one x", "y"));
            assertEquals(List.of("one x", "y"), s.getBufferLines());
            assertEquals(List.of(), ofDocument);
            keys(s, "x");
            NeovimBarrier.pass(s);
            assertEquals(List.of(new BufferChange(1, 2, List.of(""))), ofDocument);
        }
    }

    /**
     * A mode a plug-in changes inside another autocommand that is not {@code ++nested} (here
     * {@code :normal! v} in a {@code User} event) fires no {@code ModeChanged}; Neovim reports it as
     * it is about to wait for a key ({@code SafeState}, {@code core/StateSync}). Without that, the
     * session kept Normal mode while Neovim was in Visual mode, as it once kept Insert mode after
     * snacks.nvim's picker was left.
     */
    @Test
    void aModeChangedInsideAnAutocommandReachesTheSession() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("alpha beta"));
            s.lua("""
                    vim.api.nvim_create_autocmd('User', { pattern = 'N4eVisual', once = true,
                      callback = function() vim.cmd('normal! v') end })
                    """);
            assertEquals("n", s.getMode());
            s.lua("vim.api.nvim_exec_autocmds('User', { pattern = 'N4eVisual' })");
            waitFor(() -> "v".equals(s.getMode()), "Visual mode reported");
        }
    }

    /**
     * A key typed right after Esc, while Neovim is still leaving insert mode: the session stops
     * Eclipse's typing at the Esc, so the router sends the key to Neovim, queued behind the leave,
     * where it runs in Normal mode. The leave is held in its push until the key is routed, so the
     * mode is certainly still insert then. Example: {@code ihello<Esc>x} typed fast.
     */
    @Test
    void aKeyRightAfterEscGoesToNeovimInNormalMode() throws Exception {
        try (NeovimSession s = start()) {
            s.addBufferChangeListener(change -> {
                if (change.afterApply() != null) {
                    change.afterApply().run(); // as the editor does once it applied the change
                }
            });
            s.setBufferLines(List.of("one"));
            keys(s, "A");
            waitFor(s::isEclipseTypingReady, "Eclipse may type");
            CountDownLatch routed = new CountDownLatch(1);
            s.setLeaveInsertPush(null, () -> {
                try {
                    assertTrue(routed.await(WAIT_MS, TimeUnit.MILLISECONDS));
                    s.setBufferLines(List.of("one hello")); // what Eclipse typed
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            KeyRouter router = new KeyRouter(s);
            CountDownLatch handled = new CountDownLatch(2); // the leave, then the key
            Runnable listener = handled::countDown;
            s.addInputHandledListener(listener);
            try {
                assertTrue(router.route("<Esc>"));
                assertTrue(s.isTypingMode(), "Neovim has not left insert mode yet");
                assertTrue(router.route("x"), "the key goes to Neovim, not into the document");
                routed.countDown();
                assertTrue(handled.await(WAIT_MS, TimeUnit.MILLISECONDS), "Neovim handled both");
            } finally {
                s.removeInputHandledListener(listener);
            }
            assertEquals("n", s.getMode());
            // Neovim's cursor was after "one" (no sync point moved it), and Esc put it on the "e":
            // x deleted that in Normal mode, rather than being typed into the text.
            assertEquals(List.of("on hello"), s.getBufferLines());
        }
    }

    /**
     * {@code ihello<Esc>ibye} typed fast: the second {@code i} enters insert mode while {@code b},
     * {@code y} and {@code e} still wait in the queue. Its sync, applied at once here, must not let
     * Eclipse type (their line events come after it): Neovim types them, and the last hands the
     * insert back. Each "Eclipse types" check is taken right after an applied sync.
     */
    @Test
    void anInsertEnteredWhileKeysWaitIsHandedToEclipseOnlyAfterTheLast() throws Exception {
        try (NeovimSession s = start()) {
            List<Boolean> eclipseTypes = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(change -> {
                if (change.afterApply() != null) {
                    change.afterApply().run(); // as the editor does once it applied the change
                    if (s.isTypingMode()) {
                        eclipseTypes.add(s.isEclipseTypingReady() && !s.isNeovimDrivenInsert());
                    }
                }
            });
            s.setBufferLines(List.of("one"));
            keys(s, "A");
            waitFor(s::isEclipseTypingReady, "Eclipse may type");
            CountDownLatch routed = new CountDownLatch(1);
            s.setLeaveInsertPush(null, () -> {
                try {
                    assertTrue(routed.await(WAIT_MS, TimeUnit.MILLISECONDS));
                    s.setBufferLines(List.of("one hello")); // what Eclipse typed
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            KeyRouter router = new KeyRouter(s);
            CountDownLatch handled = new CountDownLatch(5); // the leave, then i, b, y, e
            Runnable listener = handled::countDown;
            s.addInputHandledListener(listener);
            eclipseTypes.clear();
            try {
                for (String key : List.of("<Esc>", "i", "b", "y", "e")) {
                    assertTrue(router.route(key), key + " goes to Neovim");
                }
                routed.countDown();
                assertTrue(handled.await(WAIT_MS, TimeUnit.MILLISECONDS), "Neovim handled them all");
            } finally {
                s.removeInputHandledListener(listener);
            }
            waitFor(s::isEclipseTypingReady, "the insert handed back to Eclipse");
            assertFalse(eclipseTypes.isEmpty() || eclipseTypes.get(0), "not at the insert's sync: " + eclipseTypes);
            assertFalse(s.isNeovimDrivenInsert());
            // Esc put the cursor on the "e" of "one"; i inserted bye before it.
            assertEquals(List.of("onbyee hello"), s.getBufferLines());
        }
    }

    @Test
    void dotRepeatsTextTypedInInsertModeByEclipse() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "A"); // insert mode at the end of line 1; Eclipse now types " add"
            assertTrue(s.isTypingMode());
            finishEclipseInsert(s, "one\ntwo\n", "one add\ntwo\n", 3, 7, List.of("one add", "two"));
            assertEquals(List.of("one add", "two"), s.getBufferLines());
            assertEquals("n", s.getMode());

            keys(s, "j", ".");
            assertEquals(List.of("one add", "two add"), s.getBufferLines(), "dot must repeat the typed text");
        }
    }

    @Test
    void dotAfterChangeWordRepeatsTheChangeWithTheTypedText() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("foo bar", "foo baz"));
            keys(s, "g", "g", "c", "w"); // deletes "foo" and enters insert; Eclipse types "X"
            assertTrue(s.isTypingMode());
            finishEclipseInsert(s, " bar\nfoo baz\n", "X bar\nfoo baz\n", 0, 1, List.of("X bar", "foo baz"));
            keys(s, "j", "0", ".");
            assertEquals(List.of("X bar", "X baz"), s.getBufferLines());
        }
    }

    @Test
    void typedTextWithSpecialCharactersIsRepeatedLiterally() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b"));
            keys(s, "g", "g", "A");
            finishEclipseInsert(s, "a\nb\n", "a<Esc>x\nb\n", 1, 7, List.of("a<Esc>x", "b"));
            keys(s, "j", ".");
            assertEquals(List.of("a<Esc>x", "b<Esc>x"), s.getBufferLines());
        }
    }

    // ---- counted inserts: Neovim's own Esc makes the copies (INSERT_CTRL_KEYS.md, section 2) ----

    /** Neovim's cursor, as "line,column", both 1-based (column in bytes). */
    private static String cursor(NeovimSession s) throws Exception {
        return String.valueOf(s.lua("return vim.fn.line('.') .. ',' .. vim.fn.col('.')"));
    }

    /**
     * {@code 3ihi<Esc>}, {@code hi} typed by Eclipse: Neovim's Esc inserts the two more copies, puts
     * its cursor on the last {@code i}, as Vim does, and {@code .} repeats it with the count. Each
     * insert is one undo step.
     */
    @Test
    void aCountedInsertIsRepeatedByNeovimsEsc() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "3", "i");
            assertTrue(s.isTypingMode());
            finishEclipseInsert(s, "one\ntwo\n", "hione\ntwo\n", 0, 2, List.of("hione", "two"));
            assertEquals(List.of("hihihione", "two"), s.getBufferLines());
            assertEquals("n", s.getMode());
            assertEquals("1,6", cursor(s), "on the last i");

            keys(s, "j", "0", ".");
            assertEquals(List.of("hihihione", "hihihitwo"), s.getBufferLines(), "dot keeps the count");
            keys(s, "u");
            assertEquals(List.of("hihihione", "two"), s.getBufferLines(), "the repeat undone in one step");
            keys(s, "u");
            assertEquals(List.of("one", "two"), s.getBufferLines(), "the counted insert undone in one step");
        }
    }

    /**
     * {@code 3ihi} ended with Ctrl-C: Neovim gets its own {@code <C-c>}, which ends the insert as
     * Neovim's Ctrl-C does in a terminal: as {@code Esc} does, with the count's copies and
     * {@code InsertLeave} (Vim's, and Neovim's before 0.13, dropped both). {@code .} repeats the
     * insert with its count.
     */
    @Test
    void ctrlCEndsACountedInsertAsNeovimsOwnCtrlCDoes() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("vim.g.left = 0; vim.api.nvim_create_autocmd('InsertLeave', { callback = function() vim.g.left = vim.g.left + 1 end })");
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "3", "i");
            finishEclipseInsert(s, "one\ntwo\n", "hione\ntwo\n", 0, 2, List.of("hione", "two"), "<C-c>");
            assertEquals(List.of("hihihione", "two"), s.getBufferLines(), "Ctrl-C keeps the count's copies");
            assertEquals("n", s.getMode());
            assertEquals(1L, ((Number) s.lua("return vim.g.left")).longValue(), "Ctrl-C runs InsertLeave");

            keys(s, "j", "0", ".");
            assertEquals(List.of("hihihione", "hihihitwo"), s.getBufferLines(), "dot keeps the count");
        }
    }

    /**
     * A plug-in ends an insert and its {@code InsertLeave} handler asks for something (a password, to
     * write the file). No autocommand runs inside that handler, so nothing would tell of the end later:
     * Eclipse must know by then, or the answer is typed into the document.
     */
    @Test
    void theEndOfAnInsertIsKnownWhileItsInsertLeaveHandlerAsks() throws Exception {
        for (boolean typedByNeovim : new boolean[] { false, true }) { // for a moment, before it goes back to Eclipse
            try (NeovimSession s = start()) {
                s.setBufferLines(List.of("one", "two"));
                keys(s, "i");
                waitFor(() -> "i".equals(s.getMode()), "the insert");
                if (typedByNeovim) {
                    s.driveInsertFromNeovim();
                }
                s.lua("""
                        vim.api.nvim_create_autocmd('InsertLeave', { once = true, callback = function()
                          vim.g.answer = vim.fn.input('Password: ')
                        end })
                        vim.schedule(function() vim.cmd('noautocmd normal! zz') vim.cmd.stopinsert() end)""");
                waitFor(() -> !s.isTypingMode(), "the end of the insert");
                for (String key : List.of("a", "b", "<CR>")) {
                    s.inputAsync(key);
                }
                waitFor(() -> "ab".equals(uncheckedLua(s, "return vim.g.answer")), "the prompt answered");
            }
        }
    }

    /**
     * A user's busy {@code CursorMovedI} handler, started by the hand-over's cursor move (here the
     * caret on line 2, Neovim's insert cursor on line 1): the {@code <C-c>} waits for Neovim to
     * answer a request, so the handler runs to its end and the {@code <C-c>} then ends the insert.
     * Sent at once, it cut the handler short with "Keyboard interrupt" (probed on Neovim 0.12.7).
     */
    @Test
    void ctrlCWaitsForABusyCursorMovedIHandlerInsteadOfInterruptingIt() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "i");
            s.lua("""
                    vim.g.handler = 'none'
                    vim.api.nvim_create_autocmd('CursorMovedI', { once = true, callback = function()
                      local ok = pcall(vim.cmd, 'let g:i = 0 | while g:i < 500000 | let g:i += 1 | endwhile')
                      vim.g.handler = ok and 'finished' or 'interrupted'
                    end })""");
            finishEclipseInsert(s, "one\ntwo\n", "one\ntwo\n", 0, 4, List.of("one", "two"), "<C-c>");
            assertEquals("finished", s.lua("return vim.g.handler"), "the handler ran to its end");
            assertEquals("n", s.getMode(), "Ctrl-C ended the insert");
        }
    }

    /**
     * As the test before, with a handler that runs {@code :sleep}: Neovim answers a request in the
     * middle of it, so the {@code <C-c>} waits for the {@code SafeState} notice that comes as the
     * handler ends. Sent after the round trip alone, it interrupted the sleep and the insert stayed
     * open (probed on Neovim 0.12.7).
     */
    @Test
    void ctrlCWaitsForAHandlerThatSleepsInsteadOfInterruptingIt() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "i");
            s.lua("""
                    vim.g.handler = 'none'
                    vim.api.nvim_create_autocmd('CursorMovedI', { once = true, callback = function()
                      local ok = pcall(vim.cmd, 'sleep 300m')
                      vim.g.handler = ok and 'finished' or 'interrupted'
                    end })""");
            finishEclipseInsert(s, "one\ntwo\n", "one\ntwo\n", 0, 4, List.of("one", "two"), "<C-c>");
            assertEquals("finished", s.lua("return vim.g.handler"), "the handler ran to its end");
            assertEquals("n", s.getMode(), "Ctrl-C ended the insert");
        }
    }

    /**
     * As the tests before, with the work queued by the handler instead of done in it: a timer
     * callback that runs {@code :sleep}, and a {@code vim.schedule} callback that runs
     * {@code vim.wait()}. Neither is running when Neovim answers the request (nothing in
     * {@code state()}), but both run before the next {@code SafeState}, so the {@code <C-c>} waits
     * for them. Sent once {@code state()} was empty, it interrupted the timer's sleep, and the
     * scheduled callback's {@code vim.wait()} took it as its own; in both the insert stayed open
     * (probed on Neovim 0.12.7).
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "vim.fn.timer_start(0, function() local ok = pcall(vim.cmd, 'sleep 300m'); vim.g.handler = ok and 'finished' or 'interrupted' end)",
            "vim.schedule(function() local ok = pcall(vim.wait, 300, function() return false end); vim.g.handler = ok and 'finished' or 'interrupted' end)" })
    void ctrlCWaitsForWorkAHandlerQueued(String queue) throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "i");
            s.lua("""
                    vim.g.handler = 'none'
                    vim.api.nvim_create_autocmd('CursorMovedI', { once = true, callback = function()
                      %s
                    end })""".formatted(queue));
            finishEclipseInsert(s, "one\ntwo\n", "one\ntwo\n", 0, 4, List.of("one", "two"), "<C-c>");
            assertEquals("finished", s.lua("return vim.g.handler"), "the queued work ran to its end");
            assertEquals("n", s.getMode(), "Ctrl-C ended the insert");
        }
    }

    /**
     * With {@code 'eventignore'} ignoring {@code SafeState}, the notice the {@code <C-c>} waits for
     * would never come: no wait is arranged, so the {@code <C-c>} goes at once instead of after the
     * timeout, which would log.
     */
    @Test
    void ctrlCDoesNotWaitWhenSafeStateIsIgnored() throws Exception {
        try (NeovimSession s = start(); ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            s.lua("vim.o.eventignore = 'SafeState'");
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "i");
            finishEclipseInsert(s, "one\ntwo\n", "one\ntwo\n", 0, 0, List.of("one", "two"), "<C-c>");
            assertEquals("n", s.getMode(), "Ctrl-C ended the insert");
            log.assertNotLoggedAtOrAbove(Level.WARNING, "did not come to wait for a key");
        }
    }

    /**
     * A handler that asks with {@code input()}: Neovim's mode is {@code c} then, not the insert's,
     * so the {@code <C-c>} goes at once and cancels the prompt, as in a terminal. It does not wait
     * for a {@code SafeState} that would come only after a key (the wait would run out and log).
     */
    @Test
    void ctrlCCancelsAHandlersPromptAtOnce() throws Exception {
        try (NeovimSession s = start(); ExpectedLog log = ExpectedLog.of(KeyInput.class)) {
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "i");
            s.lua("""
                    vim.g.handler = 'none'
                    vim.api.nvim_create_autocmd('CursorMovedI', { once = true, callback = function()
                      vim.g.handler = 'asking'
                      pcall(vim.fn.input, 'name: ')
                      vim.g.handler = 'answered'
                    end })""");
            finishEclipseInsert(s, "one\ntwo\n", "one\ntwo\n", 0, 4, List.of("one", "two"), "<C-c>");
            assertEquals("answered", s.lua("return vim.g.handler"), "the Ctrl-C ended the prompt");
            log.assertNotLoggedAtOrAbove(Level.WARNING, "did not come to wait for a key");
        }
    }

    /**
     * A user's {@code <C-c>} mapping in insert mode holds: the key sent is {@code <C-c>}, and
     * mappings apply to it. Here the mapping marks that it ran and ends the insert with Esc.
     */
    @Test
    void aUsersCtrlCMappingIsHonored() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("vim.g.left = 0; vim.api.nvim_create_autocmd('InsertLeave', { callback = function() vim.g.left = vim.g.left + 1 end })");
            s.lua("vim.keymap.set('i', '<C-c>', function() vim.g.mapped = true return '<Esc>' end, { expr = true })");
            s.setBufferLines(List.of("one", "two"));
            keys(s, "g", "g", "3", "i");
            finishEclipseInsert(s, "one\ntwo\n", "hione\ntwo\n", 0, 2, List.of("hione", "two"), "<C-c>");
            assertEquals(List.of("hihihione", "two"), s.getBufferLines());
            assertEquals("n", s.getMode());
            assertEquals(1L, ((Number) s.lua("return vim.g.left")).longValue(), "the mapping's Esc runs InsertLeave");
            assertEquals(Boolean.TRUE, s.lua("return vim.g.mapped"), "the mapping ran");
        }
    }

    @Test
    void aCountedAppendIsRepeated() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b"));
            keys(s, "g", "g", "3", "A");
            finishEclipseInsert(s, "a\nb\n", "a;\nb\n", 1, 2, List.of("a;", "b"));
            assertEquals(List.of("a;;;", "b"), s.getBufferLines());
            keys(s, "j", ".");
            assertEquals(List.of("a;;;", "b;;;"), s.getBufferLines());
        }
    }

    /**
     * {@code 2o} and {@code 2O}: Neovim opens the copy's line itself, with its own
     * {@code 'autoindent'} (on by default), as in a terminal.
     */
    @Test
    void countedOpenLinesAreRepeatedWithNeovimsIndent() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("  one", "two"));
            keys(s, "g", "g", "2", "o");
            assertEquals(List.of("  one", "  ", "two"), s.getBufferLines(), "Neovim opened an indented line");
            finishEclipseInsert(s, "  one\n  \ntwo\n", "  one\n  x\ntwo\n", 8, 9, List.of("  one", "  x", "two"));
            assertEquals(List.of("  one", "  x", "  x", "two"), s.getBufferLines());

            s.setBufferLines(List.of("one", "  two"));
            keys(s, "g", "g", "j", "2", "O");
            assertEquals(List.of("one", "  ", "  two"), s.getBufferLines());
            finishEclipseInsert(s, "one\n  \n  two\n", "one\n  y\n  two\n", 6, 7, List.of("one", "  y", "  two"));
            assertEquals(List.of("one", "  y", "  y", "  two"), s.getBufferLines());
        }
    }

    /**
     * A counted insert with a line break: each copy has the indent Eclipse typed, not Neovim's
     * {@code 'autoindent'} on top of it ({@code InsertReplay.ENTER}). Under {@code "    foo"},
     * Eclipse's Enter indented 4 and then 2: Neovim's own indent (4, from the line above) is
     * deleted on each new line, and {@code .} repeats the same.
     */
    @Test
    void aCountedInsertWithALineBreakKeepsEclipsesIndentInEachCopy() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("    foo", "end"));
            keys(s, "g", "g", "3", "A");
            finishEclipseInsert(s, "    foo\nend\n", "    foo\n    bar\nend\n", 7, 15, List.of("    foo", "    bar", "end"));
            assertEquals(List.of("    foo", "    bar", "    bar", "    bar", "end"), s.getBufferLines());

            s.setBufferLines(List.of("    foo", "end"));
            keys(s, "g", "g", "2", "A");
            finishEclipseInsert(s, "    foo\nend\n", "    foo\n  baz\nend\n", 7, 13, List.of("    foo", "  baz", "end"));
            assertEquals(List.of("    foo", "  baz", "  baz", "end"), s.getBufferLines(), "Eclipse's 2, not Neovim's 4");
            keys(s, "G", ".");
            assertEquals(List.of("    foo", "  baz", "  baz", "end", "  baz", "  baz"), s.getBufferLines(), "the dot too");
        }
    }

    /**
     * Typing that is not one plain insertion (here {@code c} deleted, {@code X} typed) is not
     * re-typed: the push writes Eclipse's text, and Neovim's insert holds nothing to copy.
     */
    @Test
    void aCountedInsertWithNothingReTypedMakesNoCopies() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abc"));
            keys(s, "g", "g", "3", "A");
            finishEclipseInsert(s, "abc\n", "abX\n", 3, 3, List.of("abX"));
            assertEquals(List.of("abX"), s.getBufferLines());
            assertEquals("n", s.getMode());
        }
    }

    // ---- a push of part of the buffer (INSERT_CTRL_KEYS.md, section 4) ----

    /** Lines 1 .. end-1 replaced: the last line stays, counted from the end; outside the buffer: refused. */
    @Test
    void aPartOfTheBufferIsWrittenCountedFromBothEnds() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b", "c"));
            assertTrue(s.setBufferRegion(1, 1, List.of("B", "x")));
            assertEquals(List.of("a", "B", "x", "c"), s.getBufferLines());
            assertTrue(s.setBufferRegion(0, 0, List.of("a", "B", "x", "c")), "equal: nothing written");
            assertEquals(List.of("a", "B", "x", "c"), s.getBufferLines());
            assertTrue(s.setBufferRegion(2, 1, List.of()), "a line deleted");
            assertEquals(List.of("a", "B", "c"), s.getBufferLines());
            assertFalse(s.setBufferRegion(9, 0, List.of("z")), "not inside the buffer");
            assertEquals(List.of("a", "B", "c"), s.getBufferLines());
        }
    }

    // ---- the user's insert mappings and abbreviations are kept (INSERT_CTRL_KEYS.md, section 3) ----

    /**
     * The re-typing at Esc applies none of the user's insert mappings or abbreviations: Eclipse
     * typed " teh jk", and that is what Neovim gets, although {@code jk} is mapped to Esc and
     * {@code teh} is an abbreviation. They are kept for the keys Neovim reads itself.
     */
    @Test
    void theReTypingAtEscAppliesNoInsertMappingOrAbbreviation() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            keys(s, ":inoremap jk <lt>Esc><CR>", ":iabbrev teh the<CR>");
            keys(s, "g", "g", "A");
            finishEclipseInsert(s, "one\ntwo\n", "one teh jk\ntwo\n", 3, 10, List.of("one teh jk", "two"));
            assertEquals("n", s.getMode());
            keys(s, "j", ".");
            assertEquals(List.of("one teh jk", "two teh jk"), s.getBufferLines(), "dot repeats the text as typed");

            keys(s, "o", "teh ", "<Esc>"); // keys Neovim reads itself: the abbreviation applies
            assertEquals("the ", s.getBufferLines().get(2));
        }
    }

    /**
     * The other half of the test above: in an insert Neovim
     * drives itself, the user's insert mapping applies, because every key goes to Neovim as typed. A
     * block insert ({@code Ctrl-V j I}) and an insert while recording a macro are such inserts. With
     * {@code inoremap jk <Esc>}, {@code jk} ends both, as in Neovim alone: {@code x} goes on both lines,
     * and the macro holds {@code iyjk}, which replays as an insert of {@code y}.
     */
    @Test
    void inAnInsertNeovimDrivesTheUsersInsertMappingApplies() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("aa", "bb", "cc"));
            keys(s, ":inoremap jk <lt>Esc><CR>");

            keys(s, "g", "g", "<C-v>", "j", "I");
            assertTrue(s.isNeovimDrivenInsert(), "a block insert is Neovim's");
            keys(s, "x", "j", "k");
            assertEquals("n", s.getMode(), "jk left the block insert");
            assertEquals(List.of("xaa", "xbb", "cc"), s.getBufferLines(), "and Neovim repeated it on each line");

            keys(s, "G", "0", "q", "q", "i");
            assertTrue(s.isNeovimDrivenInsert(), "an insert while recording is Neovim's");
            keys(s, "y", "j", "k");
            assertEquals("n", s.getMode(), "jk left the insert while recording");
            keys(s, "q");
            assertEquals(List.of("xaa", "xbb", "ycc"), s.getBufferLines());
            keys(s, "g", "g", "0", "@", "q");
            assertEquals("n", s.getMode(), "the macro's jk ends its insert too");
            assertEquals(List.of("yxaa", "xbb", "ycc"), s.getBufferLines(), "the macro recorded iyjk, as typed");
        }
    }

    /**
     * Neovim asks for the typed text as an insert ends, before the user's own handlers run, those of {@code init.lua}
     * included ({@link NvimExecutable#INSERT_END_HOOK}), and takes it for the attached editor's window only.
     */
    @Test
    void theTypedTextIsThereBeforeTheHandlersOfInitLua() throws Exception {
        String handler = "lua vim.api.nvim_create_autocmd('InsertLeavePre', { callback = function() "
                + "vim.g.seen = vim.api.nvim_buf_get_lines(0, 0, 1, false)[1] end })";
        try (NeovimSession s = start(List.of("--clean", "--cmd", handler))) {
            s.setBufferLines(List.of("alpha", "beta"));
            List<String> written = new CopyOnWriteArrayList<>();
            keys(s, "i");
            waitFor(s::isTypingMode, "the insert");
            NeovimBarrier.pass(s);
            s.setTypedTextSource(() -> new TypedText(List.of("ABalpha", "beta"), new CursorPos(1, 2), "AB", written::add));
            s.lua("vim.schedule(function() vim.cmd.stopinsert() end)");
            waitFor(() -> !s.isTypingMode(), "the end of the insert");
            NeovimBarrier.pass(s);
            assertEquals("ABalpha", s.lua("return vim.g.seen"));
            assertEquals(List.of("ABalpha", "beta"), s.getBufferLines());
            assertEquals(List.of(""), written);
            keys(s, "j.");
            waitFor(() -> List.of("ABalpha", "bABeta").equals(uncheckedLines(s)), "`.` to repeat the text");

            s.lua("vim.api.nvim_open_win(vim.api.nvim_create_buf(true, false), true, "
                    + "{ relative = 'editor', row = 1, col = 1, width = 20, height = 3 })"); // a plug-in's prompt
            keys(s, "i");
            waitFor(s::isTypingMode, "the insert");
            NeovimBarrier.pass(s);
            s.lua("vim.schedule(function() vim.cmd.stopinsert() end)");
            waitFor(() -> !s.isTypingMode(), "the end of the insert");
            NeovimBarrier.pass(s);
            assertEquals("", s.lua("return vim.api.nvim_get_current_line()"));
            assertEquals(1, written.size());
        }
    }

    /**
     * What a push after the end of an insert waits for: the {@code InsertLeave} handlers, though Neovim answers
     * requests while one is in {@code vim.wait()}. Not for a prompt: it waits for the user, whose keys come
     * behind the push.
     */
    @Test
    void theHandlersOfAnInsertsEndAreWaitedForButNoPrompt() throws Exception {
        for (boolean prompt : new boolean[] { false, true }) {
            try (NeovimSession s = start()) {
                s.setBufferLines(List.of("one", "two"));
                keys(s, "i");
                waitFor(() -> "i".equals(s.getMode()), "the insert");
                s.lua("vim.api.nvim_create_autocmd('InsertLeave', { callback = function() vim.g.begun = true "
                        + (prompt ? "vim.fn.input('Password: ')" : "vim.wait(300)") + " vim.g.done = true end }) "
                        + "vim.schedule(function() vim.cmd.stopinsert() end)");
                waitFor(() -> Boolean.TRUE.equals(uncheckedLua(s, "return vim.g.begun")), "the handler");
                s.awaitInsertLeaveHandlers();
                assertEquals(prompt ? null : true, s.lua("return vim.g.done"));
                if (prompt) {
                    s.inputAsync("<CR>");
                    waitFor(() -> Boolean.TRUE.equals(uncheckedLua(s, "return vim.g.done")), "the prompt answered");
                }
            }
        }
    }

    /**
     * {@code Ctrl-O} in an insert Neovim drives to its end goes through Normal mode and back: the insert stays
     * Neovim's, though InsertLeavePre tells of an end first.
     */
    @Test
    void oneCommandInAnInsertNeovimDrivesLeavesItNeovims() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abc"));
            keys(s, "q", "q", "i");
            assertTrue(s.isNeovimDrivenInsert(), "an insert while recording is Neovim's");
            s.lua("vim.api.nvim_feedkeys(vim.keycode('<C-o>l'), 'nt', false)");
            waitFor(() -> Integer.valueOf(1).equals(asInt(uncheckedLua(s, "return vim.api.nvim_win_get_cursor(0)[2]"))), "the command run");
            NeovimBarrier.pass(s);
            assertTrue(s.isNeovimDrivenInsert());
        }
    }

    private static Integer asInt(Object number) {
        return number instanceof Number n ? n.intValue() : null;
    }

    /**
     * A sync point with real Neovim: " foo" typed by Eclipse, then Ctrl-U. The re-typed text is
     * this insert's, so Ctrl-U deletes just it; the user's own mapping of Ctrl-U applies to the key.
     */
    @Test
    void aSyncPointKeyGoesThroughTheUsersMappingAfterTheTypedText() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two"));
            keys(s, ":inoremap <lt>C-u> <lt>C-u>U<CR>");
            keys(s, "g", "g", "A");
            List<String> document = List.of("one foo", "two");
            s.setLeaveInsertPush(null, () -> {
                try {
                    s.setBufferLines(document);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            CountDownLatch handled = new CountDownLatch(1);
            Runnable listener = handled::countDown;
            s.addInputHandledListener(listener);
            try {
                s.syncInsertThenInputAsync(InsertReplay.syncPoint("one\ntwo\n", "one foo\ntwo\n", 3, 7), "<C-u>");
                assertTrue(handled.await(WAIT_MS, TimeUnit.MILLISECONDS), "the sync point was handled");
            } finally {
                s.removeInputHandledListener(listener);
            }
            assertEquals(List.of("oneU", "two"), s.getBufferLines());
            assertTrue(s.isTypingMode(), "the insert goes on");
        }
    }

    // ---- blockwise visual ----

    private static void keys(NeovimSession s, String... keys) throws Exception {
        for (String key : keys) {
            s.input(key);
        }
    }

    @Test
    void blockwiseSelectionIsReportedWithBothCorners() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abcd", "efgh", "ijkl"));
            List<VisualSelection> seen = new CopyOnWriteArrayList<>();
            s.addSelectionListener(seen::add);
            keys(s, "g", "g", "<C-v>", "j", "l");
            VisualSelection last = seen.get(seen.size() - 1);
            assertTrue(last.isBlockWise(), "mode=" + last.mode());
            assertEquals(1, last.startLine1Based());
            assertEquals(0, last.startCol0Based());
            assertEquals(2, last.endLine1Based());
            assertEquals(1, last.endCol0Based());
            assertEquals(List.of(new BlockSelection.ByteRange(1, 1, 2), new BlockSelection.ByteRange(2, 1, 2)),
                    last.block(), "Neovim's getregionpos: bytes 1-2 of each line");
        }
    }

    @Test
    void blockDeleteRemovesTheRectangle() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abcd", "efgh", "ijkl"));
            keys(s, "g", "g", "<C-v>", "j", "l", "d");
            assertEquals(List.of("cd", "gh", "ijkl"), s.getBufferLines());
        }
    }

    @Test
    void blockInsertIsRepeatedOnEveryLineWhenNeovimSeesTheTyping() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abcd", "efgh", "ijkl"));
            keys(s, "g", "g", "<C-v>", "j", "j", "I");
            assertTrue(s.isNeovimDrivenInsert(), "insert started from block visual must be driven by Neovim");
            keys(s, "x", "y", "<Esc>");
            assertEquals(List.of("xyabcd", "xyefgh", "xyijkl"), s.getBufferLines());
            assertTrue(!s.isNeovimDrivenInsert());
        }
    }

    @Test
    void blockAppendAfterDollarAppendsToEachLineEnd() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("ab", "cdef", "g"));
            keys(s, "g", "g", "<C-v>", "j", "j", "$", "A");
            keys(s, "!", "<Esc>");
            assertEquals(List.of("ab!", "cdef!", "g!"), s.getBufferLines());
        }
    }

    @Test
    void ordinaryInsertIsNotNeovimDriven() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abc"));
            s.input("i");
            assertTrue(s.isTypingMode());
            assertTrue(!s.isNeovimDrivenInsert(), "plain insert stays Eclipse-driven");
        }
    }

    @Test
    void modeTracksInsertAndEscape() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("abc"));
            s.input("i");
            assertTrue(s.isTypingMode(), "mode=" + s.getMode());
            s.input("<Esc>");
            assertEquals("n", s.getMode());
        }
    }

    @Test
    void bufferChangeListenerSeesDeletion() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b", "c"));
            List<BufferChange> changes = new CopyOnWriteArrayList<>();
            s.addBufferChangeListener(changes::add);
            s.input("d");
            s.input("d");
            long deadline = System.currentTimeMillis() + WAIT_MS;
            while (changes.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
            }
            assertTrue(!changes.isEmpty(), "no buffer change notification received");
        }
    }

    // ---- Neovim's own command line, as the : box shows it (A2) ----

    /** {@link NeovimSession#lua}, or {@code null} if it failed: for {@link #waitFor} conditions. */
    private static Object luaOrNull(NeovimSession s, String code) {
        try {
            return s.lua(code);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The command line Neovim has open, as {@code getcmdtype()} and {@code getcmdline()} together
     * ({@code ":echo"}), with its cursor's byte position after a {@code |}; {@code null} while none
     * is open or the call fails. Neovim draws it itself (ui2).
     */
    private static String cmdline(NeovimSession s) {
        Object line = luaOrNull(s, "return vim.fn.mode() == 'c' and (vim.fn.getcmdtype() .. vim.fn.getcmdline()"
                + " .. '|' .. vim.fn.getcmdpos()) or vim.NIL");
        return line instanceof String text ? text : null;
    }

    @Test
    void typingOnTheCommandLineIsNeovimsWithItsCursor() throws Exception {
        try (NeovimSession s = start()) {
            keys(s, ":", "e", "c", "h", "o", "<Left>");
            waitFor(() -> ":echo|4".equals(cmdline(s)), "the line and the cursor after <Left>: " + cmdline(s));
            keys(s, "<Esc>");
            waitFor(() -> cmdline(s) == null, "the line closed");
        }
    }

    /** Neovim's own history: Up recalls the last command. */
    @Test
    void upRecallsNeovimsHistory() throws Exception {
        try (NeovimSession s = start()) {
            keys(s, ":", "l", "e", "t", " ", "g", ":", "x", "=", "1", "<CR>");
            keys(s, ":", "<Up>");
            waitFor(() -> String.valueOf(cmdline(s)).startsWith(":let g:x=1|"), "the history entry: " + cmdline(s));
        }
    }

    /** {@code :Eclipse <Tab>} completes the table's commands, with real keys; the command runs as if typed. */
    @Test
    void tabCompletesTheNameOfAnEclipseCommand() throws Exception {
        try (NeovimSession s = start()) {
            List<String> commands = new CopyOnWriteArrayList<>();
            s.addHostCommandListener(command -> commands.add(command.kind() + " " + command.args()));
            keys(s, ":", "E", "c", "l", "i", "p", "s", "e", " ", "t", "a", "b", "l", "<Tab>");
            waitFor(() -> String.valueOf(cmdline(s)).startsWith(":Eclipse tablast|"), "the name completed: " + cmdline(s));
            assertEquals(List.of(), commands, "completing runs nothing");
            keys(s, "<CR>");
            waitFor(() -> !commands.isEmpty(), "the command");
            assertEquals(List.of("TAB_LAST []"), commands);
        }
    }

    /** Tab is Neovim's completion; the candidates are Neovim's popup menu, drawn as a float. */
    @Test
    void tabCompletesAndNeovimsMenuListsTheCandidates() throws Exception {
        try (NeovimSession s = start()) {
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            keys(s, ":", "c", "o", "l", "o", " ", "<Tab>");
            waitFor(() -> !reports.isEmpty() && reports.get(reports.size() - 1).stream()
                    .anyMatch(f -> f.grid().window() == -1 && rows(f.grid()).stream().anyMatch(r -> r.contains("default"))),
                    "colorscheme candidates in the popup menu: " + reports);
            assertTrue(String.valueOf(cmdline(s)).startsWith(":colo "), cmdline(s));
            keys(s, "<Esc>");
        }
    }

    /** A line a mapping opens is Neovim's like any other. */
    @Test
    void aLineOpenedByAMappingIsNeovims() throws Exception {
        try (NeovimSession s = start()) {
            s.command("nnoremap ; :%s/");
            keys(s, ";");
            waitFor(() -> String.valueOf(cmdline(s)).startsWith(":%s/|"), "the mapping's line: " + cmdline(s));
        }
    }

    /** {@code :} in visual mode: Neovim puts the range in itself. */
    @Test
    void colonInVisualModeGetsNeovimsRange() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("a", "b"));
            keys(s, "V", "j", ":");
            waitFor(() -> String.valueOf(cmdline(s)).startsWith(":'<,'>|"), "the visual range: " + cmdline(s));
        }
    }

    /** A prompt ({@code input()}) is a command line too: its text is Neovim's line. */
    @Test
    void aPromptIsNeovimsLine() throws Exception {
        try (NeovimSession s = start()) {
            s.inputAsync(":call input('Name: ', 'def')<CR>");
            waitFor(() -> "@def|4".equals(cmdline(s)), "the prompt's line: " + cmdline(s));
            keys(s, "<Esc>");
        }
    }

    /** A paste goes into the line as text: {@code <} stays a character. */
    @Test
    void aPasteGoesIntoTheLine() throws Exception {
        try (NeovimSession s = start()) {
            keys(s, ":");
            s.pasteAsync("echo \"<x>\"");
            waitFor(() -> String.valueOf(cmdline(s)).startsWith(":echo \"<x>\"|"), "the pasted text: " + cmdline(s));
            keys(s, "<Esc>");
        }
    }

    /** While a search is typed, the cursor follows Neovim's preview of the match; Esc puts it back. */
    @Test
    void theCursorFollowsTheMatchWhileASearchIsTyped() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two", "three"));
            keys(s, "/", "t", "h");
            waitFor(() -> s.getLastCursor().line1Based() == 3, "the cursor on the match, before Enter");
            keys(s, "<Esc>");
            waitFor(() -> s.getLastCursor().line1Based() == 1, "back where it was");
            keys(s, "/", "t", "w", "<CR>");
            waitFor(() -> s.getLastCursor().line1Based() == 2, "on the match after Enter");
        }
    }

    /** {@code q:} would open a window Eclipse cannot show: it closes at once, with a message. */
    @Test
    void theCommandLineWindowIsDrawnAndEnterRunsItsLine() throws Exception {
        try (NeovimSession s = start()) {
            List<CommandWindowView> views = new CopyOnWriteArrayList<>();
            s.addCommandWindowListener(views::add);
            s.lua("vim.fn.histadd(':', 'echo \"from the history\"')");
            keys(s, "q", ":");
            waitFor(() -> views.stream().anyMatch(v -> v.open() && v.grid() != null
                    && rows(v.grid()).stream().anyMatch(r -> r.contains("echo \"from the history\""))),
                    "the window drawn with the history: " + views);
            CommandWindowView open = views.get(views.size() - 1);
            assertEquals(":", open.type());
            assertTrue(open.grid().cursorRow() >= 0, "the cursor is in the window");
            assertTrue(s.isCommandWindowOpen());
            assertEquals(":", String.valueOf(s.lua("return vim.fn.getcmdwintype()")));
            keys(s, "k", "<CR>"); // up to the history line, and run it
            waitFor(() -> !views.get(views.size() - 1).open(), "closed after Enter: " + views);
            waitFor(() -> Ui2Text.shown(s).contains("from the history"), "the line ran");
            assertEquals(1L, ((Number) s.lua("return #vim.tbl_filter(function(w) return not vim.tbl_contains(vim.tbl_values(require('vim._core.ui2').bufs), vim.api.nvim_win_get_buf(w)) end, vim.api.nvim_list_wins())")).longValue());
            assertFalse(s.isCommandWindowOpen());
        }
    }

    /**
     * A click on a history line in the panel moves the window's cursor there, through Neovim's own
     * mouse on the window's grid; the wheel scrolls it. Example: three lines in the history, a
     * click on row 0 puts the cursor on the first.
     */
    @Test
    void aClickInTheCommandLineWindowMovesItsCursorAndTheWheelScrolls() throws Exception {
        try (NeovimSession s = start()) {
            List<CommandWindowView> views = new CopyOnWriteArrayList<>();
            s.addCommandWindowListener(views::add);
            for (int i = 1; i <= 40; i++) {
                s.lua("vim.fn.histadd(':', 'echo " + i + "')");
            }
            keys(s, "q", ":");
            waitFor(() -> views.stream().anyMatch(v -> v.open() && v.grid() != null && v.grid().cursorRow() > 0),
                    "the window drawn, the cursor on its last line: " + views);
            long before = number(s, "return vim.fn.line('.')");
            s.commandWindowMouseAsync("left", "press", "", 0, 2);
            s.commandWindowMouseAsync("left", "release", "", 0, 2);
            waitFor(() -> number(s, "return vim.fn.winline()") == 1, "the cursor on the window's first row");
            assertTrue(number(s, "return vim.fn.line('.')") < before, "moved up to the clicked line");
            long top = number(s, "return vim.fn.line('w0')");
            s.commandWindowMouseAsync("wheel", "up", "", 0, 0);
            waitFor(() -> number(s, "return vim.fn.line('w0')") < top, "scrolled up by the wheel");
        }
    }

    // ---- floating windows without the focus ----

    /** Opens a float over the current window without entering it; its ID is {@code vim.g.float}. */
    private static final String OPEN_FLOAT = """
            local buf = vim.api.nvim_create_buf(false, true)
            vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'float text', 'second row' })
            vim.g.float = vim.api.nvim_open_win(buf, false,
              { relative = 'win', bufpos = { 9, 2 }, width = 14, height = 2, style = 'minimal' })
            """;

    private static List<String> sixtyLines() {
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 60; i++) {
            lines.add("line " + i);
        }
        return lines;
    }

    /**
     * {@code floats} without Neovim's own command line and messages (ui2's windows, always drawn;
     * {@code NeovimUi2IntegrationTest}) and its popup menu: the plug-ins' floats alone.
     */
    private static List<FloatWindow> plugInFloats(NeovimSession s, List<FloatWindow> floats) {
        List<Long> ui2 = new ArrayList<>();
        try {
            Object ids = s.lua("local w = require('vim._core.ui2').wins return { w.cmd, w.msg, w.pager, w.dialog }");
            if (ids instanceof List<?> list) {
                list.forEach(id -> ui2.add(((Number) id).longValue()));
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return floats.stream().filter(f -> f.grid().window() != -1 && !ui2.contains((long) f.grid().window())).toList();
    }

    /**
     * Two floats of the same {@code zindex} reach the listeners in the order Neovim draws them, its
     * {@code compindex}: Telescope's way, through plenary. Its content window is opened first and
     * its frame (blank inside) after, in one redraw, and Neovim draws the content over the frame;
     * moving the content ({@code nvim_win_set_config}) keeps it there. Ordered by the windows'
     * numbers, the frame would lie on top and its blank inside would hide the list.
     */
    @Test
    void floatsOfTheSameZindexAreReportedInNeovimsDrawingOrder() throws Exception {
        try (NeovimSession s = start()) {
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            s.lua("""
                    local function open(lines, row, col, width, height)
                      local b = vim.api.nvim_create_buf(false, true)
                      vim.api.nvim_buf_set_lines(b, 0, -1, false, lines)
                      return vim.api.nvim_open_win(b, false, { relative = 'editor', row = row, col = col,
                        width = width, height = height, zindex = 50, focusable = false })
                    end
                    vim.g.content = open({ 'entry one' }, 3, 3, 12, 1)
                    vim.g.frame = open({ '+------------+', '|            |', '+------------+' }, 2, 2, 14, 3)
                    """);
            long content = number(s, "return vim.g.content");
            long frame = number(s, "return vim.g.frame");
            waitFor(() -> !reports.isEmpty() && order(s, reports).equals(List.of(frame, content)),
                    "the content over its frame, as Neovim draws it: " + reports);
            int seen = reports.size();
            s.lua("vim.api.nvim_win_set_config(vim.g.content, { relative = 'editor', row = 4, col = 3 })");
            waitFor(() -> reports.size() > seen && order(s, reports).equals(List.of(frame, content))
                    && reports.get(reports.size() - 1).stream().anyMatch(f -> f.grid().window() == content && f.row() == 4),
                    "moved, still over its frame: " + reports);
        }
    }

    /** The windows of the plug-ins' floats in the last report, lowest first. */
    private static List<Long> order(NeovimSession s, List<List<FloatWindow>> reports) {
        return plugInFloats(s, reports.get(reports.size() - 1)).stream().map(f -> (long) f.grid().window()).toList();
    }

    /**
     * A floating window a plug-in opens without entering it (key hints, hover text) reaches the
     * listeners with its cells and its place, moves when the text it hangs on scrolls, and is gone
     * when it closes. Example: a float at line 10 of a window showing lines 1 to 23 is on row 10
     * (one below its line); after the text scrolled a line, on row 9.
     */
    @Test
    void aFloatingWindowWithoutTheFocusIsReportedMovesWithItsTextAndGoesWhenClosed() throws Exception {
        try (NeovimSession s = start()) {
            assertTrue(s.floatingWindowsDrawn());
            s.setBufferLines(sixtyLines());
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            s.lua(OPEN_FLOAT);
            waitFor(() -> !reports.isEmpty() && plugInFloats(s, reports.get(reports.size() - 1)).size() == 1
                    && rows(plugInFloats(s, reports.get(reports.size() - 1)).get(0).grid()).get(0).startsWith("float text"),
                    "the float drawn");
            FloatWindow drawn = plugInFloats(s, reports.get(reports.size() - 1)).get(0);
            assertEquals(number(s, "return vim.g.float"), drawn.grid().window());
            assertEquals(14, drawn.grid().width());
            assertEquals(2, drawn.grid().height());
            assertEquals(-1, drawn.grid().cursorRow(), "no cursor: Neovim's is in the editor's window");
            assertEquals(2, drawn.col());
            assertEquals(1L, number(s, "return vim.fn.line('.')"), "the editor's window kept the focus");
            assertEquals(reports.get(reports.size() - 1), s.floatingWindows());
            int row = drawn.row();
            // The editor's window, whose place Neovim said once, right after the UI attached, and the
            // rows under it on the screen (status line, command line), which the editor draws too.
            assertEquals(number(s, "return vim.o.lines"), drawn.hostRows(),
                    "the editor's window and the rows under it: the whole screen");
            keys(s, "<C-e>");
            waitFor(() -> plugInFloats(s, reports.get(reports.size() - 1)).size() == 1
                    && plugInFloats(s, reports.get(reports.size() - 1)).get(0).row() == row - 1,
                    "the float one row up after the text scrolled a line");
            s.lua("vim.api.nvim_win_close(vim.g.float, true)");
            waitFor(() -> plugInFloats(s, reports.get(reports.size() - 1)).isEmpty(), "gone when closed");
            assertEquals(List.of(), plugInFloats(s, s.floatingWindows()));
        }
    }

    /**
     * A click that reaches Neovim after its command-line window closed does nothing. The panel's
     * click and an Enter typed just before it queue in Neovim's input in order, so the Enter can
     * close the window before the plug-in hears of it, and the click then names the closed
     * window's grid. Neovim finds no window for that grid and drops the click, and it gives a new
     * window a new grid number, never the closed one's: the click cannot land in the editor's
     * window, or in a command-line window opened again since. Example: {@code q:}, Ctrl-C, a click
     * on row 0 of the old grid; the file's cursor stays on line 20.
     */
    @Test
    void aClickOnTheGridOfAClosedCommandLineWindowDoesNothing() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("vim.api.nvim_buf_set_lines(0, 0, -1, false, vim.fn.map(vim.fn.range(1, 40), 'string(v:val)'))"
                    + " vim.api.nvim_win_set_cursor(0, {20, 0})");
            for (int i = 1; i <= 40; i++) {
                s.lua("vim.fn.histadd(':', 'echo " + i + "')");
            }
            keys(s, "q", ":");
            waitFor(() -> s.commandWindowGrid() != -1, "the window drawn");
            int gone = s.commandWindowGrid();
            keys(s, "<C-c>", "<C-c>"); // out of the window, nothing run
            waitFor(() -> !s.isCommandWindowOpen() && s.commandWindowGrid() == -1, "closed");
            String cursors = "return vim.inspect(vim.tbl_map(vim.api.nvim_win_get_cursor, vim.tbl_filter(function(w) return not vim.tbl_contains(vim.tbl_values(require('vim._core.ui2').bufs), vim.api.nvim_win_get_buf(w)) end, vim.api.nvim_list_wins())))"
                    + " .. vim.fn.mode() .. vim.fn.getcmdwintype()";

            clickRows(s, gone); // with only the editor's window open
            assertEquals("{ { 20, 0 } }n", s.lua(cursors), "the file's cursor, the mode: unchanged");

            keys(s, "q", ":");
            waitFor(() -> s.commandWindowGrid() != -1, "the window drawn again");
            assertNotEquals(gone, s.commandWindowGrid(), "a new grid for the new window");
            Object open = s.lua(cursors);
            clickRows(s, gone); // with the new command-line window open
            assertEquals(open, s.lua(cursors), "neither window's cursor moved");
        }
    }

    /** Left clicks on rows 0 to 2 of {@code grid}, sent as the panel sends them, then waits until Neovim handled them. */
    private static void clickRows(NeovimSession s, int grid) throws Exception {
        for (int row = 0; row < 3; row++) {
            s.lua("vim.api.nvim_input_mouse('left', 'press', '', " + grid + ", " + row + ", 2)"
                    + " vim.api.nvim_input_mouse('left', 'release', '', " + grid + ", " + row + ", 2)");
        }
        NeovimBarrier.pass(s);
    }

    /** A number Neovim answers ({@code return vim.fn.line('.')}), for a wait's condition; -1 if the call fails. */
    private static long number(NeovimSession s, String lua) {
        try {
            return ((Number) s.lua(lua)).longValue();
        } catch (Exception e) {
            return -1;
        }
    }

    /** Closed in Normal mode: no :quit reaches the editor's window, which would close its editor. */
    @Test
    void closingTheCommandLineWindowInNormalModeQuitsNothingElse() throws Exception {
        try (NeovimSession s = start()) {
            s.lua("vim.api.nvim_create_autocmd('QuitPre', { callback = function() vim.g.quit_seen = vim.fn.getcmdwintype() end })");
            keys(s, "q", ":");
            waitFor(s::isCommandWindowOpen, "open");
            s.closeCommandWindowAsync();
            waitFor(() -> !s.isCommandWindowOpen(), "closed");
            s.lua("return 1"); // the keys typed by the close have been handled
            assertEquals(Boolean.TRUE, s.lua("return vim.g.quit_seen == nil"), "no :quit ran outside the window");
            assertEquals(1L, ((Number) s.lua("return #vim.tbl_filter(function(w) return not vim.tbl_contains(vim.tbl_values(require('vim._core.ui2').bufs), vim.api.nvim_win_get_buf(w)) end, vim.api.nvim_list_wins())")).longValue());
        }
    }

    // ---- a quit Neovim runs itself: told once it is done (the QuitPre net of HOST_COMMANDS) ----

    /**
     * A changed buffer in an editor's window, in a tab of its own, and a record of what happens: each
     * {@code eclipse_buffer_closed} ("closed", when it is that buffer's) and each moment Neovim waits
     * for a key ("idle" and the mode), written to {@code out}, which outlives a Neovim that ends.
     * Neovim fires these events itself here; the Lua specs, whose keys never run out of input, fire
     * them by hand. {@code <F5>} runs {@code command}.
     */
    private static void quitScene(NeovimSession s, Path out, String command) throws Exception {
        s.lua("vim.o.hidden = false"
                + " vim.cmd('noautocmd tabnew')"
                // As an editor's window: the WinNew net closes one it does not know.
                + " package.loaded['neovim4eclipse.windows.shared'].own[vim.api.nvim_get_current_win()] = true"
                + " vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'changed' })"
                + " vim.g.quit_buf = vim.api.nvim_get_current_buf()"
                + " local out = '" + out.toString().replace('\\', '/') + "'"
                + " local function note(text) vim.fn.writefile({ text }, out, 'a') end"
                + " local send = vim.rpcnotify"
                + " vim.rpcnotify = function(chan, name, ...)"
                + "   if name == 'eclipse_buffer_closed' and (...) == vim.g.quit_buf then note('closed') end"
                + "   return send(chan, name, ...)"
                + " end"
                + " vim.api.nvim_create_autocmd('SafeState', { callback = function() note('idle ' .. vim.api.nvim_get_mode().mode) end })"
                + " vim.keymap.set('n', '<F5>', '<Cmd>" + command + "<CR>')");
    }

    private static List<String> noted(Path out) {
        try {
            return Files.exists(out) ? Files.readAllLines(out) : List.of();
        } catch (java.io.IOException e) {
            return List.of(); // being written: the next look reads it
        }
    }

    /** Presses a key that changes nothing and waits until Neovim has been idle in normal mode after it. */
    private static void nextIdle(NeovimSession s, Path out) throws Exception {
        NeovimBarrier.pass(s);
        int before = noted(out).size();
        s.inputAsync("0");
        waitFor(() -> noted(out).stream().skip(before).anyMatch("idle n"::equals), "Neovim idle in normal mode");
    }

    /** Answers the prompt of {@code :confirm} with No, once Neovim is idle in it (the net's drop has run by then). */
    private static void answerNo(NeovimSession s, Path out) throws Exception {
        waitFor(() -> noted(out).contains("idle r?"), "the prompt, with Neovim idle in it: " + noted(out));
        s.inputAsync("n");
    }

    @Test
    void aConfirmedQuitIsToldOnceItsWindowClosed(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("events");
        try (NeovimSession s = start()) {
            quitScene(s, out, "confirm q");
            s.inputAsync("<F5>");
            answerNo(s, out);
            waitFor(() -> noted(out).contains("closed"), "the notice: " + noted(out));
        }
    }

    @Test
    void aConfirmedQuitThatEndsNeovimIsToldAsItEnds(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("events");
        try (ExpectedLog log = ExpectedLog.of(RpcChannel.class); // "Neovim exited unexpectedly"
                NeovimSession s = start()) {
            quitScene(s, out, "confirm qa");
            s.inputAsync("<F5>");
            answerNo(s, out);
            waitFor(() -> !s.isAlive(), "Neovim ended");
            assertTrue(noted(out).contains("closed"), () -> noted(out).toString());
        }
    }

    /** 'eventignorewin' keeps WinClosed from firing; the window is seen gone once Neovim is idle. */
    @Test
    void aQuitWithWinClosedIgnoredInItsWindowIsTold(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("events");
        try (NeovimSession s = start()) {
            quitScene(s, out, "q!");
            s.lua("vim.wo.eventignorewin = 'all'");
            s.inputAsync("<F5>");
            waitFor(() -> noted(out).contains("closed"), "the notice: " + noted(out));
            nextIdle(s, out); // where a second notice would be sent
            NeovimBarrier.pass(s);
            assertEquals(1, noted(out).stream().filter("closed"::equals).count(), "told once");
        }
    }

    /** A user's own editor window marked 'previewwindow' is an editor's all the same. */
    @Test
    void aQuitOfAnEditorsWindowMarkedPreviewIsTold(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("events");
        try (NeovimSession s = start()) {
            quitScene(s, out, "q!");
            s.lua("vim.wo.previewwindow = true");
            s.inputAsync("<F5>");
            waitFor(() -> noted(out).contains("closed"), "the notice: " + noted(out));
            nextIdle(s, out); // where a second notice would be sent
            NeovimBarrier.pass(s);
            assertEquals(1, noted(out).stream().filter("closed"::equals).count(), "told once");
        }
    }

    /** A quit inside a hook on WinClosed: Neovim fires no second WinClosed for the window it closes. */
    @Test
    void aQuitInsideAWinClosedHookIsTold(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("events");
        try (NeovimSession s = start()) {
            quitScene(s, out, "lua vim.api.nvim_win_close(vim.g.other, true)");
            s.lua("local w = vim.api.nvim_get_current_win() vim.cmd('noautocmd split') local x = vim.api.nvim_get_current_win() package.loaded['neovim4eclipse.windows.shared'].own[x] = true vim.g.other = x vim.api.nvim_set_current_win(w) vim.api.nvim_create_autocmd('WinClosed', { once = true, nested = true, callback = function() vim.cmd('quit!') end })");
            s.inputAsync("<F5>");
            waitFor(() -> noted(out).contains("closed"), "the notice: " + noted(out));
            nextIdle(s, out); // where a second notice would be sent
            NeovimBarrier.pass(s);
            assertEquals(1, noted(out).stream().filter("closed"::equals).count(), "told once");
        }
    }

    /**
     * A refused quit, then Eclipse closes the editor's window itself while Neovim is still in insert
     * mode, where the note is kept: no quit, so nothing is told (another editor of the file stays).
     */
    @Test
    void aWindowEclipseClosesAfterARefusedQuitIsNoQuit(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("events");
        try (NeovimSession s = start()) {
            quitScene(s, out, "silent! q");
            s.lua("vim.keymap.set('i', '<F5>', '<Cmd>silent! q<CR>')");
            s.inputAsync("i<F5>");
            NeovimBarrier.pass(s);
            assertTrue(String.valueOf(s.lua("return vim.v.errmsg")).contains("E37"), "Neovim refused the quit");
            assertEquals(Boolean.TRUE, s.lua("return vim.api.nvim_get_current_buf() == vim.g.quit_buf"), "refused");
            assertEquals(false, s.lua("local w = vim.api.nvim_get_current_win()"
                    + " package.loaded['neovim4eclipse.windows'].close(w, -1) return vim.api.nvim_win_is_valid(w)"), "closed");
            int before = noted(out).size();
            s.inputAsync("<Esc>0");
            waitFor(() -> noted(out).stream().skip(before).anyMatch("idle n"::equals), "Neovim idle in normal mode");
            NeovimBarrier.pass(s);
            assertFalse(noted(out).contains("closed"), () -> noted(out).toString());
        }
    }

    /** A quit is told at once, not behind what the input thread is busy with (a session closed then would drop it). */
    @Test
    void aQuitIsToldWhileTheInputThreadIsBusy() throws Exception {
        List<EditorWindow> told = new CopyOnWriteArrayList<>();
        EditorWindow window = new EditorWindow();
        CountDownLatch busy = new CountDownLatch(1);
        try (NeovimSession s = start()) {
            s.setBufferClosedHandler((document, quit) -> told.add(quit));
            s.showWindow(new DocumentBuffer(""), window, "");
            waitFor(() -> window.isOpenIn(s), "the editor's window");
            int winid = window.winid();
            s.runAsync("a long piece of work", () -> {
                busy.countDown();
                try {
                    new CountDownLatch(1).await(); // until the close interrupts it
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(busy.await(TestWait.millis(), TimeUnit.MILLISECONDS), "the input thread is busy");
            // Not quit!, which also deletes an untitled buffer: that notice waits for no thread.
            s.lua("vim.api.nvim_win_call(" + winid + ", function() vim.cmd('quit') end)");
            assertEquals(List.of(window), told, "told before Neovim's answer, with its window");
        }
    }

    /** E37: nothing is told, and once Neovim is idle no note is left for a close of that window. */
    @Test
    void aRefusedQuitIsNotToldNorTakenForALaterClose(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("events");
        try (NeovimSession s = start()) {
            quitScene(s, out, "silent! q");
            s.inputAsync("<F5>");
            NeovimBarrier.pass(s);
            assertTrue(String.valueOf(s.lua("return vim.v.errmsg")).contains("E37"), "Neovim refused the quit");
            assertEquals(Boolean.TRUE, s.lua("return vim.api.nvim_get_current_buf() == vim.g.quit_buf"), "refused");
            nextIdle(s, out); // in normal mode, where the note is dropped
            s.lua("vim.cmd('close!')");
            NeovimBarrier.pass(s);
            assertFalse(noted(out).contains("closed"), () -> noted(out).toString());
        }
    }

    /**
     * Whether Neovim waits for the rest of a command, asked of Neovim now: for a key it blocks on
     * ({@code r}, {@code "}, {@code g}), or for an operator's motion ({@code d}, mode {@code no}).
     */
    private static boolean isCommandHalfTyped(NeovimSession s) {
        try {
            Mode mode = (Mode) s.roundTrip().get(TestWait.millis(), TimeUnit.MILLISECONDS);
            return mode.blocking() || "no".equals(mode.mode());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Closed with a command half typed ({@code r}, {@code "}, {@code g}, {@code d}): the history line
     * under the cursor does not run, and no line of the window changes.
     */
    @Test
    void closingTheCommandLineWindowMidCommandRunsNothing() throws Exception {
        for (String pending : List.of("r", "\"", "g", "d")) {
            try (NeovimSession s = start()) {
                s.lua("vim.fn.histadd(':', 'let g:ran = 1')");
                keys(s, "q", ":");
                waitFor(s::isCommandWindowOpen, "open");
                // Watched in the window's buffer: a change there never reaches the history itself.
                s.lua("vim.api.nvim_buf_attach(0, false, { on_lines = function() vim.g.changed = true end })");
                // On the history line, a command waiting for its next key. Queued, as the editor sends
                // keys: typed from this thread they could overtake the question the window's BufEnter
                // queued (DocumentBuffers.returnFromEnter). While Neovim waits for the key after r, " or
                // g it would not answer it, and the keys that close the window would wait behind it.
                s.inputAsync("k");
                s.inputAsync(pending);
                waitFor(() -> isCommandHalfTyped(s), pending + " half typed"); // a queued key that fails is only logged
                s.closeCommandWindowAsync();
                waitFor(() -> !s.isCommandWindowOpen(), "closed after " + pending);
                s.lua("return 1");
                assertEquals(Boolean.TRUE, s.lua("return vim.g.ran == nil"), "the line did not run after " + pending);
                assertEquals(Boolean.TRUE, s.lua("return vim.g.changed == nil"),
                        "and no line changed (r replaced no character) after " + pending);
            }
        }
    }

    @Test
    void closingTheCommandLineWindowRunsNothingEvenInInsertMode() throws Exception {
        try (NeovimSession s = start()) {
            List<CommandWindowView> views = new CopyOnWriteArrayList<>();
            s.addCommandWindowListener(views::add);
            keys(s, "q", ":");
            waitFor(s::isCommandWindowOpen, "open");
            keys(s, "i", "l", "e", "t", " ", "g", ":", "x", "=", "1"); // a line typed, not run
            s.closeCommandWindowAsync();
            waitFor(() -> !s.isCommandWindowOpen(), "closed: " + views);
            assertEquals("", String.valueOf(s.lua("return vim.fn.getcmdwintype()")));
            assertEquals(Boolean.TRUE, s.lua("return vim.g.x == nil"), "the line did not run");
            assertEquals("n", String.valueOf(s.lua("return vim.api.nvim_get_mode().mode")));
        }
    }

    /** How many windows that are not floats (ui2's, for one) the current tabpage has. */
    private static final String PLAIN_WINDOWS = "return #vim.tbl_filter(function(w) return vim.api.nvim_win_get_config(w).relative == '' end, vim.api.nvim_tabpage_list_wins(0))";

    /**
     * Ex mode ({@code 1q:}, {@code :exmode}) is a command-line window that stays open after Enter:
     * each line runs in the window it was opened from, and {@code :vi} ends it, leaving no window
     * behind. The window shows as {@code q:}'s does, and closes as it does.
     */
    @Test
    void exModeIsACommandLineWindowThatStaysOpenUntilVi() throws Exception {
        try (NeovimSession s = start()) {
            s.setBufferLines(List.of("one", "two", "three"));
            String doc = String.valueOf(s.lua("return vim.api.nvim_get_current_buf()"));
            keys(s, "1", "q", ":");
            waitFor(s::isCommandWindowOpen, "open");
            keys(s, "2", "d", "<CR>"); // Ex mode starts in Insert mode
            waitFor(() -> {
                try {
                    return Boolean.TRUE.equals(s.lua("return vim.api.nvim_buf_line_count(" + doc + ") == 2"));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, "the line ran");
            assertEquals(List.of("one", "three"), s.lua("return vim.api.nvim_buf_get_lines(" + doc + ", 0, -1, false)"));
            assertTrue(s.isCommandWindowOpen(), "still open after a line");
            keys(s, "v", "i", "<CR>");
            waitFor(() -> !s.isCommandWindowOpen(), "closed by :vi");
            assertEquals(1L, ((Number) s.lua(PLAIN_WINDOWS)).longValue(), "no window left");
            assertEquals("n", s.getMode());

            keys(s, "1", "q", ":");
            waitFor(s::isCommandWindowOpen, "open again");
            s.closeCommandWindowAsync();
            waitFor(() -> !s.isCommandWindowOpen(), "closed as q: is");
            assertEquals(1L, ((Number) s.lua(PLAIN_WINDOWS)).longValue(), "no window left");
            assertEquals("n", s.getMode());
        }
    }

    @Test
    void ctrlFOnTheCommandLineOpensTheWindowWithTheLine() throws Exception {
        try (NeovimSession s = start()) {
            List<CommandWindowView> views = new CopyOnWriteArrayList<>();
            s.addCommandWindowListener(views::add);
            keys(s, ":", "e", "c", "h", "o", " ", "4", "2", "<C-f>");
            waitFor(() -> views.stream().anyMatch(v -> v.open() && v.grid() != null
                    && rows(v.grid()).stream().anyMatch(r -> r.contains("echo 42"))), "the window with the line: " + views);
            // Ctrl-C in the window: back to the command line, with the line under the cursor.
            keys(s, "<C-c>");
            waitFor(() -> !s.isCommandWindowOpen() && String.valueOf(cmdline(s)).startsWith(":echo 42|"),
                    "back on the line: " + cmdline(s));
            keys(s, "<Esc>");
        }
    }

    /**
     * The window's highlights are known though Neovim defined some before the session listened:
     * {@code :echo} is a Vim command, bold in Neovim's default colorscheme ({@code Statement}),
     * light or dark.
     */
    @Test
    void theCommandLineWindowsHighlightsAreKnownFromTheStart() throws Exception {
        try (NeovimSession s = start()) {
            List<CommandWindowView> views = new CopyOnWriteArrayList<>();
            s.addCommandWindowListener(views::add);
            s.lua("vim.fn.histadd(':', 'echo 1')");
            keys(s, "q", ":");
            waitFor(() -> views.stream().anyMatch(v -> v.grid() != null && rows(v.grid()).stream().anyMatch(r -> r.contains("echo 1"))),
                    "the window drawn: " + views);
            GridSnapshot grid = views.get(views.size() - 1).grid();
            int row = rows(grid).indexOf(rows(grid).stream().filter(r -> r.contains("echo 1")).findFirst().orElseThrow());
            int col = grid.row(row).indexOf("echo");
            assertTrue(grid.attr(grid.hlAt(row, col)).bold(), "echo in Statement's bold: " + grid.attr(grid.hlAt(row, col)));
        }
    }

    private static List<String> rows(GridSnapshot grid) {
        List<String> rows = new ArrayList<>();
        for (int r = 0; r < grid.height(); r++) {
            rows.add(grid.row(r));
        }
        return rows;
    }

    @Test
    void closeIsIdempotentAndStopsTheProcess() throws Exception {
        NeovimSession s = start();
        s.close();
        s.close();
        assertTrue(!s.isAlive());
    }
}
