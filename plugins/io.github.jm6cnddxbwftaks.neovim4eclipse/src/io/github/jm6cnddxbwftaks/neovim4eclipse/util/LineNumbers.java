// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * How one of Neovim's windows numbers its lines: {@code 'number'}, {@code 'relativenumber'} and what
 * goes with them, and from these what stands beside a line. {@code LuaScripts.LINE_NUMBERS} sends the
 * options; {@code editor/LineNumberColumn} draws what this class answers.
 *
 * <p>Vim's rules, with the cursor on line 12:
 * <ul>
 *   <li>{@code 'number'}: each line its own number, 11, 12, 13;</li>
 *   <li>{@code 'relativenumber'}: how far it is from the cursor's line, 1, 0, 1: the count for
 *       {@code j} and {@code k}. A closed fold is one line here, as it is for them;</li>
 *   <li>both: the distance, and on the cursor's line its own number, at the left: 1, 12, 1.</li>
 * </ul>
 * Pure; {@code LineNumbersTest}.
 *
 * @param window        Neovim's window id
 * @param number        {@code 'number'}
 * @param relative      {@code 'relativenumber'}
 * @param minimumCells  {@code 'numberwidth'}: the column's least width, its space at the right included
 * @param cursorLook    whether the cursor's line has its number in {@code CursorLineNr}
 *                      ({@code 'cursorline'} with {@code 'cursorlineopt'} {@code number} or {@code both})
 */
public record LineNumbers(int window, boolean number, boolean relative, int minimumCells, boolean cursorLook) {

    /**
     * How a number looks. Colors are {@code 0xRRGGBB}, {@link GridEvent#NO_COLOR} for the editor's own.
     */
    public record Look(int foreground, int background, boolean bold, boolean italic) {

        /** A group that sets nothing, as Neovim's own defaults count for the three {@code LineNr}s, and what stands in for an answer that is not understood. */
        public static final Look PLAIN = new Look(GridEvent.NO_COLOR, GridEvent.NO_COLOR, false, false);
    }

    /** The four groups Neovim draws numbers in, by their names. */
    public record Looks(Look lineNr, Look above, Look below, Look cursorLineNr) {

        public static final Looks PLAIN = new Looks(Look.PLAIN, Look.PLAIN, Look.PLAIN, Look.PLAIN);
    }

    /**
     * Every window's options and the colors they share, as Neovim last sent them: its whole state, so
     * a window that is not in it has no numbers (closed, or not one the editors show).
     */
    public record State(Map<Integer, LineNumbers> windows, Looks looks) {

        /** Before Neovim sent anything. */
        public static final State NONE = new State(Map.of(), Looks.PLAIN);

        public State {
            windows = Map.copyOf(windows);
        }
    }

    /**
     * What the editor's own column shows when Eclipse's line numbers are on beside it
     * ({@code eclipseNumbers}): {@code 'number'} counts as off then, as the numbers it asks for are
     * there already. Example, {@code :set nu rnu}: Eclipse's column says 11, 12, 13 and this one 1, 0, 1.
     */
    public LineNumbers beside(boolean eclipseNumbers) {
        return eclipseNumbers && number ? new LineNumbers(window, false, relative, minimumCells, cursorLook) : this;
    }

    /** Whether there is a column at all. */
    public boolean shown() {
        return number || relative;
    }

    /**
     * The column's width in characters, the space at its right included: room for the document's last
     * line number, and at least {@code 'numberwidth'}. Example: 4 up to 999 lines with the default
     * {@code 'numberwidth'} of 4, 5 from 1000. For distances alone Neovim counts the window's rows
     * instead, as its cursor is always in view; Eclipse can scroll the caret out of view (while it types
     * an insert, or in the background), and then a distance can be as large as the document.
     */
    public int cells(int lineCount) {
        return Math.max(minimumCells, String.valueOf(Math.max(1, lineCount)).length() + 1);
    }

    /**
     * What stands beside a line.
     *
     * @param line     its number, 1-based
     * @param distance how many shown lines it is below the cursor's line (negative: above)
     */
    public String label(int line, int distance) {
        return String.valueOf(relative && !(number && distance == 0) ? Math.abs(distance) : line);
    }

    /** Whether the label stands at the column's left: the cursor's line with both options on. */
    public boolean atLeft(int distance) {
        return number && relative && distance == 0;
    }

    /**
     * Whether the number is drawn in {@code CursorLineNr}. Without a color of its own it has the
     * text's then, as in Neovim; the other groups have Eclipse's color for line numbers.
     */
    public boolean standsOut(int distance) {
        return distance == 0 && cursorLook;
    }

    /** The group the number is drawn in; {@code LineNrAbove} and {@code LineNrBelow} only with {@code 'relativenumber'}. */
    public Look look(Looks looks, int distance) {
        if (standsOut(distance)) {
            return looks.cursorLineNr();
        }
        if (!relative || distance == 0) {
            return looks.lineNr();
        }
        return distance < 0 ? looks.above() : looks.below();
    }

    /**
     * Reads an {@code eclipse_line_numbers} notification ({@code LuaScripts.LINE_NUMBERS}). A window or
     * a color that is not understood is left out or {@link Look#PLAIN}; never throws, as the thread
     * that calls it reads everything else Neovim sends too.
     */
    public static State read(List<?> args) {
        Map<Integer, LineNumbers> windows = new HashMap<>();
        if (!args.isEmpty() && args.get(0) instanceof List<?> list) {
            for (Object each : list) {
                if (each instanceof List<?> w && w.size() >= 5 && w.get(0) instanceof Number id
                        && w.get(3) instanceof Number width) {
                    windows.put(id.intValue(), new LineNumbers(id.intValue(), isTrue(w.get(1)), isTrue(w.get(2)),
                            width.intValue(), isTrue(w.get(4))));
                }
            }
        }
        List<Look> looks = new ArrayList<>();
        if (args.size() > 1 && args.get(1) instanceof List<?> list) {
            list.forEach(each -> looks.add(look(each)));
        }
        return new State(windows, looks.size() < 4 ? Looks.PLAIN
                : new Looks(looks.get(0), looks.get(1), looks.get(2), looks.get(3)));
    }

    private static Look look(Object sent) {
        return sent instanceof List<?> l && l.size() >= 4 && l.get(0) instanceof Number fg && l.get(1) instanceof Number bg
                ? new Look(fg.intValue(), bg.intValue(), isTrue(l.get(2)), isTrue(l.get(3))) : Look.PLAIN;
    }

    private static boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value);
    }
}
