// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.FloatWindow;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/**
 * Neovim's ui2 ({@link LuaScripts#UI2}) with the session's real UI attached: what ui2 shows comes
 * with redraws, which the Lua specs' headless Neovim does not make while keys are fed
 * ({@code ui2_spec.lua} pins the rest). The session reports ui2's windows as floats to draw
 * ({@code util/Grids}), with the cursor in its line, from the start, before plug-ins' floats are.
 */
@Tag("integration")
class NeovimUi2IntegrationTest {

    private static final String NVIM = TestNeovim.PATH;

    private static NeovimSession start(String... args) throws Exception {
        TestNeovim.require();
        return NeovimSession.start(NVIM, List.of(args));
    }

    private static void waitFor(BooleanSupplier condition, String what) throws Exception {
        TestWait.until(what, condition::getAsBoolean, () -> "it did not happen");
    }

    private static long number(NeovimSession s, String lua) {
        try {
            return ((Number) s.lua(lua)).longValue();
        } catch (Exception e) {
            return -1;
        }
    }

    /** The last report's float showing window {@code win}, or null. */
    private static FloatWindow window(List<List<FloatWindow>> reports, long win) {
        if (reports.isEmpty()) {
            return null;
        }
        for (FloatWindow f : reports.get(reports.size() - 1)) {
            if (f.grid().window() == win) {
                return f;
            }
        }
        return null;
    }

    private static String text(FloatWindow f) {
        StringBuilder all = new StringBuilder();
        for (int r = 0; r < f.grid().height(); r++) {
            all.append(f.grid().row(r)).append('\n');
        }
        return all.toString();
    }

    /** A typed {@code :} line is ui2's cmd window, drawn with the cursor after the typed text. */
    @Test
    void theTypedLineIsUi2sWindowDrawnWithTheCursor() throws Exception {
        try (NeovimSession s = start("--clean")) {
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            long cmd = number(s, "return require('vim._core.ui2').wins.cmd");
            assertEquals(1L, number(s, "return vim.o.cmdheight"));
            for (String key : List.of(":", "e", "c", "h")) {
                s.input(key);
            }
            waitFor(() -> {
                FloatWindow line = window(reports, cmd);
                return line != null && line.grid().row(0).startsWith(":ech") && line.grid().cursorCol() == 4;
            }, "ui2's line with ':ech' and the cursor after it: " + reports);
            FloatWindow line = window(reports, cmd);
            assertEquals(0, line.grid().cursorRow());
            assertEquals(line.hostRows() - 1, line.row(), "over the editor's last row");
            s.input("<Esc>");
        }
    }

    /** A message of three lines and g< show ui2's text in its floats; g< enters the pager, drawn with the cursor. */
    @Test
    void outputAndThePagerAreUi2sFloats() throws Exception {
        try (NeovimSession s = start("--clean")) {
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            for (String key : List.of(":", "e", "c", "h", "o", " ", "\"", "o", "n", "e", "\\", "n", "t", "w", "o", "\"", "<CR>")) {
                s.input(key);
            }
            long pager = number(s, "return require('vim._core.ui2').wins.pager");
            s.input("g");
            s.input("<lt>");
            waitFor(() -> number(s, "return vim.api.nvim_get_current_win()") == pager, "the cursor in the pager");
            waitFor(() -> {
                FloatWindow f = window(reports, pager);
                return f != null && text(f).contains("two") && f.grid().cursorRow() >= 0;
            }, "the pager drawn with the output and the cursor: " + reports);
            s.input("q");
            waitFor(() -> number(s, "return vim.api.nvim_get_current_win()") != pager, "q leaves the pager");
        }
    }

    /** The command row's text; ui2 draws a {@code :} line with one cell more, for the cursor. */
    private static String row(NeovimSession s) throws Exception {
        return String.valueOf(s.lua(
                "return vim.api.nvim_buf_get_lines(require('vim._core.ui2').bufs.cmd, 0, -1, false)[1] or ''"))
                .stripTrailing();
    }

    /**
     * A line Eclipse carries out is run as its {@code :Eclipse} replacement; the command row keeps
     * the line as typed, as Neovim leaves a line that ran, not the replacement's words.
     */
    @Test
    void theRowShowsTheLineAsTypedNotItsEclipseReplacement() throws Exception {
        try (NeovimSession s = start("--clean")) {
            for (String key : List.of(":", "w", "i", "n", "c", "m", "d", " ", "l", "<CR>")) {
                s.input(key);
            }
            NeovimBarrier.pass(s);
            assertEquals(":wincmd l", row(s));
            assertEquals("wincmd l", s.lua("return vim.fn.histget(':', -1)"), "the history holds it as typed too");
        }
    }

    /** The same for a bang command, run as {@code :Eclipse!}: {@code :e!} shows as typed. */
    @Test
    void theRowShowsABangLineAsTypedNotItsEclipseReplacement() throws Exception {
        try (NeovimSession s = start("--clean")) {
            for (String key : List.of(":", "e", "!", "<CR>")) {
                s.input(key);
            }
            NeovimBarrier.pass(s);
            assertEquals(":e!", row(s));
        }
    }

    /**
     * A plug-in that redraws as the line ends, after the plug-in replaced it, has Neovim draw the
     * replacement ({@code :Eclipse ++run 77696e...}); the line as typed is put back over it.
     */
    @Test
    void theRowShowsTheLineAsTypedWhenAPluginRedrawsAsItEnds() throws Exception {
        try (NeovimSession s = start("--clean")) {
            s.lua("vim.api.nvim_create_autocmd('CmdlineLeave', { callback = function()"
                    + " vim.cmd.redraw()"
                    + " vim.g.drawn = vim.api.nvim_buf_get_lines(require('vim._core.ui2').bufs.cmd, 0, -1, false)[1]"
                    + " end })");
            for (String key : List.of(":", "w", "i", "n", "c", "m", "d", " ", "l", "<CR>")) {
                s.input(key);
            }
            NeovimBarrier.pass(s);
            String drawn = String.valueOf(s.lua("return vim.g.drawn"));
            assertTrue(drawn.startsWith(":Eclipse "), "the replacement was drawn: " + drawn);
            waitFor(() -> {
                try {
                    return ":wincmd l".equals(row(s));
                } catch (Exception e) {
                    return false;
                }
            }, "the line as typed on the command row");
        }
    }

    /**
     * A user's {@code 'cmdheight'} 0 ({@code init.lua}, here {@code --cmd}) is kept as a wish: Neovim
     * stays at 1, the session reports no row for the line, and messages go to ui2's message window;
     * {@code :set ch=1} and {@code :set ch=0} later switch both ways.
     */
    @Test
    void cmdheightZeroKeepsNeovimsRowAndTellsTheEditor() throws Exception {
        try (NeovimSession s = start("--clean", "--cmd", "set cmdheight=0")) {
            String target = "return require('vim._core.ui2').cfg.msg.targets.default";
            waitFor(() -> s.commandLineRows() == 0, "no row for the line");
            assertEquals(1L, number(s, "return vim.o.cmdheight"), "Neovim's own stays 1: no window shrinks");
            assertEquals("msg", s.lua(target), "messages to ui2's message window");
            s.lua("vim.o.cmdheight = 1");
            waitFor(() -> s.commandLineRows() == 1, "the row back after :set ch=1");
            assertEquals("cmd", s.lua(target), "messages back on the line's row");
            s.input(":set cmdheight=0<CR>");
            waitFor(() -> s.commandLineRows() == 0 && number(s, "return vim.o.cmdheight") == 1,
                    "no row again after :set ch=0, and Neovim's back at 1");
            waitFor(() -> number(s, "return require('vim._core.ui2').cmdheight") == 1,
                    "ui2 heard the 1 too: else it sets 0 again at each line's end, and the text moves");
            assertEquals("msg", s.lua(target));
        }
    }

    /**
     * Eclipse's UI attaches with {@code ext_messages}, and Neovim then sets {@code 'cmdheight'} 0
     * itself: that is not the user's wish, so the row stays. A 0 set from Lua in the config is.
     */
    @Test
    void onlyAZeroTheUserSetIsTheirWish() throws Exception {
        try (NeovimSession s = start("--clean")) {
            assertEquals(1, s.commandLineRows(), "no config: the row stays");
            assertEquals("cmd", s.lua("return require('vim._core.ui2').cfg.msg.targets.default"));
        }
        try (NeovimSession s = start("--clean", "--cmd", "lua vim.o.cmdheight = 0")) {
            waitFor(() -> s.commandLineRows() == 0, "a 0 from the config's Lua");
        }
    }

    /** A config that chose ui2's message window itself keeps it when 'cmdheight' goes from 0 to 1. */
    @Test
    void aConfigsOwnMessageTargetIsKept() throws Exception {
        try (NeovimSession s = start("--clean", "--cmd", "set cmdheight=0",
                "--cmd", "lua require('vim._core.ui2').cfg.msg.targets = 'msg'")) {
            waitFor(() -> s.commandLineRows() == 0, "no row for the line");
            s.lua("vim.o.cmdheight = 1");
            waitFor(() -> s.commandLineRows() == 1, "the row back");
            assertEquals("msg", s.lua("return require('vim._core.ui2').cfg.msg.targets.default"), "the config's choice, not moved back");
        }
    }

    /**
     * With {@code 'cmdheight'} 0, a prompt's list ({@code inputlist()}, {@code z=}) stays with its
     * prompt, in ui2's dialog window, not in the message window, which would drop it after a few
     * seconds while the prompt still waits.
     */
    @Test
    void aPromptsListStaysWithItsPromptWithCmdheightZero() throws Exception {
        try (NeovimSession s = start("--clean", "--cmd", "set cmdheight=0")) {
            waitFor(() -> s.commandLineRows() == 0, "no row for the line");
            String dialog = "local b = require('vim._core.ui2').bufs.dialog;"
                    + " return vim.api.nvim_buf_is_valid(b) and table.concat(vim.api.nvim_buf_get_lines(b, 0, -1, false), '|') or ''";
            String msg = "return table.concat(vim.api.nvim_buf_get_lines(require('vim._core.ui2').bufs.msg, 0, -1, false), '|')";
            s.input(":call inputlist(['Pick one:', '1. alpha', '2. beta'])<CR>");
            waitFor(() -> {
                try {
                    return String.valueOf(s.lua(dialog)).contains("2. beta");
                } catch (Exception e) {
                    return false;
                }
            }, "the list in the prompt's dialog window: " + Ui2Text.shown(s));
            assertTrue(!String.valueOf(s.lua(msg)).contains("2. beta"), "not in the message window");
            s.input("1<CR>");
        }
    }

    /**
     * A 0 set where no OptionSet fires ({@code :noautocmd}, an autocommand without
     * {@code nested}) is taken as the user's 0 too, at Neovim's next wait for input: the row goes,
     * and Neovim's own is back at 1, so its window keeps the editor's rows.
     */
    @Test
    void aZeroSetWithoutAutocommandsIsTakenToo() throws Exception {
        try (NeovimSession s = start("--clean")) {
            assertEquals(1, s.commandLineRows());
            s.lua("vim.cmd('noautocmd set cmdheight=0')");
            waitFor(() -> s.commandLineRows() == 0 && number(s, "return vim.o.cmdheight") == 1,
                    "the overlay on and Neovim back at 1");
            waitFor(() -> number(s, "return require('vim._core.ui2').cmdheight") == 1, "ui2 heard the 1 too");
            assertEquals("msg", s.lua("return require('vim._core.ui2').cfg.msg.targets.default"));
        }
    }

    /**
     * With {@code 'cmdheight'} 0, output of more than one line is shown on ui2's expanded line,
     * which the editor draws, until the next key; one line and errors go to the message window.
     */
    @Test
    void withCmdheightZeroLongOutputStaysUntilAKey() throws Exception {
        try (NeovimSession s = start("--clean", "--cmd", "set cmdheight=0")) {
            waitFor(() -> s.commandLineRows() == 0, "no row for the line");
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            long cmd = number(s, "return require('vim._core.ui2').wins.cmd");
            s.input(":echo \"one\\ntwo\\nthree\"<CR>");
            waitFor(() -> {
                FloatWindow line = window(reports, cmd);
                return line != null && text(line).contains("three") && line.grid().height() >= 3;
            }, "the output on the expanded line, drawn: " + reports);
            String msg = "return table.concat(vim.api.nvim_buf_get_lines(require('vim._core.ui2').bufs.msg, 0, -1, false), '|')";
            assertTrue(!String.valueOf(s.lua(msg)).contains("three"), "not in the message window");
            s.input("j");
            waitFor(() -> window(reports, cmd) == null, "gone at the next key");
            s.input(":echo \"hi\"<CR>");
            waitFor(() -> {
                try {
                    return String.valueOf(s.lua(msg)).contains("hi");
                } catch (Exception e) {
                    return false;
                }
            }, "one line: the message window");
        }
    }

    /**
     * {@code 'messagesopt'}'s {@code timeout:} (Neovim 0.13) is how long a message stays in ui2's
     * message window. ui2 reads it; the plug-in adds nothing, and the editor removes a message when
     * ui2 does. Each message takes the timeout set when it is shown: from {@code init.lua} (here
     * {@code --cmd}), or from a {@code :set} later, which ui2 hears through {@code OptionSet}.
     * <p>
     * Checked without a clock (CONTRIBUTING.md, "Tests on a loaded machine"): a long timeout is read
     * off the message's own timer, ui2's {@code msg.msg.ids[id].timer} ({@code get_due_in()}, the
     * milliseconds left), not waited out; a short one must take its message out of the window the
     * editor draws, while the first message, still timing, stays. Example in a config:
     * {@code vim.opt.messagesopt:append('timeout:1000')} with {@code 'cmdheight'} 0.
     */
    @Test
    void theMessageWindowKeepsAMessageForMessagesoptsTimeout() throws Exception {
        try (NeovimSession s = start("--clean", "--cmd", "set cmdheight=0", "--cmd", "set messagesopt+=timeout:600000")) {
            waitFor(() -> s.commandLineRows() == 0, "no row for the line");
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            s.input(":echo 'kept'<CR>");
            String dueIn = "for _, m in pairs(require('vim._core.ui2').msg.msg.ids) do"
                    + " if m.timer then return m.timer:get_due_in() end end return -1";
            waitFor(() -> number(s, dueIn) > 0, "the message's timer");
            long left = number(s, dueIn);
            assertTrue(left > 60_000, "init.lua's ten minutes, not ui2's default four seconds: " + left + " ms left");
            long msg = number(s, "return require('vim._core.ui2').wins.msg");
            waitFor(() -> {
                FloatWindow f = window(reports, msg);
                return f != null && text(f).contains("kept");
            }, "the message drawn in the message window: " + reports);

            s.input(":set messagesopt-=timeout:600000 messagesopt+=timeout:1<CR>");
            s.input(":echo 'brief'<CR>");
            waitFor(() -> reports.stream().flatMap(List::stream)
                    .anyMatch(f -> f.grid().window() == msg && text(f).contains("brief")), "the second message drawn: " + reports);
            waitFor(() -> {
                FloatWindow f = window(reports, msg);
                return f != null && !text(f).contains("brief") && text(f).contains("kept");
            }, "the second message gone after its 1 ms, the first still shown: " + reports
                    + ", 'messagesopt' " + s.lua("return vim.o.messagesopt"));
        }
    }

    /**
     * The same output of several lines twice, a key between (a mapping or a plug-in's report): the
     * second expands the line again, and no "[+N]" of the line is left beside a later message.
     */
    @Test
    void repeatedLongOutputShowsAgainWithCmdheightZero() throws Exception {
        try (NeovimSession s = start("--clean", "--cmd", "set cmdheight=0")) {
            waitFor(() -> s.commandLineRows() == 0, "no row for the line");
            // Set here, not with --cmd: on Windows a program's arguments lose a " inside them.
            s.lua("vim.keymap.set('n', '<F2>', '<Cmd>echo join([\"one\", \"two\", \"three\"], nr2char(10))<CR>')"
                    + " vim.keymap.set('n', '<F3>', [[<Cmd>echo 'hi'<CR>]])");
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            for (int round = 1; round <= 2; round++) {
                s.input("<F2>");
                int r = round;
                waitFor(() -> reports.stream().flatMap(List::stream).anyMatch(f -> f.grid().height() >= 3
                        && text(f).contains("three")), "the output expanded, round " + r + ": " + reports);
                reports.clear();
                s.input("j");
                waitFor(() -> number(s, "return require('vim._core.ui2').msg.cmd_on_key and 1 or 0") == 0, "collapsed");
            }
            s.input("<F3>");
            String marks = "local m = require('vim._core.ui2'); local all = {}"
                    + " for _, x in ipairs(vim.api.nvim_buf_get_extmarks(m.bufs.msg, -1, 0, -1, { details = true })) do"
                    + " for _, c in ipairs(x[4].virt_text or {}) do all[#all + 1] = c[1] end end return table.concat(all)";
            waitFor(() -> {
                try {
                    return String.valueOf(s.lua("return table.concat(vim.api.nvim_buf_get_lines(require('vim._core.ui2').bufs.msg, 0, -1, false))")).contains("hi");
                } catch (Exception e) {
                    return false;
                }
            }, "hi in the message window");
            assertTrue(!String.valueOf(s.lua(marks)).contains("[+"), "no spill mark beside it");
        }
    }

    /**
     * With {@code 'cmdheight'} 0, output of several lines in an insert is whole: {@code 'showmode'}'s
     * {@code -- INSERT --} does not take its last line's place.
     */
    @Test
    void withCmdheightZeroTheModeTakesNoLineOfTheOutput() throws Exception {
        try (NeovimSession s = start("--clean", "--cmd", "set cmdheight=0")) {
            List<List<FloatWindow>> reports = new CopyOnWriteArrayList<>();
            s.addFloatingWindowListener(reports::add);
            waitFor(() -> number(s, "return require('vim._core.ui2').wins.cmd") > 0, "ui2's line");
            long cmd = number(s, "return require('vim._core.ui2').wins.cmd");
            s.input("i<C-o>:echo \"one\\ntwo\\nthree\"<CR>");
            waitFor(() -> {
                FloatWindow line = window(reports, cmd);
                return line != null && text(line).contains("one") && text(line).contains("three");
            }, "the three lines, the last one too");
            assertTrue(!text(window(reports, cmd)).contains("INSERT"), text(window(reports, cmd)));
        }
    }
}
