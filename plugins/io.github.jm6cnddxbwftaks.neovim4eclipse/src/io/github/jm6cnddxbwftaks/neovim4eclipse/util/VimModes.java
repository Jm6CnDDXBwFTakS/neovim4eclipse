// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * Predicates and labels for Neovim mode strings as returned by {@code nvim_get_mode()}.
 *
 * <p>Neovim reports a short code, sometimes with a second letter for a sub-state:
 * {@code n} normal, {@code no} operator-pending (also {@code nov}, {@code noV}, {@code no^V}),
 * {@code v}/{@code V}/{@code ^V} visual (char/line/block), {@code s}/{@code S}/{@code ^S} select,
 * {@code i} insert (also {@code ic}, {@code ix}), {@code R} replace (also {@code Rc}, {@code Rx}, {@code Rv}),
 * {@code c} command-line, {@code t} terminal. See {@code :help mode()}.
 *
 * <p>All mode-string interpretation lives here so the rest of the plug-in never re-implements it;
 * the status bar's texts for each mode are {@link ModeLabels}.
 */
public final class VimModes {

    /** Ctrl-V, the first character of the blockwise-visual mode string. */
    public static final char CTRL_V = '\u0016';
    /** Ctrl-S, the first character of the blockwise-select mode string. */
    public static final char CTRL_S = '\u0013';

    /** {@link #mouseLetter}'s answer where no letter of {@code 'mouse'} applies. */
    public static final char NO_MOUSE = '\0';

    private VimModes() {
    }

    /** Visual mode (charwise, linewise or blockwise). Operator-pending {@code no^V} is <em>not</em> visual. */
    public static boolean isVisual(String mode) {
        char c = first(mode);
        return c == 'v' || c == 'V' || c == CTRL_V;
    }

    /** Insert or replace: the modes where a key is text. Eclipse types it in insert mode, Neovim in replace mode ({@link #isReplace}). */
    public static boolean isTyping(String mode) {
        char c = first(mode);
        return c == 'i' || c == 'R';
    }

    /**
     * Replace mode ({@code R}, {@code gR}), with its completion modes. Neovim types all of it:
     * a letter goes over the one under the cursor, and Backspace brings the old letter back, which
     * only Neovim remembers. Not {@code r}, whose one letter Neovim waits for: it reports
     * {@code R} then too, but no mode change.
     */
    public static boolean isReplace(String mode) {
        return first(mode) == 'R';
    }

    /**
     * Insert or replace mode while Neovim completes: {@code ic}, {@code Rc} and {@code Rvc} once a
     * completion is under way ({@code Ctrl-N}, {@code Ctrl-P}, a {@code Ctrl-X} mode), {@code ix},
     * {@code Rx} and {@code Rvx} after {@code Ctrl-X} alone, while Neovim waits for the key that
     * names the kind.
     * Neovim is in it with or without a list on the screen: after {@code Ctrl-N} found a single
     * match, or none, there is no list, and the next key still belongs to the completion
     * ({@code Ctrl-N} again, {@code Ctrl-E} to take the match back).
     */
    public static boolean isCompleting(String mode) {
        if (!isTyping(mode) || mode.length() < 2) {
            return false;
        }
        char last = mode.charAt(mode.length() - 1); // after i, R or Rv
        return last == 'c' || last == 'x';
    }

    /** Command-line mode ({@code :}, {@code /}, {@code ?}). */
    public static boolean isCmdline(String mode) {
        return first(mode) == 'c';
    }

    /**
     * A terminal buffer's modes: Terminal mode {@code t}, and Normal mode in it {@code nt},
     * {@code ntT}. Not operator-pending {@code no} or Normal {@code n}.
     */
    public static boolean isTerminal(String mode) {
        return first(mode) == 't' || (mode != null && mode.startsWith("nt"));
    }

    /** Modes that show a thin caret: typing modes and the command line. */
    public static boolean usesThinCaret(String mode) {
        return isTyping(mode) || isCmdline(mode);
    }

    /**
     * Insert mode's one Normal-mode command, after {@code Ctrl-O}: from Insert ({@code niI}),
     * Replace ({@code niR}) or Virtual Replace ({@code niV}). The insert is not over: once the
     * command ends Neovim is back in it, as in Vim. Example: {@code ifoo<C-o>zzbar<Esc>} is one
     * insert, and {@code .} repeats {@code foobar}. Not a terminal's Normal mode ({@code nt}).
     */
    public static boolean isInsertCommand(String mode) {
        return mode != null && mode.startsWith("ni");
    }

    /**
     * Whether an insert is still on: Insert or Replace ({@link #isTyping}), or the one command of
     * {@code Ctrl-O} inside one ({@link #isInsertCommand}), after which the insert goes on. The
     * same rule as the windows module's {@code in_insert} in Lua. Example: {@code niI} is still
     * an insert, {@code n} and {@code v} are not.
     */
    public static boolean insertGoesOn(String mode) {
        return isTyping(mode) || isInsertCommand(mode);
    }

    /** Operator-pending (after {@code d}, {@code c}, {@code y}, ... waiting for a motion). */
    public static boolean isOperatorPending(String mode) {
        return mode != null && mode.startsWith("no");
    }

    public static boolean isBlockVisual(String mode) {
        return first(mode) == CTRL_V;
    }

    /**
     * The letter of Neovim's {@code 'mouse'} option for {@code mode}, or {@link #NO_MOUSE} where
     * Neovim takes no mouse (a {@code :confirm} prompt {@code r?}, a shell command {@code !}).
     * Select mode counts as Visual, Replace as Insert, operator-pending and Terminal mode as
     * Normal. Example: {@code "V"} is {@code 'v'}, {@code "rm"} (the more prompt) is {@code 'r'}.
     */
    public static char mouseLetter(String mode) {
        char c = first(mode);
        if (isVisual(mode) || c == 's' || c == 'S' || c == CTRL_S) {
            return 'v';
        }
        if (isTyping(mode)) {
            return 'i';
        }
        if (isCmdline(mode)) {
            return 'c';
        }
        if (c == '!' || "r?".equals(mode)) {
            return NO_MOUSE;
        }
        return c == 'r' ? 'r' : 'n';
    }

    private static char first(String mode) {
        return mode == null || mode.isEmpty() ? '\0' : mode.charAt(0);
    }
}
