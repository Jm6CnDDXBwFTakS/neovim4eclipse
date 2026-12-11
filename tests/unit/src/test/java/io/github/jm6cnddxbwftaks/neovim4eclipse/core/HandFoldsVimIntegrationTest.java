// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HandFolds.Kind;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/**
 * Vim as the reference for {@link HandFolds#decide}: random sets of folds and random fold commands
 * run in Neovim itself (its own {@code :fold}, {@code zd}, {@code zD}, {@code zE},
 * {@code {Visual}zd} and {@code {Visual}zD}, in a Neovim started {@code --clean} through
 * {@link NeovimSession}, in a scratch buffer the plug-in does not mirror), and the folds Neovim has after
 * each must be the folds {@code decide} leaves (docs/design/FOLDING.md, 3.5 "Folds by hand").
 *
 * <p>Why: {@link HandFolds} copies Vim's rules for making and deleting manual folds (how a new fold
 * grows over one it crosses, which fold {@code zd} takes, how a visual {@code zd} walks the
 * selection). {@code HandFoldsTest} checks the cases someone thought of; this one asks Vim about
 * cases nobody listed. Every fold here is a hand fold, which {@code decide} deletes as Vim would;
 * Eclipse's own folds, which it keeps, and the folds of one line Eclipse cannot collapse, are
 * deliberate differences and left out (HandFoldsTest covers them).
 *
 * <p>Each case starts from the folds Neovim made of the random ranges (Neovim grows a range that
 * crosses another, so both sides start from the same nested set), all open, or with one or two
 * closed, apart or one inside the other: which fold {@code zd} takes depends on it (in a closed
 * fold, the outermost closed one at the line). They are opened with {@code :foldopen}, as the
 * plug-in's {@code set} opens them, not with {@code zR}: after a change of {@code 'foldlevel'}
 * ({@code zR}, {@code zr}, {@code zm}, {@code :set foldlevel}) Neovim's folds follow it, and its
 * delete walk ({@code deleteFold} in fold.c) does not reset the depth it counts from one fold to
 * the next, so a visual {@code zd} over several folds may take an outer one where the depth reached
 * the level (two folds side by side inside a third: the outer one for the second). That quirk is
 * left out ({@link HandFolds} walks as Vim does with folds opened or closed one by one), and so are
 * two folds over the same lines, which Eclipse shows as one. A new fold is made only with every
 * fold open, as Neovim's {@code :fold} grows a range over a closed fold before {@code decide} sees
 * it (the plug-in sends lines already grown, {@code core/lua/folds/keys.lua}, {@code whole}).
 *
 * <p>The cases come from fixed seeds, so a failure repeats: the message names each case that broke
 * (the folds, the command, what Neovim and {@code decide} left).
 */
@Tag("integration")
class HandFoldsVimIntegrationTest {

    /** Ten seeds of 300 cases each: a few seconds, and more ground than one seed covers. */
    private static final int SEEDS = 10;
    private static final int CASES = 300;
    private static final int LINES = 30;

    /**
     * Makes the folds in a fresh scratch buffer, reads them back, closes those at the lines in
     * {@code close}, runs the command, and reads the folds again. Argument: one JSON object
     * {@code {folds, close, kind, first, last}}. Answers {@code {start, closed, after, err}}: folds as
     * {@code {first, last}} pairs, {@code closed} the closed folds, {@code err} whether Neovim gave
     * E490, and {@code first}, {@code last} the command's lines as the plug-in sends them. The
     * folds are read by closing them one level at a time with {@code zc} on every line, which names
     * each fold the line is in, inner to outer; two folds over the same lines (Neovim nests a
     * second {@code :fold} of a fold's lines inside it) name the same lines twice, so they are
     * counted, not merged.
     */
    private static final String ORACLE = """
            local c = vim.json.decode(...)
            local buf = vim.api.nvim_create_buf(false, true)
            vim.api.nvim_win_set_buf(0, buf)
            local text = {}
            for i = 1, c.lines do
              text[i] = 'line ' .. i
            end
            vim.api.nvim_buf_set_lines(buf, 0, -1, false, text)
            vim.wo.foldmethod = 'manual'
            vim.wo.foldenable = true
            vim.wo.foldminlines = 0
            local function read()
              local most, out = {}, {}
              for l = 1, c.lines do
                vim.cmd('silent! %foldopen!')
                local here = {}
                for _ = 1, vim.fn.foldlevel(l) do
                  vim.api.nvim_win_set_cursor(0, { l, 0 })
                  vim.cmd('silent! normal! zc')
                  local key = vim.fn.foldclosed(l) .. ':' .. vim.fn.foldclosedend(l)
                  here[key] = (here[key] or 0) + 1
                end
                for key, n in pairs(here) do
                  most[key] = math.max(most[key] or 0, n)
                end
              end
              vim.cmd('silent! %foldopen!')
              for key, n in pairs(most) do
                local a, b = key:match('^(%d+):(%d+)$')
                for _ = 1, n do
                  out[#out + 1] = { tonumber(a), tonumber(b) }
                end
              end
              return out
            end
            for _, f in ipairs(c.folds) do
              vim.cmd(f[1] .. ',' .. f[2] .. 'fold')
              vim.cmd('silent! %foldopen!') -- a range over a closed fold would grow over it
            end
            local start = read()
            -- Each :foldclose closes one more level at its line: the same line twice closes a fold and
            -- the one around it. The fold it closed is then the outermost closed one at the line.
            local closed, seen = {}, {}
            for _, l in ipairs(c.close) do
              vim.cmd('silent! ' .. l .. 'foldclose') -- no fold on that line: none closed
              local a, b = vim.fn.foldclosed(l), vim.fn.foldclosedend(l)
              if a > 0 and not seen[a .. ':' .. b] then
                seen[a .. ':' .. b] = true
                closed[#closed + 1] = { a, b }
              end
            end
            -- The lines the plug-in sends for a selection: grown over a closed fold at either end, as
            -- Neovim's own selection takes it in (core/lua/folds/keys.lua, whole).
            local first, last = c.first, c.last
            if c.kind == 'vzd' or c.kind == 'vzD' then
              first = vim.fn.foldclosed(first) > 0 and vim.fn.foldclosed(first) or first
              last = vim.fn.foldclosedend(last) > 0 and vim.fn.foldclosedend(last) or last
            end
            vim.v.errmsg = ''
            vim.api.nvim_win_set_cursor(0, { c.first, 0 })
            if c.kind == 'zf' then
              vim.cmd(c.first .. ',' .. c.last .. 'fold')
            elseif c.kind == 'vzd' or c.kind == 'vzD' then
              vim.cmd('silent! normal! V' .. c.last .. 'G' .. c.kind:sub(2))
            else
              vim.cmd('silent! normal! ' .. c.kind)
            end
            local err = vim.v.errmsg:find('E490', 1, true) ~= nil
            return { start = start, closed = closed, after = read(), err = err, first = first, last = last }
            """;

    @Test
    void decideLeavesTheFoldsVimLeaves() throws Exception {
        List<String> broken = new ArrayList<>();
        try (NeovimSession s = start()) {
            for (int seed = 1; seed <= SEEDS; seed++) {
                Random random = new Random(seed);
                for (int i = 0; i < CASES; i++) {
                    Kind kind = Kind.values()[random.nextInt(Kind.values().length)];
                    List<int[]> ranges = new ArrayList<>();
                    for (int n = random.nextInt(7); n > 0; n--) {
                        int first = 1 + random.nextInt(LINES - 1);
                        ranges.add(new int[] { first, Math.min(LINES, first + 1 + random.nextInt(12)) });
                    }
                    int first = 1 + random.nextInt(LINES - 1);
                    int last = kind == Kind.CREATE || kind == Kind.DELETE_SELECTED || kind == Kind.DELETE_SELECTED_NESTED
                            ? Math.min(LINES, first + 1 + random.nextInt(10))
                            : first;
                    // Closed folds only for the deletes: a new fold is made with every fold open (above).
                    // None, one, or two: the second often at the same line, which closes the fold around
                    // the first (two nested closed folds), else anywhere.
                    List<Integer> close = new ArrayList<>();
                    if (kind != Kind.CREATE) {
                        for (int n = random.nextInt(3); n > 0; n--) {
                            close.add(!close.isEmpty() && random.nextBoolean() ? close.get(0) : 1 + random.nextInt(LINES));
                        }
                    }
                    String why = compare(s, ranges, close, kind, first, last);
                    if (why != null) {
                        broken.add("seed " + seed + ", case " + i + ": " + why);
                    }
                }
            }
        }
        assertEquals(List.of(), broken.subList(0, Math.min(10, broken.size())),
                broken.size() + " of " + SEEDS * CASES + " cases (less those not compared) differ from Vim"
                        + " (the first 10 shown)");
    }

    /** Runs one case on both sides; null when they agree, else what each left. */
    private static String compare(NeovimSession s, List<int[]> ranges, List<Integer> close, Kind kind, int first, int last)
            throws Exception {
        StringBuilder folds = new StringBuilder();
        for (int[] r : ranges) {
            folds.append(folds.isEmpty() ? "" : ",").append('[').append(r[0]).append(',').append(r[1]).append(']');
        }
        String json = "{\"lines\":" + LINES + ",\"folds\":[" + folds + "],\"close\":" + close + ",\"kind\":\""
                + word(kind) + "\",\"first\":" + first + ",\"last\":" + last + "}";
        Map<?, ?> vim = (Map<?, ?>) s.lua("return (function(...) " + ORACLE + " end)(" + luaString(json) + ")");
        List<int[]> start = pairs(vim.get("start"));
        List<int[]> closed = pairs(vim.get("closed"));

        // Two folds over the same lines: Neovim nests them, Eclipse shows them as one fold
        // (FoldRegions.forNeovim merges them), which zd deletes whole. A deliberate difference, so such
        // a case is not compared (about one in fifteen).
        if (start.stream().map(f -> f[0] + "-" + f[1]).distinct().count() < start.size()) {
            return null;
        }
        List<HandFolds.Fold> before = new ArrayList<>();
        for (int[] f : start) {
            boolean collapsed = closed.stream().anyMatch(c -> c[0] == f[0] && c[1] == f[1]);
            before.add(new HandFolds.Fold(f[0], f[1], collapsed, true));
        }
        HandFolds.Command command = new HandFolds.Command(1, kind, num(vim.get("first")), num(vim.get("last")));
        HandFolds.Decision decision = HandFolds.decide(before, command, LINES);
        List<String> ours = new ArrayList<>();
        for (int i = 0; i < before.size(); i++) {
            if (!decision.delete().contains(i)) {
                ours.add(before.get(i).first() + "-" + before.get(i).last());
            }
        }
        if (decision.creates()) {
            ours.add(decision.createFirst() + "-" + decision.createLast());
        }
        List<String> theirs = new ArrayList<>();
        for (int[] f : pairs(vim.get("after"))) {
            theirs.add(f[0] + "-" + f[1]);
        }
        Collections.sort(ours);
        Collections.sort(theirs);
        boolean vimError = Boolean.TRUE.equals(vim.get("err"));
        boolean ourError = decision.error() && decision.message() != null && decision.message().contains(HandFolds.NO_FOLD);
        if (ours.equals(theirs) && vimError == ourError) {
            return null;
        }
        return "folds " + describe(start) + (closed.isEmpty() ? "" : ", " + describe(closed) + " closed")
                + "; " + word(kind) + " " + first + (last != first ? "-" + last : "") + ": Vim " + theirs
                + (vimError ? " E490" : "") + ", decide " + ours + (ourError ? " E490" : "");
    }

    /** The word Neovim sends for a kind, which is also the oracle's command ({@code zd}, {@code vzD}...). */
    private static String word(Kind kind) {
        return switch (kind) {
            case CREATE -> "zf";
            case DELETE -> "zd";
            case DELETE_NESTED -> "zD";
            case DELETE_ALL -> "zE";
            case DELETE_SELECTED -> "vzd";
            case DELETE_SELECTED_NESTED -> "vzD";
        };
    }

    private static List<int[]> pairs(Object list) {
        List<int[]> out = new ArrayList<>();
        if (list instanceof List<?> items) {
            for (Object item : items) {
                List<?> pair = (List<?>) item;
                out.add(new int[] { num(pair.get(0)), num(pair.get(1)) });
            }
        }
        return out;
    }

    private static int num(Object o) {
        return ((Number) o).intValue();
    }

    private static String describe(List<int[]> folds) {
        StringBuilder out = new StringBuilder("[");
        for (int[] f : folds) {
            out.append(out.length() > 1 ? " " : "").append(f[0]).append('-').append(f[1]);
        }
        return out.append(']').toString();
    }

    /** {@code text} as a Lua long string, which takes JSON as it is. */
    private static String luaString(String text) {
        return "[==[" + text + "]==]";
    }

    private static NeovimSession start() throws Exception {
        TestNeovim.require();
        return NeovimSession.start(TestNeovim.PATH, List.of("--clean"));
    }
}
